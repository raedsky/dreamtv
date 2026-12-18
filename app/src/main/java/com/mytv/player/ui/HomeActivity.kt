package com.mytv.player.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.mytv.player.App
import com.mytv.player.R
import com.mytv.player.PanelConfig
import com.mytv.player.data.ContentType
import com.mytv.player.data.Panel
import com.mytv.player.data.Prefs
import com.mytv.player.data.Profile
import com.mytv.player.data.Weather
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** الشاشة الرئيسية — أول شاشة تفتح في التطبيق. */
class HomeActivity : BaseActivity() {

    private val app get() = App.instance

    /** الرجوع من الإعدادات: فتح القوائم أو إعادة الرسم بعد تغيير الثيم */
    private val settingsLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { r ->
        if (r.resultCode == SettingsActivity.RESULT_PLAYLISTS) showPlaylists()
    }
    private var themeShown: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        layoutShown = HomeLayouts.current
        setContentView(HomeLayouts.layoutRes(layoutShown!!))
        ThemeUi.apply(findViewById(android.R.id.content))

        val tileLive = findViewById<View>(R.id.tileLive)
        tileLive.setOnClickListener { openSection(ContentType.LIVE) }
        findViewById<View>(R.id.tileMovies).setOnClickListener { openSection(ContentType.MOVIE) }
        findViewById<View>(R.id.tileSeries).setOnClickListener { openSection(ContentType.SERIES) }

        findViewById<View>(R.id.btnPlaylists).setOnClickListener { showPlaylists() }
        findViewById<View>(R.id.btnReload).setOnClickListener {
            if (app.repo.reloading) return@setOnClickListener
            Toast.makeText(this, R.string.data_cleared, Toast.LENGTH_SHORT).show()
            val ctx = applicationContext
            app.repo.reloadAll { ok ->
                Toast.makeText(ctx, if (ok) R.string.data_updated else R.string.data_update_failed, Toast.LENGTH_SHORT).show()
            }
        }
        findViewById<View>(R.id.btnDownloads).setOnClickListener { startActivity(Intent(this, DownloadsActivity::class.java)) }
        findViewById<View>(R.id.btnSports).setOnClickListener { startActivity(Intent(this, SportsActivity::class.java)) }
        findViewById<View>(R.id.btnSettings).setOnClickListener { settingsLauncher.launch(Intent(this, SettingsActivity::class.java)) }
        findViewById<View>(R.id.btnExit).setOnClickListener { finishAffinity() }
        findViewById<View>(R.id.btnProfile).setOnClickListener { ProfilesUi.choose(this) { onProfileChanged() } }
        // التحكم من الجوال: QR ظاهر في الشاشة الرئيسية (الضغط عليه يكبّره)
        findViewById<View>(R.id.btnRemote)?.setOnClickListener { RemoteControl.show(this) }
        // معلومات الحساب صارت داخل الإعدادات
        findViewById<View>(R.id.btnAccount)?.visibility = View.GONE
        updateProfileLabel()
        handleOpenSeries(intent)
        // أكثر من ملف: «من يشاهد؟» أول ما يفتح التطبيق
        if (savedInstanceState == null && !askedProfile && com.mytv.player.data.Profiles.multiple()) {
            askedProfile = true
            ProfilesUi.choose(this) { onProfileChanged() }
        }

