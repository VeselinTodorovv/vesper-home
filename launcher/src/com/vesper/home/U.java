package com.vesper.home;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Small helpers shared by the whole launcher. Sizes are written in "design units" on a 1280x720 board. */
final class U {
    static float k = 1.5f;
    static int W = 1920, H = 1080;

    static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** Separate pools so slow ADB timeouts or GIF decoding never starve API calls or posters. */
    static final ExecutorService IO = Executors.newFixedThreadPool(4);
    static final ExecutorService IMG = Executors.newFixedThreadPool(3);
    static final ExecutorService ADB = Executors.newSingleThreadExecutor();
    static final ExecutorService BLUR = Executors.newSingleThreadExecutor();

    static final Typeface THIN = Typeface.create("sans-serif-thin", Typeface.NORMAL);
    static final Typeface LIGHT = Typeface.create("sans-serif-light", Typeface.NORMAL);
    static final Typeface REG = Typeface.create("sans-serif", Typeface.NORMAL);
    static final Typeface MED = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final Typeface BOLD = Typeface.create("sans-serif", Typeface.BOLD);
    static final Typeface COND = Typeface.create("sans-serif-condensed", Typeface.BOLD);

    // Preference keys
    static final String P_AMBIENT_MIN = "ambient_min";
    static final String P_HERO_SECS = "hero_secs";
    static final String P_HERO_FILL = "hero_fill";
    static final String P_NAME = "name";
    static final String P_GREET = "greet";
    static final String P_APPS_FIRST = "apps_first";
    static final String P_CINEMA_DOCK = "cinema_dock";
    static final String P_BRIGHT_SVC = "bright_svc";
    static final String P_AMBIENT_ART = "ambient_art";
    static final String P_AMBIENT_CLOCK = "ambient_clock";
    static final String P_QUIET_NETFLIX = "quiet_netflix";
    static final String P_NUVIO_PKG = "nuvio_pkg";
    static final String P_PLAYER_PKG = "player_pkg";
    static final String P_TMDB_LANG = "tmdb_lang";
    static final String P_TMDB_REGION = "tmdb_region";
    static final String P_CW_HIDDEN = "cw_hidden_v1";
    static final String P_FY_ON = "fy_on";
    static final String P_FY_CACHE = "fy_cache_v1";
    static final String P_FY_HIDDEN = "fy_hidden_v1";
    /** The Watchlist shelf shows For you instead of saved titles (flipped by the switch tile). */
    static final String P_WL_FY = "wl_fy";
    static final String P_SPOT_TYPE = "spot_type";
    static final String P_SPOT_MIN_RATING = "spot_min_rating";
    static final String P_SPOT_REFRESH = "spot_refresh_min";
    static final String P_SPOT_MIX_FY = "spot_mix_fy";
    static final String P_CLOCK_24H = "clock_24h";
    static final String P_TEMP_F = "temp_f";
    static final String P_WX_REV = "wx_rev";
    static final String P_DOCK_ORDER = "dock_order";
    static final String P_ATMOSPHERE = "atmosphere";
    static final String P_POSTER_LABELS = "poster_labels";
    static final String P_ICON_REV = "icon_rev";
    static final String P_AUTO_UPD_CHECK = "auto_upd_check";
    static final String P_PROFILES = "profiles_v1";
    static final String P_PROFILE_ACTIVE = "profile_active";
    static final String P_PROFILE_REV = "profile_rev";
    static final String P_PROFILE_WAKE = "profile_wake";
    static final String P_CW_OWNERS = "cw_owners_v1";
    static final String P_CW_SEEN = "cw_seen_v1";
    static final String P_XPERIENCE_URL = "xperience_url";
    static final String P_XPERIENCE_REV = "xperience_rev";
    static final String P_TRAKT_CLIENT_ID = "trakt_client_id";
    static final String P_TRAKT_ACCESS = "trakt_access_token";
    static final String P_TRAKT_REFRESH = "trakt_refresh_token";
    static final String P_TRAKT_EXPIRES = "trakt_expires_at";
    static final String P_TRAKT_USER = "trakt_username";
    static final String P_TRAKT_RECONNECT = "trakt_reconnect_needed";
    static final String P_TRAKT_WL_PROMPTED = "trakt_wl_prompted";
    static final String P_TRAKT_REV = "trakt_rev";
    static final String P_SPOTIFY_CLIENT_ID = "spotify_client_id";
    static final String P_SPOTIFY_ACCESS = "spotify_access_token";
    static final String P_SPOTIFY_REFRESH = "spotify_refresh_token";
    static final String P_SPOTIFY_EXPIRES = "spotify_expires_at";
    static final String P_SPOTIFY_USER = "spotify_username";
    static final String P_SPOTIFY_USER_ID = "spotify_user_id";
    static final String P_SPOTIFY_RECONNECT = "spotify_reconnect_needed";
    static final String P_SPOTIFY_REV = "spotify_rev";
    static final String P_LYRICS_AMBIENT = "lyrics_ambient_on";

