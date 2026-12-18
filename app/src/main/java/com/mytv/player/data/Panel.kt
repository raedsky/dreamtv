package com.mytv.player.data

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import com.google.gson.Gson
import com.mytv.player.App
import com.mytv.player.PanelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.URLEncoder
import java.security.MessageDigest

data class PanelDevice(val mac: String?, val status: String?, val allowed: Boolean, val expires_at: Long?)
data class PanelDns(val id: Long, val name: String?, val url: String?, val type: String? = null)
data class PanelPlaylist(
    val id: Long, val name: String?, val kind: String?, val url: String?,
    val server: String?, val username: String?, val password: String?
)
data class PanelMove(val from: String?, val to: String?)
/** qr = رابط يطلع تحت الرسالة كـ QR (مثل قناة التلغرام) */
data class PanelMessage(val id: Long, val title: String?, val body: String?, val qr: String? = null)
/** حالة السيرفر من اللوحة: s = ok / warn / down، m = الرسالة، at = وقت آخر تحديث */
data class PanelSrv(val s: String?, val m: String?, val at: Long? = null,
                    @com.google.gson.annotations.SerializedName("m_en") val mEn: String? = null) {
    /** الرسالة بلغة التطبيق (العربي للعربي، والإنجليزي لباقي اللغات لو موجود) */
    fun text(): String? = if (com.mytv.player.App.instance.lang() != "ar" && !mEn.isNullOrBlank()) mEn else m
}
data class PanelState(
    val device: PanelDevice?,
    val dns: List<PanelDns>?,
    val playlists: List<PanelPlaylist>?,
    val message: PanelMessage?,
    val theme: String? = null,
    /** شكل الشاشة الرئيسية (classic/side/dock/top/sports) */
    val layout: String? = null,
    val update: PanelUpdate? = null,
    val downloads: Boolean? = null,
    val drm: List<PanelDrm>? = null,
    /** نسخة التجربة: الزبون يكتب الهوست بنفسه */
    @com.google.gson.annotations.SerializedName("free_host") val freeHost: Boolean? = null,
    /** الموزع غيّر هوسته: القديم ⇒ الجديد */
    @com.google.gson.annotations.SerializedName("dns_moved") val dnsMoved: List<PanelMove>? = null,
    /** حالة السيرفر (عطل عام / صيانة) */
    val srv: PanelSrv? = null,
    /** صفحة الدفع الإلكتروني لهذا الجهاز (تجربة / منتهي) — تظهر QR في التطبيق */
    @com.google.gson.annotations.SerializedName("pay_url") val payUrl: String? = null
)

/** قناة محمية من صفحة «قنوات DRM» في اللوحة */
data class PanelDrm(
    val id: Long, val name: String?, val group: String?, val logo: String?, val url: String?,
    val type: String?, val license: String?, val keys: List<String>?, val headers: Map<String, String>?, val ua: String?
)

/** آخر نسخة متاحة من التطبيق */
data class PanelUpdate(val code: Int, val name: String?, val url: String?, val notes: String? = null,
                       val notes_i18n: Map<String, String>? = null)

/** الاتصال بلوحة التحكم (api.php). */
object Panel {
    private val gson = Gson()

