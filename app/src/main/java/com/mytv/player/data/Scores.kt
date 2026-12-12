package com.mytv.player.data

import android.content.Context
import com.google.gson.Gson
import com.mytv.player.App
import com.mytv.player.PanelConfig
import com.mytv.player.R
import com.mytv.player.ui.SportsActivity.Match
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * نتائج المباريات المشتركة: شريط النتائج في المشغّل + تنبيه الأهداف + «فرقي».
 * تتحدّث كل دقيقة ما دام التطبيق ظاهر (مع نبضة اللوحة).
 */
object Scores {
    data class League(val code: String = "", val name: String = "")
    private data class Resp(val ok: Boolean = false, val matches: List<Match>? = null, val leagues: List<League>? = null)

    /** الدوريات المفعّلة في اللوحة بترتيبها (التحكم من اللوحة فقط) */
    @Volatile var leagues: List<League> = emptyList()
        private set

    @Volatile var matches: List<Match> = emptyList()
        private set
    @Volatile private var fetchedAt = 0L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** آخر نتيجة شفناها لكل مباراة (لاكتشاف الأهداف) */
    private val lastScore = HashMap<String, Pair<Int, Int>>()
    /** من يبي يعرف بالأهداف (شريط المشغّل) */
    var goalListener: ((Match, String) -> Unit)? = null

    private fun sp() = App.instance.getSharedPreferences("teams", Context.MODE_PRIVATE)

    // ---------------- فرقي ----------------

    fun myTeams(): Set<String> = sp().getStringSet("mine", emptySet()).orEmpty()

    fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")

    fun isMyTeam(name: String) = norm(name).let { n -> n.isNotEmpty() && myTeams().any { norm(it) == n } }

    fun isMine(m: Match) = isMyTeam(m.home) || isMyTeam(m.away) ||
        (m.home_en?.let { isMyTeam(it) } ?: false) || (m.away_en?.let { isMyTeam(it) } ?: false)

    fun toggleTeam(name: String): Boolean {
        val cur = myTeams().toMutableSet()
        val had = cur.removeAll { norm(it) == norm(name) }
        if (!had) cur += name
        sp().edit().putStringSet("mine", cur).apply()
        return !had
    }

    var goalAlerts: Boolean
        get() = sp().getBoolean("goal_alerts", true)
        set(v) = sp().edit().putBoolean("goal_alerts", v).apply()

    /** إشعار المباريات: 0 = إظهار الشريط دايماً، 1 = إخفاء، 2 = إشعار وقت الهدف فقط */
    var tickerMode: Int
        get() = sp().getInt("ticker_mode", if (sp().getBoolean("ticker", true)) 0 else 1)
        set(v) = sp().edit().putInt("ticker_mode", v).apply()

    /** شريط النتائج فوق البث (يتبدّل دايماً) */
    var ticker: Boolean
        get() = tickerMode == 0
        set(v) { tickerMode = if (v) 0 else 1 }

    val goalsOnly get() = tickerMode == 2

    fun modeLabel(ctx: Context) = ctx.getString(when (tickerMode) { 1 -> R.string.ticker_mode_hide; 2 -> R.string.ticker_mode_goals; else -> R.string.ticker_mode_show })

