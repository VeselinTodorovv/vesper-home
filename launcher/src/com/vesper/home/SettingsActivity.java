package com.vesper.home;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.AppOpsManager;
import android.app.role.RoleManager;
import android.app.usage.StorageStats;
import android.app.usage.StorageStatsManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.StatFs;
import android.provider.Settings;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Two-panel Home settings: floating Liquid Glass category rail + live detail pane. */
public class SettingsActivity extends Activity {
    static final String EXTRA_PHONE_SETUP = "open_phone_setup";
    static final String EXTRA_SETUP_CHECKLIST = "open_setup_checklist";
    static final String EXTRA_PAGE = "open_page";
    private SharedPreferences prefs;

    @Override public boolean dispatchKeyEvent(KeyEvent e) {
        if (U.isNetflixButton(e)) return true;
        return super.dispatchKeyEvent(e);
    }

    /** Category entry for the left navigation rail (pure data, host-testable). */
    static final class Cat {
        final String id, label, subtitle;
        final int icon;
        final boolean personal;
        Cat(String id, String label, int icon, boolean personal, String subtitle) {
            this.id = id;
            this.label = label;
            this.icon = icon;
            this.personal = personal;
            this.subtitle = subtitle;
        }
    }

    static List<Cat> categories(boolean includeSetup) {
        List<Cat> out = new ArrayList<>();
        if (includeSetup) {
            out.add(new Cat("setup", "Setup checklist", Icon.CHECK, false,
                    "Finish TMDB key, default home, Home button and Continue watching in one place."));
        }
        out.add(new Cat("look", "Look & theme", Icon.WALL, true,
                "Theme colours and subtle atmosphere behind your Home artwork."));
        out.add(new Cat("spotlight", "Spotlight & For you", Icon.SUN, true,
                "What the spotlight shows, how often it changes, language and For you picks."));
        out.add(new Cat("profiles", "Profiles", Icon.USER, false,
                "Separate Watchlists, For you, Continue watching, theme & language."));
        out.add(new Cat("layout", "Layout & weather", Icon.SLIDERS, false,
                "Dock layout, posters, artwork mood, content region and weather."));
        out.add(new Cat("sources", "Apps & sources", Icon.APPS, false,
                "TMDB key, default player, Watch Next and hidden items."));
        out.add(new Cat("livetv", "Live TV", Icon.TV, false,
                "TV guide, M3U playlist and the Nuvio Live TV add-on."));
        out.add(new Cat("device", "Device & storage", Icon.STORAGE, false,
                "Storage & caches, Home screen, ad blocking and system tweaks."));
        out.add(new Cat("backup", "Backup & updates", Icon.BACKUP, false,
                "Phone setup & backup (QR), daily update checks and version info."));
        return out;
    }

    static Cat findCategory(String id) {
        for (Cat c : categories(true)) if (c.id.equals(id)) return c;
        return categories(false).get(0);
    }

    static String initialCategory(boolean setupChecklistExtra, String extraPage, int setupDoneCount) {
        if (setupChecklistExtra) return "setup";
        if ("profiles".equals(extraPage) || "add_profile".equals(extraPage)) return "profiles";
        // A new TV opens on the checklist; with one step left (often Default home on a TV that uses the Home button)
        // Settings opens on Look & theme and the checklist waits in the rail with its 3/4.
        if (setupDoneCount < 3) return "setup";
        return "look";
    }

    static boolean isPeekCategory(String catId) {
        return "look".equals(catId);
    }

    static String scopeBadgeText(String catId, boolean multiProfile, String profileName) {
        if (!multiProfile || "profiles".equals(catId)) return "";
        Cat c = findCategory(catId);
        if (c.personal) return "Personal to " + (profileName == null || profileName.isEmpty() ? "profile" : profileName);
        return "Shared on this TV";
    }

    static String detailSubtitleText(String catId, boolean multiProfile, String profileName) {
        Cat c = findCategory(catId);
        if (multiProfile && c.personal && profileName != null && !profileName.isEmpty()) {
            return "Changes here only affect " + profileName + "\u2019s profile.";
        }
        if (multiProfile && !"profiles".equals(catId) && !"setup".equals(catId)) {
            return "Applies to every profile on this TV. " + c.subtitle;
        }
        return c.subtitle;
    }

    private FrameLayout rootView, phoneOverlay, avatarOverlay, railProfileHost;
    private LinearLayout sheet, railCol, railList, detailCol, list;
    private ScrollView railScroll, scroll;
    private View phoneReturnFocus, avatarReturnFocus, statusRow, railProfileBtn, railSleepBtn;
    // Settings views behind the avatar picker, focus-blocked while it's open so the D-pad can't leave it.
    private final List<ViewGroup> avatarBlocked = new ArrayList<>();
    private final List<Integer> avatarSavedFocus = new ArrayList<>();
    private PhoneSetup phoneSetup;
    private GlassMenu glassMenu;
    private final List<Runnable> refreshers = new ArrayList<>();
    private final List<Runnable> railRefreshers = new ArrayList<>();
    private final List<TextView> sectionHeaders = new ArrayList<>();
    private final List<TextView> railPersonalHeaders = new ArrayList<>();
    private final Map<String, View> railCatViews = new HashMap<>();
    private final Map<String, Icon> railCatIcons = new HashMap<>();
    private final Map<String, TextView> railCatLabels = new HashMap<>();
    private final List<View> railFocusOrder = new ArrayList<>();
    private int accent = 0xFFFFB36B;
    private Icon brandMark;
    private String page = "look";
    private boolean showSetupCat;
    private boolean peekActive;
    // True while the rail or the detail pane is being rebuilt: focus that lands on a rail row then is only parked.
    private boolean rebuilding;
    private TextView drawerTitle, detailSubtitle, scopeBadge, peekBadge, helpText, paneHint, connectionLabel, statusValue, railSleepVal;
    private View closeButton;
    private Glass.Panel drawerGlass;
    private final Map<View, String> rowHelp = new HashMap<>();
    private boolean connectionReady, connectionLoading;
    private int connectionTotalCount, connectionNuvioCount;
    private String connectionDetail = "Checking Continue watching access\u2026";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        U.init(this);
        V.init(this);
        prefs = U.prefs(this);
        accent = V.cinemaAccent();
        registerValueGlyphs();