    static final String NUVIO_ARC = "com.nuvio.tv.test";
    static final String NUVIO_STD = "com.nuvio.tv";
    static final String NUVIO_KE = "com.nuvio.tv.ke";
    static final String NUVIO_ENHANCED = "com.nuvio.enhanced";
    /** The same Nuvio TV code published under another package name; it shares home rows too. */
    static final String NUVIO_APP = "com.nuvio.app";
    static final String STREMIO = "com.stremio.one";
    static final String STREMIO_ALT = "com.stremio.android";
    static final String NUVIO = NUVIO_ARC;
    private static final String[] KNOWN_NUVIO = {NUVIO_ARC, NUVIO_STD, NUVIO_KE, NUVIO_ENHANCED, NUVIO_APP};
    private static final String[] KNOWN_STREMIO = {STREMIO, STREMIO_ALT};

    private static volatile String resolvedNuvio;
    private static volatile String resolvedPlayer;
    private static volatile Set<String> discoveredNuvio = Collections.emptySet();
    private static volatile Set<String> discoveredStremio = Collections.emptySet();

    private U() {}

    static boolean isXgimi() {
        return Build.MANUFACTURER != null && Build.MANUFACTURER.toLowerCase(Locale.ROOT).contains("xgimi");
    }

    static boolean isShield() {
        return Build.MANUFACTURER != null && Build.MANUFACTURER.toLowerCase(Locale.ROOT).contains("nvidia");
    }

    static String deviceLabel() {
        if (isXgimi()) return "XGIMI";
        if (isShield()) return "NVIDIA Shield";
        return "Android TV";
    }

    /** Pure helpers kept in a nested class so host-JVM regression checks don't trigger U's Android static fields. */
    static final class Forks {
        static boolean matches(String pkg) {
            return pkg != null && pkg.startsWith("com.nuvio.");
        }
        static boolean isStremio(String pkg) {
            return pkg != null && (pkg.equals("com.stremio.one") || pkg.equals("com.stremio.android") || pkg.startsWith("com.stremio."));
        }
        /** True when a stremio:// intent handler is actually Stremio (Nuvio also handles stremio:// for addon installs). */
        static boolean acceptStremioHandler(String pkg, Set<String> nuvioPkgs) {
            if (pkg == null || pkg.isEmpty() || "com.vesper.home".equals(pkg)) return false;
            return !matches(pkg) && (nuvioPkgs == null || !nuvioPkgs.contains(pkg));
        }
        static String fallbackLabel(String pkg) {
            if ("com.nuvio.tv.test".equals(pkg)) return "Nuvio Arc";
            if ("com.nuvio.tv.ke".equals(pkg)) return "Nuvio KE";
            if ("com.nuvio.enhanced".equals(pkg)) return "Nuvio Enhanced";
            if (isStremio(pkg)) return "Stremio";
            return "Nuvio";
        }
    }

    /** Converts Celsius from Open-Meteo to the user's preferred unit. */
    static String formatTemp(Context c, int tempC) {
        return WeatherGlyph.formatTemp(tempC, prefs(c).getBoolean(P_TEMP_F, false));
    }

