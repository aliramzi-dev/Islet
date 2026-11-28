using System;
using System.Collections.Generic;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Interop;
using System.Windows.Markup;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Effects;
using System.Windows.Shapes;
using System.Windows.Threading;

namespace Islet
{
    static class Ui
    {
        public static FontFamily Font = new FontFamily("Segoe UI"), Display = new FontFamily("Segoe UI");
        public static readonly FontFamily IconFont = new FontFamily("Segoe Fluent Icons, Segoe MDL2 Assets");

        public static Brush Hex(string h) { var b = new SolidColorBrush((Color)ColorConverter.ConvertFromString(h)); b.Freeze(); return b; }
        public static readonly Brush Pill = Hex("#0B0B0C"), Surface = Hex("#1C1C1E"), Ctrl = Hex("#2C2C2E"), Ctrl2 = Hex("#3A3A3C"),
            Text1 = Hex("#F5F5F7"), Text2 = Hex("#8E8E93"), Text3 = Hex("#48484A"), Line = Hex("#14FFFFFF"), LineHover = Hex("#29FFFFFF"),
            Hover = Hex("#14FFFFFF"), Focus = Hex("#8C0A84FF"), Black = Hex("#000000"),
            Yellow = Hex("#FFD60A"), Green = Hex("#30D158"), Red = Hex("#FF453A"), Orange = Hex("#FF9F0A"), Blue = Hex("#0A84FF"), Purple = Hex("#BF5AF2");

        // glyphs (Segoe Fluent Icons / MDL2)
        public const string GAdd = "", GDelete = "", GClose = "", GCheck = "", GPin = "", GBack = "",
            GLeft = "", GRight = "", GCalendar = "", GSearch = "", GPlay = "", GPause = "",
            GReset = "", GNote = "", GTodo = "", GBell = "", GTimer = "", GBolt = "", GEdit = "", GWidgets = "";

        public static void InitFonts()
        {
            try
            {
                string dir = System.IO.Path.Combine(AppInfo.CacheDir, "fonts");
                Directory.CreateDirectory(dir);
                var asm = Assembly.GetExecutingAssembly();
                foreach (var name in asm.GetManifestResourceNames())
                {
                    if (!name.EndsWith(".ttf")) continue;
                    string path = System.IO.Path.Combine(dir, name);
                    using (var s = asm.GetManifestResourceStream(name))
                        if (!File.Exists(path) || new FileInfo(path).Length != s.Length)
                            using (var f = File.Create(path)) s.CopyTo(f);
                }
                var baseUri = new Uri(dir + "\\");
                // Latin UI in Segoe UI Variable; Vazirmatn picks up Persian/Arabic glyphs the user types.
                Font = new FontFamily(baseUri, "Segoe UI Variable Text, ./#Vazirmatn, Segoe UI");
                Display = new FontFamily(baseUri, "Segoe UI Variable Display, ./#Vazirmatn, Segoe UI");
            }
            catch (Exception ex) { App.Log(ex); }
        }

        public static bool Rtl(string s)
        {
            foreach (char c in s ?? "")
            {
                if ((c >= '֐' && c <= 'ࣿ') || (c >= 'יִ' && c <= 'ﻼ')) return true;
                if (char.IsLetter(c)) return false;
            }
            return false;
        }

        public static TextBlock T(string s, double size, Brush fg, FontWeight w)
        {
            return new TextBlock { Text = s, FontSize = size, Foreground = fg, FontWeight = w, FontFamily = Font, TextTrimming = TextTrimming.CharacterEllipsis, VerticalAlignment = VerticalAlignment.Center };
        }
        public static TextBlock T(string s, double size, Brush fg) { return T(s, size, fg, FontWeights.Normal); }

        // user content: may be Persian, so direction follows the text
        public static TextBlock U(string s, double size, Brush fg, FontWeight w)
        {
            var t = T(s, size, fg, w);
            t.FlowDirection = Rtl(s) ? FlowDirection.RightToLeft : FlowDirection.LeftToRight;
            return t;
        }

