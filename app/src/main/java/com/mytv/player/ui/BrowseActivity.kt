package com.mytv.player.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.mytv.player.App
import com.mytv.player.R
import com.mytv.player.data.ContentType
import com.mytv.player.data.Repository
import com.mytv.player.data.StreamItem
import com.mytv.player.data.UserGroup
import com.mytv.player.ui.CategoryRow.Kind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * شاشة القسم (مباشر / أفلام / مسلسلات): التصنيفات على الجانب والعناصر في الوسط.
 * نفس الشاشة تُستخدم للأقسام الثلاثة، لذلك ميزة "إضافة قروب" متوفرة في الجميع.
 */
class BrowseActivity : BaseActivity() {

    companion object {
        private const val EXTRA_TYPE = "type"
        private const val LATEST_COUNT = 100
        private const val EXTRA_AUTOPLAY = "autoplay"
        fun start(ctx: Context, type: ContentType) =
            ctx.startActivity(Intent(ctx, BrowseActivity::class.java).putExtra(EXTRA_TYPE, type.name))
        /** يفتح المباشر على آخر قناة ويشغّلها بملء الشاشة */
        fun startAutoplay(ctx: Context) =
            ctx.startActivity(Intent(ctx, BrowseActivity::class.java)
                .putExtra(EXTRA_TYPE, ContentType.LIVE.name).putExtra(EXTRA_AUTOPLAY, true))
    }

    private val app get() = App.instance
    private lateinit var type: ContentType

    private lateinit var catAdapter: CategoryAdapter
    private lateinit var itemAdapter: ItemAdapter
    private lateinit var rvCategories: RecyclerView
    private lateinit var rvItems: RecyclerView
    private lateinit var etSearch: EditText
    private lateinit var tvEmpty: TextView
    private lateinit var tvHeader: TextView
    private lateinit var btnSort: TextView
    private lateinit var progress: ProgressBar

    private var content: Repository.Content? = null
    private var index: Map<String, StreamItem> = emptyMap()
    private var rawContent: Repository.Content? = null

    /** المحتوى بعد حذف الباقات والعناصر المخفية من الإعدادات */
    /** الباقات المقفولة بالرقم السري (والقفل مطبّق الحين) */
    private var lockedIds: Set<String> = emptySet()

    private fun visibleContent(): Repository.Content {
        val raw0 = rawContent ?: return Repository.Content(emptyList(), emptyList())
        // القفل الأبوي: محتوى الباقات المقفولة ما يظهر (وفي ملف الأطفال حتى الباقة نفسها تختفي)
        lockedIds = if (com.mytv.player.data.Parental.enforcing())
            raw0.categories.filter { com.mytv.player.data.Parental.isLockedCategory(type, it) }.map { it.id }.toSet() else emptySet()
        val raw = if (lockedIds.isEmpty()) raw0 else Repository.Content(
            if (com.mytv.player.data.Profiles.current().kids) raw0.categories.filter { it.id !in lockedIds } else raw0.categories,
            raw0.items.filter { it.categoryId !in lockedIds })
        val hc = app.groups.hiddenCategories(type).keys
        val hi = app.groups.hiddenItems(type).keys
        // النقل: قنوات لباقة ثانية + باقات مدموجة في باقة ثانية
        val moved = app.groups.movedItems(type)
        val merged = app.groups.mergedCategories(type)
        val rawM = if (moved.isEmpty() && merged.isEmpty()) raw else {
            val ids = raw.categories.map { it.id }.toHashSet()
            fun target(cat: String): String = merged[cat]?.takeIf { it in ids } ?: cat
            Repository.Content(
                raw.categories.filter { c -> merged[c.id]?.let { it !in ids } ?: true },
                raw.items.map { item ->
                    val to = moved[item.key]?.takeIf { c -> c in ids }?.let { c -> target(c) } ?: target(item.categoryId)
                    if (to == item.categoryId) item else item.copy(categoryId = to)
                })
        }
        if (hc.isEmpty() && hi.isEmpty()) return rawM
        return Repository.Content(
            rawM.categories.filter { it.id !in hc },
            rawM.items.filter { it.key !in hi && it.categoryId !in hc }
        )
    }

    /** بعد إخفاء شيء: نعيد الفلترة ونحدّث القوائم */
    private fun reapplyHidden() {
        latestCache = null
        val c = visibleContent()
        content = c
        index = c.items.associateBy { it.key }
        refresh(reloadItems = true)
    }
    private var favSet: Set<String> = emptySet()
    private var current: CategoryRow? = null
    private var currentItems: List<StreamItem> = emptyList()
    // البحث باسم الممثل (أفلام ومسلسلات)
    private var actorJob: Job? = null
    private var actorFor = ""
    private var actorName: String? = null
    private var actorItems: List<StreamItem> = emptyList()

    // معاينة البث المباشر
    private var previewPlayer: ExoPlayer? = null
    private var previewItem: StreamItem? = null
    private lateinit var previewView: PlayerView
    private lateinit var previewHint: TextView
    private lateinit var previewTitle: TextView
    private lateinit var previewCategory: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        type = runCatching { ContentType.valueOf(intent.getStringExtra(EXTRA_TYPE) ?: "") }
            .getOrDefault(ContentType.LIVE)
        setContentView(R.layout.activity_browse)

