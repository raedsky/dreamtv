using System.Text.Json;
using System.Windows.Media.Imaging;
using QRCoder;

namespace DreamTV.Core;

/** «أضف من جوالك»: كود QR يفتح صفحة في الجوال، العميل يكتب بياناته وتوصل للبرنامج (pair.php) */
public static class Pair
{
    static string Base => SkyPanel.ApiUrl.Replace("api.php", "pair.php");

    static string Q(string act) => Base + "?act=" + act + "&mac=" + Net.E(Device.Mac) + "&dkey=" + Net.E(Device.Key);

    public static async Task<(string Code, int Expires)> New()
    {
        using var doc = JsonDocument.Parse(await Net.Http.GetStringAsync(Q("new")));
        var r = doc.RootElement;
        var code = r.Str("code");
        var exp = r.Int("expires");
        return (code, exp > 0 ? exp : 600);
    }

    /** status: wait | done | expired. عند done ترجع البيانات */
    public static async Task<(string Status, Profile Data)> Poll(string code)
    {
        using var doc = JsonDocument.Parse(await Net.Http.GetStringAsync(Q("poll") + "&code=" + Net.E(code)));
        var r = doc.RootElement;
        var st = r.Str("status") ?? "wait";
        if (st != "done" || !r.TryGetProperty("data", out var d) || d.ValueKind != JsonValueKind.Object) return (st, null);
        var kind = (d.Str("kind") ?? "xtream").ToLowerInvariant();
        return (st, new Profile
        {
            Kind = kind == "m3u" ? "m3u" : "xtream",
            Server = d.Str("server") ?? "",
            Username = d.Str("user") ?? "",
            Password = d.Str("pass") ?? "",
            Url = d.Str("url") ?? "",
            Name = d.Str("name") ?? ""
        });
    }

    public static string Link(string code) => Base + "?c=" + Net.E(code) + "&l=" + (L.Ar ? "ar" : "en");

    public static BitmapImage QrImage(string text)
    {
        using var gen = new QRCodeGenerator();
        using var data = gen.CreateQrCode(text, QRCodeGenerator.ECCLevel.M);
        var png = new PngByteQRCode(data).GetGraphic(12);
        var img = new BitmapImage();
        using var ms = new System.IO.MemoryStream(png);
        img.BeginInit();
        img.CacheOption = BitmapCacheOption.OnLoad;
        img.StreamSource = ms;
        img.EndInit();
        img.Freeze();
        return img;
    }
}
