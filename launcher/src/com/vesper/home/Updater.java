package com.vesper.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.os.Build;
import android.text.TextUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Quiet once-a-day update checker and 1-click in-app updater (downloads VesperHome.apk from GitHub's
 * latest release, verifies ZIP magic + SHA-256 digest when published, checks that the APK is Vesper,
 * signed with the installed app's key and a higher version, and launches Android's native package
 * installer — no Downloader app required).
 */
final class Updater {
    static final String RELEASE_API = "https://api.github.com/repos/KC900/vesper-home/releases/tags/latest";
    static final String DEFAULT_APK_URL = "https://github.com/KC900/vesper-home/releases/download/latest/VesperHome.apk";
    private static final long CHECK_INTERVAL_MS = 24 * 3600_000L;
    private static final long MIN_APK_BYTES = 100_000L;
    private static final long MAX_APK_BYTES = 25L << 20;

    private static final String K_LATEST = "upd_latest";
    private static final String K_APK_URL = "upd_apk_url";
    private static final String K_APK_SHA = "upd_apk_sha";
    private static final String K_CHECKED_AT = "upd_checked_at";

    private static volatile boolean checking;
    private static volatile boolean downloading;

    private Updater() {}

    /** Pure host-JVM testable release metadata parsing & validation helpers. */
    static final class Meta {
        static final class Release {
            final String version;
            final String apkUrl;
            final String sha256;
            final long size;

            Release(String version, String apkUrl, String sha256, long size) {
                this.version = version;
                this.apkUrl = apkUrl;
                this.sha256 = sha256;
                this.size = size;
            }
        }

        private Meta() {}

        /** Extracts a dotted version like "1.3.3" from GitHub's release JSON (top-level "name" or "tag_name"). */
        static String parseVersion(String json) {
            if (json == null || json.isEmpty()) return "";
            Pattern verPat = Pattern.compile("(\\d+\\.\\d+(?:\\.\\d+)?)");
            for (String field : new String[] {"name", "tag_name"}) {
                String val = topLevelString(json, field);
                if (val != null) {
                    Matcher m = verPat.matcher(val);
                    if (m.find()) return m.group(1);
                }
            }
            return "";
        }

        /** Parses version and the VesperHome.apk asset (URL, size, sha256 digest) from GitHub release JSON. */
        static Release parseRelease(String json) {
            String ver = parseVersion(json);
            if (ver.isEmpty()) return null;
            String apkUrl = DEFAULT_APK_URL;
            String sha = "";
            long size = 0;
            String assetsRaw = topLevelRaw(json, "assets");
            if (assetsRaw != null) {
                for (String asset : splitArrayObjects(assetsRaw)) {
                    if (!"VesperHome.apk".equals(topLevelString(asset, "name"))) continue;
                    String candidate = topLevelString(asset, "browser_download_url");
                    if (candidate != null && isAllowedDownloadUrl(candidate)) apkUrl = candidate;
                    String digest = topLevelString(asset, "digest");
                    if (digest != null) {
                        Matcher dm = Pattern.compile("^sha256:([0-9a-fA-F]{64})$").matcher(digest.trim());
                        if (dm.matches()) sha = dm.group(1).toLowerCase(Locale.ROOT);
                    }
                    String sz = topLevelRaw(asset, "size");
                    if (sz != null) {
                        try { size = Long.parseLong(sz.trim()); } catch (NumberFormatException ignored) {}
                    }
                    break;
                }
            }
            return new Release(ver, apkUrl, sha, size);
        }

        /** Returns the decoded value of a top-level string field in a JSON object, or null. */
        private static String topLevelString(String obj, String key) {
            String raw = topLevelRaw(obj, key);
            if (raw == null || raw.length() < 2 || raw.charAt(0) != '"') return null;
            return decodeJsonString(raw, 0, raw.length());
        }

        /** Returns the raw JSON token of a top-level field in a JSON object (ignoring nested objects/arrays), or null. */
        private static String topLevelRaw(String obj, String wantKey) {
            if (obj == null) return null;
            int n = obj.length();
            int i = skipWs(obj, 0);
            if (i >= n || obj.charAt(i) != '{') return null;
            i++;
            while (i < n) {
                i = skipWs(obj, i);
                if (i >= n || obj.charAt(i) == '}') return null;
                if (obj.charAt(i) == ',') { i++; continue; }
                if (obj.charAt(i) != '"') return null;
                int keyEnd = scanJsonStringEnd(obj, i);
                if (keyEnd < 0) return null;
                String key = decodeJsonString(obj, i, keyEnd);
                i = skipWs(obj, keyEnd);
                if (i >= n || obj.charAt(i) != ':') return null;
                i = skipWs(obj, i + 1);
                if (i >= n) return null;
                int valStart = i;
                int valEnd = scanJsonValueEnd(obj, valStart);
                if (valEnd < 0) return null;
                if (wantKey.equals(key)) return obj.substring(valStart, valEnd);
                i = valEnd;
            }
            return null;
        }

