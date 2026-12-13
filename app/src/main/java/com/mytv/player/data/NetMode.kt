package com.mytv.player.data

import android.content.Context
import com.mytv.player.App
import com.mytv.player.R

/**
 * وضع النت الضعيف: مخزن أكبر + جودة أقل (لو السيرفر يوفر أكثر من جودة) + صور أخف.
 * تلقائي: يتفعّل لما اختبار السرعة يطلع أقل من 6 Mbps، أو لما البث يقطّع كثير.
 */
object NetMode {
    const val AUTO = 0
    const val ALWAYS = 1
    const val OFF = 2
    private const val SLOW_MBPS = 6.0
    private const val AUTO_HOURS = 12L

    private fun sp() = App.instance.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var mode: Int
        get() = sp().getInt("netmode", AUTO)
        set(v) = sp().edit().putInt("netmode", v).apply()

    /** تفعيل تلقائي سابق (ينتهي بعد 12 ساعة، أو مع اختبار سرعة جديد سريع) */
    private var autoUntil: Long
        get() = sp().getLong("netmode_until", 0)
        set(v) = sp().edit().putLong("netmode_until", v).apply()

    val active: Boolean
        get() = when (mode) {
            ALWAYS -> true
            OFF -> false
            else -> System.currentTimeMillis() < autoUntil
        }

    /** نتيجة اختبار السرعة */
    fun onSpeed(mbps: Double) {
        if (mbps <= 0) return
        autoUntil = if (mbps < SLOW_MBPS) System.currentTimeMillis() + AUTO_HOURS * 3600_000 else 0
    }

    /** المشغّل لاحظ تقطيع متكرر. يرجع true إذا تفعّل الوضع الحين (عشان نبلّغ المستخدم) */
    fun onStalls(): Boolean {
        if (mode != AUTO || active) return false
        autoUntil = System.currentTimeMillis() + AUTO_HOURS * 3600_000
        return true
    }

    fun label(ctx: Context) = ctx.getString(when (mode) {
        ALWAYS -> R.string.netmode_always
        OFF -> R.string.off
        else -> R.string.netmode_auto
    }) + if (mode == AUTO && active) " ✓" else ""

    fun choose(act: android.app.Activity, done: () -> Unit) {
        val items = arrayOf(act.getString(R.string.netmode_auto), act.getString(R.string.netmode_always), act.getString(R.string.off))
        androidx.appcompat.app.AlertDialog.Builder(act)
            .setTitle(R.string.netmode_title)
            .setSingleChoiceItems(items, mode) { d, w -> mode = w; d.dismiss(); done() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
