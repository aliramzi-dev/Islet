package com.islet.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * filesDir/data.json, kept in memory as raw JSONObjects so unknown fields survive a save.
 * All access is synchronized on the singleton (widget list factory runs on a binder thread).
 */
public final class Store {
    public static final String NOTES = "notes", TASKS = "tasks", REMINDERS = "reminders", DAYS = "days";
    private static Store inst;

    private final Context app;
    private final File file;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable saver = this::saveNow;
    private JSONObject root;

    private Store(Context c) {
        app = c.getApplicationContext();
        file = new File(app.getFilesDir(), "data.json");
        try {
            root = file.exists() ? new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)) : new JSONObject();
        } catch (Exception e) {
            // Never overwrite a file we failed to parse: keep it aside and start fresh.
            Log.e("Islet", "data.json unreadable, backing up", e);
            file.renameTo(new File(app.getFilesDir(), "data.corrupt-" + System.currentTimeMillis() + ".json"));
            root = new JSONObject();
        }
        try {
            if (!root.has("version")) root.put("version", 1);
            for (String k : new String[]{NOTES, TASKS, REMINDERS, DAYS}) if (!root.has(k)) root.put(k, new JSONArray());
        } catch (Exception ignored) {}
    }

    public static synchronized Store get(Context c) {
        if (inst == null) inst = new Store(c);
        return inst;
    }

    /** Live (not deleted) items of a collection. */
    public synchronized List<JSONObject> list(String kind) {
        JSONArray a = root.optJSONArray(kind);
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && !o.optBoolean("deleted")) out.add(o);
        }
        return out;
    }

    public synchronized JSONObject find(String kind, String id) {
        if (id == null) return null;
        for (JSONObject o : list(kind)) if (id.equals(o.optString("id"))) return o;
        return null;
    }

    /** Every record including soft-deleted ones (sync needs them). */
    public synchronized List<JSONObject> all(String kind) {
        JSONArray a = root.optJSONArray(kind);
        List<JSONObject> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONObject(i) != null) out.add(a.optJSONObject(i));
        return out;
    }

    public synchronized JSONObject findAny(String kind, String id) {
        for (JSONObject o : all(kind)) if (id.equals(o.optString("id"))) return o;
        return null;
    }

    /** Append a record that arrived from the server. */
    public synchronized void append(String kind, JSONObject o) {
        try { root.getJSONArray(kind).put(o); } catch (Exception e) { throw new RuntimeException(e); }
    }

    public synchronized JSONObject day(String isoDate) {
        for (JSONObject o : list(DAYS)) if (isoDate.equals(o.optString("date"))) return o;
        return null;
    }

    /** New item with the common fields, appended to the collection. */
    public synchronized JSONObject add(String kind) {
        long now = System.currentTimeMillis();
        JSONObject o = new JSONObject();
        try {
            o.put("id", UUID.randomUUID().toString());
            switch (kind) {
                case NOTES: o.put("title", "").put("text", "").put("pinned", false).put("strokes", new JSONArray()).put("erased", new JSONArray()); break;
                case TASKS: o.put("title", "").put("done", false).put("due", JSONObject.NULL); break;
                case REMINDERS: o.put("title", "").put("at", now).put("done", false); break;
                case DAYS: o.put("date", "").put("text", "").put("strokes", new JSONArray()).put("erased", new JSONArray()); break;
            }
            o.put("deleted", false);
            long ts = hlc();
            JSONObject m = new JSONObject();
            for (String f : Merge.SCALARS.get(kind)) m.put(f, new JSONArray().put(ts).put(device()).put(""));
            o.put("created", ts).put("updated", ts).put("_m", m).put("_rev", 1);
            root.getJSONArray(kind).put(o);
        } catch (Exception e) { throw new RuntimeException(e); }
        return o;
    }

    /**
     * Local edit: set the field, stamp _m[f] = [hlc, device, base] (base = h(old) for title/text), raise updated.
     * Legacy (v1) records get their _m materialized first as [updated, "", ""], so only f looks new.
     */
    public synchronized void set(JSONObject o, String key, Object value) {
        try {
            String kind = kindOf(o);
            Object old = o.opt(key);
            if (!o.has("_m") && kind != null) {
                JSONObject m = new JSONObject();
                for (String f : Merge.SCALARS.get(kind)) if (o.has(f)) m.put(f, Merge.meta(o, f));
                o.put("_m", m);
            }
            o.put(key, value == null ? JSONObject.NULL : value);
            long ts = hlc();
            if (!key.equals("strokes") && !key.equals("erased")) {
                boolean text = key.equals("title") || key.equals("text");
                String base = "";
                if (text) {
                    // base = h(value as of this device's last upload/merge): kept across a run of keystrokes,
                    // otherwise every keystroke would look like a concurrent edit and spawn conflict copies.
                    JSONArray prev = o.getJSONObject("_m").optJSONArray(key);
                    boolean mineSinceSync = prev != null && device().equals(prev.optString(1)) && prev.optLong(0) > sp().getLong("syncMark", 0);
                    base = mineSinceSync ? prev.optString(2) : Merge.h(old);
                }
                o.getJSONObject("_m").put(key, new JSONArray().put(ts).put(device()).put(base));
            }
            o.put("updated", Math.max(o.optLong("updated"), ts));
            o.put("_rev", o.optInt("_rev") + 1);
        } catch (Exception e) { throw new RuntimeException(e); }
        changed();
    }

    private String kindOf(JSONObject o) {
        for (String k : new String[]{NOTES, TASKS, REMINDERS, DAYS}) {
            JSONArray a = root.optJSONArray(k);
            for (int i = 0; a != null && i < a.length(); i++) if (a.opt(i) == o) return k;
        }
        return null;
    }

    // ---------------- sync clock + device identity ----------------

    private SharedPreferences sp() { return app.getSharedPreferences("sync", Context.MODE_PRIVATE); }

    /** Stable random id of this install (also names its Drive file). */
    public synchronized String device() {
        String d = sp().getString("deviceId", null);
        if (d == null) { d = UUID.randomUUID().toString(); sp().edit().putString("deviceId", d).apply(); }
        return d;
    }

    /** Hybrid clock: max(now, lastTs + 1), persisted. */
    public synchronized long hlc() {
        long ts = Math.max(System.currentTimeMillis(), sp().getLong("lastTs", 0) + 1);
        sp().edit().putLong("lastTs", ts).apply();
        return ts;
    }

    /** This device just wrote its file / merged: later text edits take a fresh base. */
    public synchronized void markSynced() { markSynced(lastTs()); }

    public synchronized void markSynced(long mark) { sp().edit().putLong("syncMark", Math.max(mark, sp().getLong("syncMark", 0))).apply(); }

    public synchronized long lastTs() { return sp().getLong("lastTs", 0); }

    /** Raise lastTs to the max ts seen in a merge. */
    public synchronized void seen(long ts) {
        if (ts > sp().getLong("lastTs", 0)) sp().edit().putLong("lastTs", ts).apply();
    }

    /** Deep copy of the four collections (sync input). */
    public synchronized JSONObject snapshot() {
        try {
            JSONObject s = new JSONObject();
            for (String k : new String[]{NOTES, TASKS, REMINDERS, DAYS}) s.put(k, new JSONArray(root.getJSONArray(k).toString()));
            return s;
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /**
     * Apply a merged state in place: existing record objects are updated (editors hold them), new ones appended.
     * Never removes a record. Returns the records whose content changed (or were added).
     */
    public synchronized List<JSONObject> apply(JSONObject merged) {
        List<JSONObject> touched = new ArrayList<>();
        try {
            for (String k : new String[]{NOTES, TASKS, REMINDERS, DAYS}) {
                JSONArray in = merged.optJSONArray(k);
                for (int i = 0; in != null && i < in.length(); i++) {
                    JSONObject r = in.getJSONObject(i);
                    JSONObject cur = findAny(k, r.optString("id"));
                    if (cur == null) { r.put("_rev", 1); append(k, r); touched.add(r); continue; }
                    JSONObject a = new JSONObject(cur.toString()), b = new JSONObject(r.toString());
                    a.remove("_rev"); b.remove("_rev");
                    if (Merge.canon(a).equals(Merge.canon(b))) continue;
                    int rev = cur.optInt("_rev");
                    List<String> drop = new ArrayList<>();
                    for (java.util.Iterator<String> it = cur.keys(); it.hasNext(); ) drop.add(it.next());
                    for (String key : drop) cur.remove(key);
                    for (java.util.Iterator<String> it = r.keys(); it.hasNext(); ) { String key = it.next(); cur.put(key, r.get(key)); }
                    cur.put("_rev", rev + 1);
                    touched.add(cur);
                }
            }
        } catch (Exception e) { throw new RuntimeException(e); }
        return touched;
    }

    public void delete(JSONObject o) { set(o, "deleted", true); }

    public void changed() {
        main.removeCallbacks(saver);
        main.postDelayed(saver, 500);
        Sync.get(app).request(3000);
    }

    /** Atomic write (tmp + rename), then refresh widgets. */
    public void saveNow() {
        main.removeCallbacks(saver);
        String json;
        synchronized (this) { json = root.toString(); }
        File tmp = new File(file.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(json.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (Exception e) { Log.e("Islet", "save failed", e); return; }
        if (!tmp.renameTo(file)) Log.e("Islet", "rename failed");
        Widgets.updateAll(app);
    }
}
