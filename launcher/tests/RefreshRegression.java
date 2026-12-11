package com.vesper.home;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Host-JVM regression checks against the actual compiled launcher classes. No device is needed.
 * After building, run from the repository root with JDK 17+ on PATH (adjust the SDK path):
 * <pre>
 * SDK_JAR="$HOME/Library/Android/sdk/platforms/android-30/android.jar"
 * javac -cp "launcher/build/classes:$SDK_JAR" -d launcher/build/test-classes launcher/tests/RefreshRegression.java
 * java -cp "launcher/build/test-classes:launcher/build/classes:$SDK_JAR" com.vesper.home.RefreshRegression
 * </pre>
 * Activity allocation bypasses the Android stub constructor only to exercise
 * list-state methods; native focus, rendering and animation still require device/emulator QA.
 */
public final class RefreshRegression {
    private static int checks;

    public static void main(String[] args) throws Exception {
        equal(2, HomeActivity.preservedIndex(Arrays.asList("b", "c", "a"), "a", 0), "reordered CW keeps program");
        equal(1, HomeActivity.preservedIndex(Arrays.asList("a", "c", "d"), "b", 1), "removed middle uses next neighbor");
        equal(1, HomeActivity.preservedIndex(Arrays.asList("a", "b"), "c", 2), "removed last uses previous neighbor");
        equal(-1, HomeActivity.preservedIndex(new ArrayList<>(), "a", 0), "empty row has no focus target");
        equal(0, HomeActivity.preservedIndex(Arrays.asList("a", "b"), null, -1), "missing initial selection starts first");

        Nuvio.Item film = item("movie", 42, "Film");
        Nuvio.Item series = item("series", 42, "Series");
        truth(!HomeActivity.trendKey(film).equals(HomeActivity.trendKey(series)), "movie and TV IDs are distinct");
        Nuvio.Item tvAlias = item("tv", 42, "Series");
        equal(HomeActivity.trendKey(series), HomeActivity.trendKey(tvAlias), "TV type aliases normalize");
        Nuvio.Item matchedSeries = item(null, 0, "Series");
        matchedSeries.matchId = 42;
        matchedSeries.matchType = "tv";
        truth(HomeActivity.sameContinueTitle(series, matchedSeries), "CW resolved TV match uses correct namespace");
        truth(!HomeActivity.sameContinueTitle(film, matchedSeries), "CW cannot substitute TV for same-numbered film");
        Nuvio.Item sameNameSeries = item("series", 42, "Film");
        truth(!HomeActivity.sameContinueTitle(film, sameNameSeries), "same title cannot override incompatible types");
        Nuvio.Item episodeOnly = item(null, 0, " Series ");
        episodeOnly.episode = "S1 E2";
        truth(HomeActivity.sameContinueTitle(series, episodeOnly), "CW series fallback recognizes episode identity");

        Nuvio.Item a = item("movie", 1, "A");
        Nuvio.Item b = item("movie", 2, "B");
        Nuvio.Item c = item("movie", 3, "C");
        Nuvio.Item pickB = pick("movie", 2, "B");
        Nuvio.Item pickD = pick("movie", 4, "D");
        List<Nuvio.Item> merged = HomeActivity.mergedTrendItems(Arrays.asList(a, b, c), pickB);
        equal(3, merged.size(), "personal pick deduplicates matching movie");
        equal(pickB, merged.get(0), "personal pick leads merged list");
        equal(a, merged.get(1), "other title remains after insertion");

        Nuvio.Item filmPick = pick("movie", 42, "Film");
        merged = HomeActivity.mergedTrendItems(Arrays.asList(film, series, a), filmPick);
        equal(3, merged.size(), "film pick keeps same-numbered TV title");
        equal(series, merged.get(1), "TV collision title remains browsable");

        HomeActivity home = state(Arrays.asList(a, b, c), 0, pickB, true);
        invoke(home, "mergePick");
        selected(home, a, "mergePick preserves first selected title through insertion/deduplication");
        home = state(Arrays.asList(a, b, c), 1, pickB, true);
        invoke(home, "mergePick");
        selected(home, pickB, "selected title follows replacement by same-identity personal pick");
        home = state(Arrays.asList(pickB, a, c), 1, null, true);
        invoke(home, "mergePick");
        selected(home, a, "selected title survives personal pick removal");
        home = state(Arrays.asList(c, a, b), 1, pickD, true);
        Method refreshMerge = HomeActivity.class.getDeclaredMethod("mergePick", Nuvio.Item.class, int.class);
        refreshMerge.setAccessible(true);
        refreshMerge.invoke(home, b, 1);
        selected(home, b, "refresh reorder and pick insertion preserve prior selected identity");
        equal(3, get(home, "trendIdx"), "preserved title follows its new index");
        home = state(Arrays.asList(a, b), 0, null, true);
        refreshMerge.invoke(home, c, 2);
        selected(home, b, "removed trending title selects nearest remaining title");
        home = state(Arrays.asList(a, b, c), 2, pickD, false);
        invoke(home, "mergePick");
        selected(home, pickD, "untouched initial screen may start on fresh personal pick");

        home = state(Arrays.asList(c, a, b), 0, null, true);
        Method find = HomeActivity.class.getDeclaredMethod("findTrendItem", Object.class);
        find.setAccessible(true);
        equal(b, find.invoke(home, HomeActivity.trendKey(b)), "hero lookup survives list reorder");
        set(home, "displayedTrendItem", film);
        equal(film, find.invoke(home, HomeActivity.trendKey(film)), "displayed title remains resolvable after list removal");
        equal(null, find.invoke(home, HomeActivity.trendKey(series)), "removed displayed film cannot match TV collision");

        // Spotlight wordmarks survive a list refresh (new item objects arrive without logos).
        Nuvio.Item withLogo = item("series", 7, "Logo Show");
        withLogo.logo = "https://image.tmdb.org/t/p/w500/logo.png";
        home = state(Arrays.asList(withLogo, b), 0, null, true);
        invoke(home, "mergePick");
        Nuvio.Item refreshed = item("series", 7, "Logo Show");
        set(home, "trend", new ArrayList<>(Arrays.asList(b, refreshed)));
        refreshMerge.invoke(home, withLogo, 0);
        equal(withLogo.logo, refreshed.logo, "refreshed spotlight item gets its remembered logo back");
        selected(home, refreshed, "refresh keeps the shown title selected");
        Nuvio.Item filmSameId = item("movie", 7, "Logo Show");
        set(home, "trend", new ArrayList<>(Arrays.asList(filmSameId)));
        refreshMerge.invoke(home, null, 0);
        equal(null, filmSameId.logo, "a film never takes the logo of a same-numbered series");
        java.util.Map<?, ?> logos = (java.util.Map<?, ?>) get(home, "trendLogos");
        String missKey = HomeActivity.trendKey(item("movie", 99, "No Logo"));
        @SuppressWarnings("unchecked") java.util.Map<String, String> rw = (java.util.Map<String, String>) logos;
        rw.put(missKey, null);
        Method store = HomeActivity.class.getDeclaredMethod("storeTrendLogo", Nuvio.Item.class, String.class, String.class);
        store.setAccessible(true);
        store.invoke(home, item("movie", 99, "No Logo"), missKey, null);
        truth(!logos.containsKey(missKey), "a logo miss is forgotten so the title is retried later");

        dockChecks();
        settingsChecks();
        v11Checks();
        v112Checks();
        v12Checks();
        v13Checks();
        playlistChecks();
        homeAfterUpdateChecks();
        logoFitChecks();
        nuvioDeepLinkChecks();
        v133Checks();
        installCheckChecks();
        regionChecks();
        profilesChecks();
        profileHardeningChecks();
        xperienceChecks();
        System.out.println("PASS: " + checks + " refresh regression checks");
    }

    /** Phase 1a: Xperience URL/cover/focus-video resolution, home_order, mood pills, secrets & upstream updater disable. */
    private static void xperienceChecks() {
        equal("https://xperience-app.com/u/abc",
                XperienceClient.Parser.normalizeBaseUrl("https://xperience-app.com/u/abc/manifest.json"),
                "Xperience URL strips trailing /manifest.json");
        equal("https://xperience-app.com/u/abc",
                XperienceClient.Parser.normalizeBaseUrl("xperience-app.com/u/abc/manifest.json/"),
                "Xperience URL prepends https:// and strips trailing slash");
        equal(null, XperienceClient.Parser.normalizeBaseUrl("http://insecure.example/manifest.json"),
                "Xperience URL rejects plain http://");
        equal("https://xperience-app.com/u/abc",
                XperienceClient.Parser.normalizeBaseUrl("stremio://xperience-app.com/u/abc/manifest.json"),
                "Xperience URL converts stremio:// to https://");
        equal("https://xperience-app.com/u/abc?k=1",
                XperienceClient.Parser.normalizeBaseUrl("https://xperience-app.com/u/abc/manifest.json?k=1"),
                "Xperience URL preserves query string when stripping /manifest.json");
        equal("https://xperience-app.com/u/abc/catalog/Mixed/m1.json?k=1",
                XperienceClient.Parser.buildEndpointUrl("https://xperience-app.com/u/abc?k=1", "/catalog/Mixed/m1.json"),
                "buildEndpointUrl appends suffix before query string");
        equal("xperience-app.com",
                PhoneSetup.extractHostOnly("https://xperience-app.com/manifest/pid/secret-jwt/manifest.json"),
                "extractHostOnly strips path and token");
        truth(PhoneSetup.explainXperienceUrlError("http://xperience-app.com/m").contains("http://"),
                "explainXperienceUrlError explains plain http rejection");
        truth(PhoneSetup.explainXperienceUrlError("https://bad host.com/m").contains("spaces"),
                "explainXperienceUrlError explains whitespace rejection");

        equal("https://cdn.xperience-app.com/covers/default/genres.spy.webp?v=7",
                XperienceClient.Parser.resolveCoverUrl("https://cdn.xperience-app.com/covers/default/genres.spy.webp?v=7", "genres.spy"),
                "cover resolution prefers explicit coverImageUrl");
        equal("https://cdn.xperience-app.com/covers/default/streaming_services.netflix.webp",
                XperienceClient.Parser.resolveCoverUrl(null, "streaming_services.netflix"),
                "cover resolution falls back to defaultCoverSlug CDN URL");

        equal("https://cdn.xperience-app.com/covers/default/film_collections.batman.focus.mp4?v=7",
                XperienceClient.Parser.resolveFocusVideoUrl(
                        "https://cdn.xperience-app.com/covers/default/film_collections.batman.focus.mp4?v=7",
                        "https://cdn.xperience-app.com/covers/default/film_collections.batman.focus.gif?v=7", false),
                "focus video prefers explicit focusVideoUrl");
        equal("https://cdn.xperience-app.com/covers/default/film_collections.matrix.focus.mp4?v=7",
                XperienceClient.Parser.resolveFocusVideoUrl(null,
                        "https://cdn.xperience-app.com/covers/default/film_collections.matrix.focus.gif?v=7", true),
                "profile schema derives .focus.mp4 from focusGifUrl when focusGifEnabled is true");
        equal(null,
                XperienceClient.Parser.resolveFocusVideoUrl(null,
                        "https://cdn.xperience-app.com/covers/default/streaming_services.netflix.focus.gif?v=7", false),
                "profile schema ignores focusGifUrl when focusGifEnabled is false");

        // Collection ordering: profile home_order wins; otherwise Streaming -> Genres -> Film Collections -> Runtime
        List<XperienceClient.Collection> rawCols = Arrays.asList(
                new XperienceClient.Collection("c_gen", "Genres", "FOLLOW_LAYOUT", java.util.Collections.emptyList()),
                new XperienceClient.Collection("c_run", "Runtime", "TABBED_GRID", java.util.Collections.emptyList()),
                new XperienceClient.Collection("c_str", "Streaming", "FOLLOW_LAYOUT", java.util.Collections.emptyList()),
                new XperienceClient.Collection("c_flm", "Film Collections", "FOLLOW_LAYOUT", java.util.Collections.emptyList()),
                new XperienceClient.Collection("c_ext", "Custom Extra", "FOLLOW_LAYOUT", java.util.Collections.emptyList())
        );
        List<XperienceClient.Collection> defOrdered = XperienceClient.Parser.orderCollections(rawCols, null);
        equal("Streaming", defOrdered.get(0).title, "default collection order puts Streaming first");
        equal("Genres", defOrdered.get(1).title, "default collection order puts Genres second");
        equal("Film Collections", defOrdered.get(2).title, "default collection order puts Film Collections third");
        equal("Runtime", defOrdered.get(3).title, "default collection order puts Runtime fourth");
        equal("Custom Extra", defOrdered.get(4).title, "extra future collections are preserved dynamically");

        List<XperienceClient.Collection> profOrdered = XperienceClient.Parser.orderCollections(
                rawCols, Arrays.asList("c_flm", "c_str", "c_gen", "c_run"));
        equal("Film Collections", profOrdered.get(0).title, "profile home_order overrides default collection order");

        // Mood Picker resolution preserves manifest's exact mixed type for merged_* catalogs
        List<XperienceClient.ManifestCatalog> manifest = Arrays.asList(
                new XperienceClient.ManifestCatalog("other", "merged_1a447a7b", "Trending"),
                new XperienceClient.ManifestCatalog("movie", "ai_catalog_8fe927c8_movies", "AI Hooked"),
                new XperienceClient.ManifestCatalog("movie", "genre_action_movies", "Action")
        );
        List<XperienceClient.HomeRow> profileRows = Arrays.asList(
                new XperienceClient.HomeRow("merged_1a447a7b", "", "Trending Right Now"),
                new XperienceClient.HomeRow("ai_catalog_8fe927c8_movies", "", "Hooked in 10 Minutes")
        );
        List<XperienceClient.HomeRow> resolved = XperienceClient.Parser.resolveMoodPills(manifest, profileRows);
        equal(2, resolved.size(), "resolveMoodPills matches enabled home_rows against manifest");
        equal("other", resolved.get(0).type, "merged catalog uses exact type from manifest.json");
        equal("Trending Right Now", resolved.get(0).name, "mood pill keeps profile custom_name");
        List<XperienceClient.HomeRow> manifestOnly = XperienceClient.Parser.resolveMoodPills(manifest, null);
        equal(2, manifestOnly.size(), "manifest-only mood pills skip genre_* sub-catalogs");

        // Secret policy & disabled upstream auto-updater
        truth(!Backup.Policy.shouldExportSharedKey(U.P_XPERIENCE_URL, false), "Xperience URL excluded from backup by default");
        truth(Backup.Policy.shouldExportSharedKey(U.P_XPERIENCE_URL, true), "Xperience URL included when secrets opted in");
        truth(!Backup.Policy.shouldExportSharedKey(U.P_TRAKT_CLIENT_ID, false), "Trakt client ID excluded by default");
        truth(!Backup.Policy.shouldExportSharedKey(U.P_TRAKT_ACCESS, false), "Trakt access token excluded by default");
        truth(!Backup.Policy.shouldExportSharedKey(U.P_TRAKT_REFRESH, false), "Trakt refresh token excluded by default");
        truth(!Backup.Policy.shouldExportSharedKey(U.P_TRAKT_EXPIRES, false), "Trakt expires_at excluded by default");
        truth(!Backup.Policy.shouldExportSharedKey(U.P_TRAKT_USER, false), "Trakt username excluded by default");
        truth(Backup.Policy.isSecretKey(U.P_TRAKT_ACCESS) && Backup.Policy.isSecretKey(U.P_TRAKT_REFRESH),
                "Trakt tokens classified as SECRET_KEYS");

        // Phase 1b Milestone 1: Trakt public-client (secret-less) device-code flow & per-profile storage
        List<String> personal = Arrays.asList(Profiles.PERSONAL_STRINGS);
        truth(personal.contains(U.P_TRAKT_ACCESS), "trakt_access_token is per-profile");
        truth(personal.contains(U.P_TRAKT_REFRESH), "trakt_refresh_token is per-profile");
        truth(personal.contains(U.P_TRAKT_EXPIRES), "trakt_expires_at is per-profile");
        truth(personal.contains(U.P_TRAKT_USER), "trakt_username is per-profile");
        truth(!personal.contains(U.P_TRAKT_CLIENT_ID), "trakt_client_id is global, not per-profile");

        String dcJson = TraktClient.Logic.buildDeviceCodeJson("cid-123");
        truth(dcJson.contains("\"client_id\":\"cid-123\"") && !dcJson.contains("client_secret"),
                "device/code JSON has client_id and no client_secret");
        String dtJson = TraktClient.Logic.buildDeviceTokenJson("dcode-9", "cid-123");
        truth(dtJson.contains("\"code\":\"dcode-9\"") && dtJson.contains("\"client_id\":\"cid-123\"")
                && !dtJson.contains("client_secret"), "device/token JSON omits client_secret");
        String rfJson = TraktClient.Logic.buildRefreshJson("rtok-7", "cid-123");
        truth(rfJson.contains("\"refresh_token\":\"rtok-7\"") && rfJson.contains("\"grant_type\":\"refresh_token\"")
                && !rfJson.contains("client_secret"), "refresh JSON omits client_secret");
        String rvJson = TraktClient.Logic.buildRevokeJson("atok-5", "cid-123");
        truth(rvJson.contains("\"token\":\"atok-5\"") && rvJson.contains("\"client_id\":\"cid-123\"")
                && !rvJson.contains("client_secret"), "revoke JSON omits client_secret");

        truth(TraktClient.Logic.needsRefresh(0L, 1000L), "zero expiry triggers refresh");
        truth(TraktClient.Logic.needsRefresh(10_000L, 10_000L), "past expiry triggers refresh");
        truth(TraktClient.Logic.needsRefresh(1_000_000L, 1_000_000L - TraktClient.REFRESH_MARGIN_MS + 1),
                "within 5-min margin triggers proactive refresh");
        truth(!TraktClient.Logic.needsRefresh(1_000_000L, 1_000_000L - TraktClient.REFRESH_MARGIN_MS - 1000),
                "fresh token does not trigger refresh");
        equal(1796934677000L, TraktClient.Logic.parseExpiresAt("1796934677000"), "parseExpiresAt parses epoch ms");
        equal(0L, TraktClient.Logic.parseExpiresAt("bad"), "parseExpiresAt returns 0 on invalid input");
        equal(1000L + 604800_000L, TraktClient.Logic.computeExpiresAt(1000L, 604800L), "computeExpiresAt adds seconds");
        equal("ok", TraktClient.Logic.mapPollStatus(200), "200 maps to ok");
        equal("pending", TraktClient.Logic.mapPollStatus(400), "400 maps to pending");
        equal("slow_down", TraktClient.Logic.mapPollStatus(429), "429 maps to slow_down");
        equal("expired", TraktClient.Logic.mapPollStatus(410), "410 maps to expired");
        equal("denied", TraktClient.Logic.mapPollStatus(418), "418 maps to denied");
        equal("used", TraktClient.Logic.mapPollStatus(409), "409 maps to used");

        // Phase 1b Milestone 2: dedup/merge ordering, Up Next 25-show capping, watchlist replacement
        List<TraktClient.WatchedShow> shows = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            shows.add(new TraktClient.WatchedShow("t" + i, 1000L + i, "tt" + i, "Show " + i, "2024", "", i * 1000L));
        }
        List<TraktClient.WatchedShow> capped = TraktClient.Logic.capRecentShows(shows, TraktClient.MAX_UP_NEXT_SHOWS);
        equal(25, capped.size(), "Up Next caps watched shows to 25 most recent");
        equal("Show 30", capped.get(0).title, "Up Next keeps most recently watched show first");
        equal("Show 6", capped.get(24).title, "Up Next drops oldest shows past 25");

        Nuvio.Item p1 = new Nuvio.Item(); p1.type = "movie"; p1.tmdbId = 101; p1.title = "Movie Old"; p1.engaged = 100L;
        Nuvio.Item p2 = new Nuvio.Item(); p2.type = "series"; p2.tmdbId = 202; p2.title = "Show Paused"; p2.engaged = 500L;
        Nuvio.Item u1 = new Nuvio.Item(); u1.type = "series"; u1.tmdbId = 202; u1.title = "Show Paused Dup"; u1.engaged = 900L;
        Nuvio.Item u2 = new Nuvio.Item(); u2.type = "series"; u2.tmdbId = 303; u2.title = "Show UpNext"; u2.engaged = 300L;
        Nuvio.Item l1 = new Nuvio.Item(); l1.type = "movie"; l1.tmdbId = 101; l1.title = "Local Dup"; l1.engaged = 999L;
        Nuvio.Item l2 = new Nuvio.Item(); l2.type = "movie"; l2.tmdbId = 404; l2.title = "Local Unique"; l2.engaged = 50L;
        List<Nuvio.Item> merged = TraktClient.Logic.mergeContinueAndUpNext(
                Arrays.asList(p1, p2), Arrays.asList(u1, u2), Arrays.asList(l1, l2));
        equal(4, merged.size(), "mergeContinueAndUpNext deduplicates by TMDB ID");
        equal("Show Paused", merged.get(0).title, "most recent paused item comes first");
        equal("Movie Old", merged.get(1).title, "older paused item comes second");
        equal("Show UpNext", merged.get(2).title, "non-duplicate Up Next comes after paused");
        equal("Local Unique", merged.get(3).title, "non-duplicate local WatchNext appended last");

