using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Threading;
using DreamTV.Core;
using LibVLCSharp.Shared;

namespace DreamTV;

public class PlayEntry
{
    public string Title { get; set; } = "";
    public string Url { get; set; }
    public string Key { get; set; }
    public string Kind { get; set; } = "movie";   // live | movie | series
}

/** المشغّل: محرك VLC (يشغّل كل الصيغ تقريباً) + أدوات تحكم تختفي تلقائياً */
public partial class PlayerWindow : Window
{
    readonly List<PlayEntry> list;
    int index;
    readonly bool live;
    readonly MediaPlayer mp;
    readonly DispatcherTimer ui = new() { Interval = TimeSpan.FromMilliseconds(500) };
    readonly DispatcherTimer hide = new() { Interval = TimeSpan.FromSeconds(3) };
    readonly DispatcherTimer toast = new() { Interval = TimeSpan.FromSeconds(2) };
    bool seeking, full, closing;
    long resumeAt;
    WindowState prevState;
    WindowStyle prevStyle;

    public PlayerWindow(List<PlayEntry> entries, int start, bool isLive)
    {
        InitializeComponent();
        list = entries;
        index = Math.Clamp(start, 0, Math.Max(0, entries.Count - 1));
        live = isLive;

        mp = new MediaPlayer(App.Vlc) { EnableHardwareDecoding = true };
        mp.Buffering += (_, e) => Ui(() => StatusText.Text = e.Cache < 100 ? $"{(int)e.Cache}%" : "");
        mp.Playing += (_, _) => Ui(OnPlaying);
        mp.EncounteredError += (_, _) => Ui(() => StatusText.Text = L.S("play_error"));
        mp.EndReached += (_, _) => Ui(OnEnd);

        SeekRow.Visibility = live ? Visibility.Collapsed : Visibility.Visible;
        BackBtn.Visibility = FwdBtn.Visibility = live ? Visibility.Collapsed : Visibility.Visible;
        PrevBtn.Visibility = NextBtn.Visibility = list.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
        AudioBtn.Content = L.S("audio");
        SubsBtn.Content = L.S("subs");
        HintText.Text = L.S("keys_hint");
        Vol.Value = Settings.Current.Volume;

        ui.Tick += (_, _) => UpdateUi();
        hide.Tick += (_, _) => { hide.Stop(); SetBars(false); };
        toast.Tick += (_, _) => { toast.Stop(); Toast.Visibility = Visibility.Collapsed; };

        PreviewKeyDown += OnKey;
        Overlay.PreviewKeyDown += OnKey;
        Loaded += (_, _) =>
        {
            Video.MediaPlayer = mp;
            ui.Start();
            PlayAt(index);
            Overlay.Focus();
            SetBars(true);
        };
        Closing += (_, _) => Shutdown();
    }

    void Ui(Action a)
    {
        if (closing) return;
        Dispatcher.BeginInvoke(a);
    }

    // ===================== التشغيل =====================

    void PlayAt(int i)
    {
        if (list.Count == 0) return;
        SaveResume();
        index = (i % list.Count + list.Count) % list.Count;
        var e = list[index];
        TitleText.Text = e.Title;
        Title = e.Title + " — DreamTV";
        SubText.Text = list.Count > 1 ? $"{index + 1} / {list.Count}" : "";
        StatusText.Text = L.S("loading");
        resumeAt = !live && e.Key != null && Settings.Current.Resume.TryGetValue(e.Key, out var r) ? r : 0;
        SkyPanel.NowTitle = e.Title;
        SkyPanel.NowKind = e.Kind;
        _ = SkyPanel.Ping();
        if (string.IsNullOrWhiteSpace(e.Url)) { StatusText.Text = L.S("play_error"); return; }
        using var media = new Media(App.Vlc, new Uri(e.Url));
        media.AddOption(":http-user-agent=Mozilla/5.0 (Windows NT 10.0; Win64; x64) DreamTV/1.0");
        mp.Play(media);
        PlayBtn.Content = "⏸";
    }

    void OnPlaying()
    {
        StatusText.Text = "";
        PlayBtn.Content = "⏸";
        // استكمال الفيلم من حيث وقف
        if (resumeAt > 10)
        {
            mp.Time = resumeAt * 1000;
            ShowToast(L.S("resume") + " " + Fmt(resumeAt * 1000));
            resumeAt = 0;
        }
    }

    void OnEnd()
    {
        if (!live && list[index].Key != null) { Settings.Current.Resume.Remove(list[index].Key); Settings.Save(); }
        if (live) { PlayAt(index); return; }              // البث انقطع: نعيد الاتصال
        if (index + 1 < list.Count) PlayAt(index + 1);    // الحلقة التالية
        else StatusText.Text = "";
    }

    void SaveResume()
    {
        if (live || list.Count == 0) return;
        var key = list[index].Key;
        if (key == null) return;
        var len = mp.Length; var t = mp.Time;
        if (len <= 0) return;
        if (t > 30_000 && t < len * 0.95) Settings.Current.Resume[key] = t / 1000;
        else Settings.Current.Resume.Remove(key);
        Settings.Save();
    }

    void Shutdown()
    {
        if (closing) return;
        SaveResume();
        closing = true;
        ui.Stop(); hide.Stop(); toast.Stop();
        SkyPanel.NowTitle = null; SkyPanel.NowKind = null;
        _ = SkyPanel.Ping();
        var p = mp;
        Video.MediaPlayer = null;
        // الإيقاف في الخلفية عشان النافذة تقفل فوراً
        Task.Run(() => { try { p.Stop(); p.Dispose(); } catch { } });
        Mouse.OverrideCursor = null;
    }

    // ===================== الواجهة =====================

