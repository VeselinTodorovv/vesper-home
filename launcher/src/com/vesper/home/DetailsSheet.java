package com.vesper.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.NumberFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Fully navigable Liquid Glass Cinema Explorer Overlay:
 * - Title View: logo/title, clickable Director/Creator pill, runtime/seasons, full synopsis, TMDB score,
 *   Play in Nuvio, Watch Trailer, clickable Top Cast avatars, and clickable More Like This posters.
 * - Person View: Actor/Director headshot, biography, and clickable Known-For Movies & Series filmography.
 * - Full Back history stack walks cleanly back step-by-step through everything you explored.
 */
final class DetailsSheet {
    private static final class NavNode {
        final Nuvio.Item item;       // non-null for title view
        final long personId;         // >0 for person view
        final String personName, personPhoto, personRole;

        NavNode(Nuvio.Item it) {
            this.item = it;
            this.personId = 0;
            this.personName = it == null ? "" : it.title;
            this.personPhoto = null;
            this.personRole = null;
        }

        NavNode(long id, String name, String photo, String role) {
            this.item = null;
            this.personId = id;
            this.personName = name == null ? "" : name;
            this.personPhoto = photo;
            this.personRole = role;
        }

        /** Tag of the poster or cast member that led onwards from this page; Back focuses it again. */
        String returnTag;
        /** Active filmography filter tab on a person page, preserved across Back navigation. */
        String savedFilter;

        boolean isPerson() { return item == null && personId > 0; }
        String label() { return item != null ? (item.title == null ? "" : item.title) : personName; }
    }

    private final Activity act;
    private final FrameLayout host;
    private final boolean useHomeBlur;
    private final Runnable onDismiss;
    private final FrameLayout overlay;
    private final FrameLayout card;
    private final ImageView cardArt;
    private final GlassMenu playerMenu;

    // Expandable full-text reader layer inside card (for long synopses & actor bios)
    private final LinearLayout textOverlay;
    private final TextView textOverlayTitle, textOverlayBody;
    private final LinearLayout textOverlayClose;
    private View textReturnFocus;
    private String fullSynopsis = "", fullBio = "";

    // Focus-trapping state for siblings behind modal
    private final List<ViewGroup> blockedSiblings = new ArrayList<>();
    private final List<Integer> savedFocusability = new ArrayList<>();

    // Title view widgets
    private final LinearLayout titlePage;
    private final TextView eyebrow, titleText, metaText, synopsis, scoreVal, scoreSub, closeBtnText, saveBtnText, playBtnText, watchedBtnText;
    private final LinearLayout creditPill, scoreBox, actionsRow, castRow, simRow, castCol, simCol;
    private final TextView creditPillText;
    private final ImageView logoView;
    private final LinearLayout playBtn, trailerBtn, saveBtn, watchedBtn, seasonBtn, closeBtn;

    // Person view widgets
    private final LinearLayout personPage;
    private final ImageView personPhoto;
    private final TextView personInit, personEyebrow, personName, personBio, personBackText;
    private final LinearLayout personBackBtn, personFilterRow, personCreditsRow;
    private final HorizontalScrollView personCreditsScroll;
    private final List<Nuvio.Item> personAllCredits = new ArrayList<>();
    private String personFilter = "all";

    private final Deque<NavNode> history = new ArrayDeque<>();
    private NavNode current;
    private String currentTrailer;
    private long currentCreditId;
    private String currentCreditName;
    private int loadToken;
    private boolean open;

    DetailsSheet(Activity a, FrameLayout host, Runnable onDismiss) {
        this(a, host, true, onDismiss);
    }

    DetailsSheet(Activity a, FrameLayout host, boolean useHomeBlur, Runnable onDismiss) {
        this.act = a;
        this.host = host;
        this.useHomeBlur = useHomeBlur;
        this.onDismiss = onDismiss;

        overlay = new FrameLayout(a);
        overlay.setBackgroundColor(0xC205070C);
        overlay.setClickable(true);
        overlay.setFocusable(false);
        overlay.setAlpha(0f);
        playerMenu = new GlassMenu(a, overlay);

        // Centered floating Liquid Glass card (408dp tall, balanced margins all around)
        card = new FrameLayout(a);
        card.setClipChildren(true);
        card.setClipToOutline(true);
        V.round(card, 22);
        GradientDrawable cardBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {0xE6141926, 0xE60B0E16});
        cardBg.setCornerRadius(V.dpf(22));
        card.setBackground(cardBg);

