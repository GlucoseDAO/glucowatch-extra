package io.github.antonkulaga.glucowatch.extra.samsungsensor

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import io.github.antonkulaga.glucowatch.extras.BeatSource
import io.github.antonkulaga.glucowatch.extras.NightBeats

/**
 * The watch's night recorder on a Galaxy watch (glucowatch D43): Samsung's continuous heart rate tracker, whose
 * data points carry the beat-to-beat intervals, from 22:00 to 10:00 while the setting is Nights. Found by the app
 * through `META-INF/services`; the app sends what it records to the paired phone.
 */
class SamsungBeats : BeatSource {
    override val label = "Night beats (Samsung Health Sensor SDK)"

    /** Wear OS 6 asks per health data type; older watches have the one body-sensors permission (Samsung's own rule). */
    override fun permissions() =
        listOf(if (Build.VERSION.SDK_INT >= 36) "android.permission.health.READ_HEART_RATE" else "android.permission.BODY_SENSORS")

    override fun backgroundPermissions() =
        listOf(if (Build.VERSION.SDK_INT >= 36) "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND" else "android.permission.BODY_SENSORS_BACKGROUND")

    override fun recording(context: Context) = NightBeatsService.running

    override fun arrange(context: Context) {
        val on = NightBeats.mode(context) == NightBeats.Mode.NIGHTS
        val alarms = context.getSystemService(AlarmManager::class.java)
        val start = alarm(context, NightBeatsAlarm.START)
        val stop = alarm(context, NightBeatsAlarm.STOP)
        if (!on) {
            alarms.cancel(start); alarms.cancel(stop)
            if (NightBeatsService.running) NightBeatsService.stop(context)
            return
        }
        val now = System.currentTimeMillis()
        set(alarms, NightBeats.next(NightBeats.START_HOUR, now), start)
        set(alarms, NightBeats.next(NightBeats.END_HOUR, now), stop)
        if (NightBeats.inNight(now)) { if (!NightBeatsService.running) start(context) }
        else if (NightBeatsService.running) NightBeatsService.stop(context)
    }

    companion object {
        private const val TAG = "GlucoBeats"

        private fun alarm(context: Context, action: String) = PendingIntent.getBroadcast(context, action.hashCode(),
            Intent(context, NightBeatsAlarm::class.java).setAction(action), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        /** Exact, so the service may start from it with the screen off; inexact when Android refuses exact alarms. */
        private fun set(alarms: AlarmManager, at: Long, intent: PendingIntent) {
            if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
        }

        /** Starts recording when the permissions allow it; otherwise the watch says which one is missing. */
        fun start(context: Context) {
            val source = SamsungBeats()
            val missing = (source.permissions() + source.backgroundPermissions()).filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (source.permissions().any { it in missing }) {
                NightBeats.setProblem(context, "Allow heart rate at night below.")
                return
            }
            if (missing.isNotEmpty()) Log.w(TAG, "Starting without $missing: recording may stop with the screen off")
            // Android refuses a foreground service started from the background outside an alarm or a boot; the next
            // alarm or refresh tries again.
            runCatching { context.startForegroundService(Intent(context, NightBeatsService::class.java)) }
                .onFailure { Log.w(TAG, "Could not start recording", it) }
        }
    }
}
