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
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Xperience addon HTTP client, dual-schema collections parser (Nuvio collections export and
 * Xperience profile export), Mood Picker row resolver, and disk-cached focus video fetcher
 * with 404 negative caching.
 */
final class XperienceClient {
    private static final String TAG = "VesperXperience";
    static final long MANIFEST_TTL_MS = 6L * 3600_000L;
    static final long CATALOG_TTL_MS = 30L * 60_000L;
    static final long VIDEO_CACHE_MAX_BYTES = 48L * 1024L * 1024L;
    static final String CDN_COVER_PREFIX = "https://cdn.xperience-app.com/covers/default/";
    private static final String COLLECTIONS_FILE = "xperience_collections.json";
    private static final String P_MISSING_VIDS = "xp_missing_vids_v1";

    static final class CatalogRef {
        final String type;
        final String catalogId;
        final String name;
        CatalogRef(String type, String catalogId, String name) {
            this.type = type == null ? "movie" : type;
            this.catalogId = catalogId == null ? "" : catalogId;
            this.name = name == null ? "" : name;
        }
    }

    static final class Folder {
        final String id;
        final String title;
        final boolean hideTitle;
        final String coverUrl;
        final String heroBackdropUrl;
        final String titleLogoUrl;
        final String focusVideoUrl;
        final List<CatalogRef> catalogs;

        Folder(String id, String title, boolean hideTitle, String coverUrl,
               String heroBackdropUrl, String titleLogoUrl, String focusVideoUrl,
               List<CatalogRef> catalogs) {
            this.id = id == null ? "" : id;
            this.title = title == null ? "" : title;
            this.hideTitle = hideTitle;
            this.coverUrl = coverUrl;
            this.heroBackdropUrl = heroBackdropUrl;
            this.titleLogoUrl = titleLogoUrl;
            this.focusVideoUrl = focusVideoUrl;
            this.catalogs = catalogs == null ? Collections.emptyList() : catalogs;
        }
    }

    static final class Collection {
        final String id;
        final String title;
        final String viewMode;
        final List<Folder> folders;

        Collection(String id, String title, String viewMode, List<Folder> folders) {
            this.id = id == null ? "" : id;
            this.title = title == null ? "" : title;
            this.viewMode = viewMode == null ? "FOLLOW_LAYOUT" : viewMode;
            this.folders = folders == null ? Collections.emptyList() : folders;
        }
    }

    static final class ManifestCatalog {
        final String type;
        final String id;
        final String name;

        ManifestCatalog(String type, String id, String name) {
            this.type = type == null ? "" : type;
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
        }
    }

    static final class HomeRow {
        final String catalogId;
        final String type;
        final String name;

        HomeRow(String catalogId, String type, String name) {
            this.catalogId = catalogId == null ? "" : catalogId;
            this.type = type == null ? "" : type;
            this.name = name == null ? "" : name;
        }
    }

    static final class ParsedBundle {
        final List<Collection> collections;
        final List<HomeRow> homeRows;

        ParsedBundle(List<Collection> collections, List<HomeRow> homeRows) {
            this.collections = collections;
            this.homeRows = homeRows;
        }
    }

    /** Pure, host-JVM testable parsers & URL helpers (zero Android runtime dependencies). */
    static final class Parser {
        private Parser() {}

        static String normalizeBaseUrl(String raw) {
            if (raw == null) return "";
            String v = raw.trim();
            if (v.isEmpty()) return "";
            if (v.matches(".*\\s+.*")) return null;
            if (v.startsWith("stremio://")) v = "https://" + v.substring("stremio://".length());
            if (v.startsWith("http://") || (v.contains("://") && !v.startsWith("https://"))) return null;
            if (!v.startsWith("https://")) {
                if (!v.contains(".")) return null;
                v = "https://" + v;
            }
            if (v.length() <= 8) return null;
            int q = v.indexOf('?');
            String pathPart = (q >= 0 ? v.substring(0, q) : v).replaceAll("/+$", "");
            String queryPart = q >= 0 ? v.substring(q) : "";
            if (pathPart.toLowerCase(Locale.ROOT).endsWith("/manifest.json")) {
                pathPart = pathPart.substring(0, pathPart.length() - "/manifest.json".length()).replaceAll("/+$", "");
            }
            return pathPart + queryPart;
        }

