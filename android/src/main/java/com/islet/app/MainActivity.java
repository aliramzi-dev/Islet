package com.islet.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Paint;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Main window: navigation rail (tablet) or bottom bar (phone) + one content section at a time. */
public class MainActivity extends Activity implements Sync.StatusListener {
    static final int NOTES = 0, TASKS = 1, CALENDAR = 2, REMINDERS = 3, TIMER = 4, SEARCH = 5, WIDGETS = 6, SETTINGS = 7;
    static final int[] LABELS = {R.string.notes, R.string.tasks, R.string.calendar, R.string.reminders, R.string.timer,
            R.string.search, R.string.widgets, R.string.settings};
    static final int[] ICONS = {R.drawable.ic_note, R.drawable.ic_tasks, R.drawable.ic_calendar, R.drawable.ic_alarm,
            R.drawable.ic_timer, R.drawable.ic_search, R.drawable.ic_widgets, R.drawable.ic_tune};
    static final int[] ACCENTS = {Ui.NOTES, Ui.TASKS, Ui.CAL, Ui.REMIND, Ui.TIMER, Ui.TEXT, Ui.QUICK, Ui.TEXT};

    private Store st;
    private FrameLayout content;
    private final List<View> navItems = new ArrayList<>();
    private int section = NOTES;
    private int calMonthJdn; // any day inside the displayed month
    private String noteFilter = "", searchQuery = "";
    private boolean focusAdd;
    private final Handler tick = new Handler(Looper.getMainLooper());
    private Runnable ticker;
    private boolean tablet;
    private TextView syncLine;
    private int seenVersion;
    private boolean resumed;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        try { CalendarEngine.selfTest(); } catch (Throwable t) { Log.e("Islet", "CalendarEngine self-test FAILED", t); }
        st = Store.get(this);
        Alarms.channel(this);
        calMonthJdn = Ui.today();
        tablet = getResources().getConfiguration().smallestScreenWidthDp >= 600;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(tablet ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        content = new FrameLayout(this);
        if (tablet) {
            root.addView(rail(), new LinearLayout.LayoutParams(Ui.dp(this, 96), -1));
            root.addView(content, new LinearLayout.LayoutParams(0, -1, 1));
        } else {
            root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
            root.addView(bottomBar(), new LinearLayout.LayoutParams(-1, -2));
        }
        Ui.fitSystemBars(root);
        setContentView(root);

        if (b != null) section = b.getInt("section", NOTES);
        Sync.get(this).request(0);
        handle(getIntent());
        show(section, false);

        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        if (Sync.get(this).active()) Sync.scheduleJob(this);
    }

    /** Sync state or data changed: update the status line; re-render when data changed and the user is not typing. */
    @Override public void onSynced() {
        if (syncLine != null) syncLine.setText(Sync.get(this).status(this));
        if (Sync.dataVersion != seenVersion && !(getCurrentFocus() instanceof EditText)) {
            seenVersion = Sync.dataVersion;
            refresh();
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("section", section);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        handle(i);
        show(section, true);
    }

    private void handle(Intent i) {
        if (i == null) return;
        if (i.hasExtra("section")) section = i.getIntExtra("section", NOTES);
        focusAdd = i.getBooleanExtra("add", false);
        i.removeExtra("add");
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        seenVersion = Sync.dataVersion;
        show(section, false); // data may have changed in an editor or a widget
        Sync.get(this).addListener(this);
        Sync.get(this).foreground(this, true);
        tick.post(statusTick);
    }

    private final Runnable statusTick = new Runnable() {
        @Override public void run() {
            if (syncLine != null) syncLine.setText(Sync.get(MainActivity.this).status(MainActivity.this));
            tick.postDelayed(this, 30_000);
        }
    };

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        Pill.setTimerPage(this, false);
        tick.removeCallbacksAndMessages(null);
        Sync.get(this).removeListener(this);
        Sync.get(this).foreground(this, false);
        st.saveNow();
    }

    // ---------------- navigation ----------------

