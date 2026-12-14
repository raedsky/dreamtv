using System.Security.Cryptography;
using System.Text;
using Microsoft.Win32;

namespace DreamTV.Core;

/**
 * رمز الجهاز (بشكل MAC) ومفتاح سري — نفس طريقة تطبيق الأندرويد،
 * مشتقّة من معرّف ويندوز الثابت (MachineGuid) فتبقى ثابتة بعد إعادة التثبيت.
 */
public static class Device
{
    static string _mac, _key;

    public static string Mac { get { Init(); return _mac; } }
    public static string Key { get { Init(); return _key; } }

    static void Init()
    {
        if (_mac != null) return;
        string id = null;
        try
        {
            using var k = RegistryKey.OpenBaseKey(RegistryHive.LocalMachine, RegistryView.Registry64)
                .OpenSubKey(@"SOFTWARE\Microsoft\Cryptography");
            id = k?.GetValue("MachineGuid") as string;
        }
        catch { }
        if (string.IsNullOrWhiteSpace(id)) id = Settings.Current.FallbackId;
        var hash = SHA256.HashData(Encoding.UTF8.GetBytes("mytv-win:" + id));
        var macBytes = hash.Take(6).ToArray();
        macBytes[0] = (byte)((macBytes[0] | 0x02) & 0xFE);   // MAC محلي (ليس لشركة حقيقية)
        _mac = string.Join(":", macBytes.Select(b => b.ToString("X2")));
        _key = string.Concat(hash.Skip(6).Take(16).Select(b => b.ToString("x2")));
    }

    public static string Model => "Windows PC " + Environment.OSVersion.Version.Major + " (" + Environment.MachineName + ")";
}
