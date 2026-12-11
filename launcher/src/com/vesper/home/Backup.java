package com.vesper.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

/**
 * Single-file JSON backup & restore for Vesper Home settings, profiles, watchlists, Live TV
 * favourites, and custom avatar photos (exported/restored locally through Phone setup).
 * Secrets (TMDB key, NextDNS ID and API key, My playlist links) are excluded by default unless opted in.
 */
final class Backup {
    static final String FORMAT = "vesper-home-backup";
    static final int VERSION = 1;

    private static final Set<String> SECRET_KEYS = new HashSet<>(Arrays.asList(
            "tmdb_key",
            "nextdns_id",
            "nextdns_key", // NextDnsStats' API key
            Playlist.P_URL,
            Playlist.P_GUIDE,
            U.P_XPERIENCE_URL,
            U.P_TRAKT_CLIENT_ID,
            U.P_TRAKT_ACCESS,
            U.P_TRAKT_REFRESH,
            U.P_TRAKT_EXPIRES,
            U.P_TRAKT_USER,
            U.P_SPOTIFY_CLIENT_ID,
            U.P_SPOTIFY_ACCESS,
            U.P_SPOTIFY_REFRESH,
            U.P_SPOTIFY_EXPIRES,
            U.P_SPOTIFY_USER,
            U.P_SPOTIFY_USER_ID
    ));

    private static final Set<String> TRANSIENT_KEYS = new HashSet<>(Arrays.asList(
            "upd_latest", "upd_apk_url", "upd_apk_sha", "upd_checked_at",
            "wx_code", "wx_day", "wx_temp", "wx_at", "wx_lat", "wx_lon", "wx_name", Weather.P_CC,
            "pl_count", "pl_at", "pl_fp", "pl_guide_at", "pl_guide_fp", "pl_guide_n",
            "pl_err", "pl_guide_err", "pl_guide_try",
            U.P_PROFILE_REV, U.P_ICON_REV, U.P_WX_REV, U.P_CW_SEEN, U.P_XPERIENCE_REV,
            U.P_TRAKT_RECONNECT, U.P_TRAKT_REV, U.P_SPOTIFY_RECONNECT, U.P_SPOTIFY_REV
    ));

    private static final Set<String> MANUAL_CITY_KEYS = new HashSet<>(Arrays.asList("wx_lat", "wx_lon", Weather.P_CC));

    private Backup() {}

    /** Pure host-JVM testable key classification & format validation helpers. */
    static final class Policy {
        private Policy() {}

        static boolean isSecretKey(String key) {
            return key != null && SECRET_KEYS.contains(key);
        }

        static boolean isTransientKey(String key) {
            if (key == null || key.isEmpty()) return true;
            if (TRANSIENT_KEYS.contains(key)) return true;
            return key.startsWith("last_") || key.startsWith("count_") || key.startsWith("sleep_");
        }

        static boolean shouldExportSharedKey(String key, boolean includeSecrets) {
            if (isTransientKey(key)) return false;
            if (!includeSecrets && isSecretKey(key)) return false;
            return true;
        }

        /**
         * Where a city picked by hand is (wx_lat, wx_lon, wx_cc) is part of that setting, so a backup keeps it.
         * The same keys are only a cache for an automatic location and stay out.
         */
        static boolean shouldExportSharedKey(String key, boolean includeSecrets, boolean manualCity) {
            if (manualCity && MANUAL_CITY_KEYS.contains(key)) return true;
            return shouldExportSharedKey(key, includeSecrets);
        }

        /** The value type a key must have, from its personal-key list; null when only the TV's own value can tell. */
        static String expectedType(String key) {
            if (U.P_PROFILES.equals(key) || U.P_PROFILE_ACTIVE.equals(key)) return "s";
            for (String k : Profiles.PERSONAL_STRINGS) if (k.equals(key)) return "s";
            for (String k : Profiles.PERSONAL_BOOLEANS) if (k.equals(key)) return "b";
            for (String k : Profiles.PERSONAL_INTS) if (k.equals(key)) return "i";
            for (String k : Profiles.PERSONAL_STRING_SETS) if (k.equals(key)) return "ss";
            return null;
        }

        /** The backup type tag of a value the TV holds now, or null. */
        static String typeOf(Object current) {
            if (current instanceof String) return "s";
            if (current instanceof Boolean) return "b";
            if (current instanceof Integer) return "i";
            if (current instanceof Long) return "l";
            if (current instanceof Float) return "f";
            if (current instanceof Set) return "ss";
            return null;
        }

