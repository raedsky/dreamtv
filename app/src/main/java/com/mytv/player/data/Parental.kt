package com.mytv.player.data

import android.content.Context
import com.mytv.player.App
import java.security.MessageDigest

/**
 * القفل الأبوي: رقم سري + باقات مقفولة (لكل قسم) + قفل تلقائي لباقات الكبار.
 * في ملف «أطفال» الباقات المقفولة تختفي تماماً، وفي الملفات العادية تظهر بقفل 🔒 وتنفتح بالرقم السري.
 */
object Parental {
    private fun sp() = App.instance.getSharedPreferences("parental", Context.MODE_PRIVATE)

    /** فُتح القفل في هذا التشغيل للتطبيق؟ */
    @Volatile var unlocked = false

    private fun hash(pin: String): String =
        MessageDigest.getInstance("SHA-256").digest("dreamtv:$pin".toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    fun hasPin() = sp().getString("pin", null) != null
    fun check(pin: String) = sp().getString("pin", null) == hash(pin)
    fun setPin(pin: String?) {
        if (pin == null) sp().edit().remove("pin").apply() else sp().edit().putString("pin", hash(pin)).apply()
        unlocked = false
    }

    fun locked(type: ContentType): MutableSet<String> = sp().getStringSet("l_${type.name}", emptySet())!!.toMutableSet()
    fun setLocked(type: ContentType, ids: Set<String>) { sp().edit().putStringSet("l_${type.name}", ids).apply() }

    var autoAdult: Boolean
        get() = sp().getBoolean("auto_adult", true)
        set(v) { sp().edit().putBoolean("auto_adult", v).apply() }

    private val adult = Regex("""(?i)(adult|xxx|porn|\+18|18\+|for adults|للكبار|كبار فقط|سكس)""")
    fun isAdultName(name: String) = adult.containsMatchIn(name)

    /** الباقة مقفولة (بغض النظر عن فتح القفل) */
    fun isLockedCategory(type: ContentType, c: Category): Boolean =
        hasPin() && (c.id in locked(type) || (autoAdult && isAdultName(c.name)))

    /** هل نطبّق القفل الحين؟ (ملف الأطفال دايماً مقفول) */
    fun enforcing(): Boolean = hasPin() && (!unlocked || Profiles.current().kids)
}
