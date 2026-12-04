package com.mytv.player.ui

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mytv.player.App
import com.mytv.player.R
import com.mytv.player.data.ContentType
import com.mytv.player.data.StreamItem
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** قائمة القنوات الجانبية أثناء المشاهدة: رقم + شعار + اسم + البرنامج الحالي، بدون إيقاف البث */
class ChannelPanel(
    private val act: PlayerActivity,
    private val panel: View,
    private val list: RecyclerView,
    private val title: TextView,
    private val onPick: (Int) -> Unit
) {
    private companion object {
        /** البرنامج الحالي لكل قناة: العنوان + وقت نهايته (ثواني) */
        val nowCache = HashMap<String, Pair<String, Long>>()
    }

    private val loading = HashSet<String>()
    private val sem = Semaphore(4)
    private val dp = act.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()
    private val hide = Runnable { hide() }

    init {
        list.layoutManager = LinearLayoutManager(act)
        list.adapter = Adapter()
        list.itemAnimator = null
    }

    val isShown get() = panel.isVisible

    fun show() {
        val n = PlayQueue.entries.size
        title.text = act.getString(R.string.channels_list) + "  ($n)"
        list.adapter?.notifyDataSetChanged()
        panel.isVisible = true
        val idx = PlayQueue.index
        (list.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(idx, px(140))
        list.post { list.findViewHolderForAdapterPosition(idx)?.itemView?.requestFocus() }
        touch()
    }

    fun hide() {
        panel.removeCallbacks(hide)
        panel.isVisible = false
    }

    /** أي حركة في القائمة تأجّل الإخفاء التلقائي */
    fun touch() {
        panel.removeCallbacks(hide)
        panel.postDelayed(hide, 15_000)
    }

    private fun nowFor(e: PlayQueue.Entry, pos: Int): String? {
        val key = e.key ?: return null
        if (!key.startsWith("L:") && !key.startsWith("U:")) return null
        val now = System.currentTimeMillis() / 1000
        nowCache[key]?.let { (t, end) -> if (end > now) return t }
        if (loading.add(key)) {
            act.lifecycleScope.launch {
                val id = if (key.startsWith("L:")) key.removePrefix("L:") else ""
                val epg = sem.withPermit {
                    runCatching { App.instance.repo.epg(StreamItem(key, id, e.title, null, "", ContentType.LIVE, e.url)) }.getOrNull()
                }
                val t = System.currentTimeMillis() / 1000
                val cur = epg?.firstOrNull { it.start <= t && it.end > t }
                // ما فيه دليل: نخزّن فراغ لمدة 15 دقيقة عشان ما نعيد الطلب
                nowCache[key] = (cur?.title ?: "") to (cur?.end ?: (t + 900))
                loading.remove(key)
                if (panel.isVisible && PlayQueue.entries.getOrNull(pos)?.key == key) list.adapter?.notifyItemChanged(pos)
            }
        }
        return null
    }

    private inner class Adapter : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = PlayQueue.entries.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = VH(parent)
        override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(position)
    }

    private inner class VH(parent: ViewGroup) : RecyclerView.ViewHolder(LinearLayout(parent.context)) {
        private val row = itemView as LinearLayout
        private val num = TextView(parent.context)
        private val logo = ImageView(parent.context)
        private val name = TextView(parent.context)
        private val now = TextView(parent.context)

        init {
            row.apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true; isClickable = true
                setBackgroundResource(R.drawable.bg_channel_row)
                setPadding(px(10), px(8), px(10), px(8))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(4) }
                setOnFocusChangeListener { _, has -> if (has) touch() }
            }
            num.apply { setTextColor(0xB3FFFFFF.toInt()); textSize = 14f; gravity = Gravity.CENTER; minWidth = px(38) }
            logo.scaleType = ImageView.ScaleType.FIT_CENTER
            name.apply { setTextColor(Color.WHITE); textSize = 16f; setTypeface(typeface, Typeface.BOLD); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            now.apply { setTextColor(0xFFFFC94D.toInt()); textSize = 13f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
            val col = LinearLayout(parent.context).apply { orientation = LinearLayout.VERTICAL }
            col.addView(name); col.addView(now)
            row.addView(num)
            row.addView(logo, LinearLayout.LayoutParams(px(46), px(46)).apply { marginStart = px(6); marginEnd = px(10) })
            row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        fun bind(pos: Int) {
            val e = PlayQueue.entries[pos]
            num.text = (pos + 1).toString()
            name.text = e.title
            Images.load(logo, e.icon)
            val t = nowFor(e, pos)
            now.text = t.orEmpty()
            now.isVisible = !t.isNullOrBlank()
            row.isSelected = pos == PlayQueue.index
            row.setOnClickListener { onPick(pos) }
        }
    }
}
