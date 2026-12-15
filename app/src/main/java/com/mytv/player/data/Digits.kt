package com.mytv.player.data

import android.os.Build
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

/**
 * الأرقام دايماً إنجليزية (0123456789) مهما كانت لغة التطبيق.
 * - أندرويد 9 وفوق: نضيف للغة «nu-latn» (نظام الأرقام اللاتيني) فكل شي يطلع بأرقام إنجليزية.
 * - الأجهزة الأقدم ما تفهم هالإضافة في ملفات اللغة (يطلع التطبيق إنجليزي بدل عربي!)،
 *   فنخلي لغة التطبيق عادية ونصلّح الأرقام من «اللغة الافتراضية» بس.
 */
object Digits {
    /** الجهاز يدعم nu-latn في ملفات اللغة (أندرويد 9 = API 28) */
    val resourcesSupport = Build.VERSION.SDK_INT >= 28

    fun latn(l: Locale): Locale = runCatching {
        Locale.Builder().setLocale(l).setUnicodeLocaleKeyword("nu", "latn").build()
    }.getOrDefault(l)

    private fun plain(l: Locale): Locale = runCatching {
        Locale.Builder().setLocale(l).setUnicodeLocaleKeyword("nu", null).build()
    }.getOrDefault(l)

    /** «ar» ⇒ «ar-u-nu-latn» (أندرويد 9+) أو «ar» (الأقدم) */
    fun tag(code: String): String = when {
        code.isBlank() -> ""
        resourcesSupport -> latn(Locale.forLanguageTag(code)).toLanguageTag()
        else -> code
    }

    /** لغة التطبيق بدون الإضافة (عشان نقارنها بقائمة اللغات) */
    fun plainTag(): String = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        .substringBefore(',').substringBefore("-u-")

    /** لغات أرقامها الافتراضية مو إنجليزية */
    private val nonLatin = setOf("ar", "ur", "fa", "bn", "ps", "ckb", "my", "ne", "mr")

    /** يطبّق القاعدة على اللغة المحفوظة — ويصلّح الأجهزة القديمة اللي انحفظ فيها nu-latn */
    fun apply() {
        val first = AppCompatDelegate.getApplicationLocales()[0]
        val hasExt = first?.getUnicodeLocaleType("nu") != null
        val want: Locale? = when {
            first != null && !resourcesSupport && hasExt -> plain(first)
            first != null && resourcesSupport && first.getUnicodeLocaleType("nu") != "latn" -> latn(first)
            first == null && resourcesSupport && Locale.getDefault().language in nonLatin -> latn(Locale.getDefault())
            else -> null
        }
        if (want != null) AppCompatDelegate.setApplicationLocales(LocaleListCompat.create(want))
        Locale.setDefault(latn(Locale.getDefault()))
    }
}
