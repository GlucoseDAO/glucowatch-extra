package io.github.antonkulaga.glucowatch.extra.updater

import android.content.Context
import android.content.pm.PackageManager
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Installs or updates the full watch app and the face on a watch, from this phone, over the watch's Wireless
 * debugging. The packages are those of the release this phone runs, downloaded from GitHub and checked before they
 * are sent: the right package, signed with GlucoWatch's release key. Nothing reaches the watch otherwise.
 */
internal object WatchInstall {
    const val WATCH_PKG = "io.github.antonkulaga.glucowatch"
    const val FACE_PKG = "io.github.antonkulaga.glucowatch.watchface"
    /** GlucoWatch's release certificate (SHA-256), the one every store and the GitHub releases use. */
    const val RELEASE_CERT = "1c92cbaecd95fdeef869584f636d02180db22f1e363912d1d096af013351e6d1"
    private const val TAG = "GlucoWatchInstall"

    data class Packages(val version: String, val app: File, val face: File)

    /** The watch's connect port was not found on the network: the person types it. [paired] when the code was just accepted. */
    class PortNeeded(val paired: Boolean) : Exception("The watch's debugging port was not found on this network")

    /**
     * The release whose watch packages are installed: GitHub's release of this phone's own version. A debuggable build
     * may be pointed at a test server by `files/install-api.txt` (written with `adb shell run-as`); a release build
     * never reads it.
     */
    fun releaseAddress(context: Context): String {
        val debuggable = context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0
        if (debuggable) context.filesDir.resolve("install-api.txt").takeIf { it.isFile }?.readText()?.trim()?.ifEmpty { null }?.let { return it }
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        return "https://api.github.com/repos/GlucoseDAO/glucowatch/releases/tags/v$version"
    }

    /** Downloads and checks both packages; [progress] gets one line at a time. */
    fun download(context: Context, progress: (String) -> Unit): Packages {
        val api = releaseAddress(context)
        val test = !api.startsWith("https://api.github.com/")
        val json = JSONObject(get(api, test).let { c -> try { c.inputStream.bufferedReader().readText() } finally { c.disconnect() } })
        require(!json.optBoolean("draft") && !json.optBoolean("prerelease")) { "This release is not published" }
        val version = Release.version(json.getString("tag_name"))
        val list = json.getJSONArray("assets")
        val assets = (0 until list.length()).associate { i -> list.getJSONObject(i).let { it.getString("name") to it.getString("browser_download_url") } }
        val app = File(context.cacheDir, "install-watch-app.apk"); val face = File(context.cacheDir, "install-watch-face.apk")
        for ((name, file, pkg) in listOf(Triple("glucowatch-full-$version.apk", app, WATCH_PKG), Triple("glucowatch-watchface-$version.apk", face, FACE_PKG))) {
            val url = assets[name] ?: error("GlucoWatch $version has no $name")
            progress("Downloading $name…")
            get(url, test).let { c -> try { c.inputStream.use { input -> file.outputStream().use { input.copyTo(it, 64 * 1024) } } } finally { c.disconnect() } }
            check(context, file, pkg)?.let { file.delete(); error(it) }
        }
        return Packages(version, app, face)
    }

    /** Why [apk] may not go to the watch, or null: it must be [pkg] and signed with the release key. */
    fun check(context: Context, apk: File, pkg: String): String? {
        val info = context.packageManager.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: return "${apk.name} is not an app"
        if (info.packageName != pkg) return "${apk.name} is another app (${info.packageName})"
        val signers = Verify.signers(info)
        if (signers != setOf(RELEASE_CERT)) return "${apk.name} is not signed by GlucoWatch's key"
        return null
    }

    /**
     * Pairs (when [code] is given), connects, installs both packages and opens the watch app. [connectPort] 0 means
     * look it up over mDNS on [host].
     */
    fun install(context: Context, packages: Packages, host: String, pairPort: Int, code: String, connectPort: Int, progress: (String) -> Unit) {
        val adb = WatchAdb.open(context)
        try {
            if (code.isNotBlank()) {
                progress("Pairing with the watch…")
                val paired = try { adb.pair(host, pairPort, code.trim()) } catch (e: Exception) {
                    android.util.Log.w(TAG, "Pairing with $host:$pairPort failed", e)
                    error("Pairing failed. Use the code and the port from the watch's Pair new device window while it is open: " +
                        "that port differs from the one on the main Wireless debugging screen, and a code works once")
                }
                require(paired) { "The watch refused the pairing code. Open Pair new device again for a new code" }
                android.util.Log.i(TAG, "Paired with $host:$pairPort")
            }
            // Many networks (guest and university Wi-Fi) block the search for the port; then the person types it.
            val port = if (connectPort > 0) connectPort else findConnectPort(context, host)
                ?: throw PortNeeded(paired = code.isNotBlank())
            progress("Connecting to the watch… If the watch asks to allow debugging, tap Allow.")
            adb.setTimeout(90, java.util.concurrent.TimeUnit.SECONDS)
            val connected = try { adb.connect(host, port) } catch (e: InterruptedException) {
                error("The watch did not answer within 90 seconds. Check that Wireless debugging is still on and the address is right; if the watch asked to allow debugging, tap Allow and try again")
            }
            require(connected) { "The watch did not accept the connection" }
            android.util.Log.i(TAG, "Connected to $host:$port")
            for ((label, file, pkg) in listOf(Triple("GlucoWatch ${packages.version}", packages.app, WATCH_PKG), Triple("Face ${packages.version}", packages.face, FACE_PKG))) {
                progress("$label: installing…")
                val answer = installOne(context, adb, file, pkg)
                android.util.Log.i(TAG, "$label: $answer")
                require(answer.contains("Success")) { "$label was not installed: ${explain(answer)}" }
            }
            progress("Opening GlucoWatch on the watch…")
            runCatching { readAll(adb.openStream("shell:am start -n $WATCH_PKG/.ui.MainActivity")) }
        } finally {
            runCatching { adb.disconnect() }
        }
    }

