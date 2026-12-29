package io.github.antonkulaga.glucowatch.extra.updater

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Check, download, verify, install. Android shows its own confirmation before the update replaces the app; nothing
 * is installed without that tap. A download that fails or does not verify is deleted and nothing changes.
 */
class UpdateActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var action: Button
    private var release: Release? = null
    private val api by lazy { Release.address(this) }
    private val test get() = api != Release.API
    @Volatile private var busy = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val pad = (18 * resources.displayMetrics.density).toInt()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        body.addView(TextView(this).apply { text = "Updates"; textSize = 26f; setTextColor(Color.WHITE) })
        val installed = packageManager.getPackageInfo(packageName, 0).versionName
        body.addView(TextView(this).apply {
            text = "This phone runs GlucoWatch $installed, full build. Updates come from GlucoWatch's GitHub releases, " +
                "signed with the same key; this screen checks each one before Android asks you to install it."
            textSize = 15f; setTextColor(Color.rgb(0x9A, 0xA3, 0xA8)); setPadding(0, pad / 2, 0, pad / 2)
        })
        status = TextView(this).apply { textSize = 17f; setTextColor(Color.WHITE); setPadding(0, pad / 2, 0, pad / 2) }
        action = Button(this).apply { text = "Check for updates"; setOnClickListener { next() } }
        body.addView(status); body.addView(action)
        // Clear of the status bar, as the app's own screens are.
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.BLACK); fitsSystemWindows = true; addView(body) })
        // An update already running (this screen was turned or opened again) is shown, not started twice.
        if (UpdateOperation.busy && UpdateOperation.pendingPhone != null) waitForWatch()
        else if (UpdateOperation.busy) { status.text = UpdateOperation.status ?: "An update is in progress…"; action.isEnabled = false }
        else { UpdateOperation.status?.let { status.text = it; UpdateOperation.status = null }; check() }
    }

    private fun next() { if (release?.phoneApk() != null && GitHubUpdates.newer(this, release!!)) download() else check() }

    private fun check() {
        if (busy) return
        busy = true; status.text = "Asking GitHub for the latest release…"; action.isEnabled = false
        Thread {
            val result = runCatching { Release.latest(api) }
            runOnUiThread {
                busy = false; action.isEnabled = true
                result.onFailure { status.text = "Could not reach GitHub: ${it.message}. Check the connection and try again."; action.text = "Check again" }
                result.onSuccess { r ->
                    release = r
                    getSharedPreferences(GitHubUpdates.PREFS, MODE_PRIVATE).edit().putLong("checked", System.currentTimeMillis()).apply()
                    when {
                        !GitHubUpdates.newer(this, r) -> { status.text = "You have the latest version (${r.version})."; action.text = "Check again" }
                        r.phoneApk() == null -> { status.text = "GlucoWatch ${r.version} is out, but has no full build for the phone yet."; action.text = "Check again" }
                        else -> { status.text = "GlucoWatch ${r.version} is available."; action.text = "Update to ${r.version}" }
                    }
                }
            }
        }.start()
    }

    private fun download() {
        val r = release ?: return
        if (!packageManager.canRequestPackageInstalls()) {
            status.text = "Allow GlucoPhone to install updates, then come back and tap Update."
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        if (busy || !UpdateOperation.begin()) return
        busy = true; action.isEnabled = false
        val file = UpdateOperation.newFile(this)
        val context = applicationContext
        Thread {
            val problem = try {
                // The phone app and both watch packages are one download to the person, so they share one count.
                val watch = WatchPackages.assets(r)
                val progress = PackageProgress("GlucoWatch ${r.version}", (listOf(r.phoneApk()!!) + watch.values.filterNotNull()).map { r.sizes[it] }) { line ->
                    UpdateOperation.status = line
                    runOnUiThread { status.text = UpdateOperation.status }
                }
                fetch(r.phoneApk()!!, file, progress)
                Verify.problem(this, file) ?: run {
                    // The watch packages of the same release, checked and kept for the paired watch to take first.
                    val code = packageManager.getPackageArchiveInfo(file.path, 0)!!.longVersionCode
                    WatchPackages.begin(context)
                    watch.entries.firstNotNullOfOrNull { (name, url) ->
                        if (url == null) null else {
                            val part = File(cacheDir, "watch-$name.apk")
                            fetch(url, part, progress)
                            WatchPackages.keep(context, name, part, code).also { part.delete() }
                        }
                    }.also { if (it == null) WatchPackages.publish(context) else WatchPackages.discard(context) }
                }
            } catch (e: Exception) { "The download failed: ${e.message}" }
            if (problem != null) {
                UpdateOperation.abandon(context, null)
                runOnUiThread { busy = false; action.isEnabled = true; status.text = "⚠ $problem. Nothing was changed."; action.text = "Check again"; release = null }
                return@Thread
            }
            UpdateOperation.pendingPhone = file
            android.util.Log.i("GlucoUpdates", "The phone update is checked; ${WatchPackages.describe(context)}")
            // A watch that runs the full build takes its packages first; the phone updates last, so the two never
            // run different versions for longer than the watch's confirmation takes.
            if (WatchPackages.watchState(context) != null && !WatchPackages.watchCaughtUp(context)) { runOnUiThread { waitForWatch() }; return@Thread }
            installPhone(file)
        }.start()
    }

    private val poll = android.os.Handler(android.os.Looper.getMainLooper())

    private fun waitForWatch() {
        val file = UpdateOperation.pendingPhone ?: return
        UpdateOperation.status = "Step 1 of 2: your watch. It gets the update the next time it syncs with this phone, " +
            "within minutes. On the watch, tap Install update. Then this phone updates."
        status.text = UpdateOperation.status
        action.isEnabled = true; action.text = "Update the phone now, without the watch"
        action.setOnClickListener { poll.removeCallbacksAndMessages(null); Thread { installPhone(file) }.start() }
        poll.removeCallbacksAndMessages(null)
        poll.postDelayed(object : Runnable {
            override fun run() {
                if (isFinishing || UpdateOperation.pendingPhone == null) return
                if (WatchPackages.watchCaughtUp(this@UpdateActivity)) { action.isEnabled = false; Thread { installPhone(file) }.start() }
                else poll.postDelayed(this, 5_000)
            }
        }, 5_000)
    }

    /** Android's own dialog may have been cancelled meanwhile (InstallResult ended the operation): Update works again. */
    override fun onResume() {
        super.onResume()
        if (busy && !UpdateOperation.busy) {
            busy = false; poll.removeCallbacksAndMessages(null)
            action.isEnabled = true; action.text = "Check again"; release = null
            action.setOnClickListener { next() }
            status.text = UpdateOperation.status ?: "Nothing was changed."
        }
    }

    override fun onDestroy() { poll.removeCallbacksAndMessages(null); super.onDestroy() }

    private fun installPhone(file: File) {
        val context = applicationContext
        UpdateOperation.status = "Step 2 of 2: this phone. Android asks you to confirm the update."
        runOnUiThread { status.text = UpdateOperation.status }
        run {
            runCatching { install(file) }.onFailure { e ->
                UpdateOperation.abandon(context, null)
                runOnUiThread { busy = false; action.isEnabled = true; action.text = "Check again"; release = null; action.setOnClickListener { next() }; status.text = "⚠ The update could not start: ${e.message}. Nothing was changed." }
            }
        }
    }

    private fun fetch(url: String, into: File, progress: PackageProgress) {
        require(test || url.startsWith("https://")) { "an insecure address" }
        var address = url
        repeat(5) {
            val c = URL(address).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false; c.connectTimeout = 15_000; c.readTimeout = 60_000
            c.setRequestProperty("User-Agent", "GlucoWatch-updater")
            try {
                when (c.responseCode) {
                    in 300..399 -> { address = c.getHeaderField("Location") ?: error("redirect without a target"); require(test || address.startsWith("https://")) { "an insecure redirect" } }
                    200 -> {
                        val total = c.contentLengthLong
                        c.inputStream.use { input -> into.outputStream().use { out ->
                            val buffer = ByteArray(64 * 1024); var done = 0L
                            while (true) {
                                val n = input.read(buffer); if (n < 0) break
                                out.write(buffer, 0, n); done += n
                                progress.at(done)
                            }
                        } }
                        if (total > 0 && into.length() != total) error("the download was cut off")
                        progress.next()
                        return
                    }
                    else -> error("GitHub answered ${c.responseCode}")
                }
            } finally { c.disconnect() }
        }
        error("too many redirects")
    }

    private fun install(apk: File) {
        val installer = packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply { setAppPackageName(packageName) }
        val id = installer.createSession(params)
        UpdateOperation.session = id
        installer.openSession(id).use { session ->
            apk.inputStream().use { input -> session.openWrite("base.apk", 0, apk.length()).use { out -> input.copyTo(out); session.fsync(out) } }
            val done = android.app.PendingIntent.getBroadcast(this, id, Intent(this, InstallResult::class.java),
                android.app.PendingIntent.FLAG_MUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT)
            session.commit(done.intentSender)
        }
    }
}
