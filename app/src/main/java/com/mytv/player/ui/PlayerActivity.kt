package com.mytv.player.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.content.pm.PackageManager
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.mytv.player.App
import com.mytv.player.R

/** إنشاء مشغّل موحّد للمعاينة وملء الشاشة. */
object Players {
    // ===== تمرير نفس المشغّل من المعاينة لملء الشاشة =====
    // بدل ما نقفل مشغّل المعاينة ونفتح واحد جديد (بعض الشاشات تعلق وقت تحرير مفكّك الفيديو
    // وتصير الشاشة سوداء)، نكمل بنفس المشغّل ونغيّر بس مكان العرض.
    private var handoff: ExoPlayer? = null
    private var handoffUrl: String? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val dropHandoff = Runnable { handoff?.release(); handoff = null; handoffUrl = null }
    fun give(p: ExoPlayer, url: String?) {
        main.removeCallbacks(dropHandoff)
        handoff?.takeIf { it !== p }?.release()
        handoff = p; handoffUrl = url
        main.postDelayed(dropHandoff, 5000)
    }
    /** ياخذ المشغّل الممرَّر (إن وُجد) مع رابطه */
    fun take(): Pair<ExoPlayer, String?>? {
        main.removeCallbacks(dropHandoff)
        val p = handoff ?: return null
        val u = handoffUrl
        handoff = null; handoffUrl = null
        return p to u
    }

    @OptIn(UnstableApi::class)
    /** الفيديو بجودة أعلى من قدرة الجهاز (مثلاً 4K على بوكس يدعم 1080 بس) */
    fun videoUnsupported(tracks: androidx.media3.common.Tracks): Boolean {
        val video = tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }
        if (video.isEmpty()) return false
        return video.none { g -> (0 until g.length).any { g.isTrackSupported(it, false) } }
    }

    @OptIn(UnstableApi::class)
    fun create(ctx: Context, live: Boolean = true, multi: Boolean = false, preferSw: Boolean = false): ExoPlayer {
        val http = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(mapOf("User-Agent" to App.USER_AGENT))
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(12_000)
        // قنوات DRM: نضيف الـ Headers والـ User-Agent اللي حددتها اللوحة لنفس السيرفر
        // المشغّل الرئيسي: نمرّر البيانات للتسجيل لو فيه تسجيل شغّال على نفس القناة
        val base: androidx.media3.datasource.DataSource.Factory =
            if (multi) DefaultDataSource.Factory(ctx, http) else RecTapFactory(DefaultDataSource.Factory(ctx, http))
        val dataSource = androidx.media3.datasource.ResolvingDataSource.Factory(base) { spec ->
            val h = com.mytv.player.data.Drm.headersForHost(spec.uri.host)
            if (h == null) spec else spec.withAdditionalHeaders(h)
        }
        val defaultDrm = androidx.media3.exoplayer.drm.DefaultDrmSessionManagerProvider().apply { setDrmHttpDataSourceFactory(http) }
        val drmProvider = androidx.media3.exoplayer.drm.DrmSessionManagerProvider { item ->
            val d = com.mytv.player.data.Drm.forUrl(item.localConfiguration?.uri?.toString())
            val json = d?.takeIf { it.type == "clearkey" }?.let { com.mytv.player.data.Drm.clearKeyJson(it) }
            if (json != null) {
                // ClearKey بمفاتيح مكتوبة في اللوحة: ترخيص محلي بدون خادم
                androidx.media3.exoplayer.drm.DefaultDrmSessionManager.Builder()
                    .setUuidAndExoMediaDrmProvider(androidx.media3.common.C.CLEARKEY_UUID, androidx.media3.exoplayer.drm.FrameworkMediaDrm.DEFAULT_PROVIDER)
                    .build(androidx.media3.exoplayer.drm.LocalMediaDrmCallback(json))
            } else defaultDrm.get(item)
        }
        // مخزن أكبر = تقطيع أقل في البث المباشر
        // الشاشة المتعددة: مخزن أصغر لكل قناة (4 مشغلات مع بعض على أجهزة ذاكرتها قليلة)
        // وضع النت الضعيف: نخزّن أكثر قبل التشغيل وبعد كل تقطيع (يستحمل تذبذب النت)
        val weak = !multi && com.mytv.player.data.NetMode.active
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                if (multi) (if (App.lowEnd) 5_000 else 8_000) else if (weak) 50_000 else if (App.lowEnd) 15_000 else 40_000,
                if (multi) (if (App.lowEnd) 12_000 else 20_000) else if (weak) 120_000 else if (App.lowEnd) 30_000 else 90_000,
                if (multi && App.lowEnd) 1_500 else if (weak) 4_000 else 2_500,
                if (multi && App.lowEnd) 3_000 else if (weak) 10_000 else 5_000)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()
        // فك الترميز: الصوت عبر FFmpeg (يحل البطء والتقطيع في ملفات mkv بصوت Dolby/DTS)،
        // وإذا فشل مفكّك الفيديو في الجهاز نجرب مفكّك ثاني بدل ما يتعطل
        // الفيديو دايماً بمفكّك الجهاز أولاً (FFmpeg للفيديو برمجي وثقيل: كان يقطّع على شاومي وأجهزة Amlogic)
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(ctx) {
            override fun buildVideoRenderers(
                context: Context, extensionRendererMode: Int,
                mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector, enableDecoderFallback: Boolean,
                eventHandler: android.os.Handler, eventListener: androidx.media3.exoplayer.video.VideoRendererEventListener,
                allowedVideoJoiningTimeMs: Long, out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>
            ) {
                // الشاشة المتعددة: بدون فك فيديو برمجي إطلاقاً (يخنق معالج الأجهزة الضعيفة ويعلّق كل الخانات)
                super.buildVideoRenderers(context,
                    if (multi || extensionRendererMode == EXTENSION_RENDERER_MODE_OFF) EXTENSION_RENDERER_MODE_OFF else EXTENSION_RENDERER_MODE_ON,
                    mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
            }
        }
            // المباشر: مفكّك الجهاز أولاً و FFmpeg بس إذا الجهاز ما يدعم الصوت (بعض الأجهزة يعلق فيها البث مع FFmpeg).
            // الأفلام والمسلسلات (mkv بصوت Dolby/DTS): FFmpeg أولاً عشان ما يصير بطء
            .setExtensionRendererMode(if (live) androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
                else androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)
        if (multi && !preferSw) {
            // مفكّكات الشاشة (العتاد) فقط للفيديو؛ لو خلصت، الخانة تتوقف بدل ما تنتقل للمعالج وتعلّق الباقي
            renderers.setMediaCodecSelector { mime, secure, tunneling ->
                val all = androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT.getDecoderInfos(mime, secure, tunneling)
                if (!mime.startsWith("video/")) all else all.filter { !it.softwareOnly }.ifEmpty { all }
            }
        } else if (preferSw) {
            // آخر حل للشاشة السوداء: مفكّك الفيديو البرمجي أولاً بدل مفكّك الشاشة
            renderers.setMediaCodecSelector { mime, secure, tunneling ->
                androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT
                    .getDecoderInfos(mime, secure, tunneling).sortedBy { if (it.softwareOnly) 0 else 1 }
            }
        }
        val player = ExoPlayer.Builder(ctx, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(ctx).setDataSourceFactory(dataSource).setDrmSessionManagerProvider(drmProvider))
            .setLoadControl(loadControl)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)   // ⟲10 و ⟳10
            .build()
        // الشاشة المتعددة: لا نغيّر معدل تحديث الشاشة (Google TV يبدّل التردد مع كل قناة ⇒ رمشة وتعليق)
        if (multi) player.videoChangeFrameRateStrategy = androidx.media3.common.C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF
        // يخلي الواي فاي والمعالج شغالين وقت التشغيل (ما ينقطع البث لما الجهاز يحاول ينام)
        player.setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
        // لغة الصوت المفضلة (الدبلجة)
        App.instance.prefs.audioLang?.let { lang ->
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setPreferredAudioLanguage(lang).build()
        }
        if (weak) {
            // جودة أقل لو السيرفر يوفر أكثر من جودة (HLS)
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setMaxVideoSize(1280, 720).setMaxVideoBitrate(2_500_000).build()
        }
        if (App.instance.prefs.sdOnly) {
            // إذا كان السيرفر يوفر أكثر من جودة نختار SD
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setMaxVideoSizeSd()
                .build()
        }
        return player
    }

    @OptIn(UnstableApi::class)
    fun mediaItem(url: String): MediaItem {
        val b = MediaItem.Builder().setUri(url)
        if (url.contains(".m3u8", ignoreCase = true)) b.setMimeType(MimeTypes.APPLICATION_M3U8)
        else if (url.contains(".mpd", ignoreCase = true)) b.setMimeType(MimeTypes.APPLICATION_MPD)
        val d = com.mytv.player.data.Drm.forUrl(url) ?: return b.build()
        val uuid = when (d.type) {
            "widevine" -> androidx.media3.common.C.WIDEVINE_UUID
            "playready" -> androidx.media3.common.C.PLAYREADY_UUID
            "clearkey" -> androidx.media3.common.C.CLEARKEY_UUID
            else -> null
        }
        // ClearKey بمفاتيح محلية يتعامل معه مزوّد الجلسات مباشرة
        val localKeys = d.type == "clearkey" && com.mytv.player.data.Drm.clearKeyJson(d) != null
        if (uuid != null && !localKeys) {
            val headers = HashMap(d.headers.orEmpty())
            d.ua?.takeIf { it.isNotBlank() }?.let { headers["User-Agent"] = it }
            val cfg = MediaItem.DrmConfiguration.Builder(uuid)
                .setLicenseRequestHeaders(headers)
                .setMultiSession(true)
            d.license?.takeIf { it.isNotBlank() }?.let { cfg.setLicenseUri(it) }
            b.setDrmConfiguration(cfg.build())
        }
        return b.build()
    }
}

