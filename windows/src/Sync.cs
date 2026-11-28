// Sync v2 over the user's own Google Drive appDataFolder: docs/SYNC-DRIVE.md.
// All HTTP runs on worker threads; Store is only touched on the UI thread.
using System;
using System.Collections;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Windows.Threading;
using Item = System.Collections.Generic.Dictionary<string, object>;

namespace Islet
{
    class ApiError : Exception
    {
        public readonly int Code;
        public ApiError(int code, string msg) : base(msg) { Code = code; }
    }

    class AuthLost : Exception { public AuthLost(string m) : base(m) { } }

    // Hybrid logical clock + this device's id (stamped into every _m entry).
    static class Hlc
    {
        public static string Device = "";
        static long last;
        public static long LastTs { get { return Interlocked.Read(ref last); } }
        public static long Next() { long t = Math.Max(Cal.NowMs(), LastTs + 1); Interlocked.Exchange(ref last, t); return t; }
        public static void Observe(long ts) { if (ts > LastTs) Interlocked.Exchange(ref last, ts); }
    }

    // The record join. Must match sync/merge_ref.py exactly (checked by `Islet.exe --synctest sync\vectors.json`).
    static class Crdt
    {
        public static readonly string[] Kinds = { "notes", "tasks", "reminders", "days" };
        static readonly Dictionary<string, string[]> Scalars = new Dictionary<string, string[]> {
            { "notes", new[] { "title", "text", "pinned", "deleted" } }, { "tasks", new[] { "title", "done", "due", "deleted" } },
            { "reminders", new[] { "title", "at", "done", "deleted" } }, { "days", new[] { "date", "text", "deleted" } } };
        static readonly Dictionary<string, string[]> TextFields = new Dictionary<string, string[]> {
            { "notes", new[] { "title", "text" } }, { "days", new[] { "text" } } };
        public static readonly HashSet<string> Reserved = new HashSet<string> { "id", "created", "updated", "strokes", "erased", "_m" };
        public static readonly HashSet<string> LocalOnly = new HashSet<string> { "_dirty", "_rev", "_seq" }; // v1 server-sync leftovers
        const string Suffix = " (conflict copy)";

        public static string[] ScalarsOf(string kind) { string[] s; return Scalars.TryGetValue(kind, out s) ? s : new string[0]; }
        public static bool IsText(string f) { return f == "title" || f == "text"; }

        public static string Sha1Hex(string s)
        {
            using (var sha = SHA1.Create())
            {
                var sb = new StringBuilder();
                foreach (var x in sha.ComputeHash(Encoding.UTF8.GetBytes(s ?? ""))) sb.Append(x.ToString("x2"));
                return sb.ToString();
            }
        }
        public static string H(string s) { return Sha1Hex(s ?? "").Substring(0, 16); }

        public static decimal Num(object v)
        {
            if (v == null || v is bool || v is string) return 0;
            try { return Convert.ToDecimal(v, CultureInfo.InvariantCulture); } catch (Exception) { return 0; }
        }

        static object G(Item d, string k) { object v; return d != null && d.TryGetValue(k, out v) ? v : null; }

        static object[] Meta(Item rec, string f)
        {
            var l = G(G(rec, "_m") as Item, f) as IList;
            if (l != null && l.Count > 0) { var r = new object[l.Count]; l.CopyTo(r, 0); return r; }
            return new object[] { rec.ContainsKey("updated") ? rec["updated"] : 0, "", "" };
        }

        static string At(object[] m, int i) { return m.Length > i ? Convert.ToString(m[i], CultureInfo.InvariantCulture) : ""; }

        static int CmpTsDev(object[] x, object[] y)
        {
            int c = Num(x[0]).CompareTo(Num(y[0]));
            return c != 0 ? c : string.CompareOrdinal(At(x, 1), At(y, 1));
        }

        static IEnumerable<object> Items(object v)
        {
            var e = v as IEnumerable;
            if (e == null || v is string) yield break;
            foreach (var o in e) yield return o;
        }

        static string PyStr(object v)
        {
            if (v == null) return "None";
            if (v is bool) return (bool)v ? "True" : "False";
            return Convert.ToString(v, CultureInfo.InvariantCulture);
        }

