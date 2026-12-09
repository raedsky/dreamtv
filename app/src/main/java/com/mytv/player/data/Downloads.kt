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

/** تنزيل الأفلام والحلقات للمشاهدة بدون إنترنت (عبر DownloadManager في أندرويد) */
object Downloads {

    data class Item(
        val key: String,            // نفس مفتاح المشاهدة (عشان يكمل من نفس المكان)
        val title: String,
        val poster: String? = null,
        val kind: String = "movie", // movie / episode
        val seriesKey: String? = null,
        val dmId: Long = -1,
        val file: String = "",
        val added: Long = System.currentTimeMillis()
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
    data class Volume(val dir: File, val removable: Boolean, val label: String) {
        val free: Long get() = runCatching { StatFs(dir.path).availableBytes }.getOrDefault(0)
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
        return out
    }

    /** المكان المختار (لو انفصل الفلاش نرجع لذاكرة الجهاز) */
    fun current(ctx: Context): Volume {
        val v = volumes(ctx)
        val saved = sp(ctx).getString("dir", null)
        return v.firstOrNull { it.dir.absolutePath == saved } ?: v.first()
    }

    fun choose(ctx: Context, v: Volume) = sp(ctx).edit().putString("dir", v.dir.absolutePath).apply()

    private fun dir(ctx: Context) = current(ctx).dir.apply { mkdirs() }

    /** المساحة الفاضية بالبايت */
    fun freeSpace(ctx: Context): Long = runCatching { StatFs(dir(ctx).path).availableBytes }.getOrDefault(0)

    // ===== تنزيل داخلي (للفلاش/الهارد لما مدير التنزيلات في أندرويد يرفض المسار) =====
    private const val OWN = -2L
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

    /** روابط البث المقطّع (m3u8) ما تنزل بهذه الطريقة */
    fun canDownload(url: String) = !url.contains(".m3u8", ignoreCase = true) && !url.contains(".mpd", ignoreCase = true)

    fun start(ctx: Context, key: String, title: String, url: String, poster: String?, kind: String, seriesKey: String? = null): Boolean {
        if (!canDownload(url)) return false
        find(ctx, key)?.let { old ->
            if (status(ctx, old)?.failed != true) return true
            if (old.dmId == OWN && File(old.file).parentFile?.exists() == true) { ownStart(File(old.file), url); return true }  // يكمل من حيث وقف
            remove(ctx, old)
        }
        val ext = Uri.parse(url).lastPathSegment?.substringAfterLast('.', "")?.takeIf { it.length in 2..4 } ?: "mp4"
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

    fun status(ctx: Context, item: Item): Status? = runCatching {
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
        val f = File(it.file)
        return if (status(ctx, it)?.finished == true && f.exists()) Uri.fromFile(f).toString() else null
    }

    fun remove(ctx: Context, item: Item) {
        runCatching { dm(ctx).remove(item.dmId) }
        if (item.dmId == OWN) ownJobs.remove(item.file)?.cancel()
        runCatching { File(item.file).delete() }
        runCatching { File(item.file + ".part").delete() }
        save(ctx, list(ctx).filter { it.key != item.key })
    }

    fun formatSize(b: Long): String = when {
        b >= 1L shl 30 -> String.format(java.util.Locale.US, "%.1f GB", b / (1L shl 30).toDouble())
        b >= 1L shl 20 -> String.format(java.util.Locale.US, "%.0f MB", b / (1L shl 20).toDouble())
        else -> "${b / 1024} KB"
    }
}
