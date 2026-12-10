package com.vesper.home;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import java.io.File;

/**
 * Single reused MediaPlayer + TextureView controller for Xperience folder focus videos.
 * Triggers after 350 ms of continuous focus, plays disk-cached .mp4 clips muted in a loop,
 * and releases all native video resources immediately on focus loss or Activity pause/trim.
 */
final class FocusVideoPlayer {
    static final long FOCUS_DELAY_MS = 350L;

    private MediaPlayer player;
    private TextureView textureView;
    private Surface surface;
    private ViewGroup currentHost;
    private Runnable pendingStart;
    private int token;

    /** Schedules muted looping playback of a disk-cached .mp4 inside {@code host} after 350 ms. */
    void schedule(final Context ctx, final ViewGroup host, final String url) {
        stop();
        if (ctx == null || host == null || TextUtils.isEmpty(url)) return;
        if (XperienceClient.isVideoKnownMissing(ctx, url)) return;
        final int tok = ++token;
        final Context app = ctx.getApplicationContext();
        pendingStart = () -> {
            if (tok != token || !host.isAttachedToWindow()) return;
            U.IO.execute(() -> {
                final File clip = XperienceClient.fetchFocusVideoFile(app, url);
                if (clip == null) return;
                U.MAIN.post(() -> {
                    if (tok != token || !host.isAttachedToWindow()) return;
                    attachAndPlay(ctx, host, clip, tok);
                });
            });
        };
        U.MAIN.postDelayed(pendingStart, FOCUS_DELAY_MS);
    }

    /** Stops active playback, detaches the TextureView, and releases Surface + SurfaceTexture immediately. */
    void stop() {
        token++;
        if (pendingStart != null) {
            U.MAIN.removeCallbacks(pendingStart);
            pendingStart = null;
        }
        if (player != null) {
            try { player.setSurface(null); } catch (Throwable ignored) {}
            try {
                if (player.isPlaying()) player.stop();
            } catch (Throwable ignored) {}
            try {
                player.reset();
            } catch (Throwable ignored) {
                releasePlayerOnly();
            }
        }
        detachTexture();
    }

    /** Fully releases MediaPlayer, Surface, SurfaceTexture, and TextureView (call in onPause/onStop/onTrimMemory/onDestroy). */
    void release() {
        stop();
        releasePlayerOnly();
        textureView = null;
    }

    private void releasePlayerOnly() {
        if (player != null) {
            try { player.setSurface(null); } catch (Throwable ignored) {}
            try { player.release(); } catch (Throwable ignored) {}
            player = null;
        }
        if (surface != null) {
            try { surface.release(); } catch (Throwable ignored) {}
            surface = null;
        }
    }

    private void detachTexture() {
        if (player != null) {
            try { player.setSurface(null); } catch (Throwable ignored) {}
        }
        if (surface != null) {
            try { surface.release(); } catch (Throwable ignored) {}
            surface = null;
        }
        if (textureView != null) {
            SurfaceTexture st = textureView.getSurfaceTexture();
            textureView.setSurfaceTextureListener(null);
            textureView.animate().cancel();
            textureView.setAlpha(0f);
            if (textureView.getParent() instanceof ViewGroup) {
                ((ViewGroup) textureView.getParent()).removeView(textureView);
            }
            if (st != null) {
                try { st.release(); } catch (Throwable ignored) {}
            }
            textureView = null;
        }
        currentHost = null;
    }

    private void attachAndPlay(Context ctx, final ViewGroup host, final File clip, final int tok) {
        detachTexture();
        currentHost = host;
        if (textureView == null) {
            textureView = new TextureView(ctx.getApplicationContext());
            textureView.setFocusable(false);
            textureView.setFocusableInTouchMode(false);
            textureView.setOpaque(false);
        }
        textureView.setAlpha(0f);
        textureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                if (tok != token || currentHost != host) return;
                startPlayerOnSurface(st, clip, tok);
            }
            @Override public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {}
            @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                if (player != null) {
                    try { player.setSurface(null); } catch (Throwable ignored) {}
                    try { player.reset(); } catch (Throwable ignored) {}
                }
                if (surface != null) {
                    try { surface.release(); } catch (Throwable ignored) {}
                    surface = null;
                }
                return true;
            }
            @Override public void onSurfaceTextureUpdated(SurfaceTexture st) {}
        });
        host.addView(textureView, new FrameLayout.LayoutParams(U.MATCH, U.MATCH, Gravity.CENTER));
        if (textureView.isAvailable() && textureView.getSurfaceTexture() != null) {
            startPlayerOnSurface(textureView.getSurfaceTexture(), clip, tok);
        }
    }

    private void startPlayerOnSurface(SurfaceTexture st, File clip, final int tok) {
        try {
            if (player == null) {
                player = new MediaPlayer();
            } else {
                player.reset();
            }
            if (surface != null) {
                try { surface.release(); } catch (Throwable ignored) {}
            }
            surface = new Surface(st);
            player.setSurface(surface);
            player.setAudioStreamType(AudioManager.STREAM_MUSIC);
            player.setVolume(0f, 0f);
            player.setLooping(true);
            player.setDataSource(clip.getAbsolutePath());
            player.setOnPreparedListener(mp -> {
                if (tok != token) return;
                try {
                    mp.setVolume(0f, 0f);
                    mp.setLooping(true);
                    mp.start();
                } catch (Throwable ignored) {}
            });
            player.setOnInfoListener((mp, what, extra) -> {
                if (tok == token && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START && textureView != null) {
                    textureView.animate().alpha(1f).setDuration(220).start();
                }
                return false;
            });
            player.setOnErrorListener((mp, what, extra) -> {
                if (tok == token) stop();
                return true;
            });
            player.prepareAsync();
        } catch (Throwable t) {
            stop();
        }
    }
}
