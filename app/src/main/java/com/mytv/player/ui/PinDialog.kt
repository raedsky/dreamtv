package com.mytv.player.ui

import android.app.Activity
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.mytv.player.R
import com.mytv.player.data.Parental

/** نافذة الرقم السري */
object PinDialog {
    private fun field(act: Activity, hint: Int): Pair<EditText, FrameLayout> {
        val et = EditText(act).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            setHint(hint)
            maxLines = 1
        }
        val pad = (20 * act.resources.displayMetrics.density).toInt()
        return et to FrameLayout(act).apply { setPadding(pad, pad / 2, pad, 0); addView(et) }
    }

    /** يطلب الرقم السري، ولو صحيح ينفّذ [onOk] */
    fun ask(act: Activity, onOk: () -> Unit) {
        if (!Parental.hasPin()) { onOk(); return }
        val (et, box) = field(act, R.string.pin_enter)
        val d = AlertDialog.Builder(act).setTitle("🔒  " + act.getString(R.string.pin_title)).setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (Parental.check(et.text.toString())) onOk()
                else Toast.makeText(act, R.string.pin_wrong, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.cancel, null).create()
        d.show(); et.requestFocus()
    }

    /** تعيين رقم سري جديد (4 أرقام أو أكثر) */
    fun set(act: Activity, onDone: () -> Unit) {
        val (et, box) = field(act, R.string.pin_new)
        val d = AlertDialog.Builder(act).setTitle(R.string.pin_set).setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                val pin = et.text.toString().trim()
                if (pin.length < 4) Toast.makeText(act, R.string.pin_short, Toast.LENGTH_SHORT).show()
                else { Parental.setPin(pin); Toast.makeText(act, R.string.saved, Toast.LENGTH_SHORT).show(); onDone() }
            }
            .setNegativeButton(R.string.cancel, null).create()
        d.show(); et.requestFocus()
    }
}
