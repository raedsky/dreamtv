using System.Net.Http;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Text.RegularExpressions;

namespace DreamTV.Core;

/** نوافذ بسيطة مبنية بالكود بنفس شكل البرنامج */
public static class Ui
{
    public static Window Dialog(Window owner, string title, double w = 560, double h = 520)
    {
        var win = new Window
        {
            Title = title, Width = w, Height = h, Owner = owner,
            WindowStartupLocation = WindowStartupLocation.CenterOwner,
            Foreground = Brushes.White, FontFamily = new FontFamily("Segoe UI"),
            FlowDirection = L.Ar ? FlowDirection.RightToLeft : FlowDirection.LeftToRight,
            ResizeMode = ResizeMode.CanResizeWithGrip, ShowInTaskbar = false
        };
        win.SetResourceReference(Control.BackgroundProperty, "WindowBg");
        return win;
    }

    public static Button Btn(string text, bool ghost = false)
    {
        var b = new Button { Content = text, Margin = new Thickness(0, 0, 10, 0), Padding = new Thickness(18, 8, 18, 8) };
        b.SetResourceReference(FrameworkElement.StyleProperty, ghost ? "Ghost" : "Btn");
        return b;
    }

    /** يسأل نص (رسالة / رمز سري) — يرجع null لو ألغى */
    public static string Prompt(Window owner, string title, string hint, bool multi = false, bool secret = false)
    {
        var win = Dialog(owner, title, 520, multi ? 360 : 230);
        var root = new StackPanel { Margin = new Thickness(22) };
        root.Children.Add(new TextBlock { Text = hint, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 0, 0, 10) });
        Control input;
        Func<string> read;
        if (secret)
        {
            var pb = new PasswordBox { FontSize = 18, Padding = new Thickness(10, 8, 10, 8), MaxLength = 8 };
            input = pb; read = () => pb.Password;
        }
        else
        {
            var tb = new TextBox { AcceptsReturn = multi, TextWrapping = TextWrapping.Wrap, Height = multi ? 140 : double.NaN, FontSize = 15,
                VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
            input = tb; read = () => tb.Text;
        }
        root.Children.Add(input);
        var row = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 16, 0, 0) };
        var ok = Btn(L.S("ok")); ok.IsDefault = true;
        var cancel = Btn(L.S("cancel"), true); cancel.IsCancel = true;
        string result = null;
        ok.Click += (_, _) => { result = read().Trim(); win.DialogResult = true; };
        row.Children.Add(ok); row.Children.Add(cancel);
        root.Children.Add(row);
        win.Content = root;
        win.Loaded += (_, _) => input.Focus();
        return win.ShowDialog() == true && !string.IsNullOrEmpty(result) ? result : null;
    }

    /** يختار من قائمة — يرجع رقم العنصر أو -1 */
    public static int Pick(Window owner, string title, IList<string> items, string empty = null)
    {
        var win = Dialog(owner, title, 600, 560);
        var root = new DockPanel { Margin = new Thickness(18) };
        var row = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 12, 0, 0) };
        DockPanel.SetDock(row, Dock.Bottom);
        var lb = new ListBox { ItemsSource = items, FontSize = 15 };
        lb.SetResourceReference(ItemsControl.ItemContainerStyleProperty, "RowItem");
        int picked = -1;
        void Go() { if (lb.SelectedIndex >= 0) { picked = lb.SelectedIndex; win.DialogResult = true; } }
        lb.MouseDoubleClick += (_, _) => Go();
        lb.KeyDown += (_, e) => { if (e.Key == System.Windows.Input.Key.Enter) Go(); };
        var ok = Btn(L.S("play")); ok.Click += (_, _) => Go();
        var cancel = Btn(L.S("cancel"), true); cancel.IsCancel = true;
        row.Children.Add(ok); row.Children.Add(cancel);
        root.Children.Add(row);
        if (items.Count == 0 && empty != null) root.Children.Add(new TextBlock { Text = empty, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(4, 10, 4, 0) });
        else root.Children.Add(lb);
        win.Content = root;
        win.Loaded += (_, _) => { if (items.Count > 0) { lb.SelectedIndex = items.Count - 1; lb.ScrollIntoView(lb.SelectedItem); lb.Focus(); } };
        return win.ShowDialog() == true ? picked : -1;
    }
}

