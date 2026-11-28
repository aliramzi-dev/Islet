using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Documents;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Effects;
using System.Windows.Shapes;
using System.Windows.Threading;
using Item = System.Collections.Generic.Dictionary<string, object>;

namespace Islet
{
    // Row builders and phrasing shared by several widgets.
    static class Rows
    {
        public static string Due(DateTime d)
        {
            var t = DateTime.Today;
            if (d == t) return "Today";
            if (d == t.AddDays(1)) return "Tomorrow";
            if (d == t.AddDays(-1)) return "Yesterday";
            return Cal.Short(d);
        }

        public static string Rel(long at)
        {
            long mins = (long)Math.Ceiling((at - Cal.NowMs()) / 60000.0);
            if (mins <= 0) return "now";
            if (mins < 60) return "in " + mins + " min";
            if (mins < 24 * 60) return "in " + mins / 60 + " h" + (mins % 60 == 0 ? "" : " " + mins % 60 + " min");
            int days = (Cal.Local(at).Date - DateTime.Today).Days;
            return days == 1 ? "tomorrow" : "in " + days + " days";
        }

        static Border Check(bool done, bool overdue, Action toggle)
        {
            var b = Ui.Btn(done ? Ui.I(Ui.GCheck, 11, Ui.Black) : null, done ? Ui.Green : null, toggle);
            b.Width = 20; b.Height = 20; b.CornerRadius = new CornerRadius(10);
            b.BorderThickness = new Thickness(1.5);
            b.BorderBrush = done ? Ui.Green : overdue ? Ui.Red : Ui.Text3;
            b.VerticalAlignment = VerticalAlignment.Center;
            return b;
        }

        static Border Card(UIElement child, bool canDelete, Action delete, DockPanel dp)
        {
            if (canDelete)
            {
                var del = Ui.Round(Ui.GClose, null, Ui.Text2, 24, delete);
                del.Visibility = Visibility.Hidden;
                DockPanel.SetDock(del, Dock.Right);
                dp.Children.Insert(0, del);
                var row = new Border { Background = Ui.Surface, CornerRadius = new CornerRadius(12), Padding = new Thickness(10, 7, 6, 7), Margin = new Thickness(0, 0, 0, 6), Child = child };
                row.MouseEnter += delegate { del.Visibility = Visibility.Visible; };
                row.MouseLeave += delegate { del.Visibility = Visibility.Hidden; };
                return row;
            }
            return new Border { Background = Ui.Surface, CornerRadius = new CornerRadius(12), Padding = new Thickness(10, 7, 10, 7), Margin = new Thickness(0, 0, 0, 6), Child = child };
        }

        public static FrameworkElement Task(Item t, bool canDelete)
        {
            bool done = Store.B(t, "done");
            var due = Cal.ParseIso(Store.Get(t, "due"));
            var today = DateTime.Today;
            bool overdue = !done && due.HasValue && due.Value < today;
            var dp = new DockPanel { MinHeight = 24 };
            var check = Check(done, overdue, () => Store.Set(t, "done", !done));
            DockPanel.SetDock(check, Dock.Left);
            dp.Children.Add(check);
            if (due.HasValue)
            {
                var lbl = Ui.T(Due(due.Value), 12, overdue ? Ui.Red : (!done && due.Value == today ? Ui.Orange : Ui.Text2), FontWeights.SemiBold);
                lbl.Margin = new Thickness(8, 0, 4, 0);
                DockPanel.SetDock(lbl, Dock.Right);
                dp.Children.Add(lbl);
            }
            var title = Ui.U(Store.S(t, "title"), 14, done ? Ui.Text2 : Ui.Text1, FontWeights.Normal);
            if (done) title.TextDecorations = TextDecorations.Strikethrough;
            title.Margin = new Thickness(10, 0, 0, 1);
            dp.Children.Add(title);
            return Card(dp, canDelete, () => Store.Delete(t), dp);
        }

        public static FrameworkElement Reminder(Item r, bool canDelete)
        {
            long at = Store.L(r, "at");
            var when = Cal.Local(at);
            var dp = new DockPanel();
            var time = Ui.Big(Cal.Clock(when), 18, Ui.Orange);
            time.Width = 54;
            DockPanel.SetDock(time, Dock.Left);
            dp.Children.Add(time);
            var st = new StackPanel { Margin = new Thickness(6, 0, 0, 0) };
            st.Children.Add(Ui.U(Store.S(r, "title"), 14, Ui.Text1, FontWeights.Normal));
            st.Children.Add(Ui.T(Due(when.Date) + "  ·  " + Rel(at), 12, Ui.Text2));
            dp.Children.Add(st);
            return Card(dp, canDelete, () => Store.Delete(r), dp);
        }
    }

    class TodoWidget : Widget
    {
        readonly StackPanel list = new StackPanel();
        readonly TextBox input;
        readonly Border dueBtn;
        readonly TextBlock count;
        DateTime? due;

        public TodoWidget() : base("todo", "To-Do", Ui.Green, Ui.GTodo, new[] { new Size(300, 250), new Size(340, 400), new Size(380, 560) }, false)
        {
            count = Ui.T("", 12, Ui.Text2);
            HeaderEnd.Children.Add(count);
            var row = new DockPanel { Margin = new Thickness(0, 0, 0, 12) };
            var add = Ui.Round(Ui.GAdd, Ui.Green, Ui.Black, 34, Add);
            add.Margin = new Thickness(8, 0, 0, 0);
            DockPanel.SetDock(add, Dock.Right);
            dueBtn = Ui.Btn(null, Ui.Surface, PickDue);
            dueBtn.Height = 34; dueBtn.MinWidth = 34; dueBtn.CornerRadius = new CornerRadius(17);
            dueBtn.Padding = new Thickness(9, 0, 9, 0); dueBtn.Margin = new Thickness(8, 0, 0, 0);
            dueBtn.BorderBrush = Ui.Line; dueBtn.BorderThickness = new Thickness(1);
            DockPanel.SetDock(dueBtn, Dock.Right);
            row.Children.Add(add);
            row.Children.Add(dueBtn);
            row.Children.Add(Ui.Input("Add a task", out input, false, 14));
            input.KeyDown += (s, e) => { if (e.Key == Key.Enter) { e.Handled = true; Add(); } };
            ShowDue();
            var dock = new DockPanel();
            DockPanel.SetDock(row, Dock.Top);
            dock.Children.Add(row);
            dock.Children.Add(Ui.Scroll(list));
            Body.Children.Add(dock);
            Refresh();
        }

        public void FocusInput() { Activate(); input.Focus(); }

        void ShowDue()
        {
            dueBtn.Child = due == null ? (UIElement)Ui.I(Ui.GCalendar, 14, Ui.Text2) : Ui.T(Rows.Due(due.Value), 12, Ui.Green, FontWeights.SemiBold);
        }

        void PickDue()
        {
            var sp = new StackPanel { Margin = new Thickness(6) };
            sp.Children.Add(new MonthGrid(due ?? DateTime.Today, d => { due = d; ShowDue(); Sheet.Dismiss(); }, null));
            var chips = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(0, 8, 0, 2) };
            Action<string, DateTime?> chip = (text, d) =>
            {
                var c = Ui.Chip(text, Ui.Ctrl, Ui.Text1, () => { due = d; ShowDue(); Sheet.Dismiss(); });
                c.Margin = new Thickness(4, 0, 4, 0);
                chips.Children.Add(c);
            };
            chip("Today", DateTime.Today);
            chip("Tomorrow", DateTime.Today.AddDays(1));
            chip("No date", null);
            sp.Children.Add(chips);
            Sheet.Show(dueBtn, sp, 300, false);
        }