        static String buildEndpointUrl(String base, String suffixPath) {
            if (base == null || base.isEmpty()) return "";
            int q = base.indexOf('?');
            if (q >= 0) {
                return base.substring(0, q).replaceAll("/+$", "") + suffixPath + base.substring(q);
            }
            return base.replaceAll("/+$", "") + suffixPath;
        }

        private static String cleanOpt(JSONObject o, String key) {
            if (o == null || !o.has(key) || o.isNull(key)) return null;
            String s = o.optString(key, "").trim();
            return s.isEmpty() || "null".equalsIgnoreCase(s) ? null : s;
        }

        static String resolveCoverUrl(String coverImageUrl, String defaultCoverSlug) {
            if (coverImageUrl != null && !coverImageUrl.trim().isEmpty() && !"null".equalsIgnoreCase(coverImageUrl.trim())) {
                return coverImageUrl.trim();
            }
            if (defaultCoverSlug != null && !defaultCoverSlug.trim().isEmpty() && !"null".equalsIgnoreCase(defaultCoverSlug.trim())) {
                return CDN_COVER_PREFIX + defaultCoverSlug.trim() + ".webp";
            }
            return null;
        }

        static String resolveFocusVideoUrl(String focusVideoUrl, String focusGifUrl, boolean focusGifEnabled) {
            if (focusVideoUrl != null && !focusVideoUrl.trim().isEmpty() && !"null".equalsIgnoreCase(focusVideoUrl.trim())) {
                return focusVideoUrl.trim();
            }
            if (!focusGifEnabled || focusGifUrl == null || focusGifUrl.trim().isEmpty()) return null;
            String gif = focusGifUrl.trim();
            int q = gif.indexOf('?');
            String path = q >= 0 ? gif.substring(0, q) : gif;
            String query = q >= 0 ? gif.substring(q) : "";
            String lower = path.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".gif")) {
                return path.substring(0, path.length() - 4) + ".mp4" + query;
            }
            return null;
        }

        /**
         * Parses either a Nuvio collections export (top-level JSONArray) or an Xperience profile
         * export (top-level JSONObject with config.collections, config.home_order, config.home_rows).
         */
        static ParsedBundle parseBundle(String rawJson) {
            List<Collection> cols = new ArrayList<>();
            List<HomeRow> rows = new ArrayList<>();
            if (rawJson == null || rawJson.trim().isEmpty()) return new ParsedBundle(cols, rows);
            String trimmed = rawJson.trim();
            try {
                JSONArray colArr = null;
                List<String> colOrder = new ArrayList<>();
                if (trimmed.startsWith("[")) {
                    colArr = new JSONArray(trimmed);
                } else if (trimmed.startsWith("{")) {
                    JSONObject root = new JSONObject(trimmed);
                    JSONObject cfg = root.optJSONObject("config");
                    if (cfg == null) cfg = root;
                    colArr = cfg.optJSONArray("collections");
                    JSONArray homeOrder = cfg.optJSONArray("home_order");
                    if (homeOrder != null) {
                        for (int i = 0; i < homeOrder.length(); i++) {
                            JSONObject ho = homeOrder.optJSONObject(i);
                            if (ho != null && "collection".equals(ho.optString("kind"))) {
                                String cid = cleanOpt(ho, "id");
                                if (cid != null) colOrder.add(cid);
                            }
                        }
                    }
                    Map<String, String> nameOverrides = new HashMap<>();
                    JSONObject ov = cfg.optJSONObject("catalog_name_overrides");
                    if (ov != null) {
                        java.util.Iterator<String> it = ov.keys();
                        while (it.hasNext()) {
                            String k = it.next();
                            String v = cleanOpt(ov, k);
                            if (v != null) nameOverrides.put(k, v);
                        }
                    }
                    JSONArray hr = cfg.optJSONArray("home_rows");
                    if (hr != null) {
                        List<JSONObject> sortedRows = new ArrayList<>();
                        for (int i = 0; i < hr.length(); i++) {
                            JSONObject ro = hr.optJSONObject(i);
                            if (ro != null && ro.optBoolean("enabled", true)) sortedRows.add(ro);
                        }
                        Collections.sort(sortedRows, (a, b) -> Integer.compare(a.optInt("position", 0), b.optInt("position", 0)));
                        for (JSONObject ro : sortedRows) {
                            String cid = cleanOpt(ro, "catalog_id");
                            if (cid == null) continue;
                            String label = cleanOpt(ro, "custom_name");
                            if (label == null) label = nameOverrides.get(cid);
                            if (label == null) label = humanizeCatalogId(cid);
                            rows.add(new HomeRow(cid, "", label));
                        }
                    }
                }
                if (colArr != null) {
                    for (int i = 0; i < colArr.length(); i++) {
                        JSONObject co = colArr.optJSONObject(i);
                        if (co == null) continue;
                        String id = cleanOpt(co, "id");
                        String title = cleanOpt(co, "title");
                        if (title == null) continue;
                        String viewMode = cleanOpt(co, "viewMode");
                        JSONArray fa = co.optJSONArray("folders");
                        List<Folder> folders = new ArrayList<>();
                        if (fa != null) {
                            for (int j = 0; j < fa.length(); j++) {
                                JSONObject fo = fa.optJSONObject(j);
                                if (fo == null) continue;
                                String fid = cleanOpt(fo, "id");
                                String ftitle = cleanOpt(fo, "title");
                                if (ftitle == null) continue;
                                String cover = resolveCoverUrl(cleanOpt(fo, "coverImageUrl"), cleanOpt(fo, "defaultCoverSlug"));
                                String hero = cleanOpt(fo, "heroBackdropUrl");
                                String logo = cleanOpt(fo, "titleLogoUrl");
                                String fvid = resolveFocusVideoUrl(
                                        cleanOpt(fo, "focusVideoUrl"),
                                        cleanOpt(fo, "focusGifUrl"),
                                        fo.optBoolean("focusGifEnabled", false));
                                List<CatalogRef> cRefs = new ArrayList<>();
                                JSONArray cs = fo.optJSONArray("catalogSources");
                                if (cs == null) cs = fo.optJSONArray("sources");
                                if (cs != null) {
                                    for (int k = 0; k < cs.length(); k++) {
                                        JSONObject so = cs.optJSONObject(k);
                                        if (so == null) continue;
                                        String catId = cleanOpt(so, "catalogId");
                                        String type = cleanOpt(so, "type");
                                        if (catId != null) {
                                            cRefs.add(new CatalogRef(type != null ? type : "movie", catId, humanizeCatalogId(catId)));
                                        }
                                    }
                                }
                                folders.add(new Folder(fid, ftitle, fo.optBoolean("hideTitle", false),
                                        cover, hero, logo, fvid, cRefs));
                            }
                        }
                        if (!folders.isEmpty()) {
                            cols.add(new Collection(id != null ? id : title, title, viewMode, folders));
                        }
                    }
                }
                cols = orderCollections(cols, colOrder);
            } catch (Throwable ignored) {}
            return new ParsedBundle(cols, rows);
        }

        /** Orders collections by profile home_order if present, else Streaming -> Genres -> Film Collections -> Runtime -> others. */
        static List<Collection> orderCollections(List<Collection> input, List<String> homeOrderIds) {
            if (input == null || input.size() <= 1) return input == null ? new ArrayList<>() : input;
            List<Collection> out = new ArrayList<>(input.size());
            Set<String> used = new HashSet<>();
            if (homeOrderIds != null && !homeOrderIds.isEmpty()) {
                for (String id : homeOrderIds) {
                    for (Collection c : input) {
                        if (id.equals(c.id) && used.add(c.id)) out.add(c);
                    }
                }
            } else {
                String[] preferred = {"streaming", "genres", "film collections", "runtime"};
                for (String pref : preferred) {
                    for (Collection c : input) {
                        if (c.title.toLowerCase(Locale.ROOT).equals(pref) && used.add(c.id)) out.add(c);
                    }
                }
            }
            for (Collection c : input) {
                if (used.add(c.id)) out.add(c);
            }
            return out;
        }

        static List<ManifestCatalog> parseManifestCatalogs(String rawJson) {
            List<ManifestCatalog> out = new ArrayList<>();
            if (rawJson == null || rawJson.trim().isEmpty()) return out;
            try {
                JSONObject root = new JSONObject(rawJson);
                JSONArray arr = root.optJSONArray("catalogs");
                if (arr == null) return out;
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String id = cleanOpt(o, "id");
                    String type = cleanOpt(o, "type");
                    String name = cleanOpt(o, "name");
                    if (id != null && type != null) {
                        out.add(new ManifestCatalog(type, id, name != null ? name : humanizeCatalogId(id)));
                    }
                }
            } catch (Throwable ignored) {}
            return out;
        }

        /**
         * Resolves Mood Picker pills by matching profile home_rows against manifest.json so mixed-type
         * merged/AI catalogs always use the exact {type} exposed by the live Xperience manifest.
         */
        static List<HomeRow> resolveMoodPills(List<ManifestCatalog> manifestCatalogs, List<HomeRow> profileRows) {
            List<HomeRow> out = new ArrayList<>();
            if (manifestCatalogs == null || manifestCatalogs.isEmpty()) return out;
            Map<String, ManifestCatalog> byId = new LinkedHashMap<>();
            for (ManifestCatalog mc : manifestCatalogs) {
                if (!byId.containsKey(mc.id)) byId.put(mc.id, mc);
            }
            Set<String> seen = new HashSet<>();
            if (profileRows != null && !profileRows.isEmpty()) {
                for (HomeRow hr : profileRows) {
                    ManifestCatalog mc = byId.get(hr.catalogId);
                    if (mc != null && seen.add(mc.id)) {
                        String label = (hr.name != null && !hr.name.isEmpty()) ? hr.name : mc.name;
                        out.add(new HomeRow(mc.id, mc.type, label));
                    }
                }
            }
            if (out.isEmpty()) {
                for (ManifestCatalog mc : manifestCatalogs) {
                    if (isFolderSubCatalog(mc.id)) continue;
                    if (seen.add(mc.id)) out.add(new HomeRow(mc.id, mc.type, mc.name));
                    if (out.size() >= 12) break;
                }
            }
            return out;
        }

        static boolean isFolderSubCatalog(String id) {
            if (id == null) return true;
            String s = id.toLowerCase(Locale.ROOT);
            return s.startsWith("genre_") || s.startsWith("streaming_") || s.startsWith("snoak_")
                    || s.startsWith("collection_") || s.startsWith("runtime_");
        }

        static String humanizeCatalogId(String id) {
            if (id == null || id.isEmpty()) return "Catalog";
            String s = id;
            if (s.startsWith("new_latest_airing_shows")) return "Latest Airing Shows";
            s = s.replaceAll("^(genre_|streaming_|snoak_|collection_|runtime_|new_)", "");
            s = s.replaceAll("_(movies|series)$", " ($1)");
            s = s.replace('_', ' ').trim();
            if (s.isEmpty()) return id;
            String[] words = s.split("\\s+");
            StringBuilder sb = new StringBuilder();
            for (String w : words) {
                if (w.isEmpty()) continue;
                if (sb.length() > 0) sb.append(' ');
                if (w.equals("(movies)")) sb.append("Movies");
                else if (w.equals("(series)")) sb.append("Series");
                else sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1));
            }
            return sb.toString();
        }

        static List<Nuvio.Item> parseCatalogMetas(String rawJson, String fallbackType) {
            List<Nuvio.Item> out = new ArrayList<>();
            if (rawJson == null || rawJson.trim().isEmpty()) return out;
            try {
                JSONObject root = new JSONObject(rawJson);
                JSONArray metas = root.optJSONArray("metas");
                if (metas == null) return out;
                for (int i = 0; i < metas.length(); i++) {
                    JSONObject o = metas.optJSONObject(i);
                    if (o == null) continue;
                    String title = cleanOpt(o, "name");
                    if (title == null) continue;
                    String rawId = cleanOpt(o, "id");
                    String imdb = cleanOpt(o, "imdb_id");
                    if (imdb == null && rawId != null && rawId.startsWith("tt")) imdb = rawId;
                    long tmdbId = o.optLong("tmdb_id", 0L);
                    if (tmdbId <= 0 && rawId != null && rawId.startsWith("tmdb:")) {
                        try { tmdbId = Long.parseLong(rawId.substring(5).trim()); } catch (Throwable ignored) {}
                    }
                    if (imdb == null && tmdbId <= 0 && rawId == null) continue;
                    String itemType = cleanOpt(o, "type");
                    if (itemType == null) itemType = fallbackType;
                    String normType = ("series".equalsIgnoreCase(itemType) || "tv".equalsIgnoreCase(itemType)) ? "series" : "movie";

                    Nuvio.Item it = new Nuvio.Item();
                    it.pkg = U.NUVIO;
                    it.type = normType;
                    it.tmdbId = tmdbId;
                    it.imdbId = imdb != null ? imdb : (tmdbId > 0 ? "tmdb:" + tmdbId : rawId);
                    it.title = title;
                    it.desc = cleanOpt(o, "description");
                    it.posterTall = cleanOpt(o, "poster");
                    it.poster = cleanOpt(o, "background");
                    if (it.poster == null) it.poster = it.posterTall;
                    it.thumb = it.poster;
                    it.logo = cleanOpt(o, "logo");
                    String rel = cleanOpt(o, "releaseInfo");
                    if (rel != null) it.year = rel.length() > 9 ? rel.substring(0, 9) : rel;
                    String rating = cleanOpt(o, "imdbRating");
                    if (rating != null) it.rating = "\u2605 " + rating;
                    JSONArray g = o.optJSONArray("genres");
                    if (g != null && g.length() > 0) {
                        StringBuilder sb = new StringBuilder();
                        for (int x = 0; x < Math.min(2, g.length()); x++) {
                            String gn = g.optString(x, "").trim();
                            if (!gn.isEmpty()) {
                                if (sb.length() > 0) sb.append(", ");
                                sb.append(gn);
                            }
                        }
                        if (sb.length() > 0) it.genre = sb.toString();
                    }
                    out.add(it);
                }
            } catch (Throwable ignored) {}
            return out;
        }
    }

    // ------------------------------------------------------------------ runtime state & caches

    private static final Object LOCK = new Object();
    private static List<ManifestCatalog> memManifest;
    private static long memManifestAt;
    private static String memManifestUrl;
    private static ParsedBundle memBundle;
    private static int memBundleRev = -1;
    private static final Map<String, List<Nuvio.Item>> memCatalogs = new HashMap<>();
    private static final Map<String, Long> memCatalogAt = new HashMap<>();
    private static final Set<String> missingVideos = Collections.synchronizedSet(new HashSet<>());
    private static volatile boolean missingVideosLoaded;

    private XperienceClient() {}

    static String baseUrl(Context c) {
        String norm = Parser.normalizeBaseUrl(U.prefs(c).getString(U.P_XPERIENCE_URL, ""));
        return norm == null ? "" : norm;
    }

    static boolean isConfigured(Context c) {
        return !TextUtils.isEmpty(baseUrl(c)) || collectionsFile(c).exists();
    }

    static void clearMemCache() {
        synchronized (LOCK) {
            memManifest = null;
            memManifestAt = 0L;
            memManifestUrl = null;
            memBundle = null;
            memBundleRev = -1;
            memCatalogs.clear();
            memCatalogAt.clear();
        }
    }

    static File collectionsFile(Context c) {
        return new File(c.getFilesDir(), COLLECTIONS_FILE);
    }

    /** Validates and persists an uploaded Xperience collections or profile JSON file. Returns folder count or -1 if invalid. */
    static int saveCollectionsJson(Context c, String rawJson) {
        ParsedBundle parsed = Parser.parseBundle(rawJson);
        int folders = 0;
        for (Collection col : parsed.collections) folders += col.folders.size();
        if (folders == 0 && parsed.homeRows.isEmpty()) return -1;
        File dst = collectionsFile(c);
        File tmp = new File(c.getFilesDir(), COLLECTIONS_FILE + ".tmp");
        try (FileOutputStream os = new FileOutputStream(tmp)) {
            os.write(rawJson.getBytes(StandardCharsets.UTF_8));
            os.flush();
        } catch (Throwable t) {
            tmp.delete();
            return -1;
        }
        if (!tmp.renameTo(dst)) {
            tmp.delete();
            return -1;
        }
        SharedPreferences p = U.prefs(c);
        int nextRev = p.getInt(U.P_XPERIENCE_REV, 0) + 1;
        p.edit().putInt(U.P_XPERIENCE_REV, nextRev).apply();
        synchronized (LOCK) {
            memBundle = parsed;
            memBundleRev = nextRev;
        }
        return folders;
    }

    static ParsedBundle loadBundle(Context c) {
        int rev = U.prefs(c).getInt(U.P_XPERIENCE_REV, 0);
        synchronized (LOCK) {
            if (memBundle != null && memBundleRev == rev) return memBundle;
        }
        File f = collectionsFile(c);
        if (!f.exists() || f.length() == 0) {
            return new ParsedBundle(Collections.emptyList(), Collections.emptyList());
        }
        try {
            String raw = readFile(f);
            ParsedBundle parsed = Parser.parseBundle(raw);
            synchronized (LOCK) {
                memBundle = parsed;
                memBundleRev = rev;
            }
            return parsed;
        } catch (Throwable t) {
            Log.w(TAG, "loadBundle failed: " + t.getClass().getSimpleName());
            return new ParsedBundle(Collections.emptyList(), Collections.emptyList());
        }
    }

    static Folder findFolder(Context c, String folderId) {
        if (TextUtils.isEmpty(folderId)) return null;
        ParsedBundle b = loadBundle(c);
        for (Collection col : b.collections) {
            for (Folder f : col.folders) {
                if (folderId.equals(f.id)) return f;
            }
        }
        return null;
    }

    static List<ManifestCatalog> fetchManifest(Context c) {
        String base = baseUrl(c);
        if (TextUtils.isEmpty(base)) return Collections.emptyList();
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            if (memManifest != null && base.equals(memManifestUrl) && now - memManifestAt < MANIFEST_TTL_MS) {
                return memManifest;
            }
        }
        String url = Parser.buildEndpointUrl(base, "/manifest.json");
        String body = cachedHttpGet(c, "xp_manifest:" + base, url, MANIFEST_TTL_MS);
        List<ManifestCatalog> parsed = Parser.parseManifestCatalogs(body);
        if (!parsed.isEmpty()) {
            Log.i(TAG, "manifest loaded: " + parsed.size() + " catalogs");
            synchronized (LOCK) {
                memManifest = parsed;
                memManifestAt = now;
                memManifestUrl = base;
            }
        }
        return parsed;
    }

    static List<HomeRow> loadMoodPills(Context c) {
        String base = baseUrl(c);
        List<ManifestCatalog> manifest = fetchManifest(c);
        ParsedBundle bundle = loadBundle(c);
        List<HomeRow> pills = Parser.resolveMoodPills(manifest, bundle.homeRows);
        Log.i(TAG, "loadMoodPills: manifest=" + manifest.size()
                + " profileRows=" + bundle.homeRows.size()
                + " resolved=" + pills.size()
                + " [" + safeUrlShape(base) + "]");
        return pills;
    }

    static List<Nuvio.Item> fetchCatalog(Context c, String type, String catalogId) {
        String base = baseUrl(c);
        if (TextUtils.isEmpty(base) || TextUtils.isEmpty(type) || TextUtils.isEmpty(catalogId)) {
            return Collections.emptyList();
        }
        String key = base + "|" + type + "|" + catalogId;
        long now = System.currentTimeMillis();
        synchronized (LOCK) {
            List<Nuvio.Item> hit = memCatalogs.get(key);
            Long at = memCatalogAt.get(key);
            if (hit != null && at != null && now - at < CATALOG_TTL_MS) return hit;
        }
        String url = Parser.buildEndpointUrl(base, "/catalog/" + type + "/" + catalogId + ".json");
        String body = cachedHttpGet(c, "xp_cat:" + key, url, CATALOG_TTL_MS);
        List<Nuvio.Item> items = Parser.parseCatalogMetas(body, type);
        if (!items.isEmpty()) {
            synchronized (LOCK) {
                memCatalogs.put(key, items);
                memCatalogAt.put(key, now);
            }
        }
        return items;
    }

    private static final int MAX_FOLDER_ROW_ITEMS = 20;
    private static final int FOLDER_FETCH_CONCURRENCY = 3;

    static List<Streaming.Row> loadFolderRows(Context c, Folder folder) {
        List<Streaming.Row> out = new ArrayList<>();
        if (folder == null || folder.catalogs.isEmpty()) return out;
        String base = baseUrl(c);
        if (TextUtils.isEmpty(base)) return out;
        // Resolve human-friendly catalog names from manifest when available.
        final Map<String, String> names = new HashMap<>();
        for (ManifestCatalog mc : fetchManifest(c)) names.put(mc.type + ":" + mc.id, mc.name);
        final int limit = Math.min(folder.catalogs.size(), 9);
        final Context app = c.getApplicationContext();
        final List<Nuvio.Item>[] fetched = new List[limit];
        final String[] labels = new String[limit];
        final String[] types = new String[limit];
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(
                Math.min(FOLDER_FETCH_CONCURRENCY, limit));
        java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(limit);
        try {
            for (int i = 0; i < limit; i++) {
                final int idx = i;
                final CatalogRef ref = folder.catalogs.get(i);
                pool.execute(() -> {
                    try {
                        List<Nuvio.Item> items = fetchCatalog(app, ref.type, ref.catalogId);
                        if (items != null && !items.isEmpty()) {
                            fetched[idx] = items.size() > MAX_FOLDER_ROW_ITEMS
                                    ? new ArrayList<>(items.subList(0, MAX_FOLDER_ROW_ITEMS))
                                    : items;
                            String label = names.get(ref.type + ":" + ref.catalogId);
                            if (TextUtils.isEmpty(label)) label = ref.name;
                            labels[idx] = label;
                            types[idx] = ref.type;
                        }
                    } finally {
                        latch.countDown();
                    }
                });
            }
            latch.await(20, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
        // Disambiguate duplicate row labels (e.g. "Netflix" Movies + "Netflix" Series).
        Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < limit; i++) {
            if (fetched[i] != null && labels[i] != null) {
                counts.put(labels[i], counts.getOrDefault(labels[i], 0) + 1);
            }
        }
        for (int i = 0; i < limit; i++) {
            if (fetched[i] == null || fetched[i].isEmpty()) continue;
            String label = labels[i];
            if (counts.getOrDefault(label, 0) > 1 && types[i] != null) {
                if ("movie".equalsIgnoreCase(types[i])) label = label + " \u2014 Movies";
                else if ("series".equalsIgnoreCase(types[i])) label = label + " \u2014 Series";
            }
            out.add(new Streaming.Row(label, fetched[i]));
        }
        return out;
    }

    // ------------------------------------------------------------------ focus video disk cache + 404 cache

    private static void ensureMissingVideosLoaded(Context c) {
        if (missingVideosLoaded) return;
        missingVideosLoaded = true;
        try {
            Set<String> saved = U.prefs(c).getStringSet(P_MISSING_VIDS, null);
            if (saved != null) missingVideos.addAll(saved);
        } catch (Throwable ignored) {}
    }

    static boolean isVideoKnownMissing(Context c, String url) {
        if (TextUtils.isEmpty(url)) return true;
        ensureMissingVideosLoaded(c);
        return missingVideos.contains(url);
    }

    private static void markVideoMissing(Context c, String url) {
        if (TextUtils.isEmpty(url)) return;
        ensureMissingVideosLoaded(c);
        if (missingVideos.add(url)) {
            try {
                U.prefs(c).edit().putStringSet(P_MISSING_VIDS, new HashSet<>(missingVideos)).apply();
            } catch (Throwable ignored) {}
        }
    }

    /** Downloads (or returns cached) .mp4 focus preview clip in cacheDir/video/, caching 404s permanently. */
    static File fetchFocusVideoFile(Context c, String url) {
        if (TextUtils.isEmpty(url) || isVideoKnownMissing(c, url)) return null;
        File dir = new File(c.getCacheDir(), "video");
        if (!dir.exists()) dir.mkdirs();
        File dst = new File(dir, md5(url) + ".mp4");
        if (dst.exists() && dst.length() > 0) {
            dst.setLastModified(System.currentTimeMillis());
            Log.i(TAG, "focusVideo DISK CACHE HIT: " + dst.getName() + " (" + dst.length() + " bytes)");
            return dst;
        }
        File tmp = null;
        HttpURLConnection con = null;
        try {
            tmp = File.createTempFile("vid_", ".part", dir);
            URL u = new URL(url);
            for (int hop = 0; hop < 4; hop++) {
                con = (HttpURLConnection) u.openConnection();
                con.setConnectTimeout(5000);
                con.setReadTimeout(10000);
                con.setInstanceFollowRedirects(true);
                con.setRequestProperty("User-Agent", "VesperHome/1.0 (Android TV)");
                int code = con.getResponseCode();
                if (code >= 300 && code < 400 && con.getHeaderField("Location") != null) {
                    u = new URL(u, con.getHeaderField("Location"));
                    con.disconnect();
                    continue;
                }
                if (code == 404 || code == 410) {
                    markVideoMissing(c, url);
                    tmp.delete();
                    return null;
                }
                if (code != 200) {
                    tmp.delete();
                    return null;
                }
                break;
            }
            try (InputStream in = con.getInputStream(); OutputStream os = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
            }
            if (dst.exists()) dst.delete();
            if (!tmp.renameTo(dst)) {
                tmp.delete();
                return null;
            }
            trimVideoCache(dir);
            Log.i(TAG, "focusVideo NETWORK DOWNLOAD -> cached: " + dst.getName() + " (" + dst.length() + " bytes)");
            return dst;
        } catch (Throwable t) {
            if (tmp != null) tmp.delete();
            return null;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    private static void trimVideoCache(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) return;
        long total = 0L;
        for (File f : files) if (f.isFile() && f.getName().endsWith(".mp4")) total += f.length();
        if (total <= VIDEO_CACHE_MAX_BYTES) return;
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : files) {
            if (total <= VIDEO_CACHE_MAX_BYTES) break;
            if (!f.isFile() || !f.getName().endsWith(".mp4")) continue;
            long len = f.length();
            if (f.delete()) total -= len;
        }
    }

    // ------------------------------------------------------------------ HTTP + disk cache helpers

    private static String cachedHttpGet(Context c, String cacheKey, String url, long ttlMs) {
        try {
            File f = Img.file(c, cacheKey);
            if (f.exists() && f.length() > 0 && System.currentTimeMillis() - f.lastModified() < ttlMs) {
                return readFile(f);
            }
            String body = httpGet(url);
            if (body != null) {
                try (FileOutputStream os = new FileOutputStream(f)) {
                    os.write(body.getBytes(StandardCharsets.UTF_8));
                }
                return body;
            }
            if (f.exists() && f.length() > 0) return readFile(f);
        } catch (Throwable t) {
            Log.w(TAG, "fetch failed: " + t.getClass().getSimpleName());
        }
        return null;
    }

    private static String httpGet(String url) {
        HttpURLConnection con = null;
        try {
            URL u = new URL(url);
            for (int hop = 0; hop < 4; hop++) {
                con = (HttpURLConnection) u.openConnection();
                con.setConnectTimeout(7000);
                con.setReadTimeout(12000);
                con.setInstanceFollowRedirects(true);
                con.setRequestProperty("User-Agent", "VesperHome/1.0 (Android TV)");
                con.setRequestProperty("Accept", "application/json");
                int code = con.getResponseCode();
                if ((code == 301 || code == 302 || code == 303 || code == 307 || code == 308)
                        && con.getHeaderField("Location") != null) {
                    u = new URL(u, con.getHeaderField("Location"));
                    con.disconnect();
                    con = null;
                    continue;
                }
                if (code != 200) {
                    Log.w(TAG, "httpGet failed: HTTP " + code + " [" + safeHost(url) + "] (" + safeUrlShape(url) + ")");
                    return null;
                }
                try (InputStream in = con.getInputStream()) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream();
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                    return bo.toString("UTF-8");
                }
            }
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "httpGet error: " + t.getClass().getSimpleName() + " [" + safeHost(url) + "]");
            return null;
        } finally {
            if (con != null) con.disconnect();
        }
    }

    /** Returns only the host component for safe logging (never path, query, or auth tokens). */
    private static String safeHost(String url) {
        try {
            String h = new URL(url).getHost();
            return TextUtils.isEmpty(h) ? "unknown-host" : h;
        } catch (Throwable t) {
            return "invalid-url";
        }
    }

    /** Returns non-secret structural metadata (host, segment count, trailing literal, query flag, length). */
    private static String safeUrlShape(String url) {
        if (TextUtils.isEmpty(url)) return "empty";
        try {
            URL u = new URL(url);
            String path = u.getPath() == null ? "" : u.getPath();
            String[] parts = path.split("/");
            int segs = 0;
            String last = "";
            for (String p : parts) {
                if (!p.isEmpty()) { segs++; last = p; }
            }
            String safeLast = (last.endsWith(".json")) ? "*.json" : ("seg(" + last.length() + ")");
            return "host=" + safeHost(url) + " segs=" + segs + " last=" + safeLast
                    + " hasQuery=" + (u.getQuery() != null) + " len=" + url.length();
        } catch (Throwable t) {
            return "invalid len=" + url.length();
        }
    }

    private static String readFile(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toString("UTF-8");
        }
    }

    private static String md5(String s) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (byte x : d) sb.append(String.format(Locale.ROOT, "%02x", x & 0xFF));
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(s.hashCode());
        }
    }
}
