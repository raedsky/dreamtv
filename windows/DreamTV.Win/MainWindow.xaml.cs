using System.Diagnostics;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using DreamTV.Core;

namespace DreamTV;

public partial class MainWindow : Window
{
    PanelState panel;
    Profile current;
    Xtream xt;
    bool m3uMode;
    List<Category> m3uCats = new();
    List<Item> m3uItems = new();
    readonly Dictionary<Kind, (List<Category> cats, List<Item> items)> cache = new();

    string section = "live";
    Kind kind = Kind.Live;
    List<Item> shown = new();
    Item openSeries;
    SeriesInfo seriesInfo;
    int loadToken;

    const string CatAll = "__all", CatFav = "__fav", CatCont = "__cont", CatLock = "__lock";
    HashSet<string> hiddenCats = new();

    readonly DispatcherTimer clock = new() { Interval = TimeSpan.FromSeconds(15) };
    readonly DispatcherTimer ping = new() { Interval = TimeSpan.FromSeconds(60) };
    readonly DispatcherTimer search = new() { Interval = TimeSpan.FromMilliseconds(350) };
    readonly DispatcherTimer toast = new() { Interval = TimeSpan.FromSeconds(2.5) };
    readonly DispatcherTimer sportsTimer = new() { Interval = TimeSpan.FromSeconds(60) };
    PlayerView player;
    MultiView multi;
    Version newVersion;

    public MainWindow()
    {
        InitializeComponent();
        clock.Tick += (_, _) => ClockText.Text = DateTime.Now.ToString("HH:mm");
        ping.Tick += async (_, _) => await SkyPanel.Ping();
        search.Tick += (_, _) => { search.Stop(); RunSearch(); };
        toast.Tick += (_, _) => { toast.Stop(); Toast.Visibility = Visibility.Collapsed; };
        sportsTimer.Tick += async (_, _) => { if (section == "sports" && player == null) await LoadSports(); };
        // الكيبورد للمشغّل لما يكون مفتوح
        PreviewKeyDown += (_, e) =>
        {
            if (player != null) player.HandleKey(e);
            else if (multi != null && e.Key == Key.Escape) { CloseMulti(); e.Handled = true; }
        };
        Closing += (_, _) => { player?.Stop(); multi?.Stop(); };
        Loaded += async (_, _) =>
        {
            ClockText.Text = DateTime.Now.ToString("HH:mm");
            clock.Start();
            ApplyLang();
            MacText.Text = Device.Mac;
            await Start();
            await CheckUpdate(false);
        };
    }

    // ===================== اللغة =====================

    void ApplyLang()
    {
        FlowDirection = L.Ar ? FlowDirection.RightToLeft : FlowDirection.LeftToRight;
        NavLiveText.Text = L.S("live");
        NavMoviesText.Text = L.S("movies");
        NavSeriesText.Text = L.S("series");
        NavFavText.Text = L.S("favorites");
        NavSportsText.Text = L.S("sports");
        MultiBtn.Content = "⊞  " + L.S("multiview");
        SetThemeTitle.Text = L.S("theme");
        SetUpdateTitle.Text = L.S("update");
        UpdateBtn.Content = L.S("check_update");
        UpdateBadge.Content = "⬆  " + L.S("update_available");
        NavSettingsText.Text = L.S("settings");
        SearchHint.Text = L.S("search");
        MacLabel.Text = L.S("device");
        SeriesBack.Content = "‹  " + L.S("back");
        SetLangTitle.Text = L.S("language");
        SetPlTitle.Text = L.S("playlists");
        UseProfileBtn.Content = L.S("use");
        AddProfileBtn.Content = "+  " + L.S("add_playlist");
        RemoveProfileBtn.Content = L.S("remove");
        ReloadBtn.Content = "⟳  " + L.S("reload");
        SetAccountTitle.Text = L.S("account");
        LoginTitle.Text = L.S("login_title");
        ServerLabel.Text = L.S("server");
        UserLabel.Text = L.S("username");
        PassLabel.Text = L.S("password");
        M3uLabel.Text = L.S("m3u_link");
        LoginBtn.Content = L.S("login");
        LoginCancel.Content = L.S("back");
        ActTitle.Text = L.S("act_title");
        ActMacLabel.Text = L.S("device");
        ActRetry.Content = L.S("retry");
        ActCopy.Content = L.S("copy");
        ActRenew.Content = L.S("renew");
        UpdateSearchHint();
        UpdateExpiry(null);
    }

    void UpdateSearchHint() => SearchHint.Visibility = string.IsNullOrEmpty(SearchBox.Text) ? Visibility.Visible : Visibility.Collapsed;

    long? subExpiry;
    void UpdateExpiry(long? exp)
    {
        if (exp != null) subExpiry = exp;
        var e = subExpiry ?? panel?.ExpiresAt;
        ExpiryText.Text = L.S("expiry") + ": " + (e is long t
            ? DateTimeOffset.FromUnixTimeSeconds(t).LocalDateTime.ToString("yyyy/MM/dd")
            : L.S("unlimited"));
    }

