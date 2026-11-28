using System;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Effects;
using System.Windows.Shapes;

namespace Islet
{
    // The widget panel: one row per widget kind (+ the timer pill) with an on/off switch. Ctrl+Alt+W / tray click.
    class WidgetPanel : Window
    {
        static WidgetPanel open;
        static readonly string[] Glyphs = { Ui.GTodo, Ui.GNote, Ui.GCalendar, Ui.GBell, Ui.GTimer, Ui.GBolt };
        static readonly Brush[] Accents = { Ui.Green, Ui.Yellow, Ui.Red, Ui.Orange, Ui.Blue, Ui.Purple };
        readonly StackPanel rows = new StackPanel();
        bool closing;

        public static void Toggle()
        {
            if (open != null) { open.CloseIt(); return; }
            open = new WidgetPanel();
            open.Show();
            open.Activate();
        }

        WidgetPanel()
        {
            WindowStyle = WindowStyle.None; AllowsTransparency = true; Background = Brushes.Transparent; ResizeMode = ResizeMode.NoResize;
            Topmost = true; ShowInTaskbar = false; Width = 360; SizeToContent = SizeToContent.Height;
            FontFamily = Ui.Font; UseLayoutRounding = true; Title = AppInfo.Name + " widgets";
            var root = new Grid();
            root.Children.Add(new Border { Margin = new Thickness(12), CornerRadius = new CornerRadius(28), Background = Ui.Pill, Effect = new DropShadowEffect { BlurRadius = 28, ShadowDepth = 4, Direction = 270, Opacity = 0.55 } });
            var pill = new Border { Margin = new Thickness(12), CornerRadius = new CornerRadius(28), Background = Ui.Pill, BorderBrush = Ui.Line, BorderThickness = new Thickness(1), Padding = new Thickness(18, 16, 18, 16) };
            root.Children.Add(pill);
            var dock = new DockPanel();
            var head = new DockPanel { Margin = new Thickness(4, 0, 0, 10) };
            var close = Ui.Round(Ui.GClose, Ui.Ctrl, Ui.Text1, 28, CloseIt);
            DockPanel.SetDock(close, Dock.Right);
            head.Children.Add(close);
            var ht = new StackPanel();
            ht.Children.Add(Ui.Big("Widgets", 20, Ui.Text1));
            ht.Children.Add(Ui.T("Choose what's on your desktop  ·  Ctrl+Alt+W", 12, Ui.Text2));
            head.Children.Add(ht);
            DockPanel.SetDock(head, Dock.Top);
            dock.Children.Add(head);
            dock.Children.Add(rows);
            pill.Child = dock;
            pill.MouseLeftButtonDown += (s, e) => { try { DragMove(); } catch (InvalidOperationException) { } };
            Content = root;
            Build();
            var wa = SystemParameters.WorkArea;
            Left = wa.Right - Width - 4;
            Top = wa.Bottom - 520;
            Loaded += delegate { Top = wa.Bottom - ActualHeight - 4; Ui.Appear(root); };
            Deactivated += delegate { CloseIt(); };
            PreviewKeyDown += (s, e) => { if (e.Key == Key.Escape) CloseIt(); };
            Closed += delegate { if (open == this) open = null; };
        }

        void CloseIt()
        {
            if (closing) return;
            closing = true;
            Close();
        }

        void Build()
        {
            rows.Children.Clear();
            for (int i = 0; i < App.Kinds.Length; i++)
            {
                var kind = App.Kinds[i];
                int n = App.Count(kind);
                var add = Ui.Round(Ui.GAdd, null, Ui.Text2, 28, () => { App.AddWidget(kind); Build(); });
                add.ToolTip = "Add another " + App.Names[i] + " widget";
                rows.Children.Add(Row(Glyphs[i], Accents[i], App.Names[i], n > 1 ? n + " on screen" : null, add, App.KindOn(kind), on => { App.SetKind(kind, on); Build(); }));
            }
            rows.Children.Add(Ui.Separator());
            rows.Children.Add(Row(Ui.GTimer, Ui.Blue, "Timer pill", "Running timers float above everything", null, Settings.TimerPill, on => { App.SetTimerPill(on); Build(); }));
            rows.Children.Add(Ui.Separator());
            var acc = Row("", Ui.Text2, "Account & sync", Sync.Status, null, false, null);
            var btn = Ui.Btn(acc, null, () => { CloseIt(); AccountWindow.ShowIt(); });
            btn.CornerRadius = new CornerRadius(14);
            rows.Children.Add(btn);
        }

        static FrameworkElement Row(string glyph, Brush accent, string name, string sub, FrameworkElement extra, bool on, Action<bool> set)
        {
            var dp = new DockPanel { Margin = new Thickness(0, 3, 0, 3) };
            var ic = new Border { Width = 32, Height = 32, CornerRadius = new CornerRadius(16), Background = Ui.Surface, Child = Ui.I(glyph, 14, accent) };
            DockPanel.SetDock(ic, Dock.Left);
            dp.Children.Add(ic);
            if (set != null)
            {
                var sw = Switch(on, set);
                DockPanel.SetDock(sw, Dock.Right);
                dp.Children.Add(sw);
            }
            if (extra != null) { extra.Margin = new Thickness(0, 0, 8, 0); DockPanel.SetDock(extra, Dock.Right); dp.Children.Add(extra); }
            var st = new StackPanel { Margin = new Thickness(12, 0, 8, 0), VerticalAlignment = VerticalAlignment.Center };
            st.Children.Add(Ui.T(name, 14, Ui.Text1, FontWeights.SemiBold));
            if (sub != null) st.Children.Add(Ui.T(sub, 11, Ui.Text2));
            dp.Children.Add(st);
            return new Border { Padding = new Thickness(6, 4, 6, 4), CornerRadius = new CornerRadius(14), Child = dp };
        }

        // iOS-style switch: green when on.
        static FrameworkElement Switch(bool on, Action<bool> set)
        {
            var knob = new Ellipse { Width = 20, Height = 20, Fill = Brushes.White, HorizontalAlignment = on ? HorizontalAlignment.Right : HorizontalAlignment.Left, Margin = new Thickness(3) };
            var b = new Border { Width = 46, Height = 26, CornerRadius = new CornerRadius(13), Background = on ? Ui.Green : Ui.Ctrl2, Child = knob, Cursor = Cursors.Hand, VerticalAlignment = VerticalAlignment.Center };
            b.MouseLeftButtonDown += (s, e) => e.Handled = true;
            b.MouseLeftButtonUp += (s, e) => { e.Handled = true; set(!on); };
            return b;
        }
    }
}