        public static TextBlock Big(string s, double size, Brush fg)
        {
            var t = T(s, size, fg, FontWeights.SemiBold);
            t.FontFamily = Display;
            return t;
        }

        public static TextBlock I(string g, double size, Brush fg)
        {
            return new TextBlock { Text = g, FontFamily = IconFont, FontSize = size, Foreground = fg, VerticalAlignment = VerticalAlignment.Center, HorizontalAlignment = HorizontalAlignment.Center };
        }

        static void Scale(UIElement e, double to)
        {
            var st = e.RenderTransform as ScaleTransform;
            if (st == null) return;
            var a = new DoubleAnimation(to, TimeSpan.FromMilliseconds(90));
            st.BeginAnimation(ScaleTransform.ScaleXProperty, a);
            st.BeginAnimation(ScaleTransform.ScaleYProperty, a);
        }

        // Every clickable thing: hover (lighten), pressed (shrink), click on release.
        public static Border Btn(UIElement child, Brush bg, Action click)
        {
            bool ghost = bg == null;
            var b = new Border { Background = ghost ? Brushes.Transparent : bg, Child = child, Cursor = Cursors.Hand, RenderTransformOrigin = new Point(0.5, 0.5), RenderTransform = new ScaleTransform(1, 1) };
            b.MouseEnter += delegate { if (ghost) b.Background = Hover; else b.Opacity = 0.86; };
            b.MouseLeave += delegate { if (ghost) b.Background = Brushes.Transparent; b.Opacity = 1; Scale(b, 1); };
            b.MouseLeftButtonDown += (s, e) => { e.Handled = true; Scale(b, 0.94); };
            b.MouseLeftButtonUp += (s, e) => { e.Handled = true; Scale(b, 1); if (click != null) click(); };
            return b;
        }

        public static Border Round(string glyph, Brush bg, Brush fg, double size, Action click)
        {
            var b = Btn(I(glyph, Math.Round(size * 0.4), fg), bg, click);
            b.Width = size; b.Height = size; b.CornerRadius = new CornerRadius(size / 2);
            return b;
        }

        public static Border Chip(string text, Brush bg, Brush fg, Action click)
        {
            var t = T(text, 13, fg, FontWeights.SemiBold);
            t.HorizontalAlignment = HorizontalAlignment.Center;
            var b = Btn(t, bg, click);
            b.Padding = new Thickness(12, 5, 12, 6);
            b.CornerRadius = new CornerRadius(14);
            return b;
        }

        public static FrameworkElement Empty(string text)
        {
            var t = T(text, 13, Text2);
            t.HorizontalAlignment = HorizontalAlignment.Center;
            t.Margin = new Thickness(8, 16, 8, 16);
            t.TextWrapping = TextWrapping.Wrap;
            t.TextAlignment = TextAlignment.Center;
            return t;
        }

        public static Border Input(string hint, out TextBox tb, bool multi, double size)
        {
            var box = new TextBox
            {
                Background = Brushes.Transparent, BorderThickness = new Thickness(0), Foreground = Text1, CaretBrush = Text1,
                SelectionBrush = Blue, FontFamily = Font, FontSize = size, Padding = new Thickness(0), VerticalContentAlignment = VerticalAlignment.Center
            };
            if (multi)
            {
                box.AcceptsReturn = true;
                box.TextWrapping = TextWrapping.Wrap;
                box.VerticalContentAlignment = VerticalAlignment.Top;
                box.VerticalScrollBarVisibility = ScrollBarVisibility.Hidden;
            }
            var hint2 = T(hint, size, Text3);
            hint2.IsHitTestVisible = false;
            hint2.VerticalAlignment = multi ? VerticalAlignment.Top : VerticalAlignment.Center;
            hint2.Margin = new Thickness(2, 0, 2, 0);
            var g = new Grid();
            g.Children.Add(hint2);
            g.Children.Add(box);
            var wrap = new Border { Background = Surface, CornerRadius = new CornerRadius(12), BorderThickness = new Thickness(1), BorderBrush = Line, Padding = new Thickness(12, 7, 12, 7), Child = g, Cursor = Cursors.IBeam };
            box.TextChanged += delegate
            {
                hint2.Visibility = box.Text.Length == 0 ? Visibility.Visible : Visibility.Hidden;
                box.FlowDirection = Rtl(box.Text) ? FlowDirection.RightToLeft : FlowDirection.LeftToRight;
            };
            wrap.MouseEnter += delegate { if (!box.IsKeyboardFocused) wrap.BorderBrush = LineHover; };
            wrap.MouseLeave += delegate { if (!box.IsKeyboardFocused) wrap.BorderBrush = Line; };
            box.GotKeyboardFocus += delegate { wrap.BorderBrush = Focus; };
            box.LostKeyboardFocus += delegate { wrap.BorderBrush = wrap.IsMouseOver ? LineHover : Line; };
            wrap.MouseLeftButtonDown += (s, e) => { box.Focus(); e.Handled = true; };
            box.ContextMenuOpening += (s, e) => { e.Handled = true; EditMenu(box); };
            tb = box;
            return wrap;
        }

