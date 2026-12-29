package com.streamtv.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.streamtv.browser.ui.ThemeManager
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-mdpi")
class ScreenshotTmpTest {

    private fun idle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))

    private fun settle() {
        repeat(4) { Thread.sleep(700); idle() }
    }

    private fun shot(a: MainActivity, name: String, view: View = a.window.decorView) {
        idle()
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val dir = File("build/screens").apply { mkdirs() }
        File(dir, "$name.jpg").outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }
    }

    private fun launch(theme: ThemeManager.UiTheme): MainActivity {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("streamdecktv_theme", 0).edit()
            .putString("ui_theme", theme.id).putBoolean("onboarding_done", true).commit()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().visible().get()
        settle()
        return activity
    }

    private fun log(line: String) {
        File("build/screens").mkdirs(); File("build/screens/focus.txt").appendText("NAV $line\n")
    }

    private fun moves(a: MainActivity, from: String) {
        val root = a.findViewById<View>(R.id.homeContent)
        val start = root.findViewWithTag<View>(from) ?: return log("$from missing")
        start.requestFocus()
        val dirs = listOf("U" to View.FOCUS_UP, "D" to View.FOCUS_DOWN, "L" to View.FOCUS_LEFT, "R" to View.FOCUS_RIGHT)
        log("$from " + dirs.joinToString(" ") { (n, d) -> "$n=${start.focusSearch(d)?.tag?.toString()?.take(30)}" })
    }

    @Test
    fun navigation() {
        for (theme in listOf(ThemeManager.UiTheme.GLASS, ThemeManager.UiTheme.DOT_STYLE, ThemeManager.UiTheme.SOFT_DARK, ThemeManager.UiTheme.BRUTALIST)) {
            val a = launch(theme)
            log("${theme.id} initial=${a.currentFocus?.tag}")
            val root = a.findViewById<View>(R.id.homeContent)
            val cards = mutableListOf<String>()
            fun walk(v: View) {
                (v.tag as? String)?.let { if (it.startsWith("bm:")) cards += it }
                if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(root)
            moves(a, "nav:FOR_YOU"); moves(a, "search"); moves(a, "engine:google")
            moves(a, cards[0]); moves(a, cards[1]); moves(a, "more:" + cards[1].removePrefix("bm:")); moves(a, "add")
            root.findViewWithTag<View>(cards[1]).requestFocus()
            settle()
            shot(a, "focus_${theme.id}")
            a.finish()
        }
    }

    @Test
    fun screens() {
        ThemeManager.UiTheme.values().forEach { theme ->
            val a = launch(theme)
            File("build/screens").mkdirs(); File("build/screens/focus.txt").appendText("${theme.id}=${a.currentFocus?.tag}\n")
            shot(a, "home_${theme.id}")
            a.finish()
        }
        for (theme in listOf(ThemeManager.UiTheme.GLASS, ThemeManager.UiTheme.BRUTALIST)) {
            val a = launch(theme)
            a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU))
            settle()
            shot(a, "toolbar_${theme.id}")
            a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MENU))
            a.findViewById<View>(R.id.homeContent).findViewWithTag<View>("nav:DESIGN").performClick()
            settle()
            shot(a, "design_${theme.id}")
            a.onBackPressed()
            a.findViewById<View>(R.id.homeContent).findViewWithTag<View>("nav:TABS").performClick()
            settle()
            shot(a, "tabs_${theme.id}")
            a.finish()
        }
    }
}
