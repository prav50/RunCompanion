package app.runcompanion.core

/*
 * Phase 2: heart-rate logic that needs no Android — zones, parsing the strap's Bluetooth messages,
 * and deciding when to warn about being outside a segment's target zone. Unit-tested in HeartRateTest.
 */

/** Five heart-rate zones, given by the lowest bpm of each (zone 1 … zone 5). */
data class HrZones(val lows: List<Int>) {
    init {
        require(lows.size == 5) { "Need five zones" }
        require(lows.zipWithNext().all { (a, b) -> b > a }) { "Each zone must start higher than the one before" }
    }

    /** 1–5, or 0 when below zone 1. */
    fun zoneOf(bpm: Int): Int = lows.indexOfLast { bpm >= it } + 1

    /** The bpm range of zone [z] (1–5). Zone 5 has no real upper limit. */
    fun range(z: Int): IntRange = lows[z - 1]..((lows.getOrNull(z) ?: 251) - 1)

    fun label(z: Int): String {
        val r = range(z)
        return if (z == 5) "${r.first}+ bpm" else "${r.first}–${r.last} bpm"
    }

    companion object {
        /** Garmin's default %-of-max-HR zones: 50, 60, 70, 80, 90 %. */
        fun fromMax(maxHr: Int): HrZones = HrZones(listOf(50, 60, 70, 80, 90).map { (maxHr * it + 50) / 100 })

        /** "120,135,150,165,178" → zones, or null if it isn't five rising numbers. */
        fun parse(text: String): HrZones? {
            val n = text.split(',', ' ', ';').filter { it.isNotBlank() }.map { it.trim().toIntOrNull() ?: return null }
            if (n.size != 5 || n.any { it !in 30..250 }) return null
            return runCatching { HrZones(n) }.getOrNull()
        }
    }
}

/** Parses the standard Bluetooth Heart Rate Measurement (0x2A37) that the Polar H10 and other straps send. */
object HrMeasurement {
    /** Returns bpm, or null if the message is malformed or reports 0. */
    fun parse(value: ByteArray): Int? {
        if (value.size < 2) return null
        val flags = value[0].toInt() and 0xFF
        val bpm = if (flags and 0x01 != 0) {
            if (value.size < 3) return null
            (value[1].toInt() and 0xFF) or ((value[2].toInt() and 0xFF) shl 8)
        } else {
            value[1].toInt() and 0xFF
        }
        return bpm.takeIf { it in 20..250 }
    }
}

/** Average and maximum of a set of readings, ignoring gaps. */
data class HrSummary(val avg: Int, val max: Int) {
    companion object {
        fun of(readings: List<Int>): HrSummary? =
            if (readings.isEmpty()) null else HrSummary((readings.sum().toDouble() / readings.size + 0.5).toInt(), readings.max())
    }
}

data class ZoneAlert(val bpm: Int, val targetZone: Int, val above: Boolean)

/**
 * Decides when to say "Heart rate 168, above zone 3". It waits for heart rate to settle after each
 * segment change ([graceMs]), only speaks once the reading has stayed outside the zone for [outForMs],
 * and then repeats no more than every [repeatMs]. All times are active (workout clock) milliseconds.
 */
class HrTargetMonitor(
    private val graceMs: Long = 60_000,
    private val outForMs: Long = 20_000,
    private val repeatMs: Long = 90_000,
) {
    private var segmentIndex = -1
    private var segmentStart = 0L
    private var outDirection = 0
    private var outSince = 0L
    private var lastAlert = Long.MIN_VALUE / 2

    fun update(activeMs: Long, index: Int, targetZone: Int?, bpm: Int?, zones: HrZones?): ZoneAlert? {
        if (index != segmentIndex) {
            segmentIndex = index
            segmentStart = activeMs
            outDirection = 0
            lastAlert = Long.MIN_VALUE / 2
        }
        if (targetZone == null || targetZone !in 1..5 || bpm == null || zones == null) { outDirection = 0; return null }
        if (activeMs - segmentStart < graceMs) return null
        val range = zones.range(targetZone)
        val direction = when {
            bpm > range.last -> 1
            bpm < range.first -> -1
            else -> 0
        }
        if (direction == 0) { outDirection = 0; return null }
        if (direction != outDirection) { outDirection = direction; outSince = activeMs }
        if (activeMs - outSince >= outForMs && activeMs - lastAlert >= repeatMs) {
            lastAlert = activeMs
            return ZoneAlert(bpm, targetZone, above = direction > 0)
        }
        return null
    }
}