        truth(TraktClient.Logic.shouldUseTraktWatchlist(true, false, true), "signed-in healthy profile uses Trakt watchlist");
        truth(!TraktClient.Logic.shouldUseTraktWatchlist(false, false, true), "signed-out profile keeps local watchlist");
        truth(!TraktClient.Logic.shouldUseTraktWatchlist(true, true, true), "reconnect-needed profile falls back to local watchlist");
        truth(!TraktClient.Logic.shouldUseTraktWatchlist(true, false, false), "unloaded Trakt watchlist falls back to local");
        truth(TraktClient.Logic.parseIsoUtcMs("2026-12-10T20:15:00.000Z") > 0L, "ISO UTC timestamp parsed");

        // Phase 1b Milestone 3: write queue rate-limiting, Retry-After, optimistic rollback, last_activities diffing, % labels
        equal(0L, TraktClient.Logic.computeWriteDelayMs(0L, 5000L, 1050L), "first write has zero delay");
        equal(650L, TraktClient.Logic.computeWriteDelayMs(5000L, 5400L, 1050L), "consecutive write throttled to remaining interval");
        equal(0L, TraktClient.Logic.computeWriteDelayMs(5000L, 6200L, 1050L), "write past interval has zero delay");
        equal(5000L, TraktClient.Logic.parseRetryAfterMs("5"), "Retry-After seconds parsed to ms");
        equal(30000L, TraktClient.Logic.parseRetryAfterMs("120"), "Retry-After clamped at 30s max");
        equal(1000L, TraktClient.Logic.parseRetryAfterMs("0"), "Retry-After clamped at 1s min");
        equal(2000L, TraktClient.Logic.parseRetryAfterMs("bad"), "invalid Retry-After falls back to 2s");

        truth(TraktClient.Logic.shouldCheckActivities(0L, 10_000L), "first last_activities check allowed");
        truth(!TraktClient.Logic.shouldCheckActivities(10_000L, 69_999L), "last_activities throttled under 60s");
        truth(TraktClient.Logic.shouldCheckActivities(10_000L, 70_000L), "last_activities allowed at 60s");

        TraktClient.Activities a1 = new TraktClient.Activities("t1|m1", "e1", "mw1", "w1");
        TraktClient.Activities aSame = new TraktClient.Activities("t1|m1", "e1", "mw1", "w1");
        TraktClient.ActivityDiff dSame = TraktClient.Logic.diffActivities(a1, aSame);
        truth(!dSame.anyChanged(), "identical last_activities produces no-op diff");
        TraktClient.ActivityDiff dPb = TraktClient.Logic.diffActivities(a1, new TraktClient.Activities("t2|m1", "e1", "mw1", "w1"));
        truth(dPb.playbackChanged && !dPb.watchedChanged && !dPb.watchlistChanged, "playback-only change isolated");
        TraktClient.ActivityDiff dWl = TraktClient.Logic.diffActivities(a1, new TraktClient.Activities("t1|m1", "e1", "mw1", "w2"));
        truth(!dWl.playbackChanged && !dWl.watchedChanged && dWl.watchlistChanged, "watchlist-only change isolated");
        TraktClient.ActivityDiff dEp = TraktClient.Logic.diffActivities(a1, new TraktClient.Activities("t1|m1", "e2", "mw1", "w1"));
        truth(!dEp.playbackChanged && dEp.watchedChanged && !dEp.watchlistChanged, "watched-only change isolated");

        equal("S03E07 \u00b7 The Dragon in Winter \u00b7 16%",
                TraktClient.Logic.formatPausedSubtitle(3, 7, "The Dragon in Winter", 16.2),
                "percentage-only episode paused subtitle has no remaining time");
        equal("S03E07 \u00b7 16%",
                TraktClient.Logic.formatPausedSubtitle(3, 7, "", 16.2),
                "percentage-only episode paused subtitle without title");
        equal("42% watched",
                TraktClient.Logic.formatPausedSubtitle(0, 0, null, 41.7),
                "percentage-only movie paused subtitle");
        truth(!TraktClient.Logic.shouldShowRemainingTime(0L, 0.16f), "percentage-only item suppresses remaining time & done-by");
        truth(TraktClient.Logic.shouldShowRemainingTime(3600_000L, 0f), "real duration allows remaining time & done-by");

        Nuvio.Item wlItem = new Nuvio.Item(); wlItem.type = "movie"; wlItem.tmdbId = 555; wlItem.title = "Test Film";
        List<Nuvio.Item> wlBase = java.util.Collections.singletonList(p1);
        List<Nuvio.Item> wlAdded = TraktClient.Logic.applyOptimisticWatchlist(wlBase, wlItem, true);
        equal(2, wlAdded.size(), "optimistic watchlist add prepends item");
        equal("Test Film", wlAdded.get(0).title, "optimistic watchlist add puts item first");
        List<Nuvio.Item> wlRolledBack = TraktClient.Logic.applyOptimisticWatchlist(wlAdded, wlItem, false);
        equal(1, wlRolledBack.size(), "optimistic watchlist rollback restores prior size");
        equal("Movie Old", wlRolledBack.get(0).title, "optimistic watchlist rollback preserves original item");
        truth(!Backup.Policy.shouldExportSharedKey(U.P_SPOTIFY_CLIENT_ID, false), "Spotify client ID excluded by default");
        truth(!Backup.Policy.shouldExportSharedKey(U.P_XPERIENCE_REV, true), "Xperience rev is transient");
        truth(!Updater.UPSTREAM_UPDATES_ENABLED, "upstream KC900 auto-updates disabled in Vesper OS");

        // Phase 2a: MediaBridgeService allowlist, playback position extrapolation & listener parsing
        truth(MediaBridgeService.Logic.isAllowedPackage("com.spotify.tv.android"), "Spotify TV is allowlisted");
        truth(!MediaBridgeService.Logic.isAllowedPackage("com.google.android.youtube.tv"), "non-allowlisted media app ignored");
        truth(!MediaBridgeService.Logic.isAllowedPackage(null), "null package ignored");
        truth(MediaBridgeService.Logic.isActiveState(android.media.session.PlaybackState.STATE_PLAYING), "PLAYING is active");
        truth(MediaBridgeService.Logic.isActiveState(android.media.session.PlaybackState.STATE_PAUSED), "PAUSED is active");
        truth(!MediaBridgeService.Logic.isActiveState(android.media.session.PlaybackState.STATE_NONE), "NONE is inactive");
        truth(!MediaBridgeService.Logic.isActiveState(android.media.session.PlaybackState.STATE_STOPPED), "STOPPED is inactive");
        truth(MediaBridgeService.Logic.isPlayingState(android.media.session.PlaybackState.STATE_PLAYING), "PLAYING is playing");
        truth(!MediaBridgeService.Logic.isPlayingState(android.media.session.PlaybackState.STATE_PAUSED), "PAUSED is not playing");

        equal(15_000L, MediaBridgeService.Logic.extrapolatePositionMs(10_000L, 100_000L, 105_000L, 1.0f, true, 180_000L),
                "playing position extrapolates forward linearly");
        equal(10_000L, MediaBridgeService.Logic.extrapolatePositionMs(10_000L, 100_000L, 105_000L, 1.0f, false, 180_000L),
                "paused position stays frozen");
        equal(180_000L, MediaBridgeService.Logic.extrapolatePositionMs(175_000L, 100_000L, 110_000L, 1.0f, true, 180_000L),
                "extrapolated position clamps to duration");
        equal(17_500L, MediaBridgeService.Logic.extrapolatePositionMs(10_000L, 100_000L, 105_000L, 1.5f, true, 180_000L),
                "extrapolated position honors playback speed");
        equal(2, MediaBridgeService.Logic.pickBestSessionIndex(
                Arrays.asList("com.other.app", "com.spotify.tv.android", "com.spotify.tv.android"),
                new int[] {
                        android.media.session.PlaybackState.STATE_PLAYING,
                        android.media.session.PlaybackState.STATE_PAUSED,
                        android.media.session.PlaybackState.STATE_PLAYING
                }),
                "pickBestSessionIndex ignores non-allowlisted playing app and prefers allowlisted playing over paused");
        equal(-1, MediaBridgeService.Logic.pickBestSessionIndex(
                Arrays.asList("com.android.bluetooth"),
                new int[] { android.media.session.PlaybackState.STATE_PLAYING }),
                "pickBestSessionIndex returns -1 when no allowlisted package exists");
        truth(MediaBridgeService.Logic.isListenerEnabled(
                "com.google.android.apps.tv.launcherx/.Foo:com.vesper.home/com.vesper.home.MediaBridgeService",
                "com.vesper.home", "MediaBridgeService"),
                "isListenerEnabled matches full ComponentName form");
        truth(MediaBridgeService.Logic.isListenerEnabled(
                "com.vesper.home/.MediaBridgeService",
                "com.vesper.home", "MediaBridgeService"),
                "isListenerEnabled matches short ComponentName form");
        truth(!MediaBridgeService.Logic.isListenerEnabled(
                "com.google.android.apps.tv.launcherx/.TvNotificationListenerService",
                "com.vesper.home", "MediaBridgeService"),
                "isListenerEnabled false when only other listeners are enabled");
        equal("3:05", MediaBridgeService.Logic.formatTimeMs(185_400L), "formatTimeMs pads seconds");
        equal("0:00", MediaBridgeService.Logic.formatTimeMs(-500L), "formatTimeMs clamps negative to 0:00");

        // Phase 2a: LyricsClient LRC parser, binary search & LRCLIB selection
        List<LyricsClient.Line> lrc = LyricsClient.Logic.parseLrc(
                "[ar:Test Artist]\n[ti:Test Song]\n[00:12.50]First line\n[00:25.000][01:02.10]Chorus line\n[00:18.2]Second line\n[00:30.00]   \n");
        equal(4, lrc.size(), "parseLrc parses multi-timestamp lines, skips metadata & blanks");
        equal(12_500L, lrc.get(0).timeMs, "parseLrc parses centiseconds");
        equal("First line", lrc.get(0).text, "parseLrc extracts text cleanly");
        equal(18_200L, lrc.get(1).timeMs, "parseLrc sorts out-of-order timestamps chronologically");
        equal(25_000L, lrc.get(2).timeMs, "parseLrc parses milliseconds");
        equal(62_100L, lrc.get(3).timeMs, "parseLrc expands second timestamp of multi-tag line");
        equal("Chorus line", lrc.get(3).text, "parseLrc duplicates text for multi-tag line");
        equal(-1, LyricsClient.Logic.findActiveLineIndex(lrc, 5_000L), "findActiveLineIndex returns -1 before first lyric");
        equal(0, LyricsClient.Logic.findActiveLineIndex(lrc, 12_500L), "findActiveLineIndex matches exact timestamp");
        equal(1, LyricsClient.Logic.findActiveLineIndex(lrc, 24_999L), "findActiveLineIndex stays on prior line until next");
        equal(3, LyricsClient.Logic.findActiveLineIndex(lrc, 90_000L), "findActiveLineIndex holds last line after final timestamp");

        LyricsClient.Result lrInst = LyricsClient.Logic.buildResult(null, null, true);
        truth(lrInst != null && lrInst.instrumental && !lrInst.hasSynced() && !lrInst.hasPlain(), "instrumental result built");
        LyricsClient.Result lrPlain = LyricsClient.Logic.buildResult(null, "Line A\nLine B", false);
        truth(lrPlain != null && !lrPlain.hasSynced() && lrPlain.hasPlain(), "plain-only result built");
        equal(null, LyricsClient.Logic.buildResult("", "   ", false), "empty non-instrumental result returns null");
        LyricsClient.Result lrBest = LyricsClient.Logic.pickBestCandidate(Arrays.asList(
                new LyricsClient.Candidate(LyricsClient.Logic.buildResult(null, "Plain far", false), 240),
                new LyricsClient.Candidate(LyricsClient.Logic.buildResult("[00:05.00]Hit", "Hit", false), 201),
                new LyricsClient.Candidate(LyricsClient.Logic.buildResult(null, "Closer plain", false), 199)),
                200L);
        truth(lrBest != null && lrBest.hasSynced() && "Hit".equals(lrBest.synced.get(0).text),
                "pickBestCandidate prefers synced lyrics within duration tolerance");
        equal(null, LyricsClient.Logic.pickBestCandidate(Arrays.asList(
                new LyricsClient.Candidate(LyricsClient.Logic.buildResult("[00:05.00]Wrong", "Wrong", false), 300)),
                200L),
                "pickBestCandidate rejects candidates outside duration tolerance");
        equal(LyricsClient.Logic.cacheKey("Avenged Sevenfold", "Nightmare", 375),
                LyricsClient.Logic.cacheKey("  avenged   sevenfold ", "NIGHTMARE", 375),
                "cacheKey normalizes case and whitespace");

        // Phase 2b: Spotify PKCE S256, state validation, refresh token rotation, 429/403 & backup policy
        // Official RFC 7636 Appendix B test vector
        equal("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
                SpotifyClient.Logic.deriveCodeChallengeS256("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
                "PKCE S256 matches RFC 7636 Appendix B test vector");
        String genVer = SpotifyClient.Logic.generateCodeVerifier(new java.security.SecureRandom());
        truth(genVer.length() == 64 && genVer.matches("[A-Za-z0-9\\-._~]{64}"),
                "PKCE verifier is 64 RFC 7636 unreserved chars");
        truth(!SpotifyClient.Logic.deriveCodeChallengeS256(genVer).isEmpty(), "generated verifier derives non-empty S256 challenge");
        equal("", SpotifyClient.Logic.deriveCodeChallengeS256("too-short"), "short PKCE verifier rejected");

        truth(SpotifyClient.Logic.isPrivateLanIpv4("192.168.0.5"), "192.168/16 allowed as LAN");
        truth(SpotifyClient.Logic.isPrivateLanIpv4("10.0.1.42"), "10/8 allowed as LAN");
        truth(SpotifyClient.Logic.isPrivateLanIpv4("172.16.0.1") && SpotifyClient.Logic.isPrivateLanIpv4("172.31.255.254"),
                "172.16/12 allowed as LAN");
        truth(!SpotifyClient.Logic.isPrivateLanIpv4("172.32.0.1"), "172.32.x rejected");
        truth(!SpotifyClient.Logic.isPrivateLanIpv4("127.0.0.1"), "loopback rejected for TV LAN state");
        truth(!SpotifyClient.Logic.isPrivateLanIpv4("8.8.8.8"), "public IPv4 rejected");
        truth(!SpotifyClient.Logic.isPrivateLanIpv4("evil.com"), "hostname rejected");

        String stOk = SpotifyClient.Logic.buildState("192.168.0.5", 8765, "AbCdEfGh12345678");
        equal("spotify.192.168.0.5:8765.AbCdEfGh12345678", stOk, "buildState formats spotify.<ip>:<port>.<nonce>");
        equal(null, SpotifyClient.Logic.buildState("8.8.8.8", 8765, "AbCdEfGh12345678"), "buildState rejects public IP");
        equal(null, SpotifyClient.Logic.buildState("192.168.0.5", 80, "AbCdEfGh12345678"), "buildState rejects privileged port");
        truth(SpotifyClient.Logic.validateCallbackState(stOk, stOk, 1000L, 5000L, false), "valid unexpired unused state accepted");
        truth(!SpotifyClient.Logic.validateCallbackState(stOk, stOk, 6000L, 5000L, false), "expired state rejected");
        truth(!SpotifyClient.Logic.validateCallbackState(stOk, stOk, 1000L, 5000L, true), "reused single-use state rejected");
        truth(!SpotifyClient.Logic.validateCallbackState("spotify.192.168.0.5:8765.DifferentNonce12", stOk, 1000L, 5000L, false),
                "mismatched nonce rejected");

        String authUrl = SpotifyClient.Logic.buildAuthorizeUrl("cid123", SpotifyClient.REDIRECT_URI, "chal_abc", stOk, SpotifyClient.SCOPES);
        truth(authUrl.startsWith("https://accounts.spotify.com/authorize?")
                && authUrl.contains("code_challenge_method=S256")
                && authUrl.contains("code_challenge=chal_abc")
                && authUrl.contains("veselintodorovv.github.io"),
                "buildAuthorizeUrl builds PKCE S256 authorize URL with relay redirect_uri");

        // Refresh token rotation persistence
        equal("new_rot_tok", SpotifyClient.Logic.selectNextRefreshToken("new_rot_tok", "old_tok"),
                "rotated refresh_token replaces stored token immediately");
        equal("old_tok", SpotifyClient.Logic.selectNextRefreshToken("", "old_tok"),
                "omitted refresh_token retains existing stored token");
        equal("old_tok", SpotifyClient.Logic.selectNextRefreshToken(null, "old_tok"),
                "null refresh_token retains existing stored token");
        equal(SpotifyClient.TokenErrorKind.INVALID_GRANT,
                SpotifyClient.Logic.classifyTokenError(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Refresh token revoked\"}"),
                "invalid_grant triggers reconnect needed");
        equal(SpotifyClient.TokenErrorKind.INVALID_CLIENT,
                SpotifyClient.Logic.classifyTokenError(400, "{\"error\":\"invalid_client\"}"),
                "invalid_client keeps tokens and flags config error");
        equal(SpotifyClient.TokenErrorKind.TRANSIENT,
                SpotifyClient.Logic.classifyTokenError(503, ""),
                "5xx treated as transient (tokens preserved)");

        // 429 QUOTA_EXCEEDED vs burst Retry-After
        SpotifyClient.Limit429 q429 = SpotifyClient.Logic.classify429(
                "{\"error\":{\"status\":429,\"message\":\"Too many requests\",\"reason\":\"QUOTA_EXCEEDED\"}}", "1800");
        truth(q429.quotaExceeded && q429.retryAfterMs == 1_800_000L, "QUOTA_EXCEEDED detected and preserves Retry-After window");
        SpotifyClient.Limit429 r429 = SpotifyClient.Logic.classify429(
                "{\"error\":{\"status\":429,\"message\":\"Too many requests\"}}", "4");
        truth(!r429.quotaExceeded && r429.retryAfterMs == 4_000L, "burst 429 without reason honors Retry-After");
        SpotifyClient.Limit429 r429Clamp = SpotifyClient.Logic.classify429("{}", "120");
        truth(!r429Clamp.quotaExceeded && r429Clamp.retryAfterMs == 30_000L, "burst 429 Retry-After clamped to 30s");
        truth(SpotifyClient.Logic.isQuotaBlocked(5000L, 4000L) && !SpotifyClient.Logic.isQuotaBlocked(5000L, 5000L),
                "isQuotaBlocked checks backoff deadline accurately");
        truth(SpotifyClient.Logic.describe403(true).contains("Premium"), "403 playback message explains Premium requirement");
        truth(SpotifyClient.Logic.describe403(false).contains("allowlist"), "403 read message explains User Management allowlist");

        // Per-profile & backup secret classification for Spotify tokens
        List<String> personalSp = Arrays.asList(Profiles.PERSONAL_STRINGS);
        truth(personalSp.contains(U.P_SPOTIFY_ACCESS) && personalSp.contains(U.P_SPOTIFY_REFRESH)
                && personalSp.contains(U.P_SPOTIFY_EXPIRES) && personalSp.contains(U.P_SPOTIFY_USER)
                && personalSp.contains(U.P_SPOTIFY_USER_ID),
                "Spotify tokens and user info are stored per-profile");
        truth(!personalSp.contains(U.P_SPOTIFY_CLIENT_ID), "Spotify client ID is global");
        truth(!Backup.Policy.shouldExportSharedKey(U.P_SPOTIFY_ACCESS, false)
                && !Backup.Policy.shouldExportSharedKey(U.P_SPOTIFY_REFRESH, false)
                && Backup.Policy.isSecretKey(U.P_SPOTIFY_ACCESS) && Backup.Policy.isSecretKey(U.P_SPOTIFY_REFRESH),
                "Spotify tokens excluded from backups as SECRET_KEYS");
        truth(!Backup.Policy.shouldExportSharedKey(U.P_SPOTIFY_REV, true), "Spotify rev is transient");

        // Music shelf artwork sizing, recent track deduplication, TTL cache staleness & play payload builders
        equal("https://i.scdn.co/300",
                SpotifyClient.Logic.pickModestImageUrl(
                        new String[] {"https://i.scdn.co/640", "https://i.scdn.co/300", "https://i.scdn.co/64"},
                        new int[] {640, 300, 64}),
                "pickModestImageUrl chooses 300px variant over 640px and 64px");
        equal("https://i.scdn.co/custom",
                SpotifyClient.Logic.pickModestImageUrl(new String[] {"https://i.scdn.co/custom"}, new int[] {0}),
                "pickModestImageUrl handles null/0 width custom playlist covers");

        List<SpotifyClient.MusicTile> rawRecent = Arrays.asList(
                new SpotifyClient.MusicTile("Track A", "Artist 1", "", "", "spotify:track:1", "recent"),
                new SpotifyClient.MusicTile("Track A", "Artist 1", "", "", "spotify:track:1", "recent"),
                new SpotifyClient.MusicTile("Track B", "Artist 2", "", "", "spotify:track:2", "recent"),
                new SpotifyClient.MusicTile("Track C", "Artist 3", "", "", "spotify:track:3", "recent"));
        List<SpotifyClient.MusicTile> dedupedRecent = SpotifyClient.Logic.dedupeRecentTiles(rawRecent, 2);
        equal(2, dedupedRecent.size(), "dedupeRecentTiles dedupes by trackUri and enforces cap");
        equal("spotify:track:1", dedupedRecent.get(0).trackUri, "dedupeRecentTiles preserves first occurrence");
        equal("spotify:track:2", dedupedRecent.get(1).trackUri, "dedupeRecentTiles advances to next distinct track");

        equal("{\"uris\":[\"spotify:track:abc\"]}",
                SpotifyClient.Logic.buildPlayBody(new SpotifyClient.MusicTile("Song", "Art", "", "spotify:album:1", "spotify:track:abc", "recent")),
                "recent tile plays specific track URI via uris array");
        equal("{\"context_uri\":\"spotify:playlist:pl123\"}",
                SpotifyClient.Logic.buildPlayBody(new SpotifyClient.MusicTile("Mix", "10 tracks", "", "spotify:playlist:pl123", "", "playlist")),
                "playlist tile plays via context_uri");
        equal("{\"context_uri\":\"spotify:user:u1:collection\"}",
                SpotifyClient.Logic.buildPlayBody(new SpotifyClient.MusicTile("Liked Songs", "42 tracks", "", "spotify:user:u1:collection", "", "liked")),
                "Liked Songs tile plays via spotify:user:<id>:collection context_uri");

        equal("1 track", SpotifyClient.Logic.formatTrackCount(1, "Playlist"), "singular track count");
        equal("42 tracks", SpotifyClient.Logic.formatTrackCount(42, "Playlist"), "plural track count");
        equal("Veselin", SpotifyClient.Logic.formatTrackCount(-1, "Veselin"), "fallback subtitle when count unknown");
        truth(!SpotifyClient.Logic.isCacheStale(10_000L, 10_000L + 299_000L, SpotifyClient.RECENT_TTL_MS),
                "recent cache stays fresh within 5m TTL");
        truth(SpotifyClient.Logic.isCacheStale(10_000L, 10_000L + 300_000L, SpotifyClient.RECENT_TTL_MS),
                "recent cache expires at 5m TTL");
        truth(SpotifyClient.Logic.isCacheStale(0L, 10_000L, SpotifyClient.PLAYLISTS_TTL_MS),
                "missing cache file is stale");
    }

