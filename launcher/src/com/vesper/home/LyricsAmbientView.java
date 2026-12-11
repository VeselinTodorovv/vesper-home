package com.vesper.home;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Hi-Fi Vinyl & Synced Lyrics Ambient overlay for active Spotify playback.
 * Full-bleed blurred album art backdrop (160x160 stack blur on U.BLUR), artwork-tinted glass,
 * animated vinyl disc + cover + live progress on the left, and smooth 250ms synced LRC lyrics
 * on the right (falling back cleanly to plain lyrics or centered Hi-Fi Vinyl showcase).
 */
final class LyricsAmbientView extends FrameLayout {
    private static final long SYNC_TICK_MS = 250L;
    private static final long BURN_IN_SHIFT_MS = 60_000L;
    private static final int BLUR_SIZE = 160;
    private static final int BLUR_RADIUS = 16;

    interface OnExit { void onExit(); }

    private final OnExit onExit;
    private Runnable onHidden;
    private final ImageView bgIv;
    private final View tintScrim;
    private final LinearLayout stage;
    private final LinearLayout leftPane;
    private final FrameLayout artStack;
    private final VinylDiscView vinylView;
    private final FrameLayout coverFrame;
    private final ImageView coverIv;
    private final TextView coverFallbackGlyph;
    private final TextView eyebrowView;
    private final TextView titleView;
    private final TextView artistView;
    private final TextView albumView;
    private final View progressFill;
    private final TextView elapsedView;
    private final TextView durationView;
    private final TextView hintView;

    private final FrameLayout rightPane;
    private final ScrollView lyricsScroll;
    private final LinearLayout lyricsCol;
    private final TextView plainBadge;
    private final TextView plainBody;
    private final TextView statusNote;

    private final List<TextView> lineViews = new ArrayList<>();
    private final ObjectAnimator vinylSpin;

    private boolean open;
    private MediaBridgeService.Snapshot snapshot;
    private LyricsClient.Result lyrics;
    private String loadedTrackKey = "";
    private String loadedArtKey = "";
    private Bitmap blurredBg;
    private int accentColor = 0xFF8AB4F8;
    private int activeLineIdx = -2;
    private int fetchGen;
    private int artGen;
    private int burnStep;

    private final Runnable syncTick = new Runnable() {
        @Override public void run() {
            if (!open) return;
            updatePlaybackProgressAndLyrics();
            U.MAIN.postDelayed(this, SYNC_TICK_MS);
        }
    };

    private final Runnable burnInTick = new Runnable() {
        @Override public void run() {
            if (!open) return;
            burnStep = (burnStep + 1) % 4;
            float dx = (burnStep == 1 || burnStep == 2) ? V.dpf(8) : V.dpf(-8);
            float dy = (burnStep == 2 || burnStep == 3) ? V.dpf(6) : V.dpf(-6);
            stage.animate().translationX(dx).translationY(dy).setDuration(2400)
                    .setInterpolator(new DecelerateInterpolator()).start();
            U.MAIN.postDelayed(this, BURN_IN_SHIFT_MS);
        }
    };

