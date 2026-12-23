package app.orbit

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app update check against GitHub Releases.
 *
 * Android has no delta updates outside Google Play: an update is always a
 * full APK install. Orbit's APK is only a few MB, so downloading the whole
 * package is cheap. The check runs on every app open, throttled to at
 * most once per 30 minutes (no background service). A newer release is
 * downloaded automatically in-app with progress shown; Android still
 * requires the user's confirmation to install, which cannot be bypassed
 * outside Google Play.
 *
 * Note: this uses the public GitHub API with no token. It only works when
 * the release assets are publicly downloadable.
 */
object UpdateChecker {

    private const val RELEASES_API =
        "https://api.github.com/repos/WhooAre-you/Orbit/releases/latest"
    private const val THROTTLE_MS = 30L * 60 * 1000

    fun maybeCheck(activity: Activity) {
        L.init(activity)
        val prefs = activity.getSharedPreferences("orbit", Context.MODE_PRIVATE)
        val last = prefs.getLong("last_update_check", 0L)
        if (System.currentTimeMillis() - last < THROTTLE_MS) return
        prefs.edit().putLong("last_update_check", System.currentTimeMillis()).apply()
        check(activity, silent = true)
    }

    fun checkNow(activity: Activity, onResult: ((String) -> Unit)? = null) =
        check(activity, silent = false, onResult = onResult)

    /** Last manual-check result, shown inline in the Tools row so it
     *  stays visible instead of flying away as a toast. */
    fun lastResult(activity: Activity): String? =
        activity.getSharedPreferences("orbit", Context.MODE_PRIVATE)
            .getString("update_last_result", null)

    private fun report(activity: Activity, onResult: ((String) -> Unit)?, text: String) {
        activity.getSharedPreferences("orbit", Context.MODE_PRIVATE).edit()
            .putString("update_last_result", text).apply()
        onResult?.invoke(text)
    }

    private fun check(activity: Activity, silent: Boolean,
                      onResult: ((String) -> Unit)? = null) {
        Thread {
            val result = runCatching {
                val conn = URL(RELEASES_API).openConnection() as HttpURLConnection
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                conn.connectTimeout = 8000
                conn.readTimeout = 8000
                if (conn.responseCode != 200) error("HTTP ${conn.responseCode}")
                val json = JSONObject(conn.inputStream.bufferedReader().readText())
                val tag = json.getString("tag_name").removePrefix("v")
                val assets = json.getJSONArray("assets")
                var apkUrl: String? = null
                for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.getString("name").endsWith(".apk")) {
                        apkUrl = a.getString("browser_download_url")
                    }
                }
                tag to apkUrl
            }
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                result.onSuccess { (tag, apkUrl) ->
                    when {
                        apkUrl == null -> if (!silent) {
                            report(activity, onResult, L.t("No APK in the latest release"))
                            toast(activity, L.t("No APK in the latest release"))
                        }
                        isNewer(tag, currentVersion(activity)) -> {
                            if (!silent) report(activity, onResult, "v$tag " + L.t("available"))
                            download(activity, tag, apkUrl)
                        }
                        else -> if (!silent) {
                            report(activity, onResult, L.t("Up to date"))
                            toast(activity, L.t("Orbit is up to date"))
                        }
                    }
                }.onFailure {
                    if (!silent) {
                        report(activity, onResult, L.t("Update check failed"))
                        toast(activity, L.t("Update check failed"))
                    }
                }
            }
        }.start()
    }

    private fun download(activity: Activity, version: String, apkUrl: String) {
        val prefs = activity.getSharedPreferences("orbit", Context.MODE_PRIVATE)
        val dm = activity.getSystemService(DownloadManager::class.java)
        // Already downloaded this version earlier (install was postponed):
        // go straight to the install prompt instead of downloading again.
        if (prefs.getString("update_download_version", null) == version) {
            val oldId = prefs.getLong("update_download_id", -1L)
            val uri = if (oldId >= 0) dm.getUriForDownloadedFile(oldId) else null
            if (uri != null) {
                promptInstall(activity, version, uri)
                return
            }
        }
        if (!activity.packageManager.canRequestPackageInstalls()) {
            AlertDialog.Builder(activity)
                .setTitle(L.t("Update available"))
                .setMessage(L.t("Orbit $version is available. Allow Orbit to install updates so it can download and install it for you."))
                .setPositiveButton(L.t("Allow")) { _, _ ->
                    activity.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        )
                    )
                }
                .setNegativeButton(L.t("Later"), null)
                .show()
            return
        }
        val request = DownloadManager.Request(Uri.parse(apkUrl))
            .setTitle(L.t("Orbit $version update"))
            .setMimeType("application/vnd.android.package-archive")
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Orbit-$version.apk")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        val id = dm.enqueue(request)
        prefs.edit()
            .putLong("update_download_id", id)
            .putString("update_download_version", version)
            .apply()
        val dialog = AlertDialog.Builder(activity)
            .setTitle(L.t("Downloading Orbit $version"))
            .setMessage(L.t("0%"))
            .setNegativeButton(L.t("Hide"), null)
            .show()
        Thread {
            var done = false
            while (!done) {
                val cursor = dm.query(DownloadManager.Query().setFilterById(id))
                if (cursor != null && cursor.moveToFirst()) {
                    val status = cursor.getInt(
                        cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                    )
                    val soFar = cursor.getLong(
                        cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    )
                    val total = cursor.getLong(
                        cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    )
                    done = status == DownloadManager.STATUS_SUCCESSFUL ||
                        status == DownloadManager.STATUS_FAILED
                    val pct = if (total > 0) (soFar * 100 / total).toInt() else 0
                    activity.runOnUiThread {
                        if (dialog.isShowing) {
                            dialog.setMessage(
                                if (total > 0) "$pct%  (${soFar / 1024} / ${total / 1024} KB)"
                                else L.t("Downloading…")
                            )
                        }
                    }
                } else {
                    done = true
                }
                cursor?.close()
                if (!done) Thread.sleep(400)
            }
            activity.runOnUiThread {
                if (dialog.isShowing) dialog.dismiss()
                if (activity.isFinishing) return@runOnUiThread
                val uri = dm.getUriForDownloadedFile(id)
                if (uri != null) promptInstall(activity, version, uri)
                else toast(activity, L.t("Update download failed"))
            }
        }.start()
    }

    private fun promptInstall(activity: Activity, version: String, uri: Uri) {
        AlertDialog.Builder(activity)
            .setTitle(L.t("Orbit $version ready"))
            .setMessage(L.t("The update is downloaded. Install it now?"))
            .setPositiveButton(L.t("Install")) { _, _ ->
                val install = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.startActivity(install)
            }
            .setNegativeButton(L.t("Later"), null)
            .show()
    }

    private fun isNewer(candidate: String, current: String): Boolean {
        val a = candidate.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val b = current.split(".").map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Installed version from the package manager — single source of truth,
     *  so version bumps can never desync from a hand-written constant. */
    fun currentVersion(activity: Activity): String = try {
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "0"
    } catch (e: Exception) { "0" }

    private fun toast(activity: Activity, text: String) =
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
}
