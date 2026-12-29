package com.streamtv.browser.browser

import org.json.JSONObject

/**
 * JNI bridge to brave/adblock-rust (v0.13.9, MPL-2.0).
 * Automatically falls back to the pure-Kotlin Brave-precedence engine when the native
 * .so has not been built for the current ABI.
 */
object AdBlockNativeBridge {

    data class NativeCheckResult(
        val matched: Boolean,
        val important: Boolean,
        val redirect: String
    )

    val isNativeLibraryLoaded: Boolean = try {
        System.loadLibrary("streamdeck_adblock")
        true
    } catch (_: Throwable) {
        false
    }

    @JvmStatic
    private external fun nativeCreateFromRules(rulesText: String): Long

    @JvmStatic
    private external fun nativeDeserialize(bytes: ByteArray): Long

    @JvmStatic
    private external fun nativeSerialize(handle: Long): ByteArray?

    @JvmStatic
    private external fun nativeCheckUrl(
        handle: Long,
        url: String,
        sourceUrl: String,
        requestType: String
    ): String?

    @JvmStatic
    private external fun nativeIsLoaded(handle: Long): Boolean

    @JvmStatic
    private external fun nativeDestroy(handle: Long)

    fun createFromRules(rulesText: String): Long {
        if (!isNativeLibraryLoaded) return 0L
        return try {
            nativeCreateFromRules(rulesText)
        } catch (_: Throwable) {
            0L
        }
    }

    fun deserialize(bytes: ByteArray): Long {
        if (!isNativeLibraryLoaded || bytes.isEmpty()) return 0L
        return try {
            nativeDeserialize(bytes)
        } catch (_: Throwable) {
            0L
        }
    }

    fun serialize(handle: Long): ByteArray? {
        if (!isNativeLibraryLoaded || handle == 0L) return null
        return try {
            nativeSerialize(handle)
        } catch (_: Throwable) {
            null
        }
    }

    fun checkUrl(handle: Long, url: String, sourceUrl: String, requestType: String): NativeCheckResult? {
        if (!isNativeLibraryLoaded || handle == 0L) return null
        return try {
            val raw = nativeCheckUrl(handle, url, sourceUrl, requestType) ?: return null
            val json = JSONObject(raw)
            NativeCheckResult(
                matched = json.optBoolean("matched", false),
                important = json.optBoolean("important", false),
                redirect = json.optString("redirect", "")
            )
        } catch (_: Throwable) {
            null
        }
    }

    fun destroy(handle: Long) {
        if (!isNativeLibraryLoaded || handle == 0L) return
        try {
            nativeDestroy(handle)
        } catch (_: Throwable) {
        }
    }
}
