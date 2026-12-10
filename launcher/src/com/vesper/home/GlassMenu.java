package com.vesper.home;

import android.app.Activity;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Sleek floating Liquid Glass context menu & confirmation modal replacing stock Android
 * AlertDialogs. Traps D-pad focus cleanly while open, removes synchronously when handing off
 * to another modal, and notifies the host on open/close so Atmosphere can pause/resume.
 */
final class GlassMenu {
    interface Pick { void onPick(int index); }
    interface Text { void onText(String text); }

    private final Activity act;
    private final FrameLayout host;
    private final Runnable onStateChange;
    private FrameLayout overlay;
    private View returnFocus;
    private final List<ViewGroup> blockedSiblings = new ArrayList<>();
    private final List<Integer> savedFocusability = new ArrayList<>();
    private final List<View> blockedSelfFocus = new ArrayList<>();
    // The text prompt's field, and the window's keyboard mode to put back when the prompt closes (-1: none).
    private EditText promptInput;
    private int savedSoftInput = -1;

    GlassMenu(Activity act, FrameLayout host) {
        this(act, host, null);
    }

    GlassMenu(Activity act, FrameLayout host, Runnable onStateChange) {
        this.act = act;
        this.host = host;
        this.onStateChange = onStateChange;
    }

    boolean isOpen() { return overlay != null; }

    void show(String title, String[] options, final Pick pick) {
        showInternal(title, null, options, 0, -1, pick);
    }

    void show(String title, String[] options, int initialFocus, final Pick pick) {
        showInternal(title, null, options, initialFocus, -1, pick);
    }

    /** A menu whose options each start with a colour dot ({@code colors[i]}, or 0 for none). */
    void showSwatches(String title, String[] options, int[] colors, int initialFocus, final Pick pick) {
        showInternal(title, null, options, initialFocus, -1, colors, pick);
    }

    /** A menu with a short status line under its title; {@code danger} (or -1) is the option shown in red. */
    void show(String title, String message, String[] options, int danger, final Pick pick) {
        showInternal(title, message, options, 0, danger, pick);
    }

    void confirm(String title, String message, String yesLabel, final Runnable onYes) {
        showInternal(title, message, new String[] {yesLabel, "Cancel"}, 0, -1, which -> {
            if (which == 0 && onYes != null) onYes.run();
        });
    }

    /** For something that can't be undone: Cancel comes first and has focus, the action is red. */
    void confirmDanger(String title, String message, String yesLabel, final Runnable onYes) {
        showInternal(title, message, new String[] {"Cancel", yesLabel}, 0, 1, which -> {
            if (which == 1 && onYes != null) onYes.run();
        });
    }

    private static final int DANGER = 0xFFFF7A72;

    private void showInternal(String title, String message, String[] options, int initialFocus, final int danger, final Pick pick) {
        showInternal(title, message, options, initialFocus, danger, null, pick);
    }

