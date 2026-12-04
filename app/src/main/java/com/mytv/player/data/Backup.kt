package com.mytv.player.data

import com.mytv.player.App
import com.mytv.player.ui.PlayQueue

/**
 * الرابط الاحتياطي: إذا القناة علّقت نجرّب نفس القناة من مكان ثاني في القائمة
 * (نفس الاسم بجودة/نسخة ثانية مثل HD و FHD و Backup).
 */
object Backup {
    private val tags = Regex("\\b(4k|uhd|fhd|hd|sd|hq|lq|hevc|h265|h\\.265|h264|backup|bkp|bk|vip|multi|raw|50fps|60fps|1080p?|720p?|480p?|alt|\\d{1,2}fps)\\b")

    /** الاسم بدون الجودة والرموز. البادئة (AR: / FR:) تبقى عشان ما نخلط بين دولتين */
    fun norm(name: String): String {
        var s = name.lowercase()
        s = s.replace(Regex("[ᴴᴰᶠᵁˢ◉●★☆⭐|]+"), " ")
        s = s.replace(Regex("[\\(\\[\\{][^\\)\\]\\}]*[\\)\\]\\}]"), " ")
        s = s.replace(tags, " ")
        return s.replace(Regex("[^\\p{L}\\p{N}]"), "")
    }

    suspend fun alternates(e: PlayQueue.Entry): List<String> {
        val c = runCatching { App.instance.repo.load(ContentType.LIVE) }.getOrNull() ?: return emptyList()
        val n = norm(e.title)
        if (n.length < 2) return emptyList()
        val uhd = Regex("4k|uhd|2160", RegexOption.IGNORE_CASE)
        // النسخ العادية (HD/FHD) أولاً، و 4K آخر شي (كثير من البوكسات ما تشغّلها)
        return c.items.asSequence()
            .filter { it.url != null && it.url != e.url && norm(it.name) == n }
            .sortedBy { if (uhd.containsMatchIn(it.name)) 1 else 0 }
            .map { it.url!! }.distinct().take(6).toList()
    }
}