        ThemeUi.apply(findViewById(android.R.id.content))
        // سهم الرجوع ‹
        findViewById<View>(R.id.btnBack)?.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        setupTabs()
        rvCategories = findViewById(R.id.rvCategories)
        rvItems = findViewById(R.id.rvItems)
        etSearch = findViewById(R.id.etSearch)
        tvEmpty = findViewById(R.id.tvEmpty)
        tvHeader = findViewById(R.id.tvHeader)
        btnSort = findViewById(R.id.btnSort)
        btnSort.setOnClickListener { chooseSort() }
        findViewById<View>(R.id.btnSortIcon).setOnClickListener { chooseSort() }
        findViewById<View>(R.id.btnMic).setOnClickListener { startVoice() }
        updateSortLabel()
        progress = findViewById(R.id.progress)

        catAdapter = CategoryAdapter(::onCategoryClick, ::onCategoryLongClick)
        rvCategories.layoutManager = LinearLayoutManager(this)
        rvCategories.adapter = catAdapter

        itemAdapter = ItemAdapter(type, { favSet }, ::openItem, ::showItemActions)
        rvItems.layoutManager = GridLayoutManager(this, spanCount())
        rvItems.adapter = itemAdapter

        etSearch.doAfterTextChanged { applyFilter() }
        if (type != ContentType.LIVE) etSearch.setHint(R.string.search_name_actor)

        if (type == ContentType.LIVE) setupPreview()
        setupTopBar()

