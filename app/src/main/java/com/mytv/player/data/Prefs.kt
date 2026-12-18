package com.mytv.player.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.UUID

/** الإعدادات + قوائم التشغيل المحفوظة (يمكن حفظ أكثر من قائمة والتبديل بينها). */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val listType = object : TypeToken<MutableList<Profile>>() {}.type

    // ---------------- قوائم التشغيل ----------------

    fun profiles(): MutableList<Profile> {
        val json = sp.getString("profiles", null)
        if (json == null) {
            // ترحيل من النسخ القديمة (قائمة واحدة فقط)
            val legacy = sp.getString("profile", null)?.let {
                runCatching { gson.fromJson(it, Profile::class.java) }.getOrNull()
            } ?: return mutableListOf()
            val p = legacy.copy(id = UUID.randomUUID().toString(), name = defaultName(legacy))
            saveAll(listOf(p))
            sp.edit().putString("active", p.id).remove("profile").apply()
            return mutableListOf(p)
        }
        return runCatching { gson.fromJson<MutableList<Profile>>(json, listType) }.getOrNull()
            ?: mutableListOf()
    }

    private fun saveAll(list: List<Profile>) {
        sp.edit().putString("profiles", gson.toJson(list)).apply()
    }

    /** قائمة التشغيل النشطة. */
    val profile: Profile?
        get() {
            val list = profiles()
            val id = sp.getString("active", null)
            return list.firstOrNull { it.id == id } ?: list.firstOrNull()
        }

    fun saveProfile(p: Profile) {
        val list = profiles()
        val i = list.indexOfFirst { it.id == p.id }
        if (i >= 0) list[i] = p else list += p
        saveAll(list)
    }

    fun deleteProfile(id: String) {
        val list = profiles()
        list.removeAll { it.id == id }
        saveAll(list)
        if (sp.getString("active", null) == id) sp.edit().remove("active").apply()
    }

    fun setActive(id: String) {
        sp.edit().putString("active", id).apply()
    }

    // ---------------- إعدادات التشغيل ----------------

    /** "internal" = المشغل المدمج، "external" = VLC / MX Player / أي مشغل مثبت */
    var playerMode: String
        get() = sp.getString("player", PLAYER_INTERNAL) ?: PLAYER_INTERNAL
        set(v) { sp.edit().putString("player", v).apply() }

    /** صيغة البث المباشر في Xtream: "ts" أو "m3u8" */
    var liveFormat: String
        get() = sp.getString("live_format", "ts") ?: "ts"
        set(v) { sp.edit().putString("live_format", v).apply() }

    /** تقييد الجودة إلى SD عندما يوفر السيرفر أكثر من جودة (يقلل التقطيع) */
    /** أقصى عدد قنوات يتحمّلها الجهاز في الشاشة المتعددة (0 = ما انعرف) */
    var multiMax: Int
        get() = sp.getInt("multi_max", 0)
        set(v) { sp.edit().putInt("multi_max", v).apply() }

    /** الشاشة المتعددة: الصورة تملأ الخانة كاملة (بدون أشرطة سوداء) */
    var multiFill: Boolean
        get() = sp.getBoolean("multi_fill", true)
        set(v) { sp.edit().putBoolean("multi_fill", v).apply() }

    /** كم ثانية يبقى شريط التحكم (الوقت) ظاهر قبل ما يختفي */
    var controlsSec: Int
        get() = sp.getInt("controls_sec", 3)
        set(v) { sp.edit().putInt("controls_sec", v).apply() }

    var sdOnly: Boolean
        get() = sp.getBoolean("sd_only", false)
        set(v) { sp.edit().putBoolean("sd_only", v).apply() }

    /** تشغيل آخر قناة تلقائياً عند فتح التطبيق */
    var autoplayLast: Boolean
        get() = sp.getBoolean("autoplay_last", true)
        set(v) { sp.edit().putBoolean("autoplay_last", v).apply() }

    // ---------------- لوحة التحكم ----------------

    /** آخر رد من اللوحة (JSON) للعمل بدون إنترنت */
    /** اسم العميل اللي كتبه عند إضافة الاشتراك (يظهر في اللوحة) */
    var custName: String
        get() = sp.getString("cust_name", "") ?: ""
        set(v) { sp.edit().putString("cust_name", v).apply() }

    var panelCache: String?
        get() = sp.getString("panel_cache", null)
        set(v) { sp.edit().putString("panel_cache", v).apply() }

    /** آخر إشعار فوري من اللوحة */
    /** آخر «تحديث من اللوحة» نفّذناه (وقت الطلب) */
    var seenUpdPush: Long
        get() = sp.getLong("seen_upd_push", 0L)
        set(v) { sp.edit().putLong("seen_upd_push", v).apply() }
    /** وصل طلب تحديث والتطبيق بالخلفية: ننفّذه أول ما تنفتح شاشة */
    var pendingUpdPush: Boolean
        get() = sp.getBoolean("pending_upd_push", false)
        set(v) { sp.edit().putBoolean("pending_upd_push", v).apply() }
    var seenPushId: Long
        get() = sp.getLong("seen_push", 0L)
        set(v) { sp.edit().putLong("seen_push", v).apply() }

    /** لغة الصوت المفضلة (للدبلجة): رمز اللغة مثل ar / en أو null = الافتراضي */
    /** الترجمة التلقائية: app = بلغة التطبيق، off = مقفلة، أو كود لغة */
    /** الصورة داخل الصورة تلقائياً لما يطلع من التطبيق والفيديو شغّال */
    var pipAuto: Boolean
        get() = sp.getBoolean("pip_auto", true)
        set(v) { sp.edit().putBoolean("pip_auto", v).apply() }
    var subAuto: String
        get() = sp.getString("sub_auto", "app") ?: "app"
        set(v) { sp.edit().putString("sub_auto", v).apply() }
    /** شكل الترجمة: الحجم 0-3، اللون 0-4، الخلفية 0-2 */
    var subSize: Int
        get() = sp.getInt("sub_size", 1)
        set(v) { sp.edit().putInt("sub_size", v).apply() }
    var subColor: Int
        get() = sp.getInt("sub_color", 0)
        set(v) { sp.edit().putInt("sub_color", v).apply() }
    var subBg: Int
        get() = sp.getInt("sub_bg", 1)
        set(v) { sp.edit().putInt("sub_bg", v).apply() }
    /** آخر رد من الدعم الفني تم التنبيه عنه */
    var seenTicketMsg: Long
        get() = sp.getLong("seen_ticket", 0L)
        set(v) { sp.edit().putLong("seen_ticket", v).apply() }
    /** فيه رد من الدعم ما انقرأ (يظهر شريط تنبيه في الرئيسية لين يفتح الدعم) */
    var ticketUnread: Boolean
        get() = sp.getBoolean("ticket_unread", false)
        set(v) { sp.edit().putBoolean("ticket_unread", v).apply() }

    var audioLang: String?
        get() = sp.getString("audio_lang", null)
        set(v) { sp.edit().putString("audio_lang", v).apply() }

    /** آخر رسالة من اللوحة رآها المستخدم */
    var seenMessageId: Long
        get() = sp.getLong("seen_msg", 0L)
        set(v) { sp.edit().putLong("seen_msg", v).apply() }

    /**
     * يدمج قوائم اللوحة مع قوائم المستخدم: يضيف الجديدة، يحدّث الموجودة، ويحذف التي أزالها المدير.
     * يرجع true إذا تغيّرت القائمة النشطة.
     */
    fun syncPanelPlaylists(panel: List<Profile>): Boolean {
        val before = profile?.id
        val beforeActive = profile
        val list = profiles()
        val panelIds = panel.map { it.id }.toSet()
        list.removeAll { it.id.startsWith("panel:") && it.id !in panelIds }
        for (p in panel) {
            val i = list.indexOfFirst { it.id == p.id }
            if (i >= 0) list[i] = p.copy(expiry = list[i].expiry) else list += p
        }
        saveAll(list)
        val after = profile
        return before != after?.id || beforeActive != after
    }

    /** الموزع غيّر الهوست: نحوّل القوائم المحفوظة على الهوست القديم للجديد. يرجع true لو تغيّرت القائمة النشطة */
    fun migrateServers(moves: List<com.mytv.player.data.PanelMove>): Boolean {
        val norm = { s: String -> s.trim().trimEnd('/').lowercase() }
        val map = moves.mapNotNull { m ->
            val f = m.from?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val t = m.to?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            norm(f) to t.trim().trimEnd('/')
        }.toMap()
        if (map.isEmpty()) return false
        val activeId = profile?.id
        var activeChanged = false
        var any = false
        val list = profiles().map { p ->
            val to = map[norm(p.server)]
            var np = p
            if (p.kind == Profile.XTREAM && to != null) np = p.copy(server = to)
            else if (p.m3uUrl.isNotBlank()) {
                val hit = map.entries.firstOrNull { (f, _) -> p.m3uUrl.lowercase().startsWith("$f/") }
                if (hit != null) np = p.copy(m3uUrl = hit.value + p.m3uUrl.substring(hit.key.length))
            }
            if (np != p) { any = true; if (p.id == activeId) activeChanged = true }
            np
        }.toMutableList()
        if (any) saveAll(list)
        return activeChanged
    }

    /**
     * ترتيب العناصر: "default" (ترتيب السيرفر) أو "added" (الأحدث) أو "name" (أبجدي).
     * الأفلام والمسلسلات افتراضياً "الأحدث" حتى يظهر الجديد أول الباقة وأول الكل.
     */
    fun sortMode(type: ContentType): String =
        sp.getString("sort_${type.name}", null) ?: if (type == ContentType.LIVE) "default" else "added"

    fun setSortMode(type: ContentType, v: String) { sp.edit().putString("sort_${type.name}", v).apply() }

    companion object {
        const val PLAYER_INTERNAL = "internal"
        const val PLAYER_EXTERNAL = "external"

        fun defaultName(p: Profile): String =
            // لا نعرض الهوست للمستخدم — اسم المستخدم فقط
            if (p.kind == Profile.XTREAM) p.username.ifBlank { "Xtream" } else "M3U"

        /** الاسم اللي يظهر للاشتراك: الاسم اللي كتبه المشترك (اسمه أو اسم السيرفر) بدل رقم الاشتراك */
        fun displayName(p: Profile): String {
            val n = p.name.trim()
            if (n.isNotEmpty() && n != p.username) return n
            return com.mytv.player.App.instance.prefs.custName.trim().ifBlank { defaultName(p) }
        }
    }
}
