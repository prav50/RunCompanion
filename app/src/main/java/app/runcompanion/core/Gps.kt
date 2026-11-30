package app.runcompanion.core

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Phase 6: GPS logic that needs no Android — distance from location fixes, smoothed pace,
 * kilometre marks and pace-target alerts. Unit-tested in GpsTest.
 */

/** One location reading. [timeMs] is any steadily increasing clock (the service uses elapsed realtime). */
data class GpsFix(
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float,
    val speedMps: Float? = null,
)

object Geo {
    private const val EARTH_RADIUS_M = 6_371_008.8

    /** Great-circle distance in metres. */
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_RADIUS_M * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }

    /** The point [m] metres north and [e] metres east of a start point (for tests and test mode). */
    fun offset(lat: Double, lon: Double, northM: Double, eastM: Double): Pair<Double, Double> {
        val dLat = northM / EARTH_RADIUS_M
        val dLon = eastM / (EARTH_RADIUS_M * cos(Math.toRadians(lat)))
        return (lat + Math.toDegrees(dLat)) to (lon + Math.toDegrees(dLon))
    }
}

/**
 * Adds up distance from GPS fixes while the workout is running.
 *  - Fixes less accurate than [maxAccuracyM] are ignored (common in the first seconds, under trees, near buildings).
 *  - A fix implying more than [maxSpeedMps] from the last one is treated as a jump and ignored.
 *  - Distance only moves on once the position has changed by [minStepM], so standing still doesn't
 *    slowly add up GPS wander. Slow walking still counts in full: the anchor stays put until the step is reached.
 * Call [gap] after a pause so ground covered while paused isn't counted.
 */
class DistanceTracker(
    private val maxAccuracyM: Float = 20f,
    private val maxSpeedMps: Double = 10.0,
    private val minStepM: Double = 4.0,
) {
    var distanceM = 0.0
        private set
    private var anchor: GpsFix? = null

    /** True once a usable fix has been seen. */
    val hasFix: Boolean get() = anchor != null

    /** Returns true if the fix was used (accurate enough). */
    fun add(fix: GpsFix): Boolean {
        if (fix.accuracyM > maxAccuracyM) return false
        val a = anchor
        if (a == null) { anchor = fix; return true }
        val dt = (fix.timeMs - a.timeMs) / 1000.0
        if (dt <= 0) return false
        val d = Geo.distanceM(a.lat, a.lon, fix.lat, fix.lon)
        if (d / dt > maxSpeedMps) {
            // A jump. If the anchor is old (signal lost for a while), start again from here without adding.
            if (dt > 15) anchor = fix
            return false
        }
        if (d >= minStepM) {
            distanceM += d
            anchor = fix
        }
        return true
    }

    /** Forget the last position: the next fix starts a new stretch (after a pause, or recovery). */
    fun gap() { anchor = null }

    /** After the app was restarted mid-run. */
    fun restore(distance: Double) { distanceM = distance; anchor = null }
}

/** Pace over the last [windowMs] of active time, so cues and the screen aren't jumpy. */
class PaceSmoother(private val windowMs: Long = 30_000) {
    private val points = ArrayDeque<Pair<Long, Double>>()

    fun add(activeMs: Long, distanceM: Double) {
        if (points.isNotEmpty() && activeMs <= points.last().first) return
        points.addLast(activeMs to distanceM)
        while (points.size > 2 && points.first().first < activeMs - windowMs) points.removeFirst()
    }

    fun clear() = points.clear()

    /** Seconds per km, or null if there isn't enough movement yet (or you've stopped). */
    fun secPerKm(): Int? {
        if (points.size < 2) return null
        val (t0, d0) = points.first()
        val (t1, d1) = points.last()
        val dt = t1 - t0
        val dd = d1 - d0
        if (dt < 10_000 || dd < 15) return null
        return ((dt / 1000.0) / (dd / 1000.0)).toInt().takeIf { it in 120 until 3600 }
    }
}

