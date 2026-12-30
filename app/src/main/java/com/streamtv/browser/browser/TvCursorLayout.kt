package com.streamtv.browser.browser

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import kotlin.math.min

/**
 * Wraps a WebView container to provide a smooth D-pad controlled virtual mouse cursor
 * for Android TV remotes, with edge auto-scrolling and click dispatch.
 */
class TvCursorLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    var cursorEnabled: Boolean = true
        set(value) {
            field = value
            invalidate()
        }

    var onTopEdgeReached: (() -> Unit)? = null
    var targetWebViewProvider: (() -> WebView?)? = null

    private var cursorX = 0f
    private var cursorY = 0f
    private var initialized = false

    private var speedMultiplier = 1f
    private var lastMoveTime = 0L
    private val activeDirections = mutableSetOf<Int>()
    private val handler = Handler(Looper.getMainLooper())

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FF2D2D")
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 0, 0, 0)
        style = Paint.Style.FILL
    }

    /**
     * Accelerating 60fps cursor loop active while one or more D-pad directions
     * are held down; resets multiplier when all directional keys are released.
     */
    private val moveRunnable = object : Runnable {
        override fun run() {
            if (activeDirections.isEmpty() || !cursorEnabled) return
            val now = SystemClock.uptimeMillis()
            // Ramp speed smoothly after 220ms of sustained hold for large TV screens
            if (now - lastMoveTime > 220) {
                speedMultiplier = min(speedMultiplier + 0.35f, 3.6f)
            }
            val step = BASE_STEP * speedMultiplier
            var dx = 0f
            var dy = 0f
            if (KeyEvent.KEYCODE_DPAD_LEFT in activeDirections) dx -= step
            if (KeyEvent.KEYCODE_DPAD_RIGHT in activeDirections) dx += step
            if (KeyEvent.KEYCODE_DPAD_UP in activeDirections) dy -= step
            if (KeyEvent.KEYCODE_DPAD_DOWN in activeDirections) dy += step

            moveCursorBy(dx, dy)
            handler.postDelayed(this, 16L)
        }
    }

    init {
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!initialized && w > 0 && h > 0) {
            cursorX = w / 2f
            cursorY = h / 2f
            initialized = true
        } else if (w > 0 && h > 0) {
            cursorX = cursorX.coerceIn(0f, w.toFloat())
            cursorY = cursorY.coerceIn(0f, h.toFloat())
        }
    }

    /**
     * Consumes D-pad directional keys to drive the virtual pointer when cursor mode
     * is active. Pressing Up at the very top edge notifies [onTopEdgeReached] so the
     * floating toolbar can slide in.
     */
    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (!cursorEnabled || !hasVisibleWebView()) return false

        val keyCode = event.keyCode
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP && cursorY <= 4f) {
                        activeDirections.clear()
                        handler.removeCallbacks(moveRunnable)
                        onTopEdgeReached?.invoke()
                        return true
                    }
                    if (activeDirections.add(keyCode)) {
                        lastMoveTime = SystemClock.uptimeMillis()
                        speedMultiplier = 1f
                        handler.removeCallbacks(moveRunnable)
                        moveRunnable.run()
                    }
                } else if (event.action == KeyEvent.ACTION_UP) {
                    activeDirections.remove(keyCode)
                    if (activeDirections.isEmpty()) {
                        speedMultiplier = 1f
                        handler.removeCallbacks(moveRunnable)
                    }
                }
                return true
            }

            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER -> {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    dispatchClickAtCursor()
                }
                return true
            }
        }
        return false
    }

    fun nudgeFromRemote(keyCode: Int): Boolean {
        if (!cursorEnabled || !hasVisibleWebView()) return false
        if (keyCode == KeyEvent.KEYCODE_DPAD_UP && cursorY <= 4f) {
            onTopEdgeReached?.invoke()
            return true
        }
        val dx = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> -PHONE_REMOTE_STEP
            KeyEvent.KEYCODE_DPAD_RIGHT -> PHONE_REMOTE_STEP
            else -> 0f
        }
        val dy = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> -PHONE_REMOTE_STEP
            KeyEvent.KEYCODE_DPAD_DOWN -> PHONE_REMOTE_STEP
            else -> 0f
        }
        if (dx == 0f && dy == 0f) return false
        moveCursorBy(dx, dy)
        return true
    }

    /** Phone touchpad input. */
    fun moveFromRemote(dx: Float, dy: Float) {
        if (!cursorEnabled || !hasVisibleWebView()) return
        val limit = width.toFloat()
        moveCursorBy(dx.coerceIn(-limit, limit), dy.coerceIn(-limit, limit))
    }

    fun clickFromRemote() {
        if (cursorEnabled && hasVisibleWebView()) dispatchClickAtCursor()
    }

    fun longPressFromRemote() {
        if (!cursorEnabled || !hasVisibleWebView()) return
        val webView = targetWebViewProvider?.invoke() ?: return
        val downTime = SystemClock.uptimeMillis()
        val x = cursorX
        val y = cursorY
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        webView.dispatchTouchEvent(down)
        down.recycle()
        handler.postDelayed({
            val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0)
            webView.dispatchTouchEvent(up)
            up.recycle()
        }, 700L)
    }

    private fun hasVisibleWebView(): Boolean {
        val wv = targetWebViewProvider?.invoke() ?: return false
        return wv.visibility == View.VISIBLE
    }

    private fun moveCursorBy(dx: Float, dy: Float) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val prevY = cursorY
        cursorX = (cursorX + dx).coerceIn(0f, w - 2f)
        cursorY = (cursorY + dy).coerceIn(0f, h - 2f)

        val webView = targetWebViewProvider?.invoke()
        if (webView != null && webView.visibility == View.VISIBLE) {
            val edgeMargin = 48f
            if (cursorY >= h - edgeMargin && dy > 0f) {
                webView.scrollBy(0, (dy * 2.2f).toInt().coerceAtLeast(18))
            } else if (cursorY <= edgeMargin && prevY <= edgeMargin && dy < 0f && webView.scrollY > 0) {
                webView.scrollBy(0, (dy * 2.2f).toInt().coerceAtMost(-18))
            } else if (cursorY <= 2f && dy < 0f && webView.scrollY == 0) {
                activeDirections.clear()
                handler.removeCallbacks(moveRunnable)
                onTopEdgeReached?.invoke()
            }
        }
        invalidate()
    }

    private fun dispatchClickAtCursor() {
        val webView = targetWebViewProvider?.invoke() ?: return
        val downTime = SystemClock.uptimeMillis()
        val downEvent = MotionEvent.obtain(
            downTime, downTime, MotionEvent.ACTION_DOWN, cursorX, cursorY, 0
        )
        val upEvent = MotionEvent.obtain(
            downTime, downTime + 45, MotionEvent.ACTION_UP, cursorX, cursorY, 0
        )
        webView.dispatchTouchEvent(downEvent)
        webView.dispatchTouchEvent(upEvent)
        downEvent.recycle()
        upEvent.recycle()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (cursorEnabled && hasVisibleWebView() && initialized) {
            val radius = 14f
            canvas.drawCircle(cursorX + 2f, cursorY + 3f, radius + 2f, shadowPaint)
            canvas.drawCircle(cursorX, cursorY, radius, fillPaint)
            canvas.drawCircle(cursorX, cursorY, radius, strokePaint)
        }
    }

    companion object {
        private const val BASE_STEP = 11f
        private const val PHONE_REMOTE_STEP = 80f
    }
}
