package com.mytv.player.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.mytv.player.R
import com.mytv.player.data.Panel
import kotlinx.coroutines.launch

/** تظهر عندما يكون الجهاز غير مفعّل / موقوف / منتهي في لوحة التحكم. */
class ActivationActivity : BaseActivity() {

    companion object {
        private const val EXTRA_STATUS = "status"
        private const val EXTRA_PAY = "pay"
        fun start(ctx: Context, status: String?, payUrl: String? = null) {
            ctx.startActivity(
                Intent(ctx, ActivationActivity::class.java)
                    .putExtra(EXTRA_STATUS, status)
                    .putExtra(EXTRA_PAY, payUrl)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_activation)

        showStatus(intent.getStringExtra(EXTRA_STATUS))
        findViewById<TextView>(R.id.tvMac).text = Panel.deviceIds(this).first

        findViewById<Button>(R.id.btnRetry).setOnClickListener { retry() }
        findViewById<Button>(R.id.btnExit).setOnClickListener { finishAffinity() }
        findViewById<Button>(R.id.btnRetry).requestFocus()
        showPay(intent.getStringExtra(EXTRA_PAY))

        // زر الرجوع يغلق التطبيق (لا يمكن تجاوز شاشة التفعيل)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = finishAffinity()
        })
    }

    private var payUrl: String? = null
    private val autoCheck: Runnable = object : Runnable {
        override fun run() {
            if (isFinishing || payUrl == null) return
            lifecycleScope.launch {
                val st = Panel.sync(this@ActivationActivity)
                if (st?.device?.allowed == true) { goHome(); return@launch }
                window.decorView.postDelayed(this@ActivationActivity.autoCheck, 10_000)
            }
        }
    }

    /** QR صفحة الدفع: المشترك يمسحه بالجوال ويدفع، ونفحص كل 10 ثواني ونفتح التطبيق أول ما يتفعّل */
    private fun showPay(url: String?) {
        payUrl = url?.takeIf { it.startsWith("https://") }
        val box = findViewById<android.view.View>(R.id.payBox)
        box.isVisible = payUrl != null
        val u = payUrl ?: return
        val iv = findViewById<android.widget.ImageView>(R.id.ivPayQr)
        runCatching { iv.setImageBitmap(RemoteControl.qr(u, 440)) }
        // جوال/تابلت: الضغط على الكود يفتح صفحة الدفع مباشرة
        iv.setOnClickListener { runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u))) } }
        window.decorView.removeCallbacks(autoCheck)
        window.decorView.postDelayed(autoCheck, 10_000)
    }

    override fun onDestroy() {
        window.decorView.removeCallbacks(autoCheck)
        super.onDestroy()
    }

    private fun goHome() {
        startActivity(Intent(this, HomeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    private fun showStatus(status: String?) {
        findViewById<TextView>(R.id.tvStatus).setText(when (status) {
            "blocked" -> R.string.status_blocked
            "expired" -> R.string.status_expired
            else -> R.string.status_pending
        })
    }

    private fun retry() {
        val progress = findViewById<ProgressBar>(R.id.progress)
        progress.isVisible = true
        lifecycleScope.launch {
            val st = Panel.sync(this@ActivationActivity)
            progress.isVisible = false
            when {
                st?.device == null -> Toast.makeText(this@ActivationActivity, R.string.panel_unreachable, Toast.LENGTH_LONG).show()
                st.device.allowed -> {
                    startActivity(Intent(this@ActivationActivity, HomeActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                    finish()
                }
                else -> {
                    showStatus(st.device.status)
                    if (st.payUrl != null) showPay(st.payUrl)
                    Toast.makeText(this@ActivationActivity, R.string.still_not_active, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