    /** Every installed Nuvio app / fork (known packages, any com.nuvio.*, and any nuvio:// intent handler). */
    static List<String> installedNuvioPkgs(Context c) {
        PackageManager pm = c.getPackageManager();
        LinkedHashSet<String> found = new LinkedHashSet<>();
        for (String pkg : KNOWN_NUVIO) if (isInstalled(pm, pkg)) found.add(pkg);
        try {
            Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse("nuvio://tmdb/movie/1"));
            for (ResolveInfo ri : pm.queryIntentActivities(probe, 0)) {
                if (ri.activityInfo != null && ri.activityInfo.packageName != null) {
                    String p = ri.activityInfo.packageName;
                    if (!"com.vesper.home".equals(p)) found.add(p);
                }
            }
        } catch (Throwable ignored) {}
        try {
            for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
                if (ai.packageName != null && ai.packageName.startsWith("com.nuvio.")) found.add(ai.packageName);
            }
        } catch (Throwable ignored) {}
        discoveredNuvio = new HashSet<>(found);
        return new ArrayList<>(found);
    }

    /** Human-readable name for a Nuvio package (reads its actual Android app label when installed). */
    static String nuvioLabel(Context c, String pkg) {
        if (TextUtils.isEmpty(pkg)) return "Nuvio";
        if (c != null) {
            try {
                PackageManager pm = c.getPackageManager();
                CharSequence lab = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
                if (lab != null && lab.length() > 0) {
                    String s = lab.toString().trim();
                    // Nuvio Arc sometimes labels itself "Nuvio TV" or "Nuvio"; distinguish Arc cleanly when standard Nuvio is also present
                    if (NUVIO_ARC.equals(pkg) && "Nuvio".equalsIgnoreCase(s)) return "Nuvio Arc";
                    return s;
                }
            } catch (Throwable ignored) {}
        }
        return Forks.fallbackLabel(pkg);
    }

    /** Active Nuvio package: respects user override, else prefers installed Nuvio forks in priority order. */
    static String nuvioPkg(Context c) {
        String pref = prefs(c).getString(P_NUVIO_PKG, "");
        if (!TextUtils.isEmpty(pref) && isValidPackageName(pref)) return pref;
        String cached = resolvedNuvio;
        if (cached != null) return cached;
        List<String> installed = installedNuvioPkgs(c);
        String chosen = installed.isEmpty() ? NUVIO_ARC : installed.get(0);
        resolvedNuvio = chosen;
        return chosen;
    }

    static void clearNuvioCache() { resolvedNuvio = null; resolvedPlayer = null; }

    /** Every installed Stremio app / fork (known packages and any stremio:// intent handler, excluding Nuvio). */
    static List<String> installedStremioPkgs(Context c) {
        // Nuvio registers stremio:// for addon installs; discover Nuvio first so no Nuvio build is misclassified as Stremio.
        if (discoveredNuvio.isEmpty()) installedNuvioPkgs(c);
        PackageManager pm = c.getPackageManager();
        LinkedHashSet<String> found = new LinkedHashSet<>();
        for (String pkg : KNOWN_STREMIO) if (isInstalled(pm, pkg)) found.add(pkg);
        try {
            Intent probe = new Intent(Intent.ACTION_VIEW, Uri.parse("stremio:///detail/movie/tt0133093"));
            for (ResolveInfo ri : pm.queryIntentActivities(probe, 0)) {
                if (ri.activityInfo != null && ri.activityInfo.packageName != null) {
                    String p = ri.activityInfo.packageName;
                    if (Forks.acceptStremioHandler(p, discoveredNuvio)) found.add(p);
                }
            }
        } catch (Throwable ignored) {}
        discoveredStremio = new HashSet<>(found);
        return new ArrayList<>(found);
    }

    /** All installed playback apps supported by "Open with…" (Nuvio forks + Stremio). */
    static List<String> installedPlayerPkgs(Context c) {
        LinkedHashSet<String> all = new LinkedHashSet<>();
        all.addAll(installedNuvioPkgs(c));
        all.addAll(installedStremioPkgs(c));
        return new ArrayList<>(all);
    }

    static boolean isStremioPkg(String pkg) {
        if (pkg == null || isNuvioPkg(pkg)) return false;
        return Forks.isStremio(pkg) || discoveredStremio.contains(pkg);
    }

    /** Preferred playback app for "Open in …": respects user override, else first installed Nuvio or Stremio. */
    static String playerPkg(Context c) {
        String pref = prefs(c).getString(P_PLAYER_PKG, "");
        if (!TextUtils.isEmpty(pref) && isValidPackageName(pref)) return pref;
        String nuvioPref = prefs(c).getString(P_NUVIO_PKG, "");
        if (!TextUtils.isEmpty(nuvioPref) && isValidPackageName(nuvioPref)) return nuvioPref;
        String cached = resolvedPlayer;
        if (cached != null) return cached;
        List<String> installed = installedPlayerPkgs(c);
        String chosen = installed.isEmpty() ? NUVIO_ARC : installed.get(0);
        resolvedPlayer = chosen;
        return chosen;
    }

    static String playerLabel(Context c, String pkg) {
        return nuvioLabel(c, pkg);
    }

    static boolean isInstalled(PackageManager pm, String pkg) {
        try {
            pm.getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean isNuvioPkg(String pkg) {
        return Forks.matches(pkg) || (pkg != null && discoveredNuvio.contains(pkg));
    }

    static boolean isValidNextDnsId(String id) {
        return id != null && id.matches("[a-zA-Z0-9_-]{4,16}");
    }

    /**
     * The Netflix button on the SHIELD remote. NVIDIA's system handles it (see HomeButtonService), and
     * Vesper has no use for it. Every Vesper screen swallows it: a key no screen takes is turned by
     * Android into an OK press, which would open or start whatever has focus.
     */
    static boolean isNetflixButton(KeyEvent e) {
        return e.getKeyCode() == KeyEvent.KEYCODE_BUTTON_12;
    }

    static boolean isValidPackageName(String pkg) {
        return pkg != null && pkg.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+");
    }

    static void init(Activity a) {
        DisplayMetrics dm = new DisplayMetrics();
        a.getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        W = Math.max(dm.widthPixels, dm.heightPixels);
        H = Math.min(dm.widthPixels, dm.heightPixels);
        k = W / 1280f;
    }

    static int s(float v) { return Math.round(v * k); }
    static float f(float v) { return v * k; }

    static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("home", Context.MODE_PRIVATE);
    }

    static TextView text(Context c, String s, float size, int color, Typeface tf) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX, f(size));
        t.setTextColor(color);
        int w = tf == THIN || tf == LIGHT ? 300 : tf == MED ? 600 : tf == BOLD ? 800 : tf == COND ? 700 : 450;
        t.setTypeface(V.font(c, w));
        t.setIncludeFontPadding(false);
        return t;
    }

    static int alpha(int color, float a) {
        return Color.argb(Math.round(Math.max(0, Math.min(1, a)) * 255), Color.red(color), Color.green(color), Color.blue(color));
    }

    static int mix(int a, int b, float t) {
        return Color.argb(
                Math.round(Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t),
                Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    static GradientDrawable round(int color, float radiusUnits) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(f(radiusUnits));
        return g;
    }

    static GradientDrawable ring(int fill, int stroke, float strokeUnits, float radiusUnits) {
        GradientDrawable g = round(fill, radiusUnits);
        g.setStroke(Math.max(1, s(strokeUnits)), stroke);
        return g;
    }

    static FrameLayout.LayoutParams flp(int w, int h, int gravity) {
        FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(w, h);
        p.gravity = gravity;
        return p;
    }

    static FrameLayout.LayoutParams flp(int w, int h, int gravity, float l, float t, float r, float b) {
        FrameLayout.LayoutParams p = flp(w, h, gravity);
        p.setMargins(s(l), s(t), s(r), s(b));
        return p;
    }

    static LinearLayout.LayoutParams llp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    static LinearLayout.LayoutParams llp(int w, int h, float l, float t, float r, float b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(s(l), s(t), s(r), s(b));
        return p;
    }

    static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    static final int WRAP = FrameLayout.LayoutParams.WRAP_CONTENT;
    static final int MATCH = FrameLayout.LayoutParams.MATCH_PARENT;

    static void gone(View v, boolean gone) { if (v != null) v.setVisibility(gone ? View.GONE : View.VISIBLE); }

    static String greeting(int hour) {
        if (hour < 5) return "Good night";
        if (hour < 12) return "Good morning";
        if (hour < 17) return "Good afternoon";
        return "Good evening";
    }
}
