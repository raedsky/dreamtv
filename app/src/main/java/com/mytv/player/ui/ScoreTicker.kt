package com.mytv.player.ui

import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.mytv.player.R
import com.mytv.player.data.Scores
import com.mytv.player.ui.SportsActivity.Match
import kotlinx.coroutines.launch

/** شريط صغير فوق البث: نتائج المباريات الشغالة (يتبدّل كل 7 ثواني) + وميض عند الهدف */
class ScoreTicker(private val act: AppCompatActivity, private val tv: TextView) {
    private var idx = 0
    private var suppressed = false
    private var goalUntil = 0L
    /** يُستدعى مع كل هدف يظهر (المشغّل يقترح إعادته) */
    var onGoal: (() -> Unit)? = null
    private var running = false
    private companion object { var hintShown = false }
    private val rotate = object : Runnable {
        override fun run() {
            render()
            tv.postDelayed(this, 7000)
        }
    }

    fun start() {
        running = true
        Scores.goalListener = { m, text -> flash(m, text) }
        act.lifecycleScope.launch { Scores.fetch(); render() }
        tv.removeCallbacks(rotate)
        tv.post(rotate)
    }

    fun stop() {
        running = false
        Scores.goalListener = null
        tv.removeCallbacks(rotate)
        tv.isVisible = false
    }

    /** نخفيه وقت ظهور أدوات التحكم أو قائمة القنوات */
    fun setSuppressed(b: Boolean) {
        suppressed = b
        render()
    }

    private fun line(m: Match): String {
        val star = if (Scores.isMine(m)) "⭐ " else ""
        val min = m.detail?.takeIf { it.isNotBlank() }?.let { "  ·  $it" } ?: ""
        return "🔴 $star${m.home} ${m.home_score.orEmpty()} - ${m.away_score.orEmpty()} ${m.away}$min"
    }

    private fun render() {
        if (!running) return
        if (System.currentTimeMillis() < goalUntil) return   // الهدف ظاهر
        tv.setTextColor(0xFFFFFFFF.toInt())
        val live = Scores.live()
        if (!Scores.ticker || suppressed || live.isEmpty()) { tv.isVisible = false; return }
        // أول مرة في كل جلسة: نوضح كيف يخفيه
        tv.text = line(live[idx++ % live.size]) + if (!hintShown) { hintShown = true; "   ·   " + act.getString(R.string.ticker_hint) } else ""
        tv.isVisible = true
    }

    private fun flash(m: Match, text: String) {
        if (!running) return
        val mine = Scores.isMine(m)
        // الشريط مقفل: ما نعرض إلا أهداف فرقي (إذا التنبيه شغّال)
        if (!Scores.ticker && !Scores.goalsOnly && !(mine && Scores.goalAlerts)) return
        goalUntil = System.currentTimeMillis() + 12_000
        onGoal?.invoke()
        tv.text = (if (mine) "⭐ " else "") + text
        tv.setTextColor(0xFFFFD54F.toInt())
        tv.isVisible = true
        tv.animate().cancel()
        tv.scaleX = 1.25f; tv.scaleY = 1.25f
        tv.animate().scaleX(1f).scaleY(1f).setDuration(400).start()
        tv.postDelayed({ goalUntil = 0; render() }, 12_100)
    }
}