        load(force = false)
    }

    private fun spanCount(): Int {
        val widthDp = resources.configuration.screenWidthDp
        val paneDp = widthDp * 0.72f
        if (type == ContentType.LIVE) return 1   // قائمة قنوات بجانب المعاينة
        val cellDp = 150f
        return (paneDp / cellDp).toInt().coerceAtLeast(1)
    }

    // ---------------- تحميل البيانات ----------------

    private fun load(force: Boolean) {
        progress.isVisible = true
        tvEmpty.isVisible = false
        lifecycleScope.launch {
            try {
                app.repo.visible = type
                rawContent = app.repo.load(type, force)
                // الفلترة والفهرسة والترتيب على خيط خلفي (القوائم الكبيرة كانت تعلّق الشاشة)
                val (c, idx, lat) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    val vc = visibleContent()
                    Triple(vc, vc.items.associateBy { it.key },
                        vc.items.filter { it.added > 0 }.sortedByDescending { it.added }.take(LATEST_COUNT))
                }
                content = c
                index = idx
                latestCache = lat
                refresh(reloadItems = true)
                rvCategories.post { rvCategories.getChildAt(0)?.requestFocus() }
                if (type == ContentType.LIVE && intent.getBooleanExtra(EXTRA_AUTOPLAY, false)) {
                    intent.removeExtra(EXTRA_AUTOPLAY)
                    // آخر قناة تشتغل في المعاينة ونبقى على القائمة (بدون ملء الشاشة)
                    previewLast()
                } else if (type == ContentType.LIVE && previewItem == null) {
                    previewLast()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tvEmpty.text = getString(R.string.load_error, e.message ?: e.javaClass.simpleName)
                tvEmpty.isVisible = true
            } finally {
                progress.isVisible = false
            }
        }
    }

    /**
     * يعيد بناء قائمة التصنيفات (الكل، المفضلة، القروبات الخاصة، إضافة قروب، تصنيفات السيرفر).
     * [reloadItems] = false يحدّث العدّاد والنجوم فقط بدون تحريك القائمة.
     */
    private fun refresh(reloadItems: Boolean) {
        val c = content ?: return
        val favs = app.groups.favorites(type)
        favSet = favs.toHashSet()
        val counts = c.items.groupingBy { it.categoryId }.eachCount()

        val rows = ArrayList<CategoryRow>()
        rows += CategoryRow(Kind.RECENT, "recent", getString(R.string.recent),
            app.groups.recents(type).count { it in index })
        if (type != ContentType.LIVE && c.items.any { it.added > 0 }) {
            rows += CategoryRow(Kind.LATEST, "latest", getString(R.string.recently_added), latest(c).size)
        }
        rows += CategoryRow(Kind.ALL, "all", getString(R.string.all), c.items.size)
        rows += CategoryRow(Kind.FAVORITES, "fav", getString(R.string.favorites), favs.count { it in index })
        for (g in app.groups.groups(type)) {
            rows += CategoryRow(Kind.GROUP, g.id, g.name, g.items.count { it in index })
        }
        rows += CategoryRow(Kind.ADD_GROUP, "add", getString(R.string.add_group), -1)
        for (cat in app.groups.applyOrder(c.categories, app.groups.categoryOrder(type)) { it.id }) {
            val locked = cat.id in lockedIds
            rows += CategoryRow(Kind.SERVER, cat.id, if (locked) "🔒 " + cat.name else cat.name, if (locked) -1 else counts[cat.id] ?: 0)
        }
        catAdapter.submit(rows)

        val sel = current?.let { cur -> rows.firstOrNull { it.key == cur.key } }
            ?: rows.first { it.kind == Kind.ALL }
        val changed = sel.key != current?.key
        current = sel
        catAdapter.setSelected(sel)
        tvHeader.text = "${sel.name} (${itemAdapter.itemCount})"
        if (reloadItems || changed) {
            currentItems = itemsFor(sel)
            applyFilter()
        } else {
            itemAdapter.refreshMarks()
        }
    }

    /** آخر ما أضيف للسيرفر (أحدث 100) */
    private var latestCache: List<StreamItem>? = null
    private fun latest(c: Repository.Content): List<StreamItem> = latestCache ?:
        c.items.filter { it.added > 0 }.sortedByDescending { it.added }.take(LATEST_COUNT).also { latestCache = it }

    private fun itemsFor(row: CategoryRow): List<StreamItem> {
        val c = content ?: return emptyList()
        return when (row.kind) {
            Kind.LATEST -> latest(c)
            Kind.RECENT -> app.groups.recents(type).mapNotNull { index[it] }
            Kind.ALL -> c.items
            Kind.FAVORITES -> app.groups.favorites(type).mapNotNull { index[it] }
            Kind.GROUP -> (app.groups.groups(type).find { it.id == row.id }?.items ?: emptyList())
                .mapNotNull { index[it] }
            Kind.SERVER -> app.groups.applyOrder(c.items.filter { it.categoryId == row.id }, app.groups.itemOrder(type, row.id)) { it.key }
            Kind.ADD_GROUP -> emptyList()
        }
    }

    private fun applyFilter() {
        val q = etSearch.text.toString().trim()
        var list = if (q.isEmpty()) currentItems
                   else currentItems.filter { it.name.contains(q, ignoreCase = true) }
        // أعمال الممثل/المخرج (من كل الأقسام) بعد نتائج الاسم
        val useActor = q.isNotEmpty() && q == actorFor && actorItems.isNotEmpty()
        if (useActor) { val have = list.toHashSet(); list = list + actorItems.filter { it !in have } }
        // القروبات والمفضلة تبقى بترتيب المستخدم
        if (current?.kind != Kind.GROUP && current?.kind != Kind.FAVORITES && current?.kind != Kind.RECENT && current?.kind != Kind.LATEST) {
            list = when (app.prefs.sortMode(type)) {
                "added" -> list.sortedByDescending { it.added }
                "name" -> list.sortedBy { it.name.lowercase() }
                else -> list
            }
        }
        itemAdapter.submit(list)
        tvHeader.text = "${current?.name.orEmpty()} (${list.size})" +
            (if (useActor) "  ·  " + getString(R.string.actor_works, actorName.orEmpty()) else "")
        rvItems.scrollToPosition(0)
        val emptyMsg = when {
            list.isNotEmpty() -> null
            current?.kind == Kind.RECENT -> getString(R.string.empty_recent)
            current?.kind == Kind.GROUP || current?.kind == Kind.FAVORITES -> getString(R.string.empty_group)
            else -> getString(R.string.empty_list)
        }
        tvEmpty.text = emptyMsg
        tvEmpty.isVisible = emptyMsg != null
        lookupActor(q)
    }

    /** بعد ما يوقف المستخدم عن الكتابة: نبحث عن الاسم كممثل/مخرج في TMDB ونضيف أعماله */
    private fun lookupActor(q: String) {
        if (type == ContentType.LIVE || q.length < 3) { actorJob?.cancel(); actorFor = ""; actorItems = emptyList(); return }
        if (q == actorFor) return
        actorJob?.cancel()
        actorJob = lifecycleScope.launch {
            delay(700)
            val p = com.mytv.player.data.Tmdb.person(q)
            val all = content?.items ?: emptyList()
            val hits = withContext(Dispatchers.Default) { com.mytv.player.data.Tmdb.matchWorks(p, all, type == ContentType.SERIES) }
            if (etSearch.text.toString().trim() != q) return@launch
            actorFor = q
            actorName = p?.name
            actorItems = hits
            if (hits.isNotEmpty()) applyFilter()
        }
    }

    // ---------------- الشريط العلوي ----------------

    private fun setupTopBar() {
        findViewById<View>(R.id.btnRefresh).setOnClickListener {
            Toast.makeText(this, R.string.refreshing, Toast.LENGTH_SHORT).show()
            load(force = true)
        }
    }

    // ---------------- الترتيب ----------------

    private fun sortLabel(mode: String) = getString(when (mode) {
        "added" -> R.string.sort_added
        "name" -> R.string.sort_name
        else -> R.string.sort_default
    })

    private fun updateSortLabel() {
        btnSort.text = getString(R.string.sort_by, sortLabel(app.prefs.sortMode(type)))
    }

    private fun chooseSort() {
        val modes = arrayOf("default", "added", "name")
        AlertDialog.Builder(this)
            .setTitle(R.string.sort)
            .setSingleChoiceItems(modes.map { sortLabel(it) }.toTypedArray(),
                modes.indexOf(app.prefs.sortMode(type)).coerceAtLeast(0)) { d, which ->
                app.prefs.setSortMode(type, modes[which])
                updateSortLabel()
                applyFilter()
                d.dismiss()
            }
            .show()
    }

    // ---------------- التصنيفات والقروبات ----------------

    private fun onCategoryClick(row: CategoryRow) {
        if (row.kind == Kind.ADD_GROUP) {
            promptNewGroup { g ->
                current = CategoryRow(Kind.GROUP, g.id, g.name, 0)
                refresh(reloadItems = true)
                Toast.makeText(this, R.string.group_created, Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (row.kind == Kind.SERVER && row.id in lockedIds) {
            PinDialog.ask(this) {
                com.mytv.player.data.Parental.unlocked = true
                current = row.copy(name = row.name.removePrefix("🔒 "))
                reapplyHidden()
            }
            return
        }
        if (row.key == current?.key) {
            rvItems.post { rvItems.getChildAt(0)?.requestFocus() }
            return
        }
        current = row
        refresh(reloadItems = true)
    }

    private fun onCategoryLongClick(row: CategoryRow) {
        when (row.kind) {
            Kind.RECENT -> AlertDialog.Builder(this)
                .setItems(arrayOf(getString(R.string.clear_recent))) { _, _ ->
                    app.groups.clearRecents(type)
                    refresh(reloadItems = current?.kind == Kind.RECENT)
                }
                .show()
            Kind.GROUP -> groupOptions(row)
            Kind.SERVER -> AlertDialog.Builder(this)
                .setTitle(row.name)
                .setItems(arrayOf(getString(R.string.add_category_to_group, row.name), getString(R.string.hide_category),
                    "↕  " + getString(R.string.move_category), "📦  " + getString(R.string.merge_category)) +
                    (if (app.groups.mergedCategories(type).containsValue(row.id)) arrayOf("↩  " + getString(R.string.unmerge_categories)) else emptyArray())) { _, which ->
                    if (which == 2) { moveCategory(row); return@setItems }
                    if (which == 3) { mergeCategory(row); return@setItems }
                    if (which == 4) { unmergeCategories(row); return@setItems }
                    if (which == 0) {
                        // إضافة كل عناصر التصنيف إلى قروب خاص دفعة واحدة
                        val keys = content?.items?.filter { it.categoryId == row.id }?.map { it.key } ?: return@setItems
                        chooseGroupFor(getString(R.string.add_category_to_group, row.name)) { g ->
                            val n = app.groups.addAll(type, g.id, keys)
                            refresh(reloadItems = current?.key == "${Kind.GROUP.name}:${g.id}")
                            Toast.makeText(this, getString(R.string.added_n, n), Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        app.groups.setCategoryHidden(type, row.id, row.name, true)
                        if (current?.key == row.key) current = null
                        reapplyHidden()
                        Toast.makeText(this, R.string.hidden_done, Toast.LENGTH_LONG).show()
                    }
                }
                .show()
            else -> Unit
        }
    }

    // ---------------- ترتيب الباقات والقنوات ----------------

    /** نافذة التحريك: فوق/تحت تتكرر (تضغط OK كذا مرة)، أو أول/آخر/رقم معيّن */
    private fun moveDialog(title: String, size: Int, posNow: () -> Int, moveTo: (Int) -> Unit, last: Int = 0) {
        if (size < 2) return
        val p = posNow()
        val opts = arrayOf("⬆  " + getString(R.string.move_up), "⬇  " + getString(R.string.move_down),
            "⏫  " + getString(R.string.move_first), "⏬  " + getString(R.string.move_last), "🔢  " + getString(R.string.move_to_number))
        AlertDialog.Builder(this)
            .setTitle("$title  (${p + 1}/$size)")
            .setSingleChoiceItems(opts, last) { d, w ->
                d.dismiss()
                when (w) {
                    0 -> if (p > 0) moveTo(p - 1)
                    1 -> if (p < size - 1) moveTo(p + 1)
                    2 -> moveTo(0)
                    3 -> moveTo(size - 1)
                    4 -> { inputDialog(R.string.move_to_number, "${p + 1}") { t ->
                            t.trim().toIntOrNull()?.let { n -> moveTo((n - 1).coerceIn(0, size - 1)) } }
                        return@setSingleChoiceItems }
                }
                // فوق/تحت: نرجع نفتح النافذة على نفس الخيار عشان يكمل بضغطة OK
                if (w <= 1) moveDialog(title, size, posNow, moveTo, w)
            }
            .setNegativeButton(R.string.done, null)
            .show()
    }

    /** قائمة باقات السيرفر يختار منها (للنقل) */
    private fun chooseCategory(title: String, exclude: String?, onPick: (com.mytv.player.data.Category) -> Unit) {
        val c = content ?: return
        val cats = app.groups.applyOrder(c.categories, app.groups.categoryOrder(type)) { it.id }.filter { it.id != exclude }
        if (cats.isEmpty()) return
        AlertDialog.Builder(this).setTitle(title)
            .setItems(cats.map { it.name }.toTypedArray()) { _, w -> onPick(cats[w]) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    /** نقل الباقة كاملة داخل باقة ثانية (تختفي وقنواتها تصير في الثانية) */
    private fun mergeCategory(row: CategoryRow) {
        chooseCategory(getString(R.string.merge_category), exclude = row.id) { cat ->
            app.groups.mergeCategoryInto(type, row.id, cat.id)
            if (current?.key == row.key) current = CategoryRow(Kind.SERVER, cat.id, cat.name, 0)
            reapplyHidden()
            Toast.makeText(this, getString(R.string.moved_to, cat.name), Toast.LENGTH_SHORT).show()
        }
    }

    /** فصل الباقات اللي اندمجت في هالباقة (ترجع لحالها) */
    private fun unmergeCategories(row: CategoryRow) {
        val raw = rawContent ?: return
        val ids = app.groups.mergedCategories(type).filterValues { it == row.id }.keys.toList()
        val names = ids.map { id -> raw.categories.firstOrNull { it.id == id }?.name ?: id }
        if (ids.isEmpty()) return
        AlertDialog.Builder(this).setTitle(R.string.unmerge_categories)
            .setItems((listOf("✔  " + getString(R.string.unmerge_all)) + names).toTypedArray()) { _, w ->
                if (w == 0) ids.forEach { app.groups.mergeCategoryInto(type, it, null) }
                else app.groups.mergeCategoryInto(type, ids[w - 1], null)
                reapplyHidden()
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun moveCategory(row: CategoryRow) {
        val c = content ?: return
        fun ids() = app.groups.applyOrder(c.categories, app.groups.categoryOrder(type)) { it.id }.map { it.id }
        moveDialog(row.name, ids().size, { ids().indexOf(row.id) }, { to ->
            val l = ids().toMutableList(); l.remove(row.id); l.add(to.coerceIn(0, l.size), row.id)
            app.groups.setCategoryOrder(type, l)
            refresh(reloadItems = false)
        })
    }

    private fun moveItem(item: StreamItem) {
        val cat = current?.takeIf { it.kind == Kind.SERVER } ?: return
        // الترتيب اليدوي يحتاج «ترتيب السيرفر» (مو بالاسم أو الأحدث)
        if (app.prefs.sortMode(type) in setOf("added", "name")) { app.prefs.setSortMode(type, "default"); updateSortLabel() }
        fun keys() = itemsFor(cat).map { it.key }
        moveDialog(item.name, keys().size, { keys().indexOf(item.key) }, { to ->
            val l = keys().toMutableList(); l.remove(item.key); l.add(to.coerceIn(0, l.size), item.key)
            app.groups.setItemOrder(type, cat.id, l)
            currentItems = itemsFor(cat)
            applyFilter()
            rvItems.post {
                rvItems.scrollToPosition(to)
                rvItems.post { rvItems.findViewHolderForAdapterPosition(to)?.itemView?.requestFocus() }
            }
        })
    }

    private fun groupOptions(row: CategoryRow) {
        AlertDialog.Builder(this)
            .setTitle(row.name)
            .setItems(arrayOf(getString(R.string.rename), getString(R.string.delete))) { _, which ->
                if (which == 0) {
                    inputDialog(R.string.rename, row.name) { name ->
                        app.groups.rename(type, row.id, name)
                        if (current?.key == row.key) current = row.copy(name = name)
                        refresh(reloadItems = false)
                        tvHeader.text = "${current?.name.orEmpty()} (${itemAdapter.itemCount})"
                    }
                } else {
                    AlertDialog.Builder(this)
                        .setMessage(getString(R.string.confirm_delete_group, row.name))
                        .setPositiveButton(R.string.delete) { _, _ ->
                            app.groups.delete(type, row.id)
                            if (current?.key == row.key) current = null
                            refresh(reloadItems = true)
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
            .show()
    }

    // ---------------- خيارات العنصر ----------------

    private fun showItemActions(item: StreamItem) {
        val isFav = item.key in favSet
        val inGroup = current?.takeIf { it.kind == Kind.GROUP }
        val labels = mutableListOf(
            getString(if (isFav) R.string.remove_favorite else R.string.add_favorite),
            getString(R.string.add_to_group)
        )
        if (inGroup != null) labels += getString(R.string.remove_from_group, inGroup.name)
        val infoIndex = labels.size
        labels += getString(R.string.image_info)
        val hideIndex = labels.size
        labels += getString(R.string.hide_item)
        val moveIndex = if (current?.kind == Kind.SERVER && etSearch.text.isNullOrBlank()) labels.size.also { labels += "↕  " + getString(R.string.move_item) } else -1
        val toCatIndex = labels.size.also { labels += "📦  " + getString(R.string.move_item_to_cat) }
        val backIndex = if (app.groups.movedItems(type).containsKey(item.key)) labels.size.also { labels += "↩  " + getString(R.string.move_item_back) } else -1

        AlertDialog.Builder(this)
            .setTitle(item.name)
            .setItems(labels.toTypedArray()) { _, which ->
                when (which) {
                    0 -> {
                        app.groups.toggleFavorite(type, item.key)
                        refresh(reloadItems = current?.kind == Kind.FAVORITES)
                    }
                    1 -> chooseGroups(item)
                    infoIndex -> showImageInfo(item)
                    moveIndex -> moveItem(item)
                    toCatIndex -> chooseCategory(getString(R.string.move_item_to_cat), exclude = item.categoryId) { cat ->
                        app.groups.moveItemTo(type, item.key, cat.id)
                        reapplyHidden()
                        Toast.makeText(this, getString(R.string.moved_to, cat.name), Toast.LENGTH_SHORT).show()
                    }
                    backIndex -> { app.groups.moveItemTo(type, item.key, null); reapplyHidden() }
                    hideIndex -> {
                        app.groups.setItemHidden(type, item.key, item.name, true)
                        reapplyHidden()
                        Toast.makeText(this, R.string.hidden_done, Toast.LENGTH_LONG).show()
                    }
                    2 -> if (inGroup != null) {
                        app.groups.setMember(type, inGroup.id, item.key, false)
                        refresh(reloadItems = true)
                    }
                }
            }
            .show()
    }

    /** يعرض رابط صورة العنصر (لتشخيص مشاكل الصور) مع زر نسخ. */
    private fun showImageInfo(item: StreamItem) {
        val p = app.prefs.profile
        // نخفي اسم المستخدم وكلمة المرور إن ظهرت في الرابط
        var url = item.icon ?: "-"
        if (p != null && p.username.isNotEmpty()) url = url.replace(p.username, "***")
        if (p != null && p.password.isNotEmpty()) url = url.replace(p.password, "***")
        val sameCount = content?.items?.count { it.icon != null && it.icon == item.icon } ?: 0
        val text = "${item.name}\n\n$url\n\n" + getString(R.string.same_image_count, sameCount)
        AlertDialog.Builder(this)
            .setTitle(R.string.image_info)
            .setMessage(text)
            .setPositiveButton(R.string.copy) { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("image", text))
                Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** اختيار قروب واحد أو أكثر للعنصر، مع زر لإنشاء قروب جديد. */
    private fun chooseGroups(item: StreamItem) {
        val groups = app.groups.groups(type)
        if (groups.isEmpty()) {
            promptNewGroup { g ->
                app.groups.setMember(type, g.id, item.key, true)
                afterMembershipChange()
            }
            return
        }
        val names = groups.map { it.name }.toTypedArray()
        val checked = BooleanArray(groups.size) { item.key in groups[it].items }
        AlertDialog.Builder(this)
            .setTitle(R.string.choose_groups)
            .setMultiChoiceItems(names, checked) { _, i, isChecked -> checked[i] = isChecked }
            .setPositiveButton(R.string.save) { _, _ ->
                groups.forEachIndexed { i, g -> app.groups.setMember(type, g.id, item.key, checked[i]) }
                afterMembershipChange()
            }
            .setNeutralButton(R.string.new_group) { _, _ ->
                promptNewGroup { g ->
                    app.groups.setMember(type, g.id, item.key, true)
                    afterMembershipChange()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** اختيار قروب واحد (أو إنشاء جديد) ثم تنفيذ [onPicked]. */
    private fun chooseGroupFor(title: String, onPicked: (UserGroup) -> Unit) {
        val groups = app.groups.groups(type)
        val names = (groups.map { it.name } + ("＋ " + getString(R.string.new_group))).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(names) { _, which ->
                if (which < groups.size) onPicked(groups[which]) else promptNewGroup(onPicked)
            }
            .show()
    }

    private fun afterMembershipChange() {
        refresh(reloadItems = current?.kind == Kind.GROUP)
        Toast.makeText(this, R.string.saved, Toast.LENGTH_SHORT).show()
    }

    private fun promptNewGroup(onCreated: (UserGroup) -> Unit) =
        inputDialog(R.string.new_group, "") { name -> onCreated(app.groups.add(type, name)) }

    private fun inputDialog(@StringRes title: Int, initial: String, onOk: (String) -> Unit) {
        val et = EditText(this).apply {
            setSingleLine()
            hint = getString(R.string.group_name)
            setText(initial)
            setSelection(text.length)
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(et)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = et.text.toString().trim()
                if (name.isNotEmpty()) onOk(name)
            }
            .setNegativeButton(R.string.cancel, null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        et.requestFocus()
    }

    // ---------------- التشغيل ----------------

    /** دخول المباشر: نشغّل آخر قناة في المعاينة مباشرة (وإلا أول قناة) */
    private fun previewLast() {
        val c = content ?: return
        val last = app.groups.recents(type).firstNotNullOfOrNull { index[it] }?.takeIf { it.url != null }
        if (last != null) {
            c.categories.find { it.id == last.categoryId }?.let { cat ->
                current = CategoryRow(Kind.SERVER, cat.id, cat.name, 0)
                refresh(reloadItems = true)
            }
        }
        val list = itemAdapter.items
        val item = last?.takeIf { it in list } ?: list.firstOrNull { it.url != null } ?: return
        startPreview(item)
        val pos = list.indexOf(item)
        if (pos >= 0) {
            rvItems.scrollToPosition(pos)
            rvItems.post { rvItems.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
        }
    }

    /** يحدد باقة آخر قناة، يقف عليها، ويشغّلها بملء الشاشة */
    private fun autoplayLast() {
        val c = content ?: return
        val item = app.groups.recents(type).firstNotNullOfOrNull { index[it] }?.takeIf { it.url != null } ?: return
        c.categories.find { it.id == item.categoryId }?.let { cat ->
            current = CategoryRow(Kind.SERVER, cat.id, cat.name, 0)
            refresh(reloadItems = true)
        }
        val list = itemAdapter.items
        val pos = list.indexOf(item)
        if (pos >= 0) {
            rvItems.scrollToPosition(pos)
            rvItems.post { rvItems.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
        }
        val playable = list.filter { it.url != null }
        val start = playable.indexOf(item)
        if (start < 0) {
            if (item.url.isNullOrBlank()) return   // قناة بدون رابط: ما نفتح المشغل على شي فاضي
            Playback.play(this, listOf(entryOf(item)), 0, live = true)
        } else {
            Playback.play(this, playable.map { entryOf(it) }, start, live = true)
        }
    }

    private fun openItem(item: StreamItem, position: Int) {
        app.groups.addRecent(type, item.key)
        if (item.type == ContentType.SERIES && item.url == null) {
            SeriesDetailActivity.open(this, item)
            return
        }
        val list = itemAdapter.items
        val playable = list.filter { it.url != null }
        val start = playable.indexOf(item).coerceAtLeast(0)
        if (type == ContentType.LIVE) {
            // أول ضغطة: معاينة، الضغطة الثانية على نفس القناة: ملء الشاشة
            if (previewItem?.key != item.key) {
                startPreview(item)
                return
            }
            // ملاحظة: جرّبنا نمرّر نفس مشغّل المعاينة لملء الشاشة، بس بعض الشاشات تعرض الفيديو صغير
            // في الزاوية (ما تكبّر الصورة لما يتغير مكان العرض). فرجعنا: نقفل المعاينة ونفتح مشغّل جديد.
            com.mytv.player.data.PLog.add("preview -> full screen: stop preview")
            stopPreview()
            val entries = playable.map { entryOf(it) }
            rvItems.postDelayed({ if (!isFinishing) Playback.play(this, entries, start, live = true) }, 300)
        } else {
            MovieDetailActivity.open(this, item)
        }
    }

    /** عنصر تشغيل للمباشر (مع الأرشيف للإعادة) */
    private fun entryOf(it: StreamItem) =
        PlayQueue.Entry(it.name, it.url.orEmpty(), key = it.key, icon = it.icon, archive = it.archive)

    /** قنوات القائمة الحالية كعناصر تشغيل + موقع القناة المحددة */
    private fun liveQueue(item: StreamItem?): Pair<List<PlayQueue.Entry>, Int> {
        val playable = itemAdapter.items.filter { it.url != null }
        return playable.map { entryOf(it) } to (item?.let { playable.indexOf(it) } ?: 0).coerceAtLeast(0)
    }

    // ---------------- المعاينة ----------------

    private fun setupPreview() {
        val pane = findViewById<View>(R.id.previewPane)
        val box = findViewById<View>(R.id.previewBox)
        previewView = findViewById(R.id.previewPlayer)
        previewHint = findViewById(R.id.previewHint)
        previewTitle = findViewById(R.id.previewTitle)
        previewCategory = findViewById(R.id.previewCategory)

        pane.isVisible = true
        findViewById<View>(R.id.previewSep).isVisible = true
        (findViewById<View>(R.id.itemsPane).layoutParams as LinearLayout.LayoutParams).weight = 3.6f
        (pane.layoutParams as LinearLayout.LayoutParams).weight = 4.1f
        pane.requestLayout()
        findViewById<View>(R.id.btnFullscreen).setOnClickListener { previewItem?.let { openItem(it, 0) } }
        findViewById<View>(R.id.btnSearch).setOnClickListener {
            etSearch.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .showSoftInput(etSearch, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
        findViewById<TextView>(R.id.btnPreviewFav).setOnClickListener {
            val item = previewItem ?: return@setOnClickListener
            app.groups.toggleFavorite(type, item.key)
            refresh(reloadItems = current?.kind == Kind.FAVORITES)
            updatePreviewFav()
        }
        findViewById<View>(R.id.btnGuide).setOnClickListener {
            val (q, i) = liveQueue(previewItem); if (q.isNotEmpty()) GuideActivity.open(this, q, i)
        }
        findViewById<View>(R.id.btnMulti).setOnClickListener {
            val (q, i) = liveQueue(previewItem)
            if (q.isNotEmpty()) { stopPreview(); MultiViewActivity.open(this, q, i) }
        }
        findViewById<View>(R.id.btnCatchup).setOnClickListener {
            previewItem?.takeIf { it.url != null }?.let { Catchup.show(this, entryOf(it)) }
        }
        for (id in intArrayOf(R.id.btnFullscreen, R.id.btnPreviewFav, R.id.btnSearch, R.id.btnGuide, R.id.btnCatchup, R.id.btnMulti)) {
            findViewById<View>(id).isFocusable = true
        }
        // مقاس 16:9
        box.post {
            box.layoutParams = box.layoutParams.apply { height = box.width * 9 / 16 }
        }
        box.setOnClickListener { previewItem?.let { openItem(it, 0) } }
    }

    private fun updatePreviewFav() {
        val item = previewItem ?: return
        val fav = item.key in app.groups.favorites(type)
        findViewById<TextView>(R.id.btnPreviewFav).setText(if (fav) R.string.remove_favorite else R.string.add_favorite)
    }

    /** تبويبات: الرئيسية | مباشر | أفلام | مسلسل */
    private fun setupTabs() {
        val tabs = mapOf(R.id.tabLive to ContentType.LIVE, R.id.tabMovies to ContentType.MOVIE, R.id.tabSeries to ContentType.SERIES)
        findViewById<View>(R.id.tabHome).setOnClickListener { finish() }
        for ((id, t) in tabs) {
            val v = findViewById<View>(id)
            v.isSelected = t == type
            v.setOnClickListener {
                if (t != type) {
                    start(this, t)
                    finish()
                    overridePendingTransition(0, 0)
                }
            }
        }
    }

    private fun startPreview(item: StreamItem) {
        com.mytv.player.data.Panel.NowPlaying.set(item.name, "live", this)
        com.mytv.player.data.Panel.ping(this)
        val url = item.url ?: return
        com.mytv.player.data.PLog.resetIfOlder(10 * 60_000)
        com.mytv.player.data.PLog.add("preview: ${item.name}")
        previewItem = item
        val p = previewPlayer ?: Players.create(this).also {
            previewPlayer = it
            previewView.player = it
            // قناة بجودة أعلى من قدرة الجهاز (4K): نوقف المعاينة ونوضح بدل ما يعلق
            it.addListener(previewListener)
            // أثناء المعاينة الشاشة ما تقفل
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        p.setMediaItem(Players.mediaItem(url))
        p.prepare()
        p.playWhenReady = true
        previewHint.isVisible = false
        previewHint.setText(R.string.preview_hint)
        previewTitle.text = item.name
        itemAdapter.selectedKey = item.key
        updatePreviewFav()
        previewCategory.text = content?.categories?.firstOrNull { it.id == item.categoryId }?.name.orEmpty()
        findViewById<View>(R.id.btnCatchup).isVisible = item.archive > 0
        loadEpg(item)
    }

    // ---------------- دليل البرامج ----------------

    private var epgJob: kotlinx.coroutines.Job? = null

    private fun loadEpg(item: StreamItem) {
        val box = findViewById<LinearLayout>(R.id.epgList)
        epgJob?.cancel()
        box.removeAllViews()
        epgJob = lifecycleScope.launch {
            val list = app.repo.epg(item)
            if (previewItem?.key != item.key) return@launch
            box.removeAllViews()
            if (list.isEmpty()) {
                box.addView(TextView(this@BrowseActivity).apply {
                    setText(R.string.no_epg)
                    setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_secondary))
                    textSize = 14f
                })
                return@launch
            }
            val tf = java.text.SimpleDateFormat(
                if (android.text.format.DateFormat.is24HourFormat(this@BrowseActivity)) "HH:mm" else "hh:mm a",
                java.util.Locale.getDefault())
            val now = System.currentTimeMillis() / 1000
            val pad = (8 * resources.displayMetrics.density).toInt()
            for (e in list) {
                val isNow = e.start <= now && now < e.end
                val row = LinearLayout(this@BrowseActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(pad, pad, pad, pad)
                    if (isNow) background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = 8 * resources.displayMetrics.density
                        setColor(0x26FFFFFF)
                        setStroke((resources.displayMetrics.density).toInt().coerceAtLeast(1), com.mytv.player.data.Themes.current.accent)
                    }
                }
                row.addView(TextView(this@BrowseActivity).apply {
                    text = tf.format(java.util.Date(e.start * 1000)) + " - " + tf.format(java.util.Date(e.end * 1000)) +
                        if (isNow) "   •  " + getString(R.string.now_playing) else ""
                    setTextColor(androidx.core.content.ContextCompat.getColor(context,
                        R.color.text_secondary))
                    if (isNow) setTextColor(com.mytv.player.data.Themes.current.accent)
                    textSize = 12f
                })
                row.addView(TextView(this@BrowseActivity).apply {
                    text = e.title
                    setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_primary))
                    textSize = 15f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    if (isNow) setTypeface(typeface, android.graphics.Typeface.BOLD)
                })
                if (isNow) {
                    row.addView(ProgressBar(this@BrowseActivity, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        progress = (((now - e.start) * 100) / (e.end - e.start).coerceAtLeast(1)).toInt()
                        progressTintList = android.content.res.ColorStateList.valueOf(
                            com.mytv.player.data.Themes.current.accent)
                    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, pad / 2).apply { topMargin = pad / 2 })
                    if (!e.desc.isNullOrBlank()) row.addView(TextView(this@BrowseActivity).apply {
                        text = e.desc
                        setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.text_secondary))
                        textSize = 12f
                        maxLines = 3
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                }
                box.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = pad / 2 })
            }
        }
    }

    private val previewListener = object : androidx.media3.common.Player.Listener {
        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            if (!tracks.isEmpty && Players.videoUnsupported(tracks)) {
                previewPlayer?.stop()
                previewHint.setText(R.string.quality_unsupported)
                previewHint.isVisible = true
            }
        }
    }

    private fun stopPreview() {
        com.mytv.player.data.Panel.NowPlaying.clear(this)
        previewPlayer?.release()
        previewPlayer = null
        if (::previewView.isInitialized) previewView.player = null
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onStart() {
        super.onStart()
        // البيانات أقدم من 15 دقيقة؟ نجلب الجديد من السيرفر (أفلام/مسلسلات مضافة حديثاً)
        if (content != null && app.repo.isStale(type)) load(force = false)
        // تحديث عدّاد "المشاهدات الأخيرة" بعد الرجوع من التشغيل
        else if (content != null) refresh(reloadItems = current?.kind == Kind.RECENT)
        // الرجوع من ملء الشاشة: نكمل تشغيل القناة اللي كانت شغالة (حتى لو تنقّلت بين القنوات)
        if (type == ContentType.LIVE) {
            val fromPlayer = if (PlayQueue.live) PlayQueue.current?.url?.let { u ->
                content?.items?.firstOrNull { it.url == u } } else null
            (fromPlayer ?: previewItem)?.let { item ->
                startPreview(item)
                val pos = itemAdapter.items.indexOf(item)
                if (pos >= 0) {
                    rvItems.scrollToPosition(pos)
                    rvItems.post { rvItems.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        stopPreview()
    }
}
