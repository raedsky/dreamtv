package com.mytv.player.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.mytv.player.R

/** نافذة تنبيه المباراة فوق أي شاشة (حتى لو التطبيق مقفل) */
class ReminderActivity : AppCompatActivity() {

    companion object {
        private const val CH = "match_alerts"

        fun alert(ctx: Context, title: String, body: String, channel: String) {
            val i = Intent(ctx, ReminderActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("t", title).putExtra("b", body).putExtra("c", channel)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
            val pi = PendingIntent.getActivity(ctx, (title + body).hashCode(), i, flags)
            // إشعار بأولوية عالية مع «شاشة كاملة»: النظام يفتح النافذة فوق الشاشة
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null) {
                nm.createNotificationChannel(NotificationChannel(CH, ctx.getString(R.string.reminder_title), NotificationManager.IMPORTANCE_HIGH))
            }
            val n = NotificationCompat.Builder(ctx, CH)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(title).setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setFullScreenIntent(pi, true)
                .build()
            try { NotificationManagerCompat.from(ctx).notify((title + body).hashCode(), n) } catch (_: SecurityException) {}
            // ومحاولة فتحها مباشرة (تنجح في أغلب أجهزة التلفزيون)
            runCatching { ctx.startActivity(i) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = intent.getStringExtra("t").orEmpty()
        val body = intent.getStringExtra("b").orEmpty()
        val channel = intent.getStringExtra("c").orEmpty()
        NotificationManagerCompat.from(this).cancel((title + body).hashCode())
        val d = AlertDialog.Builder(this)
            .setTitle("⚽  $title")
            .setMessage(body)
            .setNegativeButton(R.string.close) { _, _ -> finish() }
            .setOnCancelListener { finish() }
        if (channel.isNotBlank()) d.setPositiveButton(R.string.watch_now) { _, _ ->
            startActivity(Intent(this, SportsActivity::class.java)
                .putExtra(SportsActivity.EXTRA_CHANNEL, channel).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        }
        d.show()
    }
}
