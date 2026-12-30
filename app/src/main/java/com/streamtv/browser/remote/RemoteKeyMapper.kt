package com.streamtv.browser.remote

import android.view.KeyEvent

/**
 * Maps symbolic key names sent by the companion Phone-to-TV Remote web UI
 * to Android [KeyEvent] key codes. Returns null for unknown/unsupported keys.
 */
object RemoteKeyMapper {
    /** Translate a remote key token (e.g. "UP", "OK", "PLAY_PAUSE") to a KeyEvent code. */
    fun keyCode(keyName: String): Int? = when (keyName) {
        "UP" -> KeyEvent.KEYCODE_DPAD_UP
        "DOWN" -> KeyEvent.KEYCODE_DPAD_DOWN
        "LEFT" -> KeyEvent.KEYCODE_DPAD_LEFT
        "RIGHT" -> KeyEvent.KEYCODE_DPAD_RIGHT
        "OK" -> KeyEvent.KEYCODE_DPAD_CENTER
        "BACK" -> KeyEvent.KEYCODE_BACK
        "MENU" -> KeyEvent.KEYCODE_MENU
        "PLAY_PAUSE" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        else -> null
    }
}
