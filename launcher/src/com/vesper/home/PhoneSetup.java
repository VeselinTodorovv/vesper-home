package com.vesper.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Temporary local-Wi-Fi web server for phone-based setup (TMDB key, Weather city, Live TV URL,
 * your own playlist, NextDNS, and custom app icons). Runs only while the Setup from phone dialog is open, gated by a
 * per-session random URL token, and never exposes keys outside your home network.
 */
final class PhoneSetup {
    interface Listener {
        void onEvent(String message);
        default void onStatus(String status) {}
    }

    interface SpotifyAuthListener {
        void onStatus(String status);
        void onComplete(boolean ok, String displayName, String error);
    }

    static final int MAX_BODY = 5 * 1024 * 1024;
    /** A backup with up to 6 photos (512 px PNGs, base64) can pass 5 MB; only Restore may send this much. */
    static final int MAX_RESTORE_BODY = 16 * 1024 * 1024;
    static final int HEAD_TIMEOUT_MS = 5000;
    static final int BODY_TIMEOUT_MS = 20000;

    static final class Head {
        final String method;
        final String target;
        final int contentLen;
        final boolean tooLarge;
        Head(String method, String target, int contentLen, boolean tooLarge) {
            this.method = method;
            this.target = target;
            this.contentLen = contentLen;
            this.tooLarge = tooLarge;
        }
    }

    private final class ConnTask implements Runnable {
        final Socket socket;
        ConnTask(Socket socket) { this.socket = socket; }
        @Override public void run() { handle(socket); }
    }

    private final Context app;
    private final Listener listener;
    private final Set<Socket> activeSockets = new HashSet<>();
    private volatile ServerSocket server;
    private volatile ThreadPoolExecutor pool;
    private volatile boolean running;
    private volatile boolean phoneConnected;
    private String token = "";
    private String url = "";
    private String boundIp = "";
    private int boundPort;
    private volatile SpotifyClient.PendingAuth spotifyPending;
    private volatile SpotifyAuthListener spotifyAuthListener;

    PhoneSetup(Context ctx, Listener listener) {
        this.app = ctx.getApplicationContext();
        this.listener = listener;
    }

    static ThreadPoolExecutor newConnPool(String namePrefix) {
        ThreadPoolExecutor p = new ThreadPoolExecutor(
                8, 12, 30, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(64),
                r -> { Thread t = new Thread(r, namePrefix); t.setDaemon(true); return t; },
                (r, ex) -> { if (r instanceof ConnTask) closeQuietly(((ConnTask) r).socket); });
        p.allowCoreThreadTimeOut(true);
        return p;
    }

    /** Starts the temporary local HTTP server and returns the full setup URL, or null if offline. */
    synchronized String start() {
        stop();
        String ip = localIpv4();
        if (ip == null) return null;
        ServerSocket ss = null;
        ThreadPoolExecutor exec = null;
        try {
            try { ss = new ServerSocket(8765); } catch (Throwable busy) { ss = new ServerSocket(0); }
            byte[] rnd = new byte[4];
            new SecureRandom().nextBytes(rnd);
            StringBuilder tb = new StringBuilder(8);
            for (byte b : rnd) tb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            token = tb.toString();
            exec = newConnPool("vesper-phone-conn");
            pool = exec;
            server = ss;
            phoneConnected = false;
            running = true;
            boundIp = ip;
            boundPort = ss.getLocalPort();
            url = "http://" + ip + ":" + boundPort + "/" + token;
            final ServerSocket listen = ss;
            final ThreadPoolExecutor workerPool = exec;
            Thread t = new Thread(() -> acceptLoop(listen, workerPool), "vesper-phone-setup");
            t.setDaemon(true);
            t.start();
            return url;
        } catch (Throwable e) {
            if (exec != null) exec.shutdownNow();
            try { if (ss != null) ss.close(); } catch (Throwable ignored) {}
            return null;
        }
    }

    /** Starts an ephemeral LAN server for Spotify PKCE sign-in and returns the short QR URL, or null if offline. */
    synchronized String startSpotifyAuth(SpotifyAuthListener cb) {
        if (!SpotifyClient.hasClientId(app)) return null;
        String base = start();
        if (base == null) return null;
        SpotifyClient.PendingAuth p = SpotifyClient.createPendingAuth(boundIp, boundPort);
        if (p == null) {
            stop();
            return null;
        }
        spotifyPending = p;
        spotifyAuthListener = cb;
        return base + "/spotify/start";
    }

    synchronized void stop() {
        running = false;
        spotifyPending = null;
        spotifyAuthListener = null;
        ServerSocket ss = server;
        server = null;
        if (ss != null) try { ss.close(); } catch (Throwable ignored) {}
        ThreadPoolExecutor exec = pool;
        pool = null;
        if (exec != null) exec.shutdownNow();
        List<Socket> toClose;
        synchronized (activeSockets) {
            toClose = new ArrayList<>(activeSockets);
            activeSockets.clear();
        }
        for (Socket s : toClose) closeQuietly(s);
    }

    String url() { return url; }

    private void acceptLoop(ServerSocket ss, ThreadPoolExecutor workerPool) {
        while (running) {
            try {
                final Socket s = ss.accept();
                if (!running) { closeQuietly(s); break; }
                synchronized (activeSockets) { activeSockets.add(s); }
                try {
                    workerPool.execute(new ConnTask(s));
                } catch (Throwable rejected) {
                    synchronized (activeSockets) { activeSockets.remove(s); }
                    closeQuietly(s);
                }
            } catch (Throwable closed) {
                break;
            }
        }
    }

