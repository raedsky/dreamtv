package com.mytv.player.ui

import android.content.Context
import android.content.res.Configuration
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.mytv.player.App
import com.mytv.player.R
import com.mytv.player.data.Prefs
import com.mytv.player.data.Profile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.UUID

/** إضافة قائمة تشغيل جديدة أو تعديل قائمة موجودة. */
class LoginActivity : BaseActivity() {

    companion object {
        private const val EXTRA_ID = "id"
        fun add(ctx: Context) = ctx.startActivity(Intent(ctx, LoginActivity::class.java))
        private const val EXTRA_QR_SERVER = "qr_server"
        private const val EXTRA_QR_USER = "qr_user"
        private const val EXTRA_QR_PASS = "qr_pass"
        private const val EXTRA_QR_NAME = "qr_name"
        /** بيانات وصلت من الجوال (QR في شاشة القوائم): نعبّيها ونتصل مباشرة */
        fun addFromPhone(ctx: Context, server: String, user: String, pass: String, name: String) =
            ctx.startActivity(Intent(ctx, LoginActivity::class.java)
                .putExtra(EXTRA_QR_SERVER, server).putExtra(EXTRA_QR_USER, user)
                .putExtra(EXTRA_QR_PASS, pass).putExtra(EXTRA_QR_NAME, name))
        fun edit(ctx: Context, id: String) =
            ctx.startActivity(Intent(ctx, LoginActivity::class.java).putExtra(EXTRA_ID, id))
    }

    private var editingId: String? = null
    private lateinit var spDns: android.widget.Spinner
    /** سيرفرات DNS من لوحة التحكم (إن وُجدت) */
    private var dnsList: List<com.mytv.player.data.PanelDns> = emptyList()

