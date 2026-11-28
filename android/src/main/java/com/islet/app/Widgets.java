package com.islet.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Paint.Style;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.SizeF;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RemoteViews;
import android.widget.RemoteViewsService;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The one Islet home-screen widget. It stacks a card per section switched on in the widget panel
 * (next reminder + timer, tasks, latest note, quick actions) and picks small or large cards to fit its size.
 */
public class Widgets extends AppWidgetProvider {
    static final String TOGGLE = "com.islet.app.TOGGLE", TIMER = "com.islet.app.TIMER";
    static final int TODO = 0, QUICK = 1, STATUS = 2, NOTE = 3, CAL = 4, CLOCK = 5; // CLOCK = the full timer widget

    /** All-in-one stack (kind -1). */
    public static class Islet extends Widgets {}
    /** One home-screen widget per section, so the user arranges them freely. */
    public static class TimerW extends Widgets { @Override int kind() { return CLOCK; } }
    public static class TasksW extends Widgets { @Override int kind() { return TODO; } }
    public static class MonthW extends Widgets { @Override int kind() { return CAL; } }
    public static class NoteW extends Widgets { @Override int kind() { return NOTE; } }
    public static class QuickW extends Widgets { @Override int kind() { return QUICK; } }
    public static class NextW extends Widgets { @Override int kind() { return STATUS; } }

    /** Provider class by kind (index = kind); Islet is the stack. */
    static final Class<?>[] SINGLE = {TasksW.class, QuickW.class, NextW.class, NoteW.class, MonthW.class, TimerW.class};

    int kind() { return -1; }

    static ComponentName provider(Context c) { return new ComponentName(c, Islet.class); }