        public static Item JoinRecord(string kind, Item a, Item b, List<Item> copies)
        {
            var outp = new Item();
            var m = new Item();
            var fields = new SortedSet<string>(ScalarsOf(kind), StringComparer.Ordinal);
            foreach (var r in new[] { a, b }) { var rm = G(r, "_m") as Item; if (rm != null) foreach (var k in rm.Keys) fields.Add(k); }
            var losers = new Dictionary<string, object[]>();
            foreach (var f in fields)
            {
                bool ina = a.ContainsKey(f), inb = b.ContainsKey(f);
                if (!ina && !inb) continue;
                bool aWins;
                if (ina && inb)
                {
                    var ma = Meta(a, f);
                    var mb = Meta(b, f);
                    int c = CmpTsDev(ma, mb);
                    if (c == 0) c = string.CompareOrdinal(Canon(a[f]), Canon(b[f])); // value is the final tie-break
                    aWins = c >= 0;
                    var lose = aWins ? b : a;
                    losers[f] = new object[] { lose[f], Meta(lose, f) };
                }
                else aWins = ina;
                var win = aWins ? a : b;
                outp[f] = win[f];
                m[f] = Meta(win, f);
            }
            // 2. concurrent text edits keep the loser as a conflict-copy note
            string[] tf;
            if (TextFields.TryGetValue(kind, out tf))
                foreach (var f in tf)
                {
                    object[] l;
                    if (!losers.TryGetValue(f, out l)) continue;
                    var lv = l[0] as string;
                    var lm = (object[])l[1];
                    if (string.IsNullOrEmpty(lv) || (outp[f] as string) == lv || H(lv) == At((object[])m[f], 2)) continue;
                    var rid = G(a, "id") ?? G(b, "id");
                    object t, x;
                    if (kind == "days") { t = "Day " + (outp.ContainsKey("date") ? PyStr(outp["date"]) : "") + Suffix; x = lv; }
                    else if (f == "title") { t = lv + Suffix; x = outp.ContainsKey("text") ? outp["text"] : ""; }
                    else { t = Convert.ToString(outp.ContainsKey("title") ? outp["title"] : "") + Suffix; x = lv; }
                    copies.Add(Copy(kind, PyStr(rid), f, lv, lm[0], lm.Length > 1 ? lm[1] : "", t, x));
                }
            // 4. edit beats delete
            object dv;
            if (outp.TryGetValue("deleted", out dv) && dv is bool && (bool)dv)
            {
                object[] best = null;
                foreach (var kv in m) if (kv.Key != "deleted") { var e = (object[])kv.Value; if (best == null || CmpTsDev(e, best) > 0) best = e; }
                if (best != null && Num(best[0]) > Num(((object[])m["deleted"])[0]))
                {
                    outp["deleted"] = false;
                    m["deleted"] = new object[] { best[0], best.Length > 1 ? best[1] : "", "" };
                }
            }
            // 3. strokes / erased
            if (a.ContainsKey("strokes") || a.ContainsKey("erased") || b.ContainsKey("strokes") || b.ContainsKey("erased"))
            {
                var erased = new SortedSet<string>(StringComparer.Ordinal);
                foreach (var o in Items(G(a, "erased")).Concat(Items(G(b, "erased")))) erased.Add(Convert.ToString(o, CultureInfo.InvariantCulture));
                var strokes = new Dictionary<string, object>();
                foreach (var s in Items(G(a, "strokes")).Concat(Items(G(b, "strokes"))))
                {
                    var id = Convert.ToString(G(s as Item, "id"), CultureInfo.InvariantCulture);
                    object cur;
                    if (!strokes.TryGetValue(id, out cur) || string.CompareOrdinal(Canon(s), Canon(cur)) > 0) strokes[id] = s;
                }
                outp["strokes"] = strokes.Keys.Where(k => !erased.Contains(k)).OrderBy(k => k, StringComparer.Ordinal).Select(k => strokes[k]).ToList();
                outp["erased"] = erased.Cast<object>().ToList();
            }
            // 5. id, updated, created, unknown fields (winner by updated, then canonical value)
            outp["id"] = G(a, "id") ?? G(b, "id");
            object ua = G(a, "updated") ?? 0, ub = G(b, "updated") ?? 0;
            outp["updated"] = Num(ub) > Num(ua) ? ub : ua;
            if (a.ContainsKey("created") && b.ContainsKey("created")) outp["created"] = Num(b["created"]) < Num(a["created"]) ? b["created"] : a["created"];
            else if (a.ContainsKey("created")) outp["created"] = a["created"];
            else if (b.ContainsKey("created")) outp["created"] = b["created"];
            foreach (var f in a.Keys.Concat(b.Keys).Distinct().ToList())
            {
                if (Reserved.Contains(f) || fields.Contains(f)) continue;
                Item best = null;
                foreach (var r in new[] { a, b })
                {
                    if (!r.ContainsKey(f)) continue;
                    if (best == null) { best = r; continue; }
                    int c = Num(G(r, "updated")).CompareTo(Num(G(best, "updated")));
                    if (c == 0) c = string.CompareOrdinal(Canon(r[f]), Canon(best[f]));
                    if (c > 0) best = r;
                }
                outp[f] = best[f];
            }
            outp["_m"] = m;
            return outp;
        }

        static Item Copy(string kind, string rid, string field, string lv, object ts, object dev, object title, object text)
        {
            var m = new Item();
            foreach (var f in new[] { "title", "text", "pinned", "deleted" }) m[f] = new object[] { ts, dev, "" };
            return new Item {
                { "id", "cc-" + Sha1Hex(kind + ":" + rid + ":" + field + ":" + H(lv)).Substring(0, 24) },
                { "title", title }, { "text", text }, { "pinned", false }, { "strokes", new List<object>() }, { "erased", new List<object>() },
                { "deleted", false }, { "created", ts }, { "updated", ts }, { "_m", m } };
        }

