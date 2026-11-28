package com.islet.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * CRDT join of Islet states, a line-by-line port of sync/merge_ref.py (docs/SYNC-DRIVE.md "Join(a, b)").
 * Pure org.json + JDK so it runs in a plain JVM test against sync/vectors.json. Inputs are never modified.
 */
public final class Merge {
    private Merge() {}

    static final String[] KINDS = {"notes", "tasks", "reminders", "days"};
    static final Map<String, List<String>> SCALARS = new HashMap<>();
    static final Map<String, List<String>> TEXT_FIELDS = new HashMap<>();
    static final Set<String> RESERVED = new HashSet<>(Arrays.asList("id", "created", "updated", "strokes", "erased", "_m"));
    static final String SUFFIX = " (conflict copy)";

    static {
        SCALARS.put("notes", Arrays.asList("title", "text", "pinned", "deleted"));
        SCALARS.put("tasks", Arrays.asList("title", "done", "due", "deleted"));
        SCALARS.put("reminders", Arrays.asList("title", "at", "done", "deleted"));
        SCALARS.put("days", Arrays.asList("date", "text", "deleted"));
        TEXT_FIELDS.put("notes", Arrays.asList("title", "text"));
        TEXT_FIELDS.put("days", Arrays.asList("text"));
    }

    // ---------------- hashing ----------------

