package com.mytv.player.ui

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.gson.Gson
import com.mytv.player.App
import com.mytv.player.PanelConfig
import com.mytv.player.R
import com.mytv.player.data.ContentType
import com.mytv.player.data.Themes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** خانة «رياضة»: مباريات الدوريات من لوحة التحكم (الوقت بتوقيت الجهاز) */
class SportsActivity : BaseActivity() {

    companion object {
        /** فتح القناة الناقلة مباشرة (من التذكير) */
        const val EXTRA_CHANNEL = "play_channel"
        /** فتح صفحة «فرقي» مباشرة */
        const val EXTRA_MINE = "my_teams"
        private const val MINE = "__mine__"
    }

    data class Match(
        val id: String = "", val league: String = "", val league_name: String = "",
        val start: Long = 0, val home: String = "", val away: String = "",
        val home_logo: String? = null, val away_logo: String? = null,
        val home_score: String? = null, val away_score: String? = null,
        val state: String = "pre", val detail: String? = null, val channel: String? = null,
        val channel_label: String? = null,
        /** الأسماء الأصلية (الإنجليزية) — «فرقي» المحفوظة قبل الترجمة تبقى تتعرّف */
        val home_en: String? = null, val away_en: String? = null
    )
    private data class Resp(val ok: Boolean = false, val matches: List<Match>? = null)

    private sealed class Row {
        data class Header(val text: String) : Row()
        data class Item(val m: Match) : Row()
    }