        /**
         * Whether a key may be restored with this type: its listed type if it has one, else the type of the value
         * the TV has now. A wrong type would make Android's typed getters throw, and Home crash, on every start.
         */
        static boolean typeFits(String key, String t, Object current) {
            String want = expectedType(key);
            if (want == null) want = typeOf(current);
            return want == null || want.equals(t);
        }

        /** Whether a parsed JSON value is what the type tag says (numbers may come back as Integer, Long or Double). */
        static boolean valueFits(String t, Object v) {
            if (t == null || v == null) return false;
            switch (t) {
                case "s": return v instanceof String;
                case "b": return v instanceof Boolean;
                case "i": return isWhole(v) && ((Number) v).doubleValue() >= Integer.MIN_VALUE
                        && ((Number) v).doubleValue() <= Integer.MAX_VALUE;
                case "l": return isWhole(v);
                case "f": return v instanceof Number && !Double.isNaN(((Number) v).doubleValue());
                case "ss": return v instanceof JSONArray;
                default: return false;
            }
        }

        private static boolean isWhole(Object v) {
            if (v instanceof Integer || v instanceof Long) return true;
            if (!(v instanceof Number)) return false;
            double d = ((Number) v).doubleValue();
            return !Double.isNaN(d) && !Double.isInfinite(d) && d == Math.rint(d);
        }

        static boolean isValidHeader(String format, int version) {
            return FORMAT.equals(format) && version == VERSION;
        }
    }

    /** Largest avatar photo carried in a backup: a 512 px PNG is at most ~1 MB, so every photo fits. */
    static final int MAX_PHOTO_BYTES = 2 * 1024 * 1024;

    /** Exports shared preferences, all profile stores, and local avatar PNGs into one JSON string. */
    static String exportJson(Context c, boolean includeSecrets) throws Exception {
        // Under the Profiles lock (as Profiles' own edits): the phone page runs this on its server thread, and a
        // switch on the TV halfway through would mix two profiles' data.
        synchronized (Profiles.class) {
            return exportLocked(c, includeSecrets);
        }
    }

    private static String exportLocked(Context c, boolean includeSecrets) throws Exception {
        Profiles.snapshotActive(c);
        SharedPreferences home = U.prefs(c);

        JSONObject root = new JSONObject();
        root.put("format", FORMAT);
        root.put("version", VERSION);
        root.put("appVersion", Updater.currentVersion(c));
        root.put("exportedAt", System.currentTimeMillis());
        root.put("includesSecrets", includeSecrets);

        JSONObject shared = new JSONObject();
        Map<String, ?> all = home.getAll();
        boolean manualCity = Boolean.TRUE.equals(all.get("wx_manual"));
        for (Map.Entry<String, ?> e : all.entrySet()) {
            String k = e.getKey();
            if (!Policy.shouldExportSharedKey(k, includeSecrets, manualCity)) continue;
            putTypedValue(shared, k, e.getValue());
        }
        root.put("shared", shared);

        JSONObject profStores = new JSONObject();
        JSONObject avatars = new JSONObject();
        for (Profiles.Profile p : Profiles.list(c)) {
            SharedPreferences sp = Profiles.profilePrefs(c, p.id);
            JSONObject po = new JSONObject();
            for (Map.Entry<String, ?> e : sp.getAll().entrySet()) {
                if (!includeSecrets && Policy.isSecretKey(e.getKey())) continue;
                putTypedValue(po, e.getKey(), e.getValue());
            }
            profStores.put(p.id, po);
            if (p.hasPhoto()) {
                byte[] png = AvatarArt.photoBytes(c, p.id);
                if (png != null && png.length > 0 && png.length <= MAX_PHOTO_BYTES) {
                    avatars.put(p.id, Base64.encodeToString(png, Base64.NO_WRAP));
                }
            }
        }
        root.put("profileStores", profStores);
        if (avatars.length() > 0) root.put("avatars", avatars);
        return root.toString(2);
    }

    /**
     * Validates and restores a JSON backup. Preserves existing secrets on the TV when the backup
     * does not contain them. Returns a human-readable summary or throws on invalid backup files.
     */
    static String restoreJson(Context c, String rawJson) throws Exception {
        if (rawJson == null || rawJson.trim().isEmpty()) throw new IllegalArgumentException("Empty backup file");
        JSONObject root = new JSONObject(rawJson);
        if (!Policy.isValidHeader(root.optString("format", ""), root.optInt("version", 0))) {
            throw new IllegalArgumentException("Not a Vesper Home backup file");
        }
        JSONObject shared = root.optJSONObject("shared");
        if (shared == null) throw new IllegalArgumentException("Backup is missing settings");
        int count;
        synchronized (Profiles.class) { // see exportJson
            validate(c, root, shared); // all of it, before anything on the TV is cleared
            count = restoreLocked(c, root, shared);
        }
        Streaming.clearMemCache(); // outside the lock, as in Profiles.switchTo
        return count > 1 ? "Restored settings and " + count + " profiles" : "Restored settings from backup";
    }

