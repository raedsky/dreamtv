package com.mytv.player.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.gson.Gson
import com.mytv.player.App
import com.mytv.player.PanelConfig
import com.mytv.player.ui.Images
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/**
 * معلومات الأفلام والمسلسلات من TMDB (عبر اللوحة — المفتاح محفوظ في السيرفر):
 * القصة بلغة التطبيق، التقييم، الممثلين بصورهم، الإعلان، الخلفية.
 * تكمّل اللي ناقص من سيرفر Xtream.
 */
object Tmdb {
    data class Person(val name: String = "", val character: String? = null, val photo: String? = null)
    data class Info(
        val ok: Boolean = false, val title: String? = null, val overview: String? = null, val rating: String? = null,
        val year: String? = null, val genres: String? = null, val runtime: String? = null,
        val backdrop: String? = null, val poster: String? = null, val director: String? = null,
        val trailer: String? = null, val cast: List<Person>? = null
    )

    private val cache = HashMap<String, Info?>()

    private fun api() = PanelConfig.API_URL.substringBeforeLast('/') + "/tmdb_api.php"

    suspend fun fetch(name: String, series: Boolean): Info? = withContext(Dispatchers.IO) {
        if (!PanelConfig.enabled || name.isBlank()) return@withContext null
        val lang = App.instance.lang()
        val k = "$series|$lang|$name"
        synchronized(cache) { if (cache.containsKey(k)) return@withContext cache[k] }
        val r = runCatching {
            val url = api().toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("type", if (series) "tv" else "movie")
                .addQueryParameter("q", name)
                .addQueryParameter("lang", lang).build()
            App.http.newCall(Request.Builder().url(url).build()).execute().use {
                if (!it.isSuccessful) null else Gson().fromJson(it.body?.string(), Info::class.java)
            }
        }.getOrNull()?.takeIf { it.ok }
        synchronized(cache) { cache[k] = r }
        r
    }

    private val arabic = Regex("[\\u0600-\\u06FF]")

    /** يدمج معلومات TMDB مع معلومات السيرفر: السيرفر أولاً، و TMDB يكمّل الناقص */
    fun merge(base: MediaInfo?, t: Info?): MediaInfo? {
        if (t == null) return base
        val b = base ?: MediaInfo()
        val plot = b.plot?.trim().orEmpty()
        // القصة بلغة التطبيق: إذا قصة السيرفر بلغة ثانية نستخدم TMDB
        val wantAr = App.instance.lang() == "ar"
        val plotLangOk = plot.isNotEmpty() && (arabic.containsMatchIn(plot) == wantAr)
        return b.copy(
            plot = if (plotLangOk || t.overview.isNullOrBlank()) b.plot else t.overview,
            genre = b.genre?.takeIf { it.isNotBlank() } ?: t.genres,
            cast = b.cast?.takeIf { it.isNotBlank() } ?: t.cast?.take(8)?.joinToString(", ") { it.name },
            director = b.director?.takeIf { it.isNotBlank() } ?: t.director,
            release = b.release?.takeIf { it.isNotBlank() } ?: t.year,
            duration = b.duration?.takeIf { it.isNotBlank() } ?: t.runtime,
            rating = b.rating?.takeIf { it.isNotBlank() } ?: t.rating,
            backdrop = b.backdrop?.takeIf { it.isNotBlank() } ?: t.backdrop,
            cover = b.cover?.takeIf { it.isNotBlank() } ?: t.poster,
            trailer = b.trailer?.takeIf { it.isNotBlank() } ?: t.trailer
        )
    }

