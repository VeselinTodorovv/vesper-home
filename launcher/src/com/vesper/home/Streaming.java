package com.vesper.home;

import android.content.Context;
import android.content.Intent;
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
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The 22 streaming-service folders from the user's Nuvio Personalized setup (same order, same tile
 * art, title logos and backdrops). Titles come from TMDB (same lists and provider filters Nuvio uses)
 * when a TMDB key is set, otherwise from the public Streaming Catalogs addon.
 */
final class Streaming {
    private static final String TAG = "VesperStreaming";
    static final String CATALOG = "https://7a82163c306e-stremio-netflix-catalog-addon.baby-beamup.club";
    private static final String K = "https://imkaptain.github.io/nuvio-assets/assets/images/";
    private static final String P = "https://raw.githubusercontent.com/bramst0ne/prism-wallpapers/main/collections/";
    private static final String A = "https://raw.githubusercontent.com/ImKaptain/nuvio-art/main/art/streaming-services/";
    private static final String Q = "https://raw.githubusercontent.com/ImKaptain/nuvio-assets/main/collections/";
    private static final String BD = "/backdrops/t2_flat_1080p.jpg";

    static final class Service {
        final String key, name, catalog, cover, logo, hero, providers, region;
        final long tmdbList;
        final int color;
        Service(String key, String name, String catalog, int color, String cover, String logo, String hero,
                String providers, String region, long tmdbList) {
            this.key = key; this.name = name; this.catalog = catalog; this.color = color;
            this.cover = cover; this.logo = logo; this.hero = hero;
            this.providers = providers; this.region = region; this.tmdbList = tmdbList;
        }
        boolean hasCatalog() { return catalog != null; }
    }

    static final class Row {
        final String title;
        final List<Nuvio.Item> items;
        Row(String title, List<Nuvio.Item> items) { this.title = title; this.items = items; }
    }

    static final Service[] ALL = {
            new Service("netflix", "Netflix", "nfx", 0xFFE50914, K + "49571953.webp", P + "networks/213-netflix/logos/color/213_color_1.png", P + "networks/213-netflix" + BD, "8|1796", "US", 8679739),
            new Service("appletv", "Apple TV+", "atp", 0xFF9A9AA2, K + "4d8f0a8f.webp", P + "networks/2552-apple-tv/logos/color/2552_color_1.png", P + "networks/2552-apple-tv" + BD, "350", "US", 8679741),
            new Service("hulu", "Hulu", "hlu", 0xFF1CE783, K + "3a4d1b46.webp", P + "networks/453-hulu/logos/color/453_color_1.png", P + "providers/15-hulu" + BD, "15", "US", 8679743),
            new Service("prime", "Prime Video", "amp", 0xFF1A98FF, K + "5c86c888.webp", K + "f9b1d40a.webp", P + "providers/9-amazon-prime-video" + BD, "9|119|2100", "US", 8679742),
            new Service("amc", "AMC+", null, 0xFF16B3A6, A + "amcplus/amcplus-cover.png", Q + "providers/526-amc/logos/color/4661_amc_1.png", Q + "providers/526-amc" + BD, "526", "US", 8679755),
            new Service("crave", "Crave", null, 0xFF1E8CFF, A + "crave/crave-cover.png", null, A + "crave/crave-backdrop.jpg", "230", "CA", 0),
            new Service("criterion", "Criterion Channel", "crc", 0xFF8A8A8A, A + "criterion-channel/criterion-channel-cover.png", P + "providers/258-criterion-channel/logos/white/258_white_1.png", P + "providers/258-criterion-channel" + BD, "258", "US", 0),
            new Service("crunchyroll", "Crunchyroll", "cru", 0xFFF47521, K + "129a4038.webp", "https://upload.wikimedia.org/wikipedia/commons/thumb/d/de/Crunchyroll_logo_2024.png/960px-Crunchyroll_logo_2024.png", P + "providers/283-crunchyroll" + BD, "283", "US", 8679744),
            new Service("curiosity", "Curiosity Stream", "cts", 0xFFF2B33D, A + "curiosity-stream/curiosity-stream-cover.png", "https://upload.wikimedia.org/wikipedia/commons/thumb/3/37/CuriosityStream.svg/960px-CuriosityStream.svg.png", K + "dce3256c.webp", "190", "US", 0),
            new Service("discovery", "Discovery+", "dpe", 0xFF2175D9, K + "dbed63f2.webp", K + "4676e4ff.webp", K + "8815e841.webp", "520|524", "US", 8679745),
            // 2336 is JioHotstar, how Disney+ streams in India; 122 is TMDB's other "Disney+" entry. An id with no offers in a region changes nothing there.
            new Service("disney", "Disney+", "dnp", 0xFF1A3DBE, K + "b8c0d25b.webp", P + "networks/2739-disney/logos/color/2739_color_4.png", P + "providers/337-disney-plus" + BD, "337|122|2336", "US", 8679746),
            new Service("hayu", "Hayu", "hay", 0xFFFF2D6F, A + "hayu/hayu-cover.png", null, A + "hayu/hayu-backdrop.jpg", "223", "CA", 0),
            new Service("max", "HBO Max", "hbm", 0xFF2B3DF5, K + "b59babf1.webp", K + "6e4c10d3.webp", P + "providers/1899-hbo-max" + BD, "1899|1825|384", "US", 8679740),
            new Service("magellan", "MagellanTV", "mgl", 0xFF35C2E8, A + "magellan/magellan-cover.png", null, A + "magellan/magellan-backdrop.jpg", "551", "US", 0),
            new Service("mgm", "MGM+", null, 0xFFC8A55A, K + "d490e713.webp", P + "networks/6219-mgm/logos/color/6219_color_1.png", P + "providers/34-mgm-plus" + BD, "34|588|2141", "US", 8679747),
            new Service("mubi", "MUBI", "mbi", 0xFF1032D8, K + "7c4bd708.webp", P + "companies/204957-mubi/logos/white/204957_white_2.png", P + "companies/204957-mubi" + BD, "11", "US", 8679748),
            new Service("paramount", "Paramount+", "pmp", 0xFF0064FF, A + "paramount-plus/paramount-plus-cover.png", P + "networks/4330-paramount/logos/color/4330_color_2.png", P + "providers/2303-paramount-plus-premium" + BD, "531|2303|1853", "US", 8679749),
            new Service("peacock", "Peacock", "pcp", 0xFFE8E8E8, K + "970b675f.webp", P + "networks/3353-peacock/logos/color/3353_color_1.png", P + "providers/386-peacock-premium" + BD, "387", "US", 8679750),
            new Service("pluto", "Pluto TV", null, 0xFFFF3EA5, A + "pluto-tv/pluto-tv-cover.png", "https://upload.wikimedia.org/wikipedia/commons/thumb/c/c3/Pluto_TV_logo_2024.svg/500px-Pluto_TV_logo_2024.svg.png", Q + "providers/300-pluto-tv" + BD, "300", "US", 8679754),
            new Service("shudder", "Shudder", "shd", 0xFFE01C1C, K + "99e24ce1.webp", P + "companies/142877-shudder/logos/color/142877_color_1.png", P + "providers/99-shudder" + BD, "99", "US", 8679751),
            new Service("starz", "Starz", "stz", 0xFF8BE04F, K + "9e92f9b6.webp", K + "262762fd.webp", P + "providers/43-starz" + BD, "43|318", "US", 8679752),
            new Service("tubi", "Tubi", null, 0xFF7A00F5, A + "tubi/tubi-cover.png", Q + "companies/153734-tubi/logos/color/153734_color_1.png", Q + "companies/153734-tubi" + BD, "73", "US", 8679753),
    };

    private static final Object MEM_LOCK = new Object();
    private static final Map<String, List<Row>> mem = new HashMap<>();
    private static final Map<String, Long> memAt = new HashMap<>();
    private static final Map<String, String> memFallbackRegion = new HashMap<>();
    private static int memGen;
    private static volatile boolean stremioLaunching;

    private Streaming() {}

    static Service find(String key) {
        for (Service s : ALL) if (s.key.equals(key)) return s;
        return ALL[0];
    }

    static String tmdbKey(Context c) { return U.prefs(c).getString("tmdb_key", ""); }

    /** Pure TMDB language/region & player deep-link helpers (host-JVM testable without triggering Streaming.<clinit>). */
    static final class LocaleCfg {
        static final String[] LANG_VALUES = {"", "en-US", "fr-FR", "es-ES", "es-MX", "pt-BR", "pt-PT", "nl-NL", "de-DE", "it-IT"};
        static final String[] LANG_LABELS = {"Auto", "English", "Fran\u00e7ais", "Espa\u00f1ol (ES)", "Espa\u00f1ol (LATAM)", "Portugu\u00eas (BR)", "Portugu\u00eas (PT)", "Nederlands", "Deutsch", "Italiano"};
        static final String[] REGION_VALUES = {"", "US", "GB", "CA", "BE", "NL", "FR", "DE", "ES", "PT", "BR", "IT", "AU", "MX", "JP", "IN"};
        static final String[] REGION_LABELS = {"Auto", "United States", "United Kingdom", "Canada", "Belgium", "Netherlands", "France", "Germany", "Spain", "Portugal", "Brazil", "Italy", "Australia", "Mexico", "Japan", "India"};
        private static final String LATAM = "MX,AR,CO,CL,PE,VE,EC,UY,PY,BO,CR,PA,GT,DO,HN,SV,NI,PR";

        private LocaleCfg() {}

