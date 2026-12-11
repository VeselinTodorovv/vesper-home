package com.vesper.home;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Multi-profile store, atomic personal-preference snapshot swapping, and per-profile Continue
 * watching ownership. Pure data/migration/ownership logic lives in {@link Model} and {@link CwOwners}
 * so it can be unit-tested on the host JVM without Android stubs.
 */
final class Profiles {
    static final int MAX_PROFILES = 6;
    static final String DEFAULT_ID = "p1";

    /** Personal keys swapped per profile (all other keys in "home" prefs remain shared TV-wide). */
    static final String[] PERSONAL_STRINGS = {
            Watchlist.PREF_KEY,
            U.P_FY_CACHE,
            U.P_FY_HIDDEN,
            U.P_CW_HIDDEN,
            "theme",
            U.P_TMDB_LANG,
            "spot_batch_key",
            "spot_cur_keys",
            "spot_prev_keys",
            U.P_TRAKT_ACCESS,
            U.P_TRAKT_REFRESH,
            U.P_TRAKT_EXPIRES,
            U.P_TRAKT_USER,
            U.P_SPOTIFY_ACCESS,
            U.P_SPOTIFY_REFRESH,
            U.P_SPOTIFY_EXPIRES,
            U.P_SPOTIFY_USER,
            U.P_SPOTIFY_USER_ID
    };
    static final String[] PERSONAL_BOOLEANS = {
            U.P_FY_ON,
            U.P_WL_FY,
            U.P_SPOT_MIX_FY,
            U.P_TRAKT_RECONNECT,
            U.P_TRAKT_WL_PROMPTED,
            U.P_SPOTIFY_RECONNECT
    };
    static final String[] PERSONAL_INTS = {
            U.P_ATMOSPHERE,
            U.P_SPOT_TYPE,
            U.P_SPOT_MIN_RATING,
            U.P_HERO_SECS,     // Change title every (1.4.0-beta.11: all spotlight settings follow the profile)
            U.P_SPOT_REFRESH,  // New titles every
            "spot_batch_min"
    };
    static final String[] PERSONAL_STRING_SETS = {
            GuideActivity.P_FAV
    };

    static final int[] PALETTE = {
            0xFFE8634A, // Ember Coral
            0xFF3E8EF7, // Ocean Blue
            0xFF2CC47D, // Emerald
            0xFF9B6BFF, // Amethyst
            0xFFF0B429, // Cinema Gold
            0xFFF05D95, // Rose
            0xFF1BB7C9, // Teal
            0xFF6B7A90  // Slate
    };
    static final String[] PALETTE_NAMES = {
            "Coral", "Blue", "Emerald", "Violet", "Gold", "Rose", "Teal", "Slate"
    };

    private static volatile boolean swapping;

    private Profiles() {}

    static boolean isSwapping() { return swapping; }

    /** One person on this TV. */
    static final class Profile {
        String id;
        String name;
        int color;
        String avatar;    // "" = colour + initial, "icon:<key>" = vector avatar, "photo" = local photo

        Profile(String id, String name, int color, String avatar) {
            this.id = id == null ? DEFAULT_ID : id;
            this.name = Model.sanitizeName(name);
            this.color = color == 0 ? PALETTE[0] : color;
            this.avatar = avatar == null ? "" : avatar.trim();
        }

        String initial() { return Model.initial(name); }
        boolean hasPhoto() { return "photo".equals(avatar); }
        String iconKey() { return avatar.startsWith("icon:") ? avatar.substring(5) : null; }
    }

    /** Pure host-JVM testable profile list serialization, naming, and lifecycle helpers. */
    static final class Model {
        private Model() {}

        /** Profile ids are short and file-name safe ("p1"…): they name prefs files and photo files. */
        static boolean isValidId(String id) {
            return id != null && id.matches("[a-zA-Z0-9_-]{1,24}");
        }

        static String sanitizeName(String raw) {
            if (raw == null) return "Profile";
            String s = raw.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim();
            while (s.contains("  ")) s = s.replace("  ", " ");
            if (s.length() > 24) s = s.substring(0, 24).trim();
            return s.isEmpty() ? "Profile" : s;
        }

