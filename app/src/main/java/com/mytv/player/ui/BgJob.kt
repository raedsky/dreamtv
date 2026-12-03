package com.mytv.player.ui

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.mytv.player.App
import com.mytv.player.R
import com.mytv.player.data.Follows
import com.mytv.player.data.Panel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** فحص بالخلفية كل نص ساعة: إشعارات اللوحة الفورية + حلقات جديدة للمسلسلات المتابعة */
class BgJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            runCatching { work(applicationContext, background = true) }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = true

    companion object {
        private const val ID = 4711

        fun schedule(ctx: Context) {
            val js = ctx.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            if (js.allPendingJobs.any { it.id == ID }) return
            runCatching {
                js.schedule(JobInfo.Builder(ID, ComponentName(ctx, BgJob::class.java))
                    .setPeriodic(30 * 60_000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build())
            }
        }

        /** [background] = من الخلفية (ما نحدّث حالة "متصل") */
        suspend fun work(ctx: Context, background: Boolean) {
            if (background) Panel.checkPush(ctx)
            val now = System.currentTimeMillis()
            if (now - Follows.lastCheck > 6 * 3600_000L && App.instance.prefs.profile != null) {
                Follows.lastCheck = now
                for ((item, n) in Follows.check()) {
                    val open = Intent(ctx, HomeActivity::class.java).putExtra(HomeActivity.EXTRA_OPEN_SERIES, item.key)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    Notifier.show(ctx, ctx.getString(R.string.new_episodes_title),
                        ctx.getString(R.string.new_episodes_body, item.name, n), open, ctx.getString(R.string.open))
                }
            }
        }
    }
}