        /**
         * Resolves TMDB content language. For Auto, maps languages to their primary TMDB tag (e.g. nl-BE -> nl-NL,
         * de-AT -> de-DE, fr-BE -> fr-FR) because TMDB leaves regional variants empty for many titles; keeps regional
         * variants only for Portuguese (PT vs BR) and Spanish (ES vs LATAM).
         */
        static String resolveLanguage(String pref, String deviceLang, String deviceCountry) {
            if (pref != null) {
                String p = pref.trim();
                if (p.matches("[a-z]{2}-[A-Z]{2}")) return p;
            }
            String l = deviceLang == null ? "" : deviceLang.trim().toLowerCase(java.util.Locale.ROOT);
            if (!l.matches("[a-z]{2}")) return "en-US";
            String c = deviceCountry == null ? "" : deviceCountry.trim().toUpperCase(java.util.Locale.ROOT);
            if ("en".equals(l)) return "en-US";
            if ("nl".equals(l)) return "nl-NL";
            if ("de".equals(l)) return "de-DE";
            if ("fr".equals(l)) return "fr-FR";
            if ("it".equals(l)) return "it-IT";
            if ("pt".equals(l)) return "PT".equals(c) ? "pt-PT" : "pt-BR";
            if ("es".equals(l)) return (c.length() == 2 && LATAM.contains(c)) ? "es-MX" : "es-ES";
            if (c.matches("[A-Z]{2}")) return l + "-" + c;
            return l + "-" + l.toUpperCase(java.util.Locale.ROOT);
        }

        static String languageDisplayName(String tmdbLang) {
            for (int i = 1; i < LANG_VALUES.length; i++) {
                if (LANG_VALUES[i].equals(tmdbLang)) return LANG_LABELS[i];
            }
            return tmdbLang == null ? "English" : tmdbLang;
        }

        static String resolveRegion(String pref, String deviceCountry) {
            return resolveRegion(pref, "", deviceCountry);
        }

        /**
         * The region you picked, else the country the TV is in (from the weather location), else the country in the
         * TV's language setting. A Belgian TV set to English (United States) gets BE, not US.
         */
        static String resolveRegion(String pref, String placeCountry, String deviceCountry) {
            if (pref != null) {
                String p = pref.trim().toUpperCase(java.util.Locale.ROOT);
                if (p.matches("[A-Z]{2}")) return p;
            }
            if (placeCountry != null) {
                String c = placeCountry.trim().toUpperCase(java.util.Locale.ROOT);
                if (c.matches("[A-Z]{2}")) return c;
            }
            if (deviceCountry != null) {
                String c = deviceCountry.trim().toUpperCase(java.util.Locale.ROOT);
                if (c.matches("[A-Z]{2}")) return c;
            }
            return "US";
        }

        static String langCode(String tmdbLang) {
            if (tmdbLang == null || tmdbLang.length() < 2) return "en";
            return tmdbLang.substring(0, 2).toLowerCase(java.util.Locale.ROOT);
        }

        static boolean isEnglish(String tmdbLang) {
            return "en".equals(langCode(tmdbLang));
        }

        static String logoLanguages(String tmdbLang) {
            String code = langCode(tmdbLang);
            return "en".equals(code) ? "en,null" : (code + ",en,null");
        }

        static String stremioUri(String type, String imdbId) {
            if (imdbId == null || !imdbId.startsWith("tt")) return null;
            return "stremio:///detail/" + ("series".equals(type) ? "series" : "movie") + "/" + imdbId;
        }

        /** True for every valid region except the US: the US lists are the default, so only other regions get local picks. */
        static boolean wantsLocal(String region) {
            return region != null && region.matches("[A-Z]{2}") && !"US".equals(region);
        }

        /** English country name for a region code ("IN" -> "India"), or the code itself when unknown. */
        static String countryName(String region) {
            String r = region == null ? "" : region.trim().toUpperCase(java.util.Locale.ROOT);
            for (int i = 1; i < REGION_VALUES.length; i++) if (REGION_VALUES[i].equals(r)) return REGION_LABELS[i];
            if (r.matches("[A-Z]{2}")) {
                try {
                    String n = new java.util.Locale.Builder().setRegion(r).build().getDisplayCountry(java.util.Locale.ENGLISH);
                    if (n != null && !n.isEmpty() && !n.equalsIgnoreCase(r)) return n;
                } catch (RuntimeException ignored) {}
            }
            return r;
        }

        /** The country as it reads after "from": "India", "the Netherlands", "the United Kingdom". */
        static String countryPhrase(String region) {
            String n = countryName(region);
            if (n.startsWith("United ") || n.endsWith(" Republic") || n.endsWith(" Islands") || n.endsWith(" Emirates")
                    || n.equals("Netherlands") || n.equals("Philippines") || n.equals("Bahamas") || n.equals("Maldives")
                    || n.equals("Gambia")) {
                return "the " + n;
            }
            return n;
        }

        /** Spotlight label for titles made in the region, e.g. "From India". */
        static String fromLabel(String region) {
            return "From " + countryPhrase(region);
        }

        /** A service page shows a made-in-the-region row only with at least this many titles. */
        static final int MADE_HERE_MIN = 4;

        /** Service page row title: "Series from India", "Movies from the Netherlands". */
        static String madeHereTitle(String type, String region) {
            return ("series".equals(type) ? "Series" : "Movies") + " from " + countryPhrase(region);
        }
    }

    static String contentLanguage(Context c) {
        String pref = c == null ? "" : U.prefs(c).getString(U.P_TMDB_LANG, "");
        java.util.Locale loc = java.util.Locale.getDefault();
        return LocaleCfg.resolveLanguage(pref, loc.getLanguage(), loc.getCountry());
    }

    static String contentRegion(Context c) {
        String pref = c == null ? "" : U.prefs(c).getString(U.P_TMDB_REGION, "");
        String place = c == null ? "" : U.prefs(c).getString(Weather.P_CC, "");
        return LocaleCfg.resolveRegion(pref, place, java.util.Locale.getDefault().getCountry());
    }

    /** What "Auto" means on this TV right now (the region with no pick). */
    static String autoRegion(Context c) {
        String place = c == null ? "" : U.prefs(c).getString(Weather.P_CC, "");
        return LocaleCfg.resolveRegion("", place, java.util.Locale.getDefault().getCountry());
    }

    /**
     * The country ("India") when its content region can't apply because there's no TMDB key, else null. Without a
     * key, service pages use the public catalogs, which don't know the user's country.
     */
    static String regionNeedsKey(Context c) {
        if (c == null || !TextUtils.isEmpty(tmdbKey(c))) return null;
        String r = contentRegion(c);
        return LocaleCfg.wantsLocal(r) ? LocaleCfg.countryPhrase(r) : null;
    }

    /** Non-null (e.g. "US") when this service fell back from the user's region to its home catalog. */
    static String fallbackRegion(String key) {
        synchronized (MEM_LOCK) { return memFallbackRegion.get(key); }
    }

    static void clearMemCache() {
        synchronized (MEM_LOCK) {
            memGen++;
            mem.clear();
            memAt.clear();
            memFallbackRegion.clear();
        }
        searchMem.evictAll();
    }

    /** Services we can show titles for right now. */
    static boolean canBrowse(Context c, Service s) {
        return s.hasCatalog() || !TextUtils.isEmpty(tmdbKey(c));
    }

    interface Cb { void done(List<Row> rows); }

