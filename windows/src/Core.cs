using System;
using System.Collections;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Media;
using System.Runtime.InteropServices;
using System.Text;
using System.Web.Script.Serialization;
using System.Windows.Threading;

namespace Islet
{
    static class AppInfo
    {
        public const string Name = "Islet"; // product name: data folder, mutex, tray, autostart key all derive from this
        // ISLET_DATA (optional) moves all app data to another folder: portable use, demos, tests. Unset = %APPDATA%\Islet.
        static readonly string Override = Environment.GetEnvironmentVariable("ISLET_DATA");
        public static readonly string DataDir = !string.IsNullOrEmpty(Override) ? Override : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), Name);
        public static readonly string CacheDir = !string.IsNullOrEmpty(Override) ? Path.Combine(Override, "cache") : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), Name);
    }

    // data.json: one shared in-memory document, unknown fields preserved, soft delete, debounced atomic save.
    static class Store
    {
        public static Dictionary<string, object> Root;
        public static event Action Changed;
        public static readonly JavaScriptSerializer Json = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };
        public static readonly string[] Kinds = { "notes", "tasks", "reminders", "days" };
        static DispatcherTimer saveTimer;
        static bool dirty;
        public static string DataPath { get { return Path.Combine(AppInfo.DataDir, "data.json"); } }

        public static void Load()
        {
            Directory.CreateDirectory(AppInfo.DataDir);
            Root = null;
            if (File.Exists(DataPath))
            {
                try { Root = Json.DeserializeObject(File.ReadAllText(DataPath, Encoding.UTF8)) as Dictionary<string, object>; }
                catch (Exception)
                {
                    // never overwrite a file we could not read: keep a copy next to it
                    File.Copy(DataPath, DataPath + ".unreadable-" + Cal.NowMs(), true);
                }
            }
            if (Root == null) Root = new Dictionary<string, object>();
            if (!Root.ContainsKey("version")) Root["version"] = 1;
            foreach (var k in Kinds)
            {
                object v;
                Root.TryGetValue(k, out v);
                var list = new List<object>();
                var arr = v as IEnumerable;
                if (arr != null && !(v is string)) foreach (var o in arr) list.Add(o);
                Root[k] = list;
            }
            saveTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(500) };
            saveTimer.Tick += delegate { saveTimer.Stop(); Save(); };
        }

        public static IEnumerable<Dictionary<string, object>> All(string kind)
        {
            foreach (var o in (List<object>)Root[kind])
            {
                var d = o as Dictionary<string, object>;
                if (d != null && !B(d, "deleted")) yield return d;
            }
        }

        // Every local edit goes through Add/Set: this is where the CRDT metadata (_m, docs/SYNC-DRIVE.md) is stamped.
        public static Dictionary<string, object> Add(string kind, Dictionary<string, object> d)
        {
            long ts = Hlc.Next();
            d["id"] = Guid.NewGuid().ToString();
            d["created"] = ts;
            d["updated"] = ts;
            d["deleted"] = false;
            var m = new Dictionary<string, object>();
            foreach (var k in d.Keys)
                if (!k.StartsWith("_") && !Crdt.Reserved.Contains(k)) m[k] = new object[] { ts, Hlc.Device, Crdt.IsText(k) ? Crdt.H(null) : "" };
            d["_m"] = m;
            ((List<object>)Root[kind]).Add(d);
            Edit();
            return d;
        }

        public static void Set(Dictionary<string, object> d, string key, object value)
        {
            var m = Get(d, "_m") as Dictionary<string, object>;
            if (m == null)
            {
                // legacy v1 record: freeze every field at [updated, "", ""] (what any device assumes) before this edit
                m = new Dictionary<string, object>();
                var kind = KindOf(d);
                if (kind != null)
                    foreach (var f in Crdt.ScalarsOf(kind))
                        if (d.ContainsKey(f)) m[f] = new object[] { Get(d, "updated") ?? 0, "", "" };
                d["_m"] = m;
            }
            object old = Get(d, key);
            long ts = Hlc.Next();
            string bas = "";
            if (Crdt.IsText(key))
            {
                // base = hash of the last value other devices may have seen: keystrokes not yet uploaded keep the old base
                var prev = Get(m, key) as IList;
                bool unpublished = prev != null && prev.Count > 2 && Convert.ToString(prev[1]) == Hlc.Device && Crdt.Num(prev[0]) > Sync.PublishedTs;
                bas = unpublished ? Convert.ToString(prev[2]) : Crdt.H(old as string);
            }
            d[key] = value;
            m[key] = new object[] { ts, Hlc.Device, bas };
            d["updated"] = Math.Max(L(d, "updated"), ts);
            Edit();
        }

        static string KindOf(Dictionary<string, object> d)
        {
            foreach (var k in Kinds)
                foreach (var o in (List<object>)Root[k]) if (ReferenceEquals(o, d)) return k;
            return null;
        }

        public static event Action Edited; // local user edits only (sync uploads these)
        static void Edit() { Notify(); var h = Edited; if (h != null) h(); }

        public static IEnumerable<KeyValuePair<string, Dictionary<string, object>>> Everything()
        {
            foreach (var k in Kinds)
                foreach (var o in (List<object>)Root[k])
                {
                    var d = o as Dictionary<string, object>;
                    if (d != null) yield return new KeyValuePair<string, Dictionary<string, object>>(k, d);
                }
        }

        public static void Delete(Dictionary<string, object> d) { Set(d, "deleted", true); }

        public static object Get(Dictionary<string, object> d, string k) { object v; return d.TryGetValue(k, out v) ? v : null; }
        public static string S(Dictionary<string, object> d, string k) { var v = Get(d, k); return v == null ? "" : Convert.ToString(v, CultureInfo.InvariantCulture); }
        public static bool B(Dictionary<string, object> d, string k) { var v = Get(d, k); return v is bool && (bool)v; }
        public static long L(Dictionary<string, object> d, string k)
        {
            var v = Get(d, k);
            try { return v == null ? 0 : Convert.ToInt64(v, CultureInfo.InvariantCulture); } catch (Exception) { return 0; }
        }
        public static double D(Dictionary<string, object> d, string k, double fallback)
        {
            var v = Get(d, k);
            try { return v == null ? fallback : Convert.ToDouble(v, CultureInfo.InvariantCulture); } catch (Exception) { return fallback; }
        }
        public static bool HasStrokes(Dictionary<string, object> d) { var c = Get(d, "strokes") as ICollection; return c != null && c.Count > 0; }

        public static void Notify()
        {
            dirty = true;
            saveTimer.Stop();
            saveTimer.Start();
            Refresh();
        }

        // Re-render every widget without touching data (e.g. calendar system changed).
        public static void Refresh() { var h = Changed; if (h != null) h(); }

        public static void Save()
        {
            try
            {
                WriteAtomic(DataPath, Json.Serialize(Root));
                dirty = false;
            }
            catch (Exception ex) { App.Log(ex); saveTimer.Start(); } // retry; data stays in memory
        }

        public static void Flush() { if (dirty) { saveTimer.Stop(); Save(); } }

        public static void WriteAtomic(string path, string text)
        {
            string tmp = path + ".tmp";
            File.WriteAllText(tmp, text, new UTF8Encoding(false));
            if (File.Exists(path)) File.Replace(tmp, path, null);
            else File.Move(tmp, path);
        }

        public static string Norm(string s) { return (s ?? "").Replace('ي', 'ی').Replace('ك', 'ک').ToLowerInvariant(); }
    }

    // settings.json: app-wide preferences.
    static class Settings
    {
        public static bool TimerPill = true;   // running timers collapse into a floating pill
        public static bool AutostartDone;      // the first-run autostart was set up once (the user may turn it off later)
        static string PathName { get { return Path.Combine(AppInfo.DataDir, "settings.json"); } }

        public static void Load()
        {
            try
            {
                if (!File.Exists(PathName)) return;
                var d = Store.Json.DeserializeObject(File.ReadAllText(PathName, Encoding.UTF8)) as Dictionary<string, object>;
                if (d == null) return;
                Cal.Persian = Store.S(d, "calendar") == "persian";
                Cal.WeekStartSetting = (int)Store.L(d, "weekStart") - 1; // stored +1 so missing/0 = automatic
                TimerPill = !d.ContainsKey("timerPill") || Store.B(d, "timerPill");
                AutostartDone = Store.B(d, "autostartDone");
            }
            catch (Exception ex) { App.Log(ex); }
        }

        public static void Save()
        {
            var d = new Dictionary<string, object> { { "calendar", Cal.Persian ? "persian" : "gregorian" }, { "weekStart", Cal.WeekStartSetting + 1 },
                { "timerPill", TimerPill }, { "autostartDone", AutostartDone } };
            try { Store.WriteAtomic(PathName, Store.Json.Serialize(d)); } catch (Exception ex) { App.Log(ex); }
        }

        public static void SetCalendar(bool persian) { Cal.Persian = persian; Save(); Store.Refresh(); }
        public static void SetWeekStart(int dow) { Cal.WeekStartSetting = dow; Save(); Store.Refresh(); }
    }

    // Generated tones, so no audio files ship with the exe.
    static class Sound
    {
        static SoundPlayer loop;

        static MemoryStream Wav(double[] notes, double beep, double gap, double tail)
        {
            const int rate = 22050;
            var s = new List<short>();
            foreach (var f in notes)
            {
                int n = (int)(beep * rate);
                for (int i = 0; i < n; i++)
                {
                    double t = (double)i / rate;
                    double env = Math.Min(1.0, i / (0.008 * rate)) * Math.Exp(-4.0 * t / beep);
                    double v = Math.Sin(2 * Math.PI * f * t) * 0.7 + Math.Sin(4 * Math.PI * f * t) * 0.12;
                    s.Add((short)(v * env * 0.55 * short.MaxValue));
                }
                for (int i = 0; i < (int)(gap * rate); i++) s.Add(0);
            }
            for (int i = 0; i < (int)(tail * rate); i++) s.Add(0);
            var ms = new MemoryStream();
            var w = new BinaryWriter(ms);
            w.Write(Encoding.ASCII.GetBytes("RIFF")); w.Write(36 + s.Count * 2); w.Write(Encoding.ASCII.GetBytes("WAVEfmt "));
            w.Write(16); w.Write((short)1); w.Write((short)1); w.Write(rate); w.Write(rate * 2); w.Write((short)2); w.Write((short)16);
            w.Write(Encoding.ASCII.GetBytes("data")); w.Write(s.Count * 2);
            foreach (var x in s) w.Write(x);
            ms.Position = 0;
            return ms;
        }

        public static void Chime()
        {
            try { new SoundPlayer(Wav(new[] { 1319.0, 988, 1319, 988, 1319, 1568 }, 0.2, 0.05, 0.1)).Play(); } catch (Exception ex) { App.Log(ex); }
        }

        public static void StartAlarm()
        {
            if (loop != null) return;
            try { loop = new SoundPlayer(Wav(new[] { 988.0, 1319, 988, 1319 }, 0.16, 0.05, 0.9)); loop.PlayLooping(); } catch (Exception ex) { App.Log(ex); }
        }

        public static void StopAlarm() { if (loop != null) { loop.Stop(); loop.Dispose(); loop = null; } }
    }

    // Fire-and-forget notification to the user's Dynamic Island app (127.0.0.1:47890). Silent when it isn't running.
    static class Island
    {
        public static void Notify(string title, string body)
        {
            var b = Encoding.UTF8.GetBytes(Store.Json.Serialize(new Dictionary<string, object> { { "app", AppInfo.Name }, { "title", title }, { "body", body } }));
            System.Threading.ThreadPool.QueueUserWorkItem(delegate
            {
                try
                {
                    var req = (System.Net.HttpWebRequest)System.Net.WebRequest.Create("http://127.0.0.1:47890/notify");
                    req.Method = "POST"; req.Timeout = 1000; req.ReadWriteTimeout = 1000; req.Proxy = null;
                    req.ContentType = "application/json; charset=utf-8"; req.ContentLength = b.Length;
                    using (var s = req.GetRequestStream()) s.Write(b, 0, b.Length);
                    using (req.GetResponse()) { }
                }
                catch (Exception) { }
            });
        }
    }

    static class Native
    {
        public static readonly IntPtr HWND_TOP = IntPtr.Zero, HWND_BOTTOM = new IntPtr(1), HWND_TOPMOST = new IntPtr(-1), HWND_NOTOPMOST = new IntPtr(-2);
        public const uint SWP_NOSIZE = 0x1, SWP_NOMOVE = 0x2, SWP_NOZORDER = 0x4, SWP_NOACTIVATE = 0x10, SWP_SHOWWINDOW = 0x40;
        public const int GWL_EXSTYLE = -20, WS_EX_TOOLWINDOW = 0x80, WS_EX_APPWINDOW = 0x40000, WS_EX_NOACTIVATE = 0x08000000;
        public const int WM_WINDOWPOSCHANGING = 0x46, WM_NCHITTEST = 0x84;
        public const uint EVENT_SYSTEM_FOREGROUND = 3, WINEVENT_OUTOFCONTEXT = 0;

        [StructLayout(LayoutKind.Sequential)]
        public struct WINDOWPOS { public IntPtr hwnd, hwndInsertAfter; public int x, y, cx, cy; public uint flags; }

        public delegate void WinEventProc(IntPtr hook, uint ev, IntPtr hwnd, int obj, int child, uint thread, uint time);

        [DllImport("user32.dll")] public static extern bool SetWindowPos(IntPtr h, IntPtr after, int x, int y, int cx, int cy, uint flags);
        [DllImport("user32.dll")] public static extern int GetWindowLong(IntPtr h, int i);
        [DllImport("user32.dll")] public static extern int SetWindowLong(IntPtr h, int i, int v);
        [DllImport("user32.dll")] public static extern IntPtr SetWinEventHook(uint min, uint max, IntPtr mod, WinEventProc proc, uint pid, uint tid, uint flags);
        [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern int GetClassName(IntPtr h, StringBuilder sb, int max);
        [DllImport("user32.dll")] public static extern uint GetWindowThreadProcessId(IntPtr h, out uint pid);
        [DllImport("user32.dll", CharSet = CharSet.Unicode)] public static extern uint RegisterWindowMessage(string s);
        [DllImport("kernel32.dll")] public static extern bool AttachConsole(int pid);
        [DllImport("user32.dll")] public static extern bool RegisterHotKey(IntPtr h, int id, uint mods, uint vk);
        [DllImport("user32.dll")] public static extern bool UnregisterHotKey(IntPtr h, int id);
        [DllImport("kernel32.dll")] public static extern IntPtr GetCurrentProcess();
        [DllImport("psapi.dll")] public static extern bool EmptyWorkingSet(IntPtr p);

        public static string ClassOf(IntPtr h) { var sb = new StringBuilder(64); GetClassName(h, sb, 64); return sb.ToString(); }
    }
}
