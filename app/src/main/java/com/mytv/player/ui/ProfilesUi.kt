package com.mytv.player.ui

import android.app.Activity
import android.content.Context
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.mytv.player.R
import com.mytv.player.data.Parental
import com.mytv.player.data.Profiles
import com.mytv.player.data.UserProfile

/** اختيار وإدارة الملفات الشخصية */
object ProfilesUi {

    fun name(ctx: Context, p: UserProfile) = p.name.ifBlank { ctx.getString(R.string.profile_main) }

    fun label(ctx: Context, p: UserProfile) = (if (p.kids) "🧒  " else "👤  ") + name(ctx, p)

    /** «من يشاهد؟» */
    fun choose(act: Activity, onChanged: () -> Unit) {
        val list = Profiles.list()
        val cur = Profiles.current()
        val labels = list.map { label(act, it) + if (it.id == cur.id) "   ✓" else "" } +
            listOf("＋  " + act.getString(R.string.profile_add), "⚙  " + act.getString(R.string.profile_manage))
        AlertDialog.Builder(act).setTitle(R.string.who_watching)
            .setItems(labels.toTypedArray()) { _, w ->
                when {
                    w < list.size -> switchTo(act, list[w], onChanged)
                    w == list.size -> add(act, onChanged)
                    else -> manage(act, onChanged)
                }
            }.show()
    }

    fun switchTo(act: Activity, p: UserProfile, onChanged: () -> Unit) {
        val cur = Profiles.current()
        if (p.id == cur.id) return
        val go = {
            Profiles.setCurrent(p.id)
            Parental.unlocked = false
            Toast.makeText(act, label(act, p), Toast.LENGTH_SHORT).show()
            onChanged()
        }
        // الخروج من ملف الأطفال يحتاج الرقم السري
        if (cur.kids && !p.kids && Parental.hasPin()) PinDialog.ask(act) { go() } else go()
    }

    private fun form(act: Activity, p: UserProfile?): Triple<LinearLayout, EditText, CheckBox> {
        val pad = (20 * act.resources.displayMetrics.density).toInt()
        val et = EditText(act).apply { setHint(R.string.profile_name); maxLines = 1; setText(p?.name.orEmpty()) }
        val cb = CheckBox(act).apply { setText(R.string.profile_kids); isChecked = p?.kids == true }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0)
            addView(et); addView(cb)
        }
        return Triple(box, et, cb)
    }

    private fun afterKids(act: Activity, kids: Boolean, then: () -> Unit) {
        // ملف أطفال بدون رقم سري ما له فايدة: نطلب تعيينه
        if (kids && !Parental.hasPin()) PinDialog.set(act) { then() } else then()
    }

    private fun add(act: Activity, onChanged: () -> Unit) {
        val (box, et, cb) = form(act, null)
        AlertDialog.Builder(act).setTitle(R.string.profile_add).setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                val n = et.text.toString().trim()
                if (n.isEmpty()) return@setPositiveButton
                val p = Profiles.add(n, cb.isChecked)
                afterKids(act, cb.isChecked) { switchTo(act, p, onChanged) }
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun manage(act: Activity, onChanged: () -> Unit) {
        val list = Profiles.list()
        AlertDialog.Builder(act).setTitle(R.string.profile_manage)
            .setItems(list.map { label(act, it) }.toTypedArray()) { _, w -> edit(act, list[w], onChanged) }
            .show()
    }

    private fun edit(act: Activity, p: UserProfile, onChanged: () -> Unit) {
        val (box, et, cb) = form(act, p)
        val b = AlertDialog.Builder(act).setTitle(name(act, p)).setView(box)
            .setPositiveButton(R.string.save) { _, _ ->
                val doIt = {
                    Profiles.update(p.copy(name = et.text.toString().trim(), kids = cb.isChecked))
                    afterKids(act, cb.isChecked) { onChanged() }
                }
                // إلغاء وضع الأطفال يحتاج الرقم السري
                if (p.kids && !cb.isChecked && Parental.hasPin()) PinDialog.ask(act) { doIt() } else doIt()
            }
            .setNegativeButton(R.string.cancel, null)
        if (p.id != Profiles.MAIN) b.setNeutralButton(R.string.delete) { _, _ ->
            val del = {
                AlertDialog.Builder(act).setMessage(act.getString(R.string.profile_delete_confirm, name(act, p)))
                    .setPositiveButton(R.string.delete) { _, _ -> Profiles.delete(p.id); onChanged() }
                    .setNegativeButton(R.string.cancel, null).show()
            }
            if (Parental.hasPin()) PinDialog.ask(act) { del() } else del()
        }
        b.show()
    }
}