    LyricsAmbientView(Context c, OnExit onExit) {
        super(c);
        this.onExit = onExit;
        setVisibility(View.GONE);
        setAlpha(0f);
        setBackgroundColor(0xFF06080E);
        setClickable(true);
        setFocusable(false);

        bgIv = V.image(c, ImageView.ScaleType.CENTER_CROP);
        bgIv.setAlpha(0.74f);
        addView(bgIv, new LayoutParams(U.MATCH, U.MATCH));

        tintScrim = new View(c);
        applyTintScrim(0xFF141B2D);
        addView(tintScrim, new LayoutParams(U.MATCH, U.MATCH));

        stage = U.row(c);
        stage.setGravity(Gravity.CENTER);
        stage.setPadding(V.dp(56), V.dp(40), V.dp(56), V.dp(40));
        stage.setClipChildren(false);
        stage.setClipToPadding(false);
        addView(stage, new LayoutParams(U.MATCH, U.MATCH));

        // --- Left Pane: Vinyl + Album Cover + Metadata + Progress
        leftPane = U.col(c);
        leftPane.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        leftPane.setClipChildren(false);
        leftPane.setClipToPadding(false);

        artStack = new FrameLayout(c);
        artStack.setClipChildren(false);
        artStack.setClipToPadding(false);

        vinylView = new VinylDiscView(c);
        FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(V.dp(206), V.dp(206), Gravity.CENTER_VERTICAL | Gravity.START);
        vlp.leftMargin = V.dp(82);
        artStack.addView(vinylView, vlp);

        vinylSpin = ObjectAnimator.ofFloat(vinylView, "rotation", 0f, 360f);
        vinylSpin.setDuration(22000L);
        vinylSpin.setRepeatCount(ValueAnimator.INFINITE);
        vinylSpin.setInterpolator(new LinearInterpolator());

        coverFrame = new FrameLayout(c);
        coverFrame.setBackground(V.shape(0xFF151924, 16, 0x38FFFFFF));
        V.round(coverFrame, 16);
        coverFrame.setElevation(V.dpf(14));

        coverFallbackGlyph = V.text(c, "\u266B", 48, 300, U.alpha(V.TEXT, 0.35f));
        coverFallbackGlyph.setGravity(Gravity.CENTER);
        coverFrame.addView(coverFallbackGlyph, new LayoutParams(U.MATCH, U.MATCH));

        coverIv = V.image(c, ImageView.ScaleType.CENTER_CROP);
        coverFrame.addView(coverIv, new LayoutParams(U.MATCH, U.MATCH));

        artStack.addView(coverFrame, new FrameLayout.LayoutParams(V.dp(216), V.dp(216), Gravity.CENTER_VERTICAL | Gravity.START));
        leftPane.addView(artStack, new LinearLayout.LayoutParams(V.dp(300), V.dp(224)));

        eyebrowView = V.caps(c, "NOW PLAYING \u00b7 SPOTIFY", 9.5f, accentColor);
        eyebrowView.setLetterSpacing(0.16f);
        eyebrowView.setShadowLayer(V.dpf(8), 0, V.dpf(1.5f), 0xB3000000);
        LinearLayout.LayoutParams ep = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
        ep.topMargin = V.dp(18);
        leftPane.addView(eyebrowView, ep);

        titleView = V.text(c, "", 22, 800, V.TEXT);
        titleView.setMaxLines(2);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        titleView.setLineSpacing(0, 1.04f);
        titleView.setShadowLayer(V.dpf(10), 0, V.dpf(2), 0xB3000000);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
        tp.topMargin = V.dp(6);
        leftPane.addView(titleView, tp);

        artistView = V.text(c, "", 14.5f, 600, U.alpha(V.TEXT, 0.88f));
        artistView.setSingleLine(true);
        artistView.setEllipsize(TextUtils.TruncateAt.END);
        artistView.setShadowLayer(V.dpf(8), 0, V.dpf(1.5f), 0x99000000);
        LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
        ap.topMargin = V.dp(5);
        leftPane.addView(artistView, ap);

        albumView = V.text(c, "", 11.5f, 400, U.alpha(V.TEXT, 0.56f));
        albumView.setSingleLine(true);
        albumView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
        alp.topMargin = V.dp(3);
        leftPane.addView(albumView, alp);

        // Progress bar + timestamps
        FrameLayout trackBar = new FrameLayout(c);
        trackBar.setBackground(V.shape(0x2EFFFFFF, 2f, 0));
        progressFill = new View(c);
        progressFill.setBackground(V.shape(accentColor, 2f, 0));
        progressFill.setPivotX(0f);
        progressFill.setScaleX(0f);
        trackBar.addView(progressFill, new LayoutParams(U.MATCH, U.MATCH));
        LinearLayout.LayoutParams pbp = new LinearLayout.LayoutParams(U.MATCH, V.dp(3.5f));
        pbp.topMargin = V.dp(18);
        leftPane.addView(trackBar, pbp);

        LinearLayout times = U.row(c);
        elapsedView = V.text(c, "0:00", 10.5f, 500, U.alpha(V.TEXT, 0.72f));
        durationView = V.text(c, "0:00", 10.5f, 500, U.alpha(V.TEXT, 0.52f));
        durationView.setGravity(Gravity.END);
        times.addView(elapsedView, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
        times.addView(durationView, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
        LinearLayout.LayoutParams tmp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
        tmp.topMargin = V.dp(5);
        leftPane.addView(times, tmp);

        hintView = V.text(c, "OK Play/Pause   \u00b7   \u25C0 \u25B6 Skip   \u00b7   Back Exit", 10f, 500, U.alpha(V.TEXT, 0.44f));
        hintView.setSingleLine(true);
        LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
        hp.topMargin = V.dp(14);
        leftPane.addView(hintView, hp);

        LinearLayout.LayoutParams lpLeft = new LinearLayout.LayoutParams(0, U.MATCH, 0.43f);
        lpLeft.rightMargin = V.dp(36);
        stage.addView(leftPane, lpLeft);

        // --- Right Pane: Synced / Plain Lyrics Scroller
        rightPane = new FrameLayout(c);
        rightPane.setClipChildren(false);
        rightPane.setClipToPadding(false);

        lyricsScroll = new ScrollView(c);
        lyricsScroll.setVerticalScrollBarEnabled(false);
        lyricsScroll.setVerticalFadingEdgeEnabled(false);
        lyricsScroll.setFocusable(false);
        lyricsScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);

        lyricsCol = U.col(c);
        lyricsCol.setPadding(V.dp(8), V.dp(170), V.dp(12), V.dp(220));
        lyricsScroll.addView(lyricsCol, new LayoutParams(U.MATCH, U.WRAP));
        rightPane.addView(lyricsScroll, new LayoutParams(U.MATCH, U.MATCH));

        plainBadge = V.caps(c, "PLAIN LYRICS", 8.5f, U.alpha(V.TEXT, 0.50f));
        plainBadge.setLetterSpacing(0.14f);
        plainBadge.setVisibility(View.GONE);

        plainBody = V.text(c, "", 15.5f, 500, U.alpha(V.TEXT, 0.80f));
        plainBody.setLineSpacing(V.dpf(7f), 1f);
        plainBody.setVisibility(View.GONE);

        statusNote = V.text(c, "", 14f, 500, U.alpha(V.TEXT, 0.46f));
        statusNote.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        statusNote.setVisibility(View.GONE);
        rightPane.addView(statusNote, new LayoutParams(U.MATCH, U.MATCH));

        stage.addView(rightPane, new LinearLayout.LayoutParams(0, U.MATCH, 0.57f));
    }

    void setOnHidden(Runnable r) { onHidden = r; }

    boolean isOpen() { return open; }

    void show(MediaBridgeService.Snapshot snap) {
        if (snap == null || !snap.isActive()) return;
        boolean wasOpen = open;
        open = true;
        if (tintScrim.getBackground() == null) applyTintScrim(0xFF141B2D);
        setVisibility(View.VISIBLE);
        bringToFront();
        setTranslationZ(V.dpf(24));
        updateSnapshot(snap);
        if (!wasOpen) {
            animate().cancel();
            setAlpha(0f);
            stage.setScaleX(0.97f);
            stage.setScaleY(0.97f);
            animate().alpha(1f).setDuration(380).setInterpolator(new DecelerateInterpolator()).start();
            stage.animate().scaleX(1f).scaleY(1f).setDuration(420).setInterpolator(new DecelerateInterpolator()).start();
            U.MAIN.removeCallbacks(syncTick);
            U.MAIN.post(syncTick);
            U.MAIN.removeCallbacks(burnInTick);
            U.MAIN.postDelayed(burnInTick, BURN_IN_SHIFT_MS);
        }
    }

    void hide(boolean animateOut) {
        if (!open && getVisibility() == View.GONE) {
            releaseBitmaps();
            return;
        }
        open = false;
        fetchGen++;
        artGen++;
        U.MAIN.removeCallbacks(syncTick);
        U.MAIN.removeCallbacks(burnInTick);
        stopVinyl();
        animate().cancel();
        stage.animate().cancel();
        if (animateOut) {
            animate().alpha(0f).setDuration(240).withEndAction(() -> {
                if (!open) {
                    setVisibility(View.GONE);
                    stage.setTranslationX(0f);
                    stage.setTranslationY(0f);
                    releaseBitmaps();
                    if (onHidden != null) onHidden.run();
                }
            }).start();
        } else {
            setAlpha(0f);
            setVisibility(View.GONE);
            stage.setTranslationX(0f);
            stage.setTranslationY(0f);
            releaseBitmaps();
            if (onHidden != null) onHidden.run();
        }
    }

    void releaseBitmaps() {
        if (open) return;
        fetchGen++;
        artGen++;
        U.MAIN.removeCallbacks(syncTick);
        U.MAIN.removeCallbacks(burnInTick);
        stopVinyl();
        animate().cancel();
        stage.animate().cancel();
        coverFrame.animate().cancel();
        snapshot = null;
        loadedTrackKey = "";
        loadedArtKey = "";
        lyrics = null;
        activeLineIdx = -2;
        lineViews.clear();
        lyricsCol.removeAllViews();
        plainBody.setText("");
        plainBody.setVisibility(View.GONE);
        plainBadge.setVisibility(View.GONE);
        tintScrim.setBackground(null);
        bgIv.setImageDrawable(null);
        coverIv.setImageDrawable(null);
        coverFallbackGlyph.setVisibility(View.VISIBLE);
        Bitmap old = blurredBg;
        blurredBg = null;
        if (old != null && !old.isRecycled()) old.recycle();
    }

    void updateSnapshot(MediaBridgeService.Snapshot snap) {
        this.snapshot = snap;
        if (!open) return;
        if (snap == null || !snap.isActive()) {
            hide(true);
            if (onExit != null) onExit.onExit();
            return;
        }
        String modeLbl = snap.isPlaying() ? "NOW PLAYING" : "PAUSED";
        if (lyrics != null && lyrics.instrumental) modeLbl = "INSTRUMENTAL";
        eyebrowView.setText(modeLbl + " \u00b7 SPOTIFY");
        titleView.setText(snap.title);
        artistView.setText(snap.artist);
        albumView.setText(snap.album);
        albumView.setVisibility(TextUtils.isEmpty(snap.album) ? View.GONE : View.VISIBLE);
        durationView.setText(MediaBridgeService.Logic.formatTimeMs(snap.durationMs));

        if (snap.isPlaying()) startVinyl();
        else pauseVinyl();

        String artKey = snap.trackKey() + "|" + snap.artUri + "|" + (snap.artBitmap != null ? snap.artBitmap.hashCode() : 0);
        if (!artKey.equals(loadedArtKey)) {
            loadedArtKey = artKey;
            bindArtwork(snap);
        }

        String tk = snap.trackKey();
        if (!tk.equals(loadedTrackKey)) {
            loadedTrackKey = tk;
            lyrics = null;
            activeLineIdx = -2;
            showLyricsLoading();
            final int gen = ++fetchGen;
            LyricsClient.fetchAsync(getContext(), snap.artist, snap.title, snap.album, snap.durationMs, res -> {
                if (!open || gen != fetchGen) return;
                lyrics = res;
                renderLyrics(res);
                updatePlaybackProgressAndLyrics();
            });
        } else {
            updatePlaybackProgressAndLyrics();
        }
    }

    boolean handleKeyEvent(KeyEvent e) {
        if (!open) return false;
        int k = e.getKeyCode();
        if (k == KeyEvent.KEYCODE_VOLUME_UP || k == KeyEvent.KEYCODE_VOLUME_DOWN || k == KeyEvent.KEYCODE_VOLUME_MUTE) {
            return false;
        }
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (k == KeyEvent.KEYCODE_DPAD_CENTER || k == KeyEvent.KEYCODE_ENTER || k == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                MediaBridgeService.togglePlayPause();
                pulseCover();
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_LEFT || k == KeyEvent.KEYCODE_MEDIA_PREVIOUS) {
                MediaBridgeService.skipPrevious();
                nudgeCover(-1);
                return true;
            }
            if (k == KeyEvent.KEYCODE_DPAD_RIGHT || k == KeyEvent.KEYCODE_MEDIA_NEXT) {
                MediaBridgeService.skipNext();
                nudgeCover(1);
                return true;
            }
            // Back / Down / Home / any other key exits cleanly
            hide(true);
            if (onExit != null) onExit.onExit();
            return true;
        }
        return true;
    }

