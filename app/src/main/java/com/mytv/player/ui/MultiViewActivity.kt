package com.mytv.player.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.mytv.player.App
import com.mytv.player.R
import com.mytv.player.data.Themes

/**
 * الشاشة المتعددة: حتى 4 قنوات مع بعض.
 * الصوت يتبع الخانة المحددة، OK = تغيير القناة، ضغطة طويلة أو زر القائمة = ملء الشاشة.
 */
@OptIn(UnstableApi::class)
class MultiViewActivity : BaseActivity() {

    companion object {
        private var pending: Pair<List<PlayQueue.Entry>, Int>? = null
        fun open(ctx: Context, entries: List<PlayQueue.Entry>, index: Int) {
            pending = entries to index
            ctx.startActivity(Intent(ctx, MultiViewActivity::class.java))
        }
    }

    private lateinit var entries: List<PlayQueue.Entry>
    private val cells = ArrayList<Cell>()
    private var layoutCount = 4
    private lateinit var grid: LinearLayout

    private inner class Cell(val index: Int) {
        val frame = FrameLayout(this@MultiViewActivity)
        val view = (layoutInflater.inflate(R.layout.mv_player, null) as PlayerView).apply {
            useController = false
            resizeMode = if (App.instance.prefs.multiFill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            setShutterBackgroundColor(Color.BLACK)
        }
        val label = TextView(this@MultiViewActivity).apply {
            setTextColor(Color.WHITE); textSize = 13f
            setBackgroundColor(0x99000000.toInt()); setPadding(16, 6, 16, 6)
        }
        val hint = TextView(this@MultiViewActivity).apply {
            setTextColor(0xB3FFFFFF.toInt()); textSize = 16f; gravity = Gravity.CENTER
            text = "＋  " + getString(R.string.multiview_pick)
        }
        var player: ExoPlayer? = null
        var entry: Int = -1
        var lastFrames = -1
        var stillFor = 0          // كم فحص متتالي والصورة واقفة
        var startedAt = 0L        // آخر مرة اشتغلت فيها الخانة (للأقدم)
        var retries = 0           // محاولات إعادة التشغيل التلقائية
        var sw = false            // مفكّك الجهاز ما كفّى: هذي الخانة بالمفكّك البرمجي (بدقة صغيرة)
        val note = TextView(this@MultiViewActivity).apply {
            setTextColor(Color.WHITE); textSize = 14f; gravity = Gravity.CENTER
            setBackgroundColor(0xCC000000.toInt()); setPadding(24, 24, 24, 24); visibility = View.GONE
        }

        init {
            frame.isFocusable = true; frame.isClickable = true; frame.isLongClickable = true
            // اللمس (تابلت/جوال): أول لمسة تحدد الخانة (والصوت ينتقل لها)، ولمسة ثانية على نفس الخانة تفتح قائمة القنوات
            frame.isFocusableInTouchMode = true
            frame.setBackgroundColor(Color.BLACK)
            frame.clipChildren = true; frame.clipToPadding = true
            frame.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            frame.addView(hint, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            frame.addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
            frame.addView(note, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            frame.foreground = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    setStroke((4 * resources.displayMetrics.density).toInt(), Themes.current.accent); setColor(Color.TRANSPARENT)
                })
                addState(intArrayOf(), GradientDrawable().apply { setStroke(1, 0x33FFFFFF); setColor(Color.TRANSPARENT) })
            }
            frame.setOnFocusChangeListener { _, has -> if (has) focusAudio(this) }
            frame.setOnClickListener { if (!active && entry >= 0 && note.visibility == View.VISIBLE) play(entry) else pick(this) }
            frame.setOnLongClickListener { fullscreen(this); true }
            label.visibility = View.GONE
        }

        fun play(i: Int) {
            if (entry != i) { retries = 0; sw = false }
            entry = i
            val e = entries[i]
            val p = player ?: Players.create(this@MultiViewActivity, live = true, multi = true, preferSw = sw).also { np ->
                player = np; view.player = np
                np.addListener(object : androidx.media3.common.Player.Listener {
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        if (player !== np) return
                        // كل الخانات لازم تشتغل: نعيد المحاولة تلقائياً (ولو مفكّك الجهاز خلص، نكمل بالبرمجي بدقة صغيرة)
                        if (error.errorCode in 4001..4006) sw = true
                        val again = entry
                        release()
                        if (again < 0 || retries >= 5) return
                        retries++
                        grid.postDelayed({ if (!isFinishing && entry == again && player == null) play(again) }, 1500L * retries)
                    }
                })
            }
            setAudio(p, frame.hasFocus())
            // 4 شاشات: نحدد أقصى دقة صغيرة (قنوات HLS بأكثر من جودة تختار الأخف)
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().apply {
                // الأجهزة الضعيفة (شاومي): دقة أخف حتى مع شاشتين
                when {
                    sw -> setMaxVideoSize(640, 360)
                    layoutCount == 4 && App.lowEnd -> setMaxVideoSize(854, 480)
                    layoutCount == 4 || App.lowEnd -> setMaxVideoSize(1280, 720)
                    else -> clearVideoSizeConstraints()
                }
            }.build()
            p.setMediaItem(Players.mediaItem(e.url)); p.prepare(); p.playWhenReady = true
            // 4 شاشات: إذا للقناة نسخة SD نشغّلها بدل HD (فك ترميز أخف = الخانات اللي تحت ما تبطّئ)
            if (layoutCount == 4 || App.lowEnd || sw) {
                val forEntry = i
                lifecycleScope.launch {
                    val sd = com.mytv.player.data.Backup.lighter(e) ?: return@launch
                    if (entry != forEntry || player !== p || (layoutCount != 4 && !App.lowEnd && !sw)) return@launch
                    p.setMediaItem(Players.mediaItem(sd)); p.prepare(); p.playWhenReady = true
                    label.text = e.title + "  · SD"
                }
            }
            label.text = e.title; label.visibility = View.VISIBLE; hint.visibility = View.GONE; note.visibility = View.GONE
            lastFrames = -1; stillFor = 0; startedAt = System.currentTimeMillis()
        }

