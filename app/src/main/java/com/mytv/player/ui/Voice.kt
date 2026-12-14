package com.mytv.player.ui

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.mytv.player.App
import com.mytv.player.R
import com.mytv.player.data.ContentType
import com.mytv.player.data.StreamItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * الأوامر الصوتية:
 *  - زر المايك في الرئيسية وشاشة الأقسام والمشغّل، أو زر البحث/المايك في الريموت
 *  - «Ok Google شغّل MBC على dreamtv» من مساعد قوقل (MEDIA_PLAY_FROM_SEARCH / SEARCH)
 * أمثلة: «شغل ام بي سي ون» · «افتح الأفلام» · «مسلسل الهيبة» · «قناة 5» · «المباريات» · «وقف» · «التالي»
 */
object Voice {

    /** المشغّل مفتوح: يستقبل أوامر التحكم (وقف، كمل، التالي، السابق، ...) ويرجع true لو نفّذها */
    var playerHook: ((String) -> Boolean)? = null

    fun intent(act: Activity): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, langTag())
        .putExtra(RecognizerIntent.EXTRA_PROMPT, act.getString(R.string.voice_prompt))
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)

    private fun langTag(): String = when (App.instance.lang()) {
        "ar" -> "ar-SA"; "fr" -> "fr-FR"; "es" -> "es-ES"; "tr" -> "tr-TR"; "ur" -> "ur-PK"; "hi" -> "hi-IN"
        "bn" -> "bn-BD"; "de" -> "de-DE"; "it" -> "it-IT"; "ru" -> "ru-RU"; "nl" -> "nl-NL"; else -> "en-US"
    }

    fun results(data: Intent?): List<String> =
        data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty()

    // ===== تطبيع النص =====
    fun norm(s: String): String {
        var t = s.lowercase()
        t = t.replace(Regex("[\\u064B-\\u0652\\u0640]"), "")            // تشكيل وتطويل
            .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
            .replace('ة', 'ه').replace('ى', 'ي').replace('ؤ', 'و').replace('ئ', 'ي')
        val ar = "٠١٢٣٤٥٦٧٨٩"
        t = t.map { c -> ar.indexOf(c).let { if (it >= 0) ('0' + it) else c } }.joinToString("")
        t = t.replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        return t
    }

    /** أسماء القنوات فيها زوائد (AR: | HD | FHD | 4K ...) نشيلها عشان المقارنة */
    private fun cleanName(s: String): String {
        var t = norm(s)
        t = t.replace(Regex("^(ar|ksa|sa|uae|eg|kw|qa|om|bh|iq|jo|lb|ma|dz|tn|ly|ye|sy|ps|sd|us|uk|fr|tr|en|vip|osn|bein)\\s+"), "")
        t = t.replace(Regex("\\b(hd|fhd|uhd|sd|4k|8k|hevc|h265|h264|1080p?|720p?|480p?|50fps|60fps|backup|raw|vip|multi|ar|arabic|عربي)\\b"), " ")
        return t.replace(Regex("\\s+"), " ").trim()
    }

    // نطق الأسماء الشائعة بالعربي ⇒ كيف تنكتب في قوائم السيرفر
    private val spoken = listOf(
        "ام بي سي" to "mbc", "إم بي سي" to "mbc", "بي ان سبورت" to "bein sports", "بي ان" to "bein", "بين سبورت" to "bein sports",
        "اس اس سي" to "ssc", "روتانا" to "rotana", "الجزيره" to "aljazeera", "العربيه" to "alarabiya", "دبي" to "dubai",
        "ابوظبي" to "abu dhabi", "ابو ظبي" to "abu dhabi", "الكاس" to "alkass", "شاهد" to "shahid", "نتفلكس" to "netflix",
        "سبيستون" to "spacetoon", "سبيس تون" to "spacetoon", "ناشيونال جيوغرافيك" to "national geographic", "ون" to "1",
        "تو" to "2", "ثري" to "3", "فور" to "4", "فايف" to "5", "دراما" to "drama", "اكشن" to "action", "سبورت" to "sport",
        "سبورتس" to "sports", "اخبار" to "news", "مصر" to "masr", "بلس" to "plus", "ماكس" to "max", "برايم" to "premium"
    )
    private val wordsNum = mapOf(
        "واحد" to "1", "اثنين" to "2", "ثنين" to "2", "ثلاثه" to "3", "اربعه" to "4", "خمسه" to "5", "سته" to "6",
        "سبعه" to "7", "ثمانيه" to "8", "تسعه" to "9", "عشره" to "10", "one" to "1", "two" to "2", "three" to "3",
        "four" to "4", "five" to "5", "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10"
    )

    private fun latinize(q: String): String {
        var t = " $q "
        for ((a, b) in spoken) t = t.replace(" ${norm(a)} ", " $b ")
        for ((a, b) in wordsNum) t = t.replace(" $a ", " $b ")
        return t.replace(Regex("\\s+"), " ").trim()
    }

    private fun has(t: String, vararg w: String) = w.any { Regex("(^|\\s)${Regex.escape(norm(it))}(\\s|$)").containsMatchIn(t) }

    private val fillers = listOf(
        "شغل", "شغلي", "شغللي", "افتح", "افتحي", "افتحلي", "ابي", "ابغى", "ابغي", "اريد", "ودي", "عطني", "اعرض", "روح", "على", "علي", "الى",
        "لي", "من", "في", "قناه", "القناه", "قنوات", "فيلم", "الفيلم", "مسلسل", "المسلسل", "حلقه", "تطبيق", "دريم", "dreamtv", "dream",
        "play", "open", "watch", "show", "put", "on", "the", "channel", "movie", "film", "series", "show", "tv", "please", "لو", "سمحت", "تكفى"
    )

    private fun stripFillers(t: String): String = t.split(' ').filter { it.isNotBlank() && it !in fillers.map { f -> norm(f) } }.joinToString(" ")

    /** نفّذ أمر (أول نتيجة تنجح من نتائج التعرّف) */
    fun handle(act: AppCompatActivity, heard: List<String>) {
        val list = heard.filter { it.isNotBlank() }
        if (list.isEmpty()) return
        val first = norm(list.first())
        com.mytv.player.data.PLog.add("voice: ${list.first()}")
        // أوامر المشغّل
        if (act is PlayerActivity) playerHook?.let { hook -> if (hook(first)) return }
        if (navigate(act, first)) return
        act.lifecycleScope.launch { search(act, list) }
    }

    /** أوامر المشغّل المشتركة (يستعملها PlayerActivity) */
    fun playerCommand(t: String): String? = when {
        has(t, "وقف", "ايقاف", "اوقف", "stop", "pause", "توقف") -> "pause"
        has(t, "كمل", "استمر", "شغل", "resume", "continue") && t.split(' ').size <= 2 -> "play"
        has(t, "التالي", "اللي بعده", "القناه اللي بعدها", "بعدها", "next") -> "next"
        has(t, "السابق", "اللي قبله", "قبلها", "previous", "back") && t.split(' ').size <= 3 -> "prev"
        has(t, "قدم", "تقديم", "forward") -> "fwd"
        has(t, "رجع", "ترجيع", "rewind") -> "rew"
        has(t, "اطلع", "خروج", "اقفل", "سكر", "exit", "close") -> "exit"
        else -> null
    }

    private fun navigate(act: Activity, t: String): Boolean {
        val words = t.split(' ').size
        val dest: (() -> Unit)? = when {
            words <= 4 && has(t, "المباريات", "مباريات", "مباراه", "النتايج", "matches", "sports", "scores") -> { { act.startActivity(Intent(act, SportsActivity::class.java)) } }
            words <= 3 && has(t, "الاعدادات", "اعدادات", "settings") -> { { act.startActivity(Intent(act, SettingsActivity::class.java)) } }
            words <= 4 && has(t, "التنزيلات", "تنزيلات", "التحميلات", "downloads") -> { { act.startActivity(Intent(act, DownloadsActivity::class.java)) } }
            has(t, "سرعه النت", "سرعه الانترنت", "اختبار السرعه", "speed test", "speedtest") -> { { act.startActivity(Intent(act, SpeedTestActivity::class.java)) } }
            words <= 3 && has(t, "المباشر", "مباشر", "القنوات", "قنوات", "live", "channels") -> { { BrowseActivity.start(act, ContentType.LIVE) } }
            words <= 3 && has(t, "الافلام", "افلام", "movies") -> { { BrowseActivity.start(act, ContentType.MOVIE) } }
            words <= 3 && has(t, "المسلسلات", "مسلسلات", "series", "shows") -> { { BrowseActivity.start(act, ContentType.SERIES) } }
            words <= 3 && has(t, "الرئيسيه", "home", "الصفحه الرئيسيه") -> { { act.startActivity(Intent(act, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)) } }
            else -> null
        }
        dest?.invoke()
        return dest != null
    }

    /** نوع المطلوب من الكلام: «قناة/فيلم/مسلسل» */
    private fun wanted(t: String): ContentType? = when {
        has(t, "قناه", "القناه", "channel") -> ContentType.LIVE
        has(t, "فيلم", "الفيلم", "movie", "film") -> ContentType.MOVIE
        has(t, "مسلسل", "المسلسل", "series") -> ContentType.SERIES
        else -> null
    }

    private fun score(name: String, q: String, qLat: String): Int {
        val n = cleanName(name)
        if (n.isEmpty()) return 0
        var best = 0
        for (x in listOf(q, qLat).distinct()) {
            if (x.isEmpty()) continue
            val nx = n.replace(" ", ""); val xx = x.replace(" ", "")
            best = maxOf(best, when {
                n == x || nx == xx -> 100
                nx.startsWith(xx) -> 85 - (nx.length - xx.length).coerceAtMost(30) / 3
                n.split(' ').containsAll(x.split(' ')) -> 70
                nx.contains(xx) && xx.length >= 3 -> 60 - (nx.length - xx.length).coerceAtMost(30) / 3
                else -> 0
            })
        }
        return best
    }

    private suspend fun search(act: AppCompatActivity, heard: List<String>) {
        val repo = App.instance.repo
        for (raw in heard) {
            val t = norm(raw)
            val type = wanted(t)
            val q = stripFillers(t)
            if (q.isEmpty()) continue
            val qLat = latinize(q)

            // «قناة 5» / رقم بس ⇒ رقم القناة
            val num = Regex("^\\d{1,4}$").find(qLat)?.value?.toIntOrNull()
            val types = type?.let { listOf(it) } ?: listOf(ContentType.LIVE, ContentType.MOVIE, ContentType.SERIES)
            var best: StreamItem? = null; var bestScore = 0
            for (ty in types) {
                val items = runCatching { repo.load(ty).items }.getOrNull() ?: continue
                val (hit, sc) = withContext(Dispatchers.Default) {
                    if (num != null && ty == ContentType.LIVE) items.firstOrNull { it.num == num }?.let { it to 100 } ?: (null to 0)
                    else {
                        var b: StreamItem? = null; var s = 0
                        for (it in items) { val v = score(it.name, q, qLat); if (v > s) { s = v; b = it; if (v == 100) break } }
                        b to s
                    }
                }
                // المباشر له الأولوية لو التطابق قوي
                if (hit != null && sc > bestScore + (if (best == null) 0 else 5)) { best = hit; bestScore = sc }
                if (bestScore == 100) break
            }
            val item = best
            if (item != null && bestScore >= 55) {
                open(act, item)
                return
            }
        }
        Toast.makeText(act, act.getString(R.string.voice_not_found, heard.first()), Toast.LENGTH_LONG).show()
    }

    private suspend fun open(act: AppCompatActivity, item: StreamItem) {
        Toast.makeText(act, "🎤  " + item.name, Toast.LENGTH_SHORT).show()
        when (item.type) {
            ContentType.LIVE -> {
                // القنوات اللي في نفس التصنيف عشان يقدر يقلّب بعدها
                val all = runCatching { App.instance.repo.load(ContentType.LIVE).items }.getOrDefault(emptyList())
                val list = all.filter { it.categoryId == item.categoryId && it.url != null }.ifEmpty { listOf(item) }
                val entries = list.map { PlayQueue.Entry(it.name, it.url.orEmpty(), key = it.key, icon = it.icon, archive = it.archive) }
                App.instance.groups.addRecent(ContentType.LIVE, item.key)
                Playback.play(act, entries, list.indexOfFirst { it.key == item.key }.coerceAtLeast(0), live = true)
            }
            ContentType.MOVIE -> MovieDetailActivity.open(act, item)
            ContentType.SERIES -> if (item.url == null) SeriesDetailActivity.open(act, item) else MovieDetailActivity.open(act, item)
        }
    }
}
