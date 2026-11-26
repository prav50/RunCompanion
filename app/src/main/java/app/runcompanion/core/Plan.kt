package app.runcompanion.core

/** One segment of a workout, in the order it will be run, with its place in any repeat block. */
data class PlannedSegment(
    val index: Int,
    val segment: Segment,
    /** 1-based repeat number if this segment is inside a repeat block. */
    val repeatNumber: Int? = null,
    val repeatCount: Int? = null,
    /** True for the first segment of each repeat (where "Repeat 2 of 3" is announced). */
    val firstInRepeat: Boolean = false,
) {
    val durationMs: Long get() = segment.durationMs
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

    fun totalMs(w: Workout): Long = plan(w).sumOf { it.durationMs }

    /** e.g. "5 min walk · 6 × (6 min run / 2 min walk)" */
    fun summary(w: Workout): String = w.steps.joinToString(" · ") { step ->
        when (step) {
            is Segment -> segmentSummary(step)
            is RepeatBlock -> {
                val inner = step.segments.joinToString(" / ") { segmentSummary(it) }
                if (step.count == 1) inner else "${step.count} × ($inner)"
            }
        }
    }

    private fun segmentSummary(s: Segment): String = "${shortDuration(s.durationMs)} ${s.name.lowercase()}"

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
