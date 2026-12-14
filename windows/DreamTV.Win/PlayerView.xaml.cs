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
    public string StreamId { get; set; }
    public string Icon { get; set; }
}

/** المشغّل داخل نفس البرنامج: محرك VLC + أدوات تحكم تختفي تلقائياً + قائمة القنوات + البرنامج الحالي */
public partial class PlayerView : UserControl
{
    readonly List<PlayEntry> list;
    int index;
    readonly bool live;
    readonly MediaPlayer mp;
    readonly DispatcherTimer ui = new() { Interval = TimeSpan.FromMilliseconds(500) };
    readonly DispatcherTimer hide = new() { Interval = TimeSpan.FromSeconds(3.5) };
    readonly DispatcherTimer toast = new() { Interval = TimeSpan.FromSeconds(2) };
    readonly DispatcherTimer epgTimer = new() { Interval = TimeSpan.FromMinutes(1) };
    bool seeking, closed;
    long resumeAt;
    int epgToken;

    /** يُستدعى لما المستخدم يرجع (زر الرجوع أو Esc) */
    public event Action Closed;
    /** البرنامج الحالي/التالي للقناة (من MainWindow) */
    public Func<PlayEntry, Task<string>> Epg { get; set; }
    /** ملء الشاشة (تتحكم فيه النافذة الرئيسية) */
    public Action<bool> SetFullscreen { get; set; }
    public bool IsFull { get; set; }
    /** إعادة البرامج للقناة الحالية (من MainWindow) */
    public Action<PlayEntry> Catchup { get; set; }

    public PlayerView(List<PlayEntry> entries, int start, bool isLive)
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
        Back10Btn.Visibility = Fwd10Btn.Visibility = live ? Visibility.Collapsed : Visibility.Visible;
        PrevBtn.Visibility = NextBtn.Visibility = list.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
        ChanBtn.Visibility = live && list.Count > 1 ? Visibility.Visible : Visibility.Collapsed;
        CatchBtn.Visibility = live ? Visibility.Visible : Visibility.Collapsed;
        CatchBtn.Content = "⟲  " + L.S("catchup");
        BackBtnTop.Content = "‹  " + L.S("back");
        ChanBtn.Content = "☰  " + L.S("channels");
        ChanTitle.Text = L.S("channels");
        AudioBtn.Content = L.S("audio");
        SubsBtn.Content = L.S("subs");
        HintText.Text = L.S("keys_hint");
        Vol.Value = Settings.Current.Volume;
        ChanList.ItemsSource = list;

        ui.Tick += (_, _) => UpdateUi();
        hide.Tick += (_, _) => { hide.Stop(); SetBars(false); };
        toast.Tick += (_, _) => { toast.Stop(); Toast.Visibility = Visibility.Collapsed; };
        epgTimer.Tick += (_, _) => _ = LoadEpg();

