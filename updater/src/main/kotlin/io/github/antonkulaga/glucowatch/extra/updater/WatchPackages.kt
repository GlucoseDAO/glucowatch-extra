package io.github.antonkulaga.glucowatch.extra.updater

import android.content.Context
import android.content.pm.PackageManager
import glucowatch.core.link.LinkFile
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * The watch packages of the release the phone is updating to, kept on the phone and offered to the paired watch over
 * the link (PhoneExtra.linkFiles): the full watch app and the face, in one go, before the phone updates itself.
 * Each is checked before it is offered: the right package, the release's version, GlucoWatch's signing key (the
 * phone's own), and for the watch app the full build's mark.
 */
internal object WatchPackages {
    const val APP = "io.github.antonkulaga.glucowatch"
    const val FACE = "io.github.antonkulaga.glucowatch.watchface"
    private const val PREFS = "extra-watch-packages"

    private fun dir(context: Context) = File(context.filesDir, "watch-packages").apply { mkdirs() }
    private fun incoming(context: Context) = File(context.filesDir, "watch-packages-new")

    /** Starts keeping a release: packages go to a side folder until [publish] makes the whole set the offer at once. */
    fun begin(context: Context) { incoming(context).deleteRecursively(); incoming(context).mkdirs() }

    /** The release's packages all passed: they replace the previous offer together, never one by one. */
    fun publish(context: Context) {
        val next = incoming(context)
        if (!next.isDirectory) return
        dir(context).deleteRecursively()
        if (!next.renameTo(dir(context))) { dir(context).mkdirs(); next.listFiles()?.forEach { it.copyTo(File(dir(context), it.name), true) }; next.deleteRecursively() }
    }

    fun discard(context: Context) { incoming(context).deleteRecursively() }

    /** The release assets of the watch packages for [version], by package. */
    fun assets(release: Release): Map<String, String?> = mapOf(
        APP to release.assets["glucowatch-full-${release.version}.apk"],
        FACE to release.assets["glucowatch-watchface-${release.version}.apk"],
    )

    /** Keeps a downloaded watch package once it checks out; returns the problem otherwise. */
    fun keep(context: Context, name: String, apk: File, versionCode: Long): String? {
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_META_DATA)
            ?: return "The $name download is not an app"
        val own = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        return when {
            info.packageName != name -> "The download is ${info.packageName}, not $name"
            info.longVersionCode != versionCode -> "$name is version ${info.longVersionCode}, not $versionCode"
            Verify.signers(info).isEmpty() || Verify.signers(info) != Verify.signers(own) -> "$name is not signed by GlucoWatch's key"
            name == APP && info.applicationInfo?.metaData?.getString(io.github.antonkulaga.glucowatch.extras.PhoneExtras.CHANNEL_META) != "full" ->
                "The watch app download is not the full build"
            else -> {
                apk.copyTo(File(incoming(context).apply { mkdirs() }, "$name-$versionCode.apk"), overwrite = true); apk.delete()
                null
            }
        }
    }

    /** The kept packages newer than what the watch runs ([installed]); a face the watch does not have is not pushed. */
    fun offer(context: Context, installed: Map<String, Long>): List<LinkFile> {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("installed", installed.entries.joinToString(",") { "${it.key}=${it.value}" })
            .putLong("seen", System.currentTimeMillis()).apply()
        android.util.Log.i("GlucoUpdates", "The watch runs $installed; kept for it: ${kept(context).map { "${it.first} ${it.second}" }}")
        // One release only: the newest version code among what is kept (publish keeps no other, but be strict).
        val newest = kept(context).maxOfOrNull { it.second } ?: return emptyList()
        return kept(context).filter { it.second == newest }.filter { (name, code, _) -> (installed[name] ?: if (name == FACE) Long.MAX_VALUE else 0L) < code }
            .map { (name, code, file) -> LinkFile(name, code, file.length(), digest(file)) }
    }

    fun chunk(context: Context, name: String, versionCode: Long, offset: Long, length: Int): ByteArray? {
        val file = File(dir(context), "$name-$versionCode.apk").takeIf { it.isFile } ?: return null
        if (offset < 0 || offset >= file.length()) return null
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            val bytes = ByteArray(minOf(length.toLong(), file.length() - offset).toInt())
            raf.readFully(bytes)
            return bytes
        }
    }

    /** What the watch last said it runs, and when; null before it ever asked. */
    fun watchState(context: Context): Pair<Map<String, Long>, Long>? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val seen = prefs.getLong("seen", 0L).takeIf { it > 0 } ?: return null
        val installed = prefs.getString("installed", "").orEmpty().split(',').filter { '=' in it }
            .associate { it.substringBefore('=') to (it.substringAfter('=').toLongOrNull() ?: 0L) }
        return installed to seen
    }

    /** Whether the watch runs every kept package's version (or newer), so the phone may update itself. */
    fun watchCaughtUp(context: Context): Boolean {
        val (installed, _) = watchState(context) ?: return false
        return kept(context).all { (name, code, _) -> (installed[name] ?: if (name == FACE) Long.MAX_VALUE else 0L) >= code }
    }

    fun describe(context: Context) = "watch state ${watchState(context)}, kept ${kept(context).map { "${it.first} ${it.second}" }}, caught up ${watchCaughtUp(context)}"

    private fun kept(context: Context) = dir(context).listFiles { f -> f.name.endsWith(".apk") }.orEmpty().mapNotNull { f ->
        val name = f.name.removeSuffix(".apk").substringBeforeLast('-')
        val code = f.name.removeSuffix(".apk").substringAfterLast('-').toLongOrNull() ?: return@mapNotNull null
        Triple(name, code, f)
    }

    private fun digest(file: File): ByteArray = MessageDigest.getInstance("SHA-256").let { md ->
        file.inputStream().use { input -> val b = ByteArray(64 * 1024); while (true) { val n = input.read(b); if (n < 0) break; md.update(b, 0, n) } }
        md.digest()
    }
}