    /** Top picks for the home row: the first row's titles. */
    static List<Nuvio.Item> cached(String key) {
        List<Row> r;
        synchronized (MEM_LOCK) { r = mem.get(key); }
        if (r == null) return null;
        List<Nuvio.Item> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Row row : r) for (Nuvio.Item it : row.items) {
            if (out.size() >= 16) return out;
            if (seen.add(it.type + it.imdbId)) out.add(it);
            if (out.size() >= 8 && row == r.get(0)) break;
        }
        return out;
    }

    static void load(Context c, final String key, final Cb cb) {
        List<Row> hit;
        Long at;
        synchronized (MEM_LOCK) {
            hit = mem.get(key);
            at = memAt.get(key);
        }
        if (hit != null && at != null && System.currentTimeMillis() - at < 6 * 3600_000L) { cb.done(hit); return; }
        final Context app = c.getApplicationContext();
        U.IO.execute(() -> {
            List<Row> rows = loadSync(app, key);
            U.MAIN.post(() -> cb.done(rows));
        });
    }

    /** Network I/O runs unlocked so Settings/UI thread cache clears and reads never stall behind catalog downloads. */
    static List<Row> loadSync(Context c, String key) {
        final int gen;
        synchronized (MEM_LOCK) { gen = memGen; }
        Service s = find(key);
        String tk = tmdbKey(c);
        List<Row> rows = new ArrayList<>();
        String[] fbRegion = {null};
        if (!TextUtils.isEmpty(tk)) rows = tmdbRows(c, s, tk, fbRegion);
        if (rows.isEmpty() && s.hasCatalog()) rows = catalogRows(c, s);
        synchronized (MEM_LOCK) {
            if (gen == memGen) {
                if (fbRegion[0] != null) memFallbackRegion.put(s.key, fbRegion[0]);
                else memFallbackRegion.remove(s.key);
                if (!rows.isEmpty()) {
                    mem.put(key, rows);
                    memAt.put(key, System.currentTimeMillis());
                }
            }
        }
        return rows;
    }

    // ---------------------------------------------------------------- TMDB (same sources as Nuvio)

    private static List<Row> tmdbRows(Context c, Service s, String k, String[] fbRegion) {
        String lang = contentLanguage(c);
        String userRegion = contentRegion(c);
        List<Row> madeHere = LocaleCfg.wantsLocal(userRegion) ? new ArrayList<>() : null;
        List<Row> local = fetchRegionRows(c, s, k, userRegion, lang, madeHere);
        boolean fellBack = false;
        if (local.size() < 2 && !userRegion.equals(s.region)) {
            // Services like Hulu, Peacock, Starz or Tubi don't exist in every country: fall back cleanly to their home catalog.
            List<Row> fallback = fetchRegionRows(c, s, k, s.region, lang, null);
            if (fallback.size() > local.size()) {
                local = fallback;
                fellBack = true;
            }
        }
        if (fellBack) fbRegion[0] = s.region;
        List<Row> rows = new ArrayList<>();
        // Outside the US, titles made in the region come first: popularity is worldwide, so they'd sit far down.
        if (!fellBack && madeHere != null) rows.addAll(madeHere);
        if (s.tmdbList > 0 && (userRegion.equals(s.region) || fellBack)) {
            add(rows, "Top 10 Movies", parseTmdb(cachedGet(c,
                    "https://api.themoviedb.org/3/list/" + s.tmdbList + "?api_key=" + k + "&language=" + lang, "items"), "movie", s));
        }
        rows.addAll(local);
        return rows;
    }

    /**
     * The service's rows in one region. When madeHere isn't null, it also fetches the series and films made in that
     * region and puts those rows there (only rows with enough titles to look like a row).
     */
    private static List<Row> fetchRegionRows(Context c, Service s, String k, String region, String lang, List<Row> madeHere) {
        String base = "https://api.themoviedb.org/3";
        String prov = "&with_watch_providers=" + Uri.encode(s.providers) + "&watch_region=" + region + "&language=" + lang;
        String origin = "&with_origin_country=" + region;
        String[] urls = new String[] {
                base + "/discover/tv?api_key=" + k + prov + "&sort_by=popularity.desc&vote_count.gte=25",
                base + "/discover/movie?api_key=" + k + prov + "&sort_by=popularity.desc&vote_count.gte=25",
                base + "/discover/tv?api_key=" + k + prov + "&sort_by=first_air_date.desc&vote_count.gte=5",
                base + "/discover/movie?api_key=" + k + prov + "&sort_by=primary_release_date.desc&vote_count.gte=5&without_genres=99",
                base + "/discover/movie?api_key=" + k + prov + "&sort_by=vote_average.desc&vote_count.gte=300",
                madeHere == null ? null : base + "/discover/tv?api_key=" + k + prov + origin + "&sort_by=popularity.desc&vote_count.gte=15",
                madeHere == null ? null : base + "/discover/movie?api_key=" + k + prov + origin
                        + "&sort_by=popularity.desc&vote_count.gte=25&with_runtime.gte=60&without_genres=99"
        };
        JSONArray[] res = cachedGetAll(c, urls, "results");
        if (madeHere != null) {
            List<Nuvio.Item> tv = parseTmdb(res[5], "series", s), films = parseTmdb(res[6], "movie", s);
            if (tv.size() >= LocaleCfg.MADE_HERE_MIN) madeHere.add(new Row(LocaleCfg.madeHereTitle("series", region), tv));
            if (films.size() >= LocaleCfg.MADE_HERE_MIN) madeHere.add(new Row(LocaleCfg.madeHereTitle("movie", region), films));
        }
        List<Row> rows = new ArrayList<>();
        add(rows, "Popular Series", parseTmdb(res[0], "series", s));
        add(rows, "Popular Movies", parseTmdb(res[1], "movie", s));
        add(rows, "New Series", parseTmdb(res[2], "series", s));
        add(rows, "New Movies", parseTmdb(res[3], "movie", s));
        add(rows, "Top Rated", parseTmdb(res[4], "movie", s));
        return rows;
    }

    private static void add(List<Row> rows, String title, List<Nuvio.Item> items) {
        if (!items.isEmpty()) rows.add(new Row(title, items));
    }

    private static List<Nuvio.Item> parseTmdb(JSONArray arr, String fallbackType, Service s) {
        List<Nuvio.Item> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String mt = o.optString("media_type", "");
            if ("person".equals(mt)) continue;
            String type = "tv".equals(mt) ? "series" : "movie".equals(mt) ? "movie" : fallbackType;
            Nuvio.Item it = new Nuvio.Item();
            it.pkg = U.NUVIO;
            it.type = type;
            it.tmdbId = o.optLong("id");
            it.imdbId = "tmdb:" + it.tmdbId;
            it.title = o.optString("movie".equals(type) ? "title" : "name", o.optString("title", o.optString("name")));
            it.origTitle = o.optString("movie".equals(type) ? "original_title" : "original_name", null);
            if (TextUtils.isEmpty(it.title) || it.tmdbId == 0) continue;
            it.desc = o.optString("overview", null);
            String bd = o.optString("backdrop_path", null), ps = o.optString("poster_path", null);
            if (bd != null && !"null".equals(bd)) { it.poster = "https://image.tmdb.org/t/p/original" + bd; it.thumb = "https://image.tmdb.org/t/p/w780" + bd; }
            if (ps != null && !"null".equals(ps)) it.posterTall = "https://image.tmdb.org/t/p/w342" + ps;
            String date = o.optString("movie".equals(type) ? "release_date" : "first_air_date", "");
            if (date.length() >= 4) it.year = date.substring(0, 4);
            double v = o.optDouble("vote_average", 0);
            if (v > 0 && o.optInt("vote_count", 0) >= 25) {
                it.vote = (float) v;
                it.rating = "★ " + String.format(java.util.Locale.ROOT, "%.1f", v);
            }
            JSONArray gi = o.optJSONArray("genre_ids");
            if (gi != null) {
                List<String> gs = new ArrayList<>();
                for (int g = 0; g < gi.length() && gs.size() < 2; g++) { String gn = genreName(gi.optInt(g)); if (gn != null) gs.add(gn); }
                if (!gs.isEmpty()) it.genre = TextUtils.join(", ", gs);
            }
            it.channel = s == null ? null : s.name;
            out.add(it);
        }
        return out;
    }

    /** Title logo (the film's own wordmark) from TMDB, preferring the user's content language, then English. */
    static String tmdbLogo(Context c, Nuvio.Item it) {
        String k = tmdbKey(c);
        if (TextUtils.isEmpty(k) || it.tmdbId == 0) return null;
        String prefLang = LocaleCfg.langCode(contentLanguage(c));
        JSONArray logos = cachedGet(c, "https://api.themoviedb.org/3/" + ("series".equals(it.type) ? "tv" : "movie") + "/" + it.tmdbId
                + "/images?api_key=" + k + "&include_image_language=" + LocaleCfg.logoLanguages(prefLang), "logos");
        if (logos == null || logos.length() == 0) return null;
        String bestRaster = null, bestSvg = null;
        double bestRasterScore = -1e9, bestSvgScore = -1e9;
        for (int i = 0; i < logos.length(); i++) {
            JSONObject o = logos.optJSONObject(i);
            if (o == null) continue;
            String path = o.optString("file_path", "");
            if (TextUtils.isEmpty(path)) continue;
            String lower = path.toLowerCase(java.util.Locale.ROOT);
            boolean isSvg = lower.endsWith(".svg");
            String lang = o.optString("iso_639_1", "");
            double ar = o.optDouble("aspect_ratio", 2.0);
            int w = o.optInt("width", 0);
            double vote = o.optDouble("vote_average", 0.0);
            double langScore = prefLang.equals(lang) ? 120.0 : ("en".equals(lang) ? 100.0 : 0.0);
            double score = langScore
                    + (ar >= 1.25 && ar <= 6.5 ? 30.0 : 0.0)
                    + (w >= 300 ? 15.0 : 0.0)
                    + vote * 2.0
                    - i * 0.25;
            if (isSvg) {
                if (score > bestSvgScore) { bestSvgScore = score; bestSvg = path; }
            } else {
                if (score > bestRasterScore) { bestRasterScore = score; bestRaster = path; }
            }
        }
        String chosen = bestRaster != null ? bestRaster
                : (bestSvg != null ? bestSvg.substring(0, bestSvg.length() - 4) + ".png" : null);
        return chosen == null ? null : "https://image.tmdb.org/t/p/w500" + chosen;
    }

    // ---------------------------------------------------------------- Continue watching helpers

    /** Finds each Continue-watching title on TMDB (cached) and marks kids' titles: Kids or Animation, or Family first, never with Drama, Crime, Horror or Thriller. */
    static void classify(Context c, List<Nuvio.Item> list) {
        String k = tmdbKey(c);
        if (TextUtils.isEmpty(k)) return;
        String base = "https://api.themoviedb.org/3/search/";
        for (Nuvio.Item it : list) {
            try {
                boolean series = !TextUtils.isEmpty(it.episode) && it.episode.matches("^S\\d+ E\\d+.*");
                JSONArray r = cachedGet(c, base + (series ? "tv" : "movie") + "?api_key=" + k + "&query=" + Uri.encode(it.title)
                        + (!series && !TextUtils.isEmpty(it.year) ? "&year=" + it.year : ""), "results");
                if ((r == null || r.length() == 0) && !series) {
                    r = cachedGet(c, base + "tv?api_key=" + k + "&query=" + Uri.encode(it.title), "results");
                    series = r != null && r.length() > 0;
                }
                JSONObject o = r == null ? null : r.optJSONObject(0);
                if (o == null) continue;
                it.matchId = o.optLong("id");
                it.matchType = series ? "tv" : "movie";
                JSONArray g = o.optJSONArray("genre_ids");
                Set<Integer> gs = new HashSet<>();
                if (g != null) for (int i = 0; i < g.length(); i++) gs.add(g.optInt(i));
                boolean grown = gs.contains(18) || gs.contains(80) || gs.contains(27) || gs.contains(53) || gs.contains(10768);
                boolean familyFirst = g != null && g.length() > 0 && g.optInt(0) == 10751;
                it.kids = !grown && (gs.contains(10762) || gs.contains(16) || familyFirst);
            } catch (Throwable ignored) {}
        }
    }

    /** A recommendation from TMDB based on the most recent grown-up title you're watching (a different one each day). */
    static Nuvio.Item becauseYouWatched(Context c, List<Nuvio.Item> cw) {
        String k = tmdbKey(c);
        if (TextUtils.isEmpty(k)) return null;
        String lang = contentLanguage(c);
        Set<String> watching = new HashSet<>();
        Set<String> watchingIds = new HashSet<>();
        for (Nuvio.Item it : cw) {
            if (!TextUtils.isEmpty(it.title)) watching.add(it.title.toLowerCase(java.util.Locale.ROOT));
            if (!TextUtils.isEmpty(it.origTitle)) watching.add(it.origTitle.toLowerCase(java.util.Locale.ROOT));
            long id = it.tmdbId > 0 ? it.tmdbId : it.matchId;
            if (id > 0) watchingIds.add(HomeActivity.mediaType(it) + ":" + id);
        }
        for (Nuvio.Item src : cw) {
            if (src.kids || src.matchId == 0) continue;
            List<Nuvio.Item> recs = new ArrayList<>();
            for (Nuvio.Item it : parseTmdb(cachedGet(c, "https://api.themoviedb.org/3/" + src.matchType + "/" + src.matchId
                    + "/recommendations?api_key=" + k + "&language=" + lang, "results"), "tv".equals(src.matchType) ? "series" : "movie", null)) {
                boolean dupId = it.tmdbId > 0 && watchingIds.contains(HomeActivity.mediaType(it) + ":" + it.tmdbId);
                boolean dupTitle = (!TextUtils.isEmpty(it.title) && watching.contains(it.title.toLowerCase(java.util.Locale.ROOT)))
                        || (!TextUtils.isEmpty(it.origTitle) && watching.contains(it.origTitle.toLowerCase(java.util.Locale.ROOT)));
                if (!TextUtils.isEmpty(it.poster) && !dupId && !dupTitle) recs.add(it);
            }
            if (recs.isEmpty()) return null;
            Nuvio.Item pick = recs.get((int) ((System.currentTimeMillis() / 86400000L) % Math.min(5, recs.size())));
            pick.channel = "Because you watched " + src.title;
            return pick;
        }
        return null;
    }

    // ---------------------------------------------------------------- trending (home spotlight)

    static final String SPOT_TRENDING = "Trending this week", SPOT_TODAY = "Trending today", SPOT_NEW = "New", SPOT_POPULAR = "Popular";
    private static final Object SPOT_LOCK = new Object();

    /** Pure spotlight batching helpers kept in a nested class so host-JVM tests don't trigger Streaming's Android static fields. */
    static final class Spot {
        private Spot() {}

        /** Local-time-aligned batch number: Daily flips at local midnight, 6 hours at 00/06/12/18. */
        static long batch(long nowMs, int tzOffsetMs, int minutes) {
            int m = Math.max(60, minutes);
            return (nowMs + tzOffsetMs) / (m * 60_000L);
        }

        static long currentBatch(int minutes) {
            long now = System.currentTimeMillis();
            return batch(now, java.util.TimeZone.getDefault().getOffset(now), minutes);
        }

        static String itemKey(Nuvio.Item it) {
            return (it.type == null ? "" : it.type) + ":" + it.tmdbId;
        }

        static List<Nuvio.Item> dedupe(List<Nuvio.Item> items) {
            List<Nuvio.Item> out = new ArrayList<>(items.size());
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (Nuvio.Item it : items) {
                if (seen.add(itemKey(it))) out.add(it);
            }
            return out;
        }

        /** Deterministically shuffles a source list for a batch and moves recently shown titles to the back. */
        static List<Nuvio.Item> shuffle(List<Nuvio.Item> items, long seed, java.util.Set<String> prevKeys) {
            List<Nuvio.Item> shuffled = new ArrayList<>(items);
            java.util.Collections.shuffle(shuffled, new java.util.Random(seed));
            if (prevKeys == null || prevKeys.isEmpty()) return shuffled;
            List<Nuvio.Item> fresh = new ArrayList<>(shuffled.size());
            List<Nuvio.Item> back = new ArrayList<>();
            for (Nuvio.Item it : shuffled) {
                if (prevKeys.contains(itemKey(it))) back.add(it);
                else fresh.add(it);
            }
            fresh.addAll(back);
            return fresh;
        }

        static java.util.Set<String> parseKeys(String csv) {
            java.util.Set<String> out = new java.util.HashSet<>();
            if (csv == null || csv.isEmpty()) return out;
            for (String s : csv.split(",")) {
                String t = s.trim();
                if (!t.isEmpty()) out.add(t);
            }
            return out;
        }

        static String joinKeys(List<Nuvio.Item> items, int max) {
            StringBuilder sb = new StringBuilder();
            int n = Math.min(items.size(), max);
            for (int i = 0; i < n; i++) {
                if (i > 0) sb.append(',');
                sb.append(itemKey(items.get(i)));
            }
            return sb.toString();
        }

        /** Talk shows, soaps, news and reality fill TMDB's TV charts but make poor spotlight titles. */
        static final String TV_SKIP = "&without_genres=10763,10764,10766,10767";
        /** Titles included in a subscription, free, or free with ads in the watch_region (not only to rent or buy). */
        static final String STREAMS = "&with_watch_monetization_types=flatrate%7Cfree%7Cads";

        /**
         * The spotlight's TMDB lists: 0-2 trending (worldwide: TMDB has no per-country trending), 3 new films,
         * 4 new series, 5 popular films, 6 popular series, 7 films made in the region, 8 series made there.
         * A null entry is skipped. The US keeps the lists it always had. Other regions get films by their release
         * date in that country, films and series that stream there, and titles made there.
         */
        static String[] urls(String api, String k, String lang, String region, int typeMode,
                             String from, String to, String aired, String localFrom) {
            boolean films = typeMode != 2, series = typeMode != 1;
            String seg = typeMode == 1 ? "movie" : (typeMode == 2 ? "tv" : "all");
            String lp = "&language=" + lang;
            String[] u = new String[9];
            u[0] = api + "trending/" + seg + "/week?api_key=" + k + lp;
            u[1] = api + "trending/" + seg + "/week?api_key=" + k + "&page=2" + lp;
            u[2] = api + "trending/" + seg + "/day?api_key=" + k + lp;
            if (!LocaleCfg.wantsLocal(region)) {
                u[3] = films ? api + "discover/movie?api_key=" + k + lp + "&region=" + region + "&primary_release_date.gte=" + from
                        + "&primary_release_date.lte=" + to + "&sort_by=popularity.desc&vote_count.gte=25&without_genres=99" : null;
                u[4] = series ? api + "discover/tv?api_key=" + k + lp + "&first_air_date.gte=" + from
                        + "&first_air_date.lte=" + to + "&sort_by=popularity.desc&vote_count.gte=25" + TV_SKIP : null;
                u[5] = films ? api + "movie/popular?api_key=" + k + lp + "&region=" + region : null;
                u[6] = series ? api + "discover/tv?api_key=" + k + lp + "&air_date.gte=" + aired
                        + "&sort_by=popularity.desc&vote_count.gte=200" + TV_SKIP : null;
                return u;
            }
            String streams = "&watch_region=" + region + STREAMS;
            // With region set, release_date uses that country's release dates (2 limited, 3 cinemas, 4 online).
            u[3] = films ? api + "discover/movie?api_key=" + k + lp + "&region=" + region + "&release_date.gte=" + from
                    + "&release_date.lte=" + to + "&with_release_type=2%7C3%7C4&sort_by=popularity.desc&vote_count.gte=10"
                    + "&without_genres=99" : null;
            u[4] = series ? api + "discover/tv?api_key=" + k + lp + streams + "&first_air_date.gte=" + from
                    + "&first_air_date.lte=" + to + "&sort_by=popularity.desc&vote_count.gte=10" + TV_SKIP : null;
            u[5] = films ? api + "discover/movie?api_key=" + k + lp + streams
                    + "&sort_by=popularity.desc&vote_count.gte=100&without_genres=99" : null;
            u[6] = series ? api + "discover/tv?api_key=" + k + lp + streams + "&air_date.gte=" + aired
                    + "&sort_by=popularity.desc&vote_count.gte=50" + TV_SKIP : null;
            u[7] = films ? api + "discover/movie?api_key=" + k + lp + "&with_origin_country=" + region
                    + "&primary_release_date.gte=" + localFrom + "&primary_release_date.lte=" + to
                    + "&sort_by=popularity.desc&vote_count.gte=10&without_genres=99" : null;
            u[8] = series ? api + "discover/tv?api_key=" + k + lp + "&with_origin_country=" + region
                    + "&air_date.gte=" + aired + "&air_date.lte=" + to
                    + "&sort_by=popularity.desc&vote_count.gte=10" + TV_SKIP : null;
            return u;
        }

        /** Trending, new, trending, popular. With titles made in the region: trending, local, new, trending, local, popular. */
        static final int[] CYCLE = {0, 1, 0, 2}, CYCLE_LOCAL = {0, 3, 1, 0, 3, 2};

        /**
         * Up to max titles, taken from the lists in the order the cycle names them (0 = the first list). When a list
         * runs out, the next one fills its turn. A title is never picked twice.
         */
        static List<Nuvio.Item> mix(List<List<Nuvio.Item>> lists, int[] cycle, int max) {
            List<Nuvio.Item> out = new ArrayList<>();
            java.util.Set<String> seen = new java.util.HashSet<>();
            int n = lists.size();
            int[] pos = new int[n];
            for (int slot = 0; out.size() < max; slot++) {
                boolean left = false;
                for (int i = 0; i < n && !left; i++) left = pos[i] < lists.get(i).size();
                if (!left) break;
                int want = cycle[slot % cycle.length];
                Nuvio.Item pick = null;
                for (int tries = 0; tries < n && pick == null; tries++, want = (want + 1) % n) {
                    List<Nuvio.Item> src = lists.get(want);
                    while (pick == null && pos[want] < src.size()) {
                        Nuvio.Item it = src.get(pos[want]++);
                        if (seen.add(itemKey(it))) pick = it;
                    }
                }
                if (pick != null) out.add(pick);
            }
            return out;
        }
    }

    /**
     * The Home spotlight: TMDB's trending films and series (week pages 1-2 + day), with titles released
     * in the last two months and the most popular ones mixed in (trending, new, trending, popular, ...).
     * Outside the US, new and popular follow the content region, and titles made there take turns with
     * trending (see {@link Spot#urls}). Batches follow the user's "New titles every" setting,
     * deterministically shuffled per batch with the previous batch's opening titles pushed to the back.
     */
    static List<Nuvio.Item> trending(Context c) {
        int rev;
        String id;
        synchronized (Profiles.class) {
            rev = Profiles.revision(c);
            id = Profiles.activeId(c);
        }
        return trending(c, rev, id);
    }

    static List<Nuvio.Item> trending(Context c, int expectedProfileRev, String expectedProfileId) {
        String k = tmdbKey(c);
        List<Nuvio.Item> out = new ArrayList<>();
        if (TextUtils.isEmpty(k)) return out;
        android.content.SharedPreferences p = U.prefs(c);
        final int typeMode, minTenths, refreshMin;
        final String lang, region;
        synchronized (Profiles.class) {
            if (!ForYou.sameProfile(expectedProfileRev, expectedProfileId, Profiles.revision(c), Profiles.activeId(c))) {
                return out;
            }
            typeMode = p.getInt(U.P_SPOT_TYPE, 0); // 0=all, 1=movies, 2=series
            minTenths = p.getInt(U.P_SPOT_MIN_RATING, 65); // 0=off, 65=6.5+, 70=7.0+, 75=7.5+
            refreshMin = Math.max(60, p.getInt(U.P_SPOT_REFRESH, 360));
            lang = contentLanguage(c);
            region = contentRegion(c);
        }
        long batch = Spot.currentBatch(refreshMin);
        long maxAgeMs = Math.min(6 * 3600_000L, refreshMin * 60_000L);
        boolean films = typeMode != 2, series = typeMode != 1;
        String fallback = typeMode == 2 ? "series" : "movie";
        String api = "https://api.themoviedb.org/3/";

        java.text.SimpleDateFormat day = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT);
        long now = System.currentTimeMillis();
        String to = day.format(new java.util.Date(now)), from = day.format(new java.util.Date(now - 60L * 86_400_000L));
        String aired = day.format(new java.util.Date(now - 365L * 86_400_000L));
        String localFrom = day.format(new java.util.Date(now - 730L * 86_400_000L));

        String[] urls = Spot.urls(api, k, lang, region, typeMode, from, to, aired, localFrom);
        JSONArray[] res = cachedGetAll(c, urls, "results", maxAgeMs);

        List<Nuvio.Item> none = new ArrayList<>();
        List<Nuvio.Item> weekTrend = new ArrayList<>();
        weekTrend.addAll(parseTmdb(res[0], fallback, null));
        weekTrend.addAll(parseTmdb(res[1], fallback, null));
        List<Nuvio.Item> labelledTrend = new ArrayList<>();
        labelledTrend.addAll(spotList(weekTrend, SPOT_TRENDING, minTenths));
        labelledTrend.addAll(spotList(parseTmdb(res[2], fallback, null), SPOT_TODAY, minTenths));
        List<Nuvio.Item> trendBase = Spot.dedupe(labelledTrend);
        // Films and series take turns: TMDB's TV popularity runs higher and would crowd films out.
        List<Nuvio.Item> freshBase = alternate(
                films ? spotList(parseTmdb(res[3], "movie", null), SPOT_NEW, minTenths) : none,
                series ? spotList(parseTmdb(res[4], "series", null), SPOT_NEW, minTenths) : none);
        // Popular series must have aired in the last year, so long-finished shows don't fill the slot.
        List<Nuvio.Item> popularBase = alternate(
                films ? spotList(parseTmdb(res[5], "movie", null), SPOT_POPULAR, minTenths) : none,
                series ? spotList(parseTmdb(res[6], "series", null), SPOT_POPULAR, minTenths) : none);
        // Titles made in the content region (none for the US), films and series taking turns.
        String fromLabel = LocaleCfg.fromLabel(region);
        List<Nuvio.Item> localBase = alternate(
                films ? spotList(parseTmdb(res[7], "movie", null), fromLabel, minTenths) : none,
                series ? spotList(parseTmdb(res[8], "series", null), fromLabel, minTenths) : none);

        synchronized (SPOT_LOCK) {
            synchronized (Profiles.class) {
                if (!ForYou.sameProfile(expectedProfileRev, expectedProfileId, Profiles.revision(c), Profiles.activeId(c))) {
                    return out;
                }
            }
            String batchKey = refreshMin + ":" + batch;
            String savedKey = p.getString("spot_batch_key", "");
            int savedMin = p.getInt("spot_batch_min", 0);
            String savedCur = p.getString("spot_cur_keys", "");
            String savedPrev = p.getString("spot_prev_keys", "");

            boolean sameBatch = batchKey.equals(savedKey);
            String effectivePrevCsv = sameBatch ? savedPrev
                    : (savedMin == refreshMin && !savedCur.isEmpty() ? savedCur : savedPrev);
            java.util.Set<String> prevKeys = Spot.parseKeys(effectivePrevCsv);

            long baseSeed = batch * 1_000_003L + typeMode;
            List<Nuvio.Item> trend = Spot.shuffle(trendBase, baseSeed, prevKeys);
            List<Nuvio.Item> fresh = Spot.shuffle(freshBase, baseSeed + 17L, prevKeys);
            List<Nuvio.Item> popular = Spot.shuffle(popularBase, baseSeed + 31L, prevKeys);
            List<Nuvio.Item> local = Spot.shuffle(localBase, baseSeed + 47L, prevKeys);

            // Mostly trending, with a new and a popular title taking turns in between (and titles made in the
            // region, when there are any); no title twice.
            List<List<Nuvio.Item>> lists = new ArrayList<>();
            lists.add(trend);
            lists.add(fresh);
            lists.add(popular);
            lists.add(local);
            out.addAll(Spot.mix(lists, local.isEmpty() ? Spot.CYCLE : Spot.CYCLE_LOCAL, 24));

            if (!out.isEmpty() && !sameBatch) {
                synchronized (Profiles.class) {
                    if (ForYou.sameProfile(expectedProfileRev, expectedProfileId, Profiles.revision(c), Profiles.activeId(c))) {
                        p.edit()
                                .putString("spot_batch_key", batchKey)
                                .putInt("spot_batch_min", refreshMin)
                                .putString("spot_prev_keys", effectivePrevCsv)
                                .putString("spot_cur_keys", Spot.joinKeys(out, 12))
                                .apply();
                    }
                }
            }
        }
        return out;
    }

    /** Titles with artwork from one list, labelled; the rating floor applies unless it would leave fewer than 3. */
    private static List<Nuvio.Item> spotList(List<Nuvio.Item> items, String label, int minTenths) {
        List<Nuvio.Item> all = new ArrayList<>();
        for (Nuvio.Item it : items) if (!TextUtils.isEmpty(it.poster)) { it.spot = label; all.add(it); }
        if (minTenths <= 0) return all;
        float minVote = minTenths / 10f;
        List<Nuvio.Item> filtered = new ArrayList<>();
        for (Nuvio.Item it : all) if (it.vote >= minVote) filtered.add(it);
        return filtered.size() >= 3 ? filtered : all;
    }

    private static List<Nuvio.Item> alternate(List<Nuvio.Item> a, List<Nuvio.Item> b) {
        List<Nuvio.Item> out = new ArrayList<>(a.size() + b.size());
        for (int i = 0; i < Math.max(a.size(), b.size()); i++) {
            if (i < a.size()) out.add(a.get(i));
            if (i < b.size()) out.add(b.get(i));
        }
        return out;
    }

    private static final int[] GENRE_IDS = {28, 12, 16, 35, 80, 99, 18, 10751, 14, 36, 27, 10402, 9648, 10749, 878, 53, 10752, 37,
            10759, 10762, 10763, 10764, 10765, 10766, 10767, 10768};
    private static final String[] GENRE_NAMES = {"Action", "Adventure", "Animation", "Comedy", "Crime", "Documentary", "Drama",
            "Family", "Fantasy", "History", "Horror", "Music", "Mystery", "Romance", "Sci-Fi", "Thriller", "War", "Western",
            "Action & Adventure", "Kids", "News", "Reality", "Sci-Fi & Fantasy", "Soap", "Talk", "War & Politics"};

    static String genreName(int id) {
        for (int i = 0; i < GENRE_IDS.length; i++) if (GENRE_IDS[i] == id) return GENRE_NAMES[i];
        return null;
    }

    // ---------------------------------------------------------------- public catalog fallback

    private static List<Row> catalogRows(Context c, Service s) {
        List<Row> rows = new ArrayList<>();
        add(rows, "Top Movies", parseCatalog(cachedGet(c, CATALOG + "/catalog/movie/" + s.catalog + ".json", "metas"), "movie", s));
        add(rows, "Top Series", parseCatalog(cachedGet(c, CATALOG + "/catalog/series/" + s.catalog + ".json", "metas"), "series", s));
        return rows;
    }

    private static List<Nuvio.Item> parseCatalog(JSONArray metas, String type, Service s) {
        List<Nuvio.Item> out = new ArrayList<>();
        if (metas == null) return out;
        for (int k = 0; k < metas.length(); k++) {
            JSONObject o = metas.optJSONObject(k);
            if (o == null) continue;
            Nuvio.Item it = new Nuvio.Item();
            it.pkg = U.NUVIO;
            it.type = type;
            it.imdbId = o.optString("imdb_id", o.optString("id"));
            it.title = o.optString("name");
            if (TextUtils.isEmpty(it.title) || TextUtils.isEmpty(it.imdbId)) continue;
            it.desc = o.optString("description", null);
            it.posterTall = o.optString("poster", null);
            it.poster = o.optString("background", null);
            it.thumb = it.poster;
            it.logo = o.optString("logo", null);
            it.year = o.optString("releaseInfo", null);
            if (it.year != null && it.year.length() > 9) it.year = it.year.substring(0, 9);
            String r = o.optString("imdbRating", null);
            if (!TextUtils.isEmpty(r)) it.rating = "IMDb " + r;
            JSONArray g = o.optJSONArray("genres");
            if (g != null && g.length() > 0) {
                StringBuilder sb = new StringBuilder();
                for (int x = 0; x < Math.min(2, g.length()); x++) { if (x > 0) sb.append(", "); sb.append(g.optString(x)); }
                it.genre = sb.toString();
            }
            it.channel = s.name;
            out.add(it);
        }
        return out;
    }

    // ---------------------------------------------------------------- details + trailer

    static final class CastMember {
        final long id;
        final String name, role, photoUrl;
        CastMember(long id, String name, String role, String photoUrl) {
            this.id = id; this.name = name; this.role = role; this.photoUrl = photoUrl;
        }
    }

    static final class Details {
        String overview, tagline, runtimeText, credit, voteText, genres, year, trailerKey, imdbId;
        long creditId;
        int voteCount;
        final List<CastMember> cast = new ArrayList<>();
        final List<Nuvio.Item> similar = new ArrayList<>();
    }

    static final class PersonDetails {
        long id;
        String name, department, bornLine, biography, photoUrl;
        final List<Nuvio.Item> credits = new ArrayList<>();
    }

    private static String pickYoutubeTrailer(JSONObject vids) {
        if (vids == null) return null;
        JSONArray vr = vids.optJSONArray("results");
        if (vr == null) return null;
        int bestRank = -1;
        String best = null;
        for (int i = 0; i < vr.length(); i++) {
            JSONObject vo = vr.optJSONObject(i);
            if (vo == null || !"YouTube".equalsIgnoreCase(vo.optString("site"))) continue;
            String key = vo.optString("key", "");
            if (TextUtils.isEmpty(key)) continue;
            String type = vo.optString("type", "");
            boolean official = vo.optBoolean("official", false);
            int rank = ("Trailer".equalsIgnoreCase(type) ? 4 : "Teaser".equalsIgnoreCase(type) ? 2 : 1) + (official ? 2 : 0);
            if (rank > bestRank) { bestRank = rank; best = key; }
        }
        return best;
    }

    /** Full TMDB details (synopsis, runtime/seasons, credits, YouTube trailer, external IDs, recommendations) in one cached call. */
    static Details tmdbDetails(Context c, Nuvio.Item it) {
        String k = tmdbKey(c);
        if (TextUtils.isEmpty(k) || it == null || it.tmdbId <= 0) return null;
        boolean series = "series".equals(it.type);
        String lang = contentLanguage(c);
        String url = "https://api.themoviedb.org/3/" + (series ? "tv" : "movie") + "/" + it.tmdbId
                + "?api_key=" + k + "&language=" + lang
                + "&include_video_language=" + LocaleCfg.logoLanguages(lang)
                + "&append_to_response=credits,videos,recommendations,external_ids";
        JSONObject o = cachedObj(c, url);
        if (o == null) return null;
        Details d = new Details();
        d.overview = o.optString("overview", "");
        d.tagline = o.optString("tagline", "");
        JSONObject ext = o.optJSONObject("external_ids");
        String extImdb = ext == null ? "" : ext.optString("imdb_id", "");
        if (extImdb.startsWith("tt")) {
            d.imdbId = extImdb;
            it.imdbId = extImdb;
        } else if (o.optString("imdb_id", "").startsWith("tt")) {
            d.imdbId = o.optString("imdb_id", "");
            it.imdbId = d.imdbId;
        }
        String date = o.optString(series ? "first_air_date" : "release_date", "");
        d.year = date.length() >= 4 ? date.substring(0, 4) : it.year;
        double v = o.optDouble("vote_average", it.vote);
        d.voteCount = o.optInt("vote_count", 0);
        if (v > 0) d.voteText = "\u2605 " + String.format(java.util.Locale.ROOT, "%.1f", v);
        if (series) {
            int seasons = o.optInt("number_of_seasons", 0);
            int eps = o.optInt("number_of_episodes", 0);
            if (seasons > 0) {
                d.runtimeText = seasons + (seasons == 1 ? " Season" : " Seasons")
                        + (eps > 0 ? " \u00b7 " + eps + " Ep" : "");
            }
            JSONArray cb = o.optJSONArray("created_by");
            if (cb != null && cb.length() > 0) {
                JSONObject c0 = cb.optJSONObject(0);
                if (c0 != null) {
                    d.credit = c0.optString("name", "");
                    d.creditId = c0.optLong("id", 0);
                }
            }
        } else {
            int mins = o.optInt("runtime", 0);
            if (mins > 0) d.runtimeText = mins >= 60 ? (mins / 60) + "h " + (mins % 60) + "m" : mins + "m";
        }
        JSONArray ga = o.optJSONArray("genres");
        if (ga != null && ga.length() > 0) {
            List<String> gs = new ArrayList<>();
            for (int i = 0; i < Math.min(3, ga.length()); i++) {
                JSONObject g = ga.optJSONObject(i);
                String gn = g == null ? "" : g.optString("name", "");
                if (!TextUtils.isEmpty(gn)) gs.add(gn);
            }
            if (!gs.isEmpty()) d.genres = TextUtils.join(", ", gs);
        }
        JSONObject credits = o.optJSONObject("credits");
        if (credits != null) {
            if (TextUtils.isEmpty(d.credit)) {
                JSONArray crew = credits.optJSONArray("crew");
                if (crew != null) {
                    for (int i = 0; i < crew.length(); i++) {
                        JSONObject m = crew.optJSONObject(i);
                        if (m != null && "Director".equals(m.optString("job"))) {
                            d.credit = m.optString("name", "");
                            d.creditId = m.optLong("id", 0);
                            break;
                        }
                    }
                }
            }
            JSONArray cast = credits.optJSONArray("cast");
            if (cast != null) {
                for (int i = 0; i < Math.min(5, cast.length()); i++) {
                    JSONObject m = cast.optJSONObject(i);
                    if (m == null) continue;
                    String nm = m.optString("name", "");
                    if (TextUtils.isEmpty(nm)) continue;
                    long pid = m.optLong("id", 0);
                    String ch = m.optString("character", "");
                    String pp = m.optString("profile_path", "");
                    String photo = !TextUtils.isEmpty(pp) && !"null".equals(pp) ? "https://image.tmdb.org/t/p/w185" + pp : null;
                    d.cast.add(new CastMember(pid, nm, ch, photo));
                }
            }
        }
        d.trailerKey = pickYoutubeTrailer(o.optJSONObject("videos"));
        // English fallback when a non-English TMDB entry lacks a translated synopsis or trailer.
        if (!LocaleCfg.isEnglish(lang) && (TextUtils.isEmpty(d.overview) || TextUtils.isEmpty(d.trailerKey))) {
            JSONObject en = cachedObj(c, "https://api.themoviedb.org/3/" + (series ? "tv" : "movie") + "/" + it.tmdbId
                    + "?api_key=" + k + "&language=en-US&append_to_response=videos");
            if (en != null) {
                if (TextUtils.isEmpty(d.overview)) d.overview = en.optString("overview", "");
                if (TextUtils.isEmpty(d.tagline)) d.tagline = en.optString("tagline", "");
                if (TextUtils.isEmpty(d.trailerKey)) d.trailerKey = pickYoutubeTrailer(en.optJSONObject("videos"));
            }
        }
        if (TextUtils.isEmpty(d.overview)) d.overview = it.desc;
        JSONObject recs = o.optJSONObject("recommendations");
        if (recs != null) {
            List<Nuvio.Item> parsed = parseTmdb(recs.optJSONArray("results"), series ? "series" : "movie", null);
            for (Nuvio.Item r : parsed) {
                if (d.similar.size() >= 5) break;
                if (!TextUtils.isEmpty(r.posterTall) || !TextUtils.isEmpty(r.poster)) d.similar.add(r);
            }
        }
        return d;
    }

    /** Actor or Director biography + sorted Known-For filmography in one cached TMDB call. */
    static PersonDetails tmdbPerson(Context c, long personId) {
        String k = tmdbKey(c);
        if (TextUtils.isEmpty(k) || personId <= 0) return null;
        String lang = contentLanguage(c);
        String url = "https://api.themoviedb.org/3/person/" + personId
                + "?api_key=" + k + "&language=" + lang + "&append_to_response=combined_credits";
        JSONObject o = cachedObj(c, url);
        if (o == null) return null;
        PersonDetails p = new PersonDetails();
        p.id = personId;
        p.name = o.optString("name", "");
        p.department = o.optString("known_for_department", "");
        p.biography = o.optString("biography", "");
        if (!LocaleCfg.isEnglish(lang) && TextUtils.isEmpty(p.biography)) {
            JSONObject en = cachedObj(c, "https://api.themoviedb.org/3/person/" + personId + "?api_key=" + k + "&language=en-US");
            if (en != null) p.biography = en.optString("biography", "");
        }
        String pp = o.optString("profile_path", "");
        if (!TextUtils.isEmpty(pp) && !"null".equals(pp)) p.photoUrl = "https://image.tmdb.org/t/p/w185" + pp;

        List<String> born = new ArrayList<>();
        String bd = o.optString("birthday", "");
        if (bd.length() >= 4) born.add("Born " + bd.substring(0, 4));
        String pob = o.optString("place_of_birth", "");
        if (!TextUtils.isEmpty(pob) && !"null".equals(pob)) born.add(pob);
        p.bornLine = TextUtils.join(" \u00b7 ", born);

        JSONObject cc = o.optJSONObject("combined_credits");
        if (cc != null) {
            // Collect cast + Director/Creator/Writer crew entries, rank by popularity & votes, deduplicate
            List<JSONObject> pool = new ArrayList<>();
            Set<String> directedKeys = new HashSet<>();
            boolean preferCrew = "Directing".equalsIgnoreCase(p.department) || "Writing".equalsIgnoreCase(p.department)
                    || "Creator".equalsIgnoreCase(p.department);
            JSONArray cast = cc.optJSONArray("cast");
            JSONArray crew = cc.optJSONArray("crew");
            if (crew != null) {
                for (int i = 0; i < crew.length(); i++) {
                    JSONObject co = crew.optJSONObject(i);
                    if (co == null) continue;
                    String job = co.optString("job", "");
                    String mt = co.optString("media_type", "");
                    long tid = co.optLong("id", 0);
                    if (("Director".equals(job) || "Creator".equals(job)) && tid > 0) {
                        directedKeys.add(mt + ":" + tid);
                    }
                    if (preferCrew) {
                        if ("Director".equals(job) || "Creator".equals(job) || "Executive Producer".equals(job)
                                || "Screenplay".equals(job) || "Writer".equals(job)) pool.add(co);
                    } else if ("Director".equals(job) || "Creator".equals(job)) {
                        pool.add(co);
                    }
                }
            }
            if (cast != null) {
                for (int i = 0; i < cast.length(); i++) {
                    JSONObject co = cast.optJSONObject(i);
                    if (co != null) pool.add(co);
                }
            }
            java.util.Collections.sort(pool, (a, b) -> {
                double sa = a.optDouble("popularity", 0) + Math.min(200, a.optInt("vote_count", 0)) * 0.15;
                double sb = b.optDouble("popularity", 0) + Math.min(200, b.optInt("vote_count", 0)) * 0.15;
                return Double.compare(sb, sa);
            });
            Set<String> seen = new HashSet<>();
            for (JSONObject co : pool) {
                if (p.credits.size() >= 30) break;
                String mt = co.optString("media_type", "");
                if (!"movie".equals(mt) && !"tv".equals(mt)) continue;
                // Skip talk shows & news appearances (genre 10767 = Talk, 10763 = News)
                JSONArray gi = co.optJSONArray("genre_ids");
                boolean skip = false;
                if (gi != null) for (int g = 0; g < gi.length(); g++) {
                    int gid = gi.optInt(g);
                    if (gid == 10767 || gid == 10763) { skip = true; break; }
                }
                if (skip) continue;
                long tid = co.optLong("id", 0);
                String key = mt + ":" + tid;
                if (tid <= 0 || !seen.add(key)) continue;
                String ps = co.optString("poster_path", "");
                String bdp = co.optString("backdrop_path", "");
                if ((TextUtils.isEmpty(ps) || "null".equals(ps)) && (TextUtils.isEmpty(bdp) || "null".equals(bdp))) continue;

                Nuvio.Item it = new Nuvio.Item();
                it.pkg = U.NUVIO;
                it.type = "tv".equals(mt) ? "series" : "movie";
                it.tmdbId = tid;
                it.imdbId = "tmdb:" + tid;
                it.directed = directedKeys.contains(key);
                it.title = co.optString("movie".equals(mt) ? "title" : "name", "");
                if (TextUtils.isEmpty(it.title)) continue;
                it.desc = co.optString("overview", null);
                if (!TextUtils.isEmpty(bdp) && !"null".equals(bdp)) {
                    it.poster = "https://image.tmdb.org/t/p/original" + bdp;
                    it.thumb = "https://image.tmdb.org/t/p/w780" + bdp;
                }
                if (!TextUtils.isEmpty(ps) && !"null".equals(ps)) it.posterTall = "https://image.tmdb.org/t/p/w342" + ps;
                String dt = co.optString("movie".equals(mt) ? "release_date" : "first_air_date", "");
                if (dt.length() >= 4) it.year = dt.substring(0, 4);
                double vv = co.optDouble("vote_average", 0);
                if (vv > 0 && co.optInt("vote_count", 0) >= 20) {
                    it.vote = (float) vv;
                    it.rating = "\u2605 " + String.format(java.util.Locale.ROOT, "%.1f", vv);
                }
                String ch = co.optString("character", "");
                if (TextUtils.isEmpty(ch)) ch = co.optString("job", "");
                it.channel = ch;
                p.credits.add(it);
            }
        }
        return p;
    }

    static final class SearchResults {
        final List<Nuvio.Item> titles = new ArrayList<>();
        final List<CastMember> people = new ArrayList<>();
    }

    private static final android.util.LruCache<String, SearchResults> searchMem = new android.util.LruCache<>(24);

    /** TMDB multi-search across movies, series, and people (in-memory cached so partial prefixes don't litter disk). */
    static SearchResults searchMulti(Context c, String query) {
        SearchResults out = new SearchResults();
        String k = tmdbKey(c);
        if (TextUtils.isEmpty(k) || TextUtils.isEmpty(query) || query.trim().length() < 2) return out;
        String qKey = query.trim().toLowerCase(java.util.Locale.ROOT);
        String lang = contentLanguage(c);
        String cacheKey = lang + ":" + qKey;
        SearchResults hit = searchMem.get(cacheKey);
        if (hit != null) return hit;
        String url = "https://api.themoviedb.org/3/search/multi?api_key=" + k + "&language=" + lang
                + "&include_adult=false&query=" + Uri.encode(query.trim());
        JSONArray res = null;
        try {
            String body = get(url);
            if (body != null) res = new JSONObject(body).optJSONArray("results");
        } catch (Throwable ignored) {}
        if (res == null) return out;
        final List<double[]> peopleRank = new ArrayList<>(); // {popularity, index in out.people, 1 = searched by full name}
        for (int i = 0; i < res.length(); i++) {
            JSONObject o = res.optJSONObject(i);
            if (o == null) continue;
            String mt = o.optString("media_type", "");
            if ("person".equals(mt)) {
                long pid = o.optLong("id", 0);
                String nm = o.optString("name", "");
                if (pid <= 0 || TextUtils.isEmpty(nm)) continue;
                String dept = o.optString("known_for_department", "");
                String pp = o.optString("profile_path", "");
                String photo = !TextUtils.isEmpty(pp) && !"null".equals(pp) ? "https://image.tmdb.org/t/p/w185" + pp : null;
                if (!worthShowingPerson(o, nm, dept, photo, qKey)) continue;
                boolean exact = fullNameSearch(nm, qKey);
                peopleRank.add(new double[] {o.optDouble("popularity", 0), out.people.size(), exact ? 1 : 0});
                out.people.add(new CastMember(pid, nm, dept, photo));
            } else if ("movie".equals(mt) || "tv".equals(mt)) {
                if (out.titles.size() >= 12) continue;
                long tid = o.optLong("id", 0);
                String title = o.optString("movie".equals(mt) ? "title" : "name", "");
                if (tid <= 0 || TextUtils.isEmpty(title)) continue;
                String ps = o.optString("poster_path", "");
                String bd = o.optString("backdrop_path", "");
                if ((TextUtils.isEmpty(ps) || "null".equals(ps)) && (TextUtils.isEmpty(bd) || "null".equals(bd))) continue;
                Nuvio.Item it = new Nuvio.Item();
                it.pkg = U.NUVIO;
                it.type = "tv".equals(mt) ? "series" : "movie";
                it.tmdbId = tid;
                it.imdbId = "tmdb:" + tid;
                it.title = title;
                it.origTitle = o.optString("movie".equals(mt) ? "original_title" : "original_name", null);
                it.desc = o.optString("overview", null);
                if (!TextUtils.isEmpty(bd) && !"null".equals(bd)) {
                    it.poster = "https://image.tmdb.org/t/p/original" + bd;
                    it.thumb = "https://image.tmdb.org/t/p/w780" + bd;
                }
                if (!TextUtils.isEmpty(ps) && !"null".equals(ps)) it.posterTall = "https://image.tmdb.org/t/p/w342" + ps;
                String dt = o.optString("movie".equals(mt) ? "release_date" : "first_air_date", "");
                if (dt.length() >= 4) it.year = dt.substring(0, 4);
                double vv = o.optDouble("vote_average", 0);
                if (vv > 0 && o.optInt("vote_count", 0) >= 15) {
                    it.vote = (float) vv;
                    it.rating = "\u2605 " + String.format(java.util.Locale.ROOT, "%.1f", vv);
                }
                JSONArray gi = o.optJSONArray("genre_ids");
                if (gi != null) {
                    List<String> gs = new ArrayList<>();
                    for (int g = 0; g < gi.length() && gs.size() < 2; g++) {
                        String gn = genreName(gi.optInt(g));
                        if (gn != null) gs.add(gn);
                    }
                    if (!gs.isEmpty()) it.genre = TextUtils.join(", ", gs);
                }
                out.titles.add(it);
            }
        }
        // Best-known first, at most 8, and namesakes far less known than the best match left out
        // ("villeneuve" shows Denis Villeneuve, not fifteen other Villeneuves).
        java.util.Collections.sort(peopleRank, (a, b) -> Double.compare(b[0], a[0]));
        double top = peopleRank.isEmpty() ? 0 : peopleRank.get(0)[0];
        List<CastMember> ranked = new ArrayList<>();
        for (int i = 0; i < peopleRank.size() && ranked.size() < 8; i++) {
            double[] r = peopleRank.get(i);
            if (r[2] == 0 && r[0] < top * 0.15) continue;
            ranked.add(out.people.get((int) r[1]));
        }
        out.people.clear();
        out.people.addAll(ranked);
        searchMem.put(cacheKey, out);
        return out;
    }

    /** The search is this person's full name (two words or more; a single word is just as likely a title). */
    static boolean fullNameSearch(String name, String query) {
        return query.indexOf(' ') > 0 && name.trim().toLowerCase(java.util.Locale.ROOT).equals(query);
    }

    /** Actors and directors people would look for: someone searched by full name always shows; otherwise only
     *  on-screen or behind-the-camera people with a photo, known for something, and not entirely obscure. */
    static boolean worthShowingPerson(JSONObject o, String name, String dept, String photo, String query) {
        if (fullNameSearch(name, query)) return true;
        if (photo == null) return false;
        if (!("Acting".equals(dept) || "Directing".equals(dept) || "Writing".equals(dept) || "Creator".equals(dept))) return false;
        JSONArray known = o.optJSONArray("known_for");
        if (known == null || known.length() == 0) return false;
        return o.optDouble("popularity", 0) >= 0.3; // TMDB: stars score 5-15, known local actors ~0.5, namesakes ~0.1
    }

    /** Ensures a Continue Watching item has a resolved TMDB ID & type before opening DetailsSheet. */
    static void resolveTmdb(Context c, Nuvio.Item it) {
        if (it == null || it.tmdbId > 0) return;
        if (it.matchId > 0) {
            it.tmdbId = it.matchId;
            if (TextUtils.isEmpty(it.type)) it.type = "tv".equals(it.matchType) ? "series" : "movie";
            return;
        }
        String k = tmdbKey(c);
        if (TextUtils.isEmpty(k) || TextUtils.isEmpty(it.title)) return;
        boolean series = !TextUtils.isEmpty(it.episode) && it.episode.matches("^S\\d+ E\\d+.*");
        String base = "https://api.themoviedb.org/3/search/";
        JSONArray r = cachedGet(c, base + (series ? "tv" : "movie") + "?api_key=" + k + "&query=" + Uri.encode(it.title), "results");
        if ((r == null || r.length() == 0) && !series) {
            r = cachedGet(c, base + "tv?api_key=" + k + "&query=" + Uri.encode(it.title), "results");
            series = r != null && r.length() > 0;
        }
        JSONObject o = r == null ? null : r.optJSONObject(0);
        if (o == null) return;
        it.tmdbId = o.optLong("id", 0);
        it.matchId = it.tmdbId;
        it.matchType = series ? "tv" : "movie";
        it.type = series ? "series" : "movie";
        if (TextUtils.isEmpty(it.imdbId) && it.tmdbId > 0) it.imdbId = "tmdb:" + it.tmdbId;
        if (TextUtils.isEmpty(it.poster)) {
            String bd = o.optString("backdrop_path", "");
            if (!TextUtils.isEmpty(bd) && !"null".equals(bd)) it.poster = "https://image.tmdb.org/t/p/original" + bd;
        }
        if (TextUtils.isEmpty(it.posterTall)) {
            String ps = o.optString("poster_path", "");
            if (!TextUtils.isEmpty(ps) && !"null".equals(ps)) it.posterTall = "https://image.tmdb.org/t/p/w342" + ps;
        }
    }

    /** Opens a YouTube trailer, preferring TizenTube Cobalt, then SmartTube, else the system YouTube app. */
    static boolean openTrailer(Context c, String youtubeKey) {
        if (TextUtils.isEmpty(youtubeKey)) return false;
        Uri uri = Uri.parse("https://www.youtube.com/watch?v=" + youtubeKey);
        String[] preferred = {
                "io.gh.reisxd.tizentube.cobalt",
                "com.teamsmart.videomanager.tv",
                "com.liskovsoft.smarttubetv2.beta",
                "com.liskovsoft.smarttubetv.beta",
                "com.google.android.youtube.tv"
        };
        android.content.pm.PackageManager pm = c.getPackageManager();
        for (String pkg : preferred) {
            if (U.isInstalled(pm, pkg)) {
                Intent i = new Intent(Intent.ACTION_VIEW, uri).setPackage(pkg);
                if (Apps.start(c, i)) return true;
            }
        }
        return Apps.start(c, new Intent(Intent.ACTION_VIEW, uri));
    }

    // ---------------------------------------------------------------- open in player (Nuvio forks + Stremio)

    static boolean open(Context c, Nuvio.Item it) {
        return openIn(c, it, U.playerPkg(c));
    }

    /** Opens a title in a specific player package (Nuvio fork or Stremio). */
    static boolean openIn(Context c, Nuvio.Item it, String pkg) {
        if (it == null) return false;
        Profiles.claimCwOnOpen(c, it);
        final String target = TextUtils.isEmpty(pkg) ? U.playerPkg(c) : pkg;
        // Populate discovered Nuvio/Stremio sets on cold start if a saved custom fork package isn't a known prefix.
        if (!U.isNuvioPkg(target) && !U.isStremioPkg(target)) U.installedPlayerPkgs(c);
        if (U.isStremioPkg(target)) {
            if (!TextUtils.isEmpty(it.imdbId) && it.imdbId.startsWith("tt")) {
                return launchStremio(c, target, it.type, it.imdbId);
            }
            if (stremioLaunching) return true;
            stremioLaunching = true;
            final Context app = c.getApplicationContext();
            U.MAIN.post(() -> android.widget.Toast.makeText(app, "Opening in " + U.playerLabel(app, target) + "\u2026",
                    android.widget.Toast.LENGTH_SHORT).show());
            // Resolve IMDb ID from TMDB external_ids off the main thread when launching directly (e.g. long-press).
            U.IO.execute(() -> {
                String imdb = null;
                try {
                    if (it.tmdbId <= 0) resolveTmdb(app, it);
                    imdb = resolveImdbId(app, it);
                } finally {
                    final String resolved = imdb;
                    U.MAIN.post(() -> {
                        stremioLaunching = false;
                        if (!TextUtils.isEmpty(resolved)) launchStremio(app, target, it.type, resolved);
                        else Apps.launchPackage(app, target);
                    });
                }
            });
            return true;
        }
        if (!U.isNuvioPkg(target)) {
            return Apps.launchPackage(c, target);
        }
        List<String> links = new ArrayList<>();
        if (it.tmdbId > 0) {
            links.add("nuvio://tmdb/" + it.type + "/" + it.tmdbId);
        } else {
            links.add("nuvio://" + it.type + "/" + it.imdbId);
            links.add("nuvio://detail/" + it.type + "/" + it.imdbId);
        }
        for (String l : links) {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(l)).setPackage(target);
            if (Apps.start(c, i)) { Apps.noteLaunch(c, target); return true; }
        }
        return Apps.launchPackage(c, target);
    }

    private static boolean launchStremio(Context c, String pkg, String type, String imdbId) {
        String uri = LocaleCfg.stremioUri(type, imdbId);
        if (uri != null) {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(pkg);
            if (Apps.start(c, i)) { Apps.noteLaunch(c, pkg); return true; }
            Intent any = new Intent(Intent.ACTION_VIEW, Uri.parse(uri));
            if (Apps.start(c, any)) { Apps.noteLaunch(c, pkg); return true; }
        }
        return Apps.launchPackage(c, pkg);
    }

    /** Resolves and caches a title's IMDb ID (tt...) via TMDB external_ids for Stremio deep links. */
    static String resolveImdbId(Context c, Nuvio.Item it) {
        if (it == null) return null;
        if (!TextUtils.isEmpty(it.imdbId) && it.imdbId.startsWith("tt")) return it.imdbId;
        String k = tmdbKey(c);
        if (TextUtils.isEmpty(k) || it.tmdbId <= 0) return null;
        boolean series = "series".equals(it.type);
        JSONObject o = cachedObj(c, "https://api.themoviedb.org/3/" + (series ? "tv" : "movie") + "/" + it.tmdbId
                + "/external_ids?api_key=" + k);
        if (o == null) return null;
        String imdb = o.optString("imdb_id", "");
        if (imdb.startsWith("tt")) {
            it.imdbId = imdb;
            return imdb;
        }
        return null;
    }

    // ---------------------------------------------------------------- http + disk cache

    private static JSONObject cachedObj(Context c, String url) {
        return cachedObj(c, url, 6 * 3600_000L);
    }

    private static JSONObject cachedObj(Context c, String url, long maxAgeMs) {
        try {
            File f = Img.file(c, "json:" + url);
            String body = null;
            boolean fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < maxAgeMs;
            if (!fresh) {
                body = get(url);
                if (body != null) try (FileOutputStream o = new FileOutputStream(f)) { o.write(body.getBytes("UTF-8")); }
            }
            if (body == null && f.exists()) body = read(f);
            return body == null ? null : new JSONObject(body);
        } catch (Throwable t) {
            Log.w(TAG, "get " + url.replaceAll("api_key=[^&]+", "api_key=…"), t);
            return null;
        }
    }

    private static JSONArray cachedGet(Context c, String url, String arrayKey) {
        return cachedGet(c, url, arrayKey, 6 * 3600_000L);
    }

    private static JSONArray cachedGet(Context c, String url, String arrayKey, long maxAgeMs) {
        JSONObject o = cachedObj(c, url, maxAgeMs);
        return o == null ? null : o.optJSONArray(arrayKey);
    }

    /** Fetches multiple cached TMDB URLs concurrently when any are cold/stale (zero thread overhead when warm). */
    private static JSONArray[] cachedGetAll(final Context c, final String[] urls, final String arrayKey) {
        return cachedGetAll(c, urls, arrayKey, 6 * 3600_000L);
    }

    static JSONArray[] cachedGetAll(final Context c, final String[] urls, final String arrayKey, final long maxAgeMs) {
        final JSONArray[] out = new JSONArray[urls.length];
        Thread[] workers = new Thread[urls.length];
        long now = System.currentTimeMillis();
        for (int i = 0; i < urls.length; i++) {
            final String u = urls[i];
            if (u == null) continue;
            boolean fresh = false;
            try {
                File f = Img.file(c, "json:" + u);
                fresh = f.exists() && now - f.lastModified() < maxAgeMs;
            } catch (Throwable ignored) {}
            if (fresh) {
                out[i] = cachedGet(c, u, arrayKey, maxAgeMs);
            } else {
                final int idx = i;
                workers[i] = new Thread(() -> out[idx] = cachedGet(c, u, arrayKey, maxAgeMs), "tmdb-" + i);
                workers[i].start();
            }
        }
        // One shared deadline, longer than a single request may take (8 s connect + 15 s read), so a slow answer is
        // still used. Anything not back by then falls back to the last saved copy, as the one-by-one fetch did.
        long end = System.currentTimeMillis() + 25_000L;
        for (Thread w : workers) {
            if (w == null) continue;
            long left = end - System.currentTimeMillis();
            if (left > 0) try { w.join(left); } catch (InterruptedException ignored) {}
        }
        JSONArray[] res = out.clone(); // a late worker must not change what the caller is reading
        for (int i = 0; i < urls.length; i++) {
            if (res[i] == null && urls[i] != null) res[i] = savedCopy(c, urls[i], arrayKey);
        }
        return res;
    }

    /** The last saved answer for a URL, however old, or null. */
    private static JSONArray savedCopy(Context c, String url, String arrayKey) {
        try {
            File f = Img.file(c, "json:" + url);
            if (!f.exists()) return null;
            return new JSONObject(read(f)).optJSONArray(arrayKey);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String get(String url) {
        HttpURLConnection con = null;
        try {
            String[] req = Http.prepareTmdbRequest(url);
            con = (HttpURLConnection) new URL(req[0]).openConnection();
            con.setConnectTimeout(8000);
            con.setReadTimeout(15000);
            con.setRequestProperty("User-Agent", "VesperHome/1.2 (Android TV)");
            if (req[1] != null) con.setRequestProperty("Authorization", "Bearer " + req[1]);
            if (con.getResponseCode() != 200) return null;
            try (InputStream in = con.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] b = new byte[16384];
                int n;
                while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                return bo.toString("UTF-8");
            }
        } catch (Throwable t) {
            return null;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static String read(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] b = new byte[16384];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return bo.toString("UTF-8");
        }
    }
}
