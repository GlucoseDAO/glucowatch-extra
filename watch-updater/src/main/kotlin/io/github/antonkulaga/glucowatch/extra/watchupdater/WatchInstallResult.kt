package io.github.antonkulaga.glucowatch.extra.watchupdater

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast

/** Android's answer to the watch update: its confirmation when it asks, and the outcome said plainly. */
class WatchInstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            // Only the route whose set was installed is cleared: a download from GitHub and the phone's offer keep apart.
            PackageInstaller.STATUS_SUCCESS -> {
                val source = runCatching { WatchUpdates.Companion.Source.valueOf(intent.getStringExtra(SOURCE) ?: "") }.getOrDefault(WatchUpdates.Companion.Source.PHONE)
                WatchUpdates.forget(context, source)
                DirectUpdates.installed()
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> Toast.makeText(context, "Update cancelled. It stays ready to install.", Toast.LENGTH_LONG).show()
            else -> Toast.makeText(context, "The update failed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}", Toast.LENGTH_LONG).show()
        }
    }

    companion object { const val SOURCE = "source" }
}