        static String initial(String name) {
            String s = sanitizeName(name);
            int cp = s.codePointAt(0);
            return new String(Character.toChars(Character.toUpperCase(cp)));
        }

        static String nextId(List<Profile> list) {
            Set<String> used = new HashSet<>();
            if (list != null) for (Profile p : list) used.add(p.id);
            for (int i = 1; i <= 99; i++) {
                String cand = "p" + i;
                if (!used.contains(cand)) return cand;
            }
            return "p" + System.currentTimeMillis();
        }

        static int nextColor(List<Profile> list) {
            Set<Integer> used = new HashSet<>();
            if (list != null) for (Profile p : list) used.add(p.color);
            for (int c : PALETTE) if (!used.contains(c)) return c;
            return PALETTE[(list == null ? 0 : list.size()) % PALETTE.length];
        }

        static List<Profile> defaultList(String legacyName) {
            String n = legacyName == null ? "" : legacyName.trim();
            if (n.isEmpty()) n = "Me";
            List<Profile> out = new ArrayList<>();
            out.add(new Profile(DEFAULT_ID, n, PALETTE[0], ""));
            return out;
        }

        static String resolveActiveId(List<Profile> list, String savedId) {
            if (list == null || list.isEmpty()) return DEFAULT_ID;
            if (savedId != null && !savedId.isEmpty()) {
                for (Profile p : list) if (savedId.equals(p.id)) return p.id;
            }
            return list.get(0).id;
        }

        static Profile find(List<Profile> list, String id) {
            if (list == null || list.isEmpty()) return null;
            if (id != null) for (Profile p : list) if (id.equals(p.id)) return p;
            return list.get(0);
        }

        static String format(List<Profile> list) {
            if (list == null || list.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < list.size(); i++) {
                Profile p = list.get(i);
                if (i > 0) sb.append('\n');
                sb.append(esc(p.id)).append('|')
                        .append(esc(p.name)).append('|')
                        .append(String.format(Locale.ROOT, "%08X", p.color)).append('|')
                        .append(esc(p.avatar));
            }
            return sb.toString();
        }

        static List<Profile> parse(String raw, String legacyName) {
            if (raw == null || raw.trim().isEmpty()) return defaultList(legacyName);
            List<Profile> out = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (String line : raw.split("\n")) {
                if (line.trim().isEmpty()) continue;
                List<String> f = splitEscaped(line, '|');
                if (f.size() < 3) continue;
                String id = f.get(0).trim();
                if (!isValidId(id) || !seen.add(id)) continue;
                String name = f.get(1);
                int color = PALETTE[out.size() % PALETTE.length];
                try { color = (int) Long.parseLong(f.get(2).trim(), 16); } catch (Throwable ignored) {}
                String avatar = f.size() > 3 ? f.get(3) : "";
                // Test builds up to 1.4.0-beta.8 also saved Kids fields here (Kids profiles aren't in 1.4.0): ignored.
                out.add(new Profile(id, name, color, avatar));
                if (out.size() >= MAX_PROFILES) break;
            }
            return out.isEmpty() ? defaultList(legacyName) : out;
        }

        static String esc(String s) {
            if (s == null || s.isEmpty()) return "";
            StringBuilder sb = new StringBuilder(s.length());
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\\') sb.append("\\\\");
                else if (c == '|') sb.append("\\p");
                else if (c == '\n' || c == '\r') sb.append(' ');
                else sb.append(c);
            }
            return sb.toString();
        }

