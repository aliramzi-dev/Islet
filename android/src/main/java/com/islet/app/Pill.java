package com.islet.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;

/**
 * Floating Dynamic-Island-style timer pill over every app (TYPE_APPLICATION_OVERLAY) plus the ongoing timer
 * notification that keeps this foreground service alive. Runs while a timer/stopwatch is started (running or
 * paused mid-way) or a countdown just finished ("Time's up"); stops on reset.
 */
public class Pill extends Service {
    static final String REFRESH = "com.islet.app.PILL_REFRESH", TOGGLE = "com.islet.app.PILL_TOGGLE",
            RESET = "com.islet.app.PILL_RESET", TIMES_UP = "com.islet.app.PILL_UP", CHANNEL = "timer";
    static final int NOTIF = 2;

    /** Islet's Timer page is in front: hide the overlay (same process, read by the tick). */
    static volatile boolean timerPageVisible;
    static volatile boolean alive;

    private final Handler h = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private PillView view;
    private WindowManager.LayoutParams lp;
    private boolean timesUp;
    private long upAt;

    // ---------------- control from the app ----------------

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("pill", Context.MODE_PRIVATE); }

    /** Timer pill switch on the widget panel. */
    static boolean enabled(Context c) { return Ui.prefs(c).getBoolean("w_pill", true); }

    /** Started = running, or paused with progress. */
    static boolean active(Context c) {
        if (Alarms.Timer.running(c)) return true;
        long v = Alarms.Timer.value(c);
        return Alarms.Timer.stopwatch(c) ? v > 0 : v != Alarms.Timer.duration(c);
    }

    /** Bring the service in line with the timer state (start, refresh, or let it stop itself). */
    static void sync(Context c) { send(c, REFRESH); }

    static void timesUp(Context c) { send(c, TIMES_UP); }

    static void setTimerPage(Context c, boolean visible) {
        timerPageVisible = visible;
        if (alive) sync(c);
    }

    private static void send(Context c, String action) {
        if (!alive && !active(c) && !TIMES_UP.equals(action)) return;
        try {
            c.startForegroundService(new Intent(c, Pill.class).setAction(action));
        } catch (Exception e) { // background-start restrictions: the notification/alarm paths still work
            Log.w("Islet", "pill start refused: " + e);
        }
    }

    // ---------------- service ----------------

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        alive = true;
        wm = getSystemService(WindowManager.class);
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        String a = i == null ? REFRESH : i.getAction();
        if (TOGGLE.equals(a)) { if (Alarms.Timer.running(this)) Alarms.Timer.pause(this); else Alarms.Timer.start(this); }
        else if (RESET.equals(a)) Alarms.Timer.reset(this);
        if (TIMES_UP.equals(a) && enabled(this) && Settings.canDrawOverlays(this)) { timesUp = true; upAt = System.currentTimeMillis(); }
        if (Alarms.Timer.running(this)) timesUp = false;
        // Must always enter the foreground after startForegroundService, even when about to stop.
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(NOTIF, notification());
        if (!active(this) && !timesUp) { shutdown(); return START_NOT_STICKY; }
        render();
        return START_STICKY;
    }

    private void shutdown() {
        removeOverlay();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        alive = false;
        h.removeCallbacksAndMessages(null);
        removeOverlay();
        super.onDestroy();
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (view != null) place();
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!Alarms.Timer.stopwatch(Pill.this) && Alarms.Timer.running(Pill.this) && Alarms.Timer.value(Pill.this) <= 0) {
                Alarms.Timer.finished(Pill.this); // the alarm may fire a little late; show it now
                timesUp = true;
                upAt = System.currentTimeMillis();
                getSystemService(NotificationManager.class).notify(NOTIF, notification());
            }
            if (timesUp && (timerPageVisible || System.currentTimeMillis() - upAt > 5 * 60_000L)) { timesUp = false; if (!active(Pill.this)) { shutdown(); return; } }
            render();
        }
    };

    /** Show/hide the overlay and schedule the next tick. */
    private void render() {
        h.removeCallbacks(tick);
        boolean show = enabled(this) && !timerPageVisible && !prefs(this).getBoolean("hidden", false)
                && Settings.canDrawOverlays(this);
        if (!show) { removeOverlay(); if (alive) h.postDelayed(tick, 1000); return; }
        if (view == null) addOverlay();
        view.invalidate();
        h.postDelayed(tick, Alarms.Timer.running(this) ? 250 : 1000);
    }

    // ---------------- overlay window ----------------

    private void addOverlay() {
        view = new PillView(this);
        lp = new WindowManager.LayoutParams(Ui.dp(this, 176), Ui.dp(this, 48),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        place();
        try { wm.addView(view, lp); } catch (Exception e) { Log.w("Islet", "overlay add failed: " + e); view = null; }
    }

    private void removeOverlay() {
        if (view == null) return;
        try { wm.removeView(view); } catch (Exception ignored) {}
        view = null;
    }

    private Rect screen() {
        if (Build.VERSION.SDK_INT >= 30) return wm.getCurrentWindowMetrics().getBounds();
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        return new Rect(0, 0, m.widthPixels, m.heightPixels);
    }

    /** Saved position is a fraction of the free space, so it survives rotation; default = top centre. */
    private void place() {
        Rect s = screen();
        float fx = prefs(this).getFloat("fx", 0.5f), fy = prefs(this).getFloat("fy", 0.02f);
        lp.x = Math.round(fx * Math.max(0, s.width() - lp.width));
        lp.y = Math.round(fy * Math.max(0, s.height() - lp.height));
        if (view != null && view.isAttachedToWindow()) wm.updateViewLayout(view, lp);
    }

    private void moveTo(int x, int y, boolean save) {
        Rect s = screen();
        int maxX = Math.max(0, s.width() - lp.width), maxY = Math.max(0, s.height() - lp.height);
        lp.x = Math.max(0, Math.min(maxX, x));
        lp.y = Math.max(0, Math.min(maxY, y));
        wm.updateViewLayout(view, lp);
        if (save) prefs(this).edit().putFloat("fx", maxX == 0 ? 0.5f : lp.x / (float) maxX)
                .putFloat("fy", maxY == 0 ? 0f : lp.y / (float) maxY).apply();
    }

    private void openTimerPage() {
        startActivity(new Intent(this, MainActivity.class).putExtra("section", MainActivity.TIMER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
    }

    /** The pill itself: drawn by hand so it stays one cheap view. Drag anywhere, tap, long-press for close. */
    final class PillView extends View {
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF r = new RectF();
        final Drawable icTimer, icPlay, icPause, icClose;
        final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        float downX, downY;
        int startX, startY;
        boolean dragging, longPressed, closeMode;
        final Runnable longPress = () -> { longPressed = true; closeMode = true; performHapticFeedback(0); invalidate();
            h.postDelayed(() -> { closeMode = false; invalidate(); }, 3000); };

        PillView(Context c) {
            super(c);
            icTimer = c.getDrawable(R.drawable.ic_timer).mutate();
            icPlay = c.getDrawable(R.drawable.ic_play).mutate();
            icPause = c.getDrawable(R.drawable.ic_pause).mutate();
            icClose = c.getDrawable(R.drawable.ic_close).mutate();
            p.setTypeface(Ui.BLACK);
            setContentDescription(c.getString(R.string.timer));
        }

        float d(float v) { return v * getResources().getDisplayMetrics().density; }

        /** Right-hand round button bounds. */
        boolean inButton(float x) { return x > getWidth() - getHeight(); }

        @Override protected void onDraw(Canvas c) {
            Context ctx = getContext();
            boolean sw = Alarms.Timer.stopwatch(ctx), run = Alarms.Timer.running(ctx);
            long v = Alarms.Timer.value(ctx), dur = Alarms.Timer.duration(ctx);
            int accent = timesUp ? Ui.REMIND : Ui.TIMER;
            float w = getWidth(), hh = getHeight(), rad = hh / 2;
            p.setStyle(Paint.Style.FILL);
            p.setColor(Ui.CARD);
            r.set(0, 0, w, hh);
            c.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1);
            p.setColor(timesUp ? Ui.REMIND : 0x29FFFFFF);
            r.inset(0.5f, 0.5f);
            c.drawRoundRect(r, rad, rad, p);
            p.setStyle(Paint.Style.FILL);

            // timer icon on an accent-tinted circle
            float cx = rad, cy = rad, ir = rad - d(8);
            p.setColor((accent & 0x00FFFFFF) | 0x33000000);
            c.drawCircle(cx, cy, ir, p);
            icon(c, icTimer, cx, cy, ir * 0.62f, accent);

            // live time
            String txt = timesUp ? ctx.getString(R.string.timer_done_title) : MainActivity.fmtDur(v, false);
            p.setColor(timesUp ? Ui.REMIND : Ui.TEXT);
            p.setTextSize(d(timesUp ? 16 : 20));
            p.setFontFeatureSettings("tnum");
            Paint.FontMetrics fm = p.getFontMetrics();
            float tx = hh + d(2);
            c.drawText(txt, tx, cy - (fm.ascent + fm.descent) / 2, p);

            // thin progress under the text
            float f = timesUp ? 1f : sw ? (v % 60_000L) / 60_000f : 1f - v / (float) Math.max(1, dur);
            float px0 = tx, px1 = w - hh - d(6), py = hh - d(7);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(d(3));
            p.setColor(Ui.BUTTON);
            c.drawLine(px0, py, px1, py, p);
            p.setColor(accent);
            if (f > 0) c.drawLine(px0, py, px0 + (px1 - px0) * Math.min(1f, f), py, p);

            // play/pause (or close after a long-press / when the countdown finished)
            float bx = w - rad, br = rad - d(7);
            boolean close = closeMode || timesUp;
            p.setColor(close ? Ui.BUTTON : accent);
            c.drawCircle(bx, cy, br, p);
            icon(c, close ? icClose : run ? icPause : icPlay, bx, cy, br * 0.6f, Ui.TEXT);
        }

        void icon(Canvas c, Drawable dr, float cx, float cy, float half, int tint) {
            dr.setTint(tint);
            dr.setBounds(Math.round(cx - half), Math.round(cy - half), Math.round(cx + half), Math.round(cy + half));
            dr.draw(c);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = e.getRawX(); downY = e.getRawY();
                    startX = lp.x; startY = lp.y;
                    dragging = false; longPressed = false;
                    h.postDelayed(longPress, ViewConfiguration.getLongPressTimeout());
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = e.getRawX() - downX, dy = e.getRawY() - downY;
                    if (!dragging && Math.hypot(dx, dy) > slop) { dragging = true; h.removeCallbacks(longPress); }
                    if (dragging) moveTo(startX + Math.round(dx), startY + Math.round(dy), false);
                    return true;
                case MotionEvent.ACTION_UP:
                    h.removeCallbacks(longPress);
                    if (dragging) { moveTo(lp.x, lp.y, true); return true; }
                    if (longPressed) return true;
                    if (inButton(e.getX())) {
                        if (closeMode) { prefs(getContext()).edit().putBoolean("hidden", true).apply(); closeMode = false; render(); }
                        else if (timesUp) { timesUp = false; if (!active(getContext())) shutdown(); else render(); }
                        else { if (Alarms.Timer.running(getContext())) Alarms.Timer.pause(getContext()); else Alarms.Timer.start(getContext()); }
                    } else openTimerPage();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    h.removeCallbacks(longPress);
                    if (dragging) moveTo(lp.x, lp.y, true);
                    return true;
            }
            return false;
        }
    }

    // ---------------- ongoing notification ----------------

    private Notification notification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, getString(R.string.channel_timer), NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        boolean sw = Alarms.Timer.stopwatch(this), run = Alarms.Timer.running(this);
        long v = Alarms.Timer.value(this), now = System.currentTimeMillis();
        PendingIntent open = PendingIntent.getActivity(this, 50, new Intent(this, MainActivity.class).putExtra("section", MainActivity.TIMER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Builder b = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_timer)
                .setColor(timesUp ? Ui.REMIND : Ui.TIMER)
                .setContentTitle(getString(timesUp ? R.string.timer_done_title : sw ? R.string.stopwatch : R.string.timer))
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_STOPWATCH);
        if (timesUp) b.setContentText(getString(R.string.timer_done_text));
        else if (run) {
            b.setUsesChronometer(true).setShowWhen(true);
            if (sw) b.setWhen(now - v);
            else b.setWhen(now + v).setChronometerCountDown(true);
        } else b.setContentText(MainActivity.fmtDur(v, false) + " · " + getString(R.string.paused));
        if (!timesUp) {
            b.addAction(new Notification.Action.Builder(null, getString(run ? R.string.pause : R.string.resume), svc(TOGGLE, 51)).build());
            b.addAction(new Notification.Action.Builder(null, getString(R.string.reset), svc(RESET, 52)).build());
        }
        return b.build();
    }

    private PendingIntent svc(String action, int code) {
        return PendingIntent.getForegroundService(this, code, new Intent(this, Pill.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
