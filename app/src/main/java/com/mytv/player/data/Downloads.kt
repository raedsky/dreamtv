package com.mytv.player.data

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.mytv.player.App
import java.io.File
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** تنزيل الأفلام والحلقات للمشاهدة بدون إنترنت (عبر DownloadManager في أندرويد) */
object Downloads {

    data class Item(
        val key: String,            // نفس مفتاح المشاهدة (عشان يكمل من نفس المكان)
        val title: String,
        val poster: String? = null,
        val kind: String = "movie", // movie / episode
        val seriesKey: String? = null,
        val dmId: Long = -1,
        val file: String = "",      // مسار ملف، أو content:// لمجلد مختار في الفلاش
        val added: Long = System.currentTimeMillis(),
        val done: Boolean = false
    )

    data class Status(val state: Int, val done: Long, val total: Long) {
        val percent get() = if (total > 0) (done * 100 / total).toInt() else 0
        val finished get() = state == DownloadManager.STATUS_SUCCESSFUL
        val failed get() = state == DownloadManager.STATUS_FAILED
    }

    private val gson = Gson()
    private fun sp(ctx: Context) = ctx.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private fun dm(ctx: Context) = ctx.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager

    /** اللوحة تقدر توقف الميزة */
    var enabled = true

    fun list(ctx: Context): MutableList<Item> =
        runCatching { gson.fromJson<MutableList<Item>>(sp(ctx).getString("items", "[]"), object : TypeToken<MutableList<Item>>() {}.type) }
            .getOrNull() ?: mutableListOf()

    private fun save(ctx: Context, items: List<Item>) = sp(ctx).edit().putString("items", gson.toJson(items)).apply()

    fun find(ctx: Context, key: String) = list(ctx).firstOrNull { it.key == key }

    // ===== مكان التنزيل: ذاكرة الجهاز أو فلاش/هارد خارجي (USB) أو كرت ذاكرة =====
    data class Volume(val dir: File, val removable: Boolean, val label: String, val tree: String? = null) {
        val id: String get() = tree?.let { "tree:$it" } ?: dir.absolutePath
        val free: Long get() = if (tree != null) 0 else runCatching { StatFs(dir.path).availableBytes }.getOrDefault(0)
    }

    // ===== مجلد يختاره المشترك بنفسه في الفلاش/الهارد (يظهر في الفلاش ويفتح على أي جهاز) =====
    fun setTree(ctx: Context, uri: Uri) {
        sp(ctx).edit().putString("tree", uri.toString()).putString("dir", "tree:$uri").apply()
    }

