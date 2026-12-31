package com.streamtv.browser.update

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Native 3-screen TV App Updater matching StreamDeckTV App Update mockup:
 *   Screen 1 (Update):  "Update available", real version/size/notes, Update now / Later
 *   Screen 2 (Install): "Updating StreamDeckTV", live download % & progress bar (or Retry / Later on failure)
 *   Screen 3 (Restart): Shown on next launch after Android completes self-update install
 */
object AppUpdater {

    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/mohit-sh7/StreamDeckTV/releases/latest"
    private const val ASSET_NAME = "app-release.apk"
    private const val UPDATES_DIR = "updates"
    private const val PREFS_NAME = "streamdeck_updater"
    private const val KEY_PENDING_RESTART_VER = "pending_restart_version"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 20_000

    private val executor = Executors.newSingleThreadExecutor()

    data class UpdateInfo(
        val versionName: String,
        val apkDownloadUrl: String,
        val sizeBytes: Long = 0L,
        val releaseNotes: List<String> = emptyList()
    )

    /**
     * Checks GitHub Releases off the main thread. If a previous self-update just
     * completed (detected via [KEY_PENDING_RESTART_VER]), displays Screen 3
     * ("Update complete") on launch before checking for newer versions.
     */
    fun checkForUpdate(
        activity: Activity,
        dialogThemeRes: Int
    ) {
        val currentVersion = getInstalledVersionName(activity)
        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val pendingVer = prefs.getString(KEY_PENDING_RESTART_VER, null)
        if (!pendingVer.isNullOrBlank() && !isNewerVersion(pendingVer, currentVersion)) {
            // Android closed the app during self-update; show Screen 3 ("Update complete") on next launch
            prefs.edit().remove(KEY_PENDING_RESTART_VER).apply()
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    showRestartCompleteDialog(activity, currentVersion, dialogThemeRes)
                }
            }
            return
        }

        executor.execute {
            val info = fetchLatestUpdate(currentVersion) ?: return@execute
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                showUpdateAvailableDialog(activity, info, dialogThemeRes)
            }
        }
    }

    private fun getInstalledVersionName(activity: Activity): String {
        return try {
            @Suppress("DEPRECATION")
            activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "0.0.0"
        } catch (_: Exception) {
            "0.0.0"
        }
    }

    private fun fetchLatestUpdate(currentVersion: String): UpdateInfo? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "StreamDeckTV-Updater")
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseReleaseJson(body, currentVersion)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /**
     * Parses a GitHub Release JSON payload and returns [UpdateInfo] only when
     * `tag_name` is numerically newer than [currentVersion] and an asset named
     * [ASSET_NAME] is attached. Exposed as `internal` for unit testing.
     */
    internal fun parseReleaseJson(jsonText: String, currentVersion: String): UpdateInfo? {
        return try {
            val root = JSONObject(jsonText)
            val tag = root.optString("tag_name", "").trim()
            val cleanRemote = tag.removePrefix("v").removePrefix("V").trim()
            if (cleanRemote.isEmpty() || !isNewerVersion(cleanRemote, currentVersion)) return null
            val assets = root.optJSONArray("assets") ?: return null
            var downloadUrl: String? = null
            var sizeBytes = 0L
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (asset.optString("name", "") == ASSET_NAME) {
                    val candidate = asset.optString("browser_download_url", "").trim()
                    if (candidate.startsWith("https://")) {
                        downloadUrl = candidate
                        sizeBytes = asset.optLong("size", 0L)
                    }
                    break
                }
            }
            val url = downloadUrl ?: return null
            val rawBody = root.optString("body", "").trim()
            val notes = rawBody.lineSequence()
                .map { it.trim().removePrefix("-").removePrefix("*").removePrefix("•").trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("http") }
                .take(4)
                .toList()
                .ifEmpty {
                    listOf(root.optString("name", "Bug fixes and improvements").trim().ifBlank { "Bug fixes and improvements" })
                }
            UpdateInfo(
                versionName = cleanRemote,
                apkDownloadUrl = url,
                sizeBytes = sizeBytes,
                releaseNotes = notes
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun isNewerVersion(remoteVersion: String, installedVersion: String): Boolean {
        val remoteParts = parseNumericParts(remoteVersion)
        val localParts = parseNumericParts(installedVersion)
        if (remoteParts.isEmpty()) return false
        val maxLen = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val l = localParts.getOrElse(i) { 0 }
            if (r != l) return r > l
        }
        return false
    }

    private fun parseNumericParts(version: String): List<Int> {
        val cleaned = version.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('-')
            .substringBefore('+')
            .trim()
        if (cleaned.isEmpty()) return emptyList()
        return cleaned.split('.').mapNotNull { it.trim().toIntOrNull() }
    }

    private fun buildFrame(activity: Activity, activeStep: Int): Pair<LinearLayout, LinearLayout> {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val outer = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 20f * density
                setColor(Color.parseColor("#0D0A1A"))
            }
            clipToOutline = true
        }

        // Left rail (#0D0A1A, #A594FF active step pill)
        val rail = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(26), dp(36), dp(26), dp(36))
            layoutParams = LinearLayout.LayoutParams(dp(210), dp(420))
        }
        rail.addView(TextView(activity).apply {
            text = "STREAMDECK TV"
            textSize = 12f
            letterSpacing = 0.14f
            setTextColor(Color.parseColor("#A594FF"))
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(12), 0, 0, dp(22))
        })
        listOf("Update", "Install", "Restart").forEachIndexed { idx, label ->
            val active = idx == activeStep
            rail.addView(TextView(activity).apply {
                text = label
                textSize = 16f
                setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(Color.parseColor(if (active) "#17102E" else "#C9C4DC"))
                setPadding(dp(14), dp(11), dp(14), dp(11))
                background = if (active) {
                    GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 10f * density
                        setColor(Color.parseColor("#A594FF"))
                    }
                } else null
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            })
        }

        // Right gradient pane (#8A1650 -> #3B2F8F -> #0B5468)
        val right = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(36), dp(36), dp(36), dp(32))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    Color.parseColor("#8A1650"),
                    Color.parseColor("#3B2F8F"),
                    Color.parseColor("#0B5468")
                )
            )
            layoutParams = LinearLayout.LayoutParams(0, dp(420), 1f)
        }
        outer.addView(rail)
        outer.addView(right)
        return outer to right
    }

    private fun styleDialogWindow(activity: Activity, dialog: AlertDialog) {
        val density = activity.resources.displayMetrics.density
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.window?.setLayout(
            minOf((740 * density).toInt(), (activity.resources.displayMetrics.widthPixels * 0.92f).toInt()),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        dialog.window?.decorView?.let { decor ->
            if (!com.streamtv.browser.ui.FocusRingView.reducedMotion(activity)) {
                decor.alpha = 0f
                decor.scaleX = 0.94f
                decor.scaleY = 0.94f
                decor.translationY = 18f * density
                decor.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .translationY(0f)
                    .setDuration(240L)
                    .setInterpolator(android.view.animation.PathInterpolator(0.22f, 1f, 0.36f, 1f))
                    .start()
            }
        }
    }

    private fun makePrimaryButton(activity: Activity, label: String, onClick: () -> Unit): TextView {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        fun bg(focused: Boolean) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 26f * density
            setColor(Color.WHITE)
            if (focused) setStroke(dp(4), Color.parseColor("#A594FF"))
        }
        return TextView(activity).apply {
            text = label
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#17102E"))
            gravity = Gravity.CENTER
            isFocusable = true
            isClickable = true
            setPadding(dp(28), dp(14), dp(28), dp(14))
            background = bg(false)
            setOnFocusChangeListener { v, has -> v.background = bg(has) }
            setOnClickListener { onClick() }
        }
    }

    private fun makeSecondaryButton(activity: Activity, label: String, onClick: () -> Unit): TextView {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        fun bg(focused: Boolean) = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 26f * density
            setColor(if (focused) Color.argb(60, 255, 255, 255) else Color.TRANSPARENT)
            setStroke(dp(2), if (focused) Color.parseColor("#A594FF") else Color.argb(115, 255, 255, 255))
        }
        return TextView(activity).apply {
            text = label
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            isFocusable = true
            isClickable = true
            setPadding(dp(28), dp(14), dp(28), dp(14))
            background = bg(false)
            setOnFocusChangeListener { v, has -> v.background = bg(has) }
            setOnClickListener { onClick() }
        }
    }

    private fun showUpdateAvailableDialog(
        activity: Activity,
        info: UpdateInfo,
        dialogThemeRes: Int
    ) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val (outer, right) = buildFrame(activity, activeStep = 0)

        right.addView(TextView(activity).apply {
            text = "Update available"
            textSize = 30f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        })
        val sizePart = if (info.sizeBytes > 0L) {
            " · ${String.format(Locale.US, "%.1f", info.sizeBytes / (1024f * 1024f))} MB"
        } else ""
        right.addView(TextView(activity).apply {
            text = "Version ${info.versionName}$sizePart"
            textSize = 14f
            setTextColor(Color.parseColor("#EBE8F7"))
            setPadding(0, dp(6), 0, dp(16))
        })

        // What's new card
        val notesCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16f * density
                setColor(Color.argb(115, 13, 10, 26))
                setStroke(dp(1), Color.argb(56, 255, 255, 255))
            }
        }
        notesCard.addView(TextView(activity).apply {
            text = "What's new"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#C9BDFF"))
            setPadding(0, 0, 0, dp(8))
        })
        info.releaseNotes.forEach { line ->
            notesCard.addView(TextView(activity).apply {
                text = line
                textSize = 14.5f
                setTextColor(Color.WHITE)
                setPadding(0, dp(4), 0, dp(4))
            })
        }
        right.addView(notesCard)
        right.addView(View(activity).apply { layoutParams = LinearLayout.LayoutParams(1, 0, 1f) })

        lateinit var dialog: AlertDialog
        val btnRow = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        val updateBtn = makePrimaryButton(activity, "Update now") {
            dialog.dismiss()
            if (!ensureInstallPermission(activity, dialogThemeRes)) return@makePrimaryButton
            showDownloadingAndInstall(activity, info, dialogThemeRes)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(14) }
        }
        val laterBtn = makeSecondaryButton(activity, "Later") { dialog.dismiss() }
        btnRow.addView(updateBtn)
        btnRow.addView(laterBtn)
        right.addView(btnRow)

        dialog = AlertDialog.Builder(activity, dialogThemeRes).setView(outer).create()
        dialog.setOnShowListener {
            styleDialogWindow(activity, dialog)
            updateBtn.requestFocus()
        }
        dialog.show()
    }

    private fun showDownloadingAndInstall(
        activity: Activity,
        info: UpdateInfo,
        dialogThemeRes: Int
    ) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val (outer, right) = buildFrame(activity, activeStep = 1)
        right.gravity = Gravity.CENTER_VERTICAL

        val titleTv = TextView(activity).apply {
            text = "Updating StreamDeckTV"
            textSize = 30f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
        }
        val pctTv = TextView(activity).apply {
            text = "0%"
            textSize = 64f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(0, dp(10), 0, dp(14))
        }
        val track = FrameLayout(activity).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(14))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 7f * density
                setColor(Color.argb(140, 13, 10, 26))
            }
        }
        val fill = View(activity).apply {
            layoutParams = FrameLayout.LayoutParams(0, dp(14))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 7f * density
                setColor(Color.parseColor("#C9BDFF"))
            }
        }
        track.addView(fill)
        val descTv = TextView(activity).apply {
            text = "Downloading the update. Keep your TV on."
            textSize = 14.5f
            setTextColor(Color.parseColor("#EBE8F7"))
            setPadding(0, dp(16), 0, dp(18))
        }
        val errorBtns = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
        }

        right.addView(titleTv)
        right.addView(pctTv)
        right.addView(track)
        right.addView(descTv)
        right.addView(errorBtns)

        val dialog = AlertDialog.Builder(activity, dialogThemeRes)
            .setView(outer)
            .setCancelable(false)
            .create()
        dialog.setOnShowListener { styleDialogWindow(activity, dialog) }
        dialog.show()

        fun showFailure(reason: String) {
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                titleTv.text = "Update failed"
                pctTv.visibility = View.GONE
                track.visibility = View.GONE
                descTv.text = reason
                errorBtns.removeAllViews()
                val retryBtn = makePrimaryButton(activity, "Retry") {
                    dialog.dismiss()
                    showDownloadingAndInstall(activity, info, dialogThemeRes)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(12) }
                }
                val laterBtn = makeSecondaryButton(activity, "Later") { dialog.dismiss() }
                errorBtns.addView(retryBtn)
                errorBtns.addView(laterBtn)
                errorBtns.visibility = View.VISIBLE
                dialog.setCancelable(true)
                retryBtn.requestFocus()
            }
        }

        executor.execute {
            val apkFile = try {
                val updatesDir = File(activity.cacheDir, UPDATES_DIR).apply { mkdirs() }
                val target = File(updatesDir, ASSET_NAME)
                val conn = (URL(info.apkDownloadUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "StreamDeckTV-Updater")
                }
                try {
                    if (conn.responseCode !in 200..299) {
                        null
                    } else {
                        val total = if (conn.contentLengthLong > 0L) conn.contentLengthLong else info.sizeBytes
                        var readTotal = 0L
                        var lastPct = -1
                        val buf = ByteArray(16 * 1024)
                        conn.inputStream.use { input ->
                            target.outputStream().use { output ->
                                while (true) {
                                    val n = input.read(buf)
                                    if (n <= 0) break
                                    output.write(buf, 0, n)
                                    readTotal += n
                                    if (total > 0L) {
                                        val pct = ((readTotal * 100L) / total).toInt().coerceIn(0, 100)
                                        if (pct != lastPct) {
                                            lastPct = pct
                                            activity.runOnUiThread {
                                                pctTv.text = "$pct%"
                                                val trackW = track.width
                                                if (trackW > 0) {
                                                    fill.layoutParams = fill.layoutParams.apply {
                                                        width = (trackW * pct) / 100
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (target.exists() && target.length() > 0L) target else null
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                showFailure("Download error: ${e.message ?: "Check your connection."}")
                return@execute
            }

            if (apkFile == null) {
                showFailure("Could not download the update file. Please try again.")
                return@execute
            }

            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                // Remember version so Screen 3 ("Update complete") appears on next launch
                activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_PENDING_RESTART_VER, info.versionName)
                    .apply()
                dialog.dismiss()
                if (!launchInstaller(activity, apkFile)) {
                    showFailure("Could not open the Android installer on this TV.")
                }
            }
        }
    }

    private fun showRestartCompleteDialog(
        activity: Activity,
        versionName: String,
        dialogThemeRes: Int
    ) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val (outer, right) = buildFrame(activity, activeStep = 2)
        right.gravity = Gravity.CENTER

        right.addView(TextView(activity).apply {
            text = "✓"
            textSize = 44f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#3B2F8F"))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(84)).apply { bottomMargin = dp(18) }
        })
        right.addView(TextView(activity).apply {
            text = "Update complete"
            textSize = 30f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        right.addView(TextView(activity).apply {
            text = "Restart the app to use version $versionName."
            textSize = 15f
            setTextColor(Color.parseColor("#EBE8F7"))
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(22))
        })

        lateinit var dialog: AlertDialog
        val restartBtn = makePrimaryButton(activity, "Restart app") {
            dialog.dismiss()
            val launch = activity.packageManager.getLaunchIntentForPackage(activity.packageName)
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                activity.startActivity(launch)
                activity.finish()
            }
        }
        right.addView(restartBtn)

        dialog = AlertDialog.Builder(activity, dialogThemeRes).setView(outer).create()
        dialog.setOnShowListener {
            styleDialogWindow(activity, dialog)
            restartBtn.requestFocus()
        }
        dialog.show()
    }

    private fun ensureInstallPermission(activity: Activity, dialogThemeRes: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return try {
            if (activity.packageManager.canRequestPackageInstalls()) {
                true
            } else {
                AlertDialog.Builder(activity, dialogThemeRes)
                    .setTitle("Allow app installs")
                    .setMessage(
                        "To install the update, enable \"Install unknown apps\" for StreamDeckTV, " +
                            "then return and tap Update now again."
                    )
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Open settings") { _, _ ->
                        openUnknownSourcesSettings(activity)
                    }
                    .show()
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun openUnknownSourcesSettings(activity: Activity) {
        val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
            data = Uri.parse("package:${activity.packageName}")
        }
        try {
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                activity,
                "Enable \"Install unknown apps\" in Settings > Security & restrictions if available.",
                Toast.LENGTH_LONG
            ).show()
        } catch (_: Exception) {
            Toast.makeText(
                activity,
                "Could not open install permission settings on this device.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun launchInstaller(activity: Activity, apkFile: File): Boolean {
        return try {
            val authority = "${activity.packageName}.fileprovider"
            val apkUri = FileProvider.getUriForFile(activity, authority, apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }
}
