package com.mytv.player.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.mytv.player.App

/** تذكير المباريات: تنبيه قبل البداية بـ 10 دقائق، ويفتح القناة الناقلة */
object Reminders {
    data class R(val id: String, val title: String, val channel: String, val start: Long)

    private val gson = Gson()
    private val type = object : TypeToken<MutableMap<String, R>>() {}.type
    private fun sp() = App.instance.getSharedPreferences("reminders", Context.MODE_PRIVATE)
    const val BEFORE_MS = 10 * 60_000L

    fun all(): MutableMap<String, R> =
        runCatching { gson.fromJson<MutableMap<String, R>>(sp().getString("map", null), type) }.getOrNull() ?: mutableMapOf()

    private fun save(m: Map<String, R>) { sp().edit().putString("map", gson.toJson(m)).apply() }

    fun has(id: String) = all().containsKey(id)

    fun add(ctx: Context, r: R) {
        val m = all(); m[r.id] = r
        // نحذف القديم (اللي فاتت)
        val now = System.currentTimeMillis()
        m.values.removeAll { it.start * 1000 < now - 3 * 3600_000L }
        save(m)
        schedule(ctx, r)
    }

    fun remove(ctx: Context, id: String) {
        val m = all(); m.remove(id); save(m)
        am(ctx).cancel(pending(ctx, id, null))
    }

    fun get(id: String) = all()[id]

    private fun am(ctx: Context) = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun pending(ctx: Context, id: String, r: R?): PendingIntent {
        val i = Intent(ctx, com.mytv.player.ui.AlertReceiver::class.java).setAction("reminder:$id")
            .putExtra("kind", "reminder").putExtra("id", id)
        r?.let { i.putExtra("title", it.title).putExtra("channel", it.channel) }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getBroadcast(ctx, id.hashCode(), i, flags)
    }

    private fun schedule(ctx: Context, r: R) {
        val at = (r.start * 1000 - BEFORE_MS).coerceAtLeast(System.currentTimeMillis() + 5_000)
        val pi = pending(ctx, r.id, r)
        // منبّه دقيق (setAlarmClock): ما يتأخر حتى لو الجهاز نايم — المنبّه العادي كان يتأخر أو ما يطلع
        val show = PendingIntent.getActivity(ctx, 0,
            (ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: Intent()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))
        val ok = runCatching { am(ctx).setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi) }.isSuccess
        if (!ok) {
            if (Build.VERSION.SDK_INT >= 23) am(ctx).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am(ctx).set(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    /** بعد إعادة تشغيل الجهاز: نعيد جدولة التذكيرات */
    fun rescheduleAll(ctx: Context) {
        val now = System.currentTimeMillis()
        for (r in all().values) if (r.start * 1000 > now) schedule(ctx, r)
    }
}
