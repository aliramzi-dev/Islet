package com.islet.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;

import org.json.JSONObject;

/** Reminder + timer alarms (AlarmManager exact, survives app close and reboot) and their notifications. */
public class Alarms extends BroadcastReceiver {
    static final String REMIND = "com.islet.app.REMIND", DONE = "com.islet.app.DONE", SNOOZE = "com.islet.app.SNOOZE",
            TIMER_END = "com.islet.app.TIMER_END", CHANNEL = "alarms";
    static final int TIMER_NOTIF = 1;

    @Override public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (a == null) return;
        Store st = Store.get(c);
        String id = i.getStringExtra("id");
        JSONObject r = st.find(Store.REMINDERS, id);
        switch (a) {
            case REMIND:
                if (r != null && !r.optBoolean("done")) notifyReminder(c, r);
                break;
            case DONE:
                if (r != null) { st.set(r, "done", true); st.saveNow(); }
                c.getSystemService(NotificationManager.class).cancel(notifId(id));
                break;
            case SNOOZE:
                if (r != null) {
                    st.set(r, "at", System.currentTimeMillis() + 10 * 60_000L);
                    st.saveNow();
                    schedule(c, r);
                }
                c.getSystemService(NotificationManager.class).cancel(notifId(id));
                break;
            case TIMER_END:
                Timer.finished(c);
                Pill.timesUp(c);
                notify(c, TIMER_NOTIF, c.getString(R.string.timer_done_title), c.getString(R.string.timer_done_text), null);
                Widgets.updateAll(c);
                break;
            case Intent.ACTION_BOOT_COMPLETED:
            case Intent.ACTION_MY_PACKAGE_REPLACED:
                rescheduleAll(c);
                Timer.reschedule(c);
                Pill.sync(c);
                break;
        }
    }

    static int notifId(String id) { return id == null ? 0 : (id.hashCode() | 0x10000); }

    // ---------------- scheduling ----------------

    private static PendingIntent pi(Context c, String action, String id) {
        Intent i = new Intent(c, Alarms.class).setAction(action).putExtra("id", id);
        if (id != null) i.setData(Uri.parse("islet://" + action + "/" + id)); // unique per reminder
        return PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static void at(Context c, long when, PendingIntent p) {
        AlarmManager am = c.getSystemService(AlarmManager.class);
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, p);
        else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, p);
    }

    static void schedule(Context c, JSONObject r) {
        String id = r.optString("id");
        PendingIntent p = pi(c, REMIND, id);
        long when = r.optLong("at");
        if (r.optBoolean("deleted") || r.optBoolean("done") || when <= System.currentTimeMillis()) {
            c.getSystemService(AlarmManager.class).cancel(p);
        } else at(c, when, p);
    }

    static void rescheduleAll(Context c) {
        for (JSONObject r : Store.get(c).list(Store.REMINDERS)) schedule(c, r);
    }

    static void cancel(Context c, String id) {
        c.getSystemService(AlarmManager.class).cancel(pi(c, REMIND, id));
    }

    static void timerAt(Context c, long when) { at(c, when, pi(c, TIMER_END, null)); }

    static void timerCancel(Context c) {
        c.getSystemService(AlarmManager.class).cancel(pi(c, TIMER_END, null));
        c.getSystemService(NotificationManager.class).cancel(TIMER_NOTIF);
    }

    // ---------------- notifications ----------------

    static void channel(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, c.getString(R.string.channel_alarms), NotificationManager.IMPORTANCE_HIGH);
        ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        ch.enableVibration(true);
        nm.createNotificationChannel(ch);
    }

    private static void notifyReminder(Context c, JSONObject r) {
        String id = r.optString("id");
        Notification.Action done = new Notification.Action.Builder(null, c.getString(R.string.action_done), pi(c, DONE, id)).build();
        Notification.Action snooze = new Notification.Action.Builder(null, c.getString(R.string.action_snooze), pi(c, SNOOZE, id)).build();
        String title = r.optString("title");
        notify(c, notifId(id), title.isEmpty() ? c.getString(R.string.reminder) : title, Ui.dateTime(c, r.optLong("at")), new Notification.Action[]{done, snooze});
    }

    private static void notify(Context c, int nid, String title, String text, Notification.Action[] actions) {
        channel(c);
        PendingIntent open = PendingIntent.getActivity(c, nid, new Intent(c, MainActivity.class)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_alarm)
                .setColor(Ui.REMIND)
                .setContentTitle(title)
                .setContentText(text)
                .setCategory(Notification.CATEGORY_ALARM)
                .setContentIntent(open)
                .setAutoCancel(true);
        if (actions != null) for (Notification.Action a : actions) b.addAction(a);
        Notification n = b.build();
        n.flags |= Notification.FLAG_INSISTENT; // keep ringing until the user reacts, like an alarm
        c.getSystemService(NotificationManager.class).notify(nid, n);
    }

    /** Countdown + stopwatch state in SharedPreferences (UI-only; not part of the synced data.json). */
    public static final class Timer {
        private Timer() {}

        static SharedPreferences p(Context c) { return c.getSharedPreferences("timer", Context.MODE_PRIVATE); }

        public static boolean stopwatch(Context c) { return p(c).getBoolean("sw", false); }

        public static boolean running(Context c) { return p(c).getBoolean("run", false); }

        public static long duration(Context c) { return p(c).getLong("dur", 5 * 60_000L); }

        /** Countdown: remaining ms. Stopwatch: elapsed ms. */
        public static long value(Context c) {
            SharedPreferences s = p(c);
            long now = System.currentTimeMillis();
            if (s.getBoolean("sw", false)) return s.getLong("acc", 0) + (s.getBoolean("run", false) ? now - s.getLong("t0", now) : 0);
            if (s.getBoolean("run", false)) return Math.max(0, s.getLong("end", now) - now);
            return s.getLong("left", duration(c));
        }

        /** Wall-clock end of a running countdown, else 0. */
        public static long endAt(Context c) {
            return !stopwatch(c) && running(c) ? p(c).getLong("end", 0) : 0;
        }

        public static void setMode(Context c, boolean sw) {
            reset(c);
            p(c).edit().putBoolean("sw", sw).apply();
            Widgets.updateAll(c); // reset() refreshed with the old mode
            Pill.sync(c);
        }

        public static void setDuration(Context c, long ms) {
            timerCancel(c);
            p(c).edit().putLong("dur", ms).putLong("left", ms).putBoolean("run", false).putBoolean("sw", false).apply();
            Widgets.updateAll(c);
            Pill.sync(c);
        }

        public static void start(Context c) {
            long now = System.currentTimeMillis();
            SharedPreferences.Editor e = p(c).edit().putBoolean("run", true);
            if (stopwatch(c)) e.putLong("t0", now);
            else {
                long left = value(c);
                if (left <= 0) left = duration(c);
                e.putLong("end", now + left);
                timerAt(c, now + left);
            }
            e.apply();
            Pill.prefs(c).edit().putBoolean("hidden", false).apply();
            Widgets.updateAll(c);
            Pill.sync(c);
        }

        public static void pause(Context c) {
            long v = value(c);
            timerCancel(c);
            p(c).edit().putBoolean("run", false).putLong(stopwatch(c) ? "acc" : "left", v).apply();
            Widgets.updateAll(c);
            Pill.sync(c);
        }

        public static void reset(Context c) {
            timerCancel(c);
            p(c).edit().putBoolean("run", false).putLong("acc", 0).putLong("left", duration(c)).apply();
            Widgets.updateAll(c);
            Pill.sync(c);
        }

        static void finished(Context c) {
            p(c).edit().putBoolean("run", false).putLong("left", duration(c)).apply();
        }

        static void reschedule(Context c) {
            long end = endAt(c);
            if (end > System.currentTimeMillis()) timerAt(c, end);
            else if (end > 0) finished(c);
        }
    }
}
