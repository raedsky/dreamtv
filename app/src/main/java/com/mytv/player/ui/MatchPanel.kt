package com.mytv.player.ui

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.mytv.player.App
import com.mytv.player.R
import com.mytv.player.data.Scores
import com.mytv.player.data.Themes
import com.mytv.player.ui.SportsActivity.Match
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * «وضع المباراة»: الفيديو يصغر لليسار، وعلى اليمين لوحة فيها النتيجة والأحداث والإحصائيات
 * والتشكيلة وترتيب الدوري — من نفس مصدر النتائج (ESPN)، تتحدّث كل 45 ثانية.
 */
class MatchPanel(private val act: PlayerActivity, private val root: FrameLayout, private val video: View) {

    companion object {
        /** مباراة اختارها المشترك من صفحة الرياضة قبل فتح القناة */
        @Volatile var pending: Match? = null

        /** المباراة اللي تنعرض على هالقناة (من ربط القنوات في اللوحة) */
        fun forChannel(title: String): Match? {
            val n = Scores.norm(title)
            if (n.isEmpty()) return null
            val now = System.currentTimeMillis() / 1000
            return Scores.matches.filter { m ->
                val c = Scores.norm(m.channel.orEmpty())
                c.isNotEmpty() && (n == c || n.endsWith(c) || n.contains(c)) &&
                    (m.state == "in" || (m.state == "pre" && m.start - now < 30 * 60) || (m.state == "post" && now - m.start < 3 * 3600))
            }.sortedBy { if (it.state == "in") 0 else if (it.state == "pre") 1 else 2 }.firstOrNull()
        }
    }

    private val d = act.resources.displayMetrics.density
    private fun px(v: Int) = (v * d).toInt()
    private var panel: LinearLayout? = null
    private lateinit var body: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var closeBtn: TextView
    private lateinit var scoreLine: TextView
    private lateinit var sub: TextView
    private val tabs = ArrayList<TextView>()
    private var tab = 0
    private var match: Match? = null
    private var data: JsonObject? = null
    private var job: Job? = null

    val isShown get() = panel != null

    fun show(m: Match) {
        match = m
        if (panel == null) build()
        scoreLine.text = "${m.home}  ${m.home_score ?: "-"} : ${m.away_score ?: "-"}  ${m.away}"
        sub.text = (m.league_name.ifBlank { m.league }) + (m.detail?.let { "  •  $it" } ?: "")
        render()
        job?.cancel()
        job = act.lifecycleScope.launch {
            while (isActive) {
                load(m)?.let { data = it; render() }
                delay(45_000)
            }
        }
        panel?.post { tabs.getOrNull(tab)?.requestFocus() }
    }

    fun hide() {
        job?.cancel(); job = null
        panel?.let { root.removeView(it) }
        panel = null
        video.layoutParams = (video.layoutParams as FrameLayout.LayoutParams).apply { width = ViewGroup.LayoutParams.MATCH_PARENT; marginEnd = 0 }
    }

