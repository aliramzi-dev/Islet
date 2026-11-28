package com.islet.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.MotionEvent;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * S Pen ink surface. Strokes live in logical units (canvas width = 1000). Committed strokes are cached in a
 * Bitmap; only the live stroke is drawn on top each frame. Palm rejection: once a stylus has been seen,
 * finger touches never draw. S Pen side button or the eraser end = stroke eraser.
 */
public class InkView extends View {
    public static final int PEN = 0, HIGHLIGHTER = 1, ERASER = 2;
    public static final int[] COLORS = {0xFFFFFFFF, 0xFFFFD60A, 0xFF0A84FF, 0xFFFF453A, 0xFF30D158, 0xFFBF5AF2};
    public static final float[] WIDTHS = {2f, 4f, 8f};
    private static final float ERASE_RADIUS = 12f; // logical units
    /** Process-wide: once any stylus event arrives, fingers stop drawing. */
    static boolean stylusSeen;

    static final class Stroke {
        final JSONObject src; // original JSON (unknown fields preserved)
        final boolean hl;
        final int color;
        final float width;
        final float[] pts;    // x,y,p triples
        final int n;          // number of points

        Stroke(JSONObject src, boolean hl, int color, float width, float[] pts, int n) {
            this.src = src; this.hl = hl; this.color = color; this.width = width; this.pts = pts; this.n = n;
        }
    }

    public interface Listener { void onInkChanged(); }

    public int tool = PEN, color = COLORS[0];
    public float width = WIDTHS[1];
    private Listener listener;

    private List<Stroke> strokes = new ArrayList<>();
    private final ArrayList<List<Stroke>> undo = new ArrayList<>(), redo = new ArrayList<>();
    private Bitmap cache;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.DITHER_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    // live gesture
    private float[] live = new float[3 * 256];
    private int liveN, activeId = -1;
    private boolean erasing, liveHl;
    private float eraseX = -1, eraseY;

    public InkView(Context c) {
        super(c);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        dot.setColor(0xFF1C1C1E);
        setFocusable(true);
    }

    public void setListener(Listener l) { listener = l; }

    // ---------------- data ----------------

    public void load(JSONArray a) {
        strokes = parse(a);
        undo.clear();
        redo.clear();
        redrawCache();
    }

    public JSONArray toJson() {
        JSONArray a = new JSONArray();
        for (Stroke s : strokes) a.put(s.src);
        return a;
    }

    public boolean isEmpty() { return strokes.isEmpty(); }