/** A kilometre mark reached, with the stats for the kilometre just finished. */
data class KmMark(val km: Int, val paceSecPerKm: Int, val avgHr: Int?)

/** Notices each whole kilometre and works out the pace and average heart rate for it. */
class KmTracker {
    var lastKm = 0
        private set
    var lastKmActiveMs = 0L
        private set
    private var hrSum = 0L
    private var hrCount = 0

    /** Call once a second while running. Returns a mark when a new kilometre has been reached. */
    fun update(activeMs: Long, distanceM: Double, hr: Int?): KmMark? {
        if (hr != null) { hrSum += hr; hrCount++ }
        val km = (distanceM / 1000).toInt()
        if (km <= lastKm) return null
        val kms = km - lastKm
        val mark = KmMark(km, ((activeMs - lastKmActiveMs) / 1000 / kms).toInt(), if (hrCount > 0) (hrSum / hrCount).toInt() else null)
        lastKm = km
        lastKmActiveMs = activeMs
        hrSum = 0; hrCount = 0
        return mark
    }

    fun restore(km: Int, atActiveMs: Long) { lastKm = km; lastKmActiveMs = atActiveMs; hrSum = 0; hrCount = 0 }
}

/** What the optional kilometre readout says, in the order chosen in Settings. */
enum class KmItem(val key: String, val label: String) {
    DISTANCE("distance", "Distance (\"2 K\")"),
    HEART_RATE("hr", "Heart rate"),
    SEGMENT("segment", "Current segment (name, time left, position)"),
    LAST_KM_PACE("pace", "Pace for the last kilometre"),
    LAST_KM_HR("kmhr", "Average heart rate for the last kilometre"),
    ELAPSED("elapsed", "Total elapsed time");

    companion object {
        val DEFAULT = listOf(DISTANCE, HEART_RATE, SEGMENT)
        fun parse(s: String): List<KmItem> = s.split(',').mapNotNull { k -> entries.firstOrNull { it.key == k.trim() } }.distinct()
        fun format(items: List<KmItem>): String = items.joinToString(",") { it.key }
    }
}

data class PaceAlert(val paceSecPerKm: Int, val target: Target.PaceRange, val tooSlow: Boolean)

/**
 * Decides when to say "Pace 5 42, too slow". Like the heart-rate monitor: quiet for the first
 * [graceMs] of a segment, speaks once pace has been outside the range for [outForMs], then
 * repeats no more than every [repeatMs]. Times are active (workout clock) milliseconds.
 */
class PaceTargetMonitor(
    private val graceMs: Long = 30_000,
    private val outForMs: Long = 20_000,
    private val repeatMs: Long = 90_000,
) {
    private var segmentIndex = -1
    private var segmentStart = 0L
    private var outDirection = 0
    private var outSince = 0L
    private var lastAlert = Long.MIN_VALUE / 2

    fun update(activeMs: Long, index: Int, target: Target.PaceRange?, paceSecPerKm: Int?): PaceAlert? {
        if (index != segmentIndex) {
            segmentIndex = index
            segmentStart = activeMs
            outDirection = 0
            lastAlert = Long.MIN_VALUE / 2
        }
        if (target == null || paceSecPerKm == null) { outDirection = 0; return null }
        if (activeMs - segmentStart < graceMs) return null
        val direction = when {
            paceSecPerKm > target.slowSecPerKm -> 1   // slower than the range
            paceSecPerKm < target.fastSecPerKm -> -1  // faster than the range
            else -> 0
        }
        if (direction == 0) { outDirection = 0; return null }
        if (direction != outDirection) { outDirection = direction; outSince = activeMs }
        if (activeMs - outSince >= outForMs && activeMs - lastAlert >= repeatMs) {
            lastAlert = activeMs
            return PaceAlert(paceSecPerKm, target, tooSlow = direction > 0)
        }
        return null
    }
}