        static void EditMenu(TextBox box)
        {
            var sp = new StackPanel();
            sp.Children.Add(MenuRow("", "Cut", Text2, box.Cut));
            sp.Children.Add(MenuRow("", "Copy", Text2, box.Copy));
            sp.Children.Add(MenuRow("", "Paste", Text2, box.Paste));
            sp.Children.Add(MenuRow("", "Select all", Text2, box.SelectAll));
            Sheet.Show(box, sp, 200, true);
        }

        static ControlTemplate scrollTemplate;
        public static ScrollViewer Scroll(UIElement content)
        {
            if (scrollTemplate == null)
                scrollTemplate = (ControlTemplate)XamlReader.Parse(
@"<ControlTemplate xmlns='http://schemas.microsoft.com/winfx/2006/xaml/presentation' xmlns:x='http://schemas.microsoft.com/winfx/2006/xaml' TargetType='ScrollViewer'>
  <Grid Background='{TemplateBinding Background}'>
    <ScrollContentPresenter CanContentScroll='{TemplateBinding CanContentScroll}'/>
    <ScrollBar x:Name='PART_VerticalScrollBar' HorizontalAlignment='Right' Width='6' Margin='0,2,-10,2' Opacity='0'
      Maximum='{TemplateBinding ScrollableHeight}' ViewportSize='{TemplateBinding ViewportHeight}'
      Value='{Binding VerticalOffset, Mode=OneWay, RelativeSource={RelativeSource TemplatedParent}}'
      Visibility='{TemplateBinding ComputedVerticalScrollBarVisibility}'>
      <ScrollBar.Template>
        <ControlTemplate TargetType='ScrollBar'>
          <Track x:Name='PART_Track' IsDirectionReversed='True'>
            <Track.Thumb><Thumb><Thumb.Template><ControlTemplate TargetType='Thumb'><Border CornerRadius='3' Background='#66FFFFFF'/></ControlTemplate></Thumb.Template></Thumb></Track.Thumb>
          </Track>
        </ControlTemplate>
      </ScrollBar.Template>
    </ScrollBar>
  </Grid>
  <ControlTemplate.Triggers>
    <Trigger Property='IsMouseOver' Value='True'><Setter TargetName='PART_VerticalScrollBar' Property='Opacity' Value='1'/></Trigger>
  </ControlTemplate.Triggers>
</ControlTemplate>");
            return new ScrollViewer { Template = scrollTemplate, VerticalScrollBarVisibility = ScrollBarVisibility.Auto, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled, Content = content, Focusable = false };
        }

        public static void Appear(FrameworkElement el)
        {
            var st = new ScaleTransform(0.96, 0.96);
            el.RenderTransformOrigin = new Point(0.5, 0.5);
            el.RenderTransform = st;
            var ease = new CubicEase { EasingMode = EasingMode.EaseOut };
            var d = TimeSpan.FromMilliseconds(150);
            el.BeginAnimation(UIElement.OpacityProperty, new DoubleAnimation(0, 1, d) { EasingFunction = ease });
            st.BeginAnimation(ScaleTransform.ScaleXProperty, new DoubleAnimation(0.96, 1, d) { EasingFunction = ease });
            st.BeginAnimation(ScaleTransform.ScaleYProperty, new DoubleAnimation(0.96, 1, d) { EasingFunction = ease });
        }

        public static void Detach(UIElement e)
        {
            var p = VisualTreeHelper.GetParent(e);
            var panel = p as Panel;
            if (panel != null) panel.Children.Remove(e);
            var dec = p as Decorator;
            if (dec != null) dec.Child = null;
            var cc = p as ContentPresenter;
            if (cc != null) cc.Content = null;
        }

        public static FrameworkElement MenuRow(string glyph, string text, Brush iconColor, Action act)
        {
            var dp = new DockPanel();
            var ic = I(glyph, 14, iconColor);
            ic.Width = 24;
            DockPanel.SetDock(ic, Dock.Left);
            dp.Children.Add(ic);
            var t = T(text, 13, iconColor == Red ? Red : Text1);
            t.Margin = new Thickness(8, 0, 0, 0);
            dp.Children.Add(t);
            var b = Btn(dp, null, () => { Sheet.Dismiss(); Dispatcher.CurrentDispatcher.BeginInvoke(act, DispatcherPriority.Background); });
            b.Padding = new Thickness(8, 7, 8, 7);
            b.CornerRadius = new CornerRadius(10);
            return b;
        }

        public static FrameworkElement Caption(string text)
        {
            var t = T(text, 11, Text2, FontWeights.SemiBold);
            t.Margin = new Thickness(8, 8, 8, 4);
            return t;
        }

        public static FrameworkElement Separator()
        {
            return new Border { Height = 1, Background = Line, Margin = new Thickness(4, 6, 4, 6) };
        }

        // Segmented control: stays open, updates selection in place.
        public static FrameworkElement Segmented(string[] labels, int selected, Action<int> pick)
        {
            var g = new UniformGrid { Rows = 1 };
            var host = new Border { Background = Surface, CornerRadius = new CornerRadius(10), Padding = new Thickness(2), Margin = new Thickness(4, 0, 4, 4), Child = g };
            Action<int> build = null;
            build = sel =>
            {
                g.Children.Clear();
                for (int i = 0; i < labels.Length; i++)
                {
                    int idx = i;
                    var t = T(labels[i], 12, i == sel ? Text1 : Text2, i == sel ? FontWeights.SemiBold : FontWeights.Normal);
                    t.HorizontalAlignment = HorizontalAlignment.Center;
                    var b = Btn(t, i == sel ? Ctrl2 : null, () => { pick(idx); build(idx); });
                    b.CornerRadius = new CornerRadius(8);
                    b.Padding = new Thickness(4, 5, 4, 6);
                    g.Children.Add(b);
                }
            };
            build(selected);
            return host;
        }

        public static Rect WorkAreaDip(Point devicePt, Matrix fromDevice)
        {
            var wa = System.Windows.Forms.Screen.FromPoint(new System.Drawing.Point((int)devicePt.X, (int)devicePt.Y)).WorkingArea;
            var a = fromDevice.Transform(new Point(wa.Left, wa.Top));
            var b = fromDevice.Transform(new Point(wa.Right, wa.Bottom));
            return new Rect(a, b);
        }

        public static bool InTextBox(object src)
        {
            var d = src as DependencyObject;
            while (d != null)
            {
                if (d is TextBox) return true;
                d = d is Visual ? VisualTreeHelper.GetParent(d) : LogicalTreeHelper.GetParent(d);
            }
            return false;
        }
    }