    /** v1.4.0: profiles model, migration, 24 avatars, and per-profile Continue watching ownership. */
    private static void profilesChecks() {
        // Default migration preserves legacy name or falls back to "Me"
        List<Profiles.Profile> def = Profiles.Model.parse("", "Alex");
        equal(1, def.size(), "empty profiles_v1 starts with 1 default profile");
        equal("p1", def.get(0).id, "default profile id is p1");
        equal("Alex", def.get(0).name, "default profile inherits legacy name");
        equal("Me", Profiles.Model.parse("", "").get(0).name, "blank legacy name defaults to Me");

        // Serialization round-trip with pipes, backslashes, icons
        List<Profiles.Profile> list = new ArrayList<>();
        list.add(new Profiles.Profile("p1", "Alex | Home", Profiles.PALETTE[0], "photo"));
        list.add(new Profiles.Profile("p2", "Sam\\TV", Profiles.PALETTE[1], "icon:robot"));
        list.add(new Profiles.Profile("p3", "Mila", Profiles.PALETTE[2], "icon:fox"));
        String raw = Profiles.Model.format(list);
        List<Profiles.Profile> parsed = Profiles.Model.parse(raw, "");
        equal(3, parsed.size(), "all 3 profiles survive round-trip");
        equal("Alex | Home", parsed.get(0).name, "pipe character survives escaping");
        equal("Sam\\TV", parsed.get(1).name, "backslash survives escaping");
        equal("robot", parsed.get(1).iconKey(), "icon key extracted cleanly");
        truth(parsed.get(0).hasPhoto(), "photo avatar flag preserved");
        equal("fox", parsed.get(2).iconKey(), "third profile keeps its avatar");
        equal(-1, raw.indexOf("|0|"), "no Kids fields are saved any more");

        // The avatar chooser's order is only a presentation: every saved key is still offered, exactly once.
        equal(24, AvatarArt.KEYS.length, "24 built-in avatars");
        equal(AvatarArt.KEYS.length, AvatarArt.LABELS.length, "each avatar key has a label");
        equal(AvatarArt.KEYS.length, AvatarArt.PICKER_ORDER.length, "the chooser shows every avatar");
        equal(java.util.Arrays.asList(AvatarArt.KEYS), new ArrayList<>(new java.util.LinkedHashSet<>(java.util.Arrays.asList(AvatarArt.KEYS))), "avatar keys are unique");
        java.util.Set<String> shown = new java.util.HashSet<>(java.util.Arrays.asList(AvatarArt.PICKER_ORDER));
        equal(AvatarArt.KEYS.length, shown.size(), "the chooser shows no avatar twice");
        truth(shown.containsAll(java.util.Arrays.asList(AvatarArt.KEYS)), "the chooser shows every saved key");
        equal("[fox, owl, robot, planet, clapper, headphones]",
                java.util.Arrays.toString(java.util.Arrays.copyOf(AvatarArt.PICKER_ORDER, 6)), "the chooser's varied first row");
        equal("Headphones", AvatarArt.labelFor("headphones"), "a label still follows its key");
        equal("robot", Profiles.Model.parse("p1|Sam|FF3B82F6|icon:robot", "").get(0).iconKey(), "a saved avatar key loads unchanged");
        // Beta test builds (up to 1.4.0-beta.8) saved Kids fields after the avatar: they still load, as regular profiles.
        List<Profiles.Profile> beta = Profiles.Model.parse("p1|Alex|FF3B82F6|icon:robot\np2|Mila|FFF59E0B|icon:fox|1|0|com.disney.disneyplus", "");
        equal(2, beta.size(), "profiles saved by a beta with Kids fields still load");
        equal("Mila", beta.get(1).name, "a former Kids profile keeps its name");
        equal("fox", beta.get(1).iconKey(), "a former Kids profile keeps its avatar");
        equal("p1|Alex|FF3B82F6|icon:robot\np2|Mila|FFF59E0B|icon:fox", Profiles.Model.format(beta), "saving again drops the Kids fields");
        equal("p4", Profiles.Model.nextId(parsed), "nextId skips p1..p3");
        equal("p1", Profiles.Model.resolveActiveId(parsed, "deleted_id"), "unknown active id falls back to first profile");
        equal("p2", Profiles.Model.resolveActiveId(parsed, "p2"), "valid active id preserved");
        equal("A", Profiles.Model.initial("alex"), "initial uppercases first letter");
        equal(24, AvatarArt.KEYS.length, "24 built-in Canvas avatars");
        equal(AvatarArt.KEYS.length, AvatarArt.LABELS.length, "every avatar has a label");

        // Per-profile Continue watching ownership
        String k1 = Profiles.CwOwners.titleKey("com.nuvio.tv.test", "Severance");
        String k2 = Profiles.CwOwners.titleKey("com.nuvio.tv.test", "  severance  ");
        equal(k1, k2, "titleKey normalizes case and whitespace");
        java.util.Map<String, Profiles.CwOwners.Entry> owners = new java.util.LinkedHashMap<>();
        java.util.Set<String> seen = new java.util.HashSet<>();

        // Initial seed leaves pre-existing items unclaimed (visible to everyone)
        truth(!Profiles.CwOwners.autoAssignNew(owners, seen, Arrays.asList(k1), "p1", true, 1000L),
                "first snapshot seeds seen set without claiming existing items");
        truth(Profiles.CwOwners.isVisibleFor(owners, k1, "p1") && Profiles.CwOwners.isVisibleFor(owners, k1, "p2"),
                "unclaimed item is visible to all profiles");

        // Brand-new item appearing while Sam (p2) is active auto-assigns to p2
        String kNew = Profiles.CwOwners.titleKey("com.nuvio.tv.test", "Andor");
        truth(Profiles.CwOwners.autoAssignNew(owners, seen, Arrays.asList(k1, kNew), "p2", true, 2000L),
                "new title auto-assigned to active profile");
        truth(Profiles.CwOwners.isVisibleFor(owners, kNew, "p2"), "new title visible to active profile p2");
        truth(!Profiles.CwOwners.isVisibleFor(owners, kNew, "p1"), "new title hidden from inactive profile p1");

        // Alex (p1) also opens Andor -> shared ownership between p1 and p2
        Profiles.CwOwners.claim(owners, kNew, "p1", 3000L);
        truth(Profiles.CwOwners.isVisibleFor(owners, kNew, "p1") && Profiles.CwOwners.isVisibleFor(owners, kNew, "p2"),
                "claiming a title lets two profiles watch the same series");

        // A guest (p3) opening a title nobody claimed doesn't take it away from the others (beta.11 QA)
        Profiles.CwOwners.claim(owners, k1, "p3", 3500L);
        truth(!owners.containsKey(k1), "opening an unclaimed title leaves it unclaimed");
        truth(Profiles.CwOwners.isVisibleFor(owners, k1, "p1") && Profiles.CwOwners.isVisibleFor(owners, k1, "p2"),
                "opening an unclaimed title on one profile keeps it visible to the others");

        // Sam marks Severance "Not mine" -> hidden for p2, still visible for p1
        Profiles.CwOwners.markNotMine(owners, k1, "p2", 4000L);
        truth(!Profiles.CwOwners.isVisibleFor(owners, k1, "p2"), "Not mine hides title for p2");
        truth(Profiles.CwOwners.isVisibleFor(owners, k1, "p1"), "Not mine leaves title visible for p1");
        Profiles.CwOwners.claim(owners, k1, "p3", 4500L);
        truth(Profiles.CwOwners.isVisibleFor(owners, k1, "p1"), "opening a title with no owners keeps it visible to p1");
        truth(!Profiles.CwOwners.isVisibleFor(owners, k1, "p2"), "opening it elsewhere doesn't undo p2's Not mine");

        // Move Severance to p2 ("It's Sam's") -> exclusively p2's
        Profiles.CwOwners.assignTo(owners, k1, "p2", 5000L);
        truth(Profiles.CwOwners.isVisibleFor(owners, k1, "p2"), "assignTo restores title for p2");
        truth(!Profiles.CwOwners.isVisibleFor(owners, k1, "p1"), "assignTo hides title from p1");

        // Show for everyone -> visible to all again
        Profiles.CwOwners.shareForAll(owners, k1, 6000L);
        truth(Profiles.CwOwners.isVisibleFor(owners, k1, "p1") && Profiles.CwOwners.isVisibleFor(owners, k1, "p2"),
                "shareForAll makes title visible for everyone");

        // Round-trip serialization + profile deletion cleanup
        java.util.Map<String, Profiles.CwOwners.Entry> round = Profiles.CwOwners.parse(Profiles.CwOwners.format(owners));
        equal(2, round.size(), "ownership table survives format/parse round-trip");
        String kOnlyP3 = Profiles.CwOwners.titleKey("com.nuvio.tv.test", "Bluey");
        Profiles.CwOwners.assignTo(round, kOnlyP3, "p3", 7000L);
        truth(round.containsKey(kOnlyP3), "assignTo creates an entry for an unclaimed title");
        Profiles.CwOwners.onProfileDeleted(round, "p3");
        truth(!round.containsKey(kOnlyP3), "deleting sole owner removes orphaned entry");
        truth(Profiles.CwOwners.isVisibleFor(round, kNew, "p1"), "deleting p3 preserves p1/p2 entries");

        // "Ask who's watching on wake": only a TV start or a recent wake asks
        truth(Profiles.Wake.isBootStart(45_000L), "cold start 45 s after boot is the TV starting");
        truth(!Profiles.Wake.isBootStart(Profiles.Wake.BOOT_WINDOW_MS), "cold start 5 min after boot is not a TV start");
        truth(!Profiles.Wake.isBootStart(6 * 3_600_000L), "Android restarting Vesper hours after boot doesn't ask");
        long woke = 10 * 3_600_000L;
        truth(!Profiles.Wake.isFresh(0L, woke), "no pending wake never asks");
        truth(Profiles.Wake.isFresh(woke, woke), "Home resumed as the TV wakes asks");
        truth(Profiles.Wake.isFresh(woke, woke + 90_000L), "first visit Home 90 s after waking asks");
        truth(!Profiles.Wake.isFresh(woke, woke + Profiles.Wake.WAKE_WINDOW_MS + 1), "first visit Home > 2 min after waking doesn't ask");
        truth(!Profiles.Wake.isFresh(woke, woke - 1), "a wake time in the future (clock reset) doesn't ask");
        String vh = "com.vesper.home";
        truth(Profiles.Wake.takeOverOnWake(vh, vh, vh), "woke on Vesper: ask right away");
        truth(Profiles.Wake.takeOverOnWake("com.netflix.ninja", "com.netflix.ninja", vh), "woke back into the app you slept in: ask right away");
        truth(Profiles.Wake.takeOverOnWake("com.netflix.ninja", null, vh), "nothing in front yet: ask right away");
        truth(!Profiles.Wake.takeOverOnWake(vh, "com.google.android.youtube.tv", vh), "a cast opened YouTube with the wake: don't cover it");
        long off = 20 * 3_600_000L;
        truth(Profiles.Wake.tvOnCountsAsWake(off, off + 30_000L, 0L), "TV off 30 s with its own remote, box awake: ask");
        truth(Profiles.Wake.tvOnCountsAsWake(off, off + 2_000L, 0L), "TV off and straight on again (2 s): ask");
        truth(!Profiles.Wake.tvOnCountsAsWake(off, off + 400L, 0L), "HDMI re-sync for 0.4 s: not a wake");
        truth(!Profiles.Wake.tvOnCountsAsWake(0L, off, 0L), "HDMI on without an off first: not a wake");
        truth(!Profiles.Wake.tvOnCountsAsWake(off, off + 3_000L, off - 20_000L), "TV re-sends HDMI 20 s after we asked on wake: don't ask twice");
        truth(Profiles.Wake.tvOnCountsAsWake(off, off + 3_000L, off - 3_600_000L), "asked an hour ago: ask again");

        // Mix For you into Spotlight weaves without duplicating existing spotlight items
        List<Nuvio.Item> spotBase = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            Nuvio.Item it = item("movie", i, "Spot " + i);
            it.poster = "https://img/p" + i + ".jpg";
            spotBase.add(it);
        }
        List<Nuvio.Item> fyList = new ArrayList<>();
        Nuvio.Item fyDup = item("movie", 3, "Spot 3"); fyDup.poster = "https://img/p3.jpg"; fyDup.channel = "Because you liked X";
        Nuvio.Item fyNew = item("movie", 99, "Fresh Pick"); fyNew.poster = "https://img/p99.jpg"; fyNew.channel = "Because you watched Y";
        fyList.add(fyDup); fyList.add(fyNew);
        List<Nuvio.Item> woven = HomeActivity.mixForYouIntoTrend(spotBase, fyList);
        equal(11, woven.size(), "mixForYouIntoTrend weaves unique For you picks without duplicating Spot 3");
        equal(99L, woven.get(4).tmdbId, "first woven For you pick appears at slot 4");

