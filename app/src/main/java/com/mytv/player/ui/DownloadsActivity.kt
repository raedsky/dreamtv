package com.mytv.player.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mytv.player.R
import com.mytv.player.data.Downloads
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** واجهة التنزيل المشتركة (تأكيد + فحص المساحة) */
object DownloadUi {
    fun download(act: Activity, key: String, title: String, url: String?, poster: String?, kind: String, seriesKey: String? = null) {
        if (!Downloads.enabled) { Toast.makeText(act, R.string.dl_disabled, Toast.LENGTH_LONG).show(); return }
        if (url == null || !Downloads.canDownload(url)) { Toast.makeText(act, R.string.dl_unsupported, Toast.LENGTH_LONG).show(); return }
        // فيه فلاش أو هارد خارجي؟ نسأل وين ينزل (والاختيار ينحفظ للمرات الجاية)
        if (Downloads.volumes(act).size > 1) { chooseLocation(act) { go(act, key, title, url, poster, kind, seriesKey) }; return }
        go(act, key, title, url, poster, kind, seriesKey)
    }

    /** نافذة اختيار مكان التنزيل: ذاكرة الجهاز / فلاش / هارد */
    fun chooseLocation(act: Activity, then: (() -> Unit)? = null) {
        val vols = Downloads.volumes(act)
        val cur = Downloads.current(act)
        val names = (vols.map {
            (if (it.tree != null) "" else if (it.removable) "💾  " else "📱  ") + it.label +
                (if (it.free > 0) "   (" + act.getString(R.string.dl_free, Downloads.formatSize(it.free)) + ")" else "")
        } + ("➕  " + act.getString(R.string.dl_pick_folder))).toTypedArray()
        AlertDialog.Builder(act).setTitle(R.string.dl_where)
            .setSingleChoiceItems(names, vols.indexOfFirst { it.id == cur.id }.coerceAtLeast(0)) { d, w ->
                d.dismiss()
                if (w == vols.size) TreePickActivity.open(act, then)
                else { Downloads.choose(act, vols[w]); then?.invoke() }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun go(act: Activity, key: String, title: String, url: String, poster: String?, kind: String, seriesKey: String?) {
        val free = Downloads.freeSpace(act)
        if (free in 1 until 300L * 1024 * 1024) {
            Toast.makeText(act, act.getString(R.string.dl_no_space, Downloads.formatSize(free)), Toast.LENGTH_LONG).show(); return
        }
        val ok = Downloads.start(act, key, title, url, poster, kind, seriesKey)
        Toast.makeText(act, if (ok) act.getString(R.string.dl_started, if (free > 0) Downloads.formatSize(free) else Downloads.current(act).label) else act.getString(R.string.dl_failed), Toast.LENGTH_LONG).show()
    }
}

/** قسم «التنزيلات»: كل اللي نزل، ويشتغل بدون إنترنت */
class DownloadsActivity : BaseActivity() {

    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var hint: TextView
    private lateinit var locBtn: TextView

    private fun showHint() {
        val v = Downloads.current(this)
        hint.text = getString(R.string.dl_hint, if (v.free > 0) Downloads.formatSize(v.free) else v.label)
        locBtn.text = "📂  " + getString(R.string.dl_location, v.label)
        locBtn.visibility = android.view.View.VISIBLE
    }
    private var items: List<Downloads.Item> = emptyList()
    private val dp get() = resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemeUi.bg()
            setPadding(px(28), px(18), px(28), px(12))
        }
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(backButton())
            addView(TextView(this@DownloadsActivity).apply {
                text = "⬇  " + getString(R.string.downloads)
                setTextColor(Color.WHITE); textSize = 26f; setTypeface(typeface, Typeface.BOLD)
            })
        })
        hint = TextView(this).apply {
            setTextColor(0xB3FFFFFF.toInt()); textSize = 13f
            setPadding(0, px(4), 0, px(6))
        }
        root.addView(hint)
        // زر تغيير مكان التنزيل (يظهر لما يكون فيه فلاش/هارد موصول)
        locBtn = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 14f; setPadding(px(14), px(8), px(14), px(8))
            background = ThemeUi.row(context)
            isFocusable = true; isClickable = true
            setOnClickListener { DownloadUi.chooseLocation(this@DownloadsActivity) { showHint() } }
        }
        root.addView(locBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(10) })
        showHint()
        empty = TextView(this).apply {
            text = getString(R.string.dl_empty); setTextColor(0xB3FFFFFF.toInt()); textSize = 16f
            gravity = Gravity.CENTER; setPadding(0, px(40), 0, 0)
        }
        root.addView(empty)
        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@DownloadsActivity)
            itemAnimator = null
            adapter = Adapter().apply { setHasStableIds(true) }
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        lifecycleScope.launch {
            while (isActive) { refresh(); delay(2000) }
        }
    }

    private fun refresh() {
        val firstLoad = items.isEmpty()
        val old = items
        items = Downloads.list(this)
        empty.visibility = if (items.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        if (!firstLoad && old.map { it.key } == items.map { it.key }) {
            // نفس القائمة: نحدّث النسبة في الصفوف الظاهرة بدون ما نعيد بناءها (عشان التركيز ما يضيع مع الريموت)
            for (i in 0 until list.childCount) {
                val h = list.getChildViewHolder(list.getChildAt(i)) as? VH ?: continue
                val pos = h.bindingAdapterPosition
                if (pos in items.indices) h.bind(items[pos])
            }
            return
        }
        // القائمة تغيّرت (تنزيل جديد/حذف): نعيد البناء ونرجّع التركيز لنفس العنصر
        val focusedKey = list.focusedChild?.let { list.getChildAdapterPosition(it) }?.let { old.getOrNull(it)?.key }
        list.adapter?.notifyDataSetChanged()
        if (items.isEmpty()) return
        list.post {
            val idx = items.indexOfFirst { it.key == focusedKey }
            when {
                idx >= 0 -> { list.scrollToPosition(idx); list.post { list.findViewHolderForAdapterPosition(idx)?.itemView?.requestFocus() } }
                firstLoad || focusedKey != null -> list.getChildAt(0)?.requestFocus()
            }
        }
    }

    private fun open(it: Downloads.Item) {
        val url = Downloads.localUrl(this, it.key)
        if (url == null) { Toast.makeText(this, R.string.dl_not_ready, Toast.LENGTH_SHORT).show(); return }
        Playback.play(this, listOf(PlayQueue.Entry(it.title, url, key = it.key, seriesKey = it.seriesKey, subQuery = it.title)), 0, live = false)
    }

    private fun menu(it: Downloads.Item) {
        if (it.key == Downloads.recKey && Downloads.isRecording(this)) {
            AlertDialog.Builder(this).setTitle(it.title)
                .setItems(arrayOf("⏹  " + getString(R.string.rec_stop))) { _, _ ->
                    Downloads.stopRecording()
                    Toast.makeText(this, R.string.rec_stopped, Toast.LENGTH_LONG).show()
                }.show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(it.title)
            .setItems(arrayOf("▶  " + getString(R.string.play), "🗑  " + getString(R.string.dl_delete))) { _, w ->
                if (w == 0) open(it) else {
                    Downloads.remove(this, it); refresh()
                    Toast.makeText(this, R.string.dl_deleted, Toast.LENGTH_SHORT).show()
                }
            }.show()
    }

    private inner class Adapter : RecyclerView.Adapter<VH>() {
        override fun getItemCount() = items.size
        override fun getItemId(position: Int) = items[position].key.hashCode().toLong()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = VH(parent)
        override fun onBindViewHolder(h: VH, position: Int) = h.bind(items[position])
    }

    private inner class VH(parent: ViewGroup) : RecyclerView.ViewHolder(LinearLayout(parent.context)) {
        private val row = itemView as LinearLayout
        private val img = ImageView(parent.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val title = TextView(parent.context)
        private val sub = TextView(parent.context)
        private val bar = android.widget.ProgressBar(parent.context, null, android.R.attr.progressBarStyleHorizontal)

        init {
            row.apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                isFocusable = true; isClickable = true
                background = ThemeUi.row(context)
                setPadding(px(12), px(10), px(12), px(10))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(6) }
            }
            row.addView(img, LinearLayout.LayoutParams(px(54), px(78)))
            val col = LinearLayout(parent.context).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14), 0, px(8), 0) }
            title.apply { setTextColor(Color.WHITE); textSize = 17f; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setTypeface(typeface, Typeface.BOLD) }
            sub.apply { setTextColor(0xB3FFFFFF.toInt()); textSize = 13f }
            bar.apply { max = 100; progressDrawable = ThemeUi.progressBar(context) }
            col.addView(title)
            col.addView(sub)
            col.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(6)).apply { topMargin = px(6) })
            row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }

        fun bind(it: Downloads.Item) {
            title.text = it.title
            Images.load(img, it.poster)
            val st = Downloads.status(this@DownloadsActivity, it)
            when {
                st == null -> { sub.text = getString(R.string.dl_failed_short); bar.visibility = android.view.View.GONE }
                st.finished -> { sub.text = "✔ " + getString(R.string.dl_done) + "  •  " + Downloads.formatSize(st.total); bar.visibility = android.view.View.GONE }
                st.failed -> { sub.text = "✖ " + getString(R.string.dl_failed_short); bar.visibility = android.view.View.GONE }
                it.kind == "rec" -> {
                    bar.visibility = android.view.View.GONE
                    sub.text = "⏺ " + getString(R.string.rec_running) + "  •  " + Downloads.formatSize(st.done)
                }
                else -> {
                    bar.visibility = android.view.View.VISIBLE
                    bar.progress = st.percent
                    sub.text = getString(R.string.dl_progress, st.percent) +
                        (if (st.total > 0) "  •  ${Downloads.formatSize(st.done)} / ${Downloads.formatSize(st.total)}" else "")
                }
            }
            row.setOnClickListener { _ -> if (st?.finished == true) open(it) else menu(it) }
            row.setOnLongClickListener { _ -> menu(it); true }
        }
    }
}