    private void handle(Socket s) {
        try (Socket sock = s) {
            sock.setSoTimeout(HEAD_TIMEOUT_MS);
            BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
            OutputStream out = sock.getOutputStream();

            Head head = readHead(in);
            if (head == null) return;
            if (head.tooLarge) {
                sendJson(out, 413, isRestore(head.target) ? "{\"error\":\"Backup too large (max 16 MB)\"}"
                        : "{\"error\":\"File too large (max 5 MB)\"}");
                return;
            }
            if (head.contentLen > 0) sock.setSoTimeout(BODY_TIMEOUT_MS);

            String method = head.method;
            String rawTarget = head.target;
            int contentLen = head.contentLen;

            int qIdx = rawTarget.indexOf('?');
            String path = qIdx >= 0 ? rawTarget.substring(0, qIdx) : rawTarget;
            String query = qIdx >= 0 ? rawTarget.substring(qIdx + 1) : "";
            if ("GET".equals(method) && "/spotify/callback".equals(path) && spotifyPending != null) {
                handleSpotifyCallback(out, query);
                return;
            }
            String prefix = "/" + token;
            if (!path.equals(prefix) && !path.startsWith(prefix + "/")) {
                if ("/favicon.ico".equals(path) || "/apple-touch-icon.png".equals(path)) {
                    sendText(out, 404, "text/plain", "Not found");
                } else {
                    sendText(out, 404, "text/html; charset=utf-8", expiredPage());
                }
                return;
            }
            String sub = path.length() == prefix.length() ? "/" : path.substring(prefix.length());

            if ("GET".equals(method) && "/".equals(sub)) {
                if (!phoneConnected) {
                    phoneConnected = true;
                    emitStatus("Phone connected");
                }
                sendText(out, 200, "text/html; charset=utf-8", buildPage());
            } else if ("GET".equals(method) && "/spotify/start".equals(sub) && spotifyPending != null) {
                handleSpotifyStart(out);
            } else if ("GET".equals(method) && "/apps".equals(sub)) {
                sendJson(out, 200, buildAppsJson());
            } else if ("GET".equals(method) && "/icon".equals(sub)) {
                String pkg = queryParam(query, "pkg");
                byte[] png = Apps.iconPngBytes(app, pkg);
                if (png == null) sendText(out, 404, "text/plain", "No icon");
                else sendBytes(out, 200, "image/png", png);
            } else if ("POST".equals(method) && "/config".equals(sub)) {
                byte[] body = readBody(in, contentLen);
                handleConfig(out, new String(body, StandardCharsets.UTF_8));
            } else if ("POST".equals(method) && "/icon".equals(sub)) {
                String pkg = queryParam(query, "pkg");
                byte[] body = readBody(in, contentLen);
                if (Apps.saveCustomIcon(app, pkg, body)) {
                    emit("Updated icon for " + appLabel(pkg));
                    sendJson(out, 200, "{\"ok\":true}");
                } else {
                    sendJson(out, 400, "{\"error\":\"Could not read image (use PNG, JPG, or WebP)\"}");
                }
            } else if ("POST".equals(method) && "/reset-icon".equals(sub)) {
                String pkg = queryParam(query, "pkg");
                if (U.isValidPackageName(pkg)) {
                    Apps.clearCustomIcon(app, pkg);
                    emit("Restored default icon for " + appLabel(pkg));
                    sendJson(out, 200, "{\"ok\":true}");
                } else {
                    sendJson(out, 400, "{\"error\":\"Invalid package\"}");
                }
            } else if ("GET".equals(method) && "/profiles".equals(sub)) {
                sendJson(out, 200, buildProfilesJson());
            } else if ("GET".equals(method) && "/profile-photo".equals(sub)) {
                String pid = queryParam(query, "id");
                byte[] png = AvatarArt.photoBytes(app, pid);
                if (png == null) sendText(out, 404, "text/plain", "No photo");
                else sendBytes(out, 200, "image/png", png);
            } else if ("POST".equals(method) && "/profile-photo".equals(sub)) {
                String pid = queryParam(query, "id");
                byte[] body = readBody(in, contentLen);
                Profiles.Profile prof = Profiles.Model.find(Profiles.list(app), pid);
                if (prof != null && prof.id.equals(pid) && AvatarArt.savePhoto(app, pid, body)) {
                    Profiles.update(app, pid, null, null, "photo");
                    emit("Updated photo for " + prof.name);
                    sendJson(out, 200, "{\"ok\":true}");
                } else {
                    sendJson(out, 400, "{\"error\":\"Could not read photo (use PNG, JPG, or WebP)\"}");
                }
            } else if ("POST".equals(method) && "/profile-photo-clear".equals(sub)) {
                String pid = queryParam(query, "id");
                Profiles.Profile prof = Profiles.Model.find(Profiles.list(app), pid);
                if (prof != null && prof.id.equals(pid)) {
                    AvatarArt.clearPhoto(app, pid);
                    Profiles.update(app, pid, null, null, "");
                    emit("Removed photo for " + prof.name);
                    sendJson(out, 200, "{\"ok\":true}");
                } else {
                    sendJson(out, 400, "{\"error\":\"Unknown profile\"}");
                }
            } else if ("POST".equals(method) && "/profile-rename".equals(sub)) {
                String pid = queryParam(query, "id");
                byte[] body = readBody(in, contentLen);
                String newName = "";
                try {
                    newName = new JSONObject(new String(body, StandardCharsets.UTF_8)).optString("name", "").trim();
                } catch (Throwable ignored) {}
                Profiles.Profile prof = Profiles.Model.find(Profiles.list(app), pid);
                if (prof != null && prof.id.equals(pid) && !newName.isEmpty()) {
                    String clean = Profiles.Model.sanitizeName(newName);
                    Profiles.update(app, pid, clean, null, null);
                    emit("Renamed profile to " + clean);
                    sendJson(out, 200, "{\"ok\":true,\"name\":" + JSONObject.quote(clean) + "}");
                } else {
                    sendJson(out, 400, "{\"error\":\"Enter a valid name\"}");
                }
            } else if ("GET".equals(method) && "/backup".equals(sub)) {
                boolean incSecrets = "1".equals(queryParam(query, "secrets"));
                try {
                    String json = Backup.exportJson(app, incSecrets);
                    byte[] data = json.getBytes(StandardCharsets.UTF_8);
                    String hdr = "HTTP/1.1 200 OK\r\n"
                            + "Content-Type: application/json; charset=utf-8\r\n"
                            + "Content-Disposition: attachment; filename=\"vesper-backup.json\"\r\n"
                            + "Content-Length: " + data.length + "\r\n"
                            + "Cache-Control: no-store\r\n"
                            + "Connection: close\r\n\r\n";
                    out.write(hdr.getBytes(StandardCharsets.US_ASCII));
                    out.write(data);
                    out.flush();
                    emit("Exported settings backup to phone");
                } catch (Throwable t) {
                    sendJson(out, 500, "{\"error\":\"Could not create backup\"}");
                }
            } else if ("POST".equals(method) && "/xperience-collections".equals(sub)) {
                byte[] body = readBody(in, contentLen);
                int folders = XperienceClient.saveCollectionsJson(app, new String(body, StandardCharsets.UTF_8));
                if (folders >= 0) {
                    emit("Uploaded Xperience collections (" + folders + " folders)");
                    sendJson(out, 200, "{\"ok\":true,\"note\":" + JSONObject.quote("Saved Xperience collections (" + folders + " folders). Press Done on your TV.") + "}");
                } else {
                    sendJson(out, 400, "{\"error\":\"Could not read Xperience collections or profile JSON\"}");
                }
            } else if ("POST".equals(method) && "/restore".equals(sub)) {
                byte[] body = readBody(in, contentLen);
                try {
                    String summary = Backup.restoreJson(app, new String(body, StandardCharsets.UTF_8));
                    emit(summary);
                    sendJson(out, 200, "{\"ok\":true,\"note\":" + JSONObject.quote(summary + ". Press Done on your TV.") + "}");
                } catch (Throwable t) {
                    String msg = t.getMessage();
                    if (msg == null || msg.trim().isEmpty()) msg = "Invalid backup file";
                    sendJson(out, 400, "{\"error\":" + JSONObject.quote(msg) + "}");
                }
            } else {
                sendText(out, 404, "text/plain", "Not found");
            }
        } catch (Throwable ignored) {
        } finally {
            synchronized (activeSockets) { activeSockets.remove(s); }
        }
    }

    /** Parses the HTTP request line and headers (Content-Length), rejecting oversize bodies or TLS ClientHello bytes. */
    static Head readHead(InputStream in) throws Exception {
        String reqLine = readLine(in);
        if (reqLine == null || reqLine.isEmpty()) return null;
        // Fast-fail if the client accidentally sent a TLS ClientHello (e.g. https:// typed manually).
        char first = reqLine.charAt(0);
        if (first < 0x20 || first > 0x7E) return null;
        String[] parts = reqLine.split(" ");
        if (parts.length < 2) return null;
        String method = parts[0];
        String target = parts[1];

        int contentLen = 0;
        boolean tooLarge = false;
        String line;
        while ((line = readLine(in)) != null && !line.isEmpty()) {
            int colon = line.indexOf(':');
            if (colon > 0 && "content-length".equalsIgnoreCase(line.substring(0, colon).trim())) {
                try {
                    long parsed = Long.parseLong(line.substring(colon + 1).trim());
                    if (parsed < 0 || parsed > (isRestore(target) ? MAX_RESTORE_BODY : MAX_BODY)) tooLarge = true;
                    else contentLen = (int) parsed;
                } catch (Throwable ignored) {}
            }
        }
        return new Head(method, target, contentLen, tooLarge);
    }

    /** "/<token>/restore", with or without a query. */
    static boolean isRestore(String target) {
        if (target == null) return false;
        int q = target.indexOf('?');
        return (q >= 0 ? target.substring(0, q) : target).endsWith("/restore");
    }

    private static void closeQuietly(Socket s) {
        if (s != null) try { s.close(); } catch (Throwable ignored) {}
    }

    private static String expiredPage() {
        return "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<title>Vesper Home Setup</title><style>"
                + "body{margin:0;background:#0b0f18;color:#f3f5fa;font-family:-apple-system,BlinkMacSystemFont,sans-serif;padding:40px 20px;text-align:center}"
                + ".card{max-width:420px;margin:0 auto;background:rgba(255,255,255,.05);border:1px solid rgba(255,255,255,.12);border-radius:16px;padding:24px}"
                + "h1{font-size:20px;margin:0 0 10px;color:#ffb36b}p{font-size:14px;color:#c9d1e0;line-height:1.5;margin:0}"
                + "</style></head><body><div class=card><h1>Setup link expired</h1>"
                + "<p>This setup link is from an earlier session. Open <b>Settings &rarr; Phone setup (QR)</b> on your TV and scan the new QR code.</p>"
                + "</div></body></html>";
    }

    /** Strips whitespace/newlines accidentally copied or typed inside a TMDB key/token. */
    static String cleanTmdbKey(String raw) {
        return raw == null ? "" : raw.replaceAll("\\s+", "");
    }

