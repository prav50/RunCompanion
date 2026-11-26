package app.runcompanion.core

/*
 * The workout engine (spec section 9, decision 2): steps through a planned workout and emits events.
 * Voice, vibration, the screen, the notification and the recorder only listen to these events.
 *
 * Time is supplied by the caller as "run clock" milliseconds: 0 at the moment the workout starts,
 * already multiplied by the test-mode speed. The engine handles pauses itself, so
 *   active time = run clock − total time spent paused.
 * It holds no threads or Android objects, so it is fully unit-testable and its state can be
 * snapshotted to disk for crash recovery.
 */

data class CueSettings(
    val countdownBeforeChange: Boolean = true,
    val countdownSeconds: Int = 5,
    val halfway: Boolean = false,
    /** Halfway is only called in segments at least this long. */
    val halfwayMinMs: Long = 4 * 60_000L,
    val periodicStatus: Boolean = false,
    val periodicMs: Long = 5 * 60_000L,
)

data class LapRecord(
    val lapIndex: Int,
    val segmentIndex: Int,
    val startRunMs: Long,
    val endRunMs: Long,
    /** Active (timer) time in the lap, excluding pauses. */
    val activeMs: Long,
    val plannedMs: Long,
    val skipped: Boolean,
)

sealed interface EngineEvent {
    data class Started(val first: PlannedSegment) : EngineEvent
    data class SegmentStarted(val segment: PlannedSegment, val afterSkip: Boolean) : EngineEvent
    data class LapCompleted(val lap: LapRecord) : EngineEvent
    data class CountdownAnnounce(val seconds: Int, val next: PlannedSegment?) : EngineEvent
    data class CountdownTick(val n: Int) : EngineEvent
    data class Halfway(val segment: PlannedSegment, val remainingMs: Long) : EngineEvent
    data class PeriodicStatus(val activeMs: Long, val remainingMs: Long) : EngineEvent
    data object Paused : EngineEvent
    data object Resumed : EngineEvent
    data class Finished(val completed: Boolean, val activeMs: Long, val runMs: Long) : EngineEvent
}

data class EngineStatus(
    val current: PlannedSegment?,
    val next: PlannedSegment?,
    val segmentRemainingMs: Long,
    val segmentElapsedMs: Long,
    val activeMs: Long,
    val runMs: Long,
    val workoutRemainingMs: Long,
    val paused: Boolean,
    val finished: Boolean,
)

/** Everything needed to rebuild the engine after the app is killed. */
data class EngineSnapshot(
    val index: Int,
    val segStartActive: Long,
    val segStartRun: Long,
    val pausedTotal: Long,
    val pausedAt: Long?,
    val countdownAnnounced: Boolean,
    val lastTick: Int,
    val halfwayFired: Boolean,
    val nextStatusAt: Long,
    val lapCount: Int,
    val started: Boolean,
    val finished: Boolean,
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "index" to index, "segStartActive" to segStartActive, "segStartRun" to segStartRun,
        "pausedTotal" to pausedTotal, "pausedAt" to pausedAt, "countdownAnnounced" to countdownAnnounced,
        "lastTick" to lastTick, "halfwayFired" to halfwayFired, "nextStatusAt" to nextStatusAt,
        "lapCount" to lapCount, "started" to started, "finished" to finished,
    )

    companion object {
        fun fromMap(m: Map<*, *>): EngineSnapshot {
            fun l(k: String) = (m[k] as Number).toLong()
            return EngineSnapshot(
                index = l("index").toInt(), segStartActive = l("segStartActive"), segStartRun = l("segStartRun"),
                pausedTotal = l("pausedTotal"), pausedAt = (m["pausedAt"] as? Number)?.toLong(),
                countdownAnnounced = m["countdownAnnounced"] == true, lastTick = l("lastTick").toInt(),
                halfwayFired = m["halfwayFired"] == true, nextStatusAt = l("nextStatusAt"),
                lapCount = l("lapCount").toInt(), started = m["started"] == true, finished = m["finished"] == true,
            )
        }
    }
}

