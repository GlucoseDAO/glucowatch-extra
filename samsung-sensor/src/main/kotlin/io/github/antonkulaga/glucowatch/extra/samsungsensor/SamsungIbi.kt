package io.github.antonkulaga.glucowatch.extra.samsungsensor

import com.samsung.android.service.health.tracking.data.DataPoint
import com.samsung.android.service.health.tracking.data.ValueKey
import glucowatch.core.link.BeatInterval

/**
 * Beat intervals out of the continuous heart rate tracker's data points. The SDK gives intervals, not beat times:
 * with the screen off, a batch's intervals sit in its first point and the others hold none. So the last interval of a
 * delivery is taken to end at the delivery's newest timestamp, and each earlier beat ends where the next began. The
 * times are estimates (`time_quality` "estimated"); the intervals are measured. Only intervals whose status is 0 (a
 * normal beat) are kept, but every interval, kept or not, moves the time back.
 */
internal object SamsungIbi {
    private const val DAY = 86_400_000L

    fun beats(points: List<DataPoint>, now: Long): List<BeatInterval> {
        val intervals = ArrayList<Pair<Int, Int>>()
        var anchor = Long.MIN_VALUE
        for (point in points) {
            anchor = maxOf(anchor, point.timestamp)
            val ibis: List<Int?> = point.getValue(ValueKey.HeartRateSet.IBI_LIST) ?: continue
            val statuses: List<Int?>? = point.getValue(ValueKey.HeartRateSet.IBI_STATUS_LIST)
            ibis.forEachIndexed { i, ibi -> if (ibi != null && ibi > 0) intervals += ibi to (statuses?.getOrNull(i) ?: -1) }
        }
        if (intervals.isEmpty()) return emptyList()
        // A timestamp that is not a time of the last day (another clock) gives way to the watch's own.
        if (anchor !in now - DAY..now + 60_000L) anchor = now
        var t = anchor
        val out = ArrayList<BeatInterval>()
        for ((ibi, status) in intervals.asReversed()) {
            if (status == 0 && ibi in 200..3_000) out += BeatInterval(t, ibi)
            t -= ibi
        }
        return out.asReversed()
    }
}
