package io.github.antonkulaga.glucowatch.extra.updater

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import io.github.antonkulaga.glucowatch.extras.PhoneExtra

/**
 * The full build's updates from GitHub releases. Once a day, when the app opens, it asks GitHub for the latest
 * release and, when a newer full build is there, says so in a notification; nothing is downloaded until the person
 * opens the update screen and taps Update. About carries "Check for updates".
 */
class GitHubUpdates : PhoneExtra {
    override val label = "updates from GitHub"

    override fun onStart(activity: Activity) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("checked", 0L) < DAY_MS) return
        val context = activity.applicationContext
        Thread {
            runCatching {
                val release = Release.latest(Release.address(context))
                prefs.edit().putLong("checked", now).apply()
                if (release.phoneApk() != null && newer(context, release)) notify(context, release)
            }.onFailure { android.util.Log.i("GlucoUpdates", "Update check failed: ${it.message}") }
        }.start()
    }

    override fun linkFiles(context: Context, installed: Map<String, Long>) = WatchPackages.offer(context, installed)

    override fun linkFileChunk(context: Context, name: String, versionCode: Long, offset: Long, length: Int) =
        WatchPackages.chunk(context, name, versionCode, offset, length)

    override fun aboutEntries(activity: Activity) = listOf(
        PhoneExtra.Entry("Install on watch", "Put the full watch app and the face on your watch from this phone, or update them.") {
            it.startActivity(Intent(it, WatchInstallActivity::class.java))
        },
        PhoneExtra.Entry("Check for updates", "Look for a newer full build on GitHub and install it.") {
            it.startActivity(Intent(it, UpdateActivity::class.java))
        })

    companion object {
        const val PREFS = "extra-updates"
        private const val DAY_MS = 24 * 3_600_000L
        private const val CHANNEL = "updates"

        /** Whether [release] names a newer version than this app's, compared number by number (0.1.10 after 0.1.9). */
        internal fun newer(context: Context, release: Release): Boolean {
            val installed = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: return true
            return compare(release.version, installed) > 0
        }

        fun compare(a: String, b: String): Int {
            val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
            val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(x.size, y.size)) {
                val d = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
                if (d != 0) return d
            }
            return 0
        }

        private fun notify(context: Context, release: Release) {
            if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                android.os.Build.VERSION.SDK_INT >= 33) return
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(context, 0, Intent(context, UpdateActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            manager.notify(41, Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("GlucoWatch ${release.version} is available").setContentText("Tap to update.")
                .setContentIntent(open).setAutoCancel(true).build())
        }
    }
}