    // ===================== البداية =====================

    async Task Start()
    {
        HideAll();
        Status(L.S("loading"));
        panel = await SkyPanel.Sync();
        if (!panel.Ok)
        {
            ShowActivation(panel.Error == "network" ? L.S("act_offline") : panel.Error ?? L.S("act_offline"), false);
            return;
        }
        if (!panel.Allowed)
        {
            var msg = panel.Status switch
            {
                "expired" => L.S("act_expired"),
                "blocked" => L.S("act_blocked"),
                _ => L.S("act_pending")
            };
            ShowActivation(msg, true);
            return;
        }
        ActOverlay.Visibility = Visibility.Collapsed;
        ping.Start();
        // ثيم اللوحة (إذا المستخدم ما اختار ثيم بنفسه)
        if (!string.IsNullOrWhiteSpace(panel.Theme) && panel.Theme != Settings.Current.PanelTheme)
        {
            Settings.Current.PanelTheme = panel.Theme;
            Settings.Save();
            if (string.IsNullOrWhiteSpace(Settings.Current.Theme)) Theme.Apply(Application.Current.Resources);
        }
        UpdateExpiry(null);

        // القوائم المضافة من اللوحة لهذا الجهاز
        var s = Settings.Current;
        s.Profiles.RemoveAll(p => p.FromPanel && panel.Playlists.All(x => x.Id != p.Id));
        foreach (var pl in panel.Playlists)
        {
            var old = s.Profiles.FirstOrDefault(p => p.Id == pl.Id);
            if (old != null) s.Profiles.Remove(old);
            s.Profiles.Insert(0, pl);
        }
        Settings.Save();

        // رسالة من اللوحة (مرة وحدة لكل رسالة)
        if (!string.IsNullOrWhiteSpace(panel.MessageBody))
        {
            var sig = (panel.MessageTitle ?? "") + "|" + panel.MessageBody;
            if (s.LastMessage != sig)
            {
                s.LastMessage = sig; Settings.Save();
                MessageBox.Show(this, panel.MessageBody, string.IsNullOrWhiteSpace(panel.MessageTitle) ? "DreamTV" : panel.MessageTitle);
            }
        }

        // حالة السيرفر (عطل / صيانة): تنبيه مرة وحدة لكل تحديث
        if (!string.IsNullOrEmpty(panel.SrvState) && panel.SrvState != "ok")
        {
            var key = panel.SrvState + ":" + panel.SrvAt;
            if (s.LastSrv != key)
            {
                s.LastSrv = key; Settings.Save();
                var m = !L.Ar && !string.IsNullOrWhiteSpace(panel.SrvMsgEn) ? panel.SrvMsgEn : panel.SrvMsg;
                MessageBox.Show(this, string.IsNullOrWhiteSpace(m) ? L.S("srv_default") : m, L.S(panel.SrvState == "down" ? "srv_down" : "srv_warn"));
            }
        }

        if (s.Active == null) { ShowLogin(); return; }
        await UseProfile(s.Active, false);
    }

    void ShowActivation(string msg, bool showRenew)
    {
        HideAll();
        StatusText.Text = "";
        ActMsg.Text = msg;
        ActMac.Text = Device.Mac;
        ActRenew.Visibility = showRenew && !string.IsNullOrWhiteSpace(panel?.PayUrl) ? Visibility.Visible : Visibility.Collapsed;
        ActOverlay.Visibility = Visibility.Visible;
    }

    async void ActRetry_Click(object sender, RoutedEventArgs e) { ActOverlay.Visibility = Visibility.Collapsed; await Start(); }

    void ActCopy_Click(object sender, RoutedEventArgs e)
    {
        try { Clipboard.SetText(Device.Mac); ShowToast(L.S("copied")); } catch { }
    }

    void ActRenew_Click(object sender, RoutedEventArgs e) => OpenUrl(panel?.PayUrl);

    static void OpenUrl(string url)
    {
        if (string.IsNullOrWhiteSpace(url)) return;
        try { Process.Start(new ProcessStartInfo(url) { UseShellExecute = true }); } catch { }
    }

    // ===================== الاشتراك =====================

    async Task<bool> UseProfile(Profile p, bool fromLogin)
    {
        current = p;
        cache.Clear();
        m3uCats.Clear(); m3uItems.Clear();
        subExpiry = null;
        Status(L.S("loading"));
        try
        {
            if (p.Kind == "m3u")
            {
                m3uMode = true; xt = null;
                var (c, i) = await Task.Run(() => M3u.Load(p.Url));
                m3uCats = c; m3uItems = i;
                if (i.Count == 0) throw new Exception("empty");
            }
            else
            {
                m3uMode = false;
                xt = new Xtream(p);
                var exp = await xt.Login();
                UpdateExpiry(exp);
                if (exp == null) { subExpiry = null; ExpiryText.Text = L.S("expiry") + ": " + L.S("unlimited"); }
            }
        }
        catch
        {
            if (fromLogin) return false;
            Status(L.S("load_fail"));
            NavSettings.IsChecked = true;
            return false;
        }
        Settings.Current.CurrentProfile = p.Id;
        Settings.Save();
        if (NavLive.IsChecked == true) await ShowSection("live"); else NavLive.IsChecked = true;
        return true;
    }

