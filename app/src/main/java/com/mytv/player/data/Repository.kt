package com.mytv.player.data

import com.mytv.player.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import okhttp3.Request
import java.io.IOException

/** يستخرج (اسم المسلسل، الموسم، الحلقة) من أسماء مثل "Name S01 E05" أو "الاسم الموسم 1 الحلقة 5". */
internal fun parseEpisode(title: String): Triple<String, Int, Int>? {
    val patterns = listOf(
        Regex("""^(.*?)[\s._\-|:]*[Ss](\d{1,2})[\s._\-]*[Ee][Pp]?(\d{1,4})"""),
        Regex("""^(.*?)[\s._\-|:]*(\d{1,2})[xX](\d{1,3})\b"""),
        Regex("""^(.*?)\s*(?:الموسم|موسم)\s*(\d{1,2})\s*[-_|:]*\s*(?:الحلقة|حلقة)\s*(\d{1,4})""")
    )
    for (r in patterns) {
        val m = r.find(title) ?: continue
        val name = m.groupValues[1].trim().trimEnd('-', '_', '|', ':', '.').trim()
        if (name.isEmpty()) continue
        return Triple(name, m.groupValues[2].toInt(), m.groupValues[3].toInt())
    }
    return null
}

private const val M3U_SERIES = "MS:"
/** مدة التحديث التلقائي: 15 دقيقة */
private const val CACHE_TTL = 15 * 60 * 1000L

class Repository(private val prefs: Prefs) {

    data class Content(val categories: List<Category>, val items: List<StreamItem>)

    private val cache = java.util.concurrent.ConcurrentHashMap<ContentType, Content>()
    /** وقت آخر تحميل لكل قسم — البيانات تتجدد تلقائياً بعد CACHE_TTL */
    private val loadedAt = java.util.concurrent.ConcurrentHashMap<ContentType, Long>()

    /** هل بيانات القسم أقدم من مدة التحديث التلقائي؟ */
    fun isStale(type: ContentType): Boolean =
        System.currentTimeMillis() - (loadedAt[type] ?: 0L) > CACHE_TTL
    private var m3u: List<M3uEntry>? = null
    /** حلقات مسلسلات M3U بعد تجميعها: مفتاح المسلسل ← الحلقات */
    private val m3uEpisodes = HashMap<String, List<Episode>>()
    private val mutex = Mutex()
    /** قفل لكل قسم: فتح المسلسلات ما ينتظر تحميل المباشر والأفلام */
    private val typeLocks = ContentType.values().associateWith { Mutex() }

    private fun asXtream(p: Profile): Profile? {
        val (server, user, pass) = xtreamFromM3u(p.m3uUrl) ?: return null
        return p.copy(kind = Profile.XTREAM, server = server, username = user, password = pass)
    }

    private fun xtream(p: Profile) = XtreamClient(App.http, p.server, p.username, p.password, prefs.liveFormat)

    /** يتحقق من الاشتراك قبل حفظه. */
    /** يرجع الملف الشخصي بعد التحقق (مع تاريخ الانتهاء لحسابات Xtream). */
    suspend fun login(p: Profile): Profile = withContext(Dispatchers.IO) {
        mutex.withLock {
            cache.clear()
            m3u = null
            // رابط M3U من سيرفر Xtream؟ نتحول لاتصال Xtream (مكتبة مرتبة)
            val converted = if (p.kind == Profile.M3U) asXtream(p) else null
            if (converted != null) {
                runCatching { converted.copy(expiry = xtream(converted).authenticate()) }.getOrNull()
                    ?.let { return@withLock it }
            }
            if (p.kind == Profile.XTREAM) {
                p.copy(expiry = xtream(p).authenticate())
            } else {
                val list = fetchM3u(p.m3uUrl)
                if (list.isEmpty()) throw IOException("Playlist is empty")
                m3u = list
                p
            }
        }
    }

    // ===== حفظ القوائم على الجهاز: تفتح فوراً من التخزين وتتحدّث بالخلفية =====
    private val gson = com.google.gson.Gson()
    private fun diskFile(p: Profile, type: ContentType) =
        java.io.File(App.instance.filesDir, "catalog_${(p.server + p.username + p.m3uUrl).hashCode().toUInt().toString(16)}_${type.name}.json")

    private fun readDisk(p: Profile, type: ContentType): Pair<Content, Long>? = runCatching {
        val f = diskFile(p, type)
        if (!f.exists()) return null
        f.bufferedReader().use { gson.fromJson(it, Content::class.java) }?.takeIf { it.items.isNotEmpty() }?.let { it to f.lastModified() }
    }.getOrNull()

