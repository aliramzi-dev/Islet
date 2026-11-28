package com.islet.app;

import android.app.Activity;
import android.app.NotificationManager;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Sync v2 (docs/SYNC-DRIVE.md): each device writes only islet-&lt;deviceId&gt;.json.gz in the user's Drive
 * appDataFolder and CRDT-joins (Merge) every other device's file into local state. Google sign-in is the
 * installed-app PKCE flow through the system browser and a loopback socket. One worker thread; never the UI thread.
 */
public final class Sync {
    public interface Listener { void onSynced(); }

    /** Marker for listeners that only care about status changes (e.g. the status line). */
    public interface StatusListener extends Listener {}

    public enum State { UNCONFIGURED, OFF, SYNCING, OK, OFFLINE, AUTH, DRIVE_OFF, FOLDER_BAD }

    private static final String SCOPE = "https://www.googleapis.com/auth/drive.appdata openid email";
    private static final String DRIVE = "https://www.googleapis.com/drive/v3/files", UPLOAD = "https://www.googleapis.com/upload/drive/v3/files";
    private static final int TIMEOUT = 30_000; // the network here is slow (~7 s to googleapis)
    private static Sync inst;

    private final Context app;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable cycle = () -> worker.execute(this::runCycle);
    private final List<Activity> visible = new ArrayList<>();
    private final List<Listener> listeners = new ArrayList<>();
    private final String clientId, clientSecret;
    private volatile State state;
    private volatile long lastOk;
    private int failures;
    private volatile String access;
    private volatile long accessExp;
    /** Bumped whenever a sync brought data from elsewhere, so screens know to re-render. */
    public static volatile int dataVersion;

    private Sync(Context c) {
        app = c.getApplicationContext();
        prefs = app.getSharedPreferences("sync", Context.MODE_PRIVATE);
        lastOk = prefs.getLong("lastOk", 0);
        String id = null, secret = null;
        try (InputStream in = app.getAssets().open("oauth-client.json")) {
            JSONObject o = new JSONObject(new String(readAll(in), StandardCharsets.UTF_8));
            JSONObject i = o.has("installed") ? o.getJSONObject("installed") : o;
            id = i.getString("client_id");
            secret = i.optString("client_secret", "");
        } catch (Exception ignored) {} // no oauth-client.json in the build: offline-only app
        clientId = id;
        clientSecret = secret;
        state = active() ? State.OK : clientId == null ? State.UNCONFIGURED : State.OFF;
    }

    public static synchronized Sync get(Context c) {
        if (inst == null) inst = new Sync(c);
        return inst;
    }

    // ---------------- account + status ----------------

    public boolean configured() { return clientId != null; }

    public String email() { return prefs.getString("email", ""); }

    public boolean signedIn() { return configured() && prefs.contains("refresh"); }

    // ---------------- folder mode (Syncthing / any synced folder, via the Storage Access Framework) ----------------

    public boolean folderMode() { return !prefs.getString("folder", "").isEmpty(); }

    /** Folder mode or Google: something to sync with. */
    public boolean active() { return folderMode() || signedIn(); }

    /** "primary:Syncthing/Islet" -> "Syncthing/Islet" for display. */
    public String folderLabel() {
        try {
            String id = DocumentsContract.getTreeDocumentId(Uri.parse(prefs.getString("folder", "")));
            return id.substring(id.indexOf(':') + 1);
        } catch (Exception e) { return prefs.getString("folder", ""); }
    }

    /** Switches to (or between) folders; starts clean so nothing from Drive or the previous folder is reused. */
    public void setFolder(Uri tree) {
        app.getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        String old = prefs.getString("folder", "");
        if (!old.isEmpty() && !old.equals(tree.toString())) releaseFolder(old);
        resetCycleState().putString("folder", tree.toString()).apply();
        lastOk = 0;
        failures = 0;
        state = State.OK;
        scheduleJob(app);
        request(0);
        notifyListeners();
    }