    void ShowLogin()
    {
        HideAll();
        StatusText.Text = "";
        LoginError.Visibility = Visibility.Collapsed;
        ServerList.Items.Clear();
        foreach (var d in panel?.Dns ?? new()) ServerList.Items.Add(new ListBoxItem { Content = d.Name, Tag = d.Url, Style = (Style)FindResource("RowItem") });
        ServerList.Items.Add(new ListBoxItem { Content = L.S("custom_server"), Tag = "", Style = (Style)FindResource("RowItem") });
        ServerList.SelectedIndex = 0;
        UserBox.Text = ""; PassBox.Password = ""; M3uBox.Text = "";
        LoginCancel.Visibility = Settings.Current.Profiles.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
        LoginOverlay.Visibility = Visibility.Visible;
        UserBox.Focus();
        _ = RunPair();
    }

    // ===================== أضف من جوالك (QR) =====================

    int pairToken;

    async Task RunPair()
    {
        var token = ++pairToken;
        QrTitle.Text = L.S("qr_title");
        while (token == pairToken && LoginOverlay.Visibility == Visibility.Visible)
        {
            string code; int exp;
            try { (code, exp) = await Pair.New(); } catch { code = null; exp = 0; }
            if (token != pairToken) return;
            if (string.IsNullOrEmpty(code))
            {
                QrImg.Source = null; QrCode.Text = ""; QrHint.Text = L.S("qr_offline");
                await Task.Delay(15000);
                continue;
            }
            QrImg.Source = Pair.QrImage(Pair.Link(code));
            QrCode.Text = code.Length == 8 ? code[..4] + "-" + code[4..] : code;
            QrHint.Text = L.S("qr_hint");
            var until = DateTime.Now.AddSeconds(Math.Max(30, exp - 15));
            while (token == pairToken && DateTime.Now < until && LoginOverlay.Visibility == Visibility.Visible)
            {
                await Task.Delay(3000);
                if (token != pairToken) return;
                (string Status, Profile Data) r;
                try { r = await Pair.Poll(code); } catch { continue; }
                if (r.Status == "expired") break;
                if (r.Status == "done" && r.Data != null)
                {
                    ShowToast(L.S("qr_received"));
                    if (r.Data.Kind == "m3u" && !string.IsNullOrWhiteSpace(r.Data.Url)) M3uBox.Text = r.Data.Url;
                    else
                    {
                        M3uBox.Text = "";
                        UserBox.Text = r.Data.Username;
                        PassBox.Password = r.Data.Password;
                        if (!string.IsNullOrWhiteSpace(r.Data.Server))
                        {
                            ServerList.SelectedIndex = ServerList.Items.Count - 1;   // «سيرفر آخر»
                            CustomServer.Text = r.Data.Server;
                        }
                    }
                    pairToken++;
                    Login_Click(this, new RoutedEventArgs());
                    return;
                }
            }
        }
    }

