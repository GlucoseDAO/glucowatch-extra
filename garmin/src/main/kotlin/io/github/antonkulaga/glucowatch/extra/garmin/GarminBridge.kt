package io.github.antonkulaga.glucowatch.extra.garmin

import android.app.Activity
import android.content.Context
import android.util.Log
import com.garmin.android.connectiq.ConnectIQ
import com.garmin.android.connectiq.IQApp
import com.garmin.android.connectiq.IQDevice
import glucowatch.core.link.LinkSnapshot
import glucowatch.core.watchlink.PhoneWatchSession
import glucowatch.core.watchlink.PhoneWatchState
import io.github.antonkulaga.glucowatch.extras.PhoneExtra
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * GlucoPhone's link to the gluco-garmin watch app (docs/watch-link.md), over Garmin's Connect IQ Mobile SDK, which
 * needs Garmin Connect Mobile on the phone. Each time the phone has fresh data it sends the watch link's snapshot
 * to every connected Garmin watch that has the app; the watch's requests and acknowledgements come back through
 * [PhoneWatchSession.receive]. A debuggable build talks to the Connect IQ simulator instead when the file
 * `files/garmin-tethered` exists (TETHERED, over `adb forward tcp:7381`).
 */
class GarminBridge : PhoneExtra {
    override val label = "Garmin watches"

    override fun onStart(activity: Activity) = start(activity.applicationContext)