    static String sha1Hex(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (byte x : d) b.append(String.format("%02x", x & 0xff));
            return b.toString();
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    /** h(s): first 16 hex of SHA-1 (null/missing -> ""). */
    public static String h(Object s) {
        return sha1Hex(s instanceof String ? (String) s : "").substring(0, 16);
    }

    // ---------------- canonical JSON (= json.dumps(sort_keys=True, separators=(",",":"), ensure_ascii=False)) ----------------

    public static String canon(Object v) {
        StringBuilder b = new StringBuilder();
        canon(v, b);
        return b.toString();
    }

    private static void canon(Object v, StringBuilder b) {
        if (v == null || v == JSONObject.NULL) b.append("null");
        else if (v instanceof Boolean) b.append(v);
        else if (v instanceof String) str((String) v, b);
        else if (v instanceof Integer || v instanceof Long || v instanceof BigInteger || v instanceof Short || v instanceof Byte) b.append(v);
        else if (v instanceof Number) num((Number) v, b);
        else if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            TreeSet<String> keys = new TreeSet<>();
            for (Iterator<String> it = o.keys(); it.hasNext(); ) keys.add(it.next());
            b.append('{');
            boolean first = true;
            for (String k : keys) {
                if (!first) b.append(',');
                first = false;
                str(k, b);
                b.append(':');
                canon(o.opt(k), b);
            }
            b.append('}');
        } else if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            b.append('[');
            for (int i = 0; i < a.length(); i++) {
                if (i > 0) b.append(',');
                canon(a.opt(i), b);
            }
            b.append(']');
        } else str(String.valueOf(v), b);
    }

    private static void num(Number n, StringBuilder b) {
        if (n instanceof BigDecimal) {
            BigDecimal d = (BigDecimal) n;
            if (d.scale() <= 0) { b.append(d.toBigInteger()); return; } // org.json may hand integers back as BigDecimal
        }
        double d = n.doubleValue();
        if (d == Math.rint(d) && Math.abs(d) < 1e16) b.append((long) d).append(".0"); // Python repr of 3.0
        else b.append(Double.toString(d));
        // ponytail: exponent formats (1e-05 vs 1.0E-5) differ from Python; only matters for identical-id stroke tie-breaks
    }

    private static void str(String s, StringBuilder b) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                case '\b': b.append("\\b"); break;
                case '\f': b.append("\\f"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
            }
        }
        b.append('"');
    }

    // ---------------- helpers ----------------

    static double num(Object o) { return o instanceof Number ? ((Number) o).doubleValue() : 0; }

    static Object updated(JSONObject r) { return r.has("updated") ? r.opt("updated") : 0L; }

    /** _m[f] or legacy [updated, "", ""]. */
    static JSONArray meta(JSONObject rec, String f) {
        JSONObject m = rec.optJSONObject("_m");
        JSONArray e = m == null ? null : m.optJSONArray(f);
        if (e != null && e.length() > 0) return new JSONArray(list(e));
        return new JSONArray().put(updated(rec)).put("").put("");
    }

    static List<Object> list(JSONArray a) {
        List<Object> l = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) l.add(a.opt(i));
        return l;
    }

    static Set<String> keys(JSONObject o) {
        Set<String> s = new HashSet<>();
        if (o != null) for (Iterator<String> it = o.keys(); it.hasNext(); ) s.add(it.next());
        return s;
    }

    /** Compare (ts, dev, extra...) tuples like Python. */
    static int cmp(JSONArray m1, String c1, JSONArray m2, String c2) {
        int r = Double.compare(num(m1.opt(0)), num(m2.opt(0)));
        if (r != 0) return r;
        r = String.valueOf(m1.opt(1)).compareTo(String.valueOf(m2.opt(1)));
        if (r != 0) return r;
        return c1 == null ? 0 : c1.compareTo(c2);
    }

    static JSONObject copy(String kind, String rid, String field, String loserVal, Object ts, Object dev, String title, Object text) {
        try {
            String cid = "cc-" + sha1Hex(kind + ":" + rid + ":" + field + ":" + h(loserVal)).substring(0, 24);
            JSONObject m = new JSONObject();
            for (String f : new String[]{"title", "text", "pinned", "deleted"}) m.put(f, new JSONArray().put(ts).put(dev).put(""));
            return new JSONObject().put("id", cid).put("title", title).put("text", text == null ? JSONObject.NULL : text)
                    .put("pinned", false).put("strokes", new JSONArray()).put("erased", new JSONArray()).put("deleted", false)
                    .put("created", ts).put("updated", ts).put("_m", m);
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    // ---------------- join ----------------

    /** Join two versions of one record; conflict copies are appended to {@code copies}. */
    public static JSONObject joinRecord(String kind, JSONObject a, JSONObject b, List<JSONObject> copies) {
        try {
            JSONObject out = new JSONObject(), m = new JSONObject();
            TreeSet<String> fields = new TreeSet<>(SCALARS.get(kind));
            fields.addAll(keys(a.optJSONObject("_m")));
            fields.addAll(keys(b.optJSONObject("_m")));
            Map<String, Object[]> losers = new HashMap<>();
            for (String f : fields) {
                boolean ina = a.has(f), inb = b.has(f);
                if (!ina && !inb) continue;
                JSONObject win;
                if (ina && inb) {
                    JSONArray ma = meta(a, f), mb = meta(b, f);
                    boolean aWins = cmp(ma, canon(a.opt(f)), mb, canon(b.opt(f))) >= 0;
                    win = aWins ? a : b;
                    JSONObject lose = aWins ? b : a;
                    losers.put(f, new Object[]{lose.opt(f), meta(lose, f)});
                } else win = ina ? a : b;
                out.put(f, win.opt(f));
                m.put(f, meta(win, f));
            }
            // 2. text conflicts
            List<String> tf = TEXT_FIELDS.get(kind);
            if (tf != null) for (String f : tf) {
                Object[] l = losers.get(f);
                if (l == null) continue;
                Object lv = l[0];
                JSONArray lm = (JSONArray) l[1];
                if (lv instanceof String && !((String) lv).isEmpty() && !lv.equals(out.opt(f))
                        && !h(lv).equals(String.valueOf(m.getJSONArray(f).opt(2)))) {
                    String rid = a.has("id") ? a.optString("id") : b.optString("id");
                    String t; Object x;
                    if (kind.equals("days")) { t = "Day " + pyStr(out.has("date") ? out.opt("date") : "") + SUFFIX; x = lv; }
                    else if (f.equals("title")) { t = lv + SUFFIX; x = out.has("text") ? out.opt("text") : ""; }
                    else { t = pyStr(out.has("title") ? out.opt("title") : "") + SUFFIX; x = lv; }
                    copies.add(copy(kind, rid, f, (String) lv, lm.opt(0), lm.opt(1), t, x));
                }
            }
            // 4. edit beats delete
            if (Boolean.TRUE.equals(out.opt("deleted"))) {
                JSONArray best = null;
                for (String f : keys(m)) {
                    if (f.equals("deleted")) continue;
                    JSONArray v = m.getJSONArray(f);
                    if (best == null || cmp(v, null, best, null) > 0) best = v;
                }
                if (best != null && num(best.opt(0)) > num(m.getJSONArray("deleted").opt(0))) {
                    out.put("deleted", false);
                    m.put("deleted", new JSONArray().put(best.opt(0)).put(best.opt(1)).put(""));
                }
            }
            // 3. strokes / erased
            if (a.has("strokes") || a.has("erased") || b.has("strokes") || b.has("erased")) {
                TreeSet<String> erased = new TreeSet<>();
                for (JSONObject r : new JSONObject[]{a, b}) for (Object e : list(r.optJSONArray("erased"))) erased.add(String.valueOf(e));
                TreeMap<String, Object> strokes = new TreeMap<>();
                Map<String, String> sc = new HashMap<>();
                for (JSONObject r : new JSONObject[]{a, b})
                    for (Object s : list(r.optJSONArray("strokes"))) {
                        if (!(s instanceof JSONObject)) continue;
                        String id = ((JSONObject) s).optString("id"), c = canon(s);
                        if (!strokes.containsKey(id) || c.compareTo(sc.get(id)) > 0) { strokes.put(id, s); sc.put(id, c); }
                    }
                JSONArray so = new JSONArray(), eo = new JSONArray();
                for (Map.Entry<String, Object> e : strokes.entrySet()) if (!erased.contains(e.getKey())) so.put(e.getValue());
                for (String e : erased) eo.put(e);
                out.put("strokes", so).put("erased", eo);
            }
            // 5. id, updated, created, unknown fields
            out.put("id", a.has("id") ? a.opt("id") : b.opt("id"));
            out.put("updated", num(updated(a)) >= num(updated(b)) ? updated(a) : updated(b));
            if (a.has("created") && b.has("created")) out.put("created", num(a.opt("created")) <= num(b.opt("created")) ? a.opt("created") : b.opt("created"));
            else if (a.has("created") || b.has("created")) out.put("created", a.has("created") ? a.opt("created") : b.opt("created"));
            Set<String> unk = keys(a);
            unk.addAll(keys(b));
            unk.removeAll(RESERVED);
            unk.removeAll(fields);
            for (String f : unk) {
                JSONObject best = null; String bc = null;
                for (JSONObject r : new JSONObject[]{a, b}) {
                    if (!r.has(f)) continue;
                    String c = canon(r.opt(f));
                    if (best == null) { best = r; bc = c; continue; }
                    int k = Double.compare(num(updated(r)), num(updated(best)));
                    if (k > 0 || (k == 0 && c.compareTo(bc) > 0)) { best = r; bc = c; }
                }
                out.put(f, best.opt(f));
            }
            out.put("_m", m);
            return out;
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    private static String pyStr(Object o) { return o == null || o == JSONObject.NULL ? "None" : o instanceof String ? (String) o : canon(o); }

    /** State join: per-kind union by id, joining shared ids, plus every conflict copy. Records sorted by id. */
    public static JSONObject joinState(JSONObject a, JSONObject b) {
        try {
            Map<String, TreeMap<String, JSONObject>> res = new LinkedHashMap<>();
            for (String k : KINDS) {
                TreeMap<String, JSONObject> t = new TreeMap<>();
                for (Object r : list(a.optJSONArray(k))) if (r instanceof JSONObject) t.put(((JSONObject) r).optString("id"), norm(k, (JSONObject) r));
                res.put(k, t);
            }
            List<Object[]> todo = new ArrayList<>();
            for (String k : KINDS) for (Object r : list(b.optJSONArray(k))) if (r instanceof JSONObject) todo.add(new Object[]{k, norm(k, (JSONObject) r)});
            while (!todo.isEmpty()) {
                Object[] x = todo.remove(0);
                String k = (String) x[0];
                JSONObject r = (JSONObject) x[1];
                String id = r.optString("id");
                JSONObject cur = res.get(k).get(id);
                if (cur == null) { res.get(k).put(id, r); continue; }
                List<JSONObject> cps = new ArrayList<>();
                res.get(k).put(id, joinRecord(k, cur, r, cps));
                for (JSONObject cp : cps) todo.add(new Object[]{"notes", cp});
            }
            JSONObject out = new JSONObject();
            for (String k : KINDS) out.put(k, new JSONArray((Collection<?>) new ArrayList<>(res.get(k).values())));
            return out;
        } catch (Exception e) { throw new RuntimeException(e); }
    }

    static JSONObject norm(String kind, JSONObject r) { return joinRecord(kind, r, r, new ArrayList<>()); }

    /** canon(state) with records sorted by id (for comparisons / change detection). */
    public static String canonState(JSONObject s) {
        try {
            JSONObject c = new JSONObject();
            for (Iterator<String> it = s.keys(); it.hasNext(); ) {
                String k = it.next();
                Object v = s.opt(k);
                if (Arrays.asList(KINDS).contains(k) && v instanceof JSONArray) {
                    List<Object> l = list((JSONArray) v);
                    l.sort((x, y) -> ((JSONObject) x).optString("id").compareTo(((JSONObject) y).optString("id")));
                    v = new JSONArray((Collection<?>) l);
                }
                c.put(k, v);
            }
            return canon(c);
        } catch (Exception e) { throw new RuntimeException(e); }
    }
}
