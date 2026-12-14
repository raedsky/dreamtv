using System.Windows;
using System.Windows.Media;

namespace DreamTV.Core;

/** نفس ثيمات تطبيق الأندرويد (14 ثيم). تُطبّق عند بداية التشغيل. */
public static class Theme
{
    public record Def(string Id, string Name, uint Bg, uint BgEnd, uint Light, uint Accent);

    public static readonly List<Def> All = new()
    {
        new("dream", "Dream", 0xFF000000, 0xFF1A0B33, 0xFF3B82F6, 0xFFA855F7),
        new("ocean", "Ocean", 0xFF00070F, 0xFF001A2C, 0xFF22D3EE, 0xFF06B6D4),
        new("sunset", "Sunset", 0xFF0A0300, 0xFF2A0A14, 0xFFF59E0B, 0xFFF97316),
        new("emerald", "Emerald", 0xFF000A06, 0xFF032319, 0xFF34D399, 0xFF10B981),
        new("gold", "Gold", 0xFF080600, 0xFF231A05, 0xFFFDE047, 0xFFCA8A04),
        new("crimson", "Crimson", 0xFF0A0003, 0xFF2A0510, 0xFFFB7185, 0xFFE11D48),
        new("ibo", "IBO", 0xFF0E1525, 0xFF2A1450, 0xFF00C6FF, 0xFF8E2DE2),
        new("sky", "Sky", 0xFF01040E, 0xFF041A44, 0xFF22D3EE, 0xFF0EA5E9),
        new("mono", "Black & White", 0xFF000000, 0xFF161616, 0xFFFFFFFF, 0xFF52525B),
        new("royal", "Royal", 0xFF02040F, 0xFF0A1740, 0xFFFDE047, 0xFF1E40AF),
        new("rose", "Rose", 0xFF0A0208, 0xFF2A0A20, 0xFFF9A8D4, 0xFFDB2777),
        new("mint", "Mint", 0xFF000A0A, 0xFF032824, 0xFF5EEAD4, 0xFF0D9488),
        new("violet", "Violet", 0xFF05020F, 0xFF1C0D40, 0xFFA78BFA, 0xFF7C3AED),
        new("carbon", "Carbon", 0xFF0A0A0A, 0xFF1F1F1F, 0xFFFB923C, 0xFFEA580C),
    };

    /** اختيار المستخدم ⇐ ثيم اللوحة ⇐ Sky (ألوان شعار DREAMTV) */
    public static Def Current
    {
        get
        {
            var s = Settings.Current;
            var id = !string.IsNullOrWhiteSpace(s.Theme) ? s.Theme : s.PanelTheme;
            return All.FirstOrDefault(t => t.Id == id) ?? All.First(t => t.Id == "sky");
        }
    }

    static Color C(uint v) => Color.FromArgb((byte)(v >> 24), (byte)(v >> 16), (byte)(v >> 8), (byte)v);

    static Color Darker(Color c, double f) => Color.FromRgb((byte)(c.R * f), (byte)(c.G * f), (byte)(c.B * f));

    public static void Apply(ResourceDictionary r)
    {
        var t = Current;
        var accent = C(t.Accent);
        var light = C(t.Light);
        r["AccentColor"] = light;
        r["Accent"] = new SolidColorBrush(light);
        r["AccentGrad"] = new LinearGradientBrush(accent, Darker(accent, 0.72), 45);
        var bg = new LinearGradientBrush { StartPoint = new Point(0, 0), EndPoint = new Point(1, 1) };
        bg.GradientStops.Add(new GradientStop(C(t.Bg), 0));
        bg.GradientStops.Add(new GradientStop(C(t.BgEnd), 0.6));
        bg.GradientStops.Add(new GradientStop(C(t.Bg), 1));
        r["WindowBg"] = bg;
    }
}