    /** تشغيل الإعلان: تطبيق يوتيوب (أو المتصفح) */
    fun playTrailer(ctx: Context, trailer: String) {
        val id = Regex("(?:v=|youtu\\.be/|embed/)([A-Za-z0-9_-]{6,})").find(trailer)?.groupValues?.get(1)
            ?: trailer.takeIf { !it.startsWith("http") }
        val tries = listOfNotNull(
            id?.let { Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$it")) },
            Intent(Intent.ACTION_VIEW, Uri.parse(if (id != null) "https://www.youtube.com/watch?v=$id" else trailer))
        )
        for (i in tries) {
            if (runCatching { ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)) return
        }
        android.widget.Toast.makeText(ctx, com.mytv.player.R.string.trailer_no_app, android.widget.Toast.LENGTH_LONG).show()
    }

    /** صف الممثلين بالصور تحت سطر «بطولة» */
    fun castStrip(anchor: TextView, cast: List<Person>?, compact: Boolean = false): View? {
        val parent = anchor.parent as? ViewGroup ?: return null
        parent.findViewWithTag<android.view.View>("cast_strip")?.let { parent.removeView(it) }
        val list = cast?.filter { !it.photo.isNullOrBlank() }?.take(10).orEmpty()
        if (list.size < 2) return null
        val ctx = anchor.context
        val dp = ctx.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for (p in list) {
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            }
            val img = ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                clipToOutline = true
                outlineProvider = object : android.view.ViewOutlineProvider() {
                    override fun getOutline(v: android.view.View, o: android.graphics.Outline) { o.setOval(0, 0, v.width, v.height) }
                }
            }
            Images.load(img, p.photo)
            val sz = if (compact) 50 else 58
            col.addView(img, LinearLayout.LayoutParams(px(sz), px(sz)))
            col.addView(TextView(ctx).apply {
                text = p.name; textSize = 11f; maxLines = if (compact) 1 else 2; gravity = Gravity.CENTER
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(0xE6FFFFFF.toInt())
            }, LinearLayout.LayoutParams(px(78), ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
            row.addView(col, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = px(6) })
        }
        val scroll = HorizontalScrollView(ctx).apply {
            tag = "cast_strip"; isHorizontalScrollBarEnabled = false; isFocusable = false
            clipChildren = true; clipToPadding = true
            addView(row)
            // ما نطلع برا العمود أبداً (العمود حوله ما يقص)، ونخلي بس الصور اللي تنعرض كاملة
            addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
                v.clipBounds = android.graphics.Rect(0, 0, r - l, b - t)
                val avail = r - l
                var used = 0
                var keep = 0
                for (i in 0 until row.childCount) {
                    val c = row.getChildAt(i)
                    val w = c.width + ((c.layoutParams as? ViewGroup.MarginLayoutParams)?.marginEnd ?: 0)
                    if (w <= 0) { keep = row.childCount; break }
                    if (used + w - px(6) > avail) break
                    used += w; keep++
                }
                if (keep in 1 until row.childCount) v.post { while (row.childCount > keep) row.removeViewAt(row.childCount - 1) }
            }
        }
        parent.addView(scroll, parent.indexOfChild(anchor) + 1,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(if (compact) 12 else 8) })
        return scroll
    }

    // ===== البحث باسم الممثل أو المخرج =====
    data class Work(val m: String = "", val y: Int = 0, val t: List<String>? = null)
    data class PersonWorks(val ok: Boolean = false, val name: String? = null, val photo: String? = null, val works: List<Work>? = null)

    private val personCache = HashMap<String, PersonWorks?>()

    /** أعمال الشخص من TMDB (عبر اللوحة) — null إذا ما لقيناه */
    suspend fun person(q: String): PersonWorks? = withContext(Dispatchers.IO) {
        if (!PanelConfig.enabled || q.length < 3) return@withContext null
        val lang = App.instance.lang()
        val k = "$lang|${q.lowercase()}"
        synchronized(personCache) { if (personCache.containsKey(k)) return@withContext personCache[k] }
        val r = runCatching {
            val url = api().toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("act", "person").addQueryParameter("q", q)
                .addQueryParameter("lang", lang).build()
            App.http.newCall(Request.Builder().url(url).build()).execute().use {
                if (!it.isSuccessful) null else Gson().fromJson(it.body?.string(), PersonWorks::class.java)
            }
        }.getOrNull()?.takeIf { it.ok && !it.works.isNullOrEmpty() }
        synchronized(personCache) { personCache[k] = r }
        r
    }

    private val reTag = Regex("^\\s*(\\[[^\\]]{1,12}\\]|\\|[^|]{1,12}\\||[A-Z]{2,4}\\s*[:\\-|]\\s)\\s*")
    private val reYear = Regex("[\\(\\[]?\\b(19[2-9]\\d|20[0-4]\\d)\\b[\\)\\]]?")
    private val reQuality = Regex("\\b(4k|uhd|fhd|hd|sd|hevc|x265|x264|1080p?|720p?|2160p?|multi\\s*sub|dubbed|مدبلج|مترجم)\\b", RegexOption.IGNORE_CASE)
    private val reTashkeel = Regex("[\\u064B-\\u0652\\u0640]")
    private val reNonWord = Regex("[^\\p{L}\\p{N}]+")

    /** يوحّد الاسم للمقارنة: بدون بادئة اللغة والسنة والجودة والرموز */
    fun norm(name: String): String {
        var s = name
        repeat(2) { s = s.replace(reTag, "") }
        s = s.replace(reYear, " ").replace(reQuality, " ").lowercase()
            .replace(reTashkeel, "")
            .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا').replace('ة', 'ه').replace('ى', 'ي')
            .replace("&", " and ")
        return s.replace(reNonWord, " ").trim().removePrefix("the ").trim()
    }

    private fun yearOf(name: String): Int = reYear.find(name)?.groupValues?.get(1)?.toIntOrNull() ?: 0

    /** يطابق أعمال الشخص مع قائمة الأفلام/المسلسلات اللي عند المشترك */
    fun matchWorks(p: PersonWorks?, items: List<StreamItem>, series: Boolean): List<StreamItem> {
        val works = p?.works?.filter { (it.m == "tv") == series } ?: return emptyList()
        if (works.isEmpty() || items.isEmpty()) return emptyList()
        val index = HashMap<String, MutableList<StreamItem>>()
        for (it in items) { val n = norm(it.name); if (n.length >= 2) index.getOrPut(n) { mutableListOf() }.add(it) }
        val out = LinkedHashSet<StreamItem>()
        for (w in works) for (t in w.t.orEmpty()) {
            val hits = index[norm(t)] ?: continue
            for (h in hits) {
                val y = yearOf(h.name)
                if (y != 0 && w.y != 0 && kotlin.math.abs(y - w.y) > 1) continue   // نفس الاسم بس فيلم ثاني
                out.add(h)
            }
        }
        return out.toList()
    }
}
