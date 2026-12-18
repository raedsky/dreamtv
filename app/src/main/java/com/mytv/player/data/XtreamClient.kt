package com.mytv.player.data

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder

/** عميل بسيط لواجهة Xtream Codes (player_api.php). */
class XtreamClient(
    private val http: OkHttpClient,
    server: String,
    private val user: String,
    private val pass: String,
    private val liveExt: String = "ts"
) {
    val base: String = normalizeServer(server)

    private fun request(action: String?, extra: String = ""): JsonElement {
        val url = buildString {
            append(base).append("/player_api.php?username=").append(enc(user))
            append("&password=").append(enc(pass))
            if (action != null) append("&action=").append(action)
            append(extra)
        }
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Empty response")
            // نقرأ الرد مباشرة من الشبكة بدل ما ننسخه كنص كامل في الذاكرة (أسرع وأخف مع القوائم الكبيرة)
            return try {
                body.charStream().use { JsonParser.parseReader(it) }
            } catch (e: Exception) {
                throw IOException("Invalid server response")
            }
        }
    }

    /** يتحقق من الحساب ويرجع تاريخ الانتهاء (ثواني Unix) إن وُجد. */
    fun authenticate(): Long? {
        val root = request(null)
        val info: JsonObject = root.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("user_info")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: throw IOException("Invalid server response")
        if (info.str("auth") != "1") throw IOException("Wrong username or password")
        val status = info.str("status")
        if (status != null && !status.equals("Active", ignoreCase = true)) {
            throw IOException("Account status: $status")
        }
        return info.str("exp_date")?.toLongOrNull()?.takeIf { it > 0 }
    }

    fun categories(type: ContentType): List<Category> {
        val action = when (type) {
            ContentType.LIVE -> "get_live_categories"
            ContentType.MOVIE -> "get_vod_categories"
            ContentType.SERIES -> "get_series_categories"
        }
        val arr = request(action).takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return arr.mapNotNull { e ->
            val o = e.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val id = o.str("category_id") ?: return@mapNotNull null
            Category(id, o.str("category_name") ?: id)
        }
    }

    /**
     * كل العناصر. نقرأ الرد عنصر عنصر (بدون ما نحمّل كل الرد في الذاكرة) — الاشتراكات الكبيرة
     * (عشرات الآلاف من الأفلام) كانت تعلّق التطبيق أو تطلع «رد غير صالح».
     * لو السيرفر رفض/قطع القائمة الكاملة: نجيبها باقة باقة.
     */
    fun streams(type: ContentType): List<StreamItem> {
        val action = when (type) {
            ContentType.LIVE -> "get_live_streams"
            ContentType.MOVIE -> "get_vod_streams"
            ContentType.SERIES -> "get_series"
        }
        val firstErr: Throwable = try {
            val out = ArrayList<StreamItem>(4096)
            requestEach(action, "") { o -> toItem(type, o)?.let { out += it } }
            return out
        } catch (e: OutOfMemoryError) { e } catch (e: IOException) { e }
        // خطة ثانية: باقة باقة (أخف على السيرفر والجهاز)
        val cats = try { categories(type) } catch (_: Exception) { emptyList() }
        if (cats.isEmpty()) throw (firstErr as? IOException ?: IOException("Invalid server response"))
        val out = ArrayList<StreamItem>(4096)
        val seen = HashSet<String>()
        var ok = 0
        for (c in cats) {
            try {
                requestEach(action, "&category_id=" + enc(c.id)) { o ->
                    toItem(type, o)?.let { if (seen.add(it.key)) out += it }
                }
                ok++
            } catch (_: Exception) {
            } catch (_: OutOfMemoryError) { break }
        }
        if (ok == 0) throw (firstErr as? IOException ?: IOException("Invalid server response"))
        return out
    }

    /** يقرأ مصفوفة JSON من السيرفر عنصر عنصر */
    private fun requestEach(action: String, extra: String, onItem: (JsonObject) -> Unit) {
        val url = buildString {
            append(base).append("/player_api.php?username=").append(enc(user))
            append("&password=").append(enc(pass))
            append("&action=").append(action)
            append(extra)
        }
        http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Empty response")
            try {
                com.google.gson.stream.JsonReader(body.charStream()).use { r ->
                    r.isLenient = true
                    when (r.peek()) {
                        com.google.gson.stream.JsonToken.BEGIN_ARRAY -> {
                            r.beginArray()
                            while (r.hasNext()) {
                                val e = JsonParser.parseReader(r)
                                if (e.isJsonObject) onItem(e.asJsonObject)
                            }
                            r.endArray()
                        }
                        // بعض السيرفرات ترجع كائن {id: {...}} بدل مصفوفة
                        com.google.gson.stream.JsonToken.BEGIN_OBJECT -> {
                            r.beginObject()
                            while (r.hasNext()) {
                                r.nextName()
                                val e = JsonParser.parseReader(r)
                                if (e.isJsonObject) onItem(e.asJsonObject)
                            }
                            r.endObject()
                        }
                        else -> throw IOException("Invalid server response")
                    }
                }
            } catch (e: IOException) {
                throw IOException("Invalid server response")
            } catch (e: com.google.gson.JsonParseException) {
                throw IOException("Invalid server response")
            } catch (e: IllegalStateException) {
                throw IOException("Invalid server response")
            }
        }
    }

    private fun toItem(type: ContentType, o: JsonObject): StreamItem? {
        val name = o.str("name") ?: ""
        val cat = o.str("category_id") ?: ""
        return when (type) {
            ContentType.LIVE -> {
                val id = o.str("stream_id") ?: return null
                val arch = if (o.str("tv_archive") == "1") (o.str("tv_archive_duration")?.toIntOrNull() ?: 1).coerceAtLeast(1) else 0
                StreamItem("L:$id", id, name, o.str("stream_icon"), cat, type,
                    "$base/live/$user/$pass/$id.$liveExt", o.str("added")?.toLongOrNull() ?: 0,
                    num = o.str("num")?.toIntOrNull() ?: 0, archive = arch,
                    epgId = o.str("epg_channel_id")?.takeIf { it.isNotBlank() })
            }
            ContentType.MOVIE -> {
                val id = o.str("stream_id") ?: return null
                val ext = o.str("container_extension")?.takeIf { it.isNotBlank() } ?: "mp4"
                StreamItem("M:$id", id, name, o.str("stream_icon"), cat, type,
                    "$base/movie/$user/$pass/$id.$ext", o.str("added")?.toLongOrNull() ?: 0,
                    rating = rating(o))
            }
            ContentType.SERIES -> {
                val id = o.str("series_id") ?: return null
                StreamItem("S:$id", id, name, o.str("cover"), cat, type, null,
                    o.str("last_modified")?.toLongOrNull() ?: 0, rating = rating(o))
            }
        }
    }

    private fun rating(o: JsonObject): String? {
        val r = o.str("rating")?.toDoubleOrNull()?.takeIf { it > 0 }
            ?: o.str("rating_5based")?.toDoubleOrNull()?.takeIf { it > 0 }?.times(2)
            ?: return null
        return String.format(java.util.Locale.US, "%.1f", r.coerceAtMost(10.0))
    }

    private fun JsonObject.obj(name: String): JsonObject? = get(name)?.takeIf { it.isJsonObject }?.asJsonObject

    /** أول نص غير فارغ من حقل قد يكون نصاً أو مصفوفة */
    private fun JsonObject.first(name: String): String? {
        val e = get(name) ?: return null
        if (e.isJsonArray) return e.asJsonArray.firstOrNull { it.isJsonPrimitive && it.asString.isNotBlank() }?.asString
        return str(name)?.takeIf { it.isNotBlank() && it != "null" }
    }

    private fun mediaInfo(info: JsonObject?): MediaInfo? {
        info ?: return null
        fun t(vararg keys: String) = keys.firstNotNullOfOrNull { info.first(it) }?.trim()?.takeIf { it.isNotEmpty() }
        val r = t("rating")?.toDoubleOrNull()?.takeIf { it > 0 }
        return MediaInfo(
            plot = t("plot", "description"),
            genre = t("genre"),
            cast = t("cast", "actors"),
            director = t("director"),
            release = t("releasedate", "releaseDate", "release_date"),
            duration = t("duration"),
            rating = r?.let { String.format(java.util.Locale.US, "%.1f", it.coerceAtMost(10.0)) },
            backdrop = t("backdrop_path"),
            cover = t("movie_image", "cover", "cover_big"),
            trailer = t("youtube_trailer")
        )
    }

    fun vodInfo(vodId: String): MediaInfo? {
        val root = request("get_vod_info", "&vod_id=" + enc(vodId))
        return mediaInfo(root.takeIf { it.isJsonObject }?.asJsonObject?.obj("info"))
    }

    /** دليل البرامج القصير للقناة (الحالي والقادم). */
    fun shortEpg(streamId: String, limit: Int = 6): List<EpgEntry> {
        val root = request("get_short_epg", "&stream_id=" + enc(streamId) + "&limit=$limit")
        val arr = root.takeIf { it.isJsonObject }?.asJsonObject?.get("epg_listings")
            ?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        fun b64(s: String?): String? = s?.let {
            runCatching { String(android.util.Base64.decode(it, android.util.Base64.DEFAULT), Charsets.UTF_8) }.getOrDefault(it)
        }?.trim()
        return arr.mapNotNull { e ->
            val o = e.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val start = o.str("start_timestamp")?.toLongOrNull() ?: return@mapNotNull null
            val end = o.str("stop_timestamp")?.toLongOrNull() ?: return@mapNotNull null
            EpgEntry(b64(o.str("title")) ?: "", start, end, b64(o.str("description")))
        }.filter { it.end > System.currentTimeMillis() / 1000 }
    }

    /** كل برامج القناة (الماضية والقادمة) مع علامة الأرشيف — للإعادة */
    fun fullEpg(streamId: String): List<EpgEntry> {
        val root = request("get_simple_data_table", "&stream_id=" + enc(streamId))
        val arr = root.takeIf { it.isJsonObject }?.asJsonObject?.get("epg_listings")
            ?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        fun b64(s: String?): String? = s?.let {
            runCatching { String(android.util.Base64.decode(it, android.util.Base64.DEFAULT), Charsets.UTF_8) }.getOrDefault(it)
        }?.trim()
        return arr.mapNotNull { e ->
            val o = e.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val start = o.str("start_timestamp")?.toLongOrNull() ?: return@mapNotNull null
            val end = o.str("stop_timestamp")?.toLongOrNull() ?: return@mapNotNull null
            EpgEntry(b64(o.str("title")) ?: "", start, end, b64(o.str("description")),
                archived = o.str("has_archive") == "1")
        }.sortedBy { it.start }
    }

    /** رابط الإعادة: يبدأ من [start] (ثواني Unix) لمدة [minutes] دقيقة */
    fun timeshiftUrl(streamId: String, start: Long, minutes: Int, serverOffsetMin: Int): String {
        val f = java.text.SimpleDateFormat("yyyy-MM-dd:HH-mm", java.util.Locale.US)
        f.timeZone = java.util.TimeZone.getTimeZone("UTC")
        val t = f.format(java.util.Date((start + serverOffsetMin * 60L) * 1000))
        return "$base/timeshift/$user/$pass/$minutes/$t/$streamId.ts"
    }

    /** فرق توقيت السيرفر عن UTC بالدقائق (من server_info) */
    fun serverOffsetMinutes(): Int {
        val root = request(null)
        val si = root.takeIf { it.isJsonObject }?.asJsonObject?.obj("server_info") ?: return 0
        val tz = si.str("timezone")
        if (!tz.isNullOrBlank()) runCatching {
            return java.util.TimeZone.getTimeZone(tz).getOffset(System.currentTimeMillis()) / 60_000
        }
        // احتياط: نحسبه من الوقت المحلي للسيرفر
        val now = si.str("timestamp_now")?.toLongOrNull() ?: return 0
        val local = si.str("time_now") ?: return 0
        val f = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        val asUtc = runCatching { f.parse(local)!!.time / 1000 }.getOrNull() ?: return 0
        return (((asUtc - now) / 60.0).let { Math.round(it / 15.0) * 15 }).toInt()
    }

    fun seriesEpisodes(seriesId: String): List<Episode> = seriesDetails(seriesId).second

    fun seriesDetails(seriesId: String): Pair<MediaInfo?, List<Episode>> {
        val root = request("get_series_info", "&series_id=" + enc(seriesId))
        if (!root.isJsonObject) return null to emptyList()
        val info = mediaInfo(root.asJsonObject.obj("info"))
        val eps = root.asJsonObject.get("episodes") ?: return info to emptyList()
        // بعض السيرفرات ترجع المواسم ككائن {"1":[...]} وبعضها كمصفوفة [[...]]
        val seasons: List<JsonElement> = when {
            eps.isJsonObject -> eps.asJsonObject.entrySet().map { it.value }
            eps.isJsonArray -> eps.asJsonArray.toList()
            else -> emptyList()
        }
        val out = ArrayList<Episode>()
        for (seasonEl in seasons) {
            if (!seasonEl.isJsonArray) continue
            for (e in seasonEl.asJsonArray) {
                if (!e.isJsonObject) continue
                val o = e.asJsonObject
                val id = o.str("id") ?: continue
                val ext = o.str("container_extension")?.takeIf { it.isNotBlank() } ?: "mp4"
                val season = o.str("season")?.toIntOrNull() ?: 0
                val num = o.str("episode_num")?.toIntOrNull() ?: 0
                val ei = o.obj("info")
                out += Episode(
                    id = id,
                    title = o.str("title") ?: "Episode $num",
                    season = season,
                    number = num,
                    url = "$base/series/$user/$pass/$id.$ext",
                    icon = ei?.first("movie_image"),
                    duration = ei?.first("duration"),
                    plot = ei?.first("plot")
                )
            }
        }
        return info to out.sortedWith(compareBy({ it.season }, { it.number }))
    }

    companion object {
        fun normalizeServer(raw: String): String {
            var s = raw.trim().trimEnd('/')
            if (s.endsWith("/player_api.php")) s = s.removeSuffix("/player_api.php")
            if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
            return s
        }

        private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    }
}
