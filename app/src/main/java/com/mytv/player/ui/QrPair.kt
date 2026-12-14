package com.mytv.player.ui

import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.google.gson.Gson
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.mytv.player.App
import com.mytv.player.PanelConfig
import com.mytv.player.R
import com.mytv.player.data.Panel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/**
 * إضافة الاشتراك بمسح QR: التلفزيون يعرض كود، العميل يفتحه بالجوال ويكتب البيانات،
 * والتطبيق يستلمها ويضيف الاشتراك تلقائياً.
 */
class QrPair(private val act: BaseActivity, private val onData: (server: String, user: String, pass: String, name: String) -> Unit) {

    companion object {
        /** الكود ما له فايدة على الجوال (ما ينمسح من نفس الجهاز) */
        fun usable(act: android.app.Activity): Boolean {
            if (!PanelConfig.enabled) return false
            val pm = act.packageManager
            val isTv = (act.getSystemService(android.content.Context.UI_MODE_SERVICE) as? android.app.UiModeManager)?.currentModeType ==
                android.content.res.Configuration.UI_MODE_TYPE_TELEVISION ||
                pm.hasSystemFeature("android.software.leanback") || !pm.hasSystemFeature("android.hardware.touchscreen")
            return when (DeviceMode.get(act)) {
                DeviceMode.PHONE -> false
                DeviceMode.TV, DeviceMode.TABLET -> true
                else -> isTv || act.resources.configuration.smallestScreenWidthDp >= 600
            }
        }
    }
    private data class NewResp(val ok: Boolean = false, val code: String? = null, val expires: Int = 600)
    private data class Data(val kind: String? = null, val server: String? = null, val user: String? = null, val pass: String? = null, val name: String? = null)
    private data class PollResp(val ok: Boolean = false, val status: String? = null, val data: Data? = null)

    private val dp = act.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()
    private lateinit var img: ImageView
    private lateinit var tvCode: TextView
    private lateinit var tvUrl: TextView
    private var job: Job? = null

    private fun base() = PanelConfig.API_URL.substringBeforeLast('/') + "/pair.php"

    /** يبني مربع الـ QR (يُضاف بجانب خانات الإدخال) */
    fun view(): LinearLayout {
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            tag = "box"
            setPadding(px(18), px(18), px(18), px(18))
        }
        box.addView(TextView(act).apply {
            text = "📱  " + act.getString(R.string.qr_title)
            setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        img = ImageView(act).apply { setBackgroundColor(Color.WHITE); setPadding(px(6), px(6), px(6), px(6)) }
        box.addView(img, LinearLayout.LayoutParams(px(176), px(176)).apply { topMargin = px(12) })
        tvCode = TextView(act).apply {
            setTextColor(0xFFFFC94D.toInt()); textSize = 22f; gravity = Gravity.CENTER
            letterSpacing = 0.12f; setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
            textDirection = android.view.View.TEXT_DIRECTION_LTR
        }
        box.addView(tvCode, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })
        tvUrl = TextView(act).apply {
            setTextColor(0xB3FFFFFF.toInt()); textSize = 12f; gravity = Gravity.CENTER
            text = act.getString(R.string.qr_hint)
        }
        box.addView(tvUrl, LinearLayout.LayoutParams(px(200), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
        return box
    }

    fun start() {
        job?.cancel()
        job = act.lifecycleScope.launch {
            while (isActive) {
                val (mac, key) = Panel.deviceIds(act)
                val code = withContext(Dispatchers.IO) {
                    runCatching {
                        val url = base().toHttpUrlOrNull()!!.newBuilder().addQueryParameter("act", "new")
                            .addQueryParameter("mac", mac).addQueryParameter("dkey", key).build()
                        App.http.newCall(Request.Builder().url(url).build()).execute().use {
                            Gson().fromJson(it.body?.string(), NewResp::class.java)
                        }
                    }.getOrNull()
                }
                if (code?.code == null) {
                    tvCode.text = ""; tvUrl.text = act.getString(R.string.qr_offline)
                    delay(15_000); continue
                }
                val link = base() + "?c=" + code.code + "&l=" + App.instance.lang()
                img.setImageBitmap(qr(link, px(170)))
                tvCode.text = code.code.chunked(4).joinToString("-")
                tvUrl.text = act.getString(R.string.qr_hint) + "\n" + base().removePrefix("https://").removePrefix("http://")
                // ننتظر الجوال (كل 3 ثواني) حتى ينتهي الكود ثم نجدده
                val until = System.currentTimeMillis() + (code.expires - 15) * 1000L
                while (isActive && System.currentTimeMillis() < until) {
                    delay(3000)
                    val r = withContext(Dispatchers.IO) {
                        runCatching {
                            val url = base().toHttpUrlOrNull()!!.newBuilder().addQueryParameter("act", "poll")
                                .addQueryParameter("code", code.code).addQueryParameter("mac", mac).addQueryParameter("dkey", key).build()
                            App.http.newCall(Request.Builder().url(url).build()).execute().use {
                                Gson().fromJson(it.body?.string(), PollResp::class.java)
                            }
                        }.getOrNull()
                    }
                    if (r?.status == "expired") break
                    val d = r?.data
                    if (r?.status == "done" && d != null && !d.user.isNullOrBlank() && !d.pass.isNullOrBlank()) {
                        onData(d.server.orEmpty(), d.user, d.pass, d.name.orEmpty())
                        return@launch
                    }
                }
            }
        }
    }

    fun stop() { job?.cancel() }

    private fun qr(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val px = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m[x, y]) Color.BLACK else Color.WHITE
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }
}
