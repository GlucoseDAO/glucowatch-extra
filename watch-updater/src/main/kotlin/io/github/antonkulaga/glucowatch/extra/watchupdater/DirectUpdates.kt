package io.github.antonkulaga.glucowatch.extra.watchupdater

import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import glucowatch.core.update.PublishedRelease
import glucowatch.core.update.WatchDownload
import glucowatch.core.update.WatchPlan
import glucowatch.core.update.WatchReleasePlan
import io.github.antonkulaga.glucowatch.extra.watchupdater.WatchUpdates.Companion.Source
import io.github.antonkulaga.glucowatch.extras.PhoneExtras
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * The full watch app updating itself from GitHub with no phone (glucowatch D36). Nothing happens until the wearer
 * taps: Check for updates reads the public latest-release address (no account, nothing about the watch or the person
 * is sent), Download fetches the full watch app and, when a face is installed, the face, and Install update hands
 * both to Android in one session, which asks for its own confirmation. Each file is checked from the file itself
 * before it is offered: the right package, the release's version, newer than what is installed, signed with the key
 * this app is signed with, and for the app the full build's mark. Files wait in a folder of their own, apart from
 * the phone's offer.
 */
internal object DirectUpdates {
    sealed interface State {
        data object Idle : State
        data object Checking : State
        data class Available(val plan: WatchPlan.Update) : State
        data class Downloading(val plan: WatchPlan.Update, val done: Long) : State
        /** [keys] are the staged packages this screen showed, which a tap is held to. */
        data class Ready(val description: String, val keys: List<String>) : State
        data class UpToDate(val line: String) : State
        data class Failed(val title: String, val line: String) : State
    }

    private const val TAG = "GlucoWatchDirect"
    internal const val PERMISSION = "Allow GlucoWatch to install updates, then tap Install update again."
    const val API = "https://api.github.com/repos/GlucoseDAO/glucowatch/releases/latest"

    @Volatile var state: State = State.Idle
        private set
    private val main = Handler(Looper.getMainLooper())
    private val listeners = mutableSetOf<() -> Unit>()
    private val busy = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun set(next: State) {
        state = next
        main.post { listeners.toList().forEach { it() } }
    }

    /** After Android installed a set: whatever this screen said is over. */
    fun installed() = set(State.Idle)

    /**
     * Where the latest release is read: GitHub, always, in a release build. A debuggable build may be pointed at a
     * test server by `files/release-api.txt` (written with `adb shell run-as`); a release build never reads it.
     */
    private fun address(context: Context): String {
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return API
        return context.filesDir.resolve("release-api.txt").takeIf { it.isFile }?.readText()?.trim()?.ifEmpty { null } ?: API
    }