/** يشغّل في المشغل المدمج أو في مشغل خارجي حسب الإعدادات. */
object Playback {
    fun play(act: android.app.Activity, entries: List<PlayQueue.Entry>, index: Int, live: Boolean) {
        PlayQueue.set(entries, index, live)
        val e = PlayQueue.current ?: return
        if (App.instance.prefs.playerMode == com.mytv.player.data.Prefs.PLAYER_EXTERNAL) {
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(android.net.Uri.parse(e.url), "video/*")
                .putExtra("title", e.title)
            if (intent.resolveActivity(act.packageManager) != null) {
                // نسجّل المشاهدة في اللوحة قبل الانتقال للمشغّل الخارجي
                com.mytv.player.data.Panel.NowPlaying.set(e.title,
                    if (live) "live" else if (e.seriesKey != null) "series" else "movie")
                com.mytv.player.data.Panel.ping(act)
                act.startActivity(Intent.createChooser(intent, e.title))
                return
            }
            Toast.makeText(act, R.string.no_external_player, Toast.LENGTH_LONG).show()
        }
        PlayerActivity.start(act)
    }
}

/** قائمة التشغيل الحالية (تُستخدم لتقليب القنوات بالأسهم في المباشر). */
object PlayQueue {
    /** [key] لحفظ مكان المشاهدة (أفلام/حلقات)، [seriesKey] لتذكّر آخر حلقة في المسلسل */
    data class Entry(val title: String, val url: String, val key: String? = null, val seriesKey: String? = null,
                     /** للبحث عن الترجمة: اسم الفيلم/المسلسل + الموسم والحلقة */
                     val subQuery: String? = null, val season: Int? = null, val episode: Int? = null,
                     /** صورة (لـ «أكمل المشاهدة») والمسلسل الأصلي */
                     val icon: String? = null, val series: com.mytv.player.data.StreamItem? = null,
                     /** المباشر: أيام الأرشيف (الإعادة) — 0 = ما فيه */
                     val archive: Int = 0)

    var entries: List<Entry> = emptyList()
        private set
    var index = 0
    var live = false
        private set

    fun set(list: List<Entry>, start: Int, live: Boolean) {
        entries = list
        index = start.coerceIn(0, (list.size - 1).coerceAtLeast(0))
        this.live = live
    }

    val current: Entry? get() = entries.getOrNull(index)

    /** مكان البدء لما يجي التشغيل من «إرسال للشاشة» */
    @Volatile var castStart: Long = -1
}

@OptIn(UnstableApi::class)
class PlayerActivity : BaseActivity() {


    companion object {
        /** آخر مشغّل مفتوح (عشان نقفل القديم لو كان بنافذة صغيرة) */
        private var last: java.lang.ref.WeakReference<PlayerActivity>? = null
        /** موقوف بطلب صاحب التطبيق: لا تبديل روابط احتياطية ولا تبديل جودة ولا إعادة إنشاء المشغّل تلقائياً */
        const val AUTO_SWITCH = false
        fun start(ctx: Context) = ctx.startActivity(Intent(ctx, PlayerActivity::class.java))
    }

    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var tvTitle: TextView
    private lateinit var tvTime: TextView
    /** وقت المشاهدة (الدقيقة الحالية / المدة / المتبقي) يتحدّث كل ثانية والتحكم ظاهر */
    private val timeTick = object : Runnable {
        override fun run() {
            val p = player
            if (p == null || PlayQueue.live || !controllerVisible) { tvTime.isVisible = false; return }
            val dur = p.duration.takeIf { it > 0 && it != androidx.media3.common.C.TIME_UNSET }
            val pos = p.currentPosition.coerceAtLeast(0)
            tvTime.text = if (dur != null) {
                val left = (dur - pos).coerceAtLeast(0)
                "${com.mytv.player.data.WatchStore.format(pos)} / ${com.mytv.player.data.WatchStore.format(dur)}   −${com.mytv.player.data.WatchStore.format(left)}"
            } else com.mytv.player.data.WatchStore.format(pos)
            tvTime.isVisible = true
            tvTime.postDelayed(this, 1000)
        }
    }
    private lateinit var btnBack: View
    private lateinit var zapButtons: View
    private lateinit var btnSubs: View
    private lateinit var btnMenu: View
    private lateinit var btnMatch: View
    private var matchPanel: MatchPanel? = null
    private var okPending = false
    private var menuDown = false
    private lateinit var btnCast: View
    private lateinit var subs: Subtitles
    private lateinit var btnChannels: View
    /** المسلسلات: سهم ⌄ + شريط «المزيد من الحلقات» */
    private lateinit var btnEpisodes: View
    /** علامة التسجيل ⏺ REC + المدة */
    private lateinit var tvRec: TextView
    private val recTick = object : Runnable {
        override fun run() {
            if (!::tvRec.isInitialized || isDestroyed) return
            val key = com.mytv.player.data.Downloads.recKey
            val on = key != null && com.mytv.player.data.Downloads.isRecording(this@PlayerActivity)
            if (on) {
                val start = key!!.removePrefix("REC:").toLongOrNull() ?: System.currentTimeMillis()
                val sec = ((System.currentTimeMillis() - start) / 1000).coerceAtLeast(0)
                val blink = sec % 2 == 0L
                tvRec.text = (if (blink) "● " else "○ ") + "REC  " +
                    String.format(java.util.Locale.US, "%02d:%02d:%02d", sec / 3600, (sec / 60) % 60, sec % 60)
            }
            tvRec.isVisible = on
            tvRec.postDelayed(this, 1000)
        }
    }
    private lateinit var episodeStrip: View
    private lateinit var episodeList: androidx.recyclerview.widget.RecyclerView
    private lateinit var channels: ChannelPanel
    private lateinit var ticker: ScoreTicker
    /** الرابط الشغّال فعلياً (الأصلي أو احتياطي) + الروابط البديلة */
    private var playingUrl: String? = null
    private var altUrls: List<String> = emptyList()
    private var altIndex = -1
    /** آخر رابط اكتشفنا إن جودته ما يدعمها الجهاز (عشان ما نكرر) */
    private var unsupportedUrl: String? = null
    private lateinit var gestures: GestureDetector
    private var hasTouch = false
    private val hideTitle = Runnable { tvTitle.isVisible = false }

    // ---------------- علامة HDR ----------------
    private var hdrLabel: String? = null
    private val hideHdr = Runnable { findViewById<View>(R.id.tvHdr)?.isVisible = false }

    /** نوع HDR من بيانات الفيديو (null = فيديو عادي) */
    private fun hdrOf(f: androidx.media3.common.Format?): String? {
        f ?: return null
        if (f.sampleMimeType == MimeTypes.VIDEO_DOLBY_VISION || f.codecs?.startsWith("dv") == true) return "DOLBY VISION"
        return when (f.colorInfo?.colorTransfer) {
            androidx.media3.common.C.COLOR_TRANSFER_ST2084 -> "HDR10"
            androidx.media3.common.C.COLOR_TRANSFER_HLG -> "HLG"
            else -> null
        }
    }

    /** الشاشة (أو التلفزيون الموصول) تدعم HDR؟ */
    @Suppress("DEPRECATION")
    private fun displayHdr(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 24) return false
        val d = (if (android.os.Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay) ?: return false
        if (android.os.Build.VERSION.SDK_INT >= 34 && d.mode.supportedHdrTypes.isNotEmpty()) return true
        return d.hdrCapabilities?.supportedHdrTypes?.isNotEmpty() == true
    }

