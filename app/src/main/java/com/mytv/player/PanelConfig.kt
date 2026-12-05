package com.mytv.player

/**
 * ربط التطبيق بلوحة التحكم.
 *
 * القيم مكتوبة هنا داخل تعليق عشان ما تدخل التطبيق كنص واضح:
 * وقت البناء تُقرأ وتُشفّر في ObfData.kt (انظر app/build.gradle.kts).
 * APK Builder يعدّل الأسطر نفسها كالمعتاد.
 *
 * ---- الإعدادات ----
 * رابط api.php في لوحة التحكم (فارغ = بدون لوحة)
 *   const val API_URL = "https://skytv.online/panel/api.php"
 * اختياري: يُستخدم فقط إذا فعّلت "طلب المفتاح" في اللوحة
 *   const val API_KEY = ""
 * كود الموزّع (يُعبّأ تلقائياً من APK Builder لكل موزّع) — فارغ = التطبيق الرئيسي
 *   const val RESELLER = ""
 * السيرفر الافتراضي إذا لم تصل قائمة السيرفرات من اللوحة بعد
 *   const val DEFAULT_SERVER = "http://dreammax.lol"
 *   const val DEFAULT_SERVER_NAME = "DreamMax"
 * ------------------
 */
object PanelConfig {
    val API_URL: String by lazy { ObfData.API_URL }
    val API_KEY: String by lazy { ObfData.API_KEY }
    val RESELLER: String by lazy { ObfData.RESELLER }
    val DEFAULT_SERVER: String by lazy { ObfData.DEFAULT_SERVER }
    val DEFAULT_SERVER_NAME: String by lazy { ObfData.DEFAULT_SERVER_NAME }

    val enabled: Boolean get() = API_URL.isNotBlank()
}
