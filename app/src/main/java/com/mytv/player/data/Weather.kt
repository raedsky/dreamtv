package com.mytv.player.data

import com.google.gson.JsonParser
import com.mytv.player.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import kotlin.math.roundToInt

/**
 * المنطقة ودرجة الحرارة للشاشة الرئيسية.
 * الموقع التقريبي من عنوان الإنترنت (ipwho.is) والطقس من open-meteo.com — كلاهما مجاني وبدون مفتاح.
 */
object Weather {
    data class Info(val place: String, val tempC: Int?, val code: Int? = null)

    private var cached: Info? = null
    private var cachedAt = 0L
    private const val TTL_MS = 30 * 60 * 1000L

    data class City(val name: String, val region: String?, val country: String?, val lat: Double, val lon: Double)

    private fun sp() = App.instance.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)

    /** المدينة اللي اختارها المستخدم (null = تلقائي من الإنترنت) */
    fun savedCity(): City? {
        val s = sp()
        val name = s.getString("w_city", null) ?: return null
        return City(name, null, null, s.getFloat("w_lat", 0f).toDouble(), s.getFloat("w_lon", 0f).toDouble())
    }

    fun saveCity(c: City?) {
        val e = sp().edit()
        if (c == null) e.remove("w_city").remove("w_lat").remove("w_lon")
        else e.putString("w_city", c.name).putFloat("w_lat", c.lat.toFloat()).putFloat("w_lon", c.lon.toFloat())
        e.apply()
        cached = null
    }

    /** البحث عن مدينة بالعربي أو الإنجليزي (open-meteo، مجاني) */
    suspend fun search(q: String): List<City> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://geocoding-api.open-meteo.com/v1/search?count=10&language=" + App.instance.lang() + "&name=" + java.net.URLEncoder.encode(q.trim(), "UTF-8")
            val arr = JsonParser.parseString(fetch(url)).asJsonObject.getAsJsonArray("results") ?: return@runCatching emptyList()
            arr.map { it.asJsonObject }.map { o ->
                City(o.str("name") ?: "", o.str("admin1"), o.str("country"), o.get("latitude").asDouble, o.get("longitude").asDouble)
            }
        }.getOrDefault(emptyList())
    }

    suspend fun get(): Info? = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        cached?.let { if (now - cachedAt < TTL_MS) return@withContext it }
        val info = runCatching {
            val chosen = savedCity()
            // تلقائي: 1) موقع الجهاز (جوال/تابلت بإذن الموقع) 2) عنوان الإنترنت
            val dev = if (chosen == null) deviceLocation() else null
            val geo = if (chosen == null && dev == null) JsonParser.parseString(fetch("https://ipwho.is/")).asJsonObject else null
            if (geo != null && geo.get("success")?.asBoolean == false) return@runCatching null
            val lat = chosen?.lat?.toString() ?: dev?.first?.toString() ?: geo?.str("latitude")
            val lon = chosen?.lon?.toString() ?: dev?.second?.toString() ?: geo?.str("longitude")
            // اسم المدينة بلغة التطبيق من الإحداثيات (يطلع «جدة» بدل Jeddah)
            val local = if (chosen == null && lat != null && lon != null) placeName(lat, lon) else null
            val city = chosen?.name ?: local ?: geo?.str("city")
            val country = geo?.str("country")
            var code: Int? = null
            val temp = if (lat != null && lon != null) runCatching {
                val w = JsonParser.parseString(
                    fetch("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,weather_code")
                ).asJsonObject
                val cur = w.getAsJsonObject("current")
                code = runCatching { cur.get("weather_code").asInt }.getOrNull()
                cur.get("temperature_2m").asDouble.roundToInt()
            }.getOrNull() else null
            Info(city ?: country ?: "", temp, code)
        }.getOrNull()
        if (info != null) { cached = info; cachedAt = now }
        info
    }

    /** آخر موقع معروف للجهاز (بدون تشغيل GPS) — يحتاج إذن الموقع، والشاشات غالباً ما عندها */
    @android.annotation.SuppressLint("MissingPermission")
    private fun deviceLocation(): Pair<Double, Double>? = runCatching {
        val ctx = App.instance
        if (androidx.core.content.ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.ACCESS_COARSE_LOCATION)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) return null
        val lm = ctx.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
        lm.getProviders(true).mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .filter { System.currentTimeMillis() - it.time < 3L * 24 * 3600_000 }
            .maxByOrNull { it.time }?.let { it.latitude to it.longitude }
    }.getOrNull()

    /** اسم المنطقة من الإحداثيات (BigDataCloud المجاني، بدون مفتاح) */
    private fun placeName(lat: String, lon: String): String? = runCatching {
        val o = JsonParser.parseString(fetch("https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=$lat&longitude=$lon&localityLanguage=" + App.instance.lang())).asJsonObject
        listOf("city", "locality", "principalSubdivision").firstNotNullOfOrNull { k -> o.str(k)?.takeIf { it.isNotBlank() } }
    }.getOrNull()

    fun clearCache() { cached = null }

    private fun fetch(url: String): String =
        App.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            r.body?.string() ?: ""
        }
}
