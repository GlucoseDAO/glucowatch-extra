package io.github.antonkulaga.glucowatch.extra.watchupdater

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import glucowatch.core.link.LinkFile
import glucowatch.core.link.PhoneLink
import io.github.antonkulaga.glucowatch.extras.PhoneExtras
import io.github.antonkulaga.glucowatch.extras.PhoneFiles
import io.github.antonkulaga.glucowatch.extras.WatchExtra
import java.io.File
import java.security.MessageDigest

/**
 * The full watch app's half of updating phone and watch in one go: after a sync it tells the paired phone which
 * GlucoWatch packages the watch runs, takes any newer ones the phone offers (the watch app and the face of the release
 * the phone is updating to), checks them, and asks the person to install them with one tap. The phone updates itself
 * once the watch reports the new versions. Nothing is installed without Android's own confirmation on the watch.
 */
class WatchUpdates : WatchExtra {
    override val label = "updates from the phone"

    override fun afterSync(context: Context, phone: PhoneFiles) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        // The phone learns what the watch runs on every ask; a few minutes apart is enough, and costs nothing else.
        if (now - prefs.getLong("asked", 0L) < ASK_MS) return
        prefs.edit().putLong("asked", now).apply()
        val installed = installed(context)
        val listed = phone.files(installed)
        val offered = listed.filter { it.name in PACKAGES && it.versionCode > (installed[it.name] ?: 0L) }
        android.util.Log.i(TAG, "The phone offers ${listed.map { "${it.name} ${it.versionCode}" }}; this watch runs $installed")
        if (offered.isEmpty()) return
        val ready = offered.map { file -> fetch(context, phone, file) ?: return }
        // Every package is here and checked: offer them together, the watch app first, then the face.
        ready.mapNotNull { file -> problem(context, file.second, file.first)?.let { return@afterSync failed(context, it) } }
        notifyReady(context, offered.maxOf { it.versionCode })
    }

    /** The GlucoWatch packages on this watch and their versions; a face that is not installed is left out. */
    private fun installed(context: Context): Map<String, Long> = PACKAGES.mapNotNull { name ->
        runCatching { context.packageManager.getPackageInfo(name, 0).longVersionCode }.getOrNull()?.let { name to it }
    }.toMap()

    /** Reads [file] from the phone into the watch's cache, resuming a part already read; null if it failed. */
    private fun fetch(context: Context, phone: PhoneFiles, file: LinkFile): Pair<LinkFile, File>? {
        val target = File(dir(context), "${file.name}-${file.versionCode}.apk")
        if (target.isFile && target.length() == file.size && digest(target).contentEquals(file.sha256)) return file to target
        val part = File(dir(context), "${file.name}-${file.versionCode}.part")
        if (part.length() > file.size) part.delete()
        return try {
            part.outputStream().let { it.close() }
            java.io.FileOutputStream(part, true).use { out ->
                var offset = part.length()
                while (offset < file.size) {
                    val bytes = phone.chunk(file, offset, PhoneLink.FILE_CHUNK_MAX)
                    out.write(bytes); out.flush(); offset += bytes.size
                }
            }
            if (!digest(part).contentEquals(file.sha256)) { part.delete(); return null }
            part.renameTo(target)
            file to target
        } catch (e: Exception) {
            android.util.Log.i(TAG, "Reading ${file.name} from the phone stopped at ${part.length()} bytes: ${e.message}; it resumes next sync")
            null
        }
    }

    /** Whether a downloaded package may replace the installed one: same package, newer, same key, and the full mark for the app. */
    private fun problem(context: Context, apk: File, file: LinkFile): String? {
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_META_DATA)
            ?: return "${file.name}: not an app"
        val own = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        return when {
            info.packageName != file.name || info.longVersionCode != file.versionCode -> "${file.name}: not the offered package"
            signers(info).isEmpty() || signers(info) != signers(own) -> "${file.name}: not signed by GlucoWatch's key"
            file.name == APP && info.applicationInfo?.metaData?.getString(PhoneExtras.CHANNEL_META) != "full" -> "the watch app is not the full build"
            else -> null
        }
    }

    private fun failed(context: Context, problem: String) {
        android.util.Log.w(TAG, "Update refused: $problem")
        dir(context).listFiles()?.forEach { it.delete() }
    }

    private fun notifyReady(context: Context, versionCode: Long) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 0, Intent(context, WatchUpdateActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(NOTIFICATION, Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("GlucoWatch update ready").setContentText("From your phone. Tap to install.")
            .setContentIntent(open).setAutoCancel(true).build())
    }

    companion object {
        const val APP = "io.github.antonkulaga.glucowatch"
        const val FACE = "io.github.antonkulaga.glucowatch.watchface"
        val PACKAGES = listOf(APP, FACE)
        private const val PREFS = "extra-watch-updates"
        private const val ASK_MS = 4 * 60_000L
        private const val CHANNEL = "updates"
        internal const val NOTIFICATION = 51
        private const val TAG = "GlucoWatchUpdates"

        internal fun dir(context: Context) = File(context.cacheDir, "updates").apply { mkdirs() }

        /** The checked packages waiting to be installed, the watch app before the face. */
        internal fun ready(context: Context): List<File> = dir(context).listFiles { f -> f.name.endsWith(".apk") }.orEmpty()
            .sortedBy { if (it.name.startsWith("$FACE-")) 1 else 0 }

        internal fun signers(info: PackageInfo): Set<String> {
            val signing = info.signingInfo ?: return emptySet()
            val chain = if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
            return chain.orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
        }

        private fun digest(file: File): ByteArray = MessageDigest.getInstance("SHA-256").let { md ->
            file.inputStream().use { input -> val b = ByteArray(64 * 1024); while (true) { val n = input.read(b); if (n < 0) break; md.update(b, 0, n) } }
            md.digest()
        }
    }
}
