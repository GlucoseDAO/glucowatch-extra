package io.github.antonkulaga.glucowatch.extra.updater

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast

/** Android's answer to an update: shows its confirmation when it asks for one, and says plainly what happened. */
class InstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS -> UpdateOperation.end(null) // The app restarts as the new version.
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                // Declined on Android's screen: the session ends, and Update can be tapped again.
                UpdateOperation.abandon(context, "Update cancelled. Nothing was changed.")
                Toast.makeText(context, "Update cancelled. Nothing was changed.", Toast.LENGTH_LONG).show()
            }
            else -> {
                val message = "The update failed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}. Nothing was changed."
                UpdateOperation.abandon(context, message)
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    }
}
