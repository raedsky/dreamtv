package com.mytv.player.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.UUID

/**
 * يحفظ القروبات الخاصة والمفضلة لكل قسم (مباشر / أفلام / مسلسلات) بشكل منفصل.
 */
class GroupStore(context: Context, suffix: String = "") {
    private val sp = context.getSharedPreferences("groups$suffix", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val groupListType = object : TypeToken<MutableList<UserGroup>>() {}.type
    private val stringListType = object : TypeToken<MutableList<String>>() {}.type

    // ---------- القروبات ----------

    fun groups(type: ContentType): MutableList<UserGroup> {
        val json = sp.getString("g_${type.name}", null) ?: return mutableListOf()
        return runCatching { gson.fromJson<MutableList<UserGroup>>(json, groupListType) }
            .getOrNull() ?: mutableListOf()
    }

    private fun saveGroups(type: ContentType, list: List<UserGroup>) {
        sp.edit().putString("g_${type.name}", gson.toJson(list)).putLong("rev", System.currentTimeMillis()).apply()
    }

    // ---------- المزامنة مع اللوحة (المفضلة + القروبات) ----------

    /** وقت آخر تعديل محلي على المفضلة أو القروبات */
    var rev: Long
        get() = sp.getLong("rev", 0L)
        set(v) { sp.edit().putLong("rev", v).apply() }

    data class Snapshot(val fav: Map<String, List<String>> = emptyMap(), val groups: Map<String, List<UserGroup>> = emptyMap())

    fun export(): Snapshot = Snapshot(
        ContentType.values().associate { it.name to favorites(it).toList() },
        ContentType.values().associate { it.name to groups(it).toList() })

    /** يستبدل المفضلة والقروبات بنسخة اللوحة */
    fun import(s: Snapshot, remoteRev: Long) {
        val e = sp.edit()
        for (t in ContentType.values()) {
            s.fav[t.name]?.let { e.putString("f_${t.name}", gson.toJson(it)) }
            s.groups[t.name]?.let { e.putString("g_${t.name}", gson.toJson(it)) }
        }
        e.putLong("rev", remoteRev).apply()
    }

    fun add(type: ContentType, name: String): UserGroup {
        val list = groups(type)
        val g = UserGroup(UUID.randomUUID().toString(), name.trim(), mutableListOf())
        list += g
        saveGroups(type, list)
        return g
    }

    fun rename(type: ContentType, id: String, name: String) {
        val list = groups(type)
        list.find { it.id == id }?.name = name.trim()
        saveGroups(type, list)
    }

    fun delete(type: ContentType, id: String) {
        val list = groups(type)
        list.removeAll { it.id == id }
        saveGroups(type, list)
    }

    fun setMember(type: ContentType, groupId: String, key: String, member: Boolean) {
        val list = groups(type)
        val g = list.find { it.id == groupId } ?: return
        if (member) {
            if (key !in g.items) g.items += key
        } else {
            g.items.remove(key)
        }
        saveGroups(type, list)
    }

    /** يضيف مجموعة عناصر دفعة واحدة (مثلاً كل قنوات تصنيف معيّن). */
    fun addAll(type: ContentType, groupId: String, keys: List<String>): Int {
        val list = groups(type)
        val g = list.find { it.id == groupId } ?: return 0
        val existing = g.items.toHashSet()
        var added = 0
        for (k in keys) if (existing.add(k)) { g.items += k; added++ }
        saveGroups(type, list)
        return added
    }

    // ---------- المشاهدات الأخيرة ----------

    fun recents(type: ContentType): MutableList<String> {
        val json = sp.getString("r_${type.name}", null) ?: return mutableListOf()
        return runCatching { gson.fromJson<MutableList<String>>(json, stringListType) }
            .getOrNull() ?: mutableListOf()
    }

    /** يضيف العنصر في أول القائمة (آخر 50 عنصر فقط). */
    fun addRecent(type: ContentType, key: String) {
        val list = recents(type)
        list.remove(key)
        list.add(0, key)
        while (list.size > 50) list.removeAt(list.size - 1)
        sp.edit().putString("r_${type.name}", gson.toJson(list)).apply()
    }

    fun removeRecents(type: ContentType, keys: Collection<String>) {
        val list = recents(type)
        list.removeAll(keys.toSet())
        sp.edit().putString("r_${type.name}", gson.toJson(list)).apply()
    }

    fun clearRecents(type: ContentType) {
        sp.edit().remove("r_${type.name}").apply()
    }

    // ---------- المفضلة ----------

    fun favorites(type: ContentType): MutableList<String> {
        val json = sp.getString("f_${type.name}", null) ?: return mutableListOf()
        return runCatching { gson.fromJson<MutableList<String>>(json, stringListType) }
            .getOrNull() ?: mutableListOf()
    }

    /** يرجع true إذا أصبح العنصر في المفضلة. */
    fun toggleFavorite(type: ContentType, key: String): Boolean {
        val list = favorites(type)
        val nowFav = if (key in list) { list.remove(key); false } else { list += key; true }
        sp.edit().putString("f_${type.name}", gson.toJson(list)).putLong("rev", System.currentTimeMillis()).apply()
        return nowFav
    }

    // ---------- العناصر والباقات المخفية ----------

    private val mapType = object : TypeToken<LinkedHashMap<String, String>>() {}.type

    private fun readMap(name: String): LinkedHashMap<String, String> {
        val json = sp.getString(name, null) ?: return LinkedHashMap()
        return runCatching { gson.fromJson<LinkedHashMap<String, String>>(json, mapType) }.getOrNull() ?: LinkedHashMap()
    }

    /** الباقات (تصنيفات السيرفر) المخفية: id -> الاسم */
    fun hiddenCategories(type: ContentType): LinkedHashMap<String, String> = readMap("hc_${type.name}")

    /** العناصر المخفية (قنوات/أفلام/مسلسلات): key -> الاسم */
    fun hiddenItems(type: ContentType): LinkedHashMap<String, String> = readMap("hi_${type.name}")

    fun setCategoryHidden(type: ContentType, id: String, name: String, hidden: Boolean) {
        val m = hiddenCategories(type)
        if (hidden) m[id] = name else m.remove(id)
        sp.edit().putString("hc_${type.name}", gson.toJson(m)).apply()
    }

    fun setItemHidden(type: ContentType, key: String, name: String, hidden: Boolean) {
        val m = hiddenItems(type)
        if (hidden) m[key] = name else m.remove(key)
        sp.edit().putString("hi_${type.name}", gson.toJson(m)).apply()
    }

    // ---------- ترتيب المستخدم: الباقات، والقنوات داخل كل باقة ----------

    private fun readList(name: String): MutableList<String> =
        runCatching { gson.fromJson<MutableList<String>>(sp.getString(name, null) ?: "[]", stringListType) }.getOrNull() ?: mutableListOf()

    /** ترتيب الباقات (ids) — اللي مو في القائمة تجي بعدها بترتيب السيرفر */
    fun categoryOrder(type: ContentType): MutableList<String> = readList("co_${type.name}")
    fun setCategoryOrder(type: ContentType, ids: List<String>) { sp.edit().putString("co_${type.name}", gson.toJson(ids)).apply() }

    /** ترتيب العناصر داخل باقة (keys) */
    fun itemOrder(type: ContentType, catId: String): MutableList<String> = readList("io_${type.name}_$catId")
    fun setItemOrder(type: ContentType, catId: String, keys: List<String>) { sp.edit().putString("io_${type.name}_$catId", gson.toJson(keys)).apply() }
    fun clearOrders(type: ContentType) {
        val e = sp.edit()
        sp.all.keys.filter { it == "co_${type.name}" || it.startsWith("io_${type.name}_") }.forEach { e.remove(it) }
        e.apply()
    }

    /** يرتّب حسب قائمة محفوظة: المحفوظ أول بترتيبه، والباقي بعده بترتيبه الأصلي */
    fun <T> applyOrder(list: List<T>, order: List<String>, key: (T) -> String): List<T> {
        if (order.isEmpty()) return list
        val pos = HashMap<String, Int>(order.size * 2).also { m -> order.forEachIndexed { i, k -> m[k] = i } }
        return list.withIndex().sortedBy { pos[key(it.value)] ?: (order.size + it.index) }.map { it.value }
    }

    // ---------- نقل قناة أو باقة كاملة إلى باقة ثانية (غير المفضلة والقروبات) ----------

    /** قناة منقولة: key -> id الباقة الجديدة */
    fun movedItems(type: ContentType): LinkedHashMap<String, String> = readMap("im_${type.name}")
    /** باقة مدموجة في باقة ثانية: id -> id الباقة الجديدة */
    fun mergedCategories(type: ContentType): LinkedHashMap<String, String> = readMap("cm_${type.name}")

    fun moveItemTo(type: ContentType, key: String, catId: String?) {
        val m = movedItems(type); if (catId == null) m.remove(key) else m[key] = catId
        sp.edit().putString("im_${type.name}", gson.toJson(m)).apply()
    }

    fun mergeCategoryInto(type: ContentType, id: String, target: String?) {
        val m = mergedCategories(type)
        if (target == null) m.remove(id) else {
            m[id] = target
            // اللي كانت مدموجة في هالباقة تروح معها للجديدة (ما نخلي سلسلة)
            for ((k, v) in m.entries.toList()) if (v == id) m[k] = target
            m.remove(target)
        }
        sp.edit().putString("cm_${type.name}", gson.toJson(m)).apply()
    }
}
