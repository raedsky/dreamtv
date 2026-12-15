package com.mytv.player.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.mytv.player.App
import com.mytv.player.R
import java.io.BufferedInputStream
import java.lang.ref.WeakReference
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * التحكم من الجوال: التلفزيون يشغّل صفحة صغيرة على الشبكة المحلية ويعرض QR،
 * والجوال يفتحها ويصير ريموت (أسهم، OK، رجوع، القنوات، الصوت) + خانة بحث بالكتابة.
 */
object RemoteControl {
    private const val PORT = 8765
    private val main = Handler(Looper.getMainLooper())
    private var server: ServerSocket? = null
    private var top: WeakReference<Activity>? = null
    private var started = 0
    // رمز سري عشوائي داخل الـQR: بدونه الخادم يرفض أي أمر (10 خانات ≈ 50 بت)
    @Volatile private var token: String = newToken()
    private fun newToken(): String {
        val a = "abcdefghjkmnpqrstuvwxyz23456789"; val r = SecureRandom()
        return (1..10).map { a[r.nextInt(a.length)] }.joinToString("")
    }
    /** محاولات برمز غلط: بعد 20 محاولة نغيّر الرمز (أي أحد يخمّن يرجع من الصفر) */
    private val badTries = java.util.concurrent.atomic.AtomicInteger(0)
    /** أقصى عدد اتصالات بنفس الوقت (حماية من إغراق الجهاز بالطلبات) */
    private val active = java.util.concurrent.atomic.AtomicInteger(0)
    private var hooked = false

