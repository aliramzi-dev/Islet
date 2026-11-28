package com.islet.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;

/**
 * Ink editor for a note (extras: note=id | new | capture) or a calendar day (extra: date=ISO).
 * The record is created lazily on the first edit, so opening and closing never leaves empty notes behind.
 */
public class InkActivity extends Activity implements Sync.Listener {
    /** Compact dialog-styled variant opened from the Note widget and quick capture. */
    public static class Popup extends InkActivity {
        @Override boolean popup() { return true; }
    }

    boolean popup() { return false; }

    private Store st;
    private JSONObject item;
    private String kind, date;
    private boolean capture;
    private InkView ink;
    private EditText title, text;
    private ImageView pinBtn;
    private final ImageView[] toolBtns = new ImageView[3];
    private final View[] colorBtns = new View[InkView.COLORS.length], widthBtns = new View[InkView.WIDTHS.length];
    private ImageView undoBtn, redoBtn;
    private long loadedRev = -1;
    private boolean loading;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        st = Store.get(this);
        Intent in = getIntent();
        date = in.getStringExtra("date");
        capture = in.getBooleanExtra("capture", false);
        kind = date != null ? Store.DAYS : Store.NOTES;
        if (date != null) item = st.day(date);
        else if (in.hasExtra("note")) item = st.find(Store.NOTES, in.getStringExtra("note"));
        if (popup()) placePopup();
        build();
        load();
    }

    private void placePopup() {
        Window w = getWindow();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int width = Math.min((int) (dm.widthPixels * 0.92f), Ui.dp(this, 760));
        int height = Math.min((int) (dm.heightPixels * 0.75f), Ui.dp(this, 620));
        WindowManager.LayoutParams lp = w.getAttributes();
        lp.width = width;
        lp.height = height;
        Rect src = getIntent().getSourceBounds(); // the widget's bounds on the home screen
        if (src != null) {
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = Math.max(0, Math.min(src.left, dm.widthPixels - width));
            lp.y = Math.max(0, Math.min(src.top, dm.heightPixels - height));
        } else lp.gravity = Gravity.CENTER;
        lp.dimAmount = 0.5f;
        w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        w.setAttributes(lp);
    }

    // ---------------- UI ----------------

    private void build() {
        LinearLayout root = Ui.col(this);
        int pad = Ui.dp(this, popup() ? 16 : 24);
        root.setPadding(pad, Ui.dp(this, 16), pad, pad);
        if (popup()) root.setBackground(Ui.card(this));
        else root.setBackgroundColor(Ui.BG);

        // Top bar
        LinearLayout top = Ui.row(this);
        top.addView(Ui.round(this, popup() ? R.drawable.ic_close : R.drawable.ic_back, Ui.BUTTON, Ui.TEXT, 48,
                popup() ? R.string.close : R.string.back, v -> finish()));
        top.addView(Ui.gap(this, 16));
        if (date != null) {
            int jdn = CalendarEngine.parseIso(date);
            LinearLayout t = Ui.col(this);
            t.addView(Ui.text(this, Ui.date(this, jdn), popup() ? 22 : 28, Ui.TEXT, Ui.BLACK));
            t.addView(Ui.text(this, CalendarEngine.WEEKDAYS[CalendarEngine.weekday(jdn)], 14, Ui.CAL, Ui.MED));
            top.addView(t, Ui.lp(0, -2, 1));
        } else {
            title = new EditText(this);
            title.setHint(capture ? R.string.quick_capture : R.string.title_hint);
            title.setTextColor(Ui.TEXT);
            title.setHintTextColor(Ui.TEXT3);
            title.setTextSize(popup() ? 22 : 28);
            title.setTypeface(Ui.BLACK);
            title.setBackground(null);
            title.setSingleLine(true);
            title.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            title.addTextChangedListener(new MainActivity.Watcher(s -> { if (!loading) edit("title", s); }));
            top.addView(title, Ui.lp(0, -2, 1));
        }
        undoBtn = Ui.round(this, R.drawable.ic_undo, Ui.BUTTON, Ui.TEXT, 48, R.string.undo, v -> ink.undo());
        redoBtn = Ui.round(this, R.drawable.ic_redo, Ui.BUTTON, Ui.TEXT, 48, R.string.redo, v -> ink.redo());
        top.addView(undoBtn);
        top.addView(Ui.gap(this, 8));
        top.addView(redoBtn);
        top.addView(Ui.gap(this, 8));
        top.addView(Ui.round(this, R.drawable.ic_text, Ui.BUTTON, Ui.TEXT, 48, R.string.toggle_text, v -> {
            text.setVisibility(text.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            if (text.getVisibility() == View.VISIBLE) text.requestFocus();
        }));
        if (date == null) {
            top.addView(Ui.gap(this, 8));
            pinBtn = Ui.round(this, R.drawable.ic_pin, Ui.BUTTON, Ui.TEXT2, 48, R.string.pin, v -> {
                JSONObject o = ensure();
                st.set(o, "pinned", !o.optBoolean("pinned"));
                markPin();
            });
            top.addView(pinBtn);
            top.addView(Ui.gap(this, 8));
            top.addView(Ui.round(this, R.drawable.ic_delete, Ui.BUTTON, Ui.DANGER, 48, R.string.delete, v ->
                    new AlertDialog.Builder(this).setMessage(R.string.delete_note_q)
                            .setPositiveButton(R.string.delete, (d, w) -> { if (item != null) st.delete(item); finish(); })
                            .setNegativeButton(android.R.string.cancel, null).show()));
        }
        root.addView(top);

        // Tools
        root.addView(toolbar(), Ui.margins(this, -1, -2, 0, 16, 0, 16));

        // Typed text (optional) + canvas
        text = new EditText(this);
        text.setHint(date != null ? R.string.day_text_hint : R.string.text_hint);
        text.setTextColor(Ui.TEXT);
        text.setHintTextColor(Ui.TEXT3);
        text.setTextSize(16);
        text.setTypeface(Ui.REG);
        text.setGravity(Gravity.TOP | Gravity.START);
        text.setMaxLines(6);
        text.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        text.setBackground(Ui.shape(Ui.SURFACE, Ui.dp(this, 20)));
        int p = Ui.dp(this, 16);
        text.setPadding(p, p, p, p);
        text.addTextChangedListener(new MainActivity.Watcher(s -> { if (!loading) edit("text", s); }));

        ink = new InkView(this);
        ink.setBackground(Ui.card(this));
        ink.setClipToOutline(true);
        ink.setListener(this::inkChanged);

        LinearLayout body = Ui.col(this);
        body.addView(text, Ui.margins(this, -1, -2, 0, 0, 0, 16));
        body.addView(ink, Ui.lp(-1, 0, 1));

        boolean wide = getResources().getConfiguration().screenWidthDp >= 840 && !popup();
        if (date != null && wide) {
            LinearLayout split = Ui.row(this);
            split.setGravity(Gravity.TOP);
            split.addView(body, Ui.lp(0, -1, 1));
            View agenda = agenda();
            LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(Ui.dp(this, 320), -1);
            ap.setMarginStart(Ui.dp(this, 16));
            split.addView(agenda, ap);
            root.addView(split, Ui.lp(-1, 0, 1));
        } else {
            if (date != null) body.addView(agenda(), 1, Ui.margins(this, -1, -2, 0, 0, 0, 16));
            root.addView(body, Ui.lp(-1, 0, 1));
        }
        Ui.fitSystemBars(root);
        setContentView(root);
    }

    private View toolbar() {
        LinearLayout bar = Ui.row(this);
        int[] icons = {R.drawable.ic_pen, R.drawable.ic_highlighter, R.drawable.ic_eraser};
        int[] desc = {R.string.pen, R.string.highlighter, R.string.eraser};
        for (int k = 0; k < 3; k++) {
            int tool = k;
            toolBtns[k] = Ui.round(this, icons[k], Ui.BUTTON, Ui.TEXT, 48, desc[k], v -> { ink.tool = tool; markTools(); });
            bar.addView(toolBtns[k]);
            bar.addView(Ui.gap(this, 8));
        }
        bar.addView(divider());
        for (int k = 0; k < InkView.COLORS.length; k++) {
            int c = InkView.COLORS[k];
            View dot = new View(this);
            dot.setOnClickListener(v -> { ink.color = c; if (ink.tool == InkView.ERASER) ink.tool = InkView.PEN; markTools(); });
            dot.setContentDescription(getString(R.string.color_n, k + 1));
            colorBtns[k] = dot;
            bar.addView(dot, new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40)));
            bar.addView(Ui.gap(this, 4));
        }
        bar.addView(divider());
        for (int k = 0; k < InkView.WIDTHS.length; k++) {
            float w = InkView.WIDTHS[k];
            FrameLayout f = new FrameLayout(this);
            View d = new View(this);
            int s = Ui.dp(this, 6 + k * 5);
            f.addView(d, new FrameLayout.LayoutParams(s, s, Gravity.CENTER));
            f.setOnClickListener(v -> { ink.width = w; markTools(); });
            f.setContentDescription(getString(R.string.width_n, k + 1));
            widthBtns[k] = f;
            bar.addView(f, new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40)));
            bar.addView(Ui.gap(this, 4));
        }
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(bar);
        return hs;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(Ui.BUTTON);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(Ui.dp(this, 1), Ui.dp(this, 32));
        p.setMargins(Ui.dp(this, 8), 0, Ui.dp(this, 16), 0);
        v.setLayoutParams(p);
        return v;
    }

    private void markTools() {
        int[] accents = {Ui.TEXT, Ui.NOTES, Ui.TEXT};
        for (int k = 0; k < 3; k++) {
            boolean on = ink.tool == k;
            toolBtns[k].setBackground(Ui.ripple(on ? Ui.TEXT : Ui.BUTTON, Ui.dp(this, 48)));
            toolBtns[k].setImageTintList(ColorStateList.valueOf(on ? Ui.BG : accents[k]));
        }
        for (int k = 0; k < colorBtns.length; k++) {
            GradientDrawable g = new GradientDrawable();
            g.setShape(GradientDrawable.OVAL);
            g.setColor(InkView.COLORS[k]);
            boolean on = ink.color == InkView.COLORS[k];
            g.setStroke(Ui.dp(this, on ? 3 : 0), Ui.TIMER);
            colorBtns[k].setBackground(new android.graphics.drawable.InsetDrawable(g, Ui.dp(this, on ? 2 : 6)));
        }
        for (int k = 0; k < widthBtns.length; k++) {
            boolean on = ink.width == InkView.WIDTHS[k];
            ((FrameLayout) widthBtns[k]).getChildAt(0).setBackground(Ui.shape(on ? Ui.TEXT : Ui.TEXT3, Ui.dp(this, 12)));
            widthBtns[k].setBackground(on ? Ui.shape(Ui.BUTTON, Ui.dp(this, 20)) : null);
        }
        undoBtn.setAlpha(ink.canUndo() ? 1f : 0.35f);
        redoBtn.setAlpha(ink.canRedo() ? 1f : 0.35f);
    }

    private void markPin() {
        if (pinBtn == null) return;
        boolean on = item != null && item.optBoolean("pinned");
        pinBtn.setImageTintList(ColorStateList.valueOf(on ? Ui.NOTES : Ui.TEXT2));
    }

    /** Tasks due and reminders on this day (day page only). */
    private View agenda() {
        LinearLayout c = Ui.col(this);
        c.setBackground(Ui.card(this));
        int p = Ui.dp(this, 16);
        c.setPadding(p, p, p, p);
        c.addView(Ui.text(this, R.string.agenda, 13, Ui.TEXT2, Ui.MED));
        int jdn = CalendarEngine.parseIso(date);
        int n = 0;
        for (JSONObject t : st.list(Store.TASKS)) {
            if (Widgets.due(t) != jdn) continue;
            boolean done = t.optBoolean("done");
            LinearLayout r = Ui.row(this);
            ImageView ck = Ui.round(this, done ? R.drawable.ic_circle_checked : R.drawable.ic_circle, 0, done ? Ui.TEXT3 : Ui.TASKS, 40, R.string.toggle_task, null);
            ck.setOnClickListener(v -> {
                st.set(t, "done", !t.optBoolean("done"));
                boolean d2 = t.optBoolean("done");
                ck.setImageResource(d2 ? R.drawable.ic_circle_checked : R.drawable.ic_circle);
                ck.setImageTintList(ColorStateList.valueOf(d2 ? Ui.TEXT3 : Ui.TASKS));
            });
            r.addView(ck);
            r.addView(Ui.text(this, t.optString("title"), 15, Ui.TEXT, Ui.REG), Ui.margins(this, -2, -2, 8, 0, 0, 0));
            c.addView(r);
            n++;
        }
        for (JSONObject rm : st.list(Store.REMINDERS)) {
            long at = rm.optLong("at");
            if (Ui.jdn(at) != jdn) continue;
            LinearLayout r = Ui.row(this);
            r.setMinimumHeight(Ui.dp(this, 40));
            r.addView(Ui.text(this, Ui.time(at), 15, Ui.REMIND, Ui.BOLD), new LinearLayout.LayoutParams(Ui.dp(this, 64), -2));
            r.addView(Ui.text(this, rm.optString("title"), 15, rm.optBoolean("done") ? Ui.TEXT2 : Ui.TEXT, Ui.REG));
            c.addView(r);
            n++;
        }
        if (n == 0) c.addView(Ui.text(this, R.string.agenda_empty, 14, Ui.TEXT3, Ui.REG), Ui.margins(this, -2, -2, 0, 8, 0, 0));
        ScrollView sv = new ScrollView(this);
        sv.addView(c);
        return sv;
    }

    // ---------------- data ----------------

    private void load() {
        loading = true;
        if (title != null) title.setText(item == null ? "" : item.optString("title"));
        String t = item == null ? "" : item.optString("text");
        text.setText(t);
        text.setVisibility(t.isEmpty() && date == null ? View.GONE : View.VISIBLE);
        ink.load(item == null ? null : item.optJSONArray("strokes"));
        loadedRev = item == null ? -1 : item.optLong("_rev");
        loading = false;
        markTools();
        markPin();
    }

    private JSONObject ensure() {
        if (item == null) {
            item = st.add(kind);
            if (date != null) st.set(item, "date", date);
            else if (capture) st.set(item, "title", getString(R.string.quick_capture));
        }
        return item;
    }

    private void edit(String key, String value) {
        st.set(ensure(), key, value);
        loadedRev = item.optLong("_rev");
    }

    /** Save strokes and record erased stroke ids (sync merges strokes by union minus erased). */
    private void inkChanged() {
        JSONObject o = ensure();
        JSONArray now = ink.toJson();
        Set<String> nowIds = ids(now), prev = ids(o.optJSONArray("strokes"));
        Set<String> erased = ids(o.optJSONArray("erased"));
        for (String id : prev) if (!nowIds.contains(id)) erased.add(id);
        erased.removeAll(nowIds); // undo of an erase brings the stroke back
        JSONArray er = new JSONArray();
        for (String id : erased) er.put(id);
        if (!erased.equals(ids(o.optJSONArray("erased")))) st.set(o, "erased", er);
        st.set(o, "strokes", now);
        loadedRev = o.optLong("_rev");
        markTools();
    }

    private static Set<String> ids(JSONArray a) {
        Set<String> s = new HashSet<>();
        for (int i = 0; a != null && i < a.length(); i++) {
            Object x = a.opt(i);
            if (x instanceof JSONObject) s.add(((JSONObject) x).optString("id"));
            else if (x != null) s.add(String.valueOf(x));
        }
        return s;
    }

    /** A sync merged changes from another device into this record (local edits are already part of the merge): reload. */
    @Override public void onSynced() {
        if (item == null && date != null) item = st.day(date);
        if (item == null) return;
        if (item.optLong("_rev") != loadedRev) {
            if (item.optBoolean("deleted")) { finish(); return; }
            load();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        Sync.get(this).foreground(this, true);
    }

    @Override protected void onPause() {
        super.onPause();
        Sync.get(this).foreground(this, false);
        st.saveNow();
    }
}