        void Add()
        {
            var t = input.Text.Trim();
            if (t.Length == 0) { input.Focus(); return; }
            Store.Add("tasks", new Item { { "title", t }, { "done", false }, { "due", due.HasValue ? (object)Cal.Iso(due.Value) : null } });
            input.Clear();
            due = null;
            ShowDue();
        }

        protected override void Refresh()
        {
            if (list == null) return; // base ctor may fire SizeChanged first
            var items = Store.All("tasks").ToList();
            int open = items.Count(t => !Store.B(t, "done"));
            count.Text = items.Count == 0 ? "" : open == 0 ? "All done" : Cal.N(open) + " left";
            var sorted = items.OrderBy(t => Store.B(t, "done")).ThenBy(t => Cal.ParseIso(Store.Get(t, "due")) ?? DateTime.MaxValue).ThenBy(t => Store.L(t, "created")).ToList();
            bool small = SizeClass == 0;
            if (small) sorted = sorted.Where(t => !Store.B(t, "done")).ToList();
            list.Children.Clear();
            if (sorted.Count == 0) { list.Children.Add(Ui.Empty(items.Count == 0 || small ? "No tasks — enjoy the calm." : "All done.")); return; }
            int limit = small ? 3 : sorted.Count;
            foreach (var t in sorted.Take(limit)) list.Children.Add(Rows.Task(t, !small));
            if (sorted.Count > limit)
            {
                var more = Ui.T("+" + Cal.N(sorted.Count - limit) + " more", 12, Ui.Text2);
                more.Margin = new Thickness(4, 0, 0, 0);
                list.Children.Add(more);
            }
        }
    }

    class NotesWidget : Widget
    {
        readonly StackPanel list = new StackPanel();
        readonly TextBox search, title, text;
        readonly Border searchBox;
        readonly Grid listView = new Grid(), editView = new Grid();
        readonly Border pinBtn;
        Item cur;
        bool loading;

        public NotesWidget() : base("notes", "Notes", Ui.Yellow, Ui.GNote, new[] { new Size(300, 260), new Size(360, 440), new Size(420, 600) }, false)
        {
            HeaderEnd.Children.Add(Ui.Round(Ui.GAdd, Ui.Yellow, Ui.Black, 28, NewNote));

            searchBox = Ui.Input("Search notes", out search, false, 13);
            searchBox.Margin = new Thickness(0, 0, 0, 12);
            search.TextChanged += delegate { Refresh(); };
            var ld = new DockPanel();
            DockPanel.SetDock(searchBox, Dock.Top);
            ld.Children.Add(searchBox);
            ld.Children.Add(Ui.Scroll(list));
            listView.Children.Add(ld);

            var bar = new DockPanel { Margin = new Thickness(0, 0, 0, 8) };
            var back = Ui.Round(Ui.GBack, Ui.Ctrl, Ui.Text1, 30, Back);
            DockPanel.SetDock(back, Dock.Left);
            var del = Ui.Round(Ui.GDelete, Ui.Ctrl, Ui.Red, 30, () => { if (cur != null) Store.Delete(cur); });
            DockPanel.SetDock(del, Dock.Right);
            pinBtn = Ui.Round(Ui.GPin, Ui.Ctrl, Ui.Text2, 30, () => { if (cur != null) Store.Set(cur, "pinned", !Store.B(cur, "pinned")); });
            pinBtn.Margin = new Thickness(0, 0, 8, 0);
            DockPanel.SetDock(pinBtn, Dock.Right);
            bar.Children.Add(back);
            bar.Children.Add(del);
            bar.Children.Add(pinBtn);
            bar.Children.Add(new Border());
            var tbox = Ui.Input("Title", out title, false, 16);
            title.FontWeight = FontWeights.SemiBold;
            tbox.Margin = new Thickness(0, 0, 0, 8);
            var xbox = Ui.Input("Write something…", out text, true, 14);
            title.TextChanged += delegate { if (!loading && cur != null) Store.Set(cur, "title", title.Text); };
            text.TextChanged += delegate { if (!loading && cur != null) Store.Set(cur, "text", text.Text); };
            var ed = new DockPanel();
            DockPanel.SetDock(bar, Dock.Top);
            DockPanel.SetDock(tbox, Dock.Top);
            ed.Children.Add(bar);
            ed.Children.Add(tbox);
            ed.Children.Add(xbox);
            editView.Children.Add(ed);
            editView.Visibility = Visibility.Collapsed;

            Body.Children.Add(listView);
            Body.Children.Add(editView);
            Refresh();
        }

        public static Item NoteDict(string t, string x)
        {
            return new Item { { "title", t }, { "text", x }, { "pinned", false }, { "strokes", new List<object>() } };
        }

        public void NewNote()
        {
            var n = Store.Add("notes", NoteDict("", ""));
            OpenNote(n);
            title.Focus();
        }

        public void OpenNote(Item d)
        {
            cur = d;
            loading = true;
            title.Text = Store.S(d, "title");
            text.Text = Store.S(d, "text");
            loading = false;
            listView.Visibility = Visibility.Collapsed;
            editView.Visibility = Visibility.Visible;
            Refresh();
            Activate();
            text.Focus();
        }

        void Back()
        {
            var c = cur;
            cur = null;
            editView.Visibility = Visibility.Collapsed;
            listView.Visibility = Visibility.Visible;
            if (c != null && !Store.B(c, "deleted") && Store.S(c, "title").Trim() == "" && Store.S(c, "text").Trim() == "" && !Store.HasStrokes(c))
                Store.Delete(c); // abandoned empty note
            else Refresh();
        }

        protected override void Refresh()
        {
            if (editView == null) return;
            if (cur != null)
            {
                if (Store.B(cur, "deleted")) Back();
                else ((TextBlock)pinBtn.Child).Foreground = Store.B(cur, "pinned") ? Ui.Yellow : Ui.Text2;
                return;
            }
            bool small = SizeClass == 0;
            searchBox.Visibility = small ? Visibility.Collapsed : Visibility.Visible;
            var q = small ? "" : Store.Norm(search.Text.Trim());
            var notes = Store.All("notes").Where(n => q == "" || Store.Norm(Store.S(n, "title") + "\n" + Store.S(n, "text")).Contains(q))
                .OrderByDescending(n => Store.B(n, "pinned")).ThenByDescending(n => Store.L(n, "updated")).ToList();
            list.Children.Clear();
            if (notes.Count == 0) { list.Children.Add(Ui.Empty(q == "" ? "No notes yet. Tap + to start one." : "No matching notes.")); return; }
            int limit = small ? 3 : notes.Count;
            foreach (var n in notes.Take(limit)) list.Children.Add(Row(n, small));
            if (notes.Count > limit)
            {
                var more = Ui.T("+" + Cal.N(notes.Count - limit) + " more", 12, Ui.Text2);
                more.Margin = new Thickness(4, 0, 0, 0);
                list.Children.Add(more);
            }
        }

        FrameworkElement Row(Item n, bool small)
        {
            var dp = new DockPanel();
            if (Store.B(n, "pinned"))
            {
                var pin = Ui.I(Ui.GPin, 12, Ui.Yellow);
                pin.Margin = new Thickness(0, 0, 8, 0);
                pin.VerticalAlignment = VerticalAlignment.Top;
                pin.Margin = new Thickness(0, 3, 8, 0);
                DockPanel.SetDock(pin, Dock.Left);
                dp.Children.Add(pin);
            }
            var date = Ui.T(Rows.Due(Cal.Local(Store.L(n, "updated")).Date), 11, Ui.Text3);
            date.VerticalAlignment = VerticalAlignment.Top;
            date.Margin = new Thickness(8, 2, 0, 0);
            DockPanel.SetDock(date, Dock.Right);
            dp.Children.Add(date);
            var st = new StackPanel();
            var tt = Store.S(n, "title").Trim();
            st.Children.Add(tt == "" ? Ui.T("Untitled", 14, Ui.Text2, FontWeights.SemiBold) : Ui.U(tt, 14, Ui.Text1, FontWeights.SemiBold));
            if (!small)
            {
                var body = Store.S(n, "text").Trim();
                int nl = body.IndexOf('\n');
                if (nl >= 0) body = body.Substring(0, nl);
                if (body == "" && Store.HasStrokes(n)) st.Children.Add(Ui.T("Handwritten note", 12, Ui.Text2));
                else if (body != "") st.Children.Add(Ui.U(body, 12, Ui.Text2, FontWeights.Normal));
            }
            dp.Children.Add(st);
            var row = Ui.Btn(dp, Ui.Surface, () => OpenNote(n));
            row.CornerRadius = new CornerRadius(12);
            row.Padding = new Thickness(12, 8, 12, 8);
            row.Margin = new Thickness(0, 0, 0, 6);
            return row;
        }
    }

    // One day's typed text + its tasks and reminders. Used inline (large calendar) and in a popover (medium).
    class DayPanel : StackPanel
    {
        public DateTime Date;
        readonly TextBlock title;
        readonly TextBox text;
        readonly StackPanel items = new StackPanel();
        bool loading;

        public DayPanel(DateTime d)
        {
            Date = d.Date;
            title = Ui.T("", 13, Ui.Text1, FontWeights.SemiBold);
            title.Margin = new Thickness(4, 0, 0, 8);
            var box = Ui.Input("Notes for this day", out text, true, 13);
            box.Height = 80;
            box.Margin = new Thickness(0, 0, 0, 8);
            text.TextChanged += delegate
            {
                if (loading) return;
                var e = Find();
                if (e == null)
                {
                    if (text.Text.Trim() == "") return;
                    Store.Add("days", new Item { { "date", Cal.Iso(Date) }, { "text", text.Text }, { "strokes", new List<object>() } });
                }
                else Store.Set(e, "text", text.Text);
            };
            Children.Add(title);
            Children.Add(box);
            Children.Add(items);
            Loaded += delegate { Store.Changed += Refresh; Refresh(); };
            Unloaded += delegate { Store.Changed -= Refresh; };
            LoadText();
            Refresh();
        }

        Item Find() { var iso = Cal.Iso(Date); return Store.All("days").FirstOrDefault(x => Store.S(x, "date") == iso); }

        public void LoadText()
        {
            loading = true;
            var e = Find();
            text.Text = e == null ? "" : Store.S(e, "text");
            loading = false;
        }

        public void Refresh()
        {
            title.Text = Cal.Weekday(Date) + ", " + Cal.Long(Date);
            if (!text.IsKeyboardFocused) LoadText();
            items.Children.Clear();
            var iso = Cal.Iso(Date);
            foreach (var t in Store.All("tasks").Where(t => Store.S(t, "due") == iso)) items.Children.Add(Rows.Task(t, false));
            foreach (var r in Store.All("reminders").Where(r => Cal.Local(Store.L(r, "at")).Date == Date).OrderBy(r => Store.L(r, "at"))) items.Children.Add(Rows.Reminder(r, false));
            if (items.Children.Count == 0)
            {
                var e = Ui.T("Nothing scheduled.", 12, Ui.Text2);
                e.Margin = new Thickness(4, 0, 0, 0);
                items.Children.Add(e);
            }
        }
    }

    class CalendarWidget : Widget
    {
        readonly MonthGrid grid;
        readonly DayPanel day;
        readonly StackPanel stack = new StackPanel();
        Dictionary<DateTime, Brush> dots = new Dictionary<DateTime, Brush>();
        int built = -1;

        public CalendarWidget() : base("calendar", "Calendar", Ui.Red, Ui.GCalendar, new[] { new Size(300, 250), new Size(340, 420), new Size(380, 640) }, false)
        {
            HeaderEnd.Children.Add(Ui.Chip("Today", null, Ui.Text2, () => SelectDay(DateTime.Today)));
            grid = new MonthGrid(DateTime.Today, d =>
            {
                if (SizeClass == 2) { day.Date = d; day.LoadText(); day.Refresh(); }
                else { var p = new DayPanel(d) { Margin = new Thickness(6) }; Sheet.Show(grid, p, 320, true); }
            }, d => { Brush b; return dots.TryGetValue(d, out b) ? b : null; });
            day = new DayPanel(DateTime.Today) { Margin = new Thickness(0, 16, 0, 0) };
            Body.Children.Add(Ui.Scroll(stack));
            Refresh();
        }

        public void SelectDay(DateTime d)
        {
            grid.Go(d);
            day.Date = d.Date;
            day.LoadText();
            day.Refresh();
            if (SizeClass == 0) { Width = Presets[1].Width; Height = Presets[1].Height; App.Clamp(this); }
        }

        protected override void ExtraMenu(StackPanel sp)
        {
            sp.Children.Add(Ui.Caption("Calendar"));
            sp.Children.Add(Ui.Segmented(new[] { "Gregorian", "Persian (Solar Hijri)" }, Cal.Persian ? 1 : 0, i => Settings.SetCalendar(i == 1)));
            sp.Children.Add(Ui.Caption("Week starts on"));
            int[] vals = { -1, 6, 0, 1 };
            sp.Children.Add(Ui.Segmented(new[] { "Auto", "Sat", "Sun", "Mon" }, Array.IndexOf(vals, Cal.WeekStartSetting), i => Settings.SetWeekStart(vals[i])));
        }

        protected override void Refresh()
        {
            if (day == null) return;
            dots = new Dictionary<DateTime, Brush>();
            foreach (var x in Store.All("days")) { var d = Cal.ParseIso(Store.Get(x, "date")); if (d.HasValue && (Store.S(x, "text").Trim() != "" || Store.HasStrokes(x))) dots[d.Value] = Ui.Text2; }
            foreach (var t in Store.All("tasks")) { var d = Cal.ParseIso(Store.Get(t, "due")); if (d.HasValue && !Store.B(t, "done")) dots[d.Value] = Ui.Green; }
            foreach (var r in Store.All("reminders")) if (!Store.B(r, "done")) dots[Cal.Local(Store.L(r, "at")).Date] = Ui.Orange;

            int cls = SizeClass;
            if (cls != built)
            {
                built = cls;
                stack.Children.Clear();
                if (cls > 0) stack.Children.Add(grid);
                if (cls == 2) stack.Children.Add(day);
            }
            if (cls == 0) { stack.Children.Clear(); stack.Children.Add(Agenda()); }
            else grid.Build();
        }

        FrameworkElement Agenda()
        {
            var sp = new StackPanel();
            var today = DateTime.Today;
            int y, m, d;
            Cal.Ymd(today, out y, out m, out d);
            var top = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 0, 0, 12) };
            var num = Ui.Big(Cal.N(d), 44, Ui.Red);
            num.Margin = new Thickness(0, -6, 12, 0);
            top.Children.Add(num);
            var st = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
            st.Children.Add(Ui.T(Cal.Weekday(today), 15, Ui.Text1, FontWeights.SemiBold));
            st.Children.Add(Ui.T(Cal.MonthName(m) + " " + Cal.N(y), 12, Ui.Text2));
            top.Children.Add(st);
            sp.Children.Add(top);

            var next = new List<Tuple<DateTime, FrameworkElement>>();
            foreach (var t in Store.All("tasks").Where(t => !Store.B(t, "done")))
            {
                var due = Cal.ParseIso(Store.Get(t, "due"));
                if (due.HasValue) next.Add(Tuple.Create(due.Value, Rows.Task(t, false)));
            }
            foreach (var r in Store.All("reminders").Where(r => !Store.B(r, "done")))
                next.Add(Tuple.Create(Cal.Local(Store.L(r, "at")), Rows.Reminder(r, false)));
            var shown = next.OrderBy(x => x.Item1).Take(2).ToList();
            if (shown.Count == 0) sp.Children.Add(Ui.T("Nothing coming up.", 13, Ui.Text2));
            foreach (var x in shown) sp.Children.Add(x.Item2);
            return sp;
        }
    }

    class RemindersWidget : Widget
    {
        readonly StackPanel list = new StackPanel(), form;
        readonly DockPanel dock = new DockPanel();
        readonly TextBox title, hh, mm;
        readonly Border dateBtn, plus;
        readonly TextBlock err;
        readonly DispatcherTimer tick;
        DateTime date = DateTime.Today;
        bool adding;
        int built = -1;

        public RemindersWidget() : base("reminders", "Reminders", Ui.Orange, Ui.GBell, new[] { new Size(300, 230), new Size(340, 430), new Size(380, 580) }, false)
        {
            plus = Ui.Round(Ui.GAdd, Ui.Orange, Ui.Black, 28, () => { adding = !adding; Refresh(); if (adding) title.Focus(); });
            HeaderEnd.Children.Add(plus);

            form = new StackPanel { Margin = new Thickness(0, 0, 0, 12) };
            form.Children.Add(Ui.Input("Remind me to…", out title, false, 14));
            title.KeyDown += (s, e) => { if (e.Key == Key.Enter) { e.Handled = true; Add(); } };
            var row = new DockPanel { Margin = new Thickness(0, 8, 0, 0) };
            var add = Ui.Chip("Add", Ui.Orange, Ui.Black, Add);
            add.Height = 34; add.Padding = new Thickness(18, 0, 18, 0); add.CornerRadius = new CornerRadius(17);
            DockPanel.SetDock(add, Dock.Right);
            dateBtn = Ui.Btn(null, Ui.Surface, PickDate);
            dateBtn.Height = 34; dateBtn.CornerRadius = new CornerRadius(12); dateBtn.Padding = new Thickness(10, 0, 12, 0);
            dateBtn.BorderBrush = Ui.Line; dateBtn.BorderThickness = new Thickness(1);
            DockPanel.SetDock(dateBtn, Dock.Left);
            var n = DateTime.Now.AddMinutes(5);
            hh = TimeBox(23, n.Hour);
            mm = TimeBox(59, n.Minute);
            var colon = Ui.Big(":", 16, Ui.Text2);
            colon.Margin = new Thickness(1, 0, 1, 2);
            var tp = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Center };
            tp.Children.Add(hh); tp.Children.Add(colon); tp.Children.Add(mm);
            var time = new Border { Background = Ui.Surface, CornerRadius = new CornerRadius(12), Height = 34, Padding = new Thickness(8, 0, 8, 0), Margin = new Thickness(8, 0, 8, 0), Child = tp, BorderBrush = Ui.Line, BorderThickness = new Thickness(1), HorizontalAlignment = HorizontalAlignment.Left };
            row.Children.Add(add);
            row.Children.Add(dateBtn);
            row.Children.Add(time);
            form.Children.Add(row);
            err = Ui.T("", 12, Ui.Red);
            err.Margin = new Thickness(4, 6, 0, 0);
            err.Visibility = Visibility.Collapsed;
            form.Children.Add(err);
            ShowDate();

            Body.Children.Add(dock);
            tick = new DispatcherTimer { Interval = TimeSpan.FromSeconds(30) };
            tick.Tick += delegate { Refresh(); };
            tick.Start();
            Refresh();
        }

        protected override void OnClosed(EventArgs e) { tick.Stop(); base.OnClosed(e); }

        TextBox TimeBox(int max, int value)
        {
            var b = new TextBox
            {
                Text = Cal.P2(value), Width = 26, MaxLength = 2, FontFamily = Ui.Display, FontSize = 16, FontWeight = FontWeights.SemiBold,
                Background = Brushes.Transparent, BorderThickness = new Thickness(0), Foreground = Ui.Text1, CaretBrush = Ui.Text1, SelectionBrush = Ui.Blue,
                HorizontalContentAlignment = HorizontalAlignment.Center, VerticalContentAlignment = VerticalAlignment.Center, Padding = new Thickness(0)
            };
            b.PreviewTextInput += (s, e) =>
            {
                foreach (char c in e.Text) if (!((c >= '0' && c <= '9') || (c >= '۰' && c <= '۹'))) { e.Handled = true; return; }
                if (e.Text.Any(c => c >= '۰')) { e.Handled = true; b.SelectedText = new string(e.Text.Select(c => (char)(c >= '۰' ? '0' + c - '۰' : c)).ToArray()); b.CaretIndex = b.Text.Length; }
            };
            b.MouseWheel += (s, e) => { int v; int.TryParse(b.Text, NumberStyles.None, CultureInfo.InvariantCulture, out v); v = (v + (e.Delta > 0 ? 1 : max)) % (max + 1); b.Text = Cal.P2(v); e.Handled = true; };
            b.GotKeyboardFocus += delegate { b.SelectAll(); };
            b.PreviewMouseLeftButtonDown += (s, e) => { if (!b.IsKeyboardFocusWithin) { b.Focus(); e.Handled = true; } };
            b.LostKeyboardFocus += delegate { int v; if (int.TryParse(b.Text, NumberStyles.None, CultureInfo.InvariantCulture, out v) && v <= max) b.Text = Cal.P2(v); };
            b.KeyDown += (s, e) => { if (e.Key == Key.Enter) { e.Handled = true; Add(); } };
            b.ContextMenuOpening += (s, e) => e.Handled = true;
            return b;
        }

        void ShowDate()
        {
            var sp = new StackPanel { Orientation = Orientation.Horizontal };
            sp.Children.Add(Ui.I(Ui.GCalendar, 13, Ui.Orange));
            var t = Ui.T(Rows.Due(date), 13, Ui.Text1);
            t.Margin = new Thickness(8, 0, 0, 1);
            sp.Children.Add(t);
            dateBtn.Child = sp;
        }

        void PickDate()
        {
            var g = new MonthGrid(date, d => { date = d; ShowDate(); Sheet.Dismiss(); }, null) { Margin = new Thickness(6) };
            Sheet.Show(dateBtn, g, 300, false);
        }

        void Err(string s) { err.Text = s; err.Visibility = s == "" ? Visibility.Collapsed : Visibility.Visible; }

        void Add()
        {
            var t = title.Text.Trim();
            if (t.Length == 0) { Err("Give the reminder a title."); title.Focus(); return; }
            int h, m;
            if (!int.TryParse(hh.Text, NumberStyles.None, CultureInfo.InvariantCulture, out h) || h > 23 ||
                !int.TryParse(mm.Text, NumberStyles.None, CultureInfo.InvariantCulture, out m) || m > 59) { Err("Enter a valid time (HH:MM)."); return; }
            var at = date.Date.AddHours(h).AddMinutes(m);
            if (at < DateTime.Now.AddSeconds(-30)) { Err("That time has already passed."); return; }
            Err("");
            adding = false;
            title.Clear();
            Store.Add("reminders", new Item { { "title", t }, { "at", Cal.Ms(at) }, { "done", false } });
        }

        protected override void Refresh()
        {
            if (tick == null) return;
            int cls = SizeClass;
            plus.Visibility = cls == 0 ? Visibility.Visible : Visibility.Collapsed;
            ((TextBlock)plus.Child).Text = adding ? Ui.GClose : Ui.GAdd;
            int key = cls * 2 + (adding ? 1 : 0);
            if (key != built)
            {
                built = key;
                dock.Children.Clear();
                Ui.Detach(list);
                if (cls > 0 || adding) { DockPanel.SetDock(form, Dock.Top); dock.Children.Add(form); }
                if (cls > 0 || !adding) dock.Children.Add(Ui.Scroll(list));
            }
            list.Children.Clear();
            var up = Store.All("reminders").Where(r => !Store.B(r, "done")).OrderBy(r => Store.L(r, "at")).ToList();
            if (up.Count == 0) { list.Children.Add(Ui.Empty("No upcoming reminders.")); return; }
            if (cls == 0)
            {
                var r = up[0];
                long at = Store.L(r, "at");
                list.Children.Add(Ui.Big(Cal.Clock(Cal.Local(at)), 36, Ui.Orange));
                list.Children.Add(Ui.U(Store.S(r, "title"), 15, Ui.Text1, FontWeights.SemiBold));
                var sub = Rows.Due(Cal.Local(at).Date) + "  ·  " + Rows.Rel(at) + (up.Count > 1 ? "  ·  +" + Cal.N(up.Count - 1) + " more" : "");
                list.Children.Add(Ui.T(sub, 12, Ui.Text2));
                return;
            }
            foreach (var r in up) list.Children.Add(Rows.Reminder(r, true));
        }
    }

    class TimerWidget : Widget
    {
        const int N = 30;
        readonly Stopwatch sw = new Stopwatch();
        readonly DispatcherTimer tick;
        readonly TextBlock big, sub;
        readonly Border play, reset;
        readonly Rectangle[] rects = new Rectangle[N];
        readonly UniformGrid bars = new UniformGrid { Rows = 1 };
        readonly StackPanel stack = new StackPanel(), presets = new StackPanel { Orientation = Orientation.Horizontal };
        readonly FrameworkElement modeSeg;
        readonly TextBox custom;
        readonly Border customBox;
        TimeSpan total = TimeSpan.FromMinutes(5);
        bool stopwatchMode, running, finished;
        int built = -1;
        TimerPill pill;
        bool collapsed; // the pill stands in for the widget while the timer runs
        double pillLeft = double.NaN, pillTop = double.NaN;

        public TimerWidget() : base("timer", "Timer", Ui.Blue, Ui.GTimer, new[] { new Size(300, 170), new Size(360, 280), new Size(420, 330) }, false)
        {
            sub = Ui.T("", 12, Ui.Text2);
            HeaderEnd.Children.Add(sub);
            big = Ui.Big("", 44, Ui.Text1);
            play = Ui.Round(Ui.GPlay, Ui.Blue, Ui.Text1, 44, Toggle);
            reset = Ui.Round(Ui.GReset, Ui.Ctrl, Ui.Text1, 44, Reset);
            reset.Margin = new Thickness(8, 0, 0, 0);
            for (int i = 0; i < N; i++)
            {
                rects[i] = new Rectangle { RadiusX = 2.5, RadiusY = 2.5, Width = 5, Fill = Ui.Ctrl, HorizontalAlignment = HorizontalAlignment.Center };
                bars.Children.Add(rects[i]);
            }
            modeSeg = Ui.Segmented(new[] { "Timer", "Stopwatch" }, 0, i => { stopwatchMode = i == 1; Reset(); });
            customBox = Ui.Input("min", out custom, false, 13);
            customBox.Width = 64;
            customBox.Padding = new Thickness(10, 4, 10, 5);
            custom.KeyDown += (s, e) =>
            {
                int v;
                if (e.Key == Key.Enter && int.TryParse(custom.Text.Trim(), NumberStyles.None, CultureInfo.InvariantCulture, out v) && v > 0 && v < 1000)
                { e.Handled = true; SetMinutes(v); Keyboard.ClearFocus(); }
            };
            tick = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(100) };
            tick.Tick += delegate { Tick(); };
            BuildPresets();
            Body.Children.Add(stack);
            Refresh();
        }


        protected override void OnClosed(EventArgs e) { tick.Stop(); if (pill != null) pill.Close(); base.OnClosed(e); }

        public override void Reveal() { if (collapsed) pill.ShowPill(); else base.Reveal(); }
        public override void Conceal() { if (pill != null) pill.Hide(); base.Conceal(); }
        public override bool IsShown { get { return IsVisible || (pill != null && pill.IsVisible); } }
        protected override void SaveExtra(Item d) { if (!double.IsNaN(pillLeft)) { d["pillLeft"] = pillLeft; d["pillTop"] = pillTop; } }
        public override void LoadExtra(Item d) { if (d.ContainsKey("pillLeft")) { pillLeft = Store.D(d, "pillLeft", 0); pillTop = Store.D(d, "pillTop", 0); } }

        public void PillMoved(double l, double t) { pillLeft = l; pillTop = t; App.SaveLayoutSoon(); }

        void Collapse()
        {
            if (collapsed || !Settings.TimerPill) return;
            if (pill == null) pill = new TimerPill(this, pillLeft, pillTop);
            collapsed = true;
            Render();
            Hide();
            pill.ShowPill();
        }

        public void Expand()
        {
            if (!collapsed) return;
            collapsed = false;
            pill.Hide();
            Show();
            ApplyPlacement();
        }

        // The pill feature was switched in the panel.
        public void PillSettingChanged() { if (!Settings.TimerPill) Expand(); else if (running && IsVisible) Collapse(); }

        void BuildPresets()
        {
            Ui.Detach(customBox);
            presets.Children.Clear();
            foreach (int min in new[] { 15, 30, 60, 90 }) // same presets on every device
            {
                int m = min;
                bool sel = total == TimeSpan.FromMinutes(m);
                string label = m < 60 ? Cal.N(m) + "m" : Cal.N(m / 60) + "h" + (m % 60 > 0 ? " " + Cal.N(m % 60) + "m" : "");
                var c = Ui.Chip(label, sel ? Ui.Blue : Ui.Ctrl, Ui.Text1, () => SetMinutes(m));
                c.Margin = new Thickness(0, 0, 6, 0);
                presets.Children.Add(c);
            }
            presets.Children.Add(customBox);
        }

        void SetMinutes(int m)
        {
            total = TimeSpan.FromMinutes(m);
            BuildPresets();
            Reset();
        }

        public void Toggle()
        {
            if (running) { sw.Stop(); running = false; tick.Stop(); }
            else
            {
                if (finished) { sw.Reset(); finished = false; }
                bool fresh = sw.ElapsedTicks == 0;
                sw.Start(); running = true; tick.Start();
                if (fresh) Island.Notify(stopwatchMode ? "Stopwatch started" : "Timer started · " + Fmt(total, false), stopwatchMode ? "Stopwatch" : "Countdown");
                if (IsVisible) Collapse();
            }
            Render();
        }

        void Reset()
        {
            sw.Reset(); running = false; finished = false; tick.Stop();
            Expand();
            Refresh();
        }

        void Tick()
        {
            if (!stopwatchMode && running && sw.Elapsed >= total)
            {
                sw.Stop(); running = false; finished = true; tick.Stop();
                Sound.Chime();
                Island.Notify("Time's up", Fmt(total, false) + " timer finished");
            }
            Render();
        }

        static string Fmt(TimeSpan t, bool tenths)
        {
            long secs = tenths ? (long)t.TotalSeconds : (long)Math.Ceiling(t.TotalSeconds - 0.0001);
            long h = secs / 3600, m = secs / 60 % 60, s = secs % 60;
            string r = (h > 0 ? h + ":" + Cal.P2((int)m) : Cal.P2((int)m)) + ":" + Cal.P2((int)s);
            return tenths ? r + "." + (t.Milliseconds / 100) : r;
        }

        protected override void Refresh()
        {
            if (tick == null) return;
            int cls = SizeClass, key = cls * 2 + (stopwatchMode ? 1 : 0);
            if (key != built)
            {
                built = key;
                stack.Children.Clear();
                foreach (var e in new UIElement[] { big, play, reset, modeSeg, presets, bars }) Ui.Detach(e);
                if (cls > 0)
                {
                    modeSeg.Margin = new Thickness(0, 0, 0, 8);
                    modeSeg.HorizontalAlignment = HorizontalAlignment.Left;
                    ((FrameworkElement)modeSeg).Width = 200;
                    stack.Children.Add(modeSeg);
                    presets.Margin = new Thickness(0, 0, 0, 12);
                    presets.Visibility = stopwatchMode ? Visibility.Collapsed : Visibility.Visible;
                    stack.Children.Add(presets);
                    bars.Height = cls == 2 ? 44 : 30;
                    bars.Margin = new Thickness(0, 0, 0, 12);
                    stack.Children.Add(bars);
                }
                var bottom = new DockPanel();
                var btns = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
                btns.Children.Add(play);
                btns.Children.Add(reset);
                DockPanel.SetDock(btns, Dock.Right);
                bottom.Children.Add(btns);
                big.FontSize = cls == 2 ? 52 : 44;
                big.Margin = new Thickness(0, -6, 0, 0);
                bottom.Children.Add(big);
                stack.Children.Add(bottom);
            }
            Render();
        }

        void Render()
        {
            var el = sw.Elapsed;
            double frac;
            if (stopwatchMode) { big.Text = Fmt(el, true); frac = (el.TotalSeconds % 60) / 60; }
            else
            {
                var left = total - el;
                if (left < TimeSpan.Zero) left = TimeSpan.Zero;
                big.Text = Fmt(left, false);
                frac = Math.Min(1, el.TotalMilliseconds / total.TotalMilliseconds);
            }
            big.Foreground = finished ? Ui.Orange : running ? Ui.Blue : Ui.Text1;
            double f = frac * N;
            for (int i = 0; i < N; i++)
            {
                double v = Math.Max(0, Math.Min(1, f - i));
                rects[i].Fill = v > 0 ? Ui.Blue : Ui.Ctrl;
                rects[i].Opacity = v > 0 ? 0.35 + 0.65 * v : 1;
            }
            ((TextBlock)play.Child).Text = running ? Ui.GPause : Ui.GPlay;
            sub.Text = finished ? "Time's up" : stopwatchMode ? "Stopwatch" : Fmt(total, false);
            if (collapsed) pill.Update(big.Text, frac, running, finished);
        }
    }

    // Dynamic-Island style pill for a running timer: always on top of everything, draggable, never takes focus.
    class TimerPill : Window
    {
        const int N = 10;
        static readonly List<TimerPill> shown = new List<TimerPill>();
        static DispatcherTimer pinTimer;
        static readonly Brush BlueTint = Ui.Hex("#330A84FF"), OrangeTint = Ui.Hex("#33FF9F0A"), OrangeLine = Ui.Hex("#66FF9F0A");
        readonly TimerWidget owner;
        readonly TextBlock time;
        readonly Border icon, play, card;
        readonly Rectangle[] bars = new Rectangle[N];
        readonly double wantLeft, wantTop;
        bool placed;
        IntPtr hwnd;

        public TimerPill(TimerWidget owner, double left, double top)
        {
            this.owner = owner;
            WindowStyle = WindowStyle.None; AllowsTransparency = true; Background = Brushes.Transparent; Topmost = true;
            ShowInTaskbar = false; ShowActivated = false; ResizeMode = ResizeMode.NoResize; SizeToContent = SizeToContent.WidthAndHeight;
            FontFamily = Ui.Font; UseLayoutRounding = true; Title = AppInfo.Name + " timer";
            var root = new Grid();
            root.Children.Add(new Border { Margin = new Thickness(12), CornerRadius = new CornerRadius(26), Background = Ui.Pill, Effect = new DropShadowEffect { BlurRadius = 18, ShadowDepth = 3, Direction = 270, Opacity = 0.55 } });
            card = new Border { Margin = new Thickness(12), CornerRadius = new CornerRadius(26), Background = Ui.Pill, BorderBrush = Ui.Line, BorderThickness = new Thickness(1), Padding = new Thickness(8), Cursor = Cursors.Hand };
            root.Children.Add(card);
            var row = new StackPanel { Orientation = Orientation.Horizontal };
            icon = Ui.Round(Ui.GTimer, BlueTint, Ui.Blue, 36, null);
            icon.Cursor = Cursors.Hand;
            row.Children.Add(icon);
            time = Ui.Big("00:00", 24, Ui.Text1);
            time.FontWeight = FontWeights.Bold;
            time.MinWidth = 76;
            time.Margin = new Thickness(10, -2, 10, 0);
            Typography.SetNumeralAlignment(time, FontNumeralAlignment.Tabular);
            row.Children.Add(time);
            var bp = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 10, 0) };
            for (int i = 0; i < N; i++) { bars[i] = new Rectangle { Width = 3, Height = 16, RadiusX = 1.5, RadiusY = 1.5, Margin = new Thickness(1.5, 0, 1.5, 0), Fill = Ui.Ctrl }; bp.Children.Add(bars[i]); }
            row.Children.Add(bp);
            play = Ui.Round(Ui.GPause, Ui.Blue, Ui.Text1, 36, owner.Toggle);
            row.Children.Add(play);
            card.Child = row;
            Content = root;
            wantLeft = left; wantTop = top;

            // click (not the button) = expand back into the widget; press-and-move = drag anywhere, any screen
            card.MouseLeftButtonDown += (s, e) =>
            {
                double l = Left, t = Top;
                try { DragMove(); } catch (InvalidOperationException) { }
                if (Math.Abs(Left - l) + Math.Abs(Top - t) > 2) owner.PillMoved(Left, Top);
                else owner.Expand();
            };
            SourceInitialized += delegate
            {
                hwnd = new WindowInteropHelper(this).Handle;
                Native.SetWindowLong(hwnd, Native.GWL_EXSTYLE, (Native.GetWindowLong(hwnd, Native.GWL_EXSTYLE) | Native.WS_EX_TOOLWINDOW | Native.WS_EX_NOACTIVATE) & ~Native.WS_EX_APPWINDOW);
            };
            IsVisibleChanged += delegate
            {
                if (IsVisible) { if (!shown.Contains(this)) shown.Add(this); Ui.Appear(root); Pin(); }
                else shown.Remove(this);
                if (pinTimer == null) { pinTimer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) }; pinTimer.Tick += delegate { RepinAll(); }; }
                if (shown.Count > 0) pinTimer.Start(); else pinTimer.Stop();
            };
            Closed += delegate { shown.Remove(this); if (shown.Count == 0 && pinTimer != null) pinTimer.Stop(); };
        }

        public void ShowPill()
        {
            if (!placed)
            {
                placed = true;
                var wa = SystemParameters.WorkArea;
                Width = 300; Height = 76; // estimate for the clamp; SizeToContent sets the real size
                Left = double.IsNaN(wantLeft) ? wa.Left + (wa.Width - Width) / 2 : wantLeft;
                Top = double.IsNaN(wantTop) ? wa.Top + 60 : wantTop; // below the Dynamic Island strip
                App.Clamp(this);
                SizeToContent = SizeToContent.WidthAndHeight;
            }
            Show();
            Pin();
        }

        // Plain Topmost loses to other topmost windows: re-insert at the top of the topmost band.
        void Pin()
        {
            if (hwnd == IntPtr.Zero || !IsVisible) return;
            const uint f = Native.SWP_NOMOVE | Native.SWP_NOSIZE | Native.SWP_NOACTIVATE;
            Native.SetWindowPos(hwnd, Native.HWND_TOPMOST, 0, 0, 0, 0, f);
            Native.SetWindowPos(hwnd, Native.HWND_TOP, 0, 0, 0, 0, f);
        }

        public static void RepinAll() { foreach (var p in shown.ToList()) p.Pin(); }

        public void Update(string text, double frac, bool running, bool finished)
        {
            var accent = finished ? Ui.Orange : Ui.Blue;
            time.Text = finished ? "Time's up" : text;
            time.Foreground = finished ? Ui.Orange : Ui.Text1;
            var ig = (TextBlock)icon.Child;
            ig.Text = finished ? Ui.GBell : Ui.GTimer;
            ig.Foreground = accent;
            icon.Background = finished ? OrangeTint : BlueTint;
            card.BorderBrush = finished ? OrangeLine : Ui.Line;
            play.Background = finished ? Ui.Orange : Ui.Blue;
            var pg = (TextBlock)play.Child;
            pg.Text = running ? Ui.GPause : Ui.GPlay;
            pg.Foreground = finished ? Ui.Black : Ui.Text1;
            double f = (finished ? 1 : frac) * N;
            for (int i = 0; i < N; i++)
            {
                double v = Math.Max(0, Math.Min(1, f - i));
                bars[i].Fill = v > 0 ? accent : Ui.Ctrl;
                bars[i].Opacity = v > 0 ? 0.35 + 0.65 * v : 1;
            }
        }
    }

    class QuickWidget : Widget
    {
        public QuickWidget() : base("quick", "", Ui.Purple, "", new[] { new Size(88, 88), new Size(88, 88), new Size(88, 88) }, true)
        {
            Pill.Background = new LinearGradientBrush((Color)ColorConverter.ConvertFromString("#D07CFF"), (Color)ColorConverter.ConvertFromString("#8F3BD9"), 45);
            Pill.BorderBrush = Ui.Hex("#40FFFFFF");
            Pill.Cursor = Cursors.Hand;
            var g = new Grid();
            g.Children.Add(Ui.I(Ui.GBolt, 24, Brushes.White));
            g.Children.Add(dot);
            Pill.Child = g;
            Pill.MouseEnter += delegate { Pill.Opacity = 0.9; };
            Pill.MouseLeave += delegate { Pill.Opacity = 1; };
            Action upd = UpdateDot;
            Sync.StatusChanged += upd;
            Closed += delegate { Sync.StatusChanged -= upd; };
            UpdateDot();
        }

        // sync state at a glance: green synced, blue syncing, orange offline, none when signed out
        readonly Ellipse dot = new Ellipse { Width = 12, Height = 12, HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Top, Margin = new Thickness(0, 6, 6, 0), Stroke = Ui.Pill, StrokeThickness = 2 };

        void UpdateDot()
        {
            dot.Visibility = Sync.On ? Visibility.Visible : Visibility.Collapsed;
            dot.Fill = Sync.Busy ? Ui.Blue : Sync.Offline ? Ui.Orange : Ui.Green;
        }

        protected override void OnClick()
        {
            var sp = new StackPanel();
            sp.Children.Add(Ui.MenuRow(Ui.GNote, "New note", Ui.Yellow, () => ((NotesWidget)App.Open("notes")).NewNote()));
            sp.Children.Add(Ui.MenuRow(Ui.GCalendar, "Calendar", Ui.Red, () => App.Open("calendar")));
            sp.Children.Add(Ui.MenuRow(Ui.GTodo, "New task", Ui.Green, () => ((TodoWidget)App.Open("todo")).FocusInput()));
            sp.Children.Add(Ui.MenuRow(Ui.GEdit, "Quick capture", Ui.Purple, Capture));
            sp.Children.Add(Ui.MenuRow(Ui.GSearch, "Search", Ui.Blue, Search));
            sp.Children.Add(Ui.Separator());
            sp.Children.Add(Ui.MenuRow(Ui.GWidgets, "Widget panel", Ui.Text2, WidgetPanel.Toggle));
            Sheet.Show(Pill, sp, 220, false);
        }

        void Capture()
        {
            var sp = new StackPanel { Margin = new Thickness(6) };
            sp.Children.Add(Ui.Caption("Quick capture"));
            TextBox tb;
            var box = Ui.Input("Type anything…  (Ctrl+Enter to save)", out tb, true, 14);
            box.Height = 110;
            sp.Children.Add(box);
            Action save = () =>
            {
                var v = tb.Text.Trim();
                if (v != "") Store.Add("notes", NotesWidget.NoteDict("Quick capture", v));
                Sheet.Dismiss();
            };
            tb.KeyDown += (s, e) => { if (e.Key == Key.Enter && Keyboard.Modifiers == ModifierKeys.Control) { e.Handled = true; save(); } };
            var chip = Ui.Chip("Save", Ui.Purple, Brushes.White, save);
            chip.HorizontalAlignment = HorizontalAlignment.Right;
            chip.Margin = new Thickness(0, 8, 0, 0);
            sp.Children.Add(chip);
            Sheet.Show(Pill, sp, 340, false);
            Dispatcher.BeginInvoke(new Action(() => tb.Focus()), DispatcherPriority.Input);
        }

        class Hit { public string Glyph, Title, Sub; public Brush Color; public Action Go; }

        static List<Hit> Find(string q)
        {
            var hits = new List<Hit>();
            q = Store.Norm(q.Trim());
            if (q == "") return hits;
            foreach (var n in Store.All("notes"))
                if (Store.Norm(Store.S(n, "title") + "\n" + Store.S(n, "text")).Contains(q))
                {
                    var t = Store.S(n, "title").Trim();
                    hits.Add(new Hit { Glyph = Ui.GNote, Color = Ui.Yellow, Title = t == "" ? "Untitled" : t, Sub = "Note", Go = () => ((NotesWidget)App.Open("notes")).OpenNote(n) });
                }
            foreach (var t in Store.All("tasks"))
                if (Store.Norm(Store.S(t, "title")).Contains(q))
                    hits.Add(new Hit { Glyph = Ui.GTodo, Color = Ui.Green, Title = Store.S(t, "title"), Sub = Store.B(t, "done") ? "Task · done" : "Task", Go = () => App.Open("todo") });
            foreach (var r in Store.All("reminders"))
                if (Store.Norm(Store.S(r, "title")).Contains(q))
                {
                    var when = Cal.Local(Store.L(r, "at"));
                    hits.Add(new Hit { Glyph = Ui.GBell, Color = Ui.Orange, Title = Store.S(r, "title"), Sub = "Reminder · " + Cal.Long(when) + " " + Cal.Clock(when), Go = () => App.Open("reminders") });
                }
            foreach (var d in Store.All("days"))
                if (Store.Norm(Store.S(d, "text")).Contains(q))
                {
                    var date = Cal.ParseIso(Store.Get(d, "date"));
                    if (!date.HasValue) continue;
                    var dt = date.Value;
                    hits.Add(new Hit { Glyph = Ui.GCalendar, Color = Ui.Red, Title = Store.S(d, "text").Trim().Split('\n')[0], Sub = "Day · " + Cal.Long(dt), Go = () => ((CalendarWidget)App.Open("calendar")).SelectDay(dt) });
                }
            return hits;
        }

        void Search()
        {
            var sp = new StackPanel { Margin = new Thickness(6) };
            TextBox tb;
            var box = Ui.Input("Search notes, tasks, reminders, days", out tb, false, 14);
            box.Margin = new Thickness(0, 0, 0, 8);
            sp.Children.Add(box);
            var results = new StackPanel();
            var scroll = Ui.Scroll(results);
            scroll.MaxHeight = 360;
            sp.Children.Add(scroll);
            tb.TextChanged += delegate
            {
                results.Children.Clear();
                if (tb.Text.Trim() == "") return;
                var hits = Find(tb.Text);
                if (hits.Count == 0) { results.Children.Add(Ui.Empty("Nothing found.")); return; }
                foreach (var h in hits.Take(40))
                {
                    var hit = h;
                    var dp = new DockPanel();
                    var ic = Ui.I(h.Glyph, 14, h.Color);
                    ic.Width = 24;
                    ic.VerticalAlignment = VerticalAlignment.Top;
                    ic.Margin = new Thickness(0, 3, 0, 0);
                    DockPanel.SetDock(ic, Dock.Left);
                    dp.Children.Add(ic);
                    var st = new StackPanel { Margin = new Thickness(8, 0, 0, 0) };
                    st.Children.Add(Ui.U(h.Title, 13, Ui.Text1, FontWeights.SemiBold));
                    st.Children.Add(Ui.T(h.Sub, 11, Ui.Text2));
                    dp.Children.Add(st);
                    var row = Ui.Btn(dp, null, () => { Sheet.Dismiss(); Dispatcher.BeginInvoke(hit.Go, DispatcherPriority.Background); });
                    row.CornerRadius = new CornerRadius(10);
                    row.Padding = new Thickness(8, 6, 8, 6);
                    results.Children.Add(row);
                }
            };
            Sheet.Show(Pill, sp, 360, false);
            Dispatcher.BeginInvoke(new Action(() => tb.Focus()), DispatcherPriority.Input);
        }
    }

    // Dynamic-Island style alarm pill, top-center of the primary screen, topmost.
    class AlarmWindow : Window
    {
        public AlarmWindow(Item r, int slot)
        {
            WindowStyle = WindowStyle.None; AllowsTransparency = true; Background = Brushes.Transparent; Topmost = true;
            ShowInTaskbar = false; ShowActivated = false; ResizeMode = ResizeMode.NoResize; Width = 480; SizeToContent = SizeToContent.Height;
            FontFamily = Ui.Font; UseLayoutRounding = true; Title = AppInfo.Name;
            var root = new Grid();
            root.Children.Add(new Border { Margin = new Thickness(12), CornerRadius = new CornerRadius(30), Background = Ui.Pill, Effect = new DropShadowEffect { BlurRadius = 28, ShadowDepth = 4, Direction = 270, Opacity = 0.6 } });
            var pill = new Border { Margin = new Thickness(12), CornerRadius = new CornerRadius(30), Background = Ui.Pill, BorderBrush = Ui.Hex("#4DFF9F0A"), BorderThickness = new Thickness(1), Padding = new Thickness(12, 12, 14, 12) };
            root.Children.Add(pill);
            var dp = new DockPanel();
            var bell = Ui.Round(Ui.GBell, Ui.Orange, Ui.Black, 44, null);
            bell.Cursor = Cursors.Arrow;
            bell.Child.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(1, 0.35, TimeSpan.FromMilliseconds(600)) { AutoReverse = true, RepeatBehavior = RepeatBehavior.Forever });
            DockPanel.SetDock(bell, Dock.Left);
            dp.Children.Add(bell);
            var btns = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
            var snooze = Ui.Chip("Snooze 10 min", Ui.Ctrl, Ui.Text1, () => { Store.Set(r, "at", Cal.NowMs() + 10 * 60 * 1000); Close(); });
            snooze.Margin = new Thickness(0, 0, 8, 0);
            btns.Children.Add(snooze);
            btns.Children.Add(Ui.Chip("Done", Ui.Orange, Ui.Black, () => { Store.Set(r, "done", true); Close(); }));
            DockPanel.SetDock(btns, Dock.Right);
            dp.Children.Add(btns);
            var st = new StackPanel { Margin = new Thickness(12, 0, 12, 0), VerticalAlignment = VerticalAlignment.Center };
            st.Children.Add(Ui.T("Reminder  ·  " + Cal.Clock(Cal.Local(Store.L(r, "at"))), 12, Ui.Orange, FontWeights.SemiBold));
            st.Children.Add(Ui.U(Store.S(r, "title"), 16, Ui.Text1, FontWeights.SemiBold));
            dp.Children.Add(st);
            pill.Child = dp;
            Content = root;
            var wa = SystemParameters.WorkArea;
            Left = wa.Left + (wa.Width - Width) / 2;
            Top = wa.Top + 4 + slot * 88;
            Loaded += delegate { Ui.Appear(root); };
        }
    }
}
