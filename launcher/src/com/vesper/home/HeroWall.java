package com.vesper.home;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** Full-screen artwork that slowly drifts (Ken Burns) and cross-fades cleanly without flashes. */
final class HeroWall extends FrameLayout implements Glass.Source {
    private final ImageView[] iv = new ImageView[2];
    private int front = -1;
    private int showGen;
    private Bitmap currentBitmap;
    private final View fallback;
    private long driftMs = 14000;

    HeroWall(Context c) {
        super(c);
        setBackgroundColor(Color.BLACK);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {0xFF06070C, 0xFF151A3A, 0xFF3A1D3F, 0xFF8A4A2A});
        fallback = new View(c);
        fallback.setBackground(g);
        addView(fallback, new LayoutParams(U.MATCH, U.MATCH));
        for (int i = 0; i < 2; i++) {
            iv[i] = new ImageView(c);
            iv[i].setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv[i].setAlpha(0f);
            iv[i].setPivotX(U.W / 2f);
            iv[i].setPivotY(U.H / 2f);
            addView(iv[i], new LayoutParams(U.MATCH, U.MATCH));
        }
    }

    void setDriftMs(long ms) { driftMs = ms; }

    private float tone;

    /** Evening tone, 0 = as shot, 1 = about 15% dimmer and warmer (red kept most, blue least). */
    void setTone(float t) {
        t = Math.max(0f, Math.min(1f, t));
        if (Math.abs(t - tone) < 0.002f && (t > 0f || tone == 0f)) return;
        tone = t;
        ColorMatrixColorFilter cf = t <= 0f ? null : new ColorMatrixColorFilter(new ColorMatrix(new float[] {
                1f - 0.12f * t, 0, 0, 0, 0,
                0, 1f - 0.16f * t, 0, 0, 0,
                0, 0, 1f - 0.26f * t, 0, 0,
                0, 0, 0, 1, 0}));
        for (ImageView v : iv) v.setColorFilter(cf);
        Glass.markDirty();
    }

    float tone() { return tone; }

    boolean hasImage() { return front >= 0; }

    void show(Bitmap b) { show(b, 0); }

    /** fadeMs 0 = the usual smooth cross-fade; ambient mode uses a slow one. */
    void show(Bitmap b, int fadeMs) {
        if (b == null || b == currentBitmap) return;
        currentBitmap = b;
        final int old = front;
        final int next = old < 0 ? 0 : 1 - old;
        final int fade = fadeMs > 0 ? fadeMs : old < 0 ? 500 : 700;
        final int gen = ++showGen;

        // Guarantee the outgoing layer stays 100% opaque underneath so rapid navigation never flashes
        // through to the background or fallback gradient.
        if (old >= 0) {
            final ImageView o = iv[old];
            o.animate().cancel();
            o.setAlpha(1f);
            if (fallback.getVisibility() != View.GONE) fallback.setVisibility(View.GONE);
        }

        final ImageView n = iv[next];
        n.animate().cancel();
        // Set alpha 0 BEFORE swapping bitmap and bringing to front so zero 1-frame flash can occur.
        n.setAlpha(0f);
        n.setScaleX(1f);
        n.setScaleY(1f);
        n.setTranslationX(0);
        n.setTranslationY(0);
        n.setImageBitmap(b);
        n.bringToFront();
        n.animate().alpha(1f).setDuration(fade).setInterpolator(new LinearInterpolator())
                .setUpdateListener(a -> Glass.markDirty()).start();
        Glass.markDirty();

        driftView = n;
        driftStart = System.currentTimeMillis() + 3000; // rest on the picture a moment first
        removeCallbacks(driftTick);
        postDelayed(driftTick, 3000);
        front = next;

        if (old >= 0) {
            final ImageView o = iv[old];
            postDelayed(() -> {
                if (gen == showGen && front != old) {
                    o.setAlpha(0f);
                    o.setImageDrawable(null); // let the old picture's memory go
                }
            }, fade + 60);
        } else {
            postDelayed(() -> {
                if (gen == showGen) fallback.setVisibility(View.GONE);
            }, fade + 60);
        }
    }

    private ImageView driftView;
    private long driftStart;
    private boolean paused;

    /** Slow pan-and-zoom, stepped every other screen refresh: each step is a fraction of a pixel, so 30 fps is plenty. */
    private final Runnable driftTick = new Runnable() {
        @Override public void run() {
            if (paused || driftView == null) return;
            long elapsed = System.currentTimeMillis() - driftStart;
            if (elapsed <= 0) {
                postDelayed(this, Math.min(250, -elapsed + 16));
                return;
            }
            long cycle = Math.max(4000, driftMs * 2);
            float t = (elapsed % cycle) / (float) cycle;
            float d = t < 0.5f ? t * 2f : 2f - t * 2f;            // 0 -> 1 -> 0
            d = d * d * (3f - 2f * d);                              // ease in/out
            float z = 1f + 0.08f * d;
            driftView.setScaleX(z);
            driftView.setScaleY(z);
            driftView.setTranslationX(-getWidth() * 0.035f * d);
            driftView.setTranslationY(-getHeight() * 0.012f * d);
            Glass.markDirty();
            postDelayed(this, 33);
        }
    };

    private long pausedAt;

    void pause() {
        if (!paused) pausedAt = System.currentTimeMillis();
        paused = true;
        removeCallbacks(driftTick);
    }

    void resume() {
        if (paused && pausedAt > 0) driftStart += System.currentTimeMillis() - pausedAt;
        pausedAt = 0;
        paused = false;
        removeCallbacks(driftTick);
        if (driftView != null) post(driftTick);
    }

    /** Drops full-screen backdrop bitmaps when backgrounded to keep background PSS low on 2 GB TV boxes. */
    void releaseBitmaps() {
        showGen++;
        pause();
        currentBitmap = null;
        driftView = null;
        front = -1;
        for (ImageView v : iv) {
            if (v == null) continue;
            v.animate().cancel();
            v.setAlpha(0f);
            v.setImageDrawable(null);
        }
        if (fallback != null) fallback.setVisibility(View.VISIBLE);
    }

    @Override
    public boolean capture(Bitmap dst, Canvas canvas) {
        if (getWidth() == 0) return false;
        canvas.drawColor(Color.BLACK);
        canvas.save();
        canvas.scale(dst.getWidth() / (float) getWidth(), dst.getHeight() / (float) getHeight());
        try {
            draw(canvas);
        } catch (Throwable t) {
            canvas.restore();
            return false;
        }
        canvas.restore();
        return true;
    }
}
