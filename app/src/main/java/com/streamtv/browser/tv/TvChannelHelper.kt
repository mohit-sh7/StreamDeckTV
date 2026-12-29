package com.streamtv.browser.tv

import android.content.ContentUris
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.tvprovider.media.tv.Channel
import androidx.tvprovider.media.tv.ChannelLogoUtils
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import com.streamtv.browser.MainActivity
import com.streamtv.browser.R
import com.streamtv.browser.model.Bookmark
import com.streamtv.browser.model.InstalledApp
import java.util.concurrent.Executors

/**
 * Publishes bookmarks and installed apps to a single Android TV Home Screen Preview Channel
 * on Android 8.0+ (API 26+). Safely no-ops on devices without TV channel support.
 */
object TvChannelHelper {

    const val EXTRA_APP_MODE = "streamdeck_app_mode"
    const val EXTRA_APP_TITLE = "streamdeck_app_title"
    const val META_TARGET_URL = "streamdeck.target_url"

    private const val PREFS_NAME = "streamdecktv_channel"
    private const val KEY_CHANNEL_ID = "preview_channel_id"
    private val executor = Executors.newSingleThreadExecutor()

    fun syncChannelPrograms(
        context: Context,
        bookmarks: List<Bookmark>,
        installedApps: List<InstalledApp>
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val appContext = context.applicationContext
        executor.execute {
            try {
                val channelId = ensureChannel(appContext)
                if (channelId <= 0L) return@execute

                val programsUri = TvContractCompat.buildPreviewProgramsUriForChannel(channelId)
                appContext.contentResolver.delete(programsUri, null, null)

                // Add installed apps first (open directly in full-screen App Mode)
                installedApps.forEach { app ->
                    insertProgram(appContext, channelId, app.title, app.url, app.iconUrl, isApp = true)
                }

                // Add bookmarks (open in browser)
                bookmarks.forEach { bm ->
                    insertProgram(appContext, channelId, bm.title, bm.url, null, isApp = false)
                }
            } catch (_: Throwable) {
                // Device/launcher does not support TV preview channels; fail silently.
            }
        }
    }

    private fun ensureChannel(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedId = prefs.getLong(KEY_CHANNEL_ID, -1L)
        if (savedId > 0L) {
            val channelUri = TvContractCompat.buildChannelUri(savedId)
            val exists = try {
                context.contentResolver.query(
                    channelUri,
                    arrayOf(TvContractCompat.Channels._ID),
                    null,
                    null,
                    null
                )?.use { it.moveToFirst() } ?: false
            } catch (_: Throwable) {
                false
            }
            if (exists) return savedId
        }

        val builder = Channel.Builder()
            .setType(TvContractCompat.Channels.TYPE_PREVIEW)
            .setDisplayName("StreamDeckTV")
            .setAppLinkIntentUri(Uri.parse("streamdecktv://home"))

        val insertedUri = context.contentResolver.insert(
            TvContractCompat.Channels.CONTENT_URI,
            builder.build().toContentValues()
        ) ?: return -1L

        val channelId = ContentUris.parseId(insertedUri)
        if (channelId > 0L) {
            prefs.edit().putLong(KEY_CHANNEL_ID, channelId).apply()
            try {
                val drawable = ContextCompat.getDrawable(context, R.drawable.ic_streamdeck_logo)
                    ?: ContextCompat.getDrawable(context, R.mipmap.ic_launcher)
                if (drawable != null) {
                    val logo = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(logo)
                    drawable.setBounds(0, 0, canvas.width, canvas.height)
                    drawable.draw(canvas)
                    ChannelLogoUtils.storeChannelLogo(context, channelId, logo)
                }
            } catch (_: Throwable) {
            }
            try {
                TvContractCompat.requestChannelBrowsable(context, channelId)
            } catch (_: Throwable) {
            }
        }
        return channelId
    }

    @SuppressLint("RestrictedApi")
    private fun insertProgram(
        context: Context,
        channelId: Long,
        title: String,
        url: String,
        preferredIconUrl: String?,
        isApp: Boolean
    ) {
        val host = try {
            Uri.parse(url).host?.lowercase() ?: ""
        } catch (_: Exception) {
            ""
        }
        val scheme = if (url.startsWith("http://", ignoreCase = true)) "http" else "https"
        val posterUrl = preferredIconUrl?.takeIf { it.isNotBlank() }
            ?: if (host.isNotBlank()) "$scheme://$host/favicon.ico" else null

        val explicitIntent = Intent(context, MainActivity::class.java).apply {
            setPackage(context.packageName)
            action = Intent.ACTION_VIEW
            data = Uri.parse(url)
            putExtra(EXTRA_APP_MODE, isApp)
            putExtra(EXTRA_APP_TITLE, title)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

        val builder = PreviewProgram.Builder()
            .setChannelId(channelId)
            .setType(TvContractCompat.PreviewPrograms.TYPE_CLIP)
            .setPosterArtAspectRatio(TvContractCompat.PreviewPrograms.ASPECT_RATIO_1_1)
            .setTitle(title)
            .setDescription(if (isApp) "Installed App • $host" else host.ifBlank { url })
            .setIntent(explicitIntent)

        if (!posterUrl.isNullOrBlank()) {
            builder.setPosterArtUri(Uri.parse(posterUrl))
        }

        context.contentResolver.insert(
            TvContractCompat.PreviewPrograms.CONTENT_URI,
            builder.build().toContentValues()
        )
    }
}