    private lateinit var etName: EditText
    private lateinit var rbXtream: RadioButton
    private lateinit var rbM3u: RadioButton
    private lateinit var xtreamFields: View
    private lateinit var m3uFields: View
    private lateinit var etServer: EditText
    private lateinit var etUser: EditText
    private lateinit var etPass: EditText
    private lateinit var etM3u: EditText
    private lateinit var btnConnect: TextView
    private lateinit var progress: ProgressBar
    private lateinit var tvError: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_login)
        ThemeUi.apply(findViewById(android.R.id.content))
        findViewById<View>(R.id.btnBack).setOnClickListener { finish() }
        if (com.mytv.player.PanelConfig.enabled) {
            findViewById<TextView>(R.id.tvMac).text = com.mytv.player.data.Panel.deviceIds(this).first.lowercase()
        }

        etName = findViewById(R.id.etName)
        rbXtream = findViewById(R.id.rbXtream)
        rbM3u = findViewById(R.id.rbM3u)
        xtreamFields = findViewById(R.id.xtreamFields)
        m3uFields = findViewById(R.id.m3uFields)
        etServer = findViewById(R.id.etServer)
        etUser = findViewById(R.id.etUser)
        etPass = findViewById(R.id.etPass)
        etM3u = findViewById(R.id.etM3u)
        btnConnect = findViewById(R.id.btnConnect)
        progress = findViewById(R.id.progress)
        tvError = findViewById(R.id.tvError)

        spDns = findViewById(R.id.spDns)
        setupDns()
        rbXtream.setOnCheckedChangeListener { _, _ -> updateMode() }
        rbM3u.setOnCheckedChangeListener { _, _ -> updateMode() }

        editingId = intent.getStringExtra(EXTRA_ID)
        if (editingId != null) {
            findViewById<TextView>(R.id.tvTitle).setText(R.string.edit)
            btnConnect.setText(R.string.save)
        }
        editingId?.let { id ->
            App.instance.prefs.profiles().firstOrNull { it.id == id }?.let { p ->
                rbXtream.isChecked = true
                etServer.setText(p.server)
                val i = dnsList.indexOfFirst { d -> d.url?.trimEnd('/') == p.server.trimEnd('/') }
                if (i >= 0) spDns.setSelection(i)
                etUser.setText(p.username)
                etPass.setText(p.password)
                etM3u.setText(p.m3uUrl)
            }
        }
        updateMode()
        etName.setText(App.instance.prefs.custName)

        // في أجهزة البوكس: الضغط على OK فوق الخانة يفتح الكيبورد
        for (et in listOf(etName, etServer, etUser, etPass, etM3u)) {
            et.setOnClickListener { showKeyboard(it as EditText) }
        }
        etPass.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { connect(); true } else false
        }
        etM3u.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { connect(); true } else false
        }

        btnConnect.setOnClickListener { connect() }
        if (etName.text.isBlank()) etName.requestFocus() else etUser.requestFocus()
        val qrUser = intent.getStringExtra(EXTRA_QR_USER)
        if (editingId == null && !qrUser.isNullOrBlank()) {
            // وصلت البيانات من الجوال قبل ما تنفتح الشاشة
            intent.getStringExtra(EXTRA_QR_NAME)?.takeIf { it.isNotBlank() }?.let { etName.setText(it) }
            overrideServer = intent.getStringExtra(EXTRA_QR_SERVER)?.takeIf { it.isNotBlank() }
            etUser.setText(qrUser)
            etPass.setText(intent.getStringExtra(EXTRA_QR_PASS).orEmpty())
            intent.removeExtra(EXTRA_QR_USER)
            Toast.makeText(this, R.string.qr_received, Toast.LENGTH_LONG).show()
            connect()
            return
        }
        setupQr()
    }

    private var qr: QrPair? = null
    /** سيرفر وصل من الجوال (بدل اختيار القائمة) */
    private var overrideServer: String? = null

    /** مربع QR بجانب الخانات: العميل يضيف الاشتراك من جواله */
    private fun setupQr() {
        if (!com.mytv.player.PanelConfig.enabled || editingId != null) return
        // الجوال: الباركود ما له فايدة (ما ينمسح من نفس الجهاز) وكان ياخذ المكان كله ويخفي الخانات
        val cfg = resources.configuration
        // نخفيه بس على الجوال الحقيقي. (وضع «شاشة» يخلي العرض 540dp فكان ينخفي غلط على الشاشات والبوكسات)
        val pm = packageManager
        val isTv = (getSystemService(Context.UI_MODE_SERVICE) as? android.app.UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
            || pm.hasSystemFeature("android.software.leanback") || !pm.hasSystemFeature("android.hardware.touchscreen")
        val mode = DeviceMode.get(this)
        val phone = when (mode) {
            DeviceMode.PHONE -> true
            DeviceMode.TV, DeviceMode.TABLET -> false
            else -> !isTv && cfg.smallestScreenWidthDp in 1 until 600
        }
        if (phone) return
        val stacked = cfg.screenWidthDp in 1 until 900
        val card = xtreamFields.parent as? android.view.ViewGroup ?: return
        val holder = card.parent as? android.widget.LinearLayout ?: return
        val idx = holder.indexOfChild(card)
        val lp = card.layoutParams as android.widget.LinearLayout.LayoutParams
        holder.removeView(card)
        val row = android.widget.LinearLayout(this).apply {
            orientation = if (stacked) android.widget.LinearLayout.VERTICAL else android.widget.LinearLayout.HORIZONTAL
        }
        row.addView(card, if (stacked)
            android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        else android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val q = QrPair(this) { server, user, pass, name ->
            if (name.isNotBlank()) etName.setText(name)
            Toast.makeText(this, R.string.qr_received, Toast.LENGTH_LONG).show()
            overrideServer = server.takeIf { it.isNotBlank() }
            etUser.setText(user)
            etPass.setText(pass)
            connect()
        }
        val box = q.view()
        row.addView(box, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                val m = (20 * resources.displayMetrics.density).toInt()
                if (stacked) { topMargin = m; gravity = android.view.Gravity.CENTER_HORIZONTAL } else marginStart = m
            })
        holder.addView(row, idx, android.widget.LinearLayout.LayoutParams(lp.width, lp.height).apply { topMargin = lp.topMargin })
        ThemeUi.apply(box)
        qr = q
        q.start()
    }

    private fun showKeyboard(et: EditText) {
        et.requestFocus()
        et.setSelection(et.text.length)
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun updateMode() {
        xtreamFields.isVisible = true
        m3uFields.isVisible = false
    }

    /**
     * السيرفر يأتي من اللوحة (أو الافتراضي) — المستخدم يكتب اسم المستخدم وكلمة المرور فقط.
     * إذا كان في اللوحة أكثر من سيرفر تظهر قائمة اختيار.
     */
    private fun setupDns() {
        // نخفي خانات الرابط والسيرفر واختيار M3U
        findViewById<View>(R.id.rgType).isVisible = false
        rbXtream.isChecked = true
        etServer.isVisible = false
        val st = com.mytv.player.data.Panel.cached()
        // نسخة التجربة لأصحاب السيرفرات: يكتب الهوست بنفسه
        freeHost = st?.freeHost == true || (com.mytv.player.PanelConfig.DEFAULT_SERVER.isBlank() &&
            st?.dns.orEmpty().none { !it.url.isNullOrBlank() && (it.type.isNullOrBlank() || it.type == "xtream") })
        if (freeHost) {
            dnsList = emptyList()
            spDns.isVisible = false
            etServer.isVisible = true
            return
        }
        dnsList = com.mytv.player.data.Panel.cached()?.dns.orEmpty()
            .filter { !it.url.isNullOrBlank() && (it.type.isNullOrBlank() || it.type == "xtream") }
            .ifEmpty {
                listOf(com.mytv.player.data.PanelDns(0, com.mytv.player.PanelConfig.DEFAULT_SERVER_NAME,
                    com.mytv.player.PanelConfig.DEFAULT_SERVER))
            }
        val names = dnsList.map { it.name?.takeIf { n -> n.isNotBlank() } ?: it.url.orEmpty() }
        spDns.adapter = android.widget.ArrayAdapter(this, R.layout.item_spinner, names).apply {
            setDropDownViewResource(R.layout.item_spinner)
        }
        spDns.setPopupBackgroundDrawable(android.graphics.drawable.ColorDrawable(0xFF15151A.toInt()))
        spDns.isVisible = true
    }

    private var freeHost = false

    private fun selectedServer(): String {
        overrideServer?.let { return it }
        if (freeHost) {
            var s = etServer.text.toString().trim().trimEnd('/')
            if (s.isNotEmpty() && !s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
            return s
        }
        if (dnsList.isEmpty()) return ""
        val pos = spDns.selectedItemPosition.coerceIn(0, dnsList.size - 1)
        return dnsList[pos].url.orEmpty()
    }

    private fun connect() {
        // اسم العميل إجباري عشان يظهر في اللوحة بجانب الاشتراك
        val custName = etName.text.toString().trim()
        if (custName.isEmpty()) {
            tvError.setText(R.string.customer_name_required); tvError.isVisible = true
            etName.requestFocus()
            if (overrideServer != null || qr != null) { overrideServer = null; qr?.start() }
            return
        }
        App.instance.prefs.custName = custName
        val id = editingId ?: UUID.randomUUID().toString()
        var profile = if (true) {
            val server = selectedServer()
            val user = etUser.text.toString().trim()
            val pass = etPass.text.toString().trim()
            if (server.isEmpty() || user.isEmpty() || pass.isEmpty()) {
                tvError.setText(R.string.fill_fields); tvError.isVisible = true; return
            }
            Profile(Profile.XTREAM, id = id, server = server, username = user, password = pass)
        } else {
            val url = etM3u.text.toString().trim()
            if (url.isEmpty()) {
                tvError.setText(R.string.fill_fields); tvError.isVisible = true; return
            }
            Profile(Profile.M3U, id = id, m3uUrl = url)
        }
        val old = editingId?.let { eid -> App.instance.prefs.profiles().firstOrNull { it.id == eid } }
        // اسم الاشتراك = الاسم اللي كتبه (اسمه أو اسم السيرفر)، مو رقم الاشتراك
        profile = profile.copy(name = old?.name?.takeIf { it.isNotBlank() && it != old.username } ?: custName)

        setBusy(true)
        lifecycleScope.launch {
            try {
                val saved = App.instance.repo.login(profile)
                App.instance.prefs.saveProfile(saved)
                App.instance.prefs.setActive(saved.id)
                // نبلّغ اللوحة بالاشتراك الجديد عشان يتفعّل الجهاز بنفس مدته
                val appCtx = applicationContext
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
                    runCatching { com.mytv.player.data.Panel.sync(appCtx) }
                }
                finish()   // نرجع للرئيسية
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tvError.text = getString(R.string.login_failed, e.message ?: e.javaClass.simpleName)
                tvError.isVisible = true
                setBusy(false)
                // بيانات الجوال غلط: نرجع ننتظر كود جديد
                if (overrideServer != null || qr != null) { overrideServer = null; qr?.start() }
            }
        }
    }

    private fun setBusy(busy: Boolean) {
        progress.isVisible = busy
        btnConnect.isEnabled = !busy
        if (busy) tvError.isVisible = false
    }
}
