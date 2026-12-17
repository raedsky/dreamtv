package com.mytv.player.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.mytv.player.R
import com.mytv.player.data.Reminders

/** تذكير المباراة + إعادة الجدولة بعد تشغيل الجهاز */
class AlertReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            Reminders.rescheduleAll(ctx)
            com.mytv.player.data.RecSchedule.rescheduleAll(ctx)
            BgJob.schedule(ctx)
            return
        }
        // تسجيل مجدول من دليل البرامج: وقته جا ⇒ نبدأ التسجيل
        if (intent.getStringExtra("kind") == "rec") {
            val id = intent.getStringExtra("id") ?: return
            val j = com.mytv.player.data.RecSchedule.get(id) ?: return
            com.mytv.player.data.RecSchedule.remove(ctx, id)
            if (j.end * 1000 > System.currentTimeMillis()) com.mytv.player.data.RecSchedule.startNow(ctx, j)
            return
        }
        if (intent.getStringExtra("kind") != "reminder") return
        val id = intent.getStringExtra("id") ?: return
        val r = Reminders.get(id) ?: return
        Reminders.remove(ctx, id)
        val open = Intent(ctx, SportsActivity::class.java).putExtra(SportsActivity.EXTRA_CHANNEL, r.channel)
        val body = r.title + if (r.channel.isNotBlank()) "\n📺 " + r.channel else ""
        val title = ctx.getString(R.string.reminder_title)
        val front = com.mytv.player.App.instance.resumed
        if (front != null && !front.isFinishing) {
            // التطبيق مفتوح (حتى وقت المشاهدة): نافذة داخل التطبيق
            Notifier.show(ctx, title, body, if (r.channel.isNotBlank()) open else null, ctx.getString(R.string.watch_now))
        } else {
            // التطبيق مقفل أو بالخلفية: تنبيه يطلع فوق الشاشة (التلفزيون ما يعرض الإشعارات العادية)
            ReminderActivity.alert(ctx, title, body, r.channel)
        }
    }
}