        public static Item JoinState(Item a, Item b)
        {
            var res = new Dictionary<string, Dictionary<string, Item>>();
            var todo = new Queue<KeyValuePair<string, Item>>();
            foreach (var k in Kinds)
            {
                res[k] = new Dictionary<string, Item>();
                foreach (var o in Items(G(a, k))) { var r = o as Item; if (r != null) res[k][PyStr(G(r, "id"))] = r; }
            }
            foreach (var k in Kinds) foreach (var o in Items(G(b, k))) { var r = o as Item; if (r != null) todo.Enqueue(new KeyValuePair<string, Item>(k, r)); }
            while (todo.Count > 0)
            {
                var kv = todo.Dequeue();
                var id = PyStr(G(kv.Value, "id"));
                Item cur;
                if (!res[kv.Key].TryGetValue(id, out cur)) { res[kv.Key][id] = kv.Value; continue; }
                var cps = new List<Item>();
                res[kv.Key][id] = JoinRecord(kv.Key, cur, kv.Value, cps);
                foreach (var cp in cps) todo.Enqueue(new KeyValuePair<string, Item>("notes", cp));
            }
            var outp = new Item();
            foreach (var k in Kinds) outp[k] = res[k].OrderBy(p => p.Key, StringComparer.Ordinal).Select(p => (object)p.Value).ToList();
            return outp;
        }

        // Python json.dumps(sort_keys=True, separators=(",", ":"), ensure_ascii=False)
        public static string Canon(object v) { var sb = new StringBuilder(); Write(sb, v); return sb.ToString(); }

        static void Write(StringBuilder sb, object v)
        {
            if (v == null) { sb.Append("null"); return; }
            if (v is bool) { sb.Append((bool)v ? "true" : "false"); return; }
            var s = v as string;
            if (s != null)
            {
                sb.Append('"');
                foreach (char c in s)
                {
                    switch (c)
                    {
                        case '"': sb.Append("\\\""); break;
                        case '\\': sb.Append("\\\\"); break;
                        case '\n': sb.Append("\\n"); break;
                        case '\r': sb.Append("\\r"); break;
                        case '\t': sb.Append("\\t"); break;
                        case '\b': sb.Append("\\b"); break;
                        case '\f': sb.Append("\\f"); break;
                        default: if (c < 0x20) sb.Append("\\u").Append(((int)c).ToString("x4")); else sb.Append(c); break;
                    }
                }
                sb.Append('"');
                return;
            }
            var d = v as IDictionary<string, object>;
            if (d != null)
            {
                sb.Append('{');
                bool first = true;
                foreach (var k in d.Keys.OrderBy(x => x, StringComparer.Ordinal))
                {
                    if (!first) sb.Append(',');
                    first = false;
                    Write(sb, k);
                    sb.Append(':');
                    Write(sb, d[k]);
                }
                sb.Append('}');
                return;
            }
            if (v is decimal)
            {
                var t = ((decimal)v).ToString(CultureInfo.InvariantCulture);
                if (t.Contains(".")) { t = t.TrimEnd('0'); if (t.EndsWith(".")) t += "0"; }
                sb.Append(t);
                return;
            }
            if (v is double || v is float) { sb.Append(Convert.ToDouble(v).ToString("R", CultureInfo.InvariantCulture)); return; }
            if (v is IEnumerable)
            {
                sb.Append('[');
                bool first = true;
                foreach (var o in (IEnumerable)v) { if (!first) sb.Append(','); first = false; Write(sb, o); }
                sb.Append(']');
                return;
            }
            sb.Append(Convert.ToString(v, CultureInfo.InvariantCulture));
        }

        static string CanonState(Item s)
        {
            var o = new Item();
            foreach (var kv in s)
                o[kv.Key] = Kinds.Contains(kv.Key) ? (object)Items(kv.Value).OrderBy(r => PyStr(G(r as Item, "id")), StringComparer.Ordinal).ToList() : kv.Value;
            return Canon(o);
        }

        public static int SelfTest(string path, TextWriter w)
        {
            int pass = 0, fail = 0;
            try
            {
                var arr = Store.Json.DeserializeObject(File.ReadAllText(path, Encoding.UTF8)) as object[];
                foreach (Item v in arr)
                {
                    string got = CanonState(JoinState((Item)v["a"], (Item)v["b"])), want = CanonState((Item)v["expected"]);
                    if (got == want) { pass++; w.WriteLine("PASS  " + v["name"]); }
                    else { fail++; w.WriteLine("FAIL  " + v["name"]); w.WriteLine("  expected " + want); w.WriteLine("  got      " + got); }
                }
            }
            catch (Exception ex) { fail++; w.WriteLine("ERROR " + ex); }
            w.WriteLine(pass + " passed, " + fail + " failed");
            w.Flush();
            return fail == 0 ? 0 : 1;
        }
    }

    static class Sync
    {
        const string Scope = "https://www.googleapis.com/auth/drive.appdata openid email";
        const string DriveApi = "https://www.googleapis.com/drive/v3/files", UploadApi = "https://www.googleapis.com/upload/drive/v3/files";
        const int TimeoutMs = 30000; // the network here can take ~7 s to reach googleapis
        static string clientId, clientSecret;
        public static string Email = "", DeviceName = Environment.MachineName, ConsentUrl;
        static string refreshToken, accessToken, fileId = "", lastHash = "", problem;
        static DateTime accessExpires = DateTime.MinValue;
        static long publishedTs;
        static Item md5s = new Item(), names = new Item();
        static bool running, again, exiting, offline, signingIn, cancelSignIn;
        static int failures;
        static DateTime lastOk = DateTime.MinValue;
        static DispatcherTimer debounce, retry, periodic;
        static Dispatcher ui;
        static readonly object tokenLock = new object();
        public static event Action StatusChanged;
        public class Device { public string Name; public DateTime Modified; public bool Self; }
        public static readonly List<Device> Devices = new List<Device>();

