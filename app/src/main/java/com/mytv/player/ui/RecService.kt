package com.mytv.player.ui

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import com.mytv.player.R
import com.mytv.player.data.Downloads

/**
 * خدمة التسجيل في المقدمة: تخلّي التسجيل المجدول يكمل حتى لو التطبيق مقفل،
 * وتطلع إشعار «جاري التسجيل». توقف لحالها لما يخلص التسجيل.
 */
class RecService : Service() {
    private val h = Handler(Looper.getMainLooper())
    private val check = object : Runnable {
        override fun run() {
            if (!Downloads.isRecording(this@RecService)) { stopSelf(); return }
            h.postDelayed(this, 10_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra("title").orEmpty()
        val url = intent?.getStringExtra("url").orEmpty()
        startFg(getString(R.string.rec_now_title), title)
        if (url.isBlank()) { stopSelf(); return START_NOT_STICKY }
        if (!Downloads.isRecording(this)) {
            val ok = Downloads.record(this, title, url, intent?.getStringExtra("icon"), intent?.getIntExtra("minutes", 60) ?: 60)
            if (!ok) {
                Notifier.show(this, getString(R.string.rec_failed), title)
                stopSelf(); return START_NOT_STICKY
            }
        }
        h.removeCallbacks(check)
        h.postDelayed(check, 15_000)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        h.removeCallbacks(check)
        super.onDestroy()
    }

    private fun startFg(title: String, text: String) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null)
            nm.createNotificationChannel(NotificationChannel(CH, getString(R.string.rec_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 2, Intent(this, DownloadsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0))
        val n = NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_notify).setContentTitle("⏺ $title").setContentText(text)
            .setOngoing(true).setContentIntent(open).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(ID, n)
    }

    companion object {
        private const val CH = "rec"
        private const val ID = 4711
    }
}
