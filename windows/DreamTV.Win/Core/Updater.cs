using System.Diagnostics;
using System.IO;
using System.Text.Json;

namespace DreamTV.Core;

/** تحديث البرنامج من داخله: يقارن مع آخر إصدار، ينزّل المثبّت ويشغّله بصمت ثم يعيد فتح البرنامج */
public static class Updater
{
    const string ReleaseApi = "https://api.github.com/repos/raedsky/dreamtv/releases/tags/windows-latest";
    const string SetupUrl = "https://github.com/raedsky/dreamtv/releases/download/windows-latest/DreamTV-Setup.exe";

    public static Version Current => typeof(Updater).Assembly.GetName().Version ?? new Version(1, 0, 0);

    /** يرجع رقم الإصدار الجديد إذا فيه تحديث، وإلا null */
    public static async Task<Version> Check()
    {
        try
        {
            using var req = new System.Net.Http.HttpRequestMessage(System.Net.Http.HttpMethod.Get, ReleaseApi);
            req.Headers.Accept.ParseAdd("application/vnd.github+json");
            using var r = await Net.Http.SendAsync(req);
            if (!r.IsSuccessStatusCode) return null;
            using var doc = JsonDocument.Parse(await r.Content.ReadAsStringAsync());
            var name = doc.RootElement.Str("name") ?? "";   // "DreamTV Windows 1.0.12"
            var m = System.Text.RegularExpressions.Regex.Match(name, @"(\d+)\.(\d+)\.(\d+)");
            if (!m.Success) return null;
            var v = new Version(int.Parse(m.Groups[1].Value), int.Parse(m.Groups[2].Value), int.Parse(m.Groups[3].Value));
            var cur = new Version(Current.Major, Current.Minor, Math.Max(0, Current.Build));
            return v > cur ? v : null;
        }
        catch { return null; }
    }

    /** ينزّل المثبّت (مع نسبة التقدم) ويشغّله — البرنامج يقفل نفسه بعدها */
    public static async Task<bool> DownloadAndRun(IProgress<int> progress)
    {
        try
        {
            var path = Path.Combine(Path.GetTempPath(), "DreamTV-Setup-" + Guid.NewGuid().ToString("N")[..6] + ".exe");
            using (var r = await Net.Http.GetAsync(SetupUrl, System.Net.Http.HttpCompletionOption.ResponseHeadersRead))
            {
                r.EnsureSuccessStatusCode();
                var total = r.Content.Headers.ContentLength ?? 0;
                await using var src = await r.Content.ReadAsStreamAsync();
                await using var dst = File.Create(path);
                var buf = new byte[81920];
                long done = 0; int n, last = -1;
                while ((n = await src.ReadAsync(buf)) > 0)
                {
                    await dst.WriteAsync(buf.AsMemory(0, n));
                    done += n;
                    if (total > 0)
                    {
                        var p = (int)(done * 100 / total);
                        if (p != last) { last = p; progress?.Report(p); }
                    }
                }
            }
            Process.Start(new ProcessStartInfo(path, "/SILENT /SUPPRESSMSGBOXES /NORESTART /CLOSEAPPLICATIONS") { UseShellExecute = true });
            return true;
        }
        catch { return false; }
    }
}
