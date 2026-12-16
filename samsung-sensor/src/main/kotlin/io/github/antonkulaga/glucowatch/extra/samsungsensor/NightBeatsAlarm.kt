package io.github.antonkulaga.glucowatch.extra.samsungsensor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.antonkulaga.glucowatch.extras.NightBeats

/** The 22:00 and 10:00 alarms: start or stop recording, and arm the next night. */
class NightBeatsAlarm : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            START -> if (NightBeats.mode(app) == NightBeats.Mode.NIGHTS) SamsungBeats.start(app)
            STOP -> NightBeatsService.stop(app)
        }
        SamsungBeats().arrange(app)
    }

    companion object {
        const val START = "io.github.antonkulaga.glucowatch.NIGHT_BEATS_START"
        const val STOP = "io.github.antonkulaga.glucowatch.NIGHT_BEATS_STOP"
    }
}