    private void pulseCover() {
        coverFrame.animate().cancel();
        coverFrame.animate().scaleX(0.95f).scaleY(0.95f).setDuration(90).withEndAction(() ->
                coverFrame.animate().scaleX(1f).scaleY(1f).setDuration(140).start()).start();
    }

    private void nudgeCover(int dir) {
        coverFrame.animate().cancel();
        coverFrame.animate().translationX(V.dpf(dir * 12)).setDuration(100).withEndAction(() ->
                coverFrame.animate().translationX(0f).setDuration(160).start()).start();
    }

    private void startVinyl() {
        if (!vinylSpin.isStarted()) vinylSpin.start();
        else if (vinylSpin.isPaused()) vinylSpin.resume();
    }

    private void pauseVinyl() {
        if (vinylSpin.isRunning()) vinylSpin.pause();
    }

    private void stopVinyl() {
        vinylSpin.cancel();
        vinylView.setRotation(0f);
    }

    private void bindArtwork(final MediaBridgeService.Snapshot snap) {
        final int gen = ++artGen;
        if (snap.artBitmap != null && !snap.artBitmap.isRecycled()) {
            applyCoverBitmap(snap.artBitmap, gen);
        } else if (!TextUtils.isEmpty(snap.artUri)) {
            Img.load(getContext(), snap.artUri, V.dp(240), bm -> {
                if (open && gen == artGen && bm != null) applyCoverBitmap(bm, gen);
            });
        } else {
            coverIv.setImageDrawable(null);
            coverFallbackGlyph.setVisibility(View.VISIBLE);
            bgIv.setImageDrawable(null);
            applyAccent(0xFF8AB4F8, 0xFF141B2D);
        }
    }