        static string StatePath { get { return Path.Combine(AppInfo.DataDir, "drive.json"); } }
        static string TokenPath { get { return Path.Combine(AppInfo.DataDir, "google.bin"); } }
        static string OwnName { get { return "islet-" + Hlc.Device + ".json.gz"; } }

        // Folder mode (OneDrive / Syncthing / any synced folder): same one-file-per-device layout, plain file IO instead of Drive.
        public static string Folder = "";
        public static bool FolderMode { get { return Folder != ""; } }
        public static bool On { get { return FolderMode || SignedIn; } }
        class FolderMissing : Exception { }
        public static bool Configured { get { return clientId != null; } }
        public static bool SignedIn { get { return refreshToken != null; } }
        public static bool Busy { get { return running || signingIn; } }
        public static bool Offline { get { return offline || problem != null; } }
        public static bool SigningIn { get { return signingIn; } }
        public static DateTime LastOk { get { return lastOk; } }
        public static long PublishedTs { get { return Interlocked.Read(ref publishedTs); } } // max _m ts already uploaded

        public static string Status
        {
            get
            {
                if (!FolderMode)
                {
                    if (!Configured) return "Sync not configured";
                    if (signingIn) return "Waiting for Google sign-in…";
                    if (!SignedIn) return "Sign in with Google to sync";
                }
                if (running) return "Syncing…";
                if (problem != null) return problem;
                if (offline) return "Offline — changes saved";
                if (lastOk == DateTime.MinValue) return "Waiting to sync";
                return "Synced · " + Ago(lastOk);
            }
        }

        public static string Ago(DateTime t)
        {
            var mins = (int)(DateTime.Now - t).TotalMinutes;
            return mins < 1 ? "just now" : mins < 60 ? mins + " min ago" : mins < 48 * 60 ? (mins / 60) + " h ago" : t.ToString("d MMM", CultureInfo.InvariantCulture);
        }

        // Called right after Store.Load, before any edit can happen: device id + clock.
        public static void LoadState()
        {
            try
            {
                using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream("oauth-client.json"))
                    if (s != null)
                    {
                        var d = Store.Json.DeserializeObject(new StreamReader(s, Encoding.UTF8).ReadToEnd()) as Item;
                        var inst = d == null ? null : (Store.Get(d, "installed") as Item ?? Store.Get(d, "web") as Item);
                        if (inst != null && Store.S(inst, "client_id") != "") { clientId = Store.S(inst, "client_id"); clientSecret = Store.S(inst, "client_secret"); }
                    }
            }
            catch (Exception ex) { App.Log(ex); }
            try
            {
                if (File.Exists(StatePath))
                {
                    var d = Store.Json.DeserializeObject(File.ReadAllText(StatePath, Encoding.UTF8)) as Item;
                    if (d != null)
                    {
                        Hlc.Device = Store.S(d, "device");
                        Email = Store.S(d, "email"); fileId = Store.S(d, "fileId"); lastHash = Store.S(d, "lastHash");
                        if (Store.S(d, "name") != "") DeviceName = Store.S(d, "name");
                        Folder = Store.S(d, "folder");
                        Hlc.Observe(Store.L(d, "lastTs"));
                        publishedTs = Store.L(d, "publishedTs");
                        md5s = Store.Get(d, "md5") as Item ?? new Item();
                        names = Store.Get(d, "names") as Item ?? new Item();
                        long ok = Store.L(d, "lastOk");
                        if (ok > 0) lastOk = Cal.Local(ok);
                    }
                }
            }
            catch (Exception ex) { App.Log(ex); }
            if (Hlc.Device == "") { Hlc.Device = Guid.NewGuid().ToString(); SaveState(); }
            foreach (var kv in Store.Everything()) Hlc.Observe(MaxTs(kv.Value)); // survives a lost drive.json
            try
            {
                if (File.Exists(TokenPath))
                    refreshToken = Encoding.UTF8.GetString(ProtectedData.Unprotect(File.ReadAllBytes(TokenPath), null, DataProtectionScope.CurrentUser));
                if (refreshToken == "") refreshToken = null;
            }
            catch (Exception ex) { App.Log(ex); refreshToken = null; }
        }

        static long MaxTs(Item r)
        {
            long mx = Store.L(r, "updated");
            var m = Store.Get(r, "_m") as Item;
            if (m != null) foreach (var v in m.Values) { var l = v as IList; if (l != null && l.Count > 0) mx = Math.Max(mx, (long)Crdt.Num(l[0])); }
            return mx;
        }

