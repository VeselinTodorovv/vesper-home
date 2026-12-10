package com.vesper.home;

import android.content.Context;
import android.content.SharedPreferences;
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
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Trakt OAuth2 Device Code client (public client — secret-less) + Milestone 2 read side:
 * Continue Watching (/sync/playback), Up Next (/sync/watched/shows + bounded /shows/{id}/progress/watched),
 * NEW EPISODE calendar badges (/calendars/my/shows), and Watchlist (/sync/watchlist).
 * App-level client_id is global; tokens and state are stored per Vesper profile.
 */
final class TraktClient {
    private static final String TAG = "VesperTrakt";
    private static final String API_BASE = "https://api.trakt.tv";
    private static final String USER_AGENT = "VesperHome/1.0 (Android TV)";
    static final long REFRESH_MARGIN_MS = 5 * 60_000L;
    static final long WRITE_MIN_INTERVAL_MS = 1050L;
    static final long LAST_ACTIVITIES_THROTTLE_MS = 60_000L;
    static final int MAX_UP_NEXT_SHOWS = 25;

    interface WriteCb { void done(boolean ok, int httpCode); }

    static final class Activities {
        final String pausedAt;
        final String episodesWatchedAt;
        final String moviesWatchedAt;
        final String watchlistUpdatedAt;

        Activities(String pausedAt, String episodesWatchedAt, String moviesWatchedAt, String watchlistUpdatedAt) {
            this.pausedAt = pausedAt == null ? "" : pausedAt;
            this.episodesWatchedAt = episodesWatchedAt == null ? "" : episodesWatchedAt;
            this.moviesWatchedAt = moviesWatchedAt == null ? "" : moviesWatchedAt;
            this.watchlistUpdatedAt = watchlistUpdatedAt == null ? "" : watchlistUpdatedAt;
        }
    }

    static final class ActivityDiff {
        final boolean playbackChanged;
        final boolean watchedChanged;
        final boolean watchlistChanged;

        ActivityDiff(boolean playbackChanged, boolean watchedChanged, boolean watchlistChanged) {
            this.playbackChanged = playbackChanged;
            this.watchedChanged = watchedChanged;
            this.watchlistChanged = watchlistChanged;
        }

        boolean anyChanged() { return playbackChanged || watchedChanged || watchlistChanged; }
    }
    private static final int PROGRESS_CONCURRENCY = 3;
    private static final int TMDB_HYDRATE_CONCURRENCY = 4;
    private static final long CALENDAR_TTL_MS = 24 * 60 * 60_000L;
    private static final long HIDDEN_TTL_MS = 30 * 60_000L;
    private static final long TMDB_META_TTL_MS = 7 * 24 * 60 * 60_000L;

    static final class DeviceCode {
        final String deviceCode;
        final String userCode;
        final String verificationUrl;
        final int expiresIn;
        final int interval;

        DeviceCode(String deviceCode, String userCode, String verificationUrl, int expiresIn, int interval) {
            this.deviceCode = deviceCode;
            this.userCode = userCode;
            this.verificationUrl = verificationUrl;
            this.expiresIn = expiresIn;
            this.interval = interval;
        }
    }

    static final class PollResult {
        final String status;
        final String username;

        PollResult(String status, String username) {
            this.status = status;
            this.username = username;
        }
    }

    static final class WatchedShow {
        final String traktId;
        final long tmdbId;
        final String imdbId;
        final String title;
        final String year;
        final String lastWatchedAtRaw;
        final long lastWatchedAtMs;

        WatchedShow(String traktId, long tmdbId, String imdbId, String title, String year,
                    String lastWatchedAtRaw, long lastWatchedAtMs) {
            this.traktId = traktId;
            this.tmdbId = tmdbId;
            this.imdbId = imdbId;
            this.title = title;
            this.year = year;
            this.lastWatchedAtRaw = lastWatchedAtRaw;
            this.lastWatchedAtMs = lastWatchedAtMs;
        }
    }

    /** Pure host-JVM testable payload builders, expiry math, merge/dedup ordering, and capping. */
    static final class Logic {
        private Logic() {}

        static boolean needsRefresh(long expiresAtMs, long nowMs) {
            return expiresAtMs <= 0L || nowMs >= (expiresAtMs - REFRESH_MARGIN_MS);
        }

        static long parseExpiresAt(String raw) {
            if (raw == null || raw.trim().isEmpty()) return 0L;
            try {
                return Long.parseLong(raw.trim());
            } catch (Throwable t) {
                return 0L;
            }
        }

        static long computeExpiresAt(long nowMs, long expiresInSec) {
            return nowMs + Math.max(0L, expiresInSec) * 1000L;
        }

        static String jsonEscape(String s) {
            if (s == null) return "";
            StringBuilder sb = new StringBuilder(s.length() + 8);
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\\') sb.append("\\\\");
                else if (c == '"') sb.append("\\\"");
                else if (c == '\n') sb.append("\\n");
                else if (c == '\r') sb.append("\\r");
                else if (c == '\t') sb.append("\\t");
                else sb.append(c);
            }
            return sb.toString();
        }

        static String buildDeviceCodeJson(String clientId) {
            return "{\"client_id\":\"" + jsonEscape(clientId) + "\"}";
        }

        static String buildDeviceTokenJson(String deviceCode, String clientId) {
            return "{\"code\":\"" + jsonEscape(deviceCode)
                    + "\",\"client_id\":\"" + jsonEscape(clientId) + "\"}";
        }

        static String buildRefreshJson(String refreshToken, String clientId) {
            return "{\"refresh_token\":\"" + jsonEscape(refreshToken)
                    + "\",\"client_id\":\"" + jsonEscape(clientId)
                    + "\",\"grant_type\":\"refresh_token\"}";
        }

        static String buildRevokeJson(String token, String clientId) {
            return "{\"token\":\"" + jsonEscape(token)
                    + "\",\"client_id\":\"" + jsonEscape(clientId) + "\"}";
        }

        static String mapPollStatus(int httpCode) {
            switch (httpCode) {
                case 200: return "ok";
                case 400: return "pending";
                case 429: return "slow_down";
                case 410: return "expired";
                case 418: return "denied";
                case 409: return "used";
                case 404: return "invalid";
                default: return "error";
            }
        }

        static long parseIsoUtcMs(String iso) {
            if (iso == null || iso.trim().isEmpty()) return 0L;
            String s = iso.trim();
            String[] fmts = {
                    "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
                    "yyyy-MM-dd'T'HH:mm:ss'Z'",
                    "yyyy-MM-dd"
            };
            for (String f : fmts) {
                try {
                    SimpleDateFormat sdf = new SimpleDateFormat(f, Locale.US);
                    sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
                    Date d = sdf.parse(s);
                    if (d != null) return d.getTime();
                } catch (Throwable ignored) {}
            }
            return 0L;
        }

        /** Canonical dedup key across Trakt paused, Trakt Up Next, and local WatchNext items. */
        static String dedupKey(Nuvio.Item it) {
            if (it == null) return "";
            String t = ("series".equalsIgnoreCase(it.type) || "tv".equalsIgnoreCase(it.type)) ? "series" : "movie";
            if (it.tmdbId > 0) return t + ":tmdb:" + it.tmdbId;
            if (it.imdbId != null && !it.imdbId.trim().isEmpty()) {
                return t + ":imdb:" + it.imdbId.trim().toLowerCase(Locale.ROOT);
            }
            String title = it.title == null ? "" : it.title.trim().toLowerCase(Locale.ROOT);
            return t + ":title:" + title;
        }

        /** Caps watched shows to the N most recently watched (descending by lastWatchedAtMs). */
        static List<WatchedShow> capRecentShows(List<WatchedShow> shows, int maxCount) {
            if (shows == null || shows.isEmpty() || maxCount <= 0) return new ArrayList<>();
            List<WatchedShow> sorted = new ArrayList<>(shows);
            Collections.sort(sorted, (a, b) -> Long.compare(b.lastWatchedAtMs, a.lastWatchedAtMs));
            if (sorted.size() > maxCount) return new ArrayList<>(sorted.subList(0, maxCount));
            return sorted;
        }

