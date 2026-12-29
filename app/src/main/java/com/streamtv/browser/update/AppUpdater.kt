package com.streamtv.browser.update

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Checks GitHub Releases for a newer StreamDeckTV APK off the main thread,
 * prompts the user with a D-pad-friendly dialog, downloads to cacheDir/updates,
 * and launches the system installer via FileProvider.
 */
object AppUpdater {

    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/mohit-sh7/StreamDeckTV/releases/latest"
    private const val ASSET_NAME = "app-release.apk"
    private const val UPDATES_DIR = "updates"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 15_000

    private val executor = Executors.newSingleThreadExecutor()

    data class UpdateInfo(
        val versionName: String,
        val apkDownloadUrl: String,
        val releaseNotes: String = ""
    )

    fun checkForUpdate(
        activity: Activity,
        dialogThemeRes: Int
    ) {
        val currentVersion = getInstalledVersionName(activity)
        executor.execute {
            val info = fetchLatestUpdate(currentVersion) ?: return@execute
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                showUpdateDialog(activity, info, currentVersion, dialogThemeRes)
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
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                return null
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            parseReleaseJson(body, currentVersion)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    internal fun parseReleaseJson(jsonText: String, currentVersion: String): UpdateInfo? {
        return try {
            val root = JSONObject(jsonText)
            val tag = root.optString("tag_name", "").trim()
            val cleanRemote = tag.removePrefix("v").removePrefix("V").trim()
            if (cleanRemote.isEmpty() || !isNewerVersion(cleanRemote, currentVersion)) {
                return null
            }
            val assets = root.optJSONArray("assets") ?: return null
            var downloadUrl: String? = null
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                if (asset.optString("name", "") == ASSET_NAME) {
                    val candidate = asset.optString("browser_download_url", "").trim()
                    if (candidate.startsWith("https://")) {
                        downloadUrl = candidate
                    }
                    break
                }
            }
            val url = downloadUrl ?: return null
            UpdateInfo(
                versionName = cleanRemote,
                apkDownloadUrl = url,
                releaseNotes = root.optString("name", "").trim()
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Compares version strings numerically (ignoring an optional leading "v"/"V").
     * Returns true strictly when [remoteVersion] > [installedVersion].
     */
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

    private fun showUpdateDialog(
        activity: Activity,
        info: UpdateInfo,
        currentVersion: String,
        dialogThemeRes: Int
    ) {
        val dialog = AlertDialog.Builder(activity, dialogThemeRes)
            .setTitle("Update available (${info.versionName})")
            .setMessage("StreamDeckTV ${info.versionName} is ready. You are on $currentVersion.")
            .setNegativeButton("Later", null)
            .setPositiveButton("Update now") { _, _ ->
                if (!ensureInstallPermission(activity, dialogThemeRes)) {
                    return@setPositiveButton
                }
                downloadAndInstall(activity, info)
            }
            .create()
        dialog.setOnShowListener {
            // Keep "Later" focused by default for safe D-pad interaction
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.requestFocus()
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
                "This TV does not have an \"Install unknown apps\" screen. " +
                    "Enable it in Settings > Security & restrictions if available.",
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

    private fun downloadAndInstall(activity: Activity, info: UpdateInfo) {
        Toast.makeText(activity, "Downloading StreamDeckTV ${info.versionName}…", Toast.LENGTH_SHORT).show()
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
                        conn.inputStream.use { input ->
                            target.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                        if (target.exists() && target.length() > 0L) target else null
                    }
                } finally {
                    conn.disconnect()
                }
            } catch (_: Exception) {
                null
            }

            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (apkFile == null) {
                    Toast.makeText(
                        activity,
                        "Update download failed. Please try again later.",
                        Toast.LENGTH_LONG
                    ).show()
                    return@runOnUiThread
                }
                launchInstaller(activity, apkFile)
            }
        }
    }

    private fun launchInstaller(activity: Activity, apkFile: File) {
        try {
            val authority = "${activity.packageName}.fileprovider"
            val apkUri = FileProvider.getUriForFile(activity, authority, apkFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                activity,
                "No package installer found on this TV.",
                Toast.LENGTH_LONG
            ).show()
        } catch (_: Exception) {
            Toast.makeText(
                activity,
                "Could not launch the update installer.",
                Toast.LENGTH_LONG
            ).show()
        }
    }
}
