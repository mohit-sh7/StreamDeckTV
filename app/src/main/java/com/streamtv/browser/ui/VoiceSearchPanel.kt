package com.streamtv.browser.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import java.util.Locale
import kotlin.math.sin

/**
 * Native Kotlin voice search panel styled after the StreamDeckTV Voice search mockup:
 * - Rounded dark pill card (600dp wide, 44dp corners) dropping from the top over a 60% dim scrim.
 * - Uses SpringAnimation (androidx.dynamicanimation) when system animations are enabled.
 * - Uses SpeechRecognizer with live RMS-reactive 9-bar waveform and partial results.
 * - States: Listening, I heard, Searching, Didn't catch that (with Retry).
 * - Back cancels and restores previous focus.
 */
class VoiceSearchPanel(
    private val activity: Activity,
    private val host: ViewGroup,
    private val onQuerySubmitted: (String) -> Unit,
    private val onFallbackSystemOrKeyboard: () -> Unit,
    private val onDismissed: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val density = activity.resources.displayMetrics.density
    private var recognizer: SpeechRecognizer? = null
    private var overlayView: FrameLayout? = null
    private var panelView: LinearLayout? = null
    private var statusLabel: TextView? = null
    private var mainText: TextView? = null
    private var retryButton: TextView? = null
    private var waveBars: List<View> = emptyList()
    private var phase = 0.0
    private var dismissed = false
    private var isShowingFlag = false

    val isShowing: Boolean get() = isShowingFlag

    private fun dp(v: Int): Int = (v * density).toInt()

    fun show() {
        if (isShowingFlag) return
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            onFallbackSystemOrKeyboard()
            return
        }
        isShowingFlag = true
        dismissed = false

        val reduced = FocusRingView.reducedMotion(activity)
        val root = FrameLayout(activity).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.argb(153, 0, 0, 0)) // rgba(0,0,0,0.6)
            isClickable = true
            isFocusable = true
            elevation = 40f * density
            alpha = if (reduced) 1f else 0f
            setOnClickListener { cancel() }
        }

        val screenW = activity.resources.displayMetrics.widthPixels
        val panelW = minOf(dp(600), (screenW * 0.9f).toInt())

        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(22), dp(24), dp(20))
            minimumHeight = dp(220)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 44f * density
                setColor(Color.BLACK)
                setStroke(dp(1), Color.parseColor("#2B3440"))
            }
            layoutParams = FrameLayout.LayoutParams(
                panelW,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = dp(20)
            }
            isClickable = true
            translationY = if (reduced) 0f else -260f * density
        }

        // 9-bar RMS-reactive waveform
        val barColors = listOf(
            "#5EE7FF", "#4FC3FF", "#7AA2FF", "#9D86FF", "#C277FF",
            "#FF6FD1", "#FF6F91", "#FF8A65", "#FFB84D"
        )
        val waveRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(56)
            ).apply { bottomMargin = dp(14) }
        }
        waveBars = barColors.mapIndexed { idx, hex ->
            View(activity).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 9f * density
                    setColor(Color.parseColor(hex))
                }
                layoutParams = LinearLayout.LayoutParams(dp(7), dp(if (reduced) 28 else 14)).apply {
                    marginEnd = if (idx < barColors.lastIndex) dp(7) else 0
                }
                waveRow.addView(this)
            }
        }
        panel.addView(waveRow)

        statusLabel = TextView(activity).apply {
            text = "Listening…"
            textSize = 15f
            setTextColor(Color.parseColor("#A9B4C2"))
            gravity = Gravity.CENTER
        }
        mainText = TextView(activity).apply {
            text = "Say a show, site or address"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 2
            setPadding(0, dp(6), 0, dp(10))
        }
        retryButton = TextView(activity).apply {
            text = "Retry"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.BLACK)
            gravity = Gravity.CENTER
            isFocusable = true
            isClickable = true
            visibility = View.GONE
            setPadding(dp(24), dp(8), dp(24), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 20f * density
                setColor(Color.parseColor("#5EE7FF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
            setOnClickListener { startListening() }
        }
        val hintTv = TextView(activity).apply {
            text = "Press Back to cancel"
            textSize = 13f
            setTextColor(Color.parseColor("#A9B4C2"))
            gravity = Gravity.CENTER
        }

        panel.addView(statusLabel)
        panel.addView(mainText)
        panel.addView(retryButton)
        panel.addView(hintTv)
        root.addView(panel)
        host.addView(root)
        overlayView = root
        panelView = panel

        if (!reduced) {
            root.animate().alpha(1f).setDuration(180).start()
            SpringAnimation(panel, DynamicAnimation.TRANSLATION_Y, 0f).apply {
                spring = SpringForce(0f).apply {
                    stiffness = SpringForce.STIFFNESS_LOW
                    dampingRatio = SpringForce.DAMPING_RATIO_MEDIUM_BOUNCY
                }
                start()
            }
        }

        startListening()
    }

    private fun startListening() {
        if (dismissed) return
        retryButton?.visibility = View.GONE
        statusLabel?.text = "Listening…"
        mainText?.text = "Say a show, site or address"
        updateWave(0f)

        destroyRecognizer()
        val sr = SpeechRecognizer.createSpeechRecognizer(activity)
        recognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) {
                if (!dismissed) updateWave(rmsdB)
            }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {
                if (!dismissed) updateWave(0f)
            }
            override fun onError(error: Int) {
                if (dismissed) return
                showErrorState()
            }
            override fun onResults(results: Bundle?) {
                if (dismissed) return
                val spoken = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (spoken.isEmpty()) {
                    showErrorState()
                    return
                }
                statusLabel?.text = "Searching…"
                mainText?.text = spoken
                updateWave(0f)
                handler.postDelayed({
                    if (!dismissed) {
                        dismissInternal(callDismissed = true)
                        onQuerySubmitted(spoken)
                    }
                }, 420L)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                if (dismissed) return
                val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.trim().orEmpty()
                if (partial.isNotEmpty()) {
                    statusLabel?.text = "I heard"
                    mainText?.text = "“$partial”"
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try {
            sr.startListening(intent)
        } catch (_: Exception) {
            dismissInternal(callDismissed = true)
            onFallbackSystemOrKeyboard()
        }
    }

    private fun showErrorState() {
        statusLabel?.text = "Didn't catch that"
        mainText?.text = "Try again or press Back"
        updateWave(0f)
        retryButton?.visibility = View.VISIBLE
        retryButton?.post { retryButton?.requestFocus() }
    }

    private fun updateWave(rmsdB: Float) {
        if (FocusRingView.reducedMotion(activity)) return
        val level = ((rmsdB + 2f) / 10f).coerceIn(0f, 1f)
        phase += 0.55
        waveBars.forEachIndexed { idx, bar ->
            val wave = 0.5 + 0.5 * sin(phase + idx * 0.72)
            val hDp = 10f + (42f * level * wave.toFloat())
            val lp = bar.layoutParams
            lp.height = dp(hDp.toInt())
            bar.layoutParams = lp
        }
    }

    fun cancel() {
        if (!isShowingFlag || dismissed) return
        dismissInternal(callDismissed = true)
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.stopListening()
            recognizer?.cancel()
            recognizer?.destroy()
        } catch (_: Exception) {
        }
        recognizer = null
    }

    private fun dismissInternal(callDismissed: Boolean) {
        if (dismissed) return
        dismissed = true
        isShowingFlag = false
        handler.removeCallbacksAndMessages(null)
        destroyRecognizer()

        val root = overlayView
        val panel = panelView
        overlayView = null
        panelView = null
        if (root == null) {
            if (callDismissed) onDismissed()
            return
        }
        val reduced = FocusRingView.reducedMotion(activity)
        if (reduced || panel == null) {
            host.removeView(root)
            if (callDismissed) onDismissed()
        } else {
            root.animate().alpha(0f).setDuration(150).withEndAction {
                host.removeView(root)
                if (callDismissed) onDismissed()
            }.start()
            SpringAnimation(panel, DynamicAnimation.TRANSLATION_Y, -260f * density).apply {
                spring = SpringForce(-260f * density).apply {
                    stiffness = SpringForce.STIFFNESS_MEDIUM
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY
                }
                start()
            }
        }
    }
}