        FrameLayout root = new FrameLayout(this);
        rootView = root;
        View dim = Ui.gradient(this, GradientDrawable.Orientation.RIGHT_LEFT, 0x4204060B, 0x2604060B, 0x1604060B);
        root.addView(dim, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));

        // Floating two-panel Liquid Glass sheet: leaves live Home artwork & dock softly breathing around the edges.
        sheet = U.row(this);
        drawerGlass = new Glass.Panel(sheet, 22f, glassTint(false), 235);
        sheet.setBackground(drawerGlass);
        sheet.setElevation(U.f(16));
        sheet.setClipChildren(false);
        sheet.setClipToPadding(false);
        root.addView(sheet, U.flp(V.dp(824), U.MATCH, Gravity.CENTER, 0, 28, 0, 28));

        // -------- Left Navigation Rail --------
        railCol = U.col(this);
        GradientDrawable railBg = new GradientDrawable();
        railBg.setColor(0x4606090F);
        float rPx = V.dpf(22f);
        railBg.setCornerRadii(new float[] {rPx, rPx, 0, 0, 0, 0, rPx, rPx});
        railCol.setBackground(railBg);
        railCol.setClipChildren(false);
        railCol.setClipToPadding(false);

        LinearLayout railHeader = U.col(this);
        railHeader.setPadding(V.dp(16), V.dp(16), V.dp(14), V.dp(12));
        railHeader.setClipChildren(false);
        railHeader.setClipToPadding(false);

        LinearLayout brandRow = U.row(this);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        brandMark = new Icon(this, Icon.VESPER_STAR); // the brand's evening star, in the current accent (buildRail keeps it in step)
        brandMark.setColor(accent);
        brandMark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        brandRow.addView(brandMark, U.llp(V.dp(12), V.dp(12), 0, 0, 6, 0));
        TextView brand = V.caps(this, "VESPER SETTINGS", 8.5f, 0x99F4F5F7);
        brand.setLetterSpacing(0.16f);
        brandRow.addView(brand, new LinearLayout.LayoutParams(0, U.WRAP, 1));
        TextView verPill = V.text(this, "v" + version(), 8f, 600, 0xB8F4F5F7);
        verPill.setPadding(V.dp(6), V.dp(2), V.dp(6), V.dp(2));
        verPill.setBackground(V.shape(0x16FFFFFF, 6, 0x1EFFFFFF));
        brandRow.addView(verPill);
        railHeader.addView(brandRow, U.llp(U.MATCH, U.WRAP, 0, 0, 0, 10));

        railProfileHost = new FrameLayout(this);
        railProfileHost.setClipChildren(false);
        railProfileHost.setClipToPadding(false);
        railHeader.addView(railProfileHost, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        railCol.addView(railHeader, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        railCol.addView(hairline(0x16FFFFFF), new LinearLayout.LayoutParams(U.MATCH, 1));

        railScroll = new ScrollView(this);
        railScroll.setFocusable(false);
        railScroll.setVerticalScrollBarEnabled(false);
        railScroll.setVerticalFadingEdgeEnabled(true);
        railScroll.setFadingEdgeLength(U.s(26));
        railScroll.setClipToPadding(false);
        railList = U.col(this);
        railList.setPadding(V.dp(10), V.dp(8), V.dp(10), V.dp(10));
        railList.setClipChildren(false);
        railList.setClipToPadding(false);
        railScroll.addView(railList, new FrameLayout.LayoutParams(U.MATCH, U.WRAP));
        railScroll.addOnLayoutChangeListener((v, left, top, right, bottom, ol, ot, or, ob) ->
                v.setClipBounds(new Rect(-V.dp(16), 0, (right - left) + V.dp(16), bottom - top)));
        railCol.addView(railScroll, new LinearLayout.LayoutParams(U.MATCH, 0, 1));

        railCol.addView(hairline(0x16FFFFFF), new LinearLayout.LayoutParams(U.MATCH, 1));

        // Pinned quick footer: Sleep timer + Watch Next connection status
        LinearLayout railFooter = U.col(this);
        railFooter.setPadding(V.dp(10), V.dp(8), V.dp(10), V.dp(11));
        railFooter.setClipChildren(false);
        railFooter.setClipToPadding(false);
        railSleepBtn = buildRailSleepButton();
        railFooter.addView(railSleepBtn, U.llp(U.MATCH, V.dp(30), 0, 0, 0, 6));
        connectionLabel = V.text(this, "Checking Nuvio\u2026", 8f, 400, U.alpha(V.TEXT, 0.56f));
        connectionLabel.setSingleLine(true);
        connectionLabel.setEllipsize(TextUtils.TruncateAt.END);
        connectionLabel.setPadding(V.dp(8), 0, V.dp(4), 0);
        railFooter.addView(connectionLabel, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        railCol.addView(railFooter, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        sheet.addView(railCol, new LinearLayout.LayoutParams(V.dp(258), U.MATCH));
        sheet.addView(hairline(0x1CFFFFFF), new LinearLayout.LayoutParams(1, U.MATCH));

        // -------- Right Detail Pane --------
        detailCol = U.col(this);
        detailCol.setClipChildren(false);
        detailCol.setClipToPadding(false);

        LinearLayout detailHeader = U.row(this);
        detailHeader.setGravity(Gravity.CENTER_VERTICAL);
        detailHeader.setPadding(V.dp(24), V.dp(16), V.dp(18), V.dp(12));
        LinearLayout titleStack = U.col(this);
        LinearLayout titleLine = U.row(this);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);
        drawerTitle = V.text(this, "Look & theme", 15.5f, 700, V.TEXT);
        drawerTitle.setSingleLine(true);
        drawerTitle.setEllipsize(TextUtils.TruncateAt.END);
        titleLine.addView(drawerTitle);
        scopeBadge = V.text(this, "", 8.5f, 600, V.TEXT);
        scopeBadge.setSingleLine(true);
        scopeBadge.setPadding(V.dp(8), V.dp(2), V.dp(8), V.dp(2));
        scopeBadge.setVisibility(View.GONE);
        titleLine.addView(scopeBadge, U.llp(U.WRAP, U.WRAP, 10, 0, 0, 0));
        titleStack.addView(titleLine);

        detailSubtitle = V.text(this, "", 9.2f, 400, U.alpha(V.TEXT, 0.60f));
        detailSubtitle.setSingleLine(true);
        detailSubtitle.setEllipsize(TextUtils.TruncateAt.END);
        titleStack.addView(detailSubtitle, U.llp(U.MATCH, U.WRAP, 0, 2, 0, 0));
        detailHeader.addView(titleStack, new LinearLayout.LayoutParams(0, U.WRAP, 1));

        peekBadge = V.text(this, "Live backdrop preview", 8.5f, 500, U.alpha(V.TEXT, 0.80f));
        peekBadge.setPadding(V.dp(8), V.dp(3), V.dp(8), V.dp(3));
        peekBadge.setBackground(V.shape(0x16FFFFFF, 99, 0x24FFFFFF));
        peekBadge.setVisibility(View.GONE);
        detailHeader.addView(peekBadge, U.llp(U.WRAP, U.WRAP, 8, 0, 8, 0));

        closeButton = drawerButton(Icon.CLOSE, "Close settings", this::finish);
        closeButton.setFocusable(false);
        closeButton.setFocusableInTouchMode(false);
        detailHeader.addView(closeButton, new LinearLayout.LayoutParams(V.dp(24), V.dp(24)));
        detailCol.addView(detailHeader, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        detailCol.addView(hairline(0x14FFFFFF), new LinearLayout.LayoutParams(U.MATCH, 1));

        ScrollView sv = new ScrollView(this);
        sv.setFocusable(false);
        sv.setVerticalScrollBarEnabled(false);
        sv.setVerticalFadingEdgeEnabled(true);
        sv.setFadingEdgeLength(U.s(32));
        sv.setClipToPadding(false);
        list = U.col(this);
        list.setPadding(V.dp(22), V.dp(12), V.dp(22), V.dp(14));
        list.setClipChildren(false);
        list.setClipToPadding(false);
        sv.addView(list, new FrameLayout.LayoutParams(U.MATCH, U.WRAP));
        scroll = sv;
        sv.addOnLayoutChangeListener((v, left, top, right, bottom, ol, ot, or, ob) ->
                v.setClipBounds(new Rect(-V.dp(20), 0, (right - left) + V.dp(20), bottom - top)));
        detailCol.addView(sv, new LinearLayout.LayoutParams(U.MATCH, 0, 1));

        detailCol.addView(hairline(0x14FFFFFF), new LinearLayout.LayoutParams(U.MATCH, 1));

        LinearLayout helpBar = U.row(this);
        helpBar.setGravity(Gravity.CENTER_VERTICAL);
        helpBar.setPadding(V.dp(24), V.dp(6), V.dp(18), V.dp(6));
        GradientDrawable helpBg = new GradientDrawable();
        helpBg.setColor(0x28000000);
        helpBg.setCornerRadii(new float[] {0, 0, 0, 0, rPx, rPx, 0, 0});
        helpBar.setBackground(helpBg);
        helpText = V.text(this, "", 9.2f, 400, U.alpha(V.TEXT, 0.74f));
        helpText.setMaxLines(3);
        helpText.setEllipsize(TextUtils.TruncateAt.END);
        // Messages ("You're on the latest version") take the help text's place for a moment.
        FrameLayout helpFrame = new FrameLayout(this);
        helpFrame.addView(helpText, new FrameLayout.LayoutParams(U.MATCH, U.WRAP, Gravity.CENTER_VERTICAL));
        sayPill = V.text(this, "", 10f, 600, V.TEXT);
        sayPill.setMaxLines(2);
        sayPill.setEllipsize(TextUtils.TruncateAt.END);
        sayPill.setPadding(V.dp(12), V.dp(6), V.dp(12), V.dp(6));
        sayPill.setBackground(V.shape(0xF0141925, 10, 0x40FFFFFF));
        sayPill.setAlpha(0f);
        sayPill.setVisibility(View.INVISIBLE);
        helpFrame.addView(sayPill, new FrameLayout.LayoutParams(U.WRAP, U.WRAP, Gravity.CENTER_VERTICAL | Gravity.START));
        helpBar.addView(helpFrame, new LinearLayout.LayoutParams(0, U.MATCH, 1));
        paneHint = V.text(this, "\u2192 Edit", 8.2f, 500, U.alpha(V.TEXT, 0.62f));
        paneHint.setSingleLine(true);
        paneHint.setPadding(V.dp(8), V.dp(3), V.dp(8), V.dp(3));
        paneHint.setBackground(V.shape(0x14FFFFFF, 6, 0x1EFFFFFF));
        helpBar.addView(paneHint, U.llp(U.WRAP, U.WRAP, 12, 0, 0, 0));
        detailCol.addView(helpBar, new LinearLayout.LayoutParams(U.MATCH, V.dp(58)));

        sheet.addView(detailCol, new LinearLayout.LayoutParams(0, U.MATCH, 1));

        glassMenu = new GlassMenu(this, root);
        setContentView(root);

        boolean openSetupExtra = getIntent() != null && getIntent().getBooleanExtra(EXTRA_SETUP_CHECKLIST, false);
        String ep = getIntent() != null ? getIntent().getStringExtra(EXTRA_PAGE) : null;
        boolean autoAddProfile = "add_profile".equals(ep);
        boolean focusDetailOnEntry = openSetupExtra || "profiles".equals(ep) || autoAddProfile;
        showSetupCat = openSetupExtra || setupDoneCount() < 4;
        page = initialCategory(openSetupExtra, ep, setupDoneCount());

        buildRail();
        selectCategory(page, false);
        V.unclip(sheet);
        if (focusDetailOnEntry) {
            list.post(() -> focusRow(null));
        } else {
            railList.post(() -> focusRailCategory(page));
        }
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_PHONE_SETUP, false)) {
            root.post(this::showPhoneSetup);
        } else if (autoAddProfile) {
            root.post(this::startAddProfile);
        }
    }

    private View hairline(int color) {
        View v = new View(this);
        v.setBackgroundColor(color);
        return v;
    }

    private int glassTint(boolean peek) {
        return U.alpha(U.mix(0xFF0B0F18, accent, 0.08f), peek ? 0.56f : 0.72f);
    }

    private View drawerButton(int type, String label, Runnable action) {
        FrameLayout button = new FrameLayout(this);
        button.setFocusable(true);
        button.setFocusableInTouchMode(true);
        button.setContentDescription(label);
        Icon icon = new Icon(this, type);
        button.addView(icon, U.flp(V.dp(12), V.dp(12), Gravity.CENTER));
        button.setOnFocusChangeListener((view, focused) -> button.setBackground(focused ? V.cinemaSurface(true, 9) : null));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    // Settings' messages show in the help bar under the detail pane, so they never cover a row of settings.
    private TextView sayPill;
    private final Runnable sayHide = () -> {
        if (sayPill == null) return;
        final TextView pill = sayPill;
        pill.animate().cancel();
        pill.animate().alpha(0f).setDuration(180).withEndAction(() -> pill.setVisibility(View.INVISIBLE)).start();
        if (helpText != null) helpText.animate().alpha(1f).setDuration(180).start();
    };

    /** Shows a short message in the help bar; Android's own toast when Settings is closing or a full-screen overlay is up. */
    private void say(CharSequence msg, int duration) {
        if (TextUtils.isEmpty(msg)) return;
        boolean covered = phoneOverlay != null || avatarOverlay != null || (glassMenu != null && glassMenu.isOpen());
        if (sayPill == null || covered || isFinishing() || isDestroyed() || !hasWindowFocus()) {
            Toast.makeText(getApplicationContext(), msg, duration).show();
            return;
        }
        sayPill.setText(msg);
        sayPill.animate().cancel();
        helpText.animate().cancel();
        sayPill.setVisibility(View.VISIBLE);
        sayPill.animate().alpha(1f).setDuration(160).start();
        helpText.animate().alpha(0f).setDuration(120).start();
        U.MAIN.removeCallbacks(sayHide);
        U.MAIN.postDelayed(sayHide, duration == Toast.LENGTH_LONG ? 4000 : 2500);
    }

    private boolean isDescendantOf(View v, ViewGroup parent) {
        if (v == null || parent == null) return false;
        for (View cur = v; cur != null; cur = cur.getParent() instanceof View ? (View) cur.getParent() : null) {
            if (cur == parent) return true;
        }
        return false;
    }

    private boolean isInRail(View v) { return isDescendantOf(v, railCol); }
    private boolean isInDetail(View v) { return isDescendantOf(v, detailCol); }

    @Override public void onBackPressed() {
        if (spotifyOverlay != null) { closeSpotifySignIn(); return; }
        if (traktOverlay != null) { closeTraktSignIn(); return; }
        if (avatarOverlay != null) { closeAvatarOverlay(); return; }
        if (phoneOverlay != null) { closePhoneSetup(); return; }
        if (glassMenu != null && glassMenu.handleBack()) return;
        if (isInDetail(getCurrentFocus())) {
            focusRailCategory(page);
            return;
        }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        U.MAIN.removeCallbacks(sayHide);
        closeAvatarOverlay();
        closePhoneSetup();
        closeTraktSignIn();
        closeSpotifySignIn();
        super.onDestroy();
    }

    @Override protected void onResume() {
        super.onResume();
        if (remeasureOnResume) {
            remeasureOnResume = false;
            if ("device".equals(page)) remeasure();
        }
        if (pendingInstallAfterPerm) {
            pendingInstallAfterPerm = false;
            if (android.os.Build.VERSION.SDK_INT < 26 || getPackageManager().canRequestPackageInstalls()) {
                if (!Updater.launchInstaller(this)) {
                    say("Couldn't open Android's installer \u2014 use Downloader code 4975548", Toast.LENGTH_LONG);
                }
            }
        }
        refreshAll();
        updateConnectionStatus();
        checkForUpdates(false);
    }

    private void refreshAll() {
        for (Runnable r : railRefreshers) r.run();
        for (Runnable r : refreshers) r.run();
    }

    private void build() { build(true); }

    /** Rebuilds rail and current detail category; preserves focus pane unless resetFocus is requested. */
    private void build(boolean resetFocus) {
        final View cur = getCurrentFocus();
        final boolean wasRail = isInRail(cur);
        final Object tag = cur == null ? null : cur.getTag();
        buildRail();
        selectCategory(page, false);
        if (resetFocus) {
            scroll.scrollTo(0, 0);
            railList.post(() -> focusRailCategory(page));
        } else if (wasRail) {
            railList.post(() -> focusRailCategory(page));
        } else {
            list.post(() -> focusRow(tag instanceof String ? (String) tag : null));
        }
    }

    // ------------------------------------------------------------------ Left Navigation Rail

    private View buildRailSleepButton() {
        final LinearLayout row = U.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(V.dp(8), 0, V.dp(8), 0);
        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        row.setTag("Sleep timer");
        row.setBackground(V.shape(0, 10, 0));

        final Icon moon = new Icon(this, Icon.MOON);
        moon.setColor(U.alpha(V.TEXT, 0.72f));
        row.addView(moon, U.llp(V.dp(13), V.dp(13), 0, 0, 8, 0));

        TextView lab = V.text(this, "Sleep timer", 10.5f, 500, U.alpha(V.TEXT, 0.90f));
        row.addView(lab, new LinearLayout.LayoutParams(0, U.WRAP, 1));

        railSleepVal = V.text(this, "Off", 9.5f, 500, U.alpha(V.TEXT, 0.65f));
        railSleepVal.setSingleLine(true);
        railSleepVal.setEllipsize(TextUtils.TruncateAt.END);
        railSleepVal.setMaxWidth(V.dp(116));
        row.addView(railSleepVal, U.llp(U.WRAP, U.WRAP, 6, 0, 0, 0));

        row.setOnFocusChangeListener((v, has) -> {
            v.setBackground(has ? V.cinemaSurface(true, 10) : V.shape(0, 10, 0));
            if (has) {
                helpText.setText("The Shield and TV go to sleep: OK for 30, 60 or 90 minutes or after your film");
                paneHint.setText("OK Cycle  \u00b7  Back Close");
            }
        });
        row.setOnClickListener(v -> {
            nextSleep();
            refreshRailSleep();
        });
        row.setOnKeyListener((v, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_DOWN) return true;
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { focusRow(null); return true; }
            if (code == KeyEvent.KEYCODE_DPAD_UP) return stepRailFocus(row, -1);
            return false;
        });
        return row;
    }

    private void refreshRailSleep() {
        if (railSleepVal == null) return;
        boolean on = Sleep.active(this);
        railSleepVal.setText(on ? Sleep.label(this) : "Off");
        railSleepVal.setTextColor(on ? accent : U.alpha(V.TEXT, 0.62f));
    }

    private void buildRail() {
        boolean was = rebuilding;
        rebuilding = true;
        try {
            // A profile switch, delete or theme change recomputes the accent: the header star follows it
            if (brandMark != null) brandMark.setColor(accent);
            buildRailRows();
        } finally {
            rebuilding = was;
        }
    }

    private void buildRailRows() {
        railList.removeAllViews();
        railProfileHost.removeAllViews();
        railRefreshers.clear();
        railPersonalHeaders.clear();
        railCatViews.clear();
        railCatIcons.clear();
        railCatLabels.clear();
        railFocusOrder.clear();
        railProfileBtn = null;

        final List<Profiles.Profile> people = Profiles.list(this);
        final Profiles.Profile me = Profiles.active(this);
        final boolean several = people.size() > 1 && me != null;

        if (several) {
            final LinearLayout card = U.row(this);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(V.dp(8), V.dp(6), V.dp(8), V.dp(6));
            card.setFocusable(true);
            card.setFocusableInTouchMode(true);
            card.setTag("Active profile");
            card.setBackground(V.shape(0x14FFFFFF, 11, 0x22FFFFFF));

            AvatarArt.AvatarView av = new AvatarArt.AvatarView(this);
            av.bind(this, me);
            av.setRing(true);
            card.addView(av, U.llp(V.dp(28), V.dp(28), 0, 0, 9, 0));

            LinearLayout meta = U.col(this);
            TextView name = V.text(this, me.name, 11.5f, 700, V.TEXT);
            V.ellipsize(name);
            meta.addView(name);
            final TextView sub = V.text(this, "Active \u00b7 " + themeName(), 8.5f, 400, U.alpha(V.TEXT, 0.62f));
            V.ellipsize(sub);
            meta.addView(sub);
            card.addView(meta, new LinearLayout.LayoutParams(0, U.WRAP, 1));

            final TextView pill = V.text(this, "Switch", 8.5f, 600, accent);
            pill.setPadding(V.dp(7), V.dp(3), V.dp(7), V.dp(3));
            pill.setBackground(V.shape(0x1AFFFFFF, 99, 0));
            card.addView(pill, U.llp(U.WRAP, U.WRAP, 6, 0, 0, 0));

            railRefreshers.add(() -> {
                sub.setText("Active \u00b7 " + themeName());
                pill.setTextColor(accent);
            });
            card.setOnFocusChangeListener((v, has) -> {
                v.setBackground(has ? V.cinemaSurface(true, 11) : V.shape(0x14FFFFFF, 11, 0x22FFFFFF));
                if (has) {
                    helpText.setText("Press OK to switch who\u2019s watching on this TV");
                    paneHint.setText("OK Switch  \u00b7  \u2193 Categories");
                }
            });
            card.setOnClickListener(v -> openQuickProfileSwitch());
            card.setOnKeyListener((v, code, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_UP) return true;
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) { focusRow(null); return true; }
                if (code == KeyEvent.KEYCODE_DPAD_DOWN) return stepRailFocus(card, 1);
                return false;
            });
            railProfileHost.addView(card, new FrameLayout.LayoutParams(U.MATCH, U.WRAP));
            railProfileBtn = card;
            railFocusOrder.add(card);
        } else {
            LinearLayout solo = U.row(this);
            solo.setGravity(Gravity.CENTER_VERTICAL);
            solo.setPadding(V.dp(4), V.dp(2), V.dp(4), V.dp(2));
            TextView t = V.text(this, "Single-profile TV", 9.5f, 500, U.alpha(V.TEXT, 0.72f));
            solo.addView(t, new LinearLayout.LayoutParams(0, U.WRAP, 1));
            final TextView hint = V.text(this, "Add in Profiles", 8.5f, 500, accent);
            railRefreshers.add(() -> hint.setTextColor(accent));
            solo.addView(hint);
            railProfileHost.addView(solo, new FrameLayout.LayoutParams(U.MATCH, U.WRAP));
        }

        List<Cat> cats = categories(showSetupCat);
        boolean addedPersonalHdr = false;
        boolean addedSharedHdr = false;
        for (final Cat c : cats) {
            if ("setup".equals(c.id)) {
                railSection("GET STARTED", true);
            } else if (c.personal && !addedPersonalHdr) {
                addedPersonalHdr = true;
                railSection(several ? "FOR " + me.name : "LOOK & HOME", true);
            } else if (!c.personal && !addedSharedHdr) {
                addedSharedHdr = true;
                railSection("THIS TV", false);
            }
            addRailCategoryRow(c);
        }

        railFocusOrder.add(railSleepBtn);
        railRefreshers.add(this::refreshRailSleep);
        refreshRailSleep();
        updateRailSelectionStyle();
    }

    private void railSection(String title, boolean accentTinted) {
        TextView t = V.caps(this, title, 8f, accentTinted ? accent : U.alpha(V.TEXT, 0.48f));
        t.setLetterSpacing(0.15f);
        if (accentTinted) railPersonalHeaders.add(t);
        railList.addView(t, U.llp(U.WRAP, U.WRAP, 10, railList.getChildCount() == 0 ? 2 : 10, 0, 5));
    }

    private void addRailCategoryRow(final Cat c) {
        final LinearLayout row = U.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(V.dp(9), 0, V.dp(9), 0);
        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        row.setTag(c.label);
        row.setBackground(V.shape(0, 10, 0));

        final Icon ic = new Icon(this, c.icon);
        ic.setColor(U.alpha(V.TEXT, 0.62f));
        row.addView(ic, U.llp(V.dp(14), V.dp(14), 0, 0, 9, 0));

        final TextView lab = V.text(this, c.label, 11f, 500, U.alpha(V.TEXT, 0.80f));
        V.ellipsize(lab);
        row.addView(lab, new LinearLayout.LayoutParams(0, U.WRAP, 1));

        final TextView badge = V.text(this, "", 8.5f, 600, U.alpha(V.TEXT, 0.58f));
        badge.setSingleLine(true);
        row.addView(badge, U.llp(U.WRAP, U.WRAP, 6, 0, 0, 0));

        railRefreshers.add(() -> {
            if ("setup".equals(c.id)) {
                badge.setText(setupDoneCount() + "/4");
                badge.setTextColor(setupDoneCount() >= 4 ? accent : U.alpha(V.TEXT, 0.62f));
            } else if ("profiles".equals(c.id)) {
                int n = Profiles.list(this).size();
                badge.setText(n > 1 ? String.valueOf(n) : "Add");
                badge.setTextColor(U.alpha(V.TEXT, 0.55f));
            } else if ("backup".equals(c.id)) {
                badge.setText(hasUpdate() ? "\u25cf" : "");
                badge.setTextColor(accent);
            } else {
                badge.setText("");
            }
        });

        row.setOnFocusChangeListener((v, has) -> {
            if (has && rebuilding) { // only parked here while the panes are rebuilt: don't switch category
                updateRailSelectionStyle();
                return;
            }
            if (has) {
                if (!c.id.equals(page)) {
                    selectCategory(c.id, false);
                } else {
                    updateRailSelectionStyle();
                }
                helpText.setText(c.subtitle);
                paneHint.setText("\u2192 Edit  \u00b7  Back Close");
            } else {
                updateRailSelectionStyle();
            }
        });
        row.setOnClickListener(v -> {
            if (!c.id.equals(page)) selectCategory(c.id, false);
            focusRow(null);
        });
        row.setOnKeyListener((v, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) return true;
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (!c.id.equals(page)) selectCategory(c.id, false);
                focusRow(null);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP) return stepRailFocus(row, -1);
            if (code == KeyEvent.KEYCODE_DPAD_DOWN) return stepRailFocus(row, 1);
            return false;
        });

        railCatViews.put(c.id, row);
        railCatIcons.put(c.id, ic);
        railCatLabels.put(c.id, lab);
        railFocusOrder.add(row);
        railList.addView(row, U.llp(U.MATCH, V.dp(32), 0, 1, 0, 1));
    }

    private boolean stepRailFocus(View current, int delta) {
        int idx = railFocusOrder.indexOf(current);
        if (idx < 0) return false;
        int next = idx + delta;
        if (next < 0 || next >= railFocusOrder.size()) return true; // stay cleanly inside the rail
        railFocusOrder.get(next).requestFocus();
        return true;
    }

    private void updateRailSelectionStyle() {
        for (Map.Entry<String, View> e : railCatViews.entrySet()) {
            String id = e.getKey();
            View v = e.getValue();
            boolean selected = id.equals(page);
            boolean focused = v.hasFocus();
            if (focused) v.setBackground(V.cinemaSurface(true, 10));
            else if (selected) v.setBackground(V.shape(0x18FFFFFF, 10, 0x26FFFFFF));
            else v.setBackground(V.shape(0, 10, 0));

            Icon ic = railCatIcons.get(id);
            if (ic != null) ic.setColor(selected || focused ? accent : U.alpha(V.TEXT, 0.58f));
            TextView lab = railCatLabels.get(id);
            if (lab != null) lab.setTextColor(selected || focused ? 0xFFFFFFFF : U.alpha(V.TEXT, 0.76f));
        }
    }

    private void focusRailCategory(String catId) {
        View target = railCatViews.get(catId);
        if (target == null && !railFocusOrder.isEmpty()) target = railFocusOrder.get(0);
        if (target != null) target.requestFocus();
    }

    private void openQuickProfileSwitch() {
        final List<Profiles.Profile> all = Profiles.list(this);
        final String curId = Profiles.activeId(this);
        String[] labels = new String[all.size() + 1];
        int sel = 0;
        for (int i = 0; i < all.size(); i++) {
            Profiles.Profile pr = all.get(i);
            boolean cur = pr.id.equals(curId);
            if (cur) sel = i;
            labels[i] = (cur ? "\u2713  " : "") + pr.name;
        }
        labels[all.size()] = "Manage profiles\u2026";
        glassMenu.show("Switch profile", labels, sel, which -> {
            if (which == all.size()) {
                selectCategory("profiles", true);
                return;
            }
            Profiles.Profile picked = all.get(which);
            if (!picked.id.equals(curId) && Profiles.switchTo(this, picked.id)) {
                V.loadTheme(this);
                V.artAccent = null;
                accent = V.cinemaAccent();
                drawerGlass.setGlassTint(glassTint(peekActive));
                say("Switched to " + picked.name, Toast.LENGTH_SHORT);
                build(false);
            }
        });
    }

    // ------------------------------------------------------------------ Right Detail Pane

    private void selectCategory(String catId, boolean focusDetail) {
        page = catId;
        if ("setup".equals(catId) && !showSetupCat) {
            showSetupCat = true;
            buildRail();
        }
        updateRailSelectionStyle();
        updatePeekMode();

        Cat cat = findCategory(catId);
        List<Profiles.Profile> people = Profiles.list(this);
        Profiles.Profile me = Profiles.active(this);
        boolean several = people.size() > 1 && me != null;
        String myName = me == null ? "" : me.name;

        drawerTitle.setText(cat.label);
        detailSubtitle.setText(detailSubtitleText(catId, several, myName));
        String badge = scopeBadgeText(catId, several, myName);
        if (badge.isEmpty()) {
            scopeBadge.setVisibility(View.GONE);
        } else {
            scopeBadge.setVisibility(View.VISIBLE);
            scopeBadge.setText(badge);
            if (cat.personal) {
                scopeBadge.setTextColor(accent);
                scopeBadge.setBackground(V.shape(U.alpha(accent, 0.16f), 99, U.alpha(accent, 0.42f)));
            } else {
                scopeBadge.setTextColor(U.alpha(V.TEXT, 0.78f));
                scopeBadge.setBackground(V.shape(0x14FFFFFF, 99, 0x24FFFFFF));
            }
        }

        buildDetail();
        if (focusDetail) {
            list.post(() -> focusRow(null));
        }
    }

    private void updatePeekMode() {
        boolean wantPeek = isPeekCategory(page);
        peekActive = wantPeek;
        peekBadge.setVisibility(wantPeek ? View.VISIBLE : View.GONE);
        // Only the glass gets lighter: moving the whole sheet made it jump sideways every time the rail passed Look.
        drawerGlass.setGlassTint(glassTint(wantPeek));
    }

    /**
     * Rebuilds the detail pane. Removing the focused row makes Android hand focus to the first focusable view on
     * screen, which on a one-profile TV is a rail category, and its focus listener would switch category halfway
     * through this rebuild. So focus is parked on this category's rail row first; callers put it back on the row
     * they want afterwards (build(false), redrawStorage and the profile actions all do).
     */
    private void buildDetail() {
        boolean was = rebuilding;
        rebuilding = true;
        try {
            View park = railCatViews.get(page);
            if (park != null && isInDetail(getCurrentFocus())) park.requestFocus();
            buildDetailRows();
        } finally {
            rebuilding = was;
        }
    }

    private void buildDetailRows() {
        list.removeAllViews();
        refreshers.clear();
        sectionHeaders.clear();
        rowHelp.clear();
        statusValue = null;
        statusRow = null;

        if ("setup".equals(page)) {
            buildSetupChecklist();
        } else if ("look".equals(page)) {
            buildLook();
        } else if ("spotlight".equals(page)) {
            buildSpotlight();
        } else if ("profiles".equals(page)) {
            buildProfiles();
        } else if ("layout".equals(page)) {
            buildLayoutWeather();
        } else if ("sources".equals(page)) {
            buildSources();
        } else if ("livetv".equals(page)) {
            buildLiveTv();
        } else if ("device".equals(page)) {
            buildDevice();
        } else {
            buildBackupUpdates();
        }
        refreshAll();
        V.unclip(list);
        scroll.scrollTo(0, 0);
    }

    /** Look & theme: visual 4x2 Theme swatch grid + visual 4x2 Atmosphere pill grid (100% per-profile). */
    private void buildLook() {
        Profiles.Profile me = Profiles.active(this);
        final boolean several = Profiles.list(this).size() > 1 && me != null;
        final String who = several ? me.name : "this TV";

        // Section header with live current theme label
        final TextView themeVal = sectionWithValue("THEME", themeName());
        final View[] themeTiles = new View[V.THEMES.length];
        final View[] atmoTiles = new View[8];

        LinearLayout themeGrid = U.col(this);
        themeGrid.setClipChildren(false);
        themeGrid.setClipToPadding(false);
        int cols = 4;
        for (int r = 0; r < 2; r++) {
            LinearLayout row = U.row(this);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            for (int c = 0; c < cols; c++) {
                final int idx = r * cols + c;
                final String[] th = V.THEMES[idx];
                final int col = c, rowIdx = r;
                final LinearLayout tile = U.row(this);
                tile.setGravity(Gravity.CENTER_VERTICAL);
                tile.setPadding(V.dp(9), V.dp(7), V.dp(8), V.dp(7));
                tile.setFocusable(true);
                tile.setFocusableInTouchMode(true);
                tile.setTag("Theme:" + th[0]);

                View dot = new View(this);
                int thAccent = android.graphics.Color.parseColor(th[3]);
                int thBg = android.graphics.Color.parseColor(th[2]);
                GradientDrawable dotBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[] {thAccent, thBg});
                dotBg.setShape(GradientDrawable.OVAL);
                dotBg.setStroke(Math.max(1, V.dp(0.8f)), 0x55FFFFFF);
                dot.setBackground(dotBg);
                tile.addView(dot, U.llp(V.dp(15), V.dp(15), 0, 0, 8, 0));

                final TextView name = V.text(this, th[1], 10.5f, 500, V.TEXT);
                V.ellipsize(name);
                tile.addView(name, new LinearLayout.LayoutParams(0, U.WRAP, 1));

                final Runnable styleTile = () -> {
                    boolean sel = th[0].equals(prefs.getString("theme", "ember"));
                    boolean foc = tile.hasFocus();
                    if (foc) tile.setBackground(V.cinemaSurface(true, 10));
                    else if (sel) {
                        GradientDrawable g = V.shape(0x22FFFFFF, 10, thAccent);
                        g.setStroke(Math.max(2, V.dp(1.3f)), thAccent);
                        tile.setBackground(g);
                    } else tile.setBackground(V.shape(0x0EFFFFFF, 10, 0x1AFFFFFF));
                    name.setTextColor(sel || foc ? 0xFFFFFFFF : U.alpha(V.TEXT, 0.78f));
                };
                refreshers.add(styleTile);

                tile.setOnFocusChangeListener((v, has) -> {
                    styleTile.run();
                    if (has) {
                        helpText.setText("Theme " + th[1] + ": press OK to tint the glass and accents for " + who + ".");
                        paneHint.setText(col == 0 ? "OK Apply  \u00b7  \u2190 Categories" : "OK Apply  \u00b7  Back Categories");
                    }
                });
                tile.setOnClickListener(v -> {
                    applyTheme(th[0]);
                    themeVal.setText(themeName());
                });
                tile.setOnKeyListener((v, code, e) -> {
                    if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                        if (col == 0) focusRailCategory(page);
                        else themeTiles[idx - 1].requestFocus();
                        return true;
                    }
                    if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        if (col < cols - 1) themeTiles[idx + 1].requestFocus();
                        return true;
                    }
                    if (code == KeyEvent.KEYCODE_DPAD_UP) {
                        if (rowIdx == 1) themeTiles[idx - cols].requestFocus();
                        return true;
                    }
                    if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                        if (rowIdx == 0) themeTiles[idx + cols].requestFocus();
                        else atmoTiles[col].requestFocus();
                        return true;
                    }
                    return false;
                });

                themeTiles[idx] = tile;
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, V.dp(34), 1);
                if (c > 0) tp.leftMargin = V.dp(7);
                row.addView(tile, tp);
            }
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
            if (r > 0) rp.topMargin = V.dp(7);
            themeGrid.addView(row, rp);
        }
        list.addView(themeGrid, U.llp(U.MATCH, U.WRAP, 0, 0, 0, 6));
        refreshers.add(() -> { themeVal.setText(themeName()); themeVal.setTextColor(accent); });

        // Atmosphere 4x2 pill grid
        final int[] atmoVals = {AtmosphereView.MODE_OFF, AtmosphereView.MODE_LIVE_WEATHER, AtmosphereView.MODE_SPECIAL_DAYS,
                AtmosphereView.MODE_CHRISTMAS, AtmosphereView.MODE_STORM, AtmosphereView.MODE_COSY,
                AtmosphereView.MODE_CINEMA, AtmosphereView.MODE_AUTUMN};
        final String[] atmoLabels = {"Off", "Live Weather", "Special Days", "Christmas", "Storm", "Cosy", "Cinema Night", "Autumn"};
        final TextView atmoVal = sectionWithValue("ATMOSPHERE", "");

        LinearLayout atmoGrid = U.col(this);
        atmoGrid.setClipChildren(false);
        atmoGrid.setClipToPadding(false);
        for (int r = 0; r < 2; r++) {
            LinearLayout row = U.row(this);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            for (int c = 0; c < cols; c++) {
                final int idx = r * cols + c;
                final int mode = atmoVals[idx];
                final String lab = atmoLabels[idx];
                final int col = c, rowIdx = r;

                final TextView pill = V.text(this, lab, 10f, 600, V.TEXT);
                pill.setGravity(Gravity.CENTER);
                pill.setSingleLine(true);
                pill.setEllipsize(TextUtils.TruncateAt.END);
                pill.setPadding(V.dp(6), 0, V.dp(6), 0);
                pill.setFocusable(true);
                pill.setFocusableInTouchMode(true);
                pill.setTag("Atmosphere:" + lab);

                final Runnable stylePill = () -> {
                    boolean sel = prefs.getInt(U.P_ATMOSPHERE, AtmosphereView.MODE_OFF) == mode;
                    boolean foc = pill.hasFocus();
                    if (sel && foc) {
                        GradientDrawable g = V.shape(accent, 10, 0xFFFFFFFF);
                        g.setStroke(Math.max(2, V.dp(1.8f)), 0xFFFFFFFF);
                        pill.setBackground(g);
                        pill.setTextColor(V.INK);
                    } else if (sel) {
                        pill.setBackground(V.shape(accent, 10, accent));
                        pill.setTextColor(V.INK);
                    } else if (foc) {
                        pill.setBackground(V.cinemaSurface(true, 10));
                        pill.setTextColor(0xFFFFFFFF);
                    } else {
                        pill.setBackground(V.shape(0x0EFFFFFF, 10, 0x1AFFFFFF));
                        pill.setTextColor(U.alpha(V.TEXT, 0.80f));
                    }
                };
                refreshers.add(stylePill);

                pill.setOnFocusChangeListener((v, has) -> {
                    stylePill.run();
                    if (has) {
                        String h = mode == AtmosphereView.MODE_LIVE_WEATHER && !prefs.getBoolean("weather", true)
                                ? "Turn on Weather under Layout & weather to follow your local forecast"
                                : "Optional weather and seasonal effects drifting behind your Home artwork";
                        helpText.setText(h);
                        paneHint.setText(col == 0 ? "OK Select  \u00b7  \u2190 Categories" : "OK Select  \u00b7  Back Categories");
                    }
                });
                pill.setOnClickListener(v -> {
                    prefs.edit().putInt(U.P_ATMOSPHERE, mode).apply();
                    refreshAll();
                });
                pill.setOnKeyListener((v, code, e) -> {
                    if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                    if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                        if (col == 0) focusRailCategory(page);
                        else atmoTiles[idx - 1].requestFocus();
                        return true;
                    }
                    if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        if (col < cols - 1) atmoTiles[idx + 1].requestFocus();
                        return true;
                    }
                    if (code == KeyEvent.KEYCODE_DPAD_UP) {
                        if (rowIdx == 0) themeTiles[cols + col].requestFocus();
                        else atmoTiles[idx - cols].requestFocus();
                        return true;
                    }
                    if (code == KeyEvent.KEYCODE_DPAD_DOWN) {
                        if (rowIdx == 0) atmoTiles[idx + cols].requestFocus();
                        return true;
                    }
                    return false;
                });

                atmoTiles[idx] = pill;
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, V.dp(32), 1);
                if (c > 0) tp.leftMargin = V.dp(7);
                row.addView(pill, tp);
            }
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
            if (r > 0) rp.topMargin = V.dp(7);
            atmoGrid.addView(row, rp);
        }
        list.addView(atmoGrid, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));
        refreshers.add(() -> {
            int cur = prefs.getInt(U.P_ATMOSPHERE, AtmosphereView.MODE_OFF);
            int idx = indexOf(atmoVals, cur);
            Label fn = labelFns.get(U.P_ATMOSPHERE);
            atmoVal.setText(fn != null ? fn.of(cur, atmoLabels[idx]) : atmoLabels[idx]);
            atmoVal.setTextColor(accent);
        });
    }

    private TextView sectionWithValue(String title, String initialValue) {
        LinearLayout row = U.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = V.caps(this, title, 8.5f, accent);
        t.setLetterSpacing(0.14f);
        sectionHeaders.add(t);
        row.addView(t, new LinearLayout.LayoutParams(0, U.WRAP, 1));
        TextView val = V.text(this, initialValue, 9.5f, 600, accent);
        val.setSingleLine(true);
        row.addView(val);
        list.addView(row, U.llp(U.MATCH, U.WRAP, 2, list.getChildCount() == 0 ? 0 : 14, 2, 8));
        return val;
    }

    /** Spotlight & For you: all of it follows the profile. */
    private void buildSpotlight() {
        section("SPOTLIGHT");
        choice("Spotlight shows", "Choose films, series or both for Home", U.P_SPOT_TYPE, 0,
                new int[] {0, 1, 2}, new String[] {"Films & series", "Films", "Series"});
        choice("Minimum rating", "Keep lower-rated titles out of the spotlight", U.P_SPOT_MIN_RATING, 65,
                new int[] {0, 60, 65, 70, 75}, new String[] {"Any", "6.0+ \u2605", "6.5+ \u2605", "7.0+ \u2605", "7.5+ \u2605"});
        choice("Change title every", U.P_HERO_SECS, 12,
                new int[] {8, 12, 20, 30, 60}, new String[] {"8 s", "12 s", "20 s", "30 s", "1 min"});
        choice("New titles every", "How often the spotlight picks a fresh batch of titles", U.P_SPOT_REFRESH, 360,
                new int[] {60, 180, 360, 720, 1440}, new String[] {"1 hour", "3 hours", "6 hours", "12 hours", "Daily"});
        action("Content language", "Language for TMDB titles, descriptions, logos and search (falls back to English if unavailable)",
                this::contentLangLabel, this::pickContentLang);
        toggle("Mix For you in spotlight", "Weave personalized picks from what you watch and save into the Home spotlight", U.P_SPOT_MIX_FY, true);
        section("FOR YOU");
        toggle("For you picks", "Show personalized TMDB recommendations alongside your Watchlist (built on your TV)", U.P_FY_ON, true);
    }

    /** Layout, artwork mood, content region and weather (shared across profiles). */
    private void buildLayoutWeather() {
        section("LAYOUT");
        toggle("Cinema Dock layout", "Floating glass dock; press Down for Continue watching and services", U.P_CINEMA_DOCK, true);
        final View appsFirst = toggle("Apps row first", "In Classic layout, put apps above streaming services", U.P_APPS_FIRST, true);
        choice("Poster labels", "Show title and year when a poster has focus", U.P_POSTER_LABELS, 1,
                new int[] {0, 1, 2}, new String[] {"Off", "Focused", "Always"});
        choice("Screen edge margin", "edge", 64, new int[] {48, 64, 80, 96},
                new String[] {"Small", "Medium", "Large", "Extra large"});
        toggle("24-hour clock", "Show 13:00 instead of 1:00 PM", U.P_CLOCK_24H, true);
        section("ARTWORK");
        toggle("Colours from artwork", "Subtle artwork colour across the glass and section labels", "art_colours", true);
        toggle("Brighter service backdrops", "Show service poster walls with a lighter shade", U.P_BRIGHT_SVC, false);
        toggle("Evening mode", "After sunset the artwork dims and warms and the spotlight slows down", "evening", true);
        final View ambientArt = toggle("Art-Frame backdrop rotation", "In Ambient mode, crossfade cinema stills every 60 seconds", U.P_AMBIENT_ART, true);
        final View ambientClock = toggle("Clock in ambient mode", "A dimmed, gently shifting clock and weather while idle", U.P_AMBIENT_CLOCK, true);
        section("REGION & WEATHER");
        action("Content region", "Local releases, titles made there and what streams there, in the spotlight and service pages (needs a TMDB key)",
                this::contentRegionLabel, this::pickContentRegion);
        toggle("Weather", "Temperature next to the clock", "weather", true);
        final View tempUnit = boolChoice("Temperature", "Choose Celsius (\u00b0C) or Fahrenheit (\u00b0F) for weather", U.P_TEMP_F, false, "\u00b0C", "\u00b0F");
        final View weatherLoc = action("Weather location", "Set your city manually if automatic IP location isn't working, or use Automatic",
                () -> Weather.locationValue(prefs), this::chooseWeatherLocation);
        refreshers.add(() -> {
            appsFirst.setVisibility(prefs.getBoolean(U.P_CINEMA_DOCK, true) ? View.GONE : View.VISIBLE);
            boolean ambient = prefs.getInt(U.P_AMBIENT_MIN, 0) > 0;
            ambientArt.setVisibility(ambient ? View.VISIBLE : View.GONE);
            ambientClock.setVisibility(ambient ? View.VISIBLE : View.GONE);
            boolean wxOn = prefs.getBoolean("weather", true);
            tempUnit.setVisibility(wxOn ? View.VISIBLE : View.GONE);
            weatherLoc.setVisibility(wxOn ? View.VISIBLE : View.GONE);
        });
    }

    private void buildSources() {
        section("SETUP & ICONS");
        action("Setup checklist", "Check TMDB key, default home, Home button and Nuvio in one place",
                () -> setupDoneCount() + " / 4 done", () -> selectCategory("setup", true));
        action("Phone setup (QR)", "Set up TMDB, weather city, custom app icons, your Live TV playlist or add-on, or NextDNS over Wi-Fi",
                () -> "QR \u203a", this::showPhoneSetup);
        action("TMDB API key", "Paste either TMDB's short 32-char API Key or long Read Access Token",
                () -> {
                    String m = PhoneSetup.maskSecret(prefs.getString("tmdb_key", ""));
                    return m.isEmpty() ? "Not set" : m;
                }, this::editTmdbOnTv);
        section("TRAKT");
        Profiles.Profile activeProf = Profiles.active(this);
        String profLabel = (activeProf != null && Profiles.list(this).size() > 1)
                ? "Trakt (" + activeProf.name + ")" : "Trakt";
        action(profLabel, "Sign this profile into Trakt via QR device code (tokens are stored per profile)",
                this::traktStatusLabel, this::onTraktRowClick);
        section("SPOTIFY & NOW PLAYING");
        String spLabel = (activeProf != null && Profiles.list(this).size() > 1)
                ? "Spotify (" + activeProf.name + ")" : "Spotify";
        action(spLabel, "Sign this profile into Spotify via QR PKCE (tokens are stored per profile)",
                this::spotifyStatusLabel, this::onSpotifyRowClick);
        action("Now Playing access",
                "Uses MediaSessionManager only for Spotify (never reads notification contents). ADB: "
                        + MediaBridgeService.ADB_GRANT_CMD,
                this::mediaBridgeStatusLabel, this::onMediaBridgeRowClick);
        toggle("Spotify Lyrics Ambient",
                "Show Hi-Fi vinyl & synced lyrics after 20s idle while Spotify plays (independent of cinema ambient)",
                U.P_LYRICS_AMBIENT, true);
        section("PLAYERS & WATCH NEXT");
        action("Player app", "Default app for opening titles (Auto, any installed Nuvio fork, or Stremio)",
                () -> Glyphs.with(Glyphs.appIcon(this, U.playerPkg(this), U.s(15)), playerChoiceLabel()), this::pickPlayerChoice);
        toggle("Fill in from other apps", "Add available titles from YouTube, Prime Video and other apps", U.P_HERO_FILL, true);
        action("Show hidden Continue watching", "Restore titles you hid from Continue watching",
                () -> hiddenCwCount() + " hidden", this::unhideAllContinue);
        action("Show hidden For you titles", "Restore titles you marked Not interested",
                () -> ForYou.hiddenCount(this) + " hidden", this::unhideAllForYou);
        buildNuvioStatus();
        section("APPS & SERVICES");
        action("Show hidden apps again", () -> hiddenCount() + " hidden", this::unhideAll);
        action("Show hidden services again", () -> hiddenServicesCount() + " hidden", this::unhideAllServices);
    }

    private void buildLiveTv() {
        section("LIVE TV");
        action("Open TV guide", "Channels and listings from your playlist or Live TV addon", () -> "\u203a", () -> startActivity(new Intent(this, GuideActivity.class)));
        // never shows the link itself: playlist links usually contain a login
        final LinearLayout plRow = action("My playlist", playlistHelp(), this::playlistValue, this::playlistMenu);
        refreshers.add(() -> {
            String h = playlistHelp();
            rowHelp.put(plRow, h);
            if (plRow.hasFocus()) helpText.setText(h);
        });
        action("Install Live TV in Nuvio", "Adds the addon with the TV GUIDE link to the Nuvio profile in use", () -> "\u203a", this::installLiveTv);
    }

    private void buildDevice() {
        buildStorageSection();
        section(U.isXgimi() ? "PROJECTOR CHANGES" : "DEVICE CHANGES");
        action("Home screen", () -> {
            if (vesperIsHome()) return "Vesper";
            String pkg = getPackageName();
            return hasAccessibilityService(currentA11y(), pkg, pkg + ".HomeButtonService") && a11yEnabled()
                    ? "Vesper (Home button)" : "Google TV";
        }, () -> {
            final String pkg = getPackageName();
            final String cls = pkg + ".HomeButtonService";
            if (vesperIsHome()) {
                confirmRun("Go back to the Google TV home screen?",
                        "Turns Google's home and its recommendations back on and makes it the home screen. "
                                + "Vesper stays installed: open it from your apps any time to switch back.",
                        () -> {
                            String remaining = removeAccessibilityService(currentA11y(), pkg, cls);
                            String a11yCmd = remaining.isEmpty()
                                    ? "settings delete secure enabled_accessibility_services; settings put secure accessibility_enabled 0"
                                    : "settings put secure enabled_accessibility_services " + shellQuote(remaining);
                            return "pm enable " + TVLAUNCHER + "; pm enable " + TVREC
                                    + "; cmd package set-home-activity " + TVLAUNCHER + "/.MainActivity; " + a11yCmd
                                    + "; am start -a android.intent.action.MAIN -c android.intent.category.HOME";
                        },
                        () -> !vesperIsHome() && !hasAccessibilityService(currentA11y(), pkg, cls),
                        null);
            } else {
                confirmRun("Make Vesper your home screen?",
                        "Sets Vesper as your default home and enables the Home-button service. "
                                + "Google's launcher stays enabled in the background so uninstalling Vesper is always safe.",
                        () -> {
                            String updated = addAccessibilityService(currentA11y(), pkg, cls);
                            return "pm enable " + TVLAUNCHER
                                    + "; cmd package set-home-activity " + pkg + "/.HomeActivity"
                                    + "; settings put secure enabled_accessibility_services " + shellQuote(updated)
                                    + "; settings put secure accessibility_enabled 1"
                                    + "; am start -a android.intent.action.MAIN -c android.intent.category.HOME -p " + pkg;
                        },
                        () -> vesperIsHome() && hasAccessibilityService(currentA11y(), pkg, cls) && a11yEnabled(),
                        null);
            }
        });
        action("Ad & tracker blocking", () -> dnsOn() ? "On \u00b7 NextDNS" : "Off", () -> {
            final boolean on = dnsOn();
            final String prof = NextDnsStats.profile(this);
            if (!on && !U.isValidNextDnsId(prof)) {
                say("Set a valid NextDNS profile ID first", Toast.LENGTH_LONG);
                return;
            }
            final String host = prof + ".dns.nextdns.io";
            confirmRun(on ? "Turn off ad & tracker blocking?" : "Turn ad & tracker blocking back on?",
                    on ? "This device goes back to its normal DNS. Ads and trackers will load again."
                       : "Lookups are encrypted and filtered by your NextDNS profile again.",
                    () -> on ? "settings delete global private_dns_mode; settings delete global private_dns_specifier"
                             : "settings put global private_dns_specifier " + host + "; settings put global private_dns_mode hostname",
                    () -> on ? !dnsOn() : (dnsOn() && host.equals(Settings.Global.getString(getContentResolver(), "private_dns_specifier"))),
                    null);
        });
        if (U.isXgimi()) {
            action("Power button", () -> fullOff() ? "Full shutdown \u00b7 logo on every start" : "Quick standby", () -> {
                final boolean full = fullOff();
                confirmRun(full ? "Switch Power Off to quick standby?" : "Make Power Off a full shutdown?",
                        full ? "Turning on takes about 2 seconds. The XGIMI logo only plays after a full start (XGIMI does one on every 15th power-off)."
                             : "Every Power Off uses XGIMI's own shutdown (cover closes). The XGIMI logo plays each time, but starting takes about 30\u201340 seconds.",
                        () -> full ? "settings delete system power_key_definition" : "settings put system power_key_definition 1",
                        () -> full ? !fullOff() : fullOff(),
                        null);
            });
        }
        if (U.isShield()) {
            switchRow("Disable Netflix button", "The remote's Netflix button keeps you where you are instead of opening Netflix",
                    this::netflixButtonOff, this::toggleNetflixButton);
        }
        action("Animation speed", () -> fastAnim() ? "Fast (0.5\u00d7)" : "Normal", () -> {
            final boolean fast = fastAnim();
            confirmRun(fast ? "Back to normal animation speed?" : "Use fast animations?",
                    "Changes how quickly menus and screens animate in every app.",
                    () -> fast ? "settings put global window_animation_scale 1.0; settings put global transition_animation_scale 1.0; settings delete global animator_duration_scale"
                               : "settings put global window_animation_scale 0.5; settings put global transition_animation_scale 0.5; settings put global animator_duration_scale 0.5",
                    () -> fast ? !fastAnim() : fastAnim(),
                    null);
        });
        action("Google TV recommendations", () -> enabled(TVREC) ? "On" : "Off", () -> {
            final boolean on = enabled(TVREC);
            confirmRun(on ? "Turn off Google TV recommendations?" : "Turn Google TV recommendations back on?",
                    "A background service only Google's home screen uses. Off saves memory.",
                    () -> (on ? "pm disable-user --user 0 " : "pm enable ") + TVREC,
                    () -> on ? !enabled(TVREC) : enabled(TVREC),
                    null);
        });

        section("GENERAL");
        action("Default home app (no PC)", "Use Android's built-in chooser so your TV boots into Vesper without Network debugging",
                () -> vesperIsHome() ? "Vesper" : "Set \u203a", this::requestDefaultHomeRole);
        action("Home button (Accessibility)", "Turn on Vesper Home button under Accessibility so the remote Home button opens Vesper (no PC needed)",
                () -> vesperA11yOn() ? "On" : "Open \u203a", this::openGuidedAccessibility);
        choice("Ambient mode after", "Set to Never to let your Shield launch Aerial Views directly", U.P_AMBIENT_MIN, 0,
                new int[] {0, 5, 10, 20, 30}, new String[] {"Never", "5 min", "10 min", "20 min", "30 min"});
        action("Network", "Wi-Fi and Ethernet settings", () -> "\u203a", () -> {
            if (!Apps.start(this, new Intent(Settings.ACTION_WIFI_SETTINGS))) Apps.start(this, new Intent(Settings.ACTION_SETTINGS));
        });
        action(U.isXgimi() ? "Projector settings" : U.isShield() ? "Shield settings" : "System settings",
                U.isXgimi() ? "Picture, keystone, 3D, sound" : "Display, sound, network and apps",
                () -> "\u203a",
                () -> Apps.start(this, new Intent(Settings.ACTION_SETTINGS)));
        action("Uninstall Vesper", "Safely restores Google's home screen and accessibility first, then opens Android's uninstall screen",
                () -> "\u203a", this::uninstallVesperSafely);
    }

    private void buildBackupUpdates() {
        section("PHONE SETUP & BACKUP");
        // Highlighted QR setup & backup card
        final LinearLayout card = U.row(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(V.dp(14), V.dp(12), V.dp(14), V.dp(12));
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        card.setTag("Phone setup & backup");
        card.setBackground(V.shape(0x14FFFFFF, 14, 0x22FFFFFF));

        FrameLayout icBox = new FrameLayout(this);
        icBox.setBackground(V.shape(0x18FFFFFF, 10, 0x26FFFFFF));
        Icon ic = new Icon(this, Icon.BACKUP);
        ic.setColor(accent);
        icBox.addView(ic, U.flp(V.dp(18), V.dp(18), Gravity.CENTER));
        card.addView(icBox, U.llp(V.dp(36), V.dp(36), 0, 0, 12, 0));

        LinearLayout copy = U.col(this);
        TextView title = V.text(this, "Phone setup & backup (QR)", 12f, 600, V.TEXT);
        copy.addView(title);
        TextView desc = V.text(this, "Export or restore a single backup file, upload profile photos & icons, or paste TMDB & Live TV links", 9.2f, 400, U.alpha(V.TEXT, 0.68f));
        desc.setMaxLines(2);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        copy.addView(desc, U.llp(U.MATCH, U.WRAP, 0, 2, 0, 0));
        card.addView(copy, new LinearLayout.LayoutParams(0, U.WRAP, 1));

        final TextView qrLab = V.text(this, TextUtils.isEmpty(prefs.getString("tmdb_key", "")) ? "Set up \u203a" : "QR \u203a", 10.5f, 600, accent);
        card.addView(qrLab, U.llp(U.WRAP, U.WRAP, 10, 0, 0, 0));
        refreshers.add(() -> {
            ic.setColor(accent);
            qrLab.setTextColor(accent);
            qrLab.setText(TextUtils.isEmpty(prefs.getString("tmdb_key", "")) ? "Set up \u203a" : "QR \u203a");
        });
        rowHelp.put(card, "Scan a QR code on your phone over Wi-Fi to back up or restore all settings, profiles, watchlists and avatar photos.");
        card.setOnFocusChangeListener((v, has) -> {
            v.setBackground(has ? V.cinemaSurface(true, 14) : V.shape(0x14FFFFFF, 14, 0x22FFFFFF));
            if (has) {
                helpText.setText(rowHelp.get(card));
                paneHint.setText("OK Open QR  \u00b7  \u2190 Categories");
            }
        });
        card.setOnClickListener(v -> showPhoneSetup());
        wireDetailRowKeys(card, false);
        list.addView(card, U.llp(U.MATCH, U.WRAP, 0, 0, 0, 6));

        section("UPDATES & ABOUT");
        toggle("Check for updates", "Quietly check GitHub once a day for new Vesper versions", U.P_AUTO_UPD_CHECK, true);
        // TMDB's API terms ask every app that uses it to show this notice (in the row's help).
        final LinearLayout aboutRow = action("About & updates", aboutSubtitle(), this::aboutValue, this::onAboutClick);
        refreshers.add(() -> {
            String h = aboutSubtitle();
            rowHelp.put(aboutRow, h);
            if (aboutRow.hasFocus()) helpText.setText(h);
        });
    }

    private boolean vesperA11yOn() {
        return hasAccessibilityService(currentA11y(), getPackageName(), getPackageName() + ".HomeButtonService") && a11yEnabled();
    }

    private int setupDoneCount() {
        int n = 0;
        if (!TextUtils.isEmpty(prefs.getString("tmdb_key", ""))) n++;
        if (vesperIsHome()) n++;
        if (vesperA11yOn()) n++;
        // The permission itself, like the checklist row: the connection check runs in the background, so counting
        // connectionReady made Settings open on the checklist (and show it in the rail) before the check came back.
        if (hasTvListingsPerm()) n++;
        return n;
    }

    private void buildSetupChecklist() {
        section("FOUR QUICK STEPS");
        action("1. TMDB API key", "Scan a QR code on your phone to paste either your TMDB API Key or Read Access Token",
                () -> !TextUtils.isEmpty(prefs.getString("tmdb_key", "")) ? "\u2713 Saved" : "Scan QR \u203a", this::showPhoneSetup);
        action("2. Default home app", "Let Android boot straight into Vesper (no computer or debugging needed)",
                () -> vesperIsHome() ? "\u2713 Vesper" : "Set default \u203a", this::requestDefaultHomeRole);
        action("3. Home button (Accessibility)", "Makes the remote's Home button always open Vesper while keeping double-press and hold",
                () -> vesperA11yOn() ? "\u2713 On" : "Turn on \u203a", this::openGuidedAccessibility);
        action("4. Continue watching access", "Lets Vesper show what you're watching in Nuvio, Jellyfin apps and other TV apps that share it",
                this::watchNextChecklistLabel, this::requestWatchNextAccess);
        section("CUSTOMIZE");
        action("Spotify Now Playing access",
                "Optional: shows the top-bar Now Playing pill and Hi-Fi Lyrics Ambient. ADB: "
                        + MediaBridgeService.ADB_GRANT_CMD,
                this::mediaBridgeStatusLabel, this::onMediaBridgeRowClick);
        action("Phone setup (QR)", "Upload custom icons for apps, Live TV, All apps & Settings or set your weather city",
                () -> "QR \u203a", this::showPhoneSetup);
    }

    private void openGuidedAccessibility() {
        glassMenu.confirm("Enable the Home button",
                "In the next screen, find \"Vesper Home button\" and switch it on. Android shows a standard warning about full control \u2014 Vesper only watches for the Home key and never reads your screen.",
                "Open Accessibility", () -> {
                    if (!Apps.start(this, new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))) {
                        Apps.start(this, new Intent(Settings.ACTION_SETTINGS));
                    }
                });
    }

    private void requestDefaultHomeRole() {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                RoleManager rm = (RoleManager) getSystemService(ROLE_SERVICE);
                if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                    if (rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                        say("Vesper is already the default home app", Toast.LENGTH_SHORT);
                        return;
                    }
                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), 41);
                    return;
                }
            } catch (Throwable ignored) {}
        }
        if (!Apps.start(this, new Intent(Settings.ACTION_HOME_SETTINGS))) {
            Apps.start(this, new Intent(Settings.ACTION_SETTINGS));
        }
    }

    private void uninstallVesperSafely() {
        final String pkg = getPackageName();
        final String cls = pkg + ".HomeButtonService";
        glassMenu.confirm("Uninstall Vesper safely?",
                "Re-enables Google's home screen and removes Vesper's Home-button service first (so your TV always keeps a working launcher), then opens Android's uninstall dialog.",
                "Restore & uninstall", () -> {
                    say("Restoring Google TV home\u2026", Toast.LENGTH_SHORT);
                    U.ADB.execute(() -> {
                        String remaining = removeAccessibilityService(currentA11y(), pkg, cls);
                        String a11yCmd = remaining.isEmpty()
                                ? "settings delete secure enabled_accessibility_services; settings put secure accessibility_enabled 0"
                                : "settings put secure enabled_accessibility_services " + shellQuote(remaining);
                        String cmd = "pm enable " + TVLAUNCHER + "; pm enable " + TVREC
                                + "; cmd package set-home-activity " + TVLAUNCHER + "/.MainActivity; " + a11yCmd;
                        AdbLocal.exec(getApplicationContext(), cmd);
                        U.MAIN.post(() -> {
                            if (!enabled(TVLAUNCHER)) {
                                say("Turn on Network debugging (or run uninstall-vesper script) first so Google's launcher can be re-enabled before uninstalling.", Toast.LENGTH_LONG);
                                return;
                            }
                            Intent del = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg));
                            if (!Apps.start(SettingsActivity.this, del)) {
                                Apps.start(SettingsActivity.this, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)));
                            }
                        });
                    });
                });
    }

    private boolean hasTvListingsPerm() {
        return checkSelfPermission("com.android.providers.tv.permission.READ_EPG_DATA") == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission("android.permission.READ_TV_LISTINGS") == PackageManager.PERMISSION_GRANTED;
    }

    private String watchNextChecklistLabel() {
        if (!hasTvListingsPerm()) return "Allow \u203a";
        return connectionTotalCount > 0 ? "\u2713 Allowed \u00b7 " + connectionTotalCount + " titles" : "\u2713 Allowed";
    }

    private void requestWatchNextAccess() {
        if (!hasTvListingsPerm()) {
            try {
                requestPermissions(new String[] {"com.android.providers.tv.permission.READ_EPG_DATA",
                        "android.permission.READ_TV_LISTINGS", Manifest.permission.READ_EXTERNAL_STORAGE}, 3);
            } catch (Throwable ignored) {}
            return;
        }
        List<String> nuvios = U.installedNuvioPkgs(this);
        if (!nuvios.isEmpty() && connectionNuvioCount == 0) {
            Apps.launchPackage(this, U.nuvioPkg(this));
        } else {
            say("Continue watching access is on", Toast.LENGTH_SHORT);
        }
    }

    // ------------------------------------------------------------------ update check & 1-click install (GitHub latest release)

    private boolean updateChecking;
    private String updateDownloadStatus;
    private boolean pendingInstallAfterPerm;

    private String latestRelease() { return Updater.latestRelease(this); }
    private boolean hasUpdate() { return Updater.hasUpdate(this); }

    private String aboutValue() {
        if (updateDownloadStatus != null) return updateDownloadStatus;
        return hasUpdate() ? "Update v" + latestRelease() : "v" + version();
    }

    private String aboutSubtitle() {
        if (updateDownloadStatus != null) return updateDownloadStatus + " (your settings stay intact)";
        if (hasUpdate()) {
            return "Update v" + latestRelease() + " is ready! Press OK to download and install it here. Android asks you to confirm the install; your settings stay (or enter 4975548 in Downloader).";
        }
        return "Ad-free home for " + U.deviceLabel() + ". Open source (MIT). Press OK to check for updates. "
                + "Film and series data and images come from TMDB: this product uses the TMDB API but is not endorsed or certified by TMDB.";
    }

    private void onAboutClick() {
        if (Updater.isDownloading()) {
            say("Update is already downloading\u2026", Toast.LENGTH_SHORT);
            return;
        }
        if (hasUpdate()) {
            final String ver = latestRelease();
            glassMenu.show("Vesper Home v" + ver, "Download and install v" + ver + " on this TV? Android will ask you to confirm the install. Your settings stay intact.",
                    new String[] {"Install v" + ver + " now", "Check again"}, -1, which -> {
                        if (which == 0) startInAppUpdate();
                        else checkForUpdates(true);
                    });
        } else {
            checkForUpdates(true);
        }
    }

    private void startInAppUpdate() {
        updateDownloadStatus = "Downloading\u2026";
        for (Runnable r : refreshers) r.run();
        Updater.downloadAndInstall(this, new Updater.DownloadCb() {
            @Override public void onProgress(int pct) {
                if (isFinishing() || isDestroyed()) return;
                updateDownloadStatus = "Downloading\u2026 " + pct + "%";
                for (Runnable r : refreshers) r.run();
            }

            @Override public void onReady() {
                updateDownloadStatus = null;
                if (!isFinishing() && !isDestroyed()) for (Runnable r : refreshers) r.run();
            }

            @Override public void onNeedPermission() {
                updateDownloadStatus = null;
                if (isFinishing() || isDestroyed()) return;
                for (Runnable r : refreshers) r.run();
                glassMenu.confirm("Allow installing updates",
                        "Android needs permission for Vesper Home to install updates. Allow \"Install unknown apps\" for Vesper Home, then press Back to install.",
                        "Open permission", () -> {
                            pendingInstallAfterPerm = true;
                            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName()));
                            if (!Apps.start(SettingsActivity.this, i)) {
                                pendingInstallAfterPerm = false;
                                say("Couldn't open that setting — use Downloader code 4975548", Toast.LENGTH_LONG);
                            }
                        });
            }

            @Override public void onError(String message) {
                updateDownloadStatus = null;
                say(message, Toast.LENGTH_LONG);
                if (!isFinishing() && !isDestroyed()) for (Runnable r : refreshers) r.run();
            }
        });
    }

    private void checkForUpdates(final boolean manual) {
        if (updateChecking) return;
        if (!manual && !prefs.getBoolean(U.P_AUTO_UPD_CHECK, true)) return;
        updateChecking = true;
        boolean started = Updater.check(this, manual, (ok, hasNew, ver) -> {
            updateChecking = false;
            if (!isFinishing() && !isDestroyed()) {
                refreshAll();
            }
            if (manual) {
                if (!ok) {
                    say("Couldn't check GitHub right now", Toast.LENGTH_SHORT);
                } else if (hasNew) {
                    if (!isFinishing() && !isDestroyed()) {
                        glassMenu.confirm("Update v" + ver + " available",
                                "Download and install Vesper Home v" + ver + " right here? Android will ask you to confirm the install. Your settings stay intact.",
                                "Install now", this::startInAppUpdate);
                    } else {
                        say("Update v" + ver + " available", Toast.LENGTH_LONG);
                    }
                } else {
                    say("You're on the latest version (v" + version() + ")", Toast.LENGTH_SHORT);
                }
            }
        });
        if (!started) {
            updateChecking = false;
            if (manual && Updater.isChecking()) {
                say("Already checking for updates\u2026", Toast.LENGTH_SHORT);
            }
        } else if (manual) {
            say("Checking for updates\u2026", Toast.LENGTH_SHORT);
        }
    }

    /** Extracts a dotted version like "1.1.1" from GitHub's release JSON ("name" or "tag_name"). */
    static String parseReleaseVersion(String json) { return Updater.Meta.parseVersion(json); }

    /** True when {@code latest} is strictly higher than {@code current} (major.minor.patch). */
    static boolean isNewerVersion(String current, String latest) { return Updater.Meta.isNewerVersion(current, latest); }

    private void focusRow(String title) {
        // Look & theme opens on the theme in use rather than on the first tile.
        if (title == null && "look".equals(page)) title = "Theme:" + prefs.getString("theme", "ember");
        View target = findFocusable(list, title);
        if (target == null) target = findFocusable(list, null);
        if (target != null) target.requestFocus();
    }

    private View findFocusable(ViewGroup root, String title) {
        if (root == null) return null;
        for (int i = 0; i < root.getChildCount(); i++) {
            View ch = root.getChildAt(i);
            if (ch.getVisibility() != View.VISIBLE) continue;
            if (ch.isFocusable()) {
                if (title == null || title.equals(ch.getTag())) return ch;
            }
            if (ch instanceof ViewGroup) {
                View nested = findFocusable((ViewGroup) ch, title);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private void collectFocusables(ViewGroup root, List<View> out) {
        if (root == null) return;
        for (int i = 0; i < root.getChildCount(); i++) {
            View ch = root.getChildAt(i);
            if (ch.getVisibility() != View.VISIBLE) continue;
            if (ch.isFocusable()) out.add(ch);
            else if (ch instanceof ViewGroup) collectFocusables((ViewGroup) ch, out);
        }
    }

    /** Keeps D-pad vertical navigation inside the detail pane and lets Left return cleanly to the left rail. */
    private void wireDetailRowKeys(final View row, final boolean consumesLeftRight) {
        row.setOnKeyListener((v, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (!consumesLeftRight) {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    focusRailCategory(page);
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_RIGHT) return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                List<View> all = new ArrayList<>();
                collectFocusables(list, all);
                int idx = all.indexOf(row);
                if (idx >= 0) {
                    int next = idx + (code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
                    if (next < 0 || next >= all.size()) return true; // stay inside detail pane
                    all.get(next).requestFocus();
                    return true;
                }
            }
            return false;
        });
    }

    /** "Reload now" is running on the playlist thread. */
    private boolean plReloading;
    /** What the last "Reload now" on this screen came to, shown under the row until you leave Settings. */
    private String plNote;

    /** The playlist row's value: its size, "Reloading…", or a reload that failed (never any part of the link). */
    private CharSequence playlistValue() {
        if (!Playlist.configured(this)) return "Add \u203a";
        if (plReloading) return "Reloading\u2026";
        if (!Playlist.lastError(this).isEmpty()) {
            android.text.SpannableString sp = new android.text.SpannableString("Couldn't reload  \u203a");
            sp.setSpan(new android.text.style.ForegroundColorSpan(0xFFFFB25C), 0, sp.length(), 0);
            return sp;
        }
        String sum = Playlist.summary(this);
        return (sum.isEmpty() ? "Not loaded yet" : sum) + "  \u203a";
    }

    /** The help line under the playlist row: when it was updated, or why the last reload didn't work. */
    private String playlistHelp() {
        if (!Playlist.configured(this)) return "Your own M3U list as a source in the TV guide. Add it with Phone setup (QR)";
        if (plReloading) return "Reloading your playlist and its guide\u2026";
        String err = Playlist.lastError(this), gErr = Playlist.lastGuideError(this);
        StringBuilder sb = new StringBuilder();
        if (plNote != null) sb.append(plNote).append(". ");
        if (!err.isEmpty()) sb.append("Couldn't reload: ").append(err).append(". The saved channels keep working. ");
        else if (plNote == null) {
            long at = Playlist.updatedAt(this);
            sb.append(at > 0 ? "Updated " + when(at) + ". " : "Loads when you open Live TV. ");
        }
        if (!gErr.isEmpty() && plNote == null) sb.append("Guide: ").append(gErr).append(". ");
        sb.append("Change the link with Phone setup (QR).");
        return sb.toString();
    }

    /** "today 14:02" or "6 Dec 14:02", in the clock style you picked. */
    private String when(long ms) {
        boolean h24 = prefs.getBoolean(U.P_CLOCK_24H, true);
        java.text.SimpleDateFormat t = new java.text.SimpleDateFormat(h24 ? "HH:mm" : "h:mm a", java.util.Locale.getDefault());
        java.util.Calendar a = java.util.Calendar.getInstance(), b = java.util.Calendar.getInstance();
        a.setTimeInMillis(ms);
        boolean today = a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR) && a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR);
        return (today ? "today " : new java.text.SimpleDateFormat("d MMM ", java.util.Locale.getDefault()).format(ms)) + t.format(ms);
    }

    private void playlistMenu() {
        if (!Playlist.configured(this)) { showPhoneSetup(); return; }
        final boolean ownGuide = !Playlist.guideUrl(this).isEmpty();
        final List<String> opts = new ArrayList<>();
        opts.add("Reload now");
        opts.add("Change link on your phone");
        if (ownGuide) opts.add("Use the playlist's own guide");
        opts.add("Remove from this TV");
        String sum = Playlist.summary(this);
        long at = Playlist.updatedAt(this);
        String sub = Playlist.lastError(this).isEmpty()
                ? (sum.isEmpty() ? "Not loaded yet" : sum) + (at > 0 ? "  \u00b7  updated " + when(at) : "")
                : "Couldn't reload: " + Playlist.lastError(this);
        glassMenu.show(Playlist.NAME, sub, opts.toArray(new String[0]), opts.size() - 1, which -> {
            String o = opts.get(which);
            final android.content.Context app = getApplicationContext();
            if (o.equals("Reload now")) reloadPlaylist();
            else if (o.equals("Change link on your phone")) showPhoneSetup();
            else if (o.startsWith("Use the playlist")) {
                // drops just the separate guide link; the guide named inside the playlist loads in the background
                Playlist.setGuideUrl(app, "");
                Playlist.refreshLater(app);
                plNote = "Now using the guide named in your playlist";
                for (Runnable r : refreshers) r.run();
            } else glassMenu.confirmDanger("Remove your playlist?",
                    "Removes the playlist link, its guide link, the saved channels and your favourites from it on this TV. The free channels stay.",
                    "Remove", () -> {
                        Playlist.clear(app);
                        plNote = null;
                        say("Your playlist was removed", Toast.LENGTH_SHORT);
                        for (Runnable r : refreshers) r.run();
                    });
        });
    }

    /** Reloads on the playlist thread; the row says "Reloading…" and then what came of it. */
    private void reloadPlaylist() {
        if (plReloading) return;
        plReloading = true;
        plNote = null;
        for (Runnable r : refreshers) r.run();
        final android.content.Context app = getApplicationContext();
        Playlist.BG.execute(() -> {
            String msg;
            try {
                msg = "Reloaded just now: " + Playlist.reload(app);
            } catch (Playlist.Failure f) {
                msg = Playlist.lastError(app).isEmpty() ? "Couldn't reload: " + f.getMessage() : null; // never contains the link
            }
            final String m = msg;
            U.MAIN.post(() -> {
                plReloading = false;
                plNote = m;
                if (!isFinishing() && !isDestroyed()) for (Runnable r : refreshers) r.run();
            });
        });
    }

    private void installLiveTv() {
        if (GuideActivity.src(this).isEmpty()) {
            say("Set your Live TV addon link first (see the setup guide)", Toast.LENGTH_LONG);
            return;
        }
        String m = GuideActivity.src(this) + "/manifest.json";
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(m.replaceFirst("^https", "stremio")));
            i.setPackage(U.nuvioPkg(this));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            say("Nuvio isn't installed", Toast.LENGTH_SHORT);
        }
    }

    private String playerChoiceLabel() {
        String p = prefs.getString(U.P_PLAYER_PKG, "");
        if (TextUtils.isEmpty(p)) p = prefs.getString(U.P_NUVIO_PKG, "");
        if (!TextUtils.isEmpty(p)) return U.playerLabel(this, p);
        return "Auto (" + U.playerLabel(this, U.playerPkg(this)) + ")";
    }

    private void pickPlayerChoice() {
        final List<String> installed = U.installedPlayerPkgs(this);
        final List<String> choices = new ArrayList<>();
        choices.add(""); // Auto
        for (String pkg : installed) {
            if (!choices.contains(pkg)) choices.add(pkg);
        }
        if (choices.size() == 1) { // nothing installed yet: keep standard presets browsable
            choices.add(U.NUVIO_ARC);
            choices.add(U.NUVIO_STD);
            choices.add(U.STREMIO);
        }
        String autoPkg = installed.isEmpty() ? U.NUVIO_ARC : installed.get(0);
        String cur = prefs.getString(U.P_PLAYER_PKG, "");
        if (TextUtils.isEmpty(cur)) cur = prefs.getString(U.P_NUVIO_PKG, "");
        int curIdx = Math.max(0, choices.indexOf(cur));
        String[] labels = new String[choices.size()];
        for (int i = 0; i < choices.size(); i++) {
            String c = choices.get(i);
            String lab = c.isEmpty() ? "Auto (" + U.playerLabel(this, autoPkg) + ")" : U.playerLabel(this, c);
            labels[i] = (i == curIdx ? "\u2713  " : "") + lab;
        }
        glassMenu.show("Player app", labels, curIdx, which -> {
            String chosen = choices.get(which);
            SharedPreferences.Editor ed = prefs.edit().putString(U.P_PLAYER_PKG, chosen);
            // Only update the Continue Watching source when the user explicitly picks Auto or a Nuvio fork.
            if (chosen.isEmpty() || U.isNuvioPkg(chosen)) ed.putString(U.P_NUVIO_PKG, chosen);
            ed.apply();
            U.clearNuvioCache();
            for (Runnable r : refreshers) r.run();
            updateConnectionStatus();
        });
    }

    private boolean hasTmdbKey() {
        return !TextUtils.isEmpty(prefs.getString("tmdb_key", ""));
    }

    /** Content language and region only change TMDB answers: without a key, say so and offer to add one. */
    private boolean explainTmdbNeeded(String title, String message, final Runnable chooseAnyway) {
        if (hasTmdbKey()) return false;
        glassMenu.show(title, message,
                new String[] {"Add a TMDB key", "Choose anyway"}, -1, which -> {
                    if (which == 0) showPhoneSetup();
                    else chooseAnyway.run();
                });
        return true;
    }

    private String contentLangLabel() {
        if (!hasTmdbKey()) return "Needs TMDB key";
        String pref = prefs.getString(U.P_TMDB_LANG, "");
        if (TextUtils.isEmpty(pref)) {
            return "Auto (" + Streaming.LocaleCfg.languageDisplayName(Streaming.contentLanguage(this)) + ")";
        }
        return Streaming.LocaleCfg.languageDisplayName(pref);
    }

    private void pickContentLang() {
        if (!explainTmdbNeeded("Content language",
                "Titles and descriptions in your language come from TMDB, so this needs a free TMDB key.", this::showContentLangPicker)) showContentLangPicker();
    }

    private void showContentLangPicker() {
        final String[] vals = Streaming.LocaleCfg.LANG_VALUES;
        final String[] rawLabels = Streaming.LocaleCfg.LANG_LABELS;
        String cur = prefs.getString(U.P_TMDB_LANG, "");
        int curIdx = 0;
        for (int i = 0; i < vals.length; i++) if (vals[i].equals(cur)) { curIdx = i; break; }
        String autoName = Streaming.LocaleCfg.languageDisplayName(Streaming.LocaleCfg.resolveLanguage(
                "", java.util.Locale.getDefault().getLanguage(), java.util.Locale.getDefault().getCountry()));
        String[] labels = new String[vals.length];
        for (int i = 0; i < vals.length; i++) {
            String lab = i == 0 ? "Auto (" + autoName + ")" : rawLabels[i];
            labels[i] = (i == curIdx ? "\u2713  " : "") + lab;
        }
        glassMenu.show("Content language", labels, curIdx, which -> {
            prefs.edit().putString(U.P_TMDB_LANG, vals[which]).apply();
            Streaming.clearMemCache();
            for (Runnable r : refreshers) r.run();
        });
    }

    private String contentRegionLabel() {
        if (!hasTmdbKey()) return "Needs TMDB key";
        String pref = prefs.getString(U.P_TMDB_REGION, "");
        if (TextUtils.isEmpty(pref)) return "Auto (" + Streaming.contentRegion(this) + ")";
        String[] vals = Streaming.LocaleCfg.REGION_VALUES;
        String[] labs = Streaming.LocaleCfg.REGION_LABELS;
        for (int i = 0; i < vals.length; i++) if (vals[i].equals(pref)) return labs[i] + " (" + pref + ")";
        return pref;
    }

    private void pickContentRegion() {
        if (!explainTmdbNeeded("Content region",
                "Local releases and titles made in your country come from TMDB, so this needs a free TMDB key.", this::showContentRegionPicker)) showContentRegionPicker();
    }

    private void showContentRegionPicker() {
        final String[] vals = Streaming.LocaleCfg.REGION_VALUES;
        final String[] rawLabels = Streaming.LocaleCfg.REGION_LABELS;
        String cur = prefs.getString(U.P_TMDB_REGION, "");
        int curIdx = 0;
        for (int i = 0; i < vals.length; i++) if (vals[i].equals(cur)) { curIdx = i; break; }
        String autoReg = Streaming.autoRegion(this);
        String[] labels = new String[vals.length];
        for (int i = 0; i < vals.length; i++) {
            String lab = i == 0 ? "Auto (" + autoReg + ")" : rawLabels[i] + " (" + vals[i] + ")";
            labels[i] = (i == curIdx ? "\u2713  " : "") + lab;
        }
        glassMenu.show("Content region", labels, curIdx, which -> {
            prefs.edit().putString(U.P_TMDB_REGION, vals[which]).apply();
            Streaming.clearMemCache();
            for (Runnable r : refreshers) r.run();
        });
    }

    // ------------------------------------------------------------------ phone QR setup & on-TV TMDB entry

    private void showPhoneSetup() {
        closePhoneSetup();
        phoneHadConnect = false;
        phoneHadSave = false;
        phoneSetup = new PhoneSetup(this, new PhoneSetup.Listener() {
            @Override public void onEvent(String msg) {
                phoneHadConnect = true;
                phoneHadSave = true;
                if (phoneHintTick != null) { U.MAIN.removeCallbacks(phoneHintTick); phoneHintTick = null; }
                say(msg, Toast.LENGTH_SHORT);
                if (!isFinishing() && !isDestroyed()) {
                    if (phoneStatusText != null) phoneStatusText.setText("\u2713  " + msg);
                    for (Runnable r : refreshers) r.run();
                }
            }

            @Override public void onStatus(String status) {
                phoneHadConnect = true;
                if (phoneHintTick != null) { U.MAIN.removeCallbacks(phoneHintTick); phoneHintTick = null; }
                if (!isFinishing() && !isDestroyed() && !phoneHadSave && phoneStatusText != null) {
                    phoneStatusText.setText("\u2713  Phone connected \u2014 fill in the page on your phone");
                }
            }
        });
        String url = phoneSetup.start();
        if (url == null) {
            say("Connect this TV to Wi-Fi or Ethernet first", Toast.LENGTH_LONG);
            editTmdbOnTv();
            return;
        }
        Bitmap qr;
        try {
            qr = QrCode.toBitmap(url, V.dp(176));
        } catch (Throwable e) {
            closePhoneSetup();
            editTmdbOnTv();
            return;
        }

        phoneReturnFocus = getCurrentFocus();
        for (int i = 0; i < rootView.getChildCount(); i++) {
            View ch = rootView.getChildAt(i);
            if (ch instanceof ViewGroup) ((ViewGroup) ch).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }
        final FrameLayout ov = new FrameLayout(this);
        ov.setBackgroundColor(0xB805070C);
        ov.setClickable(true);
        ov.setOnClickListener(v -> closePhoneSetup());

        LinearLayout card = U.col(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(V.dp(24), V.dp(20), V.dp(24), V.dp(20));
        GradientDrawable cardBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {0xF2161B28, 0xF20C0F18});
        cardBg.setCornerRadius(V.dpf(22));
        cardBg.setStroke(Math.max(1, V.dp(1)), 0x45FFFFFF);
        card.setBackground(cardBg);

        TextView title = V.text(this, "Phone setup (QR)", 15f, 700, V.TEXT);
        card.addView(title, U.llp(U.WRAP, U.WRAP, 0, 0, 0, 4));
        TextView sub = V.text(this, "Scan with your phone camera (same Wi-Fi) to paste your TMDB key, set weather city, or upload custom app icons",
                10.5f, 400, U.alpha(V.TEXT, 0.75f));
        sub.setGravity(Gravity.CENTER);
        card.addView(sub, U.llp(U.MATCH, U.WRAP, 0, 0, 0, 14));

        FrameLayout qrWrap = new FrameLayout(this);
        qrWrap.setPadding(V.dp(10), V.dp(10), V.dp(10), V.dp(10));
        qrWrap.setBackground(V.shape(0xFFFFFFFF, 14, 0));
        ImageView qrImg = new ImageView(this);
        qrImg.setImageBitmap(qr);
        qrImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrWrap.addView(qrImg, new FrameLayout.LayoutParams(V.dp(168), V.dp(168)));
        card.addView(qrWrap, U.llp(U.WRAP, U.WRAP, 0, 0, 0, 10));

        TextView urlView = V.text(this, url, 10.5f, 600, accent);
        urlView.setSingleLine(true);
        card.addView(urlView, U.llp(U.WRAP, U.WRAP, 0, 0, 0, 6));

        phoneStatusText = V.text(this, "Waiting for your phone\u2026 Press Done when you're finished.",
                9.5f, 400, U.alpha(V.TEXT, 0.68f));
        phoneStatusText.setGravity(Gravity.CENTER);
        card.addView(phoneStatusText, U.llp(U.MATCH, U.WRAP, 0, 0, 0, 14));

        LinearLayout btns = U.row(this);
        btns.setGravity(Gravity.CENTER);
        TextView doneBtn = modalButton("Done", this::closePhoneSetup);
        TextView tvBtn = modalButton("Type TMDB key on TV", () -> { closePhoneSetup(); editTmdbOnTv(); });
        btns.addView(doneBtn, U.llp(U.WRAP, U.WRAP, 0, 0, 10, 0));
        btns.addView(tvBtn, U.llp(U.WRAP, U.WRAP, 0, 0, 0, 0));
        card.addView(btns, U.llp(U.WRAP, U.WRAP, 0, 0, 0, 0));

        ov.addView(card, new FrameLayout.LayoutParams(V.dp(460), U.WRAP, Gravity.CENTER));
        float top = 0f;
        for (int i = 0; i < rootView.getChildCount(); i++) top = Math.max(top, rootView.getChildAt(i).getZ());
        ov.setOutlineProvider(null);
        ov.setTranslationZ(top + 2f);
        rootView.addView(ov, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        ov.bringToFront();
        phoneOverlay = ov;
        phoneHintTick = () -> {
            if (!isFinishing() && !isDestroyed() && phoneStatusText != null && !phoneHadConnect) {
                phoneStatusText.setText("No phone yet? Use the same Wi-Fi (not guest), turn off mobile data & VPN. "
                        + "On iPhone Chrome, allow Local Network \u2014 or press Type TMDB key on TV.");
            }
        };
        U.MAIN.postDelayed(phoneHintTick, 45_000L);
        doneBtn.post(doneBtn::requestFocus);
    }

    private TextView phoneStatusText;
    private boolean phoneHadConnect, phoneHadSave;
    private Runnable phoneHintTick;

    private TextView modalButton(String label, final Runnable onClick) {
        final TextView b = V.text(this, label, 11.5f, 600, U.alpha(V.TEXT, 0.88f));
        b.setPadding(V.dp(16), V.dp(9), V.dp(16), V.dp(9));
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        final GradientDrawable idle = V.shape(0x18FFFFFF, 12, 0);
        idle.setStroke(Math.max(1, V.dp(0.8f)), 0x28FFFFFF);
        b.setBackground(idle);
        b.setOnFocusChangeListener((v, has) -> {
            if (has) {
                GradientDrawable foc = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {0x2AFFFFFF, 0x700C1018});
                foc.setCornerRadius(V.dpf(12));
                foc.setStroke(Math.max(1, V.dp(1.5f)), V.FOCUS);
                b.setBackground(foc);
                b.setTextColor(V.TEXT);
            } else {
                b.setBackground(idle);
                b.setTextColor(U.alpha(V.TEXT, 0.88f));
            }
        });
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    private void closePhoneSetup() {
        final boolean savedSomething = phoneHadSave;
        if (phoneHintTick != null) { U.MAIN.removeCallbacks(phoneHintTick); phoneHintTick = null; }
        if (phoneSetup != null) { phoneSetup.stop(); phoneSetup = null; }
        phoneStatusText = null;
        phoneHadConnect = false;
        phoneHadSave = false;
        if (phoneOverlay != null) {
            if (phoneOverlay.getParent() == rootView) rootView.removeView(phoneOverlay);
            phoneOverlay = null;
            for (int i = 0; i < rootView.getChildCount(); i++) {
                View ch = rootView.getChildAt(i);
                if (ch instanceof ViewGroup) ((ViewGroup) ch).setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            }
        }
        if (savedSomething && !isFinishing() && !isDestroyed()) {
            V.loadTheme(this);
            V.artAccent = null;
            accent = V.cinemaAccent();
            drawerGlass.setGlassTint(glassTint(peekActive));
            final View rf = phoneReturnFocus;
            final boolean wasRail = isInRail(rf);
            final Object tag = rf == null ? null : rf.getTag();
            phoneReturnFocus = null;
            buildRail();
            selectCategory(page, false);
            if (wasRail) railList.post(() -> focusRailCategory(page));
            else list.post(() -> focusRow(tag instanceof String ? (String) tag : null));
            return;
        }
        if (phoneReturnFocus != null && phoneReturnFocus.isAttachedToWindow()) {
            final View rf = phoneReturnFocus;
            phoneReturnFocus = null;
            rf.post(rf::requestFocus);
        } else {
            phoneReturnFocus = null;
        }
    }

    private String mediaBridgeStatusLabel() {
        return MediaBridgeService.isNotificationAccessGranted(this)
                ? "\u2713 Connected" : "Notification access needed";
    }

    private void onMediaBridgeRowClick() {
        if (MediaBridgeService.isNotificationAccessGranted(this)) {
            glassMenu.show("Now Playing access",
                    "Connected to active media sessions for allowlisted apps (Spotify TV). "
                            + "Vesper never reads, stores, or logs notification contents.",
                    new String[] {"Refresh active session", "Close"}, -1, which -> {
                        if (which == 0) {
                            MediaBridgeService.refreshNow();
                            say("Refreshed active media session", Toast.LENGTH_SHORT);
                        }
                    });
            return;
        }
        glassMenu.show("Notification access needed",
                "Android TV requires Notification Listener access to read active Spotify playback sessions "
                        + "(Vesper never reads or logs notification contents).\n\nRun via ADB:\n"
                        + MediaBridgeService.ADB_GRANT_CMD,
                new String[] {"Open Android settings", "Close"}, -1, which -> {
                    if (which == 0) {
                        Intent i = new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS");
                        if (!Apps.start(this, i)) {
                            Apps.start(this, new Intent(Settings.ACTION_SETTINGS));
                        }
                    }
                });
    }

    // ------------------------------------------------------------------ Spotify PKCE Sign-In (per profile)

    private FrameLayout spotifyOverlay;
    private View spotifyReturnFocus;
    private PhoneSetup spotifyAuthSetup;
    private int spotifyAuthToken;
    private Runnable spotifyExpireTick;

    private String spotifyStatusLabel() {
        if (!SpotifyClient.hasClientId(this)) return "Client ID needed";
        if (SpotifyClient.needsReconnect(this)) return "Reconnect needed";
        if (SpotifyClient.isSignedIn(this)) {
            String u = SpotifyClient.username(this);
            return TextUtils.isEmpty(u) ? "Connected" : u;
        }
        return "Connect \u203a";
    }

    private void onSpotifyRowClick() {
        if (!SpotifyClient.hasClientId(this)) {
            say("Add your Spotify Client ID in Phone setup (QR) first", Toast.LENGTH_LONG);
            showPhoneSetup();
            return;
        }
        if (SpotifyClient.needsReconnect(this)) {
            showSpotifySignIn();
            return;
        }
        if (SpotifyClient.isSignedIn(this)) {
            String u = SpotifyClient.username(this);
            String title = TextUtils.isEmpty(u) ? "Spotify account" : "Spotify \u00b7 " + u;
            glassMenu.show(title, new String[] {"Refresh token now", "Disconnect Spotify"}, which -> {
                final android.content.Context app = getApplicationContext();
                if (which == 0) {
                    say("Refreshing Spotify token\u2026", Toast.LENGTH_SHORT);
                    U.IO.execute(() -> {
                        boolean ok = SpotifyClient.refreshNow(app);
                        if (ok) SpotifyClient.fetchProfileInfo(app);
                        U.MAIN.post(() -> {
                            if (isDestroyed()) return;
                            refreshAll();
                            say(ok ? "Spotify token refreshed" : "Couldn't refresh Spotify token", Toast.LENGTH_SHORT);
                        });
                    });
                } else if (which == 1) {
                    SpotifyClient.disconnect(app);
                    refreshAll();
                    say("Spotify disconnected", Toast.LENGTH_SHORT);
                }
            });
            return;
        }
        showSpotifySignIn();
    }

    private void showSpotifySignIn() {
        closeSpotifySignIn();
        final int tok = ++spotifyAuthToken;
        spotifyReturnFocus = getCurrentFocus();
        for (int i = 0; i < rootView.getChildCount(); i++) {
            View ch = rootView.getChildAt(i);
            if (ch instanceof ViewGroup) ((ViewGroup) ch).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }

        final FrameLayout ov = new FrameLayout(this);
        ov.setBackgroundColor(0xB805070C);
        ov.setClickable(true);
        ov.setFocusable(false);
        ov.setOnClickListener(v -> closeSpotifySignIn());

        LinearLayout card = U.col(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(V.dp(26), V.dp(22), V.dp(26), V.dp(22));
        GradientDrawable cardBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {0xF2161B28, 0xF20C0F18});
        cardBg.setCornerRadius(V.dpf(22));
        cardBg.setStroke(Math.max(1, V.dp(1)), 0x45FFFFFF);
        card.setBackground(cardBg);

        Profiles.Profile activeProf = Profiles.active(this);
        String heading = (activeProf != null && Profiles.list(this).size() > 1)
                ? "Sign in to Spotify (" + activeProf.name + ")" : "Sign in to Spotify";
        TextView title = V.text(this, heading, 15f, 700, V.TEXT);
        card.addView(title, U.llp(U.WRAP, U.WRAP, 0, 0, 0, 4));
        TextView sub = V.text(this, "Scan this QR code on your phone (same Wi-Fi) to sign in securely with Spotify PKCE",
                10.5f, 400, U.alpha(V.TEXT, 0.75f));
        sub.setGravity(Gravity.CENTER);
        card.addView(sub, U.llp(U.MATCH, U.WRAP, 0, 0, 0, 14));

        final FrameLayout qrWrap = new FrameLayout(this);
        qrWrap.setPadding(V.dp(10), V.dp(10), V.dp(10), V.dp(10));
        qrWrap.setBackground(V.shape(0xFFFFFFFF, 14, 0));
        final ImageView qrImg = new ImageView(this);
        qrImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrWrap.addView(qrImg, new FrameLayout.LayoutParams(V.dp(168), V.dp(168)));
        qrWrap.setVisibility(View.INVISIBLE);
        card.addView(qrWrap, U.llp(U.WRAP, U.WRAP, 0, 0, 0, 12));

        final TextView urlView = V.text(this, "", 10.5f, 600, U.alpha(V.TEXT, 0.85f));
        urlView.setGravity(Gravity.CENTER);
        card.addView(urlView, U.llp(U.MATCH, U.WRAP, 0, 0, 0, 8));

        final TextView statusView = V.text(this, "Starting local sign-in server\u2026", 10.5f, 600, accent);
        statusView.setGravity(Gravity.CENTER);
        card.addView(statusView, U.llp(U.MATCH, U.WRAP, 0, 0, 0, 14));

        final TextView cancelBtn = V.text(this, "Cancel", 11.5f, 600, V.TEXT);
        cancelBtn.setPadding(V.dp(24), V.dp(9), V.dp(24), V.dp(9));
        cancelBtn.setFocusable(true);
        cancelBtn.setFocusableInTouchMode(true);
        GradientDrawable cFoc = V.shape(0x28FFFFFF, 16, 0);
        cFoc.setStroke(Math.max(1, V.dp(1.5f)), V.FOCUS);
        cancelBtn.setBackground(cFoc);
        cancelBtn.setOnClickListener(v -> closeSpotifySignIn());
        card.addView(cancelBtn, U.llp(U.WRAP, U.WRAP, 0, 0, 0, 0));

        ov.addView(card, new FrameLayout.LayoutParams(V.dp(430), U.WRAP, Gravity.CENTER));
        float top = 0f;
        for (int i = 0; i < rootView.getChildCount(); i++) top = Math.max(top, rootView.getChildAt(i).getZ());
        ov.setOutlineProvider(null);
        ov.setTranslationZ(top + 2f);
        rootView.addView(ov, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        ov.bringToFront();
        spotifyOverlay = ov;
        cancelBtn.post(cancelBtn::requestFocus);

        final PhoneSetup srv = new PhoneSetup(this, null);
        spotifyAuthSetup = srv;
        String qrUrl = srv.startSpotifyAuth(new PhoneSetup.SpotifyAuthListener() {
            @Override public void onStatus(String st) {
                if (tok != spotifyAuthToken || spotifyOverlay == null || isDestroyed()) return;
                statusView.setText(st);
            }
            @Override public void onComplete(boolean ok, String displayName, String err) {
                if (tok != spotifyAuthToken || spotifyOverlay == null || isDestroyed()) return;
                if (ok) {
                    String lbl = TextUtils.isEmpty(displayName) ? "Connected!" : "Signed in as " + displayName;
                    statusView.setText("\u2713  " + lbl);
                    cancelBtn.setText("Done");
                    refreshAll();
                    say("Spotify " + lbl, Toast.LENGTH_SHORT);
                    U.MAIN.postDelayed(() -> {
                        if (tok == spotifyAuthToken) closeSpotifySignIn();
                    }, 1500);
                } else {
                    statusView.setText(TextUtils.isEmpty(err) ? "Spotify sign-in failed. Try again." : err);
                }
            }
        });
        if (qrUrl == null) {
            statusView.setText("Couldn't start local Wi-Fi server. Check TV network connection.");
            return;
        }
        try {
            qrImg.setImageBitmap(QrCode.toBitmap(qrUrl, V.dp(168)));
            qrWrap.setVisibility(View.VISIBLE);
        } catch (Throwable ignored) {}
        urlView.setText(qrUrl);
        statusView.setText("Waiting for Spotify sign-in\u2026");

        spotifyExpireTick = () -> {
            if (tok != spotifyAuthToken || spotifyOverlay == null || isDestroyed()) return;
            statusView.setText("Sign-in expired (5 min). Press Cancel and try again.");
            if (spotifyAuthSetup != null) spotifyAuthSetup.stop();
        };
        U.MAIN.postDelayed(spotifyExpireTick, SpotifyClient.PENDING_AUTH_TTL_MS);
    }

    private void closeSpotifySignIn() {
        spotifyAuthToken++;
        if (spotifyExpireTick != null) {
            U.MAIN.removeCallbacks(spotifyExpireTick);
            spotifyExpireTick = null;
        }
        if (spotifyAuthSetup != null) {
            spotifyAuthSetup.stop();
            spotifyAuthSetup = null;
        }
        if (spotifyOverlay != null) {
            if (spotifyOverlay.getParent() == rootView) rootView.removeView(spotifyOverlay);
            spotifyOverlay = null;
            for (int i = 0; i < rootView.getChildCount(); i++) {
                View ch = rootView.getChildAt(i);
                if (ch instanceof ViewGroup) ((ViewGroup) ch).setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            }
            if (spotifyReturnFocus != null) {
                final View rf = spotifyReturnFocus;
                spotifyReturnFocus = null;
                rf.post(rf::requestFocus);
            }
        }
    }

    // ------------------------------------------------------------------ Trakt Device Code Sign-In (per profile)

    private FrameLayout traktOverlay;
    private View traktReturnFocus;
    private int traktPollToken;
    private Runnable traktPollTick;

    private String traktStatusLabel() {
        if (!TraktClient.hasClientId(this)) return "Client ID needed";
        if (TraktClient.needsReconnect(this)) return "Reconnect needed";
        if (TraktClient.isSignedIn(this)) {
            String u = TraktClient.username(this);
            return TextUtils.isEmpty(u) ? "Connected" : "@" + u;
        }
        return "Connect \u203a";
    }

    private void onTraktRowClick() {
        if (!TraktClient.hasClientId(this)) {
            say("Add your Trakt Client ID in Phone setup (QR) first", Toast.LENGTH_LONG);
            showPhoneSetup();
            return;
        }
        if (TraktClient.needsReconnect(this)) {
            showTraktSignIn();
            return;
        }
        if (TraktClient.isSignedIn(this)) {
            String u = TraktClient.username(this);
            String title = TextUtils.isEmpty(u) ? "Trakt account" : "Trakt \u00b7 @" + u;
            glassMenu.show(title, new String[] {"Refresh token now", "Disconnect Trakt"}, which -> {
                final android.content.Context app = getApplicationContext();
                if (which == 0) {
                    say("Refreshing Trakt token\u2026", Toast.LENGTH_SHORT);
                    U.IO.execute(() -> {
                        boolean ok = TraktClient.refreshNow(app);
                        if (ok) TraktClient.fetchUsername(app);
                        U.MAIN.post(() -> {
                            if (isDestroyed()) return;
                            refreshAll();
                            say(ok ? "Trakt token refreshed" : "Couldn't refresh Trakt token", Toast.LENGTH_SHORT);
                        });
                    });
                } else if (which == 1) {
                    say("Disconnecting Trakt\u2026", Toast.LENGTH_SHORT);
                    U.IO.execute(() -> {
                        TraktClient.disconnect(app);
                        U.MAIN.post(() -> {
                            if (isDestroyed()) return;
                            refreshAll();
                            say("Trakt disconnected", Toast.LENGTH_SHORT);
                        });
                    });
                }
            });
            return;
        }
        showTraktSignIn();
    }

    private void showTraktSignIn() {
        closeTraktSignIn();
        final int tok = ++traktPollToken;
        traktReturnFocus = getCurrentFocus();
        for (int i = 0; i < rootView.getChildCount(); i++) {
            View ch = rootView.getChildAt(i);
            if (ch instanceof ViewGroup) ((ViewGroup) ch).setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        }

        final FrameLayout ov = new FrameLayout(this);
        ov.setBackgroundColor(0xB805070C);
        ov.setClickable(true);
        ov.setOnClickListener(v -> closeTraktSignIn());

        LinearLayout card = U.col(this);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(V.dp(26), V.dp(22), V.dp(26), V.dp(22));
        GradientDrawable cardBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {0xF2161B28, 0xF20C0F18});
        cardBg.setCornerRadius(V.dpf(22));
        cardBg.setStroke(Math.max(1, V.dp(1)), 0x45FFFFFF);
        card.setBackground(cardBg);

        Profiles.Profile activeProf = Profiles.active(this);
        String heading = (activeProf != null && Profiles.list(this).size() > 1)
                ? "Sign in to Trakt (" + activeProf.name + ")" : "Sign in to Trakt";
        TextView title = V.text(this, heading, 15f, 700, V.TEXT);
        card.addView(title, U.llp(U.WRAP, U.WRAP, 0, 0, 0, 4));
        TextView sub = V.text(this, "Scan the QR code or open the link below on your phone, then enter this code",
                10.5f, 400, U.alpha(V.TEXT, 0.75f));
        sub.setGravity(Gravity.CENTER);
        card.addView(sub, U.llp(U.MATCH, U.WRAP, 0, 0, 0, 14));

        final FrameLayout qrWrap = new FrameLayout(this);
        qrWrap.setPadding(V.dp(10), V.dp(10), V.dp(10), V.dp(10));
        qrWrap.setBackground(V.shape(0xFFFFFFFF, 14, 0));
        final ImageView qrImg = new ImageView(this);
        qrImg.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qrWrap.addView(qrImg, new FrameLayout.LayoutParams(V.dp(160), V.dp(160)));
        qrWrap.setVisibility(View.INVISIBLE);
        card.addView(qrWrap, U.llp(U.WRAP, U.WRAP, 0, 0, 0, 10));

        final TextView codeView = V.text(this, "\u2026", 24f, 800, 0xFFFFFFFF);
        codeView.setLetterSpacing(0.18f);
        card.addView(codeView, U.llp(U.WRAP, U.WRAP, 0, 0, 0, 4));

        final TextView urlView = V.text(this, "", 10.5f, 600, accent);
        urlView.setSingleLine(true);
        card.addView(urlView, U.llp(U.WRAP, U.WRAP, 0, 0, 0, 6));

        final TextView statusView = V.text(this, "Requesting activation code from Trakt\u2026",
                10f, 400, U.alpha(V.TEXT, 0.72f));
        statusView.setGravity(Gravity.CENTER);
        card.addView(statusView, U.llp(U.MATCH, U.WRAP, 0, 0, 0, 14));

        TextView cancelBtn = modalButton("Cancel", this::closeTraktSignIn);
        card.addView(cancelBtn, U.llp(U.WRAP, U.WRAP, 0, 0, 0, 0));

        ov.addView(card, U.flp(V.dp(390), U.WRAP, Gravity.CENTER));
        float top = 0f;
        for (int i = 0; i < rootView.getChildCount(); i++) top = Math.max(top, rootView.getChildAt(i).getZ());
        ov.setOutlineProvider(null);
        ov.setTranslationZ(top + 2f);
        rootView.addView(ov, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        ov.bringToFront();
        traktOverlay = ov;
        cancelBtn.post(cancelBtn::requestFocus);

        final android.content.Context app = getApplicationContext();
        U.IO.execute(() -> {
            final TraktClient.DeviceCode dc = TraktClient.requestDeviceCode(app);
            U.MAIN.post(() -> {
                if (tok != traktPollToken || traktOverlay == null || isDestroyed()) return;
                if (dc == null) {
                    codeView.setText("Error");
                    statusView.setText("Couldn't reach Trakt. Check your Client ID and internet connection.");
                    return;
                }
                try {
                    qrImg.setImageBitmap(QrCode.toBitmap(dc.verificationUrl, V.dp(168)));
                    qrWrap.setVisibility(View.VISIBLE);
                } catch (Throwable ignored) {}
                codeView.setText(dc.userCode);
                urlView.setText(dc.verificationUrl);
                statusView.setText("Waiting for Trakt sign-in\u2026");

                final long deadlineMs = System.currentTimeMillis() + dc.expiresIn * 1000L;
                final int[] intervalSec = {Math.max(5, dc.interval)};
                final Runnable[] poller = new Runnable[1];
                poller[0] = () -> {
                    if (tok != traktPollToken || traktOverlay == null || isDestroyed()) return;
                    if (System.currentTimeMillis() >= deadlineMs) {
                        statusView.setText("Code expired. Press Cancel and try again.");
                        return;
                    }
                    U.IO.execute(() -> {
                        final TraktClient.PollResult pr = TraktClient.pollDeviceToken(app, dc.deviceCode);
                        U.MAIN.post(() -> {
                            if (tok != traktPollToken || traktOverlay == null || isDestroyed()) return;
                            if ("ok".equals(pr.status)) {
                                String label = TextUtils.isEmpty(pr.username) ? "Connected!" : "Signed in as @" + pr.username;
                                statusView.setText("\u2713  " + label);
                                refreshAll();
                                say("Trakt " + label, Toast.LENGTH_SHORT);
                                U.MAIN.postDelayed(() -> {
                                    if (tok == traktPollToken) {
                                        closeTraktSignIn();
                                        maybePromptLocalWatchlistCopy();
                                    }
                                }, 1400);
                            } else if ("pending".equals(pr.status)) {
                                traktPollTick = poller[0];
                                U.MAIN.postDelayed(poller[0], intervalSec[0] * 1000L);
                            } else if ("slow_down".equals(pr.status)) {
                                intervalSec[0] += 5;
                                traktPollTick = poller[0];
                                U.MAIN.postDelayed(poller[0], intervalSec[0] * 1000L);
                            } else if ("denied".equals(pr.status)) {
                                statusView.setText("Sign-in was cancelled on Trakt.");
                            } else if ("expired".equals(pr.status)) {
                                statusView.setText("Code expired. Press Cancel and try again.");
                            } else {
                                statusView.setText("Trakt sign-in failed (" + pr.status + "). Try again.");
                            }
                        });
                    });
                };
                traktPollTick = poller[0];
                U.MAIN.postDelayed(poller[0], intervalSec[0] * 1000L);
            });
        });
    }

    private void closeTraktSignIn() {
        traktPollToken++;
        if (traktPollTick != null) {
            U.MAIN.removeCallbacks(traktPollTick);
            traktPollTick = null;
        }
        if (traktOverlay != null) {
            if (traktOverlay.getParent() == rootView) rootView.removeView(traktOverlay);
            traktOverlay = null;
            for (int i = 0; i < rootView.getChildCount(); i++) {
                View ch = rootView.getChildAt(i);
                if (ch instanceof ViewGroup) ((ViewGroup) ch).setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            }
        }
        if (traktReturnFocus != null && traktReturnFocus.isAttachedToWindow()) {
            final View rf = traktReturnFocus;
            traktReturnFocus = null;
            rf.post(rf::requestFocus);
        } else {
            traktReturnFocus = null;
        }
    }

    /** One-time prompt on first Trakt connect when local Watchlist has items. Never deletes local items. */
    private void maybePromptLocalWatchlistCopy() {
        if (isDestroyed() || prefs.getBoolean(U.P_TRAKT_WL_PROMPTED, false)) return;
        final List<Nuvio.Item> local = Watchlist.load(this);
        if (local.isEmpty()) return;
        prefs.edit().putBoolean(U.P_TRAKT_WL_PROMPTED, true).apply();
        String title = "Copy " + local.size() + " local watchlist "
                + (local.size() == 1 ? "item" : "items") + " to Trakt?";
        glassMenu.show(title, new String[] {"Copy to Trakt", "Skip"}, which -> {
            if (which != 0) return;
            say("Copying watchlist to Trakt\u2026", Toast.LENGTH_SHORT);
            final android.content.Context app = getApplicationContext();
            U.IO.execute(() -> {
                int copied = TraktClient.pushLocalWatchlist(app, local);
                U.MAIN.post(() -> {
                    if (isDestroyed()) return;
                    say(copied > 0 ? "Copied " + copied + " items to Trakt" : "Couldn't copy watchlist right now",
                            Toast.LENGTH_SHORT);
                });
            });
        });
    }

    private void editTmdbOnTv() {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        input.setHint("Paste TMDB API Key or Read Access Token");
        input.setText(prefs.getString("tmdb_key", ""));
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("TMDB API key")
                .setMessage("Accepts either TMDB's short API Key or long Read Access Token. Tip: Phone setup (QR) is much faster.")
                .setView(input)
                .setPositiveButton("Save", (d, w) -> {
                    final String key = PhoneSetup.cleanTmdbKey(input.getText().toString());
                    if (key.isEmpty()) {
                        prefs.edit().putString("tmdb_key", "").apply();
                        say("TMDB key cleared", Toast.LENGTH_SHORT);
                        for (Runnable r : refreshers) r.run();
                        return;
                    }
                    String fmtErr = PhoneSetup.validateTmdbKeyFormat(key);
                    if (fmtErr != null) {
                        say(fmtErr, Toast.LENGTH_LONG);
                        return;
                    }
                    say("Checking TMDB key\u2026", Toast.LENGTH_SHORT);
                    U.IO.execute(() -> {
                        int code = PhoneSetup.verifyTmdbKeyOnline(key);
                        U.MAIN.post(() -> {
                            if (code == 401 || code == 403) {
                                say("TMDB rejected that key — double-check you copied it cleanly", Toast.LENGTH_LONG);
                                return;
                            }
                            prefs.edit().putString("tmdb_key", key).apply();
                            say(code == 200 ? "TMDB key verified and saved" : "TMDB key saved (offline, not verified)", Toast.LENGTH_SHORT);
                            if (!isFinishing() && !isDestroyed()) {
                                for (Runnable r : refreshers) r.run();
                            }
                        });
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void chooseWeatherLocation() {
        String[] opts = {"Detect automatically", "Type a city\u2026"};
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Weather location")
                .setItems(opts, (d, which) -> {
                    if (which == 0) {
                        Weather.clearManualCity(prefs);
                        say("Weather set to Automatic", Toast.LENGTH_SHORT);
                        for (Runnable r : refreshers) r.run();
                    } else {
                        editWeatherCityOnTv();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void editWeatherCityOnTv() {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setHint("e.g. Ghent, Belgium or Austin, TX");
        if (prefs.getBoolean("wx_manual", false)) {
            input.setText(prefs.getString("wx_city", ""));
            input.setSelection(input.getText().length());
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Weather city")
                .setMessage("Enter a city name (optional: add state or country). You can also set this from Phone setup (QR).")
                .setView(input)
                .setPositiveButton("Search", (d, w) -> {
                    final String q = input.getText().toString().trim();
                    if (q.isEmpty()) return;
                    say("Searching\u2026", Toast.LENGTH_SHORT);
                    U.IO.execute(() -> {
                        List<Weather.GeoMatch> found = null;
                        String err = null;
                        try {
                            found = Weather.searchCity(q);
                        } catch (Throwable t) {
                            err = "Couldn't reach Open-Meteo right now";
                        }
                        final List<Weather.GeoMatch> matches = found;
                        final String fail = err;
                        U.MAIN.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            if (fail != null) {
                                say(fail, Toast.LENGTH_LONG);
                                return;
                            }
                            if (matches == null || matches.isEmpty()) {
                                say("No matching city found", Toast.LENGTH_LONG);
                                return;
                            }
                            if (matches.size() == 1) {
                                Weather.GeoMatch m = matches.get(0);
                                Weather.saveManualCity(prefs, m);
                                say("Weather set to " + m.label(), Toast.LENGTH_SHORT);
                                for (Runnable r : refreshers) r.run();
                                return;
                            }
                            String[] labels = new String[matches.size()];
                            for (int i = 0; i < matches.size(); i++) labels[i] = matches.get(i).label();
                            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                                    .setTitle("Pick your city")
                                    .setItems(labels, (d2, idx) -> {
                                        Weather.GeoMatch m = matches.get(idx);
                                        Weather.saveManualCity(prefs, m);
                                        say("Weather set to " + m.label(), Toast.LENGTH_SHORT);
                                        for (Runnable r : refreshers) r.run();
                                    })
                                    .setNegativeButton("Cancel", null)
                                    .show();
                        });
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ------------------------------------------------------------------ pieces

    private void section(String title) {
        TextView t = V.caps(this, title, 8.5f, accent);
        t.setLetterSpacing(0.14f);
        sectionHeaders.add(t);
        list.addView(t, U.llp(U.WRAP, U.WRAP, 10, list.getChildCount() == 0 ? 0 : 14, 0, 8));
    }

    private LinearLayout rowBase(String title, String subtitle) {
        final LinearLayout row = U.row(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(V.dp(10), 0, V.dp(10), 0);
        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        row.setTag(title);
        row.setBackground(V.shape(0, 10, 0));
        LinearLayout texts = U.col(this);
        TextView tt = V.text(this, title, 11.5f, 500, V.TEXT);
        V.ellipsize(tt);
        texts.addView(tt);
        String help = subtitle;
        if (TextUtils.isEmpty(help)) {
            if ("Theme".equals(title)) help = "Colours your accents and the subtle tint of the glass";
            else if ("Change title every".equals(title)) help = "Spotlight advances while More info has focus";
            else if ("Apps & sources".equals(title)) help = "Choose your Nuvio app and restore hidden apps or services";
            else if ("Sleep timer".equals(title)) help = "The Shield and TV go to sleep: OK for 30, 60 or 90 minutes or after your film";
        }
        rowHelp.put(row, help == null ? "" : help);
        row.addView(texts, new LinearLayout.LayoutParams(0, U.WRAP, 1f));
        wireDetailRowKeys(row, false);
        list.addView(row, U.llp(U.MATCH, V.dp(33), 0, 1, 0, 1));
        return row;
    }

    private void focusStyle(final View row, final TextView value) {
        row.setOnFocusChangeListener((v, has) -> {
            v.setBackground(has ? V.cinemaSurface(true, 10) : V.shape(0, 10, 0));
            if (value != null) value.setTextColor(has ? 0xFFFFFFFF : 0xB3FFFFFF);
            if (has) {
                helpText.setText(rowHelp.get(row));
                paneHint.setText("OK Select  \u00b7  \u2190 Categories");
            }
        });
    }

    private LinearLayout choice(String title, final String key, final int def, final int[] values, final String[] labels) {
        return choice(title, null, key, def, values, labels);
    }

    private LinearLayout choice(String title, String subtitle, final String key, final int def, final int[] values, final String[] labels) {
        final LinearLayout row = rowBase(title, subtitle);
        final TextView val = settingsText(this, "", 13.5f, 0xCCFFFFFF, U.MED);
        val.setSingleLine(true);
        val.setEllipsize(TextUtils.TruncateAt.END);
        val.setGravity(Gravity.CENTER);
        val.setPadding(U.s(6), 0, 0, 0);
        val.setMaxWidth(U.s(220));
        row.addView(val, U.llp(U.WRAP, U.WRAP, 14, 0, 0, 0));
        final Runnable refresh = () -> {
            int v = prefs.getInt(key, def);
            int idx = indexOf(values, v);
            boolean focused = row.hasFocus();
            Label fn = labelFns.get(key);
            SpannableStringBuilder sb = new SpannableStringBuilder();
            if (focused) sb.append("\u2039  ");
            sb.append(fn != null ? fn.of(v, labels[idx]) : labels[idx]);
            if (focused) sb.append("  \u203a");
            val.setText(sb);
            val.setBackground(null);
            val.setTextColor(focused ? 0xFFFFFFFF : 0xCCFFFFFF);
        };
        refreshers.add(refresh);
        focusStyle(row, val);
        View.OnFocusChangeListener base = row.getOnFocusChangeListener();
        row.setOnFocusChangeListener((v, has) -> {
            base.onFocusChange(v, has);
            if (has) paneHint.setText("\u2039 \u203a Change  \u00b7  Back Categories");
            refresh.run();
        });
        row.setOnKeyListener((v, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                List<View> all = new ArrayList<>();
                collectFocusables(list, all);
                int idx = all.indexOf(row);
                if (idx >= 0) {
                    int next = idx + (code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
                    if (next < 0 || next >= all.size()) return true;
                    all.get(next).requestFocus();
                    return true;
                }
            }
            int dir = 0;
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) dir = 1;
            else if (code == KeyEvent.KEYCODE_DPAD_LEFT) dir = -1;
            else if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) dir = 1;
            if (dir == 0) return false;
            int idx = indexOf(values, prefs.getInt(key, def));
            int n = (idx + dir + values.length) % values.length;
            prefs.edit().putInt(key, values[n]).apply();
            refreshAll();
            return true;
        });
        refresh.run();
        return row;
    }

    private View boolChoice(String title, String subtitle, final String key, final boolean def, final String offLabel, final String onLabel) {
        final LinearLayout row = rowBase(title, subtitle);
        final TextView val = settingsText(this, "", 13.5f, 0xCCFFFFFF, U.MED);
        val.setSingleLine(true);
        val.setGravity(Gravity.CENTER);
        val.setPadding(U.s(6), 0, 0, 0);
        row.addView(val, U.llp(U.WRAP, U.WRAP, 14, 0, 0, 0));
        final Runnable refresh = () -> {
            boolean on = prefs.getBoolean(key, def);
            boolean focused = row.hasFocus();
            String lab = on ? onLabel : offLabel;
            val.setText(focused ? "\u2039  " + lab + "  \u203a" : lab);
            val.setTextColor(focused ? 0xFFFFFFFF : 0xCCFFFFFF);
        };
        refreshers.add(refresh);
        focusStyle(row, val);
        View.OnFocusChangeListener base = row.getOnFocusChangeListener();
        row.setOnFocusChangeListener((v, has) -> {
            base.onFocusChange(v, has);
            if (has) paneHint.setText("\u2039 \u203a Change  \u00b7  Back Categories");
            refresh.run();
        });
        row.setOnKeyListener((v, code, e) -> {
            if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                List<View> all = new ArrayList<>();
                collectFocusables(list, all);
                int idx = all.indexOf(row);
                if (idx >= 0) {
                    int next = idx + (code == KeyEvent.KEYCODE_DPAD_DOWN ? 1 : -1);
                    if (next < 0 || next >= all.size()) return true;
                    all.get(next).requestFocus();
                    return true;
                }
            }
            if (code != KeyEvent.KEYCODE_DPAD_RIGHT && code != KeyEvent.KEYCODE_DPAD_LEFT
                    && code != KeyEvent.KEYCODE_DPAD_CENTER && code != KeyEvent.KEYCODE_ENTER) return false;
            prefs.edit().putBoolean(key, !prefs.getBoolean(key, def)).apply();
            refreshAll();
            return true;
        });
        refresh.run();
        return row;
    }

    private View toggle(String title, String subtitle, final String key, final boolean def) {
        return switchRow(title, subtitle, () -> prefs.getBoolean(key, def), () -> {
            prefs.edit().putBoolean(key, !prefs.getBoolean(key, def)).apply();
            for (Runnable r : refreshers) r.run();
        });
    }

    interface On { boolean get(); }

    /** A row with an on/off switch. The switch shows isOn; pressing OK runs onClick, which changes it. */
    private View switchRow(String title, String subtitle, final On isOn, final Runnable onClick) {
        final LinearLayout row = rowBase(title, subtitle);
        final View sw = new View(this);
        final View knob = new View(this);
        FrameLayout track = new FrameLayout(this);
        track.addView(sw, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        track.addView(knob, U.flp(U.s(18), U.s(18), Gravity.CENTER_VERTICAL | Gravity.START, 3, 0, 3, 0));
        row.addView(track, U.llp(U.s(44), U.s(24), 16, 0, 0, 0));
        final Runnable refresh = () -> {
            boolean on = isOn.get();
            sw.setBackground(U.round(on ? accent : 0x38FFFFFF, 12));
            knob.setBackground(U.round(0xFFFFFFFF, 9));
            knob.animate().translationX(on ? U.f(20) : 0).setDuration(150).start();
        };
        refreshers.add(refresh);
        focusStyle(row, null);
        row.setOnClickListener(v -> onClick.run());
        refresh.run();
        return row;
    }

    interface Text { CharSequence get(); }

    /** Optional per-setting value text, e.g. stars for the rating or the weather glyph for Live Weather. */
    interface Label { CharSequence of(int value, String label); }
    private final Map<String, Label> labelFns = new HashMap<>();

    /** The film in Continue watching, for "sleep after this film". */
    private volatile String afterTitle;
    private volatile long afterRemaining;

    private static final String TVLAUNCHER = "com.google.android.tvlauncher", TVREC = "com.google.android.tvrecommendations";

    private boolean dnsOn() {
        return "hostname".equals(Settings.Global.getString(getContentResolver(), "private_dns_mode"));
    }

    private boolean fullOff() {
        return Settings.System.getInt(getContentResolver(), "power_key_definition", 0) == 1;
    }

    private boolean fastAnim() {
        return Settings.Global.getFloat(getContentResolver(), "window_animation_scale", 1f) < 0.9f;
    }

    private boolean enabled(String pkg) {
        try {
            int st = getPackageManager().getApplicationEnabledSetting(pkg);
            return st == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT || st == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
        } catch (Throwable notInstalled) {
            return false;
        }
    }

    private boolean vesperIsHome() {
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        android.content.pm.ResolveInfo r = getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
        return r != null && r.activityInfo != null && getPackageName().equals(r.activityInfo.packageName);
    }

    private String currentA11y() {
        return Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
    }

    private boolean a11yEnabled() {
        return Settings.Secure.getInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1;
    }

    private static final String OK_MARKER = "__VESPER_OK__";

    interface Cmd { String get(); }

    /** True when the colon-separated enabled_accessibility_services list contains pkg/cls (full or short form). */
    static boolean hasAccessibilityService(String current, String pkg, String cls) {
        if (current == null || current.isEmpty() || "null".equals(current)) return false;
        String full = pkg + "/" + cls;
        String shortForm = cls.startsWith(pkg + ".") ? pkg + "/" + cls.substring(pkg.length()) : full;
        for (String raw : current.split(":")) {
            String part = raw.trim();
            if (part.equals(full) || part.equals(shortForm)) return true;
        }
        return false;
    }

    /** Adds pkg/cls to a colon-separated accessibility-service list while preserving all other entries without duplicates. */
    static String addAccessibilityService(String current, String pkg, String cls) {
        String full = pkg + "/" + cls;
        String remaining = removeAccessibilityService(current, pkg, cls);
        return remaining.isEmpty() ? full : remaining + ":" + full;
    }

    /** Removes pkg/cls (full or short form) from a colon-separated accessibility-service list, preserving all other entries. */
    static String removeAccessibilityService(String current, String pkg, String cls) {
        if (current == null || current.isEmpty() || "null".equals(current)) return "";
        String full = pkg + "/" + cls;
        String shortForm = cls.startsWith(pkg + ".") ? pkg + "/" + cls.substring(pkg.length()) : full;
        StringBuilder sb = new StringBuilder();
        for (String raw : current.split(":")) {
            String part = raw.trim();
            if (part.isEmpty() || "null".equals(part) || part.equals(full) || part.equals(shortForm)) continue;
            if (sb.length() > 0) sb.append(':');
            sb.append(part);
        }
        return sb.toString();
    }

    static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    /** Evaluates whether a local-ADB device tweak actually succeeded instead of treating any output as success. */
    static boolean commandSucceeded(String output, Boolean stateOk) {
        if (output == null) return false;
        if (stateOk != null) return stateOk;
        if (!output.contains(OK_MARKER)) return false;
        String body = output.replace(OK_MARKER, "").trim().toLowerCase(java.util.Locale.ROOT);
        if (body.isEmpty()) return true;
        return !(body.contains("exception") || body.contains("error:") || body.contains("failure")
                || body.contains("permission denied") || body.contains("inaccessible or not found")
                || body.contains("unknown package"));
    }

    /** Asks first via Liquid Glass modal, runs the command through local ADB, and verifies the resulting state before reporting success. */
    private void confirmRun(String title, String message, final Cmd cmdSupplier, final On verified, final Runnable onDone) {
        glassMenu.confirm(title, message, "Yes, apply", () -> {
            say("Working\u2026", Toast.LENGTH_SHORT);
            U.ADB.execute(() -> {
                final String cmd = cmdSupplier.get();
                final String out = AdbLocal.exec(getApplicationContext(), "( " + cmd + " ) && echo " + OK_MARKER);
                Boolean stateOk = null;
                if (out != null && verified != null) {
                    boolean ok = verified.get();
                    if (!ok) {
                        try { Thread.sleep(150); } catch (InterruptedException ignored) {}
                        ok = verified.get();
                    }
                    stateOk = ok;
                }
                final boolean succeeded = commandSucceeded(out, stateOk);
                U.MAIN.post(() -> {
                    android.content.Context ctx = getApplicationContext();
                    if (out == null) {
                        if ("waiting".equals(AdbLocal.state)) {
                            say("Allow the network debugging prompt on screen (tick Always allow), then try again", Toast.LENGTH_LONG);
                        } else if (!isFinishing() && !isDestroyed()) {
                            glassMenu.confirm("Network debugging needed",
                                    "This tweak uses on-device Network debugging:\n"
                                            + "1. System settings \u2192 Device Preferences \u2192 About \u2192 press Build 7 times\n"
                                            + "2. Back \u2192 Developer options \u2192 turn on Network debugging\n"
                                            + "3. Try again and pick \"Always allow\" on the prompt\n\n"
                                            + "(Google TV boxes that only offer Wireless debugging don't support this tweak.)",
                                    "Open System settings",
                                    () -> Apps.start(SettingsActivity.this, new Intent(Settings.ACTION_SETTINGS)));
                        }
                    } else if (!succeeded) {
                        say("Couldn't apply that change on this device", Toast.LENGTH_LONG);
                    } else {
                        if (onDone != null) onDone.run(); // gives its own feedback
                        else say("Done", Toast.LENGTH_SHORT);
                    }
                    if (!isFinishing() && !isDestroyed()) {
                        for (Runnable r : refreshers) r.run();
                    }
                });
            });
        });
    }

    private LinearLayout action(String title, final Text value, final Runnable onClick) {
        return action(title, null, value, onClick);
    }

    private LinearLayout action(String title, String subtitle, final Text value, final Runnable onClick) {
        final LinearLayout row = rowBase(title, subtitle);
        final TextView val = settingsText(this, "", 13, 0xB3FFFFFF, U.REG);
        val.setSingleLine(true);
        val.setEllipsize(TextUtils.TruncateAt.END);
        val.setMaxWidth(U.s(220));
        val.setGravity(Gravity.END);
        row.addView(val, U.llp(U.WRAP, U.WRAP, 12, 0, 0, 0));
        final Runnable refresh = () -> val.setText(value == null ? "" : value.get());
        refreshers.add(refresh);
        focusStyle(row, val);
        if (onClick != null) row.setOnClickListener(v -> { onClick.run(); refresh.run(); });
        refresh.run();
        return row;
    }

    private void buildNuvioStatus() {
        final LinearLayout row = rowBase("Continue watching access", connectionDetail);
        final TextView value = V.text(this, connectionReady ? "Allowed" : "Allow \u203a", 10, 400, 0xB3FFFFFF);
        row.addView(value, U.llp(U.WRAP, U.WRAP, 12, 0, 0, 0));
        statusRow = row;
        statusValue = value;
        focusStyle(row, value);
        row.setOnClickListener(view -> requestWatchNextAccess());
    }

    private void updateConnectionStatus() {
        if (connectionLoading) return;
        connectionLoading = true;
        final String pkg = U.nuvioPkg(this);
        final boolean fillOthers = prefs.getBoolean(U.P_HERO_FILL, true);
        U.IO.execute(() -> {
            final Nuvio.Result result = Nuvio.load(getApplicationContext(), fillOthers);
            for (Nuvio.Item it : result.continueWatching) {
                if (it.durationMs > 60_000L && it.positionMs > 0 && it.durationMs > it.positionMs) {
                    afterRemaining = it.durationMs - it.positionMs;
                    afterTitle = it.title;
                    break;
                }
            }
            U.MAIN.post(() -> {
                connectionLoading = false;
                if (isFinishing() || isDestroyed()) return;
                if (!pkg.equals(U.nuvioPkg(this))) { updateConnectionStatus(); return; }
                String app = U.nuvioLabel(this, pkg);
                boolean permOk = hasTvListingsPerm() && result.error == null;
                int nuvioCount = Math.max(result.nuvioPicks, result.nuvioContinue);
                int otherCw = Math.max(0, result.continueWatching.size() - result.nuvioContinue);
                int total = nuvioCount + otherCw;
                connectionNuvioCount = nuvioCount;
                connectionTotalCount = total;
                connectionReady = permOk;

                if (!permOk) {
                    connectionDetail = "Select to allow reading Continue watching from TV apps";
                    connectionLabel.setText("Continue watching  \u00b7  Permission needed");
                } else if (total == 0) {
                    connectionDetail = "Allowed \u2014 nothing shared yet. Start something in Nuvio, Jellyfin, or another TV app";
                    connectionLabel.setText("\u25cf  Continue watching allowed  \u00b7  No active titles");
                } else if (nuvioCount > 0 && otherCw > 0) {
                    connectionDetail = nuvioCount + " from " + app + " \u00b7 " + otherCw + " from other apps";
                    connectionLabel.setText("\u25cf  " + app + " (" + nuvioCount + ") + " + otherCw + " other titles");
                } else if (nuvioCount > 0) {
                    connectionDetail = nuvioCount + " titles (" + result.nuvioContinue + " in Continue watching) from " + app;
                    connectionLabel.setText("\u25cf  " + app + " connected  \u00b7  " + nuvioCount + " titles");
                } else {
                    connectionDetail = otherCw + " in Continue watching from other TV apps";
                    connectionLabel.setText("\u25cf  Continue watching  \u00b7  " + otherCw + " titles");
                }
                if (statusRow != null) {
                    rowHelp.put(statusRow, connectionDetail);
                    statusValue.setText(connectionReady ? (total > 0 ? "Allowed \u00b7 " + total : "Allowed") : "Allow \u203a");
                    if (statusRow.hasFocus()) helpText.setText(connectionDetail);
                }
                refreshAll();
            });
        });
    }

    private TextView settingsText(android.content.Context context, String text, float units, int colour, Typeface face) {
        int weight = face == U.BOLD ? 700 : face == U.MED ? 500 : 400;
        return V.text(context, text, units * .75f, weight, colour);
    }

    @Override public void onRequestPermissionsResult(int c, String[] p, int[] r) {
        super.onRequestPermissionsResult(c, p, r);
        for (Runnable x : refreshers) x.run();
        updateConnectionStatus();
    }

    private void registerValueGlyphs() {
        final int g = U.s(13);
        labelFns.put(U.P_ATMOSPHERE, (v, lab) -> {
            if (v != AtmosphereView.MODE_LIVE_WEATHER || !prefs.contains("wx_temp")) return lab;
            return Glyphs.with(Glyphs.weather(this, prefs.getInt("wx_code", 0), prefs.getBoolean("wx_day", true), U.s(15)),
                    "Live  \u00b7  " + U.formatTemp(this, prefs.getInt("wx_temp", 0)));
        });
        labelFns.put(U.P_POSTER_LABELS, (v, lab) -> Glyphs.with(Glyphs.poster(g, 0xCCFFFFFF), lab));
        labelFns.put(U.P_SPOT_MIN_RATING, (v, lab) -> v <= 0 ? "Any"
                : Glyphs.with(Glyphs.stars(v / 20f, U.s(10), 0xFFF2C06A, 0x38FFFFFF), String.format(java.util.Locale.ROOT, "%.1f", v / 10f)));
        labelFns.put(U.P_HERO_SECS, (v, lab) -> Glyphs.with(Glyphs.ring(v / 60f, g, 0x38FFFFFF, accent), lab));
    }

    private CharSequence sleepValue() {
        if (!Sleep.active(this)) return "Off";
        return Glyphs.with(Glyphs.moon(U.s(12), 0xE6FFFFFF), Sleep.label(this));
    }

    /** OK steps Off, 30, 60, 90 minutes, after the film in Continue watching, then Off again. */
    private void nextSleep() {
        int[] order = {0, 30, 60, 90, -1};
        int mode = Sleep.mode(this), idx = 0;
        for (int i = 0; i < order.length; i++) if (order[i] == mode) idx = i;
        int next = order[(idx + 1) % order.length];
        if (next == -1 && afterTitle == null) next = 0;
        long now = System.currentTimeMillis();
        if (next == 0) {
            Sleep.cancel(this);
        } else if (next > 0) {
            long at = now + next * 60_000L;
            Sleep.set(this, next, at, next + " min  \u00b7  " + Sleep.clock(this, at));
        } else {
            long at = now + afterRemaining + 3 * 60_000L; // a few minutes for the credits
            String t = afterTitle.length() > 22 ? afterTitle.substring(0, 21).trim() + "\u2026" : afterTitle;
            Sleep.set(this, -1, at, "After " + t + "  \u00b7  " + Sleep.clock(this, at));
        }
    }

    private String themeName() {
        String id = prefs.getString("theme", "ember");
        for (String[] t : V.THEMES) if (t[0].equals(id)) return t[1];
        return "Ember";
    }

    private void applyTheme(String id) {
        prefs.edit().putString("theme", id).apply();
        V.loadTheme(this);
        V.artAccent = null;
        accent = V.cinemaAccent();
        drawerGlass.setGlassTint(glassTint(peekActive));
        for (TextView sh : sectionHeaders) sh.setTextColor(accent);
        for (TextView sh : railPersonalHeaders) sh.setTextColor(accent);
        if (brandMark != null) brandMark.setColor(accent);
        if (scopeBadge != null && scopeBadge.getVisibility() == View.VISIBLE && findCategory(page).personal) {
            scopeBadge.setTextColor(accent);
            scopeBadge.setBackground(V.shape(U.alpha(accent, 0.16f), 99, U.alpha(accent, 0.42f)));
        }
        updateRailSelectionStyle();
        refreshAll();
    }

    // ------------------------------------------------------------------ Storage
    // The 16 GB Shield fills up: apps grow their caches until Android warns that space is low. This section shows
    // a visual storage bar, clears every app's cache in one go ("pm trim-caches", through local ADB) and lists
    // the biggest apps, each opening its App info.

    private static final class AppSize { String pkg, label; long app, data, total; }
    private List<AppSize> bigApps;  // biggest apps first; null = not measured yet
    private long cacheBytes = -1;   // all apps' caches together; -1 = not measured yet
    private int measureTicket;      // newest scan; older in-flight results are dropped
    private boolean remeasureOnResume;

    private void buildStorageSection() {
        section("STORAGE");
        long free = freeBytes();
        long total = Math.max(1L, totalBytes());
        long used = Math.max(0L, total - free);
        float usedFrac = Math.max(0.04f, Math.min(1f, used / (float) total));

        // Visual storage summary card: pressing OK clears all app caches.
        final LinearLayout card = U.col(this);
        card.setPadding(V.dp(14), V.dp(12), V.dp(14), V.dp(12));
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        card.setTag("Clear app caches");
        card.setBackground(V.shape(0x14FFFFFF, 14, 0x22FFFFFF));

        LinearLayout top = U.row(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = V.text(this, "Internal storage", 11.5f, 600, V.TEXT);
        top.addView(title, new LinearLayout.LayoutParams(0, U.WRAP, 1));
        final TextView freeTxt = V.text(this,
                Formatter.formatShortFileSize(this, free) + " free of " + Formatter.formatShortFileSize(this, total),
                10f, 600, accent);
        top.addView(freeTxt);
        card.addView(top, U.llp(U.MATCH, U.WRAP, 0, 0, 0, 8));

        // Progress bar (track + weighted accent fill)
        LinearLayout bar = U.row(this);
        bar.setBackground(V.shape(0x22FFFFFF, 99, 0));
        final View fill = new View(this);
        fill.setBackground(V.shape(accent, 99, 0));
        bar.addView(fill, new LinearLayout.LayoutParams(0, U.MATCH, usedFrac));
        View rem = new View(this);
        bar.addView(rem, new LinearLayout.LayoutParams(0, U.MATCH, Math.max(0.01f, 1f - usedFrac)));
        card.addView(bar, U.llp(U.MATCH, V.dp(6), 0, 0, 0, 10));

        LinearLayout bot = U.row(this);
        bot.setGravity(Gravity.CENTER_VERTICAL);
        final TextView cacheTxt = V.text(this,
                cacheBytes > 0 ? "App caches: " + Formatter.formatShortFileSize(this, cacheBytes) : "Clear temporary files across all apps",
                9.5f, 400, U.alpha(V.TEXT, 0.70f));
        V.ellipsize(cacheTxt);
        bot.addView(cacheTxt, new LinearLayout.LayoutParams(0, U.WRAP, 1));

        final TextView clearPill = V.text(this, "Clear caches", 9.5f, 600, V.INK);
        clearPill.setPadding(V.dp(10), V.dp(4), V.dp(10), V.dp(4));
        clearPill.setBackground(V.shape(accent, 99, 0));
        bot.addView(clearPill, U.llp(U.WRAP, U.WRAP, 10, 0, 0, 0));
        card.addView(bot, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        refreshers.add(() -> {
            long f = freeBytes(), tot = Math.max(1L, totalBytes());
            freeTxt.setText(Formatter.formatShortFileSize(this, f) + " free of " + Formatter.formatShortFileSize(this, tot));
            freeTxt.setTextColor(accent);
            fill.setBackground(V.shape(accent, 99, 0));
            clearPill.setBackground(V.shape(accent, 99, 0));
            cacheTxt.setText(cacheBytes > 0 ? "App caches: " + Formatter.formatShortFileSize(this, cacheBytes)
                    : "Clear temporary files across all apps");
        });
        rowHelp.put(card, "Deletes the temporary files apps keep. Your sign-ins, downloads and settings stay intact.");
        card.setOnFocusChangeListener((v, has) -> {
            v.setBackground(has ? V.cinemaSurface(true, 14) : V.shape(0x14FFFFFF, 14, 0x22FFFFFF));
            if (has) {
                helpText.setText(rowHelp.get(card));
                paneHint.setText("OK Clear caches  \u00b7  \u2190 Categories");
            }
        });
        card.setOnClickListener(v -> clearCaches());
        wireDetailRowKeys(card, false);
        list.addView(card, U.llp(U.MATCH, U.WRAP, 0, 0, 0, 8));

        if (!usageAccess()) {
            action("Show biggest apps", "Lets Vesper read how much space each app takes (Usage access)", () -> "Allow",
                    () -> confirmRun("Let Vesper see app sizes?",
                            "Turns on Usage access for Vesper, so it can list the apps that take the most space.",
                            () -> "appops set " + getPackageName() + " GET_USAGE_STATS allow",
                            this::usageAccess, this::remeasure));
            return;
        }
        if (bigApps == null) {
            action("Measuring app sizes\u2026", "Reading installed app storage in the background", () -> "", null);
            measureStorage();
            return;
        }
        int shown = Math.min(6, bigApps.size());
        for (int i = 0; i < shown; i++) {
            final AppSize a = bigApps.get(i);
            String sub = a.app > 0
                    ? "App " + Formatter.formatShortFileSize(this, a.app) + "  \u00b7  data "
                            + Formatter.formatShortFileSize(this, a.data) + "  \u00b7  OK for App info"
                    : "Data " + Formatter.formatShortFileSize(this, a.data) + "  \u00b7  OK for App info";
            action(a.label, sub, () -> Formatter.formatShortFileSize(this, a.total), () -> {
                remeasureOnResume = true;
                Apps.start(this, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.parse("package:" + a.pkg)));
            });
        }
    }

    private static long freeBytes() {
        try { return new StatFs(Environment.getDataDirectory().getPath()).getAvailableBytes(); } catch (Throwable t) { return 0; }
    }

    private static long totalBytes() {
        try { return new StatFs(Environment.getDataDirectory().getPath()).getTotalBytes(); } catch (Throwable t) { return 0; }
    }

    private boolean usageAccess() {
        try {
            AppOpsManager ops = (AppOpsManager) getSystemService(APP_OPS_SERVICE);
            int mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED || (mode == AppOpsManager.MODE_DEFAULT
                    && checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED);
        } catch (Throwable t) {
            return false;
        }
    }

    /** Sizes every installed app in the background, then redraws Device & storage if it's still open. */
    private void measureStorage() {
        final int ticket = ++measureTicket;
        final android.content.Context app = getApplicationContext();
        U.IO.execute(() -> {
            List<AppSize> all = new ArrayList<>();
            long cache = 0;
            try {
                StorageStatsManager ssm = (StorageStatsManager) app.getSystemService(STORAGE_STATS_SERVICE);
                PackageManager pm = app.getPackageManager();
                for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
                    try {
                        StorageStats st = ssm.queryStatsForPackage(ai.storageUuid, ai.packageName, android.os.Process.myUserHandle());
                        // Unmodified preinstalled apps live on read-only /system, so only their /data usage counts against free space.
                        boolean romOnly = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                                && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                        AppSize a = new AppSize();
                        a.pkg = ai.packageName;
                        a.label = String.valueOf(pm.getApplicationLabel(ai));
                        a.app = romOnly ? 0 : st.getAppBytes();
                        a.data = st.getDataBytes(); // includes the cache
                        a.total = a.app + a.data;
                        cache += st.getCacheBytes();
                        if (a.total > 0) all.add(a);
                    } catch (Throwable skip) {
                        // an app being installed or removed right now
                    }
                }
            } catch (Throwable ignored) {}
            Collections.sort(all, (x, y) -> Long.compare(y.total, x.total));
            final List<AppSize> top = new ArrayList<>(all.subList(0, Math.min(8, all.size())));
            final long caches = cache;
            U.MAIN.post(() -> {
                if (ticket != measureTicket) return;
                bigApps = top;
                cacheBytes = caches;
                redrawStorage();
            });
        });
    }

    private void remeasure() {
        if (bigApps == null) {
            cacheBytes = -1;
            measureTicket++;
            redrawStorage();
            return;
        }
        // Keep the list on screen while the sizes are read again, so focus stays on the app you just opened.
        measureStorage();
    }

    /** Rebuilds the Device & storage pane without jumping scroll or stealing rail focus; waits while a dialog is open. */
    private void redrawStorage() {
        if (isFinishing() || isDestroyed() || !"device".equals(page)) return;
        if (glassMenu != null && glassMenu.isOpen()) { U.MAIN.postDelayed(this::redrawStorage, 400); return; }
        final View f = getCurrentFocus();
        final boolean wasRail = isInRail(f);
        final Object tag = f == null ? null : f.getTag();
        final int sy = scroll.getScrollY();
        buildDetail();
        scroll.post(() -> {
            scroll.scrollTo(0, sy);
            if (!wasRail) focusRow(tag instanceof String ? (String) tag : null);
        });
    }

    private void clearCaches() {
        final long before = freeBytes();
        confirmRun("Clear all app caches?",
                "Deletes the temporary files apps keep to start faster. Your sign-ins, downloads and settings stay. "
                        + "Apps may take a moment longer the first time you open them again.",
                () -> "pm trim-caches 1000G", null, () -> {
                    long freed = freeBytes() - before;
                    say(freed > 1_000_000 ? "Freed " + Formatter.formatShortFileSize(this, freed) : "Done: there was nothing left to clear", Toast.LENGTH_LONG);
                    remeasure();
                });
    }

    private void done() {
        say("Done", Toast.LENGTH_SHORT);
    }

    // ------------------------------------------------------------------ Netflix button (SHIELD remote)
    // NVIDIA's system starts Netflix straight from the button, before any app sees the key, so the only way
    // to stop it is to switch the Netflix app off (its data and sign-in are kept). The button then opens
    // Netflix's Play Store page instead, and HomeButtonService sends you straight back from there.

    private static final String NETFLIX = "com.netflix.ninja";

    /** 1 = Netflix is installed and on, 0 = installed but switched off, -1 = not installed. */
    private int netflixState() {
        try {
            int s = getPackageManager().getApplicationEnabledSetting(NETFLIX);
            return s == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    || s == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                    || s == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED ? 0 : 1;
        } catch (IllegalArgumentException notInstalled) {
            return -1;
        }
    }

    /** The button is "disabled" when it can't start Netflix and Vesper sends you back from the Play Store. */
    private boolean netflixButtonOff() {
        return netflixState() != 1 && prefs.getBoolean(U.P_QUIET_NETFLIX, true);
    }

    private void setQuietNetflix(boolean quiet) {
        prefs.edit().putBoolean(U.P_QUIET_NETFLIX, quiet).apply();
        for (Runnable r : refreshers) r.run();
    }

    private void toggleNetflixButton() {
        final int state = netflixState();
        if (netflixButtonOff()) { // give the button back to Netflix
            if (state == 0) {
                confirmRun("Turn the Netflix button back on?",
                        "Netflix is switched back on and the button opens it again.",
                        () -> "pm enable " + NETFLIX, () -> netflixState() == 1,
                        () -> { setQuietNetflix(false); done(); });
            } else {
                setQuietNetflix(false); // no Netflix: the button opens its Play Store page again
            }
        } else {
            if (state == 1) {
                confirmRun("Disable the Netflix button?",
                        "This switches off the Netflix app (your sign-in and data are kept), so the button can't start it. "
                                + "Netflix leaves All apps until you turn this off again.",
                        () -> "pm disable-user --user 0 " + NETFLIX, () -> netflixState() == 0,
                        () -> { setQuietNetflix(true); done(); });
            } else {
                setQuietNetflix(true);
            }
        }
    }

    private int hiddenCwCount() {
        return HomeActivity.parseHiddenCw(prefs.getString(U.P_CW_HIDDEN, "")).size();
    }

    private void unhideAllContinue() {
        prefs.edit().remove(U.P_CW_HIDDEN).apply();
        say("Hidden Continue watching titles restored", Toast.LENGTH_SHORT);
    }

    private void unhideAllForYou() {
        ForYou.clearHidden(this);
        say("Hidden For you titles restored", Toast.LENGTH_SHORT);
    }

    private int hiddenCount() {
        int n = 0;
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) if (e.getKey().startsWith("hide_")) n++;
        return n;
    }

    private void unhideAll() {
        SharedPreferences.Editor e = prefs.edit();
        for (String k : new ArrayList<>(prefs.getAll().keySet())) if (k.startsWith("hide_")) e.remove(k);
        e.apply();
        say("All apps are back on Home", Toast.LENGTH_SHORT);
    }

    private int hiddenServicesCount() {
        int n = 0;
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (e.getKey().startsWith("svc_hide_") && Boolean.TRUE.equals(e.getValue())) n++;
        }
        return n;
    }

    private void unhideAllServices() {
        SharedPreferences.Editor e = prefs.edit();
        for (String k : new ArrayList<>(prefs.getAll().keySet())) if (k.startsWith("svc_hide_")) e.remove(k);
        e.apply();
        say("All streaming services are back on Home", Toast.LENGTH_SHORT);
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "1.0";
        }
    }

    private static int indexOf(int[] a, int v) {
        for (int i = 0; i < a.length; i++) if (a[i] == v) return i;
        return 0;
    }

    // ------------------------------------------------------------------ Profiles & visual Avatar Picker

    private String profilesSummary() {
        List<Profiles.Profile> all = Profiles.list(this);
        Profiles.Profile cur = Profiles.active(this);
        if (all.size() <= 1) return "Add profiles \u203a";
        return (cur == null ? "" : cur.name + " \u00b7 ") + all.size() + " profiles \u203a";
    }

    private void buildProfiles() {
        List<Profiles.Profile> all = Profiles.list(this);
        String activeId = Profiles.activeId(this);
        section("PEOPLE ON THIS TV");
        final boolean profilesOn = Profiles.hasProfiles(this);
        if (!profilesOn) {
            // A new TV, or profiles turned off: no stand-in "Me" row, just what profiles do.
            TextView intro = V.text(this, "Profiles are off: everyone shares one Home. Add a profile to give each person "
                    + "their own Watchlist, For you, Continue watching, theme and language. What you have now becomes the first profile.",
                    10f, 400, U.alpha(V.TEXT, 0.7f));
            intro.setLineSpacing(V.dpf(2f), 1f);
            list.addView(intro, U.llp(U.MATCH, U.WRAP, 10, 0, 10, 8));
        }
        for (final Profiles.Profile p : profilesOn ? all : new ArrayList<Profiles.Profile>()) {
            final boolean isActive = p.id.equals(activeId);
            String help = isActive
                    ? (all.size() == 1 ? "Your profile. Press OK to rename, change avatar or colour, or turn profiles off"
                            : "Active profile. Press OK to rename, change avatar or colour")
                    : "Press OK to switch to " + p.name + ", rename, change avatar or delete";
            final LinearLayout row = rowBase(p.name, help);
            AvatarArt.AvatarView av = new AvatarArt.AvatarView(this);
            av.bind(this, p);
            av.setRing(true);
            row.addView(av, 0, U.llp(V.dp(28), V.dp(28), 0, 0, 12, 0));
            String rightTxt = isActive ? "Active" : "\u203a";
            final TextView val = settingsText(this, rightTxt, 13, isActive ? accent : 0xB3FFFFFF, U.REG);
            val.setSingleLine(true);
            row.addView(val, U.llp(U.WRAP, U.WRAP, 12, 0, 0, 0));
            focusStyle(row, val);
            row.setOnClickListener(v -> openProfileActions(p));
        }
        if (all.size() < Profiles.MAX_PROFILES) {
            action("+ Add profile", "Create a profile with its own Watchlist, For you, Continue watching, theme & language",
                    () -> "\u203a", this::startAddProfile);
        }
        if (all.size() > 1) {
            section("SWITCHING");
            toggle("Ask who\u2019s watching on wake",
                    "Show the profile picker when the TV starts or wakes from standby. It waits for your pick; Back keeps the current profile",
                    U.P_PROFILE_WAKE, false);
        }
        section("BACKUP & RESTORE");
        action("Backup & restore (QR)", "Export or restore all settings, profiles, watchlists and avatar photos as a single file on your phone",
                () -> "QR \u203a", this::showPhoneSetup);
    }

    private void openProfileActions(final Profiles.Profile p) {
        final List<Profiles.Profile> all = Profiles.list(this);
        final boolean isActive = p.id.equals(Profiles.activeId(this));
        final List<String> opts = new ArrayList<>();
        final List<Runnable> acts = new ArrayList<>();
        if (!isActive) {
            opts.add("Switch to " + p.name);
            acts.add(() -> {
                if (Profiles.switchTo(this, p.id)) {
                    V.loadTheme(this);
                    V.artAccent = null;
                    accent = V.cinemaAccent();
                    drawerGlass.setGlassTint(glassTint(peekActive));
                    say("Switched to " + p.name, Toast.LENGTH_SHORT);
                    build(false);
                    list.post(() -> focusRow(p.name));
                }
            });
        }
        opts.add("Choose avatar");
        acts.add(() -> showAvatarPicker(p));
        opts.add("Change colour");
        acts.add(() -> pickProfileColor(p));
        opts.add("Rename");
        acts.add(() -> promptProfileName("Rename profile", p.name, name -> {
            Profiles.update(this, p.id, name, null, null);
            build(false);
            list.post(() -> focusRow(Profiles.Model.sanitizeName(name)));
        }));
        opts.add("Upload photo from phone (QR)");
        acts.add(this::showPhoneSetup);
        if (all.size() == 1 && Profiles.hasProfiles(this)) {
            opts.add("Turn off profiles");
            acts.add(() -> glassMenu.confirm("Turn off profiles?",
                    "Removes " + p.name + "\u2019s name, avatar and colour. The Watchlist, theme, language, For you picks "
                            + "and Live TV favourites stay on this TV.",
                    "Turn off", () -> {
                        if (!Profiles.turnOff(this)) return;
                        say("Profiles are off", Toast.LENGTH_SHORT);
                        build(false);
                        list.post(() -> focusRow("+ Add profile"));
                    }));
        }
        if (all.size() > 1) {
            opts.add("Delete profile");
            acts.add(() -> glassMenu.confirmDanger("Delete " + p.name + "?",
                    "Removes " + p.name + "\u2019s Watchlist, For you picks, Live TV favourites and avatar photo. Shared TV settings stay intact.",
                    "Delete", () -> {
                        Profiles.delete(this, p.id);
                        V.loadTheme(this);
                        V.artAccent = null;
                        accent = V.cinemaAccent();
                        drawerGlass.setGlassTint(glassTint(peekActive));
                        say("Deleted " + p.name, Toast.LENGTH_SHORT);
                        build(false);
                        list.post(() -> focusRow(null));
                    }));
        }
        glassMenu.show(p.name, opts.toArray(new String[0]), which -> acts.get(which).run());
    }

    private void startAddProfile() {
        promptProfileName("New profile name", "", name -> {
            Profiles.Profile created = Profiles.add(this, name, 0, "");
            if (created == null) {
                say("Maximum of " + Profiles.MAX_PROFILES + " profiles reached", Toast.LENGTH_SHORT);
                return;
            }
            say("Added " + created.name, Toast.LENGTH_SHORT);
            build(false);
            list.post(() -> {
                focusRow(created.name);
                showAvatarPicker(created);
            });
        });
    }

    private interface NameCb { void onName(String name); }

    private void promptProfileName(String title, String initial, final NameCb cb) {
        glassMenu.prompt(title, "e.g. Alex, Sam, Mila", initial, "Save", cb::onName);
    }

    private void pickProfileColor(final Profiles.Profile p) {
        int cur = 0;
        for (int i = 0; i < Profiles.PALETTE.length; i++) if (Profiles.PALETTE[i] == p.color) { cur = i; break; }
        String[] labels = new String[Profiles.PALETTE_NAMES.length];
        int[] dots = new int[labels.length];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = Profiles.PALETTE_NAMES[i] + (i == cur ? "  \u2713" : "");
            dots[i] = Profiles.PALETTE[i];
        }
        glassMenu.showSwatches("Colour for " + p.name, labels, dots, cur, which -> {
            Profiles.update(this, p.id, null, Profiles.PALETTE[which], null);
            build(false);
            list.post(() -> focusRow(p.name));
        });
    }

    private void showAvatarPicker(final Profiles.Profile p) {
        closeAvatarOverlay();
        final Profiles.Profile fresh = Profiles.Model.find(Profiles.list(this), p.id);
        final Profiles.Profile prof = fresh != null ? fresh : p;

        final FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(0xD905070C);
        scrim.setClickable(true);

        LinearLayout card = U.col(this);
        card.setPadding(V.dp(26), V.dp(22), V.dp(26), V.dp(22));
        Glass.Panel cardBg = new Glass.Panel(card, 20f, 0xCC111622, 235);
        card.setBackground(cardBg);
        card.setClipChildren(false);
        card.setClipToPadding(false);

        // Header: live preview + profile name + quick actions (Initial / Colour / Photo from phone)
        LinearLayout top = U.row(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        final AvatarArt.AvatarView preview = new AvatarArt.AvatarView(this);
        preview.bind(this, prof);
        preview.setRing(true);
        top.addView(preview, U.llp(V.dp(54), V.dp(54), 0, 0, 14, 0));

        LinearLayout metaCol = U.col(this);
        TextView title = V.text(this, "Avatar for " + prof.name, 16, 700, V.TEXT);
        metaCol.addView(title);
        final TextView sub = V.text(this, prof.iconKey() != null ? AvatarArt.labelFor(prof.iconKey())
                : (prof.hasPhoto() ? "Custom photo" : "Initial"), 10.5f, 500, U.alpha(V.TEXT, 0.65f));
        metaCol.addView(sub, U.llp(U.WRAP, U.WRAP, 0, 2, 0, 0));
        top.addView(metaCol, new LinearLayout.LayoutParams(0, U.WRAP, 1));

        TextView initBtn = modalButton("Initial", () -> {
            Profiles.update(this, prof.id, null, null, "");
            closeAvatarOverlay();
            build(false);
            list.post(() -> focusRow(prof.name));
        });
        top.addView(initBtn, U.llp(U.WRAP, U.WRAP, 8, 0, 0, 0));

        TextView colorBtn = modalButton("Colour", () -> {
            closeAvatarOverlay();
            pickProfileColor(prof);
        });
        top.addView(colorBtn, U.llp(U.WRAP, U.WRAP, 8, 0, 0, 0));

        TextView photoBtn = modalButton("Phone photo", () -> {
            closeAvatarOverlay();
            showPhoneSetup();
        });
        top.addView(photoBtn, U.llp(U.WRAP, U.WRAP, 8, 0, 0, 0));
        card.addView(top, U.llp(U.MATCH, U.WRAP, 0, 0, 0, 16));

        // 4 rows x 6 columns of all 24 built-in Canvas avatars, in the chooser's order (a varied first row)
        View focusMe = null;
        int cols = 6;
        int cell = V.dp(56);
        int gap = V.dp(10);
        final String[] order = AvatarArt.PICKER_ORDER;
        for (int r = 0; r < order.length; r += cols) {
            LinearLayout row = U.row(this);
            row.setGravity(Gravity.CENTER_HORIZONTAL);
            row.setClipChildren(false);
            row.setClipToPadding(false);
            for (int c = 0; c < cols && r + c < order.length; c++) {
                final String key = order[r + c];
                final String lab = AvatarArt.labelFor(key);
                final boolean selected = key.equals(prof.iconKey());
                final FrameLayout tile = new FrameLayout(this);
                tile.setFocusable(true);
                tile.setFocusableInTouchMode(true);
                tile.setContentDescription(lab);
                tile.setPadding(V.dp(4), V.dp(4), V.dp(4), V.dp(4));
                final GradientDrawable idleBg = V.shape(selected ? 0x26FFFFFF : 0x00000000, 99, selected ? 0xCCFFFFFF : 0x22FFFFFF);
                final GradientDrawable focBg = V.shape(0x28FFFFFF, 99, 0xFFFFFFFF);
                focBg.setStroke(V.dp(2f), 0xFFFFFFFF);
                tile.setBackground(idleBg);

                AvatarArt.AvatarView av = new AvatarArt.AvatarView(this);
                av.bindRaw(prof.color, prof.initial(), key, null);
                tile.addView(av, new FrameLayout.LayoutParams(cell, cell));
                tile.setOnFocusChangeListener((v, has) -> {
                    tile.setBackground(has ? focBg : idleBg);
                    tile.animate().scaleX(has ? 1.12f : 1f).scaleY(has ? 1.12f : 1f).setDuration(V.FOCUS_MS).start();
                    if (has) {
                        preview.bindRaw(prof.color, prof.initial(), key, null);
                        sub.setText(lab);
                    }
                });
                tile.setOnClickListener(v -> {
                    Profiles.update(this, prof.id, null, null, "icon:" + key);
                    closeAvatarOverlay();
                    build(false);
                    list.post(() -> focusRow(prof.name));
                });
                LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(cell + V.dp(8), cell + V.dp(8));
                if (c > 0) tp.leftMargin = gap;
                row.addView(tile, tp);
                if (selected || focusMe == null) focusMe = tile;
            }
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(U.WRAP, U.WRAP);
            if (r > 0) rp.topMargin = gap;
            card.addView(row, rp);
        }

        scrim.addView(card, U.flp(V.dp(500), U.WRAP, Gravity.CENTER));
        V.unclipAll(card);
        avatarOverlay = scrim;
        avatarReturnFocus = getCurrentFocus();
        for (int i = 0; i < rootView.getChildCount(); i++) {
            View ch = rootView.getChildAt(i);
            if (ch instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) ch;
                avatarBlocked.add(vg);
                avatarSavedFocus.add(vg.getDescendantFocusability());
                vg.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            }
        }
        // The Settings panel is raised (elevation), so a plain child added after it still draws under it:
        // lift the picker above everything, as the phone-setup overlay does.
        float topZ = 0f;
        for (int i = 0; i < rootView.getChildCount(); i++) topZ = Math.max(topZ, rootView.getChildAt(i).getZ());
        scrim.setOutlineProvider(null);
        scrim.setTranslationZ(topZ + 2f);
        rootView.addView(scrim, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        scrim.bringToFront();
        final View target = focusMe != null ? focusMe : initBtn;
        target.post(target::requestFocus);
    }

    private void closeAvatarOverlay() {
        if (avatarOverlay != null) {
            for (int i = 0; i < avatarBlocked.size(); i++) {
                avatarBlocked.get(i).setDescendantFocusability(avatarSavedFocus.get(i));
            }
            avatarBlocked.clear();
            avatarSavedFocus.clear();
            rootView.removeView(avatarOverlay);
            avatarOverlay = null;
            // Back on the row the picker was opened from (callers that rebuild the list move focus after this).
            View rf = avatarReturnFocus;
            avatarReturnFocus = null;
            if (rf != null && rf.isAttachedToWindow()) rf.requestFocus();
        }
    }
}