    private val app get() = App.instance
    private var all: List<Match> = emptyList()
    private var filter: String? = null      // كود الدوري أو null = الكل
    private val rows = mutableListOf<Row>()
    private lateinit var list: RecyclerView
    private lateinit var chips: LinearLayout
    private lateinit var status: TextView
    private val dp get() = resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemeUi.bg()
            setPadding(px(28), px(18), px(28), px(12))
        }
        // العنوان
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(backButton())
        head.addView(TextView(this).apply {
            text = "⚽  " + getString(R.string.sports)
            setTextColor(Color.WHITE); textSize = 26f; setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        status = TextView(this).apply { setTextColor(0xB3FFFFFF.toInt()); textSize = 13f }
        head.addView(status)
        head.addView(TextView(this).apply {
            text = "⚙  " + getString(R.string.my_teams)
            setTextColor(Color.WHITE); textSize = 15f
            setPadding(px(16), px(8), px(16), px(8))
            isFocusable = true; isClickable = true
            background = ThemeUi.tab(context)
            setOnClickListener { manageTeams() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(14) })
        root.addView(head)
        if (intent.getBooleanExtra(EXTRA_MINE, false)) filter = MINE
        // فلتر الدوريات
        chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chips)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(12); bottomMargin = px(8)
        })
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@SportsActivity)
            adapter = MatchAdapter()
            clipToPadding = false
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        status.text = "…"
        // جاي من التذكير: نفتح القناة الناقلة مباشرة
        intent.getStringExtra(EXTRA_CHANNEL)?.takeIf { it.isNotBlank() }?.let { ch ->
            intent.removeExtra(EXTRA_CHANNEL)
            openChannelName(ch)
        }
        // تحديث كل دقيقة (للنتائج المباشرة)
        lifecycleScope.launch {
            while (isActive) {
                load()
                // فيه مباراة شغالة؟ نحدّث النتيجة كل 30 ثانية، وإلا كل دقيقة
                delay(if (com.mytv.player.data.Scores.matches.any { it.state == "in" }) 30_000 else 60_000)
            }
        }
    }

    /** الوقت بنظام 12 ساعة: 9:30 م */
    private fun time12(ms: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ms }
        val h = (c.get(Calendar.HOUR) ).let { if (it == 0) 12 else it }
        val ampm = if (c.get(Calendar.AM_PM) == Calendar.AM) getString(R.string.time_am) else getString(R.string.time_pm)
        return String.format(Locale.US, "%d:%02d %s", h, c.get(Calendar.MINUTE), ampm)
    }

    private fun apiUrl() = PanelConfig.API_URL.substringBeforeLast('/') + "/sports_api.php?lang=" + App.instance.lang()

    private suspend fun load() {
        val ms = com.mytv.player.data.Scores.fetch(force = true)
        val r = ms?.let { Resp(true, it) }
        if (r?.matches == null) {
            if (all.isEmpty()) status.text = getString(R.string.sports_error)
            return
        }
        val first = all.isEmpty()
        all = r.matches
        status.text = getString(R.string.sports_updated, time12(System.currentTimeMillis()))
        buildChips()
        rebuild(keepFocus = !first)
    }

    private fun buildChips() {
        // الخانات من اللوحة وبترتيبها (العميل ما يغيّرها). لوحة قديمة: من المباريات نفسها
        val panel = com.mytv.player.data.Scores.leagues
        val leagues = if (panel.isNotEmpty()) panel.map { it.code to it.name }
            else all.map { it.league to it.league_name }.distinct()
        if (filter != null && filter != MINE && leagues.none { it.first == filter }) filter = null
        val wanted = listOf<Pair<String?, String>>(null to getString(R.string.sports_all), MINE to "⭐ " + getString(R.string.my_teams)) + leagues
        if (chips.childCount == wanted.size) { refreshChipStates(); return }
        chips.removeAllViews()
        for ((code, name) in wanted) {
            chips.addView(TextView(this).apply {
                text = name; tag = code ?: ""
                setTextColor(Color.WHITE); textSize = 15f
                setPadding(px(16), px(8), px(16), px(8))
                isFocusable = true; isClickable = true
                background = ThemeUi.tab(context)
                setOnClickListener { filter = code; refreshChipStates(); rebuild(keepFocus = false) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = px(8) })
        }
        refreshChipStates()
    }

    private fun refreshChipStates() {
        for (i in 0 until chips.childCount) {
            val v = chips.getChildAt(i)
            v.isSelected = (v.tag as String) == (filter ?: "")
        }
    }

    private fun dayLabel(ts: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = ts * 1000 }
        val today = Calendar.getInstance()
        val diff = ((startOfDay(c) - startOfDay(today)) / 86_400_000L).toInt()
        val date = SimpleDateFormat("EEEE  d/M", com.mytv.player.data.Digits.latn(Locale(App.instance.lang()))).format(c.time)
        return when (diff) {
            0 -> getString(R.string.sports_today) + "  ·  " + date
            1 -> getString(R.string.sports_tomorrow) + "  ·  " + date
            -1 -> getString(R.string.sports_yesterday) + "  ·  " + date
            else -> date
        }
    }

    private fun startOfDay(c: Calendar): Long = (c.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun rebuild(keepFocus: Boolean) {
        val focusedPos = list.focusedChild?.let { list.getChildAdapterPosition(it) } ?: -1
        rows.clear()
        var lastDay = ""
        val mine = filter == MINE
        for (m in all.filter { filter == null || it.league == filter || (mine && com.mytv.player.data.Scores.isMine(it)) }) {
            val d = dayLabel(m.start)
            if (d != lastDay) { rows.add(Row.Header(d)); lastDay = d }
            rows.add(Row.Item(m))
        }
        if (rows.isEmpty()) rows.add(Row.Header(getString(if (mine) R.string.my_teams_empty else R.string.sports_empty)))
        list.adapter?.notifyDataSetChanged()
        if (keepFocus && focusedPos >= 0) {
            list.post { list.findViewHolderForAdapterPosition(focusedPos)?.itemView?.requestFocus() }
        } else {
            // نبدأ من أول مباراة مباشرة أو قادمة
            val idx = rows.indexOfFirst { it is Row.Item && it.m.state != "post" }.coerceAtLeast(0)
            list.scrollToPosition((idx - 1).coerceAtLeast(0))
            list.post { list.findViewHolderForAdapterPosition(idx)?.itemView?.requestFocus() }
        }
    }

    /** الضغط على مباراة لها قناة: نبحث عن القناة في المباشر ونشغّلها */
    /** الضغط على مباراة: قبل البداية نعرض «ذكّرني»، وإلا نفتح القناة */
    private fun onMatchClick(m: Match) {
        val future = m.state == "pre" && m.start * 1000 > System.currentTimeMillis()
        val has = com.mytv.player.data.Reminders.has(m.id)
        val S = com.mytv.player.data.Scores
        val opts = arrayListOf("📺  " + getString(R.string.watch_channel))
        if (future) opts += if (has) "🔕  " + getString(R.string.reminder_cancel) else "🔔  " + getString(R.string.reminder_set)
        val teams = listOf(m.home, m.away)
        for (t in teams) opts += (if (S.isMyTeam(t)) "☆  " + getString(R.string.team_unfollow, t) else "⭐  " + getString(R.string.team_follow, t))
        android.app.AlertDialog.Builder(this).setTitle("${m.home} × ${m.away}")
            .setItems(opts.toTypedArray()) { _, which ->
                val w = if (!future && which >= 1) which + 1 else which
                if (w >= 2) {
                    val t = teams[w - 2]
                    val added = S.toggleTeam(t)
                    Toast.makeText(this, getString(if (added) R.string.team_followed else R.string.team_unfollowed, t), Toast.LENGTH_SHORT).show()
                    if (added) Notifier.askPermission(this)
                    rebuild(keepFocus = true)
                    return@setItems
                }
                if (w == 0) openChannel(m)
                else if (has) {
                    com.mytv.player.data.Reminders.remove(this, m.id)
                    Toast.makeText(this, R.string.reminder_removed, Toast.LENGTH_SHORT).show()
                    rebuild(keepFocus = true)
                } else {
                    Notifier.askPermission(this)
                    com.mytv.player.data.Reminders.add(this, com.mytv.player.data.Reminders.R(
                        m.id, "${m.home} × ${m.away}", m.channel?.trim().orEmpty(), m.start))
                    Toast.makeText(this, R.string.reminder_added, Toast.LENGTH_LONG).show()
                    rebuild(keepFocus = true)
                }
            }.show()
    }

    /** إدارة «فرقي»: إضافة/حذف فرق + تشغيل/إيقاف تنبيه الأهداف */
    private fun manageTeams() {
        val S = com.mytv.player.data.Scores
        val mine = S.myTeams().sorted()
        val labels = arrayListOf<String>()
        labels += (if (S.goalAlerts) "🔔  " else "🔕  ") + getString(if (S.goalAlerts) R.string.goal_alerts_on else R.string.goal_alerts_off)
        labels += "➕  " + getString(R.string.team_add)
        for (t in mine) labels += "⭐  $t   ✖"
        android.app.AlertDialog.Builder(this).setTitle(R.string.my_teams)
            .setItems(labels.toTypedArray()) { _, w ->
                when (w) {
                    0 -> { S.goalAlerts = !S.goalAlerts; if (S.goalAlerts) Notifier.askPermission(this); manageTeams() }
                    1 -> addTeam()
                    else -> { S.toggleTeam(mine[w - 2]); rebuild(keepFocus = false); manageTeams() }
                }
            }.setNegativeButton(R.string.close, null).show()
    }

    /** كل الفرق الموجودة في المباريات (مرتبة حسب الدوري) */
    private fun addTeam() {
        val S = com.mytv.player.data.Scores
        val teams = LinkedHashMap<String, String>()
        for (m in all.sortedBy { it.league_name }) for (t in listOf(m.home, m.away)) {
            if (t.isNotBlank() && !S.isMyTeam(t)) teams.putIfAbsent(S.norm(t), "$t  ·  ${m.league_name}")
        }
        if (teams.isEmpty()) { Toast.makeText(this, R.string.sports_empty, Toast.LENGTH_SHORT).show(); return }
        val names = teams.values.toList()
        android.app.AlertDialog.Builder(this).setTitle(R.string.team_add)
            .setItems(names.toTypedArray()) { _, w ->
                val t = names[w].substringBefore("  ·  ")
                S.toggleTeam(t)
                Notifier.askPermission(this)
                Toast.makeText(this, getString(R.string.team_followed, t), Toast.LENGTH_SHORT).show()
                filter = MINE; buildChips(); refreshChipStates(); rebuild(keepFocus = false)
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun openChannel(m: Match) {
        // من صفحة الرياضة: المشغّل يعرف أي مباراة (زر «📊 المباراة» يفتح لوحتها)
        MatchPanel.pending = m
        openChannelName(m.channel?.trim().orEmpty())
    }

    private fun openChannelName(ch: String) {
        if (ch.isEmpty()) {
            Toast.makeText(this, R.string.sports_no_channel, Toast.LENGTH_SHORT).show(); return
        }
        lifecycleScope.launch {
            val c = runCatching { app.repo.load(ContentType.LIVE) }.getOrNull()
            val norm = { s: String -> s.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "") }
            val key = norm(ch)
            val items = c?.items?.filter { it.url != null }.orEmpty()
            val hit = items.firstOrNull { norm(it.name) == key }
                ?: items.firstOrNull { norm(it.name).endsWith(key) }
                ?: items.firstOrNull { norm(it.name).contains(key) }
            if (hit == null) {
                Toast.makeText(this@SportsActivity, getString(R.string.sports_channel_missing, ch), Toast.LENGTH_LONG).show()
                return@launch
            }
            val sameCat = items.filter { it.categoryId == hit.categoryId && it.url != null }.ifEmpty { listOf(hit) }
            Playback.play(this@SportsActivity, sameCat.map { PlayQueue.Entry(it.name, it.url.orEmpty(), key = it.key, icon = it.icon, archive = it.archive) },
                sameCat.indexOf(hit).coerceAtLeast(0), live = true)
        }
    }

    private inner class MatchAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == 0) {
                val tv = TextView(parent.context).apply {
                    setTextColor(Themes.current.accent); textSize = 17f; setTypeface(typeface, Typeface.BOLD)
                    setPadding(px(6), px(14), px(6), px(6))
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                return object : RecyclerView.ViewHolder(tv) {}
            }
            return MatchVH(parent)
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val r = rows[position]) {
                is Row.Header -> (holder.itemView as TextView).text = r.text
                is Row.Item -> (holder as MatchVH).bind(r.m)
            }
        }
    }

    private inner class MatchVH(parent: ViewGroup) : RecyclerView.ViewHolder(LinearLayout(parent.context)) {
        private val row = itemView as LinearLayout
        private val time = TextView(parent.context)
        private val homeLogo = ImageView(parent.context)
        private val homeName = TextView(parent.context)
        private val score = TextView(parent.context)
        private val awayName = TextView(parent.context)
        private val awayLogo = ImageView(parent.context)
        private val info = TextView(parent.context)

        init {
            row.apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                isFocusable = true; isClickable = true
                background = ThemeUi.row(context)
                setPadding(px(14), px(10), px(14), px(10))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = px(6)
                }
                setOnFocusChangeListener { v, has -> v.animate().scaleX(if (has) 1.015f else 1f).scaleY(if (has) 1.015f else 1f).setDuration(120).start() }
            }
            time.apply { setTextColor(Color.WHITE); textSize = 16f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER; minWidth = px(70) }
            for (n in listOf(homeName, awayName)) n.apply {
                setTextColor(Color.WHITE); textSize = 16f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            }
            // اسم الفريق لاصق في شعاره (يمين/يسار ثابت، حتى لو الاسم عربي)
            homeName.gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            awayName.gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
            for (n in listOf(homeName, awayName)) { n.textAlignment = View.TEXT_ALIGNMENT_GRAVITY; n.textDirection = View.TEXT_DIRECTION_LOCALE }
            score.apply { setTextColor(Color.WHITE); textSize = 18f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER; minWidth = px(84) }
            info.apply { textSize = 13f; maxLines = 2; gravity = Gravity.END or Gravity.CENTER_VERTICAL; textDirection = View.TEXT_DIRECTION_RTL }
            val logo = px(30)
            row.addView(time, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(homeName, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(10) })
            row.addView(homeLogo, LinearLayout.LayoutParams(logo, logo).apply { marginStart = px(8) })
            row.addView(score, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            row.addView(awayLogo, LinearLayout.LayoutParams(logo, logo))
            row.addView(awayName, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(8) })
            row.addView(info, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f).apply { marginStart = px(10) })
        }

        fun bind(m: Match) {
            time.text = time12(m.start * 1000)
            homeName.text = m.home
            awayName.text = m.away
            Images.load(homeLogo, m.home_logo)
            Images.load(awayLogo, m.away_logo)
            val live = m.state == "in"
            score.text = if (m.state == "pre") "VS" else "${m.home_score.orEmpty()} - ${m.away_score.orEmpty()}"
            score.setTextColor(if (live) 0xFFEF4444.toInt() else Color.WHITE)
            val stateTxt = when (m.state) {
                "in" -> "● " + getString(R.string.sports_live) + (m.detail?.let { "  $it" } ?: "")
                "post" -> getString(R.string.sports_finished)
                else -> ""
            }
            val parts = listOfNotNull(
                ((if (com.mytv.player.data.Scores.isMine(m)) "⭐ " else "") + (if (com.mytv.player.data.Reminders.has(m.id)) "🔔 " else "") + m.league_name).takeIf { it.isNotBlank() },
                (m.channel_label ?: m.channel)?.takeIf { it.isNotBlank() }?.let { "📺 $it" },
                stateTxt.takeIf { it.isNotBlank() }
            )
            info.text = parts.joinToString("\n")
            info.setTextColor(if (live) 0xFFEF4444.toInt() else 0xB3FFFFFF.toInt())
            row.alpha = if (m.state == "post") 0.6f else 1f
            row.setOnClickListener { onMatchClick(m) }
        }
    }
}
