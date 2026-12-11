package com.vesper.home;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.animation.ValueAnimator;
import android.graphics.Bitmap;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.tv.TvContract;
import android.media.tv.TvInputInfo;
import android.media.tv.TvInputManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Vesper Home, Veil-style: artwork (or a living XGIMI scene) fills the wall, a calm hero tells you
 * what's next, and three pill rows hold Continue watching, Nuvio's streaming services and your apps.
 */
public class HomeActivity extends Activity implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static float EDGE = 64;
    /** 1920 px on devices with >= 2 GB RAM (crisp on 4K TVs); 1280 px on low-RAM projectors. */
    static int WALL_W = 1920;

    static String tmdbWallSize() { return WALL_W >= 1920 ? "original" : "w1280"; }

    private SharedPreferences prefs;
    private FrameLayout root, ui;
    private HeroWall wall;
    private Shade shade;
    private float shadeLevel = 1f;
    private boolean showHdmi;
    private Bitmap liveWallBitmap;

    // top bar
    private TextView clock, weatherText;
    private WeatherGlyph weatherIcon;
    private View weatherDivider;
    private long weatherAt;

    // hero
    private LinearLayout hero;
    private View heroScrim, shelvesScrim;
    private TextView heroLabel, heroTitle, heroLine, heroRemaining;
    private ImageView heroLogo;
    private LinearLayout heroProgRow;
    private View heroProgFill;
    private Object heroKey, pendingHeroKey, displayedHeroKey;
    private Nuvio.Item displayedTrendItem;
    private int heroToken;
    private GuideActivity.LiveNow liveNow;
    private long liveNowAt;
    // Live preview: the channel on now plays muted behind Live TV once it has had focus for a moment.
    private VideoView liveVideo;
    private boolean livePlaying;
    private int liveToken;
    private View liveFocusView;
    private final Runnable liveStart = this::startLivePreview;
    private List<String[]> liveChips;
    private LinearLayout heroLineRow, heroChips;
    // Evening cinema mode and the sleep timer's moon chip.
    private boolean evening;
    private ValueAnimator toneAnim;
    private LinearLayout sleepChip;
    private TextView sleepChipText;

    // ambient screensaver clock overlay (burn-in safe)
    private LinearLayout ambientOverlay;
    private TextView ambientClock, ambientDate, ambientWeatherText, ambientCredit;
    private WeatherGlyph ambientWeatherIcon;
    private int ambientShiftStep;
    private static final int REQ_VOICE = 7401;
    private static final int REQ_MIC_PERM = 7402;
    private DetailsSheet detailsSheet;
    private SearchSheet searchSheet;
    private GlassMenu glassMenu;
    private LyricsAmbientView lyricsAmbient;
    private LinearLayout nowPlayingPill;
    private ImageView npArtIv;
    private TextView npStateTxt, npLabel;
    private String npArtKey = "";
    private MediaBridgeService.Snapshot mediaSnap;
    private static final long LYRICS_IDLE_MS = 20_000L;
    private final Runnable lyricsIdleTick = new Runnable() {
        @Override public void run() {
            if (!started || ambient || isLyricsAmbientOpen() || anyModalOpen()) return;
            if (prefs == null || !prefs.getBoolean(U.P_LYRICS_AMBIENT, true)) return;
            MediaBridgeService.Snapshot snap = MediaBridgeService.current();
            if (snap == null || !snap.isPlaying()) return;
            if (System.currentTimeMillis() - lastInput < LYRICS_IDLE_MS - 400L) {
                resetLyricsIdleTimer();
                return;
            }
            enterLyricsAmbient();
        }
    };
    private final MediaBridgeService.Listener mediaListener = this::onMediaSnapshotChanged;
    private View searchBtn, lastDetailsFocus, heroGap;
    private final List<View> topBarBtns = new ArrayList<>();

    // rows & Cinema Dock
    private LinearLayout cwBlock, cwRow, wlBlock, wlRow, svcBlock, svcRow, appsRow;
    private LinearLayout xpMoodBlock, xpMoodRow, xpMoodPosterRow, xpCollectionsBox;
    private LinearLayout musicBlock, musicRecentBlock, musicRecentRow, musicPlaylistsBlock, musicPlaylistsRow, musicEmptyRow;
    private TextView musicStatus, musicStatusRecent, musicStatusPlaylists;
    private ImageView musicLogoEmpty, musicLogoRecent, musicLogoPlaylists;
    private Bitmap spotifyLogoBm;
    private SpotifyClient.ShelfData spotifyShelf;
    private boolean spotifyLoading;
    private int spotifyLoadToken;
    private boolean shelvesArtCleared;
    private android.widget.ScrollView shelvesScroll;
    private final List<LinearLayout> xpCollectionRows = new ArrayList<>();
    private final List<XperienceClient.HomeRow> xpMoods = new ArrayList<>();
    private int xpMoodIdx = 0;
    private int xpMoodLoadToken;
    private final FocusVideoPlayer focusVideo = new FocusVideoPlayer();
    private boolean wallCleared;
    private List<Nuvio.Item> traktWatchlist;
    private TextView cwHeading;
    private long coldStartAt = SystemClock.elapsedRealtime();
    private boolean loggedFirstCw;
    private static final long TRAKT_IDLE_POLL_MS = 15 * 60_000L;
    private final Runnable traktIdleTick = new Runnable() {
        @Override public void run() {
            if (!started) return;
            checkTraktFreshness();
            U.MAIN.postDelayed(this, TRAKT_IDLE_POLL_MS);
        }
    };
    /** The Watchlist shelf's heading, and whether it is showing For you right now (the switch tile flips it). */
    private TextView wlTitle, wlExtra;
    private boolean wlOnFy;
    private String fyKeys;
    private LinearLayout dockArea, dockRow, shelvesBox;
    private TextView dockCaption;
    private boolean cinemaDock, shelvesOpen;
    private TextView cwCount, cwTonight;
    private int defaultFocusId = View.NO_ID;
    private boolean firstFocusDone;
    /** No button pressed yet since Home started: late-loading rows may still move the focus to the spotlight. */
    private boolean firstKeyDone;
    private int inputVersion;

    // data
    private List<Apps.App> apps = new ArrayList<>();
    private Nuvio.Result nuvio;
    private long nuvioAt;
    private final List<Nuvio.Item> cwItems = new ArrayList<>();
    private final List<Nuvio.Item> fyItems = new ArrayList<>();
    private List<Nuvio.Item> fyPending;
    private boolean fyInFlight, fyReloadQueued;
    private long fyDayIndex = -1;

    // state
    private boolean ambient, started, swallowUp, receiversOn, hasStartedOnce;
    private long lastInput = System.currentTimeMillis();
    private long trendAt, trendBatch = -1, trendFailAt;
    private int trendRefreshMin = -1;
    private boolean trendInFlight, trendReloadQueued;
    private long weatherOkAt;
    private int weatherFails;
    private boolean weatherInFlight, weatherReloadQueued;
    private int lastWeatherCode = -1;
    private boolean lastWeatherDay = true;
    private AtmosphereView atmosphere;
    private View atmoGreetingDiv, dockPillView;
    private android.graphics.drawable.Drawable dockSnow;
    private TextView atmoGreeting;
    private android.database.ContentObserver tvObserver;
    private volatile String nuvioSig;
    private boolean nuvioQuiet;

    private final Runnable staggerNuvio = () -> { if (started) loadNuvio(); };
    /** A home row changed in the TV provider while Home is showing: reload, and redraw only if it differs. */
    private final Runnable observedNuvio = () -> { if (started) { nuvioQuiet = true; loadNuvio(); } };
    private final Runnable staggerTrend = () -> {
        if (started && needsTrendBatch()) loadTrending();
    };
    private final Runnable staggerLiveWeather = () -> {
        if (started) { loadLiveNow(false); loadWeather(); }
    };

    private boolean needsTrendBatch() {
        if (trendInFlight || prefs == null) return false;
        int mins = Math.max(60, prefs.getInt(U.P_SPOT_REFRESH, 360));
        long batch = Streaming.Spot.currentBatch(mins);
        if (!trend.isEmpty() && batch == trendBatch && mins == trendRefreshMin) return false;
        if (trendFailAt > 0 && System.currentTimeMillis() - trendFailAt < 5 * 60_000L) return false;
        return true;
    }

    private boolean weatherDue() {
        if (weatherInFlight || prefs == null || !prefs.getBoolean("weather", true)) return false;
        long now = System.currentTimeMillis();
        if (weatherOkAt > 0 && now - weatherOkAt < Weather.REFRESH_OK_MS) return false;
        if (weatherAt > 0 && now - weatherAt < Weather.retryDelayMs(weatherFails)) return false;
        return true;
    }

    private final Runnable idleTick = new Runnable() {
        @Override public void run() {
            if (!started) return;
            int mins = prefs.getInt(U.P_AMBIENT_MIN, 0);
            if (!ambient && mins > 0 && System.currentTimeMillis() - lastInput > mins * 60000L) enterAmbient();
            if (weatherDue()) loadWeather();
            if (!ambient && needsTrendBatch()) loadTrending();
            if (!ambient && prefs.getBoolean(U.P_FY_ON, true) && fyDayIndex >= 0 && ForYou.currentDayIndex() != fyDayIndex) loadForYou();
            U.MAIN.postDelayed(this, 10000);
        }
    };

    private final Runnable resumeWall = () -> {
        if (started && !ambient) {
            if (wall != null) wall.resume();
            updateAtmospherePause();
        }
    };

    private final BroadcastReceiver timeRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { updateClock(); updateEvening(true); updateSleepChip(); }
    };
    private final BroadcastReceiver pkgRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { U.clearNuvioCache(); loadApps(); }
    };

    // ================================================================== lifecycle

    /** Extra for {@link #homeIntent}: open All apps on top of Home (holding the Home button). */
    static final String EXTRA_ALL_APPS = "open_all_apps";
    /** Sent by the Home button service when the TV wakes: show "Who's watching?" (if that's switched on). */
    static final String EXTRA_WAKE_PICKER = "wake_picker";

    /** Opens Home the way the system does, so Android reuses the one home-screen task. */
    static Intent homeIntent(Context c) {
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(c.getPackageName());
    }

    /** Started by class name (old install scripts, adb "am start -n")? Then this is a second, ordinary copy of
     *  Home next to the real one: hand over to the home screen and close, so only one Home ever runs. */
    private boolean strayCopy() {
        Intent i = getIntent();
        if (i == null || i.hasCategory(Intent.CATEGORY_HOME) || i.hasCategory(Intent.CATEGORY_LAUNCHER)
                || i.hasCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)) return false;
        try {
            Intent home = homeIntent(this).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (i.getExtras() != null) home.putExtras(i.getExtras());
            startActivity(home);
        } catch (Throwable ignored) {
            return false; // never leave the screen empty
        }
        finish();
        return true;
    }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (strayCopy()) return;
        U.init(this);
        V.init(this);
        initWallWidth();
        prefs = U.prefs(this);
        if (!prefs.getBoolean("v4_ambient_off", false)) {
            prefs.edit().putInt(U.P_AMBIENT_MIN, 0).putBoolean("v4_ambient_off", true).apply();
        }
        if (!prefs.getBoolean("v41_artframe", false)) {
            prefs.edit().putBoolean(U.P_AMBIENT_ART, true).putBoolean("v41_artframe", true).apply();
        }
        applyIntentExtras(getIntent());
        shownProfileId = Profiles.activeId(this);
        shownProfileRev = Profiles.revision(this);
        shownRestoreGen = Backup.restoreGeneration();
        if (!coldStartWakeHandled) {
            coldStartWakeHandled = true;
            // Only a start right after boot is the TV starting; a later cold start is Android restarting Vesper
            // (killed in the background, an update, an adb install) and shouldn't ask who's watching.
            long now = SystemClock.elapsedRealtime();
            if (Profiles.Wake.isBootStart(now)) wakeAt = Math.max(1L, now);
        }
        try {
            registerReceiver(screenOnRx, new IntentFilter(Intent.ACTION_SCREEN_ON));
            screenOnReg = true;
        } catch (Throwable ignored) {}
        prefs.registerOnSharedPreferenceChangeListener(this);
        ForYou.Result cachedFy = ForYou.loadCached(this);
        fyItems.addAll(cachedFy.items);
        fyKeys = keysOf(fyItems);
        if (cachedFy.dayIndex > 0) fyDayIndex = cachedFy.dayIndex;
        root = new FrameLayout(this);
        root.setBackgroundColor(V.BG);
        setContentView(root);
        getWindow().setBackgroundDrawable(null); // root paints the background; skip one full-screen fill per frame
        V.unclipAll(root);
        askPermissions();
        build();
        loadApps();
        Img.trim(this);
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        lastInput = System.currentTimeMillis();
        U.MAIN.removeCallbacks(staggerNuvio);
        U.MAIN.removeCallbacks(staggerTrend);
        U.MAIN.removeCallbacks(staggerLiveWeather);
        registerReceivers();
        updateClock();
        updateEvening(false);
        updateSleepChip();
        if (wall != null) {
            wall.resume();
            Glass.setSource(wall);
            Glass.start();
            if (wallCleared && !TextUtils.isEmpty(lastArt)) {
                wallCleared = false;
                final String restoreUrl = lastArt;
                final Context app = getApplicationContext();
                U.IMG.execute(() -> {
                    final Bitmap bm = Img.loadSync(app, restoreUrl, WALL_W);
                    if (bm != null) U.MAIN.post(() -> { if (started && wall != null && !wall.hasImage()) wall.show(bm); });
                });
            }
        }
        updateAtmosphere();
        if (!hasStartedOnce) {
            hasStartedOnce = true;
            loadWeather();
            loadNuvio();
            loadTrending();
            loadLiveNow(false);
            loadXperience();
        } else {
            // Returning from a film or app: let the cached Home frame paint immediately, then stagger refreshes.
            if (!TraktClient.isConnected(this)) U.MAIN.postDelayed(staggerNuvio, 240);
            U.MAIN.postDelayed(staggerTrend, 560);
            U.MAIN.postDelayed(staggerLiveWeather, 880);
        }
        if (spotBtn != null && spotBtn.hasFocus()) { U.MAIN.removeCallbacks(trendTick); U.MAIN.postDelayed(trendTick, trendMs()); }
        U.MAIN.removeCallbacks(idleTick);
        U.MAIN.postDelayed(idleTick, 10000);
        U.MAIN.removeCallbacks(traktIdleTick);
        U.MAIN.postDelayed(traktIdleTick, TRAKT_IDLE_POLL_MS);
        MediaBridgeService.addListener(mediaListener);
        MediaBridgeService.refreshNow(this);
        if (shelvesArtCleared && (!cinemaDock || shelvesOpen)) {
            restoreShelfArtIfNeeded();
            ensureSpotifyMusicLoaded();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        HomeButtonService.noteHomeInFront(this, true);
        lastInput = System.currentTimeMillis();
        updateAtmospherePause();
        MediaBridgeService.refreshNow(this);
        resetLyricsIdleTimer();
        if (hasStartedOnce) {
            if (TraktClient.isConnected(this)) {
                checkTraktFreshness();
            } else if (nuvioAt > 0 && System.currentTimeMillis() - nuvioAt > 45000) {
                U.MAIN.removeCallbacks(staggerNuvio);
                U.MAIN.postDelayed(staggerNuvio, 240);
            }
        }
        if (liveNowGone()) {
            // the playlist it came from was removed or replaced (Settings): don't show or play that channel
            liveNow = null;
            stopLivePreview();
            if ("svc:live".equals(heroKey)) { heroKey = null; showLiveHero(); } // also loads what's on now
            else loadLiveNow(true);
        } else if (hasStartedOnce && liveNowAt > 0 && (System.currentTimeMillis() - liveNowAt > 5 * 60_000L || (liveNow != null && !liveNow.isCurrent()))) {
            U.MAIN.removeCallbacks(staggerLiveWeather);
            U.MAIN.postDelayed(staggerLiveWeather, 600);
        }
        refreshUpdateBadge();
        Updater.check(this, false, (ok, hasNew, ver) -> { if (!isDestroyed()) refreshUpdateBadge(); });
        if (shownProfileRev != Profiles.revision(this) || shownRestoreGen != Backup.restoreGeneration()) {
            // Switched in Settings (or restored from the phone) while Home was away: Settings already said so.
            handleProfileChange(false);
        } else {
            refreshProfileChip();
        }
        resumed = true;
        if (wakeAt != 0) U.MAIN.post(wakePicker);
    }

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        U.MAIN.removeCallbacks(wakePicker);
        HomeButtonService.noteHomeInFront(this, false);
        stopLivePreview();
        focusVideo.release();
        stopDockMove(); // leaving Home ends moving an app
        if (searchSheet != null) searchSheet.stopVoiceListening();
        U.MAIN.removeCallbacks(lyricsIdleTick);
    }

    @Override protected void onStop() {
        super.onStop();
        started = false;
        MediaBridgeService.removeListener(mediaListener);
        detachLyricsAmbient();
        if (wall != null) wall.pause();
        if (atmosphere != null) atmosphere.setPaused(true, false);
        stopLivePreview();
        focusVideo.release();
        // HomeButtonService keeps this process foreground-bound so onTrimMemory(UI_HIDDEN) rarely fires;
        // shed all off-screen shelf & Phase 2 bitmaps/caches here while keeping HeroWall + Cinema Dock intact (zero flash).
        releaseMusicShelfBitmaps();
        if (npArtIv != null) npArtIv.setImageDrawable(null);
        npArtKey = "";
        if (cinemaDock && shelvesBox != null) {
            clearShelfArt(shelvesBox);
            shelvesArtCleared = true;
        }
        Img.clear();
        XperienceClient.clearMemCache();
        SpotifyClient.clearMemCache();
        liveWallBitmap = null;
        if (detailsSheet != null && !detailsSheet.isOpen()) detailsSheet.releaseBitmaps();
        U.MAIN.removeCallbacks(idleTick);
        U.MAIN.removeCallbacks(traktIdleTick);
        U.MAIN.removeCallbacks(lyricsIdleTick);
        U.MAIN.removeCallbacks(resumeWall);
        U.MAIN.removeCallbacks(trendTick);
        U.MAIN.removeCallbacks(ambientShiftTick);
        U.MAIN.removeCallbacks(staggerNuvio);
        U.MAIN.removeCallbacks(staggerTrend);
        U.MAIN.removeCallbacks(staggerLiveWeather);
        Glass.stop();
        unregisterReceivers();
        if (ambient) exitAmbient(false);
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        android.util.Log.i("VesperMem", "onTrimMemory level=" + level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            // Home is out of sight (4K playback in Nuvio/TizenTube): aggressively shed bitmaps, caches & MediaPlayer.
            focusVideo.release();
            detachLyricsAmbient();
            releaseMusicShelfBitmaps();
            if (npArtIv != null) npArtIv.setImageDrawable(null);
            npArtKey = "";
            if (shelvesBox != null) {
                clearShelfArt(shelvesBox);
                shelvesArtCleared = true;
            }
            Img.clear();
            XperienceClient.clearMemCache();
            SpotifyClient.clearMemCache();
            liveWallBitmap = null;
            if (detailsSheet != null && !detailsSheet.isOpen()) detailsSheet.releaseBitmaps();
            if (wall != null) {
                wall.releaseBitmaps();
                wallCleared = true;
            }
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        MediaBridgeService.removeListener(mediaListener);
        U.MAIN.removeCallbacks(lyricsIdleTick);
        detachLyricsAmbient();
        focusVideo.release();
        releaseMusicShelfBitmaps();
        U.MAIN.removeCallbacks(wakePicker);
        if (screenOnReg) {
            screenOnReg = false;
            try { unregisterReceiver(screenOnRx); } catch (Throwable ignored) {}
        }
        if (searchSheet != null) searchSheet.destroyVoice();
        U.MAIN.removeCallbacks(restoreReload);
        if (prefs != null) prefs.unregisterOnSharedPreferenceChangeListener(this); // null for a stray copy
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        boolean wakeAsk = intent != null && intent.getBooleanExtra(EXTRA_WAKE_PICKER, false);
        applyIntentExtras(intent);
        // Home pressed while "Who's watching?" is open closes it (keeps the profile), like the other sheets.
        // Not on the wake intent itself: that's the one asking.
        if (!wakeAsk && profileOverlay != null && profileOverlay.isOpen()) profileOverlay.dismiss();
        if (glassMenu != null && glassMenu.isOpen()) glassMenu.dismiss(false);
        if (searchSheet != null && searchSheet.isOpen()) searchSheet.dismiss();
        if (detailsSheet != null && detailsSheet.isOpen()) detailsSheet.dismiss();
        if (isLyricsAmbientOpen()) exitLyricsAmbient(false);
        if (ambient) exitAmbient(true);
        if (cinemaDock && shelvesOpen) setShelvesOpen(false, false);
        focusDefault();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_VOICE && res == RESULT_OK && data != null) {
            java.util.ArrayList<String> matches = data.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS);
            if (matches != null && !matches.isEmpty() && searchSheet != null) {
                searchSheet.setVoiceQuery(matches.get(0));
            }
        }
    }

    @Override public void onBackPressed() {
        if (profileOverlay != null && profileOverlay.handleBack()) return;
        if (glassMenu != null && glassMenu.handleBack()) return;
        // Details opens on top of Search (a result, a person), so it closes first and Search stays with its results.
        if (detailsSheet != null && detailsSheet.handleBack()) return;
        if (searchSheet != null && searchSheet.handleBack()) return;
        if (isLyricsAmbientOpen()) { exitLyricsAmbient(true); return; }
        if (ambient) { exitAmbient(true); return; }
        if (cinemaDock && shelvesOpen) { setShelvesOpen(false, true); return; }
        View f = getCurrentFocus();
        if (f != null && f.getId() != defaultFocusId) focusDefault();
        else if (prefs.getInt(U.P_AMBIENT_MIN, 0) > 0) enterAmbient();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        lastInput = System.currentTimeMillis();
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            firstKeyDone = true;
            inputVersion++;
            if (!isLyricsAmbientOpen()) resetLyricsIdleTimer();
        }
        if (isLyricsAmbientOpen()) {
            if (lyricsAmbient.handleKeyEvent(e)) return true;
            return super.dispatchKeyEvent(e);
        }
        if (ambient) {
            if (e.getAction() == KeyEvent.ACTION_DOWN) {
                int k = e.getKeyCode();
                if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE) return super.dispatchKeyEvent(e);
                exitAmbient(true);
                swallowUp = true;
            }
            return true;
        }
        if (U.isNetflixButton(e)) return true; // see U.isNetflixButton
        if (swallowUp && e.getAction() == KeyEvent.ACTION_UP) { swallowUp = false; return true; }
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (wall != null) wall.pause();
            U.MAIN.removeCallbacks(resumeWall);
            U.MAIN.postDelayed(resumeWall, 1500);
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if ((profileOverlay != null && profileOverlay.isOpen())
                    || (glassMenu != null && glassMenu.isOpen())
                    || (detailsSheet != null && detailsSheet.isOpen())
                    || (searchSheet != null && searchSheet.isOpen())) {
                return super.dispatchKeyEvent(e);
            }
            int code = e.getKeyCode();
            View f = getCurrentFocus();
            if (movingPkg != null && dockMoveKey(code, f)) return true;
            // A shelf ends at its first and last card. Left/Right there used to leak out of the row (Right on the
            // last For you card landed on the Settings gear); now focus stays and the card nudges.
            if ((code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) && isShelfCard(f)) {
                boolean right = code == KeyEvent.KEYCODE_DPAD_RIGHT;
                if (f == rowEnd((ViewGroup) f.getParent(), !right)) {
                    nudge(f, right);
                    return true;
                }
            }
            // Deterministic Top-Bar <-> Spotlight / Shelves D-pad routing
            if (code == KeyEvent.KEYCODE_DPAD_DOWN && f != null && topBarBtns.contains(f)) {
                if (cinemaDock && shelvesOpen) {
                    View target = firstShelfItem();
                    if (target != null) { target.requestFocus(); return true; }
                } else if (spotReady()) {
                    spotRow.setVisibility(View.VISIBLE);
                    spotBtn.requestFocus();
                    return true;
                }
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP && f == spotBtn && searchBtn != null) {
                searchBtn.requestFocus();
                return true;
            }
            if (cinemaDock) {
                if (!shelvesOpen) {
                    if (code == KeyEvent.KEYCODE_DPAD_DOWN && f == spotBtn && dockRow != null && dockRow.getChildCount() > 0) {
                        dockRow.getChildAt(0).requestFocus();
                        return true;
                    }
                    if (f != null && f.getParent() == dockRow) {
                        // The dock ends at its first and last tile: Left/Right there would leak up to More info or Search.
                        if ((code == KeyEvent.KEYCODE_DPAD_LEFT && f == dockEnd(true))
                                || (code == KeyEvent.KEYCODE_DPAD_RIGHT && f == dockEnd(false))) {
                            nudge(f, code == KeyEvent.KEYCODE_DPAD_RIGHT);
                            return true;
                        }
                        if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                            setShelvesOpen(true, true);
                            return true;
                        }
                        if (code == KeyEvent.KEYCODE_DPAD_UP && spotReady()) {
                            spotRow.setVisibility(View.VISIBLE);
                            spotBtn.requestFocus();
                            return true;
                        }
                    }
                } else {
                    List<LinearLayout> shelves = visibleShelves();
                    LinearLayout topShelf = shelves.isEmpty() ? null : shelves.get(0);
                    if (code == KeyEvent.KEYCODE_DPAD_UP && f != null && f.getParent() == topShelf) {
                        setShelvesOpen(false, true);
                        return true;
                    }
                    int wlPos = shelves.indexOf(wlRow);
                    int curPos = f != null && f.getParent() instanceof LinearLayout ? shelves.indexOf(f.getParent()) : -1;
                    if (code == KeyEvent.KEYCODE_DPAD_DOWN && curPos >= 0 && curPos + 1 == wlPos
                            && f == ((ViewGroup) f.getParent()).getChildAt(0)
                            && shelfShown(wlBlock, wlRow) && wlRow.getChildCount() > 1 && WL_SWITCH.equals(wlRow.getChildAt(0).getTag())) {
                        wlRow.getChildAt(1).requestFocus();
                        return true;
                    }
                }
            } else if (code == KeyEvent.KEYCODE_DPAD_UP && spotReady()) {
                List<LinearLayout> shelves = visibleShelves();
                LinearLayout topRow = prefs.getBoolean(U.P_APPS_FIRST, true) ? appsRow : svcRow;
                LinearLayout first = !shelves.isEmpty() && shelves.get(0) != svcRow ? shelves.get(0) : topRow;
                if (f != null && f.getParent() == first) {
                    spotRow.setVisibility(View.VISIBLE);
                    spotBtn.requestFocus();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(e);
    }

    @Override public void onSharedPreferenceChanged(SharedPreferences p, String key) {
        if (Profiles.isSwapping()) return;
        // A restore from the phone changes nearly every key at once, and Android hands them to Home one by one
        // afterwards. The first one queues a single full reload; the rest wait for it instead of each rebuilding
        // a part of Home.
        if (restoreReloadQueued) return;
        if (shownRestoreGen != Backup.restoreGeneration()) {
            restoreReloadQueued = true;
            U.MAIN.post(restoreReload);
            return;
        }
        // pin_ flags only mirror the saved dock order (U.P_DOCK_ORDER redraws the dock once).
        if (key == null || key.startsWith("last_") || key.startsWith("count_") || key.startsWith("pin_") || key.equals("svc")) return;
        if (U.P_PROFILE_REV.equals(key)) {
            handleProfileChange(true);
            return;
        }
        if (U.P_CW_OWNERS.equals(key)) {
            nuvioSig = null;
            loadNuvio();
            return;
        }
        if ("edge".equals(key) || "theme".equals(key) || "art_colours".equals(key)
                || U.P_APPS_FIRST.equals(key) || U.P_CINEMA_DOCK.equals(key)) {
            V.loadTheme(this);
            build(true);
            if (started) startBackground();
            fillRows();
        } else if (U.P_BRIGHT_SVC.equals(key)) {
            setShadeLevel(1f);
        } else if ("weather".equals(key) || U.P_WX_REV.equals(key)) {
            weatherAt = 0;
            weatherOkAt = 0;
            weatherFails = 0;
            if (weatherInFlight) weatherReloadQueued = true;
            else loadWeather();
        } else if (U.P_TEMP_F.equals(key)) {
            if (prefs.getBoolean("weather", true) && prefs.contains("wx_temp")) {
                showWeather(prefs.getInt("wx_code", 0), prefs.getBoolean("wx_day", true), prefs.getInt("wx_temp", 0));
            }
        } else if (U.P_ATMOSPHERE.equals(key)) {
            updateAtmosphere();
        } else if (U.P_LYRICS_AMBIENT.equals(key)) {
            resetLyricsIdleTimer();
        } else if (U.P_POSTER_LABELS.equals(key)) {
            fillWatchlist();
            if (wlRow != null) V.unclip(wlRow);
        } else if (U.P_HERO_SECS.equals(key)) {
            if (spotBtn != null && spotBtn.hasFocus()) {
                U.MAIN.removeCallbacks(trendTick);
                U.MAIN.postDelayed(trendTick, trendMs());
            }
        } else if ("evening".equals(key)) {
            updateEvening(true);
        } else if (Sleep.P_AT.equals(key)) {
            updateSleepChip();
        } else if (U.P_CLOCK_24H.equals(key)) {
            updateClock();
            updateSleepChip();
        } else if (U.P_TMDB_LANG.equals(key) || U.P_TMDB_REGION.equals(key)
                || (Weather.P_CC.equals(key) && prefs.getString(U.P_TMDB_REGION, "").isEmpty())) {
            // The weather location's country changes what "Auto" region means.
            Streaming.clearMemCache();
            trendLogos.clear();
            trendIdx = 0;
            trendBatch = -1;
            trendFailAt = 0;
            if (trendInFlight) trendReloadQueued = true;
            else loadTrending();
            if (U.P_TMDB_LANG.equals(key)) loadForYou();
            fillRows();
        } else if (U.P_FY_ON.equals(key)) {
            if (!prefs.getBoolean(U.P_FY_ON, true)) {
                fyItems.clear();
                fyPending = null;
                fyKeys = null;
                fillWatchlist();
                if (wlRow != null) V.unclip(wlRow);
            } else {
                loadForYou();
            }
        } else if (U.P_FY_HIDDEN.equals(key)) {
            loadForYou();
        } else if (U.P_PLAYER_PKG.equals(key)) {
            U.clearNuvioCache();
        } else if (U.P_CW_HIDDEN.equals(key)) {
            nuvioSig = null;
            loadNuvio();
        } else if (U.P_SPOT_REFRESH.equals(key)) {
            trendFailAt = 0;
            U.MAIN.removeCallbacks(staggerTrend);
            U.MAIN.postDelayed(staggerTrend, 800);
        } else if (U.P_SPOT_TYPE.equals(key) || U.P_SPOT_MIN_RATING.equals(key) || U.P_SPOT_MIX_FY.equals(key)) {
            trendIdx = 0;
            trendBatch = -1;
            trendFailAt = 0;
            if (trendInFlight) trendReloadQueued = true;
            else loadTrending();
        } else if (U.P_HERO_FILL.equals(key) || "tmdb_key".equals(key) || U.P_NUVIO_PKG.equals(key)) {
            if (U.P_NUVIO_PKG.equals(key)) U.clearNuvioCache();
            trendBatch = -1;
            trendFailAt = 0;
            loadNuvio();
            if (trendInFlight) trendReloadQueued = true;
            else loadTrending();
            if ("tmdb_key".equals(key)) loadForYou();
            fillRows();
        } else if (Watchlist.PREF_KEY.equals(key)) {
            fillWatchlist();
            if (wlRow != null) V.unclip(wlRow);
            loadForYou();
        } else if (U.P_DOCK_ORDER.equals(key)) {
            fillApps();
        } else if (U.P_ICON_REV.equals(key)) {
            loadApps();
            refreshSettingsButtonIcon();
        } else if (key.startsWith("cat_") || key.startsWith("hide_")) {
            loadApps();
        } else if (key.startsWith("svc_hide_") || key.startsWith("svc_pin_")) {
            fillServices();
            V.unclip(svcRow);
        } else if (U.P_XPERIENCE_URL.equals(key) || U.P_XPERIENCE_REV.equals(key)) {
            XperienceClient.clearMemCache();
            fillXperienceCollections();
            loadXperience();
        } else if (U.P_TRAKT_ACCESS.equals(key) || U.P_TRAKT_RECONNECT.equals(key) || U.P_TRAKT_USER.equals(key)) {
            traktWatchlist = null;
            nuvioSig = null;
            loadNuvio();
            fillWatchlist();
        } else if (U.P_TRAKT_REV.equals(key)) {
            if (TraktClient.isConnected(this)) {
                List<Nuvio.Item> cachedWl = TraktClient.loadCachedWatchlist(this);
                if (cachedWl != null) {
                    traktWatchlist = cachedWl;
                    fillWatchlist();
                    if (wlRow != null) V.unclip(wlRow);
                }
                nuvioSig = null;
                loadNuvio();
            }
        } else if (U.P_SPOTIFY_ACCESS.equals(key) || U.P_SPOTIFY_RECONNECT.equals(key)
                || U.P_SPOTIFY_USER.equals(key) || U.P_SPOTIFY_REV.equals(key)) {
            spotifyShelf = null;
            fillMusicShelf();
            if (isMusicShelfVisible()) ensureSpotifyMusicLoaded();
        }
    }

    private void applyIntentExtras(Intent i) {
        if (i == null) return;
        // Secrets and setup values are handled only by the DUMP-protected ConfigReceiver.
        String os = i.getStringExtra("open_service");
        if (os != null) startActivity(new Intent(this, ServiceActivity.class).putExtra("service", os));
        if (i.getBooleanExtra(EXTRA_ALL_APPS, false)) {
            i.removeExtra(EXTRA_ALL_APPS); // once: not again when Home is recreated with this intent
            startActivity(new Intent(this, AllAppsActivity.class));
        }
        if (i.getBooleanExtra(EXTRA_WAKE_PICKER, false)) {
            i.removeExtra(EXTRA_WAKE_PICKER);
            wakeAt = Math.max(1L, SystemClock.elapsedRealtime()); // shown from onResume, which follows
        }
    }

    private void askPermissions() {
        List<String> need = new ArrayList<>();
        for (String p : new String[] {Manifest.permission.READ_EXTERNAL_STORAGE,
                "com.android.providers.tv.permission.READ_EPG_DATA", "android.permission.READ_TV_LISTINGS"}) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) need.add(p);
        }
        if (!need.isEmpty()) try { requestPermissions(need.toArray(new String[0]), 7); } catch (Throwable ignored) {}
    }

    @Override public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        super.onRequestPermissionsResult(code, perms, results);
        if (code == REQ_MIC_PERM) {
            if (results != null && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                startVoiceSearch();
            } else {
                Toast.makeText(this, "Allow microphone permission to use voice search", Toast.LENGTH_LONG).show();
            }
            return;
        }
        loadNuvio();
    }

    // ================================================================== build

    private void build() { build(false); }

    /**
     * Builds Home. restyle: a theme or layout setting changed. Then the backdrop (artwork, shade and weather
     * layer) stays as it is and the hero keeps its title, so the change shows no empty frame and no greeting.
     */
    private void build(boolean restyle) {
        EDGE = V.edge(this);
        stopLivePreview();
        final boolean keep = restyle && !ambient && wall != null && wall.hasImage()
                && shade != null && heroScrim != null && atmosphere != null;
        final HeroState replay = keep ? lastHero : null;
        // Settings is opened from the gear: after a restyle, focus goes back to the same top-bar button
        // (not to More info, which would start the spotlight turning behind the Settings panel).
        final int barFocus = restyle ? topBarBtns.indexOf(getCurrentFocus()) : -1;
        if (keep) {
            for (int i = root.getChildCount() - 1; i >= 0; i--) {
                View c = root.getChildAt(i);
                if (c != wall && c != shade && c != heroScrim && c != atmosphere) root.removeViewAt(i);
            }
        } else {
            root.removeAllViews();
            root.setBackgroundColor(V.BG);
            wall = null;
            shadeLevel = 1f;
        }
        heroKey = null;
        displayedHeroKey = null;
        displayedTrendItem = null;
        ambient = false;
        ambientArtToken++;
        ambientArtShown = false;
        U.MAIN.removeCallbacks(ambientArtTick);
        U.MAIN.removeCallbacks(ambientShiftTick);
        V.artAccent = null;

        if (!keep) {
            wall = new HeroWall(this);
            wall.setDriftMs(24000);
            root.addView(wall, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        }
        Glass.setSource(wall);
        liveVideo = null;
        livePlaying = false;
        evening = eveningNow();
        wall.setTone(evening ? 1f : 0f);

        if (!keep) {
            shade = new Shade(this);
            root.addView(shade, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            shade.set(V.BG, null);

            // Localized soft scrim behind hero text when brighter service backdrops are active
            heroScrim = new View(this);
            heroScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.BL_TR,
                    new int[] {0xB80A0C10, 0x550A0C10, 0x000A0C10}));
            heroScrim.setAlpha(0f);
            root.addView(heroScrim, U.flp(V.dp(660), V.dp(340), Gravity.BOTTOM | Gravity.START));

            // 30fps Canvas ambient weather & seasonal Atmosphere layer (behind UI pills & text)
            atmosphere = new AtmosphereView(this);
            root.addView(atmosphere, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        }

        ui = new FrameLayout(this);
        root.addView(ui, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        // Clear over the top half, then darkening under the hero and shelves so their text stays readable.
        shelvesScrim = new View(this);
        shelvesScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0x0006080C, 0x0006080C, 0x0006080C, 0x5C06080C, 0x8006080C, 0x9406080C}));
        shelvesScrim.setAlpha(0f);
        ui.addView(shelvesScrim, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        Glass.clearHosts();
        buildTopBar();
        if (mediaSnap != null) updateNowPlayingPill(mediaSnap);

        buildAmbientOverlay();
        detachLyricsAmbient();
        releaseSpotifyLogo();
        shelvesArtCleared = false;

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        ui.addView(col, U.flp(U.MATCH, U.WRAP, Gravity.BOTTOM, 0, 0, 0, 0));
        col.setPadding(0, 0, 0, V.dp(22 + (EDGE - 48) / 2));
        cinemaDock = prefs.getBoolean(U.P_CINEMA_DOCK, true);
        buildHero(col);
        shelvesOpen = false;
        dockArea = null; dockRow = null; shelvesBox = null; dockCaption = null; dockPillView = null; dockSnow = null; heroGap = null;
        if (cinemaDock) {
            heroGap = space(18);
            col.addView(heroGap);
            buildCinemaDock(col);
        } else {
            heroGap = space(18);
            col.addView(heroGap);
            buildContinue(col);
            buildXperience(col);
            buildWatchlist(col);
            buildMusic(col);
            if (prefs.getBoolean(U.P_APPS_FIRST, true)) {
                buildApps(col);
                col.addView(space(14));
                buildServices(col);
            } else {
                buildServices(col);
                col.addView(space(14));
                buildApps(col);
            }
        }
        V.unclip(root);
        if (shelvesScroll != null) {
            shelvesScroll.setClipChildren(true);
            shelvesScroll.setClipToPadding(true);
        }
        detailsSheet = new DetailsSheet(this, root, true, () -> {
            // Opened from Search and closed with Back: return to the search results, not to Home.
            boolean backToSearch = searchUnderDetails && searchSheet != null && detailsSheet != null && detailsSheet.closedByBack();
            searchUnderDetails = false;
            if (backToSearch) {
                lastDetailsFocus = null;
                lastDetailsRow = null;
                searchSheet.reopen();
                updateAtmospherePause();
                return;
            }
            updateAtmospherePause();
            View target = detailsReturnTarget();
            lastDetailsFocus = null;
            lastDetailsRow = null;
            if (target != null) target.post(target::requestFocus);
        });
        searchSheet = new SearchSheet(this, root, new SearchSheet.Callbacks() {
            @Override public List<Apps.App> installedApps() { return apps; }
            @Override public void onVoiceRequest() { startVoiceSearch(); }
            @Override public void onOpenTitle(Nuvio.Item item) { openDetails(item); searchUnderDetails = true; }
            @Override public void onOpenPerson(long id, String name, String photoUrl, String role) {
                View f = getCurrentFocus();
                lastDetailsFocus = f != null && f.isAttachedToWindow() ? f : searchBtn != null ? searchBtn : spotBtn;
                if (detailsSheet != null) detailsSheet.showPerson(id, name, photoUrl, role);
                searchUnderDetails = true;
                updateAtmospherePause();
            }
            @Override public void onDismiss() {
                updateAtmospherePause();
                View target = searchBtn != null ? searchBtn : spotBtn;
                if (target != null) target.post(target::requestFocus);
            }
        });
        glassMenu = new GlassMenu(this, root, this::updateAtmospherePause);
        profileOverlay = new ProfileOverlay(this, root, new ProfileOverlay.Listener() {
            @Override public void onSelected(Profiles.Profile profile, boolean changed) {
                updateAtmospherePause();
                if (changed) handleProfileChange(true);
                else focusDefault();
            }
            @Override public void onManage() {
                updateAtmospherePause();
                Intent i = new Intent(HomeActivity.this, SettingsActivity.class);
                i.putExtra(SettingsActivity.EXTRA_PAGE, "profiles");
                startActivity(i);
            }
            @Override public void onAdd() {
                updateAtmospherePause();
                Intent i = new Intent(HomeActivity.this, SettingsActivity.class);
                i.putExtra(SettingsActivity.EXTRA_PAGE, "add_profile");
                startActivity(i);
            }
            @Override public void onClosed() {
                updateAtmospherePause();
                if (profileBtn != null && profileBtn.getVisibility() == View.VISIBLE) profileBtn.post(profileBtn::requestFocus);
                else focusDefault();
            }
        });
        if (keep) {
            // The kept shade moves to the new theme's colour; the glow and accent stay with the artwork.
            setAccent(prefs.getBoolean("art_colours", true) ? lastArtRaw : null);
        }
        if (replay == null) showGreeting();
        else if ("greet".equals(replay.key)) showGreeting(true);
        else setHeroNow(replay.key, replay.label, replay.title, replay.logoUrl, replay.line,
                replay.progress, replay.remaining, replay.art, true);
        updateClock();
        updateSleepChip();
        updateAtmosphere();
        loadWeather();
        if (barFocus >= 0 && barFocus < topBarBtns.size()) topBarBtns.get(barFocus).requestFocus();
    }

    /** Where focus goes when Details closes: the tile it was opened from. If Continue watching or the Watchlist was
     *  redrawn meanwhile (Nuvio refreshed), the same title in that row, else the tile in its place. */
    private View detailsReturnTarget() {
        View t = lastDetailsFocus;
        if (t != null && t.isAttachedToWindow() && t.isShown()) return t;
        ViewGroup row = lastDetailsRow;
        if (row != null && row.isAttachedToWindow() && row.isShown() && row.getChildCount() > 0) {
            View same = lastDetailsTag == null ? null : row.findViewWithTag(lastDetailsTag);
            if (same != null && same.getParent() == row) return same;
            if (lastDetailsIndex >= 0) return row.getChildAt(Math.min(lastDetailsIndex, row.getChildCount() - 1));
        }
        if (cinemaDock && shelvesOpen) { View s = firstShelfItem(); if (s != null) return s; }
        return spotBtn;
    }

    /** The open details sheet was opened from Search (which waits, hidden, to come back on Back). */
    private boolean searchUnderDetails;

    /** The row a Details sheet was opened from, with the tile's tag and place, to find it again after a redraw. */
    private ViewGroup lastDetailsRow;
    private Object lastDetailsTag;
    private int lastDetailsIndex;

    private void openDetails(Nuvio.Item item) {
        if (item == null || detailsSheet == null) return;
        searchUnderDetails = false;
        View f = getCurrentFocus();
        lastDetailsFocus = (f != null && f.isAttachedToWindow()) ? f : spotBtn;
        lastDetailsRow = f != null && f.getParent() instanceof ViewGroup ? (ViewGroup) f.getParent() : null;
        lastDetailsTag = f == null ? null : f.getTag();
        lastDetailsIndex = lastDetailsRow == null ? -1 : lastDetailsRow.indexOfChild(f);
        detailsSheet.show(item);
        updateAtmospherePause();
    }

    /** Updates live Atmosphere particles, top-bar holiday greeting, and Cinema Dock snow rim. */
    private void updateAtmosphere() {
        int mode = prefs.getInt(U.P_ATMOSPHERE, AtmosphereView.MODE_OFF);
        int eff = AtmosphereView.resolveEffect(mode, lastWeatherCode, lastWeatherCode >= 0, lastWeatherDay);
        if (atmosphere != null) atmosphere.setEffect(eff);
        String greet = AtmosphereView.specialGreeting(mode);
        boolean showGreet = !TextUtils.isEmpty(greet);
        if (atmoGreetingDiv != null) atmoGreetingDiv.setVisibility(showGreet ? View.VISIBLE : View.GONE);
        if (atmoGreeting != null) {
            atmoGreeting.setText(showGreet ? greet : "");
            atmoGreeting.setVisibility(showGreet ? View.VISIBLE : View.GONE);
        }
        if (dockSnow != null) {
            dockSnow.setAlpha(AtmosphereView.hasSnowRim(eff) ? 255 : 0);
            if (dockPillView != null) dockPillView.invalidate();
        }
        updateAtmospherePause();
    }

    private void updateAtmospherePause() {
        if (atmosphere == null) return;
        boolean pause = !started || ambient || isLyricsAmbientOpen()
                || (profileOverlay != null && profileOverlay.isOpen())
                || (detailsSheet != null && detailsSheet.isOpen())
                || (searchSheet != null && searchSheet.isOpen());
        atmosphere.setPaused(pause, started);
    }

    private View space(float dp) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, V.dp(dp)));
        return v;
    }

    // ------------------------------------------------------------------ top bar

    /** Dark hairline that keeps the top bar's clear glass visible over bright artwork. */
    private static final int TOP_BAR_EDGE = 0x2E000000;
    /** Dark tint shared by the clock capsule, the sleep chip and the round top-bar buttons: enough that white text
     *  and icons stay readable over a bright sky or poster (the old 2% glass all but vanished there). */
    private static final int TOP_GLASS = 0x9E0E131D;

    /** Focused glass button (sleep chip, round top-bar buttons, the spotlight's More info): lighter glass + ring. */
    private static GradientDrawable focusGlass(float radiusPx) {
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {0x28FFFFFF, 0x760C1018});
        g.setCornerRadius(radiusPx);
        g.setStroke(Math.max(1, V.dp(1.5f)), V.FOCUS);
        return g;
    }

    private void buildTopBar() {
        final float barH = 28;
        FrameLayout bar = new FrameLayout(this);
        bar.setClipChildren(false);
        ui.addView(bar, U.flp(U.MATCH, V.dp(barH), Gravity.TOP, 0, 0, 0, 0));
        ((FrameLayout.LayoutParams) bar.getLayoutParams()).topMargin = V.dp(26 + (EDGE - 48) / 2);
        bar.setPadding(V.dp(EDGE), 0, V.dp(EDGE), 0);

        // Left: compact Apple-style liquid-glass capsule (clock + weather)
        LinearLayout cap = U.row(this);
        cap.setGravity(Gravity.CENTER_VERTICAL);
        cap.setPadding(V.dp(13), 0, V.dp(14), 0);
        Glass.Panel capGlass = new Glass.Panel(cap, V.dp(barH / 2f) / U.k, TOP_GLASS, 14);
        capGlass.setEdge(TOP_BAR_EDGE);
        cap.setBackground(capGlass);
        cap.setElevation(0f);
        clock = V.text(this, "", 13.5f, 600, V.TEXT);
        clock.setLetterSpacing(0.01f);
        clock.setShadowLayer(V.dpf(3), 0, V.dpf(1), 0x80000000);
        cap.addView(clock);
        weatherDivider = new View(this);
        weatherDivider.setBackgroundColor(0x3DFFFFFF);
        weatherDivider.setVisibility(View.GONE);
        cap.addView(weatherDivider, lp(V.dp(1), V.dp(12), 10, 0, 9, 0));
        weatherIcon = new WeatherGlyph(this);
        weatherIcon.setVisibility(View.GONE);
        cap.addView(weatherIcon, lp(V.dp(16), V.dp(16), 0, 0, 5, 0));
        weatherText = V.text(this, "", 13, 600, V.TEXT);
        weatherText.setShadowLayer(V.dpf(3), 0, V.dpf(1), 0x80000000);
        cap.addView(weatherText);
        atmoGreetingDiv = new View(this);
        atmoGreetingDiv.setBackgroundColor(0x3DFFFFFF);
        atmoGreetingDiv.setVisibility(View.GONE);
        cap.addView(atmoGreetingDiv, lp(V.dp(1), V.dp(12), 10, 0, 9, 0));
        atmoGreeting = V.text(this, "", 10.5f, 600, 0xF2FFE6B8);
        atmoGreeting.setSingleLine(true);
        atmoGreeting.setShadowLayer(V.dpf(3), 0, V.dpf(1), 0x80000000);
        atmoGreeting.setVisibility(View.GONE);
        cap.addView(atmoGreeting);
        LinearLayout left = U.row(this);
        left.setGravity(Gravity.CENTER_VERTICAL);
        left.setClipChildren(false);
        left.addView(cap, new LinearLayout.LayoutParams(U.WRAP, V.dp(barH)));
        // Sleep timer: interactive moon capsule with the target time (only while a timer is set).
        sleepChip = U.row(this);
        sleepChip.setId(View.generateViewId());
        sleepChip.setFocusable(true);
        sleepChip.setFocusableInTouchMode(true);
        sleepChip.setContentDescription("Sleep timer");
        sleepChip.setGravity(Gravity.CENTER_VERTICAL);
        sleepChip.setPadding(V.dp(11), 0, V.dp(12), 0);
        final Glass.Panel sleepGlass = new Glass.Panel(sleepChip, V.dp(barH / 2f) / U.k, TOP_GLASS, 14);
        sleepGlass.setEdge(TOP_BAR_EDGE);
        sleepChip.setBackground(sleepGlass);
        sleepChip.setOnFocusChangeListener((v, has) -> {
            sleepChip.setBackground(has ? focusGlass(V.dpf(barH / 2f)) : sleepGlass);
            sleepChip.animate().scaleX(has ? V.FOCUS_ZOOM : 1f).scaleY(has ? V.FOCUS_ZOOM : 1f).setDuration(V.FOCUS_MS).start();
        });
        sleepChip.setOnClickListener(v -> openSleepMenu());
        Icon moonIcon = new Icon(this, Icon.MOON);
        moonIcon.setColor(V.TEXT);
        moonIcon.setShadow(V.dpf(3), V.dpf(1), 0x80000000);
        sleepChip.addView(moonIcon, lp(V.dp(13), V.dp(13), 0, 0, 6, 0));
        sleepChipText = V.text(this, "", 13.5f, 600, V.TEXT);
        sleepChipText.setShadowLayer(V.dpf(3), 0, V.dpf(1), 0x80000000);
        sleepChip.addView(sleepChipText);
        sleepChip.setVisibility(View.GONE);
        left.addView(sleepChip, lp(U.WRAP, V.dp(barH), 8, 0, 0, 0));
        bar.addView(left, U.flp(U.WRAP, V.dp(barH), Gravity.START | Gravity.CENTER_VERTICAL));

        // Right: ultra-clear Liquid Glass circular icon buttons aligned with the left capsule
        LinearLayout right = U.row(this);
        right.setGravity(Gravity.CENTER_VERTICAL);
        right.setClipChildren(false);
        topBarBtns.clear();
        topBarBtns.add(sleepChip);

        // Now Playing Liquid Glass pill (visible while Spotify / allowlisted session is active)
        nowPlayingPill = U.row(this);
        nowPlayingPill.setId(View.generateViewId());
        nowPlayingPill.setFocusable(true);
        nowPlayingPill.setFocusableInTouchMode(true);
        nowPlayingPill.setGravity(Gravity.CENTER_VERTICAL);
        nowPlayingPill.setPadding(V.dp(5), 0, V.dp(11), 0);
        nowPlayingPill.setContentDescription("Now Playing (OK Play/Pause, Left/Right Skip, Up or hold OK for Lyrics)");
        final Glass.Panel npGlass = new Glass.Panel(nowPlayingPill, V.dp(barH / 2f) / U.k, TOP_GLASS, 14);
        npGlass.setEdge(TOP_BAR_EDGE);
        nowPlayingPill.setBackground(npGlass);
        npArtIv = V.image(this, ImageView.ScaleType.CENTER_CROP);
        FrameLayout npArtBox = new FrameLayout(this);
        npArtBox.setBackground(V.shape(0x28FFFFFF, 9, 0));
        V.round(npArtBox, 9);
        npArtBox.addView(npArtIv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        nowPlayingPill.addView(npArtBox, lp(V.dp(18), V.dp(18), 0, 0, 7, 0));
        npStateTxt = V.text(this, "\u25B6", 9.5f, 700, V.accent());
        npStateTxt.setSingleLine(true);
        nowPlayingPill.addView(npStateTxt, lp(U.WRAP, U.WRAP, 0, 0, 5, 0));
        npLabel = V.text(this, "", 11f, 600, V.TEXT);
        npLabel.setMaxWidth(V.dp(175));
        npLabel.setShadowLayer(V.dpf(3), 0, V.dpf(1), 0x80000000);
        V.ellipsize(npLabel);
        nowPlayingPill.addView(npLabel, new LinearLayout.LayoutParams(U.WRAP, U.WRAP));
        nowPlayingPill.setOnFocusChangeListener((v, has) -> {
            nowPlayingPill.setBackground(has ? focusGlass(V.dpf(barH / 2f)) : npGlass);
            nowPlayingPill.animate().scaleX(has ? V.FOCUS_ZOOM : 1f).scaleY(has ? V.FOCUS_ZOOM : 1f).setDuration(V.FOCUS_MS).start();
            V.marquee(npLabel, has);
        });
        nowPlayingPill.setOnClickListener(v -> {
            MediaBridgeService.togglePlayPause();
            nowPlayingPill.animate().scaleX(0.95f).scaleY(0.95f).setDuration(75).withEndAction(() ->
                    nowPlayingPill.animate().scaleX(nowPlayingPill.hasFocus() ? V.FOCUS_ZOOM : 1f)
                            .scaleY(nowPlayingPill.hasFocus() ? V.FOCUS_ZOOM : 1f).setDuration(110).start()).start();
        });
        nowPlayingPill.setOnLongClickListener(v -> {
            enterLyricsAmbient();
            return true;
        });
        nowPlayingPill.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_UP) {
                enterLyricsAmbient();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                MediaBridgeService.skipPrevious();
                nudge(nowPlayingPill, false);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                MediaBridgeService.skipNext();
                nudge(nowPlayingPill, true);
                return true;
            }
            return false;
        });
        nowPlayingPill.setVisibility(View.GONE);
        topBarBtns.add(nowPlayingPill);
        right.addView(nowPlayingPill, lp(U.WRAP, V.dp(barH), 0, 0, 8, 0));

        showHdmi = hasHdmiInput();
        profileAvatarView = new AvatarArt.AvatarView(this);
        profileBtn = glassProfileButton(profileAvatarView, barH, v -> {
            if (profileOverlay != null) { profileOverlay.show(false); updateAtmospherePause(); }
        });
        profileBtn.setId(View.generateViewId());
        topBarBtns.add(profileBtn);
        right.addView(profileBtn, lp(V.dp(barH), V.dp(barH), 0, 0, 8, 0));

        searchBtn = glassIconButton(new Icon(this, Icon.SEARCH), "Search", barH, v -> {
            if (searchSheet != null) { searchSheet.show(); updateAtmospherePause(); }
        });
        topBarBtns.add(searchBtn);
        searchBtn.setId(View.generateViewId());
        sleepChip.setNextFocusLeftId(sleepChip.getId());
        right.addView(searchBtn, new LinearLayout.LayoutParams(V.dp(barH), V.dp(barH)));
        refreshProfileChip();
        if (showHdmi) {
            View hdmiBtn = glassIconButton(new Icon(this, Icon.HDMI), "HDMI", barH, v -> openHdmi());
            topBarBtns.add(hdmiBtn);
            right.addView(hdmiBtn, lp(V.dp(barH), V.dp(barH), 8, 0, 0, 0));
        }
        settingsGearIcon = new Icon(this, Icon.GEAR);
        View settingsBtn = glassIconButton(settingsGearIcon, "Vesper settings", barH, v -> startActivity(new Intent(this, SettingsActivity.class)));
        settingsBtnView = (FrameLayout) settingsBtn;
        settingsCustomIcon = V.image(this, ImageView.ScaleType.CENTER_CROP);
        settingsCustomIcon.setVisibility(View.GONE);
        settingsBtnView.addView(settingsCustomIcon, U.flp(V.dp(20), V.dp(20), Gravity.CENTER));
        settingsUpdateDot = new View(this);
        settingsUpdateDot.setBackground(V.shape(V.cinemaAccent(), 3.5f, 0xCC0A0D14));
        settingsUpdateDot.setVisibility(View.GONE);
        settingsBtnView.addView(settingsUpdateDot, U.flp(V.dp(6.5f), V.dp(6.5f), Gravity.TOP | Gravity.END, 0, 5, 5, 0));
        refreshSettingsButtonIcon();
        refreshUpdateBadge();
        topBarBtns.add(settingsBtn);
        settingsBtn.setId(View.generateViewId());
        settingsBtn.setNextFocusRightId(settingsBtn.getId());
        right.addView(settingsBtn, lp(V.dp(barH), V.dp(barH), 8, 0, 0, 0));
        bar.addView(right, U.flp(U.WRAP, V.dp(barH), Gravity.END | Gravity.CENTER_VERTICAL));
    }

    private FrameLayout settingsBtnView;
    private Icon settingsGearIcon;
    private ImageView settingsCustomIcon;
    private View settingsUpdateDot;
    private ProfileOverlay profileOverlay;
    private FrameLayout profileBtn;
    private AvatarArt.AvatarView profileAvatarView;
    private String shownProfileId = Profiles.DEFAULT_ID;
    private int shownProfileRev;
    private int shownRestoreGen;
    private boolean restoreReloadQueued;
    private final Runnable restoreReload = () -> handleProfileChange(false);
    private static boolean coldStartWakeHandled;
    /** When the TV woke (elapsedRealtime), 0 = no pending "who's watching?" ask. */
    private long wakeAt;
    private boolean resumed;
    private boolean screenOnReg;
    private final BroadcastReceiver screenOnRx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            if (!Intent.ACTION_SCREEN_ON.equals(i.getAction())) return;
            wakeAt = Math.max(1L, SystemClock.elapsedRealtime());
            // Home may already be resumed when the broadcast lands (it can come after onResume): ask now.
            if (resumed) {
                U.MAIN.removeCallbacks(wakePicker);
                U.MAIN.post(wakePicker);
            }
        }
    };
    /** Shows "Who's watching?" once per TV start/wake, only while Home is in front and the wake is recent. */
    private final Runnable wakePicker = () -> {
        if (wakeAt == 0 || !resumed || isFinishing() || isDestroyed()) return; // not in front: next onResume
        boolean fresh = Profiles.Wake.isFresh(wakeAt, SystemClock.elapsedRealtime());
        wakeAt = 0;
        if (!fresh || !Profiles.isMultiProfile(this) || !prefs.getBoolean(U.P_PROFILE_WAKE, false)) return;
        if (profileOverlay == null || profileOverlay.isOpen()) return;
        profileOverlay.show(true);
        updateAtmospherePause();
    };

    private FrameLayout glassProfileButton(AvatarArt.AvatarView av, float barH, View.OnClickListener click) {
        final FrameLayout b = new FrameLayout(this);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setContentDescription("Switch profile");
        final Glass.Panel gp = new Glass.Panel(b, V.dp(barH / 2f) / U.k, TOP_GLASS, 14);
        gp.setEdge(TOP_BAR_EDGE);
        b.setBackground(gp);
        // The avatar fills the glass button (inset just enough for the focus rim) in see-through glass colours,
        // so it reads as one more glass button next to Search and Settings rather than a solid disc inside one.
        av.setGlass(true);
        float avDp = barH - 3f;
        b.addView(av, U.flp(V.dp(avDp), V.dp(avDp), Gravity.CENTER));
        b.setOnFocusChangeListener((v, has) -> {
            b.setBackground(has ? focusGlass(V.dpf(barH / 2f)) : gp);
            b.animate().scaleX(has ? V.FOCUS_ZOOM : 1f).scaleY(has ? V.FOCUS_ZOOM : 1f).setDuration(V.FOCUS_MS).start();
        });
        b.setOnClickListener(click);
        return b;
    }

    private void refreshProfileChip() {
        if (profileBtn == null || profileAvatarView == null) return;
        boolean multi = Profiles.isMultiProfile(this);
        profileBtn.setVisibility(multi ? View.VISIBLE : View.GONE);
        if (multi) {
            Profiles.Profile active = Profiles.active(this);
            profileAvatarView.bind(this, active);
            profileBtn.setContentDescription("Profile: " + (active == null ? "" : active.name));
            if (searchBtn != null) {
                profileBtn.setNextFocusRightId(searchBtn.getId());
                searchBtn.setNextFocusLeftId(profileBtn.getId());
            }
        }
        updateTopBarFocusLinks();
    }

    private void updateTopBarFocusLinks() {
        boolean multi = profileBtn != null && profileBtn.getVisibility() == View.VISIBLE;
        boolean npOn = nowPlayingPill != null && nowPlayingPill.getVisibility() == View.VISIBLE;
        boolean sleepOn = sleepChip != null && sleepChip.getVisibility() == View.VISIBLE;
        View firstRight = multi ? profileBtn : searchBtn;
        if (firstRight == null) return;
        if (npOn) {
            firstRight.setNextFocusLeftId(nowPlayingPill.getId());
            if (sleepOn) sleepChip.setNextFocusRightId(nowPlayingPill.getId());
        } else {
            firstRight.setNextFocusLeftId(sleepOn ? sleepChip.getId() : firstRight.getId());
            if (sleepOn) sleepChip.setNextFocusRightId(firstRight.getId());
        }
    }

    private boolean isLyricsAmbientOpen() {
        return lyricsAmbient != null && lyricsAmbient.isOpen();
    }

    private boolean anyModalOpen() {
        return (profileOverlay != null && profileOverlay.isOpen())
                || (glassMenu != null && glassMenu.isOpen())
                || (detailsSheet != null && detailsSheet.isOpen())
                || (searchSheet != null && searchSheet.isOpen());
    }

    private void resetLyricsIdleTimer() {
        U.MAIN.removeCallbacks(lyricsIdleTick);
        if (!started || ambient || isLyricsAmbientOpen() || anyModalOpen()) return;
        if (prefs == null || !prefs.getBoolean(U.P_LYRICS_AMBIENT, true)) return;
        if (!MediaBridgeService.isPlaying()) return;
        U.MAIN.postDelayed(lyricsIdleTick, LYRICS_IDLE_MS);
    }

    private void onMediaSnapshotChanged(MediaBridgeService.Snapshot snap) {
        if (isDestroyed()) return;
        mediaSnap = snap;
        updateNowPlayingPill(snap);
        if (lyricsAmbient != null && lyricsAmbient.isOpen()) {
            lyricsAmbient.updateSnapshot(snap);
        }
        resetLyricsIdleTimer();
    }

    private void updateNowPlayingPill(MediaBridgeService.Snapshot snap) {
        if (nowPlayingPill == null || npLabel == null || npStateTxt == null) return;
        boolean active = snap != null && snap.isActive();
        if (!active) {
            boolean wasFocused = nowPlayingPill.hasFocus();
            nowPlayingPill.setVisibility(View.GONE);
            npArtKey = "";
            if (npArtIv != null) npArtIv.setImageDrawable(null);
            updateTopBarFocusLinks();
            if (wasFocused) {
                if (searchBtn != null) searchBtn.requestFocus();
                else focusDefault();
            }
            return;
        }
        boolean wasHidden = nowPlayingPill.getVisibility() != View.VISIBLE;
        nowPlayingPill.setVisibility(View.VISIBLE);
        npStateTxt.setText(snap.isPlaying() ? "\u25B6" : "\u275A\u275A");
        npStateTxt.setTextColor(snap.isPlaying() ? V.cinemaAccent() : U.alpha(V.TEXT, 0.72f));
        String txt = TextUtils.isEmpty(snap.artist) ? snap.title : (snap.title + " \u00b7 " + snap.artist);
        npLabel.setText(txt);
        String artKey = snap.trackKey() + "|" + snap.artUri + "|" + (snap.artBitmap != null ? snap.artBitmap.hashCode() : 0);
        if (!artKey.equals(npArtKey)) {
            npArtKey = artKey;
            if (snap.artBitmap != null && !snap.artBitmap.isRecycled()) {
                npArtIv.setImageBitmap(snap.artBitmap);
            } else if (!TextUtils.isEmpty(snap.artUri)) {
                final String expected = artKey;
                Img.load(this, snap.artUri, V.dp(36), bm -> {
                    if (bm != null && expected.equals(npArtKey) && npArtIv != null) npArtIv.setImageBitmap(bm);
                });
            } else {
                npArtIv.setImageDrawable(null);
            }
        }
        if (wasHidden) updateTopBarFocusLinks();
    }

    private void enterLyricsAmbient() {
        MediaBridgeService.Snapshot snap = mediaSnap != null ? mediaSnap : MediaBridgeService.current();
        if (root == null || snap == null || !snap.isActive()) return;
        U.MAIN.removeCallbacks(lyricsIdleTick);
        stopLivePreview();
        focusVideo.stop();
        if (ambient) exitAmbient(false);
        Glass.stop();
        if (lyricsAmbient == null) {
            lyricsAmbient = new LyricsAmbientView(this, () -> {
                lastInput = System.currentTimeMillis();
                updateAtmospherePause();
                if (started && wall != null) Glass.start();
                resetLyricsIdleTimer();
                if (getCurrentFocus() == null) focusDefault();
            });
            lyricsAmbient.setOnHidden(this::detachLyricsAmbient);
            root.addView(lyricsAmbient, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        }
        lyricsAmbient.show(snap);
        updateAtmospherePause();
    }

    private void exitLyricsAmbient(boolean animate) {
        if (lyricsAmbient != null) {
            lyricsAmbient.hide(animate);
            if (!animate) detachLyricsAmbient();
        }
        lastInput = System.currentTimeMillis();
        updateAtmospherePause();
        if (started && wall != null) Glass.start();
        resetLyricsIdleTimer();
    }

    /** Detaches LyricsAmbientView and recycles its blurred backdrop & art so 0 overlay views/bitmaps stay retained. */
    private void detachLyricsAmbient() {
        LyricsAmbientView v = lyricsAmbient;
        if (v == null) return;
        lyricsAmbient = null;
        v.setOnHidden(null);
        v.hide(false);
        v.releaseBitmaps();
        if (v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
    }

    private void handleProfileChange(boolean toastIfSwitched) {
        U.MAIN.removeCallbacks(restoreReload);
        restoreReloadQueued = false;
        int rev = Profiles.revision(this);
        String nextId = Profiles.activeId(this);
        int restoreGen = Backup.restoreGeneration();
        boolean switched = !nextId.equals(shownProfileId);
        // A restore replaces Watchlist, theme, For you and the rest even when the active profile stays the same.
        boolean restored = restoreGen != shownRestoreGen;
        shownProfileRev = rev;
        shownProfileId = nextId;
        shownRestoreGen = restoreGen;
        refreshProfileChip();
        if (!switched && !restored) {
            // Avatar/name/count changed: re-filter Continue watching in case we went 1 -> 2 profiles
            nuvioSig = null;
            loadNuvio();
            return;
        }
        Profiles.Profile active = Profiles.active(this);
        V.loadTheme(this);
        Streaming.clearMemCache();
        if (restored) U.clearNuvioCache(); // the player app may have changed too
        fyItems.clear();
        fyPending = null;
        fyKeys = null;
        fyDayIndex = -1;
        ForYou.Result cachedFy = ForYou.loadCached(this);
        fyItems.addAll(cachedFy.items);
        fyKeys = keysOf(fyItems);
        if (cachedFy.dayIndex > 0) fyDayIndex = cachedFy.dayIndex;
        trendLogos.clear();
        trendIdx = 0;
        trendBatch = -1;
        trendFailAt = 0;
        nuvioSig = null;
        traktWatchlist = null;
        spotifyShelf = null;
        spotifyLoading = false;
        build(true);
        if (started) startBackground();
        fillRows();
        loadNuvio();
        if (trendInFlight) trendReloadQueued = true;
        else loadTrending();
        loadForYou();
        // Atmosphere follows the profile; build(true) keeps the same layer, so set the new profile's effect here.
        updateAtmosphere();
        if (restored) {
            // A restore also brings back TV-wide settings that a profile switch never touches.
            loadApps();
            refreshSettingsButtonIcon();
            updateClock();
            updateSleepChip();
            updateEvening(true);
            weatherAt = 0;
            weatherOkAt = 0;
            weatherFails = 0;
            if (weatherInFlight) weatherReloadQueued = true;
            else loadWeather();
        }
        // Only between profiles: turning profiles off also changes the active id, but nobody switched.
        if (switched && !restored && toastIfSwitched && active != null && Profiles.isMultiProfile(this)) {
            Toast.makeText(this, "Switched to " + active.name, Toast.LENGTH_SHORT).show();
        }
    }

    private void refreshUpdateBadge() {
        if (settingsUpdateDot == null) return;
        boolean show = prefs != null && prefs.getBoolean(U.P_AUTO_UPD_CHECK, true) && Updater.hasUpdate(this);
        settingsUpdateDot.setBackground(V.shape(V.cinemaAccent(), 3.5f, 0xCC0A0D14));
        settingsUpdateDot.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void refreshSettingsButtonIcon() {
        if (settingsGearIcon == null || settingsCustomIcon == null) return;
        Drawable custom = Apps.loadCustomIcon(this, Apps.ICON_SETTINGS);
        if (custom != null) {
            settingsCustomIcon.setImageDrawable(custom);
            settingsCustomIcon.setVisibility(View.VISIBLE);
            settingsGearIcon.setVisibility(View.GONE);
        } else {
            settingsCustomIcon.setImageDrawable(null);
            settingsCustomIcon.setVisibility(View.GONE);
            settingsGearIcon.setVisibility(View.VISIBLE);
        }
    }

    private void startVoiceSearch() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            try {
                requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, REQ_MIC_PERM);
            } catch (Throwable t) {
                Toast.makeText(this, "Allow microphone permission in App info for voice search", Toast.LENGTH_LONG).show();
            }
            return;
        }
        if (searchSheet != null && android.speech.SpeechRecognizer.isRecognitionAvailable(this)) {
            searchSheet.toggleVoiceListening();
            return;
        }
        try {
            Intent vi = new Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            vi.putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            vi.putExtra(android.speech.RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
            vi.putExtra(android.speech.RecognizerIntent.EXTRA_MAX_RESULTS, 5);
            vi.putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Search movies, series, actors or apps");
            startActivityForResult(vi, REQ_VOICE);
        } catch (Throwable t) {
            Toast.makeText(this, "Voice search isn't available — type in the search box", Toast.LENGTH_SHORT).show();
        }
    }

    private void initWallWidth() {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            WALL_W = mi.totalMem >= (3L << 30) ? 1920 : 1280;
        } catch (Throwable ignored) {
            WALL_W = 1280;
        }
    }

    private boolean hasHdmiInput() {
        if (U.isXgimi()) return true;
        try {
            TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
            if (tim != null) for (TvInputInfo info : tim.getTvInputList()) {
                if (info.isPassthroughInput() && info.getType() == TvInputInfo.TYPE_HDMI) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /** Original clear navigation glass with Cinema Glass's neutral focus edge. */
    private View glassIconButton(final Icon icon, String label, final float sizeDp, View.OnClickListener onClick) {
        final FrameLayout b = new FrameLayout(this);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setContentDescription(label);
        final float r = sizeDp / 2f;
        final Glass.Panel glassBg = new Glass.Panel(b, V.dp(r) / U.k, TOP_GLASS, 14);
        glassBg.setEdge(TOP_BAR_EDGE);
        b.setBackground(glassBg);
        b.setElevation(0f);
        // Same 12dp glyph as before; the padding gives its shadow room so it is not cut off.
        icon.setPadding(V.dp(3), V.dp(3), V.dp(3), V.dp(3));
        b.addView(icon, U.flp(V.dp(18), V.dp(18), Gravity.CENTER));
        icon.setColor(V.TEXT);
        icon.setShadow(V.dpf(3), V.dpf(1), 0x80000000); // same shadow as the clock text
        b.setOnFocusChangeListener((v, has) -> {
            b.setBackground(has ? focusGlass(V.dpf(r)) : glassBg);
            b.animate().scaleX(has ? V.FOCUS_ZOOM : 1f).scaleY(has ? V.FOCUS_ZOOM : 1f).setDuration(V.FOCUS_MS).start();
        });
        b.setOnClickListener(onClick);
        return b;
    }

    private LinearLayout.LayoutParams lp(int w, int h, float l, float t, float r, float b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(V.dp(l), V.dp(t), V.dp(r), V.dp(b));
        return p;
    }

    // ------------------------------------------------------------------ hero

    private void buildHero(LinearLayout col) {
        hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(V.dp(EDGE), 0, V.dp(EDGE), 0);
        heroLabel = V.caps(this, "", 10, V.cinemaAccent());
        heroLabel.setShadowLayer(V.dpf(8), 0, V.dpf(1.5f), 0xB3000000);
        hero.addView(heroLabel);
        heroLogo = V.image(this, ImageView.ScaleType.FIT_START);
        heroLogo.setAdjustViewBounds(true);
        heroLogo.setMaxHeight(V.dp(92));
        heroLogo.setMaxWidth(V.dp(440));
        heroLogo.setVisibility(View.GONE);
        hero.addView(heroLogo, lp(U.WRAP, U.WRAP, 0, 8, 0, 0));
        heroTitle = V.text(this, "", 42, 800, V.TEXT);
        heroTitle.setLetterSpacing(-0.03f);
        heroTitle.setMaxLines(2);
        heroTitle.setEllipsize(TextUtils.TruncateAt.END);
        heroTitle.setLineSpacing(0, 0.94f);
        heroTitle.setMaxWidth(V.dp(560));
        heroTitle.setShadowLayer(V.dpf(12), 0, V.dpf(2.5f), 0xBF000000);
        hero.addView(heroTitle, lp(U.WRAP, U.WRAP, 0, 6, 0, 0));
        heroLine = V.text(this, "", 13.5f, 400, U.alpha(V.TEXT, 0.85f));
        V.ellipsize(heroLine);
        heroLine.setMaxWidth(V.dp(560));
        heroLine.setShadowLayer(V.dpf(8), 0, V.dpf(1.5f), 0xB3000000);
        heroLineRow = U.row(this);
        heroLineRow.setGravity(Gravity.CENTER_VERTICAL);
        heroLineRow.addView(heroLine);
        heroChips = U.row(this);
        heroChips.setGravity(Gravity.CENTER_VERTICAL);
        heroChips.setVisibility(View.GONE);
        heroLineRow.addView(heroChips, lp(U.WRAP, U.WRAP, 10, 0, 0, 0));
        hero.addView(heroLineRow, lp(U.WRAP, U.WRAP, 0, 7, 0, 0));
        heroProgRow = U.row(this);
        FrameLayout track = new FrameLayout(this);
        track.setBackground(V.shape(0x40FFFFFF, 2, 0));
        heroProgFill = new View(this);
        heroProgFill.setBackground(V.shape(V.cinemaAccent(), 2, 0));
        heroProgFill.setPivotX(0);
        track.addView(heroProgFill, new FrameLayout.LayoutParams(V.dp(120), U.MATCH));
        heroProgRow.addView(track, new LinearLayout.LayoutParams(V.dp(120), V.dp(2.5f)));
        heroRemaining = V.text(this, "", 11, 400, U.alpha(V.TEXT, 0.8f));
        heroRemaining.setShadowLayer(V.dpf(8), 0, V.dpf(1.5f), 0xB3000000);
        heroProgRow.addView(heroRemaining, lp(U.WRAP, U.WRAP, 9, 0, 0, 0));
        hero.addView(heroProgRow, lp(U.WRAP, U.WRAP, 0, 9, 0, 0));
        buildSpotlight();
        col.addView(hero, new LinearLayout.LayoutParams(U.MATCH, V.dp(cinemaDock ? 180 : 154)));
        hero.setGravity(Gravity.BOTTOM);
    }

    /** Hero text glides in: old fades out quickly, new fades in and rises 12 dp. */
    private Runnable pendingHero;

    private void setHero(final Object key, final String label, final String title, final String logoUrl, final String line,
                         final float progress, final String remaining, final String art) {
        if (key != null && key.equals(heroKey)) {
            if (pendingHero != null) U.MAIN.removeCallbacks(pendingHero);
            pendingHeroKey = null;
            syncHeroEyebrow(key);
            return;
        }
        if (pendingHero != null) U.MAIN.removeCallbacks(pendingHero);
        pendingHeroKey = key;
        pendingHero = () -> setHeroNow(key, label, title, logoUrl, line, progress, remaining, art, false);
        U.MAIN.postDelayed(pendingHero, heroKey == null && "greet".equals(key) ? 0 : 140);
    }

    /** The hero as last shown, to put back as it was when a theme change rebuilds Home. */
    private static final class HeroState {
        final Object key;
        final String label, title, logoUrl, line, remaining, art;
        final float progress;

        HeroState(Object key, String label, String title, String logoUrl, String line, float progress,
                  String remaining, String art) {
            this.key = key; this.label = label; this.title = title; this.logoUrl = logoUrl; this.line = line;
            this.progress = progress; this.remaining = remaining; this.art = art;
        }
    }
    private HeroState lastHero;
    /** Colour taken from the artwork now shown (null = none, or artwork colours are off). */
    private Integer lastArtRaw;

    /** instant: show the text at once, without the fade out and glide in (a restyle putting back the same title). */
    private void setHeroNow(Object key, String label, String title, String logoUrl, String line,
                            float progress, String remaining, String art, boolean instant) {
        if (key != null && key.equals(heroKey)) return;
        heroKey = key;
        lastHero = new HeroState(key, label, title, logoUrl, line, progress, remaining, art);
        if (key != null && key.equals(pendingHeroKey)) pendingHeroKey = null;
        final int token = ++heroToken;
        final Nuvio.Item renderTrendItem = findTrendItem(key);
        hero.animate().cancel();
        final Runnable apply = () -> {
            if (token != heroToken) return;
            displayedHeroKey = key;
            displayedTrendItem = renderTrendItem;
            heroLabel.setText(label);
            syncHeroEyebrow(key);
            heroLabel.setTextColor(V.cinemaAccent());
            int tLen = title == null ? 0 : title.length();
            float tSp = shelvesOpen ? (tLen > 24 ? 22f : 28f) : (tLen > 30 ? 32f : (tLen > 22 ? 36f : 42f));
            heroTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, V.dpf(tSp));
            heroTitle.setMaxLines(shelvesOpen ? 1 : 2);
            heroTitle.setText(title);
            heroTitle.setVisibility(View.VISIBLE);
            heroLogo.setVisibility(View.GONE);
            heroLogo.setImageDrawable(null);
            heroLine.setText(line == null ? "" : line);
            U.gone(heroLine, TextUtils.isEmpty(line));
            fillHeroChips("svc:live".equals(key) ? liveChips : null);
            U.gone(heroLineRow, TextUtils.isEmpty(line) && heroChips.getVisibility() != View.VISIBLE);
            heroProgRow.setVisibility(progress > 0 || !TextUtils.isEmpty(remaining) ? View.VISIBLE : View.GONE);
            heroProgFill.setScaleX(Math.max(0.01f, progress));
            heroProgFill.setVisibility(progress > 0 ? View.VISIBLE : View.INVISIBLE);
            ((View) heroProgFill.getParent()).setVisibility(progress > 0 ? View.VISIBLE : View.GONE);
            heroRemaining.setText(remaining == null ? "" : remaining);
            boolean isTrend = key instanceof String && ((String) key).startsWith("trend:");
            heroLogo.setMaxHeight(V.dp(shelvesOpen ? 50 : (isTrend ? 86 : 92)));
            if (spotRow != null) {
                spotRow.setVisibility(isTrend || ("greet".equals(key) && needsSetup()) || (spotBtn != null && spotBtn.hasFocus()) ? View.VISIBLE : View.GONE);
            }
            if (instant) {
                hero.setTranslationY(0);
                hero.setAlpha(ambient ? 0f : 1f);
            } else {
                hero.setTranslationY(V.dpf(12));
                hero.animate().alpha(ambient ? 0f : 1f).translationY(0).setStartDelay(60).setDuration(420)
                        .setInterpolator(new DecelerateInterpolator(1.6f)).withLayer().start();
            }
            String effectiveLogo = logoUrl;
            if (TextUtils.isEmpty(effectiveLogo) && isTrend) effectiveLogo = trendLogo(key);
            if (!TextUtils.isEmpty(effectiveLogo)) {
                Img.load(this, effectiveLogo, V.dp(440), bm -> {
                    if (token != heroToken || bm == null) return;
                    heroLogo.setImageBitmap(bm);
                    heroLogo.setVisibility(View.VISIBLE);
                    heroTitle.setVisibility(View.GONE);
                });
            }
        };
        if (instant) apply.run();
        else hero.animate().alpha(0f).setDuration(140).withLayer().withEndAction(apply).start();
        if (!TextUtils.isEmpty(art)) {
            lastArt = art;
            // Full-screen fades are the heaviest thing this GPU draws, so the backdrop only changes once
            // focus has rested; flicking along a row moves just the text. The colour glow follows after
            // the backdrop has finished fading, never at the same time.
            final boolean first = wall == null || !wall.hasImage();
            final boolean useArtColours = prefs.getBoolean("art_colours", true);
            final boolean brightSvc = prefs.getBoolean(U.P_BRIGHT_SVC, false)
                    && key instanceof String && ((String) key).startsWith("svc:");
            final Context app = getApplicationContext();
            U.MAIN.postDelayed(() -> {
                if (token != heroToken) return;
                U.IMG.execute(() -> {
                    final Bitmap bm = Img.loadSync(app, art, WALL_W);
                    if (bm == null) return;
                    // Pre-extract accent and pre-bake the tiny 160x90 glow off-thread BEFORE showing
                    // the backdrop so poster and colour glow cross-fade in exact 1:1 lockstep.
                    final Integer rawColor = useArtColours ? ArtColor.extract(bm) : null;
                    final Bitmap glowBm = rawColor == null ? null : Shade.bakeGlow(Shade.GLOW_W, Shade.GLOW_H, ArtColor.asGlow(rawColor));
                    U.MAIN.post(() -> {
                        if (token != heroToken) return;
                        if (wall != null) {
                            wall.show(bm);
                            if (root.getBackground() != null) root.setBackground(null);
                            setShadeLevel(brightSvc ? 0.55f : 1f);
                        }
                        if (useArtColours) setAccent(rawColor, glowBm);
                        else lastArtRaw = null;
                    });
                });
            }, first ? 0 : 420);
        }
    }

    private void setShadeLevel(float level) {
        if (level == shadeLevel) return;
        shadeLevel = level;
        if (ambient || shade == null) return;
        shade.animate().cancel();
        shade.animate().alpha(level).setDuration(700).start();
        if (heroScrim != null) {
            heroScrim.animate().cancel();
            heroScrim.animate().alpha(level < 0.9f ? 1f : 0f).setDuration(700).start();
        }
    }

    private void setAccent(Integer raw) { setAccent(raw, null); }

    private void setAccent(Integer raw, Bitmap prebakedGlow) {
        lastArtRaw = raw;
        V.artAccent = raw == null ? null : ArtColor.asAccent(raw);
        shade.set(V.BG, raw == null ? null : ArtColor.asGlow(raw), prebakedGlow, 700);
        heroLabel.setTextColor(V.cinemaAccent());
        heroProgFill.setBackground(V.shape(V.cinemaAccent(), 2, 0));
        Ui.accent = V.cinemaAccent();
        updateSpotDots();
        if (spotBtn != null) styleSpotBtn(spotBtn.hasFocus());
    }

    private boolean needsSetup() {
        return prefs != null && TextUtils.isEmpty(prefs.getString("tmdb_key", ""));
    }

    private void showGreeting() { showGreeting(false); }

    /** instant: put the greeting back at once (a restyle while it was showing), with the time of day brought up to date. */
    private void showGreeting(boolean instant) {
        String label, hi, line;
        if (needsSetup()) {
            label = "WELCOME TO VESPER";
            hi = "Set up Vesper";
            line = "4 quick steps: TMDB key (QR), default home, Home button & Nuvio";
            if (spotBtnLabel != null) spotBtnLabel.setText("Open setup checklist");
            if (spotDots != null) spotDots.setVisibility(View.GONE);
        } else {
            Calendar cal = Calendar.getInstance();
            String name = prefs.getString(U.P_NAME, "");
            hi = U.greeting(cal.get(Calendar.HOUR_OF_DAY)) + (TextUtils.isEmpty(name) ? "" : ", " + name);
            label = "Vesper";
            line = DateFormat.format("EEEE, d MMMM", new Date()).toString();
            if (spotBtnLabel != null) spotBtnLabel.setText("More info");
            if (spotDots != null) spotDots.setVisibility(View.VISIBLE);
        }
        heroKey = null;
        if (instant) setHeroNow("greet", label, hi, null, line, 0, null, null, true);
        else setHero("greet", label, hi, null, line, 0, null, null);
        if (needsSetup() && spotBtn != null && !firstKeyDone) {
            defaultFocusId = spotBtn.getId();
            spotBtn.post(spotBtn::requestFocus);
        }
    }

    // ------------------------------------------------------------------ rows

    /** The grey text after a row heading ("on Nuvio", "because you liked …", "2 of 6"): big and light enough
     *  to read over bright backdrops. */
    private static final float EXTRA_SP = 10f, EXTRA_ALPHA = 0.78f;

    private TextView header(LinearLayout block, String title) {
        LinearLayout h = U.row(this);
        h.setGravity(Gravity.BOTTOM);
        h.setPadding(V.dp(EDGE), 0, V.dp(EDGE), 0);
        h.addView(V.caps(this, title, 9.5f, U.alpha(V.TEXT, 0.85f)));
        TextView extra = V.text(this, "", EXTRA_SP, 500, U.alpha(V.TEXT, EXTRA_ALPHA));
        h.addView(extra, lp(U.WRAP, U.WRAP, 9, 0, 0, 0));
        block.addView(h);
        return extra;
    }

    // ------------------------------------------------------------------ shelf grid

    /**
     * Every shelf uses one grid: whole cards from the left margin to the right one, {@link #SHELF_GAP} apart,
     * then the same peek of the next card in the right margin. {@link #CARD_PAD} is the frame around poster and
     * service art that holds the focus ring; rows of such cards start that much earlier so the art itself lines
     * up with the row headings.
     */
    private static final float SHELF_GAP = 12, CARD_PAD = 3;

    /** Width between the two side margins, in px. */
    private static int shelfW() { return V.dp(960) - 2 * V.dp(EDGE); }

    /** Poster and service art width in px: as many whole ~112 dp cards as fit between the margins (7 on most TVs). */
    private static int tileW() {
        int w = shelfW(), gap = V.dp(SHELF_GAP);
        int n = Math.max(1, Math.round((w + gap) / (float) (V.dp(112) + gap)));
        return (w - (n - 1) * gap) / n;
    }

    private static int tileH() { return Math.round(tileW() * 9f / 16f); }

    /** Continue watching card width in px: four whole cards between the margins. */
    private static int cwW() { return (shelfW() - 3 * V.dp(SHELF_GAP)) / 4; }

    /**
     * A shelf row. {@code gapDp} is the visible gap between cards; {@code insetDp} the frame around each card
     * (see {@link #CARD_PAD}). The right padding leaves room for the last card's margin, so a row scrolled to its
     * end stops with the last card on the right margin.
     */
    /**
     * Loads {@code uri} into {@code iv}. A picture already in memory shows at once (no flicker when a shelf is
     * rebuilt); one that has to come from disk or the network fades in instead of popping in.
     */
    private static final class ArtReq {
        final String uri;
        final int reqW;
        ArtReq(String uri, int reqW) { this.uri = uri; this.reqW = reqW; }
    }

    private void loadArt(final ImageView iv, String uri, int reqW) {
        iv.setTag(new ArtReq(uri, reqW));
        if (cinemaDock && !shelvesOpen) {
            shelvesArtCleared = true;
            return;
        }
        bindArt(iv, uri, reqW);
    }

    private void bindArt(final ImageView iv, final String uri, final int reqW) {
        final boolean[] later = {false};
        Img.load(this, uri, reqW, b -> {
            if (b == null) return;
            Object t = iv.getTag();
            if (!(t instanceof ArtReq) || !uri.equals(((ArtReq) t).uri)) return;
            if (cinemaDock && !shelvesOpen) return;
            iv.setImageBitmap(b);
            if (later[0]) fadeIn(iv);
        });
        later[0] = true;
    }

    private static void clearShelfArt(View v) {
        if (v instanceof ImageView) {
            if (v.getTag() instanceof ArtReq) ((ImageView) v).setImageDrawable(null);
        } else if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) clearShelfArt(vg.getChildAt(i));
        }
    }

    private void restoreShelfArt(View v) {
        if (v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            Object t = iv.getTag();
            if (t instanceof ArtReq && iv.getDrawable() == null) {
                ArtReq req = (ArtReq) t;
                bindArt(iv, req.uri, req.reqW);
            }
        } else if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) restoreShelfArt(vg.getChildAt(i));
        }
    }

    private void restoreShelfArtIfNeeded() {
        if (!shelvesArtCleared || shelvesBox == null) return;
        shelvesArtCleared = false;
        restoreShelfArt(shelvesBox);
    }

    private static void fadeIn(View v) {
        v.setAlpha(0f);
        v.animate().alpha(1f).setDuration(V.FADE_MS).start();
    }

    private LinearLayout row(LinearLayout block, float gapDp, float insetDp) {
        HorizontalScrollView hs = new AnchoredRow(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setHorizontalFadingEdgeEnabled(true);
        // The fade covers just the peek in the margin, so whole cards are never dimmed.
        hs.setFadingEdgeLength(Math.max(V.dp(8), V.dp(EDGE) - V.dp(SHELF_GAP)));
        hs.setFocusable(false);
        hs.setClipToPadding(false);
        LinearLayout r = U.row(this);
        int inset = V.dp(insetDp), margin = V.dp(gapDp) - 2 * inset;
        r.setPadding(V.dp(EDGE) - inset, V.dp(6), Math.max(0, V.dp(EDGE) - inset - margin), V.dp(8));
        r.setClipChildren(false);
        r.setTag(margin);
        hs.addView(r, new FrameLayout.LayoutParams(U.WRAP, U.WRAP));
        block.addView(hs, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        return r;
    }

    private void buildContinue(LinearLayout col) {
        cwBlock = U.col(this);
        LinearLayout h = U.row(this);
        h.setGravity(Gravity.BOTTOM);
        h.setPadding(V.dp(EDGE), 0, V.dp(EDGE), 0);
        cwHeading = V.caps(this, "Continue watching", 9.5f, U.alpha(V.TEXT, 0.85f));
        h.addView(cwHeading);
        cwCount = V.text(this, "", EXTRA_SP, 500, U.alpha(V.TEXT, EXTRA_ALPHA));
        h.addView(cwCount, lp(U.WRAP, U.WRAP, 9, 0, 0, 0));
        cwTonight = V.text(this, "", EXTRA_SP, 500, U.alpha(V.TEXT, EXTRA_ALPHA));
        h.addView(cwTonight, lp(U.WRAP, U.WRAP, 7, 0, 0, 0));
        cwBlock.addView(h);
        cwRow = row(cwBlock, SHELF_GAP, 0);
        cwBlock.addView(space(8));
        col.addView(cwBlock, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        cwBlock.setVisibility(View.GONE);
    }

    /** One shelf for the Watchlist and For you; a switch tile at its start flips between them. */
    private void buildWatchlist(LinearLayout col) {
        wlBlock = U.col(this);
        wlExtra = header(wlBlock, "Watchlist");
        wlExtra.setText("saved");
        // One line, so a long "because you liked …" can't make the shelf jump.
        wlExtra.setSingleLine(true);
        wlExtra.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout h = (LinearLayout) wlBlock.getChildAt(wlBlock.getChildCount() - 1);
        wlTitle = (TextView) h.getChildAt(0);
        wlRow = row(wlBlock, SHELF_GAP, CARD_PAD);
        wlBlock.addView(space(6));
        col.addView(wlBlock, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        wlBlock.setVisibility(View.GONE);
    }

    private void buildServices(LinearLayout col) {
        svcBlock = U.col(this);
        header(svcBlock, "Streaming services").setText("on " + U.playerLabel(this, U.playerPkg(this)));
        svcRow = row(svcBlock, SHELF_GAP, CARD_PAD);
        col.addView(svcBlock, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
    }

    private void buildXperience(LinearLayout col) {
        xpMoodBlock = U.col(this);
        xpMoodBlock.setClipChildren(false);
        xpMoodBlock.setClipToPadding(false);
        header(xpMoodBlock, "Curated for tonight").setText("Xperience");
        xpMoodRow = row(xpMoodBlock, 8, 2);
        xpMoodPosterRow = row(xpMoodBlock, SHELF_GAP, CARD_PAD);
        xpMoodBlock.addView(space(6));
        xpMoodBlock.setVisibility(View.GONE);
        col.addView(xpMoodBlock, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        xpCollectionsBox = U.col(this);
        xpCollectionsBox.setClipChildren(false);
        xpCollectionsBox.setClipToPadding(false);
        xpCollectionsBox.setVisibility(View.GONE);
        col.addView(xpCollectionsBox, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
    }

    /** Temporary Music shelf (Phase 4 moves this into Music mode); shown only when signed into Spotify. */
    private void buildMusic(LinearLayout col) {
        musicBlock = U.col(this);
        musicBlock.setClipChildren(false);
        musicBlock.setClipToPadding(false);

        // Empty/loading fallback header (shown only while both rows are empty)
        musicEmptyRow = U.row(this);
        musicEmptyRow.setGravity(Gravity.CENTER_VERTICAL);
        musicEmptyRow.setPadding(V.dp(EDGE), V.dp(12), V.dp(EDGE), V.dp(12));
        musicLogoEmpty = makeSpotifyLogoView();
        musicEmptyRow.addView(musicLogoEmpty, new LinearLayout.LayoutParams(V.dp(82), V.dp(22)));
        musicStatus = V.text(this, "", EXTRA_SP, 500, U.alpha(V.TEXT, 0.72f));
        musicStatus.setSingleLine(true);
        musicStatus.setEllipsize(TextUtils.TruncateAt.END);
        musicStatus.setShadowLayer(V.dpf(6), 0, V.dpf(1), 0xB3000000);
        musicEmptyRow.addView(musicStatus, lp(U.WRAP, U.WRAP, 14, 0, 0, 0));
        musicEmptyRow.setVisibility(View.GONE);
        musicBlock.addView(musicEmptyRow, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        // Row 1: Recently played (official Spotify logo right-aligned with >= half-height exclusion zone)
        musicRecentBlock = U.col(this);
        musicRecentBlock.setClipChildren(false);
        musicRecentBlock.setClipToPadding(false);
        musicLogoRecent = makeSpotifyLogoView();
        musicStatusRecent = addMusicHeader(musicRecentBlock, "Recently played", "OK to play on TV", musicLogoRecent);
        musicRecentRow = row(musicRecentBlock, SHELF_GAP, CARD_PAD);
        musicRecentBlock.addView(space(6));
        musicRecentBlock.setVisibility(View.GONE);
        musicBlock.addView(musicRecentBlock, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        // Row 2: Your playlists + Liked Songs (logo smoothly appears here when Recently played scrolls above viewport)
        musicPlaylistsBlock = U.col(this);
        musicPlaylistsBlock.setClipChildren(false);
        musicPlaylistsBlock.setClipToPadding(false);
        musicLogoPlaylists = makeSpotifyLogoView();
        musicLogoPlaylists.setAlpha(0f);
        musicStatusPlaylists = addMusicHeader(musicPlaylistsBlock, "Your playlists", "Liked Songs & playlists", musicLogoPlaylists);
        musicPlaylistsRow = row(musicPlaylistsBlock, SHELF_GAP, CARD_PAD);
        musicPlaylistsBlock.addView(space(8));
        musicPlaylistsBlock.setVisibility(View.GONE);
        musicBlock.addView(musicPlaylistsBlock, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        musicBlock.setVisibility(View.GONE);
        col.addView(musicBlock, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
    }

    private ImageView makeSpotifyLogoView() {
        ImageView logo = new ImageView(this);
        logo.setScaleType(ImageView.ScaleType.FIT_END);
        logo.setAdjustViewBounds(true);
        logo.setContentDescription("Spotify");
        return logo;
    }

    /** Decodes the official bundled Spotify white logo on demand (~89 KB at inSampleSize=12). */
    private void ensureSpotifyLogoBound() {
        if (spotifyLogoBm == null || spotifyLogoBm.isRecycled()) {
            android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
            opts.inSampleSize = 12; // 3432x940 -> 286x78 (~89 KB, >1.7x oversampled for 82x22dp TV display)
            spotifyLogoBm = android.graphics.BitmapFactory.decodeResource(getResources(), R.drawable.spotify_logo_white, opts);
        }
        if (spotifyLogoBm != null) {
            if (musicLogoEmpty != null) musicLogoEmpty.setImageBitmap(spotifyLogoBm);
            if (musicLogoRecent != null) musicLogoRecent.setImageBitmap(spotifyLogoBm);
            if (musicLogoPlaylists != null) musicLogoPlaylists.setImageBitmap(spotifyLogoBm);
        }
    }

    private void releaseSpotifyLogo() {
        if (musicLogoEmpty != null) musicLogoEmpty.setImageDrawable(null);
        if (musicLogoRecent != null) musicLogoRecent.setImageDrawable(null);
        if (musicLogoPlaylists != null) musicLogoPlaylists.setImageDrawable(null);
        Bitmap old = spotifyLogoBm;
        spotifyLogoBm = null;
        if (old != null && !old.isRecycled()) old.recycle();
    }

    /** Releases Music shelf views, tile bitmaps, official logo bitmap, and in-memory shelf data (disk cache stays). */
    private void releaseMusicShelfBitmaps() {
        spotifyLoadToken++;
        spotifyLoading = false;
        spotifyShelf = null;
        if (musicRecentRow != null) {
            clearShelfArt(musicRecentRow);
            musicRecentRow.removeAllViews();
        }
        if (musicPlaylistsRow != null) {
            clearShelfArt(musicPlaylistsRow);
            musicPlaylistsRow.removeAllViews();
        }
        if (musicRecentBlock != null) musicRecentBlock.setVisibility(View.GONE);
        if (musicPlaylistsBlock != null) musicPlaylistsBlock.setVisibility(View.GONE);
        if (musicEmptyRow != null) musicEmptyRow.setVisibility(View.GONE);
        if (musicBlock != null) musicBlock.setVisibility(View.GONE);
        releaseSpotifyLogo();
        SpotifyClient.clearMemCache();
    }

    private TextView addMusicHeader(LinearLayout parent, String title, String defaultExtra, ImageView logoView) {
        LinearLayout h = U.row(this);
        h.setGravity(Gravity.CENTER_VERTICAL);
        // Generous top/bottom padding (>= 11dp = half of 22dp logo height) respects Spotify Design Guidelines exclusion zone
        h.setPadding(V.dp(EDGE), V.dp(10), V.dp(EDGE), V.dp(6));
        h.addView(V.caps(this, title, 9.5f, U.alpha(V.TEXT, 0.85f)));
        TextView extra = V.text(this, defaultExtra, EXTRA_SP, 500, U.alpha(V.TEXT, EXTRA_ALPHA));
        extra.setSingleLine(true);
        extra.setEllipsize(TextUtils.TruncateAt.END);
        extra.setShadowLayer(V.dpf(6), 0, V.dpf(1), 0xB3000000);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, U.WRAP, 1f);
        elp.setMargins(V.dp(10), 0, V.dp(14), 0);
        h.addView(extra, elp);
        h.addView(logoView, new LinearLayout.LayoutParams(V.dp(82), V.dp(22)));
        parent.addView(h, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        return extra;
    }

    private void setMusicStatusText(String overrideMsg) {
        boolean hasOverride = !TextUtils.isEmpty(overrideMsg);
        if (musicStatus != null) musicStatus.setText(hasOverride ? overrideMsg : SpotifyClient.username(this));
        if (musicStatusRecent != null) musicStatusRecent.setText(hasOverride ? overrideMsg : "OK to play on TV");
        if (musicStatusPlaylists != null) musicStatusPlaylists.setText(hasOverride ? overrideMsg : "Liked Songs & playlists");
    }

    private void syncMusicLogoFocus(boolean onPlaylistsRow) {
        boolean recentVisible = musicRecentBlock != null && musicRecentBlock.getVisibility() == View.VISIBLE;
        if (musicLogoRecent != null) {
            musicLogoRecent.animate().alpha(onPlaylistsRow && recentVisible ? 0f : 1f).setDuration(180).start();
        }
        if (musicLogoPlaylists != null) {
            musicLogoPlaylists.animate().alpha(onPlaylistsRow || !recentVisible ? 1f : 0f).setDuration(180).start();
        }
    }

    private void buildApps(LinearLayout col) {
        LinearLayout block = U.col(this);
        appsRow = row(block, 10, 0);
        col.addView(block, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
    }

    /** Cinema Dock: centered Apple Liquid Glass dock at rest; press Down to slide up Continue Watching & Streaming Services. */
    private void buildCinemaDock(LinearLayout col) {
        FrameLayout area = new FrameLayout(this);
        area.setClipChildren(false);
        area.setClipToPadding(false);

        dockArea = U.col(this);
        dockArea.setGravity(Gravity.CENTER_HORIZONTAL);
        dockArea.setClipChildren(false);
        dockArea.setClipToPadding(false);

        FrameLayout dockWrap = new FrameLayout(this);
        dockWrap.setClipChildren(false);
        dockWrap.setClipToPadding(false);

        LinearLayout dockPill = U.row(this);
        dockPill.setGravity(Gravity.CENTER_VERTICAL);
        dockPill.setPadding(V.dp(11), V.dp(7), V.dp(11), V.dp(7));
        dockPill.setBackground(new Glass.Panel(dockPill, V.dp(20) / U.k, 0x0A0C121A, 34));
        dockPill.setElevation(0f);
        dockPill.setClipChildren(false);
        dockPill.setClipToPadding(false);

        dockRow = U.row(this);
        dockRow.setGravity(Gravity.CENTER_VERTICAL);
        dockRow.setClipChildren(false);
        dockRow.setClipToPadding(false);
        dockPill.addView(dockRow, new LinearLayout.LayoutParams(U.WRAP, U.WRAP));
        dockWrap.addView(dockPill, new FrameLayout.LayoutParams(U.WRAP, U.WRAP));

        // Soft frosted ice-white top glow drawn over the dock's full rounded geometry (inset inside the hairline rim)
        // so the top-left and top-right curves match Glass.Panel's exact 20dp radius pixel-for-pixel.
        final float dockR = V.dp(20);
        final float frostH = V.dpf(18);
        final float rimInset = Math.max(1f, U.f(0.95f));
        final android.graphics.drawable.Drawable snow = new android.graphics.drawable.Drawable() {
            private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            private final android.graphics.RectF rf = new android.graphics.RectF();
            private int alpha = 0;
            private int lastH = -1;
            @Override public void draw(android.graphics.Canvas c) {
                if (alpha <= 0) return;
                android.graphics.Rect b = getBounds();
                if (b.width() <= 0 || b.height() <= 0) return;
                if (lastH != b.height()) {
                    lastH = b.height();
                    p.setShader(new android.graphics.LinearGradient(0, b.top, 0, b.top + frostH,
                            new int[] {0x40EEF6FF, 0x1ADCEEFF, 0x05DCEEFF, 0x00DCEEFF},
                            new float[] {0f, 0.36f, 0.72f, 1f}, android.graphics.Shader.TileMode.CLAMP));
                }
                p.setAlpha(alpha);
                rf.set(b.left + rimInset, b.top + rimInset, b.right - rimInset, b.bottom - rimInset);
                float r = Math.max(0f, dockR - rimInset);
                c.drawRoundRect(rf, r, r, p);
            }
            @Override public void setAlpha(int a) { alpha = a; invalidateSelf(); }
            @Override public void setColorFilter(android.graphics.ColorFilter cf) { p.setColorFilter(cf); }
            @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
        };
        dockPill.getOverlay().add(snow);
        dockPill.addOnLayoutChangeListener((v, left, top, right, bottom, ol, ot, or, ob) ->
                snow.setBounds(0, 0, Math.max(0, right - left), Math.max(0, bottom - top)));
        dockSnow = snow;
        dockPillView = dockPill;

        dockArea.addView(dockWrap, new LinearLayout.LayoutParams(U.WRAP, U.WRAP));

        dockCaption = V.text(this, "\u2193  Continue watching \u00b7 Streaming services", 9.5f, 500, U.alpha(V.TEXT, 0.78f));
        dockCaption.setGravity(Gravity.CENTER);
        dockCaption.setShadowLayer(V.dpf(8), 0, V.dpf(1.5f), 0xB3000000);
        dockArea.addView(dockCaption, lp(U.WRAP, U.WRAP, 0, 8, 0, 0));

        area.addView(dockArea, U.flp(U.MATCH, U.WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        shelvesBox = U.col(this);
        shelvesBox.setPadding(0, V.dp(8), 0, V.dp(140));
        shelvesBox.setClipChildren(false);
        shelvesBox.setClipToPadding(false);
        buildContinue(shelvesBox);
        buildXperience(shelvesBox);
        buildWatchlist(shelvesBox);
        buildMusic(shelvesBox);
        buildServices(shelvesBox);

        shelvesScroll = new ServiceActivity.AnchoredScroll(this);
        shelvesScroll.setVerticalScrollBarEnabled(false);
        shelvesScroll.setVerticalFadingEdgeEnabled(false);
        shelvesScroll.setFocusable(false);
        shelvesScroll.setClipChildren(true);
        shelvesScroll.setClipToPadding(true);
        shelvesScroll.setOutlineProvider(android.view.ViewOutlineProvider.BOUNDS);
        shelvesScroll.setClipToOutline(true);
        shelvesScroll.addView(shelvesBox, new FrameLayout.LayoutParams(U.MATCH, U.WRAP));
        shelvesScroll.setVisibility(View.GONE);
        shelvesScroll.setAlpha(0f);
        area.addView(shelvesScroll, U.flp(U.MATCH, V.dp(330), Gravity.BOTTOM));

        col.addView(area, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
    }

    private static boolean shelfShown(LinearLayout block, LinearLayout row) {
        return block != null && block.getVisibility() == View.VISIBLE && row != null && row.getChildCount() > 0;
    }

    /** Visible shelves top-to-bottom so focus transitions and dock caption always stay in sync. */
    private List<LinearLayout> visibleShelves() {
        List<LinearLayout> out = new ArrayList<>();
        if (shelfShown(cwBlock, cwRow)) out.add(cwRow);
        if (shelfShown(xpMoodBlock, xpMoodRow)) {
            out.add(xpMoodRow);
            if (xpMoodPosterRow != null && xpMoodPosterRow.getChildCount() > 0) out.add(xpMoodPosterRow);
        }
        if (xpCollectionsBox != null && xpCollectionsBox.getVisibility() == View.VISIBLE) {
            for (LinearLayout r : xpCollectionRows) {
                if (r != null && r.getChildCount() > 0) out.add(r);
            }
        }
        if (shelfShown(wlBlock, wlRow)) out.add(wlRow);
        if (musicBlock != null && musicBlock.getVisibility() == View.VISIBLE) {
            if (shelfShown(musicRecentBlock, musicRecentRow)) out.add(musicRecentRow);
            if (shelfShown(musicPlaylistsBlock, musicPlaylistsRow)) out.add(musicPlaylistsRow);
        }
        if (svcBlock != null && svcBlock.getVisibility() == View.VISIBLE && svcRow != null && svcRow.getChildCount() > 0) out.add(svcRow);
        return out;
    }

    private View firstShelfItem() {
        List<LinearLayout> shelves = visibleShelves();
        if (shelves.isEmpty()) return null;
        LinearLayout top = shelves.get(0);
        if (top == wlRow && top.getChildCount() > 1 && WL_SWITCH.equals(top.getChildAt(0).getTag())) {
            return top.getChildAt(1);
        }
        return top.getChildAt(0);
    }

    /** Restores Spotlight hero & backdrop whenever returning from Live TV or Shelves to the Cinema Dock. */
    private void restoreSpotlightIfNeeded() {
        if (trend.isEmpty()) return;
        boolean onTrend = heroKey instanceof String && ((String) heroKey).startsWith("trend:");
        if (!onTrend) {
            showTrend(trendIdx);
            if (spotRow != null) spotRow.setVisibility(View.VISIBLE);
            if (spotBtn == null || !spotBtn.hasFocus()) U.MAIN.removeCallbacks(trendTick);
        }
    }

    private void updateHeroCompact(boolean compact) {
        if (hero != null && hero.getLayoutParams() != null) {
            hero.getLayoutParams().height = V.dp(compact ? 112 : 180);
            hero.requestLayout();
        }
        if (heroGap != null && heroGap.getLayoutParams() != null) {
            heroGap.getLayoutParams().height = V.dp(compact ? 6 : 18);
            heroGap.requestLayout();
        }
        if (heroLogo != null) heroLogo.setMaxHeight(V.dp(compact ? 50 : 86));
        // Opening hides the eyebrow at once; closing leaves it to the spotlight that fades in next,
        // so the old card's label doesn't flash above it.
        if (compact) syncHeroEyebrow(displayedHeroKey);
    }

    /**
     * With the shelves open the row a card sits in already says what it is, so the hero drops its eyebrow
     * line. Live TV keeps it: "On now" isn't shown anywhere else.
     */
    private void syncHeroEyebrow(Object key) {
        if (heroLabel == null) return;
        boolean hide = cinemaDock && shelvesOpen && !"svc:live".equals(key);
        heroLabel.setVisibility(hide ? View.GONE : View.VISIBLE);
    }

    private void setShelvesOpen(boolean open, boolean animate) {
        View shelvesContainer = shelvesScroll != null ? shelvesScroll : shelvesBox;
        if (!cinemaDock || shelvesContainer == null || dockArea == null || shelvesOpen == open) return;
        shelvesOpen = open;
        if (!open) focusVideo.stop();
        updateHeroCompact(open);
        if (shelvesScrim != null) {
            shelvesScrim.animate().cancel();
            shelvesScrim.animate().alpha(open ? 1f : 0f).setDuration(open ? 260 : 180).start();
        }
        if (open) {
            if (shelvesScroll != null) shelvesScroll.scrollTo(0, 0);
            dockArea.animate().cancel();
            shelvesContainer.animate().cancel();
            if (animate) {
                dockArea.animate().alpha(0f).translationY(V.dpf(22)).setDuration(180).withEndAction(() -> {
                    if (shelvesOpen) dockArea.setVisibility(View.GONE);
                }).start();
                shelvesContainer.setVisibility(View.VISIBLE);
                shelvesContainer.setAlpha(0f);
                shelvesContainer.setTranslationY(V.dpf(24));
                shelvesContainer.animate().alpha(1f).translationY(0f).setDuration(260)
                        .setInterpolator(new DecelerateInterpolator(1.5f)).start();
            } else {
                dockArea.setAlpha(0f);
                dockArea.setVisibility(View.GONE);
                shelvesContainer.setVisibility(View.VISIBLE);
                shelvesContainer.setAlpha(1f);
                shelvesContainer.setTranslationY(0f);
            }
            restoreShelfArtIfNeeded();
            final View target = firstShelfItem();
            if (target != null) target.post(target::requestFocus);
            ensureSpotifyMusicLoaded();
        } else {
            dockArea.animate().cancel();
            shelvesContainer.animate().cancel();
            if (animate) {
                shelvesContainer.animate().alpha(0f).translationY(V.dpf(22)).setDuration(180).withEndAction(() -> {
                    if (!shelvesOpen) shelvesContainer.setVisibility(View.GONE);
                }).start();
                dockArea.setVisibility(View.VISIBLE);
                dockArea.setAlpha(0f);
                dockArea.setTranslationY(V.dpf(18));
                dockArea.animate().alpha(1f).translationY(0f).setDuration(240)
                        .setInterpolator(new DecelerateInterpolator(1.5f)).start();
            } else {
                shelvesContainer.setAlpha(0f);
                shelvesContainer.setVisibility(View.GONE);
                dockArea.setVisibility(View.VISIBLE);
                dockArea.setAlpha(1f);
                dockArea.setTranslationY(0f);
            }
            restoreSpotlightIfNeeded();
            // No hero change on the way (already on the spotlight, or none to show): bring the eyebrow back now.
            if (pendingHeroKey == null && java.util.Objects.equals(heroKey, displayedHeroKey)) {
                syncHeroEyebrow(displayedHeroKey);
            }
            final View target = dockRow != null && dockRow.getChildCount() > 0 ? dockRow.getChildAt(0) : spotBtn;
            if (target != null) target.post(target::requestFocus);
        }
    }

    private void updateDockCaption(String focusedName) {
        if (dockCaption == null) return;
        if (movingPkg != null && !TextUtils.isEmpty(focusedName)) {
            dockCaption.setTextColor(V.accent());
            dockCaption.setText("\u25c0  \u25b6  Move " + focusedName + "  \u00b7  OK when done");
            return;
        }
        if (livePlaying && LIVE_LABEL.equals(focusedName)) focusedName = "OK to watch";
        boolean has = !TextUtils.isEmpty(focusedName);
        List<String> names = new ArrayList<>();
        if (shelfShown(cwBlock, cwRow)) names.add("Continue watching");
        if (shelfShown(wlBlock, wlRow)) names.add(wlOnFy ? "For you" : "Watchlist");
        if (SpotifyClient.isConnected(this)) names.add("Music");
        names.add("Services");
        String first = names.get(0);
        dockCaption.setTextColor(U.alpha(V.TEXT, has ? 0.90f : 0.78f));
        dockCaption.setText(has
                ? focusedName + "  \u00b7  \u2193 " + first
                : "\u2193  " + TextUtils.join(" \u00b7 ", names));
    }

    private void refreshDockCaption() {
        View focus = getCurrentFocus();
        CharSequence label = focus != null && focus.getParent() == dockRow ? focus.getContentDescription() : null;
        updateDockCaption(label == null ? null : label.toString());
    }

    private void addToRow(LinearLayout r, View v) {
        int sp = (Integer) r.getTag();
        if (v.getId() == View.NO_ID) v.setId(View.generateViewId());
        LinearLayout.LayoutParams p = v.getLayoutParams() instanceof LinearLayout.LayoutParams
                ? (LinearLayout.LayoutParams) v.getLayoutParams()
                : new LinearLayout.LayoutParams(U.WRAP, U.WRAP);
        p.rightMargin = sp;
        r.addView(v, p);
    }

    private void fillRows() {
        if (cwRow == null) return;
        boolean hadFocus = getCurrentFocus() != null && ui.hasFocus();
        fillContinue();
        fillXperienceCollections();
        fillWatchlist();
        fillMusicShelf();
        fillServices();
        fillApps();
        if (isMusicShelfVisible()) ensureSpotifyMusicLoaded();
        V.unclip(root);
        if (shelvesScroll != null) {
            shelvesScroll.setClipChildren(true);
            shelvesScroll.setClipToPadding(true);
        }
        if (cinemaDock) {
            defaultFocusId = spotReady() ? spotBtn.getId()
                    : (dockRow != null && dockRow.getChildCount() > 0 ? dockRow.getChildAt(0).getId() : View.NO_ID);
        } else {
            View topShelf = firstShelfItem();
            defaultFocusId = spotReady() ? spotBtn.getId()
                    : (topShelf != null ? topShelf.getId()
                    : (appsRow.getChildCount() > 0 ? appsRow.getChildAt(0).getId() : View.NO_ID));
        }
        if (!hadFocus || (!firstFocusDone && !apps.isEmpty())) {
            focusDefault();
            if (!apps.isEmpty()) firstFocusDone = true;
        }
    }

    private void focusDefault() {
        if (defaultFocusId == View.NO_ID) return;
        if (spotReady() && defaultFocusId == spotBtn.getId()) spotRow.setVisibility(View.VISIBLE);
        final View v = findViewById(defaultFocusId);
        if (v != null) v.post(() -> {
            v.requestFocus();
            ViewGroup p = (ViewGroup) v.getParent();
            if (p != null && p.getParent() instanceof HorizontalScrollView) ((HorizontalScrollView) p.getParent()).smoothScrollTo(0, 0);
        });
    }

    // --- continue watching (from Nuvio's own Continue Watching list)

    private void fillContinue() {
        View cur = getCurrentFocus();
        final boolean hadFocus = cur != null && cur.getParent() == cwRow;
        final Object focusTag = hadFocus ? cur.getTag() : null;
        final int focusIdx = hadFocus ? cwRow.indexOfChild(cur) : -1;
        cwRow.removeAllViews();
        cwItems.clear();
        if (nuvio != null) for (Nuvio.Item it : nuvio.continueWatching) { if (cwItems.size() < 20) cwItems.add(it); }
        cwBlock.setVisibility(cwItems.isEmpty() ? View.GONE : View.VISIBLE);
        if (cwHeading != null) {
            cwHeading.setText(TraktClient.isConnected(this) ? "CONTINUE & UP NEXT" : "CONTINUE WATCHING");
        }
        if (!cwItems.isEmpty() && !loggedFirstCw && TraktClient.isConnected(this)) {
            loggedFirstCw = true;
            android.util.Log.i("VesperTrakt", "Continue & Up Next first render: "
                    + (SystemClock.elapsedRealtime() - coldStartAt) + "ms (" + cwItems.size() + " items)");
        }
        int queued = 0;
        // When the row mixes grown-up and kids' titles, the kids' ones carry a KIDS badge on the thumbnail
        // (a chip between the cards used to take a slot and push the last card off screen).
        boolean anyGrown = false, anyKids = false;
        for (Nuvio.Item it : cwItems) { if (it.kids) anyKids = true; else anyGrown = true; }
        final boolean markKids = anyGrown && anyKids;
        final int cardWidth = cwW();
        for (int i = 0; i < cwItems.size(); i++) {
            final Nuvio.Item it = cwItems.get(i);
            final int idx = i;
            long left = it.durationMs > 0 ? Math.max(0, it.durationMs - it.positionMs) : 0;
            queued += left / 60000;
            LinearLayout p = V.pill(this, 54, 6, 12);
            p.setLayoutParams(new LinearLayout.LayoutParams(cardWidth, V.dp(54)));
            p.setTag(it.key());
            styleCw(p, false);
            FrameLayout thumb = new FrameLayout(this);
            thumb.setBackground(V.shape(0x1AFFFFFF, 10, 0));
            V.round(thumb, 10);
            ImageView iv = V.image(this, ImageView.ScaleType.CENTER_CROP);
            thumb.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            loadArt(iv, Img.sized(it.cardArt(), "w500"), V.dp(80));
            if (it.progress() > 0) {
                View shadeV = Ui.gradient(this, GradientDrawable.Orientation.TOP_BOTTOM, 0x00000000, 0x8C000000);
                thumb.addView(shadeV, U.flp(U.MATCH, V.dp(14), Gravity.BOTTOM));
                FrameLayout bar = new FrameLayout(this);
                bar.setBackground(V.shape(0x40FFFFFF, 0, 0));
                View fill = new View(this);
                fill.setBackground(V.shape(V.cinemaAccent(), 0, 0));
                fill.setPivotX(0);
                fill.setScaleX(it.progress());
                bar.addView(fill, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
                thumb.addView(bar, U.flp(U.MATCH, V.dp(2.5f), Gravity.BOTTOM));
            }
            if (it.newEpisode) {
                TextView nb = V.caps(this, "NEW EPISODE", 5.8f, 0xFF0A0C10);
                nb.setGravity(Gravity.CENTER);
                nb.setPadding(V.dp(4), 0, V.dp(4), 0);
                nb.setBackground(V.shape(V.cinemaAccent(), 4f, 0));
                thumb.addView(nb, U.flp(U.WRAP, V.dp(11), Gravity.TOP | Gravity.START, 3, 3, 0, 0));
            } else if (it.kids && markKids) {
                TextView kb = V.caps(this, "Kids", 6.5f, V.TEXT);
                kb.setGravity(Gravity.CENTER);
                kb.setPadding(V.dp(4), 0, V.dp(4), 0);
                kb.setBackground(V.shape(0xCC080A10, 4.5f, V.EDGE_LIGHT));
                thumb.addView(kb, U.flp(U.WRAP, V.dp(12), Gravity.TOP | Gravity.START, 4, 4, 0, 0)); // U units: 3 dp
            }
            p.addView(thumb, new LinearLayout.LayoutParams(V.dp(66), V.dp(42)));
            LinearLayout tx = U.col(this);
            TextView t = V.text(this, it.title, 12, 700, V.TEXT);
            t.setShadowLayer(V.dpf(4), 0, V.dpf(1), 0xB3000000);
            V.ellipsize(t);
            String sub = !TextUtils.isEmpty(it.episode) ? it.episode : remainingLine(it);
            TextView s = V.dim(V.text(this, sub == null ? "Movie" : sub, 9.5f, 500, V.TEXT), 0.85f);
            s.setShadowLayer(V.dpf(4), 0, V.dpf(1), 0xB3000000);
            V.ellipsize(s);
            // Equal-width cards keep the shelf calm: a cut-off title ends in "…" and scrolls while focused.
            int tw = cardWidth - V.dp(6 + 66 + 10 + 12); // padding, thumbnail, gap, padding
            tx.addView(t, new LinearLayout.LayoutParams(tw, U.WRAP));
            tx.addView(s, lp(tw, U.WRAP, 0, 3, 0, 0));
            p.addView(tx, lp(U.WRAP, U.WRAP, 10, 0, 0, 0));
            p.setOnFocusChangeListener((v, has) -> {
                styleCw(p, has);
                V.marquee(t, has);
                V.marquee(s, has);
                if (has) {
                    cwCount.setText(cwItems.size() > 1 ? (idx + 1) + " of " + cwItems.size() : "");
                    String lbl = it.newEpisode ? "New Episode"
                            : (it.watchNextType == Nuvio.Resume.NEXT ? "Up Next" : "Continue watching");
                    showItem(it, lbl);
                }
            });
            p.setOnClickListener(v -> Nuvio.open(this, it));
            p.setOnLongClickListener(v -> {
                showContinueMenu(it);
                return true;
            });
            addToRow(cwRow, p);
        }
        int hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        cwTonight.setText((hour >= 17 || hour < 3) && queued >= 10 ? "·  Tonight · about " + Nuvio.duration(queued * 60000L) + " to catch up" : "");
        refreshDockCaption();
        if (hadFocus) {
            if (cwRow.getChildCount() > 0) {
                int targetIdx = -1;
                if (focusTag != null) {
                    for (int i = 0; i < cwRow.getChildCount(); i++) {
                        if (focusTag.equals(cwRow.getChildAt(i).getTag())) {
                            targetIdx = i;
                            break;
                        }
                    }
                }
                if (targetIdx < 0) {
                    targetIdx = Math.max(0, Math.min(focusIdx, cwRow.getChildCount() - 1));
                }
                final int fi = targetIdx;
                final View target = cwRow.getChildAt(fi);
                if (fi < cwItems.size()) {
                    Nuvio.Item rep = cwItems.get(fi);
                    cwCount.setText(cwItems.size() > 1 ? (fi + 1) + " of " + cwItems.size() : "");
                    String lbl = rep.newEpisode ? "New Episode"
                            : (rep.watchNextType == Nuvio.Resume.NEXT ? "Up Next" : "Continue watching");
                    showItem(rep, lbl);
                }
                if (target != null) target.post(target::requestFocus);
            } else {
                cwCount.setText("");
                View next = firstShelfItem();
                if (next != null) next.post(next::requestFocus);
            }
        }
    }

    /** Dark grey-blue glass behind Continue watching cards: keeps the text readable over bright artwork. */
    private static final int CW_GLASS = 0xB81A1F2B, CW_GLASS_FOCUS = 0xD12E3444;

    /** Dark glass fill with Cinema Glass's equal widths and neutral focus edge. */
    private void styleCw(LinearLayout p, boolean focused) {
        GradientDrawable surface = V.shape(focused ? CW_GLASS_FOCUS : CW_GLASS, 14, 0);
        surface.setStroke(Math.max(1, V.dp(focused ? 1.5f : 1f)), focused ? V.FOCUS : V.LINE);
        p.setBackground(surface);
        p.animate().scaleX(focused ? V.FOCUS_ZOOM : 1f).scaleY(focused ? V.FOCUS_ZOOM : 1f)
                .setDuration(V.FOCUS_MS).setInterpolator(new DecelerateInterpolator()).start();
    }

    /** Shared 16:9 landscape poster card (one grid column, see tileW) used by Watchlist and For you shelves. */
    private FrameLayout makeTitleCard(final Nuvio.Item it, final String heroLabel, float progress,
                                      final Runnable onLongPress, final Runnable onBlur) {
        int tw = tileW(), th = tileH(), pad = V.dp(CARD_PAD);
        final FrameLayout wrap = new FrameLayout(this);
        wrap.setFocusable(true);
        wrap.setFocusableInTouchMode(true);
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);
        wrap.setLayoutParams(new LinearLayout.LayoutParams(tw + pad * 2, th + pad * 2));

        final FrameLayout t = new FrameLayout(this);
        V.round(t, 11);
        t.setBackground(V.shape(0xFF151822, 11, 0));
        final ImageView iv = V.image(this, ImageView.ScaleType.CENTER_CROP);
        t.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        final int lblMode = prefs.getInt(U.P_POSTER_LABELS, 1);
        final View scrim = new View(this);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[] {0xCC06080E, 0x0006080E}));
        t.addView(scrim, U.flp(U.MATCH, V.dp(30), Gravity.BOTTOM));
        String cap = !TextUtils.isEmpty(it.year) ? it.title + " \u00b7 " + it.year : it.title;
        final TextView name = V.text(this, cap, 9.5f, 700, V.TEXT);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setShadowLayer(V.dpf(4), 0, V.dpf(1), 0xB3000000);
        t.addView(name, U.flp(U.MATCH, U.WRAP, Gravity.BOTTOM, 7, 0, 7, progress > 0 ? 8 : 5));
        if (lblMode == 0) {
            scrim.setVisibility(View.GONE);
            name.setVisibility(View.GONE);
        } else if (lblMode == 1) {
            scrim.setAlpha(0f);
            name.setAlpha(0f);
        }
        if (progress > 0) {
            FrameLayout bar = new FrameLayout(this);
            bar.setBackground(V.shape(0x59FFFFFF, 1.5f, 0));
            View fill = new View(this);
            fill.setBackground(V.shape(V.accent(), 1.5f, 0));
            fill.setPivotX(0);
            fill.setScaleX(progress);
            bar.addView(fill, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            t.addView(bar, U.flp(U.MATCH, V.dp(2.5f), Gravity.BOTTOM, 7, 0, 7, 3));
        }
        String art = !TextUtils.isEmpty(it.thumb) ? Img.sized(it.thumb, "w300")
                : (!TextUtils.isEmpty(it.poster) ? Img.sized(it.poster, "w300") : it.posterTall);
        if (!TextUtils.isEmpty(art)) loadArt(iv, art, tw);
        wrap.addView(t, new FrameLayout.LayoutParams(tw, th, Gravity.CENTER));

        final View ring = new View(this);
        GradientDrawable rg = V.shape(0, 14, 0);
        rg.setStroke(V.dp(1.5f), V.FOCUS);
        ring.setBackground(rg);
        ring.setAlpha(0f);
        wrap.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        wrap.setContentDescription(it.title);
        wrap.setOnFocusChangeListener((v, has) -> {
            wrap.animate().scaleX(has ? V.FOCUS_ZOOM : 1f).scaleY(has ? V.FOCUS_ZOOM : 1f)
                    .setDuration(V.FOCUS_MS).setInterpolator(new DecelerateInterpolator()).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(V.FOCUS_MS).start();
            if (lblMode == 1) {
                scrim.animate().alpha(has ? 1f : 0f).setDuration(V.FOCUS_MS).start();
                name.animate().alpha(has ? 1f : 0f).setDuration(V.FOCUS_MS).start();
            }
            if (has) {
                showItem(it, heroLabel);
            } else if (onBlur != null) {
                onBlur.run();
            }
        });
        wrap.setOnClickListener(v -> openDetails(it));
        wrap.setOnLongClickListener(v -> {
            if (onLongPress != null) onLongPress.run();
            return true;
        });
        return wrap;
    }

    private static final String WL_SWITCH = "wl:switch";
    private static final String FY_EXTRA = "picked from what you save and watch";

    /** "Because you liked Dune" reads as "because you liked Dune" after the FOR YOU heading; null = no reason. */
    static String fyReasonPhrase(String channel) {
        if (TextUtils.isEmpty(channel) || "For you".equals(channel)) return null;
        return channel.startsWith("Because ") ? "b" + channel.substring(1) : channel;
    }

    /** Puts the focused pick's reason next to the For you heading, or the usual line when none is focused. */
    private void showFyReason(String why) {
        if (wlExtra == null || !wlOnFy) return;
        boolean has = !TextUtils.isEmpty(why);
        wlExtra.setText(has ? why : FY_EXTRA);
    }

    /**
     * Fills the shared Watchlist / For you shelf. When both lists have titles, a switch tile leads the row.
     * A refill while the row has focus keeps it on the same title (or the nearest one, or the switch).
     */
    private void fillWatchlist() {
        if (wlRow == null || wlBlock == null) return;
        View cur = getCurrentFocus();
        final boolean hadFocus = cur != null && cur.getParent() == wlRow;
        final Object focusTag = hadFocus ? cur.getTag() : null;
        final int focusIdx = hadFocus ? wlRow.indexOfChild(cur) : -1;
        final AnchoredRow scroll = wlRow.getParent() instanceof AnchoredRow ? (AnchoredRow) wlRow.getParent() : null;
        final int scrollX = scroll != null ? scroll.getScrollX() : 0;
        final boolean wasOnFy = wlOnFy;
        wlRow.removeAllViews();
        boolean useTraktWl = TraktClient.Logic.shouldUseTraktWatchlist(
                TraktClient.isSignedIn(this), TraktClient.needsReconnect(this), traktWatchlist != null);
        List<Nuvio.Item> saved = useTraktWl ? traktWatchlist : Watchlist.load(this);
        boolean hasFy = prefs.getBoolean(U.P_FY_ON, true) && !fyItems.isEmpty();
        if (saved.isEmpty() && !hasFy) {
            wlOnFy = false;
            wlBlock.setVisibility(View.GONE);
            refreshDockCaption();
            if (hadFocus) {
                View next = firstShelfItem();
                if (next != null) next.post(next::requestFocus);
            }
            return;
        }
        // Keep the side the viewer is on while they are in the row (e.g. adding a For you title to the Watchlist).
        boolean want = hadFocus ? wasOnFy : prefs.getBoolean(U.P_WL_FY, false);
        wlOnFy = hasFy && (saved.isEmpty() || want);
        wlBlock.setVisibility(View.VISIBLE);
        if (wlTitle != null) wlTitle.setText(wlOnFy ? "For you" : "Watchlist");
        if (wlExtra != null) {
            wlExtra.setText(wlOnFy ? FY_EXTRA : (useTraktWl ? "Trakt" : "saved"));
        }
        if (!saved.isEmpty() && hasFy) addToRow(wlRow, makeShelfSwitch(!wlOnFy));
        if (wlOnFy) {
            for (final Nuvio.Item it : fyItems) {
                final String reason = TextUtils.isEmpty(it.channel) ? "For you" : it.channel;
                FrameLayout wrap = makeTitleCard(it, reason, 0f, () -> showForYouMenu(it), this::applyFyPendingOnLeave);
                wrap.setTag("fy:" + ForYou.itemKey(it));
                if (cinemaDock) {
                    // The hero drops its eyebrow while the shelves are open, so the heading carries the reason.
                    final View.OnFocusChangeListener base = wrap.getOnFocusChangeListener();
                    final String why = fyReasonPhrase(it.channel);
                    wrap.setOnFocusChangeListener((v, has) -> {
                        base.onFocusChange(v, has);
                        showFyReason(has ? why : null);
                    });
                }
                addToRow(wlRow, wrap);
            }
        } else {
            int wlLimit = Math.min(saved.size(), 25);
            for (int wi = 0; wi < wlLimit; wi++) {
                final Nuvio.Item it = saved.get(wi);
                final Nuvio.Item cwInit = findInContinue(it);
                final float cwProg = cwInit != null ? cwInit.progress() : 0f;
                FrameLayout wrap = makeTitleCard(it, "Watchlist", cwProg, () -> showWatchlistMenu(it), this::applyFyPendingOnLeave);
                wrap.setTag("wl:" + ForYou.itemKey(it));
                addToRow(wlRow, wrap);
            }
        }
        refreshDockCaption();
        if (hadFocus) {
            View target = null;
            if (focusTag != null) {
                for (int i = 0; i < wlRow.getChildCount() && target == null; i++) {
                    if (focusTag.equals(wlRow.getChildAt(i).getTag())) target = wlRow.getChildAt(i);
                }
            }
            if (target == null && wlRow.getChildCount() > 0) {
                target = wlRow.getChildAt(Math.max(0, Math.min(focusIdx, wlRow.getChildCount() - 1)));
            }
            if (target != null && scroll != null) {
                final int restoreInput = inputVersion;
                scroll.restoreFocusAfterRefresh(target, WL_SWITCH.equals(focusTag) ? 0 : scrollX,
                        () -> inputVersion == restoreInput && started && (!cinemaDock || shelvesOpen));
            } else if (target != null) {
                target.post(target::requestFocus);
            }
        }
    }

    /**
     * Switch tile at the start of the Watchlist shelf: shows which list OK flips to. It takes a whole grid column,
     * so the titles after it line up with the streaming services below.
     */
    private FrameLayout makeShelfSwitch(final boolean toFy) {
        int tw = tileW(), th = tileH(), pad = V.dp(CARD_PAD);
        final FrameLayout wrap = new FrameLayout(this);
        wrap.setFocusable(true);
        wrap.setFocusableInTouchMode(true);
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);
        wrap.setTag(WL_SWITCH);
        wrap.setLayoutParams(new LinearLayout.LayoutParams(tw + pad * 2, th + pad * 2));

        LinearLayout t = U.col(this);
        t.setGravity(Gravity.CENTER);
        t.setBackground(V.shape(0x24FFFFFF, 11, V.LINE));
        int ic = V.dp(17);
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(toFy ? Glyphs.sparkle(ic, V.accent()) : Glyphs.bookmark(ic, V.accent()));
        t.addView(icon, new LinearLayout.LayoutParams(U.WRAP, ic));
        TextView label = V.text(this, toFy ? "For you" : "Watchlist", 10.5f, 700, V.TEXT);
        label.setSingleLine(true);
        t.addView(label, lp(U.WRAP, U.WRAP, 0, 5, 0, 0));
        TextView hint = V.text(this, "OK to switch", 8.5f, 600, U.alpha(V.TEXT, EXTRA_ALPHA));
        hint.setSingleLine(true);
        t.addView(hint, lp(U.WRAP, U.WRAP, 0, 2, 0, 0));
        wrap.addView(t, new FrameLayout.LayoutParams(tw, th, Gravity.CENTER));

        final View ring = new View(this);
        GradientDrawable rg = V.shape(0, 14, 0);
        rg.setStroke(V.dp(1.5f), V.FOCUS);
        ring.setBackground(rg);
        ring.setAlpha(0f);
        wrap.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        wrap.setContentDescription(toFy ? "Show For you" : "Show Watchlist");
        wrap.setOnFocusChangeListener((v, has) -> {
            wrap.animate().scaleX(has ? V.FOCUS_ZOOM : 1f).scaleY(has ? V.FOCUS_ZOOM : 1f)
                    .setDuration(V.FOCUS_MS).setInterpolator(new DecelerateInterpolator()).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(V.FOCUS_MS).start();
            if (!has) applyFyPendingOnLeave();
        });
        wrap.setOnClickListener(v -> {
            prefs.edit().putBoolean(U.P_WL_FY, toFy).apply();
            wlOnFy = toFy;
            if (fyPending != null) {
                fyItems.clear();
                fyItems.addAll(fyPending);
                fyKeys = keysOf(fyPending);
                fyPending = null;
            }
            fillWatchlist();
            V.unclip(wlRow);
            wlRow.setAlpha(0.35f);
            wlRow.animate().alpha(1f).setDuration(200).start();
        });
        return wrap;
    }

    private void showWatchlistMenu(final Nuvio.Item it) {
        if (it == null || glassMenu == null) return;
        final Nuvio.Item cwMatch = findInContinue(it);
        final List<String> players = U.installedPlayerPkgs(this);
        final boolean multi = players.size() > 1;
        final String openLbl = cwMatch != null
                ? Nuvio.Resume.label(cwMatch.watchNextType, cwMatch.positionMs, U.nuvioLabel(this, cwMatch.pkg))
                : "Open in " + U.playerLabel(this, U.playerPkg(this));
        final boolean traktOn = TraktClient.isConnected(this);
        final List<String> opts = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        opts.add("Details");
        acts.add(() -> openDetails(cwMatch != null ? cwMatch : it));
        opts.add(openLbl);
        acts.add(() -> {
            if (cwMatch != null) Nuvio.open(this, cwMatch);
            else Streaming.open(this, it);
        });
        if (multi) {
            opts.add("Open with\u2026");
            acts.add(() -> showOpenWithMenu(cwMatch != null ? cwMatch : it, players));
        }
        opts.add("Remove from Watchlist");
        acts.add(() -> toggleTraktOrLocalWatchlist(it, false));
        if (traktOn && !"series".equalsIgnoreCase(it.type) && !"tv".equalsIgnoreCase(it.type)) {
            opts.add("Mark watched");
            acts.add(() -> markSingleWatchedOptimistic(it));
        }
        glassMenu.show(it.title, opts.toArray(new String[0]), which -> acts.get(which).run());
    }

    /** New For you picks wait while the viewer is in the shelf, then land once focus leaves it. */
    private void applyFyPendingOnLeave() {
        if (fyPending == null) return;
        U.MAIN.post(() -> {
            View cur = getCurrentFocus();
            if (fyPending != null && wlRow != null && (cur == null || cur.getParent() != wlRow)) {
                List<Nuvio.Item> next = fyPending;
                fyPending = null;
                fyItems.clear();
                fyItems.addAll(next);
                fyKeys = keysOf(next);
                fillWatchlist();
                V.unclip(wlRow);
            }
        });
    }

    /** What the For you cards show (not just which titles), so a language change or new reason still redraws. */
    private static String keysOf(List<Nuvio.Item> items) {
        StringBuilder sb = new StringBuilder();
        for (Nuvio.Item it : items) {
            sb.append(ForYou.itemKey(it)).append('|').append(it.title).append('|')
                    .append(it.channel).append('|').append(it.thumb).append(';');
        }
        return sb.toString();
    }

    private void showForYouMenu(final Nuvio.Item it) {
        if (it == null || glassMenu == null) return;
        final List<String> players = U.installedPlayerPkgs(this);
        final boolean multi = players.size() > 1;
        final String openLbl = "Open in " + U.playerLabel(this, U.playerPkg(this));
        final boolean traktOn = TraktClient.isConnected(this);
        final boolean saved = traktOn ? TraktClient.isInCachedWatchlist(this, it) : Watchlist.contains(this, it);
        final String wlLbl = saved ? "Remove from Watchlist" : "+ Add to Watchlist";
        String[] opts = multi
                ? new String[] {"Details", openLbl, "Open with\u2026", wlLbl, "Not interested"}
                : new String[] {"Details", openLbl, wlLbl, "Not interested"};
        glassMenu.show(it.title, opts, which -> {
            if (which == 0) {
                openDetails(it);
            } else if (which == 1) {
                Streaming.open(this, it);
            } else if (multi && which == 2) {
                showOpenWithMenu(it, players);
            } else if ((!multi && which == 2) || (multi && which == 3)) {
                toggleTraktOrLocalWatchlist(it, !saved);
            } else {
                ForYou.hide(this, it);
                String rk = ForYou.itemKey(it);
                for (int i = fyItems.size() - 1; i >= 0; i--) {
                    if (rk.equals(ForYou.itemKey(fyItems.get(i)))) fyItems.remove(i);
                }
                fyKeys = keysOf(fyItems);
                fyPending = null;
                fillWatchlist();
                if (wlRow != null) V.unclip(wlRow);
                Toast.makeText(this, "Got it \u2014 fewer like this", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void loadForYou() {
        if (prefs == null || !prefs.getBoolean(U.P_FY_ON, true)) return;
        if (fyInFlight) { fyReloadQueued = true; return; }
        fyInFlight = true;
        fyReloadQueued = false;
        final Context app = getApplicationContext();
        final List<Nuvio.Item> cwSnap = new ArrayList<>(cwItems);
        final int expectedRev;
        final String expectedId;
        final List<Nuvio.Item> wlSnap;
        synchronized (Profiles.class) {
            expectedRev = Profiles.revision(app);
            expectedId = Profiles.activeId(app);
            wlSnap = Watchlist.load(app);
        }
        U.IO.execute(() -> {
            final ForYou.Result res = ForYou.build(app, cwSnap, wlSnap, expectedRev, expectedId);
            U.MAIN.post(() -> {
                fyInFlight = false;
                if (isDestroyed()) return;
                if (fyReloadQueued) {
                    fyReloadQueued = false;
                    loadForYou();
                    return;
                }
                if (!ForYou.sameProfile(expectedRev, expectedId, Profiles.revision(app), Profiles.activeId(app))) {
                    return;
                }
                if (!prefs.getBoolean(U.P_FY_ON, true)) return;
                fyDayIndex = res.dayIndex > 0 ? res.dayIndex : ForYou.currentDayIndex();
                String nextKeys = keysOf(res.items);
                if (nextKeys.equals(fyKeys)) {
                    fyPending = null; // the newest picks are already on screen; drop any older queued list
                    return;
                }
                View cur = getCurrentFocus();
                if (wlRow != null && cur != null && cur.getParent() == wlRow) {
                    fyPending = new ArrayList<>(res.items);
                    return;
                }
                fyPending = null;
                fyItems.clear();
                fyItems.addAll(res.items);
                fyKeys = nextKeys;
                if (prefs.getBoolean(U.P_SPOT_MIX_FY, true)) mergePick();
                fillWatchlist();
                if (wlRow != null) V.unclip(wlRow);
            });
        });
    }

    private void showOpenWithMenu(final Nuvio.Item it, final List<String> players) {
        if (it == null || glassMenu == null || players == null || players.isEmpty()) return;
        String[] labels = new String[players.size()];
        for (int i = 0; i < players.size(); i++) labels[i] = U.playerLabel(this, players.get(i));
        glassMenu.show("Open with\u2026", labels, pi -> Streaming.openIn(this, it, players.get(pi)));
    }

    private void showContinueMenu(final Nuvio.Item it) {
        if (it == null || glassMenu == null) return;
        final List<String> players = U.installedPlayerPkgs(this);
        final boolean multiPlayer = players.size() > 1;
        final boolean multiProfile = Profiles.isMultiProfile(this);
        final String openLbl = Nuvio.Resume.label(it.watchNextType, it.positionMs, U.nuvioLabel(this, it.pkg));
        final List<String> opts = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        opts.add("Details");
        acts.add(() -> openDetails(it));
        opts.add(openLbl);
        acts.add(() -> Nuvio.open(this, it));
        if (multiPlayer) {
            opts.add("Open with\u2026");
            acts.add(() -> showOpenWithMenu(it, players));
        }
        if (multiProfile) {
            final String activeId = Profiles.activeId(this);
            final List<Profiles.Profile> others = new ArrayList<>();
            for (Profiles.Profile p : Profiles.list(this)) if (!p.id.equals(activeId)) others.add(p);
            opts.add("Not mine");
            acts.add(() -> {
                Profiles.markCwNotMine(this, it);
                Toast.makeText(this, "Removed from your Continue watching", Toast.LENGTH_SHORT).show();
            });
            if (others.size() == 1) {
                final Profiles.Profile other = others.get(0);
                opts.add("It\u2019s " + other.name + "\u2019s");
                acts.add(() -> {
                    Profiles.assignCwTo(this, it, other.id);
                    Toast.makeText(this, "Moved to " + other.name + "\u2019s Continue watching", Toast.LENGTH_SHORT).show();
                });
            } else if (others.size() > 1) {
                opts.add("Move to another profile\u2026");
                acts.add(() -> {
                    String[] names = new String[others.size()];
                    for (int i = 0; i < others.size(); i++) names[i] = others.get(i).name;
                    glassMenu.show("Move to profile", names, idx -> {
                        Profiles.Profile target = others.get(idx);
                        Profiles.assignCwTo(this, it, target.id);
                        Toast.makeText(this, "Moved to " + target.name + "\u2019s Continue watching", Toast.LENGTH_SHORT).show();
                    });
                });
            }
            opts.add("Show for everyone");
            acts.add(() -> {
                Profiles.shareCwForAll(this, it);
                Toast.makeText(this, "Shown for all profiles", Toast.LENGTH_SHORT).show();
            });
        }
        if (TraktClient.isConnected(this)) {
            boolean isShow = "series".equalsIgnoreCase(it.type) || "tv".equalsIgnoreCase(it.type);
            if (isShow && it.seasonNum > 0 && it.episodeNum > 0) {
                opts.add(String.format(java.util.Locale.US, "Mark S%02dE%02d watched", it.seasonNum, it.episodeNum));
                acts.add(() -> markSingleWatchedOptimistic(it));
            } else if (!isShow) {
                opts.add("Mark movie watched");
                acts.add(() -> markSingleWatchedOptimistic(it));
            }
            final boolean inWl = TraktClient.isInCachedWatchlist(this, it);
            opts.add(inWl ? "Remove from Watchlist" : "+ Add to Watchlist");
            acts.add(() -> toggleTraktOrLocalWatchlist(it, !inWl));
            if (it.traktPlaybackId > 0) {
                opts.add("Remove from Continue Watching");
                acts.add(() -> confirmRemovePlayback(it));
            }
            if (isShow) {
                opts.add("Hide show from Up Next");
                acts.add(() -> confirmHideShowUpNext(it));
            }
        } else {
            opts.add("Hide from Continue watching");
            acts.add(() -> hideContinueItem(it));
        }
        glassMenu.show(it.title, opts.toArray(new String[0]), which -> acts.get(which).run());
    }

    /** Optimistic Watchlist add/remove (no confirm); rolls back with a short toast on API failure. */
    private void toggleTraktOrLocalWatchlist(final Nuvio.Item it, final boolean add) {
        if (it == null) return;
        if (!TraktClient.isConnected(this)) {
            if (add) { if (!Watchlist.contains(this, it)) Watchlist.toggle(this, it); }
            else Watchlist.remove(this, it);
            return;
        }
        final List<Nuvio.Item> prev = traktWatchlist == null ? TraktClient.loadCachedWatchlist(this) : new ArrayList<>(traktWatchlist);
        traktWatchlist = TraktClient.updateCachedWatchlist(this, it, add);
        fillWatchlist();
        if (wlRow != null) V.unclip(wlRow);
        TraktClient.WriteCb cb = (ok, code) -> {
            if (!ok) {
                traktWatchlist = prev;
                TraktClient.updateCachedWatchlist(this, it, !add);
                fillWatchlist();
                if (wlRow != null) V.unclip(wlRow);
                Toast.makeText(this, "Trakt watchlist update failed", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, add ? "Added to Trakt Watchlist" : "Removed from Trakt Watchlist", Toast.LENGTH_SHORT).show();
            }
        };
        if (add) TraktClient.addToWatchlist(this, it, cb);
        else TraktClient.removeFromWatchlist(this, it, cb);
    }

    /** Single movie or episode mark-watched (no confirm); optimistically updates Continue & Up Next and rolls back on error. */
    private void markSingleWatchedOptimistic(final Nuvio.Item it) {
        if (it == null || !TraktClient.isConnected(this)) return;
        final List<Nuvio.Item> snapshot = nuvio != null ? new ArrayList<>(nuvio.continueWatching) : null;
        final String key = TraktClient.Logic.dedupKey(it);
        if (nuvio != null) {
            for (int i = nuvio.continueWatching.size() - 1; i >= 0; i--) {
                if (key.equals(TraktClient.Logic.dedupKey(nuvio.continueWatching.get(i)))) {
                    nuvio.continueWatching.remove(i);
                }
            }
            fillContinue();
        }
        boolean isShow = "series".equalsIgnoreCase(it.type) || "tv".equalsIgnoreCase(it.type);
        TraktClient.WriteCb cb = (ok, code) -> {
            if (!ok) {
                if (nuvio != null && snapshot != null) {
                    nuvio.continueWatching.clear();
                    nuvio.continueWatching.addAll(snapshot);
                    fillContinue();
                }
                Toast.makeText(this, "Couldn't mark watched on Trakt", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "Marked watched on Trakt", Toast.LENGTH_SHORT).show();
            }
        };
        if (isShow && it.seasonNum > 0 && it.episodeNum > 0) {
            TraktClient.markEpisodeWatched(this, it, it.seasonNum, it.episodeNum, cb);
        } else if (!isShow) {
            TraktClient.markMovieWatched(this, it, cb);
        }
    }

    private void confirmRemovePlayback(final Nuvio.Item it) {
        if (it == null || it.traktPlaybackId <= 0 || glassMenu == null) return;
        glassMenu.show("Remove " + it.title + " from Continue Watching?",
                new String[] {"Remove", "Cancel"}, which -> {
                    if (which != 0) return;
                    final List<Nuvio.Item> snapshot = nuvio != null ? new ArrayList<>(nuvio.continueWatching) : null;
                    if (nuvio != null) {
                        for (int i = nuvio.continueWatching.size() - 1; i >= 0; i--) {
                            if (nuvio.continueWatching.get(i).traktPlaybackId == it.traktPlaybackId) {
                                nuvio.continueWatching.remove(i);
                            }
                        }
                        fillContinue();
                    }
                    TraktClient.removePlayback(this, it.traktPlaybackId, (ok, code) -> {
                        if (!ok) {
                            if (nuvio != null && snapshot != null) {
                                nuvio.continueWatching.clear();
                                nuvio.continueWatching.addAll(snapshot);
                                fillContinue();
                            }
                            Toast.makeText(this, "Couldn't remove from Continue Watching", Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(this, "Removed from Continue Watching", Toast.LENGTH_SHORT).show();
                        }
                    });
                });
    }

    private void confirmHideShowUpNext(final Nuvio.Item it) {
        if (it == null || glassMenu == null) return;
        glassMenu.show("Hide " + it.title + " from Up Next on Trakt?",
                new String[] {"Hide show", "Cancel"}, which -> {
                    if (which != 0) return;
                    final List<Nuvio.Item> snapshot = nuvio != null ? new ArrayList<>(nuvio.continueWatching) : null;
                    final String key = TraktClient.Logic.dedupKey(it);
                    if (nuvio != null) {
                        for (int i = nuvio.continueWatching.size() - 1; i >= 0; i--) {
                            if (key.equals(TraktClient.Logic.dedupKey(nuvio.continueWatching.get(i)))) {
                                nuvio.continueWatching.remove(i);
                            }
                        }
                        fillContinue();
                    }
                    TraktClient.hideShowFromProgress(this, it, (ok, code) -> {
                        if (!ok) {
                            if (nuvio != null && snapshot != null) {
                                nuvio.continueWatching.clear();
                                nuvio.continueWatching.addAll(snapshot);
                                fillContinue();
                            }
                            Toast.makeText(this, "Couldn't hide show on Trakt", Toast.LENGTH_SHORT).show();
                        } else {
                            Toast.makeText(this, "Hidden from Up Next on Trakt", Toast.LENGTH_SHORT).show();
                        }
                    });
                });
    }

    /** Polls GET /sync/last_activities (throttled 60s) and selectively refetches only changed Trakt categories. */
    private void checkTraktFreshness() {
        if (!TraktClient.isConnected(this)) return;
        final String forProfile = shownProfileId;
        final int forRestore = shownRestoreGen;
        final Context app = getApplicationContext();
        U.IO.execute(() -> {
            TraktClient.ActivityDiff diff = TraktClient.checkLastActivities(app, false);
            if (diff == null || !diff.anyChanged()) return;
            if (diff.playbackChanged || diff.watchedChanged) {
                final Nuvio.Result local = Nuvio.load(app, prefs.getBoolean(U.P_HERO_FILL, true));
                final List<Nuvio.Item> merged = TraktClient.refreshContinueAndUpNext(app, local.continueWatching);
                if (merged != null) {
                    local.continueWatching.clear();
                    local.continueWatching.addAll(merged);
                    final Nuvio.Item pick = Streaming.becauseYouWatched(app, local.continueWatching);
                    final String sig = "trakt-fresh:" + System.currentTimeMillis();
                    U.MAIN.post(() -> {
                        if (isDestroyed() || !TextUtils.equals(forProfile, shownProfileId) || forRestore != shownRestoreGen) return;
                        applyNuvioResult(local, pick, sig);
                    });
                }
            }
            if (diff.watchlistChanged) {
                final List<Nuvio.Item> wl = TraktClient.refreshWatchlist(app);
                if (wl != null) {
                    U.MAIN.post(() -> {
                        if (isDestroyed() || !TextUtils.equals(forProfile, shownProfileId) || forRestore != shownRestoreGen) return;
                        traktWatchlist = wl;
                        fillWatchlist();
                        if (wlRow != null) V.unclip(wlRow);
                    });
                }
            }
        });
    }

    private void hideContinueItem(final Nuvio.Item it) {
        if (it == null || prefs == null) return;
        String key = cwHideKey(it);
        if (key.isEmpty()) return;
        java.util.Map<String, Long> map = parseHiddenCw(prefs.getString(U.P_CW_HIDDEN, ""));
        long stamp = Math.max(it.engaged, System.currentTimeMillis());
        map.put(key, stamp);
        prefs.edit().putString(U.P_CW_HIDDEN, formatHiddenCw(map)).apply();
        Toast.makeText(this, "Hidden from Continue watching", Toast.LENGTH_SHORT).show();
    }

    /** Clean Liquid Glass long-press menu: Details, Continue watching / Open in <player>, optional Open with…. */
    private void showTitleMenu(final Nuvio.Item it, boolean isWatching, final Runnable onLaunch) {
        if (it == null || glassMenu == null) return;
        final List<String> players = U.installedPlayerPkgs(this);
        final boolean multi = players.size() > 1;
        final String openLbl = isWatching ? "Continue watching" : "Open in " + U.playerLabel(this, U.playerPkg(this));
        final boolean traktOn = TraktClient.isConnected(this);
        final boolean inWl = traktOn ? TraktClient.isInCachedWatchlist(this, it) : Watchlist.contains(this, it);
        final List<String> opts = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        opts.add("Details");
        acts.add(() -> openDetails(it));
        opts.add(openLbl);
        acts.add(onLaunch);
        if (multi) {
            opts.add("Open with\u2026");
            acts.add(() -> showOpenWithMenu(it, players));
        }
        opts.add(inWl ? "Remove from Watchlist" : "+ Add to Watchlist");
        acts.add(() -> toggleTraktOrLocalWatchlist(it, !inWl));
        if (traktOn && !"series".equalsIgnoreCase(it.type) && !"tv".equalsIgnoreCase(it.type)) {
            opts.add("Mark watched");
            acts.add(() -> markSingleWatchedOptimistic(it));
        }
        glassMenu.show(it.title, opts.toArray(new String[0]), which -> acts.get(which).run());
    }

    private Nuvio.Item findInContinue(Nuvio.Item it) {
        if (it == null) return null;
        for (Nuvio.Item c : cwItems) {
            if (sameContinueTitle(it, c)) return c;
        }
        return null;
    }

    static boolean sameContinueTitle(Nuvio.Item title, Nuvio.Item candidate) {
        if (!mediaType(title).equals(mediaType(candidate))) return false;
        if (title.tmdbId > 0 && (candidate.tmdbId == title.tmdbId || candidate.matchId == title.tmdbId)) return true;
        String ct = candidate.title == null ? "" : candidate.title.trim();
        if (ct.isEmpty()) return false;
        if (title.title != null && ct.equalsIgnoreCase(title.title.trim())) return true;
        return title.origTitle != null && !title.origTitle.trim().isEmpty()
                && ct.equalsIgnoreCase(title.origTitle.trim());
    }

    static String cwHideKey(Nuvio.Item it) {
        if (it == null) return "";
        long id = it.tmdbId > 0 ? it.tmdbId : it.matchId;
        if (id > 0) return mediaType(it) + ":id:" + id;
        String t = it.title == null ? "" : it.title.trim().toLowerCase(java.util.Locale.ROOT);
        t = t.replace('|', ' ').replace('=', ' ').replace('\n', ' ');
        return t.isEmpty() ? "" : mediaType(it) + ":t:" + t;
    }

    static java.util.Map<String, Long> parseHiddenCw(String raw) {
        java.util.Map<String, Long> out = new java.util.LinkedHashMap<>();
        if (raw == null || raw.isEmpty()) return out;
        for (String line : raw.split("\n")) {
            int eq = line.lastIndexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq).trim();
            if (k.isEmpty()) continue;
            try { out.put(k, Long.parseLong(line.substring(eq + 1).trim())); } catch (Throwable ignored) {}
        }
        return out;
    }

    static String formatHiddenCw(java.util.Map<String, Long> map) {
        if (map == null || map.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (java.util.Map.Entry<String, Long> e : map.entrySet()) {
            if (count++ >= 120) break;
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    /** True when the user hid this item and hasn't re-watched it since. */
    static boolean isCwHidden(Nuvio.Item it, java.util.Map<String, Long> hidden) {
        if (it == null || hidden == null || hidden.isEmpty()) return false;
        Long at = hidden.get(cwHideKey(it));
        if (at == null && it.title != null && !it.title.trim().isEmpty()) {
            String titleKey = mediaType(it) + ":t:" + it.title.trim().toLowerCase(java.util.Locale.ROOT)
                    .replace('|', ' ').replace('=', ' ').replace('\n', ' ');
            at = hidden.get(titleKey);
        }
        if (at == null) return false;
        return it.engaged <= 0 || it.engaged <= at;
    }

    static void filterHiddenCw(List<Nuvio.Item> list, java.util.Map<String, Long> hidden) {
        if (list == null || list.isEmpty() || hidden == null || hidden.isEmpty()) return;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (isCwHidden(list.get(i), hidden)) list.remove(i);
        }
    }

    private String remainingLine(Nuvio.Item it) {
        if (!TraktClient.Logic.shouldShowRemainingTime(it.durationMs, it.progressPct)) return it.meta();
        long left = Math.max(0, it.durationMs - it.positionMs);
        return Nuvio.duration(left) + " left";
    }

    private void showItem(Nuvio.Item it, String label) {
        String line = !TextUtils.isEmpty(it.episode) ? it.episode : it.meta();
        String remaining = null;
        if (TraktClient.Logic.shouldShowRemainingTime(it.durationMs, it.progressPct)) {
            long left = Math.max(0, it.durationMs - it.positionMs);
            Calendar c = Calendar.getInstance();
            c.add(Calendar.MILLISECOND, (int) left);
            String doneAt = prefs.getBoolean(U.P_CLOCK_24H, true)
                    ? DateFormat.format("HH:mm", c.getTime()).toString()
                    : DateFormat.getTimeFormat(this).format(c.getTime());
            remaining = Nuvio.duration(left) + " left · done by " + doneAt;
        }
        String logo = it.logo;
        final String k = it.key();
        setHero(k, label, it.title, logo, line, it.progress(), remaining, Img.sized(it.art(), tmdbWallSize()));
        if (TextUtils.isEmpty(logo) && it.tmdbId > 0) {
            U.IO.execute(() -> {
                String l = Streaming.tmdbLogo(getApplicationContext(), it);
                if (l != null) U.MAIN.post(() -> {
                    it.logo = l;
                    if (k.equals(heroKey)) Img.load(this, l, V.dp(420), bm -> {
                        if (bm != null && k.equals(heroKey)) { heroLogo.setImageBitmap(bm); heroLogo.setVisibility(View.VISIBLE); heroTitle.setVisibility(View.GONE); }
                    });
                });
            });
        }
    }

    // --- streaming services (Nuvio Personalized folders)

    private void fillServices() {
        svcRow.removeAllViews();
        int tw = tileW(), th = tileH();
        // With the Cinema Dock, Live TV already has its own dock icon on the first page.
        if (!cinemaDock) addLiveTile(tw, th);
        List<Streaming.Service> ordered = new ArrayList<>();
        for (Streaming.Service sv : Streaming.ALL) {
            if (!prefs.getBoolean("svc_hide_" + sv.key, false) && prefs.getBoolean("svc_pin_" + sv.key, false)) ordered.add(sv);
        }
        for (Streaming.Service sv : Streaming.ALL) {
            if (!prefs.getBoolean("svc_hide_" + sv.key, false) && !prefs.getBoolean("svc_pin_" + sv.key, false)) ordered.add(sv);
        }
        for (final Streaming.Service sv : ordered) {
            final int pad = V.dp(3);
            final FrameLayout wrap = new FrameLayout(this);
            wrap.setFocusable(true);
            wrap.setFocusableInTouchMode(true);
            wrap.setClipChildren(false);
            wrap.setClipToPadding(false);
            wrap.setLayoutParams(new LinearLayout.LayoutParams(tw + pad * 2, th + pad * 2));

            final FrameLayout t = new FrameLayout(this);
            V.round(t, 11);
            // Clear glass (or the flat colour of the service's own cover) and the brand logo, with a neutral rim.
            final int[] tileFill = {SVC_FILL, SVC_FILL_FOCUS};
            final GradientDrawable tileBg = V.shape(tileFill[0], 11, V.HAIRLINE);
            t.setBackground(tileBg);
            final TextView name = V.text(this, sv.name, 12, 800, V.TEXT);
            name.setGravity(Gravity.CENTER);
            name.setMaxLines(2);
            t.addView(name, U.flp(U.MATCH, U.WRAP, Gravity.CENTER, 4, 0, 4, 0));
            final boolean hasLogo = !TextUtils.isEmpty(sv.logo);
            final ImageView cover = V.image(this, hasLogo ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
            if (hasLogo) {
                // Until it is measured (and if it turns out to be a picture), a logo fits the tile's logo box.
                int px = Math.round(tw * (1 - LogoFit.BOX_W) / 2), py = Math.round(th * (1 - LogoFit.BOX_H) / 2);
                cover.setPadding(px, py, px, py);
            }
            t.addView(cover, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            final String art = hasLogo ? sv.logo : sv.cover;
            final LogoFit.Art ready = LogoFit.cached(art, tw, th);
            if (ready != null) {
                showLogo(wrap, tileBg, tileFill, name, cover, ready, false);
            } else if (!TextUtils.isEmpty(art)) {
                final Context app = getApplicationContext();
                U.IMG.execute(() -> {
                    final LogoFit.Art a = LogoFit.load(app, art, tw, th);
                    if (a != null) U.MAIN.post(() -> showLogo(wrap, tileBg, tileFill, name, cover, a, true));
                });
            }
            FrameLayout.LayoutParams innerLp = new FrameLayout.LayoutParams(tw, th, Gravity.CENTER);
            wrap.addView(t, innerLp);

            final View ring = new View(this);
            GradientDrawable rg = V.shape(0, 14, 0);
            rg.setStroke(V.dp(1.5f), V.FOCUS);
            ring.setBackground(rg);
            ring.setAlpha(0f);
            wrap.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

            wrap.setContentDescription(sv.name);
            // Focus keeps the logo as it is (no brand animation): a lighter tile and the ring, like the other cards.
            wrap.setOnFocusChangeListener((v, has) -> {
                wrap.animate().scaleX(has ? V.FOCUS_ZOOM : 1f).scaleY(has ? V.FOCUS_ZOOM : 1f)
                        .setDuration(V.FOCUS_MS).setInterpolator(new DecelerateInterpolator()).start();
                ring.animate().alpha(has ? 1f : 0f).setDuration(V.FOCUS_MS).start();
                tileBg.setColor(tileFill[has ? 1 : 0]);
                if (has) {
                    setHero("svc:" + sv.key, "Streaming on Nuvio", sv.name, sv.logo,
                            "Top 10 movies · Popular series · New releases", 0, null, sv.hero);
                }
            });
            wrap.setOnClickListener(v -> openService(sv.key));
            wrap.setOnLongClickListener(v -> { serviceMenu(sv); return true; });
            addToRow(svcRow, wrap);
        }
    }

    /** Service tile glass, unfocused and focused. */
    private static final int SVC_FILL = 0x12FFFFFF, SVC_FILL_FOCUS = 0x24FFFFFF;

    /**
     * Puts a fitted logo on its service tile: a trimmed logo at its exact size in the middle (on its cover's flat
     * colour, if it came from one); a picture as before. Fades in unless it was ready in memory.
     */
    private static void showLogo(View wrap, GradientDrawable tileBg, int[] tileFill, TextView name, ImageView cover,
                                 LogoFit.Art a, boolean fade) {
        cover.setImageBitmap(a.bitmap);
        if (a.trimmed) {
            cover.setScaleType(ImageView.ScaleType.FIT_XY);
            cover.setPadding(0, 0, 0, 0);
            cover.setLayoutParams(new FrameLayout.LayoutParams(a.bitmap.getWidth(), a.bitmap.getHeight(), Gravity.CENTER));
            if (a.bg != 0) {
                tileFill[0] = a.bg;
                tileFill[1] = LogoFit.lighten(a.bg, 0.14f);
                tileBg.setColor(tileFill[wrap.hasFocus() ? 1 : 0]);
            }
        }
        name.setVisibility(View.GONE);
        if (fade) fadeIn(cover);
    }

    private void serviceMenu(final Streaming.Service sv) {
        final boolean pinned = prefs.getBoolean("svc_pin_" + sv.key, false);
        int hiddenCount = 0;
        for (Streaming.Service s : Streaming.ALL) if (prefs.getBoolean("svc_hide_" + s.key, false)) hiddenCount++;
        final String[] items = hiddenCount > 0
                ? new String[] {pinned ? "Unpin service" : "Pin to front", "Hide from Home", "Show all hidden services (" + hiddenCount + ")"}
                : new String[] {pinned ? "Unpin service" : "Pin to front", "Hide from Home"};
        glassMenu.show(sv.name, items, which -> {
            if (which == 0) prefs.edit().putBoolean("svc_pin_" + sv.key, !pinned).apply();
            else if (which == 1) prefs.edit().putBoolean("svc_hide_" + sv.key, true).apply();
            else {
                SharedPreferences.Editor e = prefs.edit();
                for (Streaming.Service s : Streaming.ALL) e.remove("svc_hide_" + s.key);
                e.apply();
            }
        });
    }

    private void addLiveTile(int tw, int th) {
        final int pad = V.dp(3);
        final FrameLayout wrap = new FrameLayout(this);
        wrap.setFocusable(true);
        wrap.setFocusableInTouchMode(true);
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);
        wrap.setLayoutParams(new LinearLayout.LayoutParams(tw + pad * 2, th + pad * 2));

        final FrameLayout t = new FrameLayout(this);
        V.round(t, 11);
        t.setBackground(V.shape(0x1FFF5A5A, 11, V.HAIRLINE));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        col.setPadding(V.dp(14), 0, V.dp(10), 0);
        TextView dot = V.caps(this, "● Live", 8.5f, 0xFFFF6B6B);
        dot.setSingleLine(true);
        col.addView(dot, new LinearLayout.LayoutParams(-2, -2));
        TextView name = V.text(this, "TV Guide", 13, 800, V.TEXT);
        name.setSingleLine(true);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(-2, -2);
        np.topMargin = V.dp(2);
        col.addView(name, np);
        t.addView(col, new FrameLayout.LayoutParams(tw, th, Gravity.CENTER));
        wrap.addView(t, new FrameLayout.LayoutParams(tw, th, Gravity.CENTER));

        final View ring = new View(this);
        GradientDrawable rg = V.shape(0, 14, 0);
        rg.setStroke(V.dp(1.5f), V.FOCUS);
        ring.setBackground(rg);
        ring.setAlpha(0f);
        wrap.addView(ring, new FrameLayout.LayoutParams(-1, -1));

        wrap.setContentDescription("Live TV guide");
        wrap.setOnFocusChangeListener((v, has) -> {
            wrap.animate().scaleX(has ? V.FOCUS_ZOOM : 1f).scaleY(has ? V.FOCUS_ZOOM : 1f)
                    .setDuration(V.FOCUS_MS).setInterpolator(new DecelerateInterpolator()).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(V.FOCUS_MS).start();
            if (has) {
                showLiveHero();
                showLiveBackdrop();
                liveFocusView = wrap;
                queueLivePreview();
            } else {
                stopLivePreview();
            }
        });
        wrap.setOnClickListener(v -> openLiveGuide());
        addToRow(svcRow, wrap);
    }

    /** Shows currently airing Live TV program in the hero when the Live TV tile is focused. */
    private void showLiveHero() {
        GuideActivity.LiveNow ln = liveNow;
        if (ln != null && ln.isCurrent()) {
            liveChips = ln.others.isEmpty() ? null : ln.others;
            setHero("svc:live", "\u25cf Live TV  \u00b7  On now", ln.titleLine(), null,
                    ln.subtitleShort(), ln.progress(), ln.remainingLine(), null);
        } else {
            liveChips = null; // not the channels of a playlist that was removed meanwhile
            setHero("svc:live", "Live TV", "TV Guide", null,
                    "Channels with a full TV guide \u00b7 watch here or in Nuvio", 0, null, null);
        }
        if (ln == null || !ln.isCurrent() || System.currentTimeMillis() - liveNowAt > 5 * 60_000L) {
            loadLiveNow(false);
        }
    }

    private void loadLiveNow(boolean force) {
        if (!force && liveNow != null && liveNow.isCurrent() && System.currentTimeMillis() - liveNowAt < 5 * 60_000L) return;
        liveNowAt = System.currentTimeMillis();
        final Context app = getApplicationContext();
        U.IO.execute(() -> {
            final GuideActivity.LiveNow ln = GuideActivity.loadOnNow(app);
            U.MAIN.post(() -> {
                if (ln == null && liveNow == null) return;
                liveNow = ln; // nothing on now any more (or its playlist is gone): the plain Live TV tile
                if ("svc:live".equals(heroKey) || "svc:live".equals(pendingHeroKey)) {
                    heroKey = null;
                    showLiveHero();
                }
            });
        });
    }

    /** Dedicated dark atmospheric crimson/indigo broadcast backdrop when the TV Guide tile is focused. */
    private void showLiveBackdrop() {
        final int token = heroToken;
        if (liveWallBitmap != null && !liveWallBitmap.isRecycled()) {
            if (wall != null) {
                wall.show(liveWallBitmap);
                if (root.getBackground() != null) root.setBackground(null);
            }
            if (prefs.getBoolean("art_colours", true)) setAccent(0xFFFF5A5A);
            return;
        }
        U.IO.execute(() -> {
            final Bitmap bm = bakeLiveBackdrop(1280, 720); // sharper than the old 960x540 when stretched to 4K
            U.MAIN.post(() -> {
                liveWallBitmap = bm;
                if (token != heroToken && !"svc:live".equals(heroKey)) return;
                if (wall != null) {
                    wall.show(bm);
                    if (root.getBackground() != null) root.setBackground(null);
                }
                if (prefs.getBoolean("art_colours", true)) setAccent(0xFFFF5A5A);
            });
        });
    }

    // ------------------------------------------------------------------ live preview behind Live TV

    private static final String LIVE_LABEL = "Live TV Guide";

    /** After Live TV has had focus for a moment, the channel on now starts playing muted behind it. */
    private void queueLivePreview() {
        U.MAIN.removeCallbacks(liveStart);
        U.MAIN.postDelayed(liveStart, 1500);
    }

    /** The "on now" channel is from a playlist that has been removed or replaced since. */
    private boolean liveNowGone() {
        GuideActivity.LiveNow ln = liveNow;
        return ln != null && ln.plId != null && !ln.plId.equals(Playlist.id(this));
    }

    private void startLivePreview() {
        final GuideActivity.LiveNow ln = liveNow;
        if (!started || ambient || ln == null || !ln.isCurrent() || ln.streams == null || ln.streams.length() == 0) return;
        if (liveNowGone()) return;
        if (liveFocusView == null || !liveFocusView.hasFocus()) return;
        JSONObject st = ln.streams.optJSONObject(0);
        if (st == null) return;
        final String url = st.optString("u");
        if (TextUtils.isEmpty(url)) return;
        final java.util.Map<String, String> h = GuideActivity.headers(st);
        final int token = ++liveToken;
        U.IO.execute(() -> {
            // A 720p variant is plenty behind the Home text and keeps the Shield light. Links from your own playlist
            // are only looked into when they're HLS (one-connection and one-time-token providers).
            String cc = ln.chKey != null && ln.chKey.indexOf(':') > 0 ? ln.chKey.substring(0, ln.chKey.indexOf(':')) : "";
            final String[] best = GuideActivity.shouldProbe(cc, url) ? GuideActivity.bestVariant(url, h, 720, Playlist.CC.equals(cc)) : new String[] {url, null};
            U.MAIN.post(() -> {
                if (token != liveToken || !started || liveFocusView == null || !liveFocusView.hasFocus()) return;
                ensureLiveVideo();
                try {
                    liveVideo.setVisibility(View.VISIBLE);
                    liveVideo.setVideoURI(Uri.parse(best[0]), h);
                    liveVideo.start();
                } catch (Throwable t) {
                    stopLivePreview();
                }
            });
        });
    }

    private void ensureLiveVideo() {
        if (liveVideo != null) return;
        liveVideo = new VideoView(this);
        // Never take focus or sound from Home: the remote stays on Live TV and other audio keeps playing.
        liveVideo.setFocusable(false);
        liveVideo.setFocusableInTouchMode(false);
        liveVideo.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE);
        liveVideo.setOnPreparedListener(mp -> { mp.setVolume(0f, 0f); mp.setLooping(false); });
        liveVideo.setOnInfoListener((mp, what, extra) -> {
            if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) revealLive();
            return false;
        });
        liveVideo.setOnErrorListener((mp, what, extra) -> { stopLivePreview(); return true; });
        liveVideo.setOnCompletionListener(mp -> stopLivePreview());
        liveVideo.setVisibility(View.GONE);
        // Behind the backdrop: the backdrop fading out is what reveals the picture.
        int at = wall == null ? 0 : Math.max(0, root.indexOfChild(wall));
        root.addView(liveVideo, at, new FrameLayout.LayoutParams(U.MATCH, U.MATCH, Gravity.CENTER));
    }

    private void revealLive() {
        if (livePlaying || liveVideo == null || liveVideo.getVisibility() != View.VISIBLE) return;
        livePlaying = true;
        if (wall != null) wall.animate().alpha(0f).setDuration(900).setInterpolator(new DecelerateInterpolator()).start();
        refreshDockCaption();
    }

    private void stopLivePreview() {
        U.MAIN.removeCallbacks(liveStart);
        liveToken++;
        boolean was = livePlaying;
        livePlaying = false;
        if (liveVideo != null) {
            try { liveVideo.stopPlayback(); } catch (Throwable ignored) {}
            liveVideo.setVisibility(View.GONE);
        }
        if (wall != null && wall.getAlpha() < 1f) wall.animate().alpha(1f).setDuration(was ? 350 : 0).start();
        if (was) refreshDockCaption();
    }

    /** OK on Live TV: full screen on the channel already playing, otherwise the TV guide. */
    private void openLiveGuide() {
        Intent i = new Intent(this, GuideActivity.class);
        GuideActivity.LiveNow ln = liveNow;
        if (livePlaying && ln != null && ln.chKey != null && ln.chKey.indexOf(':') > 0 && !liveNowGone()) {
            String[] k = ln.chKey.split(":", 2);
            i.setData(Uri.parse("vesper://guide?cc=" + Uri.encode(k[0]) + "&ch=" + Uri.encode(k[1]) + "&play=1"));
        }
        stopLivePreview();
        startActivity(i);
    }

    /** "Also live" channels as small glass chips; logos on a clear background become white silhouettes. */
    private void fillHeroChips(List<String[]> chans) {
        if (heroChips == null) return;
        heroChips.removeAllViews();
        if (chans == null || chans.isEmpty()) { heroChips.setVisibility(View.GONE); return; }
        for (int k = 0; k < chans.size() && k < 3; k++) {
            final String[] ch = chans.get(k);
            final FrameLayout chip = new FrameLayout(this);
            chip.setBackground(V.shape(0x1CFFFFFF, 11, V.EDGE_LIGHT));
            chip.setPadding(V.dp(9), 0, V.dp(9), 0);
            chip.setContentDescription(ch[0]);
            TextView name = V.text(this, ch[0], 10.5f, 600, U.alpha(V.TEXT, 0.92f));
            name.setSingleLine(true);
            chip.addView(name, new FrameLayout.LayoutParams(U.WRAP, U.WRAP, Gravity.CENTER));
            heroChips.addView(chip, lp(U.WRAP, V.dp(22), k == 0 ? 0 : 6, 0, 0, 0));
            if (!TextUtils.isEmpty(ch[1])) {
                Img.load(this, ch[1], V.dp(96), bm -> {
                    if (bm == null || !clearLogo(bm) || chip.getParent() != heroChips) return;
                    ImageView iv = new ImageView(this);
                    iv.setAdjustViewBounds(true);
                    iv.setMaxWidth(V.dp(58));
                    iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                    iv.setImageBitmap(bm);
                    iv.setColorFilter(0xEBFFFFFF, PorterDuff.Mode.SRC_IN);
                    chip.removeAllViews();
                    chip.addView(iv, new FrameLayout.LayoutParams(U.WRAP, V.dp(12), Gravity.CENTER));
                });
            }
        }
        heroChips.setVisibility(View.VISIBLE);
    }

    private static boolean clearLogo(Bitmap b) {
        if (!b.hasAlpha() || b.getWidth() < 4 || b.getHeight() < 4) return false;
        int w = b.getWidth() - 1, h = b.getHeight() - 1;
        int[] corners = {b.getPixel(0, 0), b.getPixel(w, 0), b.getPixel(0, h), b.getPixel(w, h)};
        for (int p : corners) if ((p >>> 24) > 24) return false;
        // A wordmark is mostly see-through; a badge (solid block with rounded corners) is not,
        // and would turn into a plain white tile once tinted, so it keeps its name instead.
        int clear = 0, n = 0;
        for (int y = 0; y < 12; y++)
            for (int x = 0; x < 24; x++, n++)
                if ((b.getPixel(x * w / 23, y * h / 11) >>> 24) <= 24) clear++;
        return clear >= n * 0.3f;
    }

    // ------------------------------------------------------------------ evening, sleep chip

    /** From half an hour after sunset until sunrise (local times from the weather service). */
    private boolean eveningNow() { return V.eveningNow(this); }

    private void updateEvening(boolean animate) {
        boolean e = eveningNow();
        if (wall == null) { evening = e; return; }
        float target = e ? 1f : 0f;
        if (e == evening && Math.abs(wall.tone() - target) < 0.01f) return;
        evening = e;
        if (toneAnim != null) toneAnim.cancel();
        if (!animate) { wall.setTone(target); return; }
        toneAnim = ValueAnimator.ofFloat(wall.tone(), target);
        toneAnim.setDuration(4000);
        toneAnim.addUpdateListener(a -> { if (wall != null) wall.setTone((Float) a.getAnimatedValue()); });
        toneAnim.start();
    }

    private static int minuteOfDay(org.json.JSONArray a) {
        if (a == null) return -1;
        String t = a.optString(0, "");
        int i = t.indexOf('T');
        if (i < 0 || t.length() < i + 6) return -1;
        try {
            return Integer.parseInt(t.substring(i + 1, i + 3)) * 60 + Integer.parseInt(t.substring(i + 4, i + 6));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private void updateSleepChip() {
        if (sleepChip == null) return;
        long at = Sleep.at(this);
        boolean on = at > System.currentTimeMillis();
        if (on) sleepChipText.setText(Sleep.clock(this, at));
        boolean wasFocused = sleepChip.hasFocus();
        U.gone(sleepChip, !on);
        refreshProfileChip();
        if (!on && wasFocused) {
            View next = profileBtn != null && profileBtn.getVisibility() == View.VISIBLE ? profileBtn
                    : (searchBtn != null ? searchBtn : spotBtn);
            if (next != null) next.post(next::requestFocus);
        }
    }

    private void openSleepMenu() {
        if (glassMenu == null || !Sleep.active(this)) return;
        String label = Sleep.label(this);
        String heading = TextUtils.isEmpty(label) ? "Sleep timer" : "Sleep timer  \u00b7  " + label;
        glassMenu.show(heading, new String[] {"+15 minutes", "+30 minutes", "Cancel timer"}, which -> {
            if (which == 0 || which == 1) {
                int add = which == 0 ? 15 : 30;
                long nextAt = Math.max(System.currentTimeMillis(), Sleep.at(this)) + add * 60_000L;
                int mode = Sleep.mode(this);
                Sleep.set(this, mode != 0 ? mode : add, nextAt, "Until " + Sleep.clock(this, nextAt));
            } else if (which == 2) {
                Sleep.cancel(this);
            }
            updateSleepChip();
        });
    }

    private static Bitmap bakeLiveBackdrop(int w, int h) {
        int[] px = new int[w * h];
        java.util.Random rnd = new java.util.Random(77);
        // Aurora ribbons: three soft bands of crimson, magenta and violet light sweeping from the lower
        // left to the upper right on a slow wave, each with a long faint "curtain" above it. They fade
        // out towards the left so the title stays on calm, dark ground. Distances are in screen-width
        // units so the shapes keep their form; the wall's slow pan makes them drift a little.
        final float inv = 1f / w, ar = h * inv;
        final float[][] col = {{235, 45, 70}, {200, 50, 150}, {110, 60, 220}};
        final float[] amp = {0.62f, 0.42f, 0.36f};
        for (int y = 0; y < h; y++) {
            float v = y / (float) h, vy = v * ar;
            for (int x = 0; x < w; x++) {
                float u = x / (float) w;
                float r = 7f + 3f * v, g = 8f + 2f * v, b = 14f + 4f * v;
                float fade = liveSmooth(0.08f, 0.55f, u) * (0.55f + 0.45f * liveSmooth(0.2f, 0.9f, u));
                for (int k = 0; k < 3; k++) {
                    float cy = (0.62f - 0.50f * u + 0.07f * k) * ar
                            + 0.040f * (float) Math.sin(6.2f * u + 1.7f * k)
                            + 0.018f * (float) Math.sin(13.0f * u + 0.6f + k);
                    float th = 0.030f + 0.020f * (float) Math.sin(4.0f * u + k * 2.1f + 1f);
                    float d = (vy - cy) / th;
                    float band = (float) Math.exp(-d * d);
                    float curtain = d < 0 ? (float) Math.exp(d * 0.22f) * 0.42f : (float) Math.exp(-d * 1.4f) * 0.42f;
                    float e = (band * 0.65f + curtain * 0.35f) * amp[k] * fade;
                    r += col[k][0] * e;
                    g += col[k][1] * e;
                    b += col[k][2] * e;
                }
                float n = (rnd.nextFloat() - 0.5f) * 2.2f;             // grain keeps gradients free of banding
                px[y * w + x] = livePack(r + n, g + n, b + n);
            }
        }
        Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bm.setPixels(px, 0, w, 0, 0, w, h);
        return bm;
    }

    private static float liveSmooth(float e0, float e1, float x) {
        float t = Math.max(0f, Math.min(1f, (x - e0) / (e1 - e0)));
        return t * t * (3f - 2f * t);
    }

    private static int livePack(float r, float g, float b) {
        int R = Math.max(0, Math.min(255, Math.round(r)));
        int G = Math.max(0, Math.min(255, Math.round(g)));
        int B = Math.max(0, Math.min(255, Math.round(b)));
        return 0xFF000000 | (R << 16) | (G << 8) | B;
    }

    private void openService(String key) {
        Streaming.Service s = Streaming.find(key);
        if (!Streaming.canBrowse(this, s)) { Apps.launchPackage(this, U.nuvioPkg(this)); return; }
        startActivity(new Intent(this, ServiceActivity.class).putExtra("service", key));
    }

    private void openXperienceFolder(String folderId) {
        if (TextUtils.isEmpty(folderId)) return;
        focusVideo.stop();
        startActivity(new Intent(this, ServiceActivity.class).putExtra("xperience_folder", folderId));
    }

    // --- Xperience Mood Picker Pills & dynamic collections

    private void loadXperience() {
        final Context app = getApplicationContext();
        if (TextUtils.isEmpty(XperienceClient.baseUrl(app))) {
            xpMoods.clear();
            if (xpMoodBlock != null) xpMoodBlock.setVisibility(View.GONE);
            refreshDockCaption();
            return;
        }
        U.IO.execute(() -> {
            final List<XperienceClient.HomeRow> pills = XperienceClient.loadMoodPills(app);
            U.MAIN.post(() -> {
                if (isDestroyed()) return;
                xpMoods.clear();
                xpMoods.addAll(pills);
                fillMoodPills();
            });
        });
    }

    private void fillMoodPills() {
        if (xpMoodBlock == null || xpMoodRow == null || xpMoodPosterRow == null) return;
        xpMoodRow.removeAllViews();
        if (xpMoods.isEmpty()) {
            xpMoodBlock.setVisibility(View.GONE);
            refreshDockCaption();
            return;
        }
        if (xpMoodIdx < 0 || xpMoodIdx >= xpMoods.size()) xpMoodIdx = 0;
        xpMoodBlock.setVisibility(View.VISIBLE);
        for (int i = 0; i < xpMoods.size(); i++) {
            final int idx = i;
            final XperienceClient.HomeRow hr = xpMoods.get(i);
            final TextView pill = V.text(this, hr.name, 10.5f, 600, V.TEXT);
            pill.setSingleLine(true);
            pill.setFocusable(true);
            pill.setFocusableInTouchMode(true);
            pill.setPadding(V.dp(13), V.dp(6), V.dp(13), V.dp(6));
            pill.setContentDescription(hr.name);
            styleMoodPill(pill, idx == xpMoodIdx, false);
            pill.setOnFocusChangeListener((v, has) -> {
                styleMoodPill(pill, idx == xpMoodIdx, has);
                pill.animate().scaleX(has ? V.FOCUS_ZOOM : 1f).scaleY(has ? V.FOCUS_ZOOM : 1f)
                        .setDuration(V.FOCUS_MS).setInterpolator(new DecelerateInterpolator()).start();
            });
            pill.setOnClickListener(v -> selectMoodPill(idx));
            addToRow(xpMoodRow, pill);
        }
        V.unclip(xpMoodRow);
        selectMoodPill(xpMoodIdx);
        refreshDockCaption();
    }

    private void styleMoodPill(TextView pill, boolean active, boolean focused) {
        GradientDrawable bg;
        if (focused) {
            bg = focusGlass(V.dpf(14));
            pill.setTextColor(V.TEXT);
        } else if (active) {
            bg = V.shape(U.alpha(V.cinemaAccent(), 0.24f), 14, U.alpha(V.cinemaAccent(), 0.72f));
            pill.setTextColor(V.TEXT);
        } else {
            bg = V.shape(0x18FFFFFF, 14, V.LINE);
            pill.setTextColor(U.alpha(V.TEXT, 0.80f));
        }
        pill.setBackground(bg);
    }

    private void selectMoodPill(final int idx) {
        if (idx < 0 || idx >= xpMoods.size() || xpMoodPosterRow == null) return;
        xpMoodIdx = idx;
        for (int i = 0; i < xpMoodRow.getChildCount(); i++) {
            View ch = xpMoodRow.getChildAt(i);
            if (ch instanceof TextView) styleMoodPill((TextView) ch, i == xpMoodIdx, ch.hasFocus());
        }
        final XperienceClient.HomeRow hr = xpMoods.get(idx);
        final int tok = ++xpMoodLoadToken;
        final Context app = getApplicationContext();
        U.IO.execute(() -> {
            final List<Nuvio.Item> items = XperienceClient.fetchCatalog(app, hr.type, hr.catalogId);
            U.MAIN.post(() -> {
                if (isDestroyed() || tok != xpMoodLoadToken || xpMoodPosterRow == null) return;
                xpMoodPosterRow.removeAllViews();
                int limit = Math.min(items.size(), 18);
                for (int k = 0; k < limit; k++) {
                    final Nuvio.Item it = items.get(k);
                    FrameLayout card = makeTitleCard(it, hr.name, 0f, () -> showTitleMenu(it, false, () -> Streaming.open(this, it)), null);
                    addToRow(xpMoodPosterRow, card);
                }
                V.unclip(xpMoodPosterRow);
            });
        });
    }

    private void fillXperienceCollections() {
        if (xpCollectionsBox == null) return;
        focusVideo.stop();
        xpCollectionsBox.removeAllViews();
        xpCollectionRows.clear();
        List<XperienceClient.Collection> cols = XperienceClient.loadBundle(this).collections;
        if (cols.isEmpty()) {
            xpCollectionsBox.setVisibility(View.GONE);
            if (svcBlock != null) svcBlock.setVisibility(View.VISIBLE);
            refreshDockCaption();
            return;
        }
        xpCollectionsBox.setVisibility(View.VISIBLE);
        if (svcBlock != null) svcBlock.setVisibility(View.GONE);
        int tw = tileW(), th = tileH(), pad = V.dp(CARD_PAD);
        for (final XperienceClient.Collection col : cols) {
            LinearLayout block = U.col(this);
            block.setClipChildren(false);
            block.setClipToPadding(false);
            header(block, col.title).setText(col.folders.size() + " collections");
            LinearLayout r = row(block, SHELF_GAP, CARD_PAD);
            for (final XperienceClient.Folder folder : col.folders) {
                final FrameLayout wrap = new FrameLayout(this);
                wrap.setFocusable(true);
                wrap.setFocusableInTouchMode(true);
                wrap.setClipChildren(false);
                wrap.setClipToPadding(false);
                wrap.setLayoutParams(new LinearLayout.LayoutParams(tw + pad * 2, th + pad * 2));

                final FrameLayout inner = new FrameLayout(this);
                V.round(inner, 11);
                inner.setBackground(V.shape(0xFF151822, 11, V.HAIRLINE));
                final ImageView iv = V.image(this, ImageView.ScaleType.CENTER_CROP);
                inner.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
                if (!folder.hideTitle) {
                    View scrim = new View(this);
                    scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[] {0xCC06080E, 0x0006080E}));
                    inner.addView(scrim, U.flp(U.MATCH, V.dp(28), Gravity.BOTTOM));
                    TextView label = V.text(this, folder.title, 10f, 700, V.TEXT);
                    label.setSingleLine(true);
                    label.setEllipsize(TextUtils.TruncateAt.END);
                    inner.addView(label, U.flp(U.MATCH, U.WRAP, Gravity.BOTTOM, 7, 0, 7, 5));
                }
                if (!TextUtils.isEmpty(folder.coverUrl)) loadArt(iv, folder.coverUrl, tw);
                wrap.addView(inner, new FrameLayout.LayoutParams(tw, th, Gravity.CENTER));

                final View ring = new View(this);
                GradientDrawable rg = V.shape(0, 14, 0);
                rg.setStroke(V.dp(1.5f), V.FOCUS);
                ring.setBackground(rg);
                ring.setAlpha(0f);
                wrap.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

                wrap.setContentDescription(folder.title);
                wrap.setOnFocusChangeListener((v, has) -> {
                    wrap.animate().scaleX(has ? V.FOCUS_ZOOM : 1f).scaleY(has ? V.FOCUS_ZOOM : 1f)
                            .setDuration(V.FOCUS_MS).setInterpolator(new DecelerateInterpolator()).start();
                    ring.animate().alpha(has ? 1f : 0f).setDuration(V.FOCUS_MS).start();
                    if (has) {
                        setHero("xp:" + folder.id, col.title, folder.title, folder.titleLogoUrl,
                                folder.catalogs.size() + (folder.catalogs.size() == 1 ? " curated row" : " curated rows"),
                                0f, null, folder.heroBackdropUrl != null ? folder.heroBackdropUrl : folder.coverUrl);
                        if (!TextUtils.isEmpty(folder.focusVideoUrl)) {
                            focusVideo.schedule(this, inner, folder.focusVideoUrl);
                        } else {
                            focusVideo.stop();
                        }
                    } else {
                        focusVideo.stop();
                    }
                });
                wrap.setOnClickListener(v -> openXperienceFolder(folder.id));
                addToRow(r, wrap);
            }
            block.addView(space(6));
            xpCollectionsBox.addView(block, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
            xpCollectionRows.add(r);
        }
        V.unclip(xpCollectionsBox);
        refreshDockCaption();
    }

    // --- Spotify Music shelf (temporary Home placement; refreshes only when visible, respecting 5m/30m/30m TTLs)

    private boolean isMusicShelfVisible() {
        return started && (!cinemaDock || shelvesOpen);
    }

    private void ensureSpotifyMusicLoaded() {
        if (!SpotifyClient.isConnected(this)) {
            if (musicBlock != null) musicBlock.setVisibility(View.GONE);
            return;
        }
        if (spotifyShelf == null || SpotifyClient.isDebugOffline() || SpotifyClient.isQuotaLimited()) {
            spotifyShelf = SpotifyClient.loadCachedShelf(this);
            fillMusicShelf();
        }
        if (!isMusicShelfVisible() || spotifyLoading) return;
        if (!SpotifyClient.needsShelfRefresh(this)) return;
        spotifyLoading = true;
        final int tok = ++spotifyLoadToken;
        final Context app = getApplicationContext();
        if (spotifyShelf != null
                && spotifyShelf.recent.isEmpty() && spotifyShelf.playlists.isEmpty()
                && TextUtils.isEmpty(spotifyShelf.errorMessage)) {
            setMusicStatusText("Loading Spotify\u2026");
        }
        U.IO.execute(() -> {
            final SpotifyClient.ShelfData data = SpotifyClient.fetchShelf(app);
            U.MAIN.post(() -> {
                if (isDestroyed() || tok != spotifyLoadToken) return;
                spotifyLoading = false;
                spotifyShelf = data;
                fillMusicShelf();
            });
        });
    }

    private void fillMusicShelf() {
        if (musicBlock == null || musicRecentRow == null || musicPlaylistsRow == null) return;
        if (!SpotifyClient.isConnected(this)) {
            releaseMusicShelfBitmaps();
            refreshDockCaption();
            return;
        }
        // Keep Music tile views & artwork unallocated while shelves are closed on the Cinema Dock.
        if (cinemaDock && !shelvesOpen) {
            if (musicRecentRow.getChildCount() > 0 || musicPlaylistsRow.getChildCount() > 0 || spotifyLogoBm != null) {
                releaseMusicShelfBitmaps();
            }
            refreshDockCaption();
            return;
        }
        ensureSpotifyLogoBound();
        if (spotifyShelf == null) {
            spotifyShelf = SpotifyClient.loadCachedShelf(this);
        }
        musicBlock.setVisibility(View.VISIBLE);
        if (!TextUtils.isEmpty(spotifyShelf.errorMessage)) {
            setMusicStatusText(spotifyShelf.errorMessage);
        } else if (spotifyLoading && spotifyShelf.recent.isEmpty() && spotifyShelf.playlists.isEmpty()) {
            setMusicStatusText("Loading Spotify\u2026");
        } else {
            setMusicStatusText("");
        }

        View cur = getCurrentFocus();
        boolean hadRecentFocus = cur != null && cur.getParent() == musicRecentRow;
        boolean hadPlFocus = cur != null && cur.getParent() == musicPlaylistsRow;
        Object focusTag = (hadRecentFocus || hadPlFocus) ? cur.getTag() : null;
        int focusIdx = hadRecentFocus ? musicRecentRow.indexOfChild(cur)
                : (hadPlFocus ? musicPlaylistsRow.indexOfChild(cur) : -1);

        musicRecentRow.removeAllViews();
        for (int i = 0; i < spotifyShelf.recent.size(); i++) {
            SpotifyClient.MusicTile tile = spotifyShelf.recent.get(i);
            FrameLayout card = makeMusicCard(tile, "Recently played");
            card.setTag("sp:recent:" + i + ":" + tile.trackUri);
            addToRow(musicRecentRow, card);
        }
        musicRecentBlock.setVisibility(musicRecentRow.getChildCount() > 0 ? View.VISIBLE : View.GONE);

        musicPlaylistsRow.removeAllViews();
        if (spotifyShelf.likedTile != null) {
            FrameLayout likedCard = makeMusicCard(spotifyShelf.likedTile, "Your library");
            likedCard.setTag("sp:liked");
            addToRow(musicPlaylistsRow, likedCard);
        }
        for (int i = 0; i < spotifyShelf.playlists.size(); i++) {
            SpotifyClient.MusicTile tile = spotifyShelf.playlists.get(i);
            FrameLayout card = makeMusicCard(tile, "Your playlists");
            card.setTag("sp:pl:" + tile.contextUri);
            addToRow(musicPlaylistsRow, card);
        }
        musicPlaylistsBlock.setVisibility(musicPlaylistsRow.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        if (musicEmptyRow != null) {
            boolean anyRows = musicRecentRow.getChildCount() > 0 || musicPlaylistsRow.getChildCount() > 0;
            musicEmptyRow.setVisibility(anyRows ? View.GONE : View.VISIBLE);
        }
        syncMusicLogoFocus(hadPlFocus);

        V.unclip(musicBlock);
        refreshDockCaption();

        if (hadRecentFocus || hadPlFocus) {
            LinearLayout row = hadRecentFocus ? musicRecentRow : musicPlaylistsRow;
            View target = null;
            if (focusTag != null) {
                for (int i = 0; i < row.getChildCount(); i++) {
                    if (focusTag.equals(row.getChildAt(i).getTag())) { target = row.getChildAt(i); break; }
                }
            }
            if (target == null && row.getChildCount() > 0) {
                target = row.getChildAt(Math.max(0, Math.min(focusIdx, row.getChildCount() - 1)));
            }
            if (target != null) target.post(target::requestFocus);
        }
    }

    private FrameLayout makeMusicCard(final SpotifyClient.MusicTile tile, final String sectionLabel) {
        int sq = V.dp(102);
        int pad = V.dp(CARD_PAD);
        final FrameLayout wrap = new FrameLayout(this);
        wrap.setFocusable(true);
        wrap.setFocusableInTouchMode(true);
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);
        wrap.setLayoutParams(new LinearLayout.LayoutParams(sq + pad * 2, sq + pad * 2));

        final FrameLayout inner = new FrameLayout(this);
        V.round(inner, 11);
        if ("liked".equals(tile.kind)) {
            inner.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                    new int[] {0xFF450AF5, 0xFF7B61FF, 0xFF9AC5C5}));
            View heart = makeLikedHeartView();
            inner.addView(heart, U.flp(V.dp(34), V.dp(34), Gravity.CENTER, 0, 0, 0, 12));
        } else {
            inner.setBackground(V.shape(0xFF151822, 11, V.HAIRLINE));
            ImageView iv = V.image(this, ImageView.ScaleType.CENTER_CROP);
            inner.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            if (!TextUtils.isEmpty(tile.artUrl)) {
                loadArt(iv, tile.artUrl, sq);
            }
        }

        View scrim = new View(this);
        scrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[] {0xDC06080E, 0x7A06080E, 0x0006080E}));
        inner.addView(scrim, U.flp(U.MATCH, V.dp(44), Gravity.BOTTOM));

        LinearLayout tx = U.col(this);
        final TextView titleTv = V.text(this, tile.title, 9.5f, 700, V.TEXT);
        V.ellipsize(titleTv);
        titleTv.setShadowLayer(V.dpf(4), 0, V.dpf(1), 0xB3000000);
        tx.addView(titleTv, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        final TextView subTv = V.text(this, tile.subtitle, 8f, 500, U.alpha(V.TEXT, 0.78f));
        V.ellipsize(subTv);
        subTv.setShadowLayer(V.dpf(4), 0, V.dpf(1), 0xB3000000);
        if (!TextUtils.isEmpty(tile.subtitle)) {
            tx.addView(subTv, lp(U.MATCH, U.WRAP, 0, 1, 0, 0));
        }
        inner.addView(tx, U.flp(U.MATCH, U.WRAP, Gravity.BOTTOM, 7, 0, 7, 6));
        wrap.addView(inner, new FrameLayout.LayoutParams(sq, sq, Gravity.CENTER));

        final View ring = new View(this);
        GradientDrawable rg = V.shape(0, 14, 0);
        rg.setStroke(V.dp(1.5f), V.FOCUS);
        ring.setBackground(rg);
        ring.setAlpha(0f);
        wrap.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        wrap.setContentDescription(tile.title);
        wrap.setOnFocusChangeListener((v, has) -> {
            wrap.animate().scaleX(has ? V.FOCUS_ZOOM : 1f).scaleY(has ? V.FOCUS_ZOOM : 1f)
                    .setDuration(V.FOCUS_MS).setInterpolator(new DecelerateInterpolator()).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(V.FOCUS_MS).start();
            V.marquee(titleTv, has);
            V.marquee(subTv, has);
            if (has) {
                focusVideo.stop();
                syncMusicLogoFocus(!"recent".equals(tile.kind));
                String key = "sp:" + tile.kind + ":" + (!tile.contextUri.isEmpty() ? tile.contextUri : tile.trackUri);
                setHero(key, sectionLabel, tile.title, null,
                        TextUtils.isEmpty(tile.subtitle) ? "Spotify \u00b7 Press OK to play on TV" : tile.subtitle + "  \u00b7  OK to play",
                        0f, null, null);
            }
        });
        wrap.setOnClickListener(v -> onMusicTileClick(tile));
        return wrap;
    }

    /** Crisp white heart glyph for the Liked Songs tile (standard heart icon, not Spotify's logo). */
    private View makeLikedHeartView() {
        return new View(this) {
            private final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            private final android.graphics.Path path = new android.graphics.Path();
            @Override protected void onDraw(android.graphics.Canvas c) {
                float w = getWidth(), h = getHeight();
                if (w <= 0 || h <= 0) return;
                p.setStyle(android.graphics.Paint.Style.FILL);
                p.setColor(0xF5FFFFFF);
                path.reset();
                path.moveTo(w * 0.50f, h * 0.84f);
                path.cubicTo(w * 0.12f, h * 0.58f, w * 0.06f, h * 0.24f, w * 0.27f, h * 0.16f);
                path.cubicTo(w * 0.39f, h * 0.11f, w * 0.48f, h * 0.20f, w * 0.50f, h * 0.28f);
                path.cubicTo(w * 0.52f, h * 0.20f, w * 0.61f, h * 0.11f, w * 0.73f, h * 0.16f);
                path.cubicTo(w * 0.94f, h * 0.24f, w * 0.88f, h * 0.58f, w * 0.50f, h * 0.84f);
                path.close();
                c.drawPath(path, p);
            }
        };
    }

    private void onMusicTileClick(final SpotifyClient.MusicTile tile) {
        if (tile == null) return;
        setMusicStatusText("Starting " + tile.title + "\u2026");
        SpotifyClient.playOnTv(this, tile, new SpotifyClient.PlayCallback() {
            @Override public void onStatus(String msg) {
                if (isDestroyed()) return;
                setMusicStatusText(msg);
                Toast.makeText(HomeActivity.this, msg, Toast.LENGTH_SHORT).show();
            }
            @Override public void onDone(boolean ok, String message) {
                if (isDestroyed()) return;
                if (ok) {
                    setMusicStatusText("");
                    MediaBridgeService.refreshNow();
                } else {
                    String err = TextUtils.isEmpty(message) ? "Couldn't start playback" : message;
                    setMusicStatusText(err);
                    Toast.makeText(HomeActivity.this, err, Toast.LENGTH_LONG).show();
                }
            }
        });
    }

    // --- apps (pinned) + All apps (or Cinema Dock icons)

    private void fillApps() {
        if (cinemaDock) { fillDock(); return; }
        if (appsRow == null) return;
        appsRow.removeAllViews();
        for (final Apps.App a : pinned()) {
            LinearLayout p = V.pill(this, 42, 6, 16);
            ImageView ic = V.image(this, ImageView.ScaleType.CENTER_CROP);
            ic.setImageDrawable(a.icon);
            ic.setBackground(V.shape(V.GLASS_STRONG, 15, 0));
            V.circle(ic);
            p.addView(ic, new LinearLayout.LayoutParams(V.dp(30), V.dp(30)));
            p.addView(V.text(this, a.label, 11.5f, 600, V.TEXT), lp(U.WRAP, U.WRAP, 10, 0, 0, 0));
            p.setContentDescription(a.label);
            p.setOnClickListener(v -> Apps.launch(this, a));
            p.setOnLongClickListener(v -> { appMenu(a); return true; });
            addToRow(appsRow, p);
        }
        LinearLayout all = V.pill(this, 42, 6, 18);
        FrameLayout dot = new FrameLayout(this);
        dot.setBackground(V.shape(0x24FFFFFF, 15, 0));
        Icon g = new Icon(this, Icon.GRID9);
        dot.addView(g, U.flp(V.dp(15), V.dp(15), Gravity.CENTER));
        all.addView(dot, new LinearLayout.LayoutParams(V.dp(30), V.dp(30)));
        all.addView(V.text(this, "All apps", 11.5f, 600, V.TEXT), lp(U.WRAP, U.WRAP, 10, 0, 0, 0));
        V.tint(all, V.TEXT);
        all.setOnClickListener(v -> startActivity(new Intent(this, AllAppsActivity.class)));
        addToRow(appsRow, all);
    }

    private static final String DOCK_TAG = "dock:";
    private static final String RING_TAG = "dock-ring";

    private void fillDock() {
        if (dockRow == null) return;
        // A redraw (an app reordered, installed or updated) must not throw focus out of the dock.
        View had = getCurrentFocus();
        boolean keepFocus = had != null && had.getParent() == dockRow;
        Object keepTag = keepFocus ? had.getTag() : null;
        int keepIndex = keepFocus ? dockRow.indexOfChild(had) : -1;
        dockRow.removeAllViews();
        int count = 0;
        boolean movingFound = false;
        for (final Apps.App a : pinned()) {
            if (count >= Apps.DOCK_MAX) break;
            count++;
            ImageView ic = V.image(this, ImageView.ScaleType.CENTER_CROP);
            ic.setImageDrawable(a.icon);
            ic.setBackground(V.shape(0x22FFFFFF, 10, 0));
            FrameLayout item = dockIconWrap(ic, a.label, this::restoreSpotlightIfNeeded);
            item.setTag(DOCK_TAG + a.pkg);
            if (a.pkg.equals(movingPkg)) { markMoving(item); movingFound = true; }
            item.setOnClickListener(v -> Apps.launch(this, a));
            item.setOnLongClickListener(v -> { appMenu(a); return true; });
            dockRow.addView(item, lp(item.getLayoutParams().width, item.getLayoutParams().height, count == 1 ? 0 : 4, 0, 0, 0));
        }
        if (!movingFound) movingPkg = null;
        if (count > 0) {
            // A thin divider sets Live TV and All apps apart from your apps; the gaps on both sides match the
            // gaps between apps (10 dp from art to art).
            View div = new View(this);
            div.setBackground(V.shape(0x33FFFFFF, 0.5f, 0));
            div.setFocusable(false);
            dockRow.addView(div, lp(Math.max(1, V.dp(1)), V.dp(22), 7, 0, 7, 0));
        }

        // Live TV dock icon (custom icon if uploaded, else translucent crimson glass inside the 40x40 rounded square)
        View liveInner;
        Drawable customLive = Apps.loadCustomIcon(this, Apps.ICON_LIVETV);
        if (customLive != null) {
            ImageView lic = V.image(this, ImageView.ScaleType.CENTER_CROP);
            lic.setImageDrawable(customLive);
            lic.setBackground(V.shape(0x22FFFFFF, 10, 0));
            liveInner = lic;
        } else {
            LinearLayout defLive = U.col(this);
            defLive.setGravity(Gravity.CENTER);
            defLive.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {0xA67A1420, 0x661A0A0E}));
            TextView dot = V.caps(this, "\u25cf Live", 7.5f, 0xFFFF7A7A);
            dot.setLetterSpacing(0.06f);
            dot.setGravity(Gravity.CENTER);
            dot.setSingleLine(true);
            defLive.addView(dot, new LinearLayout.LayoutParams(U.WRAP, U.WRAP));
            TextView tvTxt = V.text(this, "TV", 13, 800, V.TEXT);
            tvTxt.setLetterSpacing(-0.02f);
            tvTxt.setGravity(Gravity.CENTER);
            tvTxt.setSingleLine(true);
            defLive.addView(tvTxt, lp(U.WRAP, U.WRAP, 0, 1.5f, 0, 0));
            liveInner = defLive;
        }
        final FrameLayout[] liveRef = new FrameLayout[1];
        final FrameLayout liveItem = dockIconWrap(liveInner, LIVE_LABEL, () -> {
            liveFocusView = liveRef[0];
            showLiveHero();
            showLiveBackdrop();
            queueLivePreview();
        }, this::stopLivePreview);
        liveRef[0] = liveItem;
        liveFocusView = liveItem;
        liveItem.setOnClickListener(v -> openLiveGuide());
        liveItem.setOnLongClickListener(v -> tileIconMenu(Apps.ICON_LIVETV, "Live TV"));
        liveItem.setTag(DOCK_TAG + "live");
        dockRow.addView(liveItem, lp(liveItem.getLayoutParams().width, liveItem.getLayoutParams().height, 0, 0, 4, 0));

        // All Apps dock icon (custom icon if uploaded, else a 3x3 dot grid on glass)
        View allInner;
        Drawable customAll = Apps.loadCustomIcon(this, Apps.ICON_ALLAPPS);
        if (customAll != null) {
            ImageView aic = V.image(this, ImageView.ScaleType.CENTER_CROP);
            aic.setImageDrawable(customAll);
            aic.setBackground(V.shape(0x22FFFFFF, 10, 0));
            allInner = aic;
        } else {
            FrameLayout defAll = new FrameLayout(this);
            defAll.setBackground(V.shape(0x1DFFFFFF, 10, 0));
            Icon gridIcon = new Icon(this, Icon.GRID9);
            gridIcon.setColor(V.TEXT);
            defAll.addView(gridIcon, U.flp(V.dp(18), V.dp(18), Gravity.CENTER));
            allInner = defAll;
        }
        FrameLayout allItem = dockIconWrap(allInner, "All apps", this::restoreSpotlightIfNeeded);
        allItem.setOnClickListener(v -> startActivity(new Intent(this, AllAppsActivity.class)));
        allItem.setOnLongClickListener(v -> tileIconMenu(Apps.ICON_ALLAPPS, "All apps"));
        dockRow.addView(allItem);
        allItem.setTag(DOCK_TAG + "all");

        if (keepFocus && dockRow.getChildCount() > 0) {
            View t = keepTag == null ? null : dockRow.findViewWithTag(keepTag);
            if (t == null) t = dockTileAt(keepIndex);
            if (t != null) t.requestFocus();
        }
    }

    /**
     * After an app leaves the dock, focus whatever now fills its place (the next app, or Live TV after the
     * last one). The menu that removed it has already closed, and Android would otherwise hand focus to the
     * first button on screen, up in the top bar.
     */
    private void focusDockSlot(final int slot) {
        if (!cinemaDock || dockRow == null || slot < 0) return;
        dockRow.post(() -> {
            View t = dockTileAt(slot);
            if (t == null) return;
            t.requestFocus();
            refreshDockCaption();
        });
    }

    /** The app being moved: an accent ring, lifted, so it reads as "picked up". */
    private void markMoving(FrameLayout item) {
        View ring = item.findViewWithTag(RING_TAG);
        if (ring == null) return;
        GradientDrawable rg = V.shape(0, 13, 0);
        rg.setStroke(V.dp(2), V.accent());
        ring.setBackground(rg);
        ring.setAlpha(1f);
    }

    /** Concentric outer-ring translucent Liquid Glass icon for the Cinema Dock (38 dp art inside a 3 dp focus frame). */
    private FrameLayout dockIconWrap(final View inner, final String label, final Runnable extraOnFocus) {
        return dockIconWrap(inner, label, extraOnFocus, null);
    }

    private FrameLayout dockIconWrap(final View inner, final String label, final Runnable extraOnFocus, final Runnable onBlur) {
        final int sz = V.dp(38), pad = V.dp(3);
        final FrameLayout wrap = new FrameLayout(this);
        wrap.setId(View.generateViewId());
        wrap.setFocusable(true);
        wrap.setFocusableInTouchMode(true);
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);
        wrap.setContentDescription(label);
        wrap.setLayoutParams(new LinearLayout.LayoutParams(sz + pad * 2, sz + pad * 2));

        V.round(inner, 10);
        inner.setAlpha(0.82f);
        wrap.addView(inner, new FrameLayout.LayoutParams(sz, sz, Gravity.CENTER));

        // Subtle glass sheen + hairline rim on each tile so unfocused icons look like translucent glass
        final View glassCap = new View(this);
        GradientDrawable gd = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0x26FFFFFF, 0x05FFFFFF, 0x00FFFFFF, 0x10FFFFFF});
        gd.setCornerRadius(V.dpf(10));
        gd.setStroke(Math.max(1, V.dp(0.75f)), V.EDGE_LIGHT);
        glassCap.setBackground(gd);
        wrap.addView(glassCap, new FrameLayout.LayoutParams(sz, sz, Gravity.CENTER));

        final View ring = new View(this);
        ring.setTag(RING_TAG);
        GradientDrawable rg = V.shape(0, 13, 0);
        rg.setStroke(V.dp(1.5f), V.FOCUS);
        ring.setBackground(rg);
        ring.setAlpha(0f);
        wrap.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        wrap.setOnFocusChangeListener((v, has) -> {
            wrap.animate().scaleX(has ? V.FOCUS_ZOOM : 1f).scaleY(has ? V.FOCUS_ZOOM : 1f)
                    .translationY(has ? -V.dpf(2) : 0f)
                    .setDuration(V.FOCUS_MS).setInterpolator(new DecelerateInterpolator()).start();
            inner.animate().alpha(has ? 1f : 0.82f).setDuration(V.FOCUS_MS).start();
            glassCap.animate().alpha(has ? 0.40f : 1f).setDuration(V.FOCUS_MS).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(V.FOCUS_MS).start();
            if (has) {
                updateDockCaption(label);
                if (extraOnFocus != null) extraOnFocus.run();
            } else {
                if (onBlur != null) onBlur.run();
                // Focus left this tile: if it went somewhere other than the dock, drop the app name from the caption.
                wrap.post(this::refreshDockCaption);
            }
        });
        return wrap;
    }

    /** A card in one of the shelf rows (Continue watching, Xperience, Watchlist / For you, services, apps). */
    private boolean isShelfCard(View f) {
        if (f == null) return false;
        Object p = f.getParent();
        if (p == null) return false;
        if (p == cwRow || p == wlRow || p == svcRow || p == appsRow || p == xpMoodRow || p == xpMoodPosterRow
                || p == musicRecentRow || p == musicPlaylistsRow) return true;
        return xpCollectionRows.contains(p);
    }

    /** The first (start=true) or last focusable card of a row. */
    private static View rowEnd(ViewGroup row, boolean start) {
        int n = row.getChildCount();
        for (int k = 0; k < n; k++) {
            View c = row.getChildAt(start ? k : n - 1 - k);
            if (c.isFocusable() && c.getVisibility() == View.VISIBLE) return c;
        }
        return null;
    }

    /** A short sideways bump on the focused card when its row has nothing further that way. */
    private static void nudge(final View v, boolean right) {
        v.animate().translationX(V.dpf(right ? 3 : -3)).setDuration(70).setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> v.animate().translationX(0f).setDuration(140)
                        .setInterpolator(new DecelerateInterpolator()).start())
                .start();
    }

    /** The dock tile at {@code index}, or the next one after it (the divider before Live TV is not a tile). */
    private View dockTileAt(int index) {
        if (dockRow == null || dockRow.getChildCount() == 0) return null;
        int n = dockRow.getChildCount();
        for (int k = Math.max(0, Math.min(index, n - 1)); k < n; k++) {
            if (dockRow.getChildAt(k).isFocusable()) return dockRow.getChildAt(k);
        }
        return dockEnd(false);
    }

    /** The first (start=true) or last focusable tile in the Cinema dock. */
    private View dockEnd(boolean start) {
        return dockRow == null ? null : rowEnd(dockRow, start);
    }

    /** Pinned apps: your custom Cinema Dock order first, then other pins, then most-used apps. */
    private List<Apps.App> pinned() {
        return Apps.dock(this, apps);
    }

    private boolean tileIconMenu(final String tileId, final String label) {
        if (!Apps.hasCustomIcon(this, tileId)) return false;
        glassMenu.show(label, new String[] {"Reset custom icon"}, which -> {
            Apps.clearCustomIcon(this, tileId);
            Toast.makeText(this, "Restored default icon for " + label, Toast.LENGTH_SHORT).show();
        });
        return true;
    }

    /** Long-press menu of an app on Home. In the Cinema Dock it also offers to move the app left or right. */
    private void appMenu(final Apps.App a) {
        final List<String> dock = Apps.dockPkgs(this, apps);
        final boolean inDock = dock.contains(a.pkg);
        final boolean canMove = cinemaDock && inDock && dock.size() > 1;
        final List<String> items = new ArrayList<>();
        if (canMove) items.add("Move left or right");
        items.add(inDock ? (cinemaDock ? "Remove from dock" : "Unpin from Home") : (cinemaDock ? "Add to dock" : "Pin to Home"));
        if (Apps.hasCustomIcon(this, a.pkg)) items.add("Reset custom icon");
        items.add("Hide app");
        items.add("App info");
        glassMenu.show(a.label, items.toArray(new String[0]), which -> {
            String pick = items.get(which);
            if (pick.startsWith("Move")) {
                startDockMove(a.pkg);
            } else if (pick.startsWith("Remove") || pick.startsWith("Unpin")) {
                int at = dock.indexOf(a.pkg);
                dock.remove(a.pkg);
                Apps.saveDock(this, dock);
                focusDockSlot(at);
            } else if (pick.startsWith("Add") || pick.startsWith("Pin")) {
                if (dock.size() >= Apps.DOCK_MAX) {
                    android.widget.Toast.makeText(this, "The dock is full: remove an app first", android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                dock.add(a.pkg);
                Apps.saveDock(this, dock);
            } else if (pick.startsWith("Reset custom")) {
                Apps.clearCustomIcon(this, a.pkg);
                android.widget.Toast.makeText(this, "Restored default icon for " + a.label, android.widget.Toast.LENGTH_SHORT).show();
            } else if (pick.startsWith("Hide")) {
                // Hidden apps leave the dock too, and nothing takes their place.
                int at = dock.indexOf(a.pkg);
                if (dock.remove(a.pkg)) Apps.saveDock(this, dock);
                prefs.edit().putBoolean("hide_" + a.pkg, true).apply();
                if (at >= 0) focusDockSlot(at);
            } else {
                Apps.start(this, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + a.pkg)));
            }
        });
    }

    // --- moving a dock app with Left/Right (long-press an app → "Move left or right")

    /** Package of the dock app being moved, or null. */
    private String movingPkg;

    private void startDockMove(String pkg) {
        movingPkg = pkg;
        fillDock();
        View t = dockRow == null ? null : dockRow.findViewWithTag(DOCK_TAG + pkg);
        if (t != null) t.post(t::requestFocus);
        refreshDockCaption();
    }

    private void stopDockMove() {
        if (movingPkg == null) return;
        movingPkg = null;
        fillDock();
        refreshDockCaption();
    }

    /** Handles a key while an app is being moved. Returns true when the key was used. */
    private boolean dockMoveKey(int code, View f) {
        if (movingPkg == null) return false;
        if (code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
                || code == KeyEvent.KEYCODE_VOLUME_MUTE) return false;
        if (f == null || f.getParent() != dockRow || !(DOCK_TAG + movingPkg).equals(f.getTag())) {
            movingPkg = null; // focus went elsewhere (a menu, an app): moving ends
            return false;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
            List<String> dock = Apps.dockPkgs(this, apps);
            int i = dock.indexOf(movingPkg), j = code == KeyEvent.KEYCODE_DPAD_LEFT ? i - 1 : i + 1;
            if (i >= 0 && j >= 0 && j < dock.size()) {
                dock.set(i, dock.get(j));
                dock.set(j, movingPkg);
                Apps.saveDock(this, dock); // the change listener redraws the dock; fillDock keeps focus on this app
            }
            return true;
        }
        if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) return true;
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER
                || code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
            stopDockMove();
            swallowUp = true; // the key's release must not also open the app or leave Home
            return true;
        }
        return true;
    }

    // ================================================================== data

    private void loadApps() {
        U.IO.execute(() -> {
            final List<Apps.App> list = Apps.load(getApplicationContext());
            U.MAIN.post(() -> { apps = list; fillRows(); });
        });
    }

    private void loadNuvio() {
        nuvioAt = System.currentTimeMillis();
        // Continue watching is filtered for the profile on screen now; a switch or restore before this comes back
        // starts its own load (handleProfileChange), so this one's result is then dropped.
        final String forProfile = shownProfileId;
        final int forRestore = shownRestoreGen;
        final boolean quiet = nuvioQuiet;
        nuvioQuiet = false;
        final boolean fill = prefs.getBoolean(U.P_HERO_FILL, true);
        final Context app = getApplicationContext();
        final boolean traktOn = TraktClient.isConnected(app);
        // Immediate disk-cache paint for Trakt Continue & Up Next + Watchlist on cold start
        if (traktOn && !quiet) {
            U.IO.execute(() -> {
                final List<Nuvio.Item> cachedCw = TraktClient.loadCachedContinue(app);
                final List<Nuvio.Item> cachedWl = TraktClient.loadCachedWatchlist(app);
                if ((cachedCw != null && !cachedCw.isEmpty()) || cachedWl != null) {
                    U.MAIN.post(() -> {
                        if (isDestroyed() || !TextUtils.equals(forProfile, shownProfileId) || forRestore != shownRestoreGen) return;
                        if (cachedCw != null && !cachedCw.isEmpty() && (nuvio == null || nuvio.continueWatching.isEmpty())) {
                            Nuvio.Result cr = new Nuvio.Result();
                            cr.continueWatching.addAll(cachedCw);
                            applyNuvioResult(cr, null, "trakt-cache:" + cachedCw.size());
                        }
                        if (cachedWl != null && traktWatchlist == null) {
                            traktWatchlist = cachedWl;
                            fillWatchlist();
                            if (wlRow != null) V.unclip(wlRow);
                        }
                    });
                }
            });
        }
        U.IO.execute(() -> {
            final Nuvio.Result r = Nuvio.load(app, fill);
            Streaming.classify(app, r.continueWatching);
            tidyContinue(r.continueWatching);
            filterHiddenCw(r.continueWatching, parseHiddenCw(prefs.getString(U.P_CW_HIDDEN, "")));
            Profiles.filterCwForActive(app, r.continueWatching);
            if (traktOn) {
                List<Nuvio.Item> traktMerged = TraktClient.refreshContinueAndUpNext(app, r.continueWatching);
                if (traktMerged != null) {
                    r.continueWatching.clear();
                    r.continueWatching.addAll(traktMerged);
                } else {
                    List<Nuvio.Item> fallbackCache = TraktClient.loadCachedContinue(app);
                    if (fallbackCache != null && !fallbackCache.isEmpty() && r.continueWatching.isEmpty()) {
                        r.continueWatching.addAll(fallbackCache);
                    }
                }
                final List<Nuvio.Item> wlFresh = TraktClient.refreshWatchlist(app);
                if (wlFresh != null) {
                    U.MAIN.post(() -> {
                        if (isDestroyed() || !TextUtils.equals(forProfile, shownProfileId) || forRestore != shownRestoreGen) return;
                        traktWatchlist = wlFresh;
                        fillWatchlist();
                        if (wlRow != null) V.unclip(wlRow);
                    });
                }
            }
            final StringBuilder sb = new StringBuilder();
            for (Nuvio.Item it : r.continueWatching) sb.append(it.key()).append('@').append(it.positionMs).append(';');
            final String sig = sb.append(r.picks.size()).toString();
            // Apps rewrite their rows on a timer even when nothing changed; don't rebuild (and move focus) for that.
            final boolean same = sig.equals(nuvioSig);
            if (quiet) android.util.Log.i("VesperNuvio", "TV rows changed while Home is showing: " + (same ? "same list, nothing to redraw" : "new list, redrawing"));
            if (quiet && same) return;
            final Nuvio.Item pick = Streaming.becauseYouWatched(app, r.continueWatching);
            U.MAIN.post(() -> {
                if (isDestroyed() || !TextUtils.equals(forProfile, shownProfileId) || forRestore != shownRestoreGen) return;
                applyNuvioResult(r, pick, sig);
            });
        });
    }

    private void applyNuvioResult(Nuvio.Result r, Nuvio.Item pick, String sig) {
        nuvioSig = sig;
        nuvio = r;
        becausePick = pick;
        mergePick();
        View f = getCurrentFocus();
        boolean onCw = f != null && f.getParent() == cwRow;
        String focusedKey = onCw && f.getTag() instanceof String ? (String) f.getTag() : null;
        int focusedIndex = 0;
        for (int i = 0; i < cwItems.size(); i++) {
            if (cwItems.get(i).key().equals(focusedKey)) { focusedIndex = i; break; }
        }
        AnchoredRow cwScroll = (AnchoredRow) cwRow.getParent();
        int scrollX = cwScroll.getScrollX();
        int restoreInput = inputVersion;
        fillContinue();
        if (wlBlock != null && wlBlock.getVisibility() == View.VISIBLE && (f == null || f.getParent() != wlRow)) {
            fillWatchlist();
            if (wlRow != null) V.unclip(wlRow);
        }
        loadForYou();
        if (cinemaDock) {
            defaultFocusId = spotReady() ? spotBtn.getId()
                    : (dockRow != null && dockRow.getChildCount() > 0 ? dockRow.getChildAt(0).getId() : defaultFocusId);
        } else {
            defaultFocusId = spotReady() ? spotBtn.getId() : cwRow.getChildCount() > 0 ? cwRow.getChildAt(0).getId()
                    : svcRow.getChildCount() > 0 ? svcRow.getChildAt(0).getId() : defaultFocusId;
        }
        if (onCw && (!cinemaDock || shelvesOpen)) {
            View target = continueFocusTarget(focusedKey, focusedIndex);
            if (target != null) {
                cwScroll.restoreFocusAfterRefresh(target, scrollX,
                        () -> inputVersion == restoreInput && started && (!cinemaDock || shelvesOpen));
            } else {
                View nextShelf = firstShelfItem();
                if (nextShelf != null) nextShelf.post(() -> {
                    if (inputVersion == restoreInput && started) nextShelf.requestFocus();
                });
                else focusDefault();
            }
        } else if (getCurrentFocus() == null || !firstKeyDone) focusDefault();
        syncTrendHero();
        if (!firstKeyDone && becausePick != null && spotBtn != null && spotBtn.hasFocus()) showTrend(0);
    }

    /** Restore by program, with the nearest remaining card when that program disappeared. */
    private View continueFocusTarget(String key, int previousIndex) {
        List<View> cards = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        for (int i = 0; i < cwRow.getChildCount(); i++) {
            View card = cwRow.getChildAt(i);
            if (card.isFocusable() && card.getTag() instanceof String) {
                cards.add(card);
                keys.add((String) card.getTag());
            }
        }
        int index = preservedIndex(keys, key, previousIndex);
        return index < 0 ? null : cards.get(index);
    }

    static int preservedIndex(List<String> keys, String selectedKey, int previousIndex) {
        if (keys.isEmpty()) return -1;
        int match = selectedKey == null ? -1 : keys.indexOf(selectedKey);
        return match >= 0 ? match : Math.max(0, Math.min(keys.size() - 1, previousIndex));
    }

    private void loadWeather() {
        if (!prefs.getBoolean("weather", true)) {
            weatherAt = 0;
            weatherOkAt = 0;
            weatherFails = 0;
            weatherIcon.setVisibility(View.GONE); weatherDivider.setVisibility(View.GONE); weatherText.setText("");
            if (ambientWeatherIcon != null) { ambientWeatherIcon.setVisibility(View.GONE); ambientWeatherText.setText(""); }
            return;
        }
        // A redraw of the top bar (theme, layout or other look settings) creates an empty weather capsule: show the
        // last known weather at once, so the icon never goes missing while the next fetch is not due yet.
        if (prefs.contains("wx_temp")) showWeather(prefs.getInt("wx_code", 0), prefs.getBoolean("wx_day", true), prefs.getInt("wx_temp", 0));
        if (!weatherDue()) return;
        weatherInFlight = true;
        weatherReloadQueued = false;
        weatherAt = System.currentTimeMillis();
        final int startRev = prefs.getInt(U.P_WX_REV, 0);
        U.IO.execute(() -> {
            Weather.Location loc = Weather.resolveLocation(prefs);
            if (loc == null) {
                if (prefs.getInt(U.P_WX_REV, 0) == startRev) {
                    prefs.edit().putString("wx_fail", "location").putLong("wx_fail_at", System.currentTimeMillis()).apply();
                }
                U.MAIN.post(() -> {
                    weatherInFlight = false;
                    if (weatherReloadQueued || prefs.getInt(U.P_WX_REV, 0) != startRev) {
                        weatherReloadQueued = false;
                        if (!isDestroyed()) loadWeather();
                        return;
                    }
                    weatherFails++;
                });
                return;
            }
            try {
                JSONObject all = new JSONObject(Http.get("https://api.open-meteo.com/v1/forecast?latitude=" + loc.lat + "&longitude=" + loc.lon
                        + "&current=temperature_2m,weather_code,is_day&daily=temperature_2m_max,temperature_2m_min,sunrise,sunset&timezone=auto&forecast_days=1",
                        5000, 5000));
                JSONObject w = all.getJSONObject("current");
                final int temp = (int) Math.round(w.getDouble("temperature_2m"));
                final int code = w.optInt("weather_code");
                final boolean day = w.optInt("is_day", 1) == 1;
                JSONObject dl = all.optJSONObject("daily");
                if (prefs.getInt(U.P_WX_REV, 0) == startRev) {
                    SharedPreferences.Editor wx = prefs.edit()
                            .putInt("wx_code", code).putBoolean("wx_day", day).putInt("wx_temp", temp)
                            .remove("wx_fail").remove("wx_fail_at");
                    int rise = dl == null ? -1 : minuteOfDay(dl.optJSONArray("sunrise")), set = dl == null ? -1 : minuteOfDay(dl.optJSONArray("sunset"));
                    if (rise >= 0 && set > rise) wx.putInt("sun_rise_min", rise).putInt("sun_set_min", set);
                    wx.apply();
                }
                U.MAIN.post(() -> {
                    weatherInFlight = false;
                    if (weatherReloadQueued || prefs.getInt(U.P_WX_REV, 0) != startRev) {
                        weatherReloadQueued = false;
                        if (!isDestroyed()) loadWeather();
                        return;
                    }
                    weatherOkAt = System.currentTimeMillis();
                    weatherFails = 0;
                    if (isDestroyed() || !prefs.getBoolean("weather", true)) return;
                    showWeather(code, day, temp);
                    updateAtmosphere();
                });
            } catch (Throwable ignored) {
                if (prefs.getInt(U.P_WX_REV, 0) == startRev) {
                    prefs.edit().putString("wx_fail", "forecast").putLong("wx_fail_at", System.currentTimeMillis()).apply();
                }
                U.MAIN.post(() -> {
                    weatherInFlight = false;
                    if (weatherReloadQueued || prefs.getInt(U.P_WX_REV, 0) != startRev) {
                        weatherReloadQueued = false;
                        if (!isDestroyed()) loadWeather();
                        return;
                    }
                    weatherFails++;
                });
            }
        });
    }

    private void showWeather(int code, boolean day, int temp) {
        lastWeatherCode = code;
        lastWeatherDay = day;
        if (weatherIcon != null) {
            weatherIcon.set(code, day);
            weatherIcon.setVisibility(View.VISIBLE);
        }
        String tempStr = U.formatTemp(this, temp);
        if (weatherDivider != null) weatherDivider.setVisibility(View.VISIBLE);
        if (weatherText != null) weatherText.setText(tempStr);
        if (ambientWeatherIcon != null) {
            ambientWeatherIcon.set(code, day);
            ambientWeatherIcon.setVisibility(View.VISIBLE);
            ambientWeatherText.setText(tempStr + "  ·  " + WeatherGlyph.describe(code));
        }
    }

    // ================================================================== background

    private void startBackground() {
        if (wall != null) wall.resume();
        loadNuvio();
    }

    // ================================================================== trending spotlight
    // The hero opens on TMDB's trending films and series this week (not on Continue watching):
    // a new title every 10 s while the "Open in Nuvio" button has focus, left/right to flip, OK opens it.

    private long trendMs() {
        int secs = Math.max(5, prefs.getInt(U.P_HERO_SECS, 12));
        return (evening ? Math.max(20, secs) : secs) * 1000L; // calmer after sunset
    }
    private List<Nuvio.Item> trend = new ArrayList<>();
    /** Title wordmarks by spotlight key, kept across list refreshes (a refresh brings new items without logos).
     *  A key present with a null value means a lookup is under way. */
    private final java.util.Map<String, String> trendLogos = new java.util.HashMap<>();
    private int trendIdx;
    private LinearLayout spotRow, spotDots;
    private View spotBtn;
    private TextView spotBtnLabel;

    private final Runnable trendTick = new Runnable() {
        @Override public void run() {
            if (!started || spotBtn == null || !spotBtn.hasFocus()) return;
            if (ambient || trend.isEmpty() || (detailsSheet != null && detailsSheet.isOpen())
                    || (searchSheet != null && searchSheet.isOpen())
                    || (glassMenu != null && glassMenu.isOpen())) {
                U.MAIN.postDelayed(this, trendMs());
                return;
            }
            showTrend(trendIdx + 1);
        }
    };

    private boolean spotReady() { return spotBtn != null && !trend.isEmpty(); }

    private Nuvio.Item becausePick;

    private static boolean isPick(Nuvio.Item it) { return it.channel != null && it.channel.startsWith("Because you watched"); }

    /** TMDB film and series IDs occupy separate namespaces; row position is never an identity. */
    static String trendKey(Nuvio.Item it) {
        return "trend:" + mediaType(it) + ":" + (it.tmdbId > 0 ? Long.toString(it.tmdbId) : it.title + "|" + it.year);
    }

    static String mediaType(Nuvio.Item it) {
        String type = it.type != null ? it.type : it.matchType;
        if ("series".equals(type) || "tv".equals(type)) return "series";
        if ("movie".equals(type)) return "movie";
        return it.episode != null && !it.episode.isEmpty() ? "series" : "movie";
    }

    private static boolean isTrendKey(Object key) {
        return key instanceof String && ((String) key).startsWith("trend:");
    }

    private Nuvio.Item selectedTrendItem() {
        return trendIdx >= 0 && trendIdx < trend.size() ? trend.get(trendIdx) : null;
    }

    private Nuvio.Item findTrendItem(Object key) {
        if (!isTrendKey(key)) return null;
        for (Nuvio.Item item : trend) if (trendKey(item).equals(key)) return item;
        return displayedTrendItem != null && trendKey(displayedTrendItem).equals(key) ? displayedTrendItem : null;
    }

    static List<Nuvio.Item> mergedTrendItems(List<Nuvio.Item> source, Nuvio.Item pick) {
        List<Nuvio.Item> list = new ArrayList<>();
        if (pick != null) list.add(pick);
        for (Nuvio.Item item : source) {
            if (isPick(item) || (pick != null && trendKey(item).equals(trendKey(pick)))) continue;
            list.add(item);
        }
        return list;
    }

    /** Optionally weaves up to 5 personalized For you picks into the spotlight every 4th slot (no duplicates). */
    static List<Nuvio.Item> mixForYouIntoTrend(List<Nuvio.Item> base, List<Nuvio.Item> forYou) {
        if (base == null || base.isEmpty()) return base;
        // Picks woven in earlier come out first: the spotlight is re-woven whenever For you changes, and old
        // picks would otherwise pile up and push trending titles off the end.
        List<Nuvio.Item> clean = new ArrayList<>(base.size());
        for (Nuvio.Item it : base) if (it != null && !it.mixedIn) clean.add(it);
        base = clean;
        if (base.isEmpty() || forYou == null || forYou.isEmpty()) return base;
        List<Nuvio.Item> extras = new ArrayList<>();
        java.util.Set<String> existing = new java.util.HashSet<>();
        for (Nuvio.Item it : base) existing.add(trendKey(it));
        for (Nuvio.Item fy : forYou) {
            if (extras.size() >= 5) break;
            if (fy == null) continue;
            boolean hasArt = (fy.poster != null && !fy.poster.isEmpty()) || (fy.thumb != null && !fy.thumb.isEmpty());
            if (!hasArt) continue;
            String k = trendKey(fy);
            if (!existing.add(k)) continue;
            Nuvio.Item copy = new Nuvio.Item();
            copy.pkg = fy.pkg; copy.type = fy.type; copy.tmdbId = fy.tmdbId; copy.imdbId = fy.imdbId;
            copy.title = fy.title; copy.origTitle = fy.origTitle; copy.desc = fy.desc;
            copy.poster = fy.poster; copy.thumb = fy.thumb; copy.posterTall = fy.posterTall;
            copy.year = fy.year; copy.vote = fy.vote; copy.rating = fy.rating; copy.genre = fy.genre;
            copy.logo = fy.logo;
            copy.channel = fy.channel;
            copy.spot = (fy.channel != null && !fy.channel.isEmpty()) ? fy.channel : "For you";
            copy.mixedIn = true;
            extras.add(copy);
        }
        if (extras.isEmpty()) return base;
        List<Nuvio.Item> out = new ArrayList<>(base.size() + extras.size());
        int fi = 0;
        for (int i = 0; i < base.size() && out.size() < 26; i++) {
            out.add(base.get(i));
            if (i >= 2 && (i + 1) % 4 == 0 && fi < extras.size() && out.size() < 26) {
                out.add(extras.get(fi++));
            }
        }
        return out;
    }

    /** Puts the "Because you watched" title in front of the trending ones (once), keeping the shown title in place. */
    private void mergePick() {
        mergePick(selectedTrendItem(), trendIdx);
    }

    private void mergePick(Nuvio.Item selected, int previousIndex) {
        if (trend.isEmpty()) return;
        boolean wasPick = isPick(trend.get(0));
        List<Nuvio.Item> merged = mergedTrendItems(trend, becausePick);
        // Always through the weave: with Mix off (or no For you picks) it takes earlier woven picks back out.
        boolean mix = prefs != null && prefs.getBoolean(U.P_SPOT_MIX_FY, true);
        merged = mixForYouIntoTrend(merged, mix ? fyItems : null);
        trend = merged;
        restoreTrendLogos();
        if (becausePick != null && !wasPick && !firstKeyDone) selected = becausePick;
        List<String> keys = new ArrayList<>();
        for (Nuvio.Item item : trend) keys.add(trendKey(item));
        trendIdx = Math.max(0, preservedIndex(keys, selected == null ? null : trendKey(selected), previousIndex));
    }

    /** Gives refreshed spotlight items the wordmarks already found for them, and remembers new ones. */
    private void restoreTrendLogos() {
        for (Nuvio.Item item : trend) {
            String key = trendKey(item);
            if (item.logo != null) trendLogos.put(key, item.logo);
            else if (trendLogos.get(key) != null) item.logo = trendLogos.get(key);
        }
    }

    /** Stores a looked-up wordmark; a miss is forgotten so the title is tried again next time it shows. */
    private void storeTrendLogo(Nuvio.Item it, String key, String logo) {
        if (logo == null) { trendLogos.remove(key); return; }
        it.logo = logo;
        trendLogos.put(key, logo);
        rememberTrendLogo(key, logo);
    }

    /** A data refresh must not replace a pending service/shelf hero, or leave a stale spotlight. */
    private void syncTrendHero() {
        Object requested = pendingHeroKey != null ? pendingHeroKey : heroKey;
        if (!trend.isEmpty() && isTrendKey(requested)) showTrend(trendIdx);
    }

    /** Continue watching without clutter: most recent first, each title once (both Nuvio apps report them), films started
     *  for under 3 minutes and anything untouched for 90 days left out, kids' titles last. */
    static void tidyContinue(List<Nuvio.Item> list) {
        long now = System.currentTimeMillis();
        List<Nuvio.Item> sorted = new ArrayList<>(list);
        java.util.Collections.sort(sorted, (a, b) -> Long.compare(b.engaged, a.engaged));
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<Nuvio.Item> grown = new ArrayList<>(), kids = new ArrayList<>();
        for (Nuvio.Item it : sorted) {
            boolean film = TextUtils.isEmpty(it.episode);
            if (film && it.positionMs > 0 && it.positionMs < 180000) continue;
            if (it.engaged > 0 && now - it.engaged > 90L * 86400000L) continue;
            if (!seen.add(it.title.trim().toLowerCase(java.util.Locale.ROOT))) continue;
            (it.kids ? kids : grown).add(it);
        }
        list.clear();
        list.addAll(grown);
        list.addAll(kids);
    }

    private void buildSpotlight() {
        spotRow = U.row(this);
        spotRow.setGravity(Gravity.CENTER_VERTICAL);
        spotRow.setClipChildren(false);
        final LinearLayout btn = U.row(this);
        btn.setId(View.generateViewId());
        btn.setGravity(Gravity.CENTER_VERTICAL);
        btn.setPadding(V.dp(11), 0, V.dp(13), 0);
        btn.setFocusable(true);
        btn.setFocusableInTouchMode(true);
        btn.setElevation(0f);
        btn.addView(new Icon(this, Icon.INFO), new LinearLayout.LayoutParams(V.dp(11), V.dp(11)));
        TextView btnTxt = V.text(this, "More info", 10.5f, 600, V.TEXT);
        btnTxt.setShadowLayer(V.dpf(4), 0, V.dpf(1), 0xB3000000);
        spotBtnLabel = btnTxt;
        btn.addView(btnTxt, lp(U.WRAP, U.WRAP, 6, 0, 0, 0));
        btn.setContentDescription("More info (long-press for Details or Open)");
        btn.setOnClickListener(v -> {
            if (trend.isEmpty() && needsSetup()) {
                startActivity(new Intent(this, SettingsActivity.class).putExtra(SettingsActivity.EXTRA_SETUP_CHECKLIST, true));
                return;
            }
            // The selection can advance before its fade completes. Act on the title still visible.
            if (!isTrendKey(displayedHeroKey) || displayedTrendItem == null) return;
            Nuvio.Item cur = displayedTrendItem;
            Nuvio.Item cwMatch = findInContinue(cur);
            openDetails(cwMatch != null ? cwMatch : cur);
        });
        btn.setOnLongClickListener(v -> {
            if (!isTrendKey(displayedHeroKey) || displayedTrendItem == null) return false;
            final Nuvio.Item cur = displayedTrendItem;
            final Nuvio.Item cwMatch = findInContinue(cur);
            showTitleMenu(cwMatch != null ? cwMatch : cur, cwMatch != null && cwMatch.positionMs > 0, () -> {
                if (cwMatch != null) Nuvio.open(this, cwMatch);
                else Streaming.open(this, cur);
            });
            return true;
        });
        btn.setOnKeyListener((v, code, ev) -> {
            if (ev.getAction() != KeyEvent.ACTION_DOWN || trend.isEmpty()) return false;
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { showTrend(trendIdx + 1); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) { showTrend(trendIdx - 1); return true; }
            return false;
        });
        btn.setOnFocusChangeListener((v, has) -> {
            styleSpotBtn(has);
            btn.animate().scaleX(has ? V.FOCUS_ZOOM : 1f).scaleY(has ? V.FOCUS_ZOOM : 1f)
                    .setDuration(V.FOCUS_MS).setInterpolator(new DecelerateInterpolator()).start();
            U.MAIN.removeCallbacks(trendTick);
            if (has) { updateDockCaption(null); showTrend(trendIdx); }
        });
        spotBtn = btn;
        styleSpotBtn(false);
        spotRow.addView(btn, new LinearLayout.LayoutParams(U.WRAP, V.dp(26)));

        spotDots = U.row(this);
        spotDots.setGravity(Gravity.CENTER_VERTICAL);
        spotRow.addView(spotDots, lp(U.WRAP, U.WRAP, 14, 0, 0, 0));

        spotRow.setVisibility(View.GONE);
        hero.addView(spotRow, lp(U.WRAP, U.WRAP, 0, 12, 0, 0));
    }

    /** Original hero-action fill with Cinema Glass's neutral focus edge. */
    private void styleSpotBtn(boolean focused) {
        if (spotBtn == null) return;
        GradientDrawable surface;
        if (focused) {
            surface = focusGlass(V.dpf(13));
        } else {
            surface = V.shape(0x280A0E16, 13, 0);
            surface.setStroke(Math.max(1, V.dp(0.85f)), V.LINE);
        }
        spotBtn.setBackground(surface);
        V.tint(spotBtn, focused ? V.TEXT : U.alpha(V.TEXT, 0.70f));
    }

    private void updateSpotDots() {
        if (spotDots == null || trend.isEmpty()) return;
        spotDots.removeAllViews();
        int n = trend.size();
        int count = Math.min(7, n);
        int active = n <= count ? trendIdx : Math.round(trendIdx * (count - 1f) / Math.max(1, n - 1));
        for (int i = 0; i < count; i++) {
            boolean on = i == active;
            View d = new View(this);
            d.setBackground(V.shape(on ? V.cinemaAccent() : 0x73FFFFFF, 2.5f, 0));
            LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(V.dp(on ? 16 : 5), V.dp(5));
            if (i > 0) dp.leftMargin = V.dp(6);
            spotDots.addView(d, dp);
        }
    }

    private void loadTrending() {
        if (spotBtn == null) return;
        if (trendInFlight) { trendReloadQueued = true; return; }
        trendInFlight = true;
        trendReloadQueued = false;
        trendAt = System.currentTimeMillis();
        final Context app = getApplicationContext();
        final int expectedRev;
        final String expectedId;
        final int mins;
        final long batch;
        synchronized (Profiles.class) {
            expectedRev = Profiles.revision(app);
            expectedId = Profiles.activeId(app);
            mins = Math.max(60, prefs.getInt(U.P_SPOT_REFRESH, 360));
            batch = Streaming.Spot.currentBatch(mins);
        }
        U.IO.execute(() -> {
            final List<Nuvio.Item> list = Streaming.trending(app, expectedRev, expectedId);
            U.MAIN.post(() -> {
                trendInFlight = false;
                if (isDestroyed()) return;
                if (trendReloadQueued) {
                    trendReloadQueued = false;
                    loadTrending();
                    return;
                }
                if (!ForYou.sameProfile(expectedRev, expectedId, Profiles.revision(app), Profiles.activeId(app))) {
                    return;
                }
                if (list.isEmpty()) {
                    trendFailAt = System.currentTimeMillis();
                    return;
                }
                trendFailAt = 0;
                trendBatch = batch;
                trendRefreshMin = mins;
                applyTrending(list);
            });
        });
    }

    private void applyTrending(List<Nuvio.Item> list) {
        if (list.isEmpty() || spotBtn == null) return;
        if (spotBtnLabel != null) spotBtnLabel.setText("More info");
        if (spotDots != null) spotDots.setVisibility(View.VISIBLE);
        boolean had = !trend.isEmpty();
        Nuvio.Item selected = selectedTrendItem();
        int previousIndex = trendIdx;
        trend = list;
        mergePick(selected, previousIndex);
        if (!had) trendIdx = 0;
        updateSpotDots();
        prefetchTrendLogo(trendIdx);
        if (trend.size() > 1) prefetchTrendLogo((trendIdx + 1) % trend.size());
        int oldDefault = defaultFocusId;
        defaultFocusId = spotBtn.getId();
        View f = getCurrentFocus();
        if (!had && (!firstKeyDone || f == null || f.getId() == oldDefault)) focusDefault();
        syncTrendHero();
    }

    private void showTrend(int i) {
        if (trend.isEmpty()) return;
        int n = trend.size();
        trendIdx = ((i % n) + n) % n;
        final int idx = trendIdx;
        final Nuvio.Item it = trend.get(idx);
        final String key = trendKey(it);
        U.MAIN.removeCallbacks(trendTick);
        if (spotBtn != null && spotBtn.hasFocus()) U.MAIN.postDelayed(trendTick, trendMs());
        updateSpotDots();
        // Update hero immediately instead of waiting on a TMDB logo HTTP round-trip
        showTrendNow(idx);
        if (n > 1) prefetchTrendLogo((idx + 1) % n);
        if (it.logo != null || trendLogos.containsKey(key)) return;
        trendLogos.put(key, null);
        final Context app = getApplicationContext();
        U.IO.execute(() -> {
            final String logo = Streaming.tmdbLogo(app, it);
            U.MAIN.post(() -> storeTrendLogo(it, key, logo));
        });
    }

    /** Prefetches TMDB wordmark logo & warms bitmap cache for the upcoming spotlight item. */
    private void prefetchTrendLogo(int idx) {
        if (idx < 0 || idx >= trend.size()) return;
        final Nuvio.Item it = trend.get(idx);
        if (it.logo != null) {
            Img.load(this, it.logo, V.dp(440), bm -> {});
            return;
        }
        final String key = trendKey(it);
        if (it.tmdbId == 0 || trendLogos.containsKey(key)) return;
        trendLogos.put(key, null);
        final Context app = getApplicationContext();
        U.IO.execute(() -> {
            final String logo = Streaming.tmdbLogo(app, it);
            U.MAIN.post(() -> storeTrendLogo(it, key, logo));
        });
    }

    private void showTrendNow(int idx) {
        if (idx >= trend.size()) return;
        Nuvio.Item it = trend.get(idx);
        List<String> parts = new ArrayList<>();
        parts.add("series".equals(it.type) ? "Series" : "Film");
        if (!TextUtils.isEmpty(it.year)) parts.add(it.year);
        if (!TextUtils.isEmpty(it.rating)) parts.add(it.rating);
        if (!TextUtils.isEmpty(it.genre)) parts.add(it.genre);
        setHero(trendKey(it), isPick(it) ? it.channel : !TextUtils.isEmpty(it.spot) ? it.spot : Streaming.SPOT_TRENDING,
                it.title, it.logo, TextUtils.join("  ·  ", parts), 0, null, Img.sized(it.poster, tmdbWallSize()));
    }

    private String trendLogo(Object key) {
        Nuvio.Item item = findTrendItem(key);
        return item == null ? null : item.logo;
    }

    private void rememberTrendLogo(String key, String logo) {
        if (logo == null) return;
        for (Nuvio.Item item : trend) if (trendKey(item).equals(key)) item.logo = logo;
        if (displayedTrendItem != null && trendKey(displayedTrendItem).equals(key)) displayedTrendItem.logo = logo;
        if (!key.equals(displayedHeroKey) || !key.equals(heroKey)) return;
        final int token = heroToken;
        Img.load(this, logo, V.dp(440), bm -> {
            if (bm != null && token == heroToken && key.equals(displayedHeroKey) && key.equals(heroKey)) {
                heroLogo.setImageBitmap(bm);
                heroLogo.setVisibility(View.VISIBLE);
                heroTitle.setVisibility(View.GONE);
            }
        });
    }

    // ================================================================== ambient

    private void buildAmbientOverlay() {
        ambientOverlay = U.col(this);
        ambientOverlay.setGravity(Gravity.END);
        ambientClock = V.text(this, "", 38, 300, V.TEXT);
        ambientClock.setLetterSpacing(0.01f);
        ambientClock.setShadowLayer(V.dpf(14), 0, V.dpf(2), 0xB3000000);
        ambientOverlay.addView(ambientClock);

        LinearLayout aw = U.row(this);
        aw.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        ambientWeatherIcon = new WeatherGlyph(this);
        ambientWeatherIcon.setVisibility(View.GONE);
        aw.addView(ambientWeatherIcon, lp(V.dp(18), V.dp(18), 0, 0, 6, 0));
        ambientWeatherText = V.text(this, "", 13, 500, U.alpha(V.TEXT, 0.85f));
        ambientWeatherText.setShadowLayer(V.dpf(10), 0, V.dpf(1.5f), 0xB3000000);
        aw.addView(ambientWeatherText);
        ambientOverlay.addView(aw, lp(U.WRAP, U.WRAP, 0, 4, 0, 0));

        ambientDate = V.text(this, "", 11, 500, U.alpha(V.TEXT, 0.65f));
        ambientDate.setShadowLayer(V.dpf(10), 0, V.dpf(1.5f), 0xB3000000);
        ambientOverlay.addView(ambientDate, lp(U.WRAP, U.WRAP, 0, 4, 0, 0));

        FrameLayout.LayoutParams alp = U.flp(U.WRAP, U.WRAP, Gravity.BOTTOM | Gravity.END);
        alp.rightMargin = V.dp(EDGE);
        alp.bottomMargin = V.dp(38);
        ambientOverlay.setAlpha(0f);
        ambientOverlay.setVisibility(View.GONE);
        root.addView(ambientOverlay, alp);

        // Subtle Art-Frame film credit bottom-left during Ambient Mode
        ambientCredit = V.caps(this, "", 9.5f, U.alpha(V.TEXT, 0.72f));
        ambientCredit.setShadowLayer(V.dpf(10), 0, V.dpf(1.5f), 0xB3000000);
        FrameLayout.LayoutParams clp = U.flp(U.WRAP, U.WRAP, Gravity.BOTTOM | Gravity.START);
        clp.leftMargin = V.dp(EDGE);
        clp.bottomMargin = V.dp(40);
        ambientCredit.setAlpha(0f);
        ambientCredit.setVisibility(View.GONE);
        root.addView(ambientCredit, clp);
    }

    private final Runnable ambientShiftTick = new Runnable() {
        @Override public void run() {
            if (!ambient || ambientOverlay == null) return;
            ambientShiftStep = (ambientShiftStep + 1) % 6;
            float dx = (ambientShiftStep % 3 - 1) * V.dpf(14);
            float dy = (ambientShiftStep / 3 == 0 ? 0 : -1) * V.dpf(12);
            ambientOverlay.animate().translationX(dx).translationY(dy).setDuration(1800).start();
            updateClock();
            U.MAIN.postDelayed(this, 60000);
        }
    };

    private void enterAmbient() {
        if (ambient || isLyricsAmbientOpen()) return;
        U.MAIN.removeCallbacks(lyricsIdleTick);
        stopLivePreview();
        focusVideo.stop();
        ambient = true;
        Glass.stop();
        updateAtmospherePause();
        ui.animate().cancel();
        ui.animate().alpha(0f).setDuration(900).withLayer().start();
        shade.animate().alpha(0.32f).setDuration(900).start();
        if (heroScrim != null) { heroScrim.animate().cancel(); heroScrim.animate().alpha(0f).setDuration(900).start(); }
        if (ambientOverlay != null && prefs.getBoolean(U.P_AMBIENT_CLOCK, true)) {
            updateClock();
            ambientOverlay.setVisibility(View.VISIBLE);
            ambientOverlay.animate().cancel();
            ambientOverlay.animate().alpha(0.80f).setDuration(900).start();
            U.MAIN.removeCallbacks(ambientShiftTick);
            U.MAIN.postDelayed(ambientShiftTick, 60000);
        }
        if (ambientCredit != null) {
            String curTitle = !trend.isEmpty() && trendIdx < trend.size() ? formatCredit(trend.get(trendIdx)) : "";
            ambientCredit.setText(curTitle);
            ambientCredit.setVisibility(TextUtils.isEmpty(curTitle) ? View.GONE : View.VISIBLE);
            ambientCredit.animate().cancel();
            ambientCredit.animate().alpha(TextUtils.isEmpty(curTitle) ? 0f : 0.72f).setDuration(900).start();
        }
        if (wall != null && prefs.getBoolean(U.P_AMBIENT_ART, true)) {
            ambientArtToken++;
            U.MAIN.removeCallbacks(ambientArtTick);
            U.MAIN.postDelayed(ambientArtTick, AMBIENT_ART_MS);
        }
    }

    private static String formatCredit(Nuvio.Item it) {
        if (it == null || TextUtils.isEmpty(it.title)) return "";
        return TextUtils.isEmpty(it.year) ? it.title : it.title + "  \u00b7  " + it.year;
    }

    // Art-Frame Ambient Mode: rotates high-res cinema backdrops smoothly every 60 seconds
    // (never blank streaming service banners). Restores the focused item's backdrop on wake.
    private static final long AMBIENT_ART_MS = 60000;
    private static final int AMBIENT_FADE_MS = 2500;
    private String lastArt;
    private boolean ambientArtShown;
    private int ambientArtToken;
    private final List<Nuvio.Item> ambientArt = new ArrayList<>();

    private final Runnable ambientArtTick = new Runnable() {
        @Override public void run() {
            if (!ambient || wall == null) return;
            if (ambientArt.isEmpty()) {
                for (Nuvio.Item it : trend) if (!TextUtils.isEmpty(it.poster)) ambientArt.add(it);
                java.util.Collections.shuffle(ambientArt);
            }
            if (ambientArt.isEmpty()) return;
            final Nuvio.Item next = ambientArt.remove(0);
            final String url = Img.sized(next.poster, tmdbWallSize());
            final int token = ambientArtToken;
            Img.load(HomeActivity.this, url, WALL_W, bm -> {
                if (!ambient || token != ambientArtToken || bm == null || wall == null) return;
                wall.show(bm, AMBIENT_FADE_MS);
                ambientArtShown = true;
                if (ambientCredit != null) {
                    String cr = formatCredit(next);
                    ambientCredit.setText(cr);
                    ambientCredit.setVisibility(TextUtils.isEmpty(cr) ? View.GONE : View.VISIBLE);
                    ambientCredit.animate().alpha(TextUtils.isEmpty(cr) ? 0f : 0.72f).setDuration(600).start();
                }
            });
            U.MAIN.postDelayed(this, AMBIENT_ART_MS);
        }
    };

    private void stopAmbientArt() {
        ambientArtToken++;
        U.MAIN.removeCallbacks(ambientArtTick);
        if (!ambientArtShown) return;
        ambientArtShown = false;
        if (lastArt == null || wall == null) return;
        final int token = heroToken;
        Img.load(this, lastArt, WALL_W, bm -> { if (!ambient && token == heroToken && bm != null && wall != null) wall.show(bm); });
    }

    private void exitAmbient(boolean animate) {
        ambient = false;
        stopAmbientArt();
        updateAtmospherePause();
        U.MAIN.removeCallbacks(ambientShiftTick);
        if (ambientOverlay != null) {
            ambientOverlay.animate().cancel();
            if (animate) ambientOverlay.animate().alpha(0f).setDuration(300).withEndAction(() -> {
                if (!ambient) ambientOverlay.setVisibility(View.GONE);
            }).start();
            else { ambientOverlay.setAlpha(0f); ambientOverlay.setVisibility(View.GONE); }
        }
        if (ambientCredit != null) {
            ambientCredit.animate().cancel();
            if (animate) ambientCredit.animate().alpha(0f).setDuration(300).withEndAction(() -> {
                if (!ambient) ambientCredit.setVisibility(View.GONE);
            }).start();
            else { ambientCredit.setAlpha(0f); ambientCredit.setVisibility(View.GONE); }
        }
        if (started && wall != null) Glass.start();
        int d = animate ? 420 : 0;
        ui.animate().cancel();
        ui.animate().alpha(1f).setDuration(d).withLayer().start();
        hero.setAlpha(1f);
        shade.animate().alpha(shadeLevel).setDuration(d).start();
        if (heroScrim != null) heroScrim.animate().alpha(shadeLevel < 0.9f ? 1f : 0f).setDuration(d).start();
        if (getCurrentFocus() == null) focusDefault();
    }

    // ================================================================== top bar data

    private void updateClock() {
        if (clock == null) return;
        Date now = new Date();
        String tm = prefs.getBoolean(U.P_CLOCK_24H, true)
                ? DateFormat.format("HH:mm", now).toString()
                : DateFormat.getTimeFormat(this).format(now);
        clock.setText(tm);
        if (ambientClock != null) {
            ambientClock.setText(tm);
            ambientDate.setText(DateFormat.format("EEEE, d MMMM", now));
        }
    }

    private void registerReceivers() {
        if (receiversOn) return;
        receiversOn = true;
        IntentFilter tf = new IntentFilter();
        tf.addAction(Intent.ACTION_TIME_TICK);
        tf.addAction(Intent.ACTION_TIME_CHANGED);
        tf.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(timeRx, tf);
        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addDataScheme("package");
        registerReceiver(pkgRx, pf);
        // Nuvio writes its rows a few seconds after you press Home; without this they'd only show on the next visit.
        try {
            tvObserver = new android.database.ContentObserver(U.MAIN) {
                @Override public void onChange(boolean selfChange) {
                    U.MAIN.removeCallbacks(observedNuvio);
                    U.MAIN.postDelayed(observedNuvio, 1500);
                }
            };
            getContentResolver().registerContentObserver(TvContract.WatchNextPrograms.CONTENT_URI, true, tvObserver);
            getContentResolver().registerContentObserver(TvContract.PreviewPrograms.CONTENT_URI, true, tvObserver);
        } catch (Throwable t) {
            tvObserver = null;
        }
    }

    private void unregisterReceivers() {
        if (!receiversOn) return;
        receiversOn = false;
        try { unregisterReceiver(timeRx); } catch (Throwable ignored) {}
        try { unregisterReceiver(pkgRx); } catch (Throwable ignored) {}
        U.MAIN.removeCallbacks(observedNuvio);
        try { if (tvObserver != null) getContentResolver().unregisterContentObserver(tvObserver); } catch (Throwable ignored) {}
        tvObserver = null;
    }

    // ================================================================== actions

    private void openSetting(String action) {
        if (!Apps.start(this, new Intent(action))) Apps.start(this, new Intent(Settings.ACTION_SETTINGS));
    }

    private void openProjectorSettings() {
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.setComponent(new ComponentName("com.android.tv.settings", "com.android.tv.settings.MainSettings"));
        if (!Apps.start(this, i)) openSetting(Settings.ACTION_SETTINGS);
    }

    private void openHdmi() {
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.setComponent(new ComponentName("com.xgimi.xhplayer", "com.xgimi.xhplayer.InputActivity"));
        if (Apps.start(this, i)) return;
        try {
            TvInputManager tim = (TvInputManager) getSystemService(TV_INPUT_SERVICE);
            if (tim != null) for (TvInputInfo info : tim.getTvInputList()) {
                if (info.isPassthroughInput() && info.getType() == TvInputInfo.TYPE_HDMI) {
                    if (Apps.start(this, new Intent(Intent.ACTION_VIEW, TvContract.buildChannelUriForPassthroughInput(info.getId())))) return;
                }
            }
        } catch (Throwable ignored) {}
        Toast.makeText(this, "Couldn't open the HDMI input", Toast.LENGTH_SHORT).show();
    }

    /**
     * Rows scroll so the focused card always sits at the left margin (like Google TV / Apple TV),
     * so nothing is ever pushed against the screen edge where the focus ring and scale get clipped.
     */
    static final class AnchoredRow extends HorizontalScrollView {
        private View restoreTarget;
        private int restoreScrollX;
        private java.util.function.BooleanSupplier restoreAllowed;
        private boolean restoringFocus;
        AnchoredRow(Context c) { super(c); setSmoothScrollingEnabled(true); }

        void restoreFocusAfterRefresh(View target, int scrollX, java.util.function.BooleanSupplier allowed) {
            restoreTarget = target;
            restoreScrollX = scrollX;
            restoreAllowed = allowed;
            requestLayout();
        }

        @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
            View target = restoreTarget;
            boolean restore = target != null && restoreAllowed != null && restoreAllowed.getAsBoolean();
            restoreTarget = null;
            restoreAllowed = null;
            restoringFocus = restore;
            try {
                super.onLayout(changed, l, t, r, b);
                if (restore && target.isAttachedToWindow()) {
                    int max = getChildCount() == 0 ? 0 : Math.max(0, getChildAt(0).getWidth() - getWidth());
                    scrollTo(Math.max(0, Math.min(max, restoreScrollX)), 0);
                    boolean smooth = isSmoothScrollingEnabled();
                    setSmoothScrollingEnabled(false);
                    target.requestFocus();
                    target.requestRectangleOnScreen(new android.graphics.Rect(0, 0, target.getWidth(), target.getHeight()), true);
                    smoothScrollBy(0, 0); // Stop a pre-refresh scroll animation at the restored position.
                    setSmoothScrollingEnabled(smooth);
                }
            } finally {
                restoringFocus = false;
            }
        }

        @Override protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect r) {
            if (restoringFocus) return super.computeScrollDeltaToGetChildRectOnScreen(r);
            if (getChildCount() == 0) return 0;
            int max = Math.max(0, getChildAt(0).getWidth() - getWidth());
            // The row's left padding puts the card's art on the left margin (see row()).
            int target = Math.max(0, Math.min(max, r.left - getChildAt(0).getPaddingLeft()));
            // Keep the Watchlist / For you switch whole on screen while the first title has focus.
            if (getChildAt(0) instanceof ViewGroup) {
                ViewGroup cards = (ViewGroup) getChildAt(0);
                if (cards.getChildCount() > 1 && WL_SWITCH.equals(cards.getChildAt(0).getTag())
                        && r.left <= cards.getChildAt(1).getLeft()) {
                    target = 0;
                }
            }
            return target - getScrollX();
        }
    }
}