    private void showInternal(String title, String message, String[] options, int initialFocus, final int danger,
                              final int[] swatches, final Pick pick) {
        dismissImmediate(false);
        returnFocus = act.getCurrentFocus();
        blockSiblings();
        final FrameLayout ov = newOverlay();
        final LinearLayout card = newCard();

        if (!TextUtils.isEmpty(title)) {
            TextView tt = V.text(act, title, 14.5f, 700, V.TEXT);
            tt.setMaxLines(2);
            tt.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
            tp.bottomMargin = V.dp(TextUtils.isEmpty(message) ? 12 : 6);
            card.addView(tt, tp);
        }

        if (!TextUtils.isEmpty(message)) {
            TextView msg = V.text(act, message, 11.5f, 400, U.alpha(V.TEXT, 0.76f));
            msg.setLineSpacing(V.dpf(2.5f), 1f);
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
            mp.bottomMargin = V.dp(14);
            card.addView(msg, mp);
        }

        LinearLayout listBox = options.length > 7 ? U.col(act) : card;
        if (listBox != card) {
            listBox.setPadding(V.dp(4), V.dp(3), V.dp(4), V.dp(3));
            listBox.setClipChildren(false);
            listBox.setClipToPadding(false);
        }

        View focusBtn = null;
        int wantFocus = Math.max(0, Math.min(options.length - 1, initialFocus));
        final List<TextView> rows = new ArrayList<>(options.length);
        for (int i = 0; i < options.length; i++) {
            final int idx = i;
            final TextView row = optionRow(options[i], i == danger);
            row.setId(View.generateViewId());
            if (swatches != null && i < swatches.length && swatches[i] != 0) {
                GradientDrawable dot = new GradientDrawable();
                dot.setShape(GradientDrawable.OVAL);
                dot.setColor(swatches[i]);
                dot.setStroke(Math.max(1, V.dp(1)), 0x40FFFFFF);
                dot.setSize(V.dp(14), V.dp(14));
                row.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null);
                row.setCompoundDrawablePadding(V.dp(10));
            }
            row.setOnKeyListener((v, code, ev) ->
                    ev.getAction() == KeyEvent.ACTION_DOWN
                            && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT));
            row.setOnClickListener(v -> {
                View prev = returnFocus;
                // Hand focus back before the overlay goes: when the focused button is removed, Android moves
                // focus to the first focusable view on screen (in Settings, the back arrow).
                restoreSiblings();
                if (prev != null && prev.isAttachedToWindow()) prev.requestFocus();
                // Remove synchronously so handing off to DetailsSheet never ghosts or collides
                dismissImmediate(false);
                if (pick != null) pick.onPick(idx);
                // If callback didn't open another modal or move focus, restore focus cleanly
                if (act.getCurrentFocus() == null && prev != null && prev.isAttachedToWindow()) {
                    prev.post(prev::requestFocus);
                }
            });
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
            if (i > 0) rp.topMargin = V.dp(7);
            listBox.addView(row, rp);
            rows.add(row);
            if (i == wantFocus || focusBtn == null) focusBtn = row;
        }
        // Explicitly chain vertical focus and clamp edges so D-pad can never escape the menu.
        for (int i = 0; i < rows.size(); i++) {
            TextView r = rows.get(i);
            int id = r.getId();
            r.setNextFocusLeftId(id);
            r.setNextFocusRightId(id);
            r.setNextFocusUpId(i > 0 ? rows.get(i - 1).getId() : id);
            r.setNextFocusDownId(i + 1 < rows.size() ? rows.get(i + 1).getId() : id);
        }

        if (listBox != card) {
            ScrollView sv = new ScrollView(act);
            sv.setVerticalScrollBarEnabled(false);
            sv.setClipChildren(false);
            sv.setClipToPadding(false);
            sv.addView(listBox, new FrameLayout.LayoutParams(U.MATCH, U.WRAP));
            card.addView(sv, new LinearLayout.LayoutParams(U.MATCH, V.dp(360)));
        }

        int widthDp = TextUtils.isEmpty(message) ? 340 : 410;
        present(ov, card, new FrameLayout.LayoutParams(V.dp(widthDp), U.WRAP, Gravity.CENTER), focusBtn);
    }

    /**
     * A glass text prompt (profile names). The keyboard's Done/Enter saves, Back or Cancel closes. The card sits in
     * the upper half and the window doesn't resize while it's open, so the on-screen keyboard neither covers it nor
     * squeezes the Settings drawer. An empty field doesn't save.
     */
    void prompt(String title, String hint, String initial, String okLabel, final Text cb) {
        dismissImmediate(false);
        returnFocus = act.getCurrentFocus();
        blockSiblings();
        final FrameLayout ov = newOverlay();
        final LinearLayout card = newCard();

        if (!TextUtils.isEmpty(title)) {
            TextView tt = V.text(act, title, 14.5f, 700, V.TEXT);
            tt.setSingleLine(true);
            tt.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
            tp.bottomMargin = V.dp(12);
            card.addView(tt, tp);
        }

        final EditText input = new EditText(act);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setTextSize(TypedValue.COMPLEX_UNIT_PX, V.dpf(13.5f));
        input.setTypeface(V.font(act, 600));
        input.setTextColor(V.TEXT);
        input.setHintTextColor(U.alpha(V.TEXT, 0.42f));
        input.setHint(hint == null ? "" : hint);
        input.setText(initial == null ? "" : initial);
        input.setSelection(input.getText().length());
        input.setPadding(V.dp(14), V.dp(11), V.dp(14), V.dp(11));
        input.setIncludeFontPadding(false);
        final GradientDrawable fieldIdle = V.shape(0x1FFFFFFF, 12, 0);
        fieldIdle.setStroke(Math.max(1, V.dp(0.8f)), 0x33FFFFFF);
        final GradientDrawable fieldFocus = V.shape(0x29FFFFFF, 12, 0);
        fieldFocus.setStroke(Math.max(1, V.dp(1.5f)), V.FOCUS);
        input.setBackground(fieldIdle);
        input.setOnFocusChangeListener((v, has) -> input.setBackground(has ? fieldFocus : fieldIdle));
        card.addView(input, new LinearLayout.LayoutParams(U.MATCH, U.WRAP));

        final boolean[] done = {false};
        final Runnable save = () -> {
            if (done[0] || promptInput != input) return;
            String text = input.getText().toString().trim();
            if (text.isEmpty()) { input.requestFocus(); return; }
            done[0] = true;
            View prev = returnFocus;
            restoreSiblings();
            if (prev != null && prev.isAttachedToWindow()) prev.requestFocus();
            dismissImmediate(false);
            if (cb != null) cb.onText(text);
            if (act.getCurrentFocus() == null && prev != null && prev.isAttachedToWindow()) prev.post(prev::requestFocus);
        };
        input.setOnEditorActionListener((v, actionId, ev) -> {
            boolean enterKey = ev != null && (ev.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    || ev.getKeyCode() == KeyEvent.KEYCODE_NUMPAD_ENTER);
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_NEXT || (enterKey && ev.getAction() == KeyEvent.ACTION_DOWN)) {
                save.run();
                return true;
            }
            return enterKey; // swallow the Enter key-up too, so it can't move focus to Cancel
        });

        TextView ok = optionRow(okLabel, false);
        ok.setOnClickListener(v -> save.run());
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
        op.topMargin = V.dp(14);
        card.addView(ok, op);
        TextView cancel = optionRow("Cancel", false);
        cancel.setOnClickListener(v -> dismiss(true));
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(U.MATCH, U.WRAP);
        np.topMargin = V.dp(7);
        card.addView(cancel, np);
        for (View b : new View[] {ok, cancel}) {
            b.setOnKeyListener((v, code, ev) -> ev.getAction() == KeyEvent.ACTION_DOWN
                    && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT));
        }

        // Keep the window as it is while the keyboard is up (no resize of the drawer behind the prompt).
        WindowManager.LayoutParams wl = act.getWindow().getAttributes();
        savedSoftInput = wl.softInputMode;
        act.getWindow().setSoftInputMode((wl.softInputMode & WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE)
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
        promptInput = input;

        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(V.dp(380), U.WRAP, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        cp.topMargin = V.dp(64);
        present(ov, card, cp, input);
        input.postDelayed(() -> {
            if (promptInput != input || !input.hasFocus()) return;
            InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        }, 220);
    }

    private void blockSiblings() {
        // Block focus on all sibling views (including self-focusable ScrollViews) behind the modal
        blockedSiblings.clear();
        savedFocusability.clear();
        blockedSelfFocus.clear();
        for (int i = 0; i < host.getChildCount(); i++) {
            View ch = host.getChildAt(i);
            if (ch instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) ch;
                blockedSiblings.add(vg);
                savedFocusability.add(vg.getDescendantFocusability());
                vg.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            }
            if (ch.isFocusable()) {
                blockedSelfFocus.add(ch);
                ch.setFocusable(false);
            }
        }
    }

    private FrameLayout newOverlay() {
        final FrameLayout ov = new FrameLayout(act);
        ov.setBackgroundColor(0xD605070C); // dark enough that video, subtitles and rows behind don't compete
        ov.setClickable(true);
        ov.setOnClickListener(v -> dismiss(true));
        ov.setFocusable(false);
        ov.setFocusableInTouchMode(false);
        return ov;
    }

    private LinearLayout newCard() {
        final LinearLayout card = U.col(act);
        card.setPadding(V.dp(22), V.dp(18), V.dp(22), V.dp(18));
        card.setClipChildren(false);
        card.setClipToPadding(false);
        GradientDrawable cardBg = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {0xF8161B28, 0xF80C0F18});
        cardBg.setCornerRadius(V.dpf(20));
        cardBg.setStroke(Math.max(1, V.dp(1)), 0x45FFFFFF);
        card.setBackground(cardBg);
        return card;
    }

    private TextView optionRow(String label, final boolean red) {
        final int ink = red ? DANGER : U.alpha(V.TEXT, 0.86f);
        final TextView row = V.text(act, label, 12.5f, red ? 700 : 600, ink);
        row.setPadding(V.dp(14), V.dp(10), V.dp(14), V.dp(10));
        row.setFocusable(true);
        row.setFocusableInTouchMode(true);
        final GradientDrawable idle = V.shape(red ? 0x1AFF5A5A : 0x14FFFFFF, 12, 0);
        idle.setStroke(Math.max(1, V.dp(0.8f)), red ? 0x59FF6B6B : 0x24FFFFFF);
        row.setBackground(idle);
        row.setOnFocusChangeListener((v, has) -> {
            if (has) {
                GradientDrawable foc = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {0x26FFFFFF, 0x6E0C1018});
                foc.setCornerRadius(V.dpf(12));
                foc.setStroke(Math.max(1, V.dp(1.5f)), V.FOCUS);
                row.setBackground(foc);
                row.setTextColor(red ? DANGER : V.TEXT);
            } else {
                row.setBackground(idle);
                row.setTextColor(ink);
            }
            row.animate().scaleX(has ? 1.025f : 1f).scaleY(has ? 1.025f : 1f).setDuration(V.FOCUS_MS).start();
        });
        return row;
    }

    private void present(FrameLayout ov, View card, FrameLayout.LayoutParams cp, View focusBtn) {
        ov.addView(card, cp);
        overlay = ov;
        // Raised views (the Settings drawer floats at 16dp) draw above later siblings, so lift the overlay
        // just above the highest one; no outline, so it casts no shadow.
        float top = 0f;
        for (int i = 0; i < host.getChildCount(); i++) top = Math.max(top, host.getChildAt(i).getZ());
        ov.setOutlineProvider(null);
        ov.setTranslationZ(top + 1f);
        host.addView(ov, new FrameLayout.LayoutParams(U.MATCH, U.MATCH));
        ov.bringToFront();

        ov.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        ov.animate().alpha(1f).setDuration(160).start();
        card.animate().scaleX(1f).scaleY(1f).setDuration(190).setInterpolator(new DecelerateInterpolator(1.6f)).start();

        if (onStateChange != null) onStateChange.run();
        if (focusBtn != null) {
            final View ff = focusBtn;
            ff.post(ff::requestFocus);
        }
    }

    boolean handleBack() {
        if (!isOpen()) return false;
        dismiss(true);
        return true;
    }

    void dismiss(boolean restoreFocus) {
        if (overlay == null) return;
        final FrameLayout ov = overlay;
        overlay = null;
        closePrompt();
        restoreSiblings();
        ov.animate().cancel();
        ov.animate().alpha(0f).setDuration(130).withEndAction(() -> {
            if (ov.getParent() == host) host.removeView(ov);
        }).start();
        restoreFocusIfNeeded(restoreFocus);
        if (onStateChange != null) onStateChange.run();
    }

    void dismissImmediate(boolean restoreFocus) {
        if (overlay == null) return;
        final FrameLayout ov = overlay;
        overlay = null;
        closePrompt();
        restoreSiblings();
        ov.animate().cancel();
        if (ov.getParent() == host) host.removeView(ov);
        restoreFocusIfNeeded(restoreFocus);
        if (onStateChange != null) onStateChange.run();
    }

    /** Hides the keyboard and gives the window its keyboard mode back after a text prompt. */
    private void closePrompt() {
        if (promptInput != null) {
            InputMethodManager imm = (InputMethodManager) act.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(promptInput.getWindowToken(), 0);
            promptInput = null;
        }
        if (savedSoftInput != -1) {
            act.getWindow().setSoftInputMode(savedSoftInput);
            savedSoftInput = -1;
        }
    }

    private void restoreSiblings() {
        for (int i = 0; i < blockedSiblings.size(); i++) {
            blockedSiblings.get(i).setDescendantFocusability(savedFocusability.get(i));
        }
        blockedSiblings.clear();
        savedFocusability.clear();
        for (int i = 0; i < blockedSelfFocus.size(); i++) {
            blockedSelfFocus.get(i).setFocusable(true);
        }
        blockedSelfFocus.clear();
    }

    private void restoreFocusIfNeeded(boolean restoreFocus) {
        if (restoreFocus && returnFocus != null) {
            final View rf = returnFocus;
            returnFocus = null;
            rf.post(rf::requestFocus);
        } else {
            returnFocus = null;
        }
    }
}
