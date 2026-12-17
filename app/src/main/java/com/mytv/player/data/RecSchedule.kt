package com.mytv.player.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.mytv.player.App

/**
 * التسجيل المجدول من دليل البرامج: يبدأ قبل البرنامج بدقيقة ويوقف بعد نهايته بدقيقتين.
 * يشتغل حتى لو التطبيق مقفل (منبّه دقيق + خدمة التسجيل في المقدمة).
 */
object RecSchedule {
    data class Job(val id: String, val title: String, val channel: String, val url: String, val icon: String?,
                   val start: Long, val end: Long)

    private val gson = Gson()
    private val type = object : TypeToken<MutableMap<String, Job>>() {}.type
    private fun sp() = App.instance.getSharedPreferences("rec_schedule", Context.MODE_PRIVATE)
    private const val EARLY_MS = 60_000L

    fun all(): MutableMap<String, Job> =
        runCatching { gson.fromJson<MutableMap<String, Job>>(sp().getString("map", null), type) }.getOrNull() ?: mutableMapOf()

    private fun save(m: Map<String, Job>) { sp().edit().putString("map", gson.toJson(m)).apply() }

    fun has(id: String) = all().containsKey(id)
    fun get(id: String) = all()[id]

    /** فيه تسجيل ثاني بنفس الوقت؟ (نسجّل وحدة بس بالمرة) */
    fun clash(start: Long, end: Long, except: String? = null) =
        all().values.firstOrNull { it.id != except && it.start < end && start < it.end }

    fun add(ctx: Context, j: Job) {
        val m = all()
        val now = System.currentTimeMillis() / 1000
        m.values.removeAll { it.end < now }
        m[j.id] = j
        save(m)
        schedule(ctx, j)
    }

    fun remove(ctx: Context, id: String) {
        val m = all(); m.remove(id); save(m)
        runCatching { am(ctx).cancel(pending(ctx, id)) }
    }

    private fun am(ctx: Context) = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    private fun pending(ctx: Context, id: String): PendingIntent {
        val i = Intent(ctx, com.mytv.player.ui.AlertReceiver::class.java).setAction("rec:$id")
            .putExtra("kind", "rec").putExtra("id", id)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getBroadcast(ctx, ("rec" + id).hashCode(), i, flags)
    }

    private fun schedule(ctx: Context, j: Job) {
        val at = (j.start * 1000 - EARLY_MS).coerceAtLeast(System.currentTimeMillis() + 3_000)
        val pi = pending(ctx, j.id)
        val show = PendingIntent.getActivity(ctx, 1,
            (ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: Intent()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))
        val ok = runCatching { am(ctx).setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi) }.isSuccess
        if (!ok) {
            if (Build.VERSION.SDK_INT >= 23) am(ctx).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am(ctx).set(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    /** بعد إعادة تشغيل الجهاز */
    fun rescheduleAll(ctx: Context) {
        val now = System.currentTimeMillis() / 1000
        for (j in all().values) if (j.end > now) schedule(ctx, j)
    }

    /** يبدأ التسجيل الحين (من المنبّه أو «سجّل حتى نهاية البرنامج») — مدته لين نهاية البرنامج + دقيقتين */
    fun startNow(ctx: Context, j: Job) {
        val now = System.currentTimeMillis() / 1000
        val minutes = (((j.end - now) / 60) + 2).toInt().coerceIn(1, 360)
        val i = Intent(ctx, com.mytv.player.ui.RecService::class.java)
            .putExtra("title", j.title).putExtra("url", j.url).putExtra("icon", j.icon).putExtra("minutes", minutes)
        runCatching {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
    }
}