        public static void Init()
        {
            ui = Dispatcher.CurrentDispatcher;
            ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
            ServicePointManager.Expect100Continue = false;
            ServicePointManager.DefaultConnectionLimit = 8;
            debounce = new DispatcherTimer { Interval = TimeSpan.FromSeconds(3) };
            debounce.Tick += delegate { debounce.Stop(); Run(); };
            retry = new DispatcherTimer();
            retry.Tick += delegate { retry.Stop(); Run(); };
            periodic = new DispatcherTimer { Interval = TimeSpan.FromSeconds(20) };
            periodic.Tick += delegate { if (failures == 0) Run(); else Changed(); };
            periodic.Start();
            Store.Edited += delegate { debounce.Stop(); debounce.Start(); };
            Microsoft.Win32.SystemEvents.PowerModeChanged += (s, e) => { if (e.Mode == Microsoft.Win32.PowerModes.Resume) Kick(); };
            System.Net.NetworkInformation.NetworkChange.NetworkAvailabilityChanged += (s, e) => { if (e.IsAvailable) Kick(); };
            Run();
        }

        public static void Kick() { if (ui != null) ui.BeginInvoke(new Action(() => { failures = 0; Run(); })); }
        public static void Stop() { exiting = true; cancelSignIn = true; SaveState(); }
        static void Changed() { var h = StatusChanged; if (h != null) h(); }

        static void SaveState()
        {
            var d = new Item { { "device", Hlc.Device }, { "name", DeviceName }, { "email", Email }, { "folder", Folder }, { "fileId", fileId }, { "lastHash", lastHash },
                { "lastTs", Hlc.LastTs }, { "publishedTs", PublishedTs }, { "md5", md5s }, { "names", names },
                { "lastOk", lastOk == DateTime.MinValue ? 0 : Cal.Ms(lastOk) } };
            try { Store.WriteAtomic(StatePath, Store.Json.Serialize(d)); } catch (Exception ex) { App.Log(ex); }
        }

        // ------------------------------------------------------------------ HTTP (worker threads only)
        static byte[] Http(string method, string url, string contentType, byte[] body, bool auth)
        {
            for (int attempt = 0; ; attempt++)
            {
                var req = (HttpWebRequest)WebRequest.Create(url);
                req.Method = method;
                req.Timeout = TimeoutMs;
                req.ReadWriteTimeout = TimeoutMs;
                req.UserAgent = AppInfo.Name + "/2.0 (Windows)";
                if (auth) req.Headers["Authorization"] = "Bearer " + AccessToken();
                if (body != null)
                {
                    req.ContentType = contentType;
                    req.ContentLength = body.Length;
                    using (var s = req.GetRequestStream()) s.Write(body, 0, body.Length);
                }
                else if (method != "GET") req.ContentLength = 0;
                try
                {
                    using (var resp = (HttpWebResponse)req.GetResponse())
                    using (var ms = new MemoryStream()) { resp.GetResponseStream().CopyTo(ms); return ms.ToArray(); }
                }
                catch (WebException ex)
                {
                    var resp = ex.Response as HttpWebResponse;
                    if (resp == null) throw;
                    string text = "";
                    try { using (var r = new StreamReader(resp.GetResponseStream(), Encoding.UTF8)) text = r.ReadToEnd(); } catch (Exception) { }
                    int code = (int)resp.StatusCode;
                    if (code == 401 && auth && attempt == 0) { lock (tokenLock) accessToken = null; continue; }
                    throw new ApiError(code, text);
                }
            }
        }

        static Item JsonOf(byte[] b) { return Store.Json.DeserializeObject(Encoding.UTF8.GetString(b)) as Item ?? new Item(); }

        static byte[] Form(params string[] kv)
        {
            var sb = new StringBuilder();
            for (int i = 0; i < kv.Length; i += 2) sb.Append(i == 0 ? "" : "&").Append(kv[i]).Append('=').Append(Uri.EscapeDataString(kv[i + 1]));
            return Encoding.ASCII.GetBytes(sb.ToString());
        }

        static string AccessToken()
        {
            lock (tokenLock)
            {
                if (accessToken != null && DateTime.UtcNow < accessExpires) return accessToken;
                var rt = refreshToken;
                if (rt == null) throw new AuthLost("signed out");
                Item d;
                try
                {
                    d = JsonOf(Http("POST", "https://oauth2.googleapis.com/token", "application/x-www-form-urlencoded",
                        Form("client_id", clientId, "client_secret", clientSecret, "refresh_token", rt, "grant_type", "refresh_token"), false));
                }
                catch (ApiError ex)
                {
                    if (ex.Code == 400 || ex.Code == 401) throw new AuthLost(ex.Message); // invalid_grant: revoked / expired
                    throw;
                }
                accessToken = Store.S(d, "access_token");
                accessExpires = DateTime.UtcNow.AddSeconds(Math.Max(60, Store.L(d, "expires_in") - 120));
                return accessToken;
            }
        }

        // Switches between folder mode ("" = back to Google) and starts clean, so nothing from the other backend is reused.
        public static void SetFolder(string path)
        {
            Folder = path ?? "";
            fileId = ""; lastHash = ""; md5s = new Item(); names = new Item();
            lastOk = DateTime.MinValue; offline = false; problem = null; failures = 0;
            Devices.Clear();
            SaveState();
            Changed();
            Run();
        }