    private static final String DAMAGED = "This backup file is damaged or incomplete. Nothing on the TV was changed.";

    /**
     * Checks the whole backup before a restore clears anything: every value well-formed and of the type the TV
     * reads it as, a settings store for every profile in the backup's profile list, and readable avatar photos.
     * Throws (and the TV keeps everything it has) on the first problem.
     */
    private static void validate(Context c, JSONObject root, JSONObject shared) {
        Map<String, ?> current = U.prefs(c).getAll();
        checkStore(shared, current);
        Object psRaw = root.opt("profileStores");
        if (psRaw != null && !(psRaw instanceof JSONObject)) throw new IllegalArgumentException(DAMAGED);
        JSONObject stores = (JSONObject) psRaw;
        if (stores != null) {
            for (Iterator<String> it = stores.keys(); it.hasNext(); ) {
                String pid = it.next();
                Object store = stores.opt(pid);
                if (!Profiles.Model.isValidId(pid) || !(store instanceof JSONObject)) throw new IllegalArgumentException(DAMAGED);
                checkStore((JSONObject) store, current);
            }
        }
        // Each profile the backup lists must come with its own store, or restoring would wipe its Watchlist.
        JSONObject listBox = shared.optJSONObject(U.P_PROFILES);
        String listRaw = listBox != null ? listBox.optString("v", "") : "";
        for (Profiles.Profile p : Profiles.Model.parse(listRaw, null)) {
            if (stores == null || !(stores.opt(p.id) instanceof JSONObject)) throw new IllegalArgumentException(DAMAGED);
        }
        Object avRaw = root.opt("avatars");
        if (avRaw != null && !(avRaw instanceof JSONObject)) throw new IllegalArgumentException(DAMAGED);
        JSONObject avatars = (JSONObject) avRaw;
        if (avatars != null) {
            for (Iterator<String> it = avatars.keys(); it.hasNext(); ) {
                String pid = it.next();
                Object b64 = avatars.opt(pid);
                if (!Profiles.Model.isValidId(pid) || !(b64 instanceof String)) throw new IllegalArgumentException(DAMAGED);
                byte[] png;
                try {
                    png = Base64.decode((String) b64, Base64.DEFAULT);
                } catch (Throwable t) {
                    throw new IllegalArgumentException(DAMAGED);
                }
                if (png == null || png.length == 0 || png.length > MAX_PHOTO_BYTES) throw new IllegalArgumentException(DAMAGED);
            }
        }
    }

    private static void checkStore(JSONObject store, Map<String, ?> current) {
        for (Iterator<String> it = store.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject box = store.optJSONObject(k);
            if (box == null) throw new IllegalArgumentException(DAMAGED);
            String t = box.optString("t", "");
            Object v = box.opt("v");
            if (!Policy.valueFits(t, v) || !Policy.typeFits(k, t, current.get(k))) throw new IllegalArgumentException(DAMAGED);
            if ("ss".equals(t)) {
                JSONArray a = (JSONArray) v;
                for (int i = 0; i < a.length(); i++) {
                    if (!(a.opt(i) instanceof String)) throw new IllegalArgumentException(DAMAGED);
                }
            }
        }
    }

    private static volatile int restores;

    /** Goes up at the start and the end of each restore, so Home reloads everything even when the active profile
     *  stays the same: the first change Home sees mid-restore, and again (from onResume) once it is all written. */
    static int restoreGeneration() { return restores; }

