package com.mytv.player.ui

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatActivity

/**
 * نوع الجهاز من الإعدادات: يغيّر "حجم الشاشة الافتراضي" حتى تتناسب الواجهة مع الجهاز.
 *  auto   = حسب النظام
 *  tv     = شاشة / بوكس (عناصر كبيرة واضحة من بعيد)
 *  tablet = تابلت (عناصر متوسطة ومساحة أكبر)
 *  phone  = جوال (واجهة مضغوطة للشاشات الصغيرة)
 */
object DeviceMode {
    const val AUTO = "auto"
    const val TV = "tv"
    const val TABLET = "tablet"
    const val PHONE = "phone"
    val all = listOf(AUTO, TV, TABLET, PHONE)

    fun get(ctx: Context): String =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("device_mode", AUTO) ?: AUTO

    fun set(ctx: Context, mode: String) =
        ctx.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("device_mode", mode).commit()

    /** ارتفاع الشاشة (بالعرض) الذي نصمم عليه لكل نوع، بوحدة dp */
    private fun targetShortDp(mode: String) = when (mode) {
        TV -> 540
        TABLET -> 640
        PHONE -> 380
        else -> 0
    }

    /** إعدادات الشاشة حسب «نوع الجهاز» (أو null = تلقائي) — تُطبّق فوق إعدادات اللغة */
    fun overrideConfig(base: Context): Configuration? {
        val target = targetShortDp(get(base))
        if (target == 0) return null
        val dm = base.resources.displayMetrics
        val shortPx = minOf(dm.widthPixels, dm.heightPixels)
        val longPx = maxOf(dm.widthPixels, dm.heightPixels)
        if (shortPx <= 0) return null
        val dpi = (shortPx * 160 / target).coerceIn(80, 640)
        val cfg = Configuration()   // نغيّر بس مقاسات الشاشة (اللغة تبقى زي ما هي)
        cfg.densityDpi = dpi
        val landscape = base.resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT
        val shortDp = shortPx * 160 / dpi
        val longDp = longPx * 160 / dpi
        cfg.smallestScreenWidthDp = shortDp
        cfg.screenWidthDp = if (landscape) longDp else shortDp
        cfg.screenHeightDp = if (landscape) shortDp else longDp
        return cfg
    }

    fun wrap(base: Context): Context {
        val target = targetShortDp(get(base))
        if (target == 0) return base
        val dm = base.resources.displayMetrics
        val shortPx = minOf(dm.widthPixels, dm.heightPixels)
        val longPx = maxOf(dm.widthPixels, dm.heightPixels)
        if (shortPx <= 0) return base
        val dpi = (shortPx * 160 / target).coerceIn(80, 640)
        val cfg = Configuration(base.resources.configuration)
        cfg.densityDpi = dpi
        val landscape = cfg.orientation != Configuration.ORIENTATION_PORTRAIT
        val shortDp = shortPx * 160 / dpi
        val longDp = longPx * 160 / dpi
        cfg.smallestScreenWidthDp = shortDp
        cfg.screenWidthDp = if (landscape) longDp else shortDp
        cfg.screenHeightDp = if (landscape) shortDp else longDp
        return base.createConfigurationContext(cfg)
    }
}

/** كل شاشات التطبيق ترث منها حتى يطبَّق نوع الجهاز */
open class BaseActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        // «نوع الجهاز» (تلفزيون/تابلت/جوال): كان يضيع لما التطبيق يطبّق اللغة (AppCompat يبني الإعدادات من جديد)
        // ⇒ نطبّقه بعد اللغة كـ «تعديل إضافي» على الشاشة
        super.attachBaseContext(newBase)
        DeviceMode.overrideConfig(newBase)?.let { runCatching { applyOverrideConfiguration(it) } }
    }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        // لغة التطبيق المختارة = لغة التواريخ والأرقام بعد
        // والأرقام دايماً إنجليزية (nu-latn) حتى لو اللغة عربي
        val appLoc = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales()[0] ?: java.util.Locale.getDefault()
        java.util.Locale.setDefault(com.mytv.player.data.Digits.latn(appLoc))
        super.onCreate(savedInstanceState)
        // بعد ما يتحمّل اختيار اللغة المحفوظ: يصلّح اللغة لو انحفظت بصيغة ما يفهمها الجهاز
        runCatching { com.mytv.player.data.Digits.apply() }
    }

    /**
     * ملء الشاشة: نخفي شريط التنقل وشريط المهام (التابلت والجوال) عشان ما يغطي الأزرار اللي تحت.
     * سحبة من طرف الشاشة تظهرهم مؤقتاً.
     */
    protected open val immersive: Boolean get() = true

    // ===== الأوامر الصوتية (زر المايك أو زر البحث في الريموت) =====
    private val voiceLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        voiceOpen = false
        if (r.resultCode == RESULT_OK) Voice.handle(this, Voice.results(r.data))
    }

    /** نافذة الأوامر الصوتية (من Google) ظاهرة فوق الشاشة */
    var voiceOpen = false
        private set

    /** زر الرجوع ‹ لأعلى الشاشة (للأقسام اللي تنبني بالكود) */
    fun backButton(): android.widget.ImageButton {
        val d = resources.displayMetrics.density
        return android.widget.ImageButton(this).apply {
            setImageResource(com.mytv.player.R.drawable.ic_back)
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            val p = (11 * d).toInt(); setPadding(p, p, p, p)
            background = ThemeUi.circle(context)
            contentDescription = getString(com.mytv.player.R.string.back)
            isFocusable = true
            setOnClickListener { onBackPressedDispatcher.onBackPressed() }
            layoutParams = android.widget.LinearLayout.LayoutParams((44 * d).toInt(), (44 * d).toInt()).apply { marginEnd = (12 * d).toInt() }
        }
    }

    fun startVoice() {
        voiceOpen = true
        try { voiceLauncher.launch(Voice.intent(this)) } catch (_: Exception) {
            voiceOpen = false
            android.widget.Toast.makeText(this, com.mytv.player.R.string.voice_unsupported, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == android.view.KeyEvent.KEYCODE_SEARCH || event.keyCode == android.view.KeyEvent.KEYCODE_VOICE_ASSIST) {
            if (event.action == android.view.KeyEvent.ACTION_UP && event.repeatCount == 0) startVoice()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    private fun applyImmersive() {
        if (!immersive) return
        runCatching {
            androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
                hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // تحديث طلبته اللوحة والتطبيق كان بالخلفية
        if (com.mytv.player.App.instance.prefs.pendingUpdPush) Updater.runPushed(this)
        voiceOpen = false
        applyImmersive()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }
}