        static List<Item> ListFiles()
        {
            if (FolderMode)
            {
                if (!Directory.Exists(Folder)) throw new FolderMissing();
                return Directory.GetFiles(Folder, "islet-*.json.gz").Select(p =>
                {
                    var fi = new FileInfo(p);
                    return new Item { { "name", fi.Name }, { "id", p }, { "md5Checksum", fi.LastWriteTimeUtc.Ticks + ":" + fi.Length },
                        { "modifiedTime", fi.LastWriteTimeUtc.ToString("o", CultureInfo.InvariantCulture) } };
                }).ToList();
            }
            var d =JsonOf(Http("GET", DriveApi + "?spaces=appDataFolder&pageSize=1000&fields=" + Uri.EscapeDataString("files(id,name,md5Checksum,modifiedTime)"), null, null, true));
            var list = new List<Item>();
            var arr = Store.Get(d, "files") as IEnumerable;
            if (arr != null) foreach (var o in arr) { var f = o as Item; if (f != null) list.Add(f); }
            return list;
        }

        static Item Download(string id)
        {
            var b = FolderMode ? File.ReadAllBytes(id) : Http("GET", DriveApi + "/" + Uri.EscapeDataString(id) + "?alt=media", null, null, true);
            if (b.Length > 2 && b[0] == 0x1f && b[1] == 0x8b)
                using (var gz = new GZipStream(new MemoryStream(b), CompressionMode.Decompress))
                using (var ms = new MemoryStream()) { gz.CopyTo(ms); b = ms.ToArray(); }
            return JsonOf(b);
        }

        static string Upload(string id, string json, string name)
        {
            byte[] gz;
            using (var ms = new MemoryStream())
            {
                using (var z = new GZipStream(ms, CompressionMode.Compress, true)) { var raw = Encoding.UTF8.GetBytes(json); z.Write(raw, 0, raw.Length); }
                gz = ms.ToArray();
            }
            if (FolderMode)
            {
                if (!Directory.Exists(Folder)) throw new FolderMissing();
                string path = Path.Combine(Folder, name), tmp = path + ".tmp"; // .tmp never matches islet-*.json.gz
                File.WriteAllBytes(tmp, gz);
                if (File.Exists(path)) File.Replace(tmp, path, null); else File.Move(tmp, path);
                return path;
            }
            if (id != "")
            {
                try { return Store.S(JsonOf(Http("PATCH", UploadApi + "/" + Uri.EscapeDataString(id) + "?uploadType=media&fields=id", "application/gzip", gz, true)), "id"); }
                catch (ApiError ex) { if (ex.Code != 404) throw; } // our file was removed: create it again
            }
            string boundary = "islet" + Guid.NewGuid().ToString("N");
            var meta = Store.Json.Serialize(new Item { { "name", name }, { "parents", new[] { "appDataFolder" } }, { "mimeType", "application/gzip" } });
            using (var ms = new MemoryStream())
            {
                var head = Encoding.UTF8.GetBytes("--" + boundary + "\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" + meta + "\r\n--" + boundary + "\r\nContent-Type: application/gzip\r\n\r\n");
                var tail = Encoding.ASCII.GetBytes("\r\n--" + boundary + "--\r\n");
                ms.Write(head, 0, head.Length); ms.Write(gz, 0, gz.Length); ms.Write(tail, 0, tail.Length);
                return Store.S(JsonOf(Http("POST", UploadApi + "?uploadType=multipart&fields=id", "multipart/related; boundary=" + boundary, ms.ToArray(), true)), "id");
            }
        }

        // ------------------------------------------------------------------ sign-in (OAuth installed app, PKCE S256, loopback)
        static string B64Url(byte[] b) { return Convert.ToBase64String(b).TrimEnd('=').Replace('+', '-').Replace('/', '_'); }
        static byte[] Rand(int n) { var b = new byte[n]; using (var r = RandomNumberGenerator.Create()) r.GetBytes(b); return b; }

        public static async Task SignIn()
        {
            if (!Configured || signingIn) return;
            signingIn = true; cancelSignIn = false;
            Changed();
            var listener = new TcpListener(IPAddress.Loopback, 0);
            try
            {
                string verifier = B64Url(Rand(32)), state = B64Url(Rand(16)), challenge;
                using (var sha = SHA256.Create()) challenge = B64Url(sha.ComputeHash(Encoding.ASCII.GetBytes(verifier)));
                listener.Start();
                string redirect = "http://127.0.0.1:" + ((IPEndPoint)listener.LocalEndpoint).Port;
                ConsentUrl = "https://accounts.google.com/o/oauth2/v2/auth?client_id=" + Uri.EscapeDataString(clientId) + "&redirect_uri=" + Uri.EscapeDataString(redirect) +
                    "&response_type=code&scope=" + Uri.EscapeDataString(Scope) + "&code_challenge=" + challenge + "&code_challenge_method=S256&access_type=offline&prompt=consent&state=" + state;
                try { Process.Start(ConsentUrl); } catch (Exception ex) { App.Log(ex); }
                string code = await Task.Run(() => WaitForCode(listener, state));
                var tok = await Task.Run(() => JsonOf(Http("POST", "https://oauth2.googleapis.com/token", "application/x-www-form-urlencoded",
                    Form("client_id", clientId, "client_secret", clientSecret, "code", code, "code_verifier", verifier, "redirect_uri", redirect, "grant_type", "authorization_code"), false)));
                if (Store.S(tok, "refresh_token") == "") throw new Exception("Google did not return a refresh token.");
                var email = EmailOf(Store.S(tok, "id_token"));
                if (email != Email) { fileId = ""; lastHash = ""; md5s = new Item(); names = new Item(); } // another account: start clean
                Email = email;
                SetRefreshToken(Store.S(tok, "refresh_token"));
                lock (tokenLock) { accessToken = Store.S(tok, "access_token"); accessExpires = DateTime.UtcNow.AddSeconds(Math.Max(60, Store.L(tok, "expires_in") - 120)); }
                problem = null; failures = 0;
                SaveState();
            }
            finally
            {
                try { listener.Stop(); } catch (Exception) { }
                signingIn = false;
                Changed();
            }
            Run();
        }