    private void applyCoverBitmap(final Bitmap bm, final int gen) {
        coverIv.setImageBitmap(bm);
        coverFallbackGlyph.setVisibility(View.GONE);
        U.BLUR.execute(() -> {
            final Integer extracted = ArtColor.extract(bm);
            final Bitmap blurred = makeBlurredBackdrop(bm);
            U.MAIN.post(() -> {
                if (!open || gen != artGen) {
                    if (blurred != null && !blurred.isRecycled()) blurred.recycle();
                    return;
                }
                Bitmap prev = blurredBg;
                blurredBg = blurred;
                if (blurred != null) {
                    bgIv.setImageBitmap(blurred);
                } else {
                    bgIv.setImageDrawable(null);
                }
                if (prev != null && prev != blurred && !prev.isRecycled()) prev.recycle();
                int acc = extracted != null ? ArtColor.asAccent(extracted) : 0xFF8AB4F8;
                int glow = extracted != null ? ArtColor.asGlow(extracted) : 0xFF141B2D;
                applyAccent(acc, glow);
            });
        });
    }

    private void applyAccent(int acc, int glow) {
        accentColor = acc;
        eyebrowView.setTextColor(acc);
        progressFill.setBackground(V.shape(acc, 2f, 0));
        vinylView.setLabelColor(acc);
        applyTintScrim(glow);
    }

