package com.mytv.player.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import com.mytv.player.App
import com.mytv.player.R

/** شكل الترجمة (الحجم واللون والخلفية) + اللغة التلقائية — من المشغّل أو الإعدادات */
object SubStyle {
    private val sizes = floatArrayOf(0.05f, 0.062f, 0.076f, 0.092f)
    private val colors = intArrayOf(Color.WHITE, 0xFFFFE14D.toInt(), 0xFF7CFC7C.toInt(), 0xFF6FE3FF.toInt(), 0xFFFFB0D9.toInt())
    private val bgs = intArrayOf(Color.TRANSPARENT, 0x66000000, 0xD9000000.toInt())

    @OptIn(UnstableApi::class)
    fun apply(v: SubtitleView?) {
        v ?: return
        val p = App.instance.prefs
        val bg = bgs[p.subBg.coerceIn(0, bgs.size - 1)]
        v.setStyle(CaptionStyleCompat(colors[p.subColor.coerceIn(0, colors.size - 1)], bg, Color.TRANSPARENT,
            if (p.subBg == 2) CaptionStyleCompat.EDGE_TYPE_NONE else CaptionStyleCompat.EDGE_TYPE_OUTLINE, Color.BLACK, Typeface.DEFAULT_BOLD))
        v.setFractionalTextSize(sizes[p.subSize.coerceIn(0, sizes.size - 1)])
        v.setBottomPaddingFraction(0.06f)
    }

    /** اللغات المتاحة للترجمة التلقائية */
    private val autoCodes = listOf("app", "off", "ar", "en", "fr", "tr", "es")

    fun autoLabel(ctx: Context, code: String = App.instance.prefs.subAuto): String = when (code) {
        "app" -> ctx.getString(R.string.sub_auto_app)
        "off" -> ctx.getString(R.string.sub_auto_off)
        "ar" -> ctx.getString(R.string.lang_ar_name)
        "en" -> "English"; "fr" -> "Français"; "tr" -> "Türkçe"; "es" -> "Español"
        else -> code
    }

    /** اللغة المطلوبة فعلياً (null = مقفلة) */
    fun autoLang(): String? = when (val c = App.instance.prefs.subAuto) {
        "off" -> null
        "app" -> App.instance.lang()
        else -> c
    }

    fun menu(ctx: Context, onChange: () -> Unit) {
        val p = App.instance.prefs
        val items = arrayOf(
            "🌐  " + ctx.getString(R.string.sub_auto) + ":  " + autoLabel(ctx),
            "🔠  " + ctx.getString(R.string.sub_size),
            "🎨  " + ctx.getString(R.string.sub_color),
            "⬛  " + ctx.getString(R.string.sub_bg)
        )
        AlertDialog.Builder(ctx).setTitle(R.string.sub_style)
            .setItems(items) { _, w ->
                when (w) {
                    0 -> choose(ctx, R.string.sub_auto, autoCodes.map { autoLabel(ctx, it) }, autoCodes.indexOf(p.subAuto).coerceAtLeast(0)) {
                        p.subAuto = autoCodes[it]; onChange(); menu(ctx, onChange)
                    }
                    1 -> choose(ctx, R.string.sub_size, listOf(R.string.size_small, R.string.size_medium, R.string.size_large, R.string.size_xlarge).map { ctx.getString(it) }, p.subSize) {
                        p.subSize = it; onChange(); menu(ctx, onChange)
                    }
                    2 -> choose(ctx, R.string.sub_color, listOf(R.string.color_white, R.string.color_yellow, R.string.color_green, R.string.color_cyan, R.string.color_pink).map { ctx.getString(it) }, p.subColor) {
                        p.subColor = it; onChange(); menu(ctx, onChange)
                    }
                    3 -> choose(ctx, R.string.sub_bg, listOf(R.string.sub_bg_none, R.string.sub_bg_light, R.string.sub_bg_dark).map { ctx.getString(it) }, p.subBg) {
                        p.subBg = it; onChange(); menu(ctx, onChange)
                    }
                }
            }.setNegativeButton(R.string.close, null).show()
    }

    private fun choose(ctx: Context, title: Int, labels: List<String>, sel: Int, done: (Int) -> Unit) {
        AlertDialog.Builder(ctx).setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), sel) { d, w -> d.dismiss(); done(w) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }
}