        // Backup policy: secrets excluded by default, transient keys always skipped
        truth(!Backup.Policy.shouldExportSharedKey("tmdb_key", false), "TMDB key excluded by default");
        truth(Backup.Policy.shouldExportSharedKey("tmdb_key", true), "TMDB key exported when opted in");
        truth(!Backup.Policy.shouldExportSharedKey(Playlist.P_URL, false), "My playlist URL excluded by default");
        truth(!Backup.Policy.shouldExportSharedKey("wx_temp", true), "transient weather cache never exported");
        truth(Backup.Policy.shouldExportSharedKey("wx_lat", false, true), "a hand-picked city keeps its coordinates in a backup");
        truth(Backup.Policy.shouldExportSharedKey("wx_lon", false, true), "a hand-picked city keeps its longitude in a backup");
        truth(Backup.Policy.shouldExportSharedKey(Weather.P_CC, false, true), "a hand-picked city keeps its country in a backup");
        truth(!Backup.Policy.shouldExportSharedKey("wx_lat", false, false), "an automatic (IP) location stays out of a backup");
        truth(!Backup.Policy.shouldExportSharedKey(Weather.P_CC, false, false), "an automatic location's country stays out of a backup");
        truth(!Backup.Policy.shouldExportSharedKey("wx_temp", false, true), "a manual city doesn't pull the weather cache into a backup");
        truth(!Backup.Policy.shouldExportSharedKey("tmdb_key", false, true), "a manual city doesn't pull secrets into a backup");
        // A restore checks every value's type before it clears anything (1.4.0-beta.16).
        equal("s", Backup.Policy.expectedType("theme"), "theme must be restored as text");
        equal("i", Backup.Policy.expectedType(U.P_ATMOSPHERE), "atmosphere must be restored as a number");
        equal("b", Backup.Policy.expectedType(U.P_FY_ON), "For you on/off must be restored as a switch");
        equal("ss", Backup.Policy.expectedType(GuideActivity.P_FAV), "Live TV favourites must be restored as a set");
        equal("s", Backup.Policy.expectedType(U.P_PROFILES), "the profile list must be restored as text");
        truth(Backup.Policy.expectedType("wx_city") == null, "other keys go by the TV's own value");
        truth(!Backup.Policy.typeFits("theme", "i", null), "a theme stored as a number is refused");
        truth(Backup.Policy.typeFits("theme", "s", null), "a theme stored as text is accepted");
        truth(!Backup.Policy.typeFits("wx_city", "i", "Brussels"), "a key the TV holds as text can't come back as a number");
        truth(Backup.Policy.typeFits("wx_city", "s", "Brussels"), "a key the TV holds as text comes back as text");
        truth(Backup.Policy.typeFits("new_key", "l", null), "a key the TV doesn't know yet is accepted");
        equal("f", Backup.Policy.typeOf(1.5f), "float values are tagged f");
        equal("l", Backup.Policy.typeOf(5L), "long values are tagged l");
        truth(Backup.Policy.valueFits("i", 5), "a whole number fits an int");
        truth(!Backup.Policy.valueFits("i", 5.5), "a fraction doesn't fit an int");
        truth(!Backup.Policy.valueFits("i", 3_000_000_000L), "an int out of range is refused");
        truth(Backup.Policy.valueFits("l", 3_000_000_000L), "a long keeps large values");
        truth(Backup.Policy.valueFits("f", 1), "a float may be written as a whole number");
        truth(!Backup.Policy.valueFits("s", 5), "a number doesn't fit text");
        truth(!Backup.Policy.valueFits("b", "true"), "text doesn't fit a switch");
        truth(!Backup.Policy.valueFits("s", null), "a missing value is refused");
        truth(!Backup.Policy.valueFits("x", "a"), "an unknown type tag is refused");
        truth(Backup.Policy.shouldExportSharedKey(U.P_PROFILES, false), "profiles list exported");
        truth(Backup.Policy.isValidHeader(Backup.FORMAT, Backup.VERSION), "valid backup header accepted");
        truth(!Backup.Policy.isValidHeader("other", 1), "foreign JSON rejected");
    }

    /** 1.4.0-beta.6: profile ids from the phone page, the Continue watching "seen" cap, photo decode size. */
    /** 1.4.0-beta.10: a restore loads the active profile like a switch; beta.10 still gets the 1.4.0 release. */
    private static void restoreChecks() {
        MapPrefs store = new MapPrefs();   // the restored active profile's own store
        store.edit().putString("theme", "aurora").putBoolean(U.P_SPOT_MIX_FY, false).commit();
        MapPrefs home = new MapPrefs();    // "home" after the shared keys of the backup were written
        home.edit().putString("theme", "ember").putString(Watchlist.PREF_KEY, "stale list")
                .putString("tmdb_key", "shared").commit();
        android.content.SharedPreferences.Editor ed = home.edit();
        Profiles.writePersonal(store, ed);
        ed.commit();
        equal("aurora", home.getString("theme", null), "restore: the active profile's theme wins");
        truth(!home.getBoolean(U.P_SPOT_MIX_FY, true), "restore: the active profile's Mix setting wins");
        truth(!home.contains(Watchlist.PREF_KEY), "restore: a personal key the profile doesn't have goes back to its default");
        equal("shared", home.getString("tmdb_key", null), "restore: shared keys are left alone");

        java.util.List<String> personalInts = Arrays.asList(Profiles.PERSONAL_INTS);
        truth(personalInts.contains(U.P_HERO_SECS) && personalInts.contains(U.P_SPOT_REFRESH),
                "beta.11: Change title every / New titles every follow the profile, like the rest of Spotlight & For you");
        truth(Updater.Meta.isNewerVersion("1.4.0-beta.10", "1.4.0"), "a TV on beta.10 is offered the 1.4.0 release");
        equal(null, Updater.Meta.installVerdict("com.vesper.home", 103999L, new java.util.HashSet<>(Arrays.asList("k")),
                "com.vesper.home", 104000L, new java.util.HashSet<>(Arrays.asList("k"))), "1.4.0 (104000) installs over beta.10 (103999)");
    }

    /** Just enough SharedPreferences for host checks (no listeners, no disk). */
    static final class MapPrefs implements android.content.SharedPreferences {
        final java.util.Map<String, Object> m = new java.util.HashMap<>();
        @Override public java.util.Map<String, ?> getAll() { return new java.util.HashMap<>(m); }
        @Override public String getString(String k, String d) { Object v = m.get(k); return v instanceof String ? (String) v : d; }
        @SuppressWarnings("unchecked")
        @Override public java.util.Set<String> getStringSet(String k, java.util.Set<String> d) { Object v = m.get(k); return v instanceof java.util.Set ? (java.util.Set<String>) v : d; }
        @Override public int getInt(String k, int d) { Object v = m.get(k); return v instanceof Integer ? (Integer) v : d; }
        @Override public long getLong(String k, long d) { Object v = m.get(k); return v instanceof Long ? (Long) v : d; }
        @Override public float getFloat(String k, float d) { Object v = m.get(k); return v instanceof Float ? (Float) v : d; }
        @Override public boolean getBoolean(String k, boolean d) { Object v = m.get(k); return v instanceof Boolean ? (Boolean) v : d; }
        @Override public boolean contains(String k) { return m.containsKey(k); }
        @Override public Editor edit() { return new Ed(); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
        final class Ed implements Editor {
            final java.util.Map<String, Object> put = new java.util.HashMap<>();
            final java.util.Set<String> del = new java.util.HashSet<>();
            boolean clear;
            private Editor set(String k, Object v) { put.put(k, v); del.remove(k); return this; }
            @Override public Editor putString(String k, String v) { return set(k, v); }
            @Override public Editor putStringSet(String k, java.util.Set<String> v) { return set(k, v); }
            @Override public Editor putInt(String k, int v) { return set(k, v); }
            @Override public Editor putLong(String k, long v) { return set(k, v); }
            @Override public Editor putFloat(String k, float v) { return set(k, v); }
            @Override public Editor putBoolean(String k, boolean v) { return set(k, v); }
            @Override public Editor remove(String k) { put.remove(k); del.add(k); return this; }
            @Override public Editor clear() { clear = true; return this; }
            @Override public boolean commit() { if (clear) m.clear(); for (String k : del) m.remove(k); m.putAll(put); return true; }
            @Override public void apply() { commit(); }
        }
    }

    private static void profileHardeningChecks() {
        restoreChecks();
        truth(Profiles.Model.isValidId("p1"), "p1 is a profile id");
        truth(Profiles.Model.isValidId("p_2-x"), "letters, digits, _ and - are fine");
        truth(!Profiles.Model.isValidId(null), "no id is not a profile id");
        truth(!Profiles.Model.isValidId(""), "an empty id is not a profile id");
        truth(!Profiles.Model.isValidId("../home"), "a path is not a profile id");
        truth(!Profiles.Model.isValidId("p1.png"), "a file name is not a profile id");
        truth(!Profiles.Model.isValidId("p1234567890123456789012345"), "longer than 24 is not a profile id");

        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < Profiles.CwOwners.MAX_SEEN; i++) seen.add("|old " + i);
        java.util.List<String> now = java.util.Arrays.asList("|old 1", "|new");
        truth(!Profiles.CwOwners.capSeen(seen, now), "seen at the cap is kept as it is");
        equal(Profiles.CwOwners.MAX_SEEN, seen.size(), "nothing dropped at the cap");
        seen.add("|new");
        truth(Profiles.CwOwners.capSeen(seen, now), "seen past the cap is trimmed");
        equal(new java.util.HashSet<>(now), seen, "past the cap only what Continue watching shows now stays");
        truth(!Profiles.CwOwners.capSeen(null, now), "no seen set: nothing to trim");

        long cap = AvatarArt.Decode.MAX_PIXELS;
        equal(1, AvatarArt.Decode.sampleSize(512, 512, 512, cap), "a 512 px square decodes as it is");
        equal(4, AvatarArt.Decode.sampleSize(4000, 3000, 512, cap), "a 12 MP phone photo decodes at 1000 x 750");
        equal(1, AvatarArt.Decode.sampleSize(900, 600, 512, cap), "a small photo keeps every pixel");
        int strip = AvatarArt.Decode.sampleSize(100_000, 300, 512, cap);
        truth((long) (100_000 / strip) * (300 / strip) <= cap, "a 100000 x 300 strip decodes within the pixel cap");
        int huge = AvatarArt.Decode.sampleSize(20_000, 20_000, 512, cap);
        truth((20_000 / huge) >= 512 && (long) (20_000 / huge) * (20_000 / huge) <= cap, "a 400 MP square still gives a sharp 512 px photo");
        equal(1, AvatarArt.Decode.sampleSize(0, 300, 512, cap), "no size: sample 1");

        // Checkpoint 2 merge: backups carry every 512 px photo, and only Restore may upload more than 5 MB
        truth(Backup.MAX_PHOTO_BYTES >= AvatarArt.PHOTO_PX * AvatarArt.PHOTO_PX * 4, "a backup keeps any 512 px photo, even uncompressed");
        truth(PhoneSetup.isRestore("/tok123/restore"), "the Restore upload gets the larger limit");
        truth(PhoneSetup.isRestore("/tok123/restore?x=1"), "Restore with a query gets the larger limit");
        truth(!PhoneSetup.isRestore("/tok123/profile-photo?id=p1"), "a photo upload keeps the 5 MB limit");
        truth(!PhoneSetup.isRestore("/tok123/restore/more"), "only Restore itself gets the larger limit");
        truth(!PhoneSetup.isRestore(null), "no target: normal limit");

        // Checkpoint 2 review: NextDNS key in backups, re-weaving the spotlight
        truth(!Backup.Policy.shouldExportSharedKey("nextdns_key", false), "NextDNS API key left out of a backup by default");
        truth(Backup.Policy.shouldExportSharedKey("nextdns_key", true), "NextDNS API key in the backup when asked");
        java.util.List<Nuvio.Item> sb = new java.util.ArrayList<>();
        for (int i = 1; i <= 10; i++) { Nuvio.Item it = item("movie", i, "Spot " + i); it.poster = "https://img/p" + i + ".jpg"; sb.add(it); }
        Nuvio.Item pickA = item("movie", 201, "Pick A"); pickA.poster = "https://img/a.jpg";
        Nuvio.Item pickB = item("movie", 202, "Pick B"); pickB.poster = "https://img/b.jpg";
        java.util.List<Nuvio.Item> once = HomeActivity.mixForYouIntoTrend(sb, java.util.Arrays.asList(pickA));
        java.util.List<Nuvio.Item> twice = HomeActivity.mixForYouIntoTrend(once, java.util.Arrays.asList(pickB));
        equal(11, twice.size(), "re-weaving after For you changes doesn't pile up old picks");
        boolean hasA = false, hasB = false;
        for (Nuvio.Item it : twice) { if (it.tmdbId == 201) hasA = true; if (it.tmdbId == 202) hasB = true; }
        truth(!hasA && hasB, "re-weaving shows today's pick, not yesterday's");
        equal(10, HomeActivity.mixForYouIntoTrend(once, new java.util.ArrayList<Nuvio.Item>()).size(), "Mix with no For you picks left removes the woven ones");
    }

    /** v1.3.4: the content region changes the spotlight and service pages; the US keeps its lists. */
    private static void regionChecks() {
        String api = "https://api.themoviedb.org/3/";
        String from = "2026-10-09", to = "2026-12-08", aired = "2025-12-08", localFrom = "2024-12-08";
        String lp = "&language=en-US", skip = "&without_genres=10763,10764,10766,10767";
        String[] us = Streaming.Spot.urls(api, "KEY", "en-US", "US", 0, from, to, aired, localFrom);
        String[] legacy = {
                api + "trending/all/week?api_key=KEY" + lp,
                api + "trending/all/week?api_key=KEY&page=2" + lp,
                api + "trending/all/day?api_key=KEY" + lp,
                api + "discover/movie?api_key=KEY" + lp + "&region=US&primary_release_date.gte=" + from
                        + "&primary_release_date.lte=" + to + "&sort_by=popularity.desc&vote_count.gte=25&without_genres=99",
                api + "discover/tv?api_key=KEY" + lp + "&first_air_date.gte=" + from
                        + "&first_air_date.lte=" + to + "&sort_by=popularity.desc&vote_count.gte=25" + skip,
                api + "movie/popular?api_key=KEY" + lp + "&region=US",
                api + "discover/tv?api_key=KEY" + lp + "&air_date.gte=" + aired
                        + "&sort_by=popularity.desc&vote_count.gte=200" + skip,
                null, null};
        equal(Arrays.asList(legacy), Arrays.asList(us), "US spotlight keeps the 1.3.3 TMDB lists");

        String[] in = Streaming.Spot.urls(api, "KEY", "en-US", "IN", 0, from, to, aired, localFrom);
        equal(us[0], in[0], "trending stays worldwide: TMDB has no per-country trending");
        equal(us[2], in[2], "trending today stays worldwide");
        truth(in[3].contains("&region=IN&release_date.gte=" + from) && in[3].contains("&release_date.lte=" + to)
                && in[3].contains("&with_release_type=2%7C3%7C4") && !in[3].contains("primary_release_date"),
                "new films use India's own release dates (cinemas or online)");
        truth(in[4].startsWith(api + "discover/tv?") && in[4].contains("&watch_region=IN&with_watch_monetization_types=flatrate%7Cfree%7Cads")
                && in[4].contains("&first_air_date.gte=" + from), "new series are ones that stream in India");
        truth(in[5].startsWith(api + "discover/movie?") && in[5].contains("&watch_region=IN") && !in[5].contains("movie/popular"),
                "popular films are ones that stream in India");
        truth(in[6].contains("&watch_region=IN") && in[6].contains("&air_date.gte=" + aired) && in[6].contains(skip),
                "popular series stream in India and aired in the last year");
        truth(in[7].startsWith(api + "discover/movie?") && in[7].contains("&with_origin_country=IN")
                && in[7].contains("&primary_release_date.gte=" + localFrom)
                && in[7].contains("&primary_release_date.lte=" + to), "films made in India, already released in last two years");
        truth(in[8].startsWith(api + "discover/tv?") && in[8].contains("&with_origin_country=IN")
                && in[8].contains("&air_date.lte=" + to) && in[8].contains(skip),
                "series made in India, already aired, without talk shows or soaps");
        for (String u : in) truth(u == null || !u.contains("|"), "no raw pipe in a TMDB URL: " + u);
        String[] inFilms = Streaming.Spot.urls(api, "KEY", "en-US", "IN", 1, from, to, aired, localFrom);
        truth(inFilms[0].contains("trending/movie/week") && inFilms[3] != null && inFilms[4] == null && inFilms[5] != null
                && inFilms[6] == null && inFilms[7] != null && inFilms[8] == null, "films-only spotlight skips the series lists");
        String[] inSeries = Streaming.Spot.urls(api, "KEY", "en-US", "IN", 2, from, to, aired, localFrom);
        truth(inSeries[0].contains("trending/tv/week") && inSeries[3] == null && inSeries[4] != null && inSeries[5] == null
                && inSeries[6] != null && inSeries[7] == null && inSeries[8] != null, "series-only spotlight skips the film lists");

        truth(!Streaming.LocaleCfg.wantsLocal("US"), "US has no extra local lists");
        truth(Streaming.LocaleCfg.wantsLocal("IN") && Streaming.LocaleCfg.wantsLocal("BE"), "other regions get local lists");
        truth(!Streaming.LocaleCfg.wantsLocal("") && !Streaming.LocaleCfg.wantsLocal(null) && !Streaming.LocaleCfg.wantsLocal("419"),
                "no local lists without a valid region");
        equal("India", Streaming.LocaleCfg.countryName("IN"), "country name from the region list");
        equal("South Africa", Streaming.LocaleCfg.countryName("ZA"), "country name for an Auto region outside the list");
        equal("From India", Streaming.LocaleCfg.fromLabel("IN"), "spotlight label for titles made in India");
        equal("From the Netherlands", Streaming.LocaleCfg.fromLabel("NL"), "the Netherlands reads with 'the'");
        equal("the Philippines", Streaming.LocaleCfg.countryPhrase("PH"), "the Philippines reads with 'the'");
        equal("Series from the United Kingdom", Streaming.LocaleCfg.madeHereTitle("series", "GB"), "service row title for UK series");
        equal("Movies from Belgium", Streaming.LocaleCfg.madeHereTitle("movie", "BE"), "service row title for Belgian films");

        // Spot.mix with the US cycle must pick exactly what the 1.3.3 loop picked.
        java.util.Random rnd = new java.util.Random(7);
        for (int run = 0; run < 200; run++) {
            List<Nuvio.Item> t = randomItems(rnd), f = randomItems(rnd), p = randomItems(rnd);
            List<List<Nuvio.Item>> lists = Arrays.asList(t, f, p, new ArrayList<Nuvio.Item>());
            equal(Streaming.Spot.joinKeys(legacyMix(t, f, p), 99),
                    Streaming.Spot.joinKeys(Streaming.Spot.mix(lists, Streaming.Spot.CYCLE, 24), 99),
                    "US spotlight order unchanged (run " + run + ")");
        }
        List<Nuvio.Item> tr = Arrays.asList(item("movie", 1, "T1"), item("movie", 2, "T2"), item("movie", 3, "T3"));
        List<Nuvio.Item> fr = Arrays.asList(item("movie", 11, "F1"), item("movie", 12, "F2"));
        List<Nuvio.Item> po = Arrays.asList(item("movie", 21, "P1"), item("movie", 22, "P2"));
        List<Nuvio.Item> lo = Arrays.asList(item("movie", 31, "L1"), item("series", 1, "L2"), item("movie", 2, "same as T2"));
        List<Nuvio.Item> mixed = Streaming.Spot.mix(Arrays.asList(tr, fr, po, lo), Streaming.Spot.CYCLE_LOCAL, 24);
        equal("movie:1,movie:31,movie:11,movie:2,series:1,movie:21", Streaming.Spot.joinKeys(mixed, 6),
                "with local titles: trending, local, new, trending, local, popular");
        equal(9, mixed.size(), "every title once: the local copy of T2 is skipped");
        List<Nuvio.Item> empty = new ArrayList<>();
        mixed = Streaming.Spot.mix(Arrays.asList(empty, Arrays.asList(item("movie", 11, "F1")), Arrays.asList(item("movie", 21, "P1")),
                Arrays.asList(item("movie", 31, "L1"), item("movie", 32, "L2"))), Streaming.Spot.CYCLE_LOCAL, 24);
        equal("movie:11,movie:31,movie:21,movie:32", Streaming.Spot.joinKeys(mixed, 9), "an empty list's turn goes to the next one");
        equal(2, Streaming.Spot.mix(Arrays.asList(tr, fr, po, lo), Streaming.Spot.CYCLE_LOCAL, 2).size(), "mix stops at max");
    }

    private static List<Nuvio.Item> randomItems(java.util.Random rnd) {
        List<Nuvio.Item> out = new ArrayList<>();
        int n = rnd.nextInt(12);
        for (int i = 0; i < n; i++) out.add(item(rnd.nextBoolean() ? "movie" : "series", rnd.nextInt(15), "x"));
        return out;
    }

    /** The 1.3.3 spotlight loop, copied, so Spot.mix can be checked against it. */
    private static List<Nuvio.Item> legacyMix(List<Nuvio.Item> trend, List<Nuvio.Item> fresh, List<Nuvio.Item> popular) {
        List<Nuvio.Item> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        int t = 0, n = 0, q = 0;
        for (int slot = 0; out.size() < 24 && (t < trend.size() || n < fresh.size() || q < popular.size()); slot++) {
            int want = slot % 2 == 0 ? 0 : (slot % 4 == 1 ? 1 : 2);
            Nuvio.Item pick = null;
            for (int tries = 0; tries < 3 && pick == null; tries++, want = (want + 1) % 3) {
                List<Nuvio.Item> src = want == 0 ? trend : want == 1 ? fresh : popular;
                while (pick == null && (want == 0 ? t : want == 1 ? n : q) < src.size()) {
                    Nuvio.Item it = src.get(want == 0 ? t++ : want == 1 ? n++ : q++);
                    if (seen.add(Streaming.Spot.itemKey(it))) pick = it;
                }
            }
            if (pick != null) out.add(pick);
        }
        return out;
    }

    /** v1.3.3 stability fixes + in-app updater metadata & security checks. */
    private static void v133Checks() {
        // PhoneSetup HTML escaping (single-quoted attributes)
        equal("O&#39;Fallon", PhoneSetup.escHtml("O'Fallon"), "escHtml escapes apostrophes for single-quoted HTML attributes");
        equal("St. John&#39;s &amp; &quot;Test&quot;", PhoneSetup.escHtml("St. John's & \"Test\""), "escHtml escapes all special HTML chars");

        // PhoneSetup Live TV URL normalization strips /manifest.json like ConfigReceiver
        equal("https://my-worker.workers.dev/abc123", PhoneSetup.normalizeLiveTvUrl("https://my-worker.workers.dev/abc123/manifest.json"),
                "normalizeLiveTvUrl strips trailing /manifest.json");
        equal("https://my-worker.workers.dev/abc123", PhoneSetup.normalizeLiveTvUrl("my-worker.workers.dev/abc123/manifest.json/"),
                "normalizeLiveTvUrl strips trailing slash and /manifest.json on bare host");

        // Updater.Meta parsing, version comparison, and download URL allowlist
        String sampleRelease = "{\"tag_name\":\"latest\",\"name\":\"Vesper Home v1.3.3\",\"assets\":[{\"name\":\"VesperHome.apk\","
                + "\"size\":415000,\"digest\":\"sha256:0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef\","
                + "\"browser_download_url\":\"https://github.com/KC900/vesper-home/releases/download/latest/VesperHome.apk\"}]}";
        Updater.Meta.Release rel = Updater.Meta.parseRelease(sampleRelease);
        truth(rel != null, "parseRelease parses valid GitHub release JSON");
        equal("1.3.3", rel.version, "parseRelease extracts dotted version");
        equal("https://github.com/KC900/vesper-home/releases/download/latest/VesperHome.apk", rel.apkUrl, "parseRelease extracts APK URL");
        equal("0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef", rel.sha256, "parseRelease extracts sha256 digest");
        equal(415000L, rel.size, "parseRelease extracts asset size");
        truth(Updater.Meta.isNewerVersion("1.3.2", "1.3.3"), "1.3.3 is newer than 1.3.2");
        truth(!Updater.Meta.isNewerVersion("1.3.3", "1.3.3"), "same version is not newer");
        truth(!Updater.Meta.isNewerVersion("1.3.3", "1.3.2"), "older version is not newer");
        truth(Updater.Meta.isNewerVersion("1.4.0-beta.2", "1.4.0"), "a release is newer than its test build");
        truth(!Updater.Meta.isNewerVersion("1.4.0", "1.4.0-beta.2"), "a test build is not newer than its release");
        truth(!Updater.Meta.isNewerVersion("1.4.0-beta.2", "1.3.3"), "a 1.4.0 test build is not offered 1.3.3");
        truth(Updater.Meta.isNewerVersion("1.4.0-beta.2", "1.4.1"), "a 1.4.0 test build is offered 1.4.1");
        truth(!Updater.Meta.isNewerVersion("1.4.0-beta.10", "1.4.0-beta.2"), "two test builds of a version don't offer each other");
        truth(Updater.Meta.isAllowedDownloadUrl("https://github.com/KC900/vesper-home/releases/download/latest/VesperHome.apk"), "official release URL allowed");
        truth(Updater.Meta.isAllowedDownloadUrl("https://objects.githubusercontent.com/github-production-release-asset/123"), "GitHub CDN redirect allowed");
        truth(!Updater.Meta.isAllowedDownloadUrl("http://github.com/KC900/vesper-home/releases/download/latest/VesperHome.apk"), "plain HTTP download blocked");
        truth(!Updater.Meta.isAllowedDownloadUrl("https://github.com/other/repo/releases/download/latest/VesperHome.apk"), "other GitHub repo blocked");
        truth(!Updater.Meta.isAllowedDownloadUrl("https://evil.example.com/VesperHome.apk"), "arbitrary host blocked");
        truth(Updater.Meta.isZipMagic(new byte[] {'P', 'K', 3, 4}), "valid APK ZIP magic accepted");
        truth(!Updater.Meta.isZipMagic(new byte[] {'<', 'h', 't', 'm'}), "HTML error page rejected as APK");

        // Preceding checksums.txt asset + nested uploader object must never hijack VesperHome.apk selection or version
        String multiAssetRelease = "{\"author\":{\"name\":\"release-bot 9.9.9\"},\"tag_name\":\"latest\",\"name\":\"Vesper Home v1.3.3\","
                + "\"assets\":["
                + "{\"name\":\"checksums.txt\",\"size\":128,\"uploader\":{\"name\":\"VesperHome.apk\"},"
                + "\"digest\":\"sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa\","
                + "\"browser_download_url\":\"https://github.com/KC900/vesper-home/releases/download/latest/checksums.txt\"},"
                + "{\"uploader\":{\"name\":\"KC900\",\"id\":1},\"name\":\"VesperHome.apk\",\"size\":432100,"
                + "\"digest\":\"sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb\","
                + "\"browser_download_url\":\"https:\\/\\/github.com\\/KC900\\/vesper-home\\/releases\\/download\\/latest\\/VesperHome.apk\"}"
                + "]}";
        Updater.Meta.Release multi = Updater.Meta.parseRelease(multiAssetRelease);
        truth(multi != null, "multi-asset release parses");
        equal("1.3.3", multi.version, "parseVersion reads top-level release name, ignoring nested author.name");
        equal("https://github.com/KC900/vesper-home/releases/download/latest/VesperHome.apk", multi.apkUrl,
                "parseRelease skips preceding checksums.txt and selects VesperHome.apk URL");
        equal("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", multi.sha256,
                "parseRelease selects VesperHome.apk sha256 digest, not checksums.txt digest");
        equal(432100L, multi.size, "parseRelease selects VesperHome.apk size, not checksums.txt size");
    }

    /** 1-click update: only Vesper, signed with the installed app's key, at a higher version code, is handed to Android. */
    private static void installCheckChecks() {
        java.util.Set<String> mine = new java.util.HashSet<>(Arrays.asList("aa11"));
        java.util.Set<String> same = new java.util.HashSet<>(Arrays.asList("aa11"));
        java.util.Set<String> other = new java.util.HashSet<>(Arrays.asList("bb22"));
        java.util.Set<String> rotated = new java.util.HashSet<>(Arrays.asList("aa11", "cc33"));
        java.util.Set<String> none = new java.util.HashSet<>();
        String pkg = "com.vesper.home";
        equal(null, Updater.Meta.installVerdict(pkg, 10303, mine, pkg, 10304, same), "same key, higher version code: install");
        truth(Updater.Meta.installVerdict(pkg, 10303, mine, pkg, 10304, other) != null, "different signing key: never installed");
        equal(null, Updater.Meta.installVerdict(pkg, 10303, mine, pkg, 10304, rotated), "rotated key whose history has ours: install");
        truth(Updater.Meta.installVerdict(pkg, 10303, mine, pkg, 10303, same) != null, "same version code (title newer than APK): not reinstalled");
        truth(Updater.Meta.installVerdict(pkg, 10303, mine, pkg, 10302, same) != null, "older version code: no downgrade");
        truth(Updater.Meta.installVerdict(pkg, 10303, mine, "com.example.other", 10304, same) != null, "another app's APK: never installed");
        truth(Updater.Meta.installVerdict(pkg, 10303, mine, null, 10304, same) != null, "unreadable APK: never installed");
        truth(Updater.Meta.installVerdict(pkg, 10303, mine, pkg, 10304, none) != null, "APK signers unreadable: fails closed");
        truth(Updater.Meta.installVerdict(pkg, 10303, none, pkg, 10304, same) != null, "installed signers unreadable: fails closed");
        truth(Updater.Meta.isAllowedDownloadUrl("https://release-assets.githubusercontent.com/github-production-release-asset/1/x"),
                "GitHub's current release-asset host is allowed (where the latest/VesperHome.apk link redirects)");
    }

    /** Nuvio registers stremio:// for addon installs; it must never be misclassified as Stremio. */
    private static void nuvioDeepLinkChecks() {
        java.util.Set<String> nuvios = new java.util.HashSet<>(Arrays.asList("com.nuvio.tv.test", "com.nuvio.app", "org.example.customnuvio"));
        truth(!U.Forks.acceptStremioHandler("com.nuvio.tv.test", nuvios), "Nuvio Arc is never classified as Stremio");
        truth(!U.Forks.acceptStremioHandler("com.nuvio.app", nuvios), "Official Nuvio (com.nuvio.app) is never classified as Stremio");
        truth(!U.Forks.acceptStremioHandler("com.nuvio.tv", nuvios), "com.nuvio.tv is never classified as Stremio");
        truth(!U.Forks.acceptStremioHandler("org.example.customnuvio", nuvios), "custom nuvio:// fork is never classified as Stremio");
        truth(!U.Forks.acceptStremioHandler("com.vesper.home", nuvios), "Vesper itself is excluded");
        truth(U.Forks.acceptStremioHandler("com.stremio.one", nuvios), "Stremio is still accepted as Stremio");
        truth(U.Forks.acceptStremioHandler("org.example.stremiofork", nuvios), "non-Nuvio stremio:// fork is still accepted");
    }

    /** Updating Vesper while Home is on screen used to leave the TV on the stock Android TV home. */
    /** Service logos: trimmed to their ink, flat covers keep their colour, pictures are left alone. */
    private static void logoFitChecks() {
        int w = 40, h = 20;
        int[] clear = new int[w * h];
        paint(clear, w, 10, 6, 8, 4, 0xFFFFFFFF);
        LogoFit.Fit f = LogoFit.measure(clear, w, h);
        truth(!f.picture, "transparent logo canvas is trimmed");
        equal(9, f.x, "ink box starts one pixel before the ink");
        equal(5, f.y, "ink box top has one pixel of room");
        equal(10, f.w, "ink box width covers the ink plus a pixel each side");
        equal(6, f.h, "ink box height covers the ink plus a pixel each side");
        equal(0, f.bg, "transparent canvas keeps the glass tile");

        int[] faint = new int[w * h];
        paint(faint, w, 2, 2, 3, 3, 0x10FFFFFF); // below MIN_ALPHA: a shadow, not ink
        paint(faint, w, 20, 10, 4, 2, 0xFF000000);
        f = LogoFit.measure(faint, w, h);
        equal(19, f.x, "faint pixels are not ink");

        int[] cover = new int[w * h];
        paint(cover, w, 0, 0, w, h, 0xFF04071D);
        paint(cover, w, 15, 8, 10, 3, 0xFF26B5FF);
        f = LogoFit.measure(cover, w, h);
        truth(!f.picture, "flat cover with a wordmark is trimmed");
        equal(0xFF04071D, f.bg, "flat cover keeps its background colour");
        equal(12, f.w, "cover ink box is the wordmark");

        int[] noisy = new int[w * h];
        paint(noisy, w, 0, 0, w, h, 0xFF04071D);
        paint(noisy, w, 15, 8, 10, 3, 0xFF0A0F25); // within MIN_DIFF of the background
        truth(LogoFit.measure(noisy, w, h).picture, "a cover with nothing standing out is left alone");

        int[] photo = new int[w * h];
        paint(photo, w, 0, 0, w, h, 0xFF203040);
        paint(photo, w, w - 5, h - 5, 5, 5, 0xFFE0C080);
        truth(LogoFit.measure(photo, w, h).picture, "corners that disagree mean a picture");

        int[] busy = new int[w * h];
        paint(busy, w, 0, 0, w, h, 0xFF101010);
        paint(busy, w, 1, 1, w - 2, h - 2, 0xFFF0F0F0);
        truth(LogoFit.measure(busy, w, h).picture, "ink over most of a flat picture means a picture");

        int[] clearRgb = new int[w * h];
        clearRgb[w - 1] = 0x00FF0000; // transparent corners may carry any colour
        paint(clearRgb, w, 10, 6, 8, 4, 0xFFFFFFFF);
        truth(!LogoFit.measure(clearRgb, w, h).picture, "transparent corners with different RGB still trim");

        truth(LogoFit.measure(new int[w * h], w, h).picture, "an empty canvas is left as it is");
        truth(LogoFit.measure(new int[3], w, h).picture, "a short pixel array is left as it is");

        int boxW = 152, boxH = 74;
        int[] wide = LogoFit.size(400, 50, boxW, boxH), tall = LogoFit.size(60, 60, boxW, boxH);
        truth(wide[0] <= boxW && wide[1] <= boxH, "a wide wordmark stays inside the box");
        truth(tall[0] <= boxW && tall[1] <= boxH, "a square mark stays inside the box");
        double target = LogoFit.AREA_SHARE * boxW * boxH;
        equal(boxH, tall[1], "a square mark is as tall as the short box allows");
        int[] compact = LogoFit.size(120, 60, boxW, boxH);
        truth(Math.abs(compact[0] * compact[1] - target) / target < 0.03, "a compact mark gets the shared area");
        int[] medium = LogoFit.size(200, 60, boxW, boxH);
        truth(Math.abs(medium[0] * medium[1] - target) / target < 0.03, "a medium wordmark gets the same area");
        truth(Math.abs(medium[0] / (double) medium[1] - 200 / 60.0) < 0.05, "sizing keeps the logo's shape");
        equal(Math.round(wide[0] / (float) wide[1]), 8, "a too-wide wordmark shrinks without stretching");
        truth(wide[0] == boxW, "a too-wide wordmark fills the box width");

        equal(0xFF04071D, LogoFit.lighten(0xFF04071D, 0f), "lighten 0 keeps the colour");
        equal(0xFFFFFFFF, LogoFit.lighten(0xFF04071D, 1f), "lighten 1 is white");
        equal(0xFF808080, LogoFit.lighten(0x00000000, 128 / 255f), "lighten makes the colour opaque");
    }

    private static void paint(int[] px, int w, int x, int y, int pw, int ph, int color) {
        for (int yy = y; yy < y + ph; yy++) for (int xx = x; xx < x + pw; xx++) px[yy * w + xx] = color;
    }

    private static void homeAfterUpdateChecks() {
        final long now = 1_000_000_000L;
        truth(HomeButtonService.reopenAfterUpdate(true, now - 2_000, now), "updated 2 s ago while Home was on screen: back to Home");
        truth(!HomeButtonService.reopenAfterUpdate(false, now - 2_000, now), "updated while another app was in front: leave it there");
        truth(!HomeButtonService.reopenAfterUpdate(true, now - HomeButtonService.REOPEN_WINDOW_MS, now), "service back only after the window: not the update");
        truth(!HomeButtonService.reopenAfterUpdate(true, now - 3_600_000, now), "an old update (e.g. service restarted later) never pulls Home forward");
        truth(!HomeButtonService.reopenAfterUpdate(true, now + 5_000, now), "update time in the future (clock change) is ignored");
        truth(HomeButtonService.reopenAfterUpdate(false, now - 60_000, now - 2_000, now), "Install now from Settings a minute before the update: back to Home");
        truth(!HomeButtonService.reopenAfterUpdate(false, 0L, now - 2_000, now), "update from Downloader while another app was in front: leave it there");
        truth(!HomeButtonService.reopenAfterUpdate(false, now - 2_000 - HomeButtonService.SELF_UPDATE_WINDOW_MS, now - 2_000, now),
                "an old, cancelled Install now doesn't count for a later update");
        truth(!HomeButtonService.reopenAfterUpdate(false, now - 1_000, now - 2_000, now), "Install now after the update happened doesn't count");
        truth(!HomeButtonService.reopenAfterUpdate(false, now - 60_000, now - HomeButtonService.REOPEN_WINDOW_MS, now),
                "service back only after the window: not the update, even after Install now");
    }

    private static Nuvio.Item item(String type, long id, String title) {
        Nuvio.Item item = new Nuvio.Item();
        item.type = type;
        item.tmdbId = id;
        item.title = title;
        return item;
    }

    private static Nuvio.Item pick(String type, long id, String title) {
        Nuvio.Item item = item(type, id, title);
        item.channel = "Because you watched Test";
        return item;
    }

    private static HomeActivity state(List<Nuvio.Item> items, int index, Nuvio.Item pick, boolean used) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field singleton = unsafeClass.getDeclaredField("theUnsafe");
        singleton.setAccessible(true);
        Object unsafe = singleton.get(null);
        HomeActivity home = (HomeActivity) unsafeClass.getMethod("allocateInstance", Class.class).invoke(unsafe, HomeActivity.class);
        set(home, "trend", new ArrayList<>(items));
        set(home, "trendIdx", index);
        set(home, "becausePick", pick);
        set(home, "firstKeyDone", used);
        set(home, "trendLogos", new java.util.HashMap<String, String>()); // field initialisers don't run here
        return home;
    }

    /** Cinema Dock membership: your apps only, in your order; removing or hiding one never pulls another app in. */
    private static void dockChecks() {
        List<String> installed = Arrays.asList("nuvio", "smarttube", "tidal", "nordvpn", "netflix", "youtube", "kodi", "plex");
        List<String> seed = Arrays.asList("youtube", "netflix", "nuvio", "plex", "kodi", "tidal", "smarttube");
        equal(Arrays.asList("nuvio", "smarttube", "tidal", "nordvpn"),
                Apps.dockPkgs("nuvio,smarttube,tidal,nordvpn", null, installed, seed), "dock keeps your order");
        equal(Arrays.asList("nuvio", "tidal", "nordvpn"),
                Apps.dockPkgs("nuvio,tidal,nordvpn", null, installed, seed), "removing an app leaves a gap-free dock, no stand-in");
        equal(Arrays.asList("nuvio", "tidal"),
                Apps.dockPkgs("nuvio,smarttube,tidal", null, Arrays.asList("nuvio", "tidal", "netflix"), seed),
                "hidden or uninstalled app is not replaced by another app");
        equal(new ArrayList<String>(), Apps.dockPkgs("", null, installed, seed), "an emptied dock stays empty");
        equal(Arrays.asList("youtube", "netflix", "nuvio", "plex", "kodi", "tidal"),
                Apps.dockPkgs(null, null, installed, seed), "a never-changed dock is seeded with most-used apps, at most 6");
        equal(Arrays.asList("tidal"), Apps.dockPkgs(null, Arrays.asList("tidal"), installed, seed),
                "older pins alone are not topped up");
        equal(Arrays.asList("smarttube", "nuvio", "tidal"),
                Apps.dockPkgs("smarttube,nuvio,smarttube", Arrays.asList("tidal", "nuvio"), installed, seed),
                "duplicates dropped, pins after the order");
        equal(6, Apps.dockPkgs("nuvio,smarttube,tidal,nordvpn,netflix,youtube,kodi", null, installed, seed).size(),
                "dock never holds more than 6 apps");
    }

    /** Accessibility-list preservation and local-ADB command verification in Settings. */
    private static void settingsChecks() {
        String pkg = "com.vesper.home";
        String cls = "com.vesper.home.HomeButtonService";
        String full = pkg + "/" + cls;
        String other = "flar2.homebutton/flar2.homebutton.a.i";
        String third = "dev.vodik7.tvquickactions/.MainService";

        equal(full, SettingsActivity.addAccessibilityService(null, pkg, cls), "add a11y onto null");
        equal(full, SettingsActivity.addAccessibilityService("null", pkg, cls), "add a11y onto literal null");
        equal(other + ":" + full, SettingsActivity.addAccessibilityService(other, pkg, cls), "add a11y preserves other services");
        equal(other + ":" + third + ":" + full,
                SettingsActivity.addAccessibilityService(other + ":" + pkg + "/.HomeButtonService:" + third, pkg, cls),
                "add a11y deduplicates short form while keeping others");
        equal(other + ":" + third,
                SettingsActivity.removeAccessibilityService(other + ":" + full + ":" + third, pkg, cls),
                "remove a11y strips only Vesper");
        equal(other,
                SettingsActivity.removeAccessibilityService(pkg + "/.HomeButtonService:" + other, pkg, cls),
                "remove a11y strips short form and keeps other");
        equal("", SettingsActivity.removeAccessibilityService(full, pkg, cls), "remove sole a11y returns empty");
        truth(SettingsActivity.hasAccessibilityService(other + ":" + pkg + "/.HomeButtonService", pkg, cls),
                "hasAccessibilityService matches short form");
        truth(!SettingsActivity.hasAccessibilityService(other, pkg, cls),
                "hasAccessibilityService ignores unrelated services");

        truth(!SettingsActivity.commandSucceeded(null, null), "null adb output fails");
        truth(!SettingsActivity.commandSucceeded("SecurityException: Permission denial", null), "error text without marker fails");
        truth(!SettingsActivity.commandSucceeded("Error: unknown package\n__VESPER_OK__", null), "error text even with marker fails");
        truth(SettingsActivity.commandSucceeded("__VESPER_OK__\n", null), "clean marker succeeds when no state check");
        truth(!SettingsActivity.commandSucceeded("__VESPER_OK__\n", Boolean.FALSE), "failed state check overrides marker");
        truth(SettingsActivity.commandSucceeded("Warning: benign\n", Boolean.TRUE), "verified state check confirms success");
    }

    /** v1.1.0 checks: Fahrenheit weather, Nuvio fork recognition, PhoneSetup helpers, and QR code matrix structure. */
    private static void v11Checks() {
        equal(32, WeatherGlyph.displayTemp(0, true), "0C converts to 32F");
        equal(68, WeatherGlyph.displayTemp(20, true), "20C converts to 68F");
        equal(14, WeatherGlyph.displayTemp(-10, true), "-10C converts to 14F");
        equal("8\u00b0", WeatherGlyph.formatTemp(8, false), "Celsius formatting");
        equal("46\u00b0F", WeatherGlyph.formatTemp(8, true), "Fahrenheit formatting");

        truth(U.Forks.matches("com.nuvio.tv"), "standard Nuvio recognized");
        truth(U.Forks.matches("com.nuvio.tv.test"), "Nuvio Arc recognized");
        truth(U.Forks.matches("com.nuvio.tv.ke"), "Nuvio KE recognized");
        truth(U.Forks.matches("com.nuvio.enhanced"), "Nuvio Enhanced recognized");
        truth(U.Forks.matches("com.nuvio.one"), "arbitrary com.nuvio.* fork recognized");
        truth(!U.Forks.matches("com.netflix.ninja"), "non-Nuvio package ignored");
        equal("Nuvio KE", U.Forks.fallbackLabel("com.nuvio.tv.ke"), "Nuvio KE fallback label");
        equal("Nuvio Enhanced", U.Forks.fallbackLabel("com.nuvio.enhanced"), "Nuvio Enhanced fallback label");

        equal("Saved (\u2026cdef)", PhoneSetup.maskSecret("1234567890abcdef"), "maskSecret hides prefix");
        equal("", PhoneSetup.maskSecret("   "), "maskSecret handles blank");
        equal("com.nuvio.tv.ke", PhoneSetup.queryParam("pkg=com.nuvio.tv.ke&t=99", "pkg"), "queryParam extracts pkg");

        boolean[][] qr = QrCode.encode("http://192.168.1.50:8765/a1b2c3d4");
        equal(29, qr.length, "33-byte URL fits in QR Version 3 (29x29)");
        equal(29, qr[0].length, "QR matrix is square");
        truth(qr[0][0] && qr[3][3] && !qr[1][1], "top-left finder pattern valid");
        truth(qr[0][28] && qr[3][25] && !qr[1][27], "top-right finder pattern valid");
        truth(qr[28][0] && qr[25][3] && !qr[27][1], "bottom-left finder pattern valid");
        truth(qr[21][8], "fixed dark module present");

        // v1.1.1 checks: dual TMDB key/token support, VPN interface filtering, update version comparison
        equal(null, PhoneSetup.validateTmdbKeyFormat("a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6"), "valid 32-char TMDB v3 key accepted");
        String jwt = "eyJhbGciOiJIUzI1NiJ9.eyJhdWQiOiIxMjM0NTY3ODkwMTIzNDU2Nzg5MCJ9.sig_abc123456";
        equal(null, PhoneSetup.validateTmdbKeyFormat(jwt), "valid TMDB v4 JWT Read Access Token accepted");
        truth(PhoneSetup.validateTmdbKeyFormat("short") != null, "too-short key rejected");
        truth(PhoneSetup.validateTmdbKeyFormat("bad key with spaces 123456") != null, "key with spaces rejected");

        String[] v3Req = Http.prepareTmdbRequest("https://api.themoviedb.org/3/trending/all/week?api_key=abc123def456&language=en-US");
        equal(null, v3Req[1], "v3 key keeps query param without Bearer header");
        String[] v4Req = Http.prepareTmdbRequest("https://api.themoviedb.org/3/trending/all/week?api_key=" + jwt + "&language=en-US");
        equal("https://api.themoviedb.org/3/trending/all/week?language=en-US", v4Req[0], "v4 token stripped cleanly from query");
        equal(jwt, v4Req[1], "v4 token moved to Bearer header");
        String[] v4Only = Http.prepareTmdbRequest("https://api.themoviedb.org/3/configuration?api_key=" + jwt);
        equal("https://api.themoviedb.org/3/configuration", v4Only[0], "sole v4 api_key strips trailing question mark");

        truth(PhoneSetup.isVpnInterface("tun0"), "tun0 detected as VPN");
        truth(PhoneSetup.isVpnInterface("wg0"), "wg0 detected as VPN");
        truth(PhoneSetup.isVpnInterface("nordlynx"), "nordlynx detected as VPN");
        truth(!PhoneSetup.isVpnInterface("wlan0"), "wlan0 allowed for LAN QR");
        truth(!PhoneSetup.isVpnInterface("eth0"), "eth0 allowed for LAN QR");

        equal("1.2.0", SettingsActivity.parseReleaseVersion("{\"name\":\"Vesper Home 1.2.0\",\"tag_name\":\"latest\"}"), "parseReleaseVersion extracts version from name");
        truth(SettingsActivity.isNewerVersion("1.1.1", "1.2.0"), "1.2.0 is newer than 1.1.1");
        truth(SettingsActivity.isNewerVersion("1.1.1", "1.1.2"), "1.1.2 is newer than 1.1.1");
        truth(!SettingsActivity.isNewerVersion("1.1.1", "1.1.1"), "same version is not newer");
        truth(!SettingsActivity.isNewerVersion("1.2.0", "1.1.9"), "older version is not newer");

        // Two-panel Settings category model (v1.4.0-beta.13)
        List<SettingsActivity.Cat> catsDone = SettingsActivity.categories(false);
        List<SettingsActivity.Cat> catsSetup = SettingsActivity.categories(true);
        equal(8, catsDone.size(), "completed setup shows 8 left-rail categories");
        equal(9, catsSetup.size(), "incomplete setup prepends Setup checklist category");
        equal("setup", catsSetup.get(0).id, "Setup checklist leads rail when setup incomplete");
        equal("look", catsDone.get(0).id, "Look & theme leads rail once setup is complete");
        equal("backup", catsDone.get(catsDone.size() - 1).id, "Backup & updates sits at bottom of rail");
        truth(catsDone.get(0).personal && catsDone.get(1).personal, "Look & Spotlight are personal categories");
        for (int i = 2; i < catsDone.size(); i++) truth(!catsDone.get(i).personal, "remaining categories are TV-wide: " + catsDone.get(i).id);
        equal("setup", SettingsActivity.initialCategory(true, null, 4), "explicit checklist extra opens setup");
        equal("setup", SettingsActivity.initialCategory(false, null, 2), "incomplete setup opens setup");
        equal("profiles", SettingsActivity.initialCategory(false, "profiles", 4), "profiles extra opens profiles");
        equal("profiles", SettingsActivity.initialCategory(false, "add_profile", 4), "add_profile extra opens profiles");
        equal("look", SettingsActivity.initialCategory(false, null, 4), "normal entry opens Look & theme");
        equal("look", SettingsActivity.initialCategory(false, null, 3), "one setup step left doesn't open the checklist every time");
        equal("setup", SettingsActivity.initialCategory(false, null, 0), "a brand-new TV opens the checklist");
        truth(SettingsActivity.isPeekCategory("look"), "Look & theme enables Live Theme Peek");
        truth(!SettingsActivity.isPeekCategory("device"), "non-Look categories keep centered glass sheet");
        equal("Personal to Sam", SettingsActivity.scopeBadgeText("look", true, "Sam"), "personal category badge names active profile");
        equal("Personal to Sam", SettingsActivity.scopeBadgeText("spotlight", true, "Sam"), "spotlight badge names active profile");
        equal("Shared on this TV", SettingsActivity.scopeBadgeText("layout", true, "Sam"), "shared category badge marks TV-wide");
        equal("", SettingsActivity.scopeBadgeText("profiles", true, "Sam"), "Profiles category hides scope badge");
        equal("", SettingsActivity.scopeBadgeText("look", false, "Sam"), "solo TV hides scope badges");
        truth(SettingsActivity.detailSubtitleText("look", true, "Sam").contains("Sam"), "personal subtitle mentions active profile");
        truth(SettingsActivity.detailSubtitleText("device", true, "Sam").startsWith("Applies to every profile"), "shared subtitle explains TV-wide scope");
    }

    private static void v112Checks() throws Exception {
        // 1. PhoneSetup head parsing & non-blocking pool
        PhoneSetup.Head getHead = PhoneSetup.readHead(new java.io.ByteArrayInputStream(
                "GET /abcd1234/apps HTTP/1.1\r\nHost: 10.0.0.11:8765\r\nBadHeaderNoColon\r\n\r\n".getBytes("UTF-8")));
        truth(getHead != null, "valid GET head parsed");
        equal("GET", getHead.method, "GET method parsed");
        equal("/abcd1234/apps", getHead.target, "GET target parsed");
        equal(0, getHead.contentLen, "GET has zero content length");
        truth(!getHead.tooLarge, "GET not marked tooLarge");

        PhoneSetup.Head postHead = PhoneSetup.readHead(new java.io.ByteArrayInputStream(
                "POST /abcd1234/config HTTP/1.1\r\nContent-Length: 42\r\n\r\n".getBytes("UTF-8")));
        truth(postHead != null && "POST".equals(postHead.method) && postHead.contentLen == 42 && !postHead.tooLarge,
                "POST Content-Length parsed cleanly");

        PhoneSetup.Head bigHead = PhoneSetup.readHead(new java.io.ByteArrayInputStream(
                "POST /abcd1234/icon HTTP/1.1\r\nContent-Length: 6000000\r\n\r\n".getBytes("UTF-8")));
        truth(bigHead != null && bigHead.tooLarge, "oversize Content-Length flagged as 413");

        equal(null, PhoneSetup.readHead(new java.io.ByteArrayInputStream(new byte[0])), "empty stream returns null head");
        equal(null, PhoneSetup.readHead(new java.io.ByteArrayInputStream(new byte[] {0x16, 0x03, 0x01, 0x00, 0x05})),
                "TLS ClientHello fails fast");

        // Pool concurrency test: 6 idle sockets must not block a 7th real GET
        java.util.concurrent.ThreadPoolExecutor pool = PhoneSetup.newConnPool("test-phone-conn");
        java.net.ServerSocket ss = new java.net.ServerSocket(0, 16, java.net.InetAddress.getLoopbackAddress());
        final java.util.concurrent.atomic.AtomicInteger timedOut = new java.util.concurrent.atomic.AtomicInteger();
        Thread acceptThread = new Thread(() -> {
            while (!ss.isClosed()) {
                try {
                    final java.net.Socket s = ss.accept();
                    pool.execute(() -> {
                        try (java.net.Socket sock = s) {
                            sock.setSoTimeout(350);
                            PhoneSetup.Head h = PhoneSetup.readHead(sock.getInputStream());
                            if (h != null && "GET".equals(h.method)) {
                                sock.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK".getBytes("US-ASCII"));
                                sock.getOutputStream().flush();
                            }
                        } catch (java.net.SocketTimeoutException ste) {
                            timedOut.incrementAndGet();
                        } catch (Throwable ignored) {}
                    });
                } catch (Throwable closed) {
                    break;
                }
            }
        });
        acceptThread.setDaemon(true);
        acceptThread.start();
        List<java.net.Socket> idles = new ArrayList<>();
        try {
            int port = ss.getLocalPort();
            for (int i = 0; i < 6; i++) idles.add(new java.net.Socket("127.0.0.1", port));
            long t0 = System.currentTimeMillis();
            try (java.net.Socket real = new java.net.Socket("127.0.0.1", port)) {
                real.setSoTimeout(1000);
                real.getOutputStream().write("GET /ping HTTP/1.1\r\n\r\n".getBytes("US-ASCII"));
                real.getOutputStream().flush();
                byte[] buf = new byte[64];
                int n = real.getInputStream().read(buf);
                String resp = new String(buf, 0, Math.max(0, n), "US-ASCII");
                truth(resp.contains("200 OK"), "real GET succeeds immediately despite 6 idle sockets");
            }
            truth(System.currentTimeMillis() - t0 < 1000L, "real GET completed under 1s");
            Thread.sleep(500);
            equal(6, timedOut.get(), "all 6 idle sockets closed by read timeout");
        } finally {
            for (java.net.Socket s : idles) try { s.close(); } catch (Throwable ignored) {}
            try { ss.close(); } catch (Throwable ignored) {}
            pool.shutdownNow();
        }

        // 2. Weather parsing, validation, retries, provider order
        Weather.Location ipapi = Weather.parseIpLocation("https://ipapi.co/json/",
                "{\"city\":\"Ghent\",\"latitude\":51.0543,\"longitude\":3.7174}");
        truth(ipapi != null && "Ghent".equals(ipapi.city) && Math.abs(ipapi.lat - 51.0543) < 1e-4, "ipapi.co parsed");

        Weather.Location geojs = Weather.parseIpLocation("https://get.geojs.io/v1/ip/geo.json",
                "{\"city\":\"Austin\",\"latitude\":\"30.2672\",\"longitude\":\"-97.7431\"}");
        truth(geojs != null && "Austin".equals(geojs.city) && Math.abs(geojs.lon + 97.7431) < 1e-4, "geojs string coords parsed");

        Weather.Location ipwhoOk = Weather.parseIpLocation("https://ipwho.is/",
                "{\"success\":true,\"city\":\"London\",\"latitude\":51.5072,\"longitude\":-0.1276}");
        truth(ipwhoOk != null && "London".equals(ipwhoOk.city), "ipwho.is success:true parsed");
        equal("", ipwhoOk.cc, "no country in the reply: empty country code");
        equal("BE", Weather.parseIpLocation("https://ipwho.is/", "{\"success\":true,\"city\":\"Bekkevoort\",\"country\":\"Belgium\","
                + "\"country_code\":\"BE\",\"latitude\":50.94,\"longitude\":5.12}").cc, "ipwho.is country_code read");
        equal("BE", Weather.parseIpLocation("https://ipapi.co/json/", "{\"city\":\"Ghent\",\"country\":\"BE\","
                + "\"country_name\":\"Belgium\",\"latitude\":51.05,\"longitude\":3.72}").cc, "ipapi.co two-letter country read");
        equal("NL", Weather.parseIpLocation("https://get.geojs.io/v1/ip/geo.json", "{\"city\":\"Utrecht\",\"country\":\"Netherlands\","
                + "\"country_code\":\"nl\",\"latitude\":\"52.09\",\"longitude\":\"5.12\"}").cc, "geojs country_code uppercased");
        equal("", Weather.parseIpLocation("https://get.geojs.io/v1/ip/geo.json", "{\"city\":\"X\",\"country\":\"Netherlands\","
                + "\"latitude\":\"52.09\",\"longitude\":\"5.12\"}").cc, "a country name alone isn't taken as a code");
        equal("BE", Weather.parseGeocoding("{\"results\":[{\"name\":\"Leuven\",\"country\":\"Belgium\",\"country_code\":\"BE\","
                + "\"latitude\":50.88,\"longitude\":4.70}]}").get(0).cc, "city search keeps the country code");
        equal(null, Weather.parseIpLocation("https://ipwho.is/",
                "{\"success\":false,\"message\":\"limit\",\"latitude\":51.5,\"longitude\":-0.1}"), "ipwho.is success:false rejected");

        truth(!Weather.validCoords(Double.NaN, 3.7), "NaN lat rejected");
        truth(!Weather.validCoords(0.0, 0.0), "(0,0) rejected");
        truth(!Weather.validCoords(91.0, 0.0), "lat > 90 rejected");
        truth(!Weather.validCoords(50.0, -181.0), "lon < -180 rejected");
        truth(Weather.validCoords(51.05, 3.72), "valid coords accepted");

        List<Weather.GeoMatch> geos = Weather.parseGeocoding(
                "{\"results\":[{\"name\":\"Paris\",\"admin1\":\"\\u00cele-de-France\",\"country\":\"France\",\"latitude\":48.8566,\"longitude\":2.3522},"
                        + "{\"name\":\"Singapore\",\"country\":\"Singapore\",\"latitude\":1.3521,\"longitude\":103.8198}]}");
        equal(2, geos.size(), "geocoding parses multiple results");
        equal("Paris, \u00cele-de-France, France", geos.get(0).label(), "geocoding label decodes unicode admin1");
        equal("Singapore, Singapore", geos.get(1).label(), "geocoding label omits missing admin1");

        equal(2 * 60_000L, Weather.retryDelayMs(1), "1st failure retries in 2 min");
        equal(5 * 60_000L, Weather.retryDelayMs(2), "2nd failure retries in 5 min");
        equal(20 * 60_000L, Weather.retryDelayMs(3), "3rd+ failure retries in 20 min");
        equal(0, Weather.providerPlan(true).size(), "manual city skips all IP providers");
        equal(3, Weather.providerPlan(false).size(), "auto mode plans 3 IP providers");

        // 3. Spotlight batching, dedupe, seeded shuffle, previous-batch deprioritization
        int utcPlus2 = 2 * 3600_000;
        long beforeMidnight = 1_700_000_000_000L - ((1_700_000_000_000L + utcPlus2) % 86_400_000L) - 60_000L;
        long afterMidnight = beforeMidnight + 120_000L;
        truth(Streaming.Spot.batch(beforeMidnight, utcPlus2, 1440) + 1 == Streaming.Spot.batch(afterMidnight, utcPlus2, 1440),
                "Daily batch flips at local midnight");
        long before06 = beforeMidnight + 60_000L + 6 * 3600_000L - 60_000L;
        long after06 = before06 + 120_000L;
        truth(Streaming.Spot.batch(before06, utcPlus2, 360) + 1 == Streaming.Spot.batch(after06, utcPlus2, 360),
                "6-hour batch flips at local 06:00");
        truth(Streaming.Spot.batch(afterMidnight, 0, 1440) != Streaming.Spot.batch(afterMidnight, utcPlus2, 1440),
                "timezone offset affects batch boundary");

        List<Nuvio.Item> poolItems = new ArrayList<>();
        for (int i = 1; i <= 30; i++) poolItems.add(item("movie", i, "Movie " + i));
        List<Nuvio.Item> dupes = new ArrayList<>(poolItems.subList(0, 5));
        dupes.add(item("movie", 1, "Movie 1 dup"));
        dupes.add(item("series", 1, "Series 1"));
        equal(6, Streaming.Spot.dedupe(dupes).size(), "dedupeSpotItems removes same-type dup but keeps different-type ID");

        java.util.Set<String> noPrev = new java.util.HashSet<>();
        List<Nuvio.Item> b1a = Streaming.Spot.shuffle(poolItems, 100L * 1_000_003L, noPrev);
        List<Nuvio.Item> b1b = Streaming.Spot.shuffle(poolItems, 100L * 1_000_003L, noPrev);
        equal(Streaming.Spot.joinKeys(b1a, 12), Streaming.Spot.joinKeys(b1b, 12), "same batch seed gives identical order");

        java.util.Set<String> prev12 = Streaming.Spot.parseKeys(Streaming.Spot.joinKeys(b1a, 12));
        List<Nuvio.Item> b2 = Streaming.Spot.shuffle(poolItems, 101L * 1_000_003L, prev12);
        truth(!Streaming.Spot.itemKey(b1a.get(0)).equals(Streaming.Spot.itemKey(b2.get(0))), "next batch opens with a different title");
        for (int i = 0; i < 18; i++) {
            truth(!prev12.contains(Streaming.Spot.itemKey(b2.get(i))), "fresh title precedes previous-batch titles at index " + i);
        }
        for (int i = 18; i < 30; i++) {
            truth(prev12.contains(Streaming.Spot.itemKey(b2.get(i))), "previous-batch title moved to back at index " + i);
        }

        // 4. v1.1.3 PhoneSetup input normalization
        equal("a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6",
                PhoneSetup.cleanTmdbKey("  a1b2c3d4 e5f6a7b8\nc9d0e1f2\ta3b4c5d6 "), "cleanTmdbKey strips accidental whitespace");
        equal(null, PhoneSetup.validateTmdbKeyFormat(PhoneSetup.cleanTmdbKey("a1b2c3d4 e5f6a7b8 c9d0e1f2 a3b4c5d6")),
                "cleaned key with spaces passes format validation");
        equal("", PhoneSetup.normalizeLiveTvUrl("   "), "blank Live TV URL stays blank");
        equal("https://tv.example.workers.dev", PhoneSetup.normalizeLiveTvUrl("tv.example.workers.dev/"),
                "Live TV URL without scheme gets https:// and trailing slash trimmed");
        equal("https://tv.example.workers.dev", PhoneSetup.normalizeLiveTvUrl("https://tv.example.workers.dev///"),
                "Live TV https URL trims trailing slashes");
        equal(null, PhoneSetup.normalizeLiveTvUrl("http://tv.example.workers.dev"), "plain http:// rejected");
        equal(null, PhoneSetup.normalizeLiveTvUrl("not a url"), "non-URL with spaces rejected");
        equal("Cleared Live TV URL", PhoneSetup.formatChangeSummary(new ArrayList<>(), Arrays.asList("Live TV URL")),
                "cleared-only summary avoids awkward Saved ... cleared");
        equal("Saved TMDB key; cleared NextDNS ID",
                PhoneSetup.formatChangeSummary(Arrays.asList("TMDB key"), Arrays.asList("NextDNS ID")),
                "mixed save+clear summary reads cleanly");
    }

    private static void v12Checks() {
        // 1. TMDB Content language & Region resolution
        equal("fr-FR", Streaming.LocaleCfg.resolveLanguage("fr-FR", "en", "US"), "explicit content language wins");
        equal("pt-BR", Streaming.LocaleCfg.resolveLanguage("", "pt", "BR"), "auto Portuguese Brazil keeps pt-BR");
        equal("pt-PT", Streaming.LocaleCfg.resolveLanguage("", "pt", "PT"), "auto Portuguese Portugal keeps pt-PT");
        equal("nl-NL", Streaming.LocaleCfg.resolveLanguage("", "nl", "BE"), "auto Dutch Belgium maps to canonical nl-NL");
        equal("de-DE", Streaming.LocaleCfg.resolveLanguage("", "de", "AT"), "auto German Austria maps to canonical de-DE");
        equal("fr-FR", Streaming.LocaleCfg.resolveLanguage("", "fr", "BE"), "auto French Belgium maps to canonical fr-FR");
        equal("es-MX", Streaming.LocaleCfg.resolveLanguage("", "es", "AR"), "auto Spanish LATAM maps to es-MX");
        equal("es-ES", Streaming.LocaleCfg.resolveLanguage("", "es", "ES"), "auto Spanish Spain maps to es-ES");
        equal("en-US", Streaming.LocaleCfg.resolveLanguage("", "en", "GB"), "auto English maps to canonical en-US");
        equal("en-US", Streaming.LocaleCfg.resolveLanguage("", "", ""), "empty locale falls back to en-US");
        equal("English", Streaming.LocaleCfg.languageDisplayName("en-US"), "languageDisplayName prints human label");
        equal("Nederlands", Streaming.LocaleCfg.languageDisplayName("nl-NL"), "languageDisplayName prints Dutch label");
        equal("BE", Streaming.LocaleCfg.resolveRegion("be", "US"), "explicit region uppercases cleanly");
        equal("NL", Streaming.LocaleCfg.resolveRegion("", "nl"), "auto region uses device country");
        equal("US", Streaming.LocaleCfg.resolveRegion("", ""), "empty region falls back to US");
        equal("BE", Streaming.LocaleCfg.resolveRegion("", "BE", "US"), "auto region prefers the TV's location over its language (beta.11 QA)");
        equal("FR", Streaming.LocaleCfg.resolveRegion("fr", "BE", "US"), "a picked region beats the location");
        equal("US", Streaming.LocaleCfg.resolveRegion("", "", "US"), "no location yet: the TV's language country");
        equal("DE", Streaming.LocaleCfg.resolveRegion("", "xx1", "de"), "a bad location code is ignored");
        equal("fr,en,null", Streaming.LocaleCfg.logoLanguages("fr-FR"), "non-English logo languages include English fallback");
        equal("en,null", Streaming.LocaleCfg.logoLanguages("en-US"), "English logo languages stay compact");
        truth(Streaming.LocaleCfg.isEnglish("en-GB"), "en-GB treated as English");
        truth(!Streaming.LocaleCfg.isEnglish("pt-BR"), "pt-BR triggers English synopsis fallback when needed");

        // 2. Stremio player detection & deep-link URI builder
        truth(U.Forks.isStremio("com.stremio.one"), "com.stremio.one detected as Stremio");
        truth(!U.Forks.isStremio("com.nuvio.tv"), "Nuvio is not Stremio");
        equal("Stremio", U.Forks.fallbackLabel("com.stremio.one"), "Stremio fallback label");
        equal("stremio:///detail/movie/tt0133093", Streaming.LocaleCfg.stremioUri("movie", "tt0133093"), "Stremio movie deep link");
        equal("stremio:///detail/series/tt0944947", Streaming.LocaleCfg.stremioUri("series", "tt0944947"), "Stremio series deep link");
        equal(null, Streaming.LocaleCfg.stremioUri("movie", "tmdb:603"), "non-IMDb id returns null Stremio URI");

        // 3. Cross-language Continue Watching title matching (origTitle fallback)
        Nuvio.Item localized = item("series", 136315, "L'Ours");
        localized.origTitle = "The Bear";
        Nuvio.Item englishCw = item("series", 0, "The Bear");
        truth(HomeActivity.sameContinueTitle(localized, englishCw), "localized TMDB item matches English CW via origTitle");
        Nuvio.Item wrongType = item("movie", 0, "The Bear");
        truth(!HomeActivity.sameContinueTitle(localized, wrongType), "origTitle match still respects movie/series namespace");

        // 4. Hide from Continue watching (with auto-reappear on newer engagement)
        Nuvio.Item bear = item("series", 0, "The Bear");
        bear.matchId = 136315;
        bear.engaged = 1_000_000L;
        Nuvio.Item dune = item("movie", 693134, "Dune: Part Two");
        dune.engaged = 1_000_000L;
        java.util.Map<String, Long> hidden = new java.util.LinkedHashMap<>();
        hidden.put(HomeActivity.cwHideKey(bear), 1_000_000L);
        String serialized = HomeActivity.formatHiddenCw(hidden);
        java.util.Map<String, Long> reloaded = HomeActivity.parseHiddenCw(serialized);
        truth(HomeActivity.isCwHidden(bear, reloaded), "hidden CW item stays hidden at same engagement");
        truth(!HomeActivity.isCwHidden(dune, reloaded), "unhidden CW item remains visible");
        List<Nuvio.Item> cwList = new ArrayList<>(Arrays.asList(bear, dune));
        HomeActivity.filterHiddenCw(cwList, reloaded);
        equal(1, cwList.size(), "filterHiddenCw removes hidden item");
        equal(dune, cwList.get(0), "remaining CW item preserved");
        bear.engaged = 2_000_000L;
        truth(!HomeActivity.isCwHidden(bear, reloaded), "re-watching hidden item later makes it reappear automatically");
    }

    private static void v13Checks() {
        // Part A: Nuvio.Resume labels & routing rules
        equal("Continue watching", Nuvio.Resume.label(Nuvio.Resume.CONTINUE, 0, "Wholphin"), "CONTINUE type label");
        equal("Play next episode", Nuvio.Resume.label(Nuvio.Resume.NEXT, 0, "Wholphin"), "NEXT type with position 0");
        equal("Watch new episode", Nuvio.Resume.label(Nuvio.Resume.NEW, 0, "Wholphin"), "NEW type label");
        equal("Open in Wholphin", Nuvio.Resume.label(Nuvio.Resume.WATCHLIST, 0, "Wholphin"), "WATCHLIST uses app name");
        equal("Continue watching", Nuvio.Resume.label(-1, 60_000L, "Wholphin"), "unknown type with progress says Continue watching");

        truth(Nuvio.Resume.useOwnLink(true, 0, "wholphin://play/123"), "watchNext with link uses own link even at pos 0");
        truth(Nuvio.Resume.useOwnLink(false, 120_000L, "nuvio://play/1"), "positive progress with link uses own link");
        truth(!Nuvio.Resume.useOwnLink(true, 120_000L, ""), "empty intentUri cannot use own link");
        truth(!Nuvio.Resume.useOwnLink(false, 0, "https://example.com"), "plain TMDB item does not use own link");

        truth(Nuvio.Resume.mayUsePlayerLink(null, false, false), "null pkg may use player link");
        truth(Nuvio.Resume.mayUsePlayerLink("com.nuvio.tv.test", true, false), "Nuvio pkg may use player link");
        truth(Nuvio.Resume.mayUsePlayerLink("com.stremio.one", false, true), "Stremio pkg may use player link");
        truth(!Nuvio.Resume.mayUsePlayerLink("org.jellyfin.androidtv", false, false), "Jellyfin pkg never hijacked to Nuvio");
        truth(!Nuvio.Resume.mayUsePlayerLink("com.github.damontecres.wholphin", false, false), "Wholphin pkg never hijacked to Nuvio");
        truth(!Nuvio.Resume.mayUsePlayerLink("com.google.android.youtube.tv", false, false), "YouTube pkg never hijacked to Nuvio");

        // Part B: ForYou.Rank scoring, filtering, diversity, hidden storage, signature
        List<ForYou.Seed> seeds = Arrays.asList(
                new ForYou.Seed("series", 95396, "Severance", true, false),
                new ForYou.Seed("series", 136315, "The Bear", false, false));

        // 2 seeds at rank 5 outrank 1 seed at rank 0 (equal votes)
        ForYou.Cand agreed = fyCand("series", 1, "Agreed Show", "Agreed Show", 7.8, 300, "2023-05-01", new int[] {18});
        agreed.seedIdx.add(0); agreed.seedRank.add(5);
        agreed.seedIdx.add(1); agreed.seedRank.add(5);
        ForYou.Cand singleTop = fyCand("series", 2, "Single Top", "Single Top", 7.8, 300, "2023-05-01", new int[] {18});
        singleTop.seedIdx.add(0); singleTop.seedRank.add(0);

        // Liked seed outweighs watched seed at same rank
        ForYou.Cand fromLiked = fyCand("series", 3, "From Liked", "From Liked", 7.5, 200, "2022-01-01", new int[] {18});
        fromLiked.seedIdx.add(0); fromLiked.seedRank.add(2);
        ForYou.Cand fromWatched = fyCand("series", 4, "From Watched", "From Watched", 7.5, 200, "2022-01-01", new int[] {18});
        fromWatched.seedIdx.add(1); fromWatched.seedRank.add(2);

        // Filtered-out candidates
        ForYou.Cand lowVotes = fyCand("movie", 10, "Low Votes", "Low Votes", 8.5, 20, "2024-01-01", new int[] {18});
        lowVotes.seedIdx.add(0); lowVotes.seedRank.add(0);
        ForYou.Cand lowScore = fyCand("movie", 11, "Low Score", "Low Score", 5.5, 500, "2024-01-01", new int[] {18});
        lowScore.seedIdx.add(0); lowScore.seedRank.add(0);
        ForYou.Cand future = fyCand("movie", 12, "Future Film", "Future Film", 8.0, 500, "2027-06-01", new int[] {18});
        future.seedIdx.add(0); future.seedRank.add(0);
        ForYou.Cand noArt = fyCand("movie", 13, "No Art", "No Art", 8.0, 500, "2024-01-01", new int[] {18});
        noArt.poster = ""; noArt.seedIdx.add(0); noArt.seedRank.add(0);
        ForYou.Cand kidsCand = fyCand("movie", 14, "Kids Movie", "Kids Movie", 8.0, 500, "2024-01-01", new int[] {16, 10751});
        kidsCand.seedIdx.add(0); kidsCand.seedRank.add(0);
        ForYou.Cand localizedDup = fyCand("series", 15, "L'Ours", "The Bear", 8.2, 500, "2024-01-01", new int[] {18});
        localizedDup.seedIdx.add(0); localizedDup.seedRank.add(0);
        ForYou.Cand hiddenCand = fyCand("movie", 16, "Hidden Film", "Hidden Film", 8.2, 500, "2024-01-01", new int[] {18});
        hiddenCand.seedIdx.add(0); hiddenCand.seedRank.add(0);

        java.util.Set<String> exKeys = new java.util.HashSet<>(Arrays.asList("movie:16"));
        java.util.Set<String> exTitles = new java.util.HashSet<>(Arrays.asList("the bear"));
        List<ForYou.Cand> ranked = ForYou.Rank.select(seeds,
                Arrays.asList(singleTop, agreed, fromWatched, fromLiked, lowVotes, lowScore, future, noArt, kidsCand, localizedDup, hiddenCand),
                exKeys, exTitles, 20000L, "2026-12-07", 2026);

        equal(4, ranked.size(), "filters drop low votes, low score, future, no art, kids, origTitle dup, hidden");
        equal("series:1", ranked.get(0).key, "2-seed consensus outranks single rank-0 candidate");
        truth(ranked.indexOf(fromLiked) < ranked.indexOf(fromWatched), "liked seed outranks watched seed at equal rank");
        equal("Because you liked Severance", fromLiked.reason, "liked seed reason uses 'Because you liked'");
        equal("Because you watched The Bear", fromWatched.reason, "watched seed reason uses 'Because you watched'");

        // Kids filter allowed when >= half of seeds are kids
        List<ForYou.Seed> kidsSeeds = Arrays.asList(
                new ForYou.Seed("movie", 100, "Toy Story", true, true),
                new ForYou.Seed("movie", 101, "Inside Out", true, true),
                new ForYou.Seed("movie", 102, "Dune", true, false));
        List<ForYou.Cand> kidsOk = ForYou.Rank.select(kidsSeeds, Arrays.asList(kidsCand),
                new java.util.HashSet<>(), new java.util.HashSet<>(), 20000L, "2026-12-07", 2026);
        equal(1, kidsOk.size(), "kids candidate allowed when majority of seeds are kids");

        // Diversity cap: max 3 per seed before overflow
        List<ForYou.Cand> divCands = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            ForYou.Cand c = fyCand("movie", 200 + i, "S0-" + i, "S0-" + i, 8.5 - i * 0.1, 400, "2024-01-01", new int[] {18});
            c.seedIdx.add(0); c.seedRank.add(i);
            divCands.add(c);
        }
        ForYou.Cand s1 = fyCand("movie", 300, "S1-0", "S1-0", 7.0, 200, "2020-01-01", new int[] {18});
        s1.seedIdx.add(1); s1.seedRank.add(8);
        divCands.add(s1);
        List<ForYou.Cand> divRanked = ForYou.Rank.select(seeds, divCands,
                new java.util.HashSet<>(), new java.util.HashSet<>(), 20000L, "2026-12-07", 2026);
        equal("movie:300", divRanked.get(3).key, "diversity caps 3 per seed before 4th from same seed");

        // Jitter deterministic within day, changes across days, bounded [0, 0.08)
        double j1 = ForYou.Rank.dailyJitter("movie:603", 20000L);
        double j2 = ForYou.Rank.dailyJitter("movie:603", 20000L);
        double j3 = ForYou.Rank.dailyJitter("movie:603", 20001L);
        truth(j1 == j2 && j1 >= 0.0 && j1 < 0.08, "daily jitter stable within day and < 0.08");
        truth(j1 != j3, "daily jitter shifts on next day");

        // Signature sensitivity
        String sig1 = ForYou.Rank.signature(seeds, "en-US", "", 20000L);
        truth(!sig1.equals(ForYou.Rank.signature(seeds, "fr-FR", "", 20000L)), "signature changes with language");
        truth(!sig1.equals(ForYou.Rank.signature(seeds, "en-US", "movie:16=100|Hidden", 20000L)), "signature changes with hidden list");
        truth(!sig1.equals(ForYou.Rank.signature(seeds, "en-US", "", 20001L)), "signature changes with dayIndex");

        // Hidden storage round-trip preserves title for future Gemini negative examples
        java.util.Map<String, ForYou.HiddenEntry> hm = new java.util.LinkedHashMap<>();
        hm.put("series:99", new ForYou.HiddenEntry("series:99", 55555L, "Emily in Paris"));
        java.util.Map<String, ForYou.HiddenEntry> hm2 = ForYou.Rank.parseHidden(ForYou.Rank.formatHidden(hm));
        truth(hm2.containsKey("series:99") && "Emily in Paris".equals(hm2.get("series:99").title) && hm2.get("series:99").at == 55555L,
                "ForYou hidden entry round-trips timestamp and title");

        // Profile-identity guard prevents queued profile-A recommendations from writing into profile-B
        truth(ForYou.sameProfile(3, "p1", 3, "p1"), "matching profile rev and id passes");
        truth(!ForYou.sameProfile(3, "p1", 4, "p2"), "profile switch rev + id mismatch rejected");
        truth(!ForYou.sameProfile(3, "p1", 4, "p1"), "same id after backup restore rev bump rejected");
        truth(!ForYou.sameProfile(3, "p1", 3, "p2"), "different profile id at same rev rejected");
        truth(ForYou.sameProfile(0, "", 0, "p1"), "empty expected id still checks rev");
        truth(!ForYou.sameProfile(0, "", 1, "p1"), "empty expected id rejects rev mismatch");
    }

    /** "My playlist": M3U parsing, the compact cache, XMLTV matching/windowing and the guide cache (no device). */
    private static void playlistChecks() throws Exception {
        String m3u = "﻿#EXTM3U x-tvg-url=\"https://guide.example/epg.xml.gz,https://other.example/e.xml\"\r\n"
                + "#EXTINF:-1 tvg-id=\"One.be@SD\" tvg-name=\"One\" tvg-logo=\"https://logo.example/one.png\" group-title=\"News, Weather\",One (1080p)\r\n"
                + "#EXTVLCOPT:http-user-agent=TestAgent/1.0\r\n"
                + "#EXTVLCOPT:http-referrer=https://ref.example/\r\n"
                + "https://cdn.example/one/master.m3u8\r\n"
                + "#EXTINF:-1 tvg-id=\"One.be@SD\" tvg-name=\"One\" group-title=\"News, Weather\",One (1080p)\r\n"
                + "https://backup.example/one.m3u8\r\n"
                + "\r\n"
                + "#EXTINF:0,Second Channel\r\n"
                + "#EXTGRP:Sports\r\n"
                + "http://iptv.example:8080/live/u/p/2.ts|User-Agent=Pipe%20Agent&Referer=https%3A%2F%2Fp.example%2F&Origin=https%3A%2F%2Fo.example\r\n"
                + "#EXTINF:-1 tvg-id=\"\" group-title='Kids' tvg-logo=\"\" http-user-agent=\"AttrAgent\",Cartoons\r\n"
                + "https://cdn.example/kids.m3u8\r\n"
                + "#EXTINF:-1 group-title=\"Films\",Some Film (2020)\r\n"
                + "http://iptv.example:8080/movie/u/p/99.mkv\r\n"
                + "#EXTINF:-1 group-title=\"Series\",Some Show S01E01\r\n"
                + "http://iptv.example:8080/series/u/p/100.mkv\r\n"
                + "#EXTINF:-1 tvg-id=\"Other.uk\",One (1080p)\r\n"
                + "https://cdn.example/other-one.m3u8\r\n"
                + "#EXTINF:-1,Multicast\r\n"
                + "udp://239.0.0.1:1234\r\n"
                + "https://cdn.example/bare.m3u8\r\n";
        PlaylistParser.Result r = PlaylistParser.parseM3u(reader(m3u));
        equal("https://guide.example/epg.xml.gz", r.tvgUrl, "x-tvg-url header gives the first guide link");
        equal(5, r.channels.size(), "live channels kept, duplicates merged");
        equal(2, r.skippedVod, "films and series left out");
        equal(1, r.skippedOther, "unplayable scheme left out");
        truth(!r.notPlaylist && !r.hlsStream && !r.truncated, "a normal list isn't flagged");
        PlaylistParser.Entry one = r.channels.get(0);
        equal("One (1080p)", one.id, "first channel id is its name");
        equal("One.be@SD", one.tvgId, "tvg-id read");
        equal("One", one.tvgName, "tvg-name read");
        equal("https://logo.example/one.png", one.logo, "tvg-logo read");
        equal("News, Weather", one.group, "quoted comma stays inside group-title");
        equal(2, one.streams.size(), "same channel twice becomes two links");
        equal("TestAgent/1.0", one.streams.get(0).ua, "#EXTVLCOPT user agent");
        equal("https://ref.example/", one.streams.get(0).ref, "#EXTVLCOPT referrer");
        equal(null, one.streams.get(1).ua, "options don't leak into the next entry");
        PlaylistParser.Entry second = r.channels.get(1);
        equal("Sports", second.group, "#EXTGRP is the group when group-title is missing");
        equal("http://iptv.example:8080/live/u/p/2.ts", second.streams.get(0).url, "pipe headers are cut off the link");
        equal("Pipe Agent", second.streams.get(0).ua, "pipe User-Agent decoded");
        equal("https://p.example/", second.streams.get(0).ref, "pipe Referer decoded");
        equal("https://o.example", second.streams.get(0).extra.get("Origin"), "other pipe headers kept");
        PlaylistParser.Entry kids = r.channels.get(2);
        equal("Kids", kids.group, "single-quoted attribute");
        equal(null, kids.logo, "empty logo is no logo");
        equal("AttrAgent", kids.streams.get(0).ua, "http-user-agent attribute");
        equal("One (1080p) #2", r.channels.get(3).id, "same name, different tvg-id stays a separate channel");
        equal("Channel 5", r.channels.get(4).name, "a bare link gets a name");
        equal(Arrays.asList("g:General", "g:Music"), Arrays.asList(GuideActivity.groupCats("General;Music; ;Music")), "iptv-org style groups split into categories");
        equal(Arrays.asList(GuideActivity.OTHER), Arrays.asList(GuideActivity.groupCats("")), "no group counts as Other");
        equal(Arrays.asList(GuideActivity.OTHER, "g:News"), Arrays.asList(GuideActivity.groupCats("Undefined;News;other")), "Undefined and Other are one Other group");
        equal("OB", GuideActivity.monogram("Omroep Brabant"), "monogram from two words");
        equal("CA", GuideActivity.monogram("Cartoons"), "monogram from one word");
        equal("N3", GuideActivity.monogram("NPO 3 HD"), "monogram keeps digits");
        equal("L1 TV", GuideActivity.clean("L1 TV (720p) [Not 24/7]"), "playlist names lose iptv-org tags whatever their case");
        equal("NPO 1 HD", GuideActivity.clean("NPO 1 HD (720p) [Geo-blocked]"), "geo-blocked tag is dropped");

        // compact cache round trip
        java.io.StringWriter sw = new java.io.StringWriter();
        PlaylistParser.writeM3u(r, sw);
        PlaylistParser.Result back = PlaylistParser.parseM3u(reader(sw.toString()));
        equal(r.tvgUrl, back.tvgUrl, "cache keeps the guide link");
        equal(r.channels.size(), back.channels.size(), "cache keeps every channel");
        for (int i = 0; i < r.channels.size(); i++) {
            PlaylistParser.Entry a = r.channels.get(i), b = back.channels.get(i);
            equal(a.id, b.id, "cache keeps channel id " + i);
            equal(a.group, b.group, "cache keeps group " + i);
            equal(a.logo, b.logo, "cache keeps logo " + i);
            equal(PlaylistParser.guideKey(a), PlaylistParser.guideKey(b), "cache keeps guide key " + i);
            equal(a.streams.size(), b.streams.size(), "cache keeps links " + i);
            for (int k = 0; k < a.streams.size(); k++) {
                equal(a.streams.get(k).url, b.streams.get(k).url, "cache keeps link " + i + "/" + k);
                equal(a.streams.get(k).ua, b.streams.get(k).ua, "cache keeps user agent " + i + "/" + k);
                equal(a.streams.get(k).ref, b.streams.get(k).ref, "cache keeps referrer " + i + "/" + k);
                equal(a.streams.get(k).extra, b.streams.get(k).extra, "cache keeps headers " + i + "/" + k);
            }
        }

        // not a channel list
        truth(PlaylistParser.parseM3u(reader("<!DOCTYPE html><html><body>Login</body></html>")).notPlaylist, "an HTML page isn't a playlist");
        truth(PlaylistParser.parseM3u(reader("{\"user_info\":{}}")).notPlaylist, "JSON isn't a playlist");
        truth(PlaylistParser.parseM3u(reader("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlow.m3u8\n")).hlsStream, "an HLS master is a single stream");
        truth(PlaylistParser.parseM3u(reader("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6.0,\nseg1.ts\n")).hlsStream, "an HLS media playlist is a single stream");
        equal(0, PlaylistParser.parseM3u(reader("#EXTM3U\n")).channels.size(), "an empty list has no channels");
        java.util.Map<String, String> at = new java.util.HashMap<>();
        equal("Name, with comma", PlaylistParser.parseExtinf("#EXTINF:-1 tvg-name=\"A, B\",Name, with comma", at), "name keeps its own commas");
        equal("A, B", at.get("tvg-name"), "quoted value keeps its comma");
        truth(PlaylistParser.isVod("http://h:8080/series/u/p/1.mp4") && PlaylistParser.isVod("http://h:8080/movie/u/p/2.ts")
                && PlaylistParser.isVod("https://h/x/film.mkv?token=1"), "VOD links recognised");
        truth(!PlaylistParser.isVod("http://h:8080/live/u/p/1.ts") && !PlaylistParser.isVod("http://h:8080/u/p/123"), "live links aren't VOD");
        truth(!PlaylistParser.isVod("https://cdn.example/play/live_a.flv") && !PlaylistParser.isVod("https://h.example:4433/c7827.mp4"),
                "live HTTP-FLV and live MP4 channels aren't VOD");

        // stream probing: free lists always, your playlist only for HLS manifests (one-connection / one-time-token providers)
        truth(PlaylistParser.looksHls("https://cdn.example/one/master.m3u8?token=abc") && PlaylistParser.looksHls("http://h:8080/live/u/p/1.M3U8"),
                "HLS manifest links recognised");
        truth(!PlaylistParser.looksHls("http://h:8080/live/u/p/1.ts") && !PlaylistParser.looksHls("http://h:8080/u/p/123")
                && !PlaylistParser.looksHls("https://h/x.mp4?f=.m3u8") && !PlaylistParser.looksHls(null), "raw video and Xtream links aren't HLS");
        truth(GuideActivity.shouldProbe("nl", "http://h/x.ts"), "free-list links are still checked for variants");
        truth(!GuideActivity.shouldProbe(Playlist.CC, "http://h:8080/live/u/p/1.ts"), "playlist .ts links go straight to the player");
        truth(!GuideActivity.shouldProbe(Playlist.CC, "http://h:8080/u/p/123"), "playlist Xtream links go straight to the player");
        truth(GuideActivity.shouldProbe(Playlist.CC, "https://cdn.example/one/master.m3u8"), "playlist HLS links still get the sharpest variant");

        // gzip and size cap
        java.io.ByteArrayOutputStream gz = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream z = new java.util.zip.GZIPOutputStream(gz)) { z.write(m3u.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
        java.io.InputStream un = PlaylistParser.maybeGunzip(new java.io.ByteArrayInputStream(gz.toByteArray()));
        equal(5, PlaylistParser.parseM3u(new java.io.BufferedReader(new java.io.InputStreamReader(un, java.nio.charset.StandardCharsets.UTF_8))).channels.size(), "gzipped playlist unwrapped");
        java.io.InputStream plain = PlaylistParser.maybeGunzip(new java.io.ByteArrayInputStream("#EXTM3U\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        equal('#', (char) plain.read(), "plain text passes through");
        boolean capped = false;
        try (java.io.InputStream cs = new PlaylistParser.Capped(new java.io.ByteArrayInputStream(new byte[100]), 10)) {
            byte[] buf = new byte[64];
            while (cs.read(buf, 0, buf.length) > 0) { /* drain */ }
        } catch (java.io.IOException e) { capped = "too large".equals(e.getMessage()); }
        truth(capped, "endless or huge downloads stop at the cap");

        // links
        equal("", PlaylistParser.normalizeUrl("  "), "blank link stays blank");
        equal("https://example.com/list.m3u", PlaylistParser.normalizeUrl("example.com/list.m3u"), "bare host gets https");
        equal("http://h.example:8080/get.php?u=a&p=b&type=m3u_plus", PlaylistParser.normalizeUrl(" http://h.example:8080/get.php?u=a&p=b&type=m3u_plus "), "http kept for IPTV providers");
        equal(null, PlaylistParser.normalizeUrl("ftp://h.example/x.m3u"), "other schemes refused");
        equal(null, PlaylistParser.normalizeUrl("javascript:alert(1)"), "script links refused");
        equal(null, PlaylistParser.normalizeUrl("http://h.example/a b.m3u"), "spaces refused");
        equal(null, PlaylistParser.normalizeUrl("http://h.example/a\r\nb.m3u"), "line breaks inside a link refused");
        equal(null, PlaylistParser.normalizeUrl("http://h.example/a\u00A0b.m3u"), "no-break space inside a link refused");
        equal("http://h.example/x.m3u", PlaylistParser.normalizeUrl("\u00A0http://h.example/x.m3u\u200B\r\n"), "pasted no-break and zero-width spaces trimmed");
        equal("http://192.168.1.10:34400/playlist.m3u", PlaylistParser.normalizeUrl("192.168.1.10:34400/playlist.m3u"), "a bare home-network address gets http");
        equal("http://10.0.0.5/x.m3u", PlaylistParser.normalizeUrl("10.0.0.5/x.m3u"), "10.x is a home network");
        equal("http://172.20.1.1/x.m3u", PlaylistParser.normalizeUrl("172.20.1.1/x.m3u"), "172.16-31.x is a home network");
        equal("https://172.40.1.1/x.m3u", PlaylistParser.normalizeUrl("172.40.1.1/x.m3u"), "172.40.x is not");
        equal("http://nas:8080/playlist.m3u", PlaylistParser.normalizeUrl("nas:8080/playlist.m3u"), "a one-word host with a port gets http");
        equal("http://tvheadend.local:9981/playlist", PlaylistParser.normalizeUrl("tvheadend.local:9981/playlist"), ".local gets http");
        equal("http://localhost/x.m3u", PlaylistParser.normalizeUrl("localhost/x.m3u"), "localhost gets http");
        equal(null, PlaylistParser.normalizeUrl("playlist"), "a single word isn't a link");
        equal(16, PlaylistParser.fingerprint("http://h/x?p=secret").length(), "fingerprint is short");
        truth(!PlaylistParser.fingerprint("http://h/x?p=secret").contains("secret"), "fingerprint doesn't contain the link");
        truth(!PlaylistParser.fingerprint("a").equals(PlaylistParser.fingerprint("b")), "fingerprints differ per link");

        // XMLTV times
        equal(java.time.OffsetDateTime.of(2026, 12, 7, 18, 30, 0, 0, java.time.ZoneOffset.ofHours(1)).toEpochSecond(),
                PlaylistParser.xmltvTime("20261207183000 +0100"), "XMLTV time with offset");
        equal(java.time.OffsetDateTime.of(2026, 12, 7, 18, 30, 0, 0, java.time.ZoneOffset.ofHours(-5)).toEpochSecond(),
                PlaylistParser.xmltvTime("202612071830 -05:00"), "XMLTV time without seconds, colon offset");
        equal(java.time.OffsetDateTime.of(2026, 2, 28, 23, 59, 59, 0, java.time.ZoneOffset.UTC).toEpochSecond(),
                PlaylistParser.xmltvTime("20260228235959"), "XMLTV time without zone is UTC");
        equal(-1L, PlaylistParser.xmltvTime("20261307000000 +0000"), "bad month refused");
        equal(-1L, PlaylistParser.xmltvTime("soon"), "garbage refused");
        equal("vrt1", PlaylistParser.normName("BE: VRT 1 HD (1080p)"), "name match ignores prefix, quality and tags");
        equal("een", PlaylistParser.normName("Één"), "name match ignores accents");

        // XMLTV streaming: id match (with @feed), name match, window, filled stop, other channels dropped
        long from = java.time.OffsetDateTime.of(2026, 12, 7, 18, 0, 0, 0, java.time.ZoneOffset.UTC).toEpochSecond();
        long to = from + 30 * 3600;
        StringBuilder longDesc = new StringBuilder();
        for (int i = 0; i < 50; i++) longDesc.append("long words ");
        String xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE tv SYSTEM \"xmltv.dtd\">\n<tv>"
                + "<channel id=\"One.be\"><display-name>One</display-name></channel>"
                + "<channel id=\"one.dup\"><display-name>One</display-name></channel>"
                + "<channel id=\"cartoons.xx\"><display-name lang=\"en\">Cartoons HD</display-name></channel>"
                + "<channel id=\"unrelated\"><display-name>Nope</display-name></channel>"
                + "<programme start=\"20261207160000 +0000\" stop=\"20261207170000 +0000\" channel=\"One.be\"><title>Old</title></programme>"
                + "<programme start=\"20261207183000 +0100\" stop=\"20261207193000 +0100\" channel=\"One.be\"><title lang=\"en\">News at Six &amp; More</title>"
                + "<title lang=\"fr\">Infos</title><sub-title>Part 1</sub-title><desc><![CDATA[Today's <b>news</b>.]]></desc><category>News</category>"
                + "<icon src=\"https://img.example/n.jpg\"/></programme>"
                + "<programme start=\"20261207183000 +0000\" stop=\"20261207190000 +0000\" channel=\"One.be\"><title>Next</title><desc>" + longDesc + "</desc></programme>"
                + "<programme start=\"20261207183000 +0000\" stop=\"20261207184500 +0000\" channel=\"one.dup\"><title>Dup</title></programme>"
                + "<programme start=\"20261209010000 +0000\" stop=\"20261209020000 +0000\" channel=\"One.be\"><title>Too far</title></programme>"
                + "<programme start=\"20261207170000 +0000\" channel=\"cartoons.xx\"><title>Toons A</title></programme>"
                + "<programme start=\"20261207181500 +0000\" stop=\"20261207190000 +0000\" channel=\"cartoons.xx\"><title>Toons B</title></programme>"
                + "<programme start=\"20261207180000 +0000\" stop=\"20261207190000 +0000\" channel=\"unrelated\"><title>Nope</title></programme>"
                + "</tv>";
        java.util.Map<String, List<PlaylistParser.Prog>> g = PlaylistParser.parseXmltv(stax(xml), PlaylistParser.want(r.channels), from, to);
        List<PlaylistParser.Prog> ones = g.get(PlaylistParser.guideKey(one));
        truth(ones != null, "tvg-id with @feed matches the guide's plain id");
        equal(2, ones.size(), "ended, too-far and duplicate-feed programmes dropped");
        equal("News at Six & More", ones.get(0).t, "entities decoded, first title kept");
        equal(from - 1800, ones.get(0).s, "start converted from +0100");
        equal("Part 1", ones.get(0).sub, "sub-title kept");
        equal("Today's <b>news</b>.", ones.get(0).desc, "CDATA description kept");
        equal("News", ones.get(0).cat, "category kept");
        equal("https://img.example/n.jpg", ones.get(0).icon, "icon kept");
        equal("Next", ones.get(1).t, "next programme kept");
        equal(PlaylistParser.MAX_DESC, ones.get(1).desc.length(), "long description shortened");
        List<PlaylistParser.Prog> toons = g.get(PlaylistParser.guideKey(kids));
        truth(toons != null && toons.size() == 2, "channel without tvg-id matches on display name");
        equal(toons.get(1).s, toons.get(0).e, "missing stop time filled from the next programme");
        equal(2, g.size(), "channels outside the playlist are dropped");
        equal(null, g.get(PlaylistParser.guideKey(r.channels.get(3))), "a different tvg-id doesn't borrow a name match");

        // options before #EXTINF, unique ids, a space-separated guide list
        PlaylistParser.Result opt = PlaylistParser.parseM3u(reader("#EXTM3U url-tvg=\"https://a.example/1.xml https://b.example/2.xml\"\n"
                + "#EXTVLCOPT:http-user-agent=Before/1\n#EXTGRP:Early\n#EXTINF:-1,Opt First\nhttp://x.example/1.ts\n"
                + "#EXTINF:-1,Plain\nhttp://x.example/2.ts\n"
                + "#EXTINF:-1,A #2\nhttp://x.example/a2.ts\n#EXTINF:-1 tvg-id=\"a1\",A\nhttp://x.example/a.ts\n#EXTINF:-1 tvg-id=\"a2\",A\nhttp://x.example/b.ts\n"));
        equal("https://a.example/1.xml", opt.tvgUrl, "space-separated url-tvg gives the first guide link");
        equal("Before/1", opt.channels.get(0).streams.get(0).ua, "#EXTVLCOPT before #EXTINF still applies");
        equal("Early", opt.channels.get(0).group, "#EXTGRP before #EXTINF still applies");
        equal(null, opt.channels.get(1).streams.get(0).ua, "early options don't leak into the next entry");
        equal("", opt.channels.get(1).group, "early group doesn't leak into the next entry");
        java.util.Set<String> optIds = new java.util.HashSet<>();
        for (PlaylistParser.Entry e : opt.channels) optIds.add(e.id.toLowerCase(java.util.Locale.ROOT));
        equal(opt.channels.size(), optIds.size(), "channel ids stay unique next to a channel called \"A #2\"");
        equal("A #3", opt.channels.get(4).id, "the second A skips the taken \"A #2\"");

        // one guide id fills both feeds; a missing stop ends at the next later start; a cut-off guide is flagged
        PlaylistParser.Result feeds = PlaylistParser.parseM3u(reader("#EXTM3U\n#EXTINF:-1 tvg-id=\"One.be@HD\",One HD\nhttp://x.example/hd.ts\n"
                + "#EXTINF:-1 tvg-id=\"One.be@SD\",One SD\nhttp://x.example/sd.ts\n"));
        String fx = "<tv><channel id=\"One.be\"><display-name>One</display-name></channel>"
                + "<programme start=\"20261207180000 +0000\" channel=\"One.be\"><title>A</title></programme>"
                + "<programme start=\"20261207180000 +0000\" stop=\"20261207190000 +0000\" channel=\"One.be\"><title>A again</title></programme>"
                + "<programme start=\"20261207183000 +0000\" stop=\"20261207190000 +0000\" channel=\"One.be\"><title>B</title></programme>"
                + "</tv>";
        String[] cut = {null};
        java.util.Map<String, List<PlaylistParser.Prog>> fg = PlaylistParser.parseXmltv(stax(fx), PlaylistParser.want(feeds.channels), from, to, cut);
        List<PlaylistParser.Prog> hd = fg.get(PlaylistParser.guideKey(feeds.channels.get(0))), sd = fg.get(PlaylistParser.guideKey(feeds.channels.get(1)));
        truth(hd != null && sd != null, "a guide's plain id fills both @HD and @SD channels");
        equal(2, hd.size(), "same-start duplicate dropped, the later programme kept");
        equal(from + 1800, hd.get(0).e, "missing stop ends at the next programme that starts later");
        equal("B", hd.get(1).t, "the overlap rule keeps the real next programme");
        truth(cut[0] == null, "a complete guide isn't flagged as cut off");
        String broken = fx.substring(0, fx.indexOf("<programme start=\"20261207183000"));
        broken += "<programme start=\"20261207183000 +0000\" stop=\"20261207190000 +0000\" channel=\"One.be\"><title>B</ti";
        java.util.Map<String, List<PlaylistParser.Prog>> bg = PlaylistParser.parseXmltv(stax(broken), PlaylistParser.want(feeds.channels), from, to, cut);
        equal("cut", cut[0], "a guide that breaks off is flagged");
        truth(bg.get(PlaylistParser.guideKey(feeds.channels.get(0))) != null, "what was read before the break is kept");
        equal(40000, PlaylistParser.MAX_PROGS, "programme cap sized for the TV's memory");

        // TLS errors: a dropped connection may pass, a certificate or plain-HTTP server won't
        truth(Playlist.dropped(new javax.net.ssl.SSLException("Read error: ssl=0x7: I/O error during system call, Connection reset by peer")),
                "a reset mid-download is temporary");
        truth(Playlist.dropped(new javax.net.ssl.SSLHandshakeException("Connection closed by peer")), "a hang-up in the handshake is temporary");
        truth(!Playlist.dropped(new javax.net.ssl.SSLHandshakeException("SSL handshake aborted: ssl=0x7: Failure in SSL library, usually a protocol error\n"
                + "error:100000f7:SSL routines:OPENSSL_internal:WRONG_VERSION_NUMBER")), "https to a plain-HTTP server is permanent");
        javax.net.ssl.SSLHandshakeException certBad = new javax.net.ssl.SSLHandshakeException("Trust anchor for certification path not found.");
        certBad.initCause(new java.security.cert.CertificateException("untrusted"));
        truth(!Playlist.dropped(certBad), "a certificate problem is permanent");

        // guide cache round trip, now-only reading and expiry
        java.io.StringWriter gw = new java.io.StringWriter();
        PlaylistParser.writeGuide(g, gw);
        java.util.Map<String, List<PlaylistParser.Prog>> gb = PlaylistParser.readGuide(reader(gw.toString()), from, false);
        equal(2, gb.size(), "guide cache keeps channels");
        equal(ones.get(0).t, gb.get(PlaylistParser.guideKey(one)).get(0).t, "guide cache keeps titles");
        equal(ones.get(0).desc, gb.get(PlaylistParser.guideKey(one)).get(0).desc, "guide cache keeps descriptions");
        equal(ones.get(1).e, gb.get(PlaylistParser.guideKey(one)).get(1).e, "guide cache keeps times");
        equal(1, PlaylistParser.readGuide(reader(gw.toString()), ones.get(0).e, false).get(PlaylistParser.guideKey(one)).size(), "ended programmes drop out of the cache");
        PlaylistParser.Prog tab = new PlaylistParser.Prog();
        tab.s = 1; tab.e = to; tab.t = "A\tB\nC";
        java.util.Map<String, List<PlaylistParser.Prog>> tg = new java.util.HashMap<>();
        tg.put("i:x", new ArrayList<>(Arrays.asList(tab, tab, tab)));
        java.io.StringWriter tw = new java.io.StringWriter();
        PlaylistParser.writeGuide(tg, tw);
        java.util.Map<String, List<PlaylistParser.Prog>> tb = PlaylistParser.readGuide(reader(tw.toString()), 0, true);
        equal("A B C", tb.get("i:x").get(0).t, "tabs and newlines can't break the cache");
        equal(2, tb.get("i:x").size(), "home screen reads only now and next");
        equal(0, PlaylistParser.readGuide(reader("not a guide\n"), 0, false).size(), "foreign file ignored");
    }

    private static java.io.BufferedReader reader(String s) {
        return new java.io.BufferedReader(new java.io.StringReader(s));
    }

    /** The JDK's StAX parser behind the XmlPullParser interface, standing in for Android's parser on the host. */
    private static org.xmlpull.v1.XmlPullParser stax(String xml) throws Exception {
        javax.xml.stream.XMLInputFactory f = javax.xml.stream.XMLInputFactory.newInstance();
        f.setProperty(javax.xml.stream.XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(javax.xml.stream.XMLInputFactory.IS_COALESCING, true);
        final javax.xml.stream.XMLStreamReader x = f.createXMLStreamReader(new java.io.StringReader(xml));
        final int[] ev = {org.xmlpull.v1.XmlPullParser.START_DOCUMENT};
        return (org.xmlpull.v1.XmlPullParser) java.lang.reflect.Proxy.newProxyInstance(RefreshRegression.class.getClassLoader(),
                new Class<?>[] {org.xmlpull.v1.XmlPullParser.class}, (proxy, m, args) -> {
                    switch (m.getName()) {
                        case "getEventType": return ev[0];
                        case "getName": return x.getLocalName();
                        case "getText": return x.getText();
                        case "getAttributeValue": return x.getAttributeValue(null, (String) args[1]);
                        case "next":
                            while (true) {
                                if (!x.hasNext()) return ev[0] = org.xmlpull.v1.XmlPullParser.END_DOCUMENT;
                                switch (x.next()) {
                                    case javax.xml.stream.XMLStreamConstants.START_ELEMENT: return ev[0] = org.xmlpull.v1.XmlPullParser.START_TAG;
                                    case javax.xml.stream.XMLStreamConstants.END_ELEMENT: return ev[0] = org.xmlpull.v1.XmlPullParser.END_TAG;
                                    case javax.xml.stream.XMLStreamConstants.CHARACTERS:
                                    case javax.xml.stream.XMLStreamConstants.CDATA:
                                    case javax.xml.stream.XMLStreamConstants.SPACE: return ev[0] = org.xmlpull.v1.XmlPullParser.TEXT;
                                    case javax.xml.stream.XMLStreamConstants.END_DOCUMENT: return ev[0] = org.xmlpull.v1.XmlPullParser.END_DOCUMENT;
                                    default: break;
                                }
                            }
                        default: throw new UnsupportedOperationException(m.getName());
                    }
                });
    }

    private static ForYou.Cand fyCand(String type, long id, String title, String orig, double vote, int votes, String date, int[] genres) {
        ForYou.Cand c = new ForYou.Cand(type, id);
        c.title = title;
        c.origTitle = orig;
        c.poster = "https://image.tmdb.org/t/p/original/test.jpg";
        c.thumb = "https://image.tmdb.org/t/p/w780/test.jpg";
        c.vote = vote;
        c.voteCount = votes;
        c.date = date;
        c.year = date.substring(0, 4);
        c.genres = genres;
        return c;
    }

    private static void selected(HomeActivity home, Nuvio.Item expected, String message) throws Exception {
        List<?> items = (List<?>) get(home, "trend");
        Nuvio.Item actual = (Nuvio.Item) items.get((Integer) get(home, "trendIdx"));
        equal(HomeActivity.trendKey(expected), HomeActivity.trendKey(actual), message);
    }

    private static Object get(HomeActivity home, String name) throws Exception {
        Field field = HomeActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(home);
    }

    private static void set(HomeActivity home, String name, Object value) throws Exception {
        Field field = HomeActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(home, value);
    }

    private static void invoke(HomeActivity home, String name) throws Exception {
        Method method = HomeActivity.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(home);
    }

    private static void truth(boolean condition, String message) {
        checks++;
        if (!condition) throw new AssertionError(message);
    }

    private static void equal(Object expected, Object actual, String message) {
        checks++;
        if (expected == null ? actual != null : !expected.equals(actual)) {
            throw new AssertionError(message + ": expected " + expected + ", got " + actual);
        }
    }
}
