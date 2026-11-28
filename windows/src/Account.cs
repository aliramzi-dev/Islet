using System;
using System.Collections;
using System.Linq;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Effects;
using System.Windows.Shapes;
using Item = System.Collections.Generic.Dictionary<string, object>;

namespace Islet
{
    // Google sign-in, sync status, devices, sign out.
    class AccountWindow : Window
    {
        static AccountWindow open;
        readonly StackPanel body = new StackPanel();
        TextBlock statusText;
        Ellipse statusDot;

        public static void ShowIt()
        {
            if (open == null) { open = new AccountWindow(); open.Closed += delegate { open = null; }; open.Show(); }
            open.Activate();
        }

        AccountWindow()
        {
            WindowStyle = WindowStyle.None; AllowsTransparency = true; Background = Brushes.Transparent; ResizeMode = ResizeMode.NoResize;
            Width = 420; SizeToContent = SizeToContent.Height; WindowStartupLocation = WindowStartupLocation.CenterScreen;
            FontFamily = Ui.Font; UseLayoutRounding = true; Title = AppInfo.Name + " account";
            var root = new Grid();
            root.Children.Add(new Border { Margin = new Thickness(12), CornerRadius = new CornerRadius(28), Background = Ui.Pill, Effect = new DropShadowEffect { BlurRadius = 28, ShadowDepth = 4, Direction = 270, Opacity = 0.55 } });
            var pill = new Border { Margin = new Thickness(12), CornerRadius = new CornerRadius(28), Background = Ui.Pill, BorderBrush = Ui.Line, BorderThickness = new Thickness(1), Padding = new Thickness(24, 20, 24, 24) };
            root.Children.Add(pill);
            var dock = new DockPanel();
            var head = new DockPanel { Margin = new Thickness(0, 0, 0, 16) };
            var close = Ui.Round(Ui.GClose, Ui.Ctrl, Ui.Text1, 30, Close);
            DockPanel.SetDock(close, Dock.Right);
            head.Children.Add(close);
            var title = Ui.Big("Account & sync", 20, Ui.Text1);
            head.Children.Add(title);
            DockPanel.SetDock(head, Dock.Top);
            dock.Children.Add(head);
            dock.Children.Add(body);
            pill.Child = dock;
            pill.MouseLeftButtonDown += (s, e) => { try { DragMove(); } catch (InvalidOperationException) { } };
            Content = root;
            Loaded += delegate { Ui.Appear(root); };
            PreviewKeyDown += (s, e) => { if (e.Key == Key.Escape) Close(); };
            Action onStatus = UpdateStatus;
            Sync.StatusChanged += onStatus;
            Closed += delegate { Sync.StatusChanged -= onStatus; };
            Build();
        }

        bool builtSignedIn, builtSigningIn, builtFolder;

        void Build()
        {
            body.Children.Clear();
            statusText = null;
            builtSignedIn = Sync.SignedIn; builtSigningIn = Sync.SigningIn; builtFolder = Sync.FolderMode;
            if (Sync.FolderMode) BuildSignedIn();
            else if (!Sync.Configured)
            {
                body.Children.Add(Ui.T("Google sync not configured", 16, Ui.Text1, FontWeights.SemiBold));
                var t = Ui.T("This build has no Google sign-in client. You can still sync through a folder.", 13, Ui.Text2);
                t.TextWrapping = TextWrapping.Wrap;
                t.Margin = new Thickness(0, 6, 0, 0);
                body.Children.Add(t);
                AddFolderOption();
            }
            else if (Sync.SignedIn) BuildSignedIn();
            else BuildSignIn();
        }

        // Any folder that a sync tool keeps in step across devices (OneDrive, Syncthing, Dropbox, a USB stick).
        void AddFolderOption()
        {
            body.Children.Add(Label("Or sync through a folder"));
            var t = Ui.T("Pick a folder that OneDrive, Syncthing or another sync app shares between your devices. Pick the same folder on every device.", 12, Ui.Text2);
            t.TextWrapping = TextWrapping.Wrap;
            body.Children.Add(t);
            var c = Ui.Chip("Choose sync folder…", Ui.Ctrl, Ui.Text1, PickFolder);
            c.HorizontalAlignment = HorizontalAlignment.Left;
            c.Margin = new Thickness(0, 10, 0, 0);
            body.Children.Add(c);
        }

        void PickFolder()
        {
            using (var d = new System.Windows.Forms.FolderBrowserDialog { Description = "Folder that your sync app shares between devices", ShowNewFolderButton = true })
            {
                var od = Environment.GetEnvironmentVariable("OneDrive");
                d.SelectedPath = Sync.FolderMode ? Sync.Folder : !string.IsNullOrEmpty(od) ? od : Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments);
                if (d.ShowDialog() != System.Windows.Forms.DialogResult.OK || d.SelectedPath == "") return;
                Sync.SetFolder(d.SelectedPath);
            }
            Build();
        }

        static FrameworkElement Label(string s)
        {
            var t = Ui.T(s, 12, Ui.Text2, FontWeights.SemiBold);
            t.Margin = new Thickness(4, 16, 0, 6);
            return t;
        }

