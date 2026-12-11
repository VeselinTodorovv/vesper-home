package com.vesper.home;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.text.TextUtils;
import android.util.Log;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Bridges active Android TV media sessions (allowlisted packages only, starting with Spotify TV)
 * into Vesper's Top-Bar Now Playing pill and Hi-Fi Lyrics Ambient screen.
 *
 * Privacy guarantee: this NotificationListenerService exists solely so MediaSessionManager
 * permits getActiveSessions()/addOnActiveSessionsChangedListener(). It NEVER reads, stores,
 * inspects, or logs any StatusBarNotification contents.
 */
public class MediaBridgeService extends NotificationListenerService {
    private static final String TAG = "VesperMedia";
    static final String SPOTIFY_PKG = "com.spotify.tv.android";
    static final String ADB_GRANT_CMD =
            "adb shell cmd notification allow_listener com.vesper.home/.MediaBridgeService";
    private static final int MAX_ART_PX = 320;

    /** Extensible package allowlist for active MediaSession tracking. */
    private static final Set<String> ALLOWED_PACKAGES = buildAllowlist();

    private static Set<String> buildAllowlist() {
        Set<String> s = new HashSet<>();
        s.add(SPOTIFY_PKG);
        return Collections.unmodifiableSet(s);
    }

    /** Immutable snapshot of the active allowlisted media session. */
    static final class Snapshot {
        final String pkg;
        final String title;
        final String artist;
        final String album;
        final String artUri;
        final Bitmap artBitmap;
        final long durationMs;
        final long positionMs;
        final long lastUpdateElapsedMs;
        final float speed;
        final int state;

        Snapshot(String pkg, String title, String artist, String album, String artUri,
                 Bitmap artBitmap, long durationMs, long positionMs, long lastUpdateElapsedMs,
                 float speed, int state) {
            this.pkg = pkg == null ? "" : pkg;
            this.title = title == null ? "" : title.trim();
            this.artist = artist == null ? "" : artist.trim();
            this.album = album == null ? "" : album.trim();
            this.artUri = artUri == null ? "" : artUri.trim();
            this.artBitmap = artBitmap;
            this.durationMs = Math.max(0L, durationMs);
            this.positionMs = Math.max(0L, positionMs);
            this.lastUpdateElapsedMs = lastUpdateElapsedMs;
            this.speed = speed;
            this.state = state;
        }

        boolean isActive() {
            return !title.isEmpty() && Logic.isActiveState(state);
        }

        boolean isPlaying() {
            return isActive() && Logic.isPlayingState(state);
        }

        long currentPositionMs() {
            return Logic.extrapolatePositionMs(
                    positionMs, lastUpdateElapsedMs, SystemClock.elapsedRealtime(),
                    speed, isPlaying(), durationMs);
        }

        String trackKey() {
            return pkg + "|" + title + "|" + artist + "|" + album + "|" + durationMs;
        }
    }

    interface Listener {
        void onMediaChanged(Snapshot snapshot);
    }

    /** Pure, JVM-testable media session helpers (zero Android runtime dependency). */
    static final class Logic {
        private Logic() {}

        static boolean isAllowedPackage(String pkg) {
            return pkg != null && ALLOWED_PACKAGES.contains(pkg.trim());
        }

        static boolean isActiveState(int state) {
            return state == PlaybackState.STATE_PLAYING
                    || state == PlaybackState.STATE_PAUSED
                    || state == PlaybackState.STATE_BUFFERING
                    || state == PlaybackState.STATE_FAST_FORWARDING
                    || state == PlaybackState.STATE_REWINDING;
        }

        static boolean isPlayingState(int state) {
            return state == PlaybackState.STATE_PLAYING
                    || state == PlaybackState.STATE_BUFFERING;
        }