    static ComponentName provider(Context c, int kind) { return new ComponentName(c, SINGLE[kind]); }

    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        for (int id : ids) m.updateAppWidget(id, build(c, kind(), m.getAppWidgetOptions(id)));
        m.notifyAppWidgetViewDataChanged(ids, R.id.list);
    }

    @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, Bundle opts) {
        m.updateAppWidget(id, build(c, kind(), opts));
        m.notifyAppWidgetViewDataChanged(new int[]{id}, R.id.list);
    }

    @Override public void onReceive(Context c, Intent i) {
        if (TOGGLE.equals(i.getAction())) {
            Store st = Store.get(c);
            JSONObject t = st.find(Store.TASKS, i.getStringExtra("id"));
            if (t != null) { st.set(t, "done", !t.optBoolean("done")); st.saveNow(); } // saveNow refreshes widgets
            return;
        }
        if (TIMER.equals(i.getAction())) { // timer buttons on the widget; every Timer call refreshes widgets + pill
            String op = String.valueOf(i.getStringExtra("op"));
            switch (op) {
                case "play": if (Alarms.Timer.running(c)) Alarms.Timer.pause(c); else Alarms.Timer.start(c); break;
                case "reset": Alarms.Timer.reset(c); break;
                case "mode": Alarms.Timer.setMode(c, !Alarms.Timer.stopwatch(c)); break;
                case "cd": if (Alarms.Timer.stopwatch(c)) Alarms.Timer.setMode(c, false); break;
                case "sw": if (!Alarms.Timer.stopwatch(c)) Alarms.Timer.setMode(c, true); break;
                default: // "min:N" preset: set the countdown and start it
                    if (op.startsWith("min:")) { Alarms.Timer.setDuration(c, Long.parseLong(op.substring(4)) * 60_000L); Alarms.Timer.start(c); }
            }
            return;
        }
        super.onReceive(c, i);
    }

    /** Refresh every placed widget; called after each save and timer change. */
    public static void updateAll(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (int kind = -1; kind < SINGLE.length; kind++) {
            int[] ids = m.getAppWidgetIds(kind < 0 ? provider(c) : provider(c, kind));
            for (int id : ids) m.updateAppWidget(id, build(c, kind, m.getAppWidgetOptions(id)));
            if (ids.length > 0) m.notifyAppWidgetViewDataChanged(ids, R.id.list);
        }
    }

    /** A single-section widget: its small card, or the large one once it is wide and tall enough. */
    static RemoteViews single(Context c, int kind, Bundle opts) {
        if (!enabled(c, kind)) return new RemoteViews(c.getPackageName(), R.layout.w_empty);
        int bigH = HEIGHT[kind][1] - 8;
        if (Build.VERSION.SDK_INT >= 31) {
            Map<SizeF, RemoteViews> map = new HashMap<>();
            map.put(new SizeF(50, 50), view(c, kind, false));
            map.put(new SizeF(kind == TODO ? 110 : WIDE, bigH), view(c, kind, true));
            return new RemoteViews(map);
        }
        int w = opts == null ? 0 : opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH);
        int h = opts == null ? 0 : opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT);
        return view(c, kind, w >= (kind == TODO ? 110 : WIDE) && h >= bigH);
    }

    // ---------------- the stack ----------------

    /** Widget panel switch keys, by kind. */
    static final String[] KEYS = {"w_todo", "w_quick", "w_status", "w_note", "w_cal", "w_timer"};

    static boolean enabled(Context c, int kind) { return Ui.prefs(c).getBoolean(KEYS[kind], true); }

    /** Which sections win when the widget is too short for all of them, and the top-to-bottom order. */
    static final int[] PRIORITY = {STATUS, TODO, CAL, QUICK, NOTE}, ORDER = {STATUS, TODO, CAL, NOTE, QUICK};
    /** Card heights in dp incl. the 8 dp gap, by kind: {small, large}. Task list large = the minimum for a useful list. */
    static final int[][] HEIGHT = {{166, 240}, {80, 116}, {128, 196}, {110, 170}, {236, 236}, {130, 170}}; // measured on the Tab S7
    /** Size breakpoints (dp). Wide = room for the large cards (five quick-action buttons side by side). */
    static final int WIDE = 250;
    static final int[] HS = {80, 160, 240, 330, 420, 520, 640, 800}; // x2 widths = 16 layouts, the RemoteViews maximum

    static RemoteViews build(Context c, int kind, Bundle opts) {
        if (kind >= 0) return single(c, kind, opts);
        boolean any = false;
        for (int k : PRIORITY) any |= enabled(c, k); // the stack never holds the full timer (Next up has its buttons)
        // Every section switched off on the widget panel: an empty transparent view.
        if (!any) return new RemoteViews(c.getPackageName(), R.layout.w_empty);
        if (Build.VERSION.SDK_INT >= 31) {
            Map<SizeF, RemoteViews> map = new HashMap<>();
            for (int w : new int[]{110, WIDE}) for (int h : HS) map.put(new SizeF(w, h), stack(c, w, h));
            return new RemoteViews(map);
        }
        // Pre-12: portrait uses min width / max height.
        int w = opts == null ? 0 : opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH);
        int h = opts == null ? 0 : opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT);
        return stack(c, w, h);
    }

    /** Fits sections into h dp by priority; the task list then takes whatever height is left. */
    static RemoteViews stack(Context c, int w, int h) {
        boolean wide = w >= WIDE;
        boolean[] in = new boolean[KEYS.length], large = new boolean[KEYS.length];
        int left = h, first = -1;
        // 1. as many sections as fit, in priority order, at their small size
        for (int k : PRIORITY) {
            if (!enabled(c, k)) continue;
            if (first < 0) first = k;
            if (HEIGHT[k][0] > left) continue;
            in[k] = true;
            left -= HEIGHT[k][0];
        }
        if (first < 0) return new RemoteViews(c.getPackageName(), R.layout.w_empty);
        if (!in[first]) in[first] = true; // too short for anything: show the top one, clipped
        // 2. grow them (wide widgets only) while there is room; the task list grows last and takes the rest
        for (int k : PRIORITY) {
            int grow = HEIGHT[k][1] - HEIGHT[k][0];
            if (in[k] && wide && k != TODO && grow <= left) { large[k] = true; left -= grow; }
        }
        if (in[TODO] && left >= HEIGHT[TODO][1] - HEIGHT[TODO][0]) large[TODO] = true; // room left: full scrolling list
        RemoteViews root = new RemoteViews(c.getPackageName(), R.layout.w_islet);
        // Launchers re-apply a new size's views onto the existing tree, where addView appends: clear first.
        root.removeAllViews(R.id.stack);
        for (int k : ORDER) {
            if (!in[k]) continue;
            RemoteViews slot = new RemoteViews(c.getPackageName(), k == TODO && large[k] ? R.layout.w_slot_fill : R.layout.w_slot);
            slot.removeAllViews(R.id.slot);
            slot.addView(R.id.slot, view(c, k, large[k]));
            root.addView(R.id.stack, slot);
        }
        return root;
    }

    static RemoteViews view(Context c, int kind, boolean large) {
        switch (kind) {
            case TODO: return todo(c, large);
            case QUICK: return quick(c, large);
            case STATUS: return status(c, large);
            case CAL: return month(c);
            case CLOCK: return clock(c, large);
            default: return note(c, large);
        }
    }

    // ---------------- intents ----------------

    static PendingIntent act(Context c, int code, Intent i) {
        return PendingIntent.getActivity(c, code, i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static Intent section(Context c, int s) {
        return new Intent(c, MainActivity.class).putExtra("section", s).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
    }

    static PendingIntent toggle(Context c, String id) {
        Intent i = new Intent(c, Islet.class).setAction(TOGGLE).putExtra("id", id).setData(Uri.parse("islet://toggle/" + id));
        return PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // ---------------- To-Do ----------------

    /** Open tasks first (by due date), then a few recently completed. */
    static List<JSONObject> tasks(Context c) {
        List<JSONObject> open = new ArrayList<>(), done = new ArrayList<>();
        for (JSONObject t : Store.get(c).list(Store.TASKS)) (t.optBoolean("done") ? done : open).add(t);
        open.sort((a, b) -> due(a) - due(b));
        done.sort((a, b) -> Long.compare(b.optLong("updated"), a.optLong("updated")));
        open.addAll(done.subList(0, Math.min(5, done.size())));
        return open;
    }

    static int due(JSONObject t) {
        int d = CalendarEngine.parseIso(t.optString("due", null));
        return d < 0 ? Integer.MAX_VALUE : d;
    }

    static int openCount(Context c) {
        int n = 0;
        for (JSONObject t : Store.get(c).list(Store.TASKS)) if (!t.optBoolean("done")) n++;
        return n;
    }

    static RemoteViews todo(Context c, boolean large) {
        RemoteViews v = new RemoteViews(c.getPackageName(), large ? R.layout.w_todo : R.layout.w_todo_small);
        int n = openCount(c);
        v.setTextViewText(R.id.count, c.getResources().getQuantityString(R.plurals.open_tasks, n, n));
        v.setOnClickPendingIntent(R.id.header, act(c, 10, section(c, MainActivity.TASKS)));
        v.setOnClickPendingIntent(R.id.add, act(c, 11, section(c, MainActivity.TASKS).putExtra("add", true)));
        if (large) {
            v.setRemoteAdapter(R.id.list, new Intent(c, TodoService.class));
            v.setEmptyView(R.id.list, R.id.empty);
            Intent tpl = new Intent(c, Islet.class).setAction(TOGGLE);
            // Fill-in intents need a mutable template.
            v.setPendingIntentTemplate(R.id.list, PendingIntent.getBroadcast(c, 1, tpl, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE));
        } else {
            List<JSONObject> l = tasks(c);
            int[][] rows = {{R.id.row1, R.id.check1, R.id.title1, R.id.due1}, {R.id.row2, R.id.check2, R.id.title2, R.id.due2}};
            for (int k = 0; k < rows.length; k++) {
                boolean has = k < l.size();
                v.setViewVisibility(rows[k][0], has ? View.VISIBLE : View.GONE);
                if (!has) continue;
                JSONObject t = l.get(k);
                item(c, v, t, rows[k][1], rows[k][2]);
                dueText(c, v, t, rows[k][3]);
                v.setOnClickPendingIntent(rows[k][1], toggle(c, t.optString("id")));
            }
            v.setViewVisibility(R.id.empty, l.isEmpty() ? View.VISIBLE : View.GONE);
        }
        return v;
    }

    static void item(Context c, RemoteViews v, JSONObject t, int check, int title) {
        boolean done = t.optBoolean("done");
        v.setImageViewResource(check, done ? R.drawable.ic_circle_checked : R.drawable.ic_circle);
        v.setInt(check, "setColorFilter", done ? Ui.TEXT3 : Ui.TASKS);
        v.setTextViewText(title, t.optString("title"));
        v.setTextColor(title, done ? Ui.TEXT2 : Ui.TEXT);
        v.setInt(title, "setPaintFlags", done ? Paint.STRIKE_THRU_TEXT_FLAG | Paint.ANTI_ALIAS_FLAG : Paint.ANTI_ALIAS_FLAG);
    }

    /** Due date under a task title ("Sat 14 Nov", red when overdue); gone when the task has no date. */
    static void dueText(Context c, RemoteViews v, JSONObject t, int id) {
        int d = due(t);
        boolean has = d != Integer.MAX_VALUE;
        v.setViewVisibility(id, has ? View.VISIBLE : View.GONE);
        if (!has) return;
        boolean overdue = !t.optBoolean("done") && d < Ui.today();
        v.setTextViewText(id, d == Ui.today() ? c.getString(R.string.today) : Ui.dateShort(c, d));
        v.setTextColor(id, overdue ? Ui.DANGER : Ui.TEXT2);
    }

    public static class TodoService extends RemoteViewsService {
        @Override public RemoteViewsFactory onGetViewFactory(Intent intent) {
            Context c = getApplicationContext();
            return new RemoteViewsFactory() {
                List<JSONObject> items = new ArrayList<>();

                @Override public void onCreate() {}
                @Override public void onDataSetChanged() { items = tasks(c); }
                @Override public void onDestroy() {}
                @Override public int getCount() { return items.size(); }
                @Override public RemoteViews getLoadingView() { return null; }
                @Override public int getViewTypeCount() { return 1; }
                @Override public long getItemId(int p) { return items.get(p).optString("id").hashCode(); }
                @Override public boolean hasStableIds() { return true; }

                @Override public RemoteViews getViewAt(int p) {
                    RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.w_todo_item);
                    if (p >= items.size()) return v;
                    JSONObject t = items.get(p);
                    item(c, v, t, R.id.check, R.id.title);
                    dueText(c, v, t, R.id.due);
                    v.setOnClickFillInIntent(R.id.check, new Intent().putExtra("id", t.optString("id")));
                    return v;
                }
            };
        }
    }

    // ---------------- Quick actions ----------------

    static final int[] QUICK_IDS = {R.id.q_note, R.id.q_cal, R.id.q_task, R.id.q_capture, R.id.q_search};

    static Intent[] quickIntents(Context c) {
        return new Intent[]{
                new Intent(c, InkActivity.class).putExtra("new", true),
                section(c, MainActivity.CALENDAR),
                section(c, MainActivity.TASKS).putExtra("add", true),
                new Intent(c, InkActivity.Popup.class).putExtra("capture", true),
                section(c, MainActivity.SEARCH)};
    }

    static RemoteViews quick(Context c, boolean large) {
        RemoteViews v = new RemoteViews(c.getPackageName(), large ? R.layout.w_quick : R.layout.w_quick_small);
        if (large) {
            Intent[] in = quickIntents(c);
            for (int k = 0; k < in.length; k++) v.setOnClickPendingIntent(QUICK_IDS[k], act(c, 20 + k, in[k]));
        } else v.setOnClickPendingIntent(R.id.q_menu, act(c, 29, new Intent(c, Menu.class)));
        return v;
    }

    /** Popup menu for the 1x1 quick-action widget. */
    public static class Menu extends Activity {
        @Override protected void onCreate(Bundle b) {
            super.onCreate(b);
            LinearLayout l = Ui.col(this);
            l.setBackground(Ui.card(this));
            int p = Ui.dp(this, 16);
            l.setPadding(p, p, p, p);
            int[] labels = {R.string.new_note, R.string.calendar, R.string.new_task, R.string.quick_capture, R.string.search};
            int[] icons = {R.drawable.ic_pen, R.drawable.ic_calendar, R.drawable.ic_tasks, R.drawable.ic_bolt, R.drawable.ic_search};
            int[] colors = {Ui.NOTES, Ui.CAL, Ui.TASKS, Ui.QUICK, Ui.TEXT};
            Intent[] in = quickIntents(this);
            for (int k = 0; k < in.length; k++) {
                Intent target = in[k];
                LinearLayout row = Ui.row(this);
                row.setPadding(p, 0, p, 0);
                row.setMinimumHeight(Ui.dp(this, 56));
                row.setBackground(Ui.ripple(0, Ui.dp(this, 16)));
                row.addView(Ui.round(this, icons[k], Ui.BUTTON, colors[k], 40, 0, null));
                row.getChildAt(0).setClickable(false);
                row.addView(Ui.gap(this, 16));
                row.addView(Ui.text(this, labels[k], 16, Ui.TEXT, Ui.MED));
                row.setOnClickListener(x -> { startActivity(target); finish(); });
                l.addView(row);
            }
            setContentView(l, new LinearLayout.LayoutParams(Ui.dp(this, 280), -2));
            getWindow().setGravity(Gravity.CENTER);
        }
    }

    // ---------------- Next reminder + timer ----------------

    static JSONObject nextReminder(Context c) {
        JSONObject best = null;
        long now = System.currentTimeMillis();
        for (JSONObject r : Store.get(c).list(Store.REMINDERS)) {
            long at = r.optLong("at");
            if (!r.optBoolean("done") && at > now && (best == null || at < best.optLong("at"))) best = r;
        }
        return best;
    }

    static RemoteViews status(Context c, boolean large) {
        RemoteViews v = new RemoteViews(c.getPackageName(), large ? R.layout.w_status : R.layout.w_status_small);
        JSONObject r = nextReminder(c);
        boolean run = Alarms.Timer.running(c), sw = Alarms.Timer.stopwatch(c);
        long val = Alarms.Timer.value(c);
        long base = SystemClock.elapsedRealtime() + (sw ? -val : val);
        v.setChronometer(R.id.t_chrono, base, null, run);
        v.setChronometerCountDown(R.id.t_chrono, !sw);
        v.setOnClickPendingIntent(android.R.id.background, act(c, 30, section(c, run ? MainActivity.TIMER : MainActivity.REMINDERS)));
        String time = r == null ? "--:--" : Ui.time(r.optLong("at"));
        if (large) {
            v.setTextViewText(R.id.r_title, r == null ? c.getString(R.string.no_upcoming) : r.optString("title"));
            v.setTextViewText(R.id.r_time, r == null ? "" : Ui.dateShort(c, Ui.jdn(r.optLong("at"))));
            v.setTextViewText(R.id.r_clock, time);
            float f = sw ? (val % 60_000L) / 60_000f : 1f - val / (float) Alarms.Timer.duration(c);
            v.setImageViewBitmap(R.id.t_bars, bars(c, run || val != Alarms.Timer.duration(c) ? f : 0));
            v.setTextViewText(R.id.t_label, c.getString(run ? R.string.timer_running : R.string.timer_idle));
        } else {
            // Small: a running timer wins, otherwise the next reminder's time.
            v.setViewVisibility(R.id.t_chrono, run ? View.VISIBLE : View.GONE);
            v.setViewVisibility(R.id.s_time, run ? View.GONE : View.VISIBLE);
            v.setTextViewText(R.id.s_time, time);
            v.setTextViewText(R.id.s_label, c.getString(run ? R.string.timer : R.string.next_reminder));
            v.setTextColor(R.id.s_label, run ? Ui.TIMER : Ui.REMIND);
        }
        // Timer controls work from the home screen: broadcasts to onReceive, the app is not opened.
        v.setImageViewResource(R.id.t_play, run ? R.drawable.ic_pause : R.drawable.ic_play);
        v.setOnClickPendingIntent(R.id.t_play, timerOp(c, "play"));
        if (large) {
            v.setOnClickPendingIntent(R.id.t_reset, timerOp(c, "reset"));
            v.setTextViewText(R.id.t_mode, c.getString(sw ? R.string.stopwatch : R.string.timer));
            v.setOnClickPendingIntent(R.id.t_mode, timerOp(c, "mode"));
            v.setViewVisibility(R.id.t_presets, sw ? View.GONE : View.VISIBLE);
            int[] ids = {R.id.t_p1, R.id.t_p5, R.id.t_p10, R.id.t_p25};
            for (int k = 0; k < ids.length; k++) {
                v.setTextViewText(ids[k], presetLabel(PRESET_MIN[k]));
                v.setOnClickPendingIntent(ids[k], timerOp(c, "min:" + PRESET_MIN[k]));
            }
        }
        return v;
    }

    /** The full timer widget: Countdown/Stopwatch switch, live time, bars, play/pause, reset, presets. */
    static RemoteViews clock(Context c, boolean large) {
        RemoteViews v = new RemoteViews(c.getPackageName(), large ? R.layout.w_timer : R.layout.w_timer_small);
        boolean run = Alarms.Timer.running(c), sw = Alarms.Timer.stopwatch(c);
        long val = Alarms.Timer.value(c);
        v.setChronometer(R.id.t_chrono, SystemClock.elapsedRealtime() + (sw ? -val : val), null, run);
        v.setChronometerCountDown(R.id.t_chrono, !sw);
        v.setImageViewResource(R.id.t_play, run ? R.drawable.ic_pause : R.drawable.ic_play);
        v.setOnClickPendingIntent(R.id.t_play, timerOp(c, "play"));
        v.setOnClickPendingIntent(R.id.t_reset, timerOp(c, "reset"));
        if (!large) return v;
        v.setInt(R.id.t_cd, "setBackgroundResource", sw ? R.drawable.w_chip : R.drawable.w_chip_on);
        v.setInt(R.id.t_sw, "setBackgroundResource", sw ? R.drawable.w_chip_on : R.drawable.w_chip);
        v.setOnClickPendingIntent(R.id.t_cd, timerOp(c, "cd"));
        v.setOnClickPendingIntent(R.id.t_sw, timerOp(c, "sw"));
        float f = sw ? (val % 60_000L) / 60_000f : 1f - val / (float) Alarms.Timer.duration(c);
        v.setImageViewBitmap(R.id.t_bars, bars(c, run || val != Alarms.Timer.duration(c) ? f : 0));
        v.setTextViewText(R.id.t_label, c.getString(run ? R.string.timer_running : R.string.timer_idle));
        v.setViewVisibility(R.id.t_presets, sw ? View.GONE : View.VISIBLE);
        int[] ids = {R.id.t_p1, R.id.t_p5, R.id.t_p10, R.id.t_p25};
        for (int k = 0; k < ids.length; k++) {
            v.setTextViewText(ids[k], presetLabel(PRESET_MIN[k]));
            v.setOnClickPendingIntent(ids[k], timerOp(c, "min:" + PRESET_MIN[k]));
        }
        return v;
    }

    /** Countdown presets, the same on every device (Windows: TimerWidget). */
    static final int[] PRESET_MIN = {15, 30, 60, 90};

    static String presetLabel(int m) { return m < 60 ? m + "m" : (m / 60) + "h" + (m % 60 > 0 ? " " + m % 60 + "m" : ""); }

    static PendingIntent timerOp(Context c, String op) {
        Intent i = new Intent(c, Islet.class).setAction(TIMER).putExtra("op", op).setData(Uri.parse("islet://timer/" + op));
        return PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    // ---------------- Month ----------------

    /** This month's grid (Gregorian or Persian per settings, week start per settings); today ringed, task due days green. */
    static RemoteViews month(Context c) {
        String pkg = c.getPackageName();
        RemoteViews v = new RemoteViews(pkg, R.layout.w_month);
        boolean fa = Ui.persian(c);
        int today = Ui.today(), ws = Ui.weekStart(c);
        int[] ymd = CalendarEngine.ymd(today, fa);
        int first = CalendarEngine.jdn(ymd[0], ymd[1], 1, fa), len = CalendarEngine.monthLength(ymd[0], ymd[1], fa);
        v.setTextViewText(R.id.m_title, CalendarEngine.monthName(ymd[1], fa) + " " + ymd[0]);
        java.util.Set<Integer> due = new java.util.HashSet<>();
        for (JSONObject t : Store.get(c).list(Store.TASKS)) if (!t.optBoolean("done")) due.add(due(t));
        int[] cells = {R.id.c0, R.id.c1, R.id.c2, R.id.c3, R.id.c4, R.id.c5, R.id.c6};
        for (int k = 0; k < 7; k++) { // weekday header (first row ids, found before the added rows)
            v.setTextViewText(cells[k], CalendarEngine.WEEKDAYS[(ws + k) % 7].substring(0, 2));
            v.setTextColor(cells[k], Ui.TEXT2);
        }
        v.removeAllViews(R.id.rows);
        int offset = (CalendarEngine.weekday(first) - ws + 7) % 7;
        for (int row = 0; row * 7 - offset < len; row++) {
            RemoteViews r = new RemoteViews(pkg, R.layout.w_month_row);
            for (int k = 0; k < 7; k++) {
                int d = row * 7 + k - offset + 1;
                if (d < 1 || d > len) { r.setTextViewText(cells[k], ""); continue; }
                int jdn = first + d - 1;
                r.setTextViewText(cells[k], Integer.toString(d));
                if (jdn == today) { r.setInt(cells[k], "setBackgroundResource", R.drawable.w_today); r.setTextColor(cells[k], Ui.TEXT); }
                else r.setTextColor(cells[k], due.contains(jdn) ? Ui.TASKS : jdn < today ? Ui.TEXT3 : Ui.TEXT);
            }
            v.addView(R.id.rows, r);
        }
        v.setOnClickPendingIntent(android.R.id.background, act(c, 50, section(c, MainActivity.CALENDAR)));
        return v;
    }

    /** Snapshot of the timer bars (RemoteViews cannot host custom views). */
    private static Bitmap barsBmp;
    private static float barsF = -1;

    /** Cached: the same Bitmap object in every size layout is parcelled once (RemoteViews dedupes by bitmap). */
    static Bitmap bars(Context c, float f) {
        if (barsBmp == null || barsF != f) { barsBmp = drawBars(c, f); barsF = f; }
        return barsBmp;
    }

    private static Bitmap drawBars(Context c, float f) {
        int n = 32, w = Ui.dp(c, 256), h = Ui.dp(c, 24);
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Style.FILL);
        float cw = w / (float) n, bw = cw * 0.5f;
        RectF r = new RectF();
        for (int i = 0; i < n; i++) {
            p.setColor(i < f * n ? Ui.TIMER : Ui.BUTTON);
            r.set(i * cw + (cw - bw) / 2, 0, i * cw + (cw + bw) / 2, h);
            cv.drawRoundRect(r, bw / 2, bw / 2, p);
        }
        return b;
    }

    // ---------------- Note ----------------

    static JSONObject latestNote(Context c) {
        JSONObject best = null;
        for (JSONObject n : Store.get(c).list(Store.NOTES))
            if (best == null || n.optLong("updated") > best.optLong("updated")) best = n;
        return best;
    }

    private static Bitmap thumbBmp;
    private static String thumbKey;

    static RemoteViews note(Context c, boolean large) {
        RemoteViews v = new RemoteViews(c.getPackageName(), large ? R.layout.w_note : R.layout.w_note_small);
        JSONObject n = latestNote(c);
        String title = n == null ? c.getString(R.string.widget_note_empty) : n.optString("title");
        if (title.isEmpty()) title = c.getString(R.string.untitled);
        v.setTextViewText(R.id.n_title, title);
        v.setTextViewText(R.id.n_text, n == null ? c.getString(R.string.widget_note_hint) : n.optString("text"));
        if (large) {
            boolean ink = n != null && n.optJSONArray("strokes") != null && n.optJSONArray("strokes").length() > 0;
            v.setViewVisibility(R.id.n_ink, ink ? View.VISIBLE : View.GONE);
            if (ink) {
                String key = n.optString("id") + ":" + n.optLong("updated");
                if (!key.equals(thumbKey)) { thumbBmp = InkView.thumb(n.optJSONArray("strokes"), Ui.dp(c, 160), Ui.dp(c, 96)); thumbKey = key; }
                v.setImageViewBitmap(R.id.n_ink, thumbBmp);
            }
        }
        Intent i = new Intent(c, InkActivity.Popup.class);
        if (n != null) i.putExtra("note", n.optString("id"));
        else i.putExtra("new", true);
        v.setOnClickPendingIntent(android.R.id.background, act(c, 40, i));
        return v;
    }
}
