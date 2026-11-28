using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Threading;
using System.Runtime;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Threading;
using Microsoft.Win32;
using SD = System.Drawing;
using WF = System.Windows.Forms;

namespace Islet
{
    static class App
    {
        static Application app;
        public static readonly List<Widget> Widgets = new List<Widget>();
        public static int TaskbarCreatedMsg;
        static WF.NotifyIcon tray;
        static bool exiting, hiddenAll;
        static DispatcherTimer layoutTimer, remTimer, trayTimer;
        static readonly Dictionary<string, AlarmWindow> alarms = new Dictionary<string, AlarmWindow>();
        static Native.WinEventProc fgProc; // keep the delegate alive for the hook
        static uint ourPid;
        public static readonly string[] Kinds = { "todo", "notes", "calendar", "reminders", "timer", "quick" };
        public static readonly string[] Names = { "To-Do", "Notes", "Calendar", "Reminders", "Timer", "Quick action" };
        // widgets switched OFF in the panel: only their layout is kept (no window, no memory), saved with hidden:true
        static readonly List<Dictionary<string, object>> parked = new List<Dictionary<string, object>>();
        static HwndSource hotkeys;
        static DispatcherTimer trimTimer;
        static string LayoutPath { get { return Path.Combine(AppInfo.DataDir, "widgets.json"); } }