        static long extrapolatePositionMs(long positionMs, long lastUpdateElapsedMs,
                                          long nowElapsedMs, float speed,
                                          boolean playing, long durationMs) {
            long pos = Math.max(0L, positionMs);
            if (playing && lastUpdateElapsedMs > 0L && nowElapsedMs > lastUpdateElapsedMs) {
                float effSpeed = speed > 0f ? speed : 1f;
                long delta = Math.round((nowElapsedMs - lastUpdateElapsedMs) * (double) effSpeed);
                if (delta > 0L) pos += delta;
            }
            if (durationMs > 0L && pos > durationMs) pos = durationMs;
            return Math.max(0L, pos);
        }

        /**
         * Returns the index of the highest-priority allowlisted session:
         * playing allowlisted session beats paused allowlisted session; non-allowlisted ignored.
         */
        static int pickBestSessionIndex(List<String> pkgs, int[] states) {
            if (pkgs == null || states == null) return -1;
            int n = Math.min(pkgs.size(), states.length);
            int pausedIdx = -1;
            int anyAllowedIdx = -1;
            for (int i = 0; i < n; i++) {
                if (!isAllowedPackage(pkgs.get(i))) continue;
                int st = states[i];
                if (isPlayingState(st)) return i;
                if (isActiveState(st) && pausedIdx < 0) pausedIdx = i;
                if (anyAllowedIdx < 0) anyAllowedIdx = i;
            }
            return pausedIdx >= 0 ? pausedIdx : anyAllowedIdx;
        }

        static boolean isListenerEnabled(String enabledFlatList, String pkgName, String simpleClassName) {
            if (enabledFlatList == null || enabledFlatList.trim().isEmpty()
                    || pkgName == null || simpleClassName == null) return false;
            String full = pkgName + "/" + pkgName + "." + simpleClassName;
            String shortForm = pkgName + "/." + simpleClassName;
            String[] parts = enabledFlatList.split(":");
            for (String raw : parts) {
                String p = raw.trim();
                if (full.equals(p) || shortForm.equals(p)) return true;
            }
            return false;
        }

        static String formatTimeMs(long ms) {
            long totalSec = Math.max(0L, ms / 1000L);
            long mins = totalSec / 60L;
            long secs = totalSec % 60L;
            return String.format(Locale.US, "%d:%02d", mins, secs);
        }
    }

    // ------------------------------------------------------------------ Static Bridge State

    private static final CopyOnWriteArraySet<Listener> LISTENERS = new CopyOnWriteArraySet<>();
    private static volatile MediaBridgeService instance;
    private static volatile Snapshot currentSnapshot;
    private static volatile boolean listenerBound;

    private MediaSessionManager sessionManager;
    private ComponentName listenerComponent;
    private MediaController activeController;
    private MediaSessionManager.OnActiveSessionsChangedListener sessionsListener;