    private fun writeDisk(p: Profile, type: ContentType, c: Content) = runCatching {
        val f = diskFile(p, type)
        val tmp = java.io.File(f.path + ".tmp")
        tmp.bufferedWriter().use { gson.toJson(c, it) }
        tmp.renameTo(f)
    }

    private val bgScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
    private val refreshing = java.util.Collections.synchronizedSet(HashSet<ContentType>())

    /** يحدّث القسم من السيرفر بالخلفية (بدون ما ننتظر) */
    fun refreshInBackground(type: ContentType) {
        if (!refreshing.add(type)) return
        bgScope.launch {
            try { loadRaw(type, force = true) } catch (_: Exception) {} finally { refreshing.remove(type) }
        }
    }

    /** تحميل مسبق للأقسام عند فتح التطبيق، عشان تفتح بسرعة */
    fun prefetch() {
        // الأجهزة الضعيفة (شاومي ستيك/بوكس): وحدة ورا الثانية وبعد ما تستقر الشاشة،
        // عشان ما تنضغط الذاكرة والمعالج مع بعض (كان يسبب تعليق وقفل التطبيق)
        if (com.mytv.player.App.lowEnd) {
            bgScope.launch {
                kotlinx.coroutines.delay(2500)
                for (t in listOf(ContentType.LIVE, ContentType.MOVIE, ContentType.SERIES)) runCatching { loadRaw(t) }
            }
            return
        }
        // الأقسام الثلاثة مع بعض (كانت وحدة ورا الثانية، فالمسلسلات تنتظر المباشر والأفلام)
        for (t in listOf(ContentType.LIVE, ContentType.MOVIE, ContentType.SERIES))
            bgScope.launch { runCatching { loadRaw(t) } }
    }

    /** الذاكرة على وشك تخلص: نفضّي الأقسام اللي مو ظاهرة (ترجع بسرعة من نسخة الجهاز) */
    fun trim(keep: ContentType?) {
        for (t in ContentType.values()) if (t != keep) cache.remove(t)
    }

    @Volatile var visible: ContentType? = null

    /** المحتوى + قنوات DRM من اللوحة (في المباشر فقط، وما تنحفظ على الجهاز) */
    suspend fun load(type: ContentType, force: Boolean = false): Content {
        val c = loadRaw(type, force)
        // دمج قنوات DRM ينسخ القائمة كاملة: نسويه خارج الخيط الرئيسي (كان يعلّق الشاشات الضعيفة)
        return if (type == ContentType.LIVE) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { Drm.merge(c) } else c
    }

    private suspend fun loadRaw(type: ContentType, force: Boolean = false): Content = withContext(Dispatchers.IO) {
        // مسار سريع بدون قفل: عندنا نسخة؟ نعرضها فوراً، ولو قديمة نحدّثها بالخلفية
        if (!force) cache[type]?.let { c ->
            if (isStale(type)) refreshInBackground(type)
            return@withContext c
        }
        val p0 = prefs.profile
        val lock = if (p0 != null && p0.kind != Profile.XTREAM) mutex else typeLocks.getValue(type)
        lock.withLock {
            if (!force) cache[type]?.let { return@withLock it }
            val p = prefs.profile ?: if (type == ContentType.LIVE && Drm.hasChannels()) return@withLock Content(emptyList(), emptyList())
                else throw IOException("Not logged in")
            // أول فتح: نعرض النسخة المحفوظة على الجهاز مباشرة، ونحدّث من السيرفر بالخلفية
            if (!force && p.kind == Profile.XTREAM) {
                readDisk(p, type)?.let { (c, at) ->
                    cache[type] = c
                    loadedAt[type] = System.currentTimeMillis()
                    if (System.currentTimeMillis() - at > 10 * 60_000L) {
                        loadedAt[type] = 0L  // يعتبر قديم ⇒ أول طلب جاي يحدّثه بالخلفية
                        refreshInBackground(type)
                    }
                    return@withLock c
                }
            }
            val content = if (p.kind == Profile.XTREAM) {
                val x = xtream(p)
                // الأقسام والقنوات بطلبين متوازيين بدل ورا بعض
                kotlinx.coroutines.coroutineScope {
                    val cats = async { x.categories(type) }
                    val items = async { x.streams(type) }
                    Content(cats.await(), items.await())
                }
            } else {
                loadM3u(p, type, force || isStale(type))
            }
            cache[type] = content
            loadedAt[type] = System.currentTimeMillis()
            if (p.kind == Profile.XTREAM && content.items.isNotEmpty()) bgScope.launch { writeDisk(p, type, content) }
            content
        }
    }

