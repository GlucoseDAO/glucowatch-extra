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
        val own = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        require(version == own) { "GitHub answered with release $version, not this phone app's $own" }
        val list = json.getJSONArray("assets")
        val assets = (0 until list.length()).associate { i -> list.getJSONObject(i).let { it.getString("name") to it.getString("browser_download_url") } }
        val app = File(context.cacheDir, "install-watch-app.apk"); val face = File(context.cacheDir, "install-watch-face.apk")
        val sizes = Release.sizes(list)
        // Both packages are one download to the person, with one count.
        val count = PackageProgress("GlucoWatch $version for the watch", listOf("glucowatch-full-$version.apk", "glucowatch-watchface-$version.apk").map { sizes[assets[it]] }, progress)
        for ((name, file, pkg) in listOf(Triple("glucowatch-full-$version.apk", app, WATCH_PKG), Triple("glucowatch-watchface-$version.apk", face, FACE_PKG))) {
            val url = assets[name] ?: error("GlucoWatch $version has no $name")
            count.at(0)
            get(url, test).let { c -> try { c.inputStream.use { input -> file.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024); var done = 0L
                while (true) { val n = input.read(buffer); if (n < 0) break; out.write(buffer, 0, n); done += n; count.at(done) }
            } } } finally { c.disconnect() } }
            count.next()
            check(context, file, pkg)?.let { file.delete(); error(it) }
        }
        return Packages(version, app, face)
    }

    /**
     * Why [apk] may not go to the watch, or null: it must be [pkg], signed with the release key, of this phone app's
     * own version, and for the watch app the full build (a free one could not take later updates from the phone).
     */
    fun check(context: Context, apk: File, pkg: String): String? {
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_META_DATA)
            ?: return "${apk.name} is not an app"
        if (info.packageName != pkg) return "${apk.name} is another app (${info.packageName})"
        if (Verify.signers(info) != setOf(RELEASE_CERT)) return "${apk.name} is not signed by GlucoWatch's key"
        val mine = pm.getPackageInfo(context.packageName, 0).longVersionCode
        if (info.longVersionCode != mine) return "${apk.name} is version ${info.versionName}, not this phone app's"
        if (pkg == WATCH_PKG && info.applicationInfo?.metaData?.getString(io.github.antonkulaga.glucowatch.extras.PhoneExtras.CHANNEL_META) != "full")
            return "${apk.name} is not the full watch app"
        return null
    }

    /**
     * A package the watch has under another signing key: replacing it needs the person's yes, for this package only, on
     * the watch that refused it, which is the [host] and [port] this run was really connected to.
     */
    class OtherKey(val pkg: String, val label: String, val results: List<String>, val host: String, val port: Int) :
        Exception("$label: the watch has this package signed with another key")

    /** Something failed after zero or more packages were dealt with; [results] says what is on the watch now. */
    class Problem(message: String, val results: List<String>) : Exception(message)

    private const val OTHER_KEY = "INSTALL_FAILED_UPDATE_INCOMPATIBLE"

    /**
     * Pairs (when [code] is given; [onPaired] then runs at once, since a code works only once), connects, and brings
     * the watch app and the face to this release, one after the other. Each package is compared with the watch's own
     * copy by SHA-256 first, so one that is already there is left alone and a retry does only what is missing. A
     * package under another key is removed only when [replace] names it. Returns one line per package.
     * [connectPort] 0 means look it up over mDNS on [host].
     */
    fun install(context: Context, packages: Packages, host: String, pairPort: Int, code: String, connectPort: Int,
                replace: Set<String> = emptySet(), onPaired: () -> Unit = {}, progress: (String) -> Unit): List<String> {
        val adb = WatchAdb.open(context)
        val results = mutableListOf<String>()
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
                onPaired()
            }
            // Many networks (guest and university Wi-Fi) block the search for the port; then the person types it.
            val port = if (connectPort > 0) connectPort else findConnectPort(context, host)
                ?: throw PortNeeded(paired = code.isNotBlank())
            progress("Connecting to the watch… If the watch asks to allow debugging, tap Allow.")
            adb.setTimeout(90, java.util.concurrent.TimeUnit.SECONDS)
            val connected = try { adb.connect(host, port) } catch (e: InterruptedException) {
                error("The watch did not answer within 90 seconds. It may be out of reach on this network (some Wi-Fi keeps " +
                    "devices apart: try a phone hotspot), Wireless debugging may be off, or the port may have changed")
            }
            require(connected) { "The watch did not accept the connection. If it no longer lists this phone under Paired devices, pair again with a new code" }
            android.util.Log.i(TAG, "Connected to $host:$port")
            for ((label, file, pkg) in listOf(Triple("GlucoWatch ${packages.version}", packages.app, WATCH_PKG), Triple("Face ${packages.version}", packages.face, FACE_PKG))) {
                val ours = sha256(file)
                if (onWatch(adb, pkg) == ours) {
                    android.util.Log.i(TAG, "$label: already on the watch")
                    results += "✓ $label: already on the watch"; continue
                }
                progress("$label: installing…")
                var answer = installOne(adb, file)
                android.util.Log.i(TAG, "$label: the watch answered '${answer.take(200)}'")
                var replaced = false
                if (OTHER_KEY in answer) {
                    // Android never updates across signing keys. Nothing is removed without the person's yes for this package.
                    if (pkg !in replace) throw OtherKey(pkg, label, results.toList(), host, port)
                    progress("$label: removing the one signed with another key…")
                    val removed = runCatching { readAll(adb.openStream("shell:pm uninstall $pkg"), 60_000) }.getOrDefault("")
                    android.util.Log.i(TAG, "$label: removal answered '${removed.take(200)}'")
                    // The answer may be lost; what the watch holds now is asked for, and decides.
                    val still = try { present(adb, pkg) } catch (e: Exception) {
                        throw Problem("The connection to the watch was lost while the old $label was being removed",
                            results + "? $label: not known whether the old one is still there. Tap Install: it checks the watch first")
                    }
                    if (still) throw Problem("$label: the old package could not be removed (${removed.lines().lastOrNull { it.isNotBlank() } ?: "no answer"})", results + "⚠ $label: not changed")
                    replaced = true
                    progress("$label: installing…")
                    answer = try { installOne(adb, file) } catch (e: Exception) {
                        throw Problem("The connection to the watch was lost after the old $label was removed",
                            results + "⚠ $label: the old one was removed, the new one is not installed. Tap Install to finish")
                    }
                    android.util.Log.i(TAG, "$label: the watch answered '${answer.take(200)}'")
                }
                // What counts is the file the watch now holds, not the answer, which can be lost on the way.
                val now = runCatching { onWatch(adb, pkg) }.getOrNull()
                when {
                    now == ours -> results += "✓ $label: " + if (replaced) "installed in place of the old one" else "installed"
                    "Success" in answer && now == null -> results += "• $label: the watch said installed, but would not let it be checked"
                    else -> throw Problem("$label was not installed: ${explain(answer)}",
                        results + ("⚠ $label: " + if (replaced) "the old one was removed, the new one is not installed. Tap Install to finish" else "not installed"))
                }
            }
            progress("Opening GlucoWatch on the watch…")
            runCatching { readAll(adb.openStream("shell:am start -n $WATCH_PKG/.ui.MainActivity"), 15_000) }
            return results
        } catch (e: IllegalStateException) { throw Problem(e.message ?: "It failed", results)
        } catch (e: IllegalArgumentException) { throw Problem(e.message ?: "It failed", results)
        } catch (e: java.io.IOException) { throw Problem("The connection to the watch was lost (${e.message ?: e.javaClass.simpleName})", results)
        } finally {
            runCatching { adb.disconnect() }
        }
    }

    /** Whether the watch has [pkg] at all; throws when the watch does not answer. */
    private fun present(adb: WatchAdb, pkg: String): Boolean {
        val stream = adb.openStream("shell:pm path $pkg; echo checked")
        val out = readAll(stream, 30_000)
        check("checked" in out) { "The watch did not answer" }
        return "package:" in out
    }

    /** The SHA-256 of the watch's own copy of [pkg], or null when it has none or will not say. */
    private fun onWatch(adb: WatchAdb, pkg: String): String? {
        val out = runCatching { readAll(adb.openStream("shell:sha256sum \$(pm path $pkg | head -n 1 | cut -d: -f2)"), 30_000) }.getOrDefault("")
        return Regex("\\b[0-9a-f]{64}\\b").find(out)?.value
    }

    private fun sha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input -> val buffer = ByteArray(64 * 1024); while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) } }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** One streamed install (`cmd package install -S`), the way `adb install` sends an APK; returns what the watch said. */
    private fun installOne(adb: WatchAdb, apk: File): String {
        val stream = adb.openStream("exec:cmd package install -r -S ${apk.length()}")
        val out = stream.openOutputStream()
        apk.inputStream().use { it.copyTo(out, 64 * 1024) }
        runCatching { out.flush() }
        // A package this size installs in seconds; a watch on a slow link is given three minutes.
        return readAll(stream, 180_000)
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
        OTHER_KEY in answer -> "the watch still has one signed with another key"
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