    /**
     * رمز الجهاز (بشكل MAC) ومفتاح سري، مشتقّان من معرّف الجهاز في أندرويد
     * فيبقيان ثابتين حتى بعد حذف التطبيق وتثبيته من جديد.
     */
    @SuppressLint("HardwareIds")
    fun deviceIds(ctx: Context): Pair<String, String> {
        val androidId = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID)
            ?.takeIf { it.isNotBlank() } ?: fallbackId(ctx)
        val hash = MessageDigest.getInstance("SHA-256").digest("mytv:$androidId".toByteArray())
        val macBytes = hash.copyOfRange(0, 6)
        macBytes[0] = ((macBytes[0].toInt() or 0x02) and 0xFE).toByte()   // MAC محلي (ليس لشركة حقيقية)
        val mac = macBytes.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }
        val key = hash.copyOfRange(6, 22).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return mac to key
    }

    private fun fallbackId(ctx: Context): String {
        val sp = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        return sp.getString("fallback_id", null) ?: java.util.UUID.randomUUID().toString().also {
            sp.edit().putString("fallback_id", it).apply()
        }
    }

    /** ماذا يشاهد الجهاز الآن (يُرسل للوحة مع النبضة) */
    object NowPlaying {
        @Volatile var title: String? = null
        @Volatile var kind: String? = null   // live | movie | series
        @Volatile private var owner: Any? = null
        fun set(t: String?, k: String?, by: Any? = null) { title = t; kind = k; owner = by }
        /** يمسح فقط إذا كانت الشاشة نفسها هي اللي سجّلت المشاهدة (أو بدون تحديد) */
        fun clear(by: Any? = null) { if (by == null || by === owner) { title = null; kind = null; owner = null } }
    }

    /** نبضة "متصل" للوحة — بدون انتظار، تُستدعى كل دقيقة وعند بدء/إيقاف التشغيل. */
    fun ping(ctx: Context) {
        if (!PanelConfig.enabled) return
        val (mac, key) = deviceIds(ctx)
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        val url = PanelConfig.API_URL +
            (if ('?' in PanelConfig.API_URL) "&" else "?") +
            "act=ping&key=${e(PanelConfig.API_KEY)}&mac=${e(mac)}&dkey=${e(key)}&sg=${e(Integrity.sig(ctx))}" +
            "&w=${e(NowPlaying.title.orEmpty())}&k=${e(NowPlaying.kind.orEmpty())}" +
            (if (PanelConfig.RESELLER.isNotBlank()) "&r=${e(PanelConfig.RESELLER)}" else "")
        App.http.newCall(Request.Builder().url(url).build()).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
            override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                val body = response.use { runCatching { it.body?.string() }.getOrNull() }
                body?.let { handlePush(ctx, it) }
            }
        })
    }

    data class PanelPush(val id: Long = 0, val title: String? = null, val body: String? = null)
    /** upd = وقت طلب «تحديث الجهاز» من اللوحة */
    private data class PushResp(val push: PanelPush? = null, val tk: Long = 0, val upd: Long = 0)

    /** نبلّغ اللوحة: الرسالة انفتحت على الشاشة (seen) أو وصلت كإشعار بس */
    fun reportMsg(ctx: Context, id: Long, seen: Boolean) {
        if (!PanelConfig.enabled || id <= 0) return
        val url = authUrl(ctx, "msg_seen", "&id=$id&st=" + if (seen) "seen" else "delivered")
        runCatching {
            App.http.newCall(okhttp3.Request.Builder().url(url).build()).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
            })
        }
    }

    /** رابط طلب للوحة باسم الجهاز (للدعم الفني وغيره) */
    fun authUrl(ctx: Context, act: String, extra: String = ""): String {
        val (mac, key) = deviceIds(ctx)
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        return PanelConfig.API_URL + (if ('?' in PanelConfig.API_URL) "&" else "?") +
            "act=${e(act)}&key=${e(PanelConfig.API_KEY)}&mac=${e(mac)}&dkey=${e(key)}" +
            (if (PanelConfig.RESELLER.isNotBlank()) "&r=${e(PanelConfig.RESELLER)}" else "") + extra
    }

    /** المدير أو الموزع ضغط «تحديث الجهاز» في اللوحة */
    private fun handleUpdPush(at: Long) {
        val prefs = App.instance.prefs
        if (at <= 0 || at <= prefs.seenUpdPush) return
        prefs.seenUpdPush = at
        prefs.pendingUpdPush = true
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            (App.instance.resumed as? androidx.appcompat.app.AppCompatActivity)?.let { com.mytv.player.ui.Updater.runPushed(it) }
        }
    }

    /** رد جديد من الدعم الفني */
    private fun handleTicket(ctx: Context, tk: Long) {
        val prefs = App.instance.prefs
        if (tk <= 0 || tk <= prefs.seenTicketMsg) return
        prefs.seenTicketMsg = tk
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val front = App.instance.resumed
            if (front is com.mytv.player.ui.SupportActivity) { front.reload(); return@post }
            prefs.ticketUnread = true
            (front as? com.mytv.player.ui.HomeActivity)?.showSupportBadge()
            com.mytv.player.ui.Notifier.show(ctx, ctx.getString(com.mytv.player.R.string.support_reply_title),
                ctx.getString(com.mytv.player.R.string.support_reply_body),
                android.content.Intent(ctx, com.mytv.player.ui.SupportActivity::class.java), ctx.getString(com.mytv.player.R.string.open))
        }
    }

    /** إشعار فوري من اللوحة (يوصل مع النبضة كل دقيقة، أو من الفحص بالخلفية) */
    private fun handlePush(ctx: Context, json: String) {
        val resp = runCatching { gson.fromJson(json, PushResp::class.java) }.getOrNull() ?: return
        handleTicket(ctx, resp.tk)
        handleUpdPush(resp.upd)
        val p = resp.push ?: return
        val prefs = App.instance.prefs
        if (p.id <= prefs.seenPushId || p.body.isNullOrBlank()) return
        prefs.seenPushId = p.id
        com.mytv.player.ui.Notifier.show(ctx,
            p.title?.takeIf { it.isNotBlank() } ?: ctx.getString(com.mytv.player.R.string.message), p.body, msgId = p.id)
    }

    /** فحص الإشعارات من الخلفية (بدون تحديث حالة "متصل") */
    suspend fun checkPush(ctx: Context) = withContext(Dispatchers.IO) {
        if (!PanelConfig.enabled) return@withContext
        val (mac, key) = deviceIds(ctx)
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        val url = PanelConfig.API_URL + (if ('?' in PanelConfig.API_URL) "&" else "?") +
            "act=push&key=${e(PanelConfig.API_KEY)}&mac=${e(mac)}&dkey=${e(key)}" +
            (if (PanelConfig.RESELLER.isNotBlank()) "&r=${e(PanelConfig.RESELLER)}" else "")
        runCatching {
            App.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                r.body?.string()?.let { handlePush(ctx, it) }
            }
        }
    }

    /** يتصل باللوحة ويحفظ النتيجة. يرجع null إذا تعذّر الاتصال. */
    suspend fun sync(ctx: Context): PanelState? = withContext(Dispatchers.IO) {
        if (!PanelConfig.enabled) return@withContext null
        val (mac, key) = deviceIds(ctx)
        val version = runCatching {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        }.getOrNull() ?: ""
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        val url = PanelConfig.API_URL +
            (if ('?' in PanelConfig.API_URL) "&" else "?") +
            "key=${e(PanelConfig.API_KEY)}&mac=${e(mac)}&dkey=${e(key)}" +
            "&model=${e("${Build.MANUFACTURER} ${Build.MODEL}")}&v=${e(version)}&sg=${e(Integrity.sig(ctx))}" +
            (if (PanelConfig.RESELLER.isNotBlank()) "&r=${e(PanelConfig.RESELLER)}" else "") +
            App.instance.prefs.custName.let { if (it.isNotBlank()) "&cn=${e(it)}" else "" } +
            xtreamParams(::e)
        runCatching {
            App.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                val body = r.body?.string() ?: return@use null
                if (!r.isSuccessful) return@use null
                val state = gson.fromJson(body, PanelState::class.java)
                if (state?.device != null) App.instance.prefs.panelCache = body
                state?.let { Drm.update(it.drm) }
                state
            }
        }.getOrNull()
    }

    /** بيانات اشتراك Xtream الحالي: اللوحة تتأكد منه وتفعّل الجهاز بنفس تاريخ الانتهاء */
    private fun xtreamParams(e: (String) -> String): String {
        val p = App.instance.prefs.profile ?: return ""
        val (server, user, pass) = when {
            p.kind == Profile.XTREAM && p.server.isNotBlank() -> Triple(p.server, p.username, p.password)
            p.kind == Profile.M3U -> xtreamFromM3u(p.m3uUrl) ?: return ""
            else -> return ""
        }
        if (user.isBlank() || pass.isBlank()) return ""
        return "&xs=${e(server)}&xu=${e(user)}&xp=${e(pass)}"
    }

    /** آخر نتيجة محفوظة (للعمل بدون إنترنت). */
    fun cached(): PanelState? = App.instance.prefs.panelCache?.let {
        runCatching { gson.fromJson(it, PanelState::class.java) }.getOrNull()
    }

    /** يحوّل قوائم اللوحة إلى قوائم تشغيل في التطبيق. */
    fun toProfiles(list: List<PanelPlaylist>): List<Profile> = list.mapNotNull { p ->
        val id = "panel:${p.id}"
        val name = p.name?.takeIf { it.isNotBlank() } ?: "Playlist"
        if (p.kind == "m3u") {
            val url = p.url?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Profile(Profile.M3U, id = id, name = name, m3uUrl = url)
        } else {
            val server = p.server?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            Profile(Profile.XTREAM, id = id, name = name, server = server,
                username = p.username.orEmpty(), password = p.password.orEmpty())
        }
    }
}
