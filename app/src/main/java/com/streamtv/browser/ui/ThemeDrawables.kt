package com.streamtv.browser.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * Card / button / panel surface: fill, solid or dotted or dashed border, the glass inner rim
 * and soft shadow, and the brutalist hard offset shadow. Shadows are drawn outside the bounds,
 * so parents must not clip children.
 */
class SurfaceDrawable(
    private val density: Float,
    private val radiusDp: Float,
    private val fillColor: Int,
    private val borderColor: Int,
    private val borderDp: Float,
    private val dashOnDp: Float = 0f,
    private val dashOffDp: Float = 0f,
    private val glass: Boolean = false,
    private val hardShadow: Boolean = false,
    private val gradientColors: IntArray? = null
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        val max = minOf(b.width(), b.height()) / 2f
        val r = (radiusDp * density).coerceAtMost(max)

        if (hardShadow) {
            val o = 4f * density
            paint.reset()
            paint.isAntiAlias = true
            paint.color = Color.BLACK
            rect.set(b.left + o, b.top + o, b.right + o, b.bottom + o)
            canvas.drawRoundRect(rect, r, r, paint)
        }
        if (glass) drawSoftShadow(canvas, b, r)

        rect.set(b)
        paint.reset()
        paint.isAntiAlias = true
        if (gradientColors != null) {
            // CSS linear-gradient(95deg, ...)
            paint.shader = LinearGradient(
                b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.top + b.width() * 0.087f,
                gradientColors, null, Shader.TileMode.CLAMP
            )
        } else {
            paint.color = fillColor
        }
        canvas.drawRoundRect(rect, r, r, paint)
        paint.shader = null

        val stroke = borderDp * density
        if (stroke > 0f && Color.alpha(borderColor) > 0) {
            paint.reset()
            paint.isAntiAlias = true
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = stroke
            paint.color = borderColor
            if (dashOnDp > 0f) {
                paint.pathEffect = DashPathEffect(floatArrayOf(dashOnDp * density, dashOffDp * density), 0f)
                if (dashOnDp < 1f) {
                    paint.strokeCap = Paint.Cap.ROUND
                }
            }
            rect.set(b)
            rect.inset(stroke / 2f, stroke / 2f)
            canvas.drawRoundRect(rect, r, r, paint)
        }

        if (glass) drawRim(canvas, b, r)
    }

    private fun drawSoftShadow(canvas: Canvas, b: Rect, r: Float) {
        // Approximates 0 10px 30px rgba(0,0,0,0.28) with layered strokes (no blur below API 28).
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.STROKE
        val step = 3f * density
        paint.strokeWidth = step
        for (i in 0 until 5) {
            paint.color = Color.argb(30 - i * 6, 0, 0, 0)
            val grow = step * i + step / 2f
            rect.set(b.left - grow, b.top - grow + 8f * density, b.right + grow, b.bottom + grow + 8f * density)
            canvas.drawRoundRect(rect, r + grow, r + grow, paint)
        }
    }

    private fun drawRim(canvas: Canvas, b: Rect, r: Float) {
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = density
        paint.shader = LinearGradient(
            b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
            intArrayOf(0x52FFFFFF, 0x00FFFFFF, 0x1FFFFFFF), null, Shader.TileMode.CLAMP
        )
        rect.set(b)
        rect.inset(1.5f * density, 1.5f * density)
        canvas.drawRoundRect(rect, r, r, paint)
        paint.shader = null
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** A radial glow. Positions are fractions of the bounds; [stop] is where it becomes transparent. */
data class Glow(val cx: Float, val cy: Float, val color: Int, val stop: Float)

/** Full-screen theme background: base colour or linear gradient, radial glows, optional dot grid. */
class BackdropDrawable(
    private val colors: IntArray,
    private val glows: List<Glow> = emptyList(),
    private val dotColor: Int = 0,
    private val dotSpacingPx: Float = 0f
) : Drawable() {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var dotPaint: Paint? = null

    override fun onBoundsChange(bounds: Rect) {
        if (dotSpacingPx >= 2f) {
            val step = dotSpacingPx.toInt()
            val tile = Bitmap.createBitmap(step, step, Bitmap.Config.ARGB_8888)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = dotColor }
            Canvas(tile).drawCircle(step / 2f, step / 2f, step / 16f, p)
            dotPaint = Paint().apply {
                shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            }
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        paint.shader = null
        if (colors.size == 1) {
            paint.color = colors[0]
        } else {
            paint.shader = LinearGradient(
                b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
                colors, null, Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(b, paint)

        glows.forEach { g ->
            val cx = b.left + b.width() * g.cx
            val cy = b.top + b.height() * g.cy
            // CSS "farthest-corner" radius, scaled by the transparent stop.
            val dx = maxOf(cx - b.left, b.right - cx)
            val dy = maxOf(cy - b.top, b.bottom - cy)
            val radius = (kotlin.math.hypot(dx, dy) * g.stop).coerceAtLeast(1f)
            paint.color = Color.BLACK
            paint.shader = RadialGradient(cx, cy, radius, g.color, g.color and 0x00FFFFFF, Shader.TileMode.CLAMP)
            canvas.drawRect(b, paint)
        }
        dotPaint?.let { canvas.drawRect(b, it) }
    }

    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: ColorFilter?) = Unit

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
