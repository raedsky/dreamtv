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
    fun applyStyle() = SubStyle.apply(playerView.subtitleView)

    /** الروابط اللي جرّبنا لها الترجمة التلقائية (مرة وحدة لكل فيديو) */
    private val autoTried = HashSet<String>()

    /** الفيديوهات اللي المشترك وقّف ترجمتها — ما نرجّعها لحالها (حتى لو انعاد تشغيل المشغّل) */
    private val off = HashSet<String>()

    /**
     * ترجمة تلقائية: إذا الفيديو ما فيه ترجمة باللغة المطلوبة نبحث وننزّل أول ترجمة مناسبة.
     * تُستدعى لما تجهز مسارات الفيديو.
     */
    fun autoLoad(player: ExoPlayer) {
        val e = PlayQueue.current ?: return
        if (e.url in off) {
            playerView.subtitleView?.visibility = android.view.View.GONE
            // وقّفها المشترك: نتأكد إنها مطفية (المشغّل الجديد بعد انقطاع يرجّع الترجمة الافتراضية)
            if (C.TRACK_TYPE_TEXT !in player.trackSelectionParameters.disabledTrackTypes)
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            return
        }
        if (PlayQueue.live || e.url in chosen || !autoTried.add(e.url)) return
        val want = SubStyle.autoLang() ?: return
        // فيه ترجمة مدمجة بنفس اللغة؟ نشغّلها وخلاص
        for (g in player.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until g.length) {
                val l = g.getTrackFormat(i).language?.lowercase() ?: continue
                if (l == want || l.startsWith("$want-") || (want == "ar" && l == "ara") || (want == "en" && l == "eng")) {
                    playerView.subtitleView?.visibility = android.view.View.VISIBLE
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
                    return
                }
            }
        }
        val query = e.subQuery ?: e.title
        act.lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) { search(query, e) }
            if (act.isFinishing || PlayQueue.current?.url != e.url) return@launch
            // الملفات المرفوعة من اللوحة أولاً، ثم الأكثر تنزيلاً
            val best = found.filter { it.lang.equals(want, true) }
                .sortedWith(compareBy<Item> { if (it.source == "local") 0 else 1 }.thenByDescending { it.downloads })
                .firstOrNull() ?: return@launch
            load(player, best, silent = true)
        }
    }

    private fun search(query: String, e: PlayQueue.Entry): List<Item> = runCatching {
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
            val found = withContext(Dispatchers.IO) { search(query, e) }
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
        labels += "⚙  " + act.getString(R.string.sub_style)
        actions += { SubStyle.menu(act) { applyStyle() } }
        for ((g, i) in embedded) {
            val f = g.getTrackFormat(i)
            labels += "🎬  " + (f.label ?: f.language?.let { langName(it) } ?: act.getString(R.string.subs_embedded))
            actions += {
                PlayQueue.current?.let { off.remove(it.url) }
                playerView.subtitleView?.visibility = android.view.View.VISIBLE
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
        val e = PlayQueue.current
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        playerView.subtitleView?.setCues(emptyList())
        // نخفي مكان الترجمة نفسه (بعض الملفات فيها ترجمة مدمجة CC ما تنطفي من المسار)
        playerView.subtitleView?.visibility = android.view.View.GONE
        if (e != null) {
            off.add(e.url)
            // ترجمة منزّلة: نشيل الملف من الفيديو نفسه ونكمل من نفس المكان (عشان ما ترجع)
            if (chosen.remove(e.url) != null) {
                val pos = player.currentPosition
                player.setMediaItem(Players.mediaItem(e.url), pos)
                player.prepare(); player.playWhenReady = true
            }
        }
        Toast.makeText(act, R.string.subs_off, Toast.LENGTH_SHORT).show()
    }

    private fun load(player: ExoPlayer, item: Item, silent: Boolean = false) {
        val e = PlayQueue.current ?: return
        if (!silent) off.remove(e.url)
        if (!silent) Toast.makeText(act, R.string.subs_loading, Toast.LENGTH_SHORT).show()
        act.lifecycleScope.launch {
            var quota = false
            val file = withContext(Dispatchers.IO) {
                // نزّلناها قبل؟ نستخدم الملف المحفوظ (ما نستهلك من حد التنزيل)
                val dir = File(act.cacheDir, "subs")
                val base = item.id.replace(Regex("[^A-Za-z0-9_]"), "_")
                listOf("$base.srt", "$base.vtt").map { File(dir, it) }.firstOrNull { it.length() > 0 }?.let { return@withContext it }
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
                if (!silent) Toast.makeText(act, if (quota) R.string.subs_quota else R.string.subs_failed, Toast.LENGTH_LONG).show()
                return@launch
            }
            if (act.isFinishing || PlayQueue.current?.url != e.url) return@launch
            if (silent) Toast.makeText(act, act.getString(R.string.sub_auto_loaded, langName(item.lang)), Toast.LENGTH_SHORT).show()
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
        playerView.subtitleView?.visibility = android.view.View.VISIBLE
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setPreferredTextLanguage(lang).build()
        player.setMediaItem(item, pos)
        player.prepare()
        player.playWhenReady = true
    }
}
