package io.github.antonkulaga.glucowatch.extra.samsungsensor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.samsung.android.service.health.tracking.ConnectionListener
import com.samsung.android.service.health.tracking.HealthTracker
import com.samsung.android.service.health.tracking.HealthTrackerException
import com.samsung.android.service.health.tracking.HealthTrackingService
import com.samsung.android.service.health.tracking.data.DataPoint
import com.samsung.android.service.health.tracking.data.HealthTrackerType
import io.github.antonkulaga.glucowatch.extras.NightBeats

/**
 * Records beat intervals while it runs: a foreground service of type health, started at 22:00 and stopped at 10:00
 * ([SamsungBeats]). The continuous heart rate tracker runs only while the watch is worn, as the off-body sensor says;
 * with the screen off the Health Platform hands its data over in batches (about ten minutes each). Every beat goes
 * to [NightBeats]' open batch at once, so a stopped process loses none that arrived.
 */
class NightBeatsService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var platform: HealthTrackingService? = null
    private var connected = false
    private var tracker: HealthTracker? = null
    private var worn = true
    private var finishing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { finish(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
        } catch (e: Exception) {
            // Without the heart rate permission Android refuses a health service.
            Log.w(TAG, "Could not record in the foreground", e)
            NightBeats.setProblem(this, "Allow heart rate at night below.")
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        NightBeats.setProblem(this, null)
        watchWrist()
        platform = HealthTrackingService(connection, applicationContext).also { it.connectService() }
        return START_NOT_STICKY
    }

    private val connection = object : ConnectionListener {
        override fun onConnectionSuccess() {
            connected = true
            if (worn) track()
        }

        override fun onConnectionEnded() {
            connected = false
            tracker = null
        }

        override fun onConnectionFailed(e: HealthTrackerException) {
            Log.w(TAG, "No Health Platform: ${e.errorCode} ${e.message}")
            NightBeats.setProblem(this@NightBeatsService, when (e.errorCode) {
                HealthTrackerException.PACKAGE_NOT_INSTALLED -> "This watch has no Samsung Health Platform."
                HealthTrackerException.OLD_PLATFORM_VERSION -> "Update Samsung's Health Platform on this watch."
                else -> "Samsung's Health Platform did not connect: ${e.message ?: e.errorCode}."
            })
            stop()
        }
    }

    private val events = object : HealthTracker.TrackerEventListener {
        override fun onDataReceived(points: List<DataPoint>) {
            val beats = runCatching { SamsungIbi.beats(points, System.currentTimeMillis()) }.onFailure { Log.w(TAG, "Unreadable heart rate data", it) }.getOrNull().orEmpty()
            if (beats.isNotEmpty()) NightBeats.append(this@NightBeatsService, beats)
        }

        override fun onFlushCompleted() {
            if (finishing) stop()
        }

        override fun onError(error: HealthTracker.TrackerError) {
            Log.w(TAG, "Heart rate tracker: $error")
            // Not a when over the enum: a newer Health Platform may report an error this SDK does not name.
            NightBeats.setProblem(this@NightBeatsService,
                if (error == HealthTracker.TrackerError.PERMISSION_ERROR) "Allow heart rate at night below."
                else if (error == HealthTracker.TrackerError.SDK_POLICY_ERROR) "Samsung's Health Platform refused GlucoWatch: turn on its developer mode."
                else "Heart rate tracker: $error.")
            stop()
        }
    }

    private fun track() {
        if (tracker != null || !connected) return
        tracker = runCatching { platform?.getHealthTracker(HealthTrackerType.HEART_RATE_CONTINUOUS) }
            .onFailure { Log.w(TAG, "No continuous heart rate tracker", it) }.getOrNull()
        tracker?.setEventListener(events)
    }

    private fun untrack() {
        runCatching { tracker?.unsetEventListener() }
        tracker = null
    }

    private val wrist = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            worn = event.values.firstOrNull() == 1f
            if (worn) track() else untrack()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    /** Without an off-body sensor the watch is taken as worn, and the tracker's own statuses leave out what is not a beat. */
    private fun watchWrist() {
        val sensors = getSystemService(SensorManager::class.java) ?: return
        val offBody = sensors.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT, true) ?: return
        sensors.registerListener(wrist, offBody, SensorManager.SENSOR_DELAY_NORMAL)
    }

    /** Asks the platform for what it holds back, then stops; at most [FLUSH_MS] later whether it answered or not. */
    private fun finish() {
        if (!running || finishing) { if (!running) stopSelf(); return }
        finishing = true
        val asked = runCatching { tracker?.flush() == true }.getOrDefault(false)
        if (asked) main.postDelayed({ stop() }, FLUSH_MS) else stop()
    }

    private fun stop() {
        if (!running) return
        running = false
        main.removeCallbacksAndMessages(null)
        runCatching { getSystemService(SensorManager::class.java)?.unregisterListener(wrist) }
        untrack()
        runCatching { if (connected) platform?.disconnectService() }
        platform = null; connected = false
        NightBeats.seal(this)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stop()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Night beats", NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(applicationInfo.icon)
            .setContentTitle("Night beats")
            .setContentText("Recording heartbeats until ${NightBeats.END_HOUR}:00")
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "GlucoBeats"
        private const val CHANNEL = "night_beats"
        private const val NOTIFICATION_ID = 43
        private const val FLUSH_MS = 5_000L
        private const val ACTION_STOP = "stop"

        @Volatile var running = false
            private set

        fun stop(context: Context) {
            if (!running) return
            runCatching { context.startService(Intent(context, NightBeatsService::class.java).setAction(ACTION_STOP)) }
                .onFailure { Log.w(TAG, "Could not stop recording", it) }
        }
    }
}
