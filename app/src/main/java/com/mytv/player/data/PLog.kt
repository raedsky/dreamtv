package com.mytv.player.data

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import android.os.SystemClock
import com.google.gson.Gson
import com.mytv.player.App
import com.mytv.player.PanelConfig
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * سجل تشخيص للمشغّل: يتسجّل وقت التشغيل ويرسل للوحة (يظهر في صفحة الجهاز).
 * يساعدنا نعرف سبب الشاشة السوداء على أجهزة معيّنة. ما نسجّل روابط البث (فيها بيانات الاشتراك).
 */
object PLog {
    private val lines = ArrayDeque<String>()
    private var t0 = SystemClock.elapsedRealtime()
    @Volatile private var dirty = false

    @Synchronized
    fun reset() { lines.clear(); t0 = SystemClock.elapsedRealtime(); dirty = false }

    /** يبدأ سجل جديد إلا إذا بدأ واحد قبل لحظات (من شاشة المباشر قبل ملء الشاشة) */
    @Synchronized
    fun resetIfOlder(ms: Long) { if (SystemClock.elapsedRealtime() - t0 > ms) reset() }

    @Synchronized
    fun add(s: String) {
        val t = (SystemClock.elapsedRealtime() - t0) / 100 / 10.0
        lines.addLast(String.format(java.util.Locale.US, "%7.1fs  %s", t, s.take(400)))
        while (lines.size > 120) lines.removeFirst()
        dirty = true
    }

    private fun header(ctx: Context): String {
        val ver = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()
        val soc = if (Build.VERSION.SDK_INT >= 31) " soc=${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else ""
        val dec = runCatching {
            MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { !it.isEncoder }
                .filter { c -> c.supportedTypes.any { it == "video/avc" || it == "video/hevc" } }
                .joinToString(", ") { it.name }
        }.getOrDefault("?")
        return "${Build.MANUFACTURER} ${Build.MODEL} (${Build.HARDWARE})$soc · Android ${Build.VERSION.RELEASE} · app $ver\n" +
            "video decoders: $dec\n" + "-".repeat(40)
    }

    /** يرسل السجل للوحة (بالخلفية) */
    fun send(ctx: Context, reason: String) {
        if (!PanelConfig.enabled || !dirty) return
        val text = synchronized(this) { dirty = false; "reason: $reason\n" + header(ctx) + "\n" + lines.joinToString("\n") }
        val url = Panel.authUrl(ctx, "plog")
        val body = Gson().toJson(mapOf("log" to text)).toRequestBody("application/json".toMediaType())
        runCatching {
            App.http.newCall(Request.Builder().url(url).post(body).build()).enqueue(object : okhttp3.Callback {
                override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {}
                override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) { response.close() }
            })
        }
    }

    /** وصف الرابط بدون بيانات الاشتراك */
    fun safeUrl(u: String?): String {
        if (u == null) return "-"
        val uri = runCatching { android.net.Uri.parse(u) }.getOrNull() ?: return "?"
        val last = uri.lastPathSegment.orEmpty()
        val ext = last.substringAfterLast('.', "").take(6)
        return "${uri.scheme}://${uri.host}:${if (uri.port > 0) uri.port else ""} .${ext.ifEmpty { "?" }}"
    }
}
