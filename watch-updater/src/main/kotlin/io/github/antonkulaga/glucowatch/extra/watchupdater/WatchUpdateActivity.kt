package io.github.antonkulaga.glucowatch.extra.watchupdater

import android.app.Activity
import android.app.NotificationManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.antonkulaga.glucowatch.extra.watchupdater.WatchUpdates.Companion.Source

/**
 * One tap installs the watch app and the face the phone sent, in one Android session, so both change together or
 * neither does. Android shows its own confirmation first. The screen says what is ready and is drawn again whenever
 * it comes back to the front; a tap acts only on the packages it shows, and always answers.
 */
class WatchUpdateActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var install: Button
    private var shown: List<String> = emptyList()
    private var note: String? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val pad = (14 * resources.displayMetrics.density).toInt()
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(pad, pad * 2, pad, pad * 2) }
        status = TextView(this).apply { textSize = 14f; setTextColor(Color.WHITE); gravity = Gravity.CENTER }
        install = Button(this).apply { text = "Install update"; setOnClickListener { install() } }
        body.addView(status); body.addView(install)
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.BLACK); isFillViewport = true; addView(body) })
    }

    /** Also after the permission page and Android's confirmation: what is ready may have changed meanwhile. */
    override fun onResume() {
        super.onResume()
        show()
    }

    private fun show() {
        val ready = WatchUpdates.ready(this, Source.PHONE)
        // The button is held to exactly the packages named on screen now; a note stands under them, never instead.
        shown = WatchUpdates.keys(ready)
        if (note == DirectUpdates.PERMISSION && (ready.isEmpty() || packageManager.canRequestPackageInstalls())) note = null
        val what = if (ready.isEmpty()) "No update from your phone is waiting."
            else "Your phone sent ${WatchInstaller.describe(this, ready)}. Install it now; your phone updates after."
        status.text = listOfNotNull(what, note).joinToString("\n\n")
        if (ready.isEmpty()) note = null
        install.isEnabled = ready.isNotEmpty()
    }

    private fun install() {
        when (val outcome = WatchInstaller.install(this, Source.PHONE, shown)) {
            WatchInstaller.Outcome.Asked -> {
                status.text = if (shown.size > 1) "Android asks you to confirm, once for the app and once for the face." else "Android asks you to confirm."
                getSystemService(NotificationManager::class.java).cancel(WatchUpdates.NOTIFICATION)
            }
            // The permission page comes to the front; this line is what the person finds on coming back.
            WatchInstaller.Outcome.NeedsPermission -> { note = DirectUpdates.PERMISSION; show() }
            is WatchInstaller.Outcome.Changed -> {
                note = if (outcome.now.isEmpty()) "That update can no longer be installed as it was. Your phone offers one again at its next sync."
                    else "The update changed since this screen opened. Tap Install update for what is shown now."
                show()
                if (outcome.now.isEmpty()) status.text = "That update can no longer be installed as it was. Your phone offers one again at its next sync."
            }
            is WatchInstaller.Outcome.Failed -> status.text = "The update could not start: ${outcome.reason}. Nothing was changed."
        }
    }
}
