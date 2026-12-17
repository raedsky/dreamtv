package com.mytv.player.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.gson.Gson
import com.mytv.player.App
import com.mytv.player.R
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * «إرسال للشاشة»: الجوال يرسل القناة/الفيلم اللي يشغّله لتطبيقنا على الشاشة (نفس شبكة الواي فاي).
 * - الشاشة: سيرفر صغير + إعلان على الشبكة (NSD) ما دام التطبيق مفتوح.
 * - الجوال: يبحث عن الشاشات، يختار وحدة، ويرسل الرابط + مكان المشاهدة.
 * أول مرة من كل جوال: الشاشة تسأل «سماح؟» ويتذكّر.
 */
object Cast {
    private const val TYPE = "_dreamtv._tcp."
    /** منفذ ثابت للشاشة: لو الراوتر يحجب البحث التلقائي (mDNS) نلقاها بفحص الشبكة مباشرة */
    private const val PORT = 8766
    private val main = Handler(Looper.getMainLooper())
    private val gson = Gson()

    data class Item(val title: String = "", val url: String = "", val key: String? = null, val icon: String? = null,
                    val archive: Int = 0, val subQuery: String? = null, val season: Int? = null, val episode: Int? = null,
                    val seriesKey: String? = null)
    data class Payload(val v: Int = 1, val from: String = "", val fromName: String = "", val live: Boolean = false,
                       val pos: Long = 0, val index: Int = 0, val list: List<Item> = emptyList())
    data class Target(val name: String, val host: String, val port: Int, val id: String)

    // ============ الشاشة (المستقبِل) ============
    private var server: ServerSocket? = null
    private var reg: NsdManager.RegistrationListener? = null

    fun myId(ctx: Context): String = com.mytv.player.data.Panel.deviceIds(ctx).first

    fun myName(): String {
        val m = (Build.MODEL ?: "").trim()
        val b = (Build.MANUFACTURER ?: "").trim().replaceFirstChar { it.uppercase() }
        return (if (m.startsWith(b, true)) m else "$b $m").trim().ifEmpty { "TV" }
    }