        static List<String> splitEscaped(String line, char delim) {
            List<String> out = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == '\\' && i + 1 < line.length()) {
                    char n = line.charAt(++i);
                    if (n == 'p') cur.append('|');
                    else cur.append(n);
                } else if (c == delim) {
                    out.add(cur.toString());
                    cur.setLength(0);
                } else {
                    cur.append(c);
                }
            }
            out.add(cur.toString());
            return out;
        }
    }

    /**
     * When "Ask who's watching on wake" may show the picker: right after the TV starts or wakes, not whenever
     * Android happens to restart Vesper. Times are SystemClock.elapsedRealtime(). Pure, so it's host-tested.
     */
    static final class Wake {
        /** A cold start this soon after boot is the TV starting (later ones are Android restarting Vesper). */
        static final long BOOT_WINDOW_MS = 5 * 60_000L;
        /** A wake older than this no longer asks (the first visit Home came long after the TV woke). */
        static final long WAKE_WINDOW_MS = 2 * 60_000L;

        private Wake() {}

        static boolean isBootStart(long elapsedRealtime) {
            return elapsedRealtime >= 0 && elapsedRealtime < BOOT_WINDOW_MS;
        }

        /** wakeAt = when the TV woke, 0 = no pending wake. */
        static boolean isFresh(long wakeAt, long now) {
            return wakeAt > 0 && now >= wakeAt && now - wakeAt <= WAKE_WINDOW_MS;
        }

        /** How long after the screen turns on the Home button service looks at what's in front. */
        static final long WAKE_SETTLE_MS = 450;

        /**
         * Whether waking should bring Home up with the picker right away. Yes when the TV just comes back to what
         * it showed when it went to sleep (any app, Vesper or not). No when something else came up since: a cast
         * from a phone or an app the TV started itself; then the picker waits for the next visit Home.
         */
        static boolean takeOverOnWake(String appAtSleep, String appNow, String vesperPkg) {
            if (appNow == null || appNow.equals(vesperPkg)) return true;
            return appNow.equals(appAtSleep);
        }

        /** Shorter HDMI drops are the link re-syncing (a picture mode change, a soundbar), not the TV going off. */
        static final long MIN_TV_OFF_MS = 1500;
        /** After asking, the TV's own HDMI flicker in the next minute (some TVs re-send it after turning on) is ignored. */
        static final long RECENT_ASK_MS = 60_000L;

        /**
         * The TV was switched off and on with its own remote while this box stayed awake: its HDMI went away
         * (tvOffAt) and came back (tvOnAt). That's a wake too, unless the link was only gone for a moment or
         * we just asked (lastAskAt). Times are elapsedRealtime, 0 = never.
         */
        static boolean tvOnCountsAsWake(long tvOffAt, long tvOnAt, long lastAskAt) {
            if (tvOffAt <= 0 || tvOnAt - tvOffAt < MIN_TV_OFF_MS) return false;
            return lastAskAt <= 0 || tvOnAt - lastAskAt > RECENT_ASK_MS;
        }
    }

    /**
     * Pure host-JVM testable per-profile Continue watching ownership table.
     * Keyed by title (ignoring episode numbers) so advancing from S1E1 to S1E2 stays with the same person.
     */
    static final class CwOwners {
        static final int MAX_ENTRIES = 200;
        /** Titles remembered as already seen in Continue watching; past this, only the ones still there are kept. */
        static final int MAX_SEEN = 400;

        static final class Entry {
            final Set<String> owners = new LinkedHashSet<>();
            final Set<String> hiddenFor = new LinkedHashSet<>();
            boolean shared;
            long updatedAt;
        }

        private CwOwners() {}

        /** Canonical series/film key (pkg + normalized title, ignoring episode progression). */
        static String titleKey(String pkg, String title) {
            String t = title == null ? "" : title.trim().toLowerCase(Locale.ROOT);
            if (t.isEmpty()) return "";
            String p = pkg == null ? "" : pkg.trim().toLowerCase(Locale.ROOT);
            return p + "|" + t;
        }

        static Map<String, Entry> parse(String raw) {
            Map<String, Entry> out = new LinkedHashMap<>();
            if (raw == null || raw.trim().isEmpty()) return out;
            for (String line : raw.split("\n")) {
                if (line.trim().isEmpty()) continue;
                List<String> f = Model.splitEscaped(line, '|');
                if (f.size() < 5) continue;
                String key = f.get(0);
                if (key.isEmpty()) continue;
                Entry e = new Entry();
                for (String id : splitCsv(f.get(1))) e.owners.add(id);
                for (String id : splitCsv(f.get(2))) e.hiddenFor.add(id);
                e.shared = "1".equals(f.get(3).trim());
                try { e.updatedAt = Long.parseLong(f.get(4).trim()); } catch (Throwable ignored) {}
                out.put(key, e);
            }
            return out;
        }

        static String format(Map<String, Entry> map) {
            if (map == null || map.isEmpty()) return "";
            List<Map.Entry<String, Entry>> list = new ArrayList<>(map.entrySet());
            Collections.sort(list, (a, b) -> Long.compare(b.getValue().updatedAt, a.getValue().updatedAt));
            StringBuilder sb = new StringBuilder();
            int n = Math.min(MAX_ENTRIES, list.size());
            for (int i = 0; i < n; i++) {
                Map.Entry<String, Entry> me = list.get(i);
                Entry e = me.getValue();
                if (i > 0) sb.append('\n');
                sb.append(Model.esc(me.getKey())).append('|')
                        .append(joinCsv(e.owners)).append('|')
                        .append(joinCsv(e.hiddenFor)).append('|')
                        .append(e.shared ? "1" : "0").append('|')
                        .append(e.updatedAt);
            }
            return sb.toString();
        }

        static boolean isVisibleFor(Map<String, Entry> map, String key, String profileId) {
            if (key == null || key.isEmpty() || profileId == null || profileId.isEmpty()) return true;
            Entry e = map == null ? null : map.get(key);
            if (e == null) return true; // unclaimed -> visible to everyone
            if (e.hiddenFor.contains(profileId)) return false;
            if (e.shared) return true;
            if (e.owners.isEmpty()) return true;
            return e.owners.contains(profileId);
        }

        /**
         * Active profile opened this title. A title that already has owners gains this profile as a co-owner, so two
         * people can share a series. A title everyone can see (nobody claimed it, or it's shared) stays that way:
         * opening it once on a guest profile mustn't take it away from the person who was watching it.
         */
        static void claim(Map<String, Entry> map, String key, String profileId, long nowMs) {
            if (map == null || key == null || key.isEmpty() || profileId == null || profileId.isEmpty()) return;
            Entry e = map.get(key);
            if (e == null) return;
            boolean changed = e.hiddenFor.remove(profileId);
            if (!e.shared && !e.owners.isEmpty()) changed |= e.owners.add(profileId);
            if (changed) e.updatedAt = nowMs;
        }

        /** Active profile marked "Not mine": hide for them without deleting it for other profiles. */
        static void markNotMine(Map<String, Entry> map, String key, String profileId, long nowMs) {
            if (map == null || key == null || key.isEmpty() || profileId == null || profileId.isEmpty()) return;
            Entry e = map.get(key);
            if (e == null) { e = new Entry(); map.put(key, e); }
            e.owners.remove(profileId);
            e.hiddenFor.add(profileId);
            e.updatedAt = nowMs;
        }

        /** Active profile marked "It's <other>'s": assign exclusively to that other profile. */
        static void assignTo(Map<String, Entry> map, String key, String otherProfileId, long nowMs) {
            if (map == null || key == null || key.isEmpty() || otherProfileId == null || otherProfileId.isEmpty()) return;
            Entry e = map.get(key);
            if (e == null) { e = new Entry(); map.put(key, e); }
            e.owners.clear();
            e.owners.add(otherProfileId);
            e.hiddenFor.remove(otherProfileId);
            e.shared = false;
            e.updatedAt = nowMs;
        }

        /** Mark "Show for everyone": visible to every profile again. */
        static void shareForAll(Map<String, Entry> map, String key, long nowMs) {
            if (map == null || key == null || key.isEmpty()) return;
            Entry e = map.get(key);
            if (e == null) { e = new Entry(); map.put(key, e); }
            e.shared = true;
            e.hiddenFor.clear();
            e.updatedAt = nowMs;
        }

        /**
         * Auto-assigns brand-new Continue watching titles (keys not seen in the prior snapshot)
         * to the currently active profile. Returns true if {@code map} changed.
         */
        static boolean autoAssignNew(Map<String, Entry> map, Set<String> seenKeys, List<String> currentKeys,
                                     String activeProfileId, boolean multiProfile, long nowMs) {
            if (currentKeys == null || currentKeys.isEmpty()) return false;
            boolean initialized = seenKeys != null && !seenKeys.isEmpty();
            boolean changed = false;
            if (multiProfile && initialized && activeProfileId != null && !activeProfileId.isEmpty()) {
                for (String k : currentKeys) {
                    if (k == null || k.isEmpty()) continue;
                    if (!seenKeys.contains(k) && !map.containsKey(k)) {
                        Entry e = new Entry();
                        e.owners.add(activeProfileId);
                        e.updatedAt = nowMs;
                        map.put(k, e);
                        changed = true;
                    }
                }
            }
            if (seenKeys != null) {
                for (String k : currentKeys) if (k != null && !k.isEmpty()) seenKeys.add(k);
            }
            return changed;
        }

        /**
         * Keeps the "seen" set from growing forever. Past MAX_SEEN it keeps only what Continue watching shows now:
         * a title that left long ago and comes back then counts as new (it goes to whoever is watching).
         * Returns true if it removed anything.
         */
        static boolean capSeen(Set<String> seenKeys, List<String> currentKeys) {
            if (seenKeys == null || seenKeys.size() <= MAX_SEEN) return false;
            int before = seenKeys.size();
            seenKeys.retainAll(currentKeys == null ? Collections.<String>emptySet() : new HashSet<>(currentKeys));
            return seenKeys.size() != before;
        }

        /** Cleans up ownership entries when a profile is deleted. */
        static void onProfileDeleted(Map<String, Entry> map, String deletedId) {
            if (map == null || deletedId == null || deletedId.isEmpty()) return;
            Iterator<Map.Entry<String, Entry>> it = map.entrySet().iterator();
            while (it.hasNext()) {
                Entry e = it.next().getValue();
                boolean wasOnlyOwner = e.owners.size() == 1 && e.owners.contains(deletedId);
                e.owners.remove(deletedId);
                e.hiddenFor.remove(deletedId);
                if (wasOnlyOwner && !e.shared && e.hiddenFor.isEmpty()) it.remove();
            }
        }

        private static List<String> splitCsv(String s) {
            List<String> out = new ArrayList<>();
            if (s == null || s.trim().isEmpty()) return out;
            for (String p : s.split(",")) {
                String t = p.trim();
                if (!t.isEmpty()) out.add(t);
            }
            return out;
        }

        private static String joinCsv(Set<String> set) {
            if (set == null || set.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (String s : set) {
                if (sb.length() > 0) sb.append(',');
                sb.append(s);
            }
            return sb.toString();
        }
    }

    static List<Profile> list(Context c) {
        SharedPreferences p = U.prefs(c);
        return Model.parse(p.getString(U.P_PROFILES, ""), p.getString(U.P_NAME, ""));
    }

    static boolean isMultiProfile(Context c) {
        return list(c).size() > 1;
    }

    /** False on a TV that never added a profile or turned them off: Vesper then stands in a default "Me". */
    static boolean hasProfiles(Context c) {
        return !TextUtils.isEmpty(U.prefs(c).getString(U.P_PROFILES, ""));
    }

    /**
     * Turns profiles off from the last profile left: Vesper goes back to one shared Home, as on a TV that never had
     * profiles. That profile's Watchlist, theme, language, For you and Live TV favourites stay as the TV's own (they
     * live in "home" while it's active); its name, avatar and colour go, and so does who-watches-what in Continue
     * watching, so adding profiles again starts fresh.
     */
    static synchronized boolean turnOff(Context c) {
        List<Profile> all = list(c);
        SharedPreferences prefs = U.prefs(c);
        if (all.size() != 1 || !hasProfiles(c)) return false;
        String id = all.get(0).id;
        profilePrefs(c, id).edit().clear().apply();
        AvatarArt.clearPhoto(c, id);
        if (!DEFAULT_ID.equals(id)) { // the stand-in "Me" profile starts clean too
            profilePrefs(c, DEFAULT_ID).edit().clear().apply();
            AvatarArt.clearPhoto(c, DEFAULT_ID);
        }
        prefs.edit()
                .remove(U.P_PROFILES)
                .putString(U.P_PROFILE_ACTIVE, DEFAULT_ID)
                .remove(U.P_CW_OWNERS)
                .putInt(U.P_PROFILE_REV, prefs.getInt(U.P_PROFILE_REV, 0) + 1)
                .apply();
        return true;
    }

    static String activeId(Context c) {
        SharedPreferences p = U.prefs(c);
        return Model.resolveActiveId(list(c), p.getString(U.P_PROFILE_ACTIVE, DEFAULT_ID));
    }

    static Profile active(Context c) {
        List<Profile> all = list(c);
        return Model.find(all, Model.resolveActiveId(all, U.prefs(c).getString(U.P_PROFILE_ACTIVE, DEFAULT_ID)));
    }

    static int revision(Context c) {
        return U.prefs(c).getInt(U.P_PROFILE_REV, 0);
    }

    static SharedPreferences profilePrefs(Context c, String id) {
        return c.getSharedPreferences("profile_" + id, Context.MODE_PRIVATE);
    }

    // Everything below that reads, changes and writes back the profile list, a profile's store or the Continue
    // watching tables holds the Profiles class lock: the phone page edits on its server thread, the TV on main.
    private static synchronized void saveList(Context c, List<Profile> list) {
        SharedPreferences p = U.prefs(c);
        p.edit()
                .putString(U.P_PROFILES, Model.format(list))
                .putInt(U.P_PROFILE_REV, p.getInt(U.P_PROFILE_REV, 0) + 1)
                .apply();
    }

    /** Copies the active profile's personal keys from "home" prefs into its per-profile store. */
    static synchronized void snapshotActive(Context c) {
        String id = activeId(c);
        copyPersonal(U.prefs(c), profilePrefs(c, id));
    }

    /**
     * Switches the active profile atomically: saves the current profile's personal prefs, loads the
     * target profile's personal prefs into "home", updates active ID and bumps {@link U#P_PROFILE_REV}.
     */
    static boolean switchTo(Context c, String targetId) {
        if (!swap(c, targetId)) return false;
        Streaming.clearMemCache(); // outside the lock
        return true;
    }

    private static synchronized boolean swap(Context c, String targetId) {
        List<Profile> all = list(c);
        Profile target = Model.find(all, targetId);
        if (target == null || !target.id.equals(targetId)) return false;
        SharedPreferences home = U.prefs(c);
        String currentId = Model.resolveActiveId(all, home.getString(U.P_PROFILE_ACTIVE, DEFAULT_ID));
        if (currentId.equals(targetId)) return false;

        swapping = true;
        try {
            // apply(), not commit(): both stores change in memory right away (and Home's listener runs inside this
            // swap, so it skips it); Android writes them to disk in the background and waits for that before it
            // stops the app, so the TV doesn't block on two disk writes per switch.
            copyPersonal(home, profilePrefs(c, currentId));
            SharedPreferences src = profilePrefs(c, targetId);
            SharedPreferences.Editor ed = home.edit();
            writePersonal(src, ed);
            ed.putString(U.P_PROFILE_ACTIVE, targetId);
            ed.putInt(U.P_PROFILE_REV, home.getInt(U.P_PROFILE_REV, 0) + 1);
            ed.apply();
        } finally {
            swapping = false;
        }
        return true;
    }

    private static void copyPersonal(SharedPreferences from, SharedPreferences to) {
        SharedPreferences.Editor ed = to.edit();
        writePersonal(from, ed);
        ed.apply();
    }

    /** Writes {@code src}'s personal keys into {@code dst}; a key {@code src} doesn't have is removed (its default). */
    static void writePersonal(SharedPreferences src, SharedPreferences.Editor dst) {
        for (String k : PERSONAL_STRINGS) {
            if (src.contains(k)) dst.putString(k, src.getString(k, ""));
            else dst.remove(k);
        }
        for (String k : PERSONAL_BOOLEANS) {
            if (src.contains(k)) dst.putBoolean(k, src.getBoolean(k, false));
            else dst.remove(k);
        }
        for (String k : PERSONAL_INTS) {
            if (src.contains(k)) dst.putInt(k, src.getInt(k, 0));
            else dst.remove(k);
        }
        for (String k : PERSONAL_STRING_SETS) {
            if (src.contains(k)) {
                Set<String> s = src.getStringSet(k, null);
                if (s != null) dst.putStringSet(k, new HashSet<>(s));
                else dst.remove(k);
            } else {
                dst.remove(k);
            }
        }
    }

    /** Creates a new profile (persisting the implicit first profile if needed) and returns it. */
    static synchronized Profile add(Context c, String name, int color, String avatar) {
        List<Profile> all = list(c);
        if (all.size() >= MAX_PROFILES) return null;
        // Make sure the currently active profile is snapshotted before adding another.
        snapshotActive(c);
        String id = Model.nextId(all);
        int col = color != 0 ? color : Model.nextColor(all);
        Profile p = new Profile(id, name, col, avatar);
        // An id can come back after a delete (p2 again): start it clean, whatever the old p2 left behind.
        profilePrefs(c, id).edit().clear().apply();
        AvatarArt.clearPhoto(c, id);
        all.add(p);
        // Seed existing Continue watching keys as "seen" when transitioning from 1 -> 2 profiles
        // so existing items remain unclaimed (visible to everyone) until someone marks "Not mine".
        SharedPreferences prefs = U.prefs(c);
        if (TextUtils.isEmpty(prefs.getString(U.P_PROFILES, ""))) {
            prefs.edit().putString(U.P_PROFILE_ACTIVE, all.get(0).id).apply();
        }
        saveList(c, all);
        return p;
    }

    static synchronized boolean update(Context c, String id, String name, Integer color, String avatar) {
        List<Profile> all = list(c);
        Profile target = null;
        for (Profile p : all) if (p.id.equals(id)) { target = p; break; }
        if (target == null) return false;
        if (name != null) target.name = Model.sanitizeName(name);
        if (color != null) target.color = color;
        if (avatar != null) target.avatar = avatar.trim();
        saveList(c, all);
        return true;
    }

    static boolean delete(Context c, String id) {
        boolean switched = false;
        synchronized (Profiles.class) {
            List<Profile> all = list(c);
            if (all.size() <= 1) return false;
            int idx = -1;
            for (int i = 0; i < all.size(); i++) if (all.get(i).id.equals(id)) { idx = i; break; }
            if (idx < 0) return false;
            String curId = activeId(c);
            if (curId.equals(id)) switched = swap(c, all.get(idx == 0 ? 1 : 0).id);
            all.remove(idx);
            profilePrefs(c, id).edit().clear().apply();
            AvatarArt.clearPhoto(c, id);
            SharedPreferences prefs = U.prefs(c);
            Map<String, CwOwners.Entry> owners = CwOwners.parse(prefs.getString(U.P_CW_OWNERS, ""));
            CwOwners.onProfileDeleted(owners, id);
            prefs.edit()
                    .putString(U.P_CW_OWNERS, CwOwners.format(owners))
                    .putString(U.P_PROFILES, Model.format(all))
                    .putInt(U.P_PROFILE_REV, prefs.getInt(U.P_PROFILE_REV, 0) + 1)
                    .apply();
        }
        if (switched) Streaming.clearMemCache(); // outside the lock, as in switchTo
        return true;
    }

    /** Removes stale playlist channel favourites from every inactive profile store too. */
    static synchronized void prunePlaylistFavs(Context c, Set<String> validKeys) {
        if (validKeys == null) return;
        String active = activeId(c);
        for (Profile p : list(c)) {
            if (p.id.equals(active)) continue;
            SharedPreferences sp = profilePrefs(c, p.id);
            Set<String> favs = sp.getStringSet(GuideActivity.P_FAV, Collections.emptySet());
            if (favs == null || favs.isEmpty()) continue;
            Set<String> keep = new HashSet<>();
            for (String k : favs) if (!k.startsWith(Playlist.CC + ":") || validKeys.contains(k)) keep.add(k);
            if (keep.size() != favs.size()) sp.edit().putStringSet(GuideActivity.P_FAV, keep).apply();
        }
    }

    // ---------------------------------------------------------------- Continue watching ownership

    static String cwTitleKey(Nuvio.Item it) {
        if (it == null) return "";
        return CwOwners.titleKey(it.pkg, it.title);
    }

    /**
     * Records that the active profile opened this Continue watching title (so it stays theirs). Only Continue
     * watching items: a title opened from the spotlight, Search or the Watchlist has no app, so its key never
     * matches a Continue watching key and would only fill the table.
     */
    static synchronized void claimCwOnOpen(Context c, Nuvio.Item it) {
        if (c == null || it == null || !it.watchNext || !isMultiProfile(c)) return;
        String key = cwTitleKey(it);
        if (key.isEmpty()) return;
        SharedPreferences p = U.prefs(c);
        Map<String, CwOwners.Entry> map = CwOwners.parse(p.getString(U.P_CW_OWNERS, ""));
        CwOwners.claim(map, key, activeId(c), System.currentTimeMillis());
        p.edit().putString(U.P_CW_OWNERS, CwOwners.format(map)).apply();
    }

    /** Filters Continue watching for the active profile and auto-assigns brand-new items to them. */
    static synchronized void filterCwForActive(Context c, List<Nuvio.Item> items) {
        if (c == null || items == null) return;
        SharedPreferences p = U.prefs(c);
        boolean multi = isMultiProfile(c);
        String active = activeId(c);
        List<String> keys = new ArrayList<>(items.size());
        for (Nuvio.Item it : items) {
            String k = cwTitleKey(it);
            if (!k.isEmpty()) keys.add(k);
        }
        Set<String> savedSeen = p.getStringSet(U.P_CW_SEEN, Collections.emptySet());
        Set<String> seen = new HashSet<>(savedSeen);
        Map<String, CwOwners.Entry> owners = CwOwners.parse(p.getString(U.P_CW_OWNERS, ""));
        boolean ownersChanged = CwOwners.autoAssignNew(owners, seen, keys, active, multi, System.currentTimeMillis());
        CwOwners.capSeen(seen, keys);
        boolean seenChanged = !seen.equals(savedSeen);
        if (ownersChanged || seenChanged) {
            SharedPreferences.Editor ed = p.edit();
            if (ownersChanged) ed.putString(U.P_CW_OWNERS, CwOwners.format(owners));
            if (seenChanged) ed.putStringSet(U.P_CW_SEEN, seen);
            ed.apply();
        }
        if (!multi) return;
        for (int i = items.size() - 1; i >= 0; i--) {
            String k = cwTitleKey(items.get(i));
            if (!CwOwners.isVisibleFor(owners, k, active)) items.remove(i);
        }
    }

    static synchronized void markCwNotMine(Context c, Nuvio.Item it) {
        if (c == null || it == null) return;
        String key = cwTitleKey(it);
        if (key.isEmpty()) return;
        SharedPreferences p = U.prefs(c);
        Map<String, CwOwners.Entry> map = CwOwners.parse(p.getString(U.P_CW_OWNERS, ""));
        CwOwners.markNotMine(map, key, activeId(c), System.currentTimeMillis());
        p.edit().putString(U.P_CW_OWNERS, CwOwners.format(map)).apply();
    }

    static synchronized void assignCwTo(Context c, Nuvio.Item it, String targetProfileId) {
        if (c == null || it == null || TextUtils.isEmpty(targetProfileId)) return;
        String key = cwTitleKey(it);
        if (key.isEmpty()) return;
        SharedPreferences p = U.prefs(c);
        Map<String, CwOwners.Entry> map = CwOwners.parse(p.getString(U.P_CW_OWNERS, ""));
        CwOwners.assignTo(map, key, targetProfileId, System.currentTimeMillis());
        p.edit().putString(U.P_CW_OWNERS, CwOwners.format(map)).apply();
    }

    static synchronized void shareCwForAll(Context c, Nuvio.Item it) {
        if (c == null || it == null) return;
        String key = cwTitleKey(it);
        if (key.isEmpty()) return;
        SharedPreferences p = U.prefs(c);
        Map<String, CwOwners.Entry> map = CwOwners.parse(p.getString(U.P_CW_OWNERS, ""));
        CwOwners.shareForAll(map, key, System.currentTimeMillis());
        p.edit().putString(U.P_CW_OWNERS, CwOwners.format(map)).apply();
    }
}
