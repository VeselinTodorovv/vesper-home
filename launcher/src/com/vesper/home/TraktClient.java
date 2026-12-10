package com.vesper.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Trakt OAuth2 Device Code client (public client — PKCE/secret-less, never uses client_secret).
 * App-level client_id is global; access_token, refresh_token, expires_at, and username are stored
 * per Vesper profile via {@link Profiles#PERSONAL_STRINGS}.
 */
final class TraktClient {
    private static final String TAG = "VesperTrakt";
    private static final String API_BASE = "https://api.trakt.tv";
    private static final String USER_AGENT = "VesperHome/1.0 (Android TV)";
    static final long REFRESH_MARGIN_MS = 5 * 60_000L;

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
        /** "ok", "pending", "slow_down", "expired", "denied", "used", "invalid", "error" */
        final String status;
        final String username;

        PollResult(String status, String username) {
            this.status = status;
            this.username = username;
        }
    }

    /** Pure host-JVM testable payload builders, expiry math, and poll status mapping. */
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
    }

    private static final Object REFRESH_LOCK = new Object();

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
                .apply();
    }

    private static void saveTokens(Context c, String access, String refresh, long expiresInSec) {
        long exp = Logic.computeExpiresAt(System.currentTimeMillis(), expiresInSec);
        SharedPreferences.Editor ed = U.prefs(c).edit()
                .putString(U.P_TRAKT_ACCESS, access)
                .putString(U.P_TRAKT_EXPIRES, Long.toString(exp));
        if (!TextUtils.isEmpty(refresh)) {
            ed.putString(U.P_TRAKT_REFRESH, refresh);
        }
        ed.apply();
    }

    /** Step 1 of Device Code flow: request user_code + verification_url using client_id only. */
    static DeviceCode requestDeviceCode(Context c) {
        String cid = clientId(c);
        if (TextUtils.isEmpty(cid)) return null;
        HttpResult r = httpPostJson(API_BASE + "/oauth/device/code", Logic.buildDeviceCodeJson(cid));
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

    /** Step 2 of Device Code flow: poll /oauth/device/token with code + client_id (no secret). */
    static PollResult pollDeviceToken(Context c, String deviceCode) {
        String cid = clientId(c);
        if (TextUtils.isEmpty(cid) || TextUtils.isEmpty(deviceCode)) {
            return new PollResult("error", null);
        }
        HttpResult r = httpPostJson(API_BASE + "/oauth/device/token", Logic.buildDeviceTokenJson(deviceCode, cid));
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

    /** Refreshes the active profile's Trakt token using grant_type=refresh_token + client_id (no secret). */
    static boolean refreshNow(Context c) {
        synchronized (REFRESH_LOCK) {
            String cid = clientId(c);
            String rt = U.prefs(c).getString(U.P_TRAKT_REFRESH, "").trim();
            if (TextUtils.isEmpty(cid) || TextUtils.isEmpty(rt)) return false;
            HttpResult r = httpPostJson(API_BASE + "/oauth/token", Logic.buildRefreshJson(rt, cid));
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

    /** Returns a valid access token for the active profile, refreshing proactively when near/past expiry. */
    static String ensureValidToken(Context c) {
        SharedPreferences p = U.prefs(c);
        String at = p.getString(U.P_TRAKT_ACCESS, "").trim();
        long exp = Logic.parseExpiresAt(p.getString(U.P_TRAKT_EXPIRES, ""));
        if (TextUtils.isEmpty(at) || Logic.needsRefresh(exp, System.currentTimeMillis())) {
            if (!refreshNow(c)) {
                return TextUtils.isEmpty(at) ? null : at;
            }
            at = U.prefs(c).getString(U.P_TRAKT_ACCESS, "").trim();
        }
        return TextUtils.isEmpty(at) ? null : at;
    }

    /** Authenticated GET against Trakt API v2 with automatic single retry after refresh on HTTP 401. */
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

    /** Fetches GET /users/settings and persists the active profile's Trakt username. */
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

    /** Revokes the active profile's token at POST /oauth/revoke (no secret) and clears local tokens. */
    static boolean disconnect(Context c) {
        String cid = clientId(c);
        String at = U.prefs(c).getString(U.P_TRAKT_ACCESS, "").trim();
        boolean revoked = false;
        if (!TextUtils.isEmpty(cid) && !TextUtils.isEmpty(at)) {
            HttpResult r = httpPostJson(API_BASE + "/oauth/revoke", Logic.buildRevokeJson(at, cid));
            revoked = (r.code == 200);
            Log.i(TAG, "oauth/revoke HTTP " + r.code);
        }
        clearTokens(c);
        return revoked;
    }

    // ------------------------------------------------------------------ HTTP helpers (never log tokens/headers)

    private static final class HttpResult {
        final int code;
        final String body;
        HttpResult(int code, String body) { this.code = code; this.body = body; }
    }

    private static HttpResult httpPostJson(String url, String jsonBody) {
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
            byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
            con.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = con.getOutputStream()) {
                os.write(bytes);
            }
            int code = con.getResponseCode();
            InputStream in = code >= 200 && code < 400 ? con.getInputStream() : con.getErrorStream();
            return new HttpResult(code, readAll(in));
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
            InputStream in = code >= 200 && code < 400 ? con.getInputStream() : con.getErrorStream();
            return new HttpResult(code, readAll(in));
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