    /** نافذة اختيار: إظهار / إخفاء / إشعار وقت الهدف */
    fun chooseMode(act: android.app.Activity, done: () -> Unit) {
        val items = arrayOf(act.getString(R.string.ticker_mode_show), act.getString(R.string.ticker_mode_hide), act.getString(R.string.ticker_mode_goals))
        androidx.appcompat.app.AlertDialog.Builder(act).setTitle(R.string.ticker_setting)
            .setSingleChoiceItems(items, tickerMode) { d, w -> tickerMode = w; d.dismiss(); done() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    // ---------------- الجلب ----------------

    /** الموزع يختار دوريات تطبيقه/مشتركيه من لوحته: نرسل كود التطبيق ورمز الجهاز */
    fun apiUrl(): String {
        val enc = { v: String -> java.net.URLEncoder.encode(v, "UTF-8") }
        val mac = runCatching { Panel.deviceIds(App.instance).first }.getOrNull()
        return PanelConfig.API_URL.substringBeforeLast('/') + "/sports_api.php?lang=" + App.instance.lang() +
            (if (PanelConfig.RESELLER.isNotBlank()) "&r=" + enc(PanelConfig.RESELLER) else "") +
            (mac?.let { "&mac=" + enc(it) } ?: "")
    }

    suspend fun fetch(force: Boolean = false): List<Match>? = withContext(Dispatchers.IO) {
        if (!force && System.currentTimeMillis() - fetchedAt < 40_000 && matches.isNotEmpty()) return@withContext matches
        if (!PanelConfig.enabled) return@withContext null
        val resp = runCatching {
            App.http.newCall(Request.Builder().url(apiUrl() + "&t=" + System.currentTimeMillis() / 30000).build()).execute().use {
                if (!it.isSuccessful) null else Gson().fromJson(it.body?.string(), Resp::class.java)
            }
        }.getOrNull() ?: return@withContext null
        val r = resp.matches ?: return@withContext null
        resp.leagues?.let { leagues = it }
        matches = r
        fetchedAt = System.currentTimeMillis()
        detectGoals(r)
        r
    }

    /** المباريات الشغالة الحين (فرقي أولاً) */
    fun live(): List<Match> = matches.filter { it.state == "in" }.sortedByDescending { isMine(it) }

    /** كل دقيقة من نبضة التطبيق: ما نجلب إلا إذا فيه داعي (مباراة شغالة أو قريبة أو المشغّل يعرض الشريط) */
    fun tick() {
        val now = System.currentTimeMillis() / 1000
        val needed = goalListener != null ||
            (goalsOnly && matches.any { it.state == "in" || (it.state == "pre" && it.start - now < 15 * 60) }) ||
            (goalAlerts && myTeams().isNotEmpty() && (matches.isEmpty() || matches.any {
                isMine(it) && (it.state == "in" || (it.state == "pre" && it.start - now < 15 * 60))
            }))
        if (!needed) {
            // مرة كل 15 دقيقة نحدّث القائمة عشان نعرف إذا بدأت مباراة لفرقي
            if (System.currentTimeMillis() - fetchedAt < 15 * 60_000L) return
        }
        scope.launch { fetch() }
    }

    private fun detectGoals(list: List<Match>) {
        val ctx = App.instance
        val first = lastScore.isEmpty()
        for (m in list) {
            if (m.state == "pre") continue
            val h = m.home_score?.toIntOrNull() ?: continue
            val a = m.away_score?.toIntOrNull() ?: continue
            val prev = lastScore.put(m.id, h to a)
            if (first || prev == null) continue
            if (h <= prev.first && a <= prev.second) continue
            val scorer = if (h > prev.first) m.home else m.away
            val text = "${m.home} $h - $a ${m.away}"
            val mine = isMine(m)
            goalListener?.let { l ->
                android.os.Handler(android.os.Looper.getMainLooper()).post { l(m, "⚽ $scorer  ·  $text") }
            }
            // تنبيه كامل: لفرقي، أو لكل الأهداف لو المشترك اختار «إشعار وقت الهدف» (وإذا المشغّل ما عرضه في الشريط)
            if (((mine && goalAlerts) || goalsOnly) && goalListener == null) {
                val open = android.content.Intent(ctx, com.mytv.player.ui.SportsActivity::class.java)
                    .putExtra(com.mytv.player.ui.SportsActivity.EXTRA_CHANNEL, m.channel?.trim().orEmpty())
                com.mytv.player.ui.Notifier.show(ctx, "⚽ " + ctx.getString(R.string.goal_title, scorer), text,
                    if (m.channel.isNullOrBlank()) null else open, ctx.getString(R.string.watch_channel))
            }
        }
    }
}