// ===================== قفل الأطفال =====================

public static class Parental
{
    static readonly Regex Adult = new(@"(?i)(adult|xxx|porn|\+18|18\+|for adults|للكبار|كبار فقط|سكس)");
    /** فُتح القفل في هذه الجلسة */
    public static bool Unlocked;

    public static bool HasPin => !string.IsNullOrEmpty(Settings.Current.ParentalPin);
    public static bool IsAdult(string name) => !string.IsNullOrEmpty(name) && Adult.IsMatch(name);
    public static bool Hidden(string name) => HasPin && !Unlocked && IsAdult(name);

    static string Hash(string pin) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes("dreamtv-pin:" + pin + ":" + Settings.Current.FallbackId)));

    public static bool Check(string pin) => HasPin && Hash(pin) == Settings.Current.ParentalPin;

    /** من الإعدادات: تفعيل / تغيير / إلغاء الرمز */
    public static void Manage(Window owner)
    {
        if (HasPin)
        {
            var old = Ui.Prompt(owner, L.S("parental"), L.S("pin_current"), secret: true);
            if (old == null) return;
            if (!Check(old)) { MessageBox.Show(owner, L.S("pin_wrong"), L.S("parental")); return; }
            var r = MessageBox.Show(owner, L.S("pin_change_q"), L.S("parental"), MessageBoxButton.YesNoCancel);
            if (r == MessageBoxResult.Cancel) return;
            if (r == MessageBoxResult.No) { Settings.Current.ParentalPin = null; Settings.Save(); Unlocked = false; MessageBox.Show(owner, L.S("pin_removed"), L.S("parental")); return; }
        }
        var p1 = Ui.Prompt(owner, L.S("parental"), L.S("pin_new"), secret: true);
        if (p1 == null) return;
        if (p1.Length < 4 || !p1.All(char.IsDigit)) { MessageBox.Show(owner, L.S("pin_rule"), L.S("parental")); return; }
        var p2 = Ui.Prompt(owner, L.S("parental"), L.S("pin_again"), secret: true);
        if (p2 != p1) { MessageBox.Show(owner, L.S("pin_mismatch"), L.S("parental")); return; }
        Settings.Current.ParentalPin = Hash(p1); Settings.Save(); Unlocked = false;
        MessageBox.Show(owner, L.S("pin_set"), L.S("parental"));
    }

    /** يفتح القفل (يسأل الرمز) */
    public static bool Unlock(Window owner)
    {
        if (!HasPin || Unlocked) return true;
        var p = Ui.Prompt(owner, L.S("parental"), L.S("pin_current"), secret: true);
        if (p == null) return false;
        if (!Check(p)) { MessageBox.Show(owner, L.S("pin_wrong"), L.S("parental")); return false; }
        Unlocked = true;
        return true;
    }
}

// ===================== الدعم الفني (نفس تذاكر التطبيق) =====================

public class Ticket
{
    public long Id; public string Subject = ""; public string Status = ""; public bool Unread; public long At;
    public List<(bool Admin, string Body, long At)> Msgs = new();
    public override string ToString() =>
        (Unread ? "🔔 " : "") + "#" + Id + "  " + Subject + "  —  " + (Status == "closed" ? L.S("tk_closed") : L.S("tk_open")) +
        "  ·  " + DateTimeOffset.FromUnixTimeSeconds(At).LocalDateTime.ToString("yyyy/MM/dd HH:mm");
}

public static class Support
{
    static string Url(string act, string extra = "") =>
        SkyPanel.ApiUrl + "?act=" + act + "&mac=" + Net.E(Device.Mac) + "&dkey=" + Net.E(Device.Key) + extra;

