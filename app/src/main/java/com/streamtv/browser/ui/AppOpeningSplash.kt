package com.streamtv.browser.ui

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout

/**
 * Native Kotlin "App opening" splash overlay shown on cold start / restart
 * (when onboarding is already completed). Does not touch welcome.html.
 *
 * Matches the provided App opening design:
 * - Black backdrop with top blue radial glow (#0A63E0 @ 28%)
 * - 144dp rounded squircle (#8BE3FF -> #00A8F0 -> #0A63E0) with pop/settle animation
 * - Three sequential white wind-stroke paths drawn via PathMeasure
 * - #64D2FF loading spinner fading in at 2.2s
 */
object AppOpeningSplash {

    fun showIfEligible(activity: Activity, host: ViewGroup, onFinished: (() -> Unit)? = null) {
        val reduced = FocusRingView.reducedMotion(activity)
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val root = FrameLayout(activity).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            elevation = 80f * density
            isClickable = true
            isFocusable = true
            background = object : android.graphics.drawable.Drawable() {
                private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                override fun draw(canvas: Canvas) {
                    val b = bounds
                    val w = b.width().toFloat()
                    val h = b.height().toFloat()
                    paint.shader = null
                    paint.color = Color.BLACK
                    canvas.drawRect(b, paint)
                    if (w > 0f && h > 0f) {
                        paint.shader = RadialGradient(
                            b.left + w * 0.5f,
                            b.top.toFloat(),
                            maxOf(w * 0.6f, h * 0.5f),
                            Color.argb(71, 10, 99, 224),
                            Color.TRANSPARENT,
                            Shader.TileMode.CLAMP
                        )
                        canvas.drawRect(b, paint)
                        paint.shader = null
                    }
                }
                override fun setAlpha(alpha: Int) { paint.alpha = alpha }
                override fun setColorFilter(cf: android.graphics.ColorFilter?) { paint.colorFilter = cf }
                @Deprecated("Deprecated in Java")
                override fun getOpacity(): Int = android.graphics.PixelFormat.OPAQUE
            }
        }

        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }

        val logoView = OpeningLogoView(activity, reduced).apply {
            layoutParams = LinearLayout.LayoutParams(dp(144), dp(144)).apply {
                bottomMargin = dp(48)
            }
        }
        val spinner = SpinnerRingView(activity, reduced).apply {
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
            alpha = if (reduced) 1f else 0f
        }

        col.addView(logoView)
        col.addView(spinner)
        root.addView(col)
        host.addView(root)

        if (reduced) {
            root.postDelayed({
                host.removeView(root)
                onFinished?.invoke()
            }, 650L)
            return
        }

        // Icon pop/settle (2.4s cubic-bezier(0.65,0,0.2,1))
        logoView.alpha = 0f
        logoView.scaleX = 0.8f
        logoView.scaleY = 0.8f
        logoView.translationY = 44f * density

        val popAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2400L
            interpolator = PathInterpolator(0.65f, 0f, 0.2f, 1f)
            addUpdateListener { va ->
                val t = va.animatedValue as Float
                when {
                    t < 0.2f -> {
                        val k = t / 0.2f
                        logoView.alpha = k
                        logoView.scaleX = 0.8f + (1.1f * k)
                        logoView.scaleY = 0.8f + (1.1f * k)
                        logoView.translationY = 44f * density
                    }
                    t < 0.7f -> {
                        val k = (t - 0.2f) / 0.5f
                        logoView.alpha = 1f
                        logoView.scaleX = 1.9f - (0.05f * k)
                        logoView.scaleY = 1.9f - (0.05f * k)
                        logoView.translationY = 44f * density
                    }
                    else -> {
                        val k = (t - 0.7f) / 0.3f
                        logoView.alpha = 1f
                        logoView.scaleX = 1.85f - (0.85f * k)
                        logoView.scaleY = 1.85f - (0.85f * k)
                        logoView.translationY = 44f * density * (1f - k)
                    }
                }
            }
        }
        popAnim.start()
        logoView.startStrokeDraw()

        // Fade in spinner at 2.2s
        spinner.animate().alpha(1f).setStartDelay(2200L).setDuration(500L).start()
        spinner.startSpin()

        // Dismiss smoothly at 2.9s
        root.postDelayed({
            root.animate().alpha(0f).setDuration(260L).withEndAction {
                logoView.stop()
                spinner.stop()
                host.removeView(root)
                onFinished?.invoke()
            }.start()
        }, 2900L)
    }

    private class OpeningLogoView(context: Context, reduced: Boolean) : View(context) {
        private val density = resources.displayMetrics.density
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
            color = Color.argb(153, 255, 255, 255)
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(115, 0, 150, 255)
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val progress = floatArrayOf(
            if (reduced) 1f else 0f,
            if (reduced) 1f else 0f,
            if (reduced) 1f else 0f
        )
        private val animators = mutableListOf<ValueAnimator>()
        private val tempPath = Path()
        private val basePaths = listOf(
            // M12 40 h62 c22 0 20 -28 2 -22
            Path().apply { moveTo(12f, 40f); rLineTo(62f, 0f); rCubicTo(22f, 0f, 20f, -28f, 2f, -22f) },
            // M12 60 h82
            Path().apply { moveTo(12f, 60f); rLineTo(82f, 0f) },
            // M12 80 h52 c22 0 20 28 2 22
            Path().apply { moveTo(12f, 80f); rLineTo(52f, 0f); rCubicTo(22f, 0f, 20f, 28f, 2f, 22f) }
        )

        fun startStrokeDraw() {
            val delays = longArrayOf(500L, 700L, 900L)
            for (i in 0..2) {
                val a = ValueAnimator.ofFloat(0f, 1f).apply {
                    startDelay = delays[i]
                    duration = 900L
                    interpolator = DecelerateInterpolator()
                    addUpdateListener {
                        progress[i] = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
                animators.add(a)
            }
        }

        fun stop() {
            animators.forEach { it.cancel() }
            animators.clear()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val radius = w * 0.25f
            val rect = RectF(0f, 0f, w, h)

            bgPaint.shader = LinearGradient(
                0f, 0f, w * 0.6f, h,
                intArrayOf(
                    Color.parseColor("#8BE3FF"),
                    Color.parseColor("#00A8F0"),
                    Color.parseColor("#0A63E0")
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRoundRect(rect, radius, radius, bgPaint)
            canvas.drawRoundRect(RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f), radius, radius, rimPaint)

            // Draw the 3 SVG wind paths scaled to fit 107x107 inside 144x144
            val svgW = 110f
            val svgH = 120f
            val scale = (w * 0.74f) / svgW
            val dx = (w - svgW * scale) / 2f
            val dy = (h - svgH * scale) / 2f
            strokePaint.strokeWidth = 8f * scale

            canvas.save()
            canvas.translate(dx, dy)
            canvas.scale(scale, scale)
            for (i in basePaths.indices) {
                val p = progress[i]
                if (p <= 0f) continue
                val pm = PathMeasure(basePaths[i], false)
                tempPath.reset()
                pm.getSegment(0f, pm.length * p, tempPath, true)
                canvas.drawPath(tempPath, strokePaint)
            }
            canvas.restore()
        }
    }

    private class SpinnerRingView(context: Context, reduced: Boolean) : View(context) {
        private val density = resources.displayMetrics.density
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f * density
            color = Color.argb(46, 255, 255, 255)
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 5f * density
            strokeCap = Paint.Cap.ROUND
            color = Color.parseColor("#64D2FF")
        }
        private var angle = 0f
        private var spinAnim: ValueAnimator? = null

        init {
            if (reduced) angle = 45f
        }

        fun startSpin() {
            spinAnim?.cancel()
            spinAnim = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 900L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    angle = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun stop() {
            spinAnim?.cancel()
            spinAnim = null
        }

        override fun onDraw(canvas: Canvas) {
            val pad = 3f * density
            val rect = RectF(pad, pad, width - pad, height - pad)
            canvas.drawArc(rect, 0f, 360f, false, trackPaint)
            canvas.drawArc(rect, angle - 90f, 95f, false, arcPaint)
        }
    }
}