    private fun treeDoc(tree: Uri): Uri = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))

    private fun treeName(ctx: Context, tree: Uri): String? = runCatching {
        ctx.contentResolver.query(treeDoc(tree), arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull()

    private fun treeVolume(ctx: Context): Volume? {
        val t = sp(ctx).getString("tree", null) ?: return null
        val uri = Uri.parse(t)
        if (ctx.contentResolver.persistedUriPermissions.none { it.uri == uri && it.isWritePermission }) return null
        val name = treeName(ctx, uri) ?: return null      // الفلاش مفصول
        return Volume(File("/"), true, "📁 $name", t)
    }

    /** كل أماكن التخزين المتاحة للتطبيق (بدون صلاحيات: مجلد التطبيق في كل وحدة تخزين) */
    fun volumes(ctx: Context): List<Volume> {
        val dirs = runCatching { ctx.getExternalFilesDirs(Environment.DIRECTORY_MOVIES).toList() }.getOrDefault(emptyList()).filterNotNull()
        val sm = ctx.getSystemService(Context.STORAGE_SERVICE) as? android.os.storage.StorageManager
        val out = ArrayList<Volume>()
        dirs.forEachIndexed { i, d ->
            runCatching { d.mkdirs() }
            if (!d.exists() || !d.canWrite()) return@forEachIndexed
            val removable = i > 0 && runCatching { Environment.isExternalStorageRemovable(d) }.getOrDefault(true)
            val name = if (android.os.Build.VERSION.SDK_INT >= 24) runCatching { sm?.getStorageVolume(d)?.getDescription(ctx) }.getOrNull() else null
            out += Volume(d, removable, name ?: if (removable) "USB" else ctx.getString(com.mytv.player.R.string.dl_internal))
        }
        if (out.isEmpty()) out += Volume(File(ctx.filesDir, "movies").apply { mkdirs() }, false, ctx.getString(com.mytv.player.R.string.dl_internal))
        treeVolume(ctx)?.let { out += it }
        return out
    }

    /** المكان المختار (لو انفصل الفلاش نرجع لذاكرة الجهاز) */
    fun current(ctx: Context): Volume {
        val v = volumes(ctx)
        val saved = sp(ctx).getString("dir", null)
        return v.firstOrNull { it.id == saved } ?: v.first()
    }

    fun choose(ctx: Context, v: Volume) = sp(ctx).edit().putString("dir", v.id).apply()

    private fun dir(ctx: Context) = current(ctx).dir.apply { mkdirs() }

    /** المساحة الفاضية بالبايت */
    fun freeSpace(ctx: Context): Long = current(ctx).free

    // ===== تنزيل داخلي (للفلاش/الهارد لما مدير التنزيلات في أندرويد يرفض المسار) =====
    private const val OWN = -2L
    private const val OWN_TREE = -3L
    private val ownScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val ownJobs = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val ownProg = java.util.concurrent.ConcurrentHashMap<String, LongArray>()   // [done, total]

    private fun ownStart(file: File, url: String) {
        val path = file.absolutePath
        if (ownJobs[path]?.isActive == true) return
        ownJobs[path] = ownScope.launch {
            val part = File("$path.part")
            try {
                var have = if (part.exists()) part.length() else 0L
                val rb = okhttp3.Request.Builder().url(url).header("User-Agent", App.USER_AGENT)
                if (have > 0) rb.header("Range", "bytes=$have-")
                App.http.newCall(rb.build()).execute().use { r ->
                    if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                    if (have > 0 && r.code != 206) have = 0L       // السيرفر ما يدعم الإكمال: نبدأ من جديد
                    val body = r.body ?: throw java.io.IOException("empty")
                    val total = if (body.contentLength() > 0) have + body.contentLength() else -1L
                    ownProg[path] = longArrayOf(have, total)
                    java.io.FileOutputStream(part, have > 0).use { out ->
                        body.byteStream().use { inp ->
                            val buf = ByteArray(256 * 1024)
                            var done = have
                            while (true) {
                                val n = inp.read(buf); if (n < 0) break
                                out.write(buf, 0, n); done += n
                                ownProg[path] = longArrayOf(done, total)
                            }
                        }
                    }
                }
                part.renameTo(file)
            } catch (_: Exception) {
            } finally { ownJobs.remove(path) }
        }
    }

    /** تنزيل داخلي لملف داخل مجلد مختار (content://) مع إكمال من حيث وقف */
    private fun ownStartDoc(ctx: Context, key: String, doc: String, url: String) {
        if (ownJobs[doc]?.isActive == true) return
        val app = ctx.applicationContext
        ownJobs[doc] = ownScope.launch {
            val cr = app.contentResolver
            val u = Uri.parse(doc)
            try {
                var have = runCatching {
                    cr.query(u, arrayOf(android.provider.DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L
                }.getOrDefault(0L)
                val rb = okhttp3.Request.Builder().url(url).header("User-Agent", App.USER_AGENT)
                if (have > 0) rb.header("Range", "bytes=$have-")
                App.http.newCall(rb.build()).execute().use { r ->
                    if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                    if (have > 0 && r.code != 206) have = 0L
                    val body = r.body ?: throw java.io.IOException("empty")
                    val total = if (body.contentLength() > 0) have + body.contentLength() else -1L
                    ownProg[doc] = longArrayOf(have, total)
                    val out = (if (have > 0) runCatching { cr.openOutputStream(u, "wa") }.getOrNull() else null)
                        ?: cr.openOutputStream(u, "wt").also { have = 0L; ownProg[doc] = longArrayOf(0, if (body.contentLength() > 0) body.contentLength() else -1L) }
                        ?: throw java.io.IOException("no output")
                    out.use { o ->
                        body.byteStream().use { inp ->
                            val buf = ByteArray(256 * 1024)
                            var done = have
                            while (true) {
                                val n = inp.read(buf); if (n < 0) break
                                o.write(buf, 0, n); done += n
                                ownProg[doc] = longArrayOf(done, total)
                            }
                        }
                    }
                }
                val items = list(app)
                val i = items.indexOfFirst { it.key == key }
                if (i >= 0) { items[i] = items[i].copy(done = true); save(app, items) }
            } catch (_: Exception) {
            } finally { ownJobs.remove(doc) }
        }
    }

    private fun safeName(title: String) = title.replace(Regex("[\\\\/:*?\"<>|\\n\\r\\t]"), " ").replace(Regex("\\s+"), " ").trim().take(80).ifEmpty { "video" }

    /** روابط البث المقطّع (m3u8) ما تنزل بهذه الطريقة */
    fun canDownload(url: String) = !url.contains(".m3u8", ignoreCase = true) && !url.contains(".mpd", ignoreCase = true)

    fun start(ctx: Context, key: String, title: String, url: String, poster: String?, kind: String, seriesKey: String? = null): Boolean {
        if (!canDownload(url)) return false
        find(ctx, key)?.let { old ->
            if (status(ctx, old)?.failed != true) return true
            if (old.dmId == OWN && File(old.file).parentFile?.exists() == true) { ownStart(File(old.file), url); return true }  // يكمل من حيث وقف
            if (old.dmId == OWN_TREE && docExists(ctx, old.file)) { ownStartDoc(ctx, key, old.file, url); return true }
            remove(ctx, old)
        }
        val ext = Uri.parse(url).lastPathSegment?.substringAfterLast('.', "")?.takeIf { it.length in 2..4 } ?: "mp4"
        val vol = current(ctx)
        if (vol.tree != null) {
            // مجلد في الفلاش: ملف باسم الفيلم/الحلقة يظهر في الفلاش نفسه
            val tree = Uri.parse(vol.tree)
            val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.lowercase()) ?: "video/mp4"
            val doc = runCatching {
                android.provider.DocumentsContract.createDocument(ctx.contentResolver, treeDoc(tree), mime, safeName(title) + "." + ext)
            }.getOrNull() ?: return false
            ownStartDoc(ctx, key, doc.toString(), url)
            val items = list(ctx)
            items.removeAll { it.key == key }
            items.add(0, Item(key, title, poster, kind, seriesKey, OWN_TREE, doc.toString()))
            save(ctx, items)
            return true
        }
        val file = File(dir(ctx), "dl_" + key.hashCode().toUInt().toString(16) + "." + ext)
        val req = DownloadManager.Request(Uri.parse(url))
            .setTitle(title)
            .setDescription(ctx.getString(com.mytv.player.R.string.app_name))
            .addRequestHeader("User-Agent", App.USER_AGENT)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationUri(Uri.fromFile(file))
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
        // الفلاش/الهارد: أندرويد 10+ ما يسمح لمدير التنزيلات يكتب فيه ⇒ ننزّل من داخل التطبيق
        val id = (if (current(ctx).removable) null else runCatching { dm(ctx).enqueue(req) }.getOrNull())
            ?: runCatching { ownStart(file, url); OWN }.getOrNull() ?: return false
        val items = list(ctx)
        items.removeAll { it.key == key }
        items.add(0, Item(key, title, poster, kind, seriesKey, id, file.absolutePath))
        save(ctx, items)
        return true
    }

    private fun docExists(ctx: Context, doc: String) = runCatching {
        ctx.contentResolver.query(Uri.parse(doc), arrayOf(android.provider.DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { it.moveToFirst() } ?: false
    }.getOrDefault(false)

    private fun docSize(ctx: Context, doc: String) = runCatching {
        ctx.contentResolver.query(Uri.parse(doc), arrayOf(android.provider.DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { if (it.moveToFirst()) it.getLong(0) else 0L } ?: 0L
    }.getOrDefault(0L)

    fun status(ctx: Context, item: Item): Status? = runCatching {
        if (item.dmId == OWN_TREE) {
            val p = ownProg[item.file]
            return@runCatching when {
                ownJobs[item.file]?.isActive == true -> Status(DownloadManager.STATUS_RUNNING, p?.get(0) ?: 0L, p?.get(1) ?: -1L)
                item.done && docExists(ctx, item.file) -> docSize(ctx, item.file).let { Status(DownloadManager.STATUS_SUCCESSFUL, it, it) }
                else -> Status(DownloadManager.STATUS_FAILED, p?.get(0) ?: docSize(ctx, item.file), p?.get(1) ?: -1L)
            }
        }
        if (item.dmId == OWN) {
            val f = File(item.file)
            if (f.exists() && f.length() > 0) return@runCatching Status(DownloadManager.STATUS_SUCCESSFUL, f.length(), f.length())
            val p = ownProg[item.file]
            val running = ownJobs[item.file]?.isActive == true
            return@runCatching when {
                running -> Status(DownloadManager.STATUS_RUNNING, p?.get(0) ?: 0L, p?.get(1) ?: -1L)
                else -> Status(DownloadManager.STATUS_FAILED, p?.get(0) ?: File(item.file + ".part").length(), p?.get(1) ?: -1L)
            }
        }
        dm(ctx).query(DownloadManager.Query().setFilterById(item.dmId)).use { c ->
            if (!c.moveToFirst()) {
                // ما عاد موجود في مدير التنزيلات: لو الملف كامل نعتبره منتهي
                val f = File(item.file)
                return@use if (f.exists() && f.length() > 0) Status(DownloadManager.STATUS_SUCCESSFUL, f.length(), f.length()) else null
            }
            Status(
                c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)),
                c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)),
                c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
            )
        }
    }.getOrNull()

    /** رابط التشغيل المحلي إذا التنزيل كامل */
    fun localUrl(ctx: Context, key: String): String? {
        val it = find(ctx, key) ?: return null
        if (it.dmId == OWN_TREE) return if (status(ctx, it)?.finished == true) it.file else null
        val f = File(it.file)
        return if (status(ctx, it)?.finished == true && f.exists()) Uri.fromFile(f).toString() else null
    }

    fun remove(ctx: Context, item: Item) {
        if (item.key == recKey) stopRecording()
        runCatching { dm(ctx).remove(item.dmId) }
        if (item.dmId == OWN || item.dmId == OWN_TREE) ownJobs.remove(item.file)?.cancel()
        if (item.dmId == OWN_TREE) runCatching { android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, Uri.parse(item.file)) }
        runCatching { File(item.file).delete() }
        runCatching { File(item.file + ".part").delete() }
        save(ctx, list(ctx).filter { it.key != item.key })
    }

    // ===================== تسجيل البث المباشر =====================
    /** التسجيل الشغّال الحين (مفتاحه في قائمة التنزيلات) */
    @Volatile var recKey: String? = null
        private set
    @Volatile private var recCall: okhttp3.Call? = null
    @Volatile private var recStop = false

    // ----- التسجيل من نفس اتصال المشغّل -----
    // أغلب الاشتراكات تسمح باتصال واحد: لو فتحنا اتصال ثاني للتسجيل السيرفر يرفضه.
    // فوقت ما المشغّل شغّال على نفس القناة، ناخذ نسخة من البيانات اللي يحمّلها هو (بدون اتصال جديد).
    // لو طلع المستخدم من القناة، التسجيل يكمل باتصاله الخاص.
    /** رابط القناة اللي المشغّل الرئيسي يشغّلها الحين (يحدّثه المشغّل) */
    @Volatile var playerUrl: String? = null
    @Volatile private var recSrc: String? = null
    @Volatile private var recOut: java.io.OutputStream? = null
    @Volatile private var recProg: LongArray? = null
    @Volatile private var tapOn = false
    @Volatile private var lastTap = 0L
    private val tapLock = Any()

    /** المشغّل يسأل: أنسخ بيانات هذا الطلب للتسجيل؟ (المقاطع والبث، مو قوائم m3u8) */
    fun tapWants(uri: android.net.Uri?): Boolean {
        if (!tapOn || recOut == null || playerUrl == null || playerUrl != recSrc) return false
        val p = uri?.path.orEmpty().lowercase()
        return !(p.endsWith(".m3u8") || p.endsWith(".m3u") || p.endsWith(".key") || p.endsWith(".vtt") || p.endsWith(".srt"))
    }

    fun tapWrite(b: ByteArray, off: Int, n: Int) {
        if (n <= 0) return
        synchronized(tapLock) {
            if (!tapOn) return
            val o = recOut ?: return
            try { o.write(b, off, n); recProg?.let { it[0] += n.toLong() }; lastTap = System.currentTimeMillis() } catch (_: Throwable) {}
        }
    }

    fun isRecording(ctx: Context) = recKey?.let { k -> find(ctx, k)?.let { ownJobs[it.file]?.isActive == true } } == true

    /**
     * يسجّل القناة لملف .ts في مكان التنزيل المختار (الجهاز أو الفلاش).
     * minutes = 0 ⇒ لين المستخدم يوقفه (بحد أقصى 6 ساعات).
     */
    fun record(ctx: Context, title: String, url: String, poster: String?, minutes: Int): Boolean {
        if (isRecording(ctx)) return false
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH.mm", java.util.Locale.US).format(java.util.Date(now))
        val name = safeName("$title $stamp")
        val key = "REC:$now"
        val endAt = now + (if (minutes > 0) minutes else 360) * 60_000L
        val vol = current(ctx)
        val target: String
        val kindId: Long
        if (vol.tree != null) {
            val doc = runCatching {
                android.provider.DocumentsContract.createDocument(ctx.contentResolver, treeDoc(Uri.parse(vol.tree)), "video/mp2t", "$name.ts")
            }.getOrNull() ?: return false
            target = doc.toString(); kindId = OWN_TREE
        } else {
            target = File(dir(ctx), "rec_${now}.ts").absolutePath; kindId = OWN
        }
        val items = list(ctx)
        items.add(0, Item(key, "⏺ $title  ($stamp)", poster, "rec", null, kindId, target))
        save(ctx, items)
        recKey = key; recStop = false
        ownJobs[target] = ownScope.launch {
            val out: java.io.OutputStream? = runCatching {
                if (kindId == OWN_TREE) app.contentResolver.openOutputStream(Uri.parse(target), "wt")
                else java.io.FileOutputStream(File("$target.part"))
            }.getOrNull()
            try {
                if (out != null) out.use { o ->
                    val prog = LongArray(2).also { it[1] = -1 }
                    ownProg[target] = prog
                    recOut = o; recProg = prog; recSrc = url
                    lastTap = System.currentTimeMillis()
                    // المشغّل شغّال على نفس القناة؟ ننسخ من اتصاله
                    tapOn = playerUrl == url
                    while (tapOn && live(target, endAt)) {
                        Thread.sleep(1000)
                        // المشغّل طلع من القناة (أو وقف التحميل 12 ثانية) ⇒ نكمل باتصالنا
                        if (playerUrl != url || System.currentTimeMillis() - lastTap > 12_000) synchronized(tapLock) { tapOn = false }
                    }
                    synchronized(tapLock) { tapOn = false }
                    if (live(target, endAt)) {
                        if (url.contains(".m3u8", true)) recHls(url, o, endAt, prog, target) else recRaw(url, o, endAt, prog, target)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                synchronized(tapLock) { tapOn = false; recOut = null; recProg = null; recSrc = null }
                recCall = null
                if (kindId == OWN) File("$target.part").let { if (it.length() > 0) it.renameTo(File(target)) else it.delete() }
                val all = list(app)
                val i = all.indexOfFirst { it.key == key }
                if (i >= 0) {
                    val size = if (kindId == OWN) File(target).length() else docSize(app, target)
                    if (size > 0) { all[i] = all[i].copy(done = true); save(app, all) }
                    else { save(app, all.filter { it.key != key }); if (kindId == OWN_TREE) runCatching { android.provider.DocumentsContract.deleteDocument(app.contentResolver, Uri.parse(target)) } }
                }
                ownJobs.remove(target)
                if (recKey == key) recKey = null
            }
        }
        return true
    }

    /** يوقف التسجيل ويحفظ الملف */
    fun stopRecording() {
        recStop = true
        runCatching { recCall?.cancel() }
    }

    private fun live(job: String, endAt: Long) = !recStop && System.currentTimeMillis() < endAt && ownJobs[job]?.isActive != false

    /** بث مباشر عادي (.ts): نقرأ ونكتب، ونعيد الاتصال لو انقطع */
    private fun recRaw(url: String, o: java.io.OutputStream, endAt: Long, prog: LongArray, job: String) {
        var fails = 0
        while (live(job, endAt) && fails < 8) {
            try {
                val call = App.http.newCall(okhttp3.Request.Builder().url(url).header("User-Agent", App.USER_AGENT).build())
                recCall = call
                call.execute().use { r ->
                    if (!r.isSuccessful) throw java.io.IOException("HTTP ${r.code}")
                    val inp = r.body?.byteStream() ?: throw java.io.IOException("empty")
                    val buf = ByteArray(128 * 1024)
                    while (live(job, endAt)) {
                        val n = inp.read(buf); if (n < 0) break
                        o.write(buf, 0, n); prog[0] += n.toLong(); fails = 0
                    }
                }
            } catch (_: Throwable) { if (recStop) return; fails++ }
            if (live(job, endAt)) Thread.sleep(1500)
        }
    }

    private fun get(url: String): String? = runCatching {
        val call = App.http.newCall(okhttp3.Request.Builder().url(url).header("User-Agent", App.USER_AGENT).build())
        recCall = call
        call.execute().use { if (it.isSuccessful) it.body?.string() else null }
    }.getOrNull()

    private fun abs(base: String, ref: String): String =
        base.toHttpUrlOrNull()?.resolve(ref.trim())?.toString() ?: ref.trim()

    /** بث مقطّع (m3u8): نتابع القائمة وننزّل كل مقطع جديد ونلصقه بالملف */
    private fun recHls(url0: String, o: java.io.OutputStream, endAt: Long, prog: LongArray, job: String) {
        var url = url0
        var text = get(url) ?: return
        if (text.contains("#EXT-X-STREAM-INF")) {
            // نختار أعلى جودة
            val lines = text.lines()
            var best: String? = null; var bw = -1L
            for (i in lines.indices) {
                val l = lines[i]
                if (!l.startsWith("#EXT-X-STREAM-INF")) continue
                val b = Regex("BANDWIDTH=(\\d+)").find(l)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val next = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: continue
                if (b > bw) { bw = b; best = next }
            }
            url = abs(url, best ?: return)
            text = get(url) ?: return
        }
        if (Regex("#EXT-X-KEY:.*METHOD=(AES|SAMPLE)").containsMatchIn(text)) return   // مشفّر: ما نقدر نسجله
        val seen = LinkedHashSet<String>()
        var mapDone = false
        var fails = 0
        while (live(job, endAt) && fails < 10) {
            val lines = text.lines()
            if (!mapDone) Regex("#EXT-X-MAP:.*URI=\"([^\"]+)\"").find(text)?.groupValues?.get(1)?.let { m ->
                if (fetchTo(abs(url, m), o, prog)) mapDone = true
            }
            var got = false
            for (l in lines) {
                if (!live(job, endAt)) break
                if (l.isBlank() || l.startsWith("#")) continue
                val seg = abs(url, l)
                if (!seen.add(seg)) continue
                if (seen.size > 600) seen.remove(seen.first())
                if (fetchTo(seg, o, prog)) got = true
            }
            if (text.contains("#EXT-X-ENDLIST")) break
            fails = if (got) 0 else fails + 1
            val td = Regex("#EXT-X-TARGETDURATION:(\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull() ?: 4L
            if (live(job, endAt)) Thread.sleep((td * 500).coerceIn(1000, 6000))
            text = get(url) ?: run { fails++; text }
        }
    }

    private fun fetchTo(u: String, o: java.io.OutputStream, prog: LongArray): Boolean = runCatching {
        val call = App.http.newCall(okhttp3.Request.Builder().url(u).header("User-Agent", App.USER_AGENT).build())
        recCall = call
        call.execute().use { r ->
            if (!r.isSuccessful) return@runCatching false
            r.body?.byteStream()?.use { inp ->
                val buf = ByteArray(128 * 1024)
                while (true) { val n = inp.read(buf); if (n < 0) break; o.write(buf, 0, n); prog[0] += n.toLong() }
            }
            true
        }
    }.getOrDefault(false)

    fun formatSize(b: Long): String = when {
        b >= 1L shl 30 -> String.format(java.util.Locale.US, "%.1f GB", b / (1L shl 30).toDouble())
        b >= 1L shl 20 -> String.format(java.util.Locale.US, "%.0f MB", b / (1L shl 20).toDouble())
        else -> "${b / 1024} KB"
    }
}
