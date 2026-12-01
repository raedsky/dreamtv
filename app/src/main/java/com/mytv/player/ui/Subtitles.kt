package com.mytv.player.ui

import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import com.google.gson.Gson
import com.mytv.player.App
import com.mytv.player.PanelConfig
import com.mytv.player.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File

/** الترجمة: المدمجة في الفيديو + المرفوعة من اللوحة + البحث في OpenSubtitles (عبر اللوحة) */
@OptIn(UnstableApi::class)
class Subtitles(private val act: PlayerActivity, private val playerView: PlayerView) {

    data class Item(val id: String = "", val source: String = "", val lang: String = "", val name: String = "", val downloads: Int = 0)
    private data class Resp(val ok: Boolean = false, val items: List<Item>? = null)

    /** الترجمة المختارة لكل رابط (عشان لو أعاد التشغيل تبقى) */
    private val chosen = HashMap<String, Pair<File, String>>()

    private fun api() = PanelConfig.API_URL.substringBeforeLast('/') + "/subs_api.php"

    /** شكل الترجمة: أبيض كبير بحد أسود وخلفية خفيفة (واضح على التلفزيون) */
    fun applyStyle() {
        playerView.subtitleView?.apply {
            setStyle(CaptionStyleCompat(Color.WHITE, 0x66000000, Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, Typeface.DEFAULT_BOLD))
            setFractionalTextSize(0.062f)
            setBottomPaddingFraction(0.06f)
        }
    }

    private fun langName(code: String) = when (code.lowercase()) {
        "ar" -> act.getString(R.string.lang_ar_name)
        "en" -> "English"
        "fr" -> "Français"
        "tr" -> "Türkçe"
        "es" -> "Español"
        else -> code.uppercase()
    }

    /** يفتح قائمة الترجمة */
    fun show(player: ExoPlayer) {
        val e = PlayQueue.current ?: return
        val query = e.subQuery ?: e.title
        val wait = AlertDialog.Builder(act).setMessage(R.string.subs_searching).setCancelable(true).show()
        act.lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) {
                runCatching {
                    val url = api().toHttpUrlOrNull()!!.newBuilder()
                        .addQueryParameter("action", "search")
                        .addQueryParameter("q", query)
                        .apply {
                            if ((e.season ?: 0) > 0) {
                                addQueryParameter("s", e.season.toString()); addQueryParameter("e", (e.episode ?: 0).toString())
                            }
                        }.build()
                    App.http.newCall(Request.Builder().url(url).build()).execute().use {
                        if (!it.isSuccessful) null else Gson().fromJson(it.body?.string(), Resp::class.java)?.items
                    }
                }.getOrNull().orEmpty()
            }
            if (act.isFinishing) return@launch
            wait.dismiss()
            pick(player, found)
        }
    }

    private fun pick(player: ExoPlayer, found: List<Item>) {
        // الترجمات المدمجة في الفيديو نفسه
        val embedded = player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            .flatMap { g -> (0 until g.length).map { i -> g to i } }
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        labels += "✖  " + act.getString(R.string.subs_off)
        actions += { disable(player) }
        for ((g, i) in embedded) {
            val f = g.getTrackFormat(i)
            labels += "🎬  " + (f.label ?: f.language?.let { langName(it) } ?: act.getString(R.string.subs_embedded))
            actions += {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
            }
        }
        for (it in found) {
            val src = if (it.source == "local") "📁" else "🌐"
            labels += "$src  ${langName(it.lang)}  •  ${it.name.take(60)}"
            actions += { load(player, it) }
        }
        if (found.isEmpty()) labels += act.getString(R.string.subs_none_found)
        AlertDialog.Builder(act)
            .setTitle(R.string.subs_title)
            .setItems(labels.toTypedArray()) { _, which -> actions.getOrNull(which)?.invoke() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun disable(player: ExoPlayer) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        PlayQueue.current?.let { chosen.remove(it.url) }
    }

    private fun load(player: ExoPlayer, item: Item) {
        val e = PlayQueue.current ?: return
        Toast.makeText(act, R.string.subs_loading, Toast.LENGTH_SHORT).show()
        act.lifecycleScope.launch {
            var quota = false
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val url = api().toHttpUrlOrNull()!!.newBuilder()
                        .addQueryParameter("action", "get").addQueryParameter("id", item.id).build()
                    App.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                        if (r.code == 429) quota = true
                        if (!r.isSuccessful) return@use null
                        val body = r.body?.bytes() ?: return@use null
                        val dir = File(act.cacheDir, "subs").apply { mkdirs() }
                        val vtt = String(body, 0, minOf(body.size, 16)).trimStart().startsWith("WEBVTT")
                        File(dir, item.id.replace(Regex("[^A-Za-z0-9_]"), "_") + if (vtt) ".vtt" else ".srt").apply { writeBytes(body) }
                    }
                }.getOrNull()
            }
            if (file == null) {
                Toast.makeText(act, if (quota) R.string.subs_quota else R.string.subs_failed, Toast.LENGTH_LONG).show(); return@launch
            }
            chosen[e.url] = file to item.lang
            attach(player, e.url, file, item.lang)
        }
    }

    /** يضيف ملف الترجمة للفيديو ويكمل من نفس المكان */
    private fun attach(player: ExoPlayer, url: String, file: File, lang: String) {
        val pos = player.currentPosition
        val mime = if (file.name.endsWith(".vtt")) MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP
        val sub = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(file))
            .setMimeType(mime).setLanguage(lang).setSelectionFlags(C.SELECTION_FLAG_DEFAULT or C.SELECTION_FLAG_FORCED).build()
        val item = Players.mediaItem(url).buildUpon().setSubtitleConfigurations(listOf(sub)).build()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setPreferredTextLanguage(lang).build()
        player.setMediaItem(item, pos)
        player.prepare()
        player.playWhenReady = true
    }
}
