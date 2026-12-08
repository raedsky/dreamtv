package com.mytv.player.ui

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/** خلفية الشاشة الرئيسية: خطوط ضوء عمودية بنفسجية/زرقاء متوهجة على أسود. */
class StreaksView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    // x (نسبة من العرض), العرض بالـ dp, اللون, بداية ونهاية الخط (نسبة من الارتفاع)
    private class Streak(val x: Float, val w: Float, val color: Int, val top: Float, val bottom: Float)

    private fun col(i: Int) = com.mytv.player.data.Themes.current.streaks[i % 3]

    private val streaks get() = listOf(
        Streak(0.08f, 10f, col(0), 0.45f, 1.0f),
        Streak(0.14f, 26f, col(1), 0.35f, 1.0f),
        Streak(0.19f, 8f, col(2), 0.50f, 0.95f),
        Streak(0.26f, 18f, col(0), 0.20f, 0.85f),
        Streak(0.33f, 12f, col(1), 0.40f, 1.0f),
        Streak(0.41f, 6f, col(2), 0.10f, 0.70f),
        Streak(0.48f, 22f, col(0), 0.30f, 0.90f),
        Streak(0.56f, 10f, col(1), 0.15f, 0.80f),
        Streak(0.63f, 16f, col(2), 0.25f, 1.0f),
        Streak(0.71f, 8f, col(0), 0.05f, 0.75f),
        Streak(0.78f, 24f, col(1), 0.20f, 0.95f),
        Streak(0.85f, 12f, col(2), 0.40f, 1.0f),
        Streak(0.92f, 18f, col(0), 0.10f, 0.90f)
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        setBackgroundColor(com.mytv.player.data.Themes.current.bg)
    }

    // نرسم الخطوط مرة وحدة في صورة صغيرة (ربع الحجم) ونكبّرها — بدل رسم توهج بالمعالج
    // على كامل الشاشة في كل مرة (كان ثقيل جداً على الأجهزة الضعيفة وشاشات 4K)
    private val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = android.graphics.Rect()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val bmp = cached(width, height) ?: return
        dst.set(0, 0, width, height)
        canvas.drawBitmap(bmp, null, dst, drawPaint)
    }

    private fun cached(w: Int, h: Int): android.graphics.Bitmap? {
        val t = com.mytv.player.data.Themes.current
        val key = "$w|$h|${t.bg}|${t.bgEnd}|${t.streaks.joinToString()}"
        cache?.let { (k, b) -> if (k == key && !b.isRecycled) return b }
        val scale = 4
        val bw = (w / scale).coerceAtLeast(1)
        val bh = (h / scale).coerceAtLeast(1)
        val b = runCatching { android.graphics.Bitmap.createBitmap(bw, bh, android.graphics.Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
        val c = Canvas(b)
        c.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, 0f, bh.toFloat(), t.bg, t.bgEnd, Shader.TileMode.CLAMP) })
        val d = resources.displayMetrics.density / scale
        paint.maskFilter = BlurMaskFilter((14f * d).coerceAtLeast(1f), BlurMaskFilter.Blur.NORMAL)
        for (st in streaks) {
            val x = st.x * bw
            val top = st.top * bh
            val bottom = st.bottom * bh
            paint.shader = LinearGradient(0f, top, 0f, bottom,
                intArrayOf(Color.TRANSPARENT, st.color, Color.TRANSPARENT), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(x, top, x + (st.w * d).coerceAtLeast(1f), bottom, paint)
        }
        cache = key to b
        return b
    }

    companion object {
        /** صورة وحدة مشتركة لكل الشاشات (نفس الحجم والثيم) */
        @Volatile private var cache: Pair<String, android.graphics.Bitmap>? = null
    }
}
