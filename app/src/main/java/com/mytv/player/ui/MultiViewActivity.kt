package com.mytv.player.ui

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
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
        val view = PlayerView(this@MultiViewActivity).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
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

        init {
            frame.isFocusable = true; frame.isClickable = true; frame.isLongClickable = true
            frame.setBackgroundColor(Color.BLACK)
            frame.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            frame.addView(hint, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            frame.addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))
            frame.foreground = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    setStroke((4 * resources.displayMetrics.density).toInt(), Themes.current.accent); setColor(Color.TRANSPARENT)
                })
                addState(intArrayOf(), GradientDrawable().apply { setStroke(1, 0x33FFFFFF); setColor(Color.TRANSPARENT) })
            }
            frame.setOnFocusChangeListener { _, has -> if (has) focusAudio(this) }
            frame.setOnClickListener { pick(this) }
            frame.setOnLongClickListener { fullscreen(this); true }
            label.visibility = View.GONE
        }

        fun play(i: Int) {
            entry = i
            val e = entries[i]
            val p = player ?: Players.create(this@MultiViewActivity).also { player = it; view.player = it }
            p.setMediaItem(Players.mediaItem(e.url)); p.prepare(); p.playWhenReady = true
            label.text = e.title; label.visibility = View.VISIBLE; hint.visibility = View.GONE
            p.volume = if (frame.hasFocus()) 1f else 0f
        }

        fun release() { player?.release(); player = null; view.player = null }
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
        if (entries.size > 1) cells[1].play((start + 1) % entries.size)
        cells[0].frame.post { cells[0].frame.requestFocus() }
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
        for (x in cells) x.player?.volume = if (x === c) 1f else 0f
    }

    private fun pick(c: Cell) {
        val names = entries.map { it.title }.toTypedArray()
        AlertDialog.Builder(this).setTitle(R.string.multiview_pick)
            .setSingleChoiceItems(names, c.entry) { d, w -> c.play(w); focusAudio(c); d.dismiss() }
            .setNeutralButton(if (layoutCount == 4) R.string.multiview_two else R.string.multiview_four) { _, _ ->
                layoutCount = if (layoutCount == 4) 2 else 4; build(); cells[0].frame.requestFocus()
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
        cells.forEach { it.release() }
        if (!isFinishing) finish()
    }
}
