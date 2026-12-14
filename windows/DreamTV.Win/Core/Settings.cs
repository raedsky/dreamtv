using System.IO;
using System.Text.Json;

namespace DreamTV.Core;

/** الإعدادات والمفضلة والاستكمال — ملف JSON في %AppData%\DreamTV */
public class Settings
{
    public string Lang { get; set; } = "ar";
    /** الثيم: اختيار المستخدم (فاضي = حسب اللوحة) */
    public string Theme { get; set; }
    public string PanelTheme { get; set; }
    public string FallbackId { get; set; } = Guid.NewGuid().ToString("N");
    public List<Profile> Profiles { get; set; } = new();
    public string CurrentProfile { get; set; }
    public HashSet<string> Favorites { get; set; } = new();
    /** موضع الإيقاف للأفلام والحلقات (بالثواني) */
    public Dictionary<string, long> Resume { get; set; } = new();
    public int Volume { get; set; } = 90;
    public string LastLive { get; set; }
    /** آخر رد من اللوحة (يُستخدم لو ما فيه نت) */
    public string PanelCache { get; set; }
    /** آخر رسالة من اللوحة انعرضت (عشان ما تتكرر) */
    public string LastMessage { get; set; }
    /** قفل الأطفال: بصمة الرمز السري (فاضي = بدون قفل) */
    public string ParentalPin { get; set; }
    /** آخر تنبيه حالة سيرفر انعرض */
    public string LastSrv { get; set; }

    static readonly string Dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "DreamTV");
    static readonly string FilePath = Path.Combine(Dir, "settings.json");
    static Settings _cur;

    public static Settings Current
    {
        get
        {
            if (_cur != null) return _cur;
            try { if (File.Exists(FilePath)) _cur = JsonSerializer.Deserialize<Settings>(File.ReadAllText(FilePath)); }
            catch { }
            _cur ??= new Settings();
            return _cur;
        }
    }

    public static void Save()
    {
        try
        {
            Directory.CreateDirectory(Dir);
            var tmp = FilePath + ".tmp";
            File.WriteAllText(tmp, JsonSerializer.Serialize(Current, new JsonSerializerOptions { WriteIndented = true }));
            File.Move(tmp, FilePath, true);
        }
        catch { }
    }

    public Profile Active => Profiles.FirstOrDefault(p => p.Id == CurrentProfile) ?? Profiles.FirstOrDefault();
}
