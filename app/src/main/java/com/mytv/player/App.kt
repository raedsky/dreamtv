package com.mytv.player

import android.app.Application
import com.mytv.player.data.GroupStore
import com.mytv.player.data.Prefs
import com.mytv.player.data.Repository
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class App : Application() {
    @Volatile var tampered = false
        private set

    lateinit var prefs: Prefs
        private set
    lateinit var groups: GroupStore
        private set
    lateinit var repo: Repository
        private set
    lateinit var watch: com.mytv.player.data.WatchStore
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        runCatching { com.mytv.player.data.Digits.apply() }   // الأرقام دايماً إنجليزية
        runCatching { com.mytv.player.data.PLog.init(this) }
        tampered = com.mytv.player.data.Integrity.tampered(this)
        prefs = Prefs(this)
        repo = Repository(prefs)
        reloadProfileStores()
        com.mytv.player.data.Themes.load(this)
        startHeartbeat()
        com.mytv.player.ui.BgJob.schedule(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // الجهاز يطلب ذاكرة (شاومي 1-2 جيجا): نفضي الصور والأقسام المخفية بدل ما ينقفل التطبيق
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            runCatching { com.mytv.player.ui.Images.trim() }
            if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || lowEnd) runCatching { repo.trim(repo.visible) }
        }
    }

    /** لغة واجهة التطبيق الحالية (ar / en / fr ...) */
    fun lang(): String {
        val tag = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales().toLanguageTags()
            .substringBefore(',').substringBefore('-')
        return tag.ifBlank { java.util.Locale.getDefault().language.ifBlank { "en" } }
    }

    /** الملف الشخصي تغيّر: المفضلة والقروبات وسجل المشاهدة خاصة بكل ملف */
    fun reloadProfileStores() {
        val sfx = com.mytv.player.data.Profiles.suffix()
        groups = GroupStore(this, sfx)
        watch = com.mytv.player.data.WatchStore(this, sfx)
    }

    /** الشاشة الظاهرة الحين (للتنبيهات داخل التطبيق) */
    @Volatile var resumed: android.app.Activity? = null

    // ---------- نبضة "متصل" كل دقيقة ما دام التطبيق ظاهر ----------
    private var started = 0
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val beat = object : Runnable {
        override fun run() {
            if (started > 0) {
                com.mytv.player.data.Panel.ping(this@App)
                com.mytv.player.data.Scores.tick()
            }
            handler.postDelayed(this, 60_000)
        }
    }

    private fun startHeartbeat() {
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) {
                if (started++ == 0) { handler.removeCallbacks(beat); handler.post(beat); com.mytv.player.ui.Cast.startReceiver(this@App) }
            }
            override fun onActivityStopped(a: android.app.Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0) {
                    // التطبيق راح للخلفية: نبلغ اللوحة إنه توقف عن المشاهدة
                    com.mytv.player.data.Panel.NowPlaying.clear()
                    handler.removeCallbacks(beat)
                    com.mytv.player.ui.Cast.stopReceiver(this@App)
                }
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {
                // انفتح التطبيق من إشعار رسالة اللوحة ⇒ الرسالة انقرت
                a.intent?.getLongExtra(com.mytv.player.ui.Notifier.EXTRA_MSG, 0L)?.takeIf { it > 0 }?.let {
                    a.intent.removeExtra(com.mytv.player.ui.Notifier.EXTRA_MSG)
                    com.mytv.player.data.Panel.reportMsg(a, it, seen = true)
                }
                // نسخة معدّلة (توقيع غير أصلي) ⇒ ما تشتغل
                if (tampered) {
                    runCatching { android.widget.Toast.makeText(a, "نسخة غير أصلية من التطبيق", android.widget.Toast.LENGTH_LONG).show() }
                    a.finishAffinity()
                }
            }
            override fun onActivityResumed(a: android.app.Activity) { resumed = a }
            override fun onActivityPaused(a: android.app.Activity) { if (resumed === a) resumed = null }
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
    }

    companion object {
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android) MyTV/1.0"

        lateinit var instance: App
            private set

        /** جهاز ضعيف (رام 2 جيجا أو أقل): نخفف الذاكرة والرسم */
        val lowEnd: Boolean by lazy {
            runCatching {
                val am = instance.getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
                val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
                am.isLowRamDevice || am.memoryClass <= 192 || mi.totalMem < 2_600L * 1024 * 1024
            }.getOrDefault(false)
        }

        val http: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .followRedirects(true)
                .followSslRedirects(true)
                .addInterceptor { chain ->
                    chain.proceed(
                        chain.request().newBuilder().header("User-Agent", USER_AGENT).build()
                    )
                }
                .build()
        }
    }
}
