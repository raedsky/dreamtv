using System.Net.Http;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace DreamTV.Core;

public static class Net
{
    public static readonly HttpClient Http = Create();

    static HttpClient Create()
    {
        var h = new HttpClient(new HttpClientHandler { AllowAutoRedirect = true, AutomaticDecompression = System.Net.DecompressionMethods.All })
        { Timeout = TimeSpan.FromSeconds(40) };
        h.DefaultRequestHeaders.UserAgent.ParseAdd("Mozilla/5.0 (Windows NT 10.0; Win64; x64) DreamTV/1.0");
        return h;
    }

    public static string E(string s) => Uri.EscapeDataString(s ?? "");

    public static string Str(this JsonElement e, string name)
    {
        if (e.ValueKind != JsonValueKind.Object || !e.TryGetProperty(name, out var v)) return null;
        return v.ValueKind switch
        {
            JsonValueKind.String => v.GetString(),
            JsonValueKind.Number => v.GetRawText(),
            JsonValueKind.True => "1",
            JsonValueKind.False => "0",
            _ => null
        };
    }

    public static int Int(this JsonElement e, string name) => int.TryParse(e.Str(name), out var i) ? i : 0;
    public static long Long(this JsonElement e, string name) => long.TryParse(e.Str(name), out var i) ? i : 0;
}

// ===================== لوحة سكاي (api.php) =====================

public class PanelState
{
    public bool Ok;            // وصل رد من اللوحة
    public string Status;      // active | trial | pending | expired | blocked
    public bool Allowed;
    public long? ExpiresAt;
    public List<(string Name, string Url)> Dns = new();
    public List<Profile> Playlists = new();
    public string MessageTitle, MessageBody;
    public string PayUrl;
    public string Theme;
    public string Error;
    /** حالة السيرفر: ok / warn / down */
    public string SrvState, SrvMsg, SrvMsgEn;
    public long SrvAt;
}

public static class SkyPanel
{
    public const string ApiUrl = "https://skytv.online/panel/api.php";
    public static string Version = typeof(SkyPanel).Assembly.GetName().Version?.ToString(3) ?? "1.0.0";
    public static string NowTitle, NowKind;

    static string Base(string act = null) =>
        ApiUrl + "?mac=" + Net.E(Device.Mac) + "&dkey=" + Net.E(Device.Key) + (act != null ? "&act=" + act : "");

    public static async Task<PanelState> Sync()
    {
        string body = null;
        try
        {
            var url = Base() + "&model=" + Net.E(Device.Model) + "&v=" + Net.E("win-" + Version);
            using var r = await Net.Http.GetAsync(url);
            body = await r.Content.ReadAsStringAsync();
            var st = Parse(body);
            if (st.Ok) { Settings.Current.PanelCache = body; Settings.Save(); }
            return st;
        }
        catch
        {
            // بدون نت: آخر حالة محفوظة
            if (Settings.Current.PanelCache != null) return Parse(Settings.Current.PanelCache);
            return new PanelState { Error = "network" };
        }
    }

    static PanelState Parse(string body)
    {
        var st = new PanelState();
        try
        {
            using var doc = JsonDocument.Parse(body);
            var root = doc.RootElement;
            if (root.TryGetProperty("error", out var err)) { st.Error = err.GetString(); return st; }
            if (!root.TryGetProperty("device", out var d) || d.ValueKind != JsonValueKind.Object) return st;
            st.Ok = true;
            st.Status = d.Str("status");
            st.Allowed = d.Str("allowed") == "1";
            var ex = d.Long("expires_at");
            st.ExpiresAt = ex > 0 ? ex : null;
            if (root.TryGetProperty("dns", out var dns) && dns.ValueKind == JsonValueKind.Array)
                foreach (var x in dns.EnumerateArray())
                {
                    var u = x.Str("url");
                    if (!string.IsNullOrWhiteSpace(u)) st.Dns.Add((x.Str("name") ?? u, u));
                }
            if (root.TryGetProperty("playlists", out var pls) && pls.ValueKind == JsonValueKind.Array)
                foreach (var x in pls.EnumerateArray())
                {
                    var kind = (x.Str("kind") ?? "xtream").ToLowerInvariant();
                    st.Playlists.Add(new Profile
                    {
                        Id = "panel:" + x.Str("id"),
                        Name = x.Str("name") ?? "",
                        Kind = kind == "m3u" ? "m3u" : "xtream",
                        Server = x.Str("server") ?? "",
                        Username = x.Str("username") ?? "",
                        Password = x.Str("password") ?? "",
                        Url = x.Str("url") ?? "",
                        FromPanel = true
                    });
                }
            if (root.TryGetProperty("message", out var m) && m.ValueKind == JsonValueKind.Object)
            {
                st.MessageTitle = m.Str("title");
                st.MessageBody = m.Str("body");
            }
            st.PayUrl = root.Str("pay_url");
            st.Theme = root.Str("theme");
            if (root.TryGetProperty("srv", out var sv) && sv.ValueKind == JsonValueKind.Object)
            {
                st.SrvState = sv.Str("s"); st.SrvMsg = sv.Str("m"); st.SrvMsgEn = sv.Str("m_en"); st.SrvAt = sv.Long("at");
            }
        }
        catch { st.Error = "bad_response"; }
        return st;
    }

