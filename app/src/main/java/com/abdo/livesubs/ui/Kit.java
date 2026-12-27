package com.abdo.livesubs.ui;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Building blocks shared by all screens: large type, clear focus for a remote control, right to left. */
public final class Kit {

    public static final int INK = 0xFF0D1424, PANEL = 0xFF18223A, PANEL_HI = 0xFF22304F, LINE = 0xFF2C3B5E;
    public static final int AMBER = 0xFFF2B632, TEXT = 0xFFEEF2FA, SOFT = 0xFFA9B6D0, GOOD = 0xFF6FD08C, BAD = 0xFFFF8A7A;

    private static Typeface regular, bold;

    private Kit() { }

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static Typeface regular(Context c) {
        if (regular == null) regular = load(c, "fonts/ui.ttf", Typeface.DEFAULT);
        return regular;
    }

    static Typeface bold(Context c) {
        if (bold == null) bold = load(c, "fonts/subtitle.ttf", Typeface.DEFAULT_BOLD);
        return bold;
    }

    private static Typeface load(Context c, String path, Typeface other) {
        try { return Typeface.createFromAsset(c.getAssets(), path); } catch (RuntimeException e) { return other; }
    }

    public static TextView text(Context c, CharSequence s, float size, int color, boolean strong) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        t.setTextColor(color);
        t.setTypeface(strong ? bold(c) : regular(c));
        t.setTextDirection(View.TEXT_DIRECTION_RTL);
        t.setTextAlignment(View.TEXT_ALIGNMENT_VIEW_START);
        t.setIncludeFontPadding(false);
        t.setLineSpacing(0, 1.18f);
        return t;
    }

    public static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        return l;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private static Drawable shape(Context c, int fill, int stroke, float width) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(c, 10));
        if (stroke != 0) g.setStroke(dp(c, width), stroke);
        return g;
    }

    /** Focus is shown by a thick amber frame, visible from the sofa. */
    private static Drawable surface(Context c, int fill, int focused) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, shape(c, focused, AMBER, 3));
        s.addState(new int[]{android.R.attr.state_focused}, shape(c, focused, fill == AMBER ? Color.WHITE : AMBER, 3));
        s.addState(new int[]{}, shape(c, fill, 0, 0));
        return s;
    }

    /** A pressable block with a title and one explaining line. */
    public static final class Card extends LinearLayout {
        public final TextView title, note;
        private boolean primary;

        public Card(Context c, String t, String n, boolean primary, Runnable click) {
            super(c);
            setOrientation(VERTICAL);
            setLayoutDirection(LAYOUT_DIRECTION_RTL);
            setGravity(Gravity.CENTER_VERTICAL);
            int h = dp(c, 20), v = dp(c, primary ? 18 : 14);
            setPadding(h, v, h, v);
            setFocusable(true);
            setClickable(true);
            title = text(c, t, primary ? 23 : 18, TEXT, true);
            note = text(c, n, primary ? 15 : 14, SOFT, false);
            note.setPadding(0, dp(c, 5), 0, 0);
            note.setVisibility(n.isEmpty() ? GONE : VISIBLE);
            addView(title);
            addView(note);
            primary(primary);
            setOnClickListener(x -> click.run());
        }

        public void primary(boolean p) {
            primary = p;
            setBackground(surface(getContext(), p ? AMBER : PANEL, p ? 0xFFFFC94F : PANEL_HI));
            title.setTextColor(p ? 0xFF14181F : TEXT);
            note.setTextColor(p ? 0xFF3A3420 : SOFT);
        }

        public boolean isPrimary() { return primary; }

        public void set(String t, String n) {
            title.setText(t);
            note.setText(n);
            note.setVisibility(n.isEmpty() ? GONE : VISIBLE);
        }
    }

    /** One setting: name on the right, current value on the left; OK moves to the next value. */
    public static final class Choice extends LinearLayout {
        private final TextView value;

        public Choice(Context c, String name, String hint) {
            super(c);
            setLayoutDirection(LAYOUT_DIRECTION_RTL);
            setGravity(Gravity.CENTER_VERTICAL);
            setPadding(dp(c, 16), dp(c, 10), dp(c, 16), dp(c, 10));
            setBackground(surface(c, PANEL, PANEL_HI));
            setFocusable(true);
            setClickable(true);
            LinearLayout names = column(c);
            names.addView(text(c, name, 17, TEXT, true));
            if (!hint.isEmpty()) {
                TextView h = text(c, hint, 13, SOFT, false);
                h.setPadding(0, dp(c, 3), 0, 0);
                names.addView(h);
            }
            addView(names, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            value = text(c, "", 17, AMBER, true);
            value.setPadding(dp(c, 14), 0, 0, 0);
            addView(value);
        }

        public void value(String v) { value.setText(v); }
    }

    public static LinearLayout.LayoutParams full(Context c, float top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(c, top);
        return p;
    }

    public static LinearLayout.LayoutParams share(Context c, float weight, float startMargin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, weight);
        p.setMarginStart(dp(c, startMargin));
        return p;
    }
}
