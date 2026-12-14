package com.mytv.player.data

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

/**
 * الأرقام دايماً إنجليزية (0123456789) مهما كانت لغة التطبيق:
 * نضيف للغة الخيار «nu-latn» (نظام الأرقام اللاتيني) فكل التواريخ والأعداد تطلع بالإنجليزي.
 */
object Digits {
    fun latn(l: Locale): Locale = runCatching {
        Locale.Builder().setLocale(l).setUnicodeLocaleKeyword("nu", "latn").build()
    }.getOrDefault(l)

    /** «ar» ⇒ «ar-u-nu-latn» */
    fun tag(code: String): String = if (code.isBlank()) "" else latn(Locale.forLanguageTag(code)).toLanguageTag()

    /** لغة التطبيق بدون الإضافة (عشان نقارنها بقائمة اللغات) */
    fun plainTag(): String = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        .substringBefore(',').substringBefore("-u-")

    /** لغات أرقامها الافتراضية مو إنجليزية */
    private val nonLatin = setOf("ar", "ur", "fa", "bn", "ps", "ckb", "my", "ne", "mr")

    /** يطبّق القاعدة على اللغة المحفوظة (وعلى لغة الجهاز لو أرقامها مو إنجليزية) */
    fun apply() {
        val cur = AppCompatDelegate.getApplicationLocales()
        val first = cur[0]
        val want: Locale? = when {
            first != null -> if (first.getUnicodeLocaleType("nu") == "latn") null else latn(first)
            Locale.getDefault().language in nonLatin -> latn(Locale.getDefault())
            else -> null
        }
        if (want != null) AppCompatDelegate.setApplicationLocales(LocaleListCompat.create(want))
        Locale.setDefault(latn(Locale.getDefault()))
    }
}
