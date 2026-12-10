package com.vesper.home;

import android.content.Context;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Zero-auth LRCLIB synced & plain lyrics client with disk caching and LRC timestamp parser.
 * Queries https://lrclib.net/api/get (falling back to /api/search when album tags differ),
 * caches hits for 30 days and misses for 7 days in cacheDir/lyrics/, and never blocks the UI thread.
 */
final class LyricsClient {
    private static final String TAG = "VesperLyrics";
    private static final String API_BASE = "https://lrclib.net/api";
    private static final String USER_AGENT = "VesperHome/1.0 (Android TV)";
    private static final long HIT_TTL_MS = 30L * 24 * 60 * 60_000L;
    private static final long MISS_TTL_MS = 7L * 24 * 60 * 60_000L;
    private static final int MAX_CACHE_FILES = 200;

    static final class Line {
        final long timeMs;
        final String text;
        Line(long timeMs, String text) {
            this.timeMs = timeMs;
            this.text = text;
        }
    }

    static final class Result {
        final List<Line> synced;
        final String plain;
        final boolean instrumental;

        Result(List<Line> synced, String plain, boolean instrumental) {
            this.synced = synced == null ? Collections.emptyList() : Collections.unmodifiableList(synced);
            this.plain = plain == null ? "" : plain.trim();
            this.instrumental = instrumental;
        }

        boolean hasSynced() { return !synced.isEmpty(); }
        boolean hasPlain() { return !plain.isEmpty(); }
    }

    static final class Candidate {
        final Result result;
        final double durationSec;
        Candidate(Result result, double durationSec) {
            this.result = result;
            this.durationSec = durationSec;
        }
    }

    interface Callback {
        void onResult(Result result);
    }

    /** Pure, JVM-testable LRC parsing, active-line lookup, and LRCLIB response selection. */
    static final class Logic {
        private static final Pattern TIME_TAG = Pattern.compile("\\[(\\d{1,3}):(\\d{2})(?:\\.(\\d{1,3}))?\\]");
        private static final Pattern OFFSET_TAG = Pattern.compile("(?i)\\[offset:\\s*([+-]?\\d+)\\s*\\]");

        private Logic() {}

        static List<Line> parseLrc(String lrc) {
            if (lrc == null || lrc.trim().isEmpty()) return Collections.emptyList();
            long offsetMs = 0L;
            String[] rawLines = lrc.replace("\r\n", "\n").replace('\r', '\n').split("\n");
            for (String line : rawLines) {
                Matcher om = OFFSET_TAG.matcher(line);
                if (om.find()) {
                    try { offsetMs = Long.parseLong(om.group(1)); } catch (Throwable ignored) {}
                }
            }
            List<Line> out = new ArrayList<>();
            for (String raw : rawLines) {
                Matcher m = TIME_TAG.matcher(raw);
                List<Long> times = new ArrayList<>(2);
                int lastEnd = -1;
                while (m.find()) {
                    long mins = Long.parseLong(m.group(1));
                    long secs = Long.parseLong(m.group(2));
                    String frac = m.group(3);
                    long ms = 0L;
                    if (frac != null) {
                        if (frac.length() == 1) ms = Long.parseLong(frac) * 100L;
                        else if (frac.length() == 2) ms = Long.parseLong(frac) * 10L;
                        else ms = Long.parseLong(frac);
                    }
                    long total = Math.max(0L, mins * 60_000L + secs * 1000L + ms - offsetMs);
                    times.add(total);
                    lastEnd = m.end();
                }
                if (times.isEmpty()) continue;
                String text = raw.substring(Math.max(0, lastEnd)).trim();
                if (text.isEmpty()) continue;
                for (long t : times) {
                    out.add(new Line(t, text));
                }
            }
            Collections.sort(out, (a, b) -> Long.compare(a.timeMs, b.timeMs));
            return out;
        }

        /** Binary search returning the highest index with timeMs <= positionMs, or -1 before the first line. */
        static int findActiveLineIndex(List<Line> lines, long positionMs) {
            if (lines == null || lines.isEmpty() || positionMs < lines.get(0).timeMs) return -1;
            int lo = 0, hi = lines.size() - 1, ans = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (lines.get(mid).timeMs <= positionMs) {
                    ans = mid;
                    lo = mid + 1;
                } else {
                    hi = mid - 1;
                }
            }
            return ans;
        }

