package com.mytv.player.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import com.google.gson.Gson
import com.mytv.player.App
import com.mytv.player.PanelConfig
import com.mytv.player.R
import com.mytv.player.data.Panel
import com.mytv.player.data.PanelUpdate
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

/** التحديث من داخل التطبيق: يفحص آخر نسخة، يحمّلها، ويفتح شاشة التثبيت. */
object Updater {

    /** رابط احتياطي للتطبيق الرئيسي إذا لم ترسل اللوحة معلومات التحديث */
    private const val FALLBACK_URL = "https://github.com/raedsky/dreamtv/releases/latest/download/version.json"

    fun currentCode(ctx: Context): Long = runCatching {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
    }.getOrDefault(0)

    fun currentName(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()

    /** آخر نسخة: من اللوحة (يدعم تطبيقات الموزعين) وإلا من GitHub */
    suspend fun latest(ctx: Context, refresh: Boolean): PanelUpdate? {
        var u: PanelUpdate? = null
        // التطبيق الرئيسي: نسأل GitHub مباشرة (أحدث معلومة بدون كاش اللوحة)
        if (PanelConfig.RESELLER.isBlank()) {
            u = withContext(Dispatchers.IO) {
                runCatching {
                    val url = "$FALLBACK_URL?t=${System.currentTimeMillis() / 60000}"
                    App.http.newCall(Request.Builder().url(url).header("Cache-Control", "no-cache").build()).execute().use { r ->
                        if (!r.isSuccessful) null else Gson().fromJson(r.body?.string(), PanelUpdate::class.java)
                    }
                }.getOrNull()
            }
        }
        // تطبيقات الموزعين (أو إذا تعذّر GitHub): من اللوحة
        if (PanelConfig.enabled) {
            val st = if (refresh) (Panel.sync(ctx) ?: Panel.cached()) else Panel.cached()
            val p = st?.update
            if (p != null && (u == null || p.code > u.code)) u = p
        }
        u = u?.takeIf { val l = it.url?.trim()?.lowercase().orEmpty(); l.startsWith("https://") || l.startsWith("http://") } ?: return null
        // نسخة العرض (TV Player): نفس التحديثات بس من ملفها الخاص (شعارها واسمها ما يتغيرون)
        if (ctx.packageName == DEMO_PACKAGE) {
            u = u.copy(code = u.code + DEMO_CODE_OFFSET, url = u.url!!.substringBeforeLast('/') + "/" + DEMO_APK)
        }
        return u
    }

    /** نسخة العرض بدون شعار: تُبنى مع كل تحديث وتنرفع جنب DreamTV.apk */
    const val DEMO_PACKAGE = "com.demo.tvplayer"
    private const val DEMO_APK = "TVPlayer.apk"
    /** رقم إصدار نسخة العرض = رقم النسخة الرئيسية + 1000 */
    private const val DEMO_CODE_OFFSET = 1000

    fun isNewer(ctx: Context, u: PanelUpdate?) = u != null && u.code > currentCode(ctx)

    /** يحمّل النسخة الجديدة ثم يفتح شاشة التثبيت */
    fun downloadAndInstall(act: Activity, u: PanelUpdate) {
        // أندرويد 8+: لازم السماح للتطبيق بتثبيت التطبيقات مرة وحدة
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(act)
                .setTitle(R.string.update_app)
                .setMessage(R.string.update_allow_install)
                .setPositiveButton(R.string.open_settings) { _, _ ->
                    runCatching {
                        act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.packageName)))
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }

        val pad = (20 * act.resources.displayMetrics.density).toInt()
        val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val label = TextView(act).apply { text = act.getString(R.string.update_downloading, 0) }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad / 2)
            addView(label)
            addView(bar)
        }
        val dlg = AlertDialog.Builder(act).setTitle(R.string.update_app).setView(box).setCancelable(false).show()

        Thread {
            val result = runCatching {
                val dir = File(act.cacheDir, "updates").apply { mkdirs() }
                val file = File(dir, "update.apk")
                App.http.newCall(Request.Builder().url(u.url!!).build()).execute().use { r ->
                    if (!r.isSuccessful) error("HTTP ${r.code}")
                    val body = r.body ?: error("empty")
                    val total = body.contentLength()
                    body.byteStream().use { input ->
                        file.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var last = -1
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                if (total > 0) {
                                    val pct = (done * 100 / total).toInt()
                                    if (pct != last) {
                                        last = pct
                                        act.runOnUiThread {
                                            bar.progress = pct
                                            label.text = act.getString(R.string.update_downloading, pct)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                verify(act, file)
                file
            }
            act.runOnUiThread {
                runCatching { dlg.dismiss() }
                result.onSuccess { install(act, it) }
                result.onFailure {
                    Toast.makeText(act, act.getString(R.string.update_failed, it.message ?: ""), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    /**
     * أمان: قبل التثبيت نتأكد إن الملف المحمّل هو نفس التطبيق (نفس اسم الحزمة) وموقّع بنفس مفتاحنا.
     * لو أحد غيّر الملف في الطريق أو الرابط يودّي لتطبيق ثاني ⇒ نرفض ونحذفه.
     */
    private fun verify(ctx: Context, file: File) {
        // 1) لازم يكون ملف APK فعلاً (مو صفحة خطأ من السيرفر)
        val head = runCatching { file.inputStream().use { i -> ByteArray(2).also { i.read(it) } } }.getOrNull()
        if (head == null || head[0] != 'P'.code.toByte() || head[1] != 'K'.code.toByte()) {
            file.delete(); error(ctx.getString(R.string.update_bad_file) + " (download)")
        }
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val flags = if (Build.VERSION.SDK_INT >= 28) android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
                    else android.content.pm.PackageManager.GET_SIGNATURES
        // بعض الأجهزة ما تقدر تقرأ معلومات الملف: نترك الحكم لأندرويد (يرفض أي توقيع مختلف لنفس التطبيق)
        val info = runCatching { pm.getPackageArchiveInfo(file.absolutePath, flags) }.getOrNull()
        if (info == null) { com.mytv.player.data.PLog.add("update: archive info null"); return }
        // 2) نفس التطبيق (وإلا ينزل كتطبيق ثاني جنبه)
        if (info.packageName != ctx.packageName) {
            com.mytv.player.data.PLog.add("update: pkg ${info.packageName} != ${ctx.packageName}")
            file.delete(); error(ctx.getString(R.string.update_bad_file) + " (" + info.packageName + ")")
        }
        // 3) نفس مفتاح التوقيع (لو الجهاز يرجّع التوقيع)
        @Suppress("DEPRECATION")
        val sigs = runCatching {
            if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.let { si ->
                if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
            } else info.signatures
        }.getOrNull().orEmpty().filterNotNull()
        val mine = com.mytv.player.data.Integrity.sigs(ctx)
        if (sigs.isEmpty() || mine.isEmpty()) return
        val theirs = sigs.map { s -> java.security.MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }
        if (theirs.none { it in mine }) {
            com.mytv.player.data.PLog.add("update: signature mismatch")
            file.delete(); error(ctx.getString(R.string.update_bad_file) + " (sig)")
        }
    }

    private fun install(act: Activity, file: File) {
        val uri = FileProvider.getUriForFile(act, act.packageName + ".updates", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { act.startActivity(intent) }.onFailure {
            Toast.makeText(act, act.getString(R.string.update_failed, it.message ?: ""), Toast.LENGTH_LONG).show()
        }
    }

    /** نافذة "يوجد تحديث" */
    /** ملاحظات النسخة المثبتة حالياً (تُضاف وقت البناء في assets/whatsnew.txt) */
    fun currentNotes(ctx: Context): String? {
        val lang = langOf(ctx)
        val files = if (lang == "ar") listOf("whatsnew.txt") else listOf("whatsnew-$lang.txt", "whatsnew-en.txt", "whatsnew.txt")
        for (f in files) {
            runCatching { ctx.assets.open(f).bufferedReader().use { it.readText() }.trim() }
                .getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    private fun langOf(@Suppress("UNUSED_PARAMETER") ctx: Context): String = com.mytv.player.App.instance.lang()

    /** ملاحظات التحديث الجديد بلغة التطبيق */
    private fun notesFor(ctx: Context, u: PanelUpdate): String? {
        val lang = langOf(ctx)
        val m = u.notes_i18n.orEmpty()
        return (if (lang == "ar") u.notes else m[lang] ?: m["en"] ?: u.notes)?.takeIf { it.isNotBlank() }
    }

    /** يعرض «ما الجديد» مرة وحدة بعد ما يتحدّث التطبيق */
    fun showWhatsNewOnce(act: Activity) {
        val sp = act.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val code = currentCode(act).toInt()
        val seen = sp.getInt("whatsnew_seen", 0)
        if (seen == code) return
        sp.edit().putInt("whatsnew_seen", code).apply()
        if (seen == 0) return   // تثبيت جديد: ما نعرض شي
        showNotes(act)
    }

    fun showNotes(act: Activity) {
        val notes = currentNotes(act) ?: return
        AlertDialog.Builder(act)
            .setTitle(act.getString(R.string.whats_new_title, currentName(act)))
            .setMessage(notes)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    @Volatile private var pushRunning = false

    /** تحديث مطلوب من اللوحة: نجيب آخر نسخة ونبدأ التحميل والتثبيت مباشرة (التثبيت يحتاج ضغطة «تثبيت» من المستخدم) */
    fun runPushed(act: androidx.appcompat.app.AppCompatActivity) {
        val prefs = App.instance.prefs
        if (!prefs.pendingUpdPush || pushRunning || act.isFinishing || act is PlayerActivity) return
        pushRunning = true
        prefs.pendingUpdPush = false
        act.lifecycleScope.launch {
            try {
                val u = latest(act, refresh = true)
                if (act.isFinishing) return@launch
                if (u == null || u.code <= currentCode(act)) {
                    Toast.makeText(act, act.getString(R.string.update_latest, currentName(act)), Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(act, R.string.update_pushed, Toast.LENGTH_LONG).show()
                    downloadAndInstall(act, u)
                }
            } catch (_: Throwable) {
            } finally { pushRunning = false }
        }
    }

    fun offer(act: Activity, u: PanelUpdate) {
        val msg = act.getString(R.string.update_available_msg, u.name ?: u.code.toString(), currentName(act)) +
            (notesFor(act, u)?.let { "\n\n" + act.getString(R.string.whats_new) + "\n" + it.trim() } ?: "")
        AlertDialog.Builder(act)
            .setTitle(R.string.update_available)
            .setMessage(msg)
            .setPositiveButton(R.string.update_now_btn) { _, _ -> downloadAndInstall(act, u) }
            .setNegativeButton(R.string.later, null)
            .show()
    }
}