        /**
         * Merges Continue Watching (paused first, most recent first), then Up Next episodes
         * (most recent first), then local WatchNextPrograms, deduplicated by TMDB/IMDb ID.
         */
        static List<Nuvio.Item> mergeContinueAndUpNext(List<Nuvio.Item> paused,
                                                       List<Nuvio.Item> upNext,
                                                       List<Nuvio.Item> localWatchNext) {
            List<Nuvio.Item> pSorted = paused == null ? new ArrayList<>() : new ArrayList<>(paused);
            Collections.sort(pSorted, (a, b) -> Long.compare(b.engaged, a.engaged));
            List<Nuvio.Item> uSorted = upNext == null ? new ArrayList<>() : new ArrayList<>(upNext);
            Collections.sort(uSorted, (a, b) -> Long.compare(b.engaged, a.engaged));

            Map<String, Nuvio.Item> seen = new LinkedHashMap<>();
            for (Nuvio.Item it : pSorted) {
                String k = dedupKey(it);
                if (!k.isEmpty() && !seen.containsKey(k)) seen.put(k, it);
            }
            for (Nuvio.Item it : uSorted) {
                String k = dedupKey(it);
                if (!k.isEmpty() && !seen.containsKey(k)) seen.put(k, it);
            }
            if (localWatchNext != null) {
                for (Nuvio.Item it : localWatchNext) {
                    String k = dedupKey(it);
                    if (!k.isEmpty() && !seen.containsKey(k)) seen.put(k, it);
                }
            }
            return new ArrayList<>(seen.values());
        }

        /** Watchlist shelf uses Trakt only when profile is signed in, healthy, and Trakt data loaded. */
        static boolean shouldUseTraktWatchlist(boolean signedIn, boolean reconnectNeeded, boolean traktLoaded) {
            return signedIn && !reconnectNeeded && traktLoaded;
        }

        /** Computes required wait ms before the next serialized Trakt write (~1 POST/sec limit). */
        static long computeWriteDelayMs(long lastWriteMs, long nowMs, long minIntervalMs) {
            if (lastWriteMs <= 0L || minIntervalMs <= 0L) return 0L;
            long elapsed = nowMs - lastWriteMs;
            return elapsed >= minIntervalMs ? 0L : (minIntervalMs - elapsed);
        }

        /** Parses HTTP Retry-After header (seconds) into clamped ms (1s..30s). */
        static long parseRetryAfterMs(String headerVal) {
            if (headerVal == null || headerVal.trim().isEmpty()) return 2000L;
            try {
                long sec = Long.parseLong(headerVal.trim());
                return Math.max(1000L, Math.min(30_000L, sec * 1000L));
            } catch (Throwable t) {
                return 2000L;
            }
        }

        /** Enforces at most one /sync/last_activities check per 60s. */
        static boolean shouldCheckActivities(long lastCheckMs, long nowMs) {
            return lastCheckMs <= 0L || (nowMs - lastCheckMs) >= LAST_ACTIVITIES_THROTTLE_MS;
        }

        /** Diffs two /sync/last_activities snapshots so only changed categories refetch. */
        static ActivityDiff diffActivities(Activities prev, Activities next) {
            if (next == null) return new ActivityDiff(false, false, false);
            if (prev == null) return new ActivityDiff(true, true, true);
            boolean pb = !prev.pausedAt.equals(next.pausedAt);
            boolean wa = !prev.episodesWatchedAt.equals(next.episodesWatchedAt)
                    || !prev.moviesWatchedAt.equals(next.moviesWatchedAt);
            boolean wl = !prev.watchlistUpdatedAt.equals(next.watchlistUpdatedAt);
            return new ActivityDiff(pb, wa, wl);
        }

        /** Percentage-only paused label: "S03E07 · 16%" (no synthetic remaining time or done-by). */
        static String formatPausedSubtitle(int season, int episode, String epTitle, double pct) {
            long p = Math.max(1L, Math.min(99L, Math.round(pct)));
            if (season > 0 && episode > 0) {
                String code = String.format(Locale.US, "S%02dE%02d", season, episode);
                return (epTitle == null || epTitle.trim().isEmpty())
                        ? code + " \u00b7 " + p + "%"
                        : code + " \u00b7 " + epTitle.trim() + " \u00b7 " + p + "%";
            }
            return p + "% watched";
        }

        /** Only show "Xm left · done by HH:mm" when a real duration is known (never for percentage-only Trakt items). */
        static boolean shouldShowRemainingTime(long durationMs, float progressPct) {
            return durationMs > 0L;
        }

