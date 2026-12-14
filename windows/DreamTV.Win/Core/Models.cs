namespace DreamTV.Core;

public enum Kind { Live, Movie, Series }

public class Category
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public override string ToString() => Name;
}

public class Item
{
    public string Id { get; set; } = "";
    public string Name { get; set; } = "";
    public string Icon { get; set; }
    public string CategoryId { get; set; } = "";
    public int Num { get; set; }
    public string Ext { get; set; }
    public Kind Kind { get; set; }
    /** رابط مباشر (قوائم M3U) */
    public string Url { get; set; }
    public string Rating { get; set; }
    public long Added { get; set; }
    public int Archive { get; set; }

    /** مفتاح ثابت للمفضلة والاستكمال */
    public string Key => (Kind == Kind.Live ? "L:" : Kind == Kind.Movie ? "M:" : "S:") + (Url ?? Id);
    public string NumText => Num > 0 ? Num.ToString() : "";
    public string RatingText => string.IsNullOrWhiteSpace(Rating) || Rating == "0" ? "" : "★ " + Rating;
}

public class Episode
{
    public string Id { get; set; } = "";
    public string Title { get; set; } = "";
    public int Season { get; set; }
    public int Number { get; set; }
    public string Ext { get; set; } = "mp4";
    public string Plot { get; set; }
    public string Icon { get; set; }
    public string Url { get; set; }
    public string Label => $"E{Number:00}  ·  {Title}";
}

public class SeriesInfo
{
    public string Plot { get; set; }
    public string Cover { get; set; }
    public string Genre { get; set; }
    public string Year { get; set; }
    public List<Episode> Episodes { get; set; } = new();
}

/** قائمة تشغيل محفوظة (Xtream أو M3U) */
public class Profile
{
    public string Id { get; set; } = Guid.NewGuid().ToString("N");
    public string Name { get; set; } = "";
    public string Kind { get; set; } = "xtream";   // xtream | m3u
    public string Server { get; set; } = "";
    public string Username { get; set; } = "";
    public string Password { get; set; } = "";
    public string Url { get; set; } = "";
    public bool FromPanel { get; set; }
    public override string ToString() => string.IsNullOrWhiteSpace(Name) ? (Kind == "m3u" ? "M3U" : Username) : Name;
}