    /** نتابع الشاشة الظاهرة (الأوامر تروح لها)، ونقفل الخادم لما التطبيق يروح للخلفية */
    private fun hook(app: Application) {
        if (hooked) return
        hooked = true
        started = 1   // الشاشة الحالية شغالة قبل ما نبدأ المتابعة
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { top = WeakReference(a) }
            override fun onActivityStarted(a: Activity) { started++ }
            override fun onActivityStopped(a: Activity) {
                started = (started - 1).coerceAtLeast(0)
                if (started == 0) stop()
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityPaused(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
    }

    private fun ip(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }?.hostAddress
    }.getOrNull()

    private fun start(): Int? {
        server?.let { if (!it.isClosed) return it.localPort }
        // نسمع على عنوان الشبكة المنزلية فقط (مو على كل الواجهات)
        val lan = runCatching { java.net.InetAddress.getByName(ip() ?: return null) }.getOrNull() ?: return null
        val ss = runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(lan, PORT)) } }.getOrNull()
            ?: runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(lan, 0)) } }.getOrNull() ?: return null
        server = ss
        thread(name = "remote-http", isDaemon = true) {
            while (!ss.isClosed) {
                val s = runCatching { ss.accept() }.getOrNull() ?: break
                if (active.incrementAndGet() > 8) { active.decrementAndGet(); runCatching { s.close() }; continue }
                thread(isDaemon = true) {
                    try { runCatching { handle(s) }; runCatching { s.close() } } finally { active.decrementAndGet() }
                }
            }
        }
        return ss.localPort
    }

    fun stop() { runCatching { server?.close() }; server = null }

    /** QR صغير للشاشة الرئيسية (يشغّل الخادم) — null لو الجهاز بدون شبكة */
    fun homeQr(act: Activity): Bitmap? {
        hook(act.application)
        top = WeakReference(act)
        val port = start() ?: return null
        val ip = ip() ?: return null
        return qr("http://$ip:$port/?k=$token", 300)
    }

    /** نافذة الـ QR على التلفزيون */
    fun show(act: AppCompatActivity) {
        hook(act.application)
        top = WeakReference(act)
        val port = start()
        val ip = ip()
        if (port == null || ip == null) {
            android.widget.Toast.makeText(act, R.string.remote_no_network, android.widget.Toast.LENGTH_LONG).show(); return
        }
        val url = "http://$ip:$port/?k=$token"
        val d = act.resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(20), px(14), px(20), px(6))
        }
        box.addView(ImageView(act).apply {
            setImageBitmap(qr(url, 512)); setBackgroundColor(Color.WHITE); setPadding(px(6), px(6), px(6), px(6))
        }, LinearLayout.LayoutParams(px(200), px(200)))
        box.addView(TextView(act).apply {
            text = act.getString(R.string.remote_scan); textSize = 15f; gravity = Gravity.CENTER
            setPadding(0, px(12), 0, px(4))
        })
        box.addView(TextView(act).apply {
            text = url; textSize = 13f; gravity = Gravity.CENTER; setTextIsSelectable(true); alpha = 0.7f
        })
        AlertDialog.Builder(act).setTitle("📱  " + act.getString(R.string.remote_title)).setView(box)
            .setPositiveButton(android.R.string.ok, null).show()
    }

    private fun qr(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val px = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m[x, y]) Color.BLACK else Color.WHITE
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }

    // ---------------- الخادم ----------------

    private fun handle(s: Socket) {
        s.soTimeout = 8000
        val inp = BufferedInputStream(s.getInputStream())
        val line = readLine(inp) ?: return
        var hdrs = 0
        while (true) { val h = readLine(inp) ?: break; if (h.isEmpty() || ++hdrs > 60) break }
        val target = line.split(' ').getOrNull(1) ?: "/"
        val path = target.substringBefore('?')
        val q = target.substringAfter('?', "").split('&').filter { it.contains('=') }
            .associate { it.substringBefore('=') to runCatching { URLDecoder.decode(it.substringAfter('='), "UTF-8") }.getOrDefault("") }
        if (!java.security.MessageDigest.isEqual((q["k"] ?: "").toByteArray(), token.toByteArray())) {
            if (badTries.incrementAndGet() >= 20) {
                badTries.set(0); token = newToken()   // QR الجديد يطلع أول ما ترجع للرئيسية
            }
            runCatching { Thread.sleep(400) }   // يبطّئ التخمين
            reply(s, 403, "text/plain", "forbidden"); return
        }
        badTries.set(0)
        when (path) {
            "/" -> reply(s, 200, "text/html; charset=utf-8", page())
            "/k" -> { val ok = command(q["c"].orEmpty()); reply(s, 200, "application/json", if (ok) "{\"ok\":true}" else "{\"ok\":false}") }
            "/t" -> {
                val text = q["q"].orEmpty().trim().take(200)
                val a = top?.get() as? AppCompatActivity
                if (text.isNotEmpty() && a != null) main.post { if (!a.isFinishing) Voice.handle(a, listOf(text)) }
                reply(s, 200, "application/json", "{\"ok\":${text.isNotEmpty() && a != null}}")
            }
            else -> reply(s, 404, "text/plain", "not found")
        }
    }

    private fun command(c: String): Boolean {
        val ctx: Context = App.instance
        val key = when (c) {
            "up" -> KeyEvent.KEYCODE_DPAD_UP; "down" -> KeyEvent.KEYCODE_DPAD_DOWN
            "left" -> KeyEvent.KEYCODE_DPAD_LEFT; "right" -> KeyEvent.KEYCODE_DPAD_RIGHT
            "ok" -> KeyEvent.KEYCODE_DPAD_CENTER; "back" -> KeyEvent.KEYCODE_BACK
            "menu" -> KeyEvent.KEYCODE_MENU; "play" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "rew" -> KeyEvent.KEYCODE_MEDIA_REWIND; "ff" -> KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
            "chup" -> KeyEvent.KEYCODE_CHANNEL_UP; "chdn" -> KeyEvent.KEYCODE_CHANNEL_DOWN
            else -> null
        }
        if (key != null) {
            // نافذة الأوامر الصوتية (تطبيق Google) فوق الشاشة: ما نقدر نرسل لها أزرار ⇒ الرجوع يقفلها
            val a = top?.get()
            if (c == "back" && a is BaseActivity && a.voiceOpen) { closeOverlay(a); return true }
            if (a == null) return false
            // نرسل الزر للشاشة مباشرة (يشتغل في التلفزيون والتابلت والجوال، بدون صلاحيات خاصة)
            main.post { press(a, key) }
            return true
        }
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        when (c) {
            "volup" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "voldn" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            "mute" -> am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
            "home" -> {
                val a = top?.get() ?: return false
                main.post {
                    a.startActivity(Intent(a, HomeActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
                }
            }
            else -> return false
        }
        return true
    }

    /** ضغطة زر داخل الشاشة: لو الشاشة ما استخدمته (أسهم/OK) نحرّك التركيز بأنفسنا */
    /** كل نوافذ التطبيق المفتوحة (الشاشة + أي قائمة أو نافذة منبثقة فوقها) */
    private fun windowRoots(): List<android.view.View> = runCatching {
        val c = Class.forName("android.view.WindowManagerGlobal")
        val g = c.getMethod("getInstance").invoke(null)
        val f = c.getDeclaredField("mViews").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        (f.get(g) as? List<android.view.View>).orEmpty().toList()
    }.getOrDefault(emptyList())

    /**
     * النافذة اللي المفروض تستقبل الزر: لو فيه قائمة أو نافذة (مثل قائمة الخيارات في المشغّل)
     * مفتوحة فوق الشاشة، الأزرار تروح لها هي — مو للشاشة اللي تحتها.
     */
    private fun targetRoot(a: Activity): android.view.View {
        val decor = a.window.decorView
        // النوافذ التابعة لهذي الشاشة بس (الشاشة نفسها + قوائمها ونوافذها المنبثقة)، ونتجاهل التنبيهات العائمة
        // بس النوافذ اللي تستقبل أزرار (الشاشة، القوائم، النوافذ المنبثقة) — مو التنبيهات العائمة أو الشرائط
        val roots = windowRoots().filter { v ->
            if (!v.isAttachedToWindow || !v.isShown) return@filter false
            val lp = v.layoutParams as? android.view.WindowManager.LayoutParams ?: return@filter false
            val focusable = lp.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE == 0
            val appWin = lp.type in 1..99 || lp.type in 1000..1999
            focusable && appWin && (v === decor || (lp.token != null && (lp.token === (decor.layoutParams as? android.view.WindowManager.LayoutParams)?.token || lp.token === decor.windowToken)))
        }
        return roots.lastOrNull { it.hasWindowFocus() }
            ?: roots.lastOrNull { it !== decor && (it.layoutParams as android.view.WindowManager.LayoutParams).type in 1..99 }
            ?: decor
    }

    private fun press(a: Activity, code: Int) {
        if (a.isFinishing) return
        val root = targetRoot(a)
        // الجوال/التابلت يكون «وضع اللمس» فما يبين التحديد: نطلع منه عشان الأسهم تحرّك التحديد
        val isArrowOrOk = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN ||
            code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT || code == KeyEvent.KEYCODE_DPAD_CENTER
        if (isArrowOrOk && root.isInTouchMode) {
            val f = root.findFocus()
                ?: (root as? android.view.ViewGroup)?.getFocusables(android.view.View.FOCUS_DOWN)?.firstOrNull()
            if (f != null) {
                f.requestFocusFromTouch()
                // أول ضغطة سهم في وضع اللمس تكفي لإظهار التحديد
                if (code != KeyEvent.KEYCODE_DPAD_CENTER && root.findFocus() != null && f is android.widget.AbsListView) return
            }
        }
        val t = android.os.SystemClock.uptimeMillis()
        val handled = root.dispatchKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0))
        root.dispatchKeyEvent(KeyEvent(t, android.os.SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0))
        if (handled) return
        val dir = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> android.view.View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> android.view.View.FOCUS_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> android.view.View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> android.view.View.FOCUS_RIGHT
            else -> null
        }
        val cur = root.findFocus()
        when {
            dir != null -> {
                val next = cur?.focusSearch(dir)
                    ?: if (cur == null) (root as? android.view.ViewGroup)?.getFocusables(android.view.View.FOCUS_DOWN)?.firstOrNull() else null
                next?.requestFocusFromTouch()
            }
            code == KeyEvent.KEYCODE_DPAD_CENTER -> cur?.performClick()
            code == KeyEvent.KEYCODE_BACK && root === a.window.decorView ->
                (a as? androidx.activity.ComponentActivity)?.onBackPressedDispatcher?.onBackPressed()
        }
    }

    /** يقفل أي نافذة فوق شاشتنا (مثل نافذة المايك) ويرجّع الشاشة نفسها */
    private fun closeOverlay(a: Activity) {
        main.post {
            runCatching {
                a.startActivity(Intent(a, a.javaClass)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
            }
        }
    }

    private fun reply(s: Socket, code: Int, type: String, body: String) {
        val b = body.toByteArray(Charsets.UTF_8)
        val status = when (code) { 200 -> "OK"; 403 -> "Forbidden"; else -> "Not Found" }
        val o = s.getOutputStream()
        o.write(("HTTP/1.1 $code $status\r\nContent-Type: $type\r\nContent-Length: ${b.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
        o.write(b); o.flush()
    }

    private fun readLine(i: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = i.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 4096) return null
            sb.append(c.toChar())
        }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")

    private fun page(): String {
        val c = App.instance
        val rtl = c.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        val name = esc(c.getString(R.string.app_name))
        return """<!doctype html><html dir="${if (rtl) "rtl" else "ltr"}"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,user-scalable=no"><title>$name</title>
<style>
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;background:#07040f;color:#fff;font-family:system-ui,sans-serif;display:flex;flex-direction:column;align-items:center;padding:18px 14px 30px;gap:16px;user-select:none}
h1{margin:4px 0 0;font-size:20px}
.pad{display:grid;grid-template-columns:repeat(3,84px);grid-template-rows:repeat(3,84px);gap:8px}
button{border:0;border-radius:18px;background:#1b1430;color:#fff;font-size:26px;font-weight:700;min-height:56px;cursor:pointer;touch-action:manipulation}
button:active{background:#7c3aed;transform:scale(.96)}
.ok{background:linear-gradient(135deg,#3b82f6,#c026d3);font-size:20px;border-radius:50%}
.row{display:grid;grid-template-columns:repeat(4,1fr);gap:8px;width:100%;max-width:360px}
.row button{font-size:22px}
form{display:flex;gap:8px;width:100%;max-width:360px}
input{flex:1;min-width:0;border-radius:14px;border:1px solid #3a2f55;background:#120c1f;color:#fff;font-size:17px;padding:14px}
form button{font-size:16px;padding:0 18px}
.st{font-size:12px;opacity:.6;min-height:14px}
</style></head><body>
<h1>📱 $name</h1>
<form id="f"><input id="q" placeholder="${esc(c.getString(R.string.remote_search_hint))}" autocomplete="off"><button>${esc(c.getString(R.string.remote_send))}</button></form>
<div class="pad">
<span></span><button data-c="up" aria-label="up">▲</button><span></span>
<button data-c="${if (rtl) "right" else "left"}" aria-label="${if (rtl) "right" else "left"}">${if (rtl) "▶" else "◀"}</button><button class="ok" data-c="ok">OK</button><button data-c="${if (rtl) "left" else "right"}" aria-label="${if (rtl) "left" else "right"}">${if (rtl) "◀" else "▶"}</button>
<span></span><button data-c="down" aria-label="down">▼</button><span></span>
</div>
<div class="row"><button data-c="back" aria-label="back">↩</button><button data-c="home" aria-label="home">⌂</button><button data-c="menu" aria-label="menu">☰</button><button data-c="play" aria-label="play">⏯</button></div>
<div class="row"><button data-c="rew" aria-label="rewind">⏪</button><button data-c="chup" aria-label="channel up">CH+</button><button data-c="chdn" aria-label="channel down">CH−</button><button data-c="ff" aria-label="forward">⏩</button></div>
<div class="row"><button data-c="voldn" aria-label="volume down">🔉</button><button data-c="mute" aria-label="mute">🔇</button><button data-c="volup" aria-label="volume up">🔊</button><span></span></div>
<div class="st" id="st"></div>
<script>
var K=new URLSearchParams(location.search).get('k')||'',st=document.getElementById('st');
function go(p){fetch(p+(p.indexOf('?')<0?'?':'&')+'k='+encodeURIComponent(K)).then(function(r){st.textContent=r.ok?'':'✕'}).catch(function(){st.textContent='✕'});}
document.querySelectorAll('[data-c]').forEach(function(b){b.addEventListener('click',function(){if(navigator.vibrate)navigator.vibrate(15);go('/k?c='+b.dataset.c)})});
document.getElementById('f').addEventListener('submit',function(e){e.preventDefault();var q=document.getElementById('q');if(!q.value.trim())return;go('/t?q='+encodeURIComponent(q.value));q.value='';q.blur()});
</script></body></html>"""
    }
}