        // تكبير بسيط للعنصر المحدد بالريموت
        for (id in intArrayOf(R.id.tileLive, R.id.tileMovies, R.id.tileSeries,
                R.id.btnDownloads, R.id.btnVoice, R.id.btnSports, R.id.btnPlaylists, R.id.btnReload, R.id.btnSettings, R.id.btnExit)) {
            findViewById<View>(id).setOnFocusChangeListener { v, has ->
                val big = v.id == R.id.tileLive || v.id == R.id.tileMovies || v.id == R.id.tileSeries
                val s = if (has) (if (big) 1.07f else 1.14f) else 1f
                v.animate().scaleX(s).scaleY(s).translationZ(if (has) 24f else 0f).setDuration(140).start()
                v.alpha = 1f
            }
        }
        tileLive.requestFocus()
        // نجهّز المباشر والأفلام والمسلسلات بالخلفية من أول ما يفتح التطبيق
        if (app.prefs.profile != null) app.repo.prefetch()
        // فتح التطبيق: نرجع لآخر قناة ونشغّلها مباشرة
        if (savedInstanceState == null && (intent?.action ?: Intent.ACTION_MAIN) == Intent.ACTION_MAIN && app.prefs.autoplayLast && app.prefs.profile != null &&
            app.groups.recents(ContentType.LIVE).isNotEmpty() &&
            !(PanelConfig.enabled && Panel.cached()?.device?.allowed == false)) {
            BrowseActivity.startAutoplay(this)
        }
        // بدون لوحة: ما فيه اشتراك ⇒ نفتح إضافة قائمة مباشرة
        if (savedInstanceState == null && !PanelConfig.enabled) askAddPlaylist()
        // في نظام 24 ساعة نخفي ص/م
        findViewById<View>(R.id.tvAmPm).visibility =
            if (android.text.format.DateFormat.is24HourFormat(this)) View.GONE else View.VISIBLE
    }

    override fun onResume() {
        super.onResume()
        if (themeShown != null && themeShown != com.mytv.player.data.Themes.current.id) { recreate(); return }
        if (layoutShown != null && layoutShown != HomeLayouts.current) { recreate(); return }
        HomeLayouts.setup(this)
        showSupportBadge()
        val qr = RemoteControl.homeQr(this)
        findViewById<android.widget.ImageView>(R.id.ivRemoteQr)?.setImageBitmap(qr)
        findViewById<View>(R.id.btnRemote)?.visibility = if (qr != null) View.VISIBLE else View.GONE
        themeShown = com.mytv.player.data.Themes.current.id
        refreshInfo()
        loadWeather()
        syncPanel()
        updateProfileLabel()
        refreshContinue()
        // حلقات جديدة للمسلسلات المتابعة (كل 6 ساعات)
        lifecycleScope.launch { runCatching { BgJob.work(applicationContext, background = false) } }
        // مزامنة المفضلة مع اللوحة (تنتقل مع العميل لو غيّر الجهاز)
        lifecycleScope.launch { com.mytv.player.data.FavSync.run() }
        findViewById<View>(R.id.btnVoice)?.setOnClickListener { startVoice() }
        handleVoiceIntent(intent)
    }

    /** طلب من مساعد قوقل («شغّل MBC على dreamtv») أو البحث العام */
    private fun handleVoiceIntent(i: Intent?) {
        i ?: return
        if (i.action !in setOf(android.provider.MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH, Intent.ACTION_SEARCH, "com.google.android.gms.actions.SEARCH_ACTION")) return
        val q = i.getStringExtra(android.app.SearchManager.QUERY)?.trim().orEmpty()
        i.action = Intent.ACTION_MAIN
        if (q.isEmpty() || app.prefs.profile == null) return
        Voice.handle(this, listOf(q))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleOpenSeries(intent)
        handleVoiceIntent(intent)
    }

    /** من إشعار «حلقة جديدة»: نفتح المسلسل */
    private fun handleOpenSeries(i: Intent?) {
        val key = i?.getStringExtra(EXTRA_OPEN_SERIES) ?: return
        i.removeExtra(EXTRA_OPEN_SERIES)
        com.mytv.player.data.Follows.all()[key]?.item?.let { SeriesDetailActivity.open(this, it) }
    }

    private fun onProfileChanged() {
        updateProfileLabel()
        refreshContinue()
        lifecycleScope.launch { com.mytv.player.data.FavSync.run(force = true) }
    }

    private fun updateProfileLabel() {
        val tv = findViewById<TextView>(R.id.btnProfile)
        val p = com.mytv.player.data.Profiles.current()
        tv.text = ProfilesUi.label(this, p)
    }

    // ---------------- أكمل المشاهدة ----------------

    private fun refreshContinue() {
        val row = findViewById<View>(R.id.rowContinue)
        val box = findViewById<android.widget.LinearLayout>(R.id.listContinue)
        val list = if (app.prefs.profile != null) app.watch.continueList() else emptyList()
        box.removeAllViews()
        row.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        // لما يظهر الصف نصغّر الفراغات بدل ما نضغط البطاقات الكبيرة
        val w = if (list.isEmpty()) 1f else 0.15f
        if (HomeLayouts.flexibleSpacers(layoutShown ?: HomeLayouts.CLASSIC)) for (id in intArrayOf(R.id.spacerTop, R.id.spacerBottom)) {
            val v = findViewById<View>(id) ?: continue
            (v.layoutParams as? android.widget.LinearLayout.LayoutParams)?.weight = w
            v.requestLayout()
        }
        for (c in list) box.addView(continueCard(c))
    }

    /** بطاقة صغيرة: صورة + اسم + شريط التقدم (ارتفاع ثابت حتى ما تزاحم البطاقات الكبيرة) */
    private fun continueCard(c: com.mytv.player.data.WatchStore.Cont): View {
        val d = resources.displayMetrics.density
        fun px(v: Int) = (v * d).toInt()
        val card = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            isFocusable = true; isClickable = true; isLongClickable = true
            tag = "card_small"
            ThemeUi.apply(this)
            setPadding(px(5), px(4), px(10), px(4))
            layoutParams = android.widget.LinearLayout.LayoutParams(px(230), px(58)).apply { marginEnd = px(10) }
            setOnFocusChangeListener { v, has -> v.animate().scaleX(if (has) 1.05f else 1f).scaleY(if (has) 1.05f else 1f).setDuration(120).start() }
        }
        val iv = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }
        card.addView(iv, android.widget.LinearLayout.LayoutParams(px(36), px(50)))
        Images.load(iv, c.icon ?: c.series?.icon)
        val col = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(px(8), 0, 0, 0)
        }
        col.addView(TextView(this).apply {
            text = c.title; setTextColor(android.graphics.Color.WHITE); textSize = 12f; maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        col.addView(android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; progress = c.percent
            progressTintList = android.content.res.ColorStateList.valueOf(ThemeUi.progressColor())
        }, android.widget.LinearLayout.LayoutParams(-1, px(3)).apply { topMargin = px(4) })
        card.addView(col, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
        card.setOnClickListener { playContinue(c) }
        card.setOnLongClickListener {
            AlertDialog.Builder(this).setTitle(c.title)
                .setItems(arrayOf(getString(R.string.remove_from_continue))) { _, _ ->
                    app.watch.removeContinue(c.key); refreshContinue()
                }.show()
            true
        }
        return card
    }

    private fun playContinue(c: com.mytv.player.data.WatchStore.Cont) {
        val series = c.series
        if (series != null) { SeriesDetailActivity.openResume(this, series); return }
        val url = com.mytv.player.data.Downloads.localUrl(this, c.key) ?: c.url
        Playback.play(this, listOf(PlayQueue.Entry(c.title, url, key = c.key, subQuery = c.subQuery, icon = c.icon)), 0, live = false)
    }

    // ---------------- لوحة التحكم ----------------

    private fun syncPanel() {
        if (!PanelConfig.enabled) return
        lifecycleScope.launch {
            val st = Panel.sync(this@HomeActivity) ?: Panel.cached()
            if (st == null) { askAddPlaylist(); return@launch }
            warnExpiry(st.device?.expires_at, st.device?.status, st.payUrl)
            // اللوحة تقدر توقف ميزة التنزيل (قسم التنزيلات يبقى للي نزل قبل)
            com.mytv.player.data.Downloads.enabled = st.downloads != false
            val device = st.device ?: return@launch
            if (!device.allowed) {
                ActivationActivity.start(this@HomeActivity, device.status, st.payUrl)
                finish()
                return@launch
            }
            // الموزع غيّر الهوست: نحوّل القوائم المحفوظة للجديد بدون ما العميل يعيد الدخول
            st.dnsMoved?.takeIf { it.isNotEmpty() }?.let { mv ->
                if (app.prefs.migrateServers(mv)) { app.repo.clear(); app.prefs.profile?.let { app.repo.prefetch() } }
            }
            // قوائم التشغيل المضافة من اللوحة لهذا الجهاز
            st.playlists?.let { pls ->
                if (app.prefs.syncPanelPlaylists(Panel.toProfiles(pls))) app.repo.clear()
            }
            // تاريخ انتهاء اشتراك Xtream للقوائم القادمة من اللوحة
            app.prefs.profile?.takeIf {
                it.id.startsWith("panel:") && it.kind == Profile.XTREAM && it.expiry == null && expiryChecked.add(it.id)
            }?.let { p -> app.repo.fetchExpiry(p)?.let { app.prefs.saveProfile(p.copy(expiry = it)) } }
            panelDevice = device
            AccountInfo.deviceExpires = device.expires_at
            refreshInfo()
            // ما فيه اشتراك (ولا من اللوحة) ⇒ نفتح إضافة قائمة مباشرة
            askAddPlaylist()
            Updater.showWhatsNewOnce(this@HomeActivity)
            // تحديث جديد للتطبيق؟ نعرضه مرة وحدة لكل نسخة
            Updater.latest(this@HomeActivity, refresh = false)?.let { u ->
                val spu = getSharedPreferences("settings", MODE_PRIVATE)
                if (Updater.isNewer(this@HomeActivity, u) && spu.getInt("upd_offered", 0) != u.code) {
                    spu.edit().putInt("upd_offered", u.code).apply()
                    Updater.offer(this@HomeActivity, u)
                }
            }
            // الثيم المختار من اللوحة (يُطبّق فقط عند تغييره في اللوحة)
            val sp = getSharedPreferences("settings", MODE_PRIVATE)
            val pt = st.theme
            if (!pt.isNullOrBlank() && pt != sp.getString("panel_theme", null)) {
                sp.edit().putString("panel_theme", pt).apply()
                if (com.mytv.player.data.Themes.set(this@HomeActivity, pt)) { recreate(); return@launch }
            }
            // شكل الشاشة الرئيسية من اللوحة (المدير أو الموزع) — يُطبّق فقط عند تغييره في اللوحة
            if (HomeLayouts.fromPanel(st.layout)) { recreate(); return@launch }
            // رسالة المدير (مرة واحدة لكل رسالة)
            st.message?.let { m ->
                if (m.id > app.prefs.seenMessageId && !m.body.isNullOrBlank()) {
                    app.prefs.seenMessageId = m.id
                    val b = AlertDialog.Builder(this@HomeActivity)
                        .setTitle(m.title?.takeIf { it.isNotBlank() } ?: getString(R.string.message))
                        .setPositiveButton(android.R.string.ok, null)
                    val link = m.qr?.trim().orEmpty()
                    if (link.isNotEmpty()) {
                        // رسالة فيها QR (مثل قناة التلغرام): النص + الكود يمسحه بجواله
                        val d = resources.displayMetrics.density
                        val pad = (20 * d).toInt()
                        val box = android.widget.LinearLayout(this@HomeActivity).apply {
                            orientation = android.widget.LinearLayout.VERTICAL
                            gravity = android.view.Gravity.CENTER_HORIZONTAL
                            setPadding(pad, pad / 2, pad, 0)
                        }
                        box.addView(android.widget.TextView(this@HomeActivity).apply {
                            text = m.body; textSize = 16f; setLineSpacing(0f, 1.2f)
                        })
                        val px = (200 * d).toInt()
                        val bmp = runCatching { RemoteControl.qr(link, px) }.getOrNull()
                        if (bmp != null) box.addView(android.widget.ImageView(this@HomeActivity).apply {
                            setImageBitmap(bmp)
                            setBackgroundColor(android.graphics.Color.WHITE)
                            val p = (8 * d).toInt(); setPadding(p, p, p, p)
                        }, android.widget.LinearLayout.LayoutParams(px + (16 * d).toInt(), px + (16 * d).toInt()).apply { topMargin = (14 * d).toInt() })
                        box.addView(android.widget.TextView(this@HomeActivity).apply {
                            text = link.removePrefix("https://").removePrefix("http://"); textSize = 13f
                            gravity = android.view.Gravity.CENTER; alpha = 0.8f
                            setPadding(0, (6 * d).toInt(), 0, 0)
                        })
                        b.setView(box)
                        if (link.startsWith("http")) b.setNeutralButton(R.string.open_link) { _, _ ->
                            runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(link))) }
                        }
                    } else b.setMessage(m.body)
                    b.show()
                    com.mytv.player.data.Panel.reportMsg(this@HomeActivity, m.id, seen = true)
                }
            }
            // حالة السيرفر: فيه عطل أو صيانة ⇒ ننبّه المشترك مرة وحدة لكل تحديث
            st.srv?.let { s ->
                val state = s.s ?: "ok"
                val seenKey = state + ":" + (s.at ?: 0)
                if (state != "ok" && seenKey != sp.getString("srv_seen", null)) {
                    sp.edit().putString("srv_seen", seenKey).apply()
                    AlertDialog.Builder(this@HomeActivity)
                        .setTitle(if (state == "down") R.string.srv_down else R.string.srv_warn)
                        .setMessage(s.text()?.takeIf { it.isNotBlank() } ?: getString(R.string.srv_default))
                        .setPositiveButton(android.R.string.ok, null)
                        .show()
                }
            }
        }
    }

    private var panelDevice: com.mytv.player.data.PanelDevice? = null
    /** الشكل اللي انعرض (لو تغيّر من الإعدادات أو اللوحة نعيد بناء الشاشة) */
    private var layoutShown: String? = null

    override fun onPause() {
        super.onPause()
        HomeLayouts.stop()
    }

    /** أول فتح بدون أي قائمة: نروح لخانة إضافة قائمة (مرة وحدة لكل تشغيل للتطبيق) */
    private fun askAddPlaylist() {
        if (askedAdd || isFinishing || app.prefs.profile != null || app.prefs.profiles().isNotEmpty()) return
        askedAdd = true
        LoginActivity.add(this)
    }

    companion object {
        /** قوائم تم فحص تاريخ انتهائها في هذه الجلسة */
        private val expiryChecked = mutableSetOf<String>()
        /** فتحنا شاشة إضافة القائمة تلقائياً في هذا التشغيل؟ */
        private var askedAdd = false
        /** سألنا «من يشاهد؟» في هذا التشغيل؟ */
        private var askedProfile = false
        const val EXTRA_OPEN_SERIES = "open_series"
    }

    private fun openSection(type: ContentType) {
        if (app.prefs.profile == null) {
            Toast.makeText(this, R.string.no_playlist, Toast.LENGTH_LONG).show()
            PlaylistsActivity.open(this)
            return
        }
        BrowseActivity.start(this, type)
    }

    private fun refreshInfo() {
        val p = app.prefs.profile
        val tvAccount = findViewById<TextView>(R.id.tvAccount)
        val tvExpiry = findViewById<TextView>(R.id.tvExpiry)
        findViewById<TextView>(R.id.tvMac).text = deviceLine().trim()
        if (p == null) {
            tvAccount.text = getString(R.string.no_playlist)
            setExpiry(tvExpiry, "—")
            return
        }
        val user = if (p.kind == Profile.XTREAM) "  •  ${p.username}" else ""
        tvAccount.text = getString(R.string.active_playlist, p.name.ifBlank { Prefs.defaultName(p) }) + user
        setExpiry(tvExpiry, if (p.kind == Profile.XTREAM) {
            val exp = p.expiry
            if (exp != null) DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(exp * 1000))
            else getString(R.string.unlimited)
        } else "—")
    }

    /** "MAC: ...  •  مفعّل حتى ..." عند ربط اللوحة */
    private fun deviceLine(): String {
        if (!PanelConfig.enabled) return ""
        val mac = Panel.deviceIds(this).first
        val exp = panelDevice?.expires_at
        val until = if (exp != null) "  •  " + getString(R.string.device_until,
            DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(exp * 1000))) else ""
        return "MAC: $mac$until  •  " + getString(R.string.cast_code_line, Cast.myCode(this))
    }

    /** "الانتهاء: غير محدود" والقيمة بلون الثيم */
    private fun setExpiry(tv: TextView, value: String) {
        val full = getString(R.string.expiry, value)
        val sp = android.text.SpannableString(full)
        val i = full.lastIndexOf(value)
        if (i >= 0) sp.setSpan(android.text.style.ForegroundColorSpan(com.mytv.player.data.Themes.current.accent),
            i, i + value.length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
        tv.text = sp
    }

    /** تنبيه قرب انتهاء الاشتراك (مرة في اليوم): اشتراك الجهاز في اللوحة أو حساب Xtream */
    private fun warnExpiry(deviceExp: Long?, status: String? = null, payUrl: String? = null) {
        val now = System.currentTimeMillis() / 1000
        // فترة التجربة: من اليوم الخامس (باقي يومين أو أقل) نذكّره مرة باليوم ونعرض QR الدفع
        if (status == "trial" && deviceExp != null && deviceExp > now && payUrl != null) {
            val left = ((deviceExp - now + 86399) / 86400).toInt()
            if (left <= 2) { trialReminder(left, payUrl); return }
        }
        val xt = app.prefs.profile?.takeIf { it.kind == Profile.XTREAM }?.expiry
        val exp = listOfNotNull(deviceExp, xt).filter { it > now }.minOrNull() ?: return
        val days = ((exp - now) / 86400).toInt()
        if (days > 7) return
        val sp = getSharedPreferences("settings", MODE_PRIVATE)
        val today = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(Date())
        if (sp.getString("exp_warn_day", "") == today) return
        sp.edit().putString("exp_warn_day", today).apply()
        val date = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(exp * 1000))
        val msg = if (days == 0) getString(R.string.exp_warn_today, date) else getString(R.string.exp_warn_days, days, date)
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.exp_warn_title)
            .setMessage(msg)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private var supportBadge: android.widget.TextView? = null

    /** شريط «رسالة جديدة من الدعم الفني» أعلى الرئيسية — يبقى لين يفتح الدعم */
    fun showSupportBadge() {
        val show = App.instance.prefs.ticketUnread
        if (!show) { supportBadge?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }; supportBadge = null; return }
        if (supportBadge != null) return
        val root = findViewById<android.widget.FrameLayout>(android.R.id.content) ?: return
        val d = resources.displayMetrics.density
        val tv = android.widget.TextView(this).apply {
            text = getString(R.string.support_badge)
            setTextColor(android.graphics.Color.WHITE); textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding((22 * d).toInt(), (10 * d).toInt(), (22 * d).toInt(), (10 * d).toInt())
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 40 * d; setColor(0xFFE11D48.toInt()); setStroke((2 * d).toInt(), 0x00FFFFFF)
            }
            elevation = 12 * d
            isFocusable = true; isClickable = true
            setOnFocusChangeListener { v, f ->
                (v.background as? android.graphics.drawable.GradientDrawable)?.setStroke((3 * d).toInt(), if (f) android.graphics.Color.WHITE else 0x00FFFFFF)
                v.scaleX = if (f) 1.06f else 1f; v.scaleY = v.scaleX
            }
            setOnClickListener { SupportActivity.open(this@HomeActivity) }
        }
        root.addView(tv, android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL).apply {
            topMargin = (14 * d).toInt()
        })
        supportBadge = tv
        // نومض الشريط شوي عشان ينتبه له
        tv.alpha = 0f; tv.animate().alpha(1f).setDuration(400).start()
    }

    /** تذكير نهاية التجربة مع QR الدفع (مرة باليوم) */
    private fun trialReminder(daysLeft: Int, payUrl: String) {
        val sp = getSharedPreferences("settings", MODE_PRIVATE)
        val today = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(Date())
        if (sp.getString("trial_warn_day", "") == today) return
        sp.edit().putString("trial_warn_day", today).apply()
        val d = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL; gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0)
        }
        box.addView(android.widget.TextView(this).apply {
            text = if (daysLeft <= 1) getString(R.string.trial_last_day) else getString(R.string.trial_days_left, daysLeft)
            textSize = 17f; gravity = android.view.Gravity.CENTER
        })
        box.addView(android.widget.ImageView(this).apply {
            runCatching { setImageBitmap(RemoteControl.qr(payUrl, 420)) }
            setBackgroundColor(android.graphics.Color.WHITE); setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
            setOnClickListener { runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(payUrl))) } }
        }, android.widget.LinearLayout.LayoutParams((200 * d).toInt(), (200 * d).toInt()).apply { topMargin = (12 * d).toInt() })
        box.addView(android.widget.TextView(this).apply {
            text = getString(R.string.pay_hint); textSize = 14f; gravity = android.view.Gravity.CENTER
            setPadding(0, (10 * d).toInt(), 0, 0)
        })
        android.app.AlertDialog.Builder(this)
            .setTitle(R.string.trial_ending_title)
            .setView(box)
            .setPositiveButton(R.string.later, null)
            .show()
    }

    /** المدينة تلقائياً من موقع الجهاز: نطلب الإذن مرة وحدة (جوال/تابلت فقط، الشاشات تكتفي بعنوان الإنترنت) */
    private fun askLocationOnce() {
        if (Weather.savedCity() != null) return
        val sp = getSharedPreferences("settings", MODE_PRIVATE)
        if (sp.getBoolean("loc_asked", false)) return
        val ui = getSystemService(UI_MODE_SERVICE) as android.app.UiModeManager
        if (ui.currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
            || !packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN)) return
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.ACCESS_COARSE_LOCATION)
            == android.content.pm.PackageManager.PERMISSION_GRANTED) return
        sp.edit().putBoolean("loc_asked", true).apply()
        androidx.core.app.ActivityCompat.requestPermissions(this, arrayOf(android.Manifest.permission.ACCESS_COARSE_LOCATION), 7301)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7301 && grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            Weather.clearCache(); loadWeather()
        }
    }

    private fun loadWeather() {
        askLocationOnce()
        val tvPlace = findViewById<TextView>(R.id.tvWeather)
        val tvTemp = findViewById<TextView>(R.id.tvTemp)
        val icon = findViewById<android.widget.ImageView>(R.id.ivWeather)
        (tvPlace.parent as? android.view.View)?.setOnClickListener { WeatherCity.pick(this) { loadWeather() } }
        lifecycleScope.launch {
            val w = Weather.get() ?: return@launch
            tvPlace.text = w.place
            tvTemp.text = w.tempC?.let { "$it°C" } ?: ""
            // رموز WMO: 0-1 صحو، 2-48 غيوم/ضباب، 51+ مطر/ثلج/عواصف
            val c = w.code ?: 0
            icon.setImageResource(when {
                c <= 1 -> R.drawable.ic_sun
                c <= 48 -> R.drawable.ic_cloud
                else -> R.drawable.ic_rain
            })
        }
    }

    // ---------------- قوائم التشغيل ----------------

    private fun showPlaylists() = PlaylistsActivity.open(this)

    @Suppress("unused")
    private fun showPlaylistsDialog() {
        val list = app.prefs.profiles()
        val activeId = app.prefs.profile?.id
        val names = list.map { (if (it.id == activeId) "✓  " else "     ") + it.name.ifBlank { Prefs.defaultName(it) } } +
            ("＋  " + getString(R.string.add_playlist))
        AlertDialog.Builder(this)
            .setTitle(R.string.playlists)
            .setItems(names.toTypedArray()) { _, which ->
                if (which >= list.size) LoginActivity.add(this) else playlistOptions(list[which])
            }
            .show()
    }

    private fun playlistOptions(p: Profile) {
        val name = p.name.ifBlank { Prefs.defaultName(p) }
        AlertDialog.Builder(this)
            .setTitle(name)
            .setItems(arrayOf(getString(R.string.use), getString(R.string.edit), getString(R.string.delete))) { _, which ->
                when (which) {
                    0 -> {
                        app.prefs.setActive(p.id)
                        app.repo.clear()
                        refreshInfo()
                    }
                    1 -> LoginActivity.edit(this, p.id)
                    2 -> AlertDialog.Builder(this)
                        .setMessage(getString(R.string.confirm_delete_playlist, name))
                        .setPositiveButton(R.string.delete) { _, _ ->
                            app.prefs.deleteProfile(p.id)
                            app.repo.clear()
                            refreshInfo()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            }
            .show()
    }
}
