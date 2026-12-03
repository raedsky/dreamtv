package com.mytv.player.data

import android.util.Base64

/**
 * قنوات DRM القادمة من اللوحة.
 * تنضاف للمباشر كباقات، والمشغّل يقرأ منها نوع الحماية ورابط الترخيص والمفاتيح والـ Headers.
 */
object Drm {
    @Volatile private var list: List<PanelDrm> = emptyList()
    @Volatile private var loaded = false

    private const val CAT = "DRM:"

    fun update(l: List<PanelDrm>?) {
        list = l.orEmpty().filter { !it.url.isNullOrBlank() }
        loaded = true
    }

    private fun all(): List<PanelDrm> {
        if (!loaded) update(Panel.cached()?.drm)
        return list
    }

    fun hasChannels() = all().isNotEmpty()

    /** يضيف باقات DRM في أول قائمة المباشر */
    fun merge(c: Repository.Content): Repository.Content {
        val l = all()
        if (l.isEmpty()) return c
        val cats = LinkedHashMap<String, Category>()
        val items = ArrayList<StreamItem>(l.size)
        for (d in l) {
            val g = d.group?.takeIf { it.isNotBlank() } ?: "DRM"
            cats.getOrPut(CAT + g) { Category(CAT + g, g) }
            items += StreamItem("D:${d.id}", "D${d.id}", d.name ?: "Channel", d.logo?.takeIf { it.isNotBlank() },
                CAT + g, ContentType.LIVE, d.url)
        }
        return Repository.Content(cats.values.toList() + c.categories, items + c.items)
    }

    /** بيانات الحماية للرابط (إذا كان رابط قناة DRM) */
    fun forUrl(url: String?): PanelDrm? {
        if (url.isNullOrBlank()) return null
        return all().firstOrNull { it.url == url }
    }

    /** Headers + User-Agent لأي طلب على نفس سيرفر قناة DRM */
    fun headersForHost(host: String?): Map<String, String>? {
        if (host.isNullOrBlank()) return null
        val d = all().firstOrNull { runCatching { java.net.URI(it.url).host }.getOrNull().equals(host, true) } ?: return null
        val h = HashMap(d.headers.orEmpty())
        d.ua?.takeIf { it.isNotBlank() }?.let { h["User-Agent"] = it }
        return h.takeIf { it.isNotEmpty() }
    }

    /** ترخيص ClearKey محلي بصيغة JSON من مفاتيح KID:KEY */
    fun clearKeyJson(d: PanelDrm): ByteArray? {
        val keys = d.keys.orEmpty().mapNotNull { k ->
            val p = k.trim().split(':')
            if (p.size != 2 || p[0].length != 32 || p[1].length != 32) null else p[0] to p[1]
        }
        if (keys.isEmpty()) return null
        fun b64(hex: String): String {
            val bytes = ByteArray(hex.length / 2) { i -> hex.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
            return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        }
        val arr = keys.joinToString(",") { (kid, key) -> """{"kty":"oct","kid":"${b64(kid)}","k":"${b64(key)}"}""" }
        return """{"keys":[$arr],"type":"temporary"}""".toByteArray()
    }
}
