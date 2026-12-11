package com.vesper.home;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Spotify Web API client (Personal tier / PKCE public client — zero client_secret).
 *
 * Strictly scoped to endpoints documented in Spotify's Personal-tier OpenAPI spec
 * (open-api-schema-personal.yaml):
 *   GET  /v1/me
 *   GET  /v1/me/player/recently-played
 *   GET  /v1/me/playlists
 *   GET  /v1/me/tracks
 *   GET  /v1/me/player/devices
 *   GET  /v1/me/player
 *   PUT  /v1/me/player/play
 *   POST /v1/me/player/next
 *
 * Tokens are stored per-profile (Profiles.PERSONAL_STRINGS), excluded from backups,
 * never logged, and refresh-token rotation is persisted immediately.
 */
final class SpotifyClient {
    private static final String TAG = "VesperSpotify";
    static final String REDIRECT_URI = "https://veselintodorovv.github.io/vesper-auth/callback.html";
    static final String AUTH_URL = "https://accounts.spotify.com/authorize";
    static final String TOKEN_URL = "https://accounts.spotify.com/api/token";
    static final String API_BASE = "https://api.spotify.com/v1";
    static final String SCOPES = "user-read-playback-state user-modify-playback-state "
            + "user-read-currently-playing user-read-recently-played "
            + "playlist-read-private playlist-read-collaborative user-library-read";
    static final long PENDING_AUTH_TTL_MS = 5 * 60_000L;
    static final long REFRESH_MARGIN_MS = 5 * 60_000L;
    static final long RECENT_TTL_MS = 5 * 60_000L;
    static final long PLAYLISTS_TTL_MS = 30 * 60_000L;
    static final long LIKED_TTL_MS = 30 * 60_000L;
    private static final int MAX_RATE_LIMIT_RETRIES = 2;
    private static final long MAX_CACHE_BYTES = 1024 * 1024L;
    private static final String USER_AGENT = "VesperHome/1.0 (Android TV)";

    /** In-memory PKCE session (verifier never touches disk or logs). */
    static final class PendingAuth {
        final String verifier;
        final String challenge;
        final String state;
        final long expiresAtMs;
        volatile boolean used;

        PendingAuth(String verifier, String challenge, String state, long expiresAtMs) {
            this.verifier = verifier;
            this.challenge = challenge;
            this.state = state;
            this.expiresAtMs = expiresAtMs;
        }
    }

    static final class Limit429 {
        final boolean quotaExceeded;
        final long retryAfterMs;
        Limit429(boolean quotaExceeded, long retryAfterMs) {
            this.quotaExceeded = quotaExceeded;
            this.retryAfterMs = retryAfterMs;
        }
    }

    enum TokenErrorKind { INVALID_GRANT, INVALID_CLIENT, TRANSIENT }

