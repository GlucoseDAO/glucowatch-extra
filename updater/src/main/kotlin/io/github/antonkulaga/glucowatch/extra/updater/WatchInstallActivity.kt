package io.github.antonkulaga.glucowatch.extra.updater

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Install on watch: the full watch app and the face, put on the watch from this phone through the watch's Wireless
 * debugging. It installs them on a watch with no GlucoWatch, replaces the free watch app (same key, so the data stays),
 * and updates an older full one.
 */
class WatchInstallActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var action: Button
    private lateinit var code: EditText
    private lateinit var address: EditText
    private lateinit var connect: EditText
    @Volatile private var busy = false
    private val grey = Color.rgb(0x9A, 0xA3, 0xA8)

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
        text("3. Wireless debugging › Pair new device: the watch shows a six-digit code and an address with a port.", 16f, Color.WHITE)
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        code = field("Pairing code (six digits)", "123456", InputType.TYPE_CLASS_NUMBER)
        address = field("Address and port shown under the code", "192.168.1.42:37155", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        address.setText(prefs.getString("host", ""))
        connect = field("Port under Wireless debugging › IP address & port (only if it is not found by itself)", "optional", InputType.TYPE_CLASS_NUMBER)
        status = TextView(this).apply { textSize = 17f; setTextColor(Color.WHITE); setPadding(0, pad / 2, 0, pad / 2) }
        action = Button(this).apply { text = "Pair and install"; setOnClickListener { start() } }
        body.addView(action); body.addView(status)
        text("When it is done, turn Wireless debugging off again on the watch. Later updates come from this phone over " +
            "the paired link, with no debugging needed. Already paired once? Leave the code empty.", 14f)
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.BLACK); fitsSystemWindows = true; addView(body) })
    }

    private fun start() {
        if (busy) return
        val hostPort = address.text.toString().trim()
        val host = hostPort.substringBeforeLast(':', hostPort).trim()
        val pairPort = hostPort.substringAfterLast(':', "").trim().toIntOrNull() ?: 0
        val pin = code.text.toString().trim()
        if (host.isEmpty()) { status.text = "Type the watch's address, as the watch shows it."; return }
        if (pin.isNotEmpty() && (pin.length != 6 || pairPort == 0)) { status.text = "Type the six-digit code and the address with its port (after the colon)."; return }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("host", host).apply()
        busy = true; action.isEnabled = false
        val context = applicationContext
        val connectPort = connect.text.toString().trim().toIntOrNull() ?: 0
        Thread {
            val shown = { line: String -> runOnUiThread { status.text = line } }
            val result = runCatching {
                val packages = WatchInstall.download(context, shown)
                WatchInstall.install(context, packages, host, pairPort, pin, connectPort, shown)
                packages.version
            }
            runOnUiThread {
                busy = false; action.isEnabled = true
                result.onSuccess { v ->
                    status.text = "✓ GlucoWatch $v and its face are on the watch. Open GlucoWatch there and pair it with this phone " +
                        "(Settings › Phone). Then turn Wireless debugging off on the watch."
                    action.text = "Install again"
                }
                val portNeeded = result.exceptionOrNull() as? WatchInstall.PortNeeded
                if (portNeeded != null) {
                    // Paired, or paired before: only the connect port is missing. The used code must not be sent again.
                    code.setText("")
                    status.text = (if (portNeeded.paired) "✓ Paired with the watch. " else "") +
                        "One more number: on the watch, go back to the main Wireless debugging screen and type the port shown " +
                        "under IP address & port into the field above (it differs from the pairing port). Then tap Install."
                    action.text = "Install"
                    connect.requestFocus()
                    getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showSoftInput(connect, 0)
                    return@runOnUiThread
                }
                result.onFailure { e ->
                    android.util.Log.w("GlucoWatchInstall", "Install on watch failed", e)
                    status.text = "⚠ ${e.message ?: e.javaClass.simpleName}. Nothing else was changed on the watch."
                    action.text = "Try again"
                }
            }
        }.start()
    }

    companion object { const val PREFS = "extra-watch-install" }
}
