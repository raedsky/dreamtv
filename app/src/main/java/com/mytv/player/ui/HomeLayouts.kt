package com.mytv.player.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.mytv.player.App
import com.mytv.player.R
import com.mytv.player.data.ContentType
import com.mytv.player.data.Scores
import com.mytv.player.data.StreamItem
import com.mytv.player.data.Themes
import com.mytv.player.data.Tmdb
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * أشكال الشاشة الرئيسية: الكلاسيكي + قائمة جانبية + شريط سفلي + شريط علوي + مباريات اليوم.
 * الشكل يجي من اللوحة (المدير أو الموزع لأجهزته)، والمستخدم يقدر يغيّره من الإعدادات.
 */
object HomeLayouts {
    const val CLASSIC = "classic"
    val ids = listOf(CLASSIC, "side", "dock", "top", "sports")

    private fun sp() = App.instance.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val current: String get() = sp().getString("home_layout", CLASSIC)?.takeIf { it in ids } ?: CLASSIC

    /** يحفظ الشكل — يرجع true إذا تغيّر */
    fun set(id: String): Boolean {
        if (id !in ids || id == current) return false
        sp().edit().putString("home_layout", id).apply()
        return true
    }

    /** من اللوحة: نطبّقه فقط لما يتغيّر في اللوحة (عشان اختيار المستخدم يبقى) */
    fun fromPanel(id: String?): Boolean {
        if (id.isNullOrBlank() || id !in ids || id == sp().getString("panel_layout", null)) return false
        sp().edit().putString("panel_layout", id).apply()
        return set(id)
    }

    fun layoutRes(id: String = current) = when (id) {
        "side" -> R.layout.activity_home_side
        "dock" -> R.layout.activity_home_dock
        "top" -> R.layout.activity_home_top
        "sports" -> R.layout.activity_home_sports
        else -> R.layout.activity_home
    }

    /** الشريط العلوي فيه بوسترات بحجم ثابت: ما نلعب بالفراغات */
    fun flexibleSpacers(id: String = current) = id != "top"

    fun name(ctx: Context, id: String) = ctx.getString(when (id) {
        "side" -> R.string.layout_side
        "dock" -> R.string.layout_dock
        "top" -> R.string.layout_top
        "sports" -> R.string.layout_sports
        else -> R.string.layout_classic
    })

    /** نافذة الاختيار من الإعدادات */
    fun choose(act: android.app.Activity, done: () -> Unit) {
        val names = ids.map { name(act, it) }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(act)
            .setTitle(R.string.home_layout)
            .setSingleChoiceItems(names, ids.indexOf(current)) { d, w ->
                set(ids[w]); d.dismiss(); done()
            }
            .show()
    }

    // ---------------- المحتوى الإضافي للأشكال الجديدة ----------------

    private var rotateJob: Job? = null

    /** يجهّز الخلفية والبوسترات والمباريات حسب الموجود في الشكل الحالي */
    fun setup(act: AppCompatActivity) {
        val root = act.findViewById<View>(android.R.id.content)
        root.findViewById<View>(R.id.homeScrim)?.background = scrim(act)
        // الشريط العلوي: صورة الفيلم داخل بطاقة بزوايا دائرية
        if (current == "top") (root.findViewById<View>(R.id.ivBackdrop)?.parent as? View)?.clipToOutline = true
        if (App.instance.prefs.profile != null) {
            if (root.findViewById<View>(R.id.ivBackdrop) != null || root.findViewById<View>(R.id.listPosters) != null) loadMovies(act)
        }
        if (root.findViewById<View>(R.id.listMatches) != null) loadMatches(act)
        root.findViewById<View>(R.id.boxMatches)?.setOnClickListener {
            act.startActivity(Intent(act, SportsActivity::class.java))
        }
    }

    fun stop() { rotateJob?.cancel(); rotateJob = null }