    /**
     * Normalizes a Live TV add-on URL: blank stays blank, auto-prepends https:// when scheme is omitted,
     * strips trailing slashes and /manifest.json, and returns null if the URL uses an unsupported scheme or contains spaces.
     */
    /** Returns only the host component of a URL (never path, query, or auth token). */
    static String extractHostOnly(String url) {
        if (url == null || url.trim().isEmpty()) return "";
        try {
            String h = new java.net.URL(url.trim()).getHost();
            return h == null ? "" : h;
        } catch (Throwable t) {
            return "";
        }
    }

    /** Returns a specific validation error when XperienceClient.Parser.normalizeBaseUrl rejects an input. */
    static String explainXperienceUrlError(String raw) {
        String v = raw == null ? "" : raw.trim();
        if (v.matches(".*\\s+.*")) return "Xperience URL rejected: contains spaces.";
        if (v.startsWith("http://")) return "Xperience URL rejected: plain http:// is not allowed (use https://).";
        if (v.contains("://") && !v.startsWith("https://") && !v.startsWith("stremio://")) {
            return "Xperience URL rejected: unsupported scheme (use https:// or stremio://).";
        }
        if (!v.contains(".")) return "Xperience URL rejected: missing a valid domain name.";
        return "Xperience URL rejected: must be a valid https:// address.";
    }

    static String normalizeLiveTvUrl(String raw) {
        if (raw == null) return "";
        String v = raw.trim().replaceAll("/+$", "");
        if (v.toLowerCase(Locale.ROOT).endsWith("/manifest.json")) {
            v = v.substring(0, v.length() - "/manifest.json".length()).replaceAll("/+$", "");
        }
        if (v.isEmpty()) return "";
        if (v.matches(".*\\s+.*")) return null;
        if (v.startsWith("https://")) return v.length() > 8 ? v : null;
        if (v.startsWith("http://")) return null;
        if (v.contains("://")) return null;
        if (!v.contains(".")) return null;
        return "https://" + v;
    }

    private void handleConfig(OutputStream out, String jsonText) throws Exception {
        JSONObject o = new JSONObject(jsonText);
        SharedPreferences prefs = U.prefs(app);
        SharedPreferences.Editor ed = prefs.edit();
        List<String> updated = new ArrayList<>();
        List<String> cleared = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        String extraNote = "";
        List<String> notes = new ArrayList<>();
        boolean tmdbSaved = false, playlistSaved = false, playlistFailed = false, guideSaved = false, xpSaved = false, traktSaved = false, spotifySaved = false;

        if (o.has("tmdb")) {
            String v = cleanTmdbKey(o.optString("tmdb", ""));
            if (!v.isEmpty()) {
                String fmtErr = validateTmdbKeyFormat(v);
                if (fmtErr != null) {
                    errors.add(fmtErr);
                } else {
                    int code = verifyTmdbKeyOnline(v);
                    if (code == 401 || code == 403) {
                        errors.add("TMDB rejected that key — double-check you copied your API Key cleanly.");
                    } else {
                        ed.putString("tmdb_key", v);
                        tmdbSaved = true;
                        updated.add(code == 200 ? "TMDB key (verified)" : "TMDB key");
                        if (code == 0) extraNote = " (couldn't reach TMDB right now to verify)";
                    }
                }
            }
        }
        String xpHostSaved = "";
        if (o.has("xperience_url")) {
            String raw = o.optString("xperience_url", "").trim();
            if (!raw.isEmpty()) {
                String norm = XperienceClient.Parser.normalizeBaseUrl(raw);
                if (norm == null) {
                    errors.add(explainXperienceUrlError(raw));
                } else {
                    ed.putString(U.P_XPERIENCE_URL, norm);
                    ed.putInt(U.P_XPERIENCE_REV, prefs.getInt(U.P_XPERIENCE_REV, 0) + 1);
                    XperienceClient.clearMemCache();
                    xpSaved = true;
                    xpHostSaved = extractHostOnly(norm);
                    updated.add(xpHostSaved.isEmpty() ? "Xperience URL" : "Xperience URL (" + xpHostSaved + ")");
                }
            }
        }
        if (o.has("trakt_client_id")) {
            String raw = o.optString("trakt_client_id", "").trim();
            if (!raw.isEmpty()) {
                if (raw.matches(".*\\s+.*") || raw.length() < 16) {
                    errors.add("Trakt Client ID looks invalid (no spaces, at least 16 characters).");
                } else {
                    ed.putString(U.P_TRAKT_CLIENT_ID, raw);
                    traktSaved = true;
                    updated.add("Trakt Client ID");
                }
            }
        }
        if (o.has("spotify_client_id")) {
            String raw = o.optString("spotify_client_id", "").trim();
            if (!raw.isEmpty()) {
                if (raw.matches(".*\\s+.*") || raw.length() < 16) {
                    errors.add("Spotify Client ID looks invalid (no spaces, at least 16 characters).");
                } else {
                    ed.putString(U.P_SPOTIFY_CLIENT_ID, raw);
                    spotifySaved = true;
                    updated.add("Spotify Client ID");
                }
            }
        }
        if (o.has("livetv")) {
            String raw = o.optString("livetv", "");
            String norm = normalizeLiveTvUrl(raw);
            if (norm == null) {
                errors.add("Live TV add-on URL must be a valid https:// address.");
            } else {
                String prev = prefs.getString(GuideActivity.P_SRC, "");
                if (!norm.equals(prev)) {
                    ed.putString(GuideActivity.P_SRC, norm);
                    if (norm.isEmpty()) cleared.add("Live TV URL");
                    else updated.add("Live TV URL");
                }
            }
        }
        // Your own playlist. Blank keeps the saved one (it's never sent back to the page); remove it on the TV.
        if (o.has("playlist")) {
            String raw = o.optString("playlist", "").trim();
            if (!raw.isEmpty()) {
                String norm = PlaylistParser.normalizeUrl(raw);
                if (norm == null || norm.isEmpty()) {
                    errors.add("The playlist link must be an http:// or https:// address.");
                    playlistFailed = true;
                } else {
                    try {
                        int n = Playlist.save(app, norm);
                        updated.add(String.format(Locale.getDefault(), "My playlist (%,d channels)", n));
                        playlistSaved = true;
                    } catch (Playlist.Failure f) {
                        // never contains the link
                        if (f.temporary) {
                            Playlist.saveUnchecked(app, norm);
                            updated.add("My playlist");
                            playlistSaved = true;
                            notes.add("The TV couldn't open the playlist right now (" + lowerFirst(f.getMessage())
                                    + "); it tries again when you open Live TV.");
                        } else {
                            errors.add("Playlist not saved: " + lowerFirst(f.getMessage()) + ".");
                            playlistFailed = true;
                        }
                    }
                }
            }
        }
        // "Use the playlist's own guide": drops just the separate guide link
        if (o.optBoolean("xmltv_clear", false) && !Playlist.guideUrl(app).isEmpty()) {
            Playlist.setGuideUrl(app, "");
            cleared.add("Guide link");
        }
        if (o.has("xmltv")) {
            String raw = o.optString("xmltv", "").trim();
            if (!raw.isEmpty()) {
                String norm = PlaylistParser.normalizeUrl(raw);
                if (norm == null || norm.isEmpty()) {
                    errors.add("The guide (XMLTV) link must be an http:// or https:// address.");
                } else if (playlistFailed) {
                    // it goes with the new playlist, not with the one that's still saved
                    errors.add("The guide link wasn't saved either, as it goes with the new playlist.");
                } else if (!Playlist.configured(app) && !playlistSaved) {
                    errors.add("Add a playlist link first; the guide link goes with it.");
                } else {
                    if (!norm.equals(Playlist.guideUrl(app))) Playlist.setGuideUrl(app, norm);
                    updated.add("Guide link");
                    guideSaved = true;
                }
            }
        }
        if (o.has("nextdns_id")) {
            String v = o.optString("nextdns_id", "").trim().toLowerCase(Locale.ROOT);
            if (v.isEmpty() || U.isValidNextDnsId(v)) {
                String prev = prefs.getString("nextdns_id", "");
                if (!v.equals(prev)) {
                    ed.putString("nextdns_id", v);
                    if (v.isEmpty()) cleared.add("NextDNS ID");
                    else updated.add("NextDNS ID");
                }
            } else {
                errors.add("NextDNS profile ID should be 4–16 letters/numbers.");
            }
        }
        Weather.GeoMatch weatherPick = null;
        boolean clearWeatherCity = false;
        if (o.has("weather_city")) {
            String v = o.optString("weather_city", "").trim();
            boolean wasManual = prefs.getBoolean("wx_manual", false);
            String prevCity = prefs.getString("wx_city", "");
            if (v.isEmpty()) {
                if (wasManual) clearWeatherCity = true;
            } else if (!wasManual || !v.equalsIgnoreCase(prevCity)) {
                try {
                    List<Weather.GeoMatch> matches = Weather.searchCity(v);
                    if (matches.isEmpty()) {
                        errors.add("Couldn't find weather city \"" + v + "\" — try City, Country (e.g. Ghent, Belgium or Austin, TX).");
                    } else {
                        weatherPick = matches.get(0);
                    }
                } catch (Throwable offline) {
                    errors.add("Couldn't reach Open-Meteo to look up that city right now.");
                }
            }
        }

        // Save all valid fields even if another field had an error.
        ed.apply();
        if (weatherPick != null) {
            Weather.saveManualCity(prefs, weatherPick);
            updated.add("Weather (" + weatherPick.label() + ")");
        } else if (clearWeatherCity) {
            Weather.clearManualCity(prefs);
            updated.add("Weather (Automatic)");
        }

        String summary = formatChangeSummary(updated, cleared);
        if (!summary.isEmpty()) emit(summary);
        int changeCount = updated.size() + cleared.size();

        String plNotes = TextUtils.join(" ", notes);
        if (!errors.isEmpty() && changeCount == 0) {
            JSONObject resp = playlistState(new JSONObject()
                    .put("ok", false)
                    .put("saved", 0)
                    .put("tmdb_saved", tmdbSaved)
                    .put("pl_saved", playlistSaved)
                    .put("xmltv_saved", guideSaved)
                    .put("error", TextUtils.join(" ", errors)));
            sendJson(out, 400, resp.toString());
            return;
        }

        JSONObject resp = playlistState(new JSONObject()
                .put("ok", true)
                .put("saved", changeCount)
                .put("tmdb_saved", tmdbSaved)
                .put("xp_saved", xpSaved)
                .put("xp_host", xpHostSaved)
                .put("trakt_saved", traktSaved)
                .put("spotify_saved", spotifySaved)
                .put("pl_saved", playlistSaved)
                .put("xmltv_saved", guideSaved));
        if (!errors.isEmpty()) {
            // some fields saved, some not: one calm note instead of a red error that hides what did save
            resp.put("partial", true);
            resp.put("warn", summary + extraNote + ". " + TextUtils.join(" ", errors)
                    + (plNotes.isEmpty() ? "" : " " + plNotes));
        } else if (!summary.isEmpty()) {
            resp.put("note", summary + extraNote + "!" + (plNotes.isEmpty() ? "" : " " + plNotes)
                    + " Press Done on your TV, or customize app icons below.");
        } else {
            resp.put("note", "No changes to save. Press Done on your TV, or customize app icons below.");
        }
        sendJson(out, 200, resp.toString());
    }

