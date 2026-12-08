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
    fun reset() { lines.clear(); t0 = SystemClock.elapsedRealtime(); dirty = false; persist() }

    // ===== حفظ السجل في ملف: لو التطبيق علّق أو انقفل غصب، نرسله أول ما يفتح المرة الجاية =====
    private var file: java.io.File? = null
    @Volatile private var hdr: String? = null
    @Volatile private var lastPersist = 0L

    fun init(ctx: Context) {
        val f = java.io.File(ctx.filesDir, "plog.txt"); file = f
        val pending = java.io.File(ctx.filesDir, "plog.pending")
        val old = if (pending.exists() && f.exists()) runCatching { f.readText() }.getOrDefault("") else ""
        pending.delete()
        runCatching { f.delete() }
        val app = ctx.applicationContext
        Thread {
            hdr = runCatching { header(app) }.getOrNull()
            if (old.isNotBlank() && PanelConfig.enabled) {
                try { Thread.sleep(8000) } catch (_: InterruptedException) {}
                sendRaw(app, "previous session ended unexpectedly (freeze/crash/killed)\n" + (hdr ?: "") + "\n" + old)
            }
        }.start()
        installWatchdog(ctx)
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                add("CRASH in ${t.name}: ${android.util.Log.getStackTraceString(e).take(3000)}")
                persist(force = true)
            }
            prev?.uncaughtException(t, e)
        }
    }

    /** نكتب السجل للملف (مو أكثر من مرة كل ثانية إلا لو force) */
    @Synchronized
    private fun persist(force: Boolean = false) {
        val f = file ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastPersist < 1000) return
        lastPersist = now
        runCatching {
            f.writeText(lines.joinToString("\n"))
            java.io.File(f.parentFile, "plog.pending").apply { if (lines.isEmpty()) delete() else if (!exists()) createNewFile() }
        }
    }

    /** مراقب تعليق الواجهة: لو الخيط الرئيسي ما رد 5 ثواني نسجّل وين واقف بالضبط ونرسله */
    private fun installWatchdog(ctx: Context) {
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread({
            var reported = false
            while (true) {
                val tick = java.util.concurrent.atomic.AtomicBoolean(false)
                main.post { tick.set(true) }
                try { Thread.sleep(2500) } catch (_: InterruptedException) { return@Thread }
                if (!tick.get()) {
                    // تعليقة قصيرة (2.5 ثانية): نسجل وين كان التطبيق عشان نعرف سبب البطء
                    if (!reported) add("UI slow >2.5s at: " + android.os.Looper.getMainLooper().thread.stackTrace.take(6).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
                    try { Thread.sleep(2500) } catch (_: InterruptedException) { return@Thread }
                }
                if (!tick.get()) {
                    if (!reported) {
                        reported = true
                        val st = android.os.Looper.getMainLooper().thread.stackTrace
                            .take(25).joinToString("\n      at ") { it.toString() }
                        add("UI FROZEN >5s. main thread at:\n      at $st")
                        persist(force = true)
                        send(app, "ui frozen")
                    }
                } else reported = false
            }
        }, "ui-watchdog").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    /** يبدأ سجل جديد إلا إذا بدأ واحد قبل لحظات (من شاشة المباشر قبل ملء الشاشة) */
    @Synchronized
    fun resetIfOlder(ms: Long) { if (SystemClock.elapsedRealtime() - t0 > ms) reset() }

    @Synchronized
    fun add(s: String) {
        val t = (SystemClock.elapsedRealtime() - t0) / 100 / 10.0
        lines.addLast(String.format(java.util.Locale.US, "%7.1fs  %s", t, s.take(400)))
        while (lines.size > 150) lines.removeFirst()
        dirty = true
        persist()
    }

    private fun header(ctx: Context): String {
        val ver = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()
        val soc = if (Build.VERSION.SDK_INT >= 31) " soc=${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}" else ""
        val dec = runCatching {
            MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.filter { !it.isEncoder }
                .filter { c -> c.supportedTypes.any { it == "video/avc" || it == "video/hevc" } }
                .joinToString(", ") { it.name }
        }.getOrDefault("?")
        val hw = runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
            val dm = ctx.resources.displayMetrics
            " · RAM ${mi.totalMem / 1048576}MB (heap ${am.memoryClass}MB${if (com.mytv.player.App.lowEnd) ", lite" else ""}) · screen ${dm.widthPixels}x${dm.heightPixels}@${dm.densityDpi}"
        }.getOrDefault("")
        return "${Build.MANUFACTURER} ${Build.MODEL} (${Build.HARDWARE})$soc · Android ${Build.VERSION.RELEASE} · app $ver$hw\n" +
            "video decoders: $dec\n" + "-".repeat(40)
    }

    /** يرسل السجل للوحة (بالخلفية) */
    fun send(ctx: Context, reason: String) {
        if (!PanelConfig.enabled || !dirty) return
        val text = synchronized(this) { dirty = false; "reason: $reason\n" + (hdr ?: "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}") + "\n" + lines.joinToString("\n") }
        sendRaw(ctx, text)
    }

    private fun sendRaw(ctx: Context, text0: String) {
        val text = if (text0.startsWith("reason:")) text0 else "reason: $text0"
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
