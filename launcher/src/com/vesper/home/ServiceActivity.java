package com.vesper.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * One streaming service (e.g. Netflix, Apple TV+, Disney+) as it appears in Nuvio — upgraded to
 * v4.0 full-bleed cinema backdrops, Shade vignette, official TMDB logos, concentric outer focus
 * rings, and the native Liquid Glass Details Sheet on click.
 */
public class ServiceActivity extends Activity {
    private static final float EDGE = 48, TOP_H = 264;

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (U.isNetflixButton(e)) return true;
        return super.dispatchKeyEvent(e);
    }

    private Streaming.Service svc;
    private XperienceClient.Folder xpFolder;
    private FrameLayout root;
    private HeroWall wall;
    private Shade shade;
    private LinearLayout info, grid;
    private ImageView titleLogo;
    private TextView kicker, titleText, meta, status;
    private ScrollView scroll;
    private DetailsSheet details;
    private GlassMenu glassMenu;
    private View lastFocusedCard;
    private List<Nuvio.Item> items = new ArrayList<>();
    private List<Streaming.Row> rows = new ArrayList<>();
    private int shown = -1, pending = -1;
    private final Runnable showPending = () -> { if (pending >= 0) show(pending); };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        U.init(this);
        V.init(this);
        String xpFolderId = getIntent().getStringExtra("xperience_folder");
        if (!TextUtils.isEmpty(xpFolderId)) {
            xpFolder = XperienceClient.findFolder(this, xpFolderId);
        }
        svc = xpFolder == null ? Streaming.find(getIntent().getStringExtra("service")) : null;
        final String displayName = xpFolder != null ? xpFolder.title : svc.name;
        final String coverUrl = xpFolder != null ? xpFolder.coverUrl : svc.cover;
        final String heroUrl = xpFolder != null ? xpFolder.heroBackdropUrl : svc.hero;
        final String logoUrl = xpFolder != null ? xpFolder.titleLogoUrl : svc.logo;
        final int coverColor = xpFolder != null ? 0xFF1A2030 : svc.color;

        root = new FrameLayout(this);
        root.setBackgroundColor(V.BG);
        getWindow().setBackgroundDrawable(null);

        // Full-bleed cinema backdrop + lockstep ambient Shade vignette (matches HomeActivity)
        wall = new HeroWall(this);
        wall.setDriftMs(26000);
        wall.setTone(V.eveningNow(this) ? 1f : 0f);
        root.addView(wall, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        shade = new Shade(this);
        root.addView(shade, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        shade.set(V.BG, null);

        // Soft bottom shelf scrim so poster rows always pop cleanly over bright artwork
        View shelfScrim = new View(this);
        shelfScrim.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[] {0xF206080E, 0xCC06080E, 0x5506080E, 0x0006080E}));
        root.addView(shelfScrim, U.flp(U.MATCH, V.dp(280), Gravity.BOTTOM));

        // Top-left: compact ultra-clear Liquid Glass service pill
        LinearLayout badge = U.row(this);
        badge.setGravity(Gravity.CENTER_VERTICAL);
        badge.setPadding(V.dp(8), V.dp(4), V.dp(12), V.dp(4));
        GradientDrawable badgeBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0x1CFFFFFF, 0x0CFFFFFF});
        badgeBg.setCornerRadius(V.dpf(15));
        badgeBg.setStroke(Math.max(1, V.dp(0.9f)), 0x3AFFFFFF);
        badge.setBackground(badgeBg);

        final ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(V.shape(coverColor, 6, 0));
        cover.setClipToOutline(true);
        badge.addView(cover, new LinearLayout.LayoutParams(V.dp(34), V.dp(20)));
        if (!TextUtils.isEmpty(coverUrl)) Img.load(this, coverUrl, V.dp(46), bm -> { if (bm != null) cover.setImageBitmap(bm); });

        TextView svcName = V.text(this, displayName, 11.5f, 700, V.TEXT);
        svcName.setShadowLayer(V.dpf(4), 0, V.dpf(1), 0x80000000);
        badge.addView(svcName, lpm(U.WRAP, U.WRAP, 9, 0, 0, 0));

        View sep = new View(this);
        sep.setBackgroundColor(0x3DFFFFFF);
        badge.addView(sep, lpm(Math.max(1, V.dp(1)), V.dp(11), 9, 0, 9, 0));

        final TextView badgeSub = V.caps(this, "On " + U.playerLabel(this, U.playerPkg(this)), 8, U.alpha(V.TEXT, 0.72f));
        badge.addView(badgeSub);

        FrameLayout.LayoutParams bp = U.flp(U.WRAP, V.dp(28), Gravity.TOP | Gravity.START);
        bp.leftMargin = V.dp(EDGE);
        bp.topMargin = V.dp(26);
        root.addView(badge, bp);

        // Pure Cinema Hero block (official TMDB logo / 2-line title + meta — full synopsis in Details)
        info = U.col(this);
        kicker = V.caps(this, "", 9, V.accent());
        kicker.setShadowLayer(V.dpf(8), 0, V.dpf(1.5f), 0xB3000000);
        info.addView(kicker);

        titleLogo = V.image(this, ImageView.ScaleType.FIT_START);
        titleLogo.setAdjustViewBounds(true);
        titleLogo.setMaxHeight(V.dp(80));
        titleLogo.setMaxWidth(V.dp(400));
        titleLogo.setVisibility(View.GONE);
        info.addView(titleLogo, lpm(U.WRAP, U.WRAP, 0, 7, 0, 0));

        titleText = V.text(this, "", 38, 800, V.TEXT);
        titleText.setLetterSpacing(-0.025f);
        titleText.setMaxLines(2);
        titleText.setEllipsize(TextUtils.TruncateAt.END);
        titleText.setLineSpacing(0, 0.94f);
        titleText.setMaxWidth(V.dp(500));
        titleText.setShadowLayer(V.dpf(12), 0, V.dpf(2.5f), 0xBF000000);
        info.addView(titleText, lpm(U.WRAP, U.WRAP, 0, 6, 0, 0));

        meta = V.text(this, "", 12.5f, 500, U.alpha(V.TEXT, 0.86f));
        meta.setShadowLayer(V.dpf(8), 0, V.dpf(1.5f), 0xB3000000);
        info.addView(meta, lpm(U.WRAP, U.WRAP, 0, 8, 0, 0));

        FrameLayout.LayoutParams ip = U.flp(U.WRAP, V.dp(TOP_H - 72), Gravity.TOP | Gravity.START);
        ip.leftMargin = V.dp(EDGE);
        ip.topMargin = V.dp(62);
        info.setGravity(Gravity.BOTTOM);
        root.addView(info, ip);

        // Rows: their own fixed area below the spotlight
        scroll = new AnchoredScroll(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(false);
        grid = U.col(this);
        grid.setPadding(0, V.dp(6), 0, V.dp(160));
        scroll.addView(grid, new FrameLayout.LayoutParams(U.MATCH, U.WRAP));
        FrameLayout.LayoutParams sp = U.flp(U.MATCH, U.MATCH, Gravity.TOP);
        sp.topMargin = V.dp(TOP_H);
        root.addView(scroll, sp);

        status = V.dim(V.text(this, "Loading " + displayName + "\u2026", 11, 500, V.TEXT), 0.7f);
        FrameLayout.LayoutParams stp = U.flp(U.WRAP, U.WRAP, Gravity.TOP | Gravity.START);
        stp.leftMargin = V.dp(EDGE);
        stp.topMargin = V.dp(TOP_H + 20);
        root.addView(status, stp);

        details = new DetailsSheet(this, root, false, () -> {
            if (lastFocusedCard != null) lastFocusedCard.post(lastFocusedCard::requestFocus);
        });
        glassMenu = new GlassMenu(this, root);

        setContentView(root);
        V.unclipAll(grid);

        // Start on the service's or Xperience folder's own backdrop and logo
        kicker.setText(xpFolder != null ? "Xperience Collection" : "Streaming on Nuvio");
        titleText.setText(displayName);
        if (!TextUtils.isEmpty(heroUrl)) Img.load(this, heroUrl, HomeActivity.WALL_W, bm -> { if (bm != null && shown < 0) showBack(bm); });
        if (!TextUtils.isEmpty(logoUrl)) Img.load(this, logoUrl, V.dp(340), bm -> {
            if (bm != null && shown < 0) { titleLogo.setImageBitmap(bm); titleLogo.setVisibility(View.VISIBLE); titleText.setVisibility(View.GONE); }
        });
        if (xpFolder != null) {
            final Context app = getApplicationContext();
            U.IO.execute(() -> {
                final List<Streaming.Row> rs = XperienceClient.loadFolderRows(app, xpFolder);
                U.MAIN.post(() -> {
                    if (isDestroyed()) return;
                    List<Nuvio.Item> list = new ArrayList<>();
                    for (Streaming.Row r : rs) list.addAll(r.items);
                    items = list;
                    rows = rs;
                    if (list.isEmpty()) {
                        status.setText(TextUtils.isEmpty(XperienceClient.baseUrl(this))
                                ? "Add your Xperience URL in Phone setup (QR) to load " + displayName + "."
                                : "Couldn't load " + displayName + " right now.");
                        return;
                    }
                    status.setVisibility(View.GONE);
                    buildGrid();
                });
            });
        } else {
            Streaming.load(this, svc.key, rs -> {
                List<Nuvio.Item> list = new ArrayList<>();
                for (Streaming.Row r : rs) list.addAll(r.items);
                items = list;
                rows = rs;
                if (list.isEmpty()) {
                    status.setText("Couldn't load " + svc.name + " right now. Check the internet connection.");
                    return;
                }
                status.setVisibility(View.GONE);
                String fb = Streaming.fallbackRegion(svc.key);
                String noKey = Streaming.regionNeedsKey(this);
                if (!TextUtils.isEmpty(fb)) badgeSub.setText(fb + " catalog");
                else if (noKey != null) badgeSub.setText("TMDB key needed for " + noKey);
                buildGrid();
            });
        }
    }

    @Override public void onBackPressed() {
        if (glassMenu != null && glassMenu.handleBack()) return;
        if (details != null && details.handleBack()) return;
        super.onBackPressed();
    }

    @Override protected void onStop() {
        super.onStop();
        if (wall != null) wall.pause();
    }

    @Override protected void onStart() {
        super.onStart();
        if (wall != null) {
            wall.setTone(V.eveningNow(this) ? 1f : 0f);
            wall.resume();
        }
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            Img.clear();
            if (wall != null) wall.releaseBitmaps();
            if (details != null) details.releaseBitmaps();
        }
    }

    @Override protected void onDestroy() {
        U.MAIN.removeCallbacks(showPending);
        if (titleLogo != null) titleLogo.setImageDrawable(null);
        if (wall != null) wall.releaseBitmaps();
        if (details != null) {
            details.dismiss();
            details.releaseBitmaps();
        }
        if (grid != null) {
            clearImageViews(grid);
            grid.removeAllViews();
        }
        if (isFinishing()) Img.clear();
        super.onDestroy();
    }

    private static void clearImageViews(View v) {
        if (v instanceof ImageView) {
            ((ImageView) v).setImageDrawable(null);
        } else if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) clearImageViews(vg.getChildAt(i));
        }
    }

    private LinearLayout.LayoutParams lpm(int w, int h, float l, float t, float r, float b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(V.dp(l), V.dp(t), V.dp(r), V.dp(b));
        return p;
    }

    // ------------------------------------------------------------------ rows

    private void buildGrid() {
        grid.removeAllViews();
        View f = null;
        int base = 0;
        for (Streaming.Row r : rows) {
            List<Integer> idx = new ArrayList<>();
            for (int k = 0; k < r.items.size(); k++) idx.add(base + k);
            base += r.items.size();
            View first = section(r.title, idx);
            if (f == null) f = first;
        }
        V.unclip(grid);
        if (f != null) { final View ff = f; ff.post(ff::requestFocus); }
    }

    private View section(String title, List<Integer> idx) {
        if (idx.isEmpty()) return null;
        TextView h = V.text(this, title, 12, 700, V.TEXT);
        h.setShadowLayer(V.dpf(8), 0, V.dpf(1.5f), 0xB3000000);
        LinearLayout.LayoutParams hp = lpm(U.WRAP, U.WRAP, 0, grid.getChildCount() == 0 ? 0 : 12, 0, 0);
        hp.leftMargin = V.dp(EDGE);
        grid.addView(h, hp);

        HorizontalScrollView hs = new HomeActivity.AnchoredRow(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setHorizontalFadingEdgeEnabled(true);
        hs.setFadingEdgeLength(V.dp(24));
        hs.setFocusable(false);
        hs.setClipToPadding(false);
        LinearLayout row = U.row(this);
        row.setPadding(V.dp(EDGE), V.dp(14), V.dp(EDGE), V.dp(14));
        row.setClipChildren(false);
        row.setClipToPadding(false);
        hs.addView(row);
        grid.addView(hs, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        final int lblMode = U.prefs(this).getInt(U.P_POSTER_LABELS, 1);
        int ph = V.dp(130), pw = Math.round(ph * 2f / 3f), pad = V.dp(3);
        View first = null, last = null;
        for (int k = 0; k < idx.size(); k++) {
            final int i = idx.get(k);
            final Nuvio.Item it = items.get(i);
            final LinearLayout captionBox = lblMode == 0 ? null : buildPosterCaption(it, pw + pad * 2, lblMode);
            final View card = posterCard(it, pw, ph, captionBox, lblMode, () -> {
                pending = i;
                U.MAIN.removeCallbacks(showPending);
                U.MAIN.postDelayed(showPending, 180);
            });
            card.setOnClickListener(v -> {
                lastFocusedCard = card;
                details.show(it);
            });
            card.setOnLongClickListener(v -> {
                lastFocusedCard = card;
                final boolean traktOn = TraktClient.isConnected(this);
                final boolean saved = traktOn ? TraktClient.isInCachedWatchlist(this, it) : Watchlist.contains(this, it);
                final List<String> players = U.installedPlayerPkgs(this);
                final String openLbl = "Open in " + U.playerLabel(this, U.playerPkg(this));
                final boolean multi = players.size() > 1;
                final List<String> opts = new ArrayList<>();
                final List<Runnable> acts = new ArrayList<>();
                opts.add("Details");
                acts.add(() -> details.show(it));
                opts.add(openLbl);
                acts.add(() -> Streaming.open(this, it));
                if (multi) {
                    opts.add("Open with\u2026");
                    acts.add(() -> {
                        String[] pLabels = new String[players.size()];
                        for (int pi = 0; pi < players.size(); pi++) pLabels[pi] = U.playerLabel(this, players.get(pi));
                        glassMenu.show("Open with\u2026", pLabels, pi -> Streaming.openIn(this, it, players.get(pi)));
                    });
                }
                opts.add(saved ? "Remove from Watchlist" : "+ Add to Watchlist");
                acts.add(() -> {
                    if (!traktOn) {
                        Watchlist.toggle(this, it);
                        return;
                    }
                    final boolean nextIn = !saved;
                    TraktClient.updateCachedWatchlist(this, it, nextIn);
                    TraktClient.WriteCb cb = (ok, code) -> {
                        if (!ok) {
                            TraktClient.updateCachedWatchlist(this, it, saved);
                            android.widget.Toast.makeText(this, "Couldn't update Trakt Watchlist", android.widget.Toast.LENGTH_SHORT).show();
                        } else {
                            android.widget.Toast.makeText(this, nextIn ? "Added to Trakt Watchlist" : "Removed from Trakt Watchlist",
                                    android.widget.Toast.LENGTH_SHORT).show();
                        }
                    };
                    if (nextIn) TraktClient.addToWatchlist(this, it, cb);
                    else TraktClient.removeFromWatchlist(this, it, cb);
                });
                if (traktOn && !"series".equalsIgnoreCase(it.type) && !"tv".equalsIgnoreCase(it.type)) {
                    opts.add("Mark watched");
                    acts.add(() -> TraktClient.markMovieWatched(this, it, (ok, code) ->
                            android.widget.Toast.makeText(this, ok ? "Marked watched on Trakt" : "Couldn't mark watched on Trakt",
                                    android.widget.Toast.LENGTH_SHORT).show()));
                }
                glassMenu.show(it.title, opts.toArray(new String[0]), which -> acts.get(which).run());
                return true;
            });
            if (captionBox == null) {
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(pw + pad * 2, ph + pad * 2);
                cp.rightMargin = k == idx.size() - 1 ? 0 : V.dp(7);
                row.addView(card, cp);
            } else {
                LinearLayout col = U.col(this);
                col.setClipChildren(false);
                col.setClipToPadding(false);
                col.addView(card, new LinearLayout.LayoutParams(pw + pad * 2, ph + pad * 2));
                col.addView(captionBox, lpm(pw + pad * 2, U.WRAP, 0, 4, 0, 0));
                LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(U.WRAP, U.WRAP);
                cp.rightMargin = k == idx.size() - 1 ? 0 : V.dp(7);
                row.addView(col, cp);
            }
            if (first == null) first = card;
            last = card;
        }
        if (first != null) {
            first.setId(View.generateViewId());
            first.setNextFocusLeftId(first.getId());
        }
        if (last != null) {
            if (last != first) last.setId(View.generateViewId());
            last.setNextFocusRightId(last.getId());
        }
        return first;
    }

    private LinearLayout buildPosterCaption(Nuvio.Item it, int widthPx, int lblMode) {
        LinearLayout cap = U.col(this);
        cap.setPadding(V.dp(3), 0, V.dp(3), 0);
        cap.setAlpha(lblMode == 2 ? 0.88f : 0f);
        TextView title = V.text(this, it.title == null ? "" : it.title, 10, 600, V.TEXT);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setShadowLayer(V.dpf(6), 0, V.dpf(1), 0xCC000000);
        cap.addView(title, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        if (!TextUtils.isEmpty(it.year)) {
            TextView yr = V.text(this, it.year, 8.5f, 400, U.alpha(V.TEXT, 0.65f));
            yr.setSingleLine(true);
            yr.setShadowLayer(V.dpf(5), 0, V.dpf(1), 0xCC000000);
            cap.addView(yr, lpm(U.MATCH, U.WRAP, 0, 1, 0, 0));
        }
        return cap;
    }

    /** Tall poster card with concentric outer white focus ring (zero clipping). */
    private View posterCard(Nuvio.Item it, int w, int h, final View captionBox, final int lblMode, Runnable onFocus) {
        final FrameLayout wrap = new FrameLayout(this);
        wrap.setFocusable(true);
        wrap.setFocusableInTouchMode(true);
        wrap.setClipChildren(false);
        wrap.setClipToPadding(false);

        final FrameLayout card = new FrameLayout(this);
        card.setBackground(V.shape(0xFF161922, 10, 0));
        V.round(card, 10);
        final ImageView iv = new ImageView(this);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        card.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        final TextView t = V.text(this, it.title, 10, 600, U.alpha(V.TEXT, 0.85f));
        t.setGravity(Gravity.CENTER);
        t.setMaxLines(3);
        card.addView(t, U.flp(U.MATCH, U.WRAP, Gravity.CENTER, 6, 0, 6, 0));
        String art = it.posterTall != null ? it.posterTall : it.cardArt();
        Img.load(this, art, w, b -> { if (b != null) { iv.setImageBitmap(b); t.setVisibility(View.GONE); } });
        wrap.addView(card, new FrameLayout.LayoutParams(w, h, Gravity.CENTER));

        final View ring = new View(this);
        GradientDrawable rg = V.shape(0, 13, 0);
        rg.setStroke(V.dp(1.5f), V.FOCUS);
        ring.setBackground(rg);
        ring.setAlpha(0f);
        wrap.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        wrap.setContentDescription(it.title);
        wrap.setOnFocusChangeListener((v, has) -> {
            v.animate().scaleX(has ? 1.07f : 1f).scaleY(has ? 1.07f : 1f).setDuration(V.FOCUS_MS)
                    .setInterpolator(new DecelerateInterpolator()).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(V.FOCUS_MS).start();
            if (captionBox != null) {
                float targetAlpha = has ? 1f : (lblMode == 2 ? 0.84f : 0f);
                captionBox.animate().alpha(targetAlpha).setDuration(150).start();
            }
            if (has) onFocus.run();
        });
        return wrap;
    }

    // ------------------------------------------------------------------ spotlight

    private void show(final int i) {
        if (i < 0 || i >= items.size() || i == shown) return;
        shown = i;
        final Nuvio.Item it = items.get(i);
        kicker.setText("series".equals(it.type) ? "Series" : "Film");
        int tLen = it.title == null ? 0 : it.title.length();
        titleText.setTextSize(TypedValue.COMPLEX_UNIT_PX, V.dpf(tLen > 28 ? 30f : 38f));
        titleText.setText(it.title);
        titleText.setVisibility(View.VISIBLE);
        titleLogo.setVisibility(View.GONE);
        titleLogo.setImageDrawable(null);

        final Img.Cb logoCb = bm -> {
            if (shown != i || bm == null) return;
            titleLogo.setImageBitmap(bm);
            titleLogo.setVisibility(View.VISIBLE);
            titleText.setVisibility(View.GONE);
        };
        if (!TextUtils.isEmpty(it.logo)) {
            Img.load(this, it.logo, V.dp(380), logoCb);
        } else if (it.tmdbId > 0) {
            final Context app = getApplicationContext();
            U.IO.execute(() -> {
                String l = Streaming.tmdbLogo(app, it);
                if (l != null) U.MAIN.post(() -> { it.logo = l; Img.load(this, l, V.dp(380), logoCb); });
            });
        }
        // Prefetch next item's logo
        if (i + 1 < items.size()) {
            final Nuvio.Item nx = items.get(i + 1);
            if (TextUtils.isEmpty(nx.logo) && nx.tmdbId > 0) {
                final Context app = getApplicationContext();
                U.IO.execute(() -> {
                    String l = Streaming.tmdbLogo(app, nx);
                    if (l != null) nx.logo = l;
                });
            }
        }

        String m = it.meta();
        meta.setText(TextUtils.isEmpty(m) ? "" : m);
        U.gone(meta, TextUtils.isEmpty(m));
        info.setAlpha(0.35f);
        info.animate().alpha(1f).setDuration(240).setInterpolator(new DecelerateInterpolator()).withLayer().start();
        Img.load(this, Img.sized(it.art(), HomeActivity.tmdbWallSize()), HomeActivity.WALL_W, bm -> {
            if (shown == i && bm != null) showBack(bm);
        });
    }

    private void showBack(final Bitmap bm) {
        if (wall != null) {
            wall.show(bm);
            if (root.getBackground() != null) root.setBackground(null);
        }
        final Bitmap sample = bm;
        U.IO.execute(() -> {
            final Integer c = ArtColor.extract(sample);
            U.MAIN.post(() -> {
                if (shade != null) shade.set(V.BG, c != null ? ArtColor.asGlow(c) : null);
                if (kicker != null) kicker.setTextColor(c != null ? ArtColor.asAccent(c) : V.accent());
            });
        });
    }

    /** Vertical scroller that keeps the focused row's title at the top of the rows area. */
    static final class AnchoredScroll extends ScrollView {
        AnchoredScroll(Context c) { super(c); }
        @Override public boolean arrowScroll(int direction) {
            if ((direction == FOCUS_DOWN || direction == FOCUS_UP)
                    && android.view.FocusFinder.getInstance().findNextFocus(this, findFocus(), direction) == null) {
                return false;
            }
            return super.arrowScroll(direction);
        }
        @Override protected int computeScrollDeltaToGetChildRectOnScreen(Rect r) {
            if (getChildCount() == 0) return 0;
            int max = Math.max(0, getChildAt(0).getHeight() - getHeight());
            int target = Math.max(0, Math.min(max, r.top - V.dp(30)));
            return target - getScrollY();
        }
    }
}