    private final MediaController.Callback controllerCallback = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState state) {
            publishFromActive();
        }
        @Override public void onMetadataChanged(MediaMetadata metadata) {
            publishFromActive();
        }
        @Override public void onSessionDestroyed() {
            detachController();
            publishSnapshot(null);
        }
    };

    // ------------------------------------------------------------------ NotificationListenerService

    @Override public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
        listenerBound = true;
        listenerComponent = new ComponentName(this, MediaBridgeService.class);
        try {
            sessionManager = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            if (sessionManager != null) {
                sessionsListener = this::syncControllers;
                sessionManager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent);
                syncControllers(sessionManager.getActiveSessions(listenerComponent));
                Log.i(TAG, "MediaBridgeService connected (allowlist=" + ALLOWED_PACKAGES.size() + ")");
            }
        } catch (SecurityException se) {
            Log.w(TAG, "MediaBridgeService missing notification listener access");
        } catch (Throwable t) {
            Log.w(TAG, "MediaBridgeService connect error: " + t.getClass().getSimpleName());
        }
    }

    @Override public void onListenerDisconnected() {
        cleanupSessionHooks();
        listenerBound = false;
        if (instance == this) instance = null;
        super.onListenerDisconnected();
    }

    @Override public void onDestroy() {
        cleanupSessionHooks();
        listenerBound = false;
        if (instance == this) instance = null;
        super.onDestroy();
    }

    /** Intentionally empty: Vesper never reads, stores, or logs notification contents. */
    @Override public void onNotificationPosted(StatusBarNotification sbn) {}

    /** Intentionally empty: Vesper never reads, stores, or logs notification contents. */
    @Override public void onNotificationRemoved(StatusBarNotification sbn) {}

    private void cleanupSessionHooks() {
        if (sessionManager != null && sessionsListener != null) {
            try {
                sessionManager.removeOnActiveSessionsChangedListener(sessionsListener);
            } catch (Throwable ignored) {}
            sessionsListener = null;
        }
        detachController();
        publishSnapshot(null);
    }

    private void detachController() {
        MediaController old = activeController;
        activeController = null;
        if (old != null) {
            try { old.unregisterCallback(controllerCallback); } catch (Throwable ignored) {}
        }
    }

    private void syncControllers(List<MediaController> controllers) {
        if (controllers == null || controllers.isEmpty()) {
            detachController();
            publishSnapshot(null);
            return;
        }
        java.util.List<String> pkgs = new java.util.ArrayList<>(controllers.size());
        int[] states = new int[controllers.size()];
        for (int i = 0; i < controllers.size(); i++) {
            MediaController mc = controllers.get(i);
            pkgs.add(mc == null ? "" : mc.getPackageName());
            PlaybackState ps = mc == null ? null : mc.getPlaybackState();
            states[i] = ps == null ? PlaybackState.STATE_NONE : ps.getState();
        }
        int bestIdx = Logic.pickBestSessionIndex(pkgs, states);
        MediaController chosen = bestIdx >= 0 ? controllers.get(bestIdx) : null;
        if (chosen == null) {
            detachController();
            publishSnapshot(null);
            return;
        }
        boolean sameToken = activeController != null
                && activeController.getSessionToken() != null
                && activeController.getSessionToken().equals(chosen.getSessionToken());
        if (!sameToken) {
            detachController();
            activeController = chosen;
            try {
                activeController.registerCallback(controllerCallback, U.MAIN);
            } catch (Throwable ignored) {}
        }
        publishFromActive();
    }

    private void publishFromActive() {
        MediaController mc = activeController;
        if (mc == null) {
            publishSnapshot(null);
            return;
        }
        String pkg = mc.getPackageName();
        if (!Logic.isAllowedPackage(pkg)) {
            publishSnapshot(null);
            return;
        }
        PlaybackState ps = null;
        MediaMetadata mm = null;
        try {
            ps = mc.getPlaybackState();
            mm = mc.getMetadata();
        } catch (Throwable ignored) {}

        int state = ps == null ? PlaybackState.STATE_NONE : ps.getState();
        if (mm == null || !Logic.isActiveState(state)) {
            publishSnapshot(null);
            return;
        }
        String title = firstNonEmpty(
                mm.getString(MediaMetadata.METADATA_KEY_TITLE),
                mm.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE));
        String artist = firstNonEmpty(
                mm.getString(MediaMetadata.METADATA_KEY_ARTIST),
                mm.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
                mm.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE));
        String album = firstNonEmpty(
                mm.getString(MediaMetadata.METADATA_KEY_ALBUM),
                mm.getString(MediaMetadata.METADATA_KEY_DISPLAY_DESCRIPTION));
        String artUri = firstNonEmpty(
                mm.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI),
                mm.getString(MediaMetadata.METADATA_KEY_ART_URI),
                mm.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI));

        Bitmap rawBm = mm.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (rawBm == null) rawBm = mm.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (rawBm == null) rawBm = mm.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
        Bitmap boundedBm = boundArtBitmap(rawBm);

        long durationMs = mm.getLong(MediaMetadata.METADATA_KEY_DURATION);
        long posMs = ps == null ? 0L : ps.getPosition();
        long updatedMs = ps == null ? 0L : ps.getLastPositionUpdateTime();
        float speed = ps == null ? 1f : ps.getPlaybackSpeed();

        Snapshot snap = new Snapshot(pkg, title, artist, album, artUri, boundedBm,
                durationMs, posMs, updatedMs, speed, state);
        publishSnapshot(snap.isActive() ? snap : null);
    }

    private static Bitmap boundArtBitmap(Bitmap src) {
        if (src == null || src.isRecycled()) return null;
        int w = src.getWidth(), h = src.getHeight();
        if (w <= MAX_ART_PX && h <= MAX_ART_PX) return src;
        float scale = Math.min(MAX_ART_PX / (float) w, MAX_ART_PX / (float) h);
        int nw = Math.max(1, Math.round(w * scale));
        int nh = Math.max(1, Math.round(h * scale));
        try {
            return Bitmap.createScaledBitmap(src, nw, nh, true);
        } catch (Throwable t) {
            return src;
        }
    }

    private static String firstNonEmpty(String... vals) {
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    private static void publishSnapshot(final Snapshot snap) {
        currentSnapshot = snap;
        U.MAIN.post(() -> {
            for (Listener l : LISTENERS) {
                try { l.onMediaChanged(snap); } catch (Throwable ignored) {}
            }
        });
    }

    // ------------------------------------------------------------------ Public Static API

    static boolean isNotificationAccessGranted(Context c) {
        if (c == null) return false;
        try {
            String flat = Settings.Secure.getString(c.getContentResolver(), "enabled_notification_listeners");
            return Logic.isListenerEnabled(flat, c.getPackageName(), "MediaBridgeService");
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean isBound() { return listenerBound; }

    static Snapshot current() { return currentSnapshot; }

    static boolean isPlaying() {
        Snapshot s = currentSnapshot;
        return s != null && s.isPlaying();
    }

    static void addListener(Listener l) {
        if (l == null) return;
        LISTENERS.add(l);
        final Snapshot s = currentSnapshot;
        U.MAIN.post(() -> {
            if (LISTENERS.contains(l)) l.onMediaChanged(s);
        });
    }

    static void removeListener(Listener l) {
        if (l != null) LISTENERS.remove(l);
    }

    /** Re-queries active media sessions when Home resumes, or requests rebind if Android unbound after force-stop. */
    static void refreshNow(Context c) {
        final MediaBridgeService svc = instance;
        if (svc == null || svc.sessionManager == null || svc.listenerComponent == null) {
            if (c != null && isNotificationAccessGranted(c)) {
                try {
                    requestRebind(new ComponentName(c.getApplicationContext(), MediaBridgeService.class));
                } catch (Throwable ignored) {}
            }
            return;
        }
        U.MAIN.post(() -> {
            try {
                if (svc.sessionManager != null && svc.listenerComponent != null) {
                    svc.syncControllers(svc.sessionManager.getActiveSessions(svc.listenerComponent));
                }
            } catch (Throwable ignored) {}
        });
    }

    static void refreshNow() { refreshNow(null); }

    static boolean togglePlayPause() {
        MediaBridgeService svc = instance;
        MediaController mc = svc == null ? null : svc.activeController;
        if (mc == null) return false;
        try {
            PlaybackState ps = mc.getPlaybackState();
            MediaController.TransportControls tc = mc.getTransportControls();
            if (tc == null) return false;
            if (ps != null && Logic.isPlayingState(ps.getState())) tc.pause();
            else tc.play();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean skipNext() {
        MediaBridgeService svc = instance;
        MediaController mc = svc == null ? null : svc.activeController;
        if (mc == null) return false;
        try {
            MediaController.TransportControls tc = mc.getTransportControls();
            if (tc == null) return false;
            tc.skipToNext();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean skipPrevious() {
        MediaBridgeService svc = instance;
        MediaController mc = svc == null ? null : svc.activeController;
        if (mc == null) return false;
        try {
            MediaController.TransportControls tc = mc.getTransportControls();
            if (tc == null) return false;
            tc.skipToPrevious();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static void openActiveApp(Context c) {
        if (c == null) return;
        Snapshot s = currentSnapshot;
        String pkg = (s != null && !TextUtils.isEmpty(s.pkg)) ? s.pkg : SPOTIFY_PKG;
        try {
            Intent i = c.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
            if (i == null) i = c.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
            }
        } catch (Throwable ignored) {}
    }
}