    /** الأسهم بين التبويبات، والرجوع يقفل اللوحة */
    fun onKey(e: KeyEvent): Boolean {
        if (!isShown) return false
        if (e.keyCode == KeyEvent.KEYCODE_BACK || e.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (e.action == KeyEvent.ACTION_UP) hide()
            return true
        }
        val f = act.currentFocus
        // التحديد لازم يكون داخل اللوحة (مو على المشغّل)
        if (f == null || !isInside(f)) {
            if (e.action == KeyEvent.ACTION_DOWN) tabs.getOrNull(tab)?.requestFocus()
            return true
        }
        if (e.action != KeyEvent.ACTION_DOWN) return false
        val onTabs = f in tabs
        when (e.keyCode) {
            // فوق/تحت على التبويبات: تمرير المحتوى، وتحت بعد آخره ينزل لزر الإغلاق
            KeyEvent.KEYCODE_DPAD_DOWN -> if (onTabs) {
                if (scroll.canScrollVertically(1)) scroll.smoothScrollBy(0, px(160)) else closeBtn.requestFocus()
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (f === closeBtn) { tabs.getOrNull(tab)?.requestFocus(); return true }
                if (onTabs) { scroll.smoothScrollBy(0, -px(160)); return true }
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> if (onTabs) {
                // يمين/يسار بين التبويبات حسب ترتيبها على الشاشة
                val rtl = panel?.layoutDirection == View.LAYOUT_DIRECTION_RTL
                val next = (e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) != rtl
                val i = (tabs.indexOf(f) + (if (next) 1 else -1)).coerceIn(0, tabs.size - 1)
                tabs[i].requestFocus()
                return true
            }
        }
        return false
    }

    private fun isInside(v: View): Boolean {
        var p: android.view.ViewParent? = v.parent
        if (v === panel) return true
        while (p != null) { if (p === panel) return true; p = p.parent }
        return false
    }

    private fun build() {
        val w = (root.width.takeIf { it > 0 } ?: act.resources.displayMetrics.widthPixels)
        val pw = (w * 0.36f).toInt().coerceAtLeast(px(260))
        video.layoutParams = (video.layoutParams as FrameLayout.LayoutParams).apply {
            width = w - pw; gravity = Gravity.START or Gravity.CENTER_VERTICAL
        }
        val p = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xF20B0B16.toInt())
            setPadding(px(14), px(14), px(14), px(10))
            layoutDirection = View.LAYOUT_DIRECTION_LOCALE
            isClickable = true
        }
        scoreLine = TextView(act).apply {
            setTextColor(Color.WHITE); textSize = 20f; setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER
            maxLines = 2
        }
        sub = TextView(act).apply { setTextColor(Themes.current.accent); textSize = 13f; gravity = Gravity.CENTER; setPadding(0, px(4), 0, px(10)) }
        p.addView(scoreLine); p.addView(sub)
        val bar = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        tabs.clear()
        listOf(R.string.mp_events, R.string.mp_stats, R.string.mp_lineups, R.string.mp_table).forEachIndexed { i, r ->
            val t = TextView(act).apply {
                text = act.getString(r); textSize = 14f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
                setPadding(px(4), px(8), px(4), px(8)); isFocusable = true; isClickable = true
                setOnClickListener { tab = i; render() }
                setOnFocusChangeListener { v, f ->
                    if (f && tab != i) { tab = i; render() }
                    v.alpha = if (f || tab == i) 1f else 0.75f
                    v.scaleX = if (f) 1.06f else 1f; v.scaleY = v.scaleX
                }
            }
            tabs += t
            bar.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = px(4) })
        }
        p.addView(bar)
        body = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL; setPadding(0, px(10), 0, px(10)) }
        val sc = ScrollView(act).apply { isFocusable = false; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS; addView(body) }
        scroll = sc
        p.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val close = TextView(act).apply {
            text = act.getString(R.string.mp_close); textSize = 14f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
            setPadding(px(8), px(10), px(8), px(10)); isFocusable = true; isClickable = true
            background = pill(false); setOnClickListener { hide() }
            setOnFocusChangeListener { v, f -> v.background = pill(f) }
        }
        closeBtn = close
        p.addView(close)
        root.addView(p, FrameLayout.LayoutParams(pw, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END))
        panel = p
    }

    private fun pill(on: Boolean) = GradientDrawable().apply {
        cornerRadius = px(10).toFloat()
        setColor(if (on) Themes.current.accent else 0x22FFFFFF)
    }

    private fun render() {
        if (!isShown) return
        tabs.forEachIndexed { i, t -> t.background = pill(i == tab); t.setTypeface(null, if (i == tab) Typeface.BOLD else Typeface.NORMAL) }
        body.removeAllViews()
        val js = data
        // النتيجة من الملخّص (أحدث من قائمة المباريات)
        js?.obj("header")?.arr("competitions")?.firstObj()?.let { c ->
            val comps = c.arr("competitors")?.mapNotNull { it.asObj() }.orEmpty()
            val h = comps.firstOrNull { it.str("homeAway") == "home" }
            val a = comps.firstOrNull { it.str("homeAway") == "away" }
            val m = match
            if (h != null && a != null && m != null)
                scoreLine.text = "${m.home}  ${h.str("score") ?: "-"} : ${a.str("score") ?: "-"}  ${m.away}"
            c.obj("status")?.obj("type")?.str("shortDetail")?.let { sub.text = (match?.league_name ?: "") + "  •  " + it }
        }
        if (js == null) { line(act.getString(R.string.loading)); return }
        when (tab) {
            0 -> events(js)
            1 -> stats(js)
            2 -> lineups(js)
            else -> table(js)
        }
        if (body.childCount == 0) line(act.getString(R.string.mp_empty))
    }

    private fun events(js: JsonObject) {
        val ev = js.arr("keyEvents")?.mapNotNull { it.asObj() }.orEmpty()
        for (e in ev.reversed()) {
            val type = e.obj("type")?.str("type").orEmpty() + " " + e.obj("type")?.str("text").orEmpty()
            val icon = when {
                type.contains("goal", true) || e.bool("scoringPlay") -> "⚽"
                type.contains("red", true) -> "🟥"
                type.contains("yellow", true) -> "🟨"
                type.contains("substitution", true) -> "🔁"
                type.contains("halftime", true) || type.contains("half", true) -> "⏸"
                type.contains("kickoff", true) || type.contains("start", true) -> "▶"
                else -> continue
            }
            val clock = e.obj("clock")?.str("displayValue").orEmpty()
            val who = e.arr("participants")?.mapNotNull { it.asObj()?.obj("athlete")?.str("displayName") }?.joinToString(" ← ").orEmpty()
            val team = e.obj("team")?.str("displayName").orEmpty()
            line("$icon  $clock   " + (who.ifBlank { e.str("text").orEmpty() }) + (if (team.isNotBlank()) "  ($team)" else ""), 15f)
        }
    }

    private fun stats(js: JsonObject) {
        val teams = js.obj("boxscore")?.arr("teams")?.mapNotNull { it.asObj() }.orEmpty()
        if (teams.size < 2) return
        // ESPN يرتّب الفريقين: نخلي المضيف أول
        val home = teams.firstOrNull { it.str("homeAway") == "home" } ?: teams[0]
        val away = teams.firstOrNull { it !== home } ?: teams[1]
        val hs = home.arr("statistics")?.mapNotNull { it.asObj() }.orEmpty()
        val asMap = away.arr("statistics")?.mapNotNull { it.asObj() }.orEmpty().associateBy { it.str("name") }
        row(match?.home ?: "", "", match?.away ?: "", bold = true)
        for (s in hs) {
            val name = s.str("name") ?: continue
            val label = s.str("label") ?: name
            row(s.str("displayValue") ?: "-", label, asMap[name]?.str("displayValue") ?: "-")
        }
    }

    private fun lineups(js: JsonObject) {
        val rs = js.arr("rosters")?.mapNotNull { it.asObj() }.orEmpty()
        for (r in rs.sortedBy { if (it.str("homeAway") == "home") 0 else 1 }) {
            val name = r.obj("team")?.str("displayName").orEmpty()
            val f = r.str("formation")
            line(name + (if (!f.isNullOrBlank()) "  ($f)" else ""), 16f, bold = true, color = Themes.current.accent)
            val pl = r.arr("roster")?.mapNotNull { it.asObj() }.orEmpty()
            for (p in pl.filter { it.bool("starter") }) {
                val n = p.obj("athlete")?.str("displayName") ?: continue
                line("${p.str("jersey") ?: ""}  $n  " + (p.obj("position")?.str("abbreviation") ?: ""), 14f)
            }
            val bench = pl.filter { !it.bool("starter") }.mapNotNull { it.obj("athlete")?.str("displayName") }
            if (bench.isNotEmpty()) line(act.getString(R.string.mp_bench) + ": " + bench.joinToString("، "), 13f, color = 0xFFB8B8C8.toInt())
            line(" ", 8f)
        }
    }

    private fun table(js: JsonObject) {
        val groups = js.obj("standings")?.arr("groups")?.mapNotNull { it.asObj() }.orEmpty()
        val names = setOf(match?.home_en, match?.away_en, match?.home, match?.away).filterNotNull().map { Scores.norm(it) }
        for (g in groups) {
            val entries = g.obj("standings")?.arr("entries")?.mapNotNull { it.asObj() }.orEmpty()
            if (entries.isEmpty()) continue
            g.str("header")?.let { line(it, 14f, bold = true, color = Themes.current.accent) }
            row("#", act.getString(R.string.mp_team), act.getString(R.string.mp_pts) + "  " + act.getString(R.string.mp_played), bold = true)
            entries.forEachIndexed { i, e ->
                val team = e.get("team")?.let { t -> if (t.isJsonPrimitive) t.asString else t.asObj()?.str("displayName") }.orEmpty()
                val st = e.arr("stats")?.mapNotNull { it.asObj() }.orEmpty()
                fun stat(vararg k: String) = st.firstOrNull { s -> k.any { it.equals(s.str("name"), true) || it.equals(s.str("abbreviation"), true) } }?.str("displayValue")
                val mine = Scores.norm(team).let { n -> names.any { it.isNotEmpty() && (it == n || n.contains(it) || it.contains(n)) } }
                row(stat("rank") ?: "${i + 1}", team, (stat("points", "P", "PTS") ?: "-") + "  " + (stat("gamesPlayed", "GP") ?: ""), bold = mine)
            }
        }
    }

    private fun line(t: String, size: Float = 15f, bold: Boolean = false, color: Int = Color.WHITE) {
        body.addView(TextView(act).apply {
            text = t; textSize = size; setTextColor(color); setPadding(0, px(4), 0, px(4))
            if (bold) setTypeface(typeface, Typeface.BOLD)
        })
    }

    private fun row(a: String, mid: String, b: String, bold: Boolean = false) {
        val r = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, px(5), 0, px(5)) }
        fun cell(t: String, w: Float, g: Int) = TextView(act).apply {
            text = t; textSize = 14f; gravity = g; setTextColor(if (bold) Themes.current.accent else Color.WHITE); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }.also { r.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w)) }
        cell(a, 1f, Gravity.START); cell(mid, 2.2f, Gravity.CENTER); cell(b, 1.3f, Gravity.END)
        body.addView(r)
    }

    private suspend fun load(m: Match): JsonObject? = withContext(Dispatchers.IO) {
        val id = m.id.removePrefix("espn_")
        if (id.isBlank() || m.league.isBlank()) return@withContext null
        val url = "https://site.api.espn.com/apis/site/v2/sports/soccer/${m.league}/summary?event=$id&lang=" +
            (if (App.instance.lang() == "ar") "ar" else "en")
        runCatching {
            App.http.newCall(Request.Builder().url(url).build()).execute().use {
                if (!it.isSuccessful) null else JsonParser.parseString(it.body?.string().orEmpty()).asJsonObject
            }
        }.getOrNull()
    }

    // ---- مساعدات JSON ----
    private fun JsonObject.obj(k: String): JsonObject? = get(k)?.takeIf { it.isJsonObject }?.asJsonObject
    private fun JsonObject.arr(k: String): JsonArray? = get(k)?.takeIf { it.isJsonArray }?.asJsonArray
    private fun JsonObject.str(k: String): String? = get(k)?.takeIf { it.isJsonPrimitive }?.asString
    private fun JsonObject.bool(k: String): Boolean = get(k)?.takeIf { it.isJsonPrimitive }?.let { runCatching { it.asBoolean }.getOrDefault(false) } ?: false
    private fun JsonElement.asObj(): JsonObject? = takeIf { it.isJsonObject }?.asJsonObject
    private fun JsonArray.firstObj(): JsonObject? = firstOrNull()?.asObj()
}