    /** تدرّج غامق فوق صورة الفيلم عشان النص والأزرار تبان */
    private fun scrim(act: AppCompatActivity): GradientDrawable {
        val rtl = act.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        return when (current) {
            "side" -> GradientDrawable(
                if (rtl) GradientDrawable.Orientation.RIGHT_LEFT else GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xF2000000.toInt(), 0xB3000000.toInt(), 0x33000000))
            "top" -> GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xE6000000.toInt(), 0x66000000, 0x00000000)).apply { cornerRadius = 16f * act.resources.displayMetrics.density }
            else -> GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xF2000000.toInt(), 0x99000000.toInt(), 0x40000000, 0x99000000.toInt()))
        }
    }

    private fun loadMovies(act: AppCompatActivity) {
        act.lifecycleScope.launch {
            val items = runCatching { App.instance.repo.load(ContentType.MOVIE).items }.getOrNull().orEmpty()
            if (items.isEmpty()) return@launch
            val latest = items.asSequence().filter { !it.icon.isNullOrBlank() }
                .sortedByDescending { it.added }.take(20).toList()
            act.findViewById<LinearLayout>(R.id.listPosters)?.let { fillPosters(act, it, latest) }
            // النت الضعيف: بدون صور الخلفية الكبيرة
            if (act.findViewById<View>(R.id.ivBackdrop) != null && !com.mytv.player.data.NetMode.active) rotate(act, latest.take(10))
        }
    }

    /** الفيلم المميز يتغيّر كل 12 ثانية بين أحدث الأفلام */
    private fun rotate(act: AppCompatActivity, list: List<StreamItem>) {
        if (list.isEmpty()) return
        stop()
        rotateJob = act.lifecycleScope.launch {
            var i = 0
            while (isActive) {
                show(act, list[i % list.size])
                i++
                delay(12_000)
                // ما نغيّر والمستخدم واقف على الفيلم
                while (isActive && act.findViewById<View>(R.id.featBox)?.isFocused == true) delay(2_000)
            }
        }
    }

    private suspend fun show(act: AppCompatActivity, item: StreamItem) {
        val iv = act.findViewById<ImageView>(R.id.ivBackdrop) ?: return
        val box = act.findViewById<View>(R.id.featBox)
        val name = cleanName(item.name)
        val t = runCatching { Tmdb.fetch(name, false) }.getOrNull()
        if (act.isFinishing || act.isDestroyed) return
        // معلومات السيرفر فقط لو TMDB ما عرف الفيلم (طلب أقل كل دورة)
        val info = if (t?.backdrop.isNullOrBlank()) runCatching { App.instance.repo.vodInfo(item) }.getOrNull() else null
        val img = t?.backdrop ?: info?.backdrop ?: item.icon
        act.findViewById<TextView>(R.id.tvFeatTitle)?.text = t?.title?.takeIf { it.isNotBlank() } ?: name
        act.findViewById<TextView>(R.id.tvFeatInfo)?.text = listOfNotNull(
            (t?.year ?: info?.release?.take(4))?.takeIf { it.isNotBlank() },
            (item.rating ?: t?.rating ?: info?.rating)?.takeIf { it.isNotBlank() && it != "0" }?.let { "★ $it" },
            (t?.genres ?: info?.genre)?.takeIf { it.isNotBlank() }
        ).joinToString("  •  ")
        act.findViewById<TextView>(R.id.tvFeatPlot)?.text = (t?.overview ?: info?.plot).orEmpty()
        box?.visibility = View.VISIBLE
        box?.setOnClickListener { MovieDetailActivity.open(act, item) }
        iv.animate().alpha(0f).setDuration(250).withEndAction {
            Images.load(iv, img, 1280) { ok -> if (ok) iv.animate().alpha(1f).setDuration(600).start() }
        }.start()
    }

    private fun cleanName(n: String): String =
        n.replace(Regex("^\\s*[A-Z]{2,3}\\s*[|:-]\\s*"), "").replace(Regex("\\s*\\((19|20)\\d{2}\\)\\s*$"), "").trim().ifBlank { n }

    private fun fillPosters(act: AppCompatActivity, box: LinearLayout, list: List<StreamItem>) {
        val d = act.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        box.removeAllViews()
        for (item in list) {
            val iv = ImageView(act).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                isFocusable = true; isClickable = true
                tag = "poster"; ThemeUi.apply(this)
                setPadding(px(3), px(3), px(3), px(3))
                clipToOutline = true
                contentDescription = item.name
                setOnClickListener { MovieDetailActivity.open(act, item) }
                setOnFocusChangeListener { v, has ->
                    v.animate().scaleX(if (has) 1.08f else 1f).scaleY(if (has) 1.08f else 1f).setDuration(120).start()
                }
            }
            box.addView(iv, LinearLayout.LayoutParams(px(96), px(140)).apply { marginEnd = px(12) })
            Images.load(iv, item.icon)
        }
    }

    // ---------------- مباريات اليوم ----------------

    private fun loadMatches(act: AppCompatActivity) {
        act.lifecycleScope.launch {
            val all = runCatching { Scores.fetch() }.getOrNull() ?: Scores.matches
            val box = act.findViewById<LinearLayout>(R.id.listMatches) ?: return@launch
            val cal = java.util.Calendar.getInstance()
            cal.set(java.util.Calendar.HOUR_OF_DAY, 0); cal.set(java.util.Calendar.MINUTE, 0); cal.set(java.util.Calendar.SECOND, 0)
            val from = cal.timeInMillis / 1000
            val to = from + 86400
            val today = all.filter { it.start in from until to || it.state == "in" }
                .sortedWith(compareBy<SportsActivity.Match>({ if (it.state == "in") 0 else if (it.state == "pre") 1 else 2 }, { it.start }))
            box.removeAllViews()
            if (today.isEmpty()) {
                box.addView(TextView(act).apply {
                    text = act.getString(R.string.home_no_matches); setTextColor(0x99FFFFFF.toInt()); textSize = 14f
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(-1, -1))
                return@launch
            }
            val tf = android.text.format.DateFormat.getTimeFormat(act)
            for (m in today.take(9)) box.addView(matchRow(act, m, tf))
        }
    }

    private fun matchRow(act: AppCompatActivity, m: SportsActivity.Match, tf: java.text.DateFormat): View {
        val d = act.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(5), 0, px(5))
        }
        fun tv(s: String, size: Float, color: Int, w: Int, weight: Float = 0f, g: Int = Gravity.START) = TextView(act).apply {
            text = s; textSize = size; setTextColor(color); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END; gravity = g or Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(w, -2, weight)
        }
        val live = m.state == "in"
        val mid = if (m.state == "pre") tf.format(java.util.Date(m.start * 1000))
            else "${m.home_score ?: 0} - ${m.away_score ?: 0}"
        row.addView(tv(m.home, 13f, Color.WHITE, 0, 1f, Gravity.END))
        row.addView(tv(mid, 13f, if (live) 0xFF22C55E.toInt() else Themes.current.accent, px(78), 0f, Gravity.CENTER).apply {
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        row.addView(tv(m.away, 13f, Color.WHITE, 0, 1f))
        return row
    }
}
