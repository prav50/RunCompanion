package app.runcompanion.core

/** One segment of a workout, in the order it will be run, with its place in any repeat block. */
data class PlannedSegment(
    val index: Int,
    val segment: Segment,
    /** 1-based repeat number if this segment is inside a repeat block. */
    val repeatNumber: Int? = null,
    val repeatCount: Int? = null,
    /** True for the first segment of each repeat. */
    val firstInRepeat: Boolean = false,
) {
    /** Planned time for time-based segments; 0 for distance-based ones. */
    val durationMs: Long get() = if (segment.isDistance) 0 else segment.durationMs
    /** Planned distance for distance-based segments (Phase 6); null for time-based ones. */
    val distanceM: Int? get() = if (segment.isDistance) segment.distanceM else null
    val isDistance: Boolean get() = segment.isDistance
    /** "2 of 6", or null outside a repeat block. */
    val position: String? get() = if (repeatCount != null && repeatCount > 1) "$repeatNumber of $repeatCount" else null
}

object Planner {

    fun plan(w: Workout): List<PlannedSegment> = plan(w.steps)

    fun plan(steps: List<Step>): List<PlannedSegment> {
        val out = ArrayList<PlannedSegment>()
        for (step in steps) {
            when (step) {
                is Segment -> out += PlannedSegment(out.size, step)
                is RepeatBlock -> for (r in 1..step.count) {
                    step.segments.forEachIndexed { i, s ->
                        out += PlannedSegment(out.size, s, r, step.count, firstInRepeat = i == 0)
                    }
                }
            }
        }
        return out
    }

    /** Total planned time of the time-based segments. */
    fun totalMs(w: Workout): Long = plan(w).sumOf { it.durationMs }

    /** Total planned distance of the distance-based segments, in metres. */
    fun totalDistanceM(w: Workout): Int = plan(w).sumOf { it.distanceM ?: 0 }

    /** "38 min", "2.4 km", or "20 min + 2.4 km" for a workout mixing both. */
    fun totalLabel(w: Workout): String {
        val ms = totalMs(w)
        val m = totalDistanceM(w)
        return when {
            m == 0 -> shortDuration(ms)
            ms == 0L -> shortDistance(m)
            else -> "${shortDuration(ms)} + ${shortDistance(m)}"
        }
    }

    fun hasDistance(w: Workout): Boolean = plan(w).any { it.isDistance }

    /** e.g. "5 min walk · 6 × (6 min run / 2 min walk)" or "6 × (400 m run / 1:30 walk)" */
    fun summary(w: Workout): String = w.steps.joinToString(" · ") { step ->
        when (step) {
            is Segment -> segmentSummary(step)
            is RepeatBlock -> {
                val inner = step.segments.joinToString(" / ") { segmentSummary(it) }
                if (step.count == 1) inner else "${step.count} × ($inner)"
            }
        }
    }

    /** "10 min" or "400 m" */
    fun segmentAmount(s: Segment): String =
        if (s.isDistance) shortDistance(s.distanceM ?: 0) else shortDuration(s.durationMs)

    private fun segmentSummary(s: Segment): String = "${segmentAmount(s)} ${s.name.lowercase()}"

    /** "10 min", "1:30", "1 h 05 min" */
    fun shortDuration(ms: Long): String {
        val total = ms / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return when {
            h > 0 -> if (s == 0L) "$h h %02d min".format(m) else "%d:%02d:%02d".format(h, m, s)
            s == 0L -> "$m min"
            m == 0L -> "$s s"
            else -> "%d:%02d".format(m, s)
        }
    }

    /** "400 m", "1 km", "1.5 km", "2.25 km" */
    fun shortDistance(m: Int): String =
        if (m < 1000) "$m m" else trimDecimals(m / 1000.0, 2) + " km"

    /** Recorded distance: "4.27 km" (two decimals under 10 km, then one). */
    fun km(m: Double): String = if (m < 10_000) "%.2f km".format(m / 1000) else "%.1f km".format(m / 1000)

    /** Pace as "5:42" (min:sec per km), or "--:--" when unknown. */
    fun pace(secPerKm: Int?): String = if (secPerKm == null || secPerKm <= 0 || secPerKm >= 60 * 60) "--:--"
        else "%d:%02d".format(secPerKm / 60, secPerKm % 60)

    /** Average pace in s/km for a time and distance, or null if the distance is too short to mean anything. */
    fun paceSecPerKm(ms: Long, m: Double?): Int? =
        if (m == null || m < 10) null else ((ms / 1000.0) / (m / 1000.0)).toInt().takeIf { it in 60 until 3600 }

    private fun trimDecimals(v: Double, places: Int): String =
        "%.${places}f".format(v).trimEnd('0').trimEnd('.')

    /** Clock display: "4:05", "1:02:33" */
    fun clock(ms: Long): String {
        val total = (maxOf(0L, ms) + 999) / 1000 // round up, so a countdown never shows 0:00 early
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    /** Elapsed display (rounds down): "4:05" */
    fun elapsedClock(ms: Long): String {
        val total = maxOf(0L, ms) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