        /** Pure optimistic list mutation for Watchlist add/remove (also used to verify rollback). */
        static List<Nuvio.Item> applyOptimisticWatchlist(List<Nuvio.Item> current, Nuvio.Item target, boolean add) {
            List<Nuvio.Item> out = current == null ? new ArrayList<>() : new ArrayList<>(current);
            if (target == null) return out;
            String key = dedupKey(target);
            for (int i = out.size() - 1; i >= 0; i--) {
                if (key.equals(dedupKey(out.get(i)))) out.remove(i);
            }
            if (add) out.add(0, target);
            return out;
        }
    }

    private static final Object REFRESH_LOCK = new Object();
    private static final ExecutorService WRITE_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "vesper-trakt-write");
        t.setDaemon(true);
        return t;
    });
    private static volatile long lastWriteAtMs;
    private static volatile long lastActivitiesCheckMs;
    private static volatile boolean debugOffline;

    static void setDebugOffline(boolean offline) { debugOffline = offline; }
    static boolean isDebugOffline() { return debugOffline; }

    private TraktClient() {}

    static String clientId(Context c) {
        return U.prefs(c).getString(U.P_TRAKT_CLIENT_ID, "").trim();
    }

    static boolean hasClientId(Context c) {
        return !TextUtils.isEmpty(clientId(c));
    }

    static boolean isSignedIn(Context c) {
        SharedPreferences p = U.prefs(c);
        return !TextUtils.isEmpty(p.getString(U.P_TRAKT_ACCESS, ""))
                || !TextUtils.isEmpty(p.getString(U.P_TRAKT_REFRESH, ""));
    }

    static boolean needsReconnect(Context c) {
        return U.prefs(c).getBoolean(U.P_TRAKT_RECONNECT, false);
    }

    static boolean isConnected(Context c) {
        return hasClientId(c) && isSignedIn(c) && !needsReconnect(c);
    }

    static String username(Context c) {
        return U.prefs(c).getString(U.P_TRAKT_USER, "").trim();
    }

    static long expiresAt(Context c) {
        return Logic.parseExpiresAt(U.prefs(c).getString(U.P_TRAKT_EXPIRES, ""));
    }

    static void clearTokens(Context c) {
        U.prefs(c).edit()
                .remove(U.P_TRAKT_ACCESS)
                .remove(U.P_TRAKT_REFRESH)
                .remove(U.P_TRAKT_EXPIRES)
                .remove(U.P_TRAKT_USER)
                .putBoolean(U.P_TRAKT_RECONNECT, false)
                .apply();
        clearProfileDiskCache(c);
    }

    private static void saveTokens(Context c, String access, String refresh, long expiresInSec) {
        long exp = Logic.computeExpiresAt(System.currentTimeMillis(), expiresInSec);
        SharedPreferences.Editor ed = U.prefs(c).edit()
                .putString(U.P_TRAKT_ACCESS, access)
                .putString(U.P_TRAKT_EXPIRES, Long.toString(exp))
                .putBoolean(U.P_TRAKT_RECONNECT, false);
        if (!TextUtils.isEmpty(refresh)) {
            ed.putString(U.P_TRAKT_REFRESH, refresh);
        }
        ed.apply();
    }

    // ------------------------------------------------------------------ OAuth2 Device Code & Token Lifecycle

    static DeviceCode requestDeviceCode(Context c) {
        String cid = clientId(c);
        if (TextUtils.isEmpty(cid)) return null;
        HttpResult r = httpPostJson(API_BASE + "/oauth/device/code", Logic.buildDeviceCodeJson(cid), null, null);
        if (r.code != 200 || TextUtils.isEmpty(r.body)) {
            Log.w(TAG, "device/code failed: HTTP " + r.code);
            return null;
        }
        try {
            JSONObject o = new JSONObject(r.body);
            String dc = o.optString("device_code", "").trim();
            String uc = o.optString("user_code", "").trim();
            String url = o.optString("verification_url", "https://trakt.tv/activate").trim();
            int exp = Math.max(60, o.optInt("expires_in", 600));
            int iv = Math.max(5, o.optInt("interval", 6));
            if (dc.isEmpty() || uc.isEmpty()) return null;
            Log.i(TAG, "device/code issued (interval=" + iv + "s, expires=" + exp + "s)");
            return new DeviceCode(dc, uc, url, exp, iv);
        } catch (Throwable t) {
            Log.w(TAG, "device/code parse error: " + t.getClass().getSimpleName());
            return null;
        }
    }

    static PollResult pollDeviceToken(Context c, String deviceCode) {
        String cid = clientId(c);
        if (TextUtils.isEmpty(cid) || TextUtils.isEmpty(deviceCode)) {
            return new PollResult("error", null);
        }
        HttpResult r = httpPostJson(API_BASE + "/oauth/device/token", Logic.buildDeviceTokenJson(deviceCode, cid), null, null);
        String status = Logic.mapPollStatus(r.code);
        if (!"ok".equals(status)) {
            if (!"pending".equals(status) && !"slow_down".equals(status)) {
                Log.w(TAG, "device/token poll ended: HTTP " + r.code + " (" + status + ")");
            }
            return new PollResult(status, null);
        }
        try {
            JSONObject o = new JSONObject(r.body);
            String at = o.optString("access_token", "").trim();
            String rt = o.optString("refresh_token", "").trim();
            long expIn = o.optLong("expires_in", 604800L);
            if (at.isEmpty()) return new PollResult("error", null);
            saveTokens(c, at, rt, expIn);
            String user = fetchUsername(c);
            Log.i(TAG, "Trakt sign-in succeeded" + (TextUtils.isEmpty(user) ? "" : " (username loaded)"));
            return new PollResult("ok", user);
        } catch (Throwable t) {
            Log.w(TAG, "device/token parse error: " + t.getClass().getSimpleName());
            return new PollResult("error", null);
        }
    }

    static boolean refreshNow(Context c) {
        synchronized (REFRESH_LOCK) {
            String cid = clientId(c);
            String rt = U.prefs(c).getString(U.P_TRAKT_REFRESH, "").trim();
            if (TextUtils.isEmpty(cid) || TextUtils.isEmpty(rt)) return false;
            HttpResult r = httpPostJson(API_BASE + "/oauth/token", Logic.buildRefreshJson(rt, cid), null, null);
            if (r.code == 400 || r.code == 401) {
                // Invalid or revoked refresh token: mark reconnect needed without touching other profile data.
                U.prefs(c).edit()
                        .remove(U.P_TRAKT_ACCESS)
                        .putBoolean(U.P_TRAKT_RECONNECT, true)
                        .apply();
                Log.w(TAG, "token refresh rejected: HTTP " + r.code + " -> reconnect needed");
                return false;
            }
            if (r.code != 200 || TextUtils.isEmpty(r.body)) {
                Log.w(TAG, "token refresh failed: HTTP " + r.code);
                return false;
            }
            try {
                JSONObject o = new JSONObject(r.body);
                String at = o.optString("access_token", "").trim();
                String newRt = o.optString("refresh_token", "").trim();
                long expIn = o.optLong("expires_in", 604800L);
                if (at.isEmpty()) return false;
                saveTokens(c, at, newRt, expIn);
                Log.i(TAG, "token refreshed (expires_in=" + expIn + "s)");
                return true;
            } catch (Throwable t) {
                Log.w(TAG, "token refresh parse error: " + t.getClass().getSimpleName());
                return false;
            }
        }
    }

    static String ensureValidToken(Context c) {
        if (needsReconnect(c)) return null;
        SharedPreferences p = U.prefs(c);
        String at = p.getString(U.P_TRAKT_ACCESS, "").trim();
        long exp = Logic.parseExpiresAt(p.getString(U.P_TRAKT_EXPIRES, ""));
        if (TextUtils.isEmpty(at) || Logic.needsRefresh(exp, System.currentTimeMillis())) {
            if (!refreshNow(c)) {
                return needsReconnect(c) ? null : (TextUtils.isEmpty(at) ? null : at);
            }
            at = U.prefs(c).getString(U.P_TRAKT_ACCESS, "").trim();
        }
        return TextUtils.isEmpty(at) ? null : at;
    }

    static String apiGet(Context c, String path) {
        String cid = clientId(c);
        String token = ensureValidToken(c);
        if (TextUtils.isEmpty(cid) || TextUtils.isEmpty(token)) return null;
        HttpResult r = httpApiGet(API_BASE + path, cid, token);
        if (r.code == 401 && refreshNow(c)) {
            token = U.prefs(c).getString(U.P_TRAKT_ACCESS, "").trim();
            if (!TextUtils.isEmpty(token)) {
                r = httpApiGet(API_BASE + path, cid, token);
            }
        }
        if (r.code != 200) {
            Log.w(TAG, "apiGet " + path + " failed: HTTP " + r.code);
            return null;
        }
        return r.body;
    }

    static String fetchUsername(Context c) {
        String body = apiGet(c, "/users/settings");
        if (TextUtils.isEmpty(body)) return username(c);
        try {
            JSONObject root = new JSONObject(body);
            JSONObject user = root.optJSONObject("user");
            if (user != null) {
                String uname = user.optString("username", "").trim();
                if (uname.isEmpty()) uname = user.optString("name", "").trim();
                if (!uname.isEmpty()) {
                    U.prefs(c).edit().putString(U.P_TRAKT_USER, uname).apply();
                    return uname;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "users/settings parse error: " + t.getClass().getSimpleName());
        }
        return username(c);
    }

    static boolean disconnect(Context c) {
        String cid = clientId(c);
        String at = U.prefs(c).getString(U.P_TRAKT_ACCESS, "").trim();
        boolean revoked = false;
        if (!TextUtils.isEmpty(cid) && !TextUtils.isEmpty(at)) {
            HttpResult r = httpPostJson(API_BASE + "/oauth/revoke", Logic.buildRevokeJson(at, cid), null, null);
            revoked = (r.code == 200);
            Log.i(TAG, "oauth/revoke HTTP " + r.code);
        }
        clearTokens(c);
        return revoked;
    }

    // ------------------------------------------------------------------ Milestone 2 Read Side

    /** Instant disk-cached Continue & Up Next list for the active profile (null if none cached). */
    static List<Nuvio.Item> loadCachedContinue(Context c) {
        if (!isConnected(c)) return null;
        return readCachedItems(cacheFile(c, "cw_" + profileKey(c) + ".json"));
    }

    /** Instant disk-cached Trakt Watchlist for the active profile (null if none cached). */
    static List<Nuvio.Item> loadCachedWatchlist(Context c) {
        if (!isConnected(c)) return null;
        return readCachedItems(cacheFile(c, "wl_" + profileKey(c) + ".json"));
    }

    /**
     * Fetches Continue Watching (/sync/playback), Up Next (/sync/watched/shows + /progress/watched),
     * NEW EPISODE badges (/calendars/my/shows), merges with any local WatchNextPrograms, hydrates TMDB art,
     * and persists the disk snapshot for instant cold starts. Returns null if offline/failed and no Trakt data.
     */
    static List<Nuvio.Item> refreshContinueAndUpNext(Context c, List<Nuvio.Item> localWatchNext) {
        if (!isConnected(c)) return null;
        final Context app = c.getApplicationContext();
        final String pid = profileKey(app);

        List<Nuvio.Item> paused = fetchPlayback(app);
        Set<String> newEpShowKeys = fetchCalendarNewEpisodes(app, pid);
        List<Nuvio.Item> upNext = fetchUpNext(app, pid, newEpShowKeys);

        if (paused == null && upNext == null) {
            return null; // offline or auth failed: keep cached or degrade gracefully
        }
        List<Nuvio.Item> merged = Logic.mergeContinueAndUpNext(paused, upNext, localWatchNext);
        hydrateWithTmdb(app, merged);
        writeCachedItems(cacheFile(app, "cw_" + pid + ".json"), merged);
        Log.i(TAG, "Continue & Up Next refreshed: paused=" + (paused == null ? 0 : paused.size())
                + " upNext=" + (upNext == null ? 0 : upNext.size()) + " merged=" + merged.size());
        return merged;
    }

    /** Fetches GET /sync/watchlist?extended=full, hydrates TMDB art, and caches per profile. */
    static List<Nuvio.Item> refreshWatchlist(Context c) {
        if (!isConnected(c)) return null;
        final Context app = c.getApplicationContext();
        String body = apiGet(app, "/sync/watchlist?extended=full");
        if (TextUtils.isEmpty(body)) return null;
        List<Nuvio.Item> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(body);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String kind = o.optString("type", "");
                JSONObject media = "show".equals(kind) ? o.optJSONObject("show") : o.optJSONObject("movie");
                if (media == null) continue;
                Nuvio.Item it = itemFromTraktMedia(media, "show".equals(kind) ? "series" : "movie");
                if (it != null) {
                    it.engaged = Logic.parseIsoUtcMs(o.optString("listed_at", ""));
                    out.add(it);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "watchlist parse error: " + t.getClass().getSimpleName());
            return null;
        }
        hydrateWithTmdb(app, out);
        writeCachedItems(cacheFile(app, "wl_" + profileKey(app) + ".json"), out);
        Log.i(TAG, "Trakt watchlist refreshed: " + out.size() + " items");
        return out;
    }

    /** One-time copy of local Watchlist items to Trakt (POST /sync/watchlist). Never deletes local items. */
    static int pushLocalWatchlist(Context c, List<Nuvio.Item> localItems) {
        if (!isConnected(c) || localItems == null || localItems.isEmpty()) return 0;
        String cid = clientId(c);
        String token = ensureValidToken(c);
        if (TextUtils.isEmpty(cid) || TextUtils.isEmpty(token)) return 0;
        try {
            JSONArray movies = new JSONArray();
            JSONArray shows = new JSONArray();
            int count = 0;
            for (Nuvio.Item it : localItems) {
                if (it == null) continue;
                JSONObject ids = new JSONObject();
                if (it.tmdbId > 0) ids.put("tmdb", it.tmdbId);
                if (!TextUtils.isEmpty(it.imdbId) && it.imdbId.startsWith("tt")) ids.put("imdb", it.imdbId);
                if (ids.length() == 0) continue;
                JSONObject entry = new JSONObject().put("ids", ids);
                if ("series".equalsIgnoreCase(it.type) || "tv".equalsIgnoreCase(it.type)) shows.put(entry);
                else movies.put(entry);
                count++;
            }
            if (count == 0) return 0;
            JSONObject payload = new JSONObject();
            if (movies.length() > 0) payload.put("movies", movies);
            if (shows.length() > 0) payload.put("shows", shows);
            HttpResult r = httpPostJson(API_BASE + "/sync/watchlist", payload.toString(), cid, token);
            Log.i(TAG, "pushLocalWatchlist (" + count + " items) HTTP " + r.code);
            return r.code >= 200 && r.code < 300 ? count : -1;
        } catch (Throwable t) {
            Log.w(TAG, "pushLocalWatchlist error: " + t.getClass().getSimpleName());
            return -1;
        }
    }

    private static List<Nuvio.Item> fetchPlayback(Context app) {
        String body = apiGet(app, "/sync/playback");
        if (body == null) return null;
        List<Nuvio.Item> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(body);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                double pct = o.optDouble("progress", 0.0);
                if (pct <= 0.5 || pct >= 99.0) continue;
                String kind = o.optString("type", "");
                long pausedAt = Logic.parseIsoUtcMs(o.optString("paused_at", ""));
                long playbackId = o.optLong("id", 0L);
                if ("episode".equals(kind)) {
                    JSONObject show = o.optJSONObject("show");
                    JSONObject ep = o.optJSONObject("episode");
                    if (show == null || ep == null) continue;
                    Nuvio.Item it = itemFromTraktMedia(show, "series");
                    if (it == null) continue;
                    int s = ep.optInt("season", 0);
                    int e = ep.optInt("number", 0);
                    String epTitle = ep.optString("title", "").trim();
                    it.seasonNum = s;
                    it.episodeNum = e;
                    it.traktPlaybackId = playbackId;
                    it.episode = Logic.formatPausedSubtitle(s, e, epTitle, pct);
                    it.progressPct = (float) (pct / 100.0);
                    it.durationMs = 0L;
                    it.positionMs = 0L;
                    it.engaged = pausedAt;
                    it.watchNext = true;
                    it.watchNextType = Nuvio.Resume.CONTINUE;
                    out.add(it);
                } else if ("movie".equals(kind)) {
                    JSONObject movie = o.optJSONObject("movie");
                    if (movie == null) continue;
                    Nuvio.Item it = itemFromTraktMedia(movie, "movie");
                    if (it == null) continue;
                    it.traktPlaybackId = playbackId;
                    it.episode = Logic.formatPausedSubtitle(0, 0, null, pct);
                    it.progressPct = (float) (pct / 100.0);
                    it.durationMs = 0L;
                    it.positionMs = 0L;
                    it.engaged = pausedAt;
                    it.watchNext = true;
                    it.watchNextType = Nuvio.Resume.CONTINUE;
                    out.add(it);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "playback parse error: " + t.getClass().getSimpleName());
        }
        return out;
    }

    private static Set<String> fetchHiddenProgressShows(Context app, String pid) {
        Set<String> hidden = new HashSet<>();
        File cf = cacheFile(app, "hidden_" + pid + ".json");
        String body = readFreshText(cf, HIDDEN_TTL_MS);
        if (body == null) {
            body = apiGet(app, "/users/hidden/progress_watched?type=show&limit=100");
            if (body != null) writeText(cf, body);
            else body = readText(cf);
        }
        if (TextUtils.isEmpty(body)) return hidden;
        try {
            JSONArray arr = new JSONArray(body);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                JSONObject show = o == null ? null : o.optJSONObject("show");
                JSONObject ids = show == null ? null : show.optJSONObject("ids");
                if (ids == null) continue;
                String tid = ids.optString("trakt", "");
                if (!tid.isEmpty()) hidden.add("trakt:" + tid);
                long tmdb = ids.optLong("tmdb", 0L);
                if (tmdb > 0) hidden.add("tmdb:" + tmdb);
            }
        } catch (Throwable ignored) {}
        return hidden;
    }

    private static Set<String> fetchCalendarNewEpisodes(Context app, String pid) {
        Set<String> keys = new HashSet<>();
        File cf = cacheFile(app, "cal_" + pid + ".json");
        String body = readFreshText(cf, CALENDAR_TTL_MS);
        if (body == null) {
            Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            cal.add(Calendar.DAY_OF_YEAR, -7);
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd", Locale.US);
            sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
            String startDate = sdf.format(cal.getTime());
            body = apiGet(app, "/calendars/my/shows/" + startDate + "/14");
            if (body != null) writeText(cf, body);
            else body = readText(cf);
        }
        if (TextUtils.isEmpty(body)) return keys;
        long nowMs = System.currentTimeMillis();
        try {
            JSONArray arr = new JSONArray(body);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                long airedMs = Logic.parseIsoUtcMs(o.optString("first_aired", ""));
                if (airedMs > nowMs) continue; // only already-aired episodes in the last 7 days get NEW EPISODE
                JSONObject show = o.optJSONObject("show");
                JSONObject ids = show == null ? null : show.optJSONObject("ids");
                if (ids == null) continue;
                long tmdb = ids.optLong("tmdb", 0L);
                if (tmdb > 0) keys.add("tmdb:" + tmdb);
                String imdb = ids.optString("imdb", "").trim();
                if (!imdb.isEmpty()) keys.add("imdb:" + imdb.toLowerCase(Locale.ROOT));
            }
        } catch (Throwable ignored) {}
        return keys;
    }

    private static List<Nuvio.Item> fetchUpNext(Context app, String pid, Set<String> newEpShowKeys) {
        String body = apiGet(app, "/sync/watched/shows?extended=noseasons");
        if (body == null) return null;
        Set<String> hidden = fetchHiddenProgressShows(app, pid);
        List<WatchedShow> all = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(body);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                JSONObject show = o == null ? null : o.optJSONObject("show");
                JSONObject ids = show == null ? null : show.optJSONObject("ids");
                if (show == null || ids == null) continue;
                String traktId = ids.optString("trakt", "").trim();
                long tmdbId = ids.optLong("tmdb", 0L);
                if (hidden.contains("trakt:" + traktId) || (tmdbId > 0 && hidden.contains("tmdb:" + tmdbId))) {
                    continue;
                }
                String imdbId = ids.optString("imdb", "").trim();
                String title = show.optString("title", "").trim();
                int yr = show.optInt("year", 0);
                String lastRaw = o.optString("last_watched_at", "").trim();
                long lastMs = Logic.parseIsoUtcMs(lastRaw);
                if (!traktId.isEmpty() && !title.isEmpty()) {
                    all.add(new WatchedShow(traktId, tmdbId, imdbId, title, yr > 0 ? String.valueOf(yr) : "", lastRaw, lastMs));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "watched/shows parse error: " + t.getClass().getSimpleName());
            return null;
        }
        final List<WatchedShow> capped = Logic.capRecentShows(all, MAX_UP_NEXT_SHOWS);
        if (capped.isEmpty()) return new ArrayList<>();

        final Nuvio.Item[] results = new Nuvio.Item[capped.size()];
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(PROGRESS_CONCURRENCY, capped.size()));
        CountDownLatch latch = new CountDownLatch(capped.size());
        try {
            for (int i = 0; i < capped.size(); i++) {
                final int idx = i;
                final WatchedShow ws = capped.get(i);
                pool.execute(() -> {
                    try {
                        results[idx] = fetchShowNextEpisode(app, pid, ws, newEpShowKeys);
                    } finally {
                        latch.countDown();
                    }
                });
            }
            latch.await(25, TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }

        List<Nuvio.Item> out = new ArrayList<>();
        for (Nuvio.Item it : results) if (it != null) out.add(it);
        return out;
    }

    private static Nuvio.Item fetchShowNextEpisode(Context app, String pid, WatchedShow ws, Set<String> newEpShowKeys) {
        File pf = cacheFile(app, "prog_" + pid + "_" + ws.traktId + ".json");
        String progBody = null;
        try {
            String cached = readText(pf);
            if (!TextUtils.isEmpty(cached)) {
                JSONObject co = new JSONObject(cached);
                if (ws.lastWatchedAtRaw.equals(co.optString("_lw", ""))) {
                    progBody = co.optString("body", null);
                }
            }
        } catch (Throwable ignored) {}

        if (progBody == null) {
            progBody = apiGet(app, "/shows/" + ws.traktId + "/progress/watched?hidden=false&specials=false&count_specials=false");
            if (progBody != null) {
                try {
                    JSONObject wrap = new JSONObject();
                    wrap.put("_lw", ws.lastWatchedAtRaw);
                    wrap.put("body", progBody);
                    writeText(pf, wrap.toString());
                } catch (Throwable ignored) {}
            }
        }
        if (TextUtils.isEmpty(progBody)) return null;
        try {
            JSONObject o = new JSONObject(progBody);
            int aired = o.optInt("aired", 0);
            int completed = o.optInt("completed", 0);
            if (aired <= 0 || completed >= aired) return null;
            JSONObject next = o.optJSONObject("next_episode");
            if (next == null) return null;
            int s = next.optInt("season", 0);
            int e = next.optInt("number", 0);
            if (s <= 0 || e <= 0) return null;
            String epTitle = next.optString("title", "").trim();

            Nuvio.Item it = new Nuvio.Item();
            it.pkg = U.nuvioPkg(app);
            it.type = "series";
            it.traktShowId = ws.traktId;
            it.tmdbId = ws.tmdbId;
            it.imdbId = TextUtils.isEmpty(ws.imdbId) ? (ws.tmdbId > 0 ? "tmdb:" + ws.tmdbId : "") : ws.imdbId;
            it.title = ws.title;
            it.year = ws.year;
            it.seasonNum = s;
            it.episodeNum = e;
            String code = String.format(Locale.US, "S%02dE%02d", s, e);
            it.episode = epTitle.isEmpty() ? "Up next \u00b7 " + code : code + " \u00b7 " + epTitle;
            it.engaged = ws.lastWatchedAtMs;
            it.watchNext = true;
            boolean isNew = (ws.tmdbId > 0 && newEpShowKeys.contains("tmdb:" + ws.tmdbId))
                    || (!TextUtils.isEmpty(ws.imdbId) && newEpShowKeys.contains("imdb:" + ws.imdbId.toLowerCase(Locale.ROOT)));
            it.newEpisode = isNew;
            it.watchNextType = isNew ? Nuvio.Resume.NEW : Nuvio.Resume.NEXT;
            return it;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Nuvio.Item itemFromTraktMedia(JSONObject media, String type) {
        if (media == null) return null;
        String title = media.optString("title", "").trim();
        if (title.isEmpty()) return null;
        JSONObject ids = media.optJSONObject("ids");
        long tmdb = ids == null ? 0L : ids.optLong("tmdb", 0L);
        String imdb = ids == null ? "" : ids.optString("imdb", "").trim();
        String traktId = ids == null ? "" : ids.optString("trakt", "").trim();
        if (tmdb <= 0 && imdb.isEmpty()) return null;
        Nuvio.Item it = new Nuvio.Item();
        it.type = type;
        it.tmdbId = tmdb;
        it.imdbId = !imdb.isEmpty() ? imdb : "tmdb:" + tmdb;
        if ("series".equals(type) && !traktId.isEmpty()) it.traktShowId = traktId;
        it.title = title;
        int yr = media.optInt("year", 0);
        if (yr > 0) it.year = String.valueOf(yr);
        String ov = media.optString("overview", "").trim();
        if (!ov.isEmpty()) it.desc = ov;
        double rating = media.optDouble("rating", 0.0);
        if (rating > 0.1) it.rating = String.format(Locale.US, "\u2605 %.1f", rating);
        return it;
    }

    // ------------------------------------------------------------------ TMDB Artwork Hydration

    private static void hydrateWithTmdb(Context app, List<Nuvio.Item> items) {
        if (items == null || items.isEmpty()) return;
        final String key = Streaming.tmdbKey(app);
        if (TextUtils.isEmpty(key)) return;
        List<Nuvio.Item> need = new ArrayList<>();
        for (Nuvio.Item it : items) {
            if (it != null && it.tmdbId > 0 && TextUtils.isEmpty(it.poster) && TextUtils.isEmpty(it.posterTall)) {
                need.add(it);
            }
        }
        if (need.isEmpty()) return;
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(TMDB_HYDRATE_CONCURRENCY, need.size()));
        CountDownLatch latch = new CountDownLatch(need.size());
        try {
            for (final Nuvio.Item it : need) {
                pool.execute(() -> {
                    try {
                        hydrateOneTmdb(app, it, key);
                    } finally {
                        latch.countDown();
                    }
                });
            }
            latch.await(15, TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
    }

    private static void hydrateOneTmdb(Context app, Nuvio.Item it, String tmdbKey) {
        String mediaPath = ("series".equalsIgnoreCase(it.type) || "tv".equalsIgnoreCase(it.type)) ? "tv" : "movie";
        File mf = cacheFile(app, "tmdb_" + mediaPath + "_" + it.tmdbId + ".json");
        String body = readFreshText(mf, TMDB_META_TTL_MS);
        if (body == null) {
            try {
                String url = "https://api.themoviedb.org/3/" + mediaPath + "/" + it.tmdbId
                        + "?api_key=" + tmdbKey + "&append_to_response=images&include_image_language=en,null";
                body = Http.get(url, 6000, 8000);
                if (!TextUtils.isEmpty(body)) writeText(mf, body);
            } catch (Throwable ignored) {}
        }
        if (TextUtils.isEmpty(body)) return;
        try {
            JSONObject o = new JSONObject(body);
            String bp = o.optString("backdrop_path", "").trim();
            String pp = o.optString("poster_path", "").trim();
            if (!bp.isEmpty() && !"null".equals(bp)) {
                it.poster = "https://image.tmdb.org/t/p/w1280" + bp;
                it.thumb = "https://image.tmdb.org/t/p/w780" + bp;
            }
            if (!pp.isEmpty() && !"null".equals(pp)) {
                it.posterTall = "https://image.tmdb.org/t/p/w342" + pp;
                if (TextUtils.isEmpty(it.poster)) it.poster = "https://image.tmdb.org/t/p/w780" + pp;
                if (TextUtils.isEmpty(it.thumb)) it.thumb = it.posterTall;
            }
            double vote = o.optDouble("vote_average", 0.0);
            if (vote > 0.1 && TextUtils.isEmpty(it.rating)) {
                it.rating = String.format(Locale.US, "\u2605 %.1f", vote);
            }
            String ov = o.optString("overview", "").trim();
            if (!ov.isEmpty() && TextUtils.isEmpty(it.desc)) it.desc = ov;
            JSONArray gs = o.optJSONArray("genres");
            if (gs != null && gs.length() > 0 && TextUtils.isEmpty(it.genre)) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < Math.min(2, gs.length()); i++) {
                    JSONObject g = gs.optJSONObject(i);
                    String gn = g == null ? "" : g.optString("name", "").trim();
                    if (!gn.isEmpty()) {
                        if (sb.length() > 0) sb.append(", ");
                        sb.append(gn);
                    }
                }
                if (sb.length() > 0) it.genre = sb.toString();
            }
            JSONObject imgs = o.optJSONObject("images");
            JSONArray logos = imgs == null ? null : imgs.optJSONArray("logos");
            if (logos != null && logos.length() > 0) {
                JSONObject first = logos.optJSONObject(0);
                String lp = first == null ? "" : first.optString("file_path", "").trim();
                if (!lp.isEmpty() && !"null".equals(lp)) {
                    it.logo = "https://image.tmdb.org/t/p/w500" + lp;
                }
            }
        } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------------ Disk Snapshot Cache

    private static String profileKey(Context c) {
        String id = Profiles.activeId(c);
        return TextUtils.isEmpty(id) ? Profiles.DEFAULT_ID : id;
    }

    private static File cacheDir(Context c) {
        File d = new File(c.getCacheDir(), "trakt");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static File cacheFile(Context c, String name) {
        return new File(cacheDir(c), name);
    }

    private static void clearProfileDiskCache(Context c) {
        String pid = profileKey(c);
        File[] files = cacheDir(c).listFiles();
        if (files == null) return;
        for (File f : files) {
            String n = f.getName();
            if (n.contains("_" + pid + ".") || n.contains("_" + pid + "_")) f.delete();
        }
    }

    private static void writeCachedItems(File f, List<Nuvio.Item> items) {
        try {
            JSONArray arr = new JSONArray();
            for (Nuvio.Item it : items) {
                JSONObject o = new JSONObject();
                o.put("type", it.type == null ? "movie" : it.type);
                o.put("tmdbId", it.tmdbId);
                o.put("imdbId", it.imdbId == null ? "" : it.imdbId);
                o.put("title", it.title == null ? "" : it.title);
                o.put("episode", it.episode == null ? "" : it.episode);
                o.put("year", it.year == null ? "" : it.year);
                o.put("genre", it.genre == null ? "" : it.genre);
                o.put("rating", it.rating == null ? "" : it.rating);
                o.put("desc", it.desc == null ? "" : it.desc);
                o.put("poster", it.poster == null ? "" : it.poster);
                o.put("posterTall", it.posterTall == null ? "" : it.posterTall);
                o.put("thumb", it.thumb == null ? "" : it.thumb);
                o.put("logo", it.logo == null ? "" : it.logo);
                o.put("durationMs", it.durationMs);
                o.put("positionMs", it.positionMs);
                o.put("engaged", it.engaged);
                o.put("watchNext", it.watchNext);
                o.put("watchNextType", it.watchNextType);
                o.put("newEpisode", it.newEpisode);
                o.put("progressPct", it.progressPct);
                o.put("traktPlaybackId", it.traktPlaybackId);
                o.put("traktShowId", it.traktShowId == null ? "" : it.traktShowId);
                o.put("seasonNum", it.seasonNum);
                o.put("episodeNum", it.episodeNum);
                arr.put(o);
            }
            writeText(f, arr.toString());
        } catch (Throwable ignored) {}
    }

    private static List<Nuvio.Item> readCachedItems(File f) {
        String raw = readText(f);
        if (TextUtils.isEmpty(raw)) return null;
        try {
            JSONArray arr = new JSONArray(raw);
            List<Nuvio.Item> out = new ArrayList<>(arr.length());
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Nuvio.Item it = new Nuvio.Item();
                it.type = o.optString("type", "movie");
                it.tmdbId = o.optLong("tmdbId", 0L);
                it.imdbId = emptyToNull(o.optString("imdbId", ""));
                it.title = o.optString("title", "");
                it.episode = emptyToNull(o.optString("episode", ""));
                it.year = emptyToNull(o.optString("year", ""));
                it.genre = emptyToNull(o.optString("genre", ""));
                it.rating = emptyToNull(o.optString("rating", ""));
                it.desc = emptyToNull(o.optString("desc", ""));
                it.poster = emptyToNull(o.optString("poster", ""));
                it.posterTall = emptyToNull(o.optString("posterTall", ""));
                it.thumb = emptyToNull(o.optString("thumb", ""));
                it.logo = emptyToNull(o.optString("logo", ""));
                it.durationMs = o.optLong("durationMs", 0L);
                it.positionMs = o.optLong("positionMs", 0L);
                it.engaged = o.optLong("engaged", 0L);
                it.watchNext = o.optBoolean("watchNext", false);
                it.watchNextType = o.optInt("watchNextType", -1);
                it.newEpisode = o.optBoolean("newEpisode", false);
                it.progressPct = (float) o.optDouble("progressPct", 0.0);
                it.traktPlaybackId = o.optLong("traktPlaybackId", 0L);
                it.traktShowId = emptyToNull(o.optString("traktShowId", ""));
                it.seasonNum = o.optInt("seasonNum", 0);
                it.episodeNum = o.optInt("episodeNum", 0);
                if (!TextUtils.isEmpty(it.title)) out.add(it);
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }

    private static String readFreshText(File f, long ttlMs) {
        if (f == null || !f.exists() || f.length() == 0) return null;
        if (System.currentTimeMillis() - f.lastModified() >= ttlMs) return null;
        return readText(f);
    }

    private static String readText(File f) {
        if (f == null || !f.exists() || f.length() == 0) return null;
        try (InputStream in = new FileInputStream(f)) {
            return readAll(in);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeText(File f, String text) {
        if (f == null || text == null) return;
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try (OutputStream os = new FileOutputStream(tmp)) {
            os.write(text.getBytes(StandardCharsets.UTF_8));
            os.flush();
        } catch (Throwable t) {
            tmp.delete();
            return;
        }
        if (f.exists()) f.delete();
        if (!tmp.renameTo(f)) tmp.delete();
    }

    // ------------------------------------------------------------------ Milestone 3 Writes & Freshness

    static boolean isInCachedWatchlist(Context c, Nuvio.Item it) {
        if (it == null || !isConnected(c)) return false;
        List<Nuvio.Item> cached = loadCachedWatchlist(c);
        if (cached == null) return false;
        String key = Logic.dedupKey(it);
        for (Nuvio.Item x : cached) {
            if (key.equals(Logic.dedupKey(x))) return true;
        }
        return false;
    }

    static List<Nuvio.Item> updateCachedWatchlist(Context c, Nuvio.Item it, boolean add) {
        List<Nuvio.Item> cur = loadCachedWatchlist(c);
        List<Nuvio.Item> next = Logic.applyOptimisticWatchlist(cur, it, add);
        writeCachedItems(cacheFile(c, "wl_" + profileKey(c) + ".json"), next);
        return next;
    }

    static void invalidateWatchlistCache(Context c) {
        cacheFile(c, "wl_" + profileKey(c) + ".json").delete();
    }

    static void invalidateContinueCache(Context c) {
        cacheFile(c, "cw_" + profileKey(c) + ".json").delete();
    }

    static void invalidateHiddenCache(Context c) {
        cacheFile(c, "hidden_" + profileKey(c) + ".json").delete();
    }

    static void invalidateShowProgress(Context c, String traktShowId) {
        if (!TextUtils.isEmpty(traktShowId)) {
            cacheFile(c, "prog_" + profileKey(c) + "_" + traktShowId + ".json").delete();
            return;
        }
        // When invoked from a non-Trakt tile (e.g. Xperience/Details) without traktShowId,
        // drop cached per-show progress files for this profile so Up Next stays accurate.
        File dir = cacheDir(c);
        String pfx = "prog_" + profileKey(c) + "_";
        File[] fs = dir.listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (f.getName().startsWith(pfx)) f.delete();
            }
        }
    }

    private static void bumpRev(Context c) {
        SharedPreferences p = U.prefs(c);
        p.edit().putInt(U.P_TRAKT_REV, p.getInt(U.P_TRAKT_REV, 0) + 1).apply();
    }

    private static JSONObject idsJson(Nuvio.Item it) throws Exception {
        JSONObject ids = new JSONObject();
        if (it.tmdbId > 0) ids.put("tmdb", it.tmdbId);
        if (!TextUtils.isEmpty(it.imdbId) && it.imdbId.startsWith("tt")) ids.put("imdb", it.imdbId);
        if (!TextUtils.isEmpty(it.traktShowId) && "series".equalsIgnoreCase(it.type)) {
            try { ids.put("trakt", Long.parseLong(it.traktShowId)); } catch (Throwable ignored) {}
        }
        return ids;
    }

    static void addToWatchlist(Context c, final Nuvio.Item it, final WriteCb cb) {
        watchlistWrite(c, it, true, cb);
    }

    static void removeFromWatchlist(Context c, final Nuvio.Item it, final WriteCb cb) {
        watchlistWrite(c, it, false, cb);
    }

    private static void watchlistWrite(Context c, final Nuvio.Item it, final boolean add, final WriteCb cb) {
        final Context app = c.getApplicationContext();
        final String path = add ? "/sync/watchlist" : "/sync/watchlist/remove";
        enqueueWrite(app, "POST", path, () -> {
            JSONObject ids = idsJson(it);
            if (ids.length() == 0) return null;
            JSONArray arr = new JSONArray().put(new JSONObject().put("ids", ids));
            boolean isShow = "series".equalsIgnoreCase(it.type) || "tv".equalsIgnoreCase(it.type);
            return new JSONObject().put(isShow ? "shows" : "movies", arr).toString();
        }, (ok, code) -> {
            Log.i(TAG, (add ? "watchlist/add" : "watchlist/remove") + " HTTP " + code);
            if (ok) {
                updateCachedWatchlist(app, it, add);
                bumpRev(app);
            }
            if (cb != null) U.MAIN.post(() -> cb.done(ok, code));
        });
    }

    static void markMovieWatched(Context c, final Nuvio.Item it, final WriteCb cb) {
        final Context app = c.getApplicationContext();
        enqueueWrite(app, "POST", "/sync/history", () -> {
            JSONObject ids = idsJson(it);
            if (ids.length() == 0) return null;
            return new JSONObject().put("movies", new JSONArray().put(new JSONObject().put("ids", ids))).toString();
        }, (ok, code) -> {
            Log.i(TAG, "history/add movie HTTP " + code);
            if (ok) {
                invalidateContinueCache(app);
                bumpRev(app);
            }
            if (cb != null) U.MAIN.post(() -> cb.done(ok, code));
        });
    }

    static void markEpisodeWatched(Context c, final Nuvio.Item it, final int season, final int episode, final WriteCb cb) {
        episodeHistoryWrite(c, it, season, episode, true, cb);
    }

    static void removeEpisodeFromHistory(Context c, final Nuvio.Item it, final int season, final int episode, final WriteCb cb) {
        episodeHistoryWrite(c, it, season, episode, false, cb);
    }

    private static void episodeHistoryWrite(Context c, final Nuvio.Item it, final int season, final int episode,
                                            final boolean add, final WriteCb cb) {
        final Context app = c.getApplicationContext();
        final String path = add ? "/sync/history" : "/sync/history/remove";
        enqueueWrite(app, "POST", path, () -> {
            JSONObject ids = idsJson(it);
            if (ids.length() == 0 || season <= 0 || episode <= 0) return null;
            JSONObject epObj = new JSONObject().put("number", episode);
            JSONObject sObj = new JSONObject().put("number", season).put("episodes", new JSONArray().put(epObj));
            JSONObject showObj = new JSONObject().put("ids", ids).put("seasons", new JSONArray().put(sObj));
            return new JSONObject().put("shows", new JSONArray().put(showObj)).toString();
        }, (ok, code) -> {
            Log.i(TAG, (add ? "history/add" : "history/remove") + " S" + season + "E" + episode + " HTTP " + code);
            if (ok) {
                invalidateShowProgress(app, it.traktShowId);
                invalidateContinueCache(app);
                bumpRev(app);
            }
            if (cb != null) U.MAIN.post(() -> cb.done(ok, code));
        });
    }

    static void markSeasonWatched(Context c, final Nuvio.Item it, final int season, final WriteCb cb) {
        final Context app = c.getApplicationContext();
        enqueueWrite(app, "POST", "/sync/history", () -> {
            JSONObject ids = idsJson(it);
            if (ids.length() == 0 || season <= 0) return null;
            JSONObject sObj = new JSONObject().put("number", season);
            JSONObject showObj = new JSONObject().put("ids", ids).put("seasons", new JSONArray().put(sObj));
            return new JSONObject().put("shows", new JSONArray().put(showObj)).toString();
        }, (ok, code) -> {
            Log.i(TAG, "history/add season " + season + " HTTP " + code);
            if (ok) {
                invalidateShowProgress(app, it.traktShowId);
                invalidateContinueCache(app);
                bumpRev(app);
            }
            if (cb != null) U.MAIN.post(() -> cb.done(ok, code));
        });
    }

    static void removePlayback(Context c, final long playbackId, final WriteCb cb) {
        final Context app = c.getApplicationContext();
        enqueueWrite(app, "DELETE", "/sync/playback/" + playbackId, null, (ok, code) -> {
            Log.i(TAG, "playback/delete HTTP " + code);
            if (ok) {
                invalidateContinueCache(app);
                bumpRev(app);
            }
            if (cb != null) U.MAIN.post(() -> cb.done(ok, code));
        });
    }

    static void hideShowFromProgress(Context c, final Nuvio.Item it, final WriteCb cb) {
        final Context app = c.getApplicationContext();
        enqueueWrite(app, "POST", "/users/hidden/progress_watched", () -> {
            JSONObject ids = idsJson(it);
            if (ids.length() == 0) return null;
            return new JSONObject().put("shows", new JSONArray().put(new JSONObject().put("ids", ids))).toString();
        }, (ok, code) -> {
            Log.i(TAG, "hidden/progress_watched HTTP " + code);
            if (ok) {
                invalidateHiddenCache(app);
                invalidateContinueCache(app);
                bumpRev(app);
            }
            if (cb != null) U.MAIN.post(() -> cb.done(ok, code));
        });
    }

    /** Returns cached or fetched number of seasons for a TMDB TV show (1..30) for "Mark season watched". */
    static int fetchShowSeasonCount(Context c, long tmdbId) {
        if (tmdbId <= 0) return 0;
        File mf = cacheFile(c, "tmdb_tv_" + tmdbId + ".json");
        String body = readFreshText(mf, TMDB_META_TTL_MS);
        if (body == null) {
            String key = Streaming.tmdbKey(c);
            if (!TextUtils.isEmpty(key)) {
                try {
                    body = Http.get("https://api.themoviedb.org/3/tv/" + tmdbId + "?api_key=" + key, 5000, 7000);
                    if (!TextUtils.isEmpty(body)) writeText(mf, body);
                } catch (Throwable ignored) {}
            }
        }
        if (TextUtils.isEmpty(body)) return 0;
        try {
            return Math.max(0, Math.min(30, new JSONObject(body).optInt("number_of_seasons", 0)));
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * Checks GET /sync/last_activities (throttled to at most once per 60s unless force=true)
     * and returns which categories changed since the last saved snapshot. Returns null when throttled/offline.
     */
    static ActivityDiff checkLastActivities(Context c, boolean force) {
        if (!isConnected(c)) return null;
        long now = System.currentTimeMillis();
        if (!force && !Logic.shouldCheckActivities(lastActivitiesCheckMs, now)) return null;
        lastActivitiesCheckMs = now;
        String body = apiGet(c, "/sync/last_activities");
        if (TextUtils.isEmpty(body)) return null;
        try {
            JSONObject root = new JSONObject(body);
            JSONObject ep = root.optJSONObject("episodes");
            JSONObject mv = root.optJSONObject("movies");
            JSONObject wl = root.optJSONObject("watchlist");
            String epPaused = ep == null ? "" : ep.optString("paused_at", "");
            String mvPaused = mv == null ? "" : mv.optString("paused_at", "");
            String pausedAt = epPaused + "|" + mvPaused;
            String epWatched = ep == null ? "" : ep.optString("watched_at", "");
            String mvWatched = mv == null ? "" : mv.optString("watched_at", "");
            String wlUpdated = wl == null ? "" : wl.optString("updated_at", "");
            Activities next = new Activities(pausedAt, epWatched, mvWatched, wlUpdated);

            File af = cacheFile(c, "act_" + profileKey(c) + ".json");
            Activities prev = readActivities(af);
            ActivityDiff diff = Logic.diffActivities(prev, next);
            writeActivities(af, next);
            Log.i(TAG, "last_activities diff: pb=" + diff.playbackChanged
                    + " watched=" + diff.watchedChanged + " wl=" + diff.watchlistChanged);
            return diff;
        } catch (Throwable t) {
            Log.w(TAG, "last_activities parse error: " + t.getClass().getSimpleName());
            return null;
        }
    }

    private static Activities readActivities(File f) {
        String raw = readText(f);
        if (TextUtils.isEmpty(raw)) return null;
        try {
            JSONObject o = new JSONObject(raw);
            return new Activities(
                    o.optString("pausedAt", ""),
                    o.optString("episodesWatchedAt", ""),
                    o.optString("moviesWatchedAt", ""),
                    o.optString("watchlistUpdatedAt", ""));
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeActivities(File f, Activities a) {
        try {
            JSONObject o = new JSONObject()
                    .put("pausedAt", a.pausedAt)
                    .put("episodesWatchedAt", a.episodesWatchedAt)
                    .put("moviesWatchedAt", a.moviesWatchedAt)
                    .put("watchlistUpdatedAt", a.watchlistUpdatedAt);
            writeText(f, o.toString());
        } catch (Throwable ignored) {}
    }

    private interface PayloadSupplier { String build() throws Exception; }

    private static void enqueueWrite(final Context app, final String method, final String path,
                                     final PayloadSupplier bodySupplier, final WriteCb internalCb) {
        WRITE_EXEC.execute(() -> {
            if (debugOffline || !isConnected(app)) {
                internalCb.done(false, 0);
                return;
            }
            String cid = clientId(app);
            String token = ensureValidToken(app);
            if (TextUtils.isEmpty(cid) || TextUtils.isEmpty(token)) {
                internalCb.done(false, 0);
                return;
            }
            String json = null;
            if (bodySupplier != null) {
                try {
                    json = bodySupplier.build();
                } catch (Throwable t) {
                    internalCb.done(false, 0);
                    return;
                }
                if (TextUtils.isEmpty(json)) {
                    internalCb.done(false, 0);
                    return;
                }
            }
            long delay = Logic.computeWriteDelayMs(lastWriteAtMs, System.currentTimeMillis(), WRITE_MIN_INTERVAL_MS);
            if (delay > 0L) {
                try { Thread.sleep(delay); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            }
            HttpResult r = executeWrite(method, API_BASE + path, json, cid, token);
            lastWriteAtMs = System.currentTimeMillis();
            if (r.code == 401 && refreshNow(app)) {
                token = U.prefs(app).getString(U.P_TRAKT_ACCESS, "").trim();
                if (!TextUtils.isEmpty(token)) {
                    r = executeWrite(method, API_BASE + path, json, cid, token);
                    lastWriteAtMs = System.currentTimeMillis();
                }
            }
            for (int retry = 0; retry < 2 && r.code == 429; retry++) {
                long waitMs = Logic.parseRetryAfterMs(r.retryAfter);
                Log.w(TAG, "write 429 rate-limited, retrying in " + waitMs + "ms");
                try { Thread.sleep(waitMs); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
                r = executeWrite(method, API_BASE + path, json, cid, token);
                lastWriteAtMs = System.currentTimeMillis();
            }
            boolean ok = r.code >= 200 && r.code < 300;
            internalCb.done(ok, r.code);
        });
    }

    private static HttpResult executeWrite(String method, String url, String json, String cid, String token) {
        if ("DELETE".equals(method)) return httpDelete(url, cid, token);
        return httpPostJson(url, json == null ? "{}" : json, cid, token);
    }

    // ------------------------------------------------------------------ HTTP helpers (never log tokens/headers)

    private static final class HttpResult {
        final int code;
        final String body;
        final String retryAfter;
        HttpResult(int code, String body) { this(code, body, null); }
        HttpResult(int code, String body, String retryAfter) {
            this.code = code; this.body = body; this.retryAfter = retryAfter;
        }
    }

    private static HttpResult httpDelete(String url, String clientId, String bearerToken) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setRequestMethod("DELETE");
            con.setConnectTimeout(8000);
            con.setReadTimeout(12000);
            con.setRequestProperty("Accept", "application/json");
            con.setRequestProperty("User-Agent", USER_AGENT);
            con.setRequestProperty("trakt-api-version", "2");
            con.setRequestProperty("trakt-api-key", clientId);
            con.setRequestProperty("Authorization", "Bearer " + bearerToken);
            int code = con.getResponseCode();
            String ra = con.getHeaderField("Retry-After");
            InputStream in = code >= 200 && code < 400 ? con.getInputStream() : con.getErrorStream();
            return new HttpResult(code, readAll(in), ra);
        } catch (Throwable t) {
            Log.w(TAG, "httpDelete error: " + t.getClass().getSimpleName());
            return new HttpResult(0, null, null);
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static HttpResult httpPostJson(String url, String jsonBody, String clientId, String bearerToken) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setRequestMethod("POST");
            con.setConnectTimeout(8000);
            con.setReadTimeout(12000);
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/json");
            con.setRequestProperty("Accept", "application/json");
            con.setRequestProperty("User-Agent", USER_AGENT);
            if (!TextUtils.isEmpty(clientId)) {
                con.setRequestProperty("trakt-api-version", "2");
                con.setRequestProperty("trakt-api-key", clientId);
            }
            if (!TextUtils.isEmpty(bearerToken)) {
                con.setRequestProperty("Authorization", "Bearer " + bearerToken);
            }
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            con.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = con.getOutputStream()) {
                os.write(bytes);
            }
            int code = con.getResponseCode();
            String ra = con.getHeaderField("Retry-After");
            InputStream in = code >= 200 && code < 400 ? con.getInputStream() : con.getErrorStream();
            return new HttpResult(code, readAll(in), ra);
        } catch (Throwable t) {
            Log.w(TAG, "httpPost error: " + t.getClass().getSimpleName());
            return new HttpResult(0, null);
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static HttpResult httpApiGet(String url, String clientId, String bearerToken) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setRequestMethod("GET");
            con.setConnectTimeout(8000);
            con.setReadTimeout(12000);
            con.setRequestProperty("Content-Type", "application/json");
            con.setRequestProperty("Accept", "application/json");
            con.setRequestProperty("User-Agent", USER_AGENT);
            con.setRequestProperty("trakt-api-version", "2");
            con.setRequestProperty("trakt-api-key", clientId);
            con.setRequestProperty("Authorization", "Bearer " + bearerToken);
            int code = con.getResponseCode();
            String ra = con.getHeaderField("Retry-After");
            InputStream in = code >= 200 && code < 400 ? con.getInputStream() : con.getErrorStream();
            return new HttpResult(code, readAll(in), ra);
        } catch (Throwable t) {
            Log.w(TAG, "httpGet error: " + t.getClass().getSimpleName());
            return new HttpResult(0, null);
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static String readAll(InputStream in) {
        if (in == null) return null;
        try (InputStream s = in) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = s.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }
}