    void UpdateUi()
    {
        if (live || seeking) return;
        var len = mp.Length;
        if (len > 0)
        {
            Seek.Maximum = len / 1000.0;
            Seek.Value = mp.Time / 1000.0;
            PosText.Text = Fmt(mp.Time);
            LenText.Text = Fmt(len);
        }
    }

    static string Fmt(long ms)
    {
        var t = TimeSpan.FromMilliseconds(Math.Max(0, ms));
        return t.TotalHours >= 1 ? t.ToString(@"h\:mm\:ss") : t.ToString(@"mm\:ss");
    }

    void SetBars(bool show)
    {
        TopBar.Visibility = BottomBar.Visibility = show ? Visibility.Visible : Visibility.Hidden;
        Mouse.OverrideCursor = show || !full ? null : Cursors.None;
        if (show) { hide.Stop(); hide.Start(); }
    }

    void ShowToast(string s)
    {
        ToastText.Text = s;
        Toast.Visibility = Visibility.Visible;
        toast.Stop(); toast.Start();
    }

    void Overlay_MouseMove(object sender, MouseEventArgs e) => SetBars(true);

    void Overlay_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        Overlay.Focus();
        if (e.ClickCount == 2) ToggleFull();
        else SetBars(true);
    }

    void ToggleFull()
    {
        if (!full)
        {
            prevState = WindowState; prevStyle = WindowStyle;
            WindowStyle = WindowStyle.None;
            if (WindowState == WindowState.Maximized) WindowState = WindowState.Normal;
            WindowState = WindowState.Maximized;
            Topmost = true;
            full = true;
        }
        else
        {
            Topmost = false;
            WindowStyle = prevStyle;
            WindowState = prevState;
            full = false;
        }
        SetBars(true);
    }

    void OnKey(object sender, KeyEventArgs e)
    {
        SetBars(true);
        switch (e.Key)
        {
            case Key.Escape:
                if (full) ToggleFull(); else Close();
                break;
            case Key.Space:
            case Key.MediaPlayPause:
                TogglePause();
                break;
            case Key.F:
            case Key.F11:
            case Key.Enter:
                ToggleFull();
                break;
            case Key.Up:
            case Key.PageUp:
            case Key.MediaPreviousTrack:
                if (live) PlayAt(index - 1); else Vol.Value = Math.Min(120, Vol.Value + 5);
                break;
            case Key.Down:
            case Key.PageDown:
            case Key.MediaNextTrack:
                if (live) PlayAt(index + 1); else Vol.Value = Math.Max(0, Vol.Value - 5);
                break;
            case Key.Left:
                if (live) PlayAt(index - 1); else Jump(-10);
                break;
            case Key.Right:
                if (live) PlayAt(index + 1); else Jump(10);
                break;
            case Key.M:
                mp.Mute = !mp.Mute;
                ShowToast(mp.Mute ? "🔇" : "🔊");
                break;
            case Key.A:
                CycleAudio();
                break;
            case Key.S:
                CycleSubs();
                break;
            default:
                return;
        }
        e.Handled = true;
    }

    void TogglePause()
    {
        if (mp.IsPlaying) { mp.SetPause(true); PlayBtn.Content = "▶"; }
        else { mp.SetPause(false); PlayBtn.Content = "⏸"; }
    }

    void Jump(int sec)
    {
        if (live || mp.Length <= 0) return;
        mp.Time = Math.Clamp(mp.Time + sec * 1000L, 0, mp.Length - 1000);
        ShowToast((sec > 0 ? "+" : "") + sec + "s");
    }

    void CycleAudio()
    {
        var tracks = mp.AudioTrackDescription;
        if (tracks == null || tracks.Length < 2) { ShowToast(L.S("audio") + ": —"); return; }
        var real = tracks.Where(t => t.Id >= 0).ToList();
        if (real.Count == 0) return;
        var i = real.FindIndex(t => t.Id == mp.AudioTrack);
        var next = real[(i + 1) % real.Count];
        mp.SetAudioTrack(next.Id);
        ShowToast(L.S("audio") + ": " + next.Name);
    }

    void CycleSubs()
    {
        var tracks = mp.SpuDescription;
        if (tracks == null || tracks.Length == 0) { ShowToast(L.S("subs") + ": —"); return; }
        var all = tracks.ToList();   // أولها «Disable» (-1)
        var i = all.FindIndex(t => t.Id == mp.Spu);
        var next = all[(i + 1) % all.Count];
        mp.SetSpu(next.Id);
        ShowToast(L.S("subs") + ": " + (next.Id < 0 ? L.S("off") : next.Name));
    }

    // ===================== الأزرار =====================

    void Close_Click(object sender, RoutedEventArgs e) => Close();
    void Play_Click(object sender, RoutedEventArgs e) => TogglePause();
    void Prev_Click(object sender, RoutedEventArgs e) => PlayAt(index - 1);
    void Next_Click(object sender, RoutedEventArgs e) => PlayAt(index + 1);
    void Back10_Click(object sender, RoutedEventArgs e) => Jump(-10);
    void Fwd10_Click(object sender, RoutedEventArgs e) => Jump(10);
    void Full_Click(object sender, RoutedEventArgs e) => ToggleFull();
    void Audio_Click(object sender, RoutedEventArgs e) => CycleAudio();
    void Subs_Click(object sender, RoutedEventArgs e) => CycleSubs();

    void Vol_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (mp == null) return;
        mp.Volume = (int)e.NewValue;
        Settings.Current.Volume = (int)e.NewValue;
    }

    void Seek_PreviewMouseDown(object sender, MouseButtonEventArgs e) => seeking = true;

    void Seek_PreviewMouseUp(object sender, MouseButtonEventArgs e)
    {
        seeking = false;
        if (!live && mp.Length > 0) mp.Time = (long)(Seek.Value * 1000);
    }
}