    public static async Task<List<Ticket>> List()
    {
        var list = new List<Ticket>();
        using var doc = JsonDocument.Parse(await Net.Http.GetStringAsync(Url("tickets")));
        if (!doc.RootElement.TryGetProperty("tickets", out var arr) || arr.ValueKind != JsonValueKind.Array) throw new Exception("bad");
        foreach (var t in arr.EnumerateArray())
        {
            var tk = new Ticket { Id = t.Long("id"), Subject = t.Str("subject") ?? "", Status = t.Str("status") ?? "", Unread = t.Str("unread") == "1", At = t.Long("at") };
            if (t.TryGetProperty("msgs", out var ms) && ms.ValueKind == JsonValueKind.Array)
                foreach (var m in ms.EnumerateArray()) tk.Msgs.Add((m.Str("admin") == "1", m.Str("body") ?? "", m.Long("at")));
            list.Add(tk);
        }
        return list;
    }

    public static async Task<bool> Send(string act, long id, string subject, string body)
    {
        var json = JsonSerializer.Serialize(new Dictionary<string, object>
        {
            ["id"] = id, ["subject"] = subject ?? "", ["body"] = body,
            ["info"] = "Windows " + Environment.OSVersion.Version + " · app " + SkyPanel.Version + " · " + Device.Model
        });
        using var r = await Net.Http.PostAsync(Url(act), new StringContent(json, Encoding.UTF8, "application/json"));
        var txt = await r.Content.ReadAsStringAsync();
        return r.IsSuccessStatusCode && txt.Contains("\"ok\":true");
    }

    public static async Task Seen(long id) { try { using var _ = await Net.Http.GetAsync(Url("ticket_seen", "&id=" + id)); } catch { } }

    /** نافذة الدعم: التذاكر + فتح تذكرة جديدة + الرد */
    public static void Show(Window owner)
    {
        var win = Ui.Dialog(owner, L.S("support"), 720, 600);
        var root = new DockPanel { Margin = new Thickness(18) };
        var top = new StackPanel { Orientation = Orientation.Horizontal, Margin = new Thickness(0, 0, 0, 12) };
        DockPanel.SetDock(top, Dock.Top);
        var newBtn = Ui.Btn("＋ " + L.S("tk_new"));
        var refresh = Ui.Btn("⟳", true);
        top.Children.Add(newBtn); top.Children.Add(refresh);
        var status = new TextBlock { Margin = new Thickness(4, 6, 4, 6), TextWrapping = TextWrapping.Wrap };
        DockPanel.SetDock(status, Dock.Top);
        var list = new ListBox { FontSize = 15 };
        list.SetResourceReference(ItemsControl.ItemContainerStyleProperty, "RowItem");
        root.Children.Add(top); root.Children.Add(status); root.Children.Add(list);
        win.Content = root;

        async Task Load()
        {
            status.Text = L.S("loading");
            try
            {
                var items = await List();
                list.ItemsSource = items;
                status.Text = items.Count == 0 ? L.S("tk_none") : L.S("tk_hint");
            }
            catch { status.Text = L.S("tk_error"); }
        }

        newBtn.Click += async (_, _) =>
        {
            var cats = new[] { L.S("tk_c_stream"), L.S("tk_c_channel"), L.S("tk_c_sub"), L.S("tk_c_suggest"), L.S("tk_c_other") };
            var c = Ui.Pick(win, L.S("tk_new"), cats);
            if (c < 0) return;
            var body = Ui.Prompt(win, cats[c], L.S("tk_write"), multi: true);
            if (body == null) return;
            var ok = await Send("ticket_new", 0, cats[c], body);
            MessageBox.Show(win, ok ? L.S("tk_sent") : L.S("tk_error"), L.S("support"));
            await Load();
        };
        refresh.Click += async (_, _) => await Load();
        list.MouseDoubleClick += async (_, _) =>
        {
            if (list.SelectedItem is not Ticket t) return;
            var sb = new StringBuilder();
            foreach (var m in t.Msgs)
                sb.Append(m.Admin ? "🎧 " + L.S("tk_team") : "👤 " + L.S("tk_you")).Append("  ·  ")
                  .Append(DateTimeOffset.FromUnixTimeSeconds(m.At).LocalDateTime.ToString("yyyy/MM/dd HH:mm")).Append('\n')
                  .Append(m.Body).Append("\n\n");
            if (t.Unread) _ = Seen(t.Id);
            var reply = Ui.Prompt(win, "#" + t.Id + "  " + t.Subject, sb.ToString().Trim() + "\n\n— " + L.S("tk_reply_hint"), multi: true);
            if (reply != null)
            {
                var ok = await Send("ticket_reply", t.Id, null, reply);
                if (!ok) MessageBox.Show(win, L.S("tk_error"), L.S("support"));
            }
            await Load();
        };
        win.Loaded += async (_, _) => await Load();
        win.ShowDialog();
    }
}

