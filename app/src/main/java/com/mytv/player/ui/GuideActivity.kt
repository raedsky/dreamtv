package com.mytv.player.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.mytv.player.App
import com.mytv.player.R
import com.mytv.player.data.ContentType
import com.mytv.player.data.EpgEntry
import com.mytv.player.data.Reminders
import com.mytv.player.data.StreamItem
import com.mytv.player.data.Themes
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** دليل البرامج الكامل: القنوات عمودياً والوقت أفقياً (6 ساعات قادمة) */
class GuideActivity : BaseActivity() {

    companion object {
        private var pending: Pair<List<PlayQueue.Entry>, Int>? = null
        fun open(ctx: Context, entries: List<PlayQueue.Entry>, index: Int) {
            pending = entries to index
            ctx.startActivity(Intent(ctx, GuideActivity::class.java))
        }
        private const val HOURS = 6
        private const val MAX_CHANNELS = 80
    }

    private lateinit var entries: List<PlayQueue.Entry>
    private var startIndex = 0
    private val dp get() = resources.displayMetrics.density
    private fun px(v: Float) = (v * dp).toInt()
    /** عرض الدقيقة بالبكسل */
    private val ppm get() = 6f * dp
    private val rowH get() = px(58f)
    private var tStart = 0L
    private var tEnd = 0L
    private lateinit var names: LinearLayout
    private lateinit var rows: LinearLayout
    private val tf by lazy {
        SimpleDateFormat(if (android.text.format.DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", Locale.getDefault())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = pending ?: run { finish(); return }
        // نعرض القنوات حول القناة الحالية فقط (حتى ما يثقل)
        val from = (p.second - MAX_CHANNELS / 2).coerceAtLeast(0)
        entries = p.first.subList(from, (from + MAX_CHANNELS).coerceAtMost(p.first.size))
        startIndex = p.second - from

        val now = System.currentTimeMillis() / 1000
        tStart = now - now % 1800 - 1800
        tEnd = tStart + HOURS * 3600L + 1800

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemeUi.bg()
            setPadding(px(24f), px(16f), px(24f), px(10f))
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(backButton())
            addView(TextView(this@GuideActivity).apply {
                text = "📅  " + getString(R.string.tv_guide)
                setTextColor(Color.WHITE); textSize = 24f; setTypeface(typeface, Typeface.BOLD)
            })
        })
        root.addView(TextView(this).apply {
            text = SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(Date())
            setTextColor(0xB3FFFFFF.toInt()); textSize = 13f
            setPadding(0, 0, 0, px(10f))
        })

        names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_LTR }
        val body = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_LTR }
        body.addView(names, LinearLayout.LayoutParams(px(190f), ViewGroup.LayoutParams.WRAP_CONTENT))
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(rows) }
        body.addView(hs, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val vs = ScrollView(this).apply { isVerticalScrollBarEnabled = false; addView(body) }
        root.addView(vs, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        // سطر الوقت
        names.addView(View(this), LinearLayout.LayoutParams(px(190f), px(30f)))
        val ruler = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        var t = tStart
        while (t < tEnd) {
            ruler.addView(TextView(this).apply {
                text = tf.format(Date(t * 1000)); setTextColor(0xB3FFFFFF.toInt()); textSize = 12f
                gravity = Gravity.CENTER_VERTICAL; setPadding(px(6f), 0, 0, 0)
            }, LinearLayout.LayoutParams((30 * ppm).toInt(), px(30f)))
            t += 1800
        }
        rows.addView(ruler)

        // صفوف القنوات (فارغة لين يوصل الدليل)
        val rowViews = ArrayList<LinearLayout>()
        entries.forEachIndexed { i, e ->
            names.addView(nameCell(e, i), LinearLayout.LayoutParams(px(190f), rowH).apply { bottomMargin = px(4f) })
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(block(null, e, i), LinearLayout.LayoutParams(((tEnd - tStart) / 60f * ppm).toInt(), rowH))
            rows.addView(r, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, rowH).apply { bottomMargin = px(4f) })
            rowViews += r
        }
        vs.post { vs.scrollTo(0, (startIndex * (rowH + px(4f))).coerceAtLeast(0)) }

        val sem = Semaphore(6)
        // نبدأ بالقنوات القريبة من الحالية
        val order = entries.indices.sortedBy { Math.abs(it - startIndex) }
        for (i in order) lifecycleScope.launch {
            val e = entries[i]
            val id = e.key?.takeIf { it.startsWith("L:") }?.removePrefix("L:") ?: ""
            val list = sem.withPermit {
                App.instance.repo.epgLong(StreamItem("L:$id", id, e.title, null, "", ContentType.LIVE, e.url))
            }
            fill(rowViews[i], e, i, list)
            if (i == startIndex) rowViews[i].getChildAt(0)?.requestFocus()
        }
    }

    private fun nameCell(e: PlayQueue.Entry, i: Int) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(8f), 0, px(8f), 0)
        background = GradientDrawable().apply { cornerRadius = 8 * dp; setColor(if (i == startIndex) 0x33FFFFFF else 0x14FFFFFF) }
        val iv = ImageView(context)
        addView(iv, LinearLayout.LayoutParams(px(34f), px(34f)))
        Images.load(iv, e.icon)
        addView(TextView(context).apply {
            text = e.title; setTextColor(Color.WHITE); textSize = 13f; maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            setPadding(px(8f), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun fill(row: LinearLayout, e: PlayQueue.Entry, i: Int, list: List<EpgEntry>) {
        row.removeAllViews()
        val items = list.filter { it.end > tStart && it.start < tEnd }.sortedBy { it.start }
        if (items.isEmpty()) {
            row.addView(block(null, e, i), LinearLayout.LayoutParams(((tEnd - tStart) / 60f * ppm).toInt(), rowH))
            return
        }
        var cur = tStart
        for (p in items) {
            val s = p.start.coerceAtLeast(tStart)
            if (s > cur) row.addView(View(this), LinearLayout.LayoutParams(((s - cur) / 60f * ppm).toInt(), rowH))
            val en = p.end.coerceAtMost(tEnd)
            val w = ((en - s) / 60f * ppm).toInt().coerceAtLeast(px(24f))
            row.addView(block(p, e, i), LinearLayout.LayoutParams(w, rowH).apply { marginEnd = px(2f) })
            cur = en
        }
    }

    private fun block(p: EpgEntry?, e: PlayQueue.Entry, i: Int): View {
        val now = System.currentTimeMillis() / 1000
        val isNow = p != null && p.start <= now && now < p.end
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true; isClickable = true
            setPadding(px(8f), px(4f), px(8f), px(4f))
            val normal = GradientDrawable().apply { cornerRadius = 6 * dp; setColor(if (isNow) 0x40FFFFFF else 0x1FFFFFFF) }
            val focused = GradientDrawable().apply { cornerRadius = 6 * dp; setColor(Themes.current.accent) }
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), focused)
                addState(intArrayOf(), normal)
            }
            addView(TextView(context).apply {
                text = p?.title ?: getString(R.string.no_epg)
                setTextColor(Color.WHITE); textSize = 13f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                if (isNow) setTypeface(typeface, Typeface.BOLD)
            })
            if (p != null) addView(TextView(context).apply {
                text = tf.format(Date(p.start * 1000)) + " - " + tf.format(Date(p.end * 1000))
                setTextColor(0xB3FFFFFF.toInt()); textSize = 11f; maxLines = 1
            })
            setOnClickListener { onProgram(p, e, i) }
        }
    }

    private fun onProgram(p: EpgEntry?, e: PlayQueue.Entry, i: Int) {
        val now = System.currentTimeMillis() / 1000
        val opts = ArrayList<String>(); val acts = ArrayList<() -> Unit>()
        opts += "📺  " + getString(R.string.watch_channel); acts += { play(i) }
        if (p != null && p.end <= now && e.archive > 0 && e.key != null) {
            opts += "⟲  " + getString(R.string.catchup_watch)
            acts += { Catchup.play(this, e, e.key!!.removePrefix("L:"), p) }
        }
        if (p != null && p.start > now) {
            val rid = "epg:${e.key}:${p.start}"
            val has = Reminders.has(rid)
            opts += if (has) "🔕  " + getString(R.string.reminder_cancel) else "🔔  " + getString(R.string.reminder_set)
            acts += {
                if (has) { Reminders.remove(this, rid); Toast.makeText(this, R.string.reminder_removed, Toast.LENGTH_SHORT).show() }
                else {
                    Notifier.askPermission(this)
                    Reminders.add(this, Reminders.R(rid, "${p.title} — ${e.title}", e.title, p.start))
                    Toast.makeText(this, R.string.reminder_added, Toast.LENGTH_LONG).show()
                }
            }
        }
        // التسجيل من الدليل: برنامج جاي ⇒ تسجيل مجدول، برنامج شغّال ⇒ سجّل لين نهايته
        if (p != null && p.end > now && com.mytv.player.data.Downloads.enabled) {
            val RS = com.mytv.player.data.RecSchedule
            val jid = "rec:${e.key ?: e.url.hashCode()}:${p.start}"
            val job = com.mytv.player.data.RecSchedule.Job(jid, "${p.title} — ${e.title}", e.title, e.url, e.icon, p.start, p.end)
            if (p.start > now) {
                val has = RS.has(jid)
                opts.add(1, if (has) "⏹  " + getString(R.string.rec_sched_cancel) else "⏺  " + getString(R.string.rec_sched))
                acts.add(1) {
                    if (has) { RS.remove(this, jid); Toast.makeText(this, R.string.rec_sched_removed, Toast.LENGTH_SHORT).show() }
                    else {
                        val c = RS.clash(p.start, p.end)
                        if (c != null) Toast.makeText(this, getString(R.string.rec_sched_clash, c.title), Toast.LENGTH_LONG).show()
                        else {
                            Notifier.askPermission(this)
                            RS.add(this, job)
                            Toast.makeText(this, getString(R.string.rec_sched_added, tf.format(Date(p.start * 1000))), Toast.LENGTH_LONG).show()
                        }
                    }
                }
            } else if (!com.mytv.player.data.Downloads.isRecording(this)) {
                opts.add(1, "⏺  " + getString(R.string.rec_until_end)); acts.add(1) {
                    RS.startNow(this, job)
                    Toast.makeText(this, R.string.rec_started, Toast.LENGTH_LONG).show()
                }
            }
        }
        val title = p?.title ?: e.title
        val msg = if (p != null) tf.format(Date(p.start * 1000)) + " - " + tf.format(Date(p.end * 1000)) +
            (p.desc?.takeIf { it.isNotBlank() }?.let { "\n\n$it" } ?: "") else null
        val b = AlertDialog.Builder(this).setTitle(title)
        if (msg != null) {
            // الوصف + الأزرار
            b.setMessage(msg)
            b.setPositiveButton(opts[0].substringAfter("  ")) { _, _ -> acts[0]() }
            if (opts.size == 2) b.setNeutralButton(opts[1].substringAfter("  ")) { _, _ -> acts[1]() }
            else if (opts.size > 2) b.setNeutralButton(R.string.more_options) { _, _ ->
                // تسجيل + تذكير + إعادة: قائمة بالباقي
                AlertDialog.Builder(this).setTitle(title)
                    .setItems(opts.drop(1).toTypedArray()) { _, w -> acts[w + 1]() }.show()
            }
            b.setNegativeButton(R.string.close, null)
        } else b.setItems(opts.toTypedArray()) { _, w -> acts[w]() }
        b.show()
    }

    private fun play(i: Int) {
        Playback.play(this, entries, i, live = true)
        finish()
    }
}
