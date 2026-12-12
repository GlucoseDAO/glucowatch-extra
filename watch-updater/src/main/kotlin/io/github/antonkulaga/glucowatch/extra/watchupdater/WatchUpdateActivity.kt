package io.github.antonkulaga.glucowatch.extra.watchupdater

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * One tap installs the watch app and the face the phone sent, in one Android session, so both change together or
 * neither does. Android shows its own confirmation first.
 */
class WatchUpdateActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val pad = (14 * resources.displayMetrics.density).toInt()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(pad, pad * 2, pad, pad * 2) }
        status = TextView(this).apply { textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.CENTER }
        val install = Button(this).apply { text = "Install update"; setOnClickListener { install() } }
        body.addView(status); body.addView(install)
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.BLACK); isFillViewport = true; addView(body) })
        val ready = WatchUpdates.ready(this)
        status.text = if (ready.isEmpty()) "No update is waiting." else "Your phone sent GlucoWatch's update for this watch. Install it now; your phone updates after."
        install.isEnabled = ready.isNotEmpty()
    }

    private fun install() {
        if (!packageManager.canRequestPackageInstalls()) {
            status.text = "Allow GlucoWatch to install updates, then tap Install update again."
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        val ready = WatchUpdates.ready(this)
        if (ready.isEmpty()) return
        val installer = packageManager.packageInstaller
        try {
            // One parent session holding a child per package: Android installs them all, or none.
            val parent = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setMultiPackage() })
            installer.openSession(parent).use { session ->
                ready.forEach { apk ->
                    val child = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
                    installer.openSession(child).use { c ->
                        apk.inputStream().use { input -> c.openWrite("base.apk", 0, apk.length()).use { out -> input.copyTo(out); c.fsync(out) } }
                    }
                    session.addChildSessionId(child)
                }
                val done = android.app.PendingIntent.getBroadcast(this, parent, Intent(this, WatchInstallResult::class.java),
                    android.app.PendingIntent.FLAG_MUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
                session.commit(done.intentSender)
            }
            status.text = "Android asks you to confirm."
            getSystemService(NotificationManager::class.java).cancel(WatchUpdates.NOTIFICATION)
        } catch (e: Exception) {
            status.text = "The update could not start: ${e.message}. Nothing was changed."
        }
    }
}