// ===================== إعادة البرامج (Catch-up) =====================

public static class Catchup
{
    public record Prog(string Title, long Start, long End, bool Archived);

    public static async Task<List<Prog>> Programs(string host, string user, string pass, string streamId)
    {
        var url = $"{host}/player_api.php?username={Net.E(user)}&password={Net.E(pass)}&action=get_simple_data_table&stream_id={Net.E(streamId)}";
        var txt = await Net.Http.GetStringAsync(url);
        return await Task.Run(() =>
        {
            var list = new List<Prog>();
            using var doc = JsonDocument.Parse(txt);
            if (!doc.RootElement.TryGetProperty("epg_listings", out var arr) || arr.ValueKind != JsonValueKind.Array) return list;
            var now = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
            foreach (var e in arr.EnumerateArray())
            {
                var st = e.Long("start_timestamp"); var en = e.Long("stop_timestamp");
                if (st <= 0 || en <= 0 || en > now) continue;   // اللي خلص بس
                var t = e.Str("title") ?? "";
                try { t = Encoding.UTF8.GetString(Convert.FromBase64String(t)); } catch { }
                list.Add(new Prog(t.Trim(), st, en, e.Str("has_archive") == "1"));
            }
            return list.OrderBy(p => p.Start).ToList();
        });
    }

    /** فرق توقيت السيرفر عن UTC بالدقائق */
    public static async Task<int> ServerOffset(string host, string user, string pass)
    {
        try
        {
            using var doc = JsonDocument.Parse(await Net.Http.GetStringAsync($"{host}/player_api.php?username={Net.E(user)}&password={Net.E(pass)}"));
            if (!doc.RootElement.TryGetProperty("server_info", out var si)) return 0;
            var tz = si.Str("timezone");
            if (!string.IsNullOrWhiteSpace(tz))
                try { return (int)TimeZoneInfo.FindSystemTimeZoneById(tz).GetUtcOffset(DateTime.UtcNow).TotalMinutes; } catch { }
            var now = si.Long("timestamp_now"); var local = si.Str("time_now");
            if (now <= 0 || string.IsNullOrEmpty(local)) return 0;
            if (!DateTime.TryParse(local, System.Globalization.CultureInfo.InvariantCulture, System.Globalization.DateTimeStyles.AssumeUniversal | System.Globalization.DateTimeStyles.AdjustToUniversal, out var lt)) return 0;
            var diff = (new DateTimeOffset(lt, TimeSpan.Zero).ToUnixTimeSeconds() - now) / 60.0;
            return (int)(Math.Round(diff / 15.0) * 15);
        }
        catch { return 0; }
    }

    public static string Url(string host, string user, string pass, string streamId, long start, long end, int offsetMin)
    {
        var minutes = (int)Math.Max(1, Math.Ceiling((end - start) / 60.0));
        var t = DateTimeOffset.FromUnixTimeSeconds(start + offsetMin * 60L).UtcDateTime.ToString("yyyy-MM-dd:HH-mm", System.Globalization.CultureInfo.InvariantCulture);
        return $"{host}/timeshift/{user}/{pass}/{minutes}/{t}/{streamId}.ts";
    }
}
