package io.github.antonkulaga.glucowatch.extra.updater

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Install on watch: the full watch app and the face, put on the watch from this phone through the watch's Wireless
 * debugging. It installs them on a watch with no GlucoWatch, replaces the free watch app (same key, so the data stays),
 * and updates an older full one. A package the watch has under another signing key is removed only after the person
 * says yes to that package on that watch.
 */
class WatchInstallActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var action: Button
    private lateinit var code: EditText
    private lateinit var address: EditText
    private lateinit var pairPort: EditText
    private lateinit var connect: EditText
    private lateinit var scroller: ScrollView
    @Volatile private var busy = false
    private val grey = Color.rgb(0x9A, 0xA3, 0xA8)

    /** A yes to removing one package from one watch, asked for after the watch refused it; used once. */
    private data class Removal(val host: String, val port: Int, val pkg: String)
    private var offered: Removal? = null
    /** True while this screen itself writes a field, which is no edit by the person. */
    private var settingCode = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val pad = (18 * resources.displayMetrics.density).toInt()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        fun text(t: String, size: Float = 15f, colour: Int = grey) =
            body.addView(TextView(this).apply { text = t; textSize = size; setTextColor(colour); setPadding(0, pad / 3, 0, pad / 3) })
        fun field(label: String, hint: String, type: Int): EditText {
            text(label, 14f)
            return EditText(this).apply { this.hint = hint; inputType = type; setTextColor(Color.WHITE); setHintTextColor(grey); textSize = 20f }.also { body.addView(it) }
        }
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        text("Install on watch", 26f, Color.WHITE)
        text("Puts GlucoWatch $version (full build) and its face on your watch from this phone. It also replaces the free " +
            "watch app, keeping its data, and updates an older full one. Phone and watch must be on the same Wi-Fi.")
        text("On the watch:", 16f, Color.WHITE)
        text("1. Settings › System › About › Versions: tap Software version 7 times, to turn on Developer options.", 16f, Color.WHITE)
        text("2. Settings › Developer options: turn on ADB debugging and Wireless debugging.", 16f, Color.WHITE)
        text("3. Wireless debugging › Pair new device: the watch shows a six-digit code and, under it, IP address:port.", 16f, Color.WHITE)
        watchReport = TextView(this).apply { textSize = 15f; setTextColor(Color.WHITE); setPadding(0, pad / 2, 0, pad / 3) }
        body.addView(watchReport)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        // The fields in the order the watch shows them: Pair new device first, then the main Wireless debugging screen.
        text("From Pair new device (skip if this phone is already paired):", 15f, Color.WHITE)
        code = field("Pairing code", "6 digits", InputType.TYPE_CLASS_NUMBER)
        pairPort = field("Pairing port, after the colon", "e.g. 37155", InputType.TYPE_CLASS_NUMBER)
        text("From the main Wireless debugging screen:", 15f, Color.WHITE)
        address = field("IP address", "e.g. 192.168.1.42", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        address.setText(prefs.getString("host", ""))
        connect = field("Port, after the colon (optional)", "found by itself if empty", InputType.TYPE_CLASS_NUMBER)
        // A yes to removing a package is for the watch and the connection it was asked on: any edit withdraws it.
        val edited = object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { if (offered != null && !settingCode) withdraw() }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        }
        listOf(code, pairPort, address, connect).forEach { it.addTextChangedListener(edited) }
        status = TextView(this).apply { textSize = 17f; setTextColor(Color.WHITE); setPadding(0, pad / 2, 0, pad / 2) }
        action = Button(this).apply { text = "Pair and install"; setOnClickListener { start() } }
        body.addView(action); body.addView(status)
        text("When it is done, turn Wireless debugging off again on the watch. Later updates come from this phone over " +
            "the paired link, with no debugging needed.", 14f)
        scroller = ScrollView(this).apply { setBackgroundColor(Color.BLACK); fitsSystemWindows = true; addView(body) }
        setContentView(scroller)
    }

    private lateinit var watchReport: TextView

    override fun onResume() { super.onResume(); refreshReport() }

    private fun refreshReport() {
        val state = WatchPackages.watchState(this)
        val mine = packageManager.getPackageInfo(packageName, 0)
        watchReport.text = InstallForm.watchLine(state?.first, state?.second ?: 0L, System.currentTimeMillis(),
            mine.longVersionCode, mine.versionName.orEmpty())
    }

    /** A field that is missing or wrong: marked, focused and scrolled to, so the tap is never without an answer. */
    private fun mark(missing: InstallForm.Missing) {
        val field = when (missing.field) {
            InstallForm.Field.CODE -> code
            InstallForm.Field.ADDRESS -> address
            InstallForm.Field.PAIR_PORT -> pairPort
            InstallForm.Field.CONNECT_PORT -> connect
        }
        field.error = missing.message
        status.text = "⚠ ${missing.message}"
        field.requestFocus()
        scroller.post { scroller.smoothScrollTo(0, (field.top - field.height * 2).coerceAtLeast(0)) }
        field.announceForAccessibility(missing.message)
    }

    /** The result goes where the eye is: the line under the button is scrolled into view. */
    private fun showStatus() = scroller.post { scroller.smoothScrollTo(0, (status.bottom - scroller.height + status.height / 2).coerceAtLeast(0)) }

    private fun withdraw() {
        offered = null; action.text = "Install"
        status.text = "The watch's details were changed, so nothing will be removed. Tap Install to check the watch again."
    }

    private fun start() {
        if (busy) return
        listOf(code, pairPort, address, connect).forEach { it.error = null }
        val form = when (val read = InstallForm.read(code.text.toString(), address.text.toString(), pairPort.text.toString(), connect.text.toString())) {
            is InstallForm.Missing -> return mark(read)
            is InstallForm.Ready -> read
        }
        val host = form.host
        val pairPort = form.pairPort
        val pin = form.pin
        val connectPort = form.connectPort
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("host", host).apply()
        // The yes is for the watch that refused the package: the same address and the port that run was connected to,
        // typed out (never looked up again), and no new pairing. It is used by this one run, whatever comes of it.
        val replace = offered?.takeIf { it.host == host && it.port == connectPort && connectPort > 0 && pin.isEmpty() }?.let { setOf(it.pkg) }.orEmpty()
        offered = null
        setBusy(true)
        val context = applicationContext
        Thread {
            val shown = { line: String -> runOnUiThread { status.text = line; showStatus() } }
            // A code works once: it leaves its field as soon as the watch has accepted it, whatever happens next.
            val paired = { runOnUiThread { settingCode = true; code.setText(""); this.pairPort.setText(""); settingCode = false } }
            val result = runCatching {
                val packages = WatchInstall.download(context, shown)
                WatchInstall.install(context, packages, host, pairPort, pin, connectPort, replace, paired, shown)
            }
            runOnUiThread { setBusy(false); show(result); showStatus(); refreshReport() }
        }.start()
    }

    /** While a request runs nothing it was started with can be edited: what comes back is about exactly those values. */
    private fun setBusy(now: Boolean) {
        busy = now
        listOf(action, code, pairPort, address, connect).forEach { it.isEnabled = !now }
    }

    private fun show(result: Result<List<String>>) {
        val error = result.exceptionOrNull()
        when (error) {
            null -> {
                status.text = result.getOrThrow().joinToString("\n") + "\n\nOpen GlucoWatch on the watch and pair it with this phone " +
                    "(Settings › Phone). Then turn Wireless debugging off on the watch."
                action.text = "Install again"
            }
            is WatchInstall.PortNeeded -> {
                status.text = (if (error.paired) "✓ Paired with the watch. " else "") +
                    "One more number: on the watch's main Wireless debugging screen, the port after the colon under IP " +
                    "address & port. It differs from the pairing port. Then tap Install."
                action.text = "Install"
                connect.error = "Type this port"
                connect.requestFocus()
                getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(connect, 0)
            }
            is WatchInstall.OtherKey -> {
                val face = error.pkg == WatchInstall.FACE_PKG
                // The port this run was connected to goes into its field, so the retry uses that one and no lookup.
                settingCode = true; address.setText(address.text.toString().trim().let { t -> if (t.substringBeforeLast(':', t).trim() == error.host) t else error.host })
                connect.setText(error.port.toString()); settingCode = false
                offered = Removal(error.host, error.port, error.pkg)
                status.text = (error.results + "⚠ ${error.label}: not installed").joinToString("\n") + "\n\n" +
                    (if (face) "The watch has a GlucoWatch face signed with another key (a development build or one from another " +
                        "source), and Android will not update it. Tap the button above to remove that face and install this one. A face holds " +
                        "no data; if it was your current face, choose GlucoWatch again in the watch's face picker afterwards."
                    else "The watch has a GlucoWatch signed with another key (a development build or one from another source), and " +
                        "Android will not update it. Tap the button above to remove it and install this one. Its settings on the watch are " +
                        "lost; pairing it with this phone again brings the login back.")
                action.text = if (face) "Remove the old face and install" else "Remove the old GlucoWatch and install"
            }
            else -> {
                android.util.Log.w("GlucoWatchInstall", "Install on watch failed", error)
                val results = (error as? WatchInstall.Problem)?.results.orEmpty()
                status.text = (if (results.isEmpty()) "" else results.joinToString("\n") + "\n\n") + "⚠ ${error.message ?: error.javaClass.simpleName}."
                action.text = "Try again"
            }
        }
    }

    companion object { const val PREFS = "extra-watch-install" }
}