    suspend fun episodes(item: StreamItem): List<Episode> = withContext(Dispatchers.IO) {
        if (item.key.startsWith(M3U_SERIES)) return@withContext m3uEpisodes[item.key] ?: emptyList()
        val p = prefs.profile ?: throw IOException("Not logged in")
        xtream(p).seriesEpisodes(item.id)
    }

    /** تفاصيل الفيلم (Xtream فقط) */
    suspend fun vodInfo(item: StreamItem): MediaInfo? = withContext(Dispatchers.IO) {
        val p = prefs.profile?.takeIf { it.kind == Profile.XTREAM } ?: return@withContext null
        if (!item.key.startsWith("M:")) return@withContext null
        runCatching { xtream(p).vodInfo(item.id) }.getOrNull()
    }

    /** تفاصيل المسلسل + الحلقات */
    suspend fun seriesDetails(item: StreamItem): Pair<MediaInfo?, List<Episode>> = withContext(Dispatchers.IO) {
        if (item.key.startsWith(M3U_SERIES)) return@withContext null to (m3uEpisodes[item.key] ?: emptyList())
        val p = prefs.profile ?: throw IOException("Not logged in")
        xtream(p).seriesDetails(item.id)
    }

    /** دليل البرامج للقناة (Xtream فقط) */
    /**
     * من وين نجيب دليل القناة: اشتراك Xtream مباشرة، أو رابط M3U من سيرفر Xtream
     * (get.php?username=…&password=…) — نطلع رقم القناة من آخر رابطها.
     */
    private fun epgSource(item: StreamItem): Pair<XtreamClient, String>? {
        val p = prefs.profile ?: return null
        val numeric = item.id.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
        val fromUrl = item.url?.let { Regex("/(\\d+)(?:\\.[A-Za-z0-9]+)?(?:\\?.*)?$").find(it)?.groupValues?.get(1) }
        return when (p.kind) {
            Profile.XTREAM -> (numeric ?: fromUrl)?.let { xtream(p) to it }
            Profile.M3U -> {
                val (server, user, pass) = xtreamFromM3u(p.m3uUrl) ?: return null
                val id = numeric ?: fromUrl ?: return null
                XtreamClient(App.http, server, user, pass, prefs.liveFormat) to id
            }
            else -> null
        }
    }

    /** دليل قصير، وإذا السيرفر رجّعه فاضي نجرب الجدول الكامل (بعض السيرفرات ما تدعم الأول) */
    private fun epgFor(item: StreamItem, limit: Int): List<EpgEntry> {
        val src = epgSource(item)
        if (src != null) {
            val (x, id) = src
            val short = runCatching { x.shortEpg(id, limit) }.getOrDefault(emptyList())
            if (short.isNotEmpty()) return short
            val now = System.currentTimeMillis() / 1000
            val full = runCatching { x.fullEpg(id) }.getOrDefault(emptyList()).filter { it.end > now }.take(limit)
            if (full.isNotEmpty()) return full
        }
        // آخر شي: دليل اللوحة (XMLTV) باسم القناة
        return PanelEpg.fetch(item.name, item.epgId, limit)
    }

    suspend fun epg(item: StreamItem): List<EpgEntry> = withContext(Dispatchers.IO) { epgFor(item, 6) }

    /** دليل برامج لعدة ساعات (للدليل الكامل): قصير لكن أطول من المعاينة */
    suspend fun epgLong(item: StreamItem): List<EpgEntry> = withContext(Dispatchers.IO) { epgFor(item, 24) }

    /** برامج الأرشيف (الإعادة) للقناة */
    suspend fun archiveEpg(streamId: String): List<EpgEntry> = withContext(Dispatchers.IO) {
        val p = prefs.profile?.takeIf { it.kind == Profile.XTREAM } ?: return@withContext emptyList()
        runCatching { xtream(p).fullEpg(streamId) }.getOrDefault(emptyList())
    }

    @Volatile private var tzOffset: Int? = null

    /** رابط تشغيل برنامج من الأرشيف */
    suspend fun timeshiftUrl(streamId: String, e: EpgEntry): String? = withContext(Dispatchers.IO) {
        val p = prefs.profile?.takeIf { it.kind == Profile.XTREAM } ?: return@withContext null
        val x = xtream(p)
        val off = tzOffset ?: runCatching { x.serverOffsetMinutes() }.getOrDefault(0).also { tzOffset = it }
        val minutes = (((e.end - e.start) + 59) / 60).toInt().coerceAtLeast(1)
        x.timeshiftUrl(streamId, e.start, minutes, off)
    }

    /** تاريخ انتهاء اشتراك Xtream بدون مسح البيانات المحمّلة. */
    suspend fun fetchExpiry(p: Profile): Long? = withContext(Dispatchers.IO) {
        runCatching { xtream(p).authenticate() }.getOrNull()
    }