    private fun open(url: String, from: Long = 0): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000; connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", "GlucoWatch-updater")
        if (from > 0) connection.setRequestProperty("Range", "bytes=$from-")
        return connection
    }

    /** The GlucoWatch packages on this watch and their version names; a face that is not installed is left out. */
    private fun installedNames(context: Context): Map<String, String> = WatchUpdates.PACKAGES.mapNotNull { name ->
        runCatching { context.packageManager.getPackageInfo(name, 0).versionName }.getOrNull()?.let { name to it }
    }.toMap()

    /** What is staged from GitHub and still good, as the Ready state; null when nothing is. */
    private fun staged(activity: Activity): State.Ready? {
        val ready = WatchUpdates.ready(activity, Source.DIRECT)
        return if (ready.isEmpty()) null else State.Ready(WatchInstaller.describe(activity, ready), WatchUpdates.keys(ready))
    }

    private fun run(context: Context, work: () -> State) {
        if (!busy.compareAndSet(false, true)) return
        Thread({
            val next = try { work() } catch (e: java.io.IOException) {
                android.util.Log.i(TAG, "GitHub was not reached: $e")
                State.Failed("Can't reach GitHub", "Check your internet connection.")
            } catch (e: Exception) {
                android.util.Log.w(TAG, "The update check failed", e)
                State.Failed("Update not possible", e.message ?: e.javaClass.simpleName)
            } finally { busy.set(false) }
            set(next)
        }, "glucowatch-direct-update").start()
    }

    fun check(context: Context) {
        val app = context.applicationContext
        set(State.Checking)
        run(app) {
            val connection = open(address(app)).apply { setRequestProperty("Accept", "application/vnd.github+json") }
            val text = try {
                if (connection.responseCode != 200) throw java.io.IOException("GitHub answered ${connection.responseCode}")
                connection.inputStream.bufferedReader().use { it.readText() }
            } finally { connection.disconnect() }
            when (val plan = WatchReleasePlan.plan(PublishedRelease.parse(text), installedNames(app))) {
                is WatchPlan.UpToDate -> { WatchUpdates.forget(app, Source.DIRECT); State.UpToDate("No newer release on GitHub.") }
                is WatchPlan.Unusable -> State.Failed("Update not possible", plan.reason)
                is WatchPlan.Update -> State.Available(plan)
            }
        }
    }

    fun download(context: Context, plan: WatchPlan.Update) {
        val app = context.applicationContext
        set(State.Downloading(plan, 0))
        run(app) {
            // A staged set of another release, or files that belong to none, go first: one release at a time.
            WatchUpdates.clearStage(app, Source.DIRECT)
            val names = plan.downloads.map { "${it.packageName}-${plan.version}" }
            WatchUpdates.dir(app, Source.DIRECT).listFiles().orEmpty().filter { it.name.substringBeforeLast('.') !in names }.forEach { it.delete() }
            var before = 0L
            val files = plan.downloads.map { item ->
                val file = fetch(app, plan, item) { done -> set(State.Downloading(plan, before + done)) }
                before += item.asset.size
                file
            }
            val keys = plan.downloads.zip(files).map { (item, file) ->
                val (problem, code) = inspect(app, file, item.packageName, plan.version)
                if (problem != null) { WatchUpdates.forget(app, Source.DIRECT); return@run State.Failed("Update not possible", problem) }
                val target = File(file.parentFile, "${item.packageName}-$code.apk")
                target.delete()
                if (!file.renameTo(target)) return@run State.Failed("Update not possible", "The download could not be kept")
                "${item.packageName}-$code"
            }
            WatchUpdates.stage(app, Source.DIRECT, keys)
            val ready = WatchUpdates.ready(app, Source.DIRECT)
            if (ready.isEmpty()) State.Failed("Update not possible", "The download did not pass its checks")
            else State.Ready("${if (plan.hasApp) "GlucoWatch ${plan.version}" else "The GlucoWatch face ${plan.version}"}${if (plan.hasApp && plan.hasFace) " and its face" else ""}", WatchUpdates.keys(ready))
        }
    }

    /** One file into this route's folder, going on from a part already there; the part is its own, by release version. */
    private fun fetch(context: Context, plan: WatchPlan.Update, item: WatchDownload, progress: (Long) -> Unit): File {
        val part = File(WatchUpdates.dir(context, Source.DIRECT), "${item.packageName}-${plan.version}.part")
        val size = item.asset.size
        if (size > 0 && part.length() > size) part.delete()
        if (size > 0 && part.length() == size) return part
        var from = part.length()
        val connection = open(item.asset.url, from)
        try {
            val code = connection.responseCode
            // A server that ignores the range sends the whole file: start over rather than append to the part.
            if (code == 200 && from > 0) { part.delete(); from = 0 }
            else if (code != 200 && code != 206) throw java.io.IOException("GitHub answered $code for ${item.asset.name}")
            FileOutputStream(part, from > 0).use { out ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    var done = from
                    var said = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n); done += n
                        if (done - said >= 128 * 1024) { said = done; progress(done) }
                    }
                }
            }
        } finally { connection.disconnect() }
        if (size > 0 && part.length() != size) throw java.io.IOException("${item.asset.name} came incomplete (${part.length()} of $size bytes)")
        return part
    }

    /**
     * Whether a downloaded file may be installed, and its version code: everything is read from the file, which its
     * signature covers. The release's checksum list could not prove this, since both builds share a key.
     */
    private fun inspect(context: Context, apk: File, packageName: String, version: String): Pair<String?, Long> {
        val pm = context.packageManager
        val info = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_META_DATA)
            ?: return "The download is not an app" to 0L
        val own = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        // Read now, not when the release was checked: a face removed meanwhile is not put back by an update.
        val installed = runCatching { pm.getPackageInfo(packageName, 0).longVersionCode }.getOrNull()
            ?: return "${if (packageName == WatchUpdates.FACE) "The face" else "The app"} is no longer installed. Check for updates again." to 0L
        val problem = when {
            info.packageName != packageName -> "The download is another app (${info.packageName})"
            info.versionName != version -> "The download is version ${info.versionName}, not $version"
            info.longVersionCode <= installed -> "The download is not newer than what is installed"
            WatchUpdates.signers(info).isEmpty() || WatchUpdates.signers(info) != WatchUpdates.signers(own) -> "The download is not signed by GlucoWatch's key"
            packageName == WatchUpdates.APP && info.applicationInfo?.metaData?.getString(PhoneExtras.CHANNEL_META) != "full" -> "The download is not the full build"
            else -> null
        }
        return problem to info.longVersionCode
    }

    /** The panel under the version on Watch info: one title, one line, one button, following [state]. */
    fun panel(activity: Activity): View {
        val density = activity.resources.displayMetrics.density
        val title = TextView(activity).apply { textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD }
        val line = TextView(activity).apply { textSize = 13f; setTextColor(0xFF9AA3A8.toInt()); gravity = Gravity.CENTER }
        val button = Button(activity).apply {
            isAllCaps = false; setTextColor(Color.WHITE); backgroundTintList = ColorStateList.valueOf(0xFF2A2A2A.toInt())
        }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, (4 * density).toInt(), 0, 0)
            addView(title); addView(line); addView(button)
        }
        var note: String? = null
        fun draw() {
            // Nothing in memory (a new process, or back from Android's dialogs): what is staged on disk speaks.
            if (state is State.Idle || state is State.Ready) state = staged(activity) ?: State.Idle
            val now = state
            title.visibility = View.VISIBLE; button.isEnabled = true
            when (now) {
                State.Idle -> { title.visibility = View.GONE; line.text = note ?: ""; button.text = "Check for updates"; button.setOnClickListener { note = null; check(activity) } }
                State.Checking -> { title.text = "Checking GitHub…"; line.text = ""; button.text = "Check for updates"; button.isEnabled = false }
                is State.Available -> {
                    title.text = "GitHub release ${now.plan.version}"
                    line.text = listOf(now.plan.contents, WatchReleasePlan.megabytes(now.plan.bytes)).filter { it.isNotEmpty() }.joinToString(" · ")
                    button.text = "Download"; button.setOnClickListener { download(activity, now.plan) }
                }
                is State.Downloading -> {
                    title.text = "Downloading ${now.plan.version}"
                    line.text = if (now.plan.bytes > 0) "${WatchReleasePlan.megabytes(now.done).ifEmpty { "0.0 MB" }} of ${WatchReleasePlan.megabytes(now.plan.bytes)}" else ""
                    button.text = "Download"; button.isEnabled = false
                }
                is State.Ready -> {
                    // What would be installed is always on screen; a note stands under it, never instead of it. The
                    // permission's note goes once the permission is there.
                    if (note == PERMISSION && activity.packageManager.canRequestPackageInstalls()) note = null
                    title.text = "Ready to install"; line.text = listOfNotNull(now.description, note).joinToString("\n")
                    button.text = "Install update"
                    button.setOnClickListener {
                        note = when (val outcome = WatchInstaller.install(activity, Source.DIRECT, now.keys)) {
                            WatchInstaller.Outcome.Asked -> if (now.keys.size > 1) "Android asks you to confirm, once for the app and once for the face." else "Android asks you to confirm."
                            WatchInstaller.Outcome.NeedsPermission -> PERMISSION
                            is WatchInstaller.Outcome.Changed -> if (outcome.now.isEmpty()) "That update can no longer be installed as it was. Check for updates again." else "The update changed. Tap Install update for what is shown now."
                            is WatchInstaller.Outcome.Failed -> "The update could not start: ${outcome.reason}. Nothing was changed."
                        }
                        draw()
                    }
                }
                is State.UpToDate -> { title.text = "Up to date"; line.text = now.line; button.text = "Check for updates"; button.setOnClickListener { check(activity) } }
                is State.Failed -> { title.text = now.title; line.text = now.line; button.text = "Try again"; button.setOnClickListener { check(activity) } }
            }
            line.visibility = if (line.text.isNullOrEmpty()) View.GONE else View.VISIBLE
            if (state !is State.Ready && state !is State.Idle) note = null
        }
        val listener = { draw() }
        box.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { listeners += listener; draw() }
            override fun onViewDetachedFromWindow(v: View) { listeners -= listener }
        })
        // Back from the permission page or Android's confirmation: what is ready is read again.
        box.viewTreeObserver.addOnWindowFocusChangeListener { focused -> if (focused) draw() }
        return box
    }
}
