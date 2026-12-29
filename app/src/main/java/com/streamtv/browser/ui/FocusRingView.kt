package com.streamtv.browser.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.webkit.WebView
import android.widget.ScrollView
import androidx.recyclerview.widget.RecyclerView

/**
 * One overlay per window that draws the TV focus ring (accent ring, glow, drop shadow) around
 * whichever view has focus, and lifts that view (1.03x scale, raised z). Drawing above the whole
 * window means no scroll view or list can ever clip the ring.
 */
class FocusRingView private constructor(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private val lastRect = RectF()
    private val location = IntArray(2)
    private val ownLocation = IntArray(2)
    private var target: View? = null

    var accentColor: Int = Color.WHITE
        set(value) {
            field = value
            invalidate()
        }
    var cornerRadiusDp: Float = 16f

    private val focusListener = ViewTreeObserver.OnGlobalFocusChangeListener { old, new ->
        if (old != null && old === target) lift(old, false)
        target = new?.takeIf { isRingTarget(it) }
        target?.let { lift(it, true) }
        invalidate()
    }

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        if (computeRect(rect) != !lastRect.isEmpty || rect != lastRect) invalidate()
        true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalFocusChangeListener(focusListener)
        viewTreeObserver.addOnPreDrawListener(preDrawListener)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnGlobalFocusChangeListener(focusListener)
        viewTreeObserver.removeOnPreDrawListener(preDrawListener)
        super.onDetachedFromWindow()
    }

    private fun isRingTarget(v: View): Boolean =
        v !is WebView && v !is RecyclerView && v !is ScrollView && v.getTag(TAG_NO_RING_ID) != true

    private fun lift(v: View, focused: Boolean) {
        // Full-width rows would overflow the screen if scaled.
        val scale = if (focused && v.width < rootView.width * 0.8f) 1.03f else 1f
        val z = if (focused) 8f * density else 0f
        v.animate().cancel()
        if (reducedMotion(context)) {
            v.translationZ = z
        } else {
            v.animate().scaleX(scale).scaleY(scale).translationZ(z).setDuration(120).start()
        }
    }

    private fun computeRect(out: RectF): Boolean {
        val v = target
        if (v == null || !v.isFocused || !v.isShown || v.width == 0 || v.width >= width && v.height >= height) {
            out.setEmpty()
            return false
        }
        v.getLocationInWindow(location)
        getLocationInWindow(ownLocation)
        val left = (location[0] - ownLocation[0]).toFloat()
        val top = (location[1] - ownLocation[1]).toFloat()
        out.set(left, top, left + v.width * v.scaleX, top + v.height * v.scaleY)
        return true
    }

    override fun onDraw(canvas: Canvas) {
        if (!computeRect(rect)) {
            lastRect.setEmpty()
            return
        }
        lastRect.set(rect)
        val offset = 3f * density
        val ring = 3.5f * density
        val radius = minOf(cornerRadiusDp * density, rect.height() / 2f)

        fun stroke(inflate: Float, width: Float, color: Int, dy: Float = 0f) {
            paint.strokeWidth = width
            paint.color = color
            val r = if (radius > 0f) radius + inflate else 0f
            canvas.drawRoundRect(
                rect.left - inflate, rect.top - inflate + dy,
                rect.right + inflate, rect.bottom + inflate + dy, r, r, paint
            )
        }

        // Drop shadow, then the 6dp glow (~26% accent), then the crisp ring.
        stroke(offset + ring + 2f * density, 6f * density, Color.argb(70, 0, 0, 0), 4f * density)
        val glow = (accentColor and 0x00FFFFFF) or (66 shl 24)
        stroke(offset + ring + 3f * density, 6f * density, glow)
        stroke(offset + ring / 2f, ring, accentColor)
    }

    companion object {
        private val TAG_NO_RING_ID = com.streamtv.browser.R.id.tag_no_focus_ring

        /** Adds (or returns) the ring overlay for [window]. Works for the activity and dialogs. */
        fun attach(window: Window, accentColor: Int, cornerDp: Float): FocusRingView {
            val decor = window.decorView as ViewGroup
            val existing = (0 until decor.childCount)
                .map { decor.getChildAt(it) }
                .filterIsInstance<FocusRingView>()
                .firstOrNull()
            val ring = existing ?: FocusRingView(decor.context).also {
                it.isFocusable = false
                it.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                decor.addView(
                    it,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                )
            }
            ring.accentColor = accentColor
            ring.cornerRadiusDp = cornerDp
            return ring
        }

        fun excludeFromRing(v: View) = v.setTag(TAG_NO_RING_ID, true)

        /** True when the system "remove animations" setting is on. */
        fun reducedMotion(context: Context): Boolean = Settings.Global.getFloat(
            context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f
        ) == 0f
    }
}
