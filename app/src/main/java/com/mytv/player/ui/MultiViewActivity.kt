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
            // الجهاز ما يتحمّل أكثر من حد معيّن: نوقف أقدم خانة (غير المحددة) قبل تشغيل الجديدة
            if (player == null) makeRoom(this)
            entry = i
            val e = entries[i]
            val p = player ?: Players.create(this@MultiViewActivity, live = true, multi = true).also { np ->
                player = np; view.player = np
                np.addListener(object : androidx.media3.common.Player.Listener {
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        if (player !== np) return
                        // مفكّك الجهاز ما عاد فيه مكان: نحفظ الحد ونوقف هذي الخانة بدل ما يعلّق الجهاز
                        val decoder = error.errorCode in 4001..4006
                        val others = cells.count { it.active && it !== this@Cell }
                        if (decoder && others >= 1) {
                            App.instance.prefs.multiMax = others.coerceIn(1, 3)
                            park(getString(R.string.multiview_limit, others))
                        } else park(getString(R.string.multiview_parked))
                    }
                })
            }
            setAudio(p, frame.hasFocus())
            // 4 شاشات: نحدد أقصى دقة صغيرة (قنوات HLS بأكثر من جودة تختار الأخف)
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon().apply {
                // الأجهزة الضعيفة (شاومي): دقة أخف حتى مع شاشتين
                when {
                    layoutCount == 4 && App.lowEnd -> setMaxVideoSize(854, 480)
                    layoutCount == 4 || App.lowEnd -> setMaxVideoSize(1280, 720)
                    else -> clearVideoSizeConstraints()
                }
            }.build()
            p.setMediaItem(Players.mediaItem(e.url)); p.prepare(); p.playWhenReady = true
            // 4 شاشات: إذا للقناة نسخة SD نشغّلها بدل HD (فك ترميز أخف = الخانات اللي تحت ما تبطّئ)
            if (layoutCount == 4 || App.lowEnd) {
                val forEntry = i
                lifecycleScope.launch {
                    val sd = com.mytv.player.data.Backup.lighter(e) ?: return@launch
                    if (entry != forEntry || player !== p || (layoutCount != 4 && !App.lowEnd)) return@launch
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

    private fun makeRoom(target: Cell) {
        val running = cells.filter { it.active && it !== target }
        if (running.size < maxActive) return
        val victim = running.filter { !it.frame.hasFocus() }.minByOrNull { it.startedAt } ?: return
        victim.park(getString(R.string.multiview_parked))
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
            val stuck = cells.firstOrNull { it.active && it.stillFor >= 3 && !it.frame.hasFocus() }
            val moving = cells.count { it.active && it.stillFor == 0 }
            if (stuck != null && moving >= 1) {
                // نحفظ حد الجهاز عشان المرات الجاية نوقف القديمة بدل ما تتجمد
                App.instance.prefs.multiMax = moving.coerceIn(1, 3)
                stuck.park(getString(R.string.multiview_limit, moving))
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
        cells[0].play(start)
        // الخانة الثانية بعد ما تثبت الأولى (تشغيل الاثنين مع بعض يضغط الجهاز الضعيف)
        if (entries.size > 1) grid.postDelayed({ if (!isFinishing && cells[1].entry < 0 && layoutCount >= 2) cells[1].play((start + 1) % entries.size) }, if (App.lowEnd) 1500L else 0L)
        cells[0].frame.post { cells[0].frame.requestFocus() }
        grid.postDelayed(watchdog, 6000)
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
                if (layoutCount == 4) App.instance.prefs.multiMax = 0   // نعيد تجربة حد الجهاز
                build(); cells[0].frame.requestFocus()
                // نعيد تشغيل الخانات بالجودة المناسبة للتقسيم الجديد (SD مع 4، الأصلية مع 2)
                for (x in cells.take(layoutCount)) if (x.active && x.entry >= 0) x.play(x.entry)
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