    private View navItem(int s, boolean vertical) {
        LinearLayout item = Ui.col(this);
        item.setGravity(Gravity.CENTER);
        item.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));
        ImageView icon = new ImageView(this);
        icon.setImageResource(ICONS[s]);
        int p = Ui.dp(this, 4);
        icon.setPadding(p, p, p, p);
        item.addView(icon, new LinearLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 32)));
        TextView t = Ui.text(this, LABELS[s], 12, Ui.TEXT2, Ui.MED);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        item.addView(t, Ui.margins(this, -2, -2, 0, 4, 0, 0));
        item.setBackground(Ui.ripple(0, Ui.dp(this, 16)));
        item.setOnClickListener(v -> show(s, true));
        item.setContentDescription(getString(LABELS[s]));
        navItems.add(item);
        return item;
    }

    private void markNav() {
        for (int s = 0; s < navItems.size(); s++) {
            LinearLayout item = (LinearLayout) navItems.get(s);
            ImageView icon = (ImageView) item.getChildAt(0);
            TextView label = (TextView) item.getChildAt(1);
            boolean on = s == section;
            int accent = ACCENTS[s];
            icon.setImageTintList(ColorStateList.valueOf(on ? accent : Ui.TEXT2));
            icon.setBackground(on ? Ui.shape((accent & 0x00FFFFFF) | 0x33000000, Ui.dp(this, 16)) : null);
            label.setTextColor(on ? Ui.TEXT : Ui.TEXT2);
            item.setSelected(on);
        }
    }

    private View rail() {
        LinearLayout r = Ui.col(this);
        r.setBackgroundColor(Ui.CARD);
        r.setGravity(Gravity.CENTER_HORIZONTAL);
        r.setPadding(0, Ui.dp(this, 24), 0, Ui.dp(this, 16));
        ImageView cap = Ui.round(this, R.drawable.ic_bolt, Ui.QUICK, Ui.BG, 56, R.string.quick_capture,
                v -> startActivity(new Intent(this, InkActivity.Popup.class).putExtra("capture", true)));
        r.addView(cap);
        r.addView(Ui.gap(this, 24));
        for (int s = 0; s < SETTINGS; s++) r.addView(navItem(s, true), new LinearLayout.LayoutParams(Ui.dp(this, 80), -2));
        View spacer = new View(this);
        r.addView(spacer, new LinearLayout.LayoutParams(1, 0, 1));
        r.addView(navItem(SETTINGS, true), new LinearLayout.LayoutParams(Ui.dp(this, 80), -2));
        syncLine = Ui.text(this, Sync.get(this).status(this), 10, Ui.TEXT2, Ui.REG);
        syncLine.setGravity(Gravity.CENTER);
        syncLine.setPadding(Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4), 0);
        r.addView(syncLine, new LinearLayout.LayoutParams(Ui.dp(this, 88), -2));
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(r);
        sv.setBackgroundColor(Ui.CARD);
        return sv;
    }

    private View bottomBar() {
        LinearLayout r = Ui.row(this);
        r.setBackgroundColor(Ui.CARD);
        for (int s = 0; s <= SETTINGS; s++) r.addView(navItem(s, false), new LinearLayout.LayoutParams(Ui.dp(this, 76), -2));
        HorizontalScrollView h = new HorizontalScrollView(this);
        h.setHorizontalScrollBarEnabled(false);
        h.addView(r);
        h.setBackgroundColor(Ui.CARD);
        return h;
    }

    void show(int s, boolean animate) {
        if (ticker != null) tick.removeCallbacks(ticker);
        section = s;
        markNav();
        View v;
        switch (s) {
            case TASKS: v = tasks(); break;
            case CALENDAR: v = calendar(); break;
            case REMINDERS: v = reminders(); break;
            case TIMER: v = timer(); break;
            case SEARCH: v = search(); break;
            case WIDGETS: v = widgets(); break;
            case SETTINGS: v = settings(); break;
            default: v = notes();
        }
        content.removeAllViews();
        content.addView(v, new FrameLayout.LayoutParams(-1, -1));
        Pill.setTimerPage(this, resumed && s == TIMER);
        if (animate) {
            v.setAlpha(0f);
            v.setTranslationY(Ui.dp(this, 24));
            v.animate().alpha(1f).translationY(0).setDuration(220).setInterpolator(new DecelerateInterpolator(2f)).start();
        }
    }

    void refresh() { show(section, false); }

    // ---------------- shared building blocks ----------------

    /** Scrollable page with a big header (title + subtitle) and optional trailing action views. */
    private LinearLayout page(ViewGroup[] holder, int titleRes, int accent, String subtitle, View... actions) {
        LinearLayout col = Ui.col(this);
        int pad = Ui.dp(this, tablet ? 32 : 16);
        col.setPadding(pad, Ui.dp(this, tablet ? 32 : 16), pad, Ui.dp(this, 32));
        LinearLayout head = Ui.row(this);
        LinearLayout titles = Ui.col(this);
        titles.addView(Ui.text(this, titleRes, tablet ? 34 : 28, Ui.TEXT, Ui.BLACK));
        if (subtitle != null) titles.addView(Ui.text(this, subtitle, 14, accent, Ui.MED));
        head.addView(titles, Ui.lp(0, -2, 1));
        for (View a : actions) {
            head.addView(Ui.gap(this, 8));
            head.addView(a);
        }
        col.addView(head, Ui.margins(this, -1, -2, 0, 0, 0, 24));
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.addView(col);
        holder[0] = sv;
        return col;
    }

    private TextView sectionLabel(int res) {
        TextView t = Ui.text(this, res, 13, Ui.TEXT2, Ui.MED);
        t.setAllCaps(true);
        t.setLetterSpacing(0.08f);
        t.setPadding(Ui.dp(this, 8), Ui.dp(this, 16), 0, Ui.dp(this, 8));
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = Ui.col(this);
        c.setBackground(Ui.card(this));
        int p = Ui.dp(this, 16);
        c.setPadding(p, p, p, p);
        return c;
    }

    /** Card background with ripple (tappable cards). */
    private RippleDrawable cardRipple() {
        GradientDrawable g = Ui.card(this);
        return new RippleDrawable(ColorStateList.valueOf(0x22FFFFFF), g, Ui.shape(0xFFFFFFFF, Ui.dp(this, 28)));
    }

    private void toast(int res) { Toast.makeText(this, res, Toast.LENGTH_SHORT).show(); }

    // ---------------- Notes ----------------

    private View notes() {
        ViewGroup[] h = new ViewGroup[1];
        List<JSONObject> all = st.list(Store.NOTES);
        LinearLayout col = page(h, R.string.notes, Ui.NOTES, getResources().getQuantityString(R.plurals.notes_count, all.size(), all.size()),
                Ui.round(this, R.drawable.ic_bolt, Ui.BUTTON, Ui.QUICK, 48, R.string.quick_capture,
                        v -> startActivity(new Intent(this, InkActivity.Popup.class).putExtra("capture", true))),
                Ui.round(this, R.drawable.ic_add, Ui.NOTES, Ui.BG, 48, R.string.new_note,
                        v -> startActivity(new Intent(this, InkActivity.class).putExtra("new", true))));
        if (all.isEmpty()) {
            col.addView(Ui.empty(this, R.drawable.ic_pen, Ui.NOTES, R.string.empty_notes, R.string.empty_notes_hint));
            return h[0];
        }
        EditText filter = Ui.field(this, R.string.filter_notes);
        filter.setText(noteFilter);
        col.addView(filter, Ui.margins(this, -1, -2, 0, 0, 0, 16));
        LinearLayout grid = Ui.col(this);
        col.addView(grid);
        Runnable fill = () -> fillNotes(grid, all);
        filter.addTextChangedListener(new Watcher(s -> { noteFilter = s; fill.run(); }));
        fill.run();
        return h[0];
    }

    private void fillNotes(LinearLayout grid, List<JSONObject> all) {
        grid.removeAllViews();
        String q = noteFilter.trim().toLowerCase(Locale.ROOT);
        List<JSONObject> l = new ArrayList<>();
        for (JSONObject n : all)
            if (q.isEmpty() || (n.optString("title") + " " + n.optString("text")).toLowerCase(Locale.ROOT).contains(q)) l.add(n);
        l.sort((a, b) -> a.optBoolean("pinned") != b.optBoolean("pinned") ? (a.optBoolean("pinned") ? -1 : 1)
                : Long.compare(b.optLong("updated"), a.optLong("updated")));
        if (l.isEmpty()) {
            grid.addView(Ui.empty(this, R.drawable.ic_search, Ui.TEXT2, R.string.nothing_found, R.string.nothing_found_hint));
            return;
        }
        int cols = tablet ? 3 : 1;
        LinearLayout row = null;
        for (int i = 0; i < l.size(); i++) {
            if (i % cols == 0) {
                row = Ui.row(this);
                row.setGravity(Gravity.TOP);
                grid.addView(row, Ui.margins(this, -1, -2, 0, 0, 0, 16));
            }
            LinearLayout.LayoutParams p = Ui.lp(0, Ui.dp(this, 216), 1);
            if (i % cols != 0) p.setMarginStart(Ui.dp(this, 16));
            row.addView(noteCard(l.get(i)), p);
        }
        for (int i = l.size() % cols; i != 0 && i < cols; i++) { // keep the last row's cards the same width
            LinearLayout.LayoutParams p = Ui.lp(0, 1, 1);
            p.setMarginStart(Ui.dp(this, 16));
            row.addView(new View(this), p);
        }
    }

    private View noteCard(JSONObject n) {
        LinearLayout c = Ui.col(this);
        c.setBackground(cardRipple());
        int p = Ui.dp(this, 16);
        c.setPadding(p, p, p, p);
        LinearLayout top = Ui.row(this);
        String title = n.optString("title");
        TextView t = Ui.text(this, title.isEmpty() ? getString(R.string.untitled) : title, 17, Ui.TEXT, Ui.MED);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        top.addView(t, Ui.lp(0, -2, 1));
        if (n.optBoolean("pinned")) {
            ImageView pin = new ImageView(this);
            pin.setImageResource(R.drawable.ic_pin);
            pin.setImageTintList(ColorStateList.valueOf(Ui.NOTES));
            top.addView(pin, new LinearLayout.LayoutParams(Ui.dp(this, 18), Ui.dp(this, 18)));
        }
        c.addView(top);
        c.addView(Ui.text(this, Ui.date(this, Ui.jdn(n.optLong("updated"))), 12, Ui.TEXT2, Ui.REG));
        JSONArray strokes = n.optJSONArray("strokes");
        if (strokes != null && strokes.length() > 0) {
            ImageView ink = new ImageView(this);
            ink.setScaleType(ImageView.ScaleType.FIT_START);
            ink.setImageBitmap(InkView.thumb(strokes, Ui.dp(this, 240), Ui.dp(this, 144)));
            c.addView(ink, Ui.margins(this, -1, 0, 0, 8, 0, 0));
            ((LinearLayout.LayoutParams) ink.getLayoutParams()).weight = 1;
        }
        String text = n.optString("text");
        if (!text.isEmpty()) {
            TextView tx = Ui.text(this, text, 14, Ui.TEXT2, Ui.REG);
            tx.setMaxLines(strokes != null && strokes.length() > 0 ? 2 : 6);
            tx.setEllipsize(android.text.TextUtils.TruncateAt.END);
            c.addView(tx, Ui.margins(this, -1, -2, 0, 8, 0, 0));
        }
        c.setOnClickListener(v -> startActivity(new Intent(this, InkActivity.class).putExtra("note", n.optString("id"))));
        c.setOnLongClickListener(v -> {
            String[] items = {getString(n.optBoolean("pinned") ? R.string.unpin : R.string.pin), getString(R.string.delete)};
            new AlertDialog.Builder(this).setItems(items, (d, w) -> {
                if (w == 0) st.set(n, "pinned", !n.optBoolean("pinned"));
                else st.delete(n);
                refresh();
            }).show();
            return true;
        });
        return c;
    }

    // ---------------- Tasks ----------------

    private int newDue = -1;

    private View tasks() {
        ViewGroup[] h = new ViewGroup[1];
        List<JSONObject> all = Widgets.tasks(this);
        List<JSONObject> open = new ArrayList<>(), done = new ArrayList<>();
        for (JSONObject t : st.list(Store.TASKS)) (t.optBoolean("done") ? done : open).add(t);
        open.sort((a, b) -> Widgets.due(a) - Widgets.due(b));
        done.sort((a, b) -> Long.compare(b.optLong("updated"), a.optLong("updated")));
        LinearLayout col = page(h, R.string.tasks, Ui.TASKS, getResources().getQuantityString(R.plurals.open_tasks, open.size(), open.size()));

        LinearLayout add = Ui.row(this);
        EditText in = Ui.field(this, R.string.add_task_hint);
        in.setImeOptions(EditorInfo.IME_ACTION_DONE);
        add.addView(in, Ui.lp(0, -2, 1));
        TextView due = Ui.pill(this, newDue < 0 ? getString(R.string.due_date) : Ui.dateShort(this, newDue), Ui.BUTTON, Ui.TEXT, null);
        due.setOnClickListener(v -> Ui.pickDate(this, newDue < 0 ? Ui.today() : newDue, 0, 0, false, (d, hh, mm) -> {
            newDue = d;
            due.setText(Ui.dateShort(this, d));
        }));
        add.addView(Ui.gap(this, 8));
        add.addView(due);
        Runnable doAdd = () -> {
            String title = in.getText().toString().trim();
            if (title.isEmpty()) return;
            JSONObject t = st.add(Store.TASKS);
            st.set(t, "title", title);
            st.set(t, "due", newDue < 0 ? null : CalendarEngine.iso(newDue));
            newDue = -1;
            focusAdd = true;
            refresh();
        };
        in.setOnEditorActionListener((v, id, e) -> { doAdd.run(); return true; });
        add.addView(Ui.gap(this, 8));
        add.addView(Ui.round(this, R.drawable.ic_add, Ui.TASKS, Ui.BG, 48, R.string.add, v -> doAdd.run()));
        col.addView(add);
        if (focusAdd) { focusAdd = false; focus(in); }

        if (open.isEmpty() && done.isEmpty()) {
            col.addView(Ui.empty(this, R.drawable.ic_tasks, Ui.TASKS, R.string.empty_tasks, R.string.empty_tasks_hint));
            return h[0];
        }
        if (!open.isEmpty()) {
            col.addView(sectionLabel(R.string.open));
            LinearLayout c = card();
            for (JSONObject t : open) c.addView(taskRow(t));
            col.addView(c);
        }
        if (!done.isEmpty()) {
            col.addView(sectionLabel(R.string.completed));
            LinearLayout c = card();
            for (JSONObject t : done) c.addView(taskRow(t));
            col.addView(c);
        }
        return h[0];
    }

    private void focus(EditText e) {
        e.requestFocus();
        e.postDelayed(() -> getSystemService(InputMethodManager.class).showSoftInput(e, 0), 250);
    }

    View taskRow(JSONObject t) {
        LinearLayout r = Ui.row(this);
        r.setMinimumHeight(Ui.dp(this, 56));
        boolean done = t.optBoolean("done");
        ImageView check = Ui.round(this, done ? R.drawable.ic_circle_checked : R.drawable.ic_circle, 0, done ? Ui.TEXT3 : Ui.TASKS, 48,
                R.string.toggle_task, null);
        check.setOnClickListener(v -> v.animate().scaleX(0.8f).scaleY(0.8f).setDuration(90).withEndAction(() -> {
            st.set(t, "done", !t.optBoolean("done"));
            refresh();
        }).start());
        r.addView(check);
        LinearLayout mid = Ui.col(this);
        TextView title = Ui.text(this, t.optString("title"), 16, done ? Ui.TEXT2 : Ui.TEXT, Ui.REG);
        if (done) title.setPaintFlags(title.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
        mid.addView(title);
        int d = Widgets.due(t);
        if (d != Integer.MAX_VALUE) {
            boolean overdue = !done && d < Ui.today();
            String s = Ui.dateShort(this, d) + (overdue ? " · " + getString(R.string.overdue) : d == Ui.today() ? " · " + getString(R.string.today) : "");
            mid.addView(Ui.text(this, s, 13, overdue ? Ui.DANGER : Ui.TEXT2, Ui.MED));
        }
        mid.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        mid.setBackground(Ui.ripple(0, Ui.dp(this, 12)));
        mid.setOnClickListener(v -> editTask(t));
        r.addView(mid, Ui.lp(0, -2, 1));
        r.addView(Ui.round(this, R.drawable.ic_close, 0, Ui.TEXT3, 40, R.string.delete, v -> { st.delete(t); refresh(); }));
        return r;
    }

    private void editTask(JSONObject t) {
        EditText e = Ui.field(this, R.string.add_task_hint);
        e.setText(t.optString("title"));
        LinearLayout l = Ui.col(this);
        int p = Ui.dp(this, 24);
        l.setPadding(p, p, p, 0);
        l.addView(e);
        int[] due = {Widgets.due(t)};
        TextView dueBtn = Ui.pill(this, due[0] == Integer.MAX_VALUE ? getString(R.string.due_date) : Ui.date(this, due[0]), Ui.BUTTON, Ui.TEXT, null);
        dueBtn.setOnClickListener(v -> Ui.pickDate(this, due[0] == Integer.MAX_VALUE ? Ui.today() : due[0], 0, 0, false, (d, hh, mm) -> {
            due[0] = d;
            dueBtn.setText(Ui.date(this, d));
        }));
        l.addView(dueBtn, Ui.margins(this, -2, -2, 0, 16, 0, 0));
        new AlertDialog.Builder(this).setTitle(R.string.edit_task).setView(l)
                .setPositiveButton(R.string.save, (d, w) -> {
                    String s = e.getText().toString().trim();
                    if (!s.isEmpty()) st.set(t, "title", s);
                    st.set(t, "due", due[0] == Integer.MAX_VALUE ? null : CalendarEngine.iso(due[0]));
                    refresh();
                })
                .setNeutralButton(R.string.clear_due, (d, w) -> { st.set(t, "due", null); refresh(); })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    // ---------------- Calendar ----------------

    private View calendar() {
        boolean fa = Ui.persian(this);
        int[] ym = CalendarEngine.ymd(calMonthJdn, fa);
        int first = CalendarEngine.jdn(ym[0], ym[1], 1, fa), len = CalendarEngine.monthLength(ym[0], ym[1], fa), today = Ui.today();
        ViewGroup[] h = new ViewGroup[1];
        LinearLayout col = page(h, R.string.calendar, Ui.CAL, CalendarEngine.monthName(ym[1], fa) + " " + ym[0],
                Ui.pill(this, getString(R.string.today), Ui.BUTTON, Ui.TEXT, v -> { calMonthJdn = Ui.today(); show(CALENDAR, true); }),
                Ui.round(this, R.drawable.ic_prev, Ui.BUTTON, Ui.TEXT, 48, R.string.prev_month, v -> { calMonthJdn = first - 1; show(CALENDAR, true); }),
                Ui.round(this, R.drawable.ic_next, Ui.BUTTON, Ui.TEXT, 48, R.string.next_month, v -> { calMonthJdn = first + len; show(CALENDAR, true); }));

        // Dots: tasks due (green), reminders (orange), day note/ink (yellow).
        boolean[][] dots = new boolean[len][3];
        for (JSONObject t : st.list(Store.TASKS)) mark(dots, Widgets.due(t) - first, 0);
        for (JSONObject r : st.list(Store.REMINDERS)) mark(dots, Ui.jdn(r.optLong("at")) - first, 1);
        for (JSONObject d : st.list(Store.DAYS)) {
            JSONArray s = d.optJSONArray("strokes");
            if (!d.optString("text").isEmpty() || (s != null && s.length() > 0)) mark(dots, CalendarEngine.parseIso(d.optString("date")) - first, 2);
        }

        LinearLayout c = card();
        int ws = Ui.weekStart(this);
        LinearLayout head = Ui.row(this);
        for (int k = 0; k < 7; k++) {
            TextView t = Ui.text(this, CalendarEngine.WEEKDAYS[(ws + k) % 7], 13, Ui.TEXT2, Ui.MED);
            t.setGravity(Gravity.CENTER);
            head.addView(t, Ui.lp(0, Ui.dp(this, 32), 1));
        }
        c.addView(head);
        int offset = (CalendarEngine.weekday(first) - ws + 7) % 7;
        int cells = ((offset + len + 6) / 7) * 7;
        LinearLayout row = null;
        int cellH = Ui.dp(this, tablet ? 80 : 56);
        for (int i = 0; i < cells; i++) {
            if (i % 7 == 0) { row = Ui.row(this); c.addView(row); }
            int day = i - offset;
            if (day < 0 || day >= len) { row.addView(new View(this), Ui.lp(0, cellH, 1)); continue; }
            row.addView(dayCell(first + day, day + 1, first + day == today, dots[day]), Ui.lp(0, cellH, 1));
        }
        col.addView(c);
        return h[0];
    }

    private static void mark(boolean[][] dots, int i, int k) { if (i >= 0 && i < dots.length) dots[i][k] = true; }

    private View dayCell(int jdn, int day, boolean isToday, boolean[] dots) {
        LinearLayout cell = Ui.col(this);
        cell.setGravity(Gravity.CENTER);
        cell.setBackground(Ui.ripple(0, Ui.dp(this, 16)));
        TextView n = Ui.text(this, String.valueOf(day), tablet ? 20 : 16, Ui.TEXT, isToday ? Ui.BLACK : Ui.MED);
        n.setGravity(Gravity.CENTER);
        int s = Ui.dp(this, tablet ? 44 : 36);
        if (isToday) {
            GradientDrawable ring = new GradientDrawable();
            ring.setShape(GradientDrawable.OVAL);
            ring.setStroke(Ui.dp(this, 2), Ui.CAL);
            n.setBackground(ring);
            n.setTextColor(Ui.CAL);
        }
        cell.addView(n, new LinearLayout.LayoutParams(s, s));
        LinearLayout dl = Ui.row(this);
        dl.setGravity(Gravity.CENTER);
        int[] colors = {Ui.TASKS, Ui.REMIND, Ui.NOTES};
        for (int k = 0; k < 3; k++) {
            if (!dots[k]) continue;
            View d = new View(this);
            d.setBackground(Ui.shape(colors[k], Ui.dp(this, 3)));
            dl.addView(d, Ui.margins(this, Ui.dp(this, 6) / (int) getResources().getDisplayMetrics().density * 0 + 6, 6, 2, 4, 2, 0));
        }
        cell.addView(dl, new LinearLayout.LayoutParams(-2, Ui.dp(this, 10)));
        cell.setOnClickListener(v -> startActivity(new Intent(this, InkActivity.class).putExtra("date", CalendarEngine.iso(jdn))));
        cell.setContentDescription(Ui.date(this, jdn));
        return cell;
    }

    // ---------------- Reminders ----------------

    private long newAt;

    private View reminders() {
        ViewGroup[] h = new ViewGroup[1];
        long now = System.currentTimeMillis();
        List<JSONObject> up = new ArrayList<>(), past = new ArrayList<>();
        for (JSONObject r : st.list(Store.REMINDERS)) (!r.optBoolean("done") && r.optLong("at") > now ? up : past).add(r);
        up.sort((a, b) -> Long.compare(a.optLong("at"), b.optLong("at")));
        past.sort((a, b) -> Long.compare(b.optLong("at"), a.optLong("at")));
        LinearLayout col = page(h, R.string.reminders, Ui.REMIND, getResources().getQuantityString(R.plurals.upcoming, up.size(), up.size()));

        AlarmManager am = getSystemService(AlarmManager.class);
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) {
            col.addView(banner(R.string.exact_alarm_off, v -> startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:" + getPackageName())))));
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            col.addView(banner(R.string.notifications_off, v -> requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1)));
        }

        if (newAt <= now) newAt = (now / 3_600_000L + 1) * 3_600_000L; // next full hour
        LinearLayout add = Ui.row(this);
        EditText in = Ui.field(this, R.string.add_reminder_hint);
        in.setImeOptions(EditorInfo.IME_ACTION_DONE);
        add.addView(in, Ui.lp(0, -2, 1));
        TextView when = Ui.pill(this, Ui.dateTime(this, newAt), Ui.BUTTON, Ui.TEXT, null);
        when.setOnClickListener(v -> pickWhen(newAt, ms -> { newAt = ms; when.setText(Ui.dateTime(this, ms)); }));
        add.addView(Ui.gap(this, 8));
        add.addView(when);
        Runnable doAdd = () -> {
            String title = in.getText().toString().trim();
            if (title.isEmpty()) return;
            if (newAt <= System.currentTimeMillis()) { toast(R.string.time_in_past); return; }
            JSONObject r = st.add(Store.REMINDERS);
            st.set(r, "title", title);
            st.set(r, "at", newAt);
            Alarms.schedule(this, r);
            newAt = 0;
            refresh();
        };
        in.setOnEditorActionListener((v, id, e) -> { doAdd.run(); return true; });
        add.addView(Ui.gap(this, 8));
        add.addView(Ui.round(this, R.drawable.ic_add, Ui.REMIND, Ui.BG, 48, R.string.add, v -> doAdd.run()));
        col.addView(add);

        if (up.isEmpty() && past.isEmpty()) {
            col.addView(Ui.empty(this, R.drawable.ic_alarm, Ui.REMIND, R.string.empty_reminders, R.string.empty_reminders_hint));
            return h[0];
        }
        if (!up.isEmpty()) {
            col.addView(sectionLabel(R.string.upcoming_label));
            LinearLayout c = card();
            for (JSONObject r : up) c.addView(reminderRow(r, true));
            col.addView(c);
        }
        if (!past.isEmpty()) {
            col.addView(sectionLabel(R.string.past_label));
            LinearLayout c = card();
            for (JSONObject r : past) c.addView(reminderRow(r, false));
            col.addView(c);
        }
        return h[0];
    }

    interface MsCb { void on(long ms); }

    private void pickWhen(long init, MsCb cb) {
        java.time.LocalTime t = java.time.Instant.ofEpochMilli(init).atZone(java.time.ZoneId.systemDefault()).toLocalTime();
        Ui.pickDate(this, Ui.jdn(init), t.getHour(), t.getMinute(), true, (d, hh, mm) -> cb.on(Ui.millis(d, hh, mm)));
    }

    private View banner(int res, View.OnClickListener l) {
        LinearLayout b = Ui.row(this);
        b.setBackground(Ui.ripple(0x33FF9F0A, Ui.dp(this, 20)));
        int p = Ui.dp(this, 16);
        b.setPadding(p, p, p, p);
        b.addView(Ui.text(this, res, 14, Ui.TEXT, Ui.MED), Ui.lp(0, -2, 1));
        b.setOnClickListener(l);
        LinearLayout wrap = Ui.col(this);
        wrap.addView(b, Ui.margins(this, -1, -2, 0, 0, 0, 16));
        return wrap;
    }

    private View reminderRow(JSONObject r, boolean upcoming) {
        LinearLayout row = Ui.row(this);
        row.setMinimumHeight(Ui.dp(this, 64));
        row.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), 0, Ui.dp(this, 8));
        long at = r.optLong("at");
        TextView time = Ui.text(this, Ui.time(at), 26, upcoming ? Ui.REMIND : Ui.TEXT3, Ui.BLACK);
        row.addView(time, new LinearLayout.LayoutParams(Ui.dp(this, 96), -2));
        LinearLayout mid = Ui.col(this);
        TextView t = Ui.text(this, r.optString("title"), 16, upcoming ? Ui.TEXT : Ui.TEXT2, Ui.MED);
        if (r.optBoolean("done")) t.setPaintFlags(t.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG);
        mid.addView(t);
        mid.addView(Ui.text(this, Ui.date(this, Ui.jdn(at)), 13, Ui.TEXT2, Ui.REG));
        row.addView(mid, Ui.lp(0, -2, 1));
        row.setBackground(Ui.ripple(0, Ui.dp(this, 16)));
        row.setOnClickListener(v -> pickWhen(Math.max(at, System.currentTimeMillis()), ms -> {
            st.set(r, "at", ms);
            st.set(r, "done", false);
            Alarms.schedule(this, r);
            refresh();
        }));
        row.addView(Ui.round(this, R.drawable.ic_close, 0, Ui.TEXT3, 40, R.string.delete, v -> {
            st.delete(r);
            Alarms.cancel(this, r.optString("id"));
            refresh();
        }));
        return row;
    }

    // ---------------- Timer ----------------

    private View timer() {
        ViewGroup[] h = new ViewGroup[1];
        boolean sw = Alarms.Timer.stopwatch(this);
        LinearLayout col = page(h, R.string.timer, Ui.TIMER, null);
        if (Pill.enabled(this) && !Settings.canDrawOverlays(this))
            col.addView(banner(R.string.overlay_off, v -> startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())))));

        LinearLayout seg = Ui.row(this);
        seg.setBackground(Ui.shape(Ui.SURFACE, Ui.dp(this, 24)));
        seg.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        seg.addView(Ui.pill(this, getString(R.string.countdown), sw ? 0 : Ui.BUTTON, sw ? Ui.TEXT2 : Ui.TEXT,
                v -> { Alarms.Timer.setMode(this, false); show(TIMER, true); }));
        seg.addView(Ui.pill(this, getString(R.string.stopwatch), sw ? Ui.BUTTON : 0, sw ? Ui.TEXT : Ui.TEXT2,
                v -> { Alarms.Timer.setMode(this, true); show(TIMER, true); }));
        col.addView(seg, new LinearLayout.LayoutParams(-2, -2));

        LinearLayout c = card();
        c.setPadding(Ui.dp(this, 24), Ui.dp(this, 24), Ui.dp(this, 24), Ui.dp(this, 24));
        TextView label = Ui.text(this, sw ? getString(R.string.stopwatch) : fmtDur(Alarms.Timer.duration(this), false) + " " + getString(R.string.countdown).toLowerCase(Locale.ROOT), 14, Ui.TIMER, Ui.MED);
        c.addView(label);
        TextView big = Ui.text(this, "", tablet ? 96 : 64, Ui.TEXT, Ui.BLACK);
        big.setFontFeatureSettings("tnum");
        c.addView(big);
        Ui.Bars bars = new Ui.Bars(this, Ui.TIMER);
        c.addView(bars, Ui.margins(this, -1, 64, 0, 16, 0, 24));
        LinearLayout ctl = Ui.row(this);
        ctl.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        ImageView reset = Ui.round(this, R.drawable.ic_reset, Ui.BUTTON, Ui.TEXT, 56, R.string.reset, v -> { Alarms.Timer.reset(this); show(TIMER, false); });
        ImageView play = Ui.round(this, R.drawable.ic_play, Ui.TIMER, Ui.TEXT, 72, R.string.start, null);
        play.setOnClickListener(v -> {
            if (Alarms.Timer.running(this)) Alarms.Timer.pause(this); else Alarms.Timer.start(this);
            show(TIMER, false);
        });
        ctl.addView(reset);
        ctl.addView(Ui.gap(this, 16));
        ctl.addView(play);
        c.addView(ctl, new LinearLayout.LayoutParams(-1, -2));
        col.addView(c, Ui.margins(this, -1, -2, 0, 16, 0, 0));

        if (!sw) {
            col.addView(sectionLabel(R.string.presets));
            LinearLayout pr = Ui.row(this);
            for (int m : Widgets.PRESET_MIN) {
                pr.addView(Ui.pill(this, Widgets.presetLabel(m), Ui.SURFACE, Ui.TEXT,
                        v -> { Alarms.Timer.setDuration(this, m * 60_000L); show(TIMER, false); }));
                pr.addView(Ui.gap(this, 8));
            }
            pr.addView(Ui.pill(this, getString(R.string.custom), Ui.SURFACE, Ui.TIMER, v -> customTimer()));
            HorizontalScrollView hs = new HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            hs.addView(pr);
            col.addView(hs);
        }

        ticker = new Runnable() {
            @Override public void run() {
                boolean run = Alarms.Timer.running(MainActivity.this);
                long v = Alarms.Timer.value(MainActivity.this);
                big.setText(fmtDur(v, sw));
                long dur = Alarms.Timer.duration(MainActivity.this);
                bars.set(sw ? (v % 60_000L) / 60_000f : 1f - v / (float) dur);
                play.setImageResource(run ? R.drawable.ic_pause : R.drawable.ic_play);
                play.setContentDescription(getString(run ? R.string.pause : R.string.start));
                if (!sw && run && v <= 0) Alarms.Timer.finished(MainActivity.this);
                if (run) tick.postDelayed(this, sw ? 50 : 200);
            }
        };
        ticker.run();
        return h[0];
    }

    /** Countdown "mm:ss" (h:mm:ss over an hour, seconds rounded up); stopwatch adds tenths. */
    static String fmtDur(long ms, boolean tenths) {
        long s = tenths ? ms / 1000 : (ms + 999) / 1000;
        String out = (s >= 3600 ? s / 3600 + ":" + CalendarEngine.pad2((int) (s / 60 % 60)) : String.valueOf(s / 60)) + ":" + CalendarEngine.pad2((int) (s % 60));
        return tenths ? out + "." + (ms / 100 % 10) : out;
    }

    private void customTimer() {
        EditText e = Ui.field(this, R.string.minutes_hint);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        LinearLayout l = Ui.col(this);
        int p = Ui.dp(this, 24);
        l.setPadding(p, p, p, 0);
        l.addView(e);
        new AlertDialog.Builder(this).setTitle(R.string.custom).setView(l)
                .setPositiveButton(R.string.set, (d, w) -> {
                    try {
                        int m = Integer.parseInt(e.getText().toString().trim());
                        if (m > 0 && m <= 24 * 60) { Alarms.Timer.setDuration(this, m * 60_000L); show(TIMER, false); }
                    } catch (NumberFormatException ignored) {}
                })
                .setNegativeButton(android.R.string.cancel, null).show();
        focus(e);
    }

    // ---------------- Search ----------------

    private View search() {
        ViewGroup[] h = new ViewGroup[1];
        LinearLayout col = page(h, R.string.search, Ui.TEXT2, getString(R.string.search_sub));
        EditText q = Ui.field(this, R.string.search_hint);
        q.setText(searchQuery);
        q.setSelection(searchQuery.length());
        col.addView(q);
        LinearLayout results = Ui.col(this);
        col.addView(results);
        Runnable fill = () -> fillSearch(results);
        q.addTextChangedListener(new Watcher(s -> { searchQuery = s; fill.run(); }));
        fill.run();
        focus(q);
        return h[0];
    }

    private void fillSearch(LinearLayout results) {
        results.removeAllViews();
        String q = searchQuery.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) {
            results.addView(Ui.empty(this, R.drawable.ic_search, Ui.TEXT2, R.string.search_empty, R.string.search_empty_hint));
            return;
        }
        int hits = 0;
        hits += group(results, R.string.notes, Ui.NOTES, st.list(Store.NOTES), q, n -> n.optString("title") + "\n" + n.optString("text"),
                n -> startActivity(new Intent(this, InkActivity.class).putExtra("note", n.optString("id"))));
        hits += group(results, R.string.tasks, Ui.TASKS, st.list(Store.TASKS), q, t -> t.optString("title"), t -> show(TASKS, true));
        hits += group(results, R.string.reminders, Ui.REMIND, st.list(Store.REMINDERS), q, r -> r.optString("title"), r -> show(REMINDERS, true));
        hits += group(results, R.string.days, Ui.CAL, st.list(Store.DAYS), q, d -> d.optString("text"),
                d -> startActivity(new Intent(this, InkActivity.class).putExtra("date", d.optString("date"))));
        if (hits == 0) results.addView(Ui.empty(this, R.drawable.ic_search, Ui.TEXT2, R.string.nothing_found, R.string.nothing_found_hint));
    }

    interface Txt { String of(JSONObject o); }
    interface Act { void on(JSONObject o); }

    private int group(LinearLayout out, int label, int accent, List<JSONObject> items, String q, Txt txt, Act act) {
        LinearLayout c = null;
        int n = 0;
        for (JSONObject o : items) {
            String s = txt.of(o);
            if (!s.toLowerCase(Locale.ROOT).contains(q)) continue;
            if (c == null) {
                out.addView(sectionLabel(label));
                c = card();
                out.addView(c);
            }
            LinearLayout r = Ui.row(this);
            r.setMinimumHeight(Ui.dp(this, 48));
            r.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
            View dot = new View(this);
            dot.setBackground(Ui.shape(accent, Ui.dp(this, 4)));
            r.addView(dot, new LinearLayout.LayoutParams(Ui.dp(this, 8), Ui.dp(this, 8)));
            String first = s.trim().split("\n")[0];
            if (label == R.string.days) first = Ui.date(this, CalendarEngine.parseIso(o.optString("date"))) + " · " + first;
            TextView t = Ui.text(this, first.isEmpty() ? getString(R.string.untitled) : first, 16, Ui.TEXT, Ui.REG);
            t.setSingleLine(true);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            r.addView(t, Ui.margins(this, 0, -2, 16, 0, 0, 0));
            ((LinearLayout.LayoutParams) t.getLayoutParams()).weight = 1;
            r.setBackground(Ui.ripple(0, Ui.dp(this, 12)));
            r.setOnClickListener(v -> act.on(o));
            c.addView(r);
            n++;
        }
        return n;
    }

    // ---------------- Widget manager ----------------

    private View widgets() {
        ViewGroup[] h = new ViewGroup[1];
        LinearLayout col = page(h, R.string.widgets, Ui.QUICK, getString(R.string.widgets_panel_sub));
        // Row 0 = the floating timer pill, rows 1..4 = the home-screen widgets (Widgets.TODO..NOTE).
        // Row 0 = the floating pill; row k = widget kind k-1 (Widgets.TODO, QUICK, STATUS, NOTE, CAL, CLOCK).
        int[] names = {R.string.w_pill_name, R.string.w_todo_name, R.string.w_quick_name, R.string.w_status_name, R.string.w_note_name, R.string.w_cal_name, R.string.w_timer_name};
        int[] descs = {R.string.w_pill_desc, R.string.w_todo_desc, R.string.w_quick_desc, R.string.w_status_desc, R.string.w_note_desc, R.string.w_cal_desc, R.string.w_timer_desc};
        int[] icons = {R.drawable.ic_timer, R.drawable.ic_tasks, R.drawable.ic_bolt, R.drawable.ic_alarm, R.drawable.ic_note, R.drawable.ic_calendar, R.drawable.ic_timer};
        int[] colors = {Ui.TIMER, Ui.TASKS, Ui.QUICK, Ui.REMIND, Ui.NOTES, Ui.CAL, Ui.TIMER};
        AppWidgetManager m = AppWidgetManager.getInstance(this);
        ComponentName cn = Widgets.provider(this);
        int placed = m.getAppWidgetIds(cn).length;
        // The one home-screen widget: where it is, and a button to place it.
        LinearLayout wc = card();
        LinearLayout wtop = Ui.row(this);
        ImageView wic = Ui.round(this, R.drawable.ic_widgets, Ui.BUTTON, Ui.QUICK, 48, 0, null);
        wic.setClickable(false);
        wtop.addView(wic);
        LinearLayout wmid = Ui.col(this);
        wmid.addView(Ui.text(this, R.string.w_islet_name, 17, Ui.TEXT, Ui.MED));
        wmid.addView(Ui.text(this, R.string.w_islet_sub, 14, Ui.TEXT2, Ui.REG));
        wmid.addView(Ui.text(this, placed > 0 ? getResources().getQuantityString(R.plurals.on_home, placed, placed)
                : getString(R.string.not_on_home), 13, placed > 0 ? Ui.QUICK : Ui.TEXT3, Ui.MED));
        wtop.addView(wmid, Ui.margins(this, 0, -2, 16, 0, 16, 0));
        ((LinearLayout.LayoutParams) wmid.getLayoutParams()).weight = 1;
        wc.addView(wtop);
        wc.addView(Ui.pill(this, getString(placed > 0 ? R.string.add_another : R.string.add_to_home), Ui.BUTTON, Ui.TEXT, v -> pin(m, cn)),
                Ui.margins(this, -2, -2, 64, 8, 0, 0));
        col.addView(wc, Ui.margins(this, -1, -2, 0, 0, 0, 16));
        for (int k = 0; k < names.length; k++) {
            int kind = k - 1;
            String key = k == 0 ? "w_pill" : Widgets.KEYS[kind];
            boolean on = Ui.prefs(this).getBoolean(key, true);
            boolean section = kind >= 0;
            LinearLayout c = card();
            LinearLayout top = Ui.row(this);
            ImageView ic = Ui.round(this, icons[k], Ui.BUTTON, on ? colors[k] : Ui.TEXT3, 48, 0, null);
            ic.setClickable(false);
            top.addView(ic);
            LinearLayout mid = Ui.col(this);
            mid.addView(Ui.text(this, names[k], 17, on ? Ui.TEXT : Ui.TEXT2, Ui.MED));
            mid.addView(Ui.text(this, descs[k], 14, Ui.TEXT2, Ui.REG));
            top.addView(mid, Ui.margins(this, 0, -2, 16, 0, 16, 0));
            ((LinearLayout.LayoutParams) mid.getLayoutParams()).weight = 1;
            android.widget.Switch sw = new android.widget.Switch(this);
            sw.setChecked(on);
            sw.setContentDescription(getString(names[k]));
            ColorStateList thumb = new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{Ui.TEXT, Ui.TEXT2});
            ColorStateList track = new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{colors[k], Ui.BUTTON});
            sw.setThumbTintList(thumb);
            sw.setTrackTintList(track);
            sw.setOnCheckedChangeListener((b, isOn) -> {
                Ui.prefs(this).edit().putBoolean(key, isOn).apply();
                if (!section) Pill.sync(this);
                else Widgets.updateAll(this);
                refresh();
            });
            top.addView(sw);
            c.addView(top);
            if (section && on) { // each section is also its own widget: where it is + place it
                ComponentName own = Widgets.provider(this, kind);
                int n = m.getAppWidgetIds(own).length;
                LinearLayout row = Ui.row(this);
                row.addView(Ui.pill(this, getString(n > 0 ? R.string.add_another : R.string.add_to_home), Ui.BUTTON, Ui.TEXT, v -> pin(m, own)));
                row.addView(Ui.text(this, n > 0 ? getResources().getQuantityString(R.plurals.on_home, n, n) : getString(R.string.not_on_home),
                        13, n > 0 ? colors[k] : Ui.TEXT3, Ui.MED), Ui.margins(this, -2, -2, 12, 0, 0, 0));
                c.addView(row, Ui.margins(this, -1, -2, 64, 8, 0, 0));
            }
            col.addView(c, Ui.margins(this, -1, -2, 0, 0, 0, 16));
        }
        TextView how = Ui.text(this, R.string.widgets_manual, 14, Ui.TEXT2, Ui.REG);
        how.setPadding(Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8), 0);
        col.addView(how);
        return h[0];
    }

    private void pin(AppWidgetManager m, ComponentName cn) {
        if (m.isRequestPinAppWidgetSupported()) m.requestPinAppWidget(cn, null, null);
        else new AlertDialog.Builder(this).setMessage(R.string.widgets_manual).setPositiveButton(android.R.string.ok, null).show();
    }

    // ---------------- Settings ----------------

    private View settings() {
        ViewGroup[] h = new ViewGroup[1];
        LinearLayout col = page(h, R.string.settings, Ui.TEXT2, null);
        boolean fa = Ui.persian(this);
        col.addView(sectionLabel(R.string.calendar_system));
        col.addView(choice(new int[]{R.string.cal_gregorian, R.string.cal_persian}, fa ? 1 : 0,
                i -> { Ui.prefs(this).edit().putBoolean("persian", i == 1).apply(); calMonthJdn = Ui.today(); refresh(); Widgets.updateAll(this); }));
        col.addView(sectionLabel(R.string.week_start));
        int ws = Ui.prefs(this).getInt("weekStart", -1);
        int[] vals = {-1, CalendarEngine.MON, CalendarEngine.SAT, CalendarEngine.SUN};
        int sel = 0;
        for (int i = 0; i < vals.length; i++) if (vals[i] == ws) sel = i;
        col.addView(choice(new int[]{R.string.week_auto, R.string.monday, R.string.saturday, R.string.sunday}, sel,
                i -> { Ui.prefs(this).edit().putInt("weekStart", vals[i]).apply(); refresh(); }));
        col.addView(sectionLabel(R.string.account));
        col.addView(account());
        col.addView(sectionLabel(R.string.about));
        LinearLayout c = card();
        c.addView(Ui.text(this, getString(R.string.app_name) + " " + BuildConfigLite.VERSION, 16, Ui.TEXT, Ui.MED));
        c.addView(Ui.text(this, R.string.about_text, 14, Ui.TEXT2, Ui.REG));
        col.addView(c);
        return h[0];
    }

    private String signInError;

    private View account() {
        Sync sync = Sync.get(this);
        LinearLayout c = card();
        boolean folder = sync.folderMode();
        if (!folder && !sync.signedIn()) {
            if (!sync.configured()) {
                c.addView(Ui.text(this, R.string.sync_unconfigured, 17, Ui.TEXT, Ui.MED));
                c.addView(Ui.text(this, R.string.sync_unconfigured_hint, 14, Ui.TEXT2, Ui.REG), Ui.margins(this, -1, -2, 0, 4, 0, 0));
            } else {
                c.addView(Ui.text(this, R.string.account_intro, 14, Ui.TEXT2, Ui.REG));
                if (sync.state() == Sync.State.AUTH) c.addView(Ui.text(this, R.string.sync_auth, 14, Ui.REMIND, Ui.MED), Ui.margins(this, -1, -2, 0, 8, 0, 0));
                TextView err = Ui.text(this, signInError == null ? "" : signInError, 14, Ui.DANGER, Ui.MED);
                c.addView(err, Ui.margins(this, -1, -2, 0, 8, 0, 0));
                c.addView(Ui.pill(this, getString(R.string.sign_in_google), Ui.TIMER, Ui.TEXT, v -> {
                    err.setTextColor(Ui.TEXT2);
                    err.setText(R.string.signin_waiting);
                    sync.signIn(this, e -> { signInError = e; if (section == SETTINGS) refresh(); });
                }), Ui.margins(this, -2, -2, 0, 8, 0, 0));
            }
            c.addView(Ui.text(this, R.string.folder_or, 13, Ui.TEXT2, Ui.MED), Ui.margins(this, -1, -2, 0, 24, 0, 4));
            c.addView(Ui.text(this, R.string.folder_hint, 14, Ui.TEXT2, Ui.REG));
            c.addView(Ui.pill(this, getString(R.string.choose_folder), Ui.BUTTON, Ui.TEXT, v -> pickFolder()), Ui.margins(this, -2, -2, 0, 8, 0, 0));
            return c;
        }
        if (folder) {
            c.addView(Ui.text(this, R.string.folder_on, 13, Ui.TEXT2, Ui.REG));
            c.addView(Ui.text(this, sync.folderLabel(), 17, Ui.TEXT, Ui.MED));
        } else {
            c.addView(Ui.text(this, sync.email().isEmpty() ? getString(R.string.google_account) : sync.email(), 17, Ui.TEXT, Ui.MED));
            c.addView(Ui.text(this, R.string.drive_note, 13, Ui.TEXT2, Ui.REG));
        }
        boolean bad = sync.state() == Sync.State.OFFLINE || sync.state() == Sync.State.DRIVE_OFF || sync.state() == Sync.State.AUTH
                || sync.state() == Sync.State.FOLDER_BAD;
        c.addView(Ui.text(this, sync.status(this), 14, bad ? Ui.REMIND : Ui.TIMER, Ui.MED), Ui.margins(this, -1, -2, 0, 8, 0, 0));
        if (sync.lastOk() > 0) c.addView(Ui.text(this, getString(R.string.last_sync, Ui.dateTime(this, sync.lastOk())), 13, Ui.TEXT2, Ui.REG));
        LinearLayout btns = Ui.row(this);
        btns.addView(Ui.pill(this, getString(R.string.sync_now), Ui.BUTTON, Ui.TEXT, v -> sync.request(0)));
        btns.addView(Ui.gap(this, 8));
        if (folder) {
            btns.addView(Ui.pill(this, getString(R.string.change_folder), Ui.BUTTON, Ui.TEXT, v -> pickFolder()));
            btns.addView(Ui.gap(this, 8));
            btns.addView(Ui.pill(this, getString(R.string.stop_sync), Ui.BUTTON, Ui.DANGER, v -> { sync.clearFolder(); refresh(); }));
        } else btns.addView(Ui.pill(this, getString(R.string.sign_out), Ui.BUTTON, Ui.DANGER, v ->
                new AlertDialog.Builder(this).setMessage(R.string.sign_out_q)
                        .setPositiveButton(R.string.sign_out, (d, w) -> { sync.signOut(); refresh(); })
                        .setNegativeButton(android.R.string.cancel, null).show()));
        c.addView(btns, Ui.margins(this, -1, -2, 0, 16, 0, 0));
        c.addView(Ui.text(this, R.string.devices, 13, Ui.TEXT2, Ui.MED), Ui.margins(this, -1, -2, 0, 24, 0, 8));
        JSONArray d = sync.devices();
        String me = st.device();
        if (d.length() == 0) c.addView(Ui.text(this, R.string.no_devices_yet, 14, Ui.TEXT3, Ui.REG));
        for (int i = 0; i < d.length(); i++) {
            JSONObject o = d.optJSONObject(i);
            if (o == null) continue;
            boolean cur = me.equals(o.optString("id"));
            LinearLayout r = Ui.col(this);
            r.setMinimumHeight(Ui.dp(this, 48));
            String name = o.optString("name");
            r.addView(Ui.text(this, name.isEmpty() ? getString(R.string.unknown_device) : name, 16, Ui.TEXT, Ui.MED));
            long w = o.optLong("written");
            r.addView(Ui.text(this, cur ? getString(R.string.this_device) : getString(R.string.last_seen, w > 0 ? Ui.dateTime(this, w) : "-"),
                    13, cur ? Ui.TASKS : Ui.TEXT2, Ui.REG));
            c.addView(r, Ui.margins(this, -1, -2, 0, 0, 0, 8));
        }
        return c;
    }

    private static final int REQ_FOLDER = 71;

    /** System folder picker; pick the folder Syncthing (or another sync app) shares with the other devices. */
    private void pickFolder() {
        try { startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER); }
        catch (Exception e) { Toast.makeText(this, String.valueOf(e.getMessage()), Toast.LENGTH_LONG).show(); }
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_FOLDER || res != RESULT_OK || data == null || data.getData() == null) return;
        try { Sync.get(this).setFolder(data.getData()); }
        catch (Exception e) { Toast.makeText(this, String.valueOf(e.getMessage()), Toast.LENGTH_LONG).show(); }
        refresh();
    }

    interface IntCb { void on(int i); }

    private View choice(int[] labels, int selected, IntCb cb) {
        LinearLayout seg = Ui.row(this);
        seg.setBackground(Ui.shape(Ui.SURFACE, Ui.dp(this, 24)));
        seg.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        for (int i = 0; i < labels.length; i++) {
            int k = i;
            seg.addView(Ui.pill(this, getString(labels[i]), i == selected ? Ui.BUTTON : 0, i == selected ? Ui.TEXT : Ui.TEXT2, v -> cb.on(k)));
        }
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(seg);
        return hs;
    }

    /** Version string without enabling BuildConfig generation. */
    static final class BuildConfigLite { static final String VERSION = "1.0"; }

    // ---------------- misc ----------------

    interface StrCb { void on(String s); }

    static final class Watcher implements TextWatcher {
        private final StrCb cb;
        Watcher(StrCb cb) { this.cb = cb; }
        @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
        @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
        @Override public void afterTextChanged(Editable s) { cb.on(s.toString()); }
    }

    @Override public boolean onKeyDown(int code, KeyEvent e) { return super.onKeyDown(code, e); }
}