        cardArt = new ImageView(a);
        cardArt.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cardArt.setAlpha(0.24f);
        card.addView(cardArt, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        View veil = new View(a);
        veil.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0x700A0D14, 0xB80A0D14, 0xE0080A10}));
        card.addView(veil, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        View rim = new View(a);
        GradientDrawable rimBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0x1AFFFFFF, 0x00FFFFFF, 0x08FFFFFF});
        rimBg.setCornerRadius(V.dpf(22));
        rimBg.setStroke(Math.max(1, V.dp(1)), 0x45FFFFFF);
        rim.setBackground(rimBg);
        card.addView(rim, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        // ------------------------------------------------------------ TITLE VIEW
        titlePage = U.col(a);
        titlePage.setPadding(V.dp(28), V.dp(22), V.dp(28), V.dp(20));
        titlePage.setClipChildren(false);
        titlePage.setClipToPadding(false);

        LinearLayout top = U.row(a);
        top.setGravity(Gravity.TOP);
        top.setClipChildren(false);

        LinearLayout info = U.col(a);
        info.setClipChildren(false);

        // Eyebrow row: FILM / SERIES + clickable Director / Creator pill
        LinearLayout eyeRow = U.row(a);
        eyeRow.setGravity(Gravity.CENTER_VERTICAL);
        eyeRow.setClipChildren(false);
        eyebrow = V.caps(a, "", 9.5f, V.accent());
        eyebrow.setShadowLayer(V.dpf(6), 0, V.dpf(1), 0xB3000000);
        eyeRow.addView(eyebrow);

        creditPill = U.row(a);
        creditPill.setGravity(Gravity.CENTER_VERTICAL);
        creditPill.setPadding(V.dp(9), V.dp(3), V.dp(9), V.dp(3));
        creditPill.setFocusable(true);
        creditPill.setFocusableInTouchMode(true);
        final GradientDrawable cpIdle = V.shape(0x18FFFFFF, 11, 0);
        cpIdle.setStroke(Math.max(1, V.dp(0.8f)), 0x3CFFFFFF);
        creditPill.setBackground(cpIdle);
        creditPillText = V.caps(a, "", 8.5f, V.accent());
        creditPill.addView(creditPillText);
        creditPill.setOnFocusChangeListener((v, has) -> {
            if (has) {
                GradientDrawable foc = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {0x26FFFFFF, 0x6E0C1018});
                foc.setCornerRadius(V.dpf(11));
                foc.setStroke(Math.max(1, V.dp(1.5f)), V.FOCUS);
                creditPill.setBackground(foc);
                creditPillText.setTextColor(V.TEXT);
            } else {
                creditPill.setBackground(cpIdle);
                creditPillText.setTextColor(V.accent());
            }
            creditPill.animate().scaleX(has ? 1.05f : 1f).scaleY(has ? 1.05f : 1f).setDuration(V.FOCUS_MS).start();
        });
        creditPill.setTag(RET + "credit");
        creditPill.setOnClickListener(v -> {
            if (currentCreditId > 0) navigateTo(new NavNode(currentCreditId, currentCreditName, null, "Creator / Director"));
        });
        creditPill.setVisibility(View.GONE);
        eyeRow.addView(creditPill, lp(U.WRAP, U.WRAP, 8, 0, 0, 0));
        info.addView(eyeRow);

        logoView = V.image(a, ImageView.ScaleType.FIT_START);
        logoView.setAdjustViewBounds(true);
        logoView.setMaxHeight(V.dp(50));
        logoView.setMaxWidth(V.dp(340));
        logoView.setVisibility(View.GONE);
        info.addView(logoView, lp(U.WRAP, U.WRAP, 0, 6, 0, 0));

        titleText = V.text(a, "", 28, 800, V.TEXT);
        titleText.setLetterSpacing(-0.02f);
        titleText.setMaxLines(2);
        titleText.setEllipsize(TextUtils.TruncateAt.END);
        titleText.setLineSpacing(0, 0.96f);
        titleText.setShadowLayer(V.dpf(10), 0, V.dpf(2), 0xB3000000);
        info.addView(titleText, lp(U.WRAP, U.WRAP, 0, 5, 0, 0));

        metaText = V.text(a, "", 12, 500, U.alpha(V.TEXT, 0.86f));
        metaText.setSingleLine(true);
        metaText.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(metaText, lp(U.WRAP, U.WRAP, 0, 6, 0, 0));

        synopsis = V.text(a, "", 11.5f, 400, U.alpha(V.TEXT, 0.78f));
        synopsis.setMaxLines(3);
        synopsis.setEllipsize(TextUtils.TruncateAt.END);
        synopsis.setLineSpacing(V.dpf(2), 1f);
        synopsis.setFocusable(false);
        synopsis.setFocusableInTouchMode(false);
        synopsis.setPadding(V.dp(6), V.dp(3), V.dp(6), V.dp(3));
        synopsis.setOnFocusChangeListener((v, has) -> styleTextFocus(synopsis, has));
        synopsis.setOnClickListener(v -> {
            if (!TextUtils.isEmpty(fullSynopsis)) {
                openFullText(current != null ? current.label() : "Synopsis", fullSynopsis, synopsis);
            }
        });
        info.addView(synopsis, lp(U.MATCH, U.WRAP, -6, 4, 0, 0));

        top.addView(info, new LinearLayout.LayoutParams(0, U.WRAP, 1f));

        // TMDB Score Glass Badge
        scoreBox = U.col(a);
        scoreBox.setGravity(Gravity.END);
        scoreBox.setPadding(V.dp(14), V.dp(9), V.dp(14), V.dp(9));
        GradientDrawable sb = V.shape(0x16FFFFFF, 14, 0);
        sb.setStroke(Math.max(1, V.dp(0.8f)), 0x33FFFFFF);
        scoreBox.setBackground(sb);
        scoreBox.addView(V.caps(a, "TMDB", 8, U.alpha(V.TEXT, 0.6f)));
        scoreVal = V.text(a, "", 18, 800, V.accent());
        scoreBox.addView(scoreVal, lp(U.WRAP, U.WRAP, 0, 2, 0, 0));
        scoreSub = V.text(a, "", 8.5f, 500, U.alpha(V.TEXT, 0.55f));
        scoreBox.addView(scoreSub, lp(U.WRAP, U.WRAP, 0, 1, 0, 0));
        scoreBox.setVisibility(View.GONE);
        top.addView(scoreBox, lp(U.WRAP, U.WRAP, 18, 0, 0, 0));

        titlePage.addView(top, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        // Action Pills Row
        actionsRow = U.row(a);
        actionsRow.setGravity(Gravity.CENTER_VERTICAL);
        actionsRow.setClipChildren(false);
        final TextView[] playRef = new TextView[1];
        playBtn = pill(true, Icon.PLAY, "Open", playRef, v -> {
            if (current != null && current.item != null) {
                Nuvio.Item ci = current.item;
                if (Nuvio.Resume.useOwnLink(ci.watchNext, ci.positionMs, ci.intentUri)) Nuvio.open(act, ci);
                else Streaming.open(act, ci);
            }
        });
        playBtn.setContentDescription("Open (hold to choose app)");
        playBtn.setOnLongClickListener(v -> {
            if (current != null && current.item != null) {
                showPlayerChooser(current.item);
                return true;
            }
            return false;
        });
        playBtnText = playRef[0];
        actionsRow.addView(playBtn, new LinearLayout.LayoutParams(U.WRAP, V.dp(34)));

        trailerBtn = pill(false, Icon.PLAY, "Watch Trailer", null, v -> {
            if (!TextUtils.isEmpty(currentTrailer)) Streaming.openTrailer(act, currentTrailer);
        });
        trailerBtn.setVisibility(View.GONE);
        actionsRow.addView(trailerBtn, lp(U.WRAP, V.dp(34), 10, 0, 0, 0));

        final TextView[] saveRef = new TextView[1];
        saveBtn = pill(false, -1, "+ Watchlist", saveRef, v -> {
            if (current != null && current.item != null) {
                toggleWatchlistFromDetails(current.item);
            }
        });
        saveBtnText = saveRef[0];
        actionsRow.addView(saveBtn, lp(U.WRAP, V.dp(34), 10, 0, 0, 0));

        final TextView[] watchRef = new TextView[1];
        watchedBtn = pill(false, -1, "Mark watched", watchRef, v -> {
            if (current != null && current.item != null) {
                markWatchedFromDetails(current.item);
            }
        });
        watchedBtnText = watchRef[0];
        watchedBtn.setVisibility(View.GONE);
        actionsRow.addView(watchedBtn, lp(U.WRAP, V.dp(34), 10, 0, 0, 0));

        seasonBtn = pill(false, -1, "Mark season\u2026", null, v -> {
            if (current != null && current.item != null) {
                showMarkSeasonMenu(current.item);
            }
        });
        seasonBtn.setVisibility(View.GONE);
        actionsRow.addView(seasonBtn, lp(U.WRAP, V.dp(34), 10, 0, 0, 0));

        final TextView[] closeRef = new TextView[1];
        closeBtn = pill(false, -1, "Back", closeRef, v -> handleBack());
        closeBtnText = closeRef[0];
        actionsRow.addView(closeBtn, lp(U.WRAP, V.dp(34), 10, 0, 0, 0));
        titlePage.addView(actionsRow, lp(U.MATCH, U.WRAP, 0, 13, 0, 0));

        View div = new View(a);
        div.setBackgroundColor(0x22FFFFFF);
        titlePage.addView(div, lp(U.MATCH, Math.max(1, V.dp(1)), 0, 14, 0, 12));

        // Bottom: Clickable Top Cast (left) + Clickable More Like This (right)
        LinearLayout bottom = U.row(a);
        bottom.setGravity(Gravity.TOP);
        bottom.setClipChildren(false);

        castCol = U.col(a);
        castCol.setClipChildren(false);
        castCol.addView(V.caps(a, "Top Cast", 8.5f, U.alpha(V.TEXT, 0.6f)));
        castRow = U.row(a);
        castRow.setGravity(Gravity.TOP);
        castRow.setClipChildren(false);
        castCol.addView(castRow, lp(U.MATCH, U.WRAP, -2, 8, 0, 0));
        bottom.addView(castCol, new LinearLayout.LayoutParams(0, U.WRAP, 1.04f));

        simCol = U.col(a);
        simCol.setClipChildren(false);
        simCol.addView(V.caps(a, "More Like This", 8.5f, U.alpha(V.TEXT, 0.6f)));
        HorizontalScrollView simScroll = new HorizontalScrollView(a);
        simScroll.setHorizontalScrollBarEnabled(false);
        simScroll.setHorizontalFadingEdgeEnabled(false);
        simScroll.setClipChildren(false);
        simScroll.setClipToPadding(false);
        simRow = U.row(a);
        simRow.setPadding(V.dp(3), V.dp(4), V.dp(4), V.dp(4));
        simRow.setClipChildren(false);
        simScroll.addView(simRow);
        simCol.addView(simScroll, lp(U.MATCH, U.WRAP, -3, 5, 0, 0));
        bottom.addView(simCol, lp(0, U.WRAP, 14, 0, 0, 0));
        ((LinearLayout.LayoutParams) simCol.getLayoutParams()).weight = 0.96f;

        titlePage.addView(bottom, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        card.addView(titlePage, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        // ------------------------------------------------------------ PERSON VIEW (Actor / Director)
        personPage = U.col(a);
        personPage.setPadding(V.dp(28), V.dp(24), V.dp(28), V.dp(20));
        personPage.setClipChildren(false);
        personPage.setClipToPadding(false);
        personPage.setVisibility(View.GONE);

        LinearLayout pTop = U.row(a);
        pTop.setGravity(Gravity.TOP);
        pTop.setClipChildren(false);

        FrameLayout pAv = new FrameLayout(a);
        pAv.setBackground(V.shape(0x1EFFFFFF, 44, 0));
        V.circle(pAv);
        personInit = V.text(a, "", 22, 800, U.alpha(V.TEXT, 0.85f));
        personInit.setGravity(Gravity.CENTER);
        pAv.addView(personInit, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        personPhoto = V.image(a, ImageView.ScaleType.CENTER_CROP);
        pAv.addView(personPhoto, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        View pRing = new View(a);
        GradientDrawable prg = V.shape(0, 44, 0);
        prg.setStroke(V.dp(1.5f), 0x55FFFFFF);
        pRing.setBackground(prg);
        pAv.addView(pRing, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        pTop.addView(pAv, new LinearLayout.LayoutParams(V.dp(86), V.dp(86)));

        LinearLayout pInfo = U.col(a);
        pInfo.setClipChildren(false);
        LinearLayout pHeader = U.row(a);
        pHeader.setGravity(Gravity.CENTER_VERTICAL);
        personEyebrow = V.caps(a, "", 9, V.accent());
        pHeader.addView(personEyebrow, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
        final TextView[] pBackRef = new TextView[1];
        personBackBtn = pill(false, -1, "\u2039 Back", pBackRef, v -> handleBack());
        personBackText = pBackRef[0];
        pHeader.addView(personBackBtn, lp(U.WRAP, V.dp(28), 10, 0, 0, 0));
        pInfo.addView(pHeader, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        personName = V.text(a, "", 26, 800, V.TEXT);
        personName.setLetterSpacing(-0.02f);
        personName.setShadowLayer(V.dpf(10), 0, V.dpf(2), 0xB3000000);
        pInfo.addView(personName, lp(U.WRAP, U.WRAP, 0, 3, 0, 0));

        personBio = V.text(a, "", 11.5f, 400, U.alpha(V.TEXT, 0.78f));
        personBio.setMaxLines(3);
        personBio.setEllipsize(TextUtils.TruncateAt.END);
        personBio.setLineSpacing(V.dpf(2), 1f);
        personBio.setFocusable(false);
        personBio.setFocusableInTouchMode(false);
        personBio.setPadding(V.dp(6), V.dp(3), V.dp(6), V.dp(3));
        personBio.setOnFocusChangeListener((v, has) -> styleTextFocus(personBio, has));
        personBio.setOnClickListener(v -> {
            if (!TextUtils.isEmpty(fullBio)) {
                openFullText(personName.getText().toString(), fullBio, personBio);
            }
        });
        pInfo.addView(personBio, lp(U.MATCH, U.WRAP, -6, 4, 0, 0));

        pTop.addView(pInfo, lp(0, U.WRAP, 18, 0, 0, 0));
        ((LinearLayout.LayoutParams) pInfo.getLayoutParams()).weight = 1f;
        personPage.addView(pTop, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        View pDiv = new View(a);
        pDiv.setBackgroundColor(0x22FFFFFF);
        personPage.addView(pDiv, lp(U.MATCH, Math.max(1, V.dp(1)), 0, 12, 0, 10));

        LinearLayout filterHeader = U.row(a);
        filterHeader.setGravity(Gravity.CENTER_VERTICAL);
        filterHeader.setClipChildren(false);
        filterHeader.addView(V.caps(a, "Known For", 8.5f, U.alpha(V.TEXT, 0.62f)));
        personFilterRow = U.row(a);
        personFilterRow.setGravity(Gravity.CENTER_VERTICAL);
        personFilterRow.setClipChildren(false);
        filterHeader.addView(personFilterRow, lp(U.WRAP, U.WRAP, 12, 0, 0, 0));
        personPage.addView(filterHeader, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        personCreditsScroll = new HorizontalScrollView(a) {
            @Override protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect r) {
                if (getChildCount() == 0) return 0;
                int max = Math.max(0, getChildAt(0).getWidth() - getWidth());
                int target = Math.max(0, Math.min(max, r.left - V.dp(12)));
                return target - getScrollX();
            }
        };
        personCreditsScroll.setSmoothScrollingEnabled(true);
        personCreditsScroll.setHorizontalScrollBarEnabled(false);
        personCreditsScroll.setHorizontalFadingEdgeEnabled(true);
        personCreditsScroll.setFadingEdgeLength(V.dp(20));
        personCreditsScroll.setClipChildren(false);
        personCreditsScroll.setClipToPadding(false);
        personCreditsRow = U.row(a);
        personCreditsRow.setPadding(V.dp(4), V.dp(8), V.dp(24), V.dp(6));
        personCreditsRow.setClipChildren(false);
        personCreditsScroll.addView(personCreditsRow);
        personPage.addView(personCreditsScroll, lp(U.MATCH, U.WRAP, -4, 2, 0, 0));

        card.addView(personPage, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        // ------------------------------------------------------------ FULL-TEXT READER OVERLAY
        textOverlay = U.col(a);
        textOverlay.setPadding(V.dp(28), V.dp(24), V.dp(28), V.dp(22));
        textOverlay.setBackgroundColor(0xEB0B0E16);
        textOverlay.setVisibility(View.GONE);
        LinearLayout th = U.row(a);
        th.setGravity(Gravity.CENTER_VERTICAL);
        textOverlayTitle = V.text(a, "", 18, 800, V.TEXT);
        th.addView(textOverlayTitle, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
        textOverlayClose = pill(false, -1, "\u2039 Back", null, v -> closeFullText());
        th.addView(textOverlayClose, lp(U.WRAP, V.dp(30), 12, 0, 0, 0));
        textOverlay.addView(th, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        final ScrollView tsv = new ScrollView(a);
        tsv.setVerticalScrollBarEnabled(true);
        tsv.setFocusable(true);
        tsv.setPadding(V.dp(14), V.dp(12), V.dp(14), V.dp(12));
        final GradientDrawable tsvIdle = V.shape(0x10FFFFFF, 12, 0);
        tsvIdle.setStroke(Math.max(1, V.dp(0.8f)), 0x22FFFFFF);
        tsv.setBackground(tsvIdle);
        tsv.setOnFocusChangeListener((v, has) -> {
            if (has) {
                GradientDrawable tf = V.shape(0x16FFFFFF, 12, 0);
                tf.setStroke(Math.max(1, V.dp(1.5f)), V.FOCUS);
                tsv.setBackground(tf);
            } else {
                tsv.setBackground(tsvIdle);
            }
        });
        textOverlayBody = V.text(a, "", 13, 400, U.alpha(V.TEXT, 0.88f));
        textOverlayBody.setLineSpacing(V.dpf(3.5f), 1f);
        tsv.addView(textOverlayBody, new FrameLayout.LayoutParams(U.MATCH, U.WRAP));
        textOverlay.addView(tsv, lp(U.MATCH, 0, 0, 14, 0, 0));
        ((LinearLayout.LayoutParams) tsv.getLayoutParams()).weight = 1f;
        card.addView(textOverlay, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(Math.round(U.W * 0.82f), V.dp(438), Gravity.CENTER);
        overlay.addView(card, cp);
        V.unclip(titlePage);
        V.unclip(personPage);
    }

    private void styleTextFocus(TextView tv, boolean has) {
        if (has) {
            GradientDrawable bg = V.shape(0x18FFFFFF, 10, 0);
            bg.setStroke(Math.max(1, V.dp(1.5f)), V.FOCUS);
            tv.setBackground(bg);
            tv.setTextColor(V.TEXT);
        } else {
            tv.setBackground(null);
            tv.setTextColor(U.alpha(V.TEXT, 0.78f));
        }
    }

    /** Makes a synopsis/biography focusable ONLY when it actually overflows its line limit. */
    private void updateExpandableFocus(final TextView tv, final String raw) {
        tv.setFocusable(false);
        tv.setFocusableInTouchMode(false);
        if (TextUtils.isEmpty(raw)) return;
        tv.post(() -> {
            android.text.Layout lay = tv.getLayout();
            boolean truncated = false;
            if (lay != null && lay.getLineCount() > 0) {
                truncated = lay.getEllipsisCount(lay.getLineCount() - 1) > 0;
            } else {
                truncated = raw.length() > 210;
            }
            tv.setFocusable(truncated);
            tv.setFocusableInTouchMode(truncated);
            if (!truncated && tv.hasFocus()) {
                styleTextFocus(tv, false);
            }
        });
    }

    private void openFullText(String heading, String body, View returnTo) {
        textReturnFocus = returnTo;
        textOverlayTitle.setText(heading == null ? "" : heading);
        textOverlayBody.setText(body == null ? "" : body);
        titlePage.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        personPage.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        textOverlay.setVisibility(View.VISIBLE);
        textOverlay.bringToFront();
        textOverlay.setAlpha(0f);
        textOverlay.animate().alpha(1f).setDuration(170).start();
        textOverlayClose.post(textOverlayClose::requestFocus);
    }

    private void closeFullText() {
        if (textOverlay.getVisibility() != View.VISIBLE) return;
        textOverlay.setVisibility(View.GONE);
        titlePage.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        personPage.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (textReturnFocus != null) {
            final View rf = textReturnFocus;
            textReturnFocus = null;
            rf.post(rf::requestFocus);
        }
    }

    boolean isOpen() { return open; }

    void show(Nuvio.Item item) {
        if (item == null) return;
        openWith(new NavNode(item));
    }

    void showPerson(long personId, String name, String photoUrl, String role) {
        if (personId <= 0) return;
        openWith(new NavNode(personId, name, photoUrl, role));
    }

    /** True when the last close was Back (remote or the Back pill), not playing a title or pressing Home. */
    private boolean closedByBack;
    boolean closedByBack() { return closedByBack; }

    private void openWith(NavNode node) {
        history.clear();
        closedByBack = false;
        closeFullText();
        if (!open) {
            open = true;
            // Trap D-pad focus inside modal by blocking focus on all sibling views behind overlay
            blockedSiblings.clear();
            savedFocusability.clear();
            for (int i = 0; i < host.getChildCount(); i++) {
                View ch = host.getChildAt(i);
                if (ch != overlay && ch instanceof ViewGroup) {
                    ViewGroup vg = (ViewGroup) ch;
                    blockedSiblings.add(vg);
                    savedFocusability.add(vg.getDescendantFocusability());
                    vg.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                }
            }
            if (overlay.getParent() == null) host.addView(overlay, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
            overlay.bringToFront();
            overlay.setVisibility(View.VISIBLE);
            overlay.animate().cancel();
            card.animate().cancel();
            overlay.setAlpha(0f);
            card.setScaleX(0.95f);
            card.setScaleY(0.95f);
            overlay.animate().alpha(1f).setDuration(220).start();
            card.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(new DecelerateInterpolator(1.6f)).start();
        }
        bindNode(node);
    }

    private void updateSaveLabel(boolean saved) {
        if (saveBtnText != null) saveBtnText.setText(saved ? "\u2713 Saved" : "+ Watchlist");
    }

    private void navigateTo(NavNode next) {
        if (current != null) {
            View f = act.getCurrentFocus();
            current.returnTag = f != null && f.getTag() instanceof String && ((String) f.getTag()).startsWith(RET)
                    ? (String) f.getTag() : null;
            if (current.isPerson()) current.savedFilter = personFilter;
            history.push(current);
        }
        bindNode(next);
    }

    private static final String RET = "ret:";

    /** The bottom rows are the last thing on the page: Down stays put instead of jumping sideways to the other row. */
    private static final View.OnKeyListener STAY_ON_DOWN = (v, code, ev) -> code == android.view.KeyEvent.KEYCODE_DPAD_DOWN;

    /** Back from a title or person opened here: focus the poster or portrait that was picked, once it is drawn. */
    private boolean restoreReturnFocus(ViewGroup... rows) {
        if (current == null || current.returnTag == null) return false;
        for (ViewGroup row : rows) {
            final View v = row.findViewWithTag(current.returnTag);
            if (v != null && v.isFocusable()) {
                current.returnTag = null;
                v.post(v::requestFocus);
                return true;
            }
        }
        return false;
    }

    boolean handleBack() {
        if (!open) return false;
        if (playerMenu != null && playerMenu.handleBack()) return true;
        if (textOverlay.getVisibility() == View.VISIBLE) {
            closeFullText();
            return true;
        }
        if (!history.isEmpty()) {
            bindNode(history.pop());
            return true;
        }
        closedByBack = true;
        dismiss();
        return true;
    }

    void dismiss() {
        if (!open) return;
        open = false;
        loadToken++;
        if (playerMenu != null) playerMenu.dismiss(false);
        closeFullText();
        for (int i = 0; i < blockedSiblings.size(); i++) {
            blockedSiblings.get(i).setDescendantFocusability(savedFocusability.get(i));
        }
        blockedSiblings.clear();
        savedFocusability.clear();
        overlay.animate().cancel();
        card.animate().cancel();
        overlay.animate().alpha(0f).setDuration(180).withEndAction(() -> {
            if (!open) {
                host.removeView(overlay);
                releaseBitmaps();
                if (onDismiss != null) onDismiss.run();
            }
        }).start();
        card.animate().scaleX(0.96f).scaleY(0.96f).setDuration(180).start();
    }

    /** Drops retained backdrop, logo, cast, and similar-title bitmaps when the sheet is closed. */
    void releaseBitmaps() {
        if (open) return;
        cardArt.setImageDrawable(null);
        logoView.setImageDrawable(null);
        personPhoto.setImageDrawable(null);
        castRow.removeAllViews();
        simRow.removeAllViews();
        personCreditsRow.removeAllViews();
    }

    private String backLabel() {
        if (history.isEmpty()) return "Close";
        String prev = history.peek().label();
        if (prev.length() > 18) prev = prev.substring(0, 17) + "\u2026";
        return "\u2039 Back to " + prev;
    }

    private void bindNode(NavNode node) {
        current = node;
        if (node.isPerson()) {
            titlePage.setVisibility(View.GONE);
            personPage.setVisibility(View.VISIBLE);
            bindPerson(node);
        } else {
            personPage.setVisibility(View.GONE);
            titlePage.setVisibility(View.VISIBLE);
            bindTitle(node.item);
        }
    }

    // ---------------------------------------------------------------- TITLE VIEW

    private void bindTitle(final Nuvio.Item it) {
        currentTrailer = null;
        currentCreditId = 0;
        currentCreditName = null;
        final int token = ++loadToken;

        eyebrow.setTextColor(V.accent());
        eyebrow.setText("series".equals(it.type) ? "Series" : "Film");
        creditPill.setVisibility(View.GONE);
        if (closeBtnText != null) closeBtnText.setText(backLabel());

        int tLen = it.title == null ? 0 : it.title.length();
        titleText.setTextSize(TypedValue.COMPLEX_UNIT_PX, V.dpf(tLen > 28 ? 23f : 28f));
        titleText.setText(it.title == null ? "" : it.title);
        titleText.setVisibility(View.VISIBLE);
        logoView.setVisibility(View.GONE);
        logoView.setImageDrawable(null);

        List<String> m = new ArrayList<>();
        if (!TextUtils.isEmpty(it.year)) m.add(it.year);
        if (!TextUtils.isEmpty(it.rating)) m.add(it.rating);
        if (!TextUtils.isEmpty(it.genre)) m.add(it.genre);
        metaText.setText(TextUtils.join("  \u00b7  ", m));
        fullSynopsis = it.desc == null ? "" : it.desc;
        synopsis.setText(TextUtils.isEmpty(it.desc) ? "Loading details\u2026" : it.desc);
        updateExpandableFocus(synopsis, fullSynopsis);

        trailerBtn.setVisibility(View.GONE);
        scoreBox.setVisibility(View.GONE);
        castRow.removeAllViews();
        simRow.removeAllViews();
        castCol.setVisibility(View.INVISIBLE);
        simCol.setVisibility(View.INVISIBLE);

        if (useHomeBlur) {
            Bitmap blurred = Glass.latestBlurred();
            if (blurred != null) { cardArt.setImageBitmap(blurred); cardArt.setAlpha(0.24f); }
        } else {
            cardArt.setImageDrawable(null);
            cardArt.setAlpha(0f);
        }
        String art = it.art();
        if (!TextUtils.isEmpty(art)) {
            Img.load(act, Img.sized(art, "w780"), V.dp(720), bm -> {
                if (token == loadToken && bm != null) {
                    cardArt.setImageBitmap(bm);
                    cardArt.animate().alpha(0.24f).setDuration(240).start();
                }
            });
        }

        if (!TextUtils.isEmpty(it.logo)) {
            Img.load(act, it.logo, V.dp(340), bm -> {
                if (token == loadToken && bm != null) {
                    logoView.setImageBitmap(bm);
                    logoView.setVisibility(View.VISIBLE);
                    titleText.setVisibility(View.GONE);
                }
            });
        }

        playBtnText.setText(Nuvio.Resume.useOwnLink(it.watchNext, it.positionMs, it.intentUri)
                ? Nuvio.Resume.label(it.watchNextType, it.positionMs, U.nuvioLabel(act, it.pkg))
                : "Open");
        updateSaveLabel(isSavedInWatchlist(it));
        updateTraktButtons(it);
        playBtn.post(playBtn::requestFocus);

        final Context app = act.getApplicationContext();
        U.IO.execute(() -> {
            if (it.tmdbId <= 0) Streaming.resolveTmdb(app, it);
            if (it.tmdbId <= 0) {
                U.MAIN.post(() -> {
                    if (token == loadToken && open && TextUtils.isEmpty(fullSynopsis)) {
                        synopsis.setText("No synopsis available.");
                    }
                });
                return;
            }
            if (TextUtils.isEmpty(it.logo)) {
                final String l = Streaming.tmdbLogo(app, it);
                if (l != null) {
                    it.logo = l;
                    U.MAIN.post(() -> {
                        if (token != loadToken || !open) return;
                        Img.load(act, l, V.dp(340), bm -> {
                            if (token == loadToken && bm != null) {
                                logoView.setImageBitmap(bm);
                                logoView.setVisibility(View.VISIBLE);
                                titleText.setVisibility(View.GONE);
                            }
                        });
                    });
                }
            }
            final Streaming.Details d = Streaming.tmdbDetails(app, it);
            U.MAIN.post(() -> {
                if (token != loadToken || !open) return;
                if (d == null) {
                    if (TextUtils.isEmpty(fullSynopsis)) synopsis.setText("No synopsis available.");
                    return;
                }
                updateSaveLabel(isSavedInWatchlist(it));
                updateTraktButtons(it);
                applyDetails(it, d, token);
            });
        });
    }

    private void showPlayerChooser(final Nuvio.Item it) {
        final List<String> pkgs = new ArrayList<>();
        final List<String> labels = new ArrayList<>();
        final java.util.Set<String> seen = new java.util.HashSet<>();
        // Direct-link players (Nuvio forks + Stremio) first, then other installed Watch / media apps only.
        for (String pkg : U.installedPlayerPkgs(act)) {
            if (seen.add(pkg)) {
                pkgs.add(pkg);
                labels.add(U.playerLabel(act, pkg));
            }
        }
        for (Apps.App app : Apps.load(act)) {
            if (Apps.WATCH.equals(app.category) && seen.add(app.pkg)) {
                pkgs.add(app.pkg);
                labels.add(app.label);
            }
        }
        if (pkgs.isEmpty()) { Streaming.open(act, it); return; }
        playerMenu.show("Open with\u2026", labels.toArray(new String[0]), which -> Streaming.openIn(act, it, pkgs.get(which)));
    }

    private boolean isSavedInWatchlist(Nuvio.Item it) {
        if (TraktClient.isConnected(act)) return TraktClient.isInCachedWatchlist(act, it);
        return Watchlist.contains(act, it);
    }

    private void updateTraktButtons(Nuvio.Item it) {
        boolean connected = TraktClient.isConnected(act) && it != null;
        if (!connected) {
            watchedBtn.setVisibility(View.GONE);
            seasonBtn.setVisibility(View.GONE);
            return;
        }
        boolean isShow = "series".equalsIgnoreCase(it.type) || "tv".equalsIgnoreCase(it.type);
        if (!isShow) {
            watchedBtnText.setText("Mark watched");
            watchedBtn.setVisibility(View.VISIBLE);
            seasonBtn.setVisibility(View.GONE);
        } else {
            if (it.seasonNum > 0 && it.episodeNum > 0) {
                watchedBtnText.setText(String.format(java.util.Locale.US, "Mark S%02dE%02d watched", it.seasonNum, it.episodeNum));
                watchedBtn.setVisibility(View.VISIBLE);
            } else {
                watchedBtn.setVisibility(View.GONE);
            }
            seasonBtn.setVisibility(View.VISIBLE);
        }
    }

    private void toggleWatchlistFromDetails(final Nuvio.Item it) {
        if (!TraktClient.isConnected(act)) {
            boolean saved = Watchlist.toggle(act, it);
            updateSaveLabel(saved);
            return;
        }
        final boolean wasIn = TraktClient.isInCachedWatchlist(act, it);
        final boolean nextIn = !wasIn;
        updateSaveLabel(nextIn);
        TraktClient.updateCachedWatchlist(act, it, nextIn);
        TraktClient.WriteCb cb = (ok, code) -> {
            if (!ok) {
                TraktClient.updateCachedWatchlist(act, it, wasIn);
                if (open && current != null && current.item == it) updateSaveLabel(wasIn);
                android.widget.Toast.makeText(act, "Couldn't update Trakt Watchlist", android.widget.Toast.LENGTH_SHORT).show();
            } else {
                android.widget.Toast.makeText(act, nextIn ? "Added to Trakt Watchlist" : "Removed from Trakt Watchlist",
                        android.widget.Toast.LENGTH_SHORT).show();
            }
        };
        if (nextIn) TraktClient.addToWatchlist(act, it, cb);
        else TraktClient.removeFromWatchlist(act, it, cb);
    }

    private void markWatchedFromDetails(final Nuvio.Item it) {
        final String prevLabel = watchedBtnText.getText().toString();
        watchedBtnText.setText("\u2713 Marked watched");
        TraktClient.WriteCb cb = (ok, code) -> {
            if (!ok) {
                if (open && current != null && current.item == it) watchedBtnText.setText(prevLabel);
                android.widget.Toast.makeText(act, "Couldn't mark watched on Trakt", android.widget.Toast.LENGTH_SHORT).show();
            } else {
                android.widget.Toast.makeText(act, "Marked watched on Trakt", android.widget.Toast.LENGTH_SHORT).show();
            }
        };
        boolean isShow = "series".equalsIgnoreCase(it.type) || "tv".equalsIgnoreCase(it.type);
        if (isShow && it.seasonNum > 0 && it.episodeNum > 0) {
            TraktClient.markEpisodeWatched(act, it, it.seasonNum, it.episodeNum, cb);
        } else if (!isShow) {
            TraktClient.markMovieWatched(act, it, cb);
        }
    }

    private void showMarkSeasonMenu(final Nuvio.Item it) {
        final Context app = act.getApplicationContext();
        U.IO.execute(() -> {
            int count = TraktClient.fetchShowSeasonCount(app, it.tmdbId);
            final int seasons = count > 0 ? count : Math.max(1, it.seasonNum);
            U.MAIN.post(() -> {
                if (!open || current == null || current.item != it) return;
                String[] opts = new String[seasons];
                for (int i = 0; i < seasons; i++) opts[i] = "Season " + (i + 1);
                playerMenu.show("Mark season watched", opts, idx -> {
                    final int sNum = idx + 1;
                    playerMenu.show("Mark Season " + sNum + " of " + it.title + " watched?",
                            new String[] {"Mark Season " + sNum + " watched", "Cancel"}, cIdx -> {
                                if (cIdx != 0) return;
                                android.widget.Toast.makeText(act, "Marking Season " + sNum + " watched\u2026",
                                        android.widget.Toast.LENGTH_SHORT).show();
                                TraktClient.markSeasonWatched(act, it, sNum, (ok, code) -> {
                                    android.widget.Toast.makeText(act,
                                            ok ? "Marked Season " + sNum + " watched on Trakt" : "Couldn't mark Season " + sNum + " watched",
                                            android.widget.Toast.LENGTH_SHORT).show();
                                });
                            });
                });
            });
        });
    }

    private void applyDetails(Nuvio.Item it, Streaming.Details d, final int token) {
        String baseType = "series".equals(it.type) ? "Series" : "Film";
        eyebrow.setText(baseType);
        if (!TextUtils.isEmpty(d.credit)) {
            currentCreditId = d.creditId;
            currentCreditName = d.credit;
            if (d.creditId > 0) {
                creditPillText.setText(d.credit + "  \u203a");
                creditPillText.setTextColor(V.accent());
                creditPill.setVisibility(View.VISIBLE);
            } else {
                eyebrow.setText(baseType + "  \u00b7  " + d.credit);
            }
        }

        List<String> parts = new ArrayList<>();
        if (!TextUtils.isEmpty(d.year)) parts.add(d.year);
        if (!TextUtils.isEmpty(d.runtimeText)) parts.add(d.runtimeText);
        if (!TextUtils.isEmpty(d.genres)) parts.add(d.genres);
        if (!parts.isEmpty()) metaText.setText(TextUtils.join("  \u00b7  ", parts));

        if (!TextUtils.isEmpty(d.overview)) {
            fullSynopsis = d.overview;
            synopsis.setText(d.overview);
            updateExpandableFocus(synopsis, fullSynopsis);
        } else if (TextUtils.isEmpty(fullSynopsis)) {
            synopsis.setText("No synopsis available.");
            updateExpandableFocus(synopsis, "");
        }

        if (!TextUtils.isEmpty(d.voteText)) {
            scoreVal.setText(d.voteText);
            scoreVal.setTextColor(V.accent());
            scoreSub.setText(d.voteCount > 0 ? NumberFormat.getIntegerInstance().format(d.voteCount) + " votes" : "");
            scoreBox.setVisibility(View.VISIBLE);
        }

        if (!TextUtils.isEmpty(d.trailerKey)) {
            currentTrailer = d.trailerKey;
            trailerBtn.setVisibility(View.VISIBLE);
        }

        // Clickable Top Cast portraits
        castRow.removeAllViews();
        if (!d.cast.isEmpty()) {
            castCol.setVisibility(View.VISIBLE);
            for (int i = 0; i < d.cast.size(); i++) {
                final Streaming.CastMember cm = d.cast.get(i);
                final LinearLayout c = U.col(act);
                c.setGravity(Gravity.CENTER_HORIZONTAL);
                c.setFocusable(cm.id > 0);
                c.setFocusableInTouchMode(cm.id > 0);
                c.setPadding(V.dp(2), V.dp(3), V.dp(2), V.dp(3));
                c.setClipChildren(false);
                c.setContentDescription(cm.name + (TextUtils.isEmpty(cm.role) ? "" : " as " + cm.role));

                FrameLayout avWrap = new FrameLayout(act);
                avWrap.setClipChildren(false);
                FrameLayout av = new FrameLayout(act);
                av.setBackground(V.shape(0x1EFFFFFF, 20, 0));
                V.circle(av);
                TextView init = V.text(act, initials(cm.name), 11, 700, U.alpha(V.TEXT, 0.85f));
                init.setGravity(Gravity.CENTER);
                av.addView(init, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
                if (!TextUtils.isEmpty(cm.photoUrl)) {
                    final ImageView photo = V.image(act, ImageView.ScaleType.CENTER_CROP);
                    av.addView(photo, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
                    Img.load(act, cm.photoUrl, V.dp(44), bm -> {
                        if (token == loadToken && bm != null) {
                            photo.setImageBitmap(bm);
                            init.setVisibility(View.GONE);
                        }
                    });
                }
                avWrap.addView(av, new FrameLayout.LayoutParams(V.dp(40), V.dp(40), Gravity.CENTER));

                final View ring = new View(act);
                GradientDrawable rg = V.shape(0, 23, 0);
                rg.setStroke(V.dp(1.5f), V.FOCUS);
                ring.setBackground(rg);
                ring.setAlpha(0f);
                avWrap.addView(ring, new FrameLayout.LayoutParams(V.dp(46), V.dp(46), Gravity.CENTER));

                c.addView(avWrap, new LinearLayout.LayoutParams(V.dp(46), V.dp(46)));

                final TextView nm = V.text(act, cm.name, 9, 600, U.alpha(V.TEXT, 0.90f));
                nm.setGravity(Gravity.CENTER);
                nm.setSingleLine(true);
                nm.setEllipsize(TextUtils.TruncateAt.END);
                c.addView(nm, lp(V.dp(60), U.WRAP, 0, 3, 0, 0));

                if (!TextUtils.isEmpty(cm.role)) {
                    TextView rl = V.text(act, cm.role, 8, 400, U.alpha(V.TEXT, 0.55f));
                    rl.setGravity(Gravity.CENTER);
                    rl.setSingleLine(true);
                    rl.setEllipsize(TextUtils.TruncateAt.END);
                    c.addView(rl, lp(V.dp(60), U.WRAP, 0, 1, 0, 0));
                }

                c.setOnFocusChangeListener((v, has) -> {
                    c.animate().scaleX(has ? 1.09f : 1f).scaleY(has ? 1.09f : 1f).setDuration(150).start();
                    ring.animate().alpha(has ? 1f : 0f).setDuration(140).start();
                    nm.setTextColor(has ? V.accent() : U.alpha(V.TEXT, 0.90f));
                });
                if (cm.id > 0) {
                    c.setTag(RET + "p:" + cm.id);
                    c.setOnClickListener(v -> navigateTo(new NavNode(cm.id, cm.name, cm.photoUrl, cm.role)));
                }
                c.setOnKeyListener(STAY_ON_DOWN);
                castRow.addView(c, lp(U.WRAP, U.WRAP, i == 0 ? 0 : 4, 0, 0, 0));
            }
        }

        // Clickable More Like This posters (respects Poster Labels setting: 0=Off, 1=Focused only, 2=Always)
        simRow.removeAllViews();
        if (!d.similar.isEmpty()) {
            simCol.setVisibility(View.VISIBLE);
            final int lblMode = U.prefs(act).getInt(U.P_POSTER_LABELS, 1);
            int pw = V.dp(56), ph = V.dp(lblMode == 0 ? 82 : 74), pad = V.dp(3);
            for (int i = 0; i < d.similar.size(); i++) {
                final Nuvio.Item rec = d.similar.get(i);
                if (lblMode == 0) {
                    simRow.addView(posterTile(rec, pw, ph, pad, null, token), lp(pw + pad * 2, ph + pad * 2, i == 0 ? 0 : 6, 0, 0, 0));
                } else {
                    LinearLayout col = U.col(act);
                    col.setClipChildren(false);
                    col.setGravity(Gravity.CENTER_HORIZONTAL);
                    final TextView cap = V.text(act, rec.title, 8.2f, 600, U.alpha(V.TEXT, 0.90f));
                    cap.setSingleLine(true);
                    cap.setEllipsize(TextUtils.TruncateAt.END);
                    cap.setGravity(Gravity.CENTER);
                    cap.setAlpha(lblMode == 2 ? 0.85f : 0f);
                    FrameLayout tile = posterTile(rec, pw, ph, pad, lblMode == 1 ? cap : null, token);
                    col.addView(tile, new LinearLayout.LayoutParams(pw + pad * 2, ph + pad * 2));
                    col.addView(cap, lp(pw + pad * 2, U.WRAP, 0, 2, 0, 0));
                    simRow.addView(col, lp(U.WRAP, U.WRAP, i == 0 ? 0 : 6, 0, 0, 0));
                }
            }
        }
        restoreReturnFocus(castRow, simRow, creditPill);
    }

    // ---------------------------------------------------------------- PERSON VIEW (Actor / Director)

    private void bindPerson(final NavNode node) {
        final int token = ++loadToken;
        if (personBackText != null) personBackText.setText(backLabel());
        personEyebrow.setTextColor(V.accent());
        personEyebrow.setText(TextUtils.isEmpty(node.personRole) ? "Person" : node.personRole);
        personName.setText(node.personName);
        personBio.setText("Loading biography and filmography\u2026");
        personInit.setText(initials(node.personName));
        personInit.setVisibility(View.VISIBLE);
        personPhoto.setImageDrawable(null);
        personAllCredits.clear();
        personFilter = "all";
        personFilterRow.removeAllViews();
        personCreditsRow.removeAllViews();

        if (!TextUtils.isEmpty(node.personPhoto)) {
            Img.load(act, node.personPhoto, V.dp(120), bm -> {
                if (token == loadToken && bm != null) {
                    personPhoto.setImageBitmap(bm);
                    personInit.setVisibility(View.GONE);
                }
            });
        }

        personBackBtn.post(personBackBtn::requestFocus);

        final Context app = act.getApplicationContext();
        U.IO.execute(() -> {
            final Streaming.PersonDetails pd = Streaming.tmdbPerson(app, node.personId);
            U.MAIN.post(() -> {
                if (token != loadToken || !open) return;
                if (pd == null) {
                    personBio.setText("No biography available right now.");
                    return;
                }
                applyPerson(pd, token);
            });
        });
    }

    private void applyPerson(Streaming.PersonDetails pd, final int token) {
        if (!TextUtils.isEmpty(pd.name)) personName.setText(pd.name);
        List<String> eye = new ArrayList<>();
        if (!TextUtils.isEmpty(pd.department)) eye.add(pd.department);
        if (!TextUtils.isEmpty(pd.bornLine)) eye.add(pd.bornLine);
        personEyebrow.setText(eye.isEmpty() ? "Cast & Crew" : TextUtils.join("  \u00b7  ", eye));

        String bio = TextUtils.isEmpty(pd.biography) ? "No biography listed on TMDB." : pd.biography.replace('\n', ' ').trim();
        fullBio = TextUtils.isEmpty(pd.biography) ? "" : pd.biography.trim();
        personBio.setText(bio);
        updateExpandableFocus(personBio, fullBio);

        if (!TextUtils.isEmpty(pd.photoUrl)) {
            Img.load(act, pd.photoUrl, V.dp(140), bm -> {
                if (token == loadToken && bm != null) {
                    personPhoto.setImageBitmap(bm);
                    personInit.setVisibility(View.GONE);
                }
            });
        }

        personAllCredits.clear();
        personAllCredits.addAll(pd.credits);
        personFilter = current != null && !TextUtils.isEmpty(current.savedFilter) ? current.savedFilter : "all";
        buildPersonFilters(token);
        renderPersonCredits(token, true);
    }

    private void buildPersonFilters(final int token) {
        personFilterRow.removeAllViews();
        int total = personAllCredits.size();
        if (total == 0) return;
        int movies = 0, series = 0, directed = 0;
        for (Nuvio.Item it : personAllCredits) {
            if ("series".equals(it.type)) series++;
            else movies++;
            if (it.directed) directed++;
        }
        List<String[]> tabs = new ArrayList<>();
        tabs.add(new String[] {"all", "All (" + total + ")"});
        if (movies > 0 && movies < total) tabs.add(new String[] {"movie", "Movies (" + movies + ")"});
        if (series > 0 && series < total) tabs.add(new String[] {"series", "Series (" + series + ")"});
        if (directed > 0 && directed < total) tabs.add(new String[] {"directing", "Directing (" + directed + ")"});
        if (tabs.size() <= 1) return; // only one type — keep header minimal

        for (int i = 0; i < tabs.size(); i++) {
            final String fKey = tabs.get(i)[0];
            final String label = tabs.get(i)[1];
            final TextView chip = V.text(act, label, 9.5f, 600, V.TEXT);
            chip.setTag(fKey);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(V.dp(10), 0, V.dp(10), 0);
            chip.setFocusable(true);
            chip.setFocusableInTouchMode(true);
            styleFilterChip(chip, fKey.equals(personFilter), false);
            chip.setOnFocusChangeListener((v, has) -> {
                styleFilterChip(chip, fKey.equals(personFilter), has);
                chip.animate().scaleX(has ? 1.05f : 1f).scaleY(has ? 1.05f : 1f).setDuration(130).start();
            });
            chip.setOnClickListener(v -> {
                if (fKey.equals(personFilter)) return;
                personFilter = fKey;
                for (int k = 0; k < personFilterRow.getChildCount(); k++) {
                    View ch = personFilterRow.getChildAt(k);
                    if (ch instanceof TextView) {
                        String tk = String.valueOf(ch.getTag());
                        styleFilterChip((TextView) ch, tk.equals(personFilter), ch.hasFocus());
                    }
                }
                renderPersonCredits(token, false);
            });
            personFilterRow.addView(chip, lp(U.WRAP, V.dp(22), i == 0 ? 0 : 6, 0, 0, 0));
        }
    }

    private void styleFilterChip(TextView chip, boolean active, boolean focused) {
        if (focused) {
            GradientDrawable bg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] {0x26FFFFFF, 0x6E0C1018});
            bg.setCornerRadius(V.dpf(11));
            bg.setStroke(Math.max(1, V.dp(1.5f)), V.FOCUS);
            chip.setBackground(bg);
            chip.setTextColor(V.TEXT);
        } else if (active) {
            GradientDrawable bg = V.shape(0x28FFFFFF, 11, 0);
            bg.setStroke(Math.max(1, V.dp(1.1f)), U.alpha(V.accent(), 0.72f));
            chip.setBackground(bg);
            chip.setTextColor(V.TEXT);
        } else {
            GradientDrawable bg = V.shape(0x14FFFFFF, 11, 0);
            bg.setStroke(Math.max(1, V.dp(0.8f)), 0x2EFFFFFF);
            chip.setBackground(bg);
            chip.setTextColor(U.alpha(V.TEXT, 0.72f));
        }
    }

    private void renderPersonCredits(final int token, boolean focusFirst) {
        personCreditsRow.removeAllViews();
        personCreditsScroll.scrollTo(0, 0);
        int pw = V.dp(72), ph = V.dp(104), pad = V.dp(3);
        View firstPoster = null;
        int shown = 0;
        for (int i = 0; i < personAllCredits.size(); i++) {
            final Nuvio.Item cr = personAllCredits.get(i);
            if ("movie".equals(personFilter) && "series".equals(cr.type)) continue;
            if ("series".equals(personFilter) && !"series".equals(cr.type)) continue;
            if ("directing".equals(personFilter) && !cr.directed) continue;
            String sub = !TextUtils.isEmpty(cr.year) ? cr.year + (!TextUtils.isEmpty(cr.rating) ? " \u00b7 " + cr.rating : "")
                    : (!TextUtils.isEmpty(cr.rating) ? cr.rating : cr.channel);
            View cardView = posterTile(cr, pw, ph, pad, null, token);
            LinearLayout col = U.col(act);
            col.setClipChildren(false);
            col.setGravity(Gravity.CENTER_HORIZONTAL);
            col.addView(cardView, new LinearLayout.LayoutParams(pw + pad * 2, ph + pad * 2));
            TextView t = V.text(act, cr.title, 9.5f, 600, V.TEXT);
            t.setSingleLine(true);
            t.setEllipsize(TextUtils.TruncateAt.END);
            t.setGravity(Gravity.CENTER);
            col.addView(t, lp(pw + pad * 2, U.WRAP, 0, 3, 0, 0));
            if (!TextUtils.isEmpty(sub)) {
                TextView s = V.text(act, sub, 8, 400, U.alpha(V.TEXT, 0.58f));
                s.setSingleLine(true);
                s.setEllipsize(TextUtils.TruncateAt.END);
                s.setGravity(Gravity.CENTER);
                col.addView(s, lp(pw + pad * 2, U.WRAP, 0, 1, 0, 0));
            }
            personCreditsRow.addView(col, lp(U.WRAP, U.WRAP, shown == 0 ? 0 : 8, 0, 0, 0));
            if (firstPoster == null) firstPoster = cardView;
            shown++;
        }
        if (focusFirst && !restoreReturnFocus(personCreditsRow) && firstPoster != null) {
            final View fp = firstPoster;
            fp.post(fp::requestFocus);
        }
    }

    // ---------------------------------------------------------------- shared pieces

    private FrameLayout posterTile(final Nuvio.Item rec, int pw, int ph, int pad, final TextView focusCaption, final int token) {
        final FrameLayout wrap = new FrameLayout(act);
        wrap.setFocusable(true);
        wrap.setFocusableInTouchMode(true);
        wrap.setClipChildren(false);
        wrap.setContentDescription(rec.title);

        FrameLayout inner = new FrameLayout(act);
        inner.setBackground(V.shape(0x1EFFFFFF, 9, 0));
        V.round(inner, 9);
        final ImageView iv = V.image(act, ImageView.ScaleType.CENTER_CROP);
        inner.addView(iv, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        final TextView fb = V.text(act, rec.title, 8.5f, 600, U.alpha(V.TEXT, 0.85f));
        fb.setGravity(Gravity.CENTER);
        fb.setMaxLines(3);
        fb.setPadding(V.dp(4), 0, V.dp(4), 0);
        inner.addView(fb, new FrameLayout.LayoutParams(U.MATCH, U.WRAP, Gravity.CENTER));
        String artUrl = !TextUtils.isEmpty(rec.posterTall) ? rec.posterTall : rec.cardArt();
        if (!TextUtils.isEmpty(artUrl)) {
            Img.load(act, artUrl, pw, bm -> {
                if (token == loadToken && bm != null) { iv.setImageBitmap(bm); fb.setVisibility(View.GONE); }
            });
        }
        wrap.addView(inner, new FrameLayout.LayoutParams(pw, ph, Gravity.CENTER));

        final View ring = new View(act);
        GradientDrawable rg = V.shape(0, 12, 0);
        rg.setStroke(V.dp(1.5f), V.FOCUS);
        ring.setBackground(rg);
        ring.setAlpha(0f);
        wrap.addView(ring, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        wrap.setOnFocusChangeListener((v, has) -> {
            wrap.animate().scaleX(has ? 1.07f : 1f).scaleY(has ? 1.07f : 1f).setDuration(150).start();
            ring.animate().alpha(has ? 1f : 0f).setDuration(140).start();
            if (focusCaption != null) focusCaption.animate().alpha(has ? 1f : 0f).setDuration(140).start();
        });
        wrap.setTag(RET + "t:" + rec.type + ":" + (rec.tmdbId > 0 ? Long.toString(rec.tmdbId) : rec.title));
        wrap.setOnClickListener(v -> navigateTo(new NavNode(rec)));
        wrap.setOnKeyListener(STAY_ON_DOWN);
        return wrap;
    }

    private LinearLayout pill(final boolean primary, int iconType, String label, TextView[] labelOut, View.OnClickListener onClick) {
        final LinearLayout p = U.row(act);
        p.setGravity(Gravity.CENTER_VERTICAL);
        p.setPadding(V.dp(14), 0, V.dp(15), 0);
        p.setFocusable(true);
        p.setFocusableInTouchMode(true);
        final GradientDrawable idleBg = V.shape(primary ? 0x26FFFFFF : 0x16FFFFFF, 17, 0);
        idleBg.setStroke(Math.max(1, V.dp(0.9f)), 0x44FFFFFF);
        p.setBackground(idleBg);
        if (iconType >= 0) {
            Icon ic = new Icon(act, iconType);
            p.addView(ic, new LinearLayout.LayoutParams(V.dp(11), V.dp(11)));
        }
        TextView tv = V.text(act, label, 11, 700, V.TEXT);
        if (labelOut != null && labelOut.length > 0) labelOut[0] = tv;
        p.addView(tv, lp(U.WRAP, U.WRAP, iconType >= 0 ? 7 : 0, 0, 0, 0));
        V.tint(p, V.TEXT);
        p.setOnFocusChangeListener((v, has) -> {
            if (has) {
                GradientDrawable foc = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {0x26FFFFFF, 0x6E0C1018});
                foc.setCornerRadius(V.dpf(17));
                foc.setStroke(Math.max(1, V.dp(1.5f)), V.FOCUS);
                p.setBackground(foc);
                V.tint(p, V.TEXT);
            } else {
                p.setBackground(idleBg);
                V.tint(p, U.alpha(V.TEXT, 0.80f));
            }
            p.animate().scaleX(has ? 1.04f : 1f).scaleY(has ? 1.04f : 1f).setDuration(V.FOCUS_MS).start();
        });
        p.setOnClickListener(onClick);
        return p;
    }

    private static String initials(String name) {
        if (TextUtils.isEmpty(name)) return "?";
        String[] parts = name.trim().split("\\s+");
        if (parts.length == 1) return parts[0].substring(0, Math.min(2, parts[0].length())).toUpperCase();
        return ("" + parts[0].charAt(0) + parts[parts.length - 1].charAt(0)).toUpperCase();
    }

    private static LinearLayout.LayoutParams lp(int w, int h, float l, float t, float r, float b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(V.dp(l), V.dp(t), V.dp(r), V.dp(b));
        return p;
    }
}