        void BuildSignIn()
        {
            var intro = Ui.T("Sync your notes, tasks and reminders through your own Google Drive. Islet stores them in a private app folder that only Islet can see. Everything also works offline.", 13, Ui.Text2);
            intro.TextWrapping = TextWrapping.Wrap;
            body.Children.Add(intro);
            var err = Ui.T("", 12, Ui.Red);
            err.TextWrapping = TextWrapping.Wrap;
            err.Margin = new Thickness(4, 12, 0, 0);
            var row = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 16, 0, 0) };
            if (Sync.SigningIn)
            {
                err.Foreground = Ui.Text2;
                err.Text = "Finish signing in in your browser…";
                row.Children.Add(Ui.Chip("Cancel", Ui.Ctrl, Ui.Text1, Sync.CancelSignIn));
                var copy = Ui.Chip("Copy sign-in link", null, Ui.Blue, () => { try { Clipboard.SetText(Sync.ConsentUrl ?? ""); } catch (Exception) { } });
                copy.Margin = new Thickness(8, 0, 0, 0);
                row.Children.Add(copy);
            }
            else
            {
                row.Children.Add(Ui.Chip("Sign in with Google", Ui.Blue, Ui.Text1, async () =>
                {
                    try { var t = Sync.SignIn(); Build(); await t; }
                    catch (OperationCanceledException) { lastError = "Sign-in cancelled."; }
                    catch (TimeoutException) { lastError = "Sign-in timed out. Please try again."; }
                    catch (ApiError ex) { App.Log(ex); lastError = "Google refused the sign-in (" + ex.Code + "). Please try again."; }
                    catch (Exception ex) { App.Log(ex); lastError = ex is System.Net.WebException ? "Can't reach Google. Check your connection." : ex.Message; }
                    Build();
                }));
                if (lastError != null) { err.Text = lastError; lastError = null; }
            }
            body.Children.Add(row);
            body.Children.Add(err);
            if (!Sync.SigningIn) AddFolderOption();
        }

        string lastError;

        void BuildSignedIn()
        {
            if (Sync.FolderMode)
            {
                body.Children.Add(Ui.T("Syncing through a folder", 12, Ui.Text2));
                var p = Ui.T(Sync.Folder, 14, Ui.Text1, FontWeights.SemiBold);
                p.TextWrapping = TextWrapping.Wrap;
                body.Children.Add(p);
            }
            else
            {
                body.Children.Add(Ui.T("Signed in with Google", 12, Ui.Text2));
                body.Children.Add(Ui.T(Sync.Email == "" ? "Google account" : Sync.Email, 16, Ui.Text1, FontWeights.SemiBold));
            }

            var st = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 16, 0, 0) };
            statusDot = new Ellipse { Width = 8, Height = 8, Margin = new Thickness(0, 1, 8, 0) };
            statusText = Ui.T("", 13, Ui.Text1);
            st.Children.Add(statusDot);
            st.Children.Add(statusText);
            body.Children.Add(st);
            lastSync = Ui.T("", 12, Ui.Text2);
            lastSync.Margin = new Thickness(16, 2, 0, 0);
            body.Children.Add(lastSync);

            var row = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 12, 0, 0) };
            row.Children.Add(Ui.Chip("Sync now", Ui.Blue, Ui.Text1, Sync.Kick));
            if (Sync.FolderMode)
            {
                var ch = Ui.Chip("Change folder", Ui.Ctrl, Ui.Text1, PickFolder);
                ch.Margin = new Thickness(8, 0, 0, 0);
                row.Children.Add(ch);
            }
            var so = Sync.FolderMode ? Ui.Chip("Stop", Ui.Ctrl, Ui.Red, () => { Sync.SetFolder(""); Build(); })
                                     : Ui.Chip("Sign out", Ui.Ctrl, Ui.Red, () => { Sync.SignOut(); Build(); });
            so.Margin = new Thickness(8, 0, 0, 0);
            row.Children.Add(so);
            body.Children.Add(row);

            body.Children.Add(Label("Devices"));
            devices = new StackPanel();
            body.Children.Add(devices);
            UpdateStatus();
        }

        TextBlock lastSync;
        StackPanel devices;

        void FillDevices()
        {
            if (devices == null) return;
            devices.Children.Clear();
            if (Sync.Devices.Count == 0) { devices.Children.Add(Ui.T("Shown after the first sync.", 12, Ui.Text2)); return; }
            foreach (var d in Sync.Devices)
            {
                var dp = new DockPanel();
                var ic = Ui.I("", 16, Ui.Text2);
                ic.Width = 28;
                DockPanel.SetDock(ic, Dock.Left);
                dp.Children.Add(ic);
                if (d.Self)
                {
                    var tag = Ui.T("This device", 12, Ui.Green, FontWeights.SemiBold);
                    tag.Margin = new Thickness(8, 0, 4, 0);
                    DockPanel.SetDock(tag, Dock.Right);
                    dp.Children.Add(tag);
                }
                var sp = new StackPanel { Margin = new Thickness(6, 0, 0, 0) };
                sp.Children.Add(Ui.U(d.Name, 14, Ui.Text1, FontWeights.Normal));
                sp.Children.Add(Ui.T("Last synced " + Sync.Ago(d.Modified), 11, Ui.Text2));
                dp.Children.Add(sp);
                devices.Children.Add(new Border { Background = Ui.Surface, CornerRadius = new CornerRadius(12), Padding = new Thickness(10, 8, 8, 8), Margin = new Thickness(0, 0, 0, 6), Child = dp });
            }
        }

        void UpdateStatus()
        {
            if (Sync.SignedIn != builtSignedIn || Sync.SigningIn != builtSigningIn || Sync.FolderMode != builtFolder) { Build(); return; } // signed in / out / revoked
            if (statusText == null) return;
            statusText.Text = Sync.Status;
            statusDot.Fill = Sync.Busy ? Ui.Blue : Sync.Offline ? Ui.Orange : Ui.Green;
            lastSync.Text = Sync.LastOk == DateTime.MinValue ? "Not synced yet" : "Last sync " + Sync.Ago(Sync.LastOk);
            FillDevices();
        }
    }
}
