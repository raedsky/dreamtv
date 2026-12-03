package com.mytv.player.data

import android.content.Context

/**
 * يحفظ آخر مكان وصلت له في كل فيلم / حلقة، وآخر حلقة شاهدتها في كل مسلسل.
 * المفتاح: StreamItem.key للأفلام، و "E:<id>" للحلقات.
 */
class WatchStore(context: Context, suffix: String = "") {
    private val sp = context.getSharedPreferences("watch$suffix", Context.MODE_PRIVATE)
    private val gson = com.google.gson.Gson()

    /** عنصر في «أكمل المشاهدة» */
    data class Cont(
        val key: String, val title: String, val url: String, val icon: String? = null,
        val seriesKey: String? = null, val series: StreamItem? = null,
        val subQuery: String? = null, val season: Int? = null, val episode: Int? = null,
        val position: Long = 0, val duration: Long = 0, val at: Long = 0
    ) {
        val percent: Int get() = if (duration > 0) ((position * 100) / duration).toInt().coerceIn(0, 100) else 0
    }

    private val contType = object : com.google.gson.reflect.TypeToken<MutableList<Cont>>() {}.type

    fun continueList(): MutableList<Cont> =
        runCatching { gson.fromJson<MutableList<Cont>>(sp.getString("continue", null), contType) }.getOrNull() ?: mutableListOf()

    /** يحدّث «أكمل المشاهدة»: المسلسل يظهر مرة وحدة (آخر حلقة)، واللي خلص ينشال */
    fun touchContinue(c: Cont) {
        val list = continueList()
        list.removeAll { it.key == c.key || (c.seriesKey != null && it.seriesKey == c.seriesKey) }
        val finished = c.duration > 0 && c.position >= c.duration * 95 / 100
        if (!finished && c.position > 30_000) list.add(0, c.copy(at = System.currentTimeMillis()))
        while (list.size > 20) list.removeAt(list.size - 1)
        sp.edit().putString("continue", gson.toJson(list)).apply()
    }

    fun removeContinue(key: String) {
        val list = continueList()
        if (list.removeAll { it.key == key }) sp.edit().putString("continue", gson.toJson(list)).apply()
    }

    data class Progress(val position: Long, val duration: Long) {
        val percent: Int get() = if (duration > 0) ((position * 100) / duration).toInt().coerceIn(0, 100) else 0
    }

    fun get(key: String): Progress? {
        val v = sp.getString("p_$key", null) ?: return null
        val parts = v.split(',')
        val pos = parts.getOrNull(0)?.toLongOrNull() ?: return null
        val dur = parts.getOrNull(1)?.toLongOrNull() ?: 0
        return Progress(pos, dur)
    }

    /** مكان الاستئناف (null إذا لم يبدأ أو انتهى تقريباً) */
    fun resumePosition(key: String): Long? {
        val p = get(key) ?: return null
        if (p.position < 15_000) return null
        if (p.duration > 0 && p.position > p.duration - 60_000) return null
        return p.position
    }

    fun isWatched(key: String): Boolean = sp.getBoolean("w_$key", false)

    fun save(key: String, position: Long, duration: Long, seriesKey: String?) {
        val e = sp.edit()
        val finished = duration > 0 && position >= duration * 95 / 100
        if (finished) {
            e.remove("p_$key").putBoolean("w_$key", true)
        } else if (position > 5_000) {
            e.putString("p_$key", "$position,$duration")
        }
        if (seriesKey != null) e.putString("last_$seriesKey", key)
        e.commit()
    }

    /** مفتاح آخر حلقة شوهدت في المسلسل */
    fun lastEpisode(seriesKey: String): String? = sp.getString("last_$seriesKey", null)

    companion object {
        fun episodeKey(e: Episode) = "E:${e.id}"

        fun format(ms: Long): String {
            val s = ms / 1000
            val h = s / 3600
            val m = (s % 3600) / 60
            val sec = s % 60
            return if (h > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, sec)
                   else String.format(java.util.Locale.US, "%02d:%02d", m, sec)
        }
    }
}
