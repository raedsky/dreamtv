package com.mytv.player.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AlertDialog
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.mytv.player.App
import com.mytv.player.R

/** تنبيه: داخل التطبيق (نافذة) إذا كان مفتوح، وإلا إشعار في الجهاز */
object Notifier {
    private const val CH = "alerts"

    const val EXTRA_MSG = "panel_msg_id"

    /** msgId: رسالة من اللوحة ⇒ نبلّغ اللوحة إنها انفتحت (أو وصلت كإشعار بس) */
    fun show(ctx: Context, title: String, body: String, open: Intent? = null, action: String? = null, msgId: Long = 0) {
        Handler(Looper.getMainLooper()).post {
            val act = App.instance.resumed
            if (act != null && !act.isFinishing && !act.isDestroyed) {
                runCatching {
                    val b = AlertDialog.Builder(act).setTitle(title).setMessage(body)
                    if (open != null) {
                        b.setPositiveButton(action ?: act.getString(R.string.open)) { _, _ ->
                            act.startActivity(open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                        b.setNegativeButton(R.string.close, null)
                    } else b.setPositiveButton(android.R.string.ok, null)
                    b.show()
                    if (msgId > 0) com.mytv.player.data.Panel.reportMsg(ctx, msgId, seen = true)
                }.onFailure { post(ctx, title, body, open, msgId) }
            } else post(ctx, title, body, open, msgId)
        }
    }

    private fun post(ctx: Context, title: String, body: String, open: Intent?, msgId: Long = 0) {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null) {
            nm.createNotificationChannel(NotificationChannel(CH, ctx.getString(R.string.alerts_channel), NotificationManager.IMPORTANCE_HIGH))
        }
        val intent = (open ?: ctx.packageManager.getLaunchIntentForPackage(ctx.packageName) ?: return)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (msgId > 0) { intent.putExtra(EXTRA_MSG, msgId); com.mytv.player.data.Panel.reportMsg(ctx, msgId, seen = false) }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val id = (title + body).hashCode()
        val n = NotificationCompat.Builder(ctx, CH)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(ctx, id, intent, flags))
            .build()
        try { NotificationManagerCompat.from(ctx).notify(id, n) } catch (_: SecurityException) {}
    }

    /** أندرويد 13+: نطلب إذن الإشعارات (مرة) */
    fun askPermission(act: android.app.Activity) {
        if (Build.VERSION.SDK_INT >= 33 &&
            act.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            act.requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 77)
        }
    }
}