    @Volatile var reloading = false

    /**
     * زر «تحديث البيانات»: ننزّل الأقسام الثلاثة من جديد بالخلفية، والقوائم الحالية تبقى
     * تفتح فوراً لين يخلص التحديث (كان يمسح كل شي فيصير فتح المباشر/الأفلام/المسلسلات بطيء).
     */
    fun reloadAll(onDone: (Boolean) -> Unit) {
        val p = prefs.profile ?: run { clear(); onDone(true); return }
        if (reloading) return
        reloading = true
        bgScope.launch {
            val types = ContentType.values().toList()
            val ok: Boolean = try {
                if (p.kind != Profile.XTREAM) {
                    val fresh = runCatching { fetchM3u(p.m3uUrl) }.getOrNull()
                    if (fresh.isNullOrEmpty()) false else {
                        mutex.withLock {
                            m3u = fresh
                            for (t in types) { cache[t] = loadM3u(p, t, false); loadedAt[t] = System.currentTimeMillis() }
                        }
                        true
                    }
                } else if (App.lowEnd) {
                    types.map { t -> runCatching { loadRaw(t, force = true) }.isSuccess }.all { it }
                } else {
                    kotlinx.coroutines.coroutineScope {
                        types.map { t -> async { runCatching { loadRaw(t, force = true) }.isSuccess } }.map { it.await() }
                    }.all { it }
                }
            } finally { reloading = false }
            withContext(Dispatchers.Main) { onDone(ok) }
        }
    }

    fun clear() {
        // «تحديث المحتوى»: نمسح النسخ المحفوظة عشان ينزل من جديد
        App.instance.filesDir.listFiles { f -> f.name.startsWith("catalog_") }?.forEach { it.delete() }
        cache.clear()
        loadedAt.clear()
        m3u = null
        m3uEpisodes.clear()
    }

    private fun loadM3u(p: Profile, type: ContentType, force: Boolean): Content {
        val all = (if (force) null else m3u) ?: fetchM3u(p.m3uUrl).also { m3u = it }
        if (type == ContentType.SERIES) {
            return buildM3uSeries(all.filter { M3uParser.classify(it.url) == ContentType.SERIES })
        }
        val cats = LinkedHashMap<String, Category>()
        val items = ArrayList<StreamItem>()
        for (e in all) {
            if (M3uParser.classify(e.url) != type) continue
            if (e.group !in cats) cats[e.group] = Category(e.group, e.group)
            items += StreamItem("U:${e.url}", e.url, e.name, e.logo, e.group, type, e.url)
        }
        return Content(cats.values.toList(), items)
    }

    /**
     * في قوائم M3U كل حلقة تأتي كعنصر مستقل ("Name S01 E05").
     * هنا نجمعها: مسلسل واحد ← مواسم ← حلقات.
     */
    private fun buildM3uSeries(entries: List<M3uEntry>): Content {
        class Acc(val name: String, val group: String, var logo: String?) {
            val eps = ArrayList<Episode>()
        }
        val cats = LinkedHashMap<String, Category>()
        val series = LinkedHashMap<String, Acc>()
        val singles = ArrayList<StreamItem>()
        for (e in entries) {
            if (e.group !in cats) cats[e.group] = Category(e.group, e.group)
            val parsed = parseEpisode(e.name)
            if (parsed == null) {
                singles += StreamItem("U:${e.url}", e.url, e.name, e.logo, e.group, ContentType.SERIES, e.url)
                continue
            }
            val (name, season, number) = parsed
            val key = "$M3U_SERIES${e.group}|${name.lowercase()}"
            val acc = series.getOrPut(key) { Acc(name, e.group, e.logo) }
            if (acc.logo == null) acc.logo = e.logo
            acc.eps += Episode(e.url, e.name, season, number, e.url, e.logo)
        }
        m3uEpisodes.clear()
        val items = ArrayList<StreamItem>()
        for ((key, a) in series) {
            m3uEpisodes[key] = a.eps.sortedWith(compareBy({ it.season }, { it.number }))
            // صورة المسلسل = الصورة المتكررة أكثر بين حلقاته (غالباً البوستر الحقيقي)
            val poster = a.eps.mapNotNull { it.icon?.takeIf { u -> u.isNotBlank() } }
                .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: a.logo
            items += StreamItem(key, key, a.name, poster, a.group, ContentType.SERIES, null)
        }
        items += singles
        return Content(cats.values.toList(), items)
    }

    private fun fetchM3u(url: String): List<M3uEntry> {
        App.http.newCall(Request.Builder().url(url.trim()).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val body = r.body ?: throw IOException("Empty response")
            return M3uParser.parse(body.charStream().buffered())
        }
    }
}
