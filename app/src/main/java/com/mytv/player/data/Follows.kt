package com.mytv.player.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.mytv.player.App

/** متابعة المسلسلات: تنبيه لما تنزل حلقات جديدة */
object Follows {
    data class F(val item: StreamItem, val count: Int, val newCount: Int = 0)

    private val gson = Gson()
    private val type = object : TypeToken<MutableMap<String, F>>() {}.type
    private fun sp() = App.instance.getSharedPreferences("follows" + Profiles.suffix(), Context.MODE_PRIVATE)

    fun all(): MutableMap<String, F> =
        runCatching { gson.fromJson<MutableMap<String, F>>(sp().getString("map", null), type) }.getOrNull() ?: mutableMapOf()

    private fun save(m: Map<String, F>) { sp().edit().putString("map", gson.toJson(m)).apply() }

    fun isFollowed(key: String) = all().containsKey(key)

    fun follow(item: StreamItem, count: Int) { val m = all(); m[item.key] = F(item, count); save(m) }
    fun unfollow(key: String) { val m = all(); m.remove(key); save(m) }

    /** فتح المسلسل: نعتبر الحلقات الجديدة شافها */
    fun seen(key: String, count: Int) {
        val m = all(); val f = m[key] ?: return
        if (f.count != count || f.newCount != 0) { m[key] = f.copy(count = count, newCount = 0); save(m) }
    }

    /** يفحص كل المسلسلات المتابعة ويرجع اللي نزل لها حلقات جديدة: (العنصر، عدد الجديد) */
    suspend fun check(): List<Pair<StreamItem, Int>> {
        val m = all()
        if (m.isEmpty()) return emptyList()
        val out = ArrayList<Pair<StreamItem, Int>>()
        var changed = false
        for ((k, f) in m.toMap()) {
            val eps = runCatching { App.instance.repo.seriesDetails(f.item).second }.getOrNull() ?: continue
            if (eps.size > f.count) {
                val n = eps.size - f.count
                out += f.item to n
                m[k] = f.copy(count = eps.size, newCount = f.newCount + n)
                changed = true
            }
        }
        if (changed) save(m)
        return out
    }

    var lastCheck: Long
        get() = sp().getLong("last", 0L)
        set(v) { sp().edit().putLong("last", v).apply() }
}