    static List<Stroke> parse(JSONArray a) {
        List<Stroke> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            JSONArray p = o.optJSONArray("pts");
            int n = p == null ? 0 : p.length();
            float[] pts = new float[n * 3];
            for (int k = 0; k < n; k++) {
                JSONArray q = p.optJSONArray(k);
                if (q == null) continue;
                pts[k * 3] = (float) q.optDouble(0);
                pts[k * 3 + 1] = (float) q.optDouble(1);
                pts[k * 3 + 2] = (float) q.optDouble(2, 0.5);
            }
            int color;
            try { color = 0xFF000000 | Integer.parseInt(o.optString("color", "#FFFFFF").substring(1), 16); }
            catch (Exception e) { color = 0xFFFFFFFF; }
            out.add(new Stroke(o, "highlighter".equals(o.optString("tool")), color, (float) o.optDouble("width", 3), pts, n));
        }
        return out;
    }

    private Stroke build(float[] pts, int n, boolean hl) {
        JSONObject o = new JSONObject();
        try {
            JSONArray a = new JSONArray();
            for (int k = 0; k < n; k++) {
                a.put(new JSONArray().put(r1(pts[k * 3])).put(r1(pts[k * 3 + 1])).put(Math.round(pts[k * 3 + 2] * 100) / 100.0));
            }
            o.put("id", UUID.randomUUID().toString())
                    .put("tool", hl ? "highlighter" : "pen")
                    .put("color", String.format(Locale.ROOT, "#%06X", color & 0xFFFFFF))
                    .put("width", (double) (hl ? width * 4 : width))
                    .put("pts", a);
        } catch (Exception e) { throw new RuntimeException(e); }
        return new Stroke(o, hl, color, hl ? width * 4 : width, pts, n);
    }

    private static double r1(float v) { return Math.round(v * 10) / 10.0; }

    // ---------------- undo / redo ----------------

    private void snapshot() {
        undo.add(new ArrayList<>(strokes));
        if (undo.size() > 100) undo.remove(0);
        redo.clear();
    }

    public boolean canUndo() { return !undo.isEmpty(); }

    public boolean canRedo() { return !redo.isEmpty(); }

    public void undo() {
        if (undo.isEmpty()) return;
        redo.add(strokes);
        strokes = undo.remove(undo.size() - 1);
        redrawCache();
        fire();
    }

    public void redo() {
        if (redo.isEmpty()) return;
        undo.add(strokes);
        strokes = redo.remove(redo.size() - 1);
        redrawCache();
        fire();
    }

    private void fire() { if (listener != null) listener.onInkChanged(); }

    // ---------------- rendering ----------------

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        if (w > 0 && h > 0) {
            cache = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            redrawCache();
        }
    }

    private float scale() { return getWidth() / 1000f; }

    private void redrawCache() {
        if (cache == null) return;
        cache.eraseColor(0);
        Canvas c = new Canvas(cache);
        float step = getResources().getDisplayMetrics().density * 32, r = getResources().getDisplayMetrics().density * 1.25f;
        for (float y = step / 2; y < cache.getHeight(); y += step)
            for (float x = step / 2; x < cache.getWidth(); x += step) c.drawCircle(x, y, r, dot);
        for (Stroke s : strokes) draw(c, s.pts, s.n, s.hl, s.color, s.width, scale(), paint, path);
        invalidate();
    }

    /** Quadratic-midpoint smoothing; pen width follows pressure per segment, highlighter is constant & translucent. */
    static void draw(Canvas c, float[] p, int n, boolean hl, int color, float width, float scale, Paint paint, Path path) {
        if (n == 0) return;
        paint.setColor(color);
        if (hl) paint.setAlpha(0x66);
        if (n == 1) {
            paint.setStyle(Paint.Style.FILL);
            c.drawCircle(p[0] * scale, p[1] * scale, w(width, p[2], hl) * scale / 2, paint);
            paint.setStyle(Paint.Style.STROKE);
            return;
        }
        if (hl) {
            path.reset();
            path.moveTo(p[0] * scale, p[1] * scale);
            for (int i = 1; i < n - 1; i++) {
                path.quadTo(p[i * 3] * scale, p[i * 3 + 1] * scale, (p[i * 3] + p[i * 3 + 3]) / 2 * scale, (p[i * 3 + 1] + p[i * 3 + 4]) / 2 * scale);
            }
            path.lineTo(p[(n - 1) * 3] * scale, p[(n - 1) * 3 + 1] * scale);
            paint.setStrokeWidth(width * scale);
            c.drawPath(path, paint);
            return;
        }
        float sx = p[0], sy = p[1];
        for (int i = 1; i < n; i++) {
            float cx = p[i * 3], cy = p[i * 3 + 1];
            float ex = i < n - 1 ? (cx + p[i * 3 + 3]) / 2 : cx, ey = i < n - 1 ? (cy + p[i * 3 + 4]) / 2 : cy;
            path.reset();
            path.moveTo(sx * scale, sy * scale);
            path.quadTo(cx * scale, cy * scale, ex * scale, ey * scale);
            paint.setStrokeWidth(w(width, p[i * 3 + 2], false) * scale);
            c.drawPath(path, paint);
            sx = ex;
            sy = ey;
        }
    }

    private static float w(float width, float pressure, boolean hl) {
        return hl ? width : width * (0.35f + 0.9f * Math.max(0, Math.min(1, pressure)));
    }

    @Override protected void onDraw(Canvas c) {
        if (cache != null) c.drawBitmap(cache, 0, 0, null);
        if (!erasing && liveN > 0) draw(c, live, liveN, liveHl, color, liveHl ? width * 4 : width, scale(), paint, path);
        if (erasing && eraseX >= 0) {
            paint.setColor(0x99FFFFFF);
            paint.setStrokeWidth(2);
            c.drawCircle(eraseX * scale(), eraseY * scale(), ERASE_RADIUS * scale(), paint);
        }
    }

    /** Small preview bitmap for lists and the note widget. */
    public static Bitmap thumb(JSONArray a, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        Path path = new Path();
        // Fit the inked area's top so short notes are not tiny: scale by width, crop from the top.
        for (Stroke s : parse(a)) draw(c, s.pts, s.n, s.hl, s.color, Math.max(s.width, 3), w / 1000f, paint, path);
        return b;
    }

    // ---------------- input ----------------

    @Override public boolean onHoverEvent(MotionEvent e) {
        int t = e.getToolType(0);
        if (t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER) stylusSeen = true;
        return super.onHoverEvent(e);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int idx = e.getActionIndex();
                int t = e.getToolType(idx);
                boolean stylus = t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER;
                if (stylus) stylusSeen = true;
                if (activeId != -1) {
                    // A second finger while a finger draws = not handwriting: drop the live stroke.
                    if (!stylus && !isStylus(e, e.findPointerIndex(activeId))) cancelLive();
                    return true;
                }
                if (!stylus && stylusSeen) return true; // palm rejection: swallow, never draw
                if (stylus) requestUnbufferedDispatch(e);
                activeId = e.getPointerId(idx);
                erasing = tool == ERASER || t == MotionEvent.TOOL_TYPE_ERASER
                        || (e.getButtonState() & (MotionEvent.BUTTON_STYLUS_PRIMARY | MotionEvent.BUTTON_SECONDARY)) != 0;
                liveHl = tool == HIGHLIGHTER;
                liveN = 0;
                if (erasing) snapshot();
                addPoint(e, idx, -1);
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (activeId == -1) return true;
                int idx = e.findPointerIndex(activeId);
                if (idx < 0) return true;
                for (int h = 0; h < e.getHistorySize(); h++) addPoint(e, idx, h);
                addPoint(e, idx, -1);
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                if (activeId == -1 || e.getPointerId(e.getActionIndex()) != activeId) return true;
                finish();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                cancelLive();
                return true;
        }
        return true;
    }

    private static boolean isStylus(MotionEvent e, int idx) {
        if (idx < 0) return false;
        int t = e.getToolType(idx);
        return t == MotionEvent.TOOL_TYPE_STYLUS || t == MotionEvent.TOOL_TYPE_ERASER;
    }

    private void addPoint(MotionEvent e, int idx, int h) {
        float s = scale();
        if (s <= 0) return;
        float x = (h < 0 ? e.getX(idx) : e.getHistoricalX(idx, h)) / s;
        float y = (h < 0 ? e.getY(idx) : e.getHistoricalY(idx, h)) / s;
        float p = isStylus(e, idx) ? (h < 0 ? e.getPressure(idx) : e.getHistoricalPressure(idx, h)) : 0.5f;
        if (erasing) {
            eraseX = x;
            eraseY = y;
            eraseAt(x, y);
            invalidate();
            return;
        }
        if (liveN > 0) { // drop sub-pixel duplicates
            float dx = x - live[liveN * 3 - 3], dy = y - live[liveN * 3 - 2];
            if (dx * dx + dy * dy < 0.04f) return;
        }
        if (liveN * 3 + 3 > live.length) live = java.util.Arrays.copyOf(live, live.length * 2);
        live[liveN * 3] = x;
        live[liveN * 3 + 1] = y;
        live[liveN * 3 + 2] = Math.max(0, Math.min(1, p));
        liveN++;
        invalidate();
    }

    private void eraseAt(float x, float y) {
        boolean hit = false;
        for (int i = strokes.size() - 1; i >= 0; i--) {
            if (near(strokes.get(i), x, y)) {
                strokes.remove(i);
                hit = true;
            }
        }
        if (hit) redrawCache();
    }

    private static boolean near(Stroke s, float x, float y) {
        float r = ERASE_RADIUS + s.width / 2, r2 = r * r;
        float[] p = s.pts;
        if (s.n == 1) return d2(x, y, p[0], p[1]) < r2;
        for (int i = 1; i < s.n; i++) {
            float ax = p[i * 3 - 3], ay = p[i * 3 - 2], bx = p[i * 3], by = p[i * 3 + 1];
            float dx = bx - ax, dy = by - ay, len = dx * dx + dy * dy;
            float t = len == 0 ? 0 : Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / len));
            if (d2(x, y, ax + t * dx, ay + t * dy) < r2) return true;
        }
        return false;
    }

    private static float d2(float ax, float ay, float bx, float by) { return (ax - bx) * (ax - bx) + (ay - by) * (ay - by); }

    private void finish() {
        if (erasing) {
            // Nothing erased -> drop the no-op snapshot so undo stays meaningful.
            if (!undo.isEmpty() && undo.get(undo.size() - 1).size() == strokes.size()) undo.remove(undo.size() - 1);
            else fire();
        } else if (liveN > 0) {
            snapshot();
            Stroke s = build(java.util.Arrays.copyOf(live, liveN * 3), liveN, liveHl);
            strokes = new ArrayList<>(strokes);
            strokes.add(s);
            if (cache != null) draw(new Canvas(cache), s.pts, s.n, s.hl, s.color, s.width, scale(), paint, path);
            fire();
        }
        resetLive();
    }

    private void cancelLive() {
        if (erasing && !undo.isEmpty() && undo.get(undo.size() - 1).size() == strokes.size()) undo.remove(undo.size() - 1);
        resetLive();
    }

    private void resetLive() {
        liveN = 0;
        activeId = -1;
        erasing = false;
        eraseX = -1;
        invalidate();
    }
}
