package com.mytv.player.data

import com.mytv.player.App
import com.mytv.player.ui.PlayQueue

/**
 * الرابط الاحتياطي: إذا القناة علّقت نجرّب نفس القناة من مكان ثاني في القائمة
 * (نفس الاسم بجودة/نسخة ثانية مثل HD و FHD و Backup).
 */
object Backup {
    private val tags = Regex("\\b(4k|uhd|fhd|hd|sd|hq|lq|hevc|h265|h\\.265|h264|backup|bkp|bk|vip|multi|raw|50fps|60fps|1080p?|720p?|480p?|alt|\\d{1,2}fps)\\b")

    private val reSymbols = Regex("[ᴴᴰᶠᵁˢ◉●★☆⭐|]+")
    private val reBrackets = Regex("[\\(\\[\\{][^\\)\\]\\}]*[\\)\\]\\}]")
    private val reNonWord = Regex("[^\\p{L}\\p{N}]")
    private val reUhd = Regex("4k|uhd|2160", RegexOption.IGNORE_CASE)

    /** الاسم بدون الجودة والرموز. البادئة (AR: / FR:) تبقى عشان ما نخلط بين دولتين */
    fun norm(name: String): String {
        var s = name.lowercase()
        s = s.replace(reSymbols, " ")
        s = s.replace(reBrackets, " ")
        s = s.replace(tags, " ")
        return s.replace(reNonWord, "")
    }

    // فهرس جاهز: الاسم المنظّف ← روابط القنوات (ينبني مرة وحدة لكل قائمة، بالخلفية)
    @Volatile private var indexFor: Any? = null
    @Volatile private var index: Map<String, List<Pair<String, String>>> = emptyMap()

    /**
     * كان يشتغل على الخيط الرئيسي ويمر على كل القنوات (عشرات الآلاف) مع كل فتح قناة،
     * فيعلّق الشاشات الضعيفة ويطلع «التطبيق لا يستجيب». الحين بالخلفية ومع فهرس.
     */
    suspend fun alternates(e: PlayQueue.Entry): List<String> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        val c = runCatching { App.instance.repo.load(ContentType.LIVE) }.getOrNull() ?: return@withContext emptyList()
        val n = norm(e.title)
        if (n.length < 2) return@withContext emptyList()
        val idx = synchronized(this@Backup) {
            val key = "${c.items.size}|${c.items.firstOrNull()?.url}|${c.items.lastOrNull()?.url}"
            if (indexFor != key) {
                val m = HashMap<String, MutableList<Pair<String, String>>>()
                for (it in c.items) {
                    val u = it.url ?: continue
                    m.getOrPut(norm(it.name)) { ArrayList(2) } += it.name to u
                }
                index = m; indexFor = key
            }
            index
        }
        lastIdx = idx
        // النسخ العادية (HD/FHD) أولاً، و 4K آخر شي (كثير من البوكسات ما تشغّلها)
        (idx[n] ?: emptyList()).asSequence()
            .filter { it.second != e.url }
            .sortedBy { if (reUhd.containsMatchIn(it.first)) 1 else 0 }
            .map { it.second }.distinct().take(6).toList()
    }

    @Volatile private var lastIdx: Map<String, List<Pair<String, String>>> = emptyMap()
    private val reLight = Regex("\\b(sd|lq|480p?|360p?|low)\\b", RegexOption.IGNORE_CASE)
    private val reHeavy = Regex("\\b(4k|uhd|fhd|2160p?|1080p?|hevc|h265)\\b", RegexOption.IGNORE_CASE)

    /** نسخة أخف من نفس القناة (SD) — للشاشة المتعددة عشان الجهاز ما يثقل مع 4 قنوات */
    suspend fun lighter(e: PlayQueue.Entry): String? {
        if (reLight.containsMatchIn(e.title)) return null            // هي أصلاً خفيفة
        alternates(e)                                                 // يبني الفهرس
        val list = lastIdx[norm(e.title)] ?: return null
        return list.firstOrNull { it.second != e.url && reLight.containsMatchIn(it.first) }?.second
            ?: if (reHeavy.containsMatchIn(e.title)) list.firstOrNull { it.second != e.url && !reHeavy.containsMatchIn(it.first) }?.second else null
    }
}
