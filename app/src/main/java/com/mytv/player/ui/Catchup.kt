package com.mytv.player.ui

import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.mytv.player.App
import com.mytv.player.R
import com.mytv.player.data.EpgEntry
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** الإعادة: قائمة البرامج الماضية للقناة (من أرشيف السيرفر) وتشغيلها */
object Catchup {

    fun show(act: AppCompatActivity, e: PlayQueue.Entry) {
        val id = e.key?.removePrefix("L:") ?: return
        val wait = AlertDialog.Builder(act).setMessage(R.string.loading).setCancelable(true).show()
        act.lifecycleScope.launch {
            val now = System.currentTimeMillis() / 1000
            val days = e.archive.coerceAtLeast(1)
            val list = App.instance.repo.archiveEpg(id)
                .filter { it.start < now && it.start > now - days * 86400L }
                .sortedByDescending { it.start }
            wait.dismiss()
            if (list.isEmpty()) {
                Toast.makeText(act, R.string.no_catchup, Toast.LENGTH_LONG).show(); return@launch
            }
            val day = SimpleDateFormat("EEE d/M", Locale.getDefault())
            val tf = SimpleDateFormat(if (android.text.format.DateFormat.is24HourFormat(act)) "HH:mm" else "h:mm a", Locale.getDefault())
            val labels = list.map { p ->
                val nowTag = if (p.end > now) "  •  " + act.getString(R.string.now_playing) else ""
                "${day.format(Date(p.start * 1000))}  ${tf.format(Date(p.start * 1000))}   ${p.title}$nowTag"
            }
            AlertDialog.Builder(act).setTitle("⟲  " + act.getString(R.string.catchup) + " — " + e.title)
                .setItems(labels.toTypedArray()) { _, w -> play(act, e, id, list[w]) }
                .show()
        }
    }

    fun play(act: AppCompatActivity, e: PlayQueue.Entry, streamId: String, p: EpgEntry) {
        act.lifecycleScope.launch {
            val url = App.instance.repo.timeshiftUrl(streamId, p) ?: return@launch
            Playback.play(act, listOf(PlayQueue.Entry("⟲ ${e.title} — ${p.title}", url, icon = e.icon)), 0, live = false)
        }
    }
}