    private void applyTintScrim(int glow) {
        int top = Color.argb(214, Color.red(glow) / 3, Color.green(glow) / 3, Color.blue(glow) / 3);
        int mid = Color.argb(226, 7, 9, 15);
        int bot = Color.argb(242, 5, 7, 12);
        tintScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {top, mid, bot}));
    }

    private void setLayoutCentered(boolean centered) {
        rightPane.setVisibility(centered ? View.GONE : View.VISIBLE);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) leftPane.getLayoutParams();
        if (centered) {
            lp.width = V.dp(460);
            lp.weight = 0f;
            lp.rightMargin = 0;
            leftPane.setGravity(Gravity.CENTER);
            eyebrowView.setGravity(Gravity.CENTER);
            titleView.setGravity(Gravity.CENTER);
            artistView.setGravity(Gravity.CENTER);
            albumView.setGravity(Gravity.CENTER);
            hintView.setGravity(Gravity.CENTER);
        } else {
            lp.width = 0;
            lp.weight = 0.43f;
            lp.rightMargin = V.dp(36);
            leftPane.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            eyebrowView.setGravity(Gravity.START);
            titleView.setGravity(Gravity.START);
            artistView.setGravity(Gravity.START);
            albumView.setGravity(Gravity.START);
            hintView.setGravity(Gravity.START);
        }
        leftPane.setLayoutParams(lp);
    }

    private void showLyricsLoading() {
        setLayoutCentered(false);
        lineViews.clear();
        lyricsCol.removeAllViews();
        lyricsScroll.scrollTo(0, 0);
        statusNote.setText("Finding synced lyrics\u2026");
        statusNote.setVisibility(View.VISIBLE);
    }

    private void renderLyrics(LyricsClient.Result res) {
        lineViews.clear();
        lyricsCol.removeAllViews();
        lyricsScroll.scrollTo(0, 0);
        activeLineIdx = -2;

        if (res == null || res.instrumental || (!res.hasSynced() && !res.hasPlain())) {
            statusNote.setVisibility(View.GONE);
            setLayoutCentered(true);
            if (snapshot != null) {
                String lbl = (res != null && res.instrumental) ? "INSTRUMENTAL"
                        : (snapshot.isPlaying() ? "NOW PLAYING" : "PAUSED");
                eyebrowView.setText(lbl + " \u00b7 SPOTIFY");
            }
            return;
        }

        statusNote.setVisibility(View.GONE);
        setLayoutCentered(false);

        if (res.hasSynced()) {
            lyricsCol.setPadding(V.dp(8), V.dp(170), V.dp(12), V.dp(220));
            Context c = getContext();
            for (int i = 0; i < res.synced.size(); i++) {
                TextView tv = V.text(c, res.synced.get(i).text, 17f, 600, U.alpha(V.TEXT, 0.36f));
                tv.setLineSpacing(V.dpf(4f), 1f);
                tv.setShadowLayer(V.dpf(8), 0, V.dpf(1.5f), 0x80000000);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
                lp.topMargin = i == 0 ? 0 : V.dp(15);
                lyricsCol.addView(tv, lp);
                lineViews.add(tv);
            }
        } else if (res.hasPlain()) {
            plainBadge.setVisibility(View.VISIBLE);
            plainBody.setVisibility(View.VISIBLE);
            plainBody.setText(res.plain);
            lyricsCol.setPadding(V.dp(8), V.dp(24), V.dp(12), V.dp(60));
            if (plainBadge.getParent() instanceof LinearLayout) ((LinearLayout) plainBadge.getParent()).removeView(plainBadge);
            if (plainBody.getParent() instanceof LinearLayout) ((LinearLayout) plainBody.getParent()).removeView(plainBody);
            lyricsCol.addView(plainBadge, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
            bp.topMargin = V.dp(12);
            lyricsCol.addView(plainBody, bp);
        }
    }

    private void updatePlaybackProgressAndLyrics() {
        MediaBridgeService.Snapshot snap = snapshot;
        if (snap == null || !open) return;
        long posMs = snap.currentPositionMs();
        long durMs = snap.durationMs;
        elapsedView.setText(MediaBridgeService.Logic.formatTimeMs(posMs));
        if (durMs > 0L) {
            durationView.setText(MediaBridgeService.Logic.formatTimeMs(durMs));
            float frac = Math.max(0f, Math.min(1f, posMs / (float) durMs));
            progressFill.setScaleX(frac);
        } else {
            progressFill.setScaleX(0f);
        }

        LyricsClient.Result res = lyrics;
        if (res != null && res.hasSynced() && !lineViews.isEmpty()) {
            int idx = LyricsClient.Logic.findActiveLineIndex(res.synced, posMs);
            if (idx != activeLineIdx) {
                activeLineIdx = idx;
                highlightActiveLine(idx);
            }
        } else if (res != null && res.hasPlain() && durMs > 0L) {
            int maxScroll = Math.max(0, lyricsCol.getHeight() - lyricsScroll.getHeight());
            if (maxScroll > 0) {
                float frac = Math.max(0f, Math.min(1f, posMs / (float) durMs));
                lyricsScroll.smoothScrollTo(0, Math.round(maxScroll * frac));
            }
        }
    }

    private void highlightActiveLine(int idx) {
        for (int i = 0; i < lineViews.size(); i++) {
            TextView tv = lineViews.get(i);
            boolean active = i == idx;
            float a;
            if (active) {
                a = 1.0f;
            } else if (idx < 0) {
                a = i <= 2 ? 0.44f : 0.22f;
            } else {
                int dist = Math.abs(i - idx);
                boolean passed = i < idx;
                if (dist == 1) a = passed ? 0.34f : 0.50f;
                else if (dist == 2) a = passed ? 0.22f : 0.34f;
                else if (dist == 3) a = 0.20f;
                else a = 0.12f;
            }
            tv.setTextColor(active ? V.TEXT : U.alpha(V.TEXT, a));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, V.dpf(active ? 20.5f : 16.5f));
            tv.setTypeface(V.font(getContext(), active ? 700 : 500));
        }
        if (idx >= 0 && idx < lineViews.size()) {
            final TextView cur = lineViews.get(idx);
            lyricsScroll.post(() -> {
                if (!open) return;
                int target = cur.getTop() - Math.round(lyricsScroll.getHeight() * 0.36f) + cur.getHeight() / 2;
                lyricsScroll.smoothScrollTo(0, Math.max(0, target));
            });
        }
    }

    /** Fast lightweight box blur on a 160x160 copy (~100 KB Native Heap). */
    private static Bitmap makeBlurredBackdrop(Bitmap src) {
        if (src == null || src.isRecycled()) return null;
        try {
            Bitmap small = Bitmap.createScaledBitmap(src, BLUR_SIZE, BLUR_SIZE, true);
            int w = small.getWidth(), h = small.getHeight();
            int[] px = new int[w * h];
            int[] tmp = new int[w * h];
            small.getPixels(px, 0, w, 0, 0, w, h);
            if (small != src) small.recycle();
            boxBlurH(px, tmp, w, h, BLUR_RADIUS);
            boxBlurV(tmp, px, w, h, BLUR_RADIUS);
            boxBlurH(px, tmp, w, h, BLUR_RADIUS);
            boxBlurV(tmp, px, w, h, BLUR_RADIUS);
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            out.setPixels(px, 0, w, 0, 0, w, h);
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void boxBlurH(int[] src, int[] dst, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int y = 0; y < h; y++) {
            int row = y * w;
            int sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int c = src[row + Math.max(0, Math.min(w - 1, i))];
                sr += (c >> 16) & 0xFF;
                sg += (c >> 8) & 0xFF;
                sb += c & 0xFF;
            }
            for (int x = 0; x < w; x++) {
                dst[row + x] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int outC = src[row + Math.max(0, x - r)];
                int inC = src[row + Math.min(w - 1, x + r + 1)];
                sr += ((inC >> 16) & 0xFF) - ((outC >> 16) & 0xFF);
                sg += ((inC >> 8) & 0xFF) - ((outC >> 8) & 0xFF);
                sb += (inC & 0xFF) - (outC & 0xFF);
            }
        }
    }

    private static void boxBlurV(int[] src, int[] dst, int w, int h, int r) {
        int div = r * 2 + 1;
        for (int x = 0; x < w; x++) {
            int sr = 0, sg = 0, sb = 0;
            for (int i = -r; i <= r; i++) {
                int c = src[Math.max(0, Math.min(h - 1, i)) * w + x];
                sr += (c >> 16) & 0xFF;
                sg += (c >> 8) & 0xFF;
                sb += c & 0xFF;
            }
            for (int y = 0; y < h; y++) {
                dst[y * w + x] = 0xFF000000 | ((sr / div) << 16) | ((sg / div) << 8) | (sb / div);
                int outC = src[Math.max(0, y - r) * w + x];
                int inC = src[Math.min(h - 1, y + r + 1) * w + x];
                sr += ((inC >> 16) & 0xFF) - ((outC >> 16) & 0xFF);
                sg += ((inC >> 8) & 0xFF) - ((outC >> 8) & 0xFF);
                sb += (inC & 0xFF) - (outC & 0xFF);
            }
        }
    }

    /** Zero-bitmap vector vinyl disc peeking behind the album sleeve. */
    private static final class VinylDiscView extends View {
        private final Paint discPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint groovePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint holePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF sheenRect = new RectF();

        VinylDiscView(Context c) {
            super(c);
            discPaint.setColor(0xFF0D0F14);
            groovePaint.setStyle(Paint.Style.STROKE);
            groovePaint.setStrokeWidth(Math.max(1f, V.dpf(0.75f)));
            groovePaint.setColor(0x18FFFFFF);
            sheenPaint.setStyle(Paint.Style.STROKE);
            sheenPaint.setStrokeWidth(V.dpf(18f));
            sheenPaint.setColor(0x10FFFFFF);
            labelPaint.setColor(0xFF8AB4F8);
            holePaint.setColor(0xFF06080E);
        }

        void setLabelColor(int c) {
            labelPaint.setColor(c);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float r = Math.min(cx, cy) - V.dpf(2);
            if (r <= 0f) return;
            canvas.drawCircle(cx, cy, r, discPaint);
            for (float f = 0.46f; f <= 0.94f; f += 0.08f) {
                canvas.drawCircle(cx, cy, r * f, groovePaint);
            }
            float sr = r * 0.72f;
            sheenRect.set(cx - sr, cy - sr, cx + sr, cy + sr);
            canvas.drawArc(sheenRect, -55f, 45f, false, sheenPaint);
            canvas.drawArc(sheenRect, 125f, 45f, false, sheenPaint);
            canvas.drawCircle(cx, cy, r * 0.30f, labelPaint);
            canvas.drawCircle(cx, cy, r * 0.06f, holePaint);
        }
    }
}
