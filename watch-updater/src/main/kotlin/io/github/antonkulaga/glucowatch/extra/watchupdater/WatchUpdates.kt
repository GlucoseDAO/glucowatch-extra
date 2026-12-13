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
    override val label = "updates from the phone or GitHub"

    override fun infoPanel(activity: android.app.Activity): android.view.View = DirectUpdates.panel(activity)

    override fun afterSync(context: Context, phone: PhoneFiles) {
        // One transfer at a time: two syncs close together must not write the same part file.
        if (!busy.compareAndSet(false, true)) return
        try { check(context, phone) } finally { busy.set(false) }
    }

    private fun check(context: Context, phone: PhoneFiles) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        // One small ask riding a sync that happens anyway; the minute only stops a burst of syncs asking twice.
        if (now - prefs.getLong("asked", 0L) < ASK_MS) return
        prefs.edit().putLong("asked", now).apply()
        val installed = installed(context)
        val listed = phone.files(installed)
        // One release at a time: an offer mixing version codes is not taken (the phone publishes a release whole).
        if (listed.map { it.versionCode }.distinct().size > 1) { android.util.Log.w(TAG, "The phone offers mixed versions; not taken"); clearStage(context); return }
        // Only for a package this watch has: a face that is not installed is not taken, whatever the phone lists.
        val offered = listed.filter { it.name in PACKAGES && it.versionCode > (installed[it.name] ?: Long.MAX_VALUE) }
        android.util.Log.i(TAG, "The phone offers ${listed.map { "${it.name} ${it.versionCode}" }}; this watch runs $installed")
        val wanted = offered.map { "${it.name}-${it.versionCode}" }.toSet()
        // A staged set that is not exactly this offer is withdrawn first, and anything not part of the offer goes.
        if (staged(context) != wanted) clearStage(context)
        dir(context).listFiles().orEmpty().filter { f -> f.name != STAGE && f.name.substringBeforeLast('.') !in wanted }.forEach { it.delete() }
        if (offered.isEmpty()) return
        val ready = offered.map { file -> fetch(context, phone, file) ?: return }
        // Every package is here and checked: only then is the set staged and offered, the watch app first, then the face.
        ready.forEach { (file, apk) -> problem(context, apk, file)?.let { failed(context, it); return } }
        stage(context, Source.PHONE, wanted)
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
        private const val ASK_MS = 60_000L
        private const val CHANNEL = "updates"
        internal const val NOTIFICATION = 51
        private const val TAG = "GlucoWatchUpdates"

        private const val STAGE = "staged.txt"
        private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

        /**
         * Where an update's files wait, one folder per route, so the phone's offer and a download from GitHub never
         * share a part file, a staged set or a cleanup: each route removes only what is its own.
         */
        enum class Source(val folder: String) { PHONE("updates"), DIRECT("updates-direct") }

        internal fun dir(context: Context, source: Source = Source.PHONE) = File(context.cacheDir, source.folder).apply { mkdirs() }

        /** The staged set ("package-versionCode" each), written only once every package of one offer passed its checks. */
        internal fun staged(context: Context, source: Source = Source.PHONE): Set<String> =
            File(dir(context, source), STAGE).takeIf { it.isFile }?.readLines()?.filter { it.isNotBlank() }?.toSet().orEmpty()

        internal fun stage(context: Context, source: Source, keys: Collection<String>) =
            File(dir(context, source), STAGE).writeText(keys.sorted().joinToString("\n"))

        internal fun clearStage(context: Context, source: Source = Source.PHONE) {
            File(dir(context, source), STAGE).delete()
            if (source == Source.PHONE) context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
        }

        /** Everything of one route goes: its staged set and its files. The other route's are not touched. */
        internal fun forget(context: Context, source: Source) {
            clearStage(context, source)
            dir(context, source).listFiles()?.forEach { it.delete() }
        }

        /** "package-versionCode" of each file, as the staged set names them: what a screen showed and a tap is held to. */
        internal fun keys(files: List<File>): List<String> = files.map { it.name.removeSuffix(".apk") }

        /**
         * The staged packages, the watch app before the face; empty unless every package of the staged set is here,
         * still newer than what is installed, and still passes its checks. Read again at the tap.
         */
        internal fun ready(context: Context, source: Source = Source.PHONE): List<File> {
            val set = staged(context, source)
            if (set.isEmpty()) return emptyList()
            val files = set.map { File(dir(context, source), "$it.apk") }
            val pm = context.packageManager
            val ok = files.all { f ->
                val name = f.name.removeSuffix(".apk").substringBeforeLast('-')
                val code = f.name.removeSuffix(".apk").substringAfterLast('-').toLongOrNull() ?: return@all false
                // An update only ever replaces what is installed: a package that is gone (a face the wearer removed
                // since the set was staged) or cannot be read ends the whole set; it is never installed anew.
                val installed = runCatching { pm.getPackageInfo(name, 0).longVersionCode }.getOrNull() ?: return@all false
                val info = if (f.isFile) pm.getPackageArchiveInfo(f.path, PackageManager.GET_SIGNING_CERTIFICATES) else null
                val own = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                info != null && info.packageName == name && info.longVersionCode == code && code > installed &&
                    signers(info).isNotEmpty() && signers(info) == signers(own)
            }
            if (!ok) { clearStage(context, source); return emptyList() }
            return files.sortedBy { if (it.name.startsWith("$FACE-")) 1 else 0 }
        }

        internal fun signers(info: PackageInfo): Set<String> {
            val signing = info.signingInfo ?: return emptySet()
            val chain = if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
            return chain.orEmpty().map { MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()
        }

        internal fun digest(file: File): ByteArray = MessageDigest.getInstance("SHA-256").let { md ->
            file.inputStream().use { input -> val b = ByteArray(64 * 1024); while (true) { val n = input.read(b); if (n < 0) break; md.update(b, 0, n) } }
            md.digest()
        }
    }
}