    /** نبضة «متصل» + ماذا يشاهد الآن (كل دقيقة) */
    public static async Task Ping()
    {
        try
        {
            var url = Base("ping") + "&w=" + Net.E(NowTitle ?? "") + "&k=" + Net.E(NowKind ?? "");
            using var r = await Net.Http.GetAsync(url);
        }
        catch { }
    }
}

// ===================== Xtream Codes =====================

public class Xtream
{
    readonly string host, user, pass;
    public string Host => host;
    public string User => user;
    public string Pass => pass;

    public Xtream(Profile p)
    {
        host = NormalizeHost(p.Server);
        user = p.Username.Trim();
        pass = p.Password.Trim();
    }

    public static string NormalizeHost(string s)
    {
        s = (s ?? "").Trim().TrimEnd('/');
        if (s.Length > 0 && !s.StartsWith("http", StringComparison.OrdinalIgnoreCase)) s = "http://" + s;
        // لو المستخدم لصق رابط كامل (get.php أو player_api.php) ناخذ الأساس فقط
        var m = Regex.Match(s, @"^(https?://[^/]+)", RegexOptions.IgnoreCase);
        return m.Success ? m.Groups[1].Value : s;
    }

    string Api(string action = null, string extra = "") =>
        $"{host}/player_api.php?username={Net.E(user)}&password={Net.E(pass)}" + (action != null ? "&action=" + action : "") + extra;

    async Task<JsonDocument> Get(string url)
    {
        var s = await Net.Http.GetStringAsync(url);
        return JsonDocument.Parse(s);
    }

    /** يتأكد من الحساب — يرجع تاريخ الانتهاء (أو null = غير محدود). يرمي استثناء إذا الحساب غلط */
    public async Task<long?> Login()
    {
        using var doc = await Get(Api());
        var root = doc.RootElement;
        if (!root.TryGetProperty("user_info", out var ui) || ui.Str("auth") == "0")
            throw new Exception("auth");
        var st = (ui.Str("status") ?? "").ToLowerInvariant();
        if (st != "" && st != "active") throw new Exception("status:" + st);
        var exp = ui.Long("exp_date");
        return exp > 0 ? exp : null;
    }

    static string Act(Kind k, bool cats) => k switch
    {
        Kind.Live => cats ? "get_live_categories" : "get_live_streams",
        Kind.Movie => cats ? "get_vod_categories" : "get_vod_streams",
        _ => cats ? "get_series_categories" : "get_series"
    };

    public async Task<List<Category>> Categories(Kind k)
    {
        using var doc = await Get(Api(Act(k, true)));
        var list = new List<Category>();
        if (doc.RootElement.ValueKind != JsonValueKind.Array) return list;
        foreach (var x in doc.RootElement.EnumerateArray())
            list.Add(new Category { Id = x.Str("category_id") ?? "", Name = x.Str("category_name") ?? "" });
        return list;
    }

    public async Task<List<Item>> Streams(Kind k)
    {
        using var doc = await Get(Api(Act(k, false)));
        var list = new List<Item>();
        if (doc.RootElement.ValueKind != JsonValueKind.Array) return list;
        foreach (var x in doc.RootElement.EnumerateArray())
        {
            var it = new Item
            {
                Kind = k,
                Id = (k == Kind.Series ? x.Str("series_id") : x.Str("stream_id")) ?? "",
                Name = x.Str("name") ?? "",
                Icon = k == Kind.Series ? x.Str("cover") : x.Str("stream_icon"),
                CategoryId = x.Str("category_id") ?? "",
                Num = x.Int("num"),
                Ext = x.Str("container_extension"),
                Rating = x.Str("rating"),
                Added = k == Kind.Series ? x.Long("last_modified") : x.Long("added"),
                Archive = x.Int("tv_archive")
            };
            if (it.Id != "") list.Add(it);
        }
        return list;
    }

