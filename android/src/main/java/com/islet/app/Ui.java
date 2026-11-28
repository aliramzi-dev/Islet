package com.islet.app;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.TextView;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

/** Colors, view factories, date formatting. Everything is built in code on an 8dp grid. */
public final class Ui {
    private Ui() {}

    public static final int BG = 0xFF000000, CARD = 0xFF0B0B0C, SURFACE = 0xFF1C1C1E, BUTTON = 0xFF2C2C2E,
            TEXT = 0xFFFFFFFF, TEXT2 = 0xFF8E8E93, TEXT3 = 0xFF48484A, BORDER = 0x14FFFFFF,
            NOTES = 0xFFFFD60A, TASKS = 0xFF30D158, CAL = 0xFFFF453A, REMIND = 0xFFFF9F0A, TIMER = 0xFF0A84FF,
            QUICK = 0xFFBF5AF2, DANGER = 0xFFFF453A;
    public static final Typeface REG = Typeface.create("sans-serif", Typeface.NORMAL),
            MED = Typeface.create("sans-serif-medium", Typeface.NORMAL),
            BOLD = Typeface.create("sans-serif", Typeface.BOLD),
            BLACK = Typeface.create("sans-serif-black", Typeface.NORMAL);

    /** Android 15+ forces edge-to-edge (targetSdk 35): pad the root so bars, cutout and keyboard never cover it. */
    public static void fitSystemBars(android.view.View root) {
        if (android.os.Build.VERSION.SDK_INT < 35) return;
        int l = root.getPaddingLeft(), t = root.getPaddingTop(), r = root.getPaddingRight(), b = root.getPaddingBottom();
        root.setOnApplyWindowInsetsListener((v, in) -> {
            android.graphics.Insets s = in.getInsets(android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
            int ime = in.getInsets(android.view.WindowInsets.Type.ime()).bottom;
            v.setPadding(l + s.left, t + s.top, r + s.right, b + Math.max(s.bottom, ime));
            return android.view.WindowInsets.CONSUMED;
        });
    }

    public static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    public static GradientDrawable shape(int color, float radiusPx) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radiusPx);
        return g;
    }

    /** Rounded background with a ripple. color 0 = transparent (ripple only). */
    public static Drawable ripple(int color, float radiusPx) {
        GradientDrawable content = shape(color, radiusPx);
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), color == 0 ? null : content, shape(Color.WHITE, radiusPx));
    }

    /** Card: near-black, 28dp radius, hairline border. */
    public static GradientDrawable card(Context c) {
        GradientDrawable g = shape(CARD, dp(c, 28));
        g.setStroke(1, BORDER);
        return g;
    }

    public static TextView text(Context c, CharSequence s, float sp, int color, Typeface tf) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(tf);
        return t;
    }

    public static TextView text(Context c, int res, float sp, int color, Typeface tf) {
        return text(c, c.getString(res), sp, color, tf);
    }

    /** Pill-shaped text button with ripple. */
    public static TextView pill(Context c, CharSequence s, int bg, int fg, View.OnClickListener l) {
        TextView t = text(c, s, 15, fg, MED);
        t.setGravity(Gravity.CENTER);
        t.setMinHeight(dp(c, 48));
        t.setPadding(dp(c, 24), 0, dp(c, 24), 0);
        t.setBackground(ripple(bg, dp(c, 24)));
        t.setOnClickListener(l);
        return t;
    }

    /** Fully round icon button (48dp touch target). */
    public static ImageView round(Context c, int icon, int bg, int tint, int sizeDp, int descRes, View.OnClickListener l) {
        ImageView v = new ImageView(c);
        v.setImageResource(icon);
        v.setImageTintList(ColorStateList.valueOf(tint));
        int pad = dp(c, sizeDp / 4f);
        v.setPadding(pad, pad, pad, pad);
        v.setBackground(ripple(bg, dp(c, sizeDp)));
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, sizeDp), dp(c, sizeDp)));
        if (descRes != 0) v.setContentDescription(c.getString(descRes));
        v.setOnClickListener(l);
        return v;
    }

    public static EditText field(Context c, int hintRes) {
        EditText e = new EditText(c);
        e.setHint(hintRes);
        e.setTextColor(TEXT);
        e.setHintTextColor(TEXT3);
        e.setTypeface(REG);
        e.setTextSize(16);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setBackground(shape(SURFACE, dp(c, 24)));
        e.setPadding(dp(c, 16), dp(c, 12), dp(c, 16), dp(c, 12));
        return e;
    }

    public static LinearLayout row(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    public static LinearLayout col(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    public static LinearLayout.LayoutParams margins(Context c, int w, int h, int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.setMargins(dp(c, l), dp(c, t), dp(c, r), dp(c, b));
        return p;
    }

    public static View gap(Context c, int dp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, dp), dp(c, dp)));
        return v;
    }

    /** Centered empty state: big tinted icon, title, hint. */
    public static View empty(Context c, int icon, int accent, int titleRes, int hintRes) {
        LinearLayout l = col(c);
        l.setGravity(Gravity.CENTER);
        l.setPadding(dp(c, 32), dp(c, 64), dp(c, 32), dp(c, 64));
        ImageView i = new ImageView(c);
        i.setImageResource(icon);
        i.setImageTintList(ColorStateList.valueOf(accent));
        int p = dp(c, 20);
        i.setPadding(p, p, p, p);
        i.setBackground(shape(SURFACE, dp(c, 40)));
        l.addView(i, new LinearLayout.LayoutParams(dp(c, 80), dp(c, 80)));
        TextView t = text(c, titleRes, 20, TEXT, BOLD);
        t.setGravity(Gravity.CENTER);
        l.addView(t, margins(c, -2, -2, 0, 24, 0, 8));
        TextView h = text(c, hintRes, 15, TEXT2, REG);
        h.setGravity(Gravity.CENTER);
        l.addView(h);
        return l;
    }

    // ---------------- calendar system + dates (all via CalendarEngine, never the device locale) ----------------

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("prefs", Context.MODE_PRIVATE);
    }

    public static boolean persian(Context c) { return prefs(c).getBoolean("persian", false); }

    /** First day of week (CalendarEngine.MON/SAT/SUN); default Mon for Gregorian, Sat for Persian. */
    public static int weekStart(Context c) {
        int w = prefs(c).getInt("weekStart", -1);
        return w >= 0 ? w : persian(c) ? CalendarEngine.SAT : CalendarEngine.MON;
    }

    public static String date(Context c, int jdn) { return CalendarEngine.format(jdn, persian(c)); }

    public static String dateShort(Context c, int jdn) { return CalendarEngine.formatShort(jdn, persian(c)); }

    /** 24h "HH:mm", ASCII digits. */
    public static String time(long ms) {
        java.time.LocalTime t = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime();
        return CalendarEngine.pad2(t.getHour()) + ":" + CalendarEngine.pad2(t.getMinute());
    }

    public static String dateTime(Context c, long ms) { return date(c, jdn(ms)) + " · " + time(ms); }

    /** Local calendar day of an instant as a JDN (time zone only, no locale). */
    public static int jdn(long ms) {
        return (int) Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay() + CalendarEngine.EPOCH_JDN;
    }

    public static int today() { return jdn(System.currentTimeMillis()); }

    public static long millis(int jdn, int h, int m) {
        return LocalDateTime.of(LocalDate.ofEpochDay(jdn - CalendarEngine.EPOCH_JDN), java.time.LocalTime.of(h, m))
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    public interface DateCb { void on(int jdn, int hour, int minute); }

    /** Date (+ optional time) picker built from NumberPickers so it follows the app's calendar system. */
    public static void pickDate(Context c, int init, int hour, int minute, boolean withTime, DateCb cb) {
        boolean fa = persian(c);
        int[] ymd = CalendarEngine.ymd(init, fa);
        LinearLayout l = row(c);
        l.setGravity(Gravity.CENTER);
        l.setPadding(dp(c, 16), dp(c, 16), dp(c, 16), dp(c, 8));
        NumberPicker d = np(c, 1, 31, ymd[2]), m = np(c, 1, 12, ymd[1]), y = np(c, ymd[0] - 1, ymd[0] + 5, ymd[0]);
        m.setDisplayedValues(fa ? CalendarEngine.MONTHS_PERSIAN : CalendarEngine.MONTHS_GREGORIAN);
        NumberPicker.OnValueChangeListener clamp = (p, o, n) -> d.setMaxValue(CalendarEngine.monthLength(y.getValue(), m.getValue(), fa));
        m.setOnValueChangedListener(clamp);
        y.setOnValueChangedListener(clamp);
        clamp.onValueChange(null, 0, 0);
        NumberPicker.Formatter two = CalendarEngine::pad2;
        l.addView(d); l.addView(m); l.addView(y);
        NumberPicker h = np(c, 0, 23, hour), mi = np(c, 0, 59, minute);
        if (withTime) {
            l.addView(gap(c, 16));
            h.setFormatter(two);
            mi.setFormatter(two);
            l.addView(h);
            l.addView(text(c, ":", 20, TEXT, BOLD));
            l.addView(mi);
        }
        new AlertDialog.Builder(c).setView(l)
                .setPositiveButton(android.R.string.ok, (di, w) -> cb.on(CalendarEngine.jdn(y.getValue(), m.getValue(), d.getValue(), fa), h.getValue(), mi.getValue()))
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private static NumberPicker np(Context c, int min, int max, int v) {
        NumberPicker p = new NumberPicker(c);
        p.setMinValue(min);
        p.setMaxValue(max);
        p.setValue(v);
        p.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        return p;
    }

    /** Row of vertical bars that fill with the accent as progress goes 0..1 (the "Espresso 16s" look). */
    public static class Bars extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF r = new RectF();
        private float progress;
        private final int accent;

        public Bars(Context c, int accent) { super(c); this.accent = accent; }

        public void set(float f) {
            if (f != progress) { progress = f; invalidate(); }
        }

        @Override protected void onDraw(Canvas cv) {
            int n = 32;
            float w = getWidth() / (float) n, bw = w * 0.5f, h = getHeight();
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            for (int i = 0; i < n; i++) {
                boolean on = i < progress * n;
                float frac = on ? Math.min(1, progress * n - i) : 0;
                p.setColor(on ? accent : BUTTON);
                p.setAlpha(on ? (int) (110 + 145 * frac) : 255);
                int k = rtl ? n - 1 - i : i;
                float x = k * w + (w - bw) / 2;
                r.set(x, 0, x + bw, h);
                cv.drawRoundRect(r, bw / 2, bw / 2, p);
            }
        }
    }
}