        /** وقف الخانة لتوفير أداء الجهاز (تبقى القناة محفوظة، OK يرجعها) */
        fun park(msg: String) {
            player?.release(); player = null; view.player = null
            note.text = msg; note.visibility = View.VISIBLE
        }

        val active get() = player != null

        fun release() { player?.release(); player = null; view.player = null }
    }

    /** الصوت: نفك الصوت للخانة المحددة بس (الباقي بدون صوت = حمل أقل على الجهاز) */
    private fun setAudio(p: ExoPlayer, on: Boolean) {
        p.volume = if (on) 1f else 0f
        val disabled = p.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_AUDIO)
        if (disabled == !on) return
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, !on).build()
    }

    /** أقصى عدد قنوات شغالة مع بعض: من تجربة الجهاز، وإلا من قدرة مفكّك الفيديو */
    private val maxActive: Int get() = App.instance.prefs.multiMax.takeIf { it in 1..3 } ?: hwMax

    private val hwMax: Int by lazy {
        val hw = runCatching {
            android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals("video/avc", true) } }
                .filter { Build.VERSION.SDK_INT < 29 || it.isHardwareAccelerated }
                .maxOfOrNull { if (Build.VERSION.SDK_INT >= 23) it.getCapabilitiesForType("video/avc").maxSupportedInstances else 4 } ?: 4
        }.getOrDefault(4)
        // الأجهزة الضعيفة تعلن أرقام أكبر من قدرتها الفعلية
        hw.coerceIn(1, if (App.lowEnd) 2 else 4)
    }



    /** فحص كل 3 ثواني: خانة صورتها واقفة والجهاز شغّال قنوات ثانية ⇒ الجهاز وصل حده */
    private val watchdog = object : Runnable {
        override fun run() {
            for (c in cells) {
                val p = c.player ?: continue
                val frames = p.videoDecoderCounters?.renderedOutputBufferCount ?: continue
                if (p.isPlaying && frames == c.lastFrames) c.stillFor++ else c.stillFor = 0
                c.lastFrames = frames
            }
            // خانة صورتها واقفة 9 ثواني: نعيد تشغيلها (بدون ما نوقف أي خانة)
            for (c in cells) if (c.active && c.stillFor >= 3 && c.entry >= 0 && c.retries < 5) {
                c.retries++; c.stillFor = 0
                if (c.retries >= 2) c.sw = true
                val e = c.entry; c.release(); c.play(e)
            }
            grid.postDelayed(this, 3000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val p = pending ?: run { finish(); return }
        entries = p.first
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.BLACK) }
        setContentView(grid)
        for (i in 0 until 4) cells += Cell(i)
        build()
        // أول خانة = القناة الحالية، والباقي القنوات اللي بعدها
        val start = p.second.coerceIn(0, entries.size - 1)
        start0 = start
        fillAll()
        cells[0].frame.post { cells[0].frame.requestFocus() }
        grid.postDelayed(watchdog, 6000)
    }

    private var start0 = 0

    /** كل الخانات تشتغل: الفاضية تاخذ القنوات اللي بعد الحالية (وحدة ورا الثانية عشان ما ينضغط الجهاز) */
    private fun fillAll() {
        val used = cells.take(layoutCount).mapNotNull { c -> c.entry.takeIf { it >= 0 } }.toMutableSet()
        var next = start0
        var delay = 0L
        for (c in cells.take(layoutCount)) {
            if (c.active) continue
            val e = if (c.entry >= 0) c.entry else {
                if (entries.isEmpty()) return
                var n = next; var guard = 0
                while (n in used && guard++ < entries.size) n = (n + 1) % entries.size
                used += n; next = (n + 1) % entries.size; n
            }
            if (delay == 0L) c.play(e) else grid.postDelayed({ if (!isFinishing && !c.active) c.play(e) }, delay)
            delay += if (App.lowEnd) 1200L else 400L
        }
    }

    private fun build() {
        grid.removeAllViews()
        for (c in cells) (c.frame.parent as? ViewGroup)?.removeView(c.frame)
        val rowsCount = if (layoutCount <= 2) 1 else 2
        var k = 0
        for (r in 0 until rowsCount) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_LTR }
            for (c in 0 until 2) {
                val cell = cells[k++]
                row.addView(cell.frame, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { setMargins(2, 2, 2, 2) })
            }
            grid.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        for (i in layoutCount until 4) { cells[i].release(); cells[i].entry = -1 }
    }

    private fun focusAudio(c: Cell) {
        for (x in cells) x.player?.let { setAudio(it, x === c) }
    }

    private fun pick(c: Cell) {
        val names = entries.map { it.title }.toTypedArray()
        AlertDialog.Builder(this).setTitle(R.string.multiview_pick)
            .setSingleChoiceItems(names, c.entry) { d, w -> c.play(w); focusAudio(c); d.dismiss() }
            .setNeutralButton(if (layoutCount == 4) R.string.multiview_two else R.string.multiview_four) { _, _ ->
                layoutCount = if (layoutCount == 4) 2 else 4
                build(); cells[0].frame.requestFocus()
                // نعيد تشغيل الخانات بالجودة المناسبة للتقسيم الجديد (SD مع 4، الأصلية مع 2)، والفاضية تتعبّى
                for (x in cells.take(layoutCount)) if (x.active && x.entry >= 0) x.play(x.entry)
                fillAll()
            }
            .setNegativeButton(if (App.instance.prefs.multiFill) R.string.multiview_fit else R.string.multiview_fill) { _, _ ->
                App.instance.prefs.multiFill = !App.instance.prefs.multiFill
                val mode = if (App.instance.prefs.multiFill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                cells.forEach { it.view.resizeMode = mode }
            }
            .show()
    }

    private fun fullscreen(c: Cell) {
        val i = c.entry.takeIf { it >= 0 } ?: return
        Playback.play(this, entries, i, live = true)
        finish()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode in intArrayOf(KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_PROG_BLUE)) {
            cells.firstOrNull { it.frame.hasFocus() }?.let { fullscreen(it) }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onStop() {
        super.onStop()
        grid.removeCallbacks(watchdog)
        cells.forEach { it.release() }
        if (!isFinishing) finish()
    }
}