    public void clearFolder() {
        releaseFolder(prefs.getString("folder", ""));
        resetCycleState().remove("folder").apply();
        lastOk = 0;
        state = signedIn() ? State.OK : configured() ? State.OFF : State.UNCONFIGURED;
        if (!signedIn()) app.getSystemService(JobScheduler.class).cancel(42);
        else request(0);
        notifyListeners();
    }

    private void releaseFolder(String uri) {
        try { app.getContentResolver().releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION); }
        catch (Exception ignored) {}
    }

    private SharedPreferences.Editor resetCycleState() {
        return prefs.edit().remove("md5").remove("fileId").remove("written").remove("devices").putLong("lastOk", 0);
    }

    /** Children of the folder as Drive-shaped entries: {id: document uri, name, md5Checksum: "lastModified:size"}. */
    private JSONArray listFolder(Uri tree) throws Exception {
        Uri kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
        JSONArray out = new JSONArray();
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_SIZE};
        try (Cursor c = app.getContentResolver().query(kids, cols, null, null, null)) {
            if (c == null) throw new IOException("folder not readable");
            while (c.moveToNext())
                out.put(new JSONObject().put("id", DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)).toString())
                        .put("name", c.getString(1)).put("md5Checksum", c.getLong(2) + ":" + c.getLong(3)));
        }
        return out;
    }

    private byte[] readDoc(String uri) throws IOException {
        InputStream in = app.getContentResolver().openInputStream(Uri.parse(uri));
        if (in == null) throw new IOException("cannot open " + uri);
        return readAll(in);
    }

    /** Overwrites our own file in the folder (creating it once); returns its document uri. */
    private String writeDoc(Uri tree, String existing, String name, byte[] gz) throws Exception {
        Uri doc = existing != null ? Uri.parse(existing) : DocumentsContract.createDocument(app.getContentResolver(),
                DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), "application/octet-stream", name);
        if (doc == null) throw new IOException("cannot create " + name);
        // ponytail: in-place "wt" write, not atomic; a reader that catches it half-written skips it and retries next cycle
        try (OutputStream o = app.getContentResolver().openOutputStream(doc, "wt")) {
            if (o == null) throw new IOException("cannot write " + name);
            o.write(gz);
        }
        return doc.toString();
    }

    public State state() { return state; }

    public long lastOk() { return lastOk; }

    public String status(Context c) {
        switch (state) {
            case UNCONFIGURED: return c.getString(R.string.sync_unconfigured);
            case OFF: return c.getString(R.string.sync_off);
            case SYNCING: return c.getString(R.string.sync_syncing);
            case OFFLINE: return c.getString(R.string.sync_offline);
            case AUTH: return c.getString(R.string.sync_auth);
            case DRIVE_OFF: return c.getString(R.string.sync_drive_off);
            case FOLDER_BAD: return c.getString(R.string.sync_folder_bad);
            default:
                if (lastOk == 0) return c.getString(R.string.sync_never);
                long min = (System.currentTimeMillis() - lastOk) / 60_000L;
                return min < 1 ? c.getString(R.string.sync_just_now) : c.getResources().getQuantityString(R.plurals.sync_ago, (int) min, (int) min);
        }
    }

    /** Devices seen in appDataFolder: [{id, name, written}], cached from the last cycle. */
    public JSONArray devices() {
        try { return new JSONArray(prefs.getString("devices", "[]")); } catch (Exception e) { return new JSONArray(); }
    }

    public void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }

    public void removeListener(Listener l) { listeners.remove(l); }

    private void notifyListeners() {
        main.post(() -> {
            for (Listener l : new ArrayList<>(listeners)) l.onSynced();
            for (Activity a : new ArrayList<>(visible)) if (a instanceof Listener && !listeners.contains(a)) ((Listener) a).onSynced();
        });
    }

    private void setState(State s) {
        state = s;
        main.post(() -> { for (Listener l : new ArrayList<>(listeners)) if (l instanceof StatusListener) l.onSynced(); });
    }

    // ---------------- triggers ----------------

    /** Debounced sync request (3 s after edits, 0 on start/resume). */
    public void request(long delayMs) {
        if (!active()) return;
        main.removeCallbacks(cycle);
        main.postDelayed(cycle, delayMs);
    }

    private final Runnable every20s = new Runnable() {
        @Override public void run() {
            if (visible.isEmpty()) return;
            if (state != State.OFFLINE) request(0); // while offline the backoff timer owns the next try
            main.postDelayed(this, 20_000);
        }
    };

    /** Activities report visibility: sync on resume, then every 20 s while something is visible. */
    public synchronized void foreground(Activity a, boolean on) {
        boolean was = !visible.isEmpty();
        if (on) { if (!visible.contains(a)) visible.add(a); request(0); }
        else visible.remove(a);
        if (!was && !visible.isEmpty()) main.postDelayed(every20s, 20_000);
        if (visible.isEmpty()) main.removeCallbacks(every20s);
    }

    static long backoff(int fails) { return Math.min(300_000L, 5000L << Math.min(fails - 1, 6)); }

    public static void scheduleJob(Context c) {
        c.getSystemService(JobScheduler.class).schedule(new JobInfo.Builder(42, new ComponentName(c, Job.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(15 * 60_000L)
                .setPersisted(true)
                .build());
    }

    /** JobScheduler entry point: one sync cycle every ~15 min when a network is available. */
    public static class Job extends JobService {
        @Override public boolean onStartJob(JobParameters p) {
            Sync s = get(this);
            if (!s.active()) return false;
            s.worker.execute(() -> { boolean ok = s.runCycle(); jobFinished(p, !ok); });
            return true;
        }

        @Override public boolean onStopJob(JobParameters p) { return true; }
    }

    // ---------------- the sync cycle ----------------

    private String myName() { return (Build.MANUFACTURER + " " + Build.MODEL).trim(); }

    private String myFile() { return "islet-" + Store.get(app).device() + ".json.gz"; }

    /** Returns true on success. Worker thread only. */
    boolean runCycle() {
        if (!active()) return false;
        Store st = Store.get(app);
        setState(State.SYNCING);
        String folderUri = prefs.getString("folder", "");
        Uri tree = folderUri.isEmpty() ? null : Uri.parse(folderUri);
        try {
            // 1. list
            JSONArray files;
            if (tree != null) {
                try { files = listFolder(tree); }
                catch (Exception e) { // permission revoked or the folder was deleted
                    Log.w("Islet", "sync folder: " + e);
                    setState(State.FOLDER_BAD);
                    notifyListeners();
                    return false;
                }
            } else files = new JSONObject(http("GET", DRIVE + "?spaces=appDataFolder&pageSize=1000&fields="
                    + enc("files(id,name,md5Checksum,modifiedTime)"), null, null)).optJSONArray("files");
            JSONObject md5 = new JSONObject(prefs.getString("md5", "{}"));
            JSONArray devs = devices();
            String mine = myFile(), myId = tree != null ? null : prefs.getString("fileId", null); // folder: found by name below
            List<JSONObject> touched = new ArrayList<>();
            // 2. download + join every other device's changed file
            for (int i = 0; files != null && i < files.length(); i++) {
                JSONObject f = files.getJSONObject(i);
                String name = f.optString("name"), id = f.optString("id"), sum = f.optString("md5Checksum");
                if (!name.startsWith("islet-") || !name.endsWith(".json.gz")) continue;
                if (name.equals(mine)) { if (myId == null) myId = id; continue; }
                if (!sum.isEmpty() && sum.equals(md5.optString(id))) continue;
                JSONObject doc;
                if (tree != null) {
                    try { doc = new JSONObject(new String(gunzip(readDoc(id)), StandardCharsets.UTF_8)); }
                    catch (Exception e) { Log.w("Islet", "skip " + name + ": " + e); continue; } // half-copied by Syncthing: md5 not stored, retried next cycle
                } else doc = new JSONObject(new String(gunzip(httpBytes("GET", DRIVE + "/" + id + "?alt=media", null, null)), StandardCharsets.UTF_8));
                JSONObject remote = doc.optJSONObject("state");
                if (remote != null) {
                    synchronized (st) {
                        JSONObject merged = Merge.joinState(st.snapshot(), remote);
                        st.seen(maxTs(merged));
                        touched.addAll(st.apply(merged));
                        st.markSynced();
                    }
                }
                md5.put(id, sum);
                devs = putDevice(devs, doc.optString("device", name), doc.optString("name", ""), doc.optLong("written"));
            }
            if (!touched.isEmpty()) {
                dataVersion++;
                st.saveNow();
                NotificationManager nm = app.getSystemService(NotificationManager.class);
                for (JSONObject r : touched) if (r.has("at")) { // reminders: schedule from the merged state
                    Alarms.schedule(app, r);
                    if (r.optBoolean("done") || r.optBoolean("deleted")) nm.cancel(Alarms.notifId(r.optString("id")));
                }
            }
            // 3. upload own file when the local state changed since the last write
            long mark;
            JSONObject mineState;
            synchronized (st) { mark = st.lastTs(); mineState = exportState(st); }
            String hash = Merge.sha1Hex(Merge.canonState(mineState));
            if (myId == null || !hash.equals(prefs.getString("written", ""))) {
                long now = System.currentTimeMillis();
                JSONObject doc = new JSONObject().put("v", 2).put("device", st.device()).put("name", myName()).put("written", now).put("state", mineState);
                byte[] gz = gzip(doc.toString().getBytes(StandardCharsets.UTF_8));
                if (tree != null) myId = writeDoc(tree, myId, mine, gz);
                else {
                    if (myId != null) {
                        try { http("PATCH", UPLOAD + "/" + myId + "?uploadType=media", gz, "application/gzip"); }
                        catch (HttpError e) { if (e.code == 404) myId = null; else throw e; }
                    }
                    if (myId == null) myId = create(mine, gz);
                }
                prefs.edit().putString("fileId", myId).putString("written", hash).apply();
                st.markSynced(mark); // as of the uploaded snapshot, so edits typed during the upload keep their base
                devs = putDevice(devs, st.device(), myName(), now);
            }
            // 4. persist
            lastOk = System.currentTimeMillis();
            prefs.edit().putString("md5", md5.toString()).putString("devices", devs.toString()).putLong("lastOk", lastOk).apply();
            failures = 0;
            setState(State.OK);
            notifyListeners();
            return true;
        } catch (HttpError e) {
            Log.w("Islet", "sync http " + e.code + " " + e.getMessage());
            String msg = String.valueOf(e.getMessage());
            if (e.code == 403 && (msg.contains("accessNotConfigured") || msg.contains("SERVICE_DISABLED"))) {
                setState(State.DRIVE_OFF);
                notifyListeners();
                return false;
            }
            if (e.code == 401 || msg.contains("invalid_grant")) { // refresh token revoked or expired
                prefs.edit().remove("refresh").apply();
                access = null;
                setState(State.AUTH);
                notifyListeners();
                return false;
            }
            fail();
            return false;
        } catch (Exception e) {
            Log.w("Islet", "sync failed: " + e);
            fail();
            return false;
        }
    }

    private void fail() {
        failures++;
        setState(State.OFFLINE);
        notifyListeners();
        main.removeCallbacks(cycle);
        main.postDelayed(cycle, backoff(failures));
    }

    private static JSONArray putDevice(JSONArray devs, String id, String name, long written) throws Exception {
        JSONArray out = new JSONArray();
        for (int i = 0; i < devs.length(); i++) if (!id.equals(devs.getJSONObject(i).optString("id"))) out.put(devs.get(i));
        return out.put(new JSONObject().put("id", id).put("name", name).put("written", written));
    }

    /** The synced part of local state: every record, local-only "_" keys removed except _m. */
    private static JSONObject exportState(Store st) throws Exception {
        JSONObject s = st.snapshot();
        for (String k : Merge.KINDS) {
            JSONArray a = s.getJSONArray(k);
            for (int i = 0; i < a.length(); i++) {
                JSONObject r = a.getJSONObject(i);
                List<String> drop = new ArrayList<>();
                for (Iterator<String> it = r.keys(); it.hasNext(); ) { String key = it.next(); if (key.startsWith("_") && !key.equals("_m")) drop.add(key); }
                for (String key : drop) r.remove(key);
            }
        }
        return s;
    }

    private static long maxTs(JSONObject state) {
        long mx = 0;
        for (String k : Merge.KINDS) {
            JSONArray a = state.optJSONArray(k);
            for (int i = 0; a != null && i < a.length(); i++) {
                JSONObject m = a.optJSONObject(i).optJSONObject("_m");
                if (m == null) continue;
                for (Iterator<String> it = m.keys(); it.hasNext(); ) { JSONArray e = m.optJSONArray(it.next()); if (e != null) mx = Math.max(mx, e.optLong(0)); }
            }
        }
        return mx;
    }

    private String create(String name, byte[] gz) throws Exception {
        String boundary = "islet" + Long.toHexString(new SecureRandom().nextLong());
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        String meta = new JSONObject().put("name", name).put("parents", new JSONArray().put("appDataFolder")).toString();
        b.write(("--" + boundary + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" + meta + "\r\n--" + boundary
                + "\r\nContent-Type: application/gzip\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        b.write(gz);
        b.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        return new JSONObject(http("POST", UPLOAD + "?uploadType=multipart&fields=id", b.toByteArray(),
                "multipart/related; boundary=" + boundary)).getString("id");
    }

    // ---------------- Google sign-in (PKCE, loopback redirect) ----------------

    public interface SignInCallback { void done(String error); }

    private volatile ServerSocket loopback;

    /**
     * Opens Chrome at Google's consent page and waits on 127.0.0.1:&lt;random&gt; for the redirect. The app process keeps
     * running in the background meanwhile; on success the app is brought back to the front.
     */
    public void signIn(Activity a, SignInCallback cb) {
        if (!configured()) { cb.done(app.getString(R.string.sync_unconfigured)); return; }
        try { if (loopback != null) loopback.close(); } catch (IOException ignored) {}
        SecureRandom rnd = new SecureRandom();
        byte[] v = new byte[32], st = new byte[16];
        rnd.nextBytes(v);
        rnd.nextBytes(st);
        String verifier = b64url(v), stateTok = b64url(st);
        try {
            String challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
            ServerSocket ss = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
            ss.setSoTimeout(10 * 60_000);
            loopback = ss;
            String redirect = "http://127.0.0.1:" + ss.getLocalPort();
            String url = "https://accounts.google.com/o/oauth2/v2/auth?client_id=" + enc(clientId) + "&redirect_uri=" + enc(redirect)
                    + "&response_type=code&scope=" + enc(SCOPE) + "&code_challenge=" + challenge + "&code_challenge_method=S256"
                    + "&access_type=offline&prompt=consent&state=" + stateTok;
            Thread t = new Thread(() -> {
                String err;
                try { err = awaitRedirect(ss, stateTok, verifier, redirect); }
                catch (Exception e) { err = e instanceof java.net.SocketTimeoutException ? app.getString(R.string.signin_timeout) : String.valueOf(e.getMessage()); }
                finally { try { ss.close(); } catch (IOException ignored) {} if (loopback == ss) loopback = null; }
                String fe = err;
                main.post(() -> cb.done(fe));
            }, "islet-oauth");
            t.setDaemon(true);
            t.start();
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            cb.done(String.valueOf(e.getMessage()));
        }
    }

    private String awaitRedirect(ServerSocket ss, String stateTok, String verifier, String redirect) throws Exception {
        while (true) {
            try (Socket s = ss.accept()) {
                s.setSoTimeout(15_000);
                String line = readLine(s.getInputStream());
                if (line == null || !line.startsWith("GET ")) continue;
                String path = line.split(" ")[1];
                if (!path.startsWith("/?")) { respond(s, 404, "Not found"); continue; } // e.g. /favicon.ico
                String code = null, st = null, error = null;
                for (String kv : path.substring(2).split("&")) {
                    int i = kv.indexOf('=');
                    if (i < 0) continue;
                    String k = kv.substring(0, i), val = URLDecoder.decode(kv.substring(i + 1), "UTF-8");
                    if (k.equals("code")) code = val; else if (k.equals("state")) st = val; else if (k.equals("error")) error = val;
                }
                if (!stateTok.equals(st)) { respond(s, 400, page("Link expired", "Go back to Islet and try again.")); continue; }
                if (error != null || code == null) { respond(s, 200, page("Sign-in cancelled", "You can return to Islet.")); bringToFront(); return app.getString(R.string.signin_cancelled); }
                respond(s, 200, page("Signed in", "You can return to Islet."));
                bringToFront();
                exchange(code, verifier, redirect);
                return null;
            }
        }
    }

    private void exchange(String code, String verifier, String redirect) throws Exception {
        String body = "client_id=" + enc(clientId) + "&client_secret=" + enc(clientSecret) + "&code=" + enc(code)
                + "&code_verifier=" + enc(verifier) + "&redirect_uri=" + enc(redirect) + "&grant_type=authorization_code";
        JSONObject r = new JSONObject(raw("POST", "https://oauth2.googleapis.com/token", body.getBytes(StandardCharsets.UTF_8),
                "application/x-www-form-urlencoded", null));
        String refresh = r.optString("refresh_token", null);
        if (refresh == null) throw new IOException("Google did not return a refresh token");
        access = r.getString("access_token");
        accessExp = System.currentTimeMillis() + r.optLong("expires_in", 3600) * 1000 - 60_000;
        String email = "";
        try {
            String[] p = r.optString("id_token").split("\\.");
            email = new JSONObject(new String(Base64.decode(p[1], Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP), StandardCharsets.UTF_8)).optString("email");
        } catch (Exception ignored) {}
        prefs.edit().putString("refresh", encrypt(refresh)).putString("email", email).remove("md5").remove("fileId").remove("written")
                .remove("devices").putLong("lastOk", 0).apply();
        lastOk = 0;
        failures = 0;
        state = State.OK;
        scheduleJob(app);
        request(0);
    }

    private void bringToFront() {
        try {
            app.startActivity(new Intent(app, MainActivity.class).putExtra("section", MainActivity.SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } catch (Exception ignored) {} // background start refused: the page's "Open Islet" link does it
    }

    private static String page(String title, String text) {
        return "<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<title>Islet</title></head><body style='margin:0;background:#000;color:#fff;font-family:sans-serif;display:flex;"
                + "align-items:center;justify-content:center;height:100vh;text-align:center'><div><div style='display:inline-block;"
                + "background:#0B0B0C;border-radius:999px;padding:14px 28px;font-weight:700;font-size:22px'>" + title + "</div>"
                + "<p style='color:#8E8E93;font-size:17px'>" + text + "</p><a href='intent://signin#Intent;scheme=islet;package=com.islet.app;end'"
                + " style='display:inline-block;background:#0A84FF;color:#fff;text-decoration:none;border-radius:999px;padding:12px 24px;"
                + "font-weight:600'>Open Islet</a></div></body></html>";
    }

    private static void respond(Socket s, int code, String html) throws IOException {
        byte[] b = html.getBytes(StandardCharsets.UTF_8);
        OutputStream o = s.getOutputStream();
        o.write(("HTTP/1.1 " + code + " OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + b.length
                + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        o.write(b);
        o.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        for (int c; (c = in.read()) != -1 && c != '\n'; ) if (c != '\r') b.append((char) c);
        return b.length() == 0 ? null : b.toString();
    }

    /** Deletes the tokens only, never data. */
    public void signOut() {
        prefs.edit().remove("refresh").remove("email").remove("md5").remove("fileId").remove("written").remove("devices").putLong("lastOk", 0).apply();
        access = null;
        lastOk = 0;
        state = configured() ? State.OFF : State.UNCONFIGURED;
        app.getSystemService(JobScheduler.class).cancel(42);
        notifyListeners();
    }

    // ---------------- HTTP ----------------

    static final class HttpError extends IOException {
        final int code;
        HttpError(int code, String msg) { super(msg); this.code = code; }
    }

    private synchronized String token() throws Exception {
        if (access != null && System.currentTimeMillis() < accessExp) return access;
        String enc = prefs.getString("refresh", null);
        if (enc == null) throw new HttpError(401, "signed out");
        String body = "client_id=" + enc(clientId) + "&client_secret=" + enc(clientSecret) + "&refresh_token=" + enc(decrypt(enc))
                + "&grant_type=refresh_token";
        JSONObject r = new JSONObject(raw("POST", "https://oauth2.googleapis.com/token", body.getBytes(StandardCharsets.UTF_8),
                "application/x-www-form-urlencoded", null));
        access = r.getString("access_token");
        accessExp = System.currentTimeMillis() + r.optLong("expires_in", 3600) * 1000 - 60_000;
        return access;
    }

    private String http(String method, String url, byte[] body, String type) throws Exception {
        return new String(httpBytes(method, url, body, type), StandardCharsets.UTF_8);
    }

    /** Authorized Drive call; one retry with a fresh access token on 401. */
    private byte[] httpBytes(String method, String url, byte[] body, String type) throws Exception {
        try { return rawBytes(method, url, body, type, token()); }
        catch (HttpError e) {
            if (e.code != 401) throw e;
            access = null;
            return rawBytes(method, url, body, type, token());
        }
    }

    static String raw(String method, String url, byte[] body, String type, String bearer) throws IOException {
        return new String(rawBytes(method, url, body, type, bearer), StandardCharsets.UTF_8);
    }

    static byte[] rawBytes(String method, String url, byte[] body, String type, String bearer) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            boolean patch = method.equals("PATCH");
            c.setRequestMethod(patch ? "POST" : method);
            if (patch) c.setRequestProperty("X-HTTP-Method-Override", "PATCH"); // HttpURLConnection has no PATCH
            c.setConnectTimeout(TIMEOUT);
            c.setReadTimeout(TIMEOUT);
            if (bearer != null) c.setRequestProperty("Authorization", "Bearer " + bearer);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", type);
                c.setFixedLengthStreamingMode(body.length);
                try (OutputStream o = c.getOutputStream()) { o.write(body); }
            }
            int code = c.getResponseCode();
            byte[] r = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
            if (code >= 400) throw new HttpError(code, new String(r, StandardCharsets.UTF_8));
            return r;
        } finally {
            c.disconnect();
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        if (in == null) return new byte[0];
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) b.write(buf, 0, n);
        in.close();
        return b.toByteArray();
    }

    static byte[] gzip(byte[] b) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        try (GZIPOutputStream z = new GZIPOutputStream(o)) { z.write(b); }
        return o.toByteArray();
    }

    static byte[] gunzip(byte[] b) throws IOException { return readAll(new GZIPInputStream(new ByteArrayInputStream(b))); }

    static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8").replace("+", "%20"); } catch (Exception e) { throw new RuntimeException(e); }
    }

    static String b64url(byte[] b) { return Base64.encodeToString(b, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP); }

    // ---------------- refresh token at rest: Android Keystore AES/GCM ----------------

    private static final String ALIAS = "islet_token_key";

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(ALIAS)) return (SecretKey) ks.getKey(ALIAS, null);
        KeyGenerator g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());
        return g.generateKey();
    }

    private static String encrypt(String plain) throws Exception {
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, key());
        byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(c.getIV(), Base64.NO_WRAP) + ":" + Base64.encodeToString(ct, Base64.NO_WRAP);
    }

    private static String decrypt(String s) throws Exception {
        String[] p = s.split(":", 2);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, Base64.decode(p[0], Base64.NO_WRAP)));
        return new String(c.doFinal(Base64.decode(p[1], Base64.NO_WRAP)), StandardCharsets.UTF_8);
    }
}