    // Transient dark popover (menus, pickers, search). One open at a time; closes on focus loss / Esc.
    class Sheet : Window
    {
        static Sheet open;
        bool closing;
        public readonly Border Card;

        Sheet(UIElement content, double width)
        {
            WindowStyle = WindowStyle.None; AllowsTransparency = true; Background = Brushes.Transparent; ShowInTaskbar = false;
            Topmost = true; ResizeMode = ResizeMode.NoResize; SizeToContent = SizeToContent.Height; Width = width;
            FontFamily = Ui.Font; UseLayoutRounding = true;
            var root = new Grid();
            root.Children.Add(new Border { Margin = new Thickness(10), CornerRadius = new CornerRadius(18), Background = Ui.Surface, Effect = new DropShadowEffect { BlurRadius = 24, ShadowDepth = 4, Direction = 270, Opacity = 0.55 } });
            Card = new Border { Margin = new Thickness(10), CornerRadius = new CornerRadius(18), Background = Ui.Surface, BorderBrush = Ui.LineHover, BorderThickness = new Thickness(1), Padding = new Thickness(6), Child = content };
            root.Children.Add(Card);
            Content = root;
            Deactivated += delegate { Close2(); };
            PreviewKeyDown += (s, e) => { if (e.Key == Key.Escape) Close2(); };
            Loaded += delegate { Ui.Appear(root); };
        }

