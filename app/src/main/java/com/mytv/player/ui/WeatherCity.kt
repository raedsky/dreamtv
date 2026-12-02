package com.mytv.player.ui

import android.app.Activity
import android.app.AlertDialog
import android.widget.EditText
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.mytv.player.R
import com.mytv.player.data.Weather
import kotlinx.coroutines.launch

/** اختيار مدينة الطقس بالضبط (بدل الموقع التقريبي من الإنترنت) */
object WeatherCity {
    fun pick(act: Activity, done: () -> Unit) {
        val input = EditText(act).apply {
            hint = act.getString(R.string.weather_city_hint)
            setSingleLine()
            Weather.savedCity()?.let { setText(it.name) }
        }
        AlertDialog.Builder(act)
            .setTitle(R.string.weather_city)
            .setView(input)
            .setPositiveButton(R.string.search) { _, _ -> search(act, input.text.toString(), done) }
            .setNeutralButton(R.string.weather_auto) { _, _ -> Weather.saveCity(null); done() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun search(act: Activity, q: String, done: () -> Unit) {
        if (q.isBlank()) return
        (act as LifecycleOwner).lifecycleScope.launch {
            val list = Weather.search(q)
            if (list.isEmpty()) { Toast.makeText(act, R.string.weather_not_found, Toast.LENGTH_LONG).show(); return@launch }
            val labels = list.map { c -> listOfNotNull(c.name, c.region, c.country).distinct().joinToString("، ") }.toTypedArray()
            AlertDialog.Builder(act)
                .setTitle(R.string.weather_city)
                .setItems(labels) { _, w -> Weather.saveCity(list[w]); done() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }
}