        Overlay.PreviewKeyDown += (_, e) => HandleKey(e);
        Loaded += (_, _) =>
        {
            if (closed) return;
            Video.MediaPlayer = mp;
            ui.Start();
            if (live) epgTimer.Start();
            PlayAt(index);
            Overlay.Focus();
            SetBars(true);
        };
    }

    void Ui(Action a)
    {
        if (closed) return;
        Dispatcher.BeginInvoke(a);
    }

    // ===================== التشغيل =====================

    void PlayAt(int i)
    {
        if (list.Count == 0 || closed) return;
        SaveResume();
        index = (i % list.Count + list.Count) % list.Count;
        var e = list[index];
        TitleText.Text = e.Title;
        SubText.Text = list.Count > 1 ? $"{index + 1} / {list.Count}" : "";
        EpgText.Text = "";
        StatusText.Text = L.S("loading");
        resumeAt = !live && e.Key != null && Settings.Current.Resume.TryGetValue(e.Key, out var r) ? r : 0;
        ChanList.SelectedIndex = index;
        ChanList.ScrollIntoView(e);
        SkyPanel.NowTitle = e.Title;
        SkyPanel.NowKind = e.Kind;
        _ = SkyPanel.Ping();
        if (live) { Settings.Current.LastLive = e.Key; _ = LoadEpg(); }
        if (string.IsNullOrWhiteSpace(e.Url)) { StatusText.Text = L.S("play_error"); return; }
        using var media = new Media(App.Vlc, new Uri(e.Url));
        media.AddOption(":http-user-agent=Mozilla/5.0 (Windows NT 10.0; Win64; x64) DreamTV/1.0");
        mp.Play(media);
        PlayBtn.Content = "⏸";
    }

    async Task LoadEpg()
    {
        if (!live || Epg == null || closed) return;
        var e = list[index];
        var token = ++epgToken;
        string txt = null;
        try { txt = await Epg(e); } catch { }
        if (token == epgToken && !closed) EpgText.Text = txt ?? "";
    }

    void OnPlaying()
    {
        StatusText.Text = "";
        PlayBtn.Content = "⏸";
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
        long len, t;
        try { len = mp.Length; t = mp.Time; } catch { return; }
        if (len <= 0) return;
        if (t > 30_000 && t < len * 0.95) Settings.Current.Resume[key] = t / 1000;
        else Settings.Current.Resume.Remove(key);
        Settings.Save();
    }

    /** يوقف التشغيل ويحرّر المشغّل (يُستدعى من النافذة الرئيسية) */
    public void Stop()
    {
        if (closed) return;
        SaveResume();
        closed = true;
        ui.Stop(); hide.Stop(); toast.Stop(); epgTimer.Stop();
        SkyPanel.NowTitle = null; SkyPanel.NowKind = null;
        _ = SkyPanel.Ping();
        var p = mp;
        Video.MediaPlayer = null;
        Task.Run(() => { try { p.Stop(); p.Dispose(); } catch { } });
        Mouse.OverrideCursor = null;
    }

    void Close() { Stop(); Closed?.Invoke(); }

    public void Toast2(string t) => ShowToast(t);

    void Catch_Click(object sender, RoutedEventArgs e)
    {
        if (live && Catchup != null && index < list.Count) Catchup(list[index]);
    }

    // ===================== الواجهة =====================

    void UpdateUi()
    {
        if (live || seeking || closed) return;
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
        if (closed) return;
        TopBar.Visibility = BottomBar.Visibility = show ? Visibility.Visible : Visibility.Hidden;
        if (!show && ChanPanel.Visibility == Visibility.Visible && !ChanList.IsKeyboardFocusWithin) ChanPanel.Visibility = Visibility.Collapsed;
        Mouse.OverrideCursor = show || !IsFull ? null : Cursors.None;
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
        if (e.ClickCount == 2) ToggleFull();
        else { Overlay.Focus(); SetBars(true); }
    }

    void ToggleFull()
    {
        IsFull = !IsFull;
        SetFullscreen?.Invoke(IsFull);
        SetBars(true);
    }

    void ToggleChannels()
    {
        if (!live || list.Count < 2) return;
        var show = ChanPanel.Visibility != Visibility.Visible;
        ChanPanel.Visibility = show ? Visibility.Visible : Visibility.Collapsed;
        if (show)
        {
            ChanList.SelectedIndex = index;
            ChanList.ScrollIntoView(list[index]);
            ChanList.Focus();
        }
        else Overlay.Focus();
        SetBars(true);
    }

    /** أزرار الكيبورد (من المشغّل أو من النافذة الرئيسية) */
    public void HandleKey(KeyEventArgs e)
    {
        if (closed) return;
        SetBars(true);
        // داخل قائمة القنوات: الأسهم تتنقل في القائمة
        if (ChanList.IsKeyboardFocusWithin && e.Key is Key.Up or Key.Down or Key.PageUp or Key.PageDown or Key.Enter) return;
        switch (e.Key)
        {
            case Key.Escape:
            case Key.Back:
                if (ChanPanel.Visibility == Visibility.Visible) ToggleChannels();
                else if (IsFull) ToggleFull();
                else Close();
                break;
            case Key.Space:
            case Key.MediaPlayPause:
                TogglePause();
                break;
            case Key.F:
            case Key.F11:
                ToggleFull();
                break;
            case Key.L:
            case Key.Enter:
                if (live) ToggleChannels(); else ToggleFull();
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
            case Key.R:
                if (live && Catchup != null && index < list.Count) Catchup(list[index]);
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
        var real = tracks?.Where(t => t.Id >= 0).ToList() ?? new();
        if (real.Count < 2) { ShowToast(L.S("audio") + ": " + (real.Count == 1 ? real[0].Name : "—")); return; }
        var i = real.FindIndex(t => t.Id == mp.AudioTrack);
        var next = real[(i + 1) % real.Count];
        mp.SetAudioTrack(next.Id);
        ShowToast(L.S("audio") + ": " + next.Name);
    }

    void CycleSubs()
    {
        var all = mp.SpuDescription?.ToList() ?? new();
        if (all.Count == 0) { ShowToast(L.S("subs") + ": —"); return; }
        var i = all.FindIndex(t => t.Id == mp.Spu);
        var next = all[(i + 1) % all.Count];
        mp.SetSpu(next.Id);
        ShowToast(L.S("subs") + ": " + (next.Id < 0 ? L.S("off") : next.Name));
    }

    // ===================== الأزرار =====================

    void Close_Click(object sender, RoutedEventArgs e) => Close();
    void Chan_Click(object sender, RoutedEventArgs e) => ToggleChannels();
    void Play_Click(object sender, RoutedEventArgs e) => TogglePause();
    void Prev_Click(object sender, RoutedEventArgs e) => PlayAt(index - 1);
    void Next_Click(object sender, RoutedEventArgs e) => PlayAt(index + 1);
    void Back10_Click(object sender, RoutedEventArgs e) => Jump(-10);
    void Fwd10_Click(object sender, RoutedEventArgs e) => Jump(10);
    void Full_Click(object sender, RoutedEventArgs e) => ToggleFull();
    void Audio_Click(object sender, RoutedEventArgs e) => CycleAudio();
    void Subs_Click(object sender, RoutedEventArgs e) => CycleSubs();

    void ChanList_MouseDoubleClick(object sender, MouseButtonEventArgs e)
    {
        if (ChanList.SelectedIndex >= 0) PlayAt(ChanList.SelectedIndex);
    }

    void ChanList_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter && ChanList.SelectedIndex >= 0) { PlayAt(ChanList.SelectedIndex); e.Handled = true; }
    }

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