        void Close2()
        {
            if (closing) return;
            closing = true;
            if (open == this) open = null;
            Close();
        }

        public static void Dismiss() { if (open != null) open.Close2(); }

        public static Sheet Show(FrameworkElement anchor, UIElement content, double width, bool atMouse)
        {
            Dismiss();
            var src = PresentationSource.FromVisual(anchor);
            if (src == null) return null;
            var m = src.CompositionTarget.TransformFromDevice;
            Point dev = atMouse ? anchor.PointToScreen(Mouse.GetPosition(anchor)) : anchor.PointToScreen(new Point(0, anchor.ActualHeight));
            double anchorTop = m.Transform(anchor.PointToScreen(new Point(0, 0))).Y;
            var p = m.Transform(dev);
            var s = new Sheet(content, width);
            s.Left = p.X - 10;
            s.Top = p.Y - 4;
            s.Owner = Window.GetWindow(anchor);
            s.Loaded += delegate
            {
                var wa = Ui.WorkAreaDip(dev, m);
                if (s.Left + s.ActualWidth > wa.Right) s.Left = wa.Right - s.ActualWidth;
                if (s.Left < wa.Left) s.Left = wa.Left;
                if (s.Top + s.ActualHeight > wa.Bottom) s.Top = Math.Max(wa.Top, (atMouse ? p.Y : anchorTop) - s.ActualHeight + 4);
            };
            open = s;
            s.Show();
            s.Activate();
            return s;
        }
    }

    // Month grid in the current calendar system (Gregorian or Persian), today ringed in red, optional dots.
    class MonthGrid : StackPanel
    {
        DateTime shown;
        public DateTime Selected;
        readonly Action<DateTime> pick;
        readonly Func<DateTime, Brush> dot;
        readonly TextBlock title;
        readonly UniformGrid heads = new UniformGrid { Columns = 7 }, days = new UniformGrid { Columns = 7 };

        public MonthGrid(DateTime sel, Action<DateTime> pick, Func<DateTime, Brush> dot)
        {
            Selected = sel.Date; shown = sel.Date; this.pick = pick; this.dot = dot;
            var head = new DockPanel { Margin = new Thickness(4, 0, 0, 8) };
            var nav = new StackPanel { Orientation = Orientation.Horizontal };
            nav.Children.Add(Ui.Round(Ui.GLeft, null, Ui.Text2, 28, () => Shift(-1)));
            nav.Children.Add(Ui.Round(Ui.GRight, null, Ui.Text2, 28, () => Shift(1)));
            DockPanel.SetDock(nav, Dock.Right);
            head.Children.Add(nav);
            title = Ui.Big("", 16, Ui.Text1);
            var tb = Ui.Btn(title, null, () => Go(DateTime.Today));
            tb.HorizontalAlignment = HorizontalAlignment.Left;
            tb.CornerRadius = new CornerRadius(8);
            tb.Padding = new Thickness(4, 0, 4, 2);
            head.Children.Add(tb);
            Children.Add(head);
            Children.Add(heads);
            Children.Add(days);
            Build();
        }

        public void Go(DateTime d) { Selected = d.Date; shown = d.Date; Build(); }

