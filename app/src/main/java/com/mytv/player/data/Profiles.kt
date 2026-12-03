package com.mytv.player.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.mytv.player.App
import java.util.UUID

/** ملف شخصي: كل فرد له مفضلته وسجل مشاهدته. [kids] = ملف أطفال (الباقات المقفولة مخفية) */
data class UserProfile(val id: String, val name: String, val kids: Boolean = false, val color: Int = 0)

object Profiles {
    const val MAIN = "main"
    private val gson = Gson()
    private val type = object : TypeToken<MutableList<UserProfile>>() {}.type
    private fun sp() = App.instance.getSharedPreferences("profiles", Context.MODE_PRIVATE)

    val colors = intArrayOf(0xFFF59E0B.toInt(), 0xFF3B82F6.toInt(), 0xFF22C55E.toInt(), 0xFFEC4899.toInt(),
        0xFFA855F7.toInt(), 0xFFEF4444.toInt(), 0xFF14B8A6.toInt())

    fun list(): MutableList<UserProfile> {
        val l = runCatching { gson.fromJson<MutableList<UserProfile>>(sp().getString("list", null), type) }.getOrNull()
        if (l.isNullOrEmpty()) return mutableListOf(UserProfile(MAIN, "", false, colors[0]))
        return l
    }

    private fun save(l: List<UserProfile>) { sp().edit().putString("list", gson.toJson(l)).apply() }

    fun current(): UserProfile {
        val id = sp().getString("current", MAIN)
        return list().firstOrNull { it.id == id } ?: list().first()
    }

    /** لاحقة أسماء ملفات الحفظ (الملف الرئيسي يستخدم الملفات القديمة كما هي) */
    fun suffix(id: String = current().id) = if (id == MAIN) "" else "_$id"

    fun add(name: String, kids: Boolean): UserProfile {
        val l = list()
        val p = UserProfile(UUID.randomUUID().toString().take(8), name.trim(), kids, colors[l.size % colors.size])
        l += p; save(l); return p
    }

    fun update(p: UserProfile) { val l = list(); val i = l.indexOfFirst { it.id == p.id }; if (i >= 0) { l[i] = p; save(l) } }

    fun delete(id: String) {
        if (id == MAIN) return
        val l = list(); l.removeAll { it.id == id }; save(l)
        for (n in listOf("groups", "watch")) App.instance.deleteSharedPreferences(n + suffix(id))
        if (sp().getString("current", MAIN) == id) setCurrent(MAIN)
    }

    fun setCurrent(id: String) {
        sp().edit().putString("current", id).apply()
        App.instance.reloadProfileStores()
    }

    fun multiple() = list().size > 1
}
