package app.orbit

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
 * package is cheap. The check runs on app open at most once a day (no
 * background service) and always asks before downloading or installing.
 *
 * Note: this uses the public GitHub API with no token. It only works when
 * the release assets are publicly downloadable.
 */
object UpdateChecker {

    private const val RELEASES_API =
        "https://api.github.com/repos/WhooAre-you/Orbit/releases/latest"
    private const val DAY_MS = 24L * 60 * 60 * 1000

    fun maybeCheck(activity: Activity) {
        val prefs = activity.getSharedPreferences("orbit", Context.MODE_PRIVATE)
        val last = prefs.getLong("last_update_check", 0L)
        if (System.currentTimeMillis() - last < DAY_MS) return
        prefs.edit().putLong("last_update_check", System.currentTimeMillis()).apply()
        check(activity, silent = true)
    }

    fun checkNow(activity: Activity) = check(activity, silent = false)

    private fun check(activity: Activity, silent: Boolean) {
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
                        apkUrl == null ->
                            if (!silent) toast(activity, "No APK in the latest release")
                        isNewer(tag, BuildConfigVersion.NAME) -> prompt(activity, tag, apkUrl)
                        else -> if (!silent) toast(activity, "Orbit is up to date")
                    }
                }.onFailure {
                    if (!silent) toast(activity, "Update check failed")
                }
            }
        }.start()
    }

    private fun prompt(activity: Activity, version: String, apkUrl: String) {
        AlertDialog.Builder(activity)
            .setTitle("Update available")
            .setMessage("Orbit $version is available. Download and install it now?")
            .setPositiveButton("Download") { _, _ -> download(activity, apkUrl) }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun download(activity: Activity, apkUrl: String) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            toast(activity, "Allow Orbit to install updates, then try again")
            activity.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${activity.packageName}")
                )
            )
            return
        }
        val request = DownloadManager.Request(Uri.parse(apkUrl))
            .setTitle("Orbit update")
            .setMimeType("application/vnd.android.package-archive")
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Orbit-update.apk")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        val dm = activity.getSystemService(DownloadManager::class.java)
        val id = dm.enqueue(request)
        toast(activity, "Downloading update…")
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1) != id) return
                context.unregisterReceiver(this)
                val uri = dm.getUriForDownloadedFile(id) ?: return
                val install = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(install)
            }
        }
        activity.registerReceiver(
            receiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            Context.RECEIVER_EXPORTED
        )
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

    private fun toast(activity: Activity, text: String) =
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
}

/** Kept in sync with versionName in app/build.gradle.kts. */
object BuildConfigVersion {
    const val NAME = "0.2.0"
}