        void Shift(int k)
        {
            int y, m, d;
            Cal.Ymd(shown, out y, out m, out d);
            m += k;
            if (m > 12) { m = 1; y++; }
            if (m < 1) { m = 12; y--; }
            shown = Cal.Date(y, m, 1);
            Build();
        }

        public void Build()
        {
            int y, m, d0;
            Cal.Ymd(shown, out y, out m, out d0);
            title.Text = Cal.MonthName(m) + " " + Cal.N(y);
            heads.Children.Clear();
            for (int i = 0; i < 7; i++)
            {
                var t = Ui.T(Cal.WeekdayShort((Cal.WeekStart + i) % 7), 11, Ui.Text2, FontWeights.SemiBold);
                t.HorizontalAlignment = HorizontalAlignment.Center;
                t.Margin = new Thickness(0, 0, 0, 4);
                heads.Children.Add(t);
            }
            days.Children.Clear();
            var first = Cal.Date(y, m, 1);
            for (int i = Cal.Column(first); i > 0; i--) days.Children.Add(new Border());
            int n = Cal.MonthLength(y, m);
            var today = DateTime.Today;
            for (int i = 0; i < n; i++)
            {
                var date = first.AddDays(i);
                bool isSel = date == Selected, isToday = date == today;
                var num = Ui.T(Cal.N(i + 1), 13, isToday ? Ui.Red : Ui.Text1, isToday || isSel ? FontWeights.SemiBold : FontWeights.Normal);
                num.HorizontalAlignment = HorizontalAlignment.Center;
                var st = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
                st.Children.Add(num);
                var dc = dot == null ? null : dot(date);
                st.Children.Add(new Ellipse { Width = 4, Height = 4, Fill = dc ?? Brushes.Transparent, Margin = new Thickness(0, 1, 0, 0) });
                var c = Ui.Btn(st, isSel ? Ui.Ctrl2 : null, () => { Selected = date; Build(); if (pick != null) pick(date); });
                c.Width = 32; c.Height = 32; c.CornerRadius = new CornerRadius(16); c.Margin = new Thickness(1);
                if (isToday) { c.BorderBrush = Ui.Red; c.BorderThickness = new Thickness(1.5); }
                days.Children.Add(c);
            }
        }
    }

    // Base of every desktop widget: black pill, drag, edge resize, placement, size presets, opacity, context menu.
    class Widget : Window
    {
        public readonly string Kind;
        public readonly Size[] Presets;
        public string Placement = "desktop";
        public static bool DesktopRaised; // Show-desktop state: desktop widgets temporarily lifted above everything
        protected Border Pill;
        protected Grid Body;
        protected StackPanel HeaderEnd;
        protected readonly Brush Accent;
        readonly Grid root;
        readonly bool round;
        int lastClass = -1;
        IntPtr hwnd;

        protected int SizeClass
        {
            get
            {
                if (Height < (Presets[0].Height + Presets[1].Height) / 2) return 0;
                return Height >= (Presets[1].Height + Presets[2].Height) / 2 ? 2 : 1;
            }
        }