        /** Splits a JSON array of objects into individual raw "{...}" element strings. */
        private static java.util.List<String> splitArrayObjects(String arr) {
            java.util.List<String> out = new java.util.ArrayList<>();
            if (arr == null) return out;
            int n = arr.length();
            int i = skipWs(arr, 0);
            if (i >= n || arr.charAt(i) != '[') return out;
            i++;
            while (i < n) {
                i = skipWs(arr, i);
                if (i >= n || arr.charAt(i) == ']') break;
                if (arr.charAt(i) == ',') { i++; continue; }
                int valEnd = scanJsonValueEnd(arr, i);
                if (valEnd < 0) break;
                if (arr.charAt(i) == '{') out.add(arr.substring(i, valEnd));
                i = valEnd;
            }
            return out;
        }

        private static int skipWs(String s, int i) {
            int n = s.length();
            while (i < n) {
                char c = s.charAt(i);
                if (c != ' ' && c != '\t' && c != '\r' && c != '\n') break;
                i++;
            }
            return i;
        }

        private static int scanJsonStringEnd(String s, int start) {
            int n = s.length();
            for (int i = start + 1; i < n; i++) {
                char c = s.charAt(i);
                if (c == '\\') { i++; continue; }
                if (c == '"') return i + 1;
            }
            return -1;
        }

        private static int scanJsonValueEnd(String s, int start) {
            int n = s.length();
            if (start >= n) return -1;
            char first = s.charAt(start);
            if (first == '"') return scanJsonStringEnd(s, start);
            if (first == '{' || first == '[') {
                int depth = 0;
                for (int i = start; i < n; i++) {
                    char c = s.charAt(i);
                    if (c == '"') {
                        int end = scanJsonStringEnd(s, i);
                        if (end < 0) return -1;
                        i = end - 1;
                    } else if (c == '{' || c == '[') {
                        depth++;
                    } else if (c == '}' || c == ']') {
                        depth--;
                        if (depth == 0) return i + 1;
                    }
                }
                return -1;
            }
            int i = start;
            while (i < n) {
                char c = s.charAt(i);
                if (c == ',' || c == '}' || c == ']' || c == ' ' || c == '\t' || c == '\r' || c == '\n') break;
                i++;
            }
            return i;
        }