    private static int restoreLocked(Context c, JSONObject root, JSONObject shared) {
        restores++; // before the first write: Home may see the first changed key while this is still running
        // Snapshot existing secrets so a secret-free backup never wipes the TV's TMDB key or playlist.
        SharedPreferences home = U.prefs(c);
        Map<String, ?> prevAll = home.getAll();

        // Clear old inactive profile stores first.
        for (Profiles.Profile old : Profiles.list(c)) {
            Profiles.profilePrefs(c, old.id).edit().clear().commit();
            AvatarArt.clearPhoto(c, old.id);
        }

        // Restore shared prefs (keeping existing secrets if backup doesn't include them).
        SharedPreferences.Editor hed = home.edit();
        hed.clear();
        for (String sec : SECRET_KEYS) {
            if (!shared.has(sec) && prevAll.containsKey(sec)) {
                Object v = prevAll.get(sec);
                if (v instanceof String) hed.putString(sec, (String) v);
            }
        }
        applyTypedObject(shared, hed);

        // Restore per-profile stores
        JSONObject profStores = root.optJSONObject("profileStores");
        if (profStores != null) {
            for (Iterator<String> it = profStores.keys(); it.hasNext(); ) {
                String pid = it.next();
                if (!Profiles.Model.isValidId(pid)) continue;
                JSONObject po = profStores.optJSONObject(pid);
                if (po == null) continue;
                SharedPreferences.Editor ped = Profiles.profilePrefs(c, pid).edit();
                ped.clear();
                applyTypedObject(po, ped);
                ped.commit();
            }
        }

        // Restore avatar PNGs
        JSONObject avatars = root.optJSONObject("avatars");
        if (avatars != null) {
            for (Iterator<String> it = avatars.keys(); it.hasNext(); ) {
                String pid = it.next();
                if (!Profiles.Model.isValidId(pid)) continue;
                String b64 = avatars.optString(pid, "");
                if (!b64.isEmpty()) {
                    try {
                        byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
                        AvatarArt.savePhoto(c, pid, bytes);
                    } catch (Throwable ignored) {}
                }
            }
        }

        // Apply restored active profile's personal store into "home" and bump revision counters.
        hed.putInt(U.P_PROFILE_REV, ((prevAll.get(U.P_PROFILE_REV) instanceof Integer) ? (Integer) prevAll.get(U.P_PROFILE_REV) : 0) + 1);
        hed.putInt(U.P_ICON_REV, ((prevAll.get(U.P_ICON_REV) instanceof Integer) ? (Integer) prevAll.get(U.P_ICON_REV) : 0) + 1);
        hed.commit();

        // The restored active profile's own store wins for its personal keys, as on a profile switch: a key its
        // store doesn't have goes back to its default. Only when the backup has that store.
        String activeId = Profiles.activeId(c);
        if (profStores != null && profStores.optJSONObject(activeId) != null) {
            SharedPreferences.Editor aed = home.edit();
            Profiles.writePersonal(Profiles.profilePrefs(c, activeId), aed);
            aed.putInt(U.P_PROFILE_REV, home.getInt(U.P_PROFILE_REV, 0) + 1);
            aed.commit();
        }
        restores++;
        return Profiles.list(c).size();
    }

    private static void putTypedValue(JSONObject dst, String key, Object val) throws Exception {
        if (val == null) return;
        JSONObject box = new JSONObject();
        if (val instanceof String) {
            box.put("t", "s"); box.put("v", val);
        } else if (val instanceof Boolean) {
            box.put("t", "b"); box.put("v", val);
        } else if (val instanceof Integer) {
            box.put("t", "i"); box.put("v", val);
        } else if (val instanceof Long) {
            box.put("t", "l"); box.put("v", val);
        } else if (val instanceof Float) {
            box.put("t", "f"); box.put("v", ((Float) val).doubleValue());
        } else if (val instanceof Set) {
            JSONArray a = new JSONArray();
            for (Object item : (Set<?>) val) if (item != null) a.put(item.toString());
            box.put("t", "ss"); box.put("v", a);
        } else {
            return;
        }
        dst.put(key, box);
    }

    private static void applyTypedObject(JSONObject src, SharedPreferences.Editor ed) {
        for (Iterator<String> it = src.keys(); it.hasNext(); ) {
            String k = it.next();
            JSONObject box = src.optJSONObject(k);
            if (box == null) continue;
            String t = box.optString("t", "");
            switch (t) {
                case "s": ed.putString(k, box.optString("v", "")); break;
                case "b": ed.putBoolean(k, box.optBoolean("v", false)); break;
                case "i": ed.putInt(k, box.optInt("v", 0)); break;
                case "l": ed.putLong(k, box.optLong("v", 0L)); break;
                case "f": ed.putFloat(k, (float) box.optDouble("v", 0.0)); break;
                case "ss": {
                    JSONArray a = box.optJSONArray("v");
                    Set<String> set = new HashSet<>();
                    if (a != null) for (int i = 0; i < a.length(); i++) set.add(a.optString(i, ""));
                    ed.putStringSet(k, set);
                    break;
                }
                default: break;
            }
        }
    }
}
