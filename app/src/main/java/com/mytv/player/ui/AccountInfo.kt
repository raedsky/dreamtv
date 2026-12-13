package com.mytv.player.ui

import android.app.Activity
import androidx.appcompat.app.AlertDialog
import com.mytv.player.App
import com.mytv.player.PanelConfig
import com.mytv.player.R
import com.mytv.player.data.Panel
import com.mytv.player.data.Prefs
import com.mytv.player.data.Profile
import java.text.DateFormat
import java.util.Date

/** معلومات الحساب والجهاز (من الإعدادات) */
object AccountInfo {
    /** تاريخ انتهاء الجهاز من اللوحة (تحفظه الشاشة الرئيسية) */
    @Volatile var deviceExpires: Long? = null

    fun show(act: Activity) {
        val p = App.instance.prefs.profile
        val df = DateFormat.getDateInstance(DateFormat.MEDIUM)
        val lines = mutableListOf<String>()
        if (PanelConfig.enabled) {
            lines += "MAC: " + Panel.deviceIds(act).first
            deviceExpires?.let { lines += act.getString(R.string.device_until, df.format(Date(it * 1000))) }
            lines += ""
        }
        if (p == null) lines += act.getString(R.string.no_playlist)
        else {
            lines += act.getString(R.string.active_playlist, p.name.ifBlank { Prefs.defaultName(p) })
            if (p.kind == Profile.XTREAM) {
                lines += act.getString(R.string.username) + ": " + p.username
                lines += act.getString(R.string.password) + ": " + p.password
                lines += act.getString(R.string.expiry, p.expiry?.let { df.format(Date(it * 1000)) } ?: act.getString(R.string.unlimited))
            }
        }
        lines += ""
        lines += "v" + runCatching { act.packageManager.getPackageInfo(act.packageName, 0).versionName }.getOrNull().orEmpty()
        AlertDialog.Builder(act)
            .setTitle(R.string.account_info)
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
