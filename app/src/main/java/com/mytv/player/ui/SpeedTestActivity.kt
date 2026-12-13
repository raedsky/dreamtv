package com.mytv.player.ui

import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.google.gson.JsonParser
import com.mytv.player.App
import com.mytv.player.R
import com.mytv.player.data.Themes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/** اختبار سرعة النت (مثل Speedtest): البنق + التنزيل + الرفع + اسم شركة الاتصالات */
class SpeedTestActivity : BaseActivity() {

    private companion object {
        const val CF = "https://speed.cloudflare.com"
        const val DL_SEC = 10_000L
        const val UL_SEC = 8_000L
    }

    private val client: OkHttpClient by lazy {
        App.http.newBuilder().cache(null)
            .connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private lateinit var big: TextView
    private lateinit var phase: TextView
    private lateinit var bar: ProgressBar
    private lateinit var vPing: TextView
    private lateinit var vDown: TextView
    private lateinit var vUp: TextView
    private lateinit var isp: TextView
    private lateinit var btn: TextView
    private var job: Job? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(size: Float, bold: Boolean = false, color: Int = 0xFFFFFFFF.toInt()) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun stat(label: String): Pair<LinearLayout, TextView> {
        val v = text(24f, true)
        v.text = "—"
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            tag = "panel"
            setPadding(dp(12), dp(12), dp(12), dp(12))
            addView(text(13f, color = 0xB3FFFFFF.toInt()).apply { this.text = label })
            addView(v)
        }
        return box to v
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(20), dp(24), dp(24))
        }
        val back = text(16f).apply {
            text = "‹  " + getString(R.string.speed_test)
            gravity = Gravity.CENTER_VERTICAL or Gravity.START
            tag = "btn"; isFocusable = true; isClickable = true
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { finish() }
        }
        col.addView(back, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.START })

        big = text(64f, true).apply { text = "0.0" }
        col.addView(big, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        col.addView(text(16f, color = 0xB3FFFFFF.toInt()).apply { text = "Mbps" })
        phase = text(15f, color = Themes.current.accent).apply { text = getString(R.string.speed_ready) }
        col.addView(phase, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; progress = 0; tag = "progress" }
        col.addView(bar, LinearLayout.LayoutParams(-1, dp(6)).apply { topMargin = dp(12); leftMargin = dp(40); rightMargin = dp(40) })

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val (p, pv) = stat("📶  " + getString(R.string.speed_ping) + " (ms)")
        val (d, dv) = stat("⬇  " + getString(R.string.speed_download) + " (Mbps)")
        val (u, uv) = stat("⬆  " + getString(R.string.speed_upload) + " (Mbps)")
        vPing = pv; vDown = dv; vUp = uv
        listOf(p, d, u).forEach { row.addView(it, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(6), 0, dp(6), 0) }) }
        col.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(22) })

        isp = text(15f, color = 0xD9FFFFFF.toInt()).apply { text = "🏢  …"; tag = "panel"; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        col.addView(isp, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14); leftMargin = dp(6); rightMargin = dp(6) })

        btn = text(18f, true).apply {
            text = "▶  " + getString(R.string.speed_start)
            tag = "btn"; isFocusable = true; isClickable = true
            setPadding(dp(36), dp(12), dp(36), dp(12))
            setOnClickListener { run() }
        }
        col.addView(btn, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(20); gravity = Gravity.CENTER_HORIZONTAL })

        val root = ScrollView(this).apply { tag = "bg"; isFillViewport = true; addView(col) }
        setContentView(root)
        ThemeUi.apply(root)
        btn.requestFocus()
        loadIsp()
        run()
    }

    private fun fmt(v: Double) = String.format(Locale.US, if (v >= 100) "%.0f" else "%.1f", v)

    /** اسم شركة النت + المدينة (من Cloudflare، وبديل ipwho.is) */
    private fun loadIsp() = lifecycleScope.launch {
        val info = withContext(Dispatchers.IO) {
            runCatching {
                client.newCall(Request.Builder().url("$CF/meta").build()).execute().use { r ->
                    val o = JsonParser.parseString(r.body!!.string()).asJsonObject
                    Triple(o.get("asOrganization")?.asString, listOfNotNull(o.get("city")?.asString, o.get("country")?.asString).joinToString(", "), o.get("clientIp")?.asString)
                }
            }.getOrNull()?.takeIf { !it.first.isNullOrBlank() } ?: runCatching {
                client.newCall(Request.Builder().url("https://ipwho.is/").build()).execute().use { r ->
                    val o = JsonParser.parseString(r.body!!.string()).asJsonObject
                    Triple(o.getAsJsonObject("connection")?.get("isp")?.asString,
                        listOfNotNull(o.get("city")?.asString, o.get("country_code")?.asString).joinToString(", "), o.get("ip")?.asString)
                }
            }.getOrNull()
        }
        isp.text = if (info == null) "🏢  " + getString(R.string.speed_isp) + ": —"
        else "🏢  " + getString(R.string.speed_isp) + ": " + (info.first ?: "—") +
            (if (info.second.isNotBlank()) "\n📍  " + info.second else "") + (info.third?.let { "   ·   IP: $it" } ?: "")
    }

    private fun run() {
        if (job?.isActive == true) return
        job = lifecycleScope.launch {
            btn.isEnabled = false; btn.alpha = 0.5f
            vPing.text = "—"; vDown.text = "—"; vUp.text = "—"; big.text = "0.0"; bar.progress = 0
            try {
                phase.text = getString(R.string.speed_ping) + "…"
                val ping = withContext(Dispatchers.IO) { ping() }
                vPing.text = ping?.toString() ?: "—"
                if (ping == null) { phase.text = getString(R.string.speed_error); return@launch }

                phase.text = "⬇  " + getString(R.string.speed_download) + "…"
                val down = measure(DL_SEC, 4) { counter, until -> downloadLoop(counter, until) }
                vDown.text = fmt(down)
                com.mytv.player.data.NetMode.onSpeed(down.toDouble())

                phase.text = "⬆  " + getString(R.string.speed_upload) + "…"
                val up = measure(UL_SEC, 3) { counter, until -> uploadLoop(counter, until) }
                vUp.text = fmt(up)

                big.text = fmt(down)
                bar.progress = 100
                phase.text = "✔  " + getString(R.string.speed_done)
            } catch (_: Exception) {
                phase.text = getString(R.string.speed_error)
            } finally {
                btn.isEnabled = true; btn.alpha = 1f
                btn.text = "↻  " + getString(R.string.speed_again)
            }
        }
    }

    private fun ping(): Long? {
        val times = ArrayList<Long>()
        repeat(6) {
            runCatching {
                val t0 = SystemClock.elapsedRealtime()
                client.newCall(Request.Builder().url("$CF/__down?bytes=0").build()).execute().use { it.body?.bytes() }
                times += SystemClock.elapsedRealtime() - t0
            }
        }
        if (times.isEmpty()) return null
        if (times.size > 1) times.removeAt(0)   // أول طلب فيه فتح الاتصال
        return times.sorted()[times.size / 2]
    }

    /** يشغّل عدة اتصالات متوازية، ويحدّث الرقم الكبير كل 250ms، ويرجع السرعة (Mbps) */
    private suspend fun measure(ms: Long, streams: Int, work: suspend (AtomicLong, Long) -> Unit): Double = coroutineScope {
        val counter = AtomicLong(0)
        val start = SystemClock.elapsedRealtime()
        val until = start + ms
        val ui = launch {
            while (isActive) {
                delay(250)
                val el = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1)
                big.text = fmt(counter.get() * 8.0 / el / 1000.0)
                bar.progress = (el * 100 / ms).toInt().coerceIn(0, 100)
            }
        }
        (1..streams).map { async(Dispatchers.IO) { runCatching { work(counter, until) } } }.awaitAll()
        ui.cancel()
        val el = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1)
        counter.get() * 8.0 / el / 1000.0
    }

    private fun downloadLoop(counter: AtomicLong, until: Long) {
        val buf = ByteArray(64 * 1024)
        while (SystemClock.elapsedRealtime() < until) {
            client.newCall(Request.Builder().url("$CF/__down?bytes=50000000").build()).execute().use { r ->
                val inp = r.body?.byteStream() ?: return
                while (SystemClock.elapsedRealtime() < until) {
                    val n = inp.read(buf); if (n < 0) break
                    counter.addAndGet(n.toLong())
                }
            }
        }
    }

    private fun uploadLoop(counter: AtomicLong, until: Long) {
        val chunk = ByteArray(64 * 1024) { (it % 251).toByte() }
        val size = 20L * 1024 * 1024
        while (SystemClock.elapsedRealtime() < until) {
            val body = object : RequestBody() {
                override fun contentType() = "application/octet-stream".toMediaType()
                override fun contentLength() = size
                override fun writeTo(sink: BufferedSink) {
                    var sent = 0L
                    while (sent < size) {
                        if (SystemClock.elapsedRealtime() >= until) throw java.io.IOException("time")
                        val n = minOf(chunk.size.toLong(), size - sent).toInt()
                        sink.write(chunk, 0, n); sink.flush()
                        sent += n; counter.addAndGet(n.toLong())
                    }
                }
            }
            runCatching { client.newCall(Request.Builder().url("$CF/__up").post(body).build()).execute().close() }
        }
    }

    override fun onDestroy() {
        job?.cancel()
        super.onDestroy()
    }
}
