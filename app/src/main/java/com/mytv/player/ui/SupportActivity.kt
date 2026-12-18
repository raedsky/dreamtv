package com.mytv.player.ui

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.gson.Gson
import com.mytv.player.App
import com.mytv.player.R
import com.mytv.player.data.Panel
import com.mytv.player.data.Themes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.DateFormat
import java.util.Date

/** الدعم الفني: العميل يرسل مشكلته، ويشوف رد الدعم هنا (ويوصله تنبيه) */
class SupportActivity : BaseActivity() {

    companion object {
        fun open(ctx: Context) = ctx.startActivity(Intent(ctx, SupportActivity::class.java))
    }

    data class Msg(val id: Long = 0, val admin: Boolean = false, val body: String = "", val at: Long = 0)
    data class Ticket(val id: Long = 0, val subject: String = "", val status: String = "open", val unread: Boolean = false,
                      val at: Long = 0, val msgs: List<Msg> = emptyList())
    private data class ListResp(val ok: Boolean = false, val tickets: List<Ticket>? = null)
    private data class SendResp(val ok: Boolean = false, val id: Long = 0, val error: String? = null)

    private val dp get() = resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()
    private lateinit var listBox: LinearLayout
    private lateinit var status: TextView
    private var tickets: List<Ticket> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        App.instance.prefs.ticketUnread = false
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ThemeUi.bg()
            setPadding(px(36), px(20), px(36), px(16))
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(backButton())
        head.addView(TextView(this).apply {
            text = "🎧  " + getString(R.string.support)
            setTextColor(Color.WHITE); textSize = 26f; setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val btnNew = TextView(this).apply {
            text = "➕  " + getString(R.string.support_new)
            setTextColor(Color.WHITE); textSize = 16f
            setPadding(px(20), px(10), px(20), px(10))
            isFocusable = true; isClickable = true
            background = ThemeUi.tab(context)
            setOnClickListener { newTicket() }
        }
        head.addView(btnNew)
        root.addView(head)
        root.addView(TextView(this).apply {
            text = getString(R.string.support_intro)
            setTextColor(0xB3FFFFFF.toInt()); textSize = 14f
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) })
        status = TextView(this).apply { setTextColor(0xB3FFFFFF.toInt()); textSize = 15f; gravity = Gravity.CENTER }
        root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(16) })
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(listBox); isFillViewport = true },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = px(10) })
        setContentView(root)
        btnNew.requestFocus()
        reload()
    }

    fun reload() {
        status.text = "…"; status.isVisible = true
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    App.http.newCall(Request.Builder().url(Panel.authUrl(this@SupportActivity, "tickets")).build()).execute().use {
                        if (!it.isSuccessful) null else Gson().fromJson(it.body?.string(), ListResp::class.java)
                    }
                }.getOrNull()
            }
            if (isFinishing) return@launch
            if (r?.tickets == null) { status.setText(R.string.support_error); return@launch }
            tickets = r.tickets
            status.isVisible = tickets.isEmpty()
            status.setText(R.string.support_empty)
            render()
        }
    }

    private fun statusLabel(s: String) = getString(when (s) {
        "answered" -> R.string.support_answered
        "closed" -> R.string.support_closed
        else -> R.string.support_waiting
    })

    private fun time(ts: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ts * 1000))

    private fun render() {
        listBox.removeAllViews()
        for (t in tickets) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true; isClickable = true
                background = ThemeUi.row(context)
                setPadding(px(18), px(12), px(18), px(12))
                setOnClickListener { openTicket(t) }
                setOnFocusChangeListener { v, has -> v.animate().scaleX(if (has) 1.01f else 1f).scaleY(if (has) 1.01f else 1f).setDuration(120).start() }
            }
            val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            top.addView(TextView(this).apply {
                text = (if (t.unread) "🔴  " else "") + "#${t.id}  ${t.subject}"
                setTextColor(Color.WHITE); textSize = 17f; setTypeface(typeface, Typeface.BOLD); maxLines = 1
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            top.addView(TextView(this).apply {
                text = statusLabel(t.status); textSize = 13f
                setTextColor(when (t.status) { "answered" -> 0xFF86EFAC.toInt(); "closed" -> 0xFF9CA3AF.toInt(); else -> Themes.current.accent })
            })
            row.addView(top)
            t.msgs.lastOrNull()?.let { m ->
                row.addView(TextView(this).apply {
                    text = (if (m.admin) "🎧 " else "") + m.body.replace('\n', ' ')
                    setTextColor(0xB3FFFFFF.toInt()); textSize = 14f; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
            }
            listBox.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(8) })
        }
    }

    /** المحادثة كاملة + زر الرد */
    private fun openTicket(t: Ticket) {
        if (t.unread) lifecycleScope.launch(Dispatchers.IO) {
            runCatching { App.http.newCall(Request.Builder().url(Panel.authUrl(this@SupportActivity, "ticket_seen", "&id=${t.id}")).build()).execute().close() }
        }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(20), px(8), px(20), px(8)) }
        for (m in t.msgs) {
            box.addView(TextView(this).apply {
                text = m.body + "\n" + (if (m.admin) "🎧 " + getString(R.string.support_team) else "👤 " + getString(R.string.support_you)) + " · " + time(m.at)
                textSize = 15f; setTextColor(Color.WHITE)
                setPadding(px(14), px(10), px(14), px(10))
                setBackgroundColor(if (m.admin) 0x33FFB300 else 0x22FFFFFF)
                gravity = if (m.admin) Gravity.END else Gravity.START
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = px(8) })
        }
        val scroll = ScrollView(this).apply { addView(box) }
        AlertDialog.Builder(this).setTitle("#${t.id}  ${t.subject}")
            .setView(scroll)
            .setPositiveButton(R.string.support_reply) { _, _ -> askText(getString(R.string.support_reply)) { send("ticket_reply", t.id, null, it) } }
            .setNegativeButton(R.string.close) { _, _ -> if (t.unread) reload() }
            .show()
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun newTicket() {
        val cats = listOf(R.string.support_cat_stream, R.string.support_cat_channel, R.string.support_cat_sub,
            R.string.support_cat_suggest, R.string.support_cat_other).map { getString(it) }
        AlertDialog.Builder(this).setTitle(R.string.support_new)
            .setItems(cats.toTypedArray()) { _, w ->
                askText(cats[w]) { send("ticket_new", 0, cats[w], it) }
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun askText(title: String, done: (String) -> Unit) {
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3; maxLines = 6; gravity = Gravity.TOP or Gravity.START
            hint = getString(R.string.support_hint)
            setTextColor(Color.WHITE); setHintTextColor(0x80FFFFFF.toInt())
        }
        val wrap = LinearLayout(this).apply { setPadding(px(20), px(8), px(20), 0); addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }
        val d = AlertDialog.Builder(this).setTitle(title).setView(wrap)
            .setPositiveButton(R.string.support_send) { _, _ ->
                val txt = et.text.toString().trim()
                if (txt.isEmpty()) Toast.makeText(this, R.string.support_empty_text, Toast.LENGTH_SHORT).show() else done(txt)
            }.setNegativeButton(android.R.string.cancel, null).show()
        et.requestFocus()
        et.setOnClickListener {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(et, 0)
        }
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }

    /** معلومات تساعد الدعم (بدون كلمة المرور) */
    private fun deviceInfo(): String {
        val p = App.instance.prefs.profile
        val ver = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()
        val host = p?.server?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
            ?: p?.m3uUrl?.let { runCatching { android.net.Uri.parse(it).host }.getOrNull() }
        return listOfNotNull(
            "App: $ver",
            "Device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})",
            "Language: ${App.instance.lang()}",
            p?.let { "Playlist: ${it.name} · ${it.kind} · ${host.orEmpty()}" + if (it.username.isNotBlank()) " · user=${it.username}" else "" },
            Panel.NowPlaying.title?.let { "Last: $it" }
        ).joinToString("\n")
    }

    private fun send(act: String, id: Long, subject: String?, body: String) {
        val json = Gson().toJson(mapOf("id" to id, "subject" to subject, "body" to body, "info" to deviceInfo()))
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    App.http.newCall(Request.Builder().url(Panel.authUrl(this@SupportActivity, act))
                        .post(json.toRequestBody("application/json".toMediaType())).build()).execute().use {
                        Gson().fromJson(it.body?.string(), SendResp::class.java)
                    }
                }.getOrNull()
            }
            when {
                r?.ok == true -> { Toast.makeText(this@SupportActivity, R.string.support_sent, Toast.LENGTH_LONG).show(); Notifier.askPermission(this@SupportActivity) }
                r?.error == "too_many" -> Toast.makeText(this@SupportActivity, R.string.support_too_many, Toast.LENGTH_LONG).show()
                else -> Toast.makeText(this@SupportActivity, R.string.support_error, Toast.LENGTH_LONG).show()
            }
            reload()
        }
    }
}