    void ServerList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        var tag = (ServerList.SelectedItem as ListBoxItem)?.Tag as string;
        CustomServer.Visibility = tag == "" ? Visibility.Visible : Visibility.Collapsed;
    }

    async void Login_Click(object sender, RoutedEventArgs e)
    {
        LoginError.Visibility = Visibility.Collapsed;
        LoginBtn.IsEnabled = false;
        try
        {
            Profile p;
            if (!string.IsNullOrWhiteSpace(M3uBox.Text))
            {
                p = new Profile { Kind = "m3u", Url = M3uBox.Text.Trim(), Name = "M3U" };
            }
            else
            {
                var item = ServerList.SelectedItem as ListBoxItem;
                var server = (item?.Tag as string) is string t && t != "" ? t : CustomServer.Text.Trim();
                if (server == "" || UserBox.Text.Trim() == "" || PassBox.Password.Trim() == "") { LoginFail(); return; }
                p = new Profile
                {
                    Kind = "xtream", Server = server, Username = UserBox.Text.Trim(), Password = PassBox.Password.Trim(),
                    Name = (item?.Tag as string) is string t2 && t2 != "" ? item.Content as string : Xtream.NormalizeHost(server)
                };
            }
            if (!await UseProfile(p, true)) { LoginFail(); return; }
            Settings.Current.Profiles.RemoveAll(x => !x.FromPanel && x.Kind == p.Kind && x.Server == p.Server && x.Username == p.Username && x.Url == p.Url);
            Settings.Current.Profiles.Add(p);
            Settings.Current.CurrentProfile = p.Id;
            Settings.Save();
            LoginOverlay.Visibility = Visibility.Collapsed;
        }
        finally { LoginBtn.IsEnabled = true; }
    }

    void LoginFail()
    {
        LoginError.Text = L.S("login_fail");
        LoginError.Visibility = Visibility.Visible;
        StatusText.Text = "";
    }

    async void LoginCancel_Click(object sender, RoutedEventArgs e)
    {
        LoginOverlay.Visibility = Visibility.Collapsed;
        if (current == null && Settings.Current.Active != null) await UseProfile(Settings.Current.Active, false);
    }

    // ===================== المحتوى =====================

    async Task<(List<Category> cats, List<Item> items)> GetKind(Kind k)
    {
        if (cache.TryGetValue(k, out var v)) return v;
        if (m3uMode)
        {
            var prefix = k == Kind.Live ? "L|" : "M|";
            v = k == Kind.Series
                ? (new List<Category>(), new List<Item>())
                : (m3uCats.Where(c => c.Id.StartsWith(prefix)).ToList(), m3uItems.Where(i => i.Kind == k).ToList());
        }
        else
        {
            if (xt == null) return (new(), new());
            // التحميل وقراءة الـJSON (ممكن عشرات الآلاف) في خيط جانبي عشان الواجهة ما تعلّق
            var x = xt;
            var ct = Task.Run(() => x.Categories(k));
            var st = Task.Run(() => x.Streams(k));
            await Task.WhenAll(ct, st);
            v = (ct.Result, st.Result);
        }
        cache[k] = v;
        return v;
    }

    async void Nav_Checked(object sender, RoutedEventArgs e)
    {
        var s = sender == NavLive ? "live" : sender == NavMovies ? "movies" : sender == NavSeries ? "series"
            : sender == NavSports ? "sports" : sender == NavFav ? "fav" : "settings";
        await ShowSection(s);
    }

    async Task ShowSection(string s)
    {
        section = s;
        SearchBox.Text = "";
        HideContent();
        MultiBtn.Visibility = s == "live" ? Visibility.Visible : Visibility.Collapsed;
        if (s == "settings") { ShowSettings(); return; }
        if (s == "sports") { CatPanel.Visibility = Visibility.Collapsed; await LoadSports(); sportsTimer.Start(); return; }
        sportsTimer.Stop();
        if (current == null) { ShowLogin(); return; }
        CatPanel.Visibility = Visibility.Visible;
        var token = ++loadToken;
        Status(L.S("loading"));
        CatList.ItemsSource = null;
        try
        {
            var cats = new List<Category>();
            if (s == "fav")
            {
                cats.Add(new Category { Id = "fav:" + Kind.Live, Name = L.S("live") });
                cats.Add(new Category { Id = "fav:" + Kind.Movie, Name = L.S("movies") });
                if (!m3uMode) cats.Add(new Category { Id = "fav:" + Kind.Series, Name = L.S("series") });
            }
            else
            {
                kind = s == "live" ? Kind.Live : s == "movies" ? Kind.Movie : Kind.Series;
                var (c, items) = await GetKind(kind);
                if (token != loadToken) return;
                if (kind == Kind.Live) cats.Add(new Category { Id = CatAll, Name = L.S("all") });
                cats.Add(new Category { Id = CatFav, Name = "★  " + L.S("favorites") });
                if (kind == Kind.Movie && Settings.Current.Resume.Keys.Any(k => k.StartsWith("M:")))
                    cats.Add(new Category { Id = CatCont, Name = "⏯  " + L.S("continue") });
                // قفل الأطفال: أقسام الكبار مخفية لين يُفتح القفل
                hiddenCats = c.Where(x => Parental.Hidden(x.Name)).Select(x => x.Id).ToHashSet();
                cats.AddRange(c.Where(x => !hiddenCats.Contains(x.Id)));
                if (hiddenCats.Count > 0) cats.Add(new Category { Id = CatLock, Name = "🔒  " + L.S("parental_unlock") });
            }
            CatList.ItemsSource = cats;
            StatusText.Text = "";
            // أول قسم فيه محتوى
            int idx = 0;
            if (s != "fav" && kind != Kind.Live) idx = cats.FindIndex(x => !x.Id.StartsWith("__"));
            CatList.SelectedIndex = Math.Max(0, idx);
        }
        catch
        {
            if (token == loadToken) Status(L.S("load_fail"));
        }
    }

    async void CatList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (CatList.SelectedItem is not Category c) return;
        if (c.Id == CatLock)
        {
            if (Parental.Unlock(this)) await ShowSection(section);
            return;
        }
        SearchBox.Text = "";
        await ShowCategory(c);
    }

    async Task ShowCategory(Category c)
    {
        SeriesPanel.Visibility = Visibility.Collapsed;
        List<Item> list;
        Kind k = kind;
        if (c.Id.StartsWith("fav:"))
        {
            k = Enum.Parse<Kind>(c.Id[4..]);
            var (_, items) = await GetKind(k);
            list = items.Where(i => Settings.Current.Favorites.Contains(i.Key)).ToList();
        }
        else
        {
            var (_, items) = await GetKind(kind);
            var favs = Settings.Current.Favorites; var res = Settings.Current.Resume; var cid = c.Id; var hid = hiddenCats;
            list = await Task.Run(() => cid switch
            {
                CatAll => hid.Count == 0 ? items : items.Where(i => !hid.Contains(i.CategoryId)).ToList(),
                CatFav => items.Where(i => favs.Contains(i.Key)).ToList(),
                CatCont => items.Where(i => res.ContainsKey(i.Key)).ToList(),
                _ => items.Where(i => i.CategoryId == cid).ToList()
            });
        }
        ShowItems(list, k);
    }

    void ShowItems(List<Item> list, Kind k)
    {
        shown = list;
        if (k == Kind.Live)
        {
            PosterList.Visibility = Visibility.Collapsed;
            PosterList.ItemsSource = null;
            LiveList.ItemsSource = list;
            LiveList.Visibility = Visibility.Visible;
        }
        else
        {
            LiveList.Visibility = Visibility.Collapsed;
            LiveList.ItemsSource = null;
            // البوسترات: نعرض 60 60 مع النزول (بدل مئات الصور مرة وحدة اللي تعلّق البرنامج)
            posterAll = list;
            posterShown = new System.Collections.ObjectModel.ObservableCollection<Item>(list.Take(PosterPage));
            PosterList.ItemsSource = posterShown;
            PosterList.Visibility = Visibility.Visible;
            HookPosterScroll();
        }
        StatusText.Text = list.Count == 0 ? L.S("empty") : "";
    }

    const int PosterPage = 60;
    List<Item> posterAll = new();
    System.Collections.ObjectModel.ObservableCollection<Item> posterShown = new();
    bool posterHooked;

    void HookPosterScroll()
    {
        if (posterHooked) return;
        PosterList.ApplyTemplate();
        var sv = FindChild<ScrollViewer>(PosterList);
        if (sv == null) { PosterList.Dispatcher.BeginInvoke(new Action(HookPosterScroll), DispatcherPriority.Loaded); return; }
        posterHooked = true;
        sv.ScrollChanged += (_, e) =>
        {
            if (sv.ScrollableHeight - sv.VerticalOffset < 600) MorePosters();
        };
    }

    void MorePosters()
    {
        if (posterShown.Count >= posterAll.Count) return;
        foreach (var it in posterAll.Skip(posterShown.Count).Take(PosterPage)) posterShown.Add(it);
    }

    static T FindChild<T>(DependencyObject d) where T : DependencyObject
    {
        for (int i = 0; i < System.Windows.Media.VisualTreeHelper.GetChildrenCount(d); i++)
        {
            var c = System.Windows.Media.VisualTreeHelper.GetChild(d, i);
            if (c is T t) return t;
            var r = FindChild<T>(c);
            if (r != null) return r;
        }
        return null;
    }

    // ===================== البحث =====================

    void SearchBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        UpdateSearchHint();
        search.Stop();
        search.Start();
    }

    async void RunSearch()
    {
        if (section is "settings" or "fav" or "sports" || current == null) return;
        var q = SearchBox.Text.Trim();
        if (q.Length == 0)
        {
            if (CatList.SelectedItem is Category c) await ShowCategory(c);
            return;
        }
        var (_, items) = await GetKind(kind);
        var hid = hiddenCats;
        var res = await Task.Run(() => items.Where(i => !hid.Contains(i.CategoryId) && i.Name.Contains(q, StringComparison.OrdinalIgnoreCase)).Take(400).ToList());
        if (q != SearchBox.Text.Trim()) return;   // المستخدم كمّل كتابة
        SeriesPanel.Visibility = Visibility.Collapsed;
        ShowItems(res, kind);
    }

    // ===================== التشغيل =====================

    Item ItemFrom(object src) => (src as FrameworkElement)?.DataContext as Item;

    void List_MouseDoubleClick(object sender, MouseButtonEventArgs e)
    {
        var it = ItemFrom(e.OriginalSource);
        if (it != null) Open(it);
    }

    void PosterList_Click(object sender, MouseButtonEventArgs e)
    {
        var it = ItemFrom(e.OriginalSource);
        if (it != null) Open(it);
    }

    void List_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key != Key.Enter) return;
        if ((sender as ListBox)?.SelectedItem is Item it) { Open(it); e.Handled = true; }
    }

    void List_MouseRightButtonUp(object sender, MouseButtonEventArgs e)
    {
        var it = ItemFrom(e.OriginalSource);
        if (it == null) return;
        var fav = Settings.Current.Favorites;
        if (!fav.Remove(it.Key)) { fav.Add(it.Key); ShowToast("★  " + L.S("fav_add") + ": " + it.Name); }
        else ShowToast(L.S("fav_del") + ": " + it.Name);
        Settings.Save();
    }

    string UrlFor(Item it) => m3uMode ? it.Url : xt?.UrlFor(it);

    void Open(Item it)
    {
        if (it.Kind == Kind.Series) { _ = OpenSeries(it); return; }
        if (it.Kind == Kind.Live)
        {
            // القائمة كلها عشان التنقل بين القنوات بالأسهم
            var list = shown.Where(x => x.Kind == Kind.Live).ToList();
            var idx = Math.Max(0, list.IndexOf(it));
            var entries = list.Select(x => new PlayEntry { Title = x.Name, Url = UrlFor(x), Key = x.Key, Kind = "live", StreamId = m3uMode ? null : x.Id, Icon = x.Icon }).ToList();
            Settings.Current.LastLive = it.Key;
            OpenPlayer(entries, idx, true);
            return;
        }
        var e = new PlayEntry { Title = it.Name, Url = UrlFor(it), Key = it.Key, Kind = "movie", Icon = it.Icon };
        OpenPlayer(new List<PlayEntry> { e }, 0, false);
    }

    async Task OpenSeries(Item s)
    {
        if (xt == null) return;
        openSeries = s;
        Status(L.S("loading"));
        try
        {
            seriesInfo = await xt.Series(s.Id);
        }
        catch { Status(L.S("load_fail")); return; }
        if (openSeries != s) return;
        StatusText.Text = "";
        PosterList.Visibility = Visibility.Collapsed;
        SeriesTitle.Text = s.Name;
        SeriesMeta.Text = string.Join("  •  ", new[] { seriesInfo.Year, s.RatingText, seriesInfo.Genre }.Where(x => !string.IsNullOrWhiteSpace(x)));
        SeriesPlot.Text = seriesInfo.Plot ?? "";
        var cover = seriesInfo.Cover ?? s.Icon;
        SeriesPoster.Source = new UrlImageConverter { Width = 300 }.Convert(cover, typeof(BitmapImage), null, null) as BitmapImage;
        var seasons = seriesInfo.Episodes.Select(x => x.Season).Distinct().OrderBy(x => x).ToList();
        SeasonList.ItemsSource = seasons.Select(x => L.S("seasons") + " " + x).ToList();
        SeasonList.Tag = seasons;
        SeriesPanel.Visibility = Visibility.Visible;
        SeasonList.SelectedIndex = seasons.Count > 0 ? 0 : -1;
        if (seasons.Count == 0) EpisodeList.ItemsSource = seriesInfo.Episodes;
    }

    void SeasonList_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (SeasonList.Tag is not List<int> seasons || SeasonList.SelectedIndex < 0 || seriesInfo == null) return;
        var sn = seasons[SeasonList.SelectedIndex];
        EpisodeList.ItemsSource = seriesInfo.Episodes.Where(x => x.Season == sn).ToList();
    }

    void EpisodeList_MouseDoubleClick(object sender, MouseButtonEventArgs e)
    {
        if ((e.OriginalSource as FrameworkElement)?.DataContext is Episode ep) PlayEpisode(ep);
    }

    void EpisodeList_KeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter && EpisodeList.SelectedItem is Episode ep) { PlayEpisode(ep); e.Handled = true; }
    }

    void PlayEpisode(Episode ep)
    {
        if (EpisodeList.ItemsSource is not List<Episode> eps) return;
        var title = openSeries?.Name ?? "";
        var entries = eps.Select(x => new PlayEntry { Title = $"{title} — S{x.Season:00}E{x.Number:00}", Url = x.Url, Key = "E:" + x.Id, Kind = "series" }).ToList();
        OpenPlayer(entries, Math.Max(0, eps.IndexOf(ep)), false);
    }

    void SeriesBack_Click(object sender, RoutedEventArgs e)
    {
        SeriesPanel.Visibility = Visibility.Collapsed;
        PosterList.Visibility = Visibility.Visible;
        openSeries = null;
    }

    // ===================== الإعدادات =====================

    void ShowSettings()
    {
        CatPanel.Visibility = Visibility.Collapsed;
        StatusText.Text = "";
        ProfileList.ItemsSource = null;
        ProfileList.ItemsSource = Settings.Current.Profiles.ToList();
        ProfileList.SelectedItem = Settings.Current.Profiles.FirstOrDefault(p => p.Id == current?.Id);
        var exp = subExpiry ?? panel?.ExpiresAt;
        AccountInfo.Text =
            L.S("device") + ": " + Device.Mac + "\n" +
            (current != null ? L.S("playlists") + ": " + current + "\n" : "") +
            (current?.Kind == "xtream" ? L.S("username") + ": " + current.Username + "\n" : "") +
            L.S("expiry") + ": " + (exp is long t ? DateTimeOffset.FromUnixTimeSeconds(t).LocalDateTime.ToString("yyyy/MM/dd") : L.S("unlimited")) + "\n" +
            L.S("version") + ": " + SkyPanel.Version;
        BuildThemes();
        SupportBtn.Content = "🎧  " + L.S("support");
        UpdateParentalBtn();
        if (newVersion == null && string.IsNullOrEmpty(UpdateText.Text)) UpdateText.Text = L.S("version") + " " + SkyPanel.Version;
        SettingsPanel.Visibility = Visibility.Visible;
    }

    void LangAr_Click(object sender, RoutedEventArgs e) { Settings.Current.Lang = "ar"; Settings.Save(); ApplyLang(); _ = ShowSection(section); }
    void LangEn_Click(object sender, RoutedEventArgs e) { Settings.Current.Lang = "en"; Settings.Save(); ApplyLang(); _ = ShowSection(section); }

    async void UseProfile_Click(object sender, RoutedEventArgs e)
    {
        if (ProfileList.SelectedItem is Profile p) await UseProfile(p, false);
    }

    void AddProfile_Click(object sender, RoutedEventArgs e) => ShowLogin();

    void Support_Click(object sender, RoutedEventArgs e) => Support.Show(this);

    async void Parental_Click(object sender, RoutedEventArgs e)
    {
        Parental.Manage(this);
        UpdateParentalBtn();
        if (section != "settings") await ShowSection(section);
    }

    void UpdateParentalBtn() =>
        ParentalBtn.Content = "🔒  " + L.S("parental") + ": " + (Parental.HasPin ? L.S("on") : L.S("off"));

    void RemoveProfile_Click(object sender, RoutedEventArgs e)
    {
        if (ProfileList.SelectedItem is not Profile p || p.FromPanel) return;
        Settings.Current.Profiles.Remove(p);
        if (Settings.Current.CurrentProfile == p.Id) Settings.Current.CurrentProfile = null;
        Settings.Save();
        ShowSettings();
    }

    async void Reload_Click(object sender, RoutedEventArgs e)
    {
        if (current != null) await UseProfile(current, false);
    }

    // ===================== المشغّل داخل البرنامج =====================

    void OpenPlayer(List<PlayEntry> entries, int index, bool live)
    {
        ClosePlayer();
        CloseMulti();
        player = new PlayerView(entries, index, live)
        {
            Epg = EpgFor,
            SetFullscreen = SetFullscreen,
            Catchup = e => _ = OpenCatchup(e)
        };
        player.Closed += ClosePlayer;
        PlayerHost.Children.Add(player);
        PlayerHost.Visibility = Visibility.Visible;
    }

    /** إعادة البرامج: قائمة البرامج اللي انعرضت ونشغّل اللي يختاره من الأرشيف */
    async Task OpenCatchup(PlayEntry e)
    {
        if (xt == null || string.IsNullOrEmpty(e.StreamId)) { player?.Toast2(L.S("catchup_none")); return; }
        player?.Toast2(L.S("loading"));
        List<Catchup.Prog> progs;
        int offset;
        try
        {
            progs = await Catchup.Programs(xt.Host, xt.User, xt.Pass, e.StreamId);
            offset = await Catchup.ServerOffset(xt.Host, xt.User, xt.Pass);
        }
        catch { player?.Toast2(L.S("catchup_none")); return; }
        var cutoff = DateTimeOffset.UtcNow.AddDays(-7).ToUnixTimeSeconds();
        progs = progs.Where(p => p.End > cutoff).ToList();
        var labels = progs.Select(p => DateTimeOffset.FromUnixTimeSeconds(p.Start).LocalDateTime.ToString("ddd dd/MM  HH:mm") + "   " + p.Title).ToList();
        var pick = Ui.Pick(this, "⟲  " + L.S("catchup") + " — " + e.Title, labels, L.S("catchup_none"));
        if (pick < 0) return;
        var pr = progs[pick];
        var url = Catchup.Url(xt.Host, xt.User, xt.Pass, e.StreamId, pr.Start, pr.End, offset);
        OpenPlayer(new List<PlayEntry> { new PlayEntry { Title = e.Title + " — " + pr.Title, Url = url, Key = "C:" + e.StreamId + ":" + pr.Start, Kind = "movie", Icon = e.Icon } }, 0, false);
    }

    void ClosePlayer()
    {
        if (player == null) return;
        var p = player;
        player = null;
        p.Stop();
        if (p.IsFull) SetFullscreen(false);
        PlayerHost.Children.Remove(p);
        if (multi == null) PlayerHost.Visibility = Visibility.Collapsed;
        // الرجوع: التحديد على آخر قناة
        Activate();
    }

    void Multi_Click(object sender, RoutedEventArgs e)
    {
        var list = shown.Where(x => x.Kind == Kind.Live).ToList();
        if (list.Count == 0) return;
        ClosePlayer();
        CloseMulti();
        var entries = list.Select(x => new PlayEntry { Title = x.Name, Url = UrlFor(x), Key = x.Key, Kind = "live", Icon = x.Icon }).ToList();
        multi = new MultiView(entries);
        multi.Closed += CloseMulti;
        PlayerHost.Children.Add(multi);
        PlayerHost.Visibility = Visibility.Visible;
        SkyPanel.NowTitle = L.S("multiview"); SkyPanel.NowKind = "live";
    }

    void CloseMulti()
    {
        if (multi == null) return;
        var m = multi;
        multi = null;
        m.Stop();
        PlayerHost.Children.Remove(m);
        if (player == null) PlayerHost.Visibility = Visibility.Collapsed;
        SkyPanel.NowTitle = null; SkyPanel.NowKind = null;
    }

    WindowState preFullState;
    void SetFullscreen(bool on)
    {
        if (on)
        {
            preFullState = WindowState;
            WindowStyle = WindowStyle.None;
            ResizeMode = ResizeMode.NoResize;
            if (WindowState == WindowState.Maximized) WindowState = WindowState.Normal;
            WindowState = WindowState.Maximized;
        }
        else
        {
            WindowStyle = WindowStyle.SingleBorderWindow;
            ResizeMode = ResizeMode.CanResize;
            WindowState = preFullState;
        }
    }

    /** البرنامج الحالي والتالي للقناة */
    async Task<string> EpgFor(PlayEntry e)
    {
        if (xt == null || string.IsNullOrEmpty(e.StreamId)) return null;
        var list = await xt.ShortEpg(e.StreamId);
        var now = DateTime.Now;
        var cur = list.FirstOrDefault(x => x.Start <= now && x.End > now);
        var next = list.FirstOrDefault(x => x.Start >= (cur.Title != null ? cur.End : now));
        var parts = new List<string>();
        if (cur.Title != null) parts.Add(L.S("now") + ": " + cur.Title + $"  ({cur.Start:HH:mm}–{cur.End:HH:mm})");
        if (next.Title != null) parts.Add(L.S("next") + ": " + next.Title + $"  ({next.Start:HH:mm})");
        return string.Join("\n", parts);
    }

    // ===================== الرياضة =====================

    async Task LoadSports()
    {
        if (SportsList.Items.Count == 0) Status(L.S("loading"));
        try
        {
            var list = await Sports.Load();
            if (section != "sports") return;
            SportsList.ItemsSource = list;
            SportsList.Visibility = Visibility.Visible;
            StatusText.Text = list.Count == 0 ? L.S("no_matches") : "";
        }
        catch { if (section == "sports" && SportsList.Items.Count == 0) Status(L.S("load_fail")); }
    }

    /** دبل كليك على مباراة: نفتح البث المباشر ونبحث عن قناتها */
    async void SportsList_MouseDoubleClick(object sender, MouseButtonEventArgs e)
    {
        if (SportsList.SelectedItem is not Match m || string.IsNullOrWhiteSpace(m.Channel)) return;
        NavLive.IsChecked = true;
        await Task.Delay(300);
        SearchBox.Text = m.Channel.Split(' ').FirstOrDefault() ?? m.Channel;
    }

    // ===================== الثيم + التحديث =====================

    void BuildThemes()
    {
        ThemePanel.Children.Clear();
        var cur = Theme.Current.Id;
        foreach (var t in Theme.All)
        {
            var b = new Button
            {
                Content = (t.Id == cur ? "✓ " : "") + t.Name,
                Style = (Style)FindResource(t.Id == cur ? "Btn" : "Ghost"),
                Margin = new Thickness(0, 0, 8, 8),
                Tag = t.Id
            };
            b.Click += (_, _) =>
            {
                Settings.Current.Theme = (string)b.Tag;
                Settings.Save();
                Theme.Apply(Application.Current.Resources);
                BuildThemes();
            };
            ThemePanel.Children.Add(b);
        }
    }

    async Task CheckUpdate(bool manual)
    {
        if (manual) UpdateText.Text = L.S("loading");
        newVersion = await Updater.Check();
        UpdateBadge.Visibility = newVersion != null ? Visibility.Visible : Visibility.Collapsed;
        if (newVersion != null)
        {
            UpdateText.Text = L.S("update_available") + ": " + newVersion;
            UpdateBtn.Content = L.S("update_now");
        }
        else if (manual) UpdateText.Text = L.S("update_none") + " (" + SkyPanel.Version + ")";
    }

    async void Update_Click(object sender, RoutedEventArgs e)
    {
        if (newVersion == null) { await CheckUpdate(true); return; }
        await RunUpdate();
    }

    async void UpdateBadge_Click(object sender, RoutedEventArgs e)
    {
        NavSettings.IsChecked = true;
        await RunUpdate();
    }

    async Task RunUpdate()
    {
        UpdateBtn.IsEnabled = false; UpdateBadge.IsEnabled = false;
        var prog = new Progress<int>(p => { UpdateText.Text = L.S("updating") + " " + p + "%"; UpdateBadge.Content = "⬆  " + p + "%"; });
        player?.Stop(); multi?.Stop();
        var ok = await Updater.DownloadAndRun(prog);
        if (ok) { Settings.Save(); Application.Current.Shutdown(); return; }
        UpdateText.Text = L.S("load_fail");
        UpdateBtn.IsEnabled = true; UpdateBadge.IsEnabled = true;
    }

    // ===================== أدوات =====================

    void HideContent()
    {
        LiveList.Visibility = Visibility.Collapsed;
        PosterList.Visibility = Visibility.Collapsed;
        SeriesPanel.Visibility = Visibility.Collapsed;
        SettingsPanel.Visibility = Visibility.Collapsed;
        SportsList.Visibility = Visibility.Collapsed;
    }

    void HideAll()
    {
        HideContent();
        LoginOverlay.Visibility = Visibility.Collapsed;
        ActOverlay.Visibility = Visibility.Collapsed;
    }

    void Status(string s) => StatusText.Text = s;

    public void ShowToast(string s)
    {
        ToastText.Text = s;
        Toast.Visibility = Visibility.Visible;
        toast.Stop(); toast.Start();
    }
}