        public Widget(string kind, string title, Brush accent, string glyph, Size[] presets, bool round)
        {
            Kind = kind; Presets = presets; Accent = accent; this.round = round;
            WindowStyle = WindowStyle.None; AllowsTransparency = true; Background = Brushes.Transparent; ShowInTaskbar = false; ShowActivated = false;
            ResizeMode = round ? ResizeMode.NoResize : ResizeMode.CanResize;
            Width = presets[1].Width; Height = presets[1].Height; MinWidth = presets[0].Width; MinHeight = presets[0].Height;
            FontFamily = Ui.Font; UseLayoutRounding = true; Title = AppInfo.Name;

            root = new Grid();
            var radius = new CornerRadius(round ? (presets[1].Width - 24) / 2 : 28);
            root.Children.Add(new Border { Margin = new Thickness(12), CornerRadius = radius, Background = Ui.Pill, Effect = new DropShadowEffect { BlurRadius = 20, ShadowDepth = 3, Direction = 270, Opacity = 0.5 } });
            Pill = new Border { Margin = new Thickness(12), CornerRadius = radius, Background = Ui.Pill, BorderBrush = Ui.Line, BorderThickness = new Thickness(1), Padding = new Thickness(round ? 0 : 16) };
            root.Children.Add(Pill);
            if (!round)
            {
                var dock = new DockPanel();
                var head = new DockPanel { Margin = new Thickness(2, 0, 0, 12), Height = 28 };
                var ic = Ui.I(glyph, 14, accent);
                var tt = Ui.T(title, 14, accent, FontWeights.SemiBold);
                tt.Margin = new Thickness(8, 0, 0, 1);
                var st = new StackPanel { Orientation = Orientation.Horizontal };
                st.Children.Add(ic);
                st.Children.Add(tt);
                DockPanel.SetDock(st, Dock.Left);
                head.Children.Add(st);
                HeaderEnd = new StackPanel { Orientation = Orientation.Horizontal, HorizontalAlignment = HorizontalAlignment.Right };
                head.Children.Add(HeaderEnd);
                DockPanel.SetDock(head, Dock.Top);
                dock.Children.Add(head);
                Body = new Grid();
                dock.Children.Add(Body);
                Pill.Child = dock;
            }
            Content = root;

            Pill.MouseLeftButtonDown += (s, e) => { if (!Drag()) OnClick(); };
            Pill.MouseRightButtonUp += (s, e) => { if (e.Handled || Ui.InTextBox(e.OriginalSource)) return; e.Handled = true; Menu(); };
            SourceInitialized += delegate
            {
                hwnd = new WindowInteropHelper(this).Handle;
                Native.SetWindowLong(hwnd, Native.GWL_EXSTYLE, (Native.GetWindowLong(hwnd, Native.GWL_EXSTYLE) | Native.WS_EX_TOOLWINDOW) & ~Native.WS_EX_APPWINDOW);
                HwndSource.FromHwnd(hwnd).AddHook(WndProc);
            };
            Loaded += delegate { ApplyPlacement(); };
            IsVisibleChanged += delegate { if (IsVisible) { Ui.Appear(root); ApplyPlacement(); } };
            SizeChanged += delegate { if (!round && SizeClass != lastClass) { lastClass = SizeClass; Refresh(); } };
            Store.Changed += Refresh;
        }

        protected override void OnClosed(EventArgs e) { Store.Changed -= Refresh; base.OnClosed(e); }

        // Show / hide as a widget (a running timer shows its pill instead).
        public virtual void Reveal() { Show(); ApplyPlacement(); }
        public virtual void Conceal() { Hide(); }
        public virtual bool IsShown { get { return IsVisible; } }
        protected virtual void SaveExtra(Dictionary<string, object> d) { }
        public virtual void LoadExtra(Dictionary<string, object> d) { }

        protected virtual void Refresh() { }
        protected virtual void OnClick() { }
        protected virtual void ExtraMenu(StackPanel sp) { }

        bool Drag()
        {
            double l = Left, t = Top;
            try { DragMove(); } catch (InvalidOperationException) { }
            bool moved = Math.Abs(Left - l) + Math.Abs(Top - t) > 2;
            if (moved) App.SaveLayoutSoon();
            return moved;
        }

        public void ApplyPlacement()
        {
            Topmost = Placement == "floating";
            if (hwnd == IntPtr.Zero || Placement != "desktop") return;
            if (DesktopRaised) Native.SetWindowPos(hwnd, Native.HWND_TOPMOST, 0, 0, 0, 0, Native.SWP_NOMOVE | Native.SWP_NOSIZE | Native.SWP_NOACTIVATE);
            else
            {
                Native.SetWindowPos(hwnd, Native.HWND_NOTOPMOST, 0, 0, 0, 0, Native.SWP_NOMOVE | Native.SWP_NOSIZE | Native.SWP_NOACTIVATE);
                Native.SetWindowPos(hwnd, Native.HWND_BOTTOM, 0, 0, 0, 0, Native.SWP_NOMOVE | Native.SWP_NOSIZE | Native.SWP_NOACTIVATE);
            }
        }