    override fun onFreshData(context: Context, snapshot: (Int) -> LinkSnapshot) {
        latest = snapshot
        start(context.applicationContext)
        // A watch shows one reading every few minutes: fresh data is passed on at most once per FRESH_FLOOR_MS,
        // however often the phone refreshes.
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastFresh < FRESH_FLOOR_MS) return
        lastFresh = now
        if (ready) sendAll(context.applicationContext, force = false, why = "fresh data")
    }

    companion object {
        /** gluco-garmin's watch app and its data field (their manifests; gluco-garmin docs/phone-adapter.md). */
        const val APP_ID = "677e1631-f1ad-41d0-87d6-edd9d44ac1dd"
        const val FIELD_ID = "477e5c9d-d742-40d7-badd-d3082b587505"
        private const val TAG = "GlucoGarmin"
        private const val PREFS = "extra-garmin"

        @Volatile private var iq: ConnectIQ? = null
        @Volatile private var ready = false
        @Volatile private var latest: ((Int) -> LinkSnapshot)? = null
        private val apps = listOf(IQApp(APP_ID), IQApp(FIELD_ID))
        private val listening = mutableSetOf<String>()
        private const val REPLY_FLOOR_MS = 5_000L
        private const val FRESH_FLOOR_MS = 10_000L
        @Volatile private var lastFresh = -FRESH_FLOOR_MS
        @Volatile private var lastForced = -REPLY_FLOOR_MS
        @Volatile private var arrived = 0L
        @Volatile private var calls = 0L

        private fun tethered(context: Context) =
            context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
                context.filesDir.resolve("garmin-tethered").isFile

        private val main = android.os.Handler(android.os.Looper.getMainLooper())

        /** Connect IQ makes Handlers when it starts, so it starts on the main thread whatever thread asks. */
        private fun start(context: Context) {
            if (android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) { main.post { start(context) }; return }
            startOnMain(context)
        }

        @Synchronized
        private fun startOnMain(context: Context) {
            if (iq != null) return
            val type = if (tethered(context)) ConnectIQ.IQConnectType.TETHERED else ConnectIQ.IQConnectType.WIRELESS
            val sdk = ConnectIQ.getInstance(context, type)
            iq = sdk
            runCatching {
                sdk.initialize(context, false, object : ConnectIQ.ConnectIQListener {
                    override fun onSdkReady() { ready = true; Log.i(TAG, "Connect IQ ready ($type)"); watchDevices(context, sdk); sendAll(context, force = true, why = "ready") }
                    override fun onInitializeError(status: ConnectIQ.IQSdkErrorStatus?) { Log.w(TAG, "Connect IQ did not start: $status"); iq = null }
                    override fun onSdkShutDown() { ready = false }
                })
            }.onFailure { Log.w(TAG, "Connect IQ could not start", it); iq = null }
        }

        private fun state(context: Context): PhoneWatchState =
            PhoneWatchSession.decode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("state", "").orEmpty())

        private fun keep(context: Context, state: PhoneWatchState) =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("state", PhoneWatchSession.encode(state)).apply()

        /** Connect IQ calls back on the main thread; building a snapshot and sending are network and disk work. */
        private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "garmin-bridge").apply { isDaemon = true } }

        private fun sendAll(context: Context, force: Boolean, why: String) =
            worker.execute { runCatching { sendNow(context, force, why) }.onFailure { Log.w(TAG, "Sending failed ($why)", it) } }

        /** Sends the latest snapshot to every connected watch with the app, and listens to each for its messages. */
        @Synchronized
        private fun sendNow(context: Context, force: Boolean, why: String) {
            val sdk = iq ?: return
            val provider = latest ?: return
            val devices = runCatching { sdk.connectedDevices.orEmpty() }.getOrDefault(emptyList())
            calls++
            if (calls <= 5 || calls % 200 == 0L) Log.i(TAG, "Send #$calls ($why, force=$force): ${devices.size} devices, from ${Thread.currentThread().name}")
            for (device in devices) {
                listen(context, sdk, device)
                val state = state(context)
                val horizon = state.request?.horizonMin ?: 0
                val out = runCatching { PhoneWatchSession.snapshot(state, provider(horizon), System.currentTimeMillis(), force = force) }
                    .onFailure { Log.w(TAG, "No snapshot for the watch", it) }.getOrNull() ?: continue
                keep(context, out.state)
                val message = out.snapshot ?: continue
                val payload = toIq(Json.parseToJsonElement(glucowatch.core.watchlink.WatchLinkJson.encode(message)))
                // The watch app and the data field each take the snapshot; one not installed answers with a failure status.
                for (app in apps) runCatching {
                    sdk.sendMessage(device, app, payload) { _, _, status -> Log.i(TAG, "Sent to ${device.friendlyName} ${app.applicationId}: $status") }
                }.onFailure { Log.w(TAG, "Could not send to ${device.friendlyName}", it) }
            }
        }

        /**
         * Listens to every watch Garmin Connect knows from the start, so a watch's first request is heard even before
         * the phone has sent it anything, and sends the snapshot when a watch connects.
         */
        private fun watchDevices(context: Context, sdk: ConnectIQ) {
            val known = runCatching { sdk.knownDevices.orEmpty() }.getOrDefault(emptyList())
            Log.i(TAG, "Known watches: ${known.map { it.friendlyName }}")
            for (device in known) {
                listen(context, sdk, device)
                runCatching {
                    sdk.registerForDeviceEvents(device) { changed, status ->
                        Log.i(TAG, "${changed.friendlyName}: $status")
                        if (status == IQDevice.IQDeviceStatus.CONNECTED) { listen(context, sdk, changed); sendAll(context, force = true, why = "connected") }
                    }
                }.onFailure { Log.w(TAG, "Could not watch ${device.friendlyName}", it) }
            }
        }

        private fun listen(context: Context, sdk: ConnectIQ, device: IQDevice) {
            for (app in apps) listen(context, sdk, device, app)
            // The library's simulator link (TETHERED) hands every incoming message over under an empty application
            // id, whichever program the simulator runs (AdbDataHandler, SDK 2.4.0), so no listener registered under a
            // real id is ever called there. A debug build on that link listens under the empty id too.
            if (tethered(context)) listen(context, sdk, device, IQApp(""))
        }

        private fun listen(context: Context, sdk: ConnectIQ, device: IQDevice, app: IQApp) {
            val key = "${device.deviceIdentifier}/${app.applicationId}"
            if (!listening.add(key)) return
            runCatching {
                sdk.registerForAppEvents(device, app) { _, _, messages, _ ->
                    Log.i(TAG, "From ${device.friendlyName}, app ${app.applicationId.ifEmpty { "SIMULATOR" }}: ${messages?.size} message(s)")
                    messages.orEmpty().forEach { received -> runCatching {
                        val text = fromIq(received).toString()
                        val before = state(context)
                        val incoming = PhoneWatchSession.receive(before, text)
                        keep(context, incoming.state)
                        // A watch asks at most once a minute. Whatever arrives faster (a simulator or a phone app
                        // that delivers one message to both listeners, a watch that repeats itself) gets one forced
                        // answer per REPLY_FLOOR_MS; in between, the phone sends only when its data changed.
                        val now = android.os.SystemClock.elapsedRealtime()
                        val news = incoming.state != before
                        val force = incoming.reply && (news || now - lastForced >= REPLY_FLOOR_MS)
                        arrived++
                        if (force || arrived % 100 == 1L) Log.i(TAG, "From ${device.friendlyName} (${text.length} chars, message $arrived): " +
                            Regex("\"type\"\\s*:\\s*\"([a-z_]+)\"").find(text)?.groupValues?.get(1) + if (force) ", answered" else ", not answered again")
                        if (force) { lastForced = now; sendAll(context, force = true, why = "reply") }
                    }.onFailure { Log.w(TAG, "A message from ${device.friendlyName} could not be read: ${received?.javaClass?.name} $received", it) }
                    }
                }
            }.onFailure { listening.remove(key); Log.w(TAG, "Could not listen to ${device.friendlyName}", it) }
        }

        /** JSON to what Connect IQ carries: maps, lists, strings, numbers and booleans. */
        internal fun toIq(element: JsonElement): Any? = when (element) {
            is JsonNull -> null
            is JsonObject -> LinkedHashMap<String, Any?>().apply { element.forEach { (k, v) -> put(k, toIq(v)) } }
            is JsonArray -> element.map(::toIq)
            is JsonPrimitive -> when {
                element.isString -> element.content
                element.booleanOrNull != null -> element.booleanOrNull
                element.longOrNull != null -> element.longOrNull!!.let { if (it in Int.MIN_VALUE..Int.MAX_VALUE) it.toInt() else it }
                else -> element.doubleOrNull
            }
        }

        /** What Connect IQ hands over, back to JSON for the watch link's parser. */
        internal fun fromIq(value: Any?): JsonElement = when (value) {
            null -> JsonNull
            is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k.toString() to fromIq(v) })
            is List<*> -> JsonArray(value.map(::fromIq))
            is Boolean -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            else -> JsonPrimitive(value.toString())
        }
    }
}