    /** يحدّث العلامة: [flash] = نعرضها كم ثانية (أول ما يتعرّف على HDR) */
    private fun showHdr(flash: Boolean) {
        val tv = findViewById<TextView>(R.id.tvHdr) ?: return
        tv.removeCallbacks(hideHdr)
        val label = hdrLabel
        if (label == null) { tv.isVisible = false; return }
        val ok = displayHdr()
        tv.text = if (ok) label else label + "  •  " + getString(R.string.hdr_unsupported)
        tv.setTextColor(if (ok) 0xFF1A1200.toInt() else android.graphics.Color.WHITE)
        tv.background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 8 * resources.displayMetrics.density
            if (ok) { orientation = android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT; colors = intArrayOf(0xFFFFD54F.toInt(), 0xFFFFA000.toInt()) }
            else setColor(0xCC5A4500.toInt())
        }
        tv.isVisible = true
        if (flash) tv.postDelayed(hideHdr, 6000)
    }

    private fun checkHdr(f: androidx.media3.common.Format?) {
        val l = hdrOf(f)
        if (l == hdrLabel) return
        hdrLabel = l
        if (l != null) com.mytv.player.data.PLog.add("HDR video: $l (display HDR: ${displayHdr()})")
        showHdr(flash = true)
    }
    private var controllerVisible = false
    private val hideOverlay = Runnable { if (!controllerVisible) setOverlayVisible(false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // مشغّل قديم شغّال بنافذة صغيرة (PiP)؟ نقفله عشان ما يشتغل فيديوين مع بعض
        last?.get()?.let { old -> if (old !== this && !old.isFinishing) runCatching { old.finish() } }
        last = java.lang.ref.WeakReference(this)
        com.mytv.player.data.PLog.resetIfOlder(8_000)
        com.mytv.player.data.PLog.add("player screen opened")
        // الشاشة تبقى شغالة طول ما المشغّل مفتوح (ما يقفل الجوال/التابلت أثناء المشاهدة)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (PlayQueue.current == null) { finish(); return }
        setContentView(R.layout.activity_player)
        playerView = findViewById(R.id.playerView)
        playerView.controllerShowTimeoutMs = App.instance.prefs.controlsSec * 1000
        tvTitle = findViewById(R.id.tvTitle)
        tvTime = findViewById(R.id.tvTime)
        // شريط التقدم في المشغّل بلون مختلف عن الثيم
        playerView.findViewById<androidx.media3.ui.DefaultTimeBar>(androidx.media3.ui.R.id.exo_progress)?.apply {
            setPlayedColor(ThemeUi.progressColor())
            setScrubberColor(ThemeUi.progressColor())
        }
        playerView.keepScreenOn = true
        if (PlayQueue.live) playerView.controllerAutoShow = false
        // لوحة المعلومات تختفي بعد 5 ثواني
        playerView.controllerShowTimeoutMs = 5000
        hasTouch = packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)

        // أزرار اللمس: رجوع + تغيير القناة
        btnBack = findViewById(R.id.btnBack)
        zapButtons = findViewById(R.id.zapButtons)
        btnBack.setOnClickListener { finish() }
        btnSubs = findViewById(R.id.btnSubs)
        subs = Subtitles(this, playerView)
        subs.applyStyle()
        btnSubs.setOnClickListener { player?.let { subs.show(it) } }
        btnMenu = findViewById(R.id.btnMenu)
        btnMenu.setOnClickListener { showOptions() }
        btnCast = findViewById(R.id.btnCast)
        btnCast.setOnClickListener { castToTv() }
        btnMatch = findViewById(R.id.btnMatch)
        btnMatch.setOnClickListener { openMatchMode() }
        btnChannels = findViewById(R.id.btnChannels)
        channels = ChannelPanel(this, findViewById(R.id.channelPanel), findViewById(R.id.channelList),
            findViewById(R.id.channelPanelTitle)) { pos ->
            channels.hide()
            if (pos != PlayQueue.index) { saveProgress(); PlayQueue.index = pos; playCurrent() }
            ticker.setSuppressed(controllerVisible)
        }
        btnChannels.setOnClickListener { playerView.hideController(); openChannels() }
        ticker = ScoreTicker(this, findViewById(R.id.tvScore))
        ticker.onGoal = {
            // هدف وأنت على قناة فيها أرشيف: نقول له كيف يعيده
            if (canReplay(PlayQueue.current)) {
                goalAt = System.currentTimeMillis()
                Toast.makeText(this, R.string.replay_goal_hint, Toast.LENGTH_LONG).show()
            }
        }
        findViewById<View>(R.id.btnChUp).setOnClickListener { zap(-1) }
        findViewById<View>(R.id.btnChDown).setOnClickListener { zap(1) }
        if (!hasTouch) {
            // في الشاشات والبوكسات لا نخلي الأزرار تسرق تركيز الريموت
            for (id in intArrayOf(R.id.btnBack, R.id.btnChUp, R.id.btnChDown)) findViewById<View>(id).isFocusable = false
        }
        playerView.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            controllerVisible = visibility == View.VISIBLE
            setOverlayVisible(controllerVisible)
            ticker.setSuppressed(controllerVisible || channels.isShown)
            // علامة HDR تظهر مع أدوات التحكم
            if (controllerVisible) showHdr(flash = false) else if (hdrLabel != null) findViewById<View>(R.id.tvHdr)?.isVisible = false
            tvTime.removeCallbacks(timeTick)
            if (controllerVisible && !PlayQueue.live) timeTick.run() else tvTime.isVisible = false
            // الريموت: التحديد يبدأ على زر التشغيل ⏯ عشان الأسهم تتنقل بين ⟲ ⏯ ⟳
            if (controllerVisible && !PlayQueue.live && !hasTouch && !episodeStrip.isShown) playerView.post { if (currentFocus == null || currentFocus === playerView) focusPlayPause() }
            if (!controllerVisible && ::episodeStrip.isInitialized && episodeStrip.isShown) episodeStrip.isVisible = false
            // مسلسل/فيلم: العنوان ورقم الحلقة يظهر مع لوحة المعلومات
            if (!PlayQueue.live) {
                tvTitle.removeCallbacks(hideTitle)
                if (controllerVisible) { PlayQueue.current?.let { tvTitle.text = it.title }; tvTitle.isVisible = true }
                else tvTitle.isVisible = false
            }
        })
        if (PlayQueue.live) {
            playerView.setShowFastForwardButton(false)
            playerView.setShowRewindButton(false)
        } else {
            // أفلام ومسلسلات: ⟲10  ⏯  ⟳10 في النص (بدون السابق/التالي) — الحلقات من السهم ⌄
            playerView.setShowPreviousButton(false)
            playerView.setShowNextButton(false)
        }
        tvRec = findViewById(R.id.tvRec)
        tvRec.post(recTick)
        btnEpisodes = findViewById(R.id.btnEpisodes)
        episodeStrip = findViewById(R.id.episodeStrip)
        episodeList = findViewById(R.id.episodeList)
        btnEpisodes.setOnClickListener { openEpisodes() }
        findViewById<View>(R.id.btnAllEpisodes).setOnClickListener { closeEpisodes(); finish() }
        setOverlayVisible(false)

        // السحب لأعلى/لأسفل على الشاشة يغيّر القناة
        gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (!PlayQueue.live || e1 == null) return false
                val dy = e2.y - e1.y
                val dx = e2.x - e1.x
                if (Math.abs(dy) > 120 && Math.abs(dy) > Math.abs(dx) * 1.5f) {
                    zap(if (dy < 0) 1 else -1)
                    return true
                }
                return false
            }
        })

        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, playerView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /** قائمة القنوات قبل «إعادة الهدف» — ترجع لما يرجع المستخدم من الإعادة */
    private var beforeReplay: Triple<List<PlayQueue.Entry>, Int, Boolean>? = null
    /** وقت آخر هدف (لإبراز خيار الإعادة في القائمة) */
    private var goalAt = 0L

    override fun onRestart() {
        super.onRestart()
        beforeReplay?.let { (l, i, lv) -> PlayQueue.set(l, i, lv) }
        beforeReplay = null
    }

    private fun canReplay(e: PlayQueue.Entry?) = PlayQueue.live && e != null && e.archive > 0 && e.key?.startsWith("L:") == true

    /** إعادة آخر دقيقتين من القناة (من أرشيف السيرفر) — لمشاهدة الهدف مرة ثانية */
    private fun replayGoal() {
        val e = PlayQueue.current
        if (!canReplay(e) || e == null) { Toast.makeText(this, R.string.replay_unavailable, Toast.LENGTH_LONG).show(); return }
        val id = e.key!!.removePrefix("L:")
        lifecycleScope.launch {
            val now = System.currentTimeMillis() / 1000
            val url = App.instance.repo.timeshiftUrl(id, com.mytv.player.data.EpgEntry(e.title, now - 120, now + 2 * 3600))
            if (url == null) { Toast.makeText(this@PlayerActivity, R.string.replay_unavailable, Toast.LENGTH_LONG).show(); return@launch }
            beforeReplay = Triple(PlayQueue.entries.toList(), PlayQueue.index, PlayQueue.live)
            Toast.makeText(this@PlayerActivity, R.string.replay_back_hint, Toast.LENGTH_LONG).show()
            Playback.play(this@PlayerActivity, listOf(PlayQueue.Entry("⏪ " + e.title, url, icon = e.icon)), 0, live = false)
        }
    }

    override fun onStart() {
        super.onStart()
        if (::playerView.isInitialized) { initPlayer(); ticker.start() }
    }

    override fun onResume() {
        super.onResume()
        // أوامر صوتية للمشغّل: «وقف» «كمل» «التالي» «السابق» «قدّم» «رجّع» «اطلع»
        Voice.playerHook = { t ->
            val p = player
            when (Voice.playerCommand(t)) {
                "pause" -> { p?.pause(); true }
                "play" -> { p?.play(); true }
                "next" -> { zap(1); true }
                "prev" -> { zap(-1); true }
                "fwd" -> { p?.let { it.seekTo(it.currentPosition + 30_000) }; true }
                "rew" -> { p?.let { it.seekTo((it.currentPosition - 30_000).coerceAtLeast(0)) }; true }
                "exit" -> { finish(); true }
                else -> false
            }
        }
    }

    override fun onPause() {
        super.onPause()
        saveProgress()
        // راجعين للقائمة: نحرّر المشغّل الحين (قبل ما تبدأ المعاينة) عشان ما يشتغل مفكّكين مع بعض
        if (isFinishing) {
            com.mytv.player.data.PLog.add("player closed (back)")
            com.mytv.player.data.PLog.send(this, "closed")
            if (::tvTitle.isInitialized) { tvTitle.removeCallbacks(noFrameWatch); tvTitle.removeCallbacks(stallWatch); tvTitle.removeCallbacks(vodFrameWatch) }
            player?.release()
            player = null
        }
    }

    override fun onDestroy() {
        if (isFinishing) MatchPanel.pending = null
        super.onDestroy()
    }

    override fun onStop() {
        super.onStop()
        com.mytv.player.data.PLog.add("player closed")
        com.mytv.player.data.PLog.send(this, "closed")
        com.mytv.player.data.Panel.NowPlaying.clear(this)
        if (::ticker.isInitialized) ticker.stop()
        saveProgress()
        if (::tvTitle.isInitialized) { tvTitle.removeCallbacks(saveTick); tvTitle.removeCallbacks(noFrameWatch) }
        com.mytv.player.data.Downloads.playerUrl = null   // التسجيل (لو شغّال) يكمل باتصاله الخاص
        player?.release()
        player = null
    }

    // ---------------- حفظ مكان المشاهدة ----------------

    private val saveTick = object : Runnable {
        override fun run() {
            saveProgress()
            tvTitle.postDelayed(this, 10_000)
        }
    }

    private fun saveProgress() {
        val e = PlayQueue.current ?: return
        val key = e.key ?: return
        if (PlayQueue.live) return
        val p = player ?: return
        if (pendingSeek >= 0 || p.playbackState == Player.STATE_IDLE) return
        val dur = p.duration.takeIf { it > 0 } ?: 0L
        App.instance.watch.save(key, p.currentPosition, dur, e.seriesKey)
        if (!e.url.startsWith("file:") && !e.url.startsWith("/")) App.instance.watch.touchContinue(
            com.mytv.player.data.WatchStore.Cont(key, e.title, e.url, e.icon, e.seriesKey, e.series,
                e.subQuery, e.season, e.episode, p.currentPosition, dur))
    }

    private var resumeDialog: androidx.appcompat.app.AlertDialog? = null

    /** إذا فيه مكان محفوظ: نسأل "متابعة أو من البداية" */
    private fun askResume(e: PlayQueue.Entry, p: ExoPlayer) {
        val cs = PlayQueue.castStart
        if (cs >= 0) {
            PlayQueue.castStart = -1
            if (!PlayQueue.live && cs > 5_000) { seekWhenReady(p, cs); return }
        }
        val key = e.key ?: return
        if (PlayQueue.live) return
        val pos = App.instance.watch.resumePosition(key) ?: return
        p.playWhenReady = false
        resumeDialog?.dismiss()
        resumeDialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(e.title)
            .setItems(arrayOf(
                getString(R.string.resume_from, com.mytv.player.data.WatchStore.format(pos)),
                getString(R.string.start_over)
            )) { _, which ->
                if (which == 0) seekWhenReady(p, pos)
                p.playWhenReady = true
            }
            .setOnCancelListener { seekWhenReady(p, pos); p.playWhenReady = true }
            .show()
    }

    /** مكان الاستئناف المعلّق حتى يجهز البث */
    private var pendingSeek: Long = -1

    private fun seekWhenReady(p: ExoPlayer, pos: Long) {
        if (p.playbackState == Player.STATE_READY) p.seekTo(pos) else pendingSeek = pos
    }

    // ===== إعادة الاتصال التلقائي للبث المباشر =====
    private var retries = 0
    private val stallWatch = Runnable {
        // المباشر علّق على التحميل أكثر من 10 ثواني: نعيد الاتصال
        val p = player ?: return@Runnable
        if (PlayQueue.live && p.playbackState == Player.STATE_BUFFERING) reconnect("stall")
    }

    // ===== شاشة سوداء: الصوت/التحميل شغال بس ما ظهرت أي صورة (يصير في بعض شاشات Sony وغيرها
    // لما مفكّك الفيديو ما تحرّر من المعاينة بسرعة). نعيد إنشاء المشغّل من جديد.
    private var frameSeen = false
    private var hardRestarts = 0
    /** فيلم/حلقة: الصوت يمشي بس الصورة ما طلعت (4K/HEVC أعلى من قدرة الجهاز) ⇒ نوضّح للمشترك بدل التعليق */
    private var vodChecks = 0
    private var vodWarned = false
    private val vodFrameWatch: Runnable = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (isFinishing || frameSeen || PlayQueue.live || vodWarned) return
            val hasVideo = p.currentTracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }
            val unsupported = Players.videoUnsupported(p.currentTracks)
            val audioOnly = hasVideo && p.currentPosition > 5_000
            vodChecks++
            if (unsupported || audioOnly || (hasVideo && vodChecks >= 5)) {
                vodWarned = true
                val fmt = p.videoFormat ?: p.currentTracks.groups.firstOrNull { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }?.getTrackFormat(0)
                val q = fmt?.let { f -> (if (f.height >= 2000 || f.width >= 3800) "4K " else "") + (f.sampleMimeType?.substringAfter('/')?.uppercase() ?: "") }.orEmpty().trim()
                com.mytv.player.data.PLog.add("VOD no picture: $q pos=${p.currentPosition}")
                com.mytv.player.data.PLog.send(this@PlayerActivity, "vod no picture $q")
                AlertDialog.Builder(this@PlayerActivity)
                    .setTitle(R.string.vod_unsupported_title)
                    .setMessage(getString(R.string.vod_unsupported_msg, q.ifBlank { "4K" }))
                    .setPositiveButton(android.R.string.ok, null).show()
                return
            }
            tvTitle.postDelayed(this, 6_000)
        }
    }

    private val noFrameWatch = Runnable {
        val p = player ?: return@Runnable
        if (isFinishing || frameSeen || !PlayQueue.live) return@Runnable
        val hasVideo = p.currentTracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }
        val waiting = p.playbackState == Player.STATE_BUFFERING || p.playbackState == Player.STATE_IDLE
        com.mytv.player.data.PLog.add("NO FRAME after wait (hasVideo=$hasVideo state=${p.playbackState}) restart#${hardRestarts + 1}")
        com.mytv.player.data.PLog.send(this, "no picture")
        if (AUTO_SWITCH && (hasVideo || waiting) && hardRestarts < 3) {
            hardRestarts++
            if (hardRestarts >= 2) useSw = true
            tvTitle.text = getString(R.string.reconnecting); tvTitle.isVisible = true
            player?.release(); player = null
            playerView.player = null
            // مهلة قصيرة عشان الجهاز يحرّر مفكّك الفيديو قبل ما ننشئ مشغّل جديد
            tvTitle.postDelayed({ if (!isFinishing && player == null) initPlayer() }, 700)
        }
    }

    private fun reconnect(reason: String) {
        val p = player ?: return
        val e = PlayQueue.current ?: return
        if (!PlayQueue.live) return
        retries++
        val delay = when { retries <= 2 -> 500L; retries <= 5 -> 2000L; else -> 5000L }
        tvTitle.text = getString(R.string.reconnecting)
        tvTitle.isVisible = true
        tvTitle.removeCallbacks(hideTitle)
        tvTitle.postDelayed({
            if (isFinishing || PlayQueue.current != e) return@postDelayed
            if (reason == "behind") {
                p.seekToDefaultPosition(); p.prepare()
            } else {
                // بعد 3 محاولات فاشلة: نحوّل لرابط بديل لنفس القناة (إن وُجد)
                if (AUTO_SWITCH && retries >= 3 && altIndex + 1 < altUrls.size) {
                    altIndex++
                    playingUrl = altUrls[altIndex]; com.mytv.player.data.Downloads.playerUrl = playingUrl
                    retries = 0
                    tvTitle.text = getString(R.string.backup_link_used, altIndex + 1)
                    Toast.makeText(this, getString(R.string.backup_link_used, altIndex + 1), Toast.LENGTH_SHORT).show()
                }
                p.setMediaItem(Players.mediaItem(playingUrl ?: e.url)); p.prepare()
            }
            p.playWhenReady = true
        }, delay)
    }

    private var useSw = false
    /** أوقات التقطيع الأخيرة (لاكتشاف النت الضعيف) */
    private val stalls = ArrayList<Long>()
    /** المشغّل جا من المعاينة وهو شغّال على نفس القناة: ما نعيد التحميل */
    private var reusedUrl: String? = null

    @OptIn(UnstableApi::class)
    private fun initPlayer() {
        val handed = if (PlayQueue.live && !useSw) Players.take() else null
        if (handed != null && handed.second != PlayQueue.current?.url) { handed.first.release() }
        val reuse = handed?.takeIf { it.second == PlayQueue.current?.url }?.first
        reusedUrl = if (reuse != null) PlayQueue.current?.url else null
        val p = reuse ?: Players.create(this, PlayQueue.live, preferSw = useSw)
        com.mytv.player.data.PLog.add(if (reuse != null) "reused preview player (no decoder restart)"
            else "player created" + if (useSw) " (software decoder first)" else "")
        p.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            val L = com.mytv.player.data.PLog
            override fun onVideoDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
                L.add("video decoder: $name (${initializationDurationMs}ms)")
            override fun onAudioDecoderInitialized(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, name: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
                L.add("audio decoder: $name")
            override fun onVideoInputFormatChanged(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, f: androidx.media3.common.Format, r: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
                L.add("video format: ${f.sampleMimeType} ${f.codecs ?: ""} ${f.width}x${f.height} ${if (f.frameRate > 0) f.frameRate.toInt().toString() + "fps" else ""}")
                // علامة HDR
                runOnUiThread { checkHdr(f) }
            }
            override fun onRenderedFirstFrame(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) =
                L.add("FIRST FRAME shown")
            override fun onDroppedVideoFrames(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                if (droppedFrames >= 10) L.add("dropped $droppedFrames frames")
            }
            override fun onVideoCodecError(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, e: Exception) =
                L.add("VIDEO CODEC ERROR: ${e.javaClass.simpleName}: ${e.message}")
            override fun onPlaybackStateChanged(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, state: Int) {
                L.add("state " + when (state) { 1 -> "IDLE"; 2 -> "BUFFERING"; 3 -> "READY"; 4 -> "ENDED"; else -> "$state" })
                // تقطيع متكرر (3 مرات خلال 3 دقائق بعد ما بدأ العرض) ⇒ نفعّل وضع النت الضعيف تلقائياً
                if (state == 2 && frameSeen) {
                    val now = System.currentTimeMillis()
                    stalls.removeAll { now - it > 180_000 }
                    stalls += now
                    if (stalls.size >= 3 && com.mytv.player.data.NetMode.onStalls()) {
                        L.add("weak network mode ON (stalls)")
                        runOnUiThread {
                            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                                .setMaxVideoSize(1280, 720).setMaxVideoBitrate(2_500_000).build()
                            Toast.makeText(this@PlayerActivity, R.string.netmode_on_toast, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
            override fun onPlayerError(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, error: PlaybackException) {
                var c: Throwable? = error.cause; val sb = StringBuilder("ERROR ${error.errorCodeName}: ${error.message}")
                var n = 0
                while (c != null && n < 4) { sb.append(" <- ${c.javaClass.simpleName}: ${c.message}"); c = c.cause; n++ }
                L.add(sb.toString())
            }
            override fun onVideoSizeChanged(t: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, v: androidx.media3.common.VideoSize) =
                L.add("video size ${v.width}x${v.height}")
        })
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (PlayQueue.live) {
                    tvTitle.removeCallbacks(stallWatch)
                    when (state) {
                        Player.STATE_BUFFERING -> tvTitle.postDelayed(stallWatch, 10_000)
                        Player.STATE_READY -> {
                            if (retries > 0) { tvTitle.postDelayed(hideTitle, 1500) }
                            retries = 0
                        }
                        // السيرفر قفل البث (يصير كثير مع روابط ts): نكمل تلقائياً
                        Player.STATE_ENDED -> reconnect("ended")
                    }
                }
                if (state == Player.STATE_READY && pendingSeek >= 0) {
                    val pos = pendingSeek
                    pendingSeek = -1
                    p.seekTo(pos)
                }
                // نهاية الحلقة: نحفظها كمشاهدة وننتقل للحلقة التالية تلقائياً
                if (state == Player.STATE_ENDED && !PlayQueue.live) {
                    saveProgress()
                    if (PlayQueue.index < PlayQueue.entries.size - 1) zap(1)
                }
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                // قناة 4K على جهاز ما يدعمها: نحوّل لنسخة ثانية من نفس القناة (HD) بدل التعليق
                if (AUTO_SWITCH && PlayQueue.live && !tracks.isEmpty && Players.videoUnsupported(tracks)) {
                    val e = PlayQueue.current
                    if (e != null && unsupportedUrl != playingUrl) {
                        unsupportedUrl = playingUrl
                        p.stop()
                        lifecycleScope.launch {
                            // الروابط البديلة يمكن لسه ما انحسبت
                            if (altUrls.isEmpty()) altUrls = com.mytv.player.data.Backup.alternates(e)
                            if (PlayQueue.current != e) return@launch
                            if (altIndex + 1 < altUrls.size) {
                                altIndex++
                                playingUrl = altUrls[altIndex]; com.mytv.player.data.Downloads.playerUrl = playingUrl
                                retries = 0
                                Toast.makeText(this@PlayerActivity, R.string.quality_unsupported_switch, Toast.LENGTH_LONG).show()
                                p.setMediaItem(Players.mediaItem(playingUrl!!)); p.prepare(); p.playWhenReady = true
                            } else {
                                tvTitle.text = getString(R.string.quality_unsupported)
                                Toast.makeText(this@PlayerActivity, R.string.quality_unsupported, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
                // ترجمة تلقائية للأفلام والمسلسلات اللي ما فيها ترجمة
                if (!PlayQueue.live && !tracks.isEmpty) subs.autoLoad(p)
            }

            override fun onRenderedFirstFrame() {
                frameSeen = true
                hardRestarts = 0
                tvTitle.removeCallbacks(noFrameWatch)
            }

            override fun onPlayerError(error: PlaybackException) {
                // المباشر: ما نوقف، نعيد الاتصال تلقائياً
                if (PlayQueue.live) {
                    reconnect(if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) "behind" else "error")
                    if (retries < 6) return
                }
                Toast.makeText(
                    this@PlayerActivity,
                    getString(R.string.playback_error, error.errorCodeName),
                    Toast.LENGTH_LONG
                ).show()
            }
        })
        // أزرار ⏮ ⏭ في شريط التحكم تغيّر القناة / الحلقة
        playerView.player = wrapForZapping(p)
        player = p
        playCurrent()
        // على التابلت والجوال: نُظهر الأزرار في البداية حتى يعرف المستخدم مكانها
        if (hasTouch) playerView.showController()
    }

    private fun wrapForZapping(p: ExoPlayer): Player = object : ForwardingPlayer(p) {
        private fun multi() = PlayQueue.entries.size > 1
        private val zapCommands = intArrayOf(
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
        )
        override fun getAvailableCommands(): Player.Commands {
            val b = super.getAvailableCommands().buildUpon()
            if (multi()) b.addAll(*zapCommands)
            return b.build()
        }
        override fun isCommandAvailable(command: Int): Boolean =
            (multi() && command in zapCommands) || super.isCommandAvailable(command)
        override fun hasNextMediaItem() = multi() || super.hasNextMediaItem()
        override fun hasPreviousMediaItem() = multi() || super.hasPreviousMediaItem()
        override fun seekToNext() { if (multi()) zap(1) else super.seekToNext() }
        override fun seekToNextMediaItem() { if (multi()) zap(1) else super.seekToNextMediaItem() }
        override fun seekToPrevious() { if (multi()) zap(-1) else super.seekToPrevious() }
        override fun seekToPreviousMediaItem() { if (multi()) zap(-1) else super.seekToPreviousMediaItem() }
    }

    private fun setOverlayVisible(visible: Boolean) {
        btnBack.isVisible = visible
        zapButtons.isVisible = visible && PlayQueue.live && PlayQueue.entries.size > 1
        if (::btnSubs.isInitialized) btnSubs.isVisible = visible && !PlayQueue.live
        if (::btnMenu.isInitialized) btnMenu.isVisible = visible
        if (::btnCast.isInitialized) btnCast.isVisible = visible && hasTouch
        if (::btnMatch.isInitialized) btnMatch.isVisible = visible && PlayQueue.live && matchPanel?.isShown != true &&
            (MatchPanel.pending != null || PlayQueue.current?.let { MatchPanel.forChannel(it.title) } != null)
        if (::btnChannels.isInitialized) btnChannels.isVisible = visible && PlayQueue.live && PlayQueue.entries.size > 1
        if (::btnEpisodes.isInitialized) btnEpisodes.isVisible = visible && hasEpisodes() && !episodeStrip.isShown
    }

    // ---------------- المزيد من الحلقات ----------------

    private fun hasEpisodes() = !PlayQueue.live && PlayQueue.entries.size > 1

    /** أزرار التحكم اللي في النص (⟲ ⏯ ⟳) */
    private fun centerButtons(): List<View> = listOfNotNull(
        // أزرار ⟲10 و ⟳10 في Media3 اسمها exo_rew_with_amount / exo_ffwd_with_amount (وفي تصاميم ثانية exo_rew / exo_ffwd)
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_rew_with_amount)?.takeIf { it.isShown }
            ?: playerView.findViewById(androidx.media3.ui.R.id.exo_rew),
        playerView.findViewById(androidx.media3.ui.R.id.exo_play_pause),
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_ffwd_with_amount)?.takeIf { it.isShown }
            ?: playerView.findViewById(androidx.media3.ui.R.id.exo_ffwd))

    private fun focusPlayPause() {
        playerView.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)?.let { if (it.isShown) it.requestFocus() }
    }

    private fun epLabel(e: PlayQueue.Entry, i: Int): String =
        if (e.season != null && e.episode != null) "S${e.season}.E${e.episode}" else "E${i + 1}"

    private fun openEpisodes() {
        if (!hasEpisodes()) return
        val list = PlayQueue.entries
        val d = resources.displayMetrics.density
        episodeList.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(this, androidx.recyclerview.widget.RecyclerView.HORIZONTAL, false)
        episodeList.adapter = object : androidx.recyclerview.widget.RecyclerView.Adapter<androidx.recyclerview.widget.RecyclerView.ViewHolder>() {
            override fun getItemCount() = list.size
            override fun onCreateViewHolder(parent: android.view.ViewGroup, type: Int): androidx.recyclerview.widget.RecyclerView.ViewHolder {
                val card = android.widget.FrameLayout(parent.context).apply {
                    layoutParams = android.view.ViewGroup.MarginLayoutParams((190 * d).toInt(), (114 * d).toInt()).apply {
                        marginStart = (6 * d).toInt(); marginEnd = (6 * d).toInt()
                    }
                    setBackgroundResource(R.drawable.bg_ep_card)
                    isFocusable = true; isClickable = true
                    addView(android.widget.ImageView(parent.context).apply {
                        tag = "img"; scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                        val m = (3 * d).toInt()
                        layoutParams = android.widget.FrameLayout.LayoutParams(-1, -1).apply { setMargins(m, m, m, m) }
                    })
                    addView(android.widget.ImageView(parent.context).apply {
                        setImageResource(R.drawable.ic_play_circle); alpha = 0.9f
                        layoutParams = android.widget.FrameLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt(), android.view.Gravity.CENTER)
                    })
                    addView(TextView(parent.context).apply {
                        tag = "lbl"; setTextColor(0xFFFF6B6B.toInt()); textSize = 15f; setTypeface(typeface, android.graphics.Typeface.BOLD)
                        setShadowLayer(4f, 0f, 1f, 0xCC000000.toInt())
                        layoutParams = android.widget.FrameLayout.LayoutParams(-2, -2, android.view.Gravity.BOTTOM or android.view.Gravity.START).apply {
                            setMargins((10 * d).toInt(), 0, (10 * d).toInt(), (6 * d).toInt())
                        }
                    })
                }
                return object : androidx.recyclerview.widget.RecyclerView.ViewHolder(card) {}
            }
            override fun onBindViewHolder(h: androidx.recyclerview.widget.RecyclerView.ViewHolder, pos: Int) {
                val e = list[pos]
                val v = h.itemView as android.view.ViewGroup
                (v.findViewWithTag<TextView>("lbl")).text = (if (pos == PlayQueue.index) "▶ " else "") + epLabel(e, pos)
                v.isSelected = pos == PlayQueue.index
                val img = v.findViewWithTag<android.widget.ImageView>("img")
                val url = e.icon ?: e.series?.icon
                Images.load(img, url)
                v.setOnClickListener {
                    closeEpisodes()
                    if (pos != PlayQueue.index) { saveProgress(); PlayQueue.index = pos; playCurrent() }
                }
            }
        }
        episodeStrip.isVisible = true
        btnEpisodes.isVisible = false
        playerView.controllerShowTimeoutMs = 0          // ما يختفي وهو يختار حلقة
        playerView.showController()
        episodeList.scrollToPosition(PlayQueue.index)
        episodeList.post {
            (episodeList.findViewHolderForAdapterPosition(PlayQueue.index)?.itemView ?: episodeList.getChildAt(0))?.requestFocus()
        }
    }

    private fun closeEpisodes() {
        if (!::episodeStrip.isInitialized || !episodeStrip.isShown) return
        episodeStrip.isVisible = false
        playerView.controllerShowTimeoutMs = 5000
        playerView.showController()
        if (hasEpisodes()) btnEpisodes.isVisible = true
        focusPlayPause()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && ::btnBack.isInitialized) {
            // أي لمسة تُظهر زر الرجوع وأزرار القناة لمدة 4 ثوانٍ
            setOverlayVisible(true)
            btnBack.removeCallbacks(hideOverlay)
            btnBack.postDelayed(hideOverlay, 5000)
        }
        if (::gestures.isInitialized && gestures.onTouchEvent(ev)) return true
        return super.dispatchTouchEvent(ev)
    }

    private fun playCurrent() {
        val e = PlayQueue.current ?: return
        val p = player ?: return
        retries = 0
        tvTitle.removeCallbacks(stallWatch)
        frameSeen = false
        tvTitle.removeCallbacks(noFrameWatch)
        if (PlayQueue.live) tvTitle.postDelayed(noFrameWatch, 9_000)
        tvTitle.removeCallbacks(vodFrameWatch); vodChecks = 0; vodWarned = false
        if (!PlayQueue.live) tvTitle.postDelayed(vodFrameWatch, 12_000)
        com.mytv.player.data.PLog.add("play: ${e.title} · ${com.mytv.player.data.PLog.safeUrl(e.url)}")
        pendingSeek = -1
        playingUrl = e.url
        com.mytv.player.data.Downloads.playerUrl = e.url
        altUrls = emptyList()
        altIndex = -1
        val same = reusedUrl != null && reusedUrl == e.url && p.playbackState != Player.STATE_IDLE
        reusedUrl = null
        if (!same) {
            p.setMediaItem(Players.mediaItem(e.url))
            p.prepare()
        }
        p.playWhenReady = true
        showTitle(e.title)
        if (AUTO_SWITCH && PlayQueue.live) lifecycleScope.launch {
            // نأجّلها شوي عشان ما تزاحم بداية تشغيل القناة على الأجهزة الضعيفة
            kotlinx.coroutines.delay(4000)
            if (PlayQueue.current != e) return@launch
            val alts = com.mytv.player.data.Backup.alternates(e)
            if (PlayQueue.current == e) altUrls = alts
        }
        com.mytv.player.data.Panel.NowPlaying.set(e.title,
            if (PlayQueue.live) "live" else if (e.seriesKey != null) "series" else "movie", this)
        com.mytv.player.data.Panel.ping(this)
        askResume(e, p)
        tvTitle.removeCallbacks(saveTick)
        if (!PlayQueue.live && e.key != null) tvTitle.postDelayed(saveTick, 10_000)
    }

    private fun showTitle(title: String) {
        val pos = if (PlayQueue.live) "${PlayQueue.index + 1}/${PlayQueue.entries.size}  " else ""
        tvTitle.text = pos + title
        tvTitle.isVisible = true
        tvTitle.removeCallbacks(hideTitle)
        tvTitle.postDelayed(hideTitle, 5000)
    }

    private fun zap(delta: Int) {
        val size = PlayQueue.entries.size
        if (size <= 1) return
        hardRestarts = 0
        useSw = false
        saveProgress()
        if (PlayQueue.live) {
            PlayQueue.index = (PlayQueue.index + delta + size) % size   // القنوات تدور
        } else {
            val next = PlayQueue.index + delta                         // الحلقات لا تدور
            if (next !in 0 until size) return
            PlayQueue.index = next
        }
        playCurrent()
    }

    private fun openChannels() {
        if (PlayQueue.entries.size <= 1) return
        channels.show()
        ticker.setSuppressed(true)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // لوحة «وضع المباراة»: الرجوع يقفلها (والأسهم بين تبويباتها)
        if (matchPanel?.onKey(event) == true) return true
        // اللوحة مفتوحة: الأسهم وOK للوحة نفسها (مو تقليب القنوات)
        if (matchPanel?.isShown == true) return super.dispatchKeyEvent(event)
        // قائمة القنوات الجانبية مفتوحة: الأسهم تتحرك فيها، والرجوع يقفلها
        if (::channels.isInitialized && channels.isShown) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (event.action == KeyEvent.ACTION_UP) { channels.hide(); ticker.setSuppressed(controllerVisible) }
                return true
            }
            channels.touch()
            if (event.keyCode == KeyEvent.KEYCODE_CHANNEL_UP || event.keyCode == KeyEvent.KEYCODE_CHANNEL_DOWN) return true
            return super.dispatchKeyEvent(event)
        }
        // شريط «المزيد من الحلقات» مفتوح: الأسهم بين الحلقات، والرجوع أو فوق يقفله
        if (::episodeStrip.isInitialized && episodeStrip.isShown) {
            if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (event.action == KeyEvent.ACTION_UP) closeEpisodes()
                return true
            }
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && event.action == KeyEvent.ACTION_DOWN) {
                val f = currentFocus
                if (f == null || episodeList.findContainingItemView(f) != null) { closeEpisodes(); return true }
            }
            return super.dispatchKeyEvent(event)
        }
        // أفلام ومسلسلات وشريط التحكم ظاهر: الأسهم تتنقل بين ⟲ ⏯ ⟳ (و ⌄ للحلقات)
        if (!PlayQueue.live && event.action == KeyEvent.ACTION_DOWN && playerView.isControllerFullyVisible) {
            val f = currentFocus
            val center = centerButtons()
            if (f != null && f in center) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        // نتنقل بين الثلاثة بالترتيب الظاهر على الشاشة
                        val sorted = center.filter { it.isShown }.sortedBy { val l = IntArray(2); it.getLocationOnScreen(l); l[0] }
                        val i = sorted.indexOf(f)
                        val j = if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) i + 1 else i - 1
                        val to = sorted.getOrNull(j)
                        if (to != null) to.requestFocus()
                        else {
                            // ما فيه زر بهالاتجاه: نقدّم/نرجّع 10 ثواني مباشرة
                            seekBy(if (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 10_000 else -10_000)
                        }
                        playerView.showController()
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> if (hasEpisodes() && btnEpisodes.isShown) {
                        btnEpisodes.requestFocus(); playerView.showController(); return true
                    }
                }
            } else if (f === btnEpisodes) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_DOWN -> { openEpisodes(); return true }
                    KeyEvent.KEYCODE_DPAD_UP -> { focusPlayPause(); playerView.showController(); return true }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> { playerView.showController(); return true }
                }
            }
        }
        // المباشر: OK = قائمة القنوات، ضغطة مطوّلة على OK = الخيارات (للريموتات اللي ما فيها زر قائمة)
        if (PlayQueue.live && !playerView.isControllerFullyVisible &&
            event.keyCode in intArrayOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                if (event.repeatCount == 0) okPending = true
                else if (okPending) { okPending = false; showOptions() }
                return true
            }
            if (event.action == KeyEvent.ACTION_UP && okPending) {
                okPending = false
                if (PlayQueue.entries.size > 1) openChannels() else showOptions()
                return true
            }
        }
        if (PlayQueue.live && event.action == KeyEvent.ACTION_DOWN && !playerView.isControllerFullyVisible) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_CHANNEL_UP -> { zap(-1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> { zap(1); return true }
                // سهم يمين = القناة التالية، سهم يسار = القناة السابقة (من الريموت مباشرة)
                KeyEvent.KEYCODE_DPAD_RIGHT -> { zap(1); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> { zap(-1); return true }
                // زر الترجيع ◀◀ في الريموت = إعادة آخر دقيقتين (الهدف)
                KeyEvent.KEYCODE_MEDIA_REWIND -> { replayGoal(); return true }
            }
        }
        // زر الترجمة في الريموت (CC أو الأصفر)
        if (!PlayQueue.live && event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode in intArrayOf(KeyEvent.KEYCODE_CAPTIONS, KeyEvent.KEYCODE_PROG_YELLOW)) {
            player?.let { subs.show(it) }; return true
        }
        // زر القائمة ☰ في الريموت = خيارات المشغّل (الصوت، الإعادة، الدليل، الشاشة المتعددة)
        // بعض الريموتات ترسل الزر عند الرفع بس — نقبله بالحالتين مرة وحدة
        if (event.keyCode in intArrayOf(KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_GUIDE, KeyEvent.KEYCODE_PROG_BLUE, KeyEvent.KEYCODE_SETTINGS)) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                menuDown = true
                if (event.keyCode == KeyEvent.KEYCODE_GUIDE && PlayQueue.live) openGuide() else showOptions()
            } else if (event.action == KeyEvent.ACTION_UP) {
                if (!menuDown) { if (event.keyCode == KeyEvent.KEYCODE_GUIDE && PlayQueue.live) openGuide() else showOptions() }
                menuDown = false
            }
            return true
        }
        // مسلسل/فيلم: التقديم والتأخير من الريموت دائماً (حتى لو شريط التحكم ظاهر)،
        // عشان بعض الشاشات تحرك التحديد بين الأزرار بدل ما تقدّم. ضغطة مطوّلة = أسرع.
        if (!PlayQueue.live && event.action == KeyEvent.ACTION_DOWN) {
            val top = currentFocus?.let { f -> (::btnBack.isInitialized && f === btnBack) || (::btnSubs.isInitialized && f === btnSubs) || (::btnMenu.isInitialized && f === btnMenu) ||
                (playerView.isControllerFullyVisible && (f in centerButtons() || f === btnEpisodes)) } == true
            val step = when {
                event.repeatCount >= 15 -> 60_000L
                event.repeatCount >= 5 -> 30_000L
                else -> 10_000L
            }
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (!top) { seekBy(-step); playerView.showController(); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (!top) { seekBy(step); playerView.showController(); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-30_000); playerView.showController(); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(30_000); playerView.showController(); return true }
            }
        }
        // مسلسل/فيلم: أي زر في الريموت يُظهر شريط الوقت حتى لو اختفى
        if (!PlayQueue.live && event.action == KeyEvent.ACTION_DOWN && !playerView.isControllerFullyVisible) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(-10_000); playerView.showController(); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(10_000); playerView.showController(); return true }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_INFO -> {
                    playerView.showController(); return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // ---------------- خيارات المشغّل ----------------

    private fun showOptions() {
        val p = player ?: return
        val e = PlayQueue.current ?: return
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        labels += "🔊  " + getString(R.string.audio_track); actions += { chooseAudio(p) }
        if (!PlayQueue.live) { labels += "💬  " + getString(R.string.subs_button); actions += { subs.show(p) } }
        if (PlayQueue.live) {
            if (e.archive > 0 && e.key?.startsWith("L:") == true) {
                // بعد هدف بدقائق: خيار الإعادة أول القائمة
                val recentGoal = System.currentTimeMillis() - goalAt < 5 * 60_000
                labels.add(if (recentGoal) 0 else labels.size, (if (recentGoal) "⚽⏪  " else "⏪  ") + getString(R.string.replay_last))
                actions.add(if (recentGoal) 0 else actions.size, { replayGoal() })
                labels += "⟲  " + getString(R.string.catchup); actions += { Catchup.show(this, e) }
            }
            if (PlayQueue.entries.size > 1) { labels += "☰  " + getString(R.string.channels_list); actions += { openChannels() } }
            labels += "📅  " + getString(R.string.tv_guide); actions += { openGuide() }
            if (PlayQueue.entries.size > 1) { labels += "▦  " + getString(R.string.multiview); actions += { openMultiView() } }
        }
        if (PlayQueue.live) { labels += "📊  " + getString(R.string.mp_title); actions += { openMatchMode() } }
        labels += "📺  " + getString(R.string.cast_title); actions += { castToTv() }
        if (PlayQueue.live && com.mytv.player.data.Downloads.enabled) {
            if (com.mytv.player.data.Downloads.isRecording(this)) {
                labels += "⏹  " + getString(R.string.rec_stop)
                actions += { com.mytv.player.data.Downloads.stopRecording(); Toast.makeText(this, R.string.rec_stopped, Toast.LENGTH_LONG).show() }
            } else { labels += "⏺  " + getString(R.string.rec_start); actions += { startRecording(e) } }
        }
        if (pipSupported()) { labels += "🗗  " + getString(R.string.pip); actions += { enterPip() } }
        val pr = App.instance.prefs
        labels += "⏱  " + getString(R.string.controls_time) + ": " + getString(R.string.n_seconds, pr.controlsSec)
        actions += {
            val opts = intArrayOf(2, 3, 5, 8)
            pr.controlsSec = opts[(opts.indexOf(pr.controlsSec) + 1).mod(opts.size)]
            playerView.controllerShowTimeoutMs = pr.controlsSec * 1000
            Toast.makeText(this, getString(R.string.controls_time) + ": " + getString(R.string.n_seconds, pr.controlsSec), Toast.LENGTH_SHORT).show()
        }
        val S = com.mytv.player.data.Scores
        labels += "⚽  " + getString(R.string.ticker_setting) + ": " + S.modeLabel(this)
        actions += { S.chooseMode(this) { ticker.setSuppressed(controllerVisible) } }
        labels += "🎤  " + getString(R.string.voice)
        actions += { startVoice() }
        AlertDialog.Builder(this).setTitle(e.title)
            .setItems(labels.toTypedArray()) { _, w -> actions[w]() }
            .show()
    }

    /** إرسال القناة/الفيلم الحالي لتطبيقنا على الشاشة (نفس الواي فاي) */
    // ===================== وضع المباراة =====================
    private fun openMatchMode() {
        lifecycleScope.launch {
            com.mytv.player.data.Scores.fetch()
            val title = PlayQueue.current?.title.orEmpty()
            // أحدث نسخة من المباراة اللي جاي منها من صفحة الرياضة، وإلا مباراة القناة
            val m = MatchPanel.pending?.let { p -> com.mytv.player.data.Scores.matches.firstOrNull { it.id == p.id } ?: p }
                ?: MatchPanel.forChannel(title)
            if (m != null) { showMatch(m); return@launch }
            // ما عرفنا مباراة القناة: نعرض مباريات اليوم يختار منها
            val now = System.currentTimeMillis() / 1000
            val list = com.mytv.player.data.Scores.matches
                .filter { it.state == "in" || (it.state == "pre" && it.start - now < 3 * 3600) || (it.state == "post" && now - it.start < 4 * 3600) }
                .sortedBy { if (it.state == "in") 0 else if (it.state == "pre") 1 else 2 }
            if (list.isEmpty()) { Toast.makeText(this@PlayerActivity, R.string.mp_none, Toast.LENGTH_LONG).show(); return@launch }
            AlertDialog.Builder(this@PlayerActivity).setTitle(R.string.mp_pick)
                .setItems(list.map { (if (it.state == "in") "🔴 " else "") + "${it.home} ${it.home_score ?: ""} - ${it.away_score ?: ""} ${it.away}" }.toTypedArray()) { _, w ->
                    showMatch(list[w])
                }.setNegativeButton(android.R.string.cancel, null).show()
        }
    }

    private fun showMatch(m: SportsActivity.Match) {
        val root = playerView.parent as? android.widget.FrameLayout ?: return
        val mp = matchPanel ?: MatchPanel(this, root, playerView).also { matchPanel = it }
        mp.show(m)
        playerView.hideController()
        setOverlayVisible(false)
    }

    // ===================== التسجيل =====================
    private fun startRecording(e: PlayQueue.Entry) {
        val opts = intArrayOf(30, 60, 90, 120, 0)
        val names = opts.map { if (it == 0) getString(R.string.rec_until_stop) else getString(R.string.rec_minutes, it) }.toTypedArray()
        AlertDialog.Builder(this).setTitle(R.string.rec_how_long)
            .setItems(names) { _, w ->
                val ok = com.mytv.player.data.Downloads.record(this, e.title, playingUrl ?: e.url, e.icon, opts[w])
                Toast.makeText(this, if (ok) R.string.rec_started else R.string.rec_failed, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        Toast.makeText(this, R.string.rec_note, Toast.LENGTH_LONG).show()
    }

    // ===================== الصورة داخل الصورة =====================
    private fun pipSupported() = android.os.Build.VERSION.SDK_INT >= 26 &&
        packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun enterPip() {
        if (!pipSupported() || android.os.Build.VERSION.SDK_INT < 26) return
        val vs = player?.videoSize
        val ratio = if (vs != null && vs.width > 0 && vs.height > 0)
            android.util.Rational(vs.width, vs.height).let { r ->
                // أندرويد يرفض النسب المتطرفة
                val f = r.toFloat(); if (f < 0.42f || f > 2.39f) android.util.Rational(16, 9) else r
            } else android.util.Rational(16, 9)
        runCatching {
            enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().setAspectRatio(ratio).build())
        }
    }

    /** طلع المستخدم من التطبيق (زر الرئيسية) والفيديو شغّال ⇒ يكمل بنافذة صغيرة */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (App.instance.prefs.pipAuto && player?.isPlaying == true) enterPip()
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        if (!::playerView.isInitialized) return
        if (inPip) { playerView.hideController(); playerView.useController = false; ticker.setSuppressed(true) }
        else { playerView.useController = true; ticker.setSuppressed(controllerVisible) }
    }

    private fun castToTv() {
        val p = player ?: return
        val pos = if (PlayQueue.live) 0L else p.currentPosition.coerceAtLeast(0)
        Cast.pickAndSend(this, pos) {
            // نوقف البث في الجوال عشان ما يحسب اتصالين على الاشتراك
            p.playWhenReady = false
            p.stop()
            finish()
        }
    }

    /** اختيار الصوت / الدبلجة، ونحفظ اللغة المختارة للمرات الجاية */
    private fun chooseAudio(p: ExoPlayer) {
        data class T(val group: androidx.media3.common.Tracks.Group, val index: Int, val label: String, val lang: String?)
        val list = ArrayList<T>()
        for (g in p.currentTracks.groups) {
            if (g.type != androidx.media3.common.C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until g.length) {
                if (!g.isTrackSupported(i)) continue
                val f = g.getTrackFormat(i)
                val lang = f.language?.takeIf { it.isNotBlank() && it != "und" }
                val name = lang?.let { java.util.Locale(it).getDisplayLanguage(java.util.Locale.getDefault()).ifBlank { it } }
                    ?: getString(R.string.audio_n, list.size + 1)
                val extra = listOfNotNull(f.label?.takeIf { it.isNotBlank() && it != name },
                    f.channelCount.takeIf { it > 0 }?.let { if (it >= 6) "5.1" else if (it == 2) "Stereo" else null }).joinToString(" · ")
                list += T(g, i, if (extra.isEmpty()) name else "$name  ($extra)", lang)
            }
        }
        if (list.isEmpty()) { Toast.makeText(this, R.string.audio_none, Toast.LENGTH_SHORT).show(); return }
        val sel = list.indexOfFirst { it.group.isTrackSelected(it.index) }
        AlertDialog.Builder(this).setTitle(R.string.audio_track)
            .setSingleChoiceItems(list.map { it.label }.toTypedArray(), sel) { d, w ->
                val t = list[w]
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setOverrideForType(androidx.media3.common.TrackSelectionOverride(t.group.mediaTrackGroup, t.index))
                    .apply { t.lang?.let { setPreferredAudioLanguage(it) } }
                    .build()
                App.instance.prefs.audioLang = t.lang
                d.dismiss()
            }.show()
    }

    private fun openGuide() {
        GuideActivity.open(this, PlayQueue.entries, PlayQueue.index)
    }

    private fun openMultiView() {
        MultiViewActivity.open(this, PlayQueue.entries, PlayQueue.index)
        finish()
    }

    private var seekWarned = false
    private fun seekBy(ms: Long) {
        val p = player ?: return
        if (p.playbackState != Player.STATE_IDLE && !p.isCurrentMediaItemSeekable) {
            // السيرفر ما يسمح بالتنقل داخل هذا الملف
            if (!seekWarned) { seekWarned = true; android.widget.Toast.makeText(this, R.string.seek_unsupported, android.widget.Toast.LENGTH_SHORT).show() }
            return
        }
        val dur = p.duration
        var t = p.currentPosition + ms
        if (dur > 0 && dur != androidx.media3.common.C.TIME_UNSET) t = t.coerceAtMost(dur - 1000)
        p.seekTo(t.coerceAtLeast(0))
    }
}


/** يمرّر نسخة من بيانات المشغّل للتسجيل (بدون اتصال ثاني بالسيرفر) */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class RecTapFactory(private val up: androidx.media3.datasource.DataSource.Factory) : androidx.media3.datasource.DataSource.Factory {
    override fun createDataSource(): androidx.media3.datasource.DataSource = RecTap(up.createDataSource())
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class RecTap(private val up: androidx.media3.datasource.DataSource) : androidx.media3.datasource.DataSource {
    private var tap = false
    override fun addTransferListener(l: androidx.media3.datasource.TransferListener) = up.addTransferListener(l)
    override fun open(spec: androidx.media3.datasource.DataSpec): Long {
        val n = up.open(spec)
        tap = com.mytv.player.data.Downloads.tapWants(up.uri ?: spec.uri)
        return n
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = up.read(buffer, offset, length)
        if (tap && n > 0) com.mytv.player.data.Downloads.tapWrite(buffer, offset, n)
        return n
    }
    override fun getUri(): android.net.Uri? = up.uri
    override fun getResponseHeaders(): Map<String, List<String>> = up.responseHeaders
    override fun close() { tap = false; up.close() }
}
