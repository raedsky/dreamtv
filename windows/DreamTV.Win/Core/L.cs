using System.Globalization;
using System.Windows.Data;
using System.Windows.Media.Imaging;

namespace DreamTV.Core;

/** نصوص الواجهة (عربي / إنجليزي) */
public static class L
{
    public static bool Ar => Settings.Current.Lang != "en";

    static readonly Dictionary<string, (string ar, string en)> T = new()
    {
        ["live"] = ("البث المباشر", "Live TV"),
        ["movies"] = ("الأفلام", "Movies"),
        ["series"] = ("المسلسلات", "Series"),
        ["favorites"] = ("المفضلة", "Favorites"),
        ["continue"] = ("تكملة المشاهدة", "Continue watching"),
        ["settings"] = ("الإعدادات", "Settings"),
        ["search"] = ("بحث…", "Search…"),
        ["all"] = ("الكل", "All"),
        ["loading"] = ("جاري التحميل…", "Loading…"),
        ["load_fail"] = ("تعذّر تحميل المحتوى. تأكد من النت أو من بيانات الاشتراك.", "Couldn't load content. Check your internet or subscription."),
        ["empty"] = ("لا يوجد محتوى هنا", "Nothing here"),
        ["expiry"] = ("الانتهاء", "Expires"),
        ["unlimited"] = ("غير محدود", "Unlimited"),
        ["login_title"] = ("أضف اشتراكك", "Add your subscription"),
        ["server"] = ("السيرفر", "Server"),
        ["username"] = ("اسم المستخدم", "Username"),
        ["password"] = ("كلمة المرور", "Password"),
        ["m3u_link"] = ("أو رابط M3U", "Or an M3U link"),
        ["login"] = ("دخول", "Sign in"),
        ["login_fail"] = ("بيانات الدخول غير صحيحة أو الاشتراك منتهي.", "Wrong details or the subscription has expired."),
        ["custom_server"] = ("سيرفر آخر (اكتب الرابط)", "Other server (type the URL)"),
        ["act_title"] = ("تفعيل الجهاز", "Device activation"),
        ["act_pending"] = ("الجهاز بانتظار التفعيل. أرسل رقم الجهاز (MAC) لموزعك أو للدعم.", "This device is waiting for activation. Send the device MAC to your reseller or support."),
        ["act_expired"] = ("انتهى اشتراك هذا الجهاز. جدّد عند موزعك.", "This device's subscription has ended. Renew with your reseller."),
        ["act_blocked"] = ("تم إيقاف هذا الجهاز. تواصل مع موزعك.", "This device has been blocked. Contact your reseller."),
        ["act_offline"] = ("تعذّر الاتصال بالسيرفر. تأكد من النت وحاول مرة ثانية.", "Couldn't reach the server. Check your internet and try again."),
        ["retry"] = ("إعادة المحاولة", "Try again"),
        ["renew"] = ("التجديد أونلاين", "Renew online"),
        ["device"] = ("رقم الجهاز (MAC)", "Device (MAC)"),
        ["copy"] = ("نسخ", "Copy"),
        ["copied"] = ("تم النسخ", "Copied"),
        ["language"] = ("اللغة", "Language"),
        ["playlists"] = ("قوائم التشغيل", "Playlists"),
        ["add_playlist"] = ("إضافة قائمة", "Add playlist"),
        ["remove"] = ("حذف", "Remove"),
        ["use"] = ("استخدام", "Use"),
        ["reload"] = ("تحديث المحتوى", "Reload content"),
        ["version"] = ("الإصدار", "Version"),
        ["seasons"] = ("الموسم", "Season"),
        ["play"] = ("تشغيل", "Play"),
        ["ok"] = ("موافق", "OK"),
        ["cancel"] = ("إلغاء", "Cancel"),
        ["on"] = ("مفعّل", "On"),
        ["parental"] = ("قفل الأطفال", "Parental lock"),
        ["parental_unlock"] = ("أقسام مقفلة — اضغط لفتحها", "Locked categories — click to unlock"),
        ["pin_current"] = ("اكتب الرمز السري", "Enter the PIN"),
        ["pin_wrong"] = ("الرمز غلط", "Wrong PIN"),
        ["pin_change_q"] = ("نعم = تغيير الرمز\nلا = إلغاء القفل", "Yes = change the PIN\nNo = remove the lock"),
        ["pin_removed"] = ("تم إلغاء قفل الأطفال", "Parental lock removed"),
        ["pin_new"] = ("اختر رمز سري (4 إلى 8 أرقام)", "Choose a PIN (4 to 8 digits)"),
        ["pin_rule"] = ("الرمز لازم يكون أرقام من 4 إلى 8", "The PIN must be 4 to 8 digits"),
        ["pin_again"] = ("اكتب الرمز مرة ثانية", "Enter the PIN again"),
        ["pin_mismatch"] = ("الرمزين مو متطابقين", "The PINs do not match"),
        ["pin_set"] = ("تم تفعيل قفل الأطفال — أقسام الكبار صارت مخفية", "Parental lock is on — adult categories are hidden"),
        ["support"] = ("الدعم الفني", "Support"),
        ["tk_new"] = ("تذكرة جديدة", "New ticket"),
        ["tk_none"] = ("ما عندك تذاكر. اضغط «تذكرة جديدة» لو عندك مشكلة.", "No tickets yet. Click \"New ticket\" if you have a problem."),
        ["tk_hint"] = ("دبل كلك على التذكرة عشان تشوف الردود وترد", "Double-click a ticket to read replies and respond"),
        ["tk_error"] = ("تعذّر الاتصال بالدعم. حاول مرة ثانية.", "Couldn't reach support. Try again."),
        ["tk_sent"] = ("تم إرسال تذكرتك — يوصلك الرد هنا", "Your ticket was sent — the reply will appear here"),
        ["tk_write"] = ("اكتب مشكلتك بالتفصيل (اسم القناة أو الفيلم إن وجد)", "Describe the problem (channel or movie name if any)"),
        ["tk_reply_hint"] = ("اكتب ردك تحت واضغط موافق، أو إلغاء للرجوع", "Type your reply and click OK, or Cancel to go back"),
        ["tk_team"] = ("الدعم", "Support"),
        ["tk_you"] = ("أنت", "You"),
        ["tk_open"] = ("مفتوحة", "Open"),
        ["tk_closed"] = ("مغلقة", "Closed"),
        ["tk_c_stream"] = ("مشكلة في التشغيل / تقطيع", "Playback / buffering problem"),
        ["tk_c_channel"] = ("قناة أو فيلم ما يشتغل", "A channel or movie does not work"),
        ["tk_c_sub"] = ("الاشتراك والتفعيل", "Subscription & activation"),
        ["tk_c_suggest"] = ("اقتراح", "Suggestion"),
        ["tk_c_other"] = ("أخرى", "Other"),
        ["catchup"] = ("إعادة البرامج", "Catch-up"),
        ["catchup_none"] = ("ما فيه إعادة متاحة لهذي القناة", "No catch-up available for this channel"),
        ["srv_warn"] = ("تنبيه من الخدمة", "Service notice"),
        ["srv_down"] = ("عطل في الخدمة", "Service outage"),
        ["srv_default"] = ("فيه مشكلة مؤقتة في الخدمة ونشتغل على حلها.", "There is a temporary issue with the service. We are working on it."),
        ["resume"] = ("استكمال", "Resume"),
        ["back"] = ("رجوع", "Back"),
        ["fav_add"] = ("أضف للمفضلة", "Add to favorites"),
        ["fav_del"] = ("إزالة من المفضلة", "Remove from favorites"),
        ["audio"] = ("الصوت", "Audio"),
        ["subs"] = ("الترجمة", "Subtitles"),
        ["off"] = ("إيقاف", "Off"),
        ["play_error"] = ("تعذّر تشغيل هذا المحتوى", "Couldn't play this"),
        ["trial"] = ("تجربة", "Trial"),
        ["account"] = ("الحساب", "Account"),
        ["qr_title"] = ("أضف من جوالك", "Add from your phone"),
        ["qr_hint"] = ("امسح الكود بكاميرا الجوال واكتب بياناتك", "Scan with your phone camera and enter your details"),
        ["qr_offline"] = ("الكود غير متاح — تأكد من الإنترنت", "Code unavailable — check your internet"),
        ["qr_received"] = ("وصلت البيانات من الجوال… جاري الاتصال", "Details received from your phone… connecting"),
        ["channels"] = ("القنوات", "Channels"),
        ["multiview"] = ("4 شاشات", "4 screens"),
        ["multi_hint"] = ("اضغط على الشاشة اللي تبيها، وبعدين دبل كليك على القناة. الصوت من الشاشة المحددة فقط.", "Click a screen, then double-click a channel. Sound plays from the selected screen only."),
        ["sports"] = ("الرياضة", "Sports"),
        ["no_matches"] = ("لا توجد مباريات حالياً", "No matches right now"),
        ["theme"] = ("الثيم", "Theme"),
        ["update"] = ("تحديث البرنامج", "App update"),
        ["check_update"] = ("البحث عن تحديث", "Check for updates"),
        ["update_available"] = ("تحديث جديد", "Update available"),
        ["update_now"] = ("تحديث الآن", "Update now"),
        ["update_none"] = ("عندك آخر نسخة", "You're up to date"),
        ["updating"] = ("جاري التنزيل…", "Downloading…"),
        ["now"] = ("الآن", "Now"),
        ["next"] = ("التالي", "Next"),
        ["keys_hint"] = ("المسافة: إيقاف/تشغيل · F: ملء الشاشة · ↑↓: القنوات · L: قائمة القنوات · Esc: رجوع",
                          "Space: pause · F: fullscreen · ↑↓: channels · L: channel list · Esc: back"),
    };

    public static string S(string key) => T.TryGetValue(key, out var v) ? (Ar ? v.ar : v.en) : key;
}

/** صورة من رابط بدقة مناسبة (بدون ما تثقل الذاكرة) */
public class UrlImageConverter : IValueConverter
{
    public int Width { get; set; } = 220;

    public object Convert(object value, Type targetType, object parameter, CultureInfo culture)
    {
        var url = value as string;
        if (string.IsNullOrWhiteSpace(url) || !(url.StartsWith("http://", StringComparison.OrdinalIgnoreCase) || url.StartsWith("https://", StringComparison.OrdinalIgnoreCase)))
            return null;
        try
        {
            var b = new BitmapImage();
            b.BeginInit();
            b.UriSource = new Uri(url);
            b.DecodePixelWidth = Width;
            b.CacheOption = BitmapCacheOption.OnLoad;
            b.CreateOptions = BitmapCreateOptions.IgnoreColorProfile;
            b.EndInit();
            return b;
        }
        catch { return null; }
    }

    public object ConvertBack(object value, Type targetType, object parameter, CultureInfo culture) => throw new NotSupportedException();
}