        IntPtr WndProc(IntPtr h, int msg, IntPtr w, IntPtr l, ref bool handled)
        {
            if (msg == Native.WM_WINDOWPOSCHANGING && Placement == "desktop" && !DesktopRaised)
            {
                var wp = (Native.WINDOWPOS)Marshal.PtrToStructure(l, typeof(Native.WINDOWPOS));
                if ((wp.flags & Native.SWP_NOZORDER) == 0 && wp.hwndInsertAfter != Native.HWND_BOTTOM)
                {
                    wp.hwndInsertAfter = Native.HWND_BOTTOM;
                    Marshal.StructureToPtr(wp, l, false);
                }
            }
            else if (msg == Native.WM_NCHITTEST && !round)
            {
                int ht = HitEdge(l);
                if (ht != 0) { handled = true; return new IntPtr(ht); }
            }
            else if (msg == App.TaskbarCreatedMsg && msg != 0)
                Dispatcher.BeginInvoke(new Action(App.ReapplyPlacement));
            return IntPtr.Zero;
        }

        // Resize band: the outer 6 px of the pill (the shadow margin is transparent and not hit-testable), corners 22 px.
        int HitEdge(IntPtr l)
        {
            try
            {
                long v = l.ToInt64();
                var p = PointFromScreen(new Point((short)(v & 0xFFFF), (short)((v >> 16) & 0xFFFF)));
                double M = 12, W = ActualWidth, H = ActualHeight;
                bool le = p.X < M + 6, ri = p.X > W - M - 6, to = p.Y < M + 6, bo = p.Y > H - M - 6;
                bool cl = p.X < M + 22, cr = p.X > W - M - 22, ct = p.Y < M + 22, cb = p.Y > H - M - 22;
                if ((bo && cr) || (ri && cb)) return 17;
                if ((bo && cl) || (le && cb)) return 16;
                if ((to && cr) || (ri && ct)) return 14;
                if ((to && cl) || (le && ct)) return 13;
                if (le) return 10;
                if (ri) return 11;
                if (to) return 12;
                if (bo) return 15;
            }
            catch (Exception) { }
            return 0;
        }

        protected override void OnRenderSizeChanged(SizeChangedInfo info) { base.OnRenderSizeChanged(info); App.SaveLayoutSoon(); }

        void Menu()
        {
            var sp = new StackPanel();
            sp.Children.Add(Ui.Caption("Placement"));
            string[] places = { "desktop", "floating", "normal" };
            sp.Children.Add(Ui.Segmented(new[] { "Desktop", "On top", "Normal" }, Array.IndexOf(places, Placement), i => { Placement = places[i]; ApplyPlacement(); App.SaveLayoutSoon(); }));
            if (!round)
            {
                sp.Children.Add(Ui.Caption("Size"));
                sp.Children.Add(Ui.Segmented(new[] { "Small", "Medium", "Large" }, SizeClass, i => { Width = Presets[i].Width; Height = Presets[i].Height; App.Clamp(this); }));
            }
            sp.Children.Add(Ui.Caption("Opacity"));
            int[] ops = { 40, 60, 80, 100 };
            int cur = 3;
            for (int i = 0; i < ops.Length; i++) if (Math.Abs(Opacity * 100 - ops[i]) < 10) cur = i;
            sp.Children.Add(Ui.Segmented(new[] { "40%", "60%", "80%", "100%" }, cur, i => { Opacity = ops[i] / 100.0; App.SaveLayoutSoon(); }));
            ExtraMenu(sp);
            sp.Children.Add(Ui.Separator());
            sp.Children.Add(Ui.MenuRow(Ui.GClose, "Close widget", Ui.Red, Close));
            Sheet.Show(Pill, sp, 270, true);
        }

        public Dictionary<string, object> Layout()
        {
            var d = new Dictionary<string, object> {
                { "type", Kind }, { "left", Left }, { "top", Top }, { "width", Width }, { "height", Height },
                { "placement", Placement }, { "opacity", Opacity } };
            SaveExtra(d);
            return d;
        }
    }
}
