package com.mytv.player.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.mytv.player.ObfData
import java.security.MessageDigest

/** حماية: بصمة توقيع التطبيق (SHA-256) ومقارنتها بالبصمة الأصلية المضمّنة وقت البناء */
object Integrity {
    @Volatile private var cached: List<String>? = null

    /** بصمة التوقيع الحالي (فارغ إذا تعذّرت القراءة) */
    fun sig(ctx: Context): String = all(ctx).firstOrNull().orEmpty()

    /** كل بصمات توقيع التطبيق المثبت (للتأكد من ملفات التحديث) */
    fun sigs(ctx: Context): List<String> = all(ctx)

    private fun all(ctx: Context): List<String> {
        cached?.let { return it }
        val v = runCatching {
            val pm = ctx.packageManager
            @Suppress("DEPRECATION")
            val sigs = if (Build.VERSION.SDK_INT >= 28) {
                val info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                if (info == null) null
                else if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
            } else pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures
            sigs.orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }
        }.getOrDefault(emptyList())
        cached = v
        return v
    }

    /** true = التطبيق معدّل وموقّع بمفتاح غير الأصلي */
    fun tampered(ctx: Context): Boolean {
        val expected = ObfData.SIG
        if (expected.isBlank()) return false          // نسخة بدون مفتاح (تجريبية) — بدون فحص
        val actual = all(ctx)
        if (actual.isEmpty()) return false            // ما قدرنا نقرأ التوقيع: ما نوقف الجهاز
        return actual.none { it.equals(expected, ignoreCase = true) }
    }
}