    @Synchronized
    fun startReceiver(ctx: Context) {
        startRelayPoll(ctx.applicationContext)
        if (server != null) return
        val app = ctx.applicationContext
        try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            try { ss.bind(InetSocketAddress(PORT)) } catch (_: Throwable) { ss.close(); return startReceiverAny(app) }
            server = ss
            Thread({ acceptLoop(app, ss) }, "cast-srv").apply { isDaemon = true }.start()
            val info = NsdServiceInfo().apply {
                serviceName = myName()
                serviceType = TYPE
                port = ss.localPort
                try { setAttribute("id", myId(app)) } catch (_: Throwable) {}
            }
            val l = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(i: NsdServiceInfo) {}
                override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
                override fun onServiceUnregistered(i: NsdServiceInfo) {}
                override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
            }
            (app.getSystemService(Context.NSD_SERVICE) as NsdManager)
                .registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
            reg = l
        } catch (_: Throwable) { stopReceiver(ctx) }
    }

    /** المنفذ الثابت مشغول: نشتغل على أي منفذ (البحث التلقائي بس) */
    private fun startReceiverAny(app: Context) {
        try {
            val ss = ServerSocket(); ss.reuseAddress = true; ss.bind(InetSocketAddress(0))
            server = ss
            Thread({ acceptLoop(app, ss) }, "cast-srv").apply { isDaemon = true }.start()
            val info = NsdServiceInfo().apply {
                serviceName = myName(); serviceType = TYPE; port = ss.localPort
                try { setAttribute("id", myId(app)) } catch (_: Throwable) {}
            }
            val l = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(i: NsdServiceInfo) {}
                override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
                override fun onServiceUnregistered(i: NsdServiceInfo) {}
                override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
            }
            (app.getSystemService(Context.NSD_SERVICE) as NsdManager).registerService(info, NsdManager.PROTOCOL_DNS_SD, l)
            reg = l
        } catch (_: Throwable) { stopReceiver(app) }
    }

    @Synchronized
    fun stopReceiver(ctx: Context) {
        stopRelayPoll()
        try { reg?.let { (ctx.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager).unregisterService(it) } } catch (_: Throwable) {}
        reg = null
        try { server?.close() } catch (_: Throwable) {}
        server = null
    }

    private fun acceptLoop(app: Context, ss: ServerSocket) {
        while (!ss.isClosed) {
            val s = try { ss.accept() } catch (_: Throwable) { break }
            Thread({ handle(app, s) }, "cast-req").apply { isDaemon = true }.start()
        }
    }

    private fun handle(app: Context, s: Socket) {
        s.use { sock ->
            try {
                sock.soTimeout = 8000
                val inp = BufferedInputStream(sock.getInputStream())
                val head = readLine(inp) ?: return
                var len = 0
                while (true) {
                    val l = readLine(inp) ?: break
                    if (l.isEmpty()) break
                    if (l.startsWith("content-length:", true)) len = l.substringAfter(':').trim().toIntOrNull() ?: 0
                }
                val path = head.split(' ').getOrNull(1) ?: "/"
                val reply: String = when {
                    path.startsWith("/hello") -> gson.toJson(mapOf("ok" to true, "name" to myName(), "id" to myId(app)))
                    path.startsWith("/play") && len in 1..2_000_000 -> {
                        val buf = ByteArray(len); var off = 0
                        while (off < len) { val n = inp.read(buf, off, len - off); if (n < 0) break; off += n }
                        val raw = gson.fromJson(String(buf, 0, off, Charsets.UTF_8), Payload::class.java)
                        // نقبل روابط البث فقط (http/https) — ما نسمح بفتح ملفات الجهاز أو روابط غريبة
                        val ok = raw?.list.orEmpty().filter { safeUrl(it.url) }.take(5000)
                        val p = raw?.copy(list = ok, index = raw.index.coerceIn(0, (ok.size - 1).coerceAtLeast(0)))
                        if (p == null || p.list.isEmpty()) gson.toJson(mapOf("ok" to false))
                        else gson.toJson(mapOf("ok" to true, "pending" to receive(app, p)))
                    }
                    else -> gson.toJson(mapOf("ok" to false))
                }
                val body = reply.toByteArray(Charsets.UTF_8)
                sock.getOutputStream().apply {
                    write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray())
                    write(body); flush()
                }
            } catch (_: Throwable) {}
        }
    }

    private fun readLine(i: BufferedInputStream): String? {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = i.read()
            if (c < 0) return if (b.size() == 0) null else b.toString("UTF-8")
            if (c == '\n'.code) return b.toString("UTF-8").trimEnd('\r')
            b.write(c)
            if (b.size() > 8192) return b.toString("UTF-8")
        }
    }

    private fun safeUrl(u: String?): Boolean {
        val l = u?.trim()?.lowercase() ?: return false
        return l.startsWith("http://") || l.startsWith("https://")
    }

    /** نافذة سماح وحدة بس بنفس الوقت (ما نخلي أحد يغرق الشاشة بالنوافذ) */
    @Volatile private var asking = false

    private fun allowed(app: Context): MutableSet<String> =
        app.getSharedPreferences("cast", Context.MODE_PRIVATE).getStringSet("ok", emptySet()).orEmpty().toMutableSet()

    /** يرجّع true إذا ينتظر موافقة صاحب الشاشة */
    private fun receive(app: Context, p: Payload): Boolean {
        val ok = allowed(app).contains(p.from)
        main.post {
            val act = App.instance.resumed
            if (ok) { play(app, act, p); return@post }
            if (act == null || act.isFinishing || asking) return@post
            asking = true
            val title = p.list.getOrNull(p.index)?.title ?: ""
            AlertDialog.Builder(act)
                .setOnDismissListener { asking = false }
                .setTitle(R.string.cast_allow_title)
                .setMessage(act.getString(R.string.cast_allow_msg, p.fromName.ifBlank { "📱" }, title))
                .setPositiveButton(R.string.cast_allow) { _, _ ->
                    val set = allowed(app); set += p.from
                    app.getSharedPreferences("cast", Context.MODE_PRIVATE).edit().putStringSet("ok", set).apply()
                    play(app, App.instance.resumed ?: act, p)
                }
                .setNegativeButton(R.string.cast_deny, null)
                .show()
        }
        return !ok
    }

    private fun play(app: Context, act: Activity?, p: Payload) {
        val entries = p.list.map {
            PlayQueue.Entry(it.title, it.url, key = it.key, seriesKey = it.seriesKey, subQuery = it.subQuery,
                season = it.season, episode = it.episode, icon = it.icon, archive = it.archive)
        }
        if (act is PlayerActivity) act.finish()
        PlayQueue.set(entries, p.index, p.live)
        PlayQueue.castStart = if (p.live) -1 else p.pos
        val i = Intent(app, PlayerActivity::class.java)
        if (act != null && !act.isFinishing && act !is PlayerActivity) act.startActivity(i)
        else app.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ============ الجوال (المرسِل) ============

    @SuppressLint("MissingPermission")
    fun discover(ctx: Context, timeoutMs: Long, done: (List<Target>) -> Unit) {
        val app = ctx.applicationContext
        val nsd = app.getSystemService(Context.NSD_SERVICE) as NsdManager
        val me = myId(app)
        val found = LinkedHashMap<String, Target>()
        val queue = ArrayDeque<NsdServiceInfo>()
        var resolving = false
        var finished = false
        val lock = try {
            (app.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("dreamtv-cast").apply { setReferenceCounted(false); acquire() }
        } catch (_: Throwable) { null }

        fun next() {
            if (resolving || finished) return
            val s = queue.removeFirstOrNull() ?: return
            resolving = true
            @Suppress("DEPRECATION")
            nsd.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, e: Int) { main.post { resolving = false; next() } }
                override fun onServiceResolved(i: NsdServiceInfo) {
                    main.post {
                        resolving = false
                        val id = try { i.attributes["id"]?.let { String(it) } } catch (_: Throwable) { null } ?: i.serviceName
                        @Suppress("DEPRECATION") val host = i.host?.hostAddress
                        if (host != null && id != me) found[id] = Target(i.serviceName, host, i.port, id)
                        next()
                    }
                }
            })
        }

        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onServiceFound(s: NsdServiceInfo) { main.post { queue.addLast(s); next() } }
            override fun onServiceLost(s: NsdServiceInfo) {}
        }
        try { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, l) } catch (_: Throwable) {}
        // بنفس الوقت: نفحص أجهزة الشبكة على المنفذ الثابت (يشتغل حتى لو الراوتر يحجب mDNS)
        scan(me, timeoutMs - 400) { t -> main.post { if (!finished && found.values.none { it.host == t.host }) found[t.id] = t } }
        main.postDelayed({
            finished = true
            try { nsd.stopServiceDiscovery(l) } catch (_: Throwable) {}
            try { lock?.release() } catch (_: Throwable) {}
            done(found.values.toList())
        }, timeoutMs)
    }

    /** عناوين الجوال على الشبكة المحلية — الواي فاي/الإيثرنت أولاً (مو بيانات الجوال) */
    private fun lanIps(): List<java.net.Inet4Address> = try {
        java.net.NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .sortedBy { n -> val nm = n.name.lowercase(); if (nm.startsWith("wlan") || nm.startsWith("eth") || nm.startsWith("ap")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<java.net.Inet4Address>().filter { it.isSiteLocalAddress }
            .distinctBy { it.hostAddress }
    } catch (_: Throwable) { emptyList() }

    /** يفحص 254 عنوان بالشبكة المحلية (/24) على منفذ الشاشة ويسأل /hello */
    private fun scan(me: String, budgetMs: Long, hit: (Target) -> Unit) {
        val mine = lanIps()
        if (mine.isEmpty()) return
        Thread {
            val pool = java.util.concurrent.Executors.newFixedThreadPool(48)
            val end = System.currentTimeMillis() + budgetMs
            for (a in mine.take(3)) {
                val b = a.address
                val own = (b[3].toInt() and 0xff)
                for (i in 1..254) {
                    if (i == own) continue
                    val host = "${b[0].toInt() and 0xff}.${b[1].toInt() and 0xff}.${b[2].toInt() and 0xff}.$i"
                    pool.execute {
                        if (System.currentTimeMillis() > end) return@execute
                        try {
                            Socket().use { so -> so.connect(InetSocketAddress(host, PORT), 400) }
                            val c = URL("http://$host:$PORT/hello").openConnection() as HttpURLConnection
                            c.connectTimeout = 600; c.readTimeout = 1200
                            val txt = c.inputStream.bufferedReader().use { it.readText() }
                            c.disconnect()
                            @Suppress("UNCHECKED_CAST")
                            val m = gson.fromJson(txt, Map::class.java) as Map<String, Any?>
                            val id = m["id"]?.toString().orEmpty()
                            if (m["ok"] == true && id.isNotEmpty() && id != me)
                                hit(Target(m["name"]?.toString() ?: host, host, PORT, id))
                        } catch (_: Throwable) {}
                    }
                }
            }
            pool.shutdown()
        }.apply { isDaemon = true }.start()
    }

    /** يرسل للشاشة في خيط جانبي؛ النتيجة: null = فشل، true = ينتظر الموافقة، false = بدأ التشغيل */
    fun send(t: Target, p: Payload, done: (Boolean?) -> Unit) {
        Thread {
            val r: Boolean? = try {
                val c = URL("http://${t.host}:${t.port}/play").openConnection() as HttpURLConnection
                c.connectTimeout = 5000; c.readTimeout = 8000
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(gson.toJson(p).toByteArray(Charsets.UTF_8)) }
                val txt = c.inputStream.bufferedReader().use { it.readText() }
                c.disconnect()
                @Suppress("UNCHECKED_CAST")
                val m = gson.fromJson(txt, Map::class.java) as Map<String, Any?>
                if (m["ok"] == true) (m["pending"] == true) else null
            } catch (_: Throwable) { null }
            main.post { done(r) }
        }.start()
    }

    /** زر «إرسال للشاشة» في المشغّل */
    fun pickAndSend(act: PlayerActivity, positionMs: Long, onSent: () -> Unit) {
        val wait = AlertDialog.Builder(act).setTitle(R.string.cast_title)
            .setMessage(R.string.cast_searching).setNegativeButton(android.R.string.cancel, null).show()
        discover(act, 5000) { list ->
            if (!wait.isShowing || act.isFinishing) return@discover
            wait.dismiss()
            if (list.isEmpty()) {
                // ما لقينا الشاشة على الشبكة (الراوتر يعزل الأجهزة / شبكتين): نرسل عن طريق اللوحة بكود الشاشة
                val b = AlertDialog.Builder(act).setTitle(R.string.cast_title).setMessage(R.string.cast_none)
                    .setNegativeButton(android.R.string.cancel, null)
                if (relayOn()) b.setPositiveButton(R.string.cast_code_btn) { _, _ -> askCode(act, positionMs, onSent) }
                b.show()
                return@discover
            }
            val names = list.map { "📺  " + it.name } + (if (relayOn()) listOf("🔢  " + act.getString(R.string.cast_code_btn)) else emptyList())
            AlertDialog.Builder(act).setTitle(R.string.cast_choose)
                .setItems(names.toTypedArray()) { _, w ->
                    if (w < list.size) doSend(act, list[w], positionMs, onSent) else askCode(act, positionMs, onSent)
                }
                .setNegativeButton(android.R.string.cancel, null).show()
        }
    }

    private fun payloadFor(act: Activity, positionMs: Long): Payload? {
        val all = PlayQueue.entries
        if (all.isEmpty()) return null
        val from = (PlayQueue.index - 200).coerceAtLeast(0)
        val to = (from + 400).coerceAtMost(all.size)
        val slice = all.subList(from, to).map {
            Item(it.title, it.url, it.key, it.icon, it.archive, it.subQuery, it.season, it.episode, it.seriesKey)
        }
        return Payload(from = myId(act), fromName = myName(), live = PlayQueue.live,
            pos = positionMs, index = PlayQueue.index - from, list = slice)
    }

    // ============ الإرسال عن طريق اللوحة (كود الشاشة) ============

    private fun relayOn() = com.mytv.player.PanelConfig.enabled
    private fun relayBase() = com.mytv.player.PanelConfig.API_URL.substringBefore('?').substringBeforeLast('/')

    /** كود الشاشة = آخر 6 خانات من الـ MAC (يظهر في الصفحة الرئيسية للشاشة) */
    fun myCode(ctx: Context): String = myId(ctx).replace(":", "").takeLast(6).uppercase()

    private fun token(key: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest("cast:$key".toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }.take(32)

    private fun authQs(ctx: Context): String {
        val (mac, key) = com.mytv.player.data.Panel.deviceIds(ctx)
        fun e(x: String) = java.net.URLEncoder.encode(x, "UTF-8")
        return "mac=${e(mac)}&dkey=${e(key)}"
    }

    private fun askCode(act: PlayerActivity, positionMs: Long, onSent: () -> Unit) {
        val sp = act.getSharedPreferences("cast", Context.MODE_PRIVATE)
        val et = android.widget.EditText(act).apply {
            setText(sp.getString("code", "")); setSelection(text.length)
            hint = "A1B2C3"; isSingleLine = true; textSize = 26f; gravity = android.view.Gravity.CENTER
            textDirection = android.view.View.TEXT_DIRECTION_LTR
            filters = arrayOf(android.text.InputFilter.LengthFilter(6), android.text.InputFilter.AllCaps())
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        }
        val pad = (20 * act.resources.displayMetrics.density).toInt()
        val box = android.widget.FrameLayout(act).apply { setPadding(pad, pad / 2, pad, 0); addView(et) }
        AlertDialog.Builder(act).setTitle(R.string.cast_code_title).setMessage(R.string.cast_code_msg).setView(box)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.cast_send) { _, _ ->
                val code = et.text.toString().uppercase().filter { it in '0'..'9' || it in 'A'..'F' }
                if (code.length != 6) { Toast.makeText(act, R.string.cast_code_bad, Toast.LENGTH_LONG).show(); return@setPositiveButton }
                sp.edit().putString("code", code).apply()
                val p = payloadFor(act, positionMs) ?: return@setPositiveButton
                Toast.makeText(act, act.getString(R.string.cast_sending, code), Toast.LENGTH_SHORT).show()
                sendRelay(act, code, p) { err ->
                    if (act.isFinishing) return@sendRelay
                    when (err) {
                        null -> { Toast.makeText(act, act.getString(R.string.cast_relay_sent, code), Toast.LENGTH_LONG).show(); onSent() }
                        "code", "ambiguous", "self" -> Toast.makeText(act, R.string.cast_code_bad, Toast.LENGTH_LONG).show()
                        else -> Toast.makeText(act, R.string.cast_failed, Toast.LENGTH_LONG).show()
                    }
                }
            }.show()
    }

    /** يرسل عن طريق اللوحة — done(null) = تم، وإلا رمز الخطأ */
    private fun sendRelay(ctx: Context, code: String, p: Payload, done: (String?) -> Unit) {
        val app = ctx.applicationContext
        Thread {
            val err: String? = try {
                val body = gson.toJson(p).toRequestBody("application/json; charset=utf-8".toMediaType())
                val req = okhttp3.Request.Builder().url("${relayBase()}/cast.php?a=push&to=$code&${authQs(app)}").post(body).build()
                App.http.newCall(req).execute().use { r ->
                    @Suppress("UNCHECKED_CAST")
                    val m = gson.fromJson(r.body?.string().orEmpty(), Map::class.java) as? Map<String, Any?>
                    if (m?.get("ok") == true) null else (m?.get("error")?.toString() ?: "net")
                }
            } catch (_: Throwable) { "net" }
            main.post { done(err) }
        }.start()
    }

    // الشاشة: تفحص ملفها على اللوحة كل 5 ثواني (ملف ثابت صغير، ما يضغط السيرفر)
    @Volatile private var pollOn = false
    private var pollThread: Thread? = null

    @Synchronized
    private fun startRelayPoll(app: Context) {
        if (!relayOn() || pollOn) return
        // الجوالات ما تستقبل: الفحص بس على الشاشات والبوكسات (نخفف على السيرفر)
        val pm = app.packageManager
        val tv = pm.hasSystemFeature("android.software.leanback") || !pm.hasSystemFeature("android.hardware.touchscreen")
        if (!tv) return
        pollOn = true
        val key = com.mytv.player.data.Panel.deviceIds(app).second
        val url = "${relayBase()}/castq/${token(key)}.json"
        pollThread = Thread({
            while (pollOn) {
                try {
                    val hit = App.http.newCall(okhttp3.Request.Builder().url("$url?t=${System.currentTimeMillis() / 1000}")
                        .header("Cache-Control", "no-cache").build()).execute().use { it.code == 200 }
                    if (hit) {
                        val txt = App.http.newCall(okhttp3.Request.Builder()
                            .url("${relayBase()}/cast.php?a=pull&${authQs(app)}").build()).execute().use { it.body?.string() }
                        val o = com.google.gson.JsonParser.parseString(txt.orEmpty()).asJsonObject
                        val pj = o.get("p")
                        if (pj != null && pj.isJsonObject) {
                            val raw = gson.fromJson(pj, Payload::class.java)
                            val ok = raw?.list.orEmpty().filter { safeUrl(it.url) }.take(5000)
                            if (raw != null && ok.isNotEmpty())
                                receive(app, raw.copy(list = ok, index = raw.index.coerceIn(0, ok.size - 1)))
                        }
                    }
                } catch (_: Throwable) {}
                try { Thread.sleep(5000) } catch (_: InterruptedException) { break }
            }
        }, "cast-relay").apply { isDaemon = true; start() }
    }

    @Synchronized
    private fun stopRelayPoll() {
        pollOn = false
        try { pollThread?.interrupt() } catch (_: Throwable) {}
        pollThread = null
    }

    private fun doSend(act: PlayerActivity, t: Target, positionMs: Long, onSent: () -> Unit) {
        val all = PlayQueue.entries
        if (all.isEmpty()) return
        // المباشر: نرسل القنوات حول الحالية عشان يقدر يقلّب بالريموت (بحد أقصى 400)
        val from = (PlayQueue.index - 200).coerceAtLeast(0)
        val to = (from + 400).coerceAtMost(all.size)
        val slice = all.subList(from, to).map {
            Item(it.title, it.url, it.key, it.icon, it.archive, it.subQuery, it.season, it.episode, it.seriesKey)
        }
        val p = Payload(from = myId(act), fromName = myName(), live = PlayQueue.live,
            pos = positionMs, index = PlayQueue.index - from, list = slice)
        Toast.makeText(act, act.getString(R.string.cast_sending, t.name), Toast.LENGTH_SHORT).show()
        send(t, p) { r ->
            if (act.isFinishing) return@send
            when (r) {
                null -> Toast.makeText(act, R.string.cast_failed, Toast.LENGTH_LONG).show()
                true -> { Toast.makeText(act, act.getString(R.string.cast_pending, t.name), Toast.LENGTH_LONG).show(); onSent() }
                false -> { Toast.makeText(act, act.getString(R.string.cast_done, t.name), Toast.LENGTH_LONG).show(); onSent() }
            }
        }
    }
}