    static final class Device {
        final String id;
        final String name;
        final String type;
        final boolean active;
        final boolean restricted;
        Device(String id, String name, String type, boolean active, boolean restricted) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.type = type == null ? "" : type;
            this.active = active;
            this.restricted = restricted;
        }
    }

    static final class MusicTile {
        final String title;
        final String subtitle;
        final String artUrl;
        final String contextUri;   // e.g. spotify:playlist:<id>, spotify:album:<id>, spotify:user:<id>:collection
        final String trackUri;     // e.g. spotify:track:<id> (for Recently Played tracks)
        final String kind;         // "recent", "playlist", "liked"
        MusicTile(String title, String subtitle, String artUrl, String contextUri, String trackUri, String kind) {
            this.title = title == null ? "" : title.trim();
            this.subtitle = subtitle == null ? "" : subtitle.trim();
            this.artUrl = artUrl == null ? "" : artUrl.trim();
            this.contextUri = contextUri == null ? "" : contextUri.trim();
            this.trackUri = trackUri == null ? "" : trackUri.trim();
            this.kind = kind == null ? "" : kind;
        }
    }

    static final class ShelfData {
        final List<MusicTile> recent;
        final List<MusicTile> playlists;
        final MusicTile likedTile;
        final boolean quotaLimited;
        final String errorMessage;

        ShelfData(List<MusicTile> recent, List<MusicTile> playlists, MusicTile likedTile,
                  boolean quotaLimited, String errorMessage) {
            this.recent = recent == null ? Collections.emptyList() : recent;
            this.playlists = playlists == null ? Collections.emptyList() : playlists;
            this.likedTile = likedTile;
            this.quotaLimited = quotaLimited;
            this.errorMessage = errorMessage == null ? "" : errorMessage;
        }
    }

    /** Pure, JVM-testable PKCE, state validation, token rotation, and 429/403 logic. */
    static final class Logic {
        private static final String VERIFIER_CHARS =
                "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~";
        private static final String NONCE_CHARS =
                "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-";
        private static final Pattern STATE_PATTERN =
                Pattern.compile("^spotify\\.([0-9.]+):(\\d{4,5})\\.([A-Za-z0-9_-]{8,128})$");
        private static final Pattern IPV4_PATTERN =
                Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$");
        private static final Pattern REASON_PATTERN =
                Pattern.compile("\"reason\"\\s*:\\s*\"([^\"]+)\"");
        private static final Pattern ERROR_PATTERN =
                Pattern.compile("\"error\"\\s*:\\s*\"([^\"]+)\"");

        private Logic() {}

        static String generateCodeVerifier(SecureRandom rng) {
            SecureRandom r = rng != null ? rng : new SecureRandom();
            StringBuilder sb = new StringBuilder(64);
            for (int i = 0; i < 64; i++) {
                sb.append(VERIFIER_CHARS.charAt(r.nextInt(VERIFIER_CHARS.length())));
            }
            return sb.toString();
        }

        static String generateNonce(SecureRandom rng) {
            SecureRandom r = rng != null ? rng : new SecureRandom();
            StringBuilder sb = new StringBuilder(24);
            for (int i = 0; i < 24; i++) {
                sb.append(NONCE_CHARS.charAt(r.nextInt(NONCE_CHARS.length())));
            }
            return sb.toString();
        }

        static String deriveCodeChallengeS256(String verifier) {
            if (verifier == null || verifier.length() < 43 || verifier.length() > 128) return "";
            try {
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] digest = md.digest(verifier.getBytes(StandardCharsets.US_ASCII));
                return base64UrlNoPad(digest);
            } catch (Throwable t) {
                return "";
            }
        }

        static String base64UrlNoPad(byte[] data) {
            String std = Base64.getEncoder().encodeToString(data);
            StringBuilder sb = new StringBuilder(std.length());
            for (int i = 0; i < std.length(); i++) {
                char c = std.charAt(i);
                if (c == '+') sb.append('-');
                else if (c == '/') sb.append('_');
                else if (c != '=') sb.append(c);
            }
            return sb.toString();
        }

        static boolean isPrivateLanIpv4(String ip) {
            if (ip == null) return false;
            Matcher m = IPV4_PATTERN.matcher(ip.trim());
            if (!m.matches()) return false;
            int a = Integer.parseInt(m.group(1));
            int b = Integer.parseInt(m.group(2));
            int c = Integer.parseInt(m.group(3));
            int d = Integer.parseInt(m.group(4));
            if (a > 255 || b > 255 || c > 255 || d > 255) return false;
            if (a == 10) return true;                       // 10.0.0.0/8
            if (a == 172 && b >= 16 && b <= 31) return true;// 172.16.0.0/12
            if (a == 192 && b == 168) return true;          // 192.168.0.0/16
            return false;
        }

        static String buildState(String lanIp, int port, String nonce) {
            if (!isPrivateLanIpv4(lanIp) || port < 1024 || port > 65535
                    || nonce == null || !nonce.matches("[A-Za-z0-9_-]{8,128}")) {
                return null;
            }
            return "spotify." + lanIp.trim() + ":" + port + "." + nonce;
        }

        static boolean isValidStateFormat(String state) {
            if (state == null) return false;
            Matcher m = STATE_PATTERN.matcher(state);
            if (!m.matches()) return false;
            int port = Integer.parseInt(m.group(2));
            return isPrivateLanIpv4(m.group(1)) && port >= 1024 && port <= 65535;
        }

        static boolean validateCallbackState(String receivedState, String expectedState,
                                             long nowMs, long expiresAtMs, boolean alreadyUsed) {
            if (alreadyUsed || nowMs > expiresAtMs) return false;
            if (receivedState == null || expectedState == null) return false;
            if (!isValidStateFormat(receivedState)) return false;
            return receivedState.equals(expectedState);
        }

        static String buildAuthorizeUrl(String clientId, String redirectUri,
                                        String codeChallenge, String state, String scopes) {
            try {
                return AUTH_URL
                        + "?client_id=" + enc(clientId)
                        + "&response_type=code"
                        + "&redirect_uri=" + enc(redirectUri)
                        + "&code_challenge_method=S256"
                        + "&code_challenge=" + enc(codeChallenge)
                        + "&state=" + enc(state)
                        + "&scope=" + enc(scopes);
            } catch (Throwable t) {
                return "";
            }
        }

        /** Always persist rotated refresh_token if Spotify returns one; otherwise retain existing. */
        static String selectNextRefreshToken(String returnedRefreshToken, String existingRefreshToken) {
            if (returnedRefreshToken != null && !returnedRefreshToken.trim().isEmpty()) {
                return returnedRefreshToken.trim();
            }
            return existingRefreshToken == null ? "" : existingRefreshToken.trim();
        }

        static boolean isTokenExpired(long expiresAtSec, long nowMs, long marginMs) {
            if (expiresAtSec <= 0L) return true;
            return nowMs + Math.max(0L, marginMs) >= expiresAtSec * 1000L;
        }

        /**
         * Distinguishes Spotify Personal-tier 429 QUOTA_EXCEEDED (do NOT auto-retry)
         * from transient burst rate limits (honor Retry-After, retry at most a few times).
         */
        static Limit429 classify429(String responseBody, String retryAfterHeader) {
            boolean quota = false;
            if (responseBody != null) {
                Matcher m = REASON_PATTERN.matcher(responseBody);
                if (m.find() && "QUOTA_EXCEEDED".equalsIgnoreCase(m.group(1).trim())) {
                    quota = true;
                }
            }
            long retryMs = 1500L;
            if (retryAfterHeader != null && !retryAfterHeader.trim().isEmpty()) {
                try {
                    long sec = Long.parseLong(retryAfterHeader.trim());
                    if (sec >= 0L) retryMs = sec * 1000L;
                } catch (Throwable ignored) {}
            }
            if (quota) {
                // Keep full Retry-After (minimum 5 min fallback if header missing) so we stop calling until reset
                if (retryAfterHeader == null || retryAfterHeader.trim().isEmpty()) {
                    retryMs = 5 * 60_000L;
                }
            } else {
                // Clamp burst rate-limit sleep to 1..30s
                retryMs = Math.max(1000L, Math.min(30_000L, retryMs));
            }
            return new Limit429(quota, retryMs);
        }

        static boolean isQuotaBlocked(long quotaBlockedUntilMs, long nowMs) {
            return quotaBlockedUntilMs > nowMs;
        }

        static TokenErrorKind classifyTokenError(int httpCode, String responseBody) {
            if (httpCode == 400 || httpCode == 401) {
                if (responseBody != null) {
                    Matcher m = ERROR_PATTERN.matcher(responseBody);
                    if (m.find()) {
                        String err = m.group(1).trim().toLowerCase(Locale.US);
                        if ("invalid_grant".equals(err)) return TokenErrorKind.INVALID_GRANT;
                        if ("invalid_client".equals(err)) return TokenErrorKind.INVALID_CLIENT;
                    }
                }
                if (httpCode == 400) return TokenErrorKind.INVALID_GRANT;
            }
            return TokenErrorKind.TRANSIENT;
        }

        static String describe403(boolean isPlaybackEndpoint) {
            if (isPlaybackEndpoint) {
                return "Spotify 403: playback requires Premium (or check User Management allowlist / scopes)";
            }
            return "Spotify 403: check User Management allowlist, app owner Premium, or missing scope";
        }

        static Device pickTvDevice(List<Device> devices) {
            if (devices == null || devices.isEmpty()) return null;
            Device fallbackTv = null;
            for (Device d : devices) {
                if (d == null || d.id.isEmpty() || d.restricted) continue;
                String t = d.type.toLowerCase(Locale.US);
                String n = d.name.toLowerCase(Locale.US);
                boolean looksTv = "tv".equals(t) || "castvideo".equals(t)
                        || n.contains("tv") || n.contains("mibox") || n.contains("mi box") || n.contains("xiaomi");
                if (looksTv && d.active) return d;
                if (looksTv && fallbackTv == null) fallbackTv = d;
            }
            return fallbackTv;
        }

        /**
         * Picks the smallest artwork URL whose width is >= 200px (typically Spotify's 300x300 variant)
         * so tiles stay sharp without downloading/decoding 640x640 images. Falls back cleanly when
         * widths are omitted (e.g. user-uploaded playlist covers).
         */
        static String pickModestImageUrl(String[] urls, int[] widths) {
            if (urls == null || urls.length == 0) return "";
            String bestGe200 = "";
            int bestGe200W = Integer.MAX_VALUE;
            String bestAny = "";
            int bestAnyW = -1;
            for (int i = 0; i < urls.length; i++) {
                String u = urls[i] == null ? "" : urls[i].trim();
                if (u.isEmpty()) continue;
                int w = (widths != null && i < widths.length) ? widths[i] : 0;
                if (w >= 200 && w < bestGe200W) {
                    bestGe200W = w;
                    bestGe200 = u;
                }
                if (bestAny.isEmpty() || w > bestAnyW) {
                    bestAny = u;
                    bestAnyW = w;
                }
            }
            return !bestGe200.isEmpty() ? bestGe200 : bestAny;
        }

        /** Deduplicates Recently Played tracks by trackUri (preserving most-recent order) and caps size. */
        static List<MusicTile> dedupeRecentTiles(List<MusicTile> raw, int maxItems) {
            if (raw == null || raw.isEmpty() || maxItems <= 0) return Collections.emptyList();
            List<MusicTile> out = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (MusicTile t : raw) {
                if (t == null || t.title.isEmpty()) continue;
                String key = !t.trackUri.isEmpty() ? t.trackUri : (t.title + "|" + t.subtitle);
                if (seen.add(key)) {
                    out.add(t);
                    if (out.size() >= maxItems) break;
                }
            }
            return out;
        }

        static String formatTrackCount(int total, String fallback) {
            if (total == 1) return "1 track";
            if (total > 1) return total + " tracks";
            return fallback == null ? "" : fallback.trim();
        }

        static boolean isCacheStale(long lastModifiedMs, long nowMs, long ttlMs) {
            if (lastModifiedMs <= 0L) return true;
            return (nowMs - lastModifiedMs) >= ttlMs;
        }

        /**
         * Builds the JSON body for PUT /v1/me/player/play without android.jar org.json dependencies.
         * Recent tracks use {"uris":[trackUri]}; playlists & Liked Songs use {"context_uri":contextUri}.
         */
        static String buildPlayBody(MusicTile tile) {
            if (tile == null) return "";
            if ("recent".equals(tile.kind) && !tile.trackUri.isEmpty()) {
                return "{\"uris\":[\"" + jsonEscape(tile.trackUri) + "\"]}";
            }
            if (!tile.contextUri.isEmpty()) {
                return "{\"context_uri\":\"" + jsonEscape(tile.contextUri) + "\"}";
            }
            if (!tile.trackUri.isEmpty()) {
                return "{\"uris\":[\"" + jsonEscape(tile.trackUri) + "\"]}";
            }
            return "";
        }

        static String jsonEscape(String s) {
            if (s == null) return "";
            StringBuilder sb = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\\') sb.append("\\\\");
                else if (c == '"') sb.append("\\\"");
                else if (c >= 0x20) sb.append(c);
            }
            return sb.toString();
        }

        private static String enc(String s) throws Exception {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        }
    }

    // ------------------------------------------------------------------ Runtime State (Memory-Only)

    private static final Object REFRESH_LOCK = new Object();
    private static final AtomicInteger PLAY_SEQ = new AtomicInteger();
    /** Memory-only debug offline toggle (always false on process start, never persisted). */
    private static volatile boolean debugOffline;
    /** Shared quota-exceeded backoff deadline (ms epoch); while active, no API calls are attempted. */
    private static volatile long quotaBlockedUntilMs;
    /** Last user-facing 403/429 status note (memory only). */
    private static volatile String lastErrorMessage = "";

    private SpotifyClient() {}

    static void setDebugOffline(boolean off) { debugOffline = off; }
    static boolean isDebugOffline() { return debugOffline; }
    static boolean isQuotaLimited() { return Logic.isQuotaBlocked(quotaBlockedUntilMs, System.currentTimeMillis()); }
    static String lastErrorMessage() { return lastErrorMessage; }

    /** Clears transient in-memory state on background/trim; disk cache and quota backoff stay intact. */
    static void clearMemCache() {
        if (!isQuotaLimited()) lastErrorMessage = "";
    }

    static String clientId(Context c) {
        return U.prefs(c).getString(U.P_SPOTIFY_CLIENT_ID, "").trim();
    }

    static boolean hasClientId(Context c) {
        return !TextUtils.isEmpty(clientId(c));
    }

    static boolean isSignedIn(Context c) {
        SharedPreferences p = U.prefs(c);
        return !TextUtils.isEmpty(p.getString(U.P_SPOTIFY_ACCESS, "").trim())
                || !TextUtils.isEmpty(p.getString(U.P_SPOTIFY_REFRESH, "").trim());
    }

    static boolean needsReconnect(Context c) {
        return U.prefs(c).getBoolean(U.P_SPOTIFY_RECONNECT, false);
    }

    static boolean isConnected(Context c) {
        return hasClientId(c) && isSignedIn(c) && !needsReconnect(c);
    }

    static String username(Context c) {
        return U.prefs(c).getString(U.P_SPOTIFY_USER, "").trim();
    }

    static String userId(Context c) {
        return U.prefs(c).getString(U.P_SPOTIFY_USER_ID, "").trim();
    }

    static PendingAuth createPendingAuth(String lanIp, int port) {
        SecureRandom rng = new SecureRandom();
        String verifier = Logic.generateCodeVerifier(rng);
        String challenge = Logic.deriveCodeChallengeS256(verifier);
        String nonce = Logic.generateNonce(rng);
        String state = Logic.buildState(lanIp, port, nonce);
        if (state == null || challenge.isEmpty()) return null;
        return new PendingAuth(verifier, challenge, state, System.currentTimeMillis() + PENDING_AUTH_TTL_MS);
    }

    // ------------------------------------------------------------------ OAuth2 PKCE Token Exchange & Refresh

    static final class AuthOutcome {
        final boolean ok;
        final String displayName;
        final String error;
        AuthOutcome(boolean ok, String displayName, String error) {
            this.ok = ok;
            this.displayName = displayName == null ? "" : displayName;
            this.error = error == null ? "" : error;
        }
    }

    static AuthOutcome exchangeAuthCode(Context c, String code, String verifier) {
        final Context app = c.getApplicationContext();
        String cid = clientId(app);
        if (TextUtils.isEmpty(cid) || TextUtils.isEmpty(code) || TextUtils.isEmpty(verifier)) {
            return new AuthOutcome(false, "", "Missing Spotify Client ID or code");
        }
        try {
            String form = "grant_type=authorization_code"
                    + "&code=" + URLEncoder.encode(code, "UTF-8")
                    + "&redirect_uri=" + URLEncoder.encode(REDIRECT_URI, "UTF-8")
                    + "&client_id=" + URLEncoder.encode(cid, "UTF-8")
                    + "&code_verifier=" + URLEncoder.encode(verifier, "UTF-8");
            HttpResult r = httpPostForm(TOKEN_URL, form);
            if (r.code != 200 || TextUtils.isEmpty(r.body)) {
                Log.w(TAG, "token exchange failed: HTTP " + r.code);
                return new AuthOutcome(false, "", "Spotify sign-in failed (HTTP " + r.code + ")");
            }
            JSONObject o = new JSONObject(r.body);
            String access = o.optString("access_token", "").trim();
            String refresh = o.optString("refresh_token", "").trim();
            long expiresIn = o.optLong("expires_in", 3600L);
            if (access.isEmpty()) {
                return new AuthOutcome(false, "", "Spotify returned no access token");
            }
            long expiresAtSec = (System.currentTimeMillis() / 1000L) + Math.max(60L, expiresIn);
            SharedPreferences p = U.prefs(app);
            String nextRefresh = Logic.selectNextRefreshToken(refresh, p.getString(U.P_SPOTIFY_REFRESH, ""));
            p.edit()
                    .putString(U.P_SPOTIFY_ACCESS, access)
                    .putString(U.P_SPOTIFY_REFRESH, nextRefresh)
                    .putString(U.P_SPOTIFY_EXPIRES, String.valueOf(expiresAtSec))
                    .putBoolean(U.P_SPOTIFY_RECONNECT, false)
                    .putInt(U.P_SPOTIFY_REV, p.getInt(U.P_SPOTIFY_REV, 0) + 1)
                    .apply();
            quotaBlockedUntilMs = 0L;
            lastErrorMessage = "";
            String name = fetchProfileInfo(app);
            Log.i(TAG, "Spotify PKCE sign-in complete (hasRefresh=" + !nextRefresh.isEmpty() + ")");
            return new AuthOutcome(true, name, "");
        } catch (Throwable t) {
            Log.w(TAG, "token exchange error: " + t.getClass().getSimpleName());
            return new AuthOutcome(false, "", "Couldn't reach Spotify to complete sign-in");
        }
    }

    static String ensureValidToken(Context c) {
        if (debugOffline) return null;
        SharedPreferences p = U.prefs(c);
        String access = p.getString(U.P_SPOTIFY_ACCESS, "").trim();
        String refresh = p.getString(U.P_SPOTIFY_REFRESH, "").trim();
        long expiresAt = parseLongSafe(p.getString(U.P_SPOTIFY_EXPIRES, "0"));
        if (!access.isEmpty() && !Logic.isTokenExpired(expiresAt, System.currentTimeMillis(), REFRESH_MARGIN_MS)) {
            return access;
        }
        if (refresh.isEmpty()) return access.isEmpty() ? null : access;
        return refreshNow(c) ? U.prefs(c).getString(U.P_SPOTIFY_ACCESS, "").trim() : null;
    }

    /** Refreshes the active profile's Spotify access token; persists any rotated refresh_token immediately. */
    static boolean refreshNow(Context c) {
        if (debugOffline) return false;
        synchronized (REFRESH_LOCK) {
            SharedPreferences p = U.prefs(c);
            String cid = clientId(c);
            String oldRefresh = p.getString(U.P_SPOTIFY_REFRESH, "").trim();
            if (cid.isEmpty() || oldRefresh.isEmpty()) return false;
            try {
                String form = "grant_type=refresh_token"
                        + "&refresh_token=" + URLEncoder.encode(oldRefresh, "UTF-8")
                        + "&client_id=" + URLEncoder.encode(cid, "UTF-8");
                HttpResult r = httpPostForm(TOKEN_URL, form);
                if (r.code == 200 && !TextUtils.isEmpty(r.body)) {
                    JSONObject o = new JSONObject(r.body);
                    String access = o.optString("access_token", "").trim();
                    String returnedRefresh = o.optString("refresh_token", "").trim();
                    long expiresIn = o.optLong("expires_in", 3600L);
                    if (access.isEmpty()) return false;
                    boolean rotated = !returnedRefresh.isEmpty() && !returnedRefresh.equals(oldRefresh);
                    String nextRefresh = Logic.selectNextRefreshToken(returnedRefresh, oldRefresh);
                    long expiresAtSec = (System.currentTimeMillis() / 1000L) + Math.max(60L, expiresIn);
                    // commit() synchronously so rotated refresh_token is guaranteed durable before any next request
                    p.edit()
                            .putString(U.P_SPOTIFY_ACCESS, access)
                            .putString(U.P_SPOTIFY_REFRESH, nextRefresh)
                            .putString(U.P_SPOTIFY_EXPIRES, String.valueOf(expiresAtSec))
                            .putBoolean(U.P_SPOTIFY_RECONNECT, false)
                            .commit();
                    Log.i(TAG, "Spotify token refreshed (rotatedRefresh=" + rotated + ")");
                    return true;
                }
                TokenErrorKind kind = Logic.classifyTokenError(r.code, r.body);
                Log.w(TAG, "Spotify token refresh failed: HTTP " + r.code + " kind=" + kind);
                if (kind == TokenErrorKind.INVALID_GRANT) {
                    p.edit()
                            .remove(U.P_SPOTIFY_ACCESS)
                            .remove(U.P_SPOTIFY_REFRESH)
                            .remove(U.P_SPOTIFY_EXPIRES)
                            .putBoolean(U.P_SPOTIFY_RECONNECT, true)
                            .putInt(U.P_SPOTIFY_REV, p.getInt(U.P_SPOTIFY_REV, 0) + 1)
                            .apply();
                } else if (kind == TokenErrorKind.INVALID_CLIENT) {
                    lastErrorMessage = "Spotify Client ID rejected — check your Client ID in Phone setup";
                }
                return false;
            } catch (Throwable t) {
                Log.w(TAG, "Spotify refresh error: " + t.getClass().getSimpleName());
                return false;
            }
        }
    }

    static String fetchProfileInfo(Context c) {
        HttpResult r = apiCall(c, "GET", "/me", null, false);
        if (r.code != 200 || TextUtils.isEmpty(r.body)) return username(c);
        try {
            JSONObject o = new JSONObject(r.body);
            String name = o.optString("display_name", "").trim();
            String id = o.optString("id", "").trim();
            if (name.isEmpty()) name = id;
            SharedPreferences p = U.prefs(c);
            SharedPreferences.Editor ed = p.edit();
            if (!name.isEmpty()) ed.putString(U.P_SPOTIFY_USER, name);
            if (!id.isEmpty()) ed.putString(U.P_SPOTIFY_USER_ID, id);
            ed.apply();
            return name;
        } catch (Throwable t) {
            return username(c);
        }
    }

    static void disconnect(Context c) {
        SharedPreferences p = U.prefs(c);
        p.edit()
                .remove(U.P_SPOTIFY_ACCESS)
                .remove(U.P_SPOTIFY_REFRESH)
                .remove(U.P_SPOTIFY_EXPIRES)
                .remove(U.P_SPOTIFY_USER)
                .remove(U.P_SPOTIFY_USER_ID)
                .putBoolean(U.P_SPOTIFY_RECONNECT, false)
                .putInt(U.P_SPOTIFY_REV, p.getInt(U.P_SPOTIFY_REV, 0) + 1)
                .apply();
        clearProfileDiskCache(c);
        quotaBlockedUntilMs = 0L;
        lastErrorMessage = "";
        Log.i(TAG, "Spotify disconnected for active profile");
    }

    // ------------------------------------------------------------------ Personal-Tier API Caller (401/403/429)

    static final class HttpResult {
        final int code;
        final String body;
        final String retryAfter;
        HttpResult(int code, String body, String retryAfter) {
            this.code = code;
            this.body = body == null ? "" : body;
            this.retryAfter = retryAfter;
        }
    }

    static HttpResult apiCall(Context c, String method, String path, String jsonBody, boolean isPlayback) {
        if (debugOffline || !isConnected(c)) return new HttpResult(0, "", null);
        if (Logic.isQuotaBlocked(quotaBlockedUntilMs, System.currentTimeMillis())) {
            lastErrorMessage = "Spotify limit reached, try later";
            return new HttpResult(429, "{\"error\":{\"status\":429,\"reason\":\"QUOTA_EXCEEDED\"}}", null);
        }
        String token = ensureValidToken(c);
        if (TextUtils.isEmpty(token)) return new HttpResult(401, "", null);

        String url = API_BASE + path;
        HttpResult r = executeApi(method, url, jsonBody, token);
        if (r.code == 401 && refreshNow(c)) {
            token = U.prefs(c).getString(U.P_SPOTIFY_ACCESS, "").trim();
            if (!token.isEmpty()) r = executeApi(method, url, jsonBody, token);
        }

        for (int attempt = 0; attempt < MAX_RATE_LIMIT_RETRIES && r.code == 429; attempt++) {
            Limit429 lim = Logic.classify429(r.body, r.retryAfter);
            if (lim.quotaExceeded) {
                quotaBlockedUntilMs = System.currentTimeMillis() + lim.retryAfterMs;
                lastErrorMessage = "Spotify limit reached, try later";
                Log.w(TAG, "Spotify 429 QUOTA_EXCEEDED — pausing calls for " + (lim.retryAfterMs / 1000L) + "s");
                return r;
            }
            Log.w(TAG, "Spotify 429 rate-limited — waiting " + lim.retryAfterMs + "ms (attempt " + (attempt + 1) + ")");
            try { Thread.sleep(lim.retryAfterMs); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
            r = executeApi(method, url, jsonBody, token);
        }

        if (r.code == 429) {
            Limit429 lim = Logic.classify429(r.body, r.retryAfter);
            if (lim.quotaExceeded) {
                quotaBlockedUntilMs = System.currentTimeMillis() + lim.retryAfterMs;
                lastErrorMessage = "Spotify limit reached, try later";
            }
        } else if (r.code == 403) {
            lastErrorMessage = Logic.describe403(isPlayback);
            Log.w(TAG, "Spotify 403 on " + method + " " + path + ": " + lastErrorMessage);
        }
        return r;
    }

    // ------------------------------------------------------------------ Music Shelf Fetch, Cache & Connect Playback

    interface PlayCallback {
        void onStatus(String msg);
        void onDone(boolean ok, String message);
    }

    private static final int MAX_RECENT_TILES = 15;
    private static final int MAX_PLAYLIST_TILES = 20;

    private static File recentCacheFile(Context c) { return cacheFile(c, "recent_" + profileKey(c) + ".json"); }
    private static File playlistsCacheFile(Context c) { return cacheFile(c, "playlists_" + profileKey(c) + ".json"); }
    private static File likedCacheFile(Context c) { return cacheFile(c, "liked_" + profileKey(c) + ".json"); }

    /** True only if at least one shelf category cache is missing or expired (and we are allowed to call the API). */
    static boolean needsShelfRefresh(Context c) {
        if (!isConnected(c) || debugOffline || isQuotaLimited()) return false;
        if (userId(c).isEmpty()) return true;
        long now = System.currentTimeMillis();
        File rf = recentCacheFile(c);
        File pf = playlistsCacheFile(c);
        File lf = likedCacheFile(c);
        return (!rf.exists() || Logic.isCacheStale(rf.lastModified(), now, RECENT_TTL_MS))
                || (!pf.exists() || Logic.isCacheStale(pf.lastModified(), now, PLAYLISTS_TTL_MS))
                || (!lf.exists() || Logic.isCacheStale(lf.lastModified(), now, LIKED_TTL_MS));
    }

    /** Instant disk-cache-only read (zero network calls) so the Music shelf paints immediately. */
    static ShelfData loadCachedShelf(Context c) {
        if (!isConnected(c)) {
            return new ShelfData(Collections.emptyList(), Collections.emptyList(), null, false, "");
        }
        String recentJson = readFile(recentCacheFile(c));
        String plJson = readFile(playlistsCacheFile(c));
        String likedJson = readFile(likedCacheFile(c));
        String err = "";
        boolean quota = isQuotaLimited();
        if (quota) err = "Spotify limit reached, try later";
        else if (debugOffline) err = (!TextUtils.isEmpty(recentJson) || !TextUtils.isEmpty(plJson))
                ? "Offline \u2014 showing cached music" : "Spotify offline";
        return assembleShelf(c, recentJson, plJson, likedJson, quota, err);
    }

    /**
     * Fetches ONLY stale categories (TTLs: Recently Played 5m, Playlists 30m, Liked Songs 30m).
     * Never called unless the Music shelf is visible. Respects 429 QUOTA_EXCEEDED without retrying.
     */
    static ShelfData fetchShelf(Context c) {
        if (!isConnected(c)) {
            return new ShelfData(Collections.emptyList(), Collections.emptyList(), null, false, "");
        }
        if (debugOffline) return loadCachedShelf(c);
        if (isQuotaLimited()) {
            return assembleShelf(c, readFile(recentCacheFile(c)), readFile(playlistsCacheFile(c)),
                    readFile(likedCacheFile(c)), true, "Spotify limit reached, try later");
        }
        if (userId(c).isEmpty()) fetchProfileInfo(c);

        File rf = recentCacheFile(c);
        File pf = playlistsCacheFile(c);
        File lf = likedCacheFile(c);

        String recentJson = readFresh(rf, RECENT_TTL_MS);
        String plJson = readFresh(pf, PLAYLISTS_TTL_MS);
        String likedJson = readFresh(lf, LIKED_TTL_MS);

        String err = "";
        boolean quotaHit = false;
        boolean networkFailed = false;

        if (recentJson == null && !isQuotaLimited()) {
            HttpResult r = apiCall(c, "GET", "/me/player/recently-played?limit=25", null, false);
            if (r.code == 200 && !TextUtils.isEmpty(r.body)) {
                recentJson = r.body;
                writeCache(c, rf, r.body);
            } else {
                recentJson = readFile(rf);
                if (r.code == 429 && isQuotaLimited()) { quotaHit = true; err = "Spotify limit reached, try later"; }
                else if (r.code == 403) err = Logic.describe403(false);
                else if (r.code == 0) networkFailed = true;
            }
        }
        if (plJson == null && !quotaHit && !isQuotaLimited() && err.isEmpty()) {
            HttpResult r = apiCall(c, "GET", "/me/playlists?limit=20", null, false);
            if (r.code == 200 && !TextUtils.isEmpty(r.body)) {
                plJson = r.body;
                writeCache(c, pf, r.body);
            } else {
                plJson = readFile(pf);
                if (r.code == 429 && isQuotaLimited()) { quotaHit = true; err = "Spotify limit reached, try later"; }
                else if (r.code == 403) err = Logic.describe403(false);
                else if (r.code == 0) networkFailed = true;
            }
        }
        if (likedJson == null && !quotaHit && !isQuotaLimited() && err.isEmpty()) {
            HttpResult r = apiCall(c, "GET", "/me/tracks?limit=1", null, false);
            if (r.code == 200 && !TextUtils.isEmpty(r.body)) {
                likedJson = r.body;
                writeCache(c, lf, r.body);
            } else {
                likedJson = readFile(lf);
                if (r.code == 429 && isQuotaLimited()) { quotaHit = true; err = "Spotify limit reached, try later"; }
                else if (r.code == 403) err = Logic.describe403(false);
                else if (r.code == 0) networkFailed = true;
            }
        }
        if (recentJson == null) recentJson = readFile(rf);
        if (plJson == null) plJson = readFile(pf);
        if (likedJson == null) likedJson = readFile(lf);

        if (err.isEmpty() && networkFailed) {
            boolean hasAny = !TextUtils.isEmpty(recentJson) || !TextUtils.isEmpty(plJson);
            err = hasAny ? "Offline \u2014 showing cached music" : "Couldn't reach Spotify";
        }
        return assembleShelf(c, recentJson, plJson, likedJson, quotaHit || isQuotaLimited(), err);
    }

    private static ShelfData assembleShelf(Context c, String recentJson, String plJson, String likedJson,
                                           boolean quotaLimited, String err) {
        List<MusicTile> recent = parseRecentlyPlayed(recentJson, MAX_RECENT_TILES);
        List<MusicTile> playlists = parsePlaylists(plJson, MAX_PLAYLIST_TILES);
        String uid = userId(c);
        MusicTile liked = null;
        if (!uid.isEmpty()) {
            int total = parseLikedTotal(likedJson);
            String sub = total > 0 ? Logic.formatTrackCount(total, "Saved songs") : "Your saved tracks";
            liked = new MusicTile("Liked Songs", sub, "", "spotify:user:" + uid + ":collection", "", "liked");
        }
        return new ShelfData(recent, playlists, liked, quotaLimited, err);
    }

    static List<MusicTile> parseRecentlyPlayed(String body, int maxItems) {
        if (TextUtils.isEmpty(body)) return Collections.emptyList();
        List<MusicTile> raw = new ArrayList<>();
        try {
            JSONArray items = new JSONObject(body).optJSONArray("items");
            if (items == null) return Collections.emptyList();
            for (int i = 0; i < items.length(); i++) {
                JSONObject entry = items.optJSONObject(i);
                if (entry == null) continue;
                JSONObject track = entry.optJSONObject("track");
                if (track == null) continue;
                String title = track.optString("name", "").trim();
                String trackUri = track.optString("uri", "").trim();
                if (title.isEmpty() || trackUri.isEmpty()) continue;
                String artists = joinArtists(track.optJSONArray("artists"));
                JSONObject album = track.optJSONObject("album");
                String artUrl = album != null ? pickImage(album.optJSONArray("images")) : "";
                String ctxUri = album != null ? album.optString("uri", "").trim() : "";
                raw.add(new MusicTile(title, artists, artUrl, ctxUri, trackUri, "recent"));
            }
        } catch (Throwable ignored) {}
        return Logic.dedupeRecentTiles(raw, maxItems);
    }

    static List<MusicTile> parsePlaylists(String body, int maxItems) {
        if (TextUtils.isEmpty(body)) return Collections.emptyList();
        List<MusicTile> out = new ArrayList<>();
        try {
            JSONArray items = new JSONObject(body).optJSONArray("items");
            if (items == null) return Collections.emptyList();
            for (int i = 0; i < items.length() && out.size() < maxItems; i++) {
                JSONObject pl = items.optJSONObject(i);
                if (pl == null) continue;
                String name = pl.optString("name", "").trim();
                String uri = pl.optString("uri", "").trim();
                if (name.isEmpty() || uri.isEmpty()) continue;
                String artUrl = pickImage(pl.optJSONArray("images"));
                // Personal-tier OpenAPI schema prefers `items.total` (`tracks` is deprecated fallback)
                JSONObject ref = pl.optJSONObject("items");
                if (ref == null) ref = pl.optJSONObject("tracks");
                int total = ref != null ? ref.optInt("total", -1) : -1;
                JSONObject owner = pl.optJSONObject("owner");
                String ownerName = owner != null ? owner.optString("display_name", "").trim() : "";
                String sub = Logic.formatTrackCount(total, ownerName.isEmpty() ? "Playlist" : ownerName);
                out.add(new MusicTile(name, sub, artUrl, uri, "", "playlist"));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    static int parseLikedTotal(String body) {
        if (TextUtils.isEmpty(body)) return -1;
        try {
            return new JSONObject(body).optInt("total", -1);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static String joinArtists(JSONArray arr) {
        if (arr == null || arr.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject a = arr.optJSONObject(i);
            String n = a != null ? a.optString("name", "").trim() : "";
            if (n.isEmpty()) continue;
            if (sb.length() > 0) sb.append(", ");
            sb.append(n);
        }
        return sb.toString();
    }

    private static String pickImage(JSONArray images) {
        if (images == null || images.length() == 0) return "";
        String[] urls = new String[images.length()];
        int[] widths = new int[images.length()];
        for (int i = 0; i < images.length(); i++) {
            JSONObject im = images.optJSONObject(i);
            if (im == null) continue;
            urls[i] = im.optString("url", "");
            widths[i] = im.optInt("width", 0);
        }
        return Logic.pickModestImageUrl(urls, widths);
    }

    /**
     * Hybrid Smart Connect playback on this TV (chosen from Step 3 Connect spike):
     *   1. Warm path (Spotify TV already in /me/player/devices): silent PUT /me/player/play (~350ms, stays in Vesper).
     *   2. Cold path (Spotify TV closed): launch Spotify TV, poll /me/player/devices until TV registers (~3.7s),
     *      send PUT /me/player/play, then return Vesper to front (~4.8s total).
     *   3. Fallback if TV never registers: ACTION_VIEW on the Spotify URI.
     */
    static void playOnTv(Context c, final MusicTile tile, final PlayCallback cb) {
        final Context app = c.getApplicationContext();
        final String body = Logic.buildPlayBody(tile);
        if (body.isEmpty()) {
            if (cb != null) U.MAIN.post(() -> cb.onDone(false, "Nothing to play"));
            return;
        }
        if (debugOffline) {
            if (cb != null) U.MAIN.post(() -> cb.onDone(false, "Spotify is offline"));
            return;
        }
        if (isQuotaLimited()) {
            if (cb != null) U.MAIN.post(() -> cb.onDone(false, "Spotify limit reached, try later"));
            return;
        }
        final int seq = PLAY_SEQ.incrementAndGet();
        U.IO.execute(() -> {
            HttpResult devRes = apiCall(app, "GET", "/me/player/devices", null, false);
            if (seq != PLAY_SEQ.get()) return;
            if (devRes.code == 429 && isQuotaLimited()) {
                postDone(cb, false, "Spotify limit reached, try later");
                return;
            }
            if (devRes.code == 403) {
                postDone(cb, false, Logic.describe403(true));
                return;
            }
            if (devRes.code == 0) {
                postDone(cb, false, "Couldn't reach Spotify");
                return;
            }

            Device tv = Logic.pickTvDevice(parseDevices(devRes.body));
            boolean wokeCold = false;
            if (tv == null) {
                wokeCold = true;
                postStatus(cb, "Waking Spotify on TV\u2026");
                launchSpotifyApp(app);
                for (int i = 0; i < 13 && tv == null; i++) {
                    try { Thread.sleep(900); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); return; }
                    if (seq != PLAY_SEQ.get() || debugOffline || isQuotaLimited()) return;
                    HttpResult pr = apiCall(app, "GET", "/me/player/devices", null, false);
                    if (pr.code == 429 && isQuotaLimited()) {
                        bringVesperToFront(app);
                        postDone(cb, false, "Spotify limit reached, try later");
                        return;
                    }
                    tv = Logic.pickTvDevice(parseDevices(pr.body));
                }
            }

            if (tv != null) {
                HttpResult playRes = apiCall(app, "PUT", "/me/player/play?device_id=" + urlEncSafe(tv.id), body, true);
                if (seq != PLAY_SEQ.get()) return;
                if (playRes.code >= 200 && playRes.code < 300) {
                    if (wokeCold) {
                        try { Thread.sleep(550); } catch (InterruptedException ignored) {}
                        bringVesperToFront(app);
                    }
                    Log.i(TAG, "Started Spotify playback on TV (coldWake=" + wokeCold + ", kind=" + tile.kind + ")");
                    postDone(cb, true, "");
                    return;
                }
                if (wokeCold) bringVesperToFront(app);
                if (playRes.code == 429 && isQuotaLimited()) {
                    postDone(cb, false, "Spotify limit reached, try later");
                } else if (playRes.code == 403) {
                    postDone(cb, false, Logic.describe403(true));
                } else {
                    String err = extractSafeError(playRes.body);
                    postDone(cb, false, err.isEmpty() ? ("Spotify playback failed (HTTP " + playRes.code + ")") : err);
                }
                return;
            }

            // Fallback: open directly in Spotify TV if the URI is navigable
            String uri = !"liked".equals(tile.kind)
                    ? (!tile.contextUri.isEmpty() ? tile.contextUri : tile.trackUri) : "";
            if (!uri.isEmpty()) {
                try {
                    Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
                    i.setPackage(MediaBridgeService.SPOTIFY_PKG);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    app.startActivity(i);
                    postDone(cb, false, "Opened in Spotify \u2014 press Play");
                    return;
                } catch (Throwable ignored) {}
            }
            if (wokeCold) bringVesperToFront(app);
            postDone(cb, false, "Spotify TV wasn't found as a Connect device");
        });
    }

    private static void postStatus(PlayCallback cb, String msg) {
        if (cb != null) U.MAIN.post(() -> cb.onStatus(msg));
    }

    private static void postDone(PlayCallback cb, boolean ok, String msg) {
        if (cb != null) U.MAIN.post(() -> cb.onDone(ok, msg));
    }

    // ------------------------------------------------------------------ Endpoint Probe & Connect Spike (Steps 2 & 3)

    /** Step 2 live probe: verifies every target endpoint from open-api-schema-personal.yaml. */
    static void probeAllEndpoints(Context app) {
        Log.i(TAG, "=== SPOTIFY ENDPOINT PROBE START ===");
        logProbe("GET /me", apiCall(app, "GET", "/me", null, false));
        logProbe("GET /me/player/recently-played", apiCall(app, "GET", "/me/player/recently-played?limit=5", null, false));
        logProbe("GET /me/playlists", apiCall(app, "GET", "/me/playlists?limit=5", null, false));
        logProbe("GET /me/tracks", apiCall(app, "GET", "/me/tracks?limit=5", null, false));
        HttpResult devRes = apiCall(app, "GET", "/me/player/devices", null, false);
        logProbe("GET /me/player/devices", devRes);
        List<Device> devs = parseDevices(devRes.body);
        for (Device d : devs) {
            Log.i(TAG, "  device: type=" + d.type + " name=" + d.name + " active=" + d.active + " restricted=" + d.restricted);
        }
        logProbe("GET /me/player", apiCall(app, "GET", "/me/player", null, false));
        Device tv = Logic.pickTvDevice(devs);
        String playPath = tv != null ? "/me/player/play?device_id=" + urlEncSafe(tv.id) : "/me/player/play";
        String nextPath = tv != null ? "/me/player/next?device_id=" + urlEncSafe(tv.id) : "/me/player/next";
        if (tv != null) {
            logProbe("PUT /me/player/play (TV)", apiCall(app, "PUT", playPath, null, true));
            logProbe("POST /me/player/next (TV)", apiCall(app, "POST", nextPath, null, true));
        } else {
            // Probe playback endpoints without transferring away from other devices (or report 404 NO_ACTIVE_DEVICE vs 403)
            logProbe("PUT /me/player/play (no TV device)", apiCall(app, "PUT", "/me/player/play", "{}", true));
            logProbe("POST /me/player/next (no TV device)", apiCall(app, "POST", "/me/player/next", null, true));
        }
        Log.i(TAG, "=== SPOTIFY ENDPOINT PROBE END ===");
    }

    /** Step 3 live Connect playback spike ("closed", "launch_poll", "liked_context", "deeplink"). */
    static void probeConnectSpike(Context app, String mode, String uriArg) {
        Log.i(TAG, "=== SPOTIFY CONNECT SPIKE mode=" + mode + " ===");
        if ("closed".equals(mode)) {
            HttpResult dr = apiCall(app, "GET", "/me/player/devices", null, false);
            List<Device> devs = parseDevices(dr.body);
            Device tv = Logic.pickTvDevice(devs);
            Log.i(TAG, "spike(closed): devices HTTP " + dr.code + " count=" + devs.size() + " tvFound=" + (tv != null));
            for (Device d : devs) Log.i(TAG, "  device: type=" + d.type + " name=" + d.name + " active=" + d.active);
            if (tv != null) {
                String body = !TextUtils.isEmpty(uriArg) ? "{\"context_uri\":\"" + uriArg + "\"}" : null;
                HttpResult pr = apiCall(app, "PUT", "/me/player/play?device_id=" + urlEncSafe(tv.id), body, true);
                Log.i(TAG, "spike(closed): PUT /me/player/play HTTP " + pr.code + " err=" + extractSafeError(pr.body));
            }
        } else if ("launch_poll".equals(mode)) {
            long t0 = System.currentTimeMillis();
            launchSpotifyApp(app);
            Device tv = null;
            for (int i = 0; i < 15 && tv == null; i++) {
                try { Thread.sleep(800); } catch (InterruptedException ie) { break; }
                HttpResult dr = apiCall(app, "GET", "/me/player/devices", null, false);
                tv = Logic.pickTvDevice(parseDevices(dr.body));
                Log.i(TAG, "spike(launch_poll): poll #" + (i + 1) + " (" + (System.currentTimeMillis() - t0)
                        + "ms) HTTP " + dr.code + " tvFound=" + (tv != null));
            }
            if (tv != null) {
                String body = !TextUtils.isEmpty(uriArg) ? "{\"context_uri\":\"" + uriArg + "\"}" : null;
                HttpResult pr = apiCall(app, "PUT", "/me/player/play?device_id=" + urlEncSafe(tv.id), body, true);
                Log.i(TAG, "spike(launch_poll): PUT /me/player/play (" + (System.currentTimeMillis() - t0)
                        + "ms) HTTP " + pr.code + " err=" + extractSafeError(pr.body));
                try { Thread.sleep(600); } catch (InterruptedException ignored) {}
                bringVesperToFront(app);
                Log.i(TAG, "spike(launch_poll): returned Vesper to front at " + (System.currentTimeMillis() - t0) + "ms");
            }
        } else if ("liked_context".equals(mode)) {
            String uid = userId(app);
            if (uid.isEmpty()) fetchProfileInfo(app);
            uid = userId(app);
            String likedUri = "spotify:user:" + uid + ":collection";
            HttpResult dr = apiCall(app, "GET", "/me/player/devices", null, false);
            Device tv = Logic.pickTvDevice(parseDevices(dr.body));
            String path = tv != null ? "/me/player/play?device_id=" + urlEncSafe(tv.id) : "/me/player/play";
            HttpResult pr = apiCall(app, "PUT", path, "{\"context_uri\":\"" + likedUri + "\"}", true);
            Log.i(TAG, "spike(liked_context): tvFound=" + (tv != null) + " HTTP " + pr.code + " err=" + extractSafeError(pr.body));
        } else if ("deeplink".equals(mode) && !TextUtils.isEmpty(uriArg)) {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(uriArg));
                i.setPackage(MediaBridgeService.SPOTIFY_PKG);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                app.startActivity(i);
                Log.i(TAG, "spike(deeplink): launched ACTION_VIEW on Spotify TV");
            } catch (Throwable t) {
                Log.w(TAG, "spike(deeplink) failed: " + t.getClass().getSimpleName());
            }
        }
    }

    static void launchSpotifyApp(Context app) {
        try {
            Intent i = app.getPackageManager().getLeanbackLaunchIntentForPackage(MediaBridgeService.SPOTIFY_PKG);
            if (i == null) i = app.getPackageManager().getLaunchIntentForPackage(MediaBridgeService.SPOTIFY_PKG);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                app.startActivity(i);
            }
        } catch (Throwable ignored) {}
    }

    static void bringVesperToFront(Context app) {
        try {
            Intent home = new Intent(app, HomeActivity.class);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            app.startActivity(home);
        } catch (Throwable ignored) {}
    }

    private static void logProbe(String label, HttpResult r) {
        String detail = "";
        if (r.code == 200 && !TextUtils.isEmpty(r.body)) {
            try {
                JSONObject o = new JSONObject(r.body);
                if (o.has("items")) detail = " items=" + o.getJSONArray("items").length();
                else if (o.has("devices")) detail = " devices=" + o.getJSONArray("devices").length();
                else if (o.has("display_name")) detail = " profile=ok hasAccountId=" + o.has("account_id") + " hasId=" + o.has("id");
                else if (o.has("is_playing")) detail = " is_playing=" + o.optBoolean("is_playing");
            } catch (Throwable ignored) {}
        } else if (r.code >= 400) {
            detail = " err=" + extractSafeError(r.body);
        }
        Log.i(TAG, "PROBE " + label + " -> HTTP " + r.code + detail);
    }

    private static String extractSafeError(String body) {
        if (TextUtils.isEmpty(body)) return "";
        try {
            JSONObject o = new JSONObject(body);
            JSONObject e = o.optJSONObject("error");
            if (e != null) {
                String msg = e.optString("message", "");
                String reason = e.optString("reason", "");
                return reason.isEmpty() ? msg : (msg + " [reason=" + reason + "]");
            }
            return o.optString("error", "");
        } catch (Throwable t) {
            return "";
        }
    }

    static List<Device> parseDevices(String body) {
        List<Device> out = new ArrayList<>();
        if (TextUtils.isEmpty(body)) return out;
        try {
            JSONArray arr = new JSONObject(body).optJSONArray("devices");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject d = arr.optJSONObject(i);
                if (d == null) continue;
                out.add(new Device(
                        d.optString("id", ""),
                        d.optString("name", ""),
                        d.optString("type", ""),
                        d.optBoolean("is_active", false),
                        d.optBoolean("is_restricted", false)));
            }
        } catch (Throwable ignored) {}
        return out;
    }

    // ------------------------------------------------------------------ Disk Cache Helpers

    private static String profileKey(Context c) {
        String id = Profiles.activeId(c);
        return TextUtils.isEmpty(id) ? Profiles.DEFAULT_ID : id;
    }

    private static File cacheDir(Context c) {
        File d = new File(c.getCacheDir(), "spotify");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    static File cacheFile(Context c, String name) {
        return new File(cacheDir(c), name);
    }

    static void clearProfileDiskCache(Context c) {
        String pid = profileKey(c);
        File[] files = cacheDir(c).listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.getName().contains("_" + pid + ".")) f.delete();
        }
    }

    static String readFresh(File f, long ttlMs) {
        if (f == null || !f.exists() || f.length() == 0) return null;
        if (System.currentTimeMillis() - f.lastModified() >= ttlMs) return null;
        return readFile(f);
    }

    static String readFile(File f) {
        if (f == null || !f.exists() || f.length() == 0) return null;
        try (InputStream in = new FileInputStream(f)) {
            return readAll(in);
        } catch (Throwable t) {
            return null;
        }
    }

    static void writeCache(Context c, File f, String content) {
        if (f == null || content == null) return;
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try (OutputStream os = new FileOutputStream(tmp)) {
            os.write(content.getBytes(StandardCharsets.UTF_8));
            os.flush();
        } catch (Throwable t) {
            tmp.delete();
            return;
        }
        if (f.exists()) f.delete();
        if (!tmp.renameTo(f)) tmp.delete();
        trimCache(cacheDir(c));
    }

    private static void trimCache(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        long total = 0L;
        for (File f : files) total += f.length();
        if (total <= MAX_CACHE_BYTES) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        for (File f : files) {
            if (total <= MAX_CACHE_BYTES) break;
            total -= f.length();
            f.delete();
        }
    }

    // ------------------------------------------------------------------ Low-Level HTTP (Never Logs Secrets)

    private static HttpResult httpPostForm(String url, String formBody) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setRequestMethod("POST");
            con.setConnectTimeout(8000);
            con.setReadTimeout(12000);
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
            con.setRequestProperty("Accept", "application/json");
            con.setRequestProperty("User-Agent", USER_AGENT);
            byte[] bytes = formBody.getBytes(StandardCharsets.UTF_8);
            con.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = con.getOutputStream()) {
                os.write(bytes);
            }
            int code = con.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? con.getInputStream() : con.getErrorStream();
            return new HttpResult(code, in == null ? "" : readAll(in), con.getHeaderField("Retry-After"));
        } catch (Throwable t) {
            return new HttpResult(0, "", null);
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static HttpResult executeApi(String method, String url, String jsonBody, String bearerToken) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setRequestMethod(method);
            con.setConnectTimeout(8000);
            con.setReadTimeout(12000);
            con.setRequestProperty("Accept", "application/json");
            con.setRequestProperty("User-Agent", USER_AGENT);
            con.setRequestProperty("Authorization", "Bearer " + bearerToken);
            if ("POST".equals(method) || "PUT".equals(method)) {
                con.setDoOutput(true);
                byte[] bytes = (jsonBody == null ? "" : jsonBody).getBytes(StandardCharsets.UTF_8);
                if (bytes.length > 0) con.setRequestProperty("Content-Type", "application/json");
                con.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream os = con.getOutputStream()) {
                    if (bytes.length > 0) os.write(bytes);
                }
            }
            int code = con.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? con.getInputStream() : con.getErrorStream();
            return new HttpResult(code, in == null ? "" : readAll(in), con.getHeaderField("Retry-After"));
        } catch (Throwable t) {
            return new HttpResult(0, "", null);
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static String readAll(InputStream in) throws Exception {
        try (InputStream s = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = s.read(buf)) > 0) out.write(buf, 0, n);
            return out.toString("UTF-8");
        }
    }

    private static long parseLongSafe(String s) {
        if (s == null || s.trim().isEmpty()) return 0L;
        try { return Long.parseLong(s.trim()); } catch (Throwable t) { return 0L; }
    }

    private static String urlEncSafe(String s) {
        try { return URLEncoder.encode(s == null ? "" : s, "UTF-8"); } catch (Throwable t) { return ""; }
    }
}