    /**
     * One streamed install (`cmd package install -S`), the way `adb install` sends an APK. Returns what the watch said;
     * when the watch closed the stream before its answer was read, the installed version decides.
     */
    private fun installOne(context: Context, adb: WatchAdb, apk: File, pkg: String): String {
        val stream = adb.openStream("exec:cmd package install -r -S ${apk.length()}")
        val out = stream.openOutputStream()
        apk.inputStream().use { it.copyTo(out, 64 * 1024) }
        runCatching { out.flush() }
        android.util.Log.i(TAG, "$pkg: ${apk.length()} bytes sent")
        // A package this size installs in seconds; a watch on a slow link is given three minutes.
        val answer = readAll(stream, 180_000)
        android.util.Log.i(TAG, "$pkg: the watch answered '${answer.take(200)}'")
        if ("Success" in answer || "Failure" in answer) return answer
        val wanted = context.packageManager.getPackageArchiveInfo(apk.path, 0)?.longVersionCode
        val listed = runCatching { readAll(adb.openStream("shell:pm list packages --show-versioncode $pkg")) }.getOrDefault("")
        val installed = Regex("package:" + Regex.escape(pkg) + " versionCode:(\\d+)").find(listed)?.groupValues?.get(1)?.toLongOrNull()
        return if (wanted != null && installed == wanted) "Success" else answer.ifBlank { "The watch gave no answer" }
    }

    /**
     * What a stream sends until the watch closes it, or until [timeoutMs] passed: a close can go unseen (the library
     * reports it as an IOException, and a watch may close before its last packet is acknowledged), so the read never
     * waits without a limit. The stream is closed here either way.
     */
    private fun readAll(stream: io.github.muntashirakon.adb.AdbStream, timeoutMs: Long = 20_000): String {
        val bytes = java.io.ByteArrayOutputStream()
        val reader = Thread {
            val buffer = ByteArray(8192)
            try { while (true) { val n = stream.read(buffer, 0, buffer.size); if (n < 0) break; synchronized(bytes) { bytes.write(buffer, 0, n) } } }
            catch (e: Exception) { /* closed, by the watch or by the limit below */ }
        }.apply { isDaemon = true; start() }
        reader.join(timeoutMs)
        runCatching { stream.close() }
        reader.join(2_000)
        return synchronized(bytes) { bytes.toString("UTF-8") }.trim()
    }

    private fun explain(answer: String): String = when {
        "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in answer -> "the watch has a GlucoWatch signed with another key. Uninstall it on the watch first"
        "INSTALL_FAILED_VERSION_DOWNGRADE" in answer -> "the watch already has a newer GlucoWatch"
        else -> answer.lines().lastOrNull { it.isNotBlank() } ?: "no answer"
    }

    private fun findConnectPort(context: Context, host: String): Int? {
        val found = java.util.concurrent.ArrayBlockingQueue<Int>(4)
        val mdns = io.github.muntashirakon.adb.android.AdbMdns(context, io.github.muntashirakon.adb.android.AdbMdns.SERVICE_TYPE_TLS_CONNECT) { address, port ->
            if (port > 0 && (address == null || address.hostAddress == host)) found.offer(port)
        }
        mdns.start()
        return try { found.poll(12, java.util.concurrent.TimeUnit.SECONDS) } finally { mdns.stop() }
    }

    private fun get(url: String, test: Boolean): HttpURLConnection {
        var address = url
        repeat(5) {
            require(test || address.startsWith("https://")) { "an insecure address" }
            val c = URL(address).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false; c.connectTimeout = 15_000; c.readTimeout = 60_000
            c.setRequestProperty("User-Agent", "GlucoWatch-installer"); c.setRequestProperty("Accept", "application/vnd.github+json, */*")
            when (c.responseCode) {
                in 300..399 -> { address = c.getHeaderField("Location") ?: error("redirect without a target"); c.disconnect() }
                200 -> return c
                else -> { val code = c.responseCode; c.disconnect(); error(if (code == 404) "GitHub has no release for this version" else "GitHub answered $code") }
            }
        }
        error("too many redirects")
    }

}
