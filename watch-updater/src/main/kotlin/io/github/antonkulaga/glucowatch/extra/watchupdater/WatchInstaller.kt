package io.github.antonkulaga.glucowatch.extra.watchupdater

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.provider.Settings
import glucowatch.core.update.WatchReleasePlan
import io.github.antonkulaga.glucowatch.extra.watchupdater.WatchUpdates.Companion.Source
import java.io.File

/**
 * The one way a staged update is installed, whichever route brought it: the packages ready now are read again at the
 * tap and must be the ones the screen showed; then one Android session holds a child per package, so the watch app
 * and the face change together or neither does. Android shows its own confirmation.
 */
internal object WatchInstaller {
    sealed interface Outcome {
        /** Android was handed the session and asks the person to confirm. */
        data object Asked : Outcome
        /** The permission to install is missing; its settings page was opened. */
        data object NeedsPermission : Outcome
        /** What is ready is no longer what the screen showed ([now] may be empty): show it again, install nothing. */
        data class Changed(val now: List<File>) : Outcome
        data class Failed(val reason: String) : Outcome
    }

    /** [shown] is what the screen listed when it was drawn, as [WatchUpdates.keys] names it. */
    fun install(activity: Activity, source: Source, shown: List<String>): Outcome {
        val ready = WatchUpdates.ready(activity, source)
        if (!WatchReleasePlan.sameOffer(shown, WatchUpdates.keys(ready))) return Outcome.Changed(ready)
        if (!activity.packageManager.canRequestPackageInstalls()) {
            activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            return Outcome.NeedsPermission
        }
        val installer = activity.packageManager.packageInstaller
        return try {
            val parent = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setMultiPackage() })
            installer.openSession(parent).use { session ->
                ready.forEach { apk ->
                    val child = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL))
                    installer.openSession(child).use { c ->
                        apk.inputStream().use { input -> c.openWrite("base.apk", 0, apk.length()).use { out -> input.copyTo(out); c.fsync(out) } }
                    }
                    session.addChildSessionId(child)
                }
                val result = Intent(activity, WatchInstallResult::class.java).putExtra(WatchInstallResult.SOURCE, source.name)
                val done = PendingIntent.getBroadcast(activity, parent, result, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                session.commit(done.intentSender)
            }
            Outcome.Asked
        } catch (e: Exception) {
            Outcome.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    /** "GlucoWatch 0.1.33 and its face" for a screen, read from the files themselves. */
    fun describe(activity: Activity, files: List<File>): String {
        val version = files.firstNotNullOfOrNull { activity.packageManager.getPackageArchiveInfo(it.path, 0)?.versionName } ?: ""
        val app = files.any { it.name.startsWith("${WatchUpdates.APP}-") }
        val face = files.any { it.name.startsWith("${WatchUpdates.FACE}-") }
        return when { app && face -> "GlucoWatch $version and its face"; app -> "GlucoWatch $version"; else -> "The GlucoWatch face $version" }
    }
}