        private static String decodeJsonString(String s, int start, int end) {
            StringBuilder sb = new StringBuilder(Math.max(0, end - start - 2));
            for (int i = start + 1; i < end - 1; i++) {
                char c = s.charAt(i);
                if (c == '\\' && i + 1 < end - 1) {
                    char next = s.charAt(++i);
                    switch (next) {
                        case '"': sb.append('"'); break;
                        case '\\': sb.append('\\'); break;
                        case '/': sb.append('/'); break;
                        case 'n': sb.append('\n'); break;
                        case 'r': sb.append('\r'); break;
                        case 't': sb.append('\t'); break;
                        case 'b': sb.append('\b'); break;
                        case 'f': sb.append('\f'); break;
                        case 'u':
                            if (i + 4 < end - 1) {
                                try {
                                    sb.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16));
                                    i += 4;
                                } catch (NumberFormatException ignored) {
                                    sb.append('u');
                                }
                            }
                            break;
                        default: sb.append(next); break;
                    }
                } else {
                    sb.append(c);
                }
            }
            return sb.toString();
        }

        /** True when {@code latest} is strictly higher than {@code current} (major.minor.patch). A test build
         *  (1.4.0-beta.2) is older than its release (1.4.0), so a TV running one is offered the release. */
        static boolean isNewerVersion(String current, String latest) {
            if (current == null || latest == null || current.isEmpty() || latest.isEmpty()) return false;
            String[] a = coreVersion(current).split("\\."), b = coreVersion(latest).split("\\.");
            int len = Math.max(a.length, b.length);
            for (int i = 0; i < len; i++) {
                int va = i < a.length ? parseIntSafe(a[i]) : 0;
                int vb = i < b.length ? parseIntSafe(b[i]) : 0;
                if (vb != va) return vb > va;
            }
            return current.indexOf('-') >= 0 && latest.indexOf('-') < 0;
        }

        /** "1.4.0-beta.2" -> "1.4.0" */
        private static String coreVersion(String v) {
            int dash = v.indexOf('-');
            return dash < 0 ? v : v.substring(0, dash);
        }

        /** Restricts APK downloads & redirects strictly to official HTTPS GitHub release hosts. */
        static boolean isAllowedDownloadUrl(String url) {
            if (url == null || !url.startsWith("https://")) return false;
            try {
                URL u = new URL(url);
                String host = u.getHost().toLowerCase(Locale.ROOT);
                String path = u.getPath();
                if ("github.com".equals(host)) {
                    return path != null && path.startsWith("/KC900/vesper-home/releases/");
                }
                return host.equals("objects.githubusercontent.com")
                        || host.equals("release-assets.githubusercontent.com")
                        || host.equals("github-releases.githubusercontent.com");
            } catch (Exception e) {
                return false;
            }
        }

        static boolean isZipMagic(byte[] b) {
            return b != null && b.length >= 4 && b[0] == 'P' && b[1] == 'K' && b[2] == 3 && b[3] == 4;
        }

        /**
         * May the downloaded APK replace the installed app? {@code null} when it may, otherwise the reason to show.
         * Signers are SHA-256 digests of the signing certificates. {@code apkSigners} may include the APK's
         * signing-key history (key rotation): like Android itself, it must contain every current signer of the
         * installed app. Fails closed when either side's signers can't be read.
         */
        static String installVerdict(String installedPkg, long installedCode, Set<String> installedSigners,
                                     String apkPkg, long apkCode, Set<String> apkSigners) {
            if (apkPkg == null || apkPkg.isEmpty()) return "Download wasn't a valid APK";
            if (!apkPkg.equals(installedPkg)) return "That download isn't Vesper Home, so it wasn't installed";
            if (installedSigners == null || installedSigners.isEmpty() || apkSigners == null || apkSigners.isEmpty()) {
                return "Couldn't check who signed the update. Use Downloader code 4975548";
            }
            if (!apkSigners.containsAll(installedSigners)) {
                return "The update isn't signed like your Vesper Home, so it wasn't installed";
            }
            if (apkCode <= installedCode) return "This TV already has this version or newer";
            return null;
        }

        private static int parseIntSafe(String s) {
            try { return Integer.parseInt(s.replaceAll("[^0-9]", "")); } catch (Throwable e) { return 0; }
        }
    }

    interface CheckCb { void onResult(boolean ok, boolean hasUpdate, String latestVer); }
    interface DownloadCb {
        void onProgress(int pct);
        void onReady();
        void onNeedPermission();
        void onError(String message);
    }

    static String currentVersion(Context c) {
        try {
            String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return v == null ? "" : v;
        } catch (Throwable t) {
            return "";
        }
    }

    static String latestRelease(Context c) {
        return U.prefs(c).getString(K_LATEST, "");
    }

    /** Upstream KC900/vesper-home auto-updates are disabled in the Vesper OS fork. */
    static final boolean UPSTREAM_UPDATES_ENABLED = false;

    static boolean hasUpdate(Context c) {
        if (!UPSTREAM_UPDATES_ENABLED) return false;
        if (!U.prefs(c).getBoolean(U.P_AUTO_UPD_CHECK, true) && TextUtils.isEmpty(latestRelease(c))) return false;
        return Meta.isNewerVersion(currentVersion(c), latestRelease(c));
    }

    static boolean isChecking() { return checking; }
    static boolean isDownloading() { return downloading; }

    /**
     * Checks GitHub once per 24 h (unless manual=true or auto check is off).
     * Returns {@code true} if a check was started (callback will fire), or {@code false} if skipped.
     */
    static boolean check(Context c, final boolean manual, final CheckCb cb) {
        if (!UPSTREAM_UPDATES_ENABLED) {
            if (manual && cb != null) {
                final String cur = currentVersion(c.getApplicationContext());
                U.MAIN.post(() -> cb.onResult(true, false, cur));
            }
            return false;
        }
        final Context app = c.getApplicationContext();
        SharedPreferences p = U.prefs(app);
        if (!manual && !p.getBoolean(U.P_AUTO_UPD_CHECK, true)) return false;
        if (checking) return false;
        long last = p.getLong(K_CHECKED_AT, 0L);
        if (!manual && System.currentTimeMillis() - last < CHECK_INTERVAL_MS) return false;
        checking = true;
        U.IO.execute(() -> {
            Meta.Release rel = null;
            try {
                rel = Meta.parseRelease(Http.get(RELEASE_API));
            } catch (Throwable ignored) {}
            final Meta.Release found = rel;
            U.MAIN.post(() -> {
                checking = false;
                SharedPreferences prefs = U.prefs(app);
                if (found != null && !found.version.isEmpty()) {
                    prefs.edit()
                            .putString(K_LATEST, found.version)
                            .putString(K_APK_URL, found.apkUrl)
                            .putString(K_APK_SHA, found.sha256)
                            .putLong(K_CHECKED_AT, System.currentTimeMillis())
                            .apply();
                } else if (!manual) {
                    prefs.edit().putLong(K_CHECKED_AT, System.currentTimeMillis()).apply();
                }
                if (cb != null) {
                    boolean ok = found != null && !found.version.isEmpty();
                    String ver = ok ? found.version : latestRelease(app);
                    cb.onResult(ok, Meta.isNewerVersion(currentVersion(app), ver), ver);
                }
            });
        });
        return true;
    }

    /** Refreshes latest release metadata, downloads the APK, verifies ZIP magic + SHA-256, and opens Android's installer. */
    static void downloadAndInstall(final Activity act, final DownloadCb cb) {
        if (!UPSTREAM_UPDATES_ENABLED) {
            if (cb != null) U.MAIN.post(() -> cb.onError("Upstream auto-updates are disabled in Vesper OS."));
            return;
        }
        if (downloading || act == null) return;
        final Context app = act.getApplicationContext();
        SharedPreferences p = U.prefs(app);
        final String cachedUrl = p.getString(K_APK_URL, DEFAULT_APK_URL);
        final String cachedSha = p.getString(K_APK_SHA, "");
        downloading = true;
        U.IO.execute(() -> {
            File out = ApkProvider.apkFile(app);
            File tmp = new File(out.getParentFile(), "VesperHome.apk.part");
            String err = null;
            HttpURLConnection con = null;
            try {
                // Refresh release metadata right before downloading so a newer publish to the mutable
                // "latest" tag never fails integrity verification against an older cached checksum.
                String dlUrl = cachedUrl;
                String expectedSha = cachedSha;
                try {
                    Meta.Release fresh = Meta.parseRelease(Http.get(RELEASE_API));
                    if (fresh != null && !fresh.version.isEmpty() && Meta.isAllowedDownloadUrl(fresh.apkUrl)) {
                        dlUrl = fresh.apkUrl;
                        expectedSha = fresh.sha256;
                        U.prefs(app).edit()
                                .putString(K_LATEST, fresh.version)
                                .putString(K_APK_URL, fresh.apkUrl)
                                .putString(K_APK_SHA, fresh.sha256)
                                .putLong(K_CHECKED_AT, System.currentTimeMillis())
                                .apply();
                    }
                } catch (Throwable ignored) {}
                if (!Meta.isAllowedDownloadUrl(dlUrl)) {
                    throw new IOException("Unexpected download link — use Downloader code 4975548");
                }
                con = openGitHub(dlUrl);
                long total = con.getContentLengthLong();
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                byte[] head = new byte[4];
                int headGot = 0;
                long got = 0;
                int lastPct = -1;
                try (InputStream in = con.getInputStream(); FileOutputStream os = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (headGot < 4) {
                            int take = Math.min(4 - headGot, n);
                            System.arraycopy(buf, 0, head, headGot, take);
                            headGot += take;
                        }
                        got += n;
                        if (got > MAX_APK_BYTES) throw new IOException("APK too large");
                        md.update(buf, 0, n);
                        os.write(buf, 0, n);
                        if (total > 0 && cb != null) {
                            int pct = (int) Math.min(100, got * 100 / total);
                            if (pct != lastPct && (pct - lastPct >= 4 || pct == 100)) {
                                lastPct = pct;
                                final int fp = pct;
                                U.MAIN.post(() -> cb.onProgress(fp));
                            }
                        }
                    }
                }
                if (got < MIN_APK_BYTES || !Meta.isZipMagic(head)) {
                    throw new IOException("Download wasn't a valid APK");
                }
                if (!expectedSha.isEmpty()) {
                    String actual = hex(md.digest());
                    if (!expectedSha.equalsIgnoreCase(actual)) {
                        throw new IOException("Download failed integrity check");
                    }
                }
                if (out.exists()) out.delete();
                if (!tmp.renameTo(out)) throw new IOException("Couldn't save update on TV");
                String verdict = checkApk(app, out);
                if (verdict != null) {
                    out.delete();
                    throw new IOException(verdict);
                }
            } catch (Throwable t) {
                tmp.delete();
                err = t.getMessage();
                if (err == null || err.trim().isEmpty()) err = "Couldn't download update right now";
            } finally {
                if (con != null) con.disconnect();
            }
            final String fail = err;
            U.MAIN.post(() -> {
                downloading = false;
                if (fail != null) {
                    if (cb != null) cb.onError(fail);
                    return;
                }
                if (Build.VERSION.SDK_INT >= 26 && !act.getPackageManager().canRequestPackageInstalls()) {
                    if (cb != null) cb.onNeedPermission();
                    return;
                }
                if (launchInstaller(act)) {
                    if (cb != null) cb.onReady();
                } else if (cb != null) {
                    cb.onError("Couldn't open Android's installer — use Downloader code 4975548");
                }
            });
        });
    }

    static boolean launchInstaller(Activity act) {
        if (act == null) return false;
        File f = ApkProvider.apkFile(act);
        if (!f.exists() || f.length() < MIN_APK_BYTES) return false;
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(ApkProvider.APK_URI, "application/vnd.android.package-archive");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        boolean started = Apps.start(act, i);
        // The update stops Vesper while Settings is in front; this tells the Home button service to bring Home back.
        if (started) HomeButtonService.noteSelfUpdate(act);
        return started;
    }

    /** Compares the downloaded APK with the installed app; {@code null} when it may be installed (see Meta.installVerdict). */
    private static String checkApk(Context c, File apk) {
        try {
            PackageManager pm = c.getPackageManager();
            int flags = Build.VERSION.SDK_INT >= 28
                    ? PackageManager.GET_SIGNING_CERTIFICATES | PackageManager.GET_SIGNATURES
                    : PackageManager.GET_SIGNATURES;
            PackageInfo mine = pm.getPackageInfo(c.getPackageName(), flags);
            PackageInfo theirs = pm.getPackageArchiveInfo(apk.getPath(), flags);
            if (theirs == null) return "Download wasn't a valid APK";
            return Meta.installVerdict(mine.packageName, versionCode(mine), signers(mine, false),
                    theirs.packageName, versionCode(theirs), signers(theirs, true));
        } catch (Throwable t) {
            return "Couldn't check the update. Use Downloader code 4975548";
        }
    }

    private static long versionCode(PackageInfo pi) {
        return Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
    }

    /** SHA-256 digests of the signing certificates; with {@code history}, also the keys this one replaced. */
    private static Set<String> signers(PackageInfo pi, boolean history) {
        Signature[] sigs = null;
        if (Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) {
            SigningInfo si = pi.signingInfo;
            sigs = si.hasMultipleSigners() || !history ? si.getApkContentsSigners() : si.getSigningCertificateHistory();
        }
        if (sigs == null || sigs.length == 0) sigs = pi.signatures;
        Set<String> out = new HashSet<>();
        if (sigs == null) return out;
        for (Signature s : sigs) {
            if (s == null) continue;
            try {
                out.add(hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray())));
            } catch (Exception ignored) {}
        }
        return out;
    }

    private static HttpURLConnection openGitHub(String url) throws IOException {
        String u = url;
        for (int hop = 0; hop < 6; hop++) {
            if (!Meta.isAllowedDownloadUrl(u)) throw new IOException("Blocked redirect host");
            HttpURLConnection con = (HttpURLConnection) new URL(u).openConnection();
            con.setInstanceFollowRedirects(false);
            con.setConnectTimeout(12000);
            con.setReadTimeout(30000);
            con.setRequestProperty("User-Agent", "VesperHome");
            int code = con.getResponseCode();
            if (code >= 300 && code < 400 && code != 304) {
                String loc = con.getHeaderField("Location");
                con.disconnect();
                if (loc == null) throw new IOException("Empty redirect");
                u = new URL(new URL(u), loc).toString();
                continue;
            }
            if (code != 200) {
                con.disconnect();
                throw new IOException("GitHub answered HTTP " + code);
            }
            return con;
        }
        throw new IOException("Too many redirects");
    }

    private static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder(d.length * 2);
        for (byte b : d) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        return sb.toString();
    }
}