    /** What the page shows about the playlist after a save: whether one and a guide link are set, and its size. */
    private JSONObject playlistState(JSONObject o) throws org.json.JSONException {
        return o.put("pl_set", Playlist.configured(app))
                .put("pl_label", Playlist.label(app))
                .put("xmltv_set", !Playlist.guideUrl(app).isEmpty());
    }

    /** "That link isn't…" -> "that link isn't…", for a reason that follows a colon. */
    private static String lowerFirst(String s) {
        if (s == null || s.length() < 2 || !Character.isUpperCase(s.charAt(0)) || Character.isUpperCase(s.charAt(1))) return s;
        return Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    static String formatChangeSummary(List<String> saved, List<String> cleared) {
        StringBuilder sb = new StringBuilder();
        if (saved != null && !saved.isEmpty()) {
            sb.append("Saved ");
            for (int i = 0; i < saved.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(saved.get(i));
            }
        }
        if (cleared != null && !cleared.isEmpty()) {
            if (sb.length() > 0) sb.append("; cleared ");
            else sb.append("Cleared ");
            for (int i = 0; i < cleared.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(cleared.get(i));
            }
        }
        return sb.toString();
    }

    /** Accepts both TMDB's short 32-char v3 API Key and its long JWT v4 Read Access Token. */
    static String validateTmdbKeyFormat(String key) {
        if (key == null) return "TMDB key is empty.";
        String k = key.trim();
        if (k.startsWith("eyJ")) {
            if (k.length() >= 60 && k.matches("[a-zA-Z0-9_.-]+") && k.indexOf('.') > 0) return null;
            return "That TMDB Read Access Token looks incomplete — make sure you copied the whole thing.";
        }
        if (k.length() >= 16 && k.length() <= 64 && k.matches("[a-zA-Z0-9]+")) return null;
        return "That doesn't look like a TMDB API Key or Read Access Token.";
    }

    /** Returns HTTP status (200 = valid, 401/403 = rejected), or 0 if offline/timeout. */
    static int verifyTmdbKeyOnline(String key) {
        HttpURLConnection conn = null;
        try {
            boolean bearer = key.startsWith("eyJ");
            URL u = new URL(bearer ? "https://api.themoviedb.org/3/configuration"
                    : "https://api.themoviedb.org/3/configuration?api_key=" + URLEncoder.encode(key, "UTF-8"));
            conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setRequestMethod("GET");
            if (bearer) conn.setRequestProperty("Authorization", "Bearer " + key);
            return conn.getResponseCode();
        } catch (Throwable offline) {
            return 0;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private String buildAppsJson() {
        List<Apps.App> all = Apps.load(app);
        List<String> dock = Apps.dockPkgs(app, all);
        Set<String> dockSet = new HashSet<>(dock);
        Map<String, Apps.App> byPkg = new HashMap<>();
        for (Apps.App a : all) byPkg.put(a.pkg, a);

        List<Apps.App> ordered = new ArrayList<>();
        for (String p : dock) {
            Apps.App a = byPkg.get(p);
            if (a != null) ordered.add(a);
        }
        for (Apps.App a : all) if (!dockSet.contains(a.pkg)) ordered.add(a);

        JSONArray arr = new JSONArray();
        // Built-in Vesper dock/header buttons first so monochrome icon setups can theme them too
        String[][] tiles = {
                {Apps.ICON_LIVETV, "Live TV"},
                {Apps.ICON_ALLAPPS, "All apps"},
                {Apps.ICON_SETTINGS, "Settings"}
        };
        for (String[] t : tiles) {
            try {
                JSONObject obj = new JSONObject();
                obj.put("pkg", t[0]);
                obj.put("label", t[1]);
                obj.put("badge", "Vesper");
                obj.put("custom", Apps.hasCustomIcon(app, t[0]));
                arr.put(obj);
            } catch (Throwable ignored) {}
        }
        for (Apps.App a : ordered) {
            try {
                JSONObject obj = new JSONObject();
                obj.put("pkg", a.pkg);
                obj.put("label", a.label);
                if (dockSet.contains(a.pkg)) obj.put("badge", "Dock");
                obj.put("custom", Apps.hasCustomIcon(app, a.pkg));
                arr.put(obj);
            } catch (Throwable ignored) {}
        }
        return arr.toString();
    }

    private String appLabel(String pkg) {
        if (Apps.ICON_LIVETV.equals(pkg)) return "Live TV";
        if (Apps.ICON_ALLAPPS.equals(pkg)) return "All apps";
        if (Apps.ICON_SETTINGS.equals(pkg)) return "Settings";
        try {
            CharSequence l = app.getPackageManager().getApplicationLabel(app.getPackageManager().getApplicationInfo(pkg, 0));
            if (l != null && l.length() > 0) return l.toString();
        } catch (Throwable ignored) {}
        return pkg;
    }

    private void handleSpotifyStart(OutputStream out) throws Exception {
        SpotifyClient.PendingAuth p = spotifyPending;
        if (p == null || p.used || System.currentTimeMillis() > p.expiresAtMs) {
            sendText(out, 410, "text/html; charset=utf-8",
                    spotifyResultPage("Sign-in link expired", "Open Spotify sign-in again on your TV to get a fresh QR code.", true));
            return;
        }
        String cid = SpotifyClient.clientId(app);
        String authUrl = SpotifyClient.Logic.buildAuthorizeUrl(
                cid, SpotifyClient.REDIRECT_URI, p.challenge, p.state, SpotifyClient.SCOPES);
        if (authUrl.isEmpty()) {
            sendText(out, 500, "text/html; charset=utf-8",
                    spotifyResultPage("Configuration error", "Spotify Client ID is missing on the TV.", true));
            return;
        }
        final SpotifyAuthListener cb = spotifyAuthListener;
        if (cb != null) U.MAIN.post(() -> cb.onStatus("Approve Spotify access on your phone\u2026"));
        byte[] hdr = ("HTTP/1.1 302 Found\r\n"
                + "Location: " + authUrl + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Content-Length: 0\r\n"
                + "Connection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        out.write(hdr);
        out.flush();
    }

    private void handleSpotifyCallback(OutputStream out, String query) throws Exception {
        final SpotifyClient.PendingAuth p = spotifyPending;
        final SpotifyAuthListener cb = spotifyAuthListener;
        String recvState = queryParam(query, "state");
        String oauthErr = queryParam(query, "error");
        final String code = queryParam(query, "code");

        if (p == null || !SpotifyClient.Logic.validateCallbackState(
                recvState, p.state, System.currentTimeMillis(), p.expiresAtMs, p.used)) {
            sendText(out, 400, "text/html; charset=utf-8",
                    spotifyResultPage("Invalid or expired sign-in", "Please close this tab and start Spotify sign-in again on your TV.", true));
            if (cb != null) U.MAIN.post(() -> cb.onComplete(false, "", "Sign-in session expired or state mismatch."));
            return;
        }
        p.used = true;
        if (!oauthErr.isEmpty()) {
            String msg = "access_denied".equals(oauthErr) ? "Sign-in was cancelled on Spotify." : ("Spotify returned: " + oauthErr);
            sendText(out, 200, "text/html; charset=utf-8", spotifyResultPage("Sign-in cancelled", msg, true));
            if (cb != null) U.MAIN.post(() -> cb.onComplete(false, "", msg));
            return;
        }
        if (code.isEmpty()) {
            sendText(out, 400, "text/html; charset=utf-8",
                    spotifyResultPage("Missing code", "Spotify did not return an authorization code.", true));
            if (cb != null) U.MAIN.post(() -> cb.onComplete(false, "", "Missing authorization code from Spotify."));
            return;
        }
        sendText(out, 200, "text/html; charset=utf-8",
                spotifyResultPage("Almost done!", "Finishing Spotify sign-in on your TV. You can close this tab now.", false));
        if (cb != null) U.MAIN.post(() -> cb.onStatus("Completing sign-in on your TV\u2026"));
        U.IO.execute(() -> {
            final SpotifyClient.AuthOutcome res = SpotifyClient.exchangeAuthCode(app, code, p.verifier);
            if (cb != null) U.MAIN.post(() -> cb.onComplete(res.ok, res.displayName, res.error));
        });
    }

    private static String spotifyResultPage(String heading, String body, boolean isError) {
        return "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<title>Vesper OS \u2014 Spotify</title><style>"
                + "body{margin:0;min-height:100vh;display:grid;place-items:center;background:#07090f;color:#eef2ff;"
                + "font-family:-apple-system,BlinkMacSystemFont,sans-serif;padding:24px}"
                + ".card{max-width:420px;width:100%;background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.14);"
                + "border-radius:18px;padding:24px;box-sizing:border-box}"
                + "h1{margin:0 0 10px;font-size:18px;color:" + (isError ? "#ff8a80" : "#8be29b") + "}"
                + "p{margin:0;font-size:14px;line-height:1.5;color:rgba(238,242,255,.82)}"
                + "</style></head><body><div class=card><h1>" + escHtml(heading) + "</h1><p>" + escHtml(body) + "</p></div></body></html>";
    }

    private void emit(final String msg) {
        if (listener != null) U.MAIN.post(() -> listener.onEvent(msg));
    }

    private void emitStatus(final String status) {
        if (listener != null) U.MAIN.post(() -> listener.onStatus(status));
    }

    static String maskSecret(String s) {
        if (s == null || s.trim().isEmpty()) return "";
        String t = s.trim();
        if (t.length() <= 4) return "••••";
        return "Saved (…" + t.substring(t.length() - 4) + ")";
    }

    static String queryParam(String query, String key) {
        if (query == null || query.isEmpty()) return "";
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            if (key.equals(pair.substring(0, eq))) {
                try { return URLDecoder.decode(pair.substring(eq + 1), "UTF-8"); } catch (Throwable e) { return pair.substring(eq + 1); }
            }
        }
        return "";
    }

    static String escHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    private String buildPage() {
        SharedPreferences p = U.prefs(app);
        String tmdbHint = maskSecret(p.getString("tmdb_key", ""));
        String xpHost = extractHostOnly(p.getString(U.P_XPERIENCE_URL, ""));
        boolean xpSet = !xpHost.isEmpty();
        boolean traktSet = !p.getString(U.P_TRAKT_CLIENT_ID, "").trim().isEmpty();
        boolean spotifySet = !p.getString(U.P_SPOTIFY_CLIENT_ID, "").trim().isEmpty();
        int xpFolders = 0;
        for (XperienceClient.Collection c : XperienceClient.loadBundle(app).collections) xpFolders += c.folders.size();
        String liveTv = escHtml(p.getString(GuideActivity.P_SRC, ""));
        String nextId = escHtml(p.getString("nextdns_id", ""));
        String weatherCity = p.getBoolean("wx_manual", false) ? escHtml(p.getString("wx_city", "")) : "";
        // Playlist and guide links often hold a login: never put them back into the page, only say they're saved.
        boolean plSet = Playlist.configured(app), guideSet = !Playlist.guideUrl(app).isEmpty();
        String plLabel = Playlist.label(app);
        String plHint = plSet ? "Paste a new link to replace" : "http://\u2026 or https://\u2026/playlist.m3u";
        String guideHint = guideSet ? "Paste a new link to replace" : plSet ? ".xml or .xml.gz" : "Add a playlist first";
        boolean advOpen = !liveTv.isEmpty() || !nextId.isEmpty() || plSet;
        String base = "/" + token;
        return "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<title>Vesper Home Setup</title><style>"
                + "body{margin:0;background:#0b0f18;color:#f3f5fa;font-family:-apple-system,BlinkMacSystemFont,sans-serif;padding:20px 16px 48px}"
                + ".wrap{max-width:520px;margin:0 auto}"
                + "h1{font-size:22px;margin:0 0 4px}p.sub{color:#9ca5b8;font-size:14px;margin:0 0 20px}"
                + ".card{background:rgba(255,255,255,.05);border:1px solid rgba(255,255,255,.12);border-radius:16px;padding:16px;margin-bottom:16px}"
                + "h2{font-size:13px;letter-spacing:.1em;text-transform:uppercase;color:#ffb36b;margin:0 0 12px}"
                + "label{display:block;font-size:13px;color:#c9d1e0;margin:12px 0 4px}"
                + ".hint{font-size:12px;color:#8e98ad;margin:4px 0 0;line-height:1.45}"
                + "input[type=text]{width:100%;box-sizing:border-box;padding:11px 12px;border-radius:10px;border:1px solid rgba(255,255,255,.18);background:#121826;color:#fff;font-size:15px}"
                + "a{color:#ffb36b;text-decoration:none}"
                + "details{margin-top:10px;border-radius:10px;background:rgba(255,255,255,.03);border:1px solid rgba(255,255,255,.08);padding:8px 12px}"
                + "summary{font-size:12.5px;color:#c9d1e0;cursor:pointer;font-weight:600;list-style:none}"
                + "summary::-webkit-details-marker{display:none}"
                + "summary::before{content:'▸ ';color:#ffb36b}details[open]>summary::before{content:'▾ '}"
                + "ol.steps{margin:8px 0 2px;padding-left:18px;font-size:12.5px;color:#b4bdd0;line-height:1.55}"
                + "ol.steps li{margin-bottom:3px}"
                + "button{background:#ffb36b;color:#111520;border:0;border-radius:10px;padding:11px 16px;font-weight:700;font-size:14px;cursor:pointer}"
                + "button.ghost{background:rgba(255,255,255,.1);color:#eef2fa;font-weight:600;padding:7px 11px;font-size:12px}"
                + ".msg{margin-top:10px;font-size:13px;color:#8be29b;min-height:18px;line-height:1.4}.err{color:#ff8686}"
                + ".msg.warn{color:#ffcf8a;background:rgba(255,179,107,.10);border:1px solid rgba(255,179,107,.28);border-radius:10px;padding:10px 12px}"
                + ".ok{display:inline-block;font-size:11px;font-weight:700;padding:2px 7px;border-radius:6px;background:rgba(139,226,155,.16);color:#8be29b;margin-left:8px;vertical-align:1px}"
                + "input:disabled{opacity:.5;border-style:dashed}"
                + ".rmsg{font-size:12px;color:#8be29b;margin-top:2px;line-height:1.35}.rmsg.err{color:#ff8686}"
                + ".app{display:flex;align-items:center;gap:12px;padding:9px 0;border-top:1px solid rgba(255,255,255,.08)}"
                + ".app:first-child{border-top:0}.app img{width:42px;height:42px;border-radius:10px;background:#161c2a;object-fit:contain}"
                + ".meta{flex:1;min-width:0}.name{font-size:14px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}"
                + ".badge{display:inline-block;font-size:10px;padding:2px 6px;border-radius:6px;background:rgba(255,179,107,.2);color:#ffb36b;margin-left:6px;vertical-align:middle}"
                + ".acts{display:flex;gap:6px;align-items:center}.filebtn{position:relative;overflow:hidden}"
                + ".filebtn input{position:absolute;inset:0;opacity:0;cursor:pointer}"
                + "</style></head><body><div class=wrap>"
                + "<h1>Vesper Home</h1><p class=sub>Local Wi-Fi setup — stays on your home network.</p>"
                + "<div class=card><h2>Setup</h2>"
                + "<label style='margin-top:0'>TMDB API Key · <a href='https://www.themoviedb.org/settings/api' target=_blank>Get free key</a></label>"
                + "<input id=tmdb type=text autocomplete=off autocapitalize=none autocorrect=off spellcheck=false placeholder='" + escHtml(tmdbHint.isEmpty() ? "Paste your TMDB API Key" : tmdbHint + " — paste new to replace") + "'>"
                + "<details><summary>How do I get a free key? (2 min)</summary>"
                + "<ol class=steps>"
                + "<li>Tap <a href='https://www.themoviedb.org/settings/api' target=_blank>Get free key</a> above, create a free TMDB account, and confirm your email.</li>"
                + "<li>Open <b>Settings &rarr; API &rarr; Create &rarr; Developer</b> and accept the terms.</li>"
                + "<li>Fill in the short form (for the app details, something like \"Personal TV home screen\") and submit.</li>"
                + "<li>Copy the <b>API Key</b> (Read Access Token works too) and paste it above.</li>"
                + "</ol></details>"
                + "<label>Weather city (optional — leave blank for automatic)</label>"
                + "<input id=wcity type=text autocomplete=off autocorrect=off spellcheck=false value='" + weatherCity + "' placeholder='e.g. Ghent, Belgium or Austin, TX'>"
                + "<label>Xperience add-on URL (optional — /manifest.json auto-stripped)<span id=xpb class=ok" + (xpSet ? "" : " style='display:none'") + ">"
                + escHtml(xpSet ? "Saved: " + xpHost : "") + "</span></label>"
                + "<input id=xpurl type=text autocomplete=off autocapitalize=none autocorrect=off spellcheck=false placeholder='" + escHtml(xpSet ? "Paste a new link to replace" : "https://…/manifest.json") + "'>"
                + "<div style='margin-top:8px;display:flex;align-items:center;gap:10px;flex-wrap:wrap'>"
                + "<button type=button class='ghost filebtn'>Upload Xperience JSON<input id=xpfile type=file accept='.json,application/json' onchange='uploadXp(this.files[0]);this.value=\"\"'></button>"
                + "<span id=xpst class=hint style='margin:0'>" + (xpFolders > 0 ? "\u2713 " + xpFolders + " folders loaded" : "collections.json or profile.json") + "</span></div>"
                + "<div id=xpmsg class=msg style='min-height:0'></div>"
                + "<label>Trakt Client ID (optional — global, no secret needed)<span id=tkb class=ok" + (traktSet ? "" : " style='display:none'") + ">Saved</span></label>"
                + "<input id=traktid type=text autocomplete=off autocapitalize=none autocorrect=off spellcheck=false placeholder='" + escHtml(traktSet ? "Paste a new Client ID to replace" : "Paste your Trakt Client ID") + "'>"
                + "<label>Spotify Client ID (optional — global, PKCE public client)<span id=spb class=ok" + (spotifySet ? "" : " style='display:none'") + ">Saved</span></label>"
                + "<input id=spotifyid type=text autocomplete=off autocapitalize=none autocorrect=off spellcheck=false placeholder='" + escHtml(spotifySet ? "Paste a new Client ID to replace" : "Paste your Spotify Client ID") + "'>"
                + "<details" + (advOpen ? " open" : "") + " style='margin-top:14px'><summary>Advanced (Live TV &amp; NextDNS)</summary>"
                + "<label>Live TV add-on URL (optional)</label>"
                + "<input id=livetv type=text autocomplete=off autocapitalize=none autocorrect=off spellcheck=false value='" + liveTv + "' placeholder='your-worker.workers.dev'>"
                + "<div class=hint>Only needed if you self-host the Live TV Cloudflare add-on (<a href='https://github.com/KC900/vesper-home#live-tv-optional' target=_blank>setup guide</a>). The built-in TV guide works without this.</div>"
                + "<label>My playlist (M3U / M3U8 link)<span id=plb class=ok" + (plSet ? "" : " style='display:none'") + ">"
                + escHtml(plSet ? "\u2713 Saved" + (plLabel.isEmpty() ? "" : " \u00b7 " + plLabel) : "") + "</span></label>"
                + "<input id=pl type=text autocomplete=off autocapitalize=none autocorrect=off spellcheck=false placeholder='" + escHtml(plHint) + "'>"
                + "<div class=hint>Its channels show up in Live TV next to the free ones. The link stays on this TV and isn't shown again, "
                + "as it often holds your login. Vesper comes with no lists.</div>"
                + "<label>Guide (XMLTV) link<span id=xb class=ok" + (guideSet ? "" : " style='display:none'") + ">\u2713 Saved</span></label>"
                + "<input id=xmltv type=text autocomplete=off autocapitalize=none autocorrect=off spellcheck=false placeholder='" + escHtml(guideHint) + "'"
                + (plSet ? "" : " disabled") + ">"
                + "<div class=hint>Optional. Without it, the guide named inside your playlist is used.</div>"
                + "<div id=xcw style='margin-top:8px" + (guideSet ? "" : ";display:none") + "'>"
                + "<button class=ghost type=button onclick='clearGuide()'>Use the playlist\u2019s own guide</button></div>"
                + "<label>NextDNS Profile ID (optional)</label>"
                + "<input id=ndid type=text autocomplete=off autocapitalize=none autocorrect=off spellcheck=false value='" + nextId + "' placeholder='6-character ID'>"
                + "<div class=hint>Find your ID at <a href='https://my.nextdns.io' target=_blank>my.nextdns.io</a>, then switch on <b>Ad &amp; tracker blocking</b> in TV Settings &rarr; Device &amp; storage (requires Network debugging; not available on Google TV).</div>"
                + "</details>"
                + "<div style='margin-top:14px'><button id=savebtn onclick='saveCfg()'>Save settings</button></div>"
                + "<div id=cmsg class=msg></div></div>"
                + "<div class=card><h2>Profiles &amp; Photos</h2>"
                + "<p class=sub style='margin-bottom:10px'>Rename profiles or upload a circular avatar photo from your phone. Photos stay locally on your TV.</p>"
                + "<div id=profs>Loading profiles\u2026</div></div>"
                + "<div class=card><h2>Backup &amp; Restore</h2>"
                + "<p class=sub style='margin-bottom:10px'>Save all settings, profiles, watchlists, Live TV favourites and profile photos to one file on your phone. Your TMDB key, NextDNS key and private playlist links are left out unless you tick the box below.</p>"
                + "<label style='display:flex;align-items:center;gap:8px;margin:0 0 12px;color:#e5e7eb;font-size:13px'>"
                + "<input id=bksec type=checkbox style='width:auto;margin:0'>Include TMDB key, NextDNS key &amp; private links</label>"
                + "<div style='display:flex;gap:10px;flex-wrap:wrap'>"
                + "<button type=button onclick='downloadBackup()'>Download backup</button>"
                // this.value="": after Cancel (or an error) the same file can be picked again; otherwise no onchange.
                + "<button type=button class='ghost filebtn'>Restore from file<input id=rstfile type=file accept='.json,application/json' onchange='restoreBackup(this.files[0]);this.value=\"\"'></button>"
                + "</div><div id=bkmsg class=msg></div></div>"
                + "<div class=card><h2>Custom App Icons</h2>"
                + "<p class=sub style='margin-bottom:10px'>Pick any PNG, JPG, or WebP from your phone. Square images look best (max 5 MB). Your Cinema Dock apps are listed first.</p>"
                + "<div id=apps>Loading apps…</div></div>"
                + "</div><script>"
                + "const B='" + base + "';"
                + "let plSet=" + plSet + ";"
                + "function plState(d){if(d.pl_set===undefined)return;plSet=d.pl_set;"
                + "plb.textContent=d.pl_set?'\u2713 Saved'+(d.pl_label?' \u00b7 '+d.pl_label:''):'';plb.style.display=d.pl_set?'':'none';"
                + "pl.placeholder=d.pl_set?'Paste a new link to replace':'http://\u2026 or https://\u2026/playlist.m3u';"
                + "xb.style.display=d.xmltv_set?'':'none';xcw.style.display=d.xmltv_set?'':'none';guideField();"
                + "if(d.xmltv_set)xmltv.placeholder='Paste a new link to replace';}"
                // the guide link goes with a playlist: usable once one is saved or being pasted
                + "function guideField(){xmltv.disabled=!plSet&&!pl.value.trim();"
                + "if(xb.style.display==='none')xmltv.placeholder=xmltv.disabled?'Add a playlist first':'.xml or .xml.gz';}"
                + "async function clearGuide(){const m=document.getElementById('cmsg');m.className='msg';m.textContent='Saving\u2026';"
                + "try{const r=await fetch(B+'/config',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({xmltv_clear:true})});"
                + "const d=await r.json();plState(d);if(!r.ok){m.className='msg err';m.textContent=d.error||'Failed';return;}"
                + "m.textContent='Now using the guide named inside your playlist. Press Done on your TV.';}"
                + "catch(e){m.className='msg err';m.textContent='Could not reach TV';}}"
                + "async function saveCfg(){"
                + "const m=document.getElementById('cmsg'),btn=document.getElementById('savebtn');"
                + "if(btn.disabled)return;btn.disabled=true;btn.style.opacity='.6';"
                + "m.className='msg';m.textContent='Saving…';"
                + "const body={tmdb:tmdb.value,weather_city:wcity.value,xperience_url:xpurl.value,trakt_client_id:traktid.value,spotify_client_id:spotifyid.value,livetv:livetv.value,playlist:pl.value,xmltv:xmltv.value,nextdns_id:ndid.value};"
                + "if(pl.value.trim())m.textContent='Checking your playlist on the TV\u2026';"
                + "try{const r=await fetch(B+'/config',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)});"
                + "const d=await r.json();if(d.tmdb_saved)tmdb.value='';if(d.xp_saved){xpurl.value='';if(d.xp_host){xpb.textContent='Saved: '+d.xp_host;xpb.style.display='';xpurl.placeholder='Paste a new link to replace';}}"
                + "if(d.trakt_saved){traktid.value='';tkb.style.display='';traktid.placeholder='Paste a new Client ID to replace';}"
                + "if(d.spotify_saved){spotifyid.value='';spb.style.display='';spotifyid.placeholder='Paste a new Client ID to replace';}"
                + "if(d.pl_saved)pl.value='';if(d.xmltv_saved)xmltv.value='';plState(d);"
                + "if(!r.ok){m.className='msg err';m.textContent=d.error||'Failed';return;}"
                + "if(d.partial){m.className='msg warn';m.textContent=d.warn;return;}"
                + "m.textContent=d.note||'Saved! Press Done on your TV.';}catch(e){m.className='msg err';m.textContent='Could not reach TV';}"
                + "finally{btn.disabled=false;btn.style.opacity='';}}"
                + "async function loadApps(){"
                + "const box=document.getElementById('apps');try{const list=await (await fetch(B+'/apps')).json();box.innerHTML='';"
                + "list.forEach(a=>{const row=document.createElement('div');row.className='app';"
                + "const img=document.createElement('img');img.loading='lazy';img.src=B+'/icon?pkg='+encodeURIComponent(a.pkg)+'&t='+Date.now();"
                + "const meta=document.createElement('div');meta.className='meta';"
                + "const nm=document.createElement('div');nm.className='name';nm.textContent=a.label;"
                + "if(a.badge){const b=document.createElement('span');b.className='badge';b.textContent=a.badge;nm.appendChild(b);}"
                + "const rmsg=document.createElement('div');rmsg.className='rmsg';"
                + "meta.appendChild(nm);meta.appendChild(rmsg);"
                + "const acts=document.createElement('div');acts.className='acts';"
                + "const up=document.createElement('button');up.className='ghost filebtn';up.textContent='Change';"
                + "const inp=document.createElement('input');inp.type='file';inp.accept='image/png,image/jpeg,image/webp';"
                + "inp.onchange=()=>uploadIcon(a.pkg,a.label,inp.files[0],img,rst,rmsg);up.appendChild(inp);acts.appendChild(up);"
                + "const rst=document.createElement('button');rst.className='ghost';rst.textContent='Reset';rst.style.display=a.custom?'':'none';"
                + "rst.onclick=()=>resetIcon(a.pkg,a.label,img,rst,rmsg);acts.appendChild(rst);"
                + "row.appendChild(img);row.appendChild(meta);row.appendChild(acts);box.appendChild(row);});}catch(e){box.textContent='Could not load apps.';}}"
                + "async function uploadIcon(pkg,label,file,img,rst,rmsg){if(!file)return;"
                + "rmsg.className='rmsg';rmsg.textContent='Uploading…';"
                + "try{const r=await fetch(B+'/icon?pkg='+encodeURIComponent(pkg),{method:'POST',body:file});"
                + "const d=await r.json();if(!r.ok){rmsg.className='rmsg err';rmsg.textContent=d.error||'Upload failed';return;}"
                + "img.src=B+'/icon?pkg='+encodeURIComponent(pkg)+'&t='+Date.now();rst.style.display='';rmsg.textContent='Updated!';}"
                + "catch(e){rmsg.className='rmsg err';rmsg.textContent='Upload failed';}}"
                + "async function resetIcon(pkg,label,img,rst,rmsg){"
                + "rmsg.className='rmsg';rmsg.textContent='Resetting…';"
                + "try{const r=await fetch(B+'/reset-icon?pkg='+encodeURIComponent(pkg),{method:'POST'});"
                + "if(r.ok){img.src=B+'/icon?pkg='+encodeURIComponent(pkg)+'&t='+Date.now();rst.style.display='none';rmsg.textContent='Restored default';}}"
                + "catch(e){rmsg.className='rmsg err';rmsg.textContent='Reset failed';}}"
                + "async function loadProfiles(){"
                + "const box=document.getElementById('profs');try{const list=await (await fetch(B+'/profiles')).json();box.innerHTML='';"
                + "if(!list.length){box.textContent='Profiles are off on this TV. Add one on the TV under Settings \u2192 Profiles, then rename it or give it a photo here.';return;}"
                + "list.forEach(p=>{const row=document.createElement('div');row.className='app';"
                + "const av=document.createElement('div');av.style.cssText='width:42px;height:42px;border-radius:50%;overflow:hidden;display:flex;align-items:center;justify-content:center;font-weight:700;color:#fff;flex-shrink:0;background:'+p.color;"
                + "const renderAv=(hasPh)=>{av.innerHTML='';if(hasPh){const im=document.createElement('img');im.src=B+'/profile-photo?id='+encodeURIComponent(p.id)+'&t='+Date.now();im.style.cssText='width:42px;height:42px;border-radius:50%;object-fit:cover';av.appendChild(im);}else{av.textContent=p.initial;}};"
                + "renderAv(p.hasPhoto);"
                + "const meta=document.createElement('div');meta.className='meta';"
                + "const nm=document.createElement('div');nm.className='name';nm.textContent=p.name;"
                + "const rmsg=document.createElement('div');rmsg.className='rmsg';"
                + "meta.appendChild(nm);meta.appendChild(rmsg);"
                + "const acts=document.createElement('div');acts.className='acts';"
                + "const ren=document.createElement('button');ren.className='ghost';ren.textContent='Rename';"
                + "ren.onclick=async()=>{const n=prompt('Profile name',p.name);if(!n||!n.trim())return;"
                + "rmsg.className='rmsg';rmsg.textContent='Saving\u2026';"
                + "try{const r=await fetch(B+'/profile-rename?id='+encodeURIComponent(p.id),{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({name:n.trim()})});"
                + "const d=await r.json();if(!r.ok){rmsg.className='rmsg err';rmsg.textContent=d.error||'Failed';return;}"
                + "p.name=d.name;nm.textContent=d.name;p.initial=d.name[0].toUpperCase();if(!p.hasPhoto)renderAv(false);rmsg.textContent='Renamed!';}"
                + "catch(e){rmsg.className='rmsg err';rmsg.textContent='Failed';}};acts.appendChild(ren);"
                + "const up=document.createElement('button');up.className='ghost filebtn';up.textContent='Photo';"
                + "const inp=document.createElement('input');inp.type='file';inp.accept='image/png,image/jpeg,image/webp';"
                + "inp.onchange=()=>uploadProfilePhoto(p,inp.files[0],renderAv,clr,rmsg);up.appendChild(inp);acts.appendChild(up);"
                + "const clr=document.createElement('button');clr.className='ghost';clr.textContent='Remove';clr.style.display=p.hasPhoto?'':'none';"
                + "clr.onclick=async()=>{rmsg.className='rmsg';rmsg.textContent='Removing\u2026';"
                + "try{const r=await fetch(B+'/profile-photo-clear?id='+encodeURIComponent(p.id),{method:'POST'});"
                + "if(r.ok){p.hasPhoto=false;renderAv(false);clr.style.display='none';rmsg.textContent='Removed photo';}}"
                + "catch(e){rmsg.className='rmsg err';rmsg.textContent='Failed';}};acts.appendChild(clr);"
                + "row.appendChild(av);row.appendChild(meta);row.appendChild(acts);box.appendChild(row);});}catch(e){box.textContent='Could not load profiles.';}}"
                + "async function uploadProfilePhoto(p,file,renderAv,clr,rmsg){if(!file)return;"
                + "rmsg.className='rmsg';rmsg.textContent='Preparing photo\u2026';"
                + "try{const bmp=await createImageBitmap(file);const s=Math.min(bmp.width,bmp.height);"
                + "const cv=document.createElement('canvas');cv.width=512;cv.height=512;const g=cv.getContext('2d');"
                + "g.imageSmoothingEnabled=true;g.imageSmoothingQuality='high';"
                + "g.drawImage(bmp,(bmp.width-s)/2,(bmp.height-s)/2,s,s,0,0,512,512);"
                + "const blob=await new Promise(res=>cv.toBlob(res,'image/jpeg',0.92));"
                + "rmsg.textContent='Uploading\u2026';"
                + "const r=await fetch(B+'/profile-photo?id='+encodeURIComponent(p.id),{method:'POST',body:blob||file});"
                + "const d=await r.json();if(!r.ok){rmsg.className='rmsg err';rmsg.textContent=d.error||'Upload failed';return;}"
                + "p.hasPhoto=true;renderAv(true);clr.style.display='';rmsg.textContent='Updated!';}"
                + "catch(e){try{const r=await fetch(B+'/profile-photo?id='+encodeURIComponent(p.id),{method:'POST',body:file});"
                + "const d=await r.json();if(!r.ok){rmsg.className='rmsg err';rmsg.textContent=d.error||'Upload failed';return;}"
                + "p.hasPhoto=true;renderAv(true);clr.style.display='';rmsg.textContent='Updated!';}catch(e2){rmsg.className='rmsg err';rmsg.textContent='Upload failed';}}}"
                + "function downloadBackup(){const s=document.getElementById('bksec').checked?'1':'0';"
                + "const m=document.getElementById('bkmsg');m.className='msg';m.textContent='Downloading backup\u2026';"
                + "window.location.href=B+'/backup?secrets='+s;setTimeout(()=>{m.textContent='Backup downloaded!';},700);}"
                + "async function restoreBackup(file){if(!file)return;const m=document.getElementById('bkmsg');"
                + "if(!confirm('Restore settings and profiles from this backup file?'))return;"
                + "m.className='msg';m.textContent='Restoring\u2026';"
                + "try{const txt=await file.text();"
                + "const r=await fetch(B+'/restore',{method:'POST',headers:{'Content-Type':'application/json'},body:txt});"
                + "const d=await r.json();if(!r.ok){m.className='msg err';m.textContent=d.error||'Restore failed';return;}"
                + "m.textContent=d.note||'Restored! Press Done on your TV.';loadProfiles();}"
                + "catch(e){m.className='msg err';m.textContent='Could not restore backup';}}"
                + "async function uploadXp(file){if(!file)return;const m=document.getElementById('xpmsg');m.className='msg';m.textContent='Uploading Xperience JSON\u2026';"
                + "try{const txt=await file.text();const r=await fetch(B+'/xperience-collections',{method:'POST',headers:{'Content-Type':'application/json'},body:txt});"
                + "const d=await r.json();if(!r.ok){m.className='msg err';m.textContent=d.error||'Upload failed';return;}"
                + "m.textContent=d.note||'Uploaded!';document.getElementById('xpst').textContent='\u2713 Saved';}catch(e){m.className='msg err';m.textContent='Upload failed';}}"
                + "pl.addEventListener('input',guideField);loadProfiles();loadApps();</script></body></html>";
    }

    private String buildProfilesJson() {
        JSONArray arr = new JSONArray();
        if (!Profiles.hasProfiles(app)) return arr.toString(); // profiles off: no stand-in "Me" to rename
        for (Profiles.Profile p : Profiles.list(app)) {
            try {
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("name", p.name);
                o.put("initial", p.initial());
                o.put("color", String.format(Locale.ROOT, "#%06X", p.color & 0xFFFFFF));
                o.put("avatar", p.avatar);
                java.io.File pf = AvatarArt.photoFile(app, p.id);
                o.put("hasPhoto", p.hasPhoto() && pf != null && pf.exists());
                arr.put(o);
            } catch (Throwable ignored) {}
        }
        return arr.toString();
    }

    /** True for VPN / tunnel / cellular virtual interfaces that phones on LAN cannot reach. */
    static boolean isVpnInterface(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.ROOT);
        return n.startsWith("tun") || n.startsWith("tap") || n.startsWith("wg") || n.startsWith("ppp")
                || n.startsWith("nordlynx") || n.startsWith("tailscale") || n.startsWith("utun")
                || n.startsWith("ipsec") || n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("dummy");
    }

    /** Picks the TV's real LAN IPv4 address (preferring eth/wlan and skipping VPN tunnel interfaces). */
    private static String localIpv4() {
        String preferred = null, otherLan = null, fallback = null;
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            if (ifaces == null) return null;
            for (NetworkInterface ni : Collections.list(ifaces)) {
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual() || isVpnInterface(ni.getName())) continue;
                String name = ni.getName() == null ? "" : ni.getName().toLowerCase(Locale.ROOT);
                boolean lanIf = name.startsWith("eth") || name.startsWith("wlan") || name.startsWith("en");
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (!(addr instanceof Inet4Address) || addr.isLoopbackAddress()) continue;
                    String ip = addr.getHostAddress();
                    if (ip == null) continue;
                    boolean priv = ip.startsWith("192.168.") || ip.startsWith("10.") || ip.startsWith("172.");
                    if (lanIf && priv) return ip;
                    if (lanIf && preferred == null) preferred = ip;
                    else if (priv && otherLan == null) otherLan = ip;
                    else if (fallback == null) fallback = ip;
                }
            }
        } catch (Throwable ignored) {}
        return preferred != null ? preferred : (otherLan != null ? otherLan : fallback);
    }

    private static String readLine(InputStream in) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') break;
            if (b != '\r') buf.write(b);
            if (buf.size() > 8192) break;
        }
        return (b == -1 && buf.size() == 0) ? null : buf.toString("UTF-8");
    }

    private static byte[] readBody(InputStream in, int len) throws Exception {
        byte[] out = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(out, off, len - off);
            if (n <= 0) break;
            off += n;
        }
        if (off == len) return out;
        byte[] trim = new byte[off];
        System.arraycopy(out, 0, trim, 0, off);
        return trim;
    }

    private static void sendText(OutputStream out, int code, String type, String body) throws Exception {
        sendBytes(out, code, type, body.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendJson(OutputStream out, int code, String json) throws Exception {
        sendBytes(out, code, "application/json; charset=utf-8", json.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendBytes(OutputStream out, int code, String type, byte[] data) throws Exception {
        String status = code == 200 ? "OK" : code == 400 ? "Bad Request" : code == 413 ? "Payload Too Large" : "Not Found";
        String hdr = "HTTP/1.1 " + code + " " + status + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.US_ASCII));
        out.write(data);
        out.flush();
    }
}