        static Result buildResult(String syncedRaw, String plainRaw, boolean instrumental) {
            List<Line> lines = parseLrc(syncedRaw);
            String plain = plainRaw == null ? "" : plainRaw.trim();
            if (!instrumental && lines.isEmpty() && plain.isEmpty()) return null;
            return new Result(lines, plain, instrumental);
        }

        static Result parseLrclibObject(JSONObject o) {
            if (o == null) return null;
            boolean instrumental = o.optBoolean("instrumental", false);
            String syncedRaw = o.isNull("syncedLyrics") ? "" : o.optString("syncedLyrics", "");
            String plainRaw = o.isNull("plainLyrics") ? "" : o.optString("plainLyrics", "");
            return buildResult(syncedRaw, plainRaw, instrumental);
        }

        static Result parseLrclibResponse(String json) {
            if (json == null || json.trim().isEmpty()) return null;
            try {
                return parseLrclibObject(new JSONObject(json));
            } catch (Throwable t) {
                return null;
            }
        }

        /** Pure JVM-testable candidate picker: prefers synced lyrics & duration within 8s tolerance. */
        static Result pickBestCandidate(List<Candidate> cands, long targetDurationSec) {
            if (cands == null || cands.isEmpty()) return null;
            Result bestSynced = null;
            double bestSyncedDiff = Double.MAX_VALUE;
            Result bestPlain = null;
            double bestPlainDiff = Double.MAX_VALUE;
            for (Candidate c : cands) {
                if (c == null || c.result == null) continue;
                double diff = (targetDurationSec > 0 && c.durationSec > 0) ? Math.abs(c.durationSec - targetDurationSec) : 0.0;
                if (targetDurationSec > 0 && c.durationSec > 0 && diff > 8.0) continue;
                if (c.result.hasSynced()) {
                    if (diff < bestSyncedDiff) {
                        bestSyncedDiff = diff;
                        bestSynced = c.result;
                    }
                } else if (c.result.hasPlain() || c.result.instrumental) {
                    if (diff < bestPlainDiff) {
                        bestPlainDiff = diff;
                        bestPlain = c.result;
                    }
                }
            }
            return bestSynced != null ? bestSynced : bestPlain;
        }

