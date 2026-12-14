using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using DreamTV.Core;
using LibVLCSharp.Shared;
using LibVLCSharp.WPF;
using MediaPlayer = LibVLCSharp.Shared.MediaPlayer;

namespace DreamTV;

/** أربع شاشات في وقت واحد: كل الشاشات تشتغل، والصوت من الشاشة المحددة فقط */
public partial class MultiView : UserControl
{
    class Tile
    {
        public Border Frame;
        public VideoView View;
        public MediaPlayer Player;
        public TextBlock Label;
        public PlayEntry Entry;
    }

    readonly List<PlayEntry> channels;
    readonly List<Tile> tiles = new();
    int selected;
    bool closed;

    public event Action Closed;

    public MultiView(List<PlayEntry> list)
    {
        InitializeComponent();
        channels = list;
        ChanList.ItemsSource = channels;
        BackBtn.Content = "‹  " + L.S("back");
        HintText.Text = L.S("multi_hint");

        for (int i = 0; i < 4; i++)
        {
            var t = new Tile { Player = new MediaPlayer(App.Vlc) { EnableHardwareDecoding = true, Mute = i != 0 } };
            t.Label = new TextBlock
            {
                FontSize = 14, FontWeight = FontWeights.SemiBold, Margin = new Thickness(10, 8, 10, 0),
                VerticalAlignment = VerticalAlignment.Top, HorizontalAlignment = HorizontalAlignment.Left,
                Foreground = Brushes.White, Background = new SolidColorBrush(Color.FromArgb(0xAA, 0, 0, 0)), Padding = new Thickness(8, 3, 8, 3)
            };
            var overlay = new Grid { Background = new SolidColorBrush(Color.FromArgb(1, 0, 0, 0)) };
            overlay.Children.Add(t.Label);
            var idx = i;
            overlay.MouseLeftButtonDown += (_, e) => { Select(idx); if (e.ClickCount == 2) ChanList.Focus(); };
            t.View = new VideoView { Background = Brushes.Black, Content = overlay };
            t.Frame = new Border { BorderThickness = new Thickness(3), Margin = new Thickness(2), Child = t.View };
            Grid.SetRow(t.Frame, i / 2);
            Grid.SetColumn(t.Frame, i % 2);
            Tiles.Children.Add(t.Frame);
            tiles.Add(t);
        }

        Loaded += (_, _) =>
        {
            if (closed) return;
            // كل الشاشات تبدأ بقنوات (أول 4 من القائمة)
            for (int i = 0; i < tiles.Count; i++)
            {
                tiles[i].View.MediaPlayer = tiles[i].Player;
                if (i < channels.Count) Play(tiles[i], channels[i]);
            }
            Select(0);
        };
        PreviewKeyDown += (_, e) => { if (e.Key == Key.Escape) { Close(); e.Handled = true; } };
    }

    void Select(int i)
    {
        selected = i;
        for (int k = 0; k < tiles.Count; k++)
        {
            tiles[k].Frame.BorderBrush = k == i ? (Brush)FindResource("Accent") : Brushes.Transparent;
            tiles[k].Player.Mute = k != i;
        }
        var e = tiles[i].Entry;
        if (e != null) { ChanList.SelectedItem = e; ChanList.ScrollIntoView(e); }
    }

    void Play(Tile t, PlayEntry e)
    {
        t.Entry = e;
        t.Label.Text = e.Title;
        if (string.IsNullOrWhiteSpace(e.Url)) return;
        using var media = new Media(App.Vlc, new Uri(e.Url));
        media.AddOption(":http-user-agent=Mozilla/5.0 (Windows NT 10.0; Win64; x64) DreamTV/1.0");
        media.AddOption(":network-caching=2500");
        t.Player.Play(media);
    }

    void ChanList_MouseDoubleClick(object sender, MouseButtonEventArgs e)
    {
        if (ChanList.SelectedItem is PlayEntry p) Play(tiles[selected], p);
    }

    void ChanList_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter && ChanList.SelectedItem is PlayEntry p) { Play(tiles[selected], p); e.Handled = true; }
    }

    void Back_Click(object sender, RoutedEventArgs e) => Close();

    public void Stop()
    {
        if (closed) return;
        closed = true;
        foreach (var t in tiles)
        {
            var p = t.Player;
            t.View.MediaPlayer = null;
            Task.Run(() => { try { p.Stop(); p.Dispose(); } catch { } });
        }
    }

    void Close() { Stop(); Closed?.Invoke(); }
}