        [STAThread]
        public static int Main(string[] args)
        {
            if (args.Length > 0 && args[0] == "--selftest")
            {
                Native.AttachConsole(-1);
                return CalendarEngine.SelfTest(Console.Out);
            }
            if (args.Length > 1 && args[0] == "--synctest")
            {
                Native.AttachConsole(-1);
                return Crdt.SelfTest(args[1], Console.Out);
            }
            AppContext.SetSwitch("Switch.System.Windows.DoNotScaleForDpiChanges", false);
            // RAM: small, mostly static layered windows draw fine in software; skips the per-process Direct3D device
            if (Environment.GetEnvironmentVariable("ISLET_GPU") != "1") System.Windows.Media.RenderOptions.ProcessRenderMode = System.Windows.Interop.RenderMode.SoftwareOnly;
            bool created;
            var mutex = new Mutex(true, "Local\\" + AppInfo.Name + ".SingleInstance", out created);
            var showEvt = new EventWaitHandle(false, EventResetMode.AutoReset, "Local\\" + AppInfo.Name + ".Show");
            if (!created) { showEvt.Set(); return 0; }

            Directory.CreateDirectory(AppInfo.DataDir);
            ourPid = (uint)Process.GetCurrentProcess().Id;
            app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
            app.DispatcherUnhandledException += (s, e) => { Log(e.Exception); e.Handled = true; };
            app.SessionEnding += delegate { Exit(); };
            Ui.InitFonts();
            Settings.Load();
            Store.Load();
            Sync.LoadState(); // device id + clock, before any edit
            TaskbarCreatedMsg = (int)Native.RegisterWindowMessage("TaskbarCreated");
            layoutTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(800) };
            layoutTimer.Tick += delegate { layoutTimer.Stop(); SaveLayout(); };
            // widgets first (fast start at logon), everything else once they are on screen
            LoadLayout();
            SetupTray();
            fgProc = OnForeground;
            Native.SetWinEventHook(Native.EVENT_SYSTEM_FOREGROUND, Native.EVENT_SYSTEM_FOREGROUND, IntPtr.Zero, fgProc, 0, 0, Native.WINEVENT_OUTOFCONTEXT);
            remTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(5) };
            remTimer.Tick += delegate { CheckReminders(); };
            remTimer.Start();
            Store.Changed += CloseFinishedAlarms;
            Sync.StatusChanged += UpdateTray;
            app.Dispatcher.BeginInvoke(new Action(() =>
            {
                CheckReminders();
                FirstRunAutostart();
                RegisterHotkey();
                Sync.Init();
            }), DispatcherPriority.ApplicationIdle);
            // RAM: hand back startup garbage and the working set once idle, then every few minutes
            trimTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(8) };
            trimTimer.Tick += delegate { trimTimer.Interval = TimeSpan.FromMinutes(3); Trim(); };
            trimTimer.Start();
            ThreadPool.RegisterWaitForSingleObject(showEvt, (st, to) => app.Dispatcher.BeginInvoke(new Action(ShowAll)), null, -1, false);
            app.Run();
            GC.KeepAlive(mutex);
            return 0;
        }

        public static void Log(Exception ex)
        {
            try
            {
                File.AppendAllText(Path.Combine(AppInfo.DataDir, "error.log"),
                    DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss", CultureInfo.InvariantCulture) + "  " + ex + Environment.NewLine);
            }
            catch (Exception) { }
        }

        static void Trim()
        {
            try
            {
                GCSettings.LargeObjectHeapCompactionMode = GCLargeObjectHeapCompactionMode.CompactOnce;
                GC.Collect();
                GC.WaitForPendingFinalizers();
                GC.Collect();
                Native.EmptyWorkingSet(Native.GetCurrentProcess());
            }
            catch (Exception ex) { Log(ex); }
        }

        // Ctrl+Alt+W opens the widget panel; silently skipped when another app owns the combination.
        static void RegisterHotkey()
        {
            try
            {
                hotkeys = new HwndSource(new HwndSourceParameters("IsletHotkeys") { ParentWindow = new IntPtr(-3), Width = 0, Height = 0, WindowStyle = 0 });
                hotkeys.AddHook((IntPtr h, int msg, IntPtr w, IntPtr l, ref bool handled) =>
                {
                    if (msg == 0x0312 && w.ToInt32() == 1) { handled = true; WidgetPanel.Toggle(); }
                    return IntPtr.Zero;
                });
                Native.RegisterHotKey(hotkeys.Handle, 1, 0x1 | 0x2 | 0x4000, 0x57); // MOD_ALT | MOD_CONTROL | MOD_NOREPEAT, 'W'
            }
            catch (Exception ex) { Log(ex); }
        }

        // ------------------------------------------------------------------ widgets
        static Widget Create(string kind)
        {
            Widget w;
            switch (kind)
            {
                case "todo": w = new TodoWidget(); break;
                case "notes": w = new NotesWidget(); break;
                case "calendar": w = new CalendarWidget(); break;
                case "reminders": w = new RemindersWidget(); break;
                case "timer": w = new TimerWidget(); break;
                case "quick": w = new QuickWidget(); break;
                default: return null;
            }
            Widgets.Add(w);
            w.Closed += delegate { if (!exiting) { Widgets.Remove(w); SaveLayoutSoon(); } };
            return w;
        }

        public static Widget Open(string kind)
        {
            if (!KindOn(kind)) SetKind(kind, true);
            var w = Widgets.First(x => x.Kind == kind);
            hiddenAll = false;
            w.Reveal();
            if (w.IsVisible) w.Activate();
            return w;
        }

        // ------------------------------------------------------------------ widget panel model
        public static bool KindOn(string kind) { return Widgets.Any(x => x.Kind == kind); }
        public static int Count(string kind) { return Widgets.Count(x => x.Kind == kind); }

        public static void SetKind(string kind, bool on)
        {
            if (on)
            {
                var mine = parked.Where(e => Store.S(e, "type") == kind).ToList();
                foreach (var e in mine) { parked.Remove(e); e.Remove("hidden"); CreateFrom(e); }
                if (mine.Count == 0 && !KindOn(kind)) AddWidget(kind);
            }
            else
                foreach (var w in Widgets.Where(x => x.Kind == kind).ToList())
                {
                    var d = w.Layout();
                    d["hidden"] = true;
                    parked.Add(d);
                    w.Close(); // the window and its visual tree go away; the layout stays
                }
            SaveLayoutSoon();
        }

        public static void SetTimerPill(bool on)
        {
            Settings.TimerPill = on;
            Settings.Save();
            foreach (var t in Widgets.OfType<TimerWidget>()) t.PillSettingChanged();
        }

        public static Widget AddWidget(string kind)
        {
            var w = Create(kind);
            var wa = SystemParameters.WorkArea;
            int n = Widgets.Count(x => x.Kind == kind) - 1;
            w.Left = wa.Left + (wa.Width - w.Width) / 2 + 24 * n;
            w.Top = wa.Top + (wa.Height - w.Height) / 2 + 24 * n;
            Clamp(w);
            w.Show();
            SaveLayoutSoon();
            return w;
        }

        public static void Clamp(Window w)
        {
            double k = SystemParameters.PrimaryScreenWidth / WF.Screen.PrimaryScreen.Bounds.Width; // DIP per pixel
            var r = new Rect(w.Left, w.Top, w.Width, w.Height);
            foreach (var s in WF.Screen.AllScreens)
            {
                var a = s.WorkingArea;
                var wa = new Rect(a.X * k, a.Y * k, a.Width * k, a.Height * k);
                var i = Rect.Intersect(r, wa);
                if (!i.IsEmpty && i.Width >= 80 && i.Height >= 60) return; // visible enough on some screen
            }
            var p = SystemParameters.WorkArea;
            w.Left = Math.Max(p.Left, Math.Min(w.Left, p.Right - w.Width));
            w.Top = Math.Max(p.Top, Math.Min(w.Top, p.Bottom - w.Height));
        }

        static void LoadLayout()
        {
            List<Dictionary<string, object>> entries = null;
            try
            {
                if (File.Exists(LayoutPath))
                {
                    var arr = Store.Json.DeserializeObject(File.ReadAllText(LayoutPath)) as object[];
                    if (arr != null) entries = arr.OfType<Dictionary<string, object>>().ToList();
                }
            }
            catch (Exception ex) { Log(ex); }
            if (entries == null) { FirstRun(); return; }
            foreach (var e in entries)
            {
                if (Store.B(e, "hidden")) { if (Kinds.Contains(Store.S(e, "type"))) parked.Add(e); continue; }
                CreateFrom(e);
            }
        }

        static void CreateFrom(Dictionary<string, object> e)
        {
            var w = Create(Store.S(e, "type"));
            if (w == null) return;
            w.Width = Math.Max(w.MinWidth, Store.D(e, "width", w.Width));
            w.Height = Math.Max(w.MinHeight, Store.D(e, "height", w.Height));
            w.Left = Store.D(e, "left", 100);
            w.Top = Store.D(e, "top", 100);
            var pl = Store.S(e, "placement");
            if (pl == "floating" || pl == "normal") w.Placement = pl;
            w.Opacity = Math.Max(0.4, Math.Min(1, Store.D(e, "opacity", 1)));
            w.LoadExtra(e);
            Clamp(w);
            if (!hiddenAll) w.Show();
        }

        static void FirstRun()
        {
            var wa = SystemParameters.WorkArea;
            double right = wa.Right - 8, y = wa.Top + 8;
            foreach (var kind in new[] { "todo", "calendar", "timer", "quick" })
            {
                var w = Create(kind);
                if (y + w.Height > wa.Bottom && y > wa.Top + 8) { right -= 372; y = wa.Top + 8; }
                w.Left = right - w.Width;
                w.Top = y;
                y += w.Height - 12; // shadow margins overlap: 12 px visual gap
                w.Show();
            }
            SaveLayout();
        }

        public static void SaveLayoutSoon() { if (layoutTimer != null) { layoutTimer.Stop(); layoutTimer.Start(); } }

        static void SaveLayout()
        {
            try { Store.WriteAtomic(LayoutPath, Store.Json.Serialize(Widgets.Select(w => w.Layout()).Concat(parked).ToList())); }
            catch (Exception ex) { Log(ex); }
        }

        static void ShowAll()
        {
            hiddenAll = false;
            foreach (var w in Widgets) w.Reveal();
        }

        static void ToggleAll()
        {
            if (Widgets.Any(w => w.IsShown)) { hiddenAll = true; foreach (var w in Widgets) w.Conceal(); }
            else ShowAll();
        }

        public static void ReapplyPlacement()
        {
            foreach (var w in Widgets) { if (!hiddenAll) w.Reveal(); w.ApplyPlacement(); }
        }

        // Show desktop (Win+D) / clicking the desktop makes Progman/WorkerW foreground: lift desktop widgets above
        // everything until another app takes the foreground, then drop them back to the bottom.
        static void OnForeground(IntPtr hook, uint ev, IntPtr hwnd, int obj, int child, uint thread, uint time)
        {
            if (hwnd == IntPtr.Zero) return;
            TimerPill.RepinAll(); // stay above whatever just came to the front
            uint pid;
            Native.GetWindowThreadProcessId(hwnd, out pid);
            if (pid == ourPid) return;
            var cls = Native.ClassOf(hwnd);
            bool desk = cls == "WorkerW" || cls == "Progman";
            if (desk == Widget.DesktopRaised) return;
            Widget.DesktopRaised = desk;
            foreach (var w in Widgets)
                if (w.Placement == "desktop")
                {
                    if (desk && !hiddenAll && !w.IsShown) w.Reveal();
                    w.ApplyPlacement();
                }
        }

        // ------------------------------------------------------------------ reminders
        static void CheckReminders()
        {
            long now = Cal.NowMs();
            foreach (var r in Store.All("reminders").ToList())
            {
                if (Store.B(r, "done") || Store.L(r, "at") > now) continue;
                var id = Store.S(r, "id");
                if (alarms.ContainsKey(id)) continue;
                var a = new AlarmWindow(r, alarms.Count);
                alarms[id] = a;
                a.Closed += delegate { alarms.Remove(id); if (alarms.Count == 0) Sound.StopAlarm(); };
                a.Show();
                Sound.StartAlarm();
            }
        }

        // Reminder marked done / snoozed / deleted elsewhere (e.g. synced from the tablet): drop its alarm.
        static void CloseFinishedAlarms()
        {
            foreach (var kv in alarms.ToList())
            {
                var r = Store.All("reminders").FirstOrDefault(x => Store.S(x, "id") == kv.Key);
                if (r == null || Store.B(r, "done") || Store.L(r, "at") > Cal.NowMs()) kv.Value.Close();
            }
        }

        // ------------------------------------------------------------------ tray
        class DarkColors : WF.ProfessionalColorTable
        {
            static readonly SD.Color Bg = SD.Color.FromArgb(28, 28, 30), Sel = SD.Color.FromArgb(58, 58, 60);
            public override SD.Color ToolStripDropDownBackground { get { return Bg; } }
            public override SD.Color ImageMarginGradientBegin { get { return Bg; } }
            public override SD.Color ImageMarginGradientMiddle { get { return Bg; } }
            public override SD.Color ImageMarginGradientEnd { get { return Bg; } }
            public override SD.Color MenuBorder { get { return Sel; } }
            public override SD.Color MenuItemBorder { get { return Sel; } }
            public override SD.Color MenuItemSelected { get { return Sel; } }
            public override SD.Color MenuItemSelectedGradientBegin { get { return Sel; } }
            public override SD.Color MenuItemSelectedGradientEnd { get { return Sel; } }
            public override SD.Color MenuItemPressedGradientBegin { get { return Sel; } }
            public override SD.Color MenuItemPressedGradientEnd { get { return Sel; } }
            public override SD.Color SeparatorDark { get { return Sel; } }
            public override SD.Color SeparatorLight { get { return Bg; } }
            public override SD.Color CheckBackground { get { return Bg; } }
            public override SD.Color CheckSelectedBackground { get { return Sel; } }
            public override SD.Color CheckPressedBackground { get { return Sel; } }
        }

        class DarkRenderer : WF.ToolStripProfessionalRenderer
        {
            public DarkRenderer() : base(new DarkColors()) { RoundedEdges = false; }
            protected override void OnRenderItemText(WF.ToolStripItemTextRenderEventArgs e)
            {
                e.TextColor = e.Item.Enabled ? SD.Color.FromArgb(245, 245, 247) : SD.Color.FromArgb(142, 142, 147);
                base.OnRenderItemText(e);
            }
            protected override void OnRenderArrow(WF.ToolStripArrowRenderEventArgs e) { e.ArrowColor = SD.Color.FromArgb(142, 142, 147); base.OnRenderArrow(e); }
            protected override void OnRenderItemCheck(WF.ToolStripItemImageRenderEventArgs e)
            {
                var g = e.Graphics;
                g.SmoothingMode = SD.Drawing2D.SmoothingMode.AntiAlias;
                var r = e.ImageRectangle;
                using (var p = new SD.Pen(SD.Color.FromArgb(10, 132, 255), 2f))
                    g.DrawLines(p, new[] { new SD.PointF(r.Left + 3, r.Top + r.Height / 2f), new SD.PointF(r.Left + r.Width / 2.5f, r.Bottom - 4), new SD.PointF(r.Right - 3, r.Top + 4) });
            }
        }

        static WF.ToolStripMenuItem Item(string text, Action act)
        {
            var i = new WF.ToolStripMenuItem(text) { ForeColor = SD.Color.FromArgb(245, 245, 247) };
            if (act != null) i.Click += delegate { app.Dispatcher.BeginInvoke(act); };
            return i;
        }

        static WF.ToolStripMenuItem statusItem;

        static void SetupTray()
        {
            SD.Icon icon;
            using (var s = Assembly.GetExecutingAssembly().GetManifestResourceStream("app.ico"))
                icon = s != null ? new SD.Icon(s, WF.SystemInformation.SmallIconSize) : SD.SystemIcons.Application;
            tray = new WF.NotifyIcon { Icon = icon, Text = AppInfo.Name, Visible = true };
            var menu = new WF.ContextMenuStrip { Renderer = new DarkRenderer(), Font = new SD.Font("Segoe UI", 9.75f), ShowImageMargin = false, ShowCheckMargin = true };

            statusItem = Item("", null);
            statusItem.Enabled = false;
            menu.Items.Add(statusItem);
            menu.Items.Add(Item("Sync now", Sync.Run));
            menu.Items.Add(Item("Account…", AccountWindow.ShowIt));
            menu.Items.Add(new WF.ToolStripSeparator());

            menu.Items.Add(Item("Widget panel…", WidgetPanel.Toggle));
            menu.Items.Add(Item("Show / hide widgets", ToggleAll));
            menu.Items.Add(new WF.ToolStripSeparator());

            var calMenu = Item("Calendar", null);
            var greg = Item("Gregorian", () => Settings.SetCalendar(false));
            var pers = Item("Persian (Solar Hijri)", () => Settings.SetCalendar(true));
            calMenu.DropDownItems.Add(greg);
            calMenu.DropDownItems.Add(pers);
            menu.Items.Add(calMenu);
            var weekMenu = Item("First day of week", null);
            int[] vals = { -1, 6, 0, 1 };
            string[] wn = { "Automatic", "Saturday", "Sunday", "Monday" };
            var weekItems = new WF.ToolStripMenuItem[4];
            for (int i = 0; i < 4; i++) { int v = vals[i]; weekItems[i] = Item(wn[i], () => Settings.SetWeekStart(v)); weekMenu.DropDownItems.Add(weekItems[i]); }
            menu.Items.Add(weekMenu);
            var auto = Item("Start with Windows", null);
            auto.Click += delegate { SetAutoStart(!AutoStart()); };
            menu.Items.Add(auto);
            menu.Items.Add(new WF.ToolStripSeparator());
            menu.Items.Add(Item("Exit " + AppInfo.Name, Exit));
            foreach (WF.ToolStripItem it in menu.Items) { var mi = it as WF.ToolStripMenuItem; if (mi != null) mi.DropDown.Renderer = menu.Renderer; }

            menu.Opening += delegate
            {
                greg.Checked = !Cal.Persian; pers.Checked = Cal.Persian;
                for (int i = 0; i < 4; i++) weekItems[i].Checked = Cal.WeekStartSetting == vals[i];
                auto.Checked = AutoStart();
                statusItem.Text = Sync.Status;
            };
            tray.ContextMenuStrip = menu;
            tray.MouseClick += (s, e) => { if (e.Button == WF.MouseButtons.Left) app.Dispatcher.BeginInvoke(new Action(WidgetPanel.Toggle)); };
            trayTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(30) };
            trayTimer.Tick += delegate { UpdateTray(); };
            trayTimer.Start();
            UpdateTray();
        }

        static void UpdateTray()
        {
            if (tray == null) return;
            var t = AppInfo.Name + " — " + Sync.Status;
            tray.Text = t.Length > 63 ? t.Substring(0, 63) : t;
            if (statusItem != null) statusItem.Text = Sync.Status;
        }

        const string RunKey = @"Software\Microsoft\Windows\CurrentVersion\Run";
        // On by default, like the Dynamic Island app: set once on first run; the tray toggle owns it afterwards.
        static void FirstRunAutostart()
        {
            try
            {
                if (!Settings.AutostartDone) { SetAutoStart(true); Settings.AutostartDone = true; Settings.Save(); }
                else if (AutoStart()) SetAutoStart(true); // the exe moved: keep the Run entry pointing at this copy
            }
            catch (Exception ex) { Log(ex); }
        }

        static bool AutoStart()
        {
            using (var k = Registry.CurrentUser.OpenSubKey(RunKey)) return k != null && k.GetValue(AppInfo.Name) != null;
        }
        static void SetAutoStart(bool on)
        {
            using (var k = Registry.CurrentUser.CreateSubKey(RunKey))
            {
                if (on) k.SetValue(AppInfo.Name, "\"" + Assembly.GetExecutingAssembly().Location + "\"");
                else k.DeleteValue(AppInfo.Name, false);
            }
        }

        public static void Exit()
        {
            if (exiting) return;
            exiting = true;
            Sync.Stop();
            if (hotkeys != null) Native.UnregisterHotKey(hotkeys.Handle, 1);
            foreach (var a in alarms.Values.ToList()) a.Close();
            Sound.StopAlarm();
            SaveLayout();
            Store.Flush();
            tray.Visible = false;
            tray.Dispose();
            app.Shutdown();
        }
    }
}