        /** Picks best match from /api/search JSON array: prefers synced lyrics & duration within 8s. */
        static Result pickBestSearchResult(String jsonArray, long targetDurationSec) {
            if (jsonArray == null || jsonArray.trim().isEmpty()) return null;
            try {
                JSONArray arr = new JSONArray(jsonArray);
                List<Candidate> cands = new ArrayList<>(arr.length());
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    Result r = parseLrclibObject(o);
                    if (r != null) cands.add(new Candidate(r, o.optDouble("duration", -1.0)));
                }
                return pickBestCandidate(cands, targetDurationSec);
            } catch (Throwable t) {
                return null;
            }
        }

        static String cacheKey(String artist, String track, long durationSec) {
            String norm = normalize(artist) + "|" + normalize(track) + "|" + Math.max(0L, durationSec);
            try {
                MessageDigest md = MessageDigest.getInstance("MD5");
                byte[] d = md.digest(norm.getBytes(StandardCharsets.UTF_8));
                StringBuilder sb = new StringBuilder(32);
                for (byte b : d) sb.append(String.format(Locale.US, "%02x", b));
                return sb.toString();
            } catch (Throwable t) {
                return Integer.toHexString(norm.hashCode());
            }
        }

        private static String normalize(String s) {
            return s == null ? "" : s.trim().toLowerCase(Locale.US).replaceAll("\\s+", " ");
        }
    }

    private LyricsClient() {}

    static void fetchAsync(Context c, final String artist, final String track, final String album,
                           final long durationMs, final Callback cb) {
        if (cb == null) return;
        if (TextUtils.isEmpty(track) || TextUtils.isEmpty(artist)) {
            U.MAIN.post(() -> cb.onResult(null));
            return;
        }
        final Context app = c.getApplicationContext();
        final long durSec = durationMs > 0 ? Math.round(durationMs / 1000.0) : 0L;
        U.IO.execute(() -> {
            final Result res = fetchSync(app, artist, track, album, durSec);
            U.MAIN.post(() -> cb.onResult(res));
        });
    }

    private static Result fetchSync(Context app, String artist, String track, String album, long durSec) {
        String key = Logic.cacheKey(artist, track, durSec);
        File hitFile = cacheFile(app, key + ".json");
        File missFile = cacheFile(app, key + ".miss");

        String cached = readFresh(hitFile, HIT_TTL_MS);
        if (cached != null) {
            Result r = Logic.parseLrclibResponse(cached);
            if (r != null) return r;
        }
        if (missFile.exists() && System.currentTimeMillis() - missFile.lastModified() < MISS_TTL_MS) {
            return null;
        }

        try {
            StringBuilder q = new StringBuilder(API_BASE).append("/get?artist_name=")
                    .append(enc(artist)).append("&track_name=").append(enc(track));
            if (!TextUtils.isEmpty(album)) q.append("&album_name=").append(enc(album));
            if (durSec > 0) q.append("&duration=").append(durSec);

            HttpResp r = httpGet(q.toString());
            if (r.code == 200 && !TextUtils.isEmpty(r.body)) {
                Result parsed = Logic.parseLrclibResponse(r.body);
                if (parsed != null) {
                    writeCache(app, hitFile, r.body);
                    missFile.delete();
                    Log.i(TAG, "LRCLIB hit (/get): synced=" + parsed.hasSynced() + " plain=" + parsed.hasPlain());
                    return parsed;
                }
            }

            // Fallback to /api/search when album metadata differs (e.g. Remastered / Deluxe suffixes)
            if (r.code == 404 || r.code == 200) {
                String sq = API_BASE + "/search?artist_name=" + enc(artist) + "&track_name=" + enc(track);
                HttpResp sr = httpGet(sq);
                if (sr.code == 200 && !TextUtils.isEmpty(sr.body)) {
                    Result best = Logic.pickBestSearchResult(sr.body, durSec);
                    if (best != null) {
                        JSONObject norm = new JSONObject();
                        norm.put("instrumental", best.instrumental);
                        norm.put("plainLyrics", best.plain);
                        if (best.hasSynced()) {
                            StringBuilder lrcOut = new StringBuilder();
                            for (Line ln : best.synced) {
                                long m = ln.timeMs / 60_000L;
                                long s = (ln.timeMs % 60_000L) / 1000L;
                                long cs = (ln.timeMs % 1000L) / 10L;
                                lrcOut.append(String.format(Locale.US, "[%02d:%02d.%02d] %s\n", m, s, cs, ln.text));
                            }
                            norm.put("syncedLyrics", lrcOut.toString());
                        }
                        writeCache(app, hitFile, norm.toString());
                        missFile.delete();
                        Log.i(TAG, "LRCLIB hit (/search): synced=" + best.hasSynced() + " plain=" + best.hasPlain());
                        return best;
                    }
                }
                if (r.code == 404 && (sr.code == 200 || sr.code == 404)) {
                    writeCache(app, missFile, "404");
                    Log.i(TAG, "LRCLIB miss cached (404)");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "LRCLIB fetch error: " + t.getClass().getSimpleName());
        }
        return null;
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s == null ? "" : s.trim(), "UTF-8");
    }

    private static final class HttpResp {
        final int code;
        final String body;
        HttpResp(int code, String body) { this.code = code; this.body = body; }
    }

    private static HttpResp httpGet(String url) {
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setRequestMethod("GET");
            con.setConnectTimeout(6000);
            con.setReadTimeout(8000);
            con.setRequestProperty("Accept", "application/json");
            con.setRequestProperty("User-Agent", USER_AGENT);
            int code = con.getResponseCode();
            InputStream in = code >= 200 && code < 300 ? con.getInputStream() : con.getErrorStream();
            String body = in == null ? "" : readAll(in);
            return new HttpResp(code, body);
        } catch (Throwable t) {
            return new HttpResp(0, "");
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

    private static File cacheDir(Context c) {
        File d = new File(c.getCacheDir(), "lyrics");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    private static File cacheFile(Context c, String name) {
        return new File(cacheDir(c), name);
    }

    private static String readFresh(File f, long ttlMs) {
        if (f == null || !f.exists() || f.length() == 0) return null;
        if (System.currentTimeMillis() - f.lastModified() >= ttlMs) return null;
        try (InputStream in = new FileInputStream(f)) {
            return readAll(in);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeCache(Context c, File f, String content) {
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
        if (files == null || files.length <= MAX_CACHE_FILES) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified));
        int toDelete = files.length - MAX_CACHE_FILES;
        for (int i = 0; i < toDelete; i++) files[i].delete();
    }
}