class WorkoutEngine(
    val plan: List<PlannedSegment>,
    private val settings: CueSettings = CueSettings(),
    private val emit: (EngineEvent) -> Unit,
) {
    init {
        require(plan.isNotEmpty()) { "Workout has no segments" }
        require(plan.all { it.segment.endsBy == EndsBy.TIME && it.durationMs > 0 }) { "Phase 1 runs time-based segments only" }
    }

    val totalPlannedMs: Long = plan.sumOf { it.durationMs }

    private var index = 0
    private var segStartActive = 0L
    private var segStartRun = 0L
    private var pausedTotal = 0L
    private var pausedAt: Long? = null
    private var countdownAnnounced = false
    private var lastTick = Int.MAX_VALUE
    private var halfwayFired = false
    private var nextStatusAt = settings.periodicMs
    private var lapCount = 0
    private var started = false

    var finished = false
        private set

    val paused: Boolean get() = pausedAt != null

    fun activeAt(runMs: Long): Long = (pausedAt ?: runMs) - pausedTotal

    fun start() {
        check(!started) { "Already started" }
        started = true
        emit(EngineEvent.Started(plan[0]))
    }

    /** Advance to [runMs]. Call often (several times a second at normal speed). */
    fun tick(runMs: Long) {
        if (!started || finished || paused) return
        val active = activeAt(runMs)

        // Close every segment whose end has passed (more than one only after a stall or recovery).
        while (true) {
            val end = segStartActive + plan[index].durationMs
            if (active < end) break
            completeLap(endActive = end, endRun = end + pausedTotal, skipped = false)
            if (!advance(startActive = end, startRun = end + pausedTotal, afterSkip = false)) return
        }

        val seg = plan[index]
        val end = segStartActive + seg.durationMs
        val remaining = end - active
        val next = plan.getOrNull(index + 1)

        if (settings.countdownBeforeChange) {
            val cs = settings.countdownSeconds
            // Only count down in segments long enough for it to make sense.
            if (!countdownAnnounced && seg.durationMs >= (cs + 5) * 1000L && remaining <= cs * 1000L && remaining > 3000L) {
                countdownAnnounced = true
                emit(EngineEvent.CountdownAnnounce(cs, next))
            }
            if (seg.durationMs >= 8000L) {
                for (n in 3 downTo 1) {
                    if (remaining <= n * 1000L && lastTick > n) {
                        lastTick = n
                        emit(EngineEvent.CountdownTick(n))
                    }
                }
            }
        }

        if (settings.halfway && !halfwayFired && seg.durationMs >= settings.halfwayMinMs &&
            active - segStartActive >= seg.durationMs / 2
        ) {
            halfwayFired = true
            emit(EngineEvent.Halfway(seg, remaining))
        }

        if (settings.periodicStatus && active >= nextStatusAt) {
            while (nextStatusAt <= active) nextStatusAt += settings.periodicMs
            // Don't talk over an imminent segment change.
            if (remaining > 10_000L) emit(EngineEvent.PeriodicStatus(active, totalPlannedMs - active))
        }
    }

    fun pause(runMs: Long) {
        if (!started || finished || paused) return
        tick(runMs)
        if (finished) return
        pausedAt = runMs
        emit(EngineEvent.Paused)
    }

    fun resume(runMs: Long) {
        val at = pausedAt ?: return
        if (finished) return
        pausedTotal += runMs - at
        pausedAt = null
        emit(EngineEvent.Resumed)
    }

    /** End the current segment now and move to the next (or finish if it was the last). */
    fun skip(runMs: Long) {
        if (!started || finished) return
        if (!paused) tick(runMs)
        if (finished) return
        val active = activeAt(runMs)
        completeLap(endActive = active, endRun = runMs, skipped = true)
        advance(startActive = active, startRun = runMs, afterSkip = true)
    }

    /** Stop the workout early. The partial segment is kept as a lap if any time was spent in it. */
    fun end(runMs: Long) {
        if (!started || finished) return
        if (!paused) tick(runMs)
        if (finished) return
        val active = activeAt(runMs)
        if (active > segStartActive) completeLap(endActive = active, endRun = runMs, skipped = true)
        finished = true
        emit(EngineEvent.Finished(completed = false, activeMs = active, runMs = runMs))
    }

    fun status(runMs: Long): EngineStatus {
        val active = activeAt(runMs)
        val seg = plan.getOrNull(index)
        val segEnd = segStartActive + (seg?.durationMs ?: 0)
        val doneBefore = plan.take(index).sumOf { it.durationMs }
        val segElapsed = (active - segStartActive).coerceAtLeast(0)
        return EngineStatus(
            current = if (finished) null else seg,
            next = if (finished) null else plan.getOrNull(index + 1),
            segmentRemainingMs = if (finished) 0 else (segEnd - active).coerceAtLeast(0),
            segmentElapsedMs = segElapsed,
            activeMs = active,
            runMs = runMs,
            workoutRemainingMs = if (finished) 0 else
                (totalPlannedMs - doneBefore - minOf(segElapsed, seg?.durationMs ?: 0)).coerceAtLeast(0),
            paused = paused,
            finished = finished,
        )
    }

    fun snapshot() = EngineSnapshot(
        index, segStartActive, segStartRun, pausedTotal, pausedAt, countdownAnnounced, lastTick,
        halfwayFired, nextStatusAt, lapCount, started, finished,
    )

    fun restore(s: EngineSnapshot) {
        require(s.index in plan.indices) { "Snapshot doesn't match this workout" }
        index = s.index; segStartActive = s.segStartActive; segStartRun = s.segStartRun
        pausedTotal = s.pausedTotal; pausedAt = s.pausedAt; countdownAnnounced = s.countdownAnnounced
        lastTick = s.lastTick; halfwayFired = s.halfwayFired; nextStatusAt = s.nextStatusAt
        lapCount = s.lapCount; started = s.started; finished = s.finished
    }

    private fun completeLap(endActive: Long, endRun: Long, skipped: Boolean) {
        val seg = plan[index]
        emit(
            EngineEvent.LapCompleted(
                LapRecord(
                    lapIndex = lapCount++,
                    segmentIndex = index,
                    startRunMs = segStartRun,
                    endRunMs = endRun,
                    activeMs = endActive - segStartActive,
                    plannedMs = seg.durationMs,
                    skipped = skipped,
                )
            )
        )
    }

    /** Returns false if the workout is now finished. */
    private fun advance(startActive: Long, startRun: Long, afterSkip: Boolean): Boolean {
        if (index == plan.lastIndex) {
            finished = true
            // Reaching the end, even by skipping the final walk, counts as completing the workout.
            emit(EngineEvent.Finished(completed = true, activeMs = startActive, runMs = startRun))
            return false
        }
        index++
        segStartActive = startActive
        segStartRun = startRun
        countdownAnnounced = false
        lastTick = Int.MAX_VALUE
        halfwayFired = false
        emit(EngineEvent.SegmentStarted(plan[index], afterSkip))
        return true
    }
}
