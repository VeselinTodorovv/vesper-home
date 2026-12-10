package com.vesper.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.text.TextUtils;
import android.util.Log;
import android.util.LruCache;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;

/** Tiny image loader: memory cache + disk cache, background threads, no libraries. */
final class Img {
    interface Cb { void done(Bitmap b); }

    private static final String TAG = "VesperImg";
    private static final LruCache<String, Bitmap> mem = new LruCache<String, Bitmap>(
            (int) Math.min(12 * 1024, Runtime.getRuntime().maxMemory() / 1024 / 12)) {
        @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount() / 1024; }
    };

    private Img() {}

    /** TMDB serves several sizes; ask for one that suits the place it's shown. */
    static String sized(String uri, String size) {
        if (uri == null) return null;
        int i = uri.indexOf("image.tmdb.org/t/p/");
        if (i < 0) return uri;
        int start = i + "image.tmdb.org/t/p/".length();
        int end = uri.indexOf('/', start);
        if (end < 0) return uri;
        return uri.substring(0, start) + size + uri.substring(end);
    }

    /** Hands back the cached pictures, the fitted service logos included. */
    static void clear() {
        mem.evictAll();
        LogoFit.clear();
    }

    static Bitmap cached(String uri, int reqW) {
        return uri == null ? null : mem.get(uri + "@" + reqW);
    }

    static void load(Context c, String uri, int reqW, Cb cb) {
        if (TextUtils.isEmpty(uri)) { cb.done(null); return; }
        Bitmap hit = cached(uri, reqW);
        if (hit != null) { cb.done(hit); return; }
        final Context app = c.getApplicationContext();
        U.IMG.execute(() -> {
            Bitmap b = loadSync(app, uri, reqW);
            U.MAIN.post(() -> cb.done(b));
        });
    }

    static Bitmap loadSync(Context c, String uri, int reqW) {
        if (TextUtils.isEmpty(uri)) return null;
        String key = uri + "@" + reqW;
        Bitmap hit = mem.get(key);
        if (hit != null) return hit;
        try {
            File f = file(c, uri);
            if (!f.exists() || f.length() == 0) fetch(c, uri, f);
            if (!f.exists()) return null;
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= reqW) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            // Always decode in 32-bit ARGB_8888 so dark movie gradients stay free of 16-bit banding on 4K TVs.
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            // Power-of-two sampling can leave a picture far bigger than needed (a 2000 px poster for a
            // 160 px card); scale it to the exact size so memory matches what's on screen.
            if (b != null && b.getWidth() > reqW * 1.2f) {
                int h = Math.max(1, Math.round(b.getHeight() * reqW / (float) b.getWidth()));
                Bitmap s = Bitmap.createScaledBitmap(b, reqW, h, true);
                if (s != b) b.recycle();
                b = s;
            }
            if (b != null && reqW >= 900) b.prepareToDraw();
            // Cache thumbnails/posters/logos in memory; skip full-screen backdrops (>= 900px) so old
            // hero walls don't pile up in Native Heap + Skia GPU texture cache on 2 GB TV boxes.
            if (b != null && reqW < 900) mem.put(key, b);
            else if (b == null) f.delete();
            return b;
        } catch (Throwable t) {
            Log.w(TAG, "image load failed: " + t.getClass().getSimpleName()); // never the link: it can carry a login
            return null;
        }
    }

    static File file(Context c, String uri) throws Exception {
        File dir = new File(c.getCacheDir(), "img");
        if (!dir.exists()) dir.mkdirs();
        MessageDigest md = MessageDigest.getInstance("MD5");
        byte[] d = md.digest(uri.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder();
        for (byte x : d) sb.append(String.format("%02x", x));
        return new File(dir, sb.toString());
    }

    static void fetchTo(Context c, String uri, File out) throws Exception { fetch(c, uri, out); }

    private static final java.util.Set<String> activeParts = java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    private static void fetch(Context c, String uri, File out) throws Exception {
        File tmp = File.createTempFile("img_", ".part", out.getParentFile());
        activeParts.add(tmp.getName());
        InputStream in = null;
        HttpURLConnection con = null;
        try {
            if (uri.startsWith("http://") || uri.startsWith("https://")) {
                URL url = new URL(uri);
                for (int hop = 0; hop < 4; hop++) {
                    con = (HttpURLConnection) url.openConnection();
                    con.setConnectTimeout(7000);
                    con.setReadTimeout(12000);
                    con.setInstanceFollowRedirects(true);
                    con.setRequestProperty("User-Agent", "VesperHome/1.0 (Android TV)");
                    int code = con.getResponseCode();
                    if (code >= 300 && code < 400 && con.getHeaderField("Location") != null) {
                        url = new URL(url, con.getHeaderField("Location"));
                        con.disconnect();
                        continue;
                    }
                    if (code != 200) throw new Exception("HTTP " + code);
                    break;
                }
                in = con.getInputStream();
            } else {
                in = c.getContentResolver().openInputStream(Uri.parse(uri));
            }
            if (in == null) return;
            try (OutputStream os = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            }
            if (!tmp.renameTo(out)) tmp.delete();
        } catch (Throwable t) {
            tmp.delete();
            throw t;
        } finally {
            activeParts.remove(tmp.getName());
            if (in != null) try { in.close(); } catch (Exception ignored) {}
            if (con != null) con.disconnect();
        }
    }

    /** Remove disk-cached art older than two weeks and stale orphaned .part files (never active downloads). */
    static void trim(Context c) {
        U.IMG.execute(() -> {
            File dir = new File(c.getCacheDir(), "img");
            File[] fs = dir.listFiles();
            if (fs == null) return;
            long now = System.currentTimeMillis();
            long cutoff = now - 14L * 24 * 3600 * 1000;
            long partCutoff = now - 5L * 60 * 1000;
            for (File f : fs) {
                String name = f.getName();
                if (name.endsWith(".part")) {
                    if (!activeParts.contains(name) && f.lastModified() < partCutoff) f.delete();
                } else if (f.lastModified() < cutoff) {
                    f.delete();
                }
            }
        });
    }
}