    public async Task<SeriesInfo> Series(string id)
    {
        using var doc = await Get(Api("get_series_info", "&series_id=" + Net.E(id)));
        var root = doc.RootElement;
        var si = new SeriesInfo();
        if (root.TryGetProperty("info", out var info) && info.ValueKind == JsonValueKind.Object)
        {
            si.Plot = info.Str("plot");
            si.Cover = info.Str("cover");
            si.Genre = info.Str("genre");
            si.Year = (info.Str("releaseDate") ?? info.Str("release_date") ?? "");
            if (si.Year.Length > 4) si.Year = si.Year[..4];
        }
        if (root.TryGetProperty("episodes", out var eps))
        {
            // episodes: { "1": [ ... ], "2": [ ... ] } (أو مصفوفة في بعض السيرفرات)
            IEnumerable<JsonElement> groups = eps.ValueKind == JsonValueKind.Object
                ? eps.EnumerateObject().Select(p => p.Value)
                : eps.ValueKind == JsonValueKind.Array ? eps.EnumerateArray() : Enumerable.Empty<JsonElement>();
            foreach (var g in groups)
            {
                if (g.ValueKind != JsonValueKind.Array) continue;
                foreach (var e in g.EnumerateArray())
                {
                    var ep = new Episode
                    {
                        Id = e.Str("id") ?? "",
                        Title = e.Str("title") ?? "",
                        Season = e.Int("season"),
                        Number = e.Int("episode_num"),
                        Ext = e.Str("container_extension") ?? "mp4"
                    };
                    if (e.TryGetProperty("info", out var ei) && ei.ValueKind == JsonValueKind.Object)
                    {
                        ep.Plot = ei.Str("plot");
                        ep.Icon = ei.Str("movie_image");
                    }
                    ep.Url = $"{host}/series/{user}/{pass}/{ep.Id}.{ep.Ext}";
                    if (ep.Id != "") si.Episodes.Add(ep);
                }
            }
        }
        si.Episodes = si.Episodes.OrderBy(e => e.Season).ThenBy(e => e.Number).ToList();
        return si;
    }

    /** البرنامج الحالي والتالي (دليل البرامج المختصر) */
    public async Task<List<(string Title, DateTime Start, DateTime End)>> ShortEpg(string streamId)
    {
        var list = new List<(string, DateTime, DateTime)>();
        using var doc = await Get(Api("get_short_epg", "&stream_id=" + Net.E(streamId) + "&limit=3"));
        if (!doc.RootElement.TryGetProperty("epg_listings", out var arr) || arr.ValueKind != JsonValueKind.Array) return list;
        foreach (var e in arr.EnumerateArray())
        {
            var t = e.Str("title") ?? "";
            try { t = System.Text.Encoding.UTF8.GetString(Convert.FromBase64String(t)); } catch { }
            var st = e.Long("start_timestamp"); var en = e.Long("stop_timestamp");
            if (st <= 0 || en <= 0) continue;
            list.Add((t.Trim(), DateTimeOffset.FromUnixTimeSeconds(st).LocalDateTime, DateTimeOffset.FromUnixTimeSeconds(en).LocalDateTime));
        }
        return list;
    }

    public string UrlFor(Item it) => it.Url ?? (it.Kind switch
    {
        Kind.Live => $"{host}/live/{user}/{pass}/{it.Id}.ts",
        Kind.Movie => $"{host}/movie/{user}/{pass}/{it.Id}.{(string.IsNullOrWhiteSpace(it.Ext) ? "mp4" : it.Ext)}",
        _ => null
    });
}

// ===================== قوائم M3U =====================