        public static void CancelSignIn() { cancelSignIn = true; }

        static string WaitForCode(TcpListener listener, string state)
        {
            var until = DateTime.UtcNow.AddMinutes(5);
            while (true)
            {
                if (cancelSignIn) throw new OperationCanceledException("Sign-in cancelled.");
                if (DateTime.UtcNow > until) throw new TimeoutException("Sign-in timed out.");
                if (!listener.Pending()) { Thread.Sleep(200); continue; }
                using (var c = listener.AcceptTcpClient())
                {
                    c.ReceiveTimeout = 5000;
                    var stream = c.GetStream();
                    string line = new StreamReader(stream, Encoding.ASCII).ReadLine() ?? ""; // GET /?code=...&state=... HTTP/1.1
                    var parts = line.Split(' ');
                    var q = new Dictionary<string, string>();
                    int qi = parts.Length > 1 ? parts[1].IndexOf('?') : -1;
                    if (qi >= 0)
                        foreach (var kv in parts[1].Substring(qi + 1).Split('&'))
                        {
                            int e = kv.IndexOf('=');
                            if (e > 0) q[kv.Substring(0, e)] = Uri.UnescapeDataString(kv.Substring(e + 1).Replace('+', ' '));
                        }
                    bool done = q.ContainsKey("code") || q.ContainsKey("error");
                    string msg = q.ContainsKey("code") ? "You're signed in. You can close this tab and return to Islet." : "Sign-in was not completed. You can close this tab.";
                    var html = Encoding.UTF8.GetBytes("<!doctype html><meta charset=utf-8><title>Islet</title><body style=\"background:#0B0B0C;color:#F5F5F7;font:16px Segoe UI,sans-serif;display:flex;align-items:center;justify-content:center;height:90vh\"><p>" + (done ? msg : "") + "</p>");
                    var head = Encoding.ASCII.GetBytes("HTTP/1.1 " + (done ? "200 OK" : "404 Not Found") + "\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + html.Length + "\r\nConnection: close\r\n\r\n");
                    try { stream.Write(head, 0, head.Length); stream.Write(html, 0, html.Length); stream.Flush(); } catch (Exception) { }
                    if (!done) continue; // favicon etc.
                    if (q.ContainsKey("error")) throw new OperationCanceledException("Google sign-in was cancelled.");
                    string st;
                    if (!q.TryGetValue("state", out st) || st != state) throw new Exception("Sign-in response did not match. Please try again.");
                    return q["code"];
                }
            }
        }

        static string EmailOf(string idToken)
        {
            try
            {
                var p = idToken.Split('.')[1].Replace('-', '+').Replace('_', '/');
                p += new string('=', (4 - p.Length % 4) % 4);
                return Store.S(Store.Json.DeserializeObject(Encoding.UTF8.GetString(Convert.FromBase64String(p))) as Item, "email");
            }
            catch (Exception) { return ""; }
        }

        static void SetRefreshToken(string t)
        {
            refreshToken = string.IsNullOrEmpty(t) ? null : t;
            try
            {
                if (refreshToken == null) { if (File.Exists(TokenPath)) File.Delete(TokenPath); }
                else File.WriteAllBytes(TokenPath, ProtectedData.Protect(Encoding.UTF8.GetBytes(refreshToken), null, DataProtectionScope.CurrentUser));
            }
            catch (Exception ex) { App.Log(ex); }
        }

        // Deletes the tokens only, never data.
        public static void SignOut()
        {
            SetRefreshToken(null);
            lock (tokenLock) accessToken = null;
            lastOk = DateTime.MinValue; offline = false; problem = null; failures = 0;
            Devices.Clear();
            SaveState();
            Changed();
        }

        // ------------------------------------------------------------------ sync cycle (UI thread, awaits workers)
        public static async void Run()
        {
            if (!(FolderMode || (Configured && SignedIn)) || exiting || signingIn) return;
            if (running) { again = true; return; }
            running = true;
            retry.Stop();
            Changed();
            try
            {
                do
                {
                    again = false;
                    var files = await Task.Run(() => ListFiles());
                    var devs = new List<Device>();
                    bool merged = false;
                    foreach (var f in files)
                    {
                        string name = Store.S(f, "name"), id = Store.S(f, "id"), md5 = Store.S(f, "md5Checksum");
                        if (!name.StartsWith("islet-") || !name.EndsWith(".json.gz")) continue;
                        DateTime mod;
                        DateTime.TryParse(Store.S(f, "modifiedTime"), CultureInfo.InvariantCulture, DateTimeStyles.AdjustToUniversal | DateTimeStyles.AssumeUniversal, out mod);
                        if (name == OwnName)
                        {
                            if (fileId == "") fileId = id;
                            devs.Add(new Device { Name = DeviceName, Modified = mod.ToLocalTime(), Self = true });
                            continue;
                        }
                        if (Store.S(md5s, name) != md5 || md5 == "")
                        {
                            Item doc;
                            try { doc = await Task.Run(() => Download(id)); }
                            catch (Exception ex)
                            {
                                if (!FolderMode) throw;
                                App.Log(ex); continue; // half-copied by the folder sync tool: md5 not stored, so it is read again next cycle
                            }
                            var st = Store.Get(doc, "state") as Item;
                            if (st != null) { MergeRemote(st); merged = true; }
                            names[name] = Store.S(doc, "name");
                            md5s[name] = md5;
                        }
                        var dn = Store.S(names, name);
                        devs.Add(new Device { Name = dn == "" ? "Device " + name.Substring(6, Math.Min(8, name.Length - 6)) : dn, Modified = mod.ToLocalTime() });
                    }
                    Devices.Clear();
                    Devices.AddRange(devs.OrderBy(d => d.Self ? 0 : 1).ThenByDescending(d => d.Modified));
                    if (merged) Store.Notify();

                    var state = new Item();
                    long maxTs = 0;
                    foreach (var k in Crdt.Kinds)
                        state[k] = ((List<object>)Store.Root[k]).OfType<Item>().Select(r =>
                        {
                            maxTs = Math.Max(maxTs, MaxTs(r));
                            var c = new Item();
                            foreach (var p in r) if (!Crdt.LocalOnly.Contains(p.Key)) c[p.Key] = p.Value;
                            return (object)c;
                        }).ToList();
                    string stateJson = Store.Json.Serialize(state), hash = Crdt.Sha1Hex(stateJson);
                    if (hash != lastHash || fileId == "")
                    {
                        string body = "{\"v\":2,\"device\":" + Store.Json.Serialize(Hlc.Device) + ",\"name\":" + Store.Json.Serialize(DeviceName) +
                            ",\"written\":" + Cal.NowMs() + ",\"state\":" + stateJson + "}";
                        string id = fileId, own = OwnName;
                        fileId = await Task.Run(() => Upload(id, body, own));
                        lastHash = hash;
                        Interlocked.Exchange(ref publishedTs, Math.Max(PublishedTs, maxTs));
                        if (!Devices.Any(d => d.Self)) Devices.Insert(0, new Device { Name = DeviceName, Modified = DateTime.Now, Self = true });
                    }
                    SaveState();
                } while (again);
                failures = 0; offline = false; problem = null;
                lastOk = DateTime.Now;
                SaveState();
            }
            catch (AuthLost ex) { App.Log(ex); SignOut(); }
            catch (FolderMissing) { problem = "Sync folder not found"; Fail(); }
            catch (ApiError ex)
            {
                App.Log(new Exception("Drive " + ex.Code + ": " + ex.Message));
                problem = ex.Code == 403 && (ex.Message.Contains("accessNotConfigured") || ex.Message.Contains("SERVICE_DISABLED")) ? "Drive API not enabled" :
                          ex.Code == 403 && ex.Message.Contains("insufficient") ? "Drive permission missing — sign in again" : null;
                Fail();
            }
            catch (Exception ex) { if (!(ex is WebException)) App.Log(ex); Fail(); }
            finally { running = false; Changed(); }
        }

        static void Fail()
        {
            offline = true;
            failures++;
            retry.Interval = TimeSpan.FromSeconds(Math.Min(300, 5 * Math.Pow(2, Math.Min(failures - 1, 6))));
            retry.Start();
        }

        // join_state(local, remote) applied in place, so widgets holding a record dictionary stay valid.
        static void MergeRemote(Item remote)
        {
            var index = new Dictionary<string, Dictionary<string, Item>>();
            var todo = new Queue<KeyValuePair<string, Item>>();
            foreach (var k in Crdt.Kinds)
            {
                index[k] = new Dictionary<string, Item>();
                foreach (var o in (List<object>)Store.Root[k]) { var r = o as Item; if (r != null) index[k][Store.S(r, "id")] = r; }
                var arr = Store.Get(remote, k) as IEnumerable;
                if (arr != null) foreach (var o in arr) { var r = o as Item; if (r != null && Store.S(r, "id") != "") todo.Enqueue(new KeyValuePair<string, Item>(k, r)); }
            }
            while (todo.Count > 0)
            {
                var kv = todo.Dequeue();
                var r = kv.Value;
                Hlc.Observe(MaxTs(r));
                var id = Store.S(r, "id");
                Item local;
                if (!index[kv.Key].TryGetValue(id, out local))
                {
                    var copy = new Item(r);
                    ((List<object>)Store.Root[kv.Key]).Add(copy);
                    index[kv.Key][id] = copy;
                    continue;
                }
                var mine = new Item();
                foreach (var p in local) if (!Crdt.LocalOnly.Contains(p.Key)) mine[p.Key] = p.Value;
                var cps = new List<Item>();
                var joined = Crdt.JoinRecord(kv.Key, mine, r, cps);
                foreach (var k in local.Keys.Where(k => !Crdt.LocalOnly.Contains(k)).ToList()) local.Remove(k);
                foreach (var p in joined) local[p.Key] = p.Value;
                foreach (var cp in cps) todo.Enqueue(new KeyValuePair<string, Item>("notes", cp));
            }
        }
    }
}
