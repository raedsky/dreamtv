package com.mytv.player.data

import com.google.gson.Gson
import com.mytv.player.App
import com.mytv.player.PanelConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/**
 * دليل البرامج من اللوحة (ملف XMLTV يحطه المدير): يكمّل القنوات اللي سيرفر الاشتراك ما يرسل لها دليل.
 */
object PanelEpg {
    private data class Item(val title: String? = null, val start: Long = 0, val end: Long = 0, val description: String? = null)
    private data class Resp(val ok: Boolean = false, val epg: List<Item>? = null)

    /** كاش: اسم القناة → (البرامج، وقت الجلب) */
    private val cache = HashMap<String, Pair<List<EpgEntry>, Long>>()

    /** يُستدعى من خيط خلفي */
    fun fetch(name: String, epgId: String?, limit: Int): List<EpgEntry> {
        if (!PanelConfig.enabled || name.isBlank()) return emptyList()
        val k = "$name|${epgId.orEmpty()}|$limit"
        val now = System.currentTimeMillis()
        synchronized(cache) {
            cache[k]?.let { (list, at) ->
                if (now - at < 10 * 60_000 && list.all { it.end > now / 1000 } ) return list
            }
        }
        val list = runCatching {
            val url = (PanelConfig.API_URL.substringBeforeLast('/') + "/epg_api.php").toHttpUrlOrNull()!!.newBuilder()
                .addQueryParameter("name", name)
                .apply { if (!epgId.isNullOrBlank()) addQueryParameter("id", epgId) }
                .addQueryParameter("limit", limit.toString()).build()
            App.http.newCall(Request.Builder().url(url).build()).execute().use {
                if (!it.isSuccessful) null else Gson().fromJson(it.body?.string(), Resp::class.java)
            }
        }.getOrNull()?.epg.orEmpty()
            .filter { it.end > now / 1000 && !it.title.isNullOrBlank() }
            .map { EpgEntry(it.title!!, it.start, it.end, it.description) }
        synchronized(cache) { cache[k] = list to now }
        return list
    }
}