public static class M3u
{
    public static async Task<(List<Category> cats, List<Item> items)> Load(string url)
    {
        var text = await Net.Http.GetStringAsync(url.Trim());
        var items = new List<Item>();
        var cats = new List<Category>();
        var catIds = new Dictionary<string, string>();
        string name = null, logo = null, group = null;
        int n = 0;
        foreach (var raw in text.Split('\n'))
        {
            var line = raw.Trim();
            if (line.StartsWith("#EXTINF", StringComparison.OrdinalIgnoreCase))
            {
                var comma = FirstCommaOutsideQuotes(line);
                name = comma >= 0 ? line[(comma + 1)..].Trim() : "";
                logo = Attr(line, "tvg-logo");
                group = Attr(line, "group-title") ?? "";
            }
            else if (line.Length > 0 && !line.StartsWith("#") && name != null)
            {
                var low = line.ToLowerInvariant();
                var kind = low.Contains("/movie/") ? Kind.Movie : low.Contains("/series/") ? Kind.Series : Kind.Live;
                if (kind == Kind.Series) kind = Kind.Movie;   // حلقات M3U تتعامل كأفلام
                var g = string.IsNullOrWhiteSpace(group) ? "—" : group;
                var key = (kind == Kind.Live ? "L|" : "M|") + g;
                if (!catIds.TryGetValue(key, out var cid))
                {
                    cid = key;
                    catIds[key] = cid;
                    cats.Add(new Category { Id = cid, Name = g });
                }
                items.Add(new Item { Kind = kind, Id = (++n).ToString(), Name = name, Icon = logo, CategoryId = cid, Url = line, Num = kind == Kind.Live ? n : 0 });
                name = null;
            }
        }
        return (cats, items);
    }

    static string Attr(string line, string a)
    {
        var m = Regex.Match(line, a + "=\"([^\"]*)\"", RegexOptions.IgnoreCase);
        return m.Success ? m.Groups[1].Value : null;
    }

    static int FirstCommaOutsideQuotes(string s)
    {
        bool q = false;
        for (int i = 0; i < s.Length; i++)
        {
            if (s[i] == '"') q = !q;
            else if (s[i] == ',' && !q) return i;
        }
        return -1;
    }
}

// ===================== الرياضة (من لوحة سكاي) =====================

public class Match
{
    public string League { get; set; } = "";
    public long Start { get; set; }
    public string Home { get; set; } = "";
    public string Away { get; set; } = "";
    public string HomeLogo { get; set; }
    public string AwayLogo { get; set; }
    public string HomeScore { get; set; }
    public string AwayScore { get; set; }
    public string State { get; set; } = "";
    public string Detail { get; set; } = "";
    public string Channel { get; set; } = "";
    public bool IsLive => State == "in";
    public string Mid => State == "pre"
        ? DateTimeOffset.FromUnixTimeSeconds(Start).LocalDateTime.ToString("HH:mm")
        : $"{HomeScore ?? "0"} - {AwayScore ?? "0"}";
    public string Sub => (IsLive ? "🔴 " : "") + Detail + (string.IsNullOrWhiteSpace(Channel) ? "" : "  ·  📺 " + Channel);
    public string Day => DateTimeOffset.FromUnixTimeSeconds(Start).LocalDateTime.ToString("ddd dd/MM");
}

public static class Sports
{
    public static async Task<List<Match>> Load()
    {
        var url = SkyPanel.ApiUrl.Replace("api.php", "sports_api.php") + "?lang=" + (L.Ar ? "ar" : "en") + "&mac=" + Net.E(Device.Mac)
                  + "&t=" + DateTimeOffset.UtcNow.ToUnixTimeSeconds() / 30;
        var list = new List<Match>();
        using var doc = JsonDocument.Parse(await Net.Http.GetStringAsync(url));
        if (!doc.RootElement.TryGetProperty("matches", out var arr) || arr.ValueKind != JsonValueKind.Array) return list;
        foreach (var x in arr.EnumerateArray())
            list.Add(new Match
            {
                League = x.Str("league_name") ?? "", Start = x.Long("start"),
                Home = x.Str("home") ?? "", Away = x.Str("away") ?? "",
                HomeLogo = x.Str("home_logo"), AwayLogo = x.Str("away_logo"),
                HomeScore = x.Str("home_score"), AwayScore = x.Str("away_score"),
                State = x.Str("state") ?? "", Detail = x.Str("detail") ?? "",
                Channel = x.Str("channel_label") ?? x.Str("channel") ?? ""
            });
        // الشغالة أولاً، ثم القادمة، ثم المنتهية
        return list.OrderBy(m => m.State == "in" ? 0 : m.State == "pre" ? 1 : 2)
                   .ThenBy(m => m.State == "post" ? -m.Start : m.Start).ToList();
    }
}
