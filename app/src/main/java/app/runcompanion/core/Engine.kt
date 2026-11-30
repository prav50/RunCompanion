package app.runcompanion.core

/*
 * The workout engine (spec section 9, decision 2): steps through a planned workout and emits events.
 * Voice, vibration, the screen, the notification and the recorder only listen to these events.
 *
 * Time is supplied by the caller as "run clock" milliseconds: 0 at the moment the workout starts,
 * already multiplied by the test-mode speed. The engine handles pauses itself, so
 *   active time = run clock − total time spent paused.
 * Distance (Phase 6) is supplied by the caller too, as metres covered while not paused.
 *
 * No automatic end (28 Nov): when the last segment finishes the engine emits PlanComplete and
 * carries on as one extra lap ("overtime") until end() is called. A free run is an empty plan,
 * which is in overtime from the start.
 *
 * It holds no threads or Android objects, so it is fully unit-testable and its state can be
 * snapshotted to disk for crash recovery.
 */

data class CueSettings(
    /** Beeps at 5-4-3-2 seconds left, then a longer one at 1 second (time-based segments). */
    val countdownBeforeChange: Boolean = true,
    val countdownSeconds: Int = 5,
    val halfway: Boolean = false,
    /** Halfway is only called in time segments at least this long… */
    val halfwayMinMs: Long = 4 * 60_000L,
    /** …or distance segments at least this long. */
    val halfwayMinM: Int = 800,
    val periodicStatus: Boolean = false,
    val periodicMs: Long = 5 * 60_000L,
)

data class LapRecord(
    val lapIndex: Int,
    /** Index in the plan, or [WorkoutEngine.EXTRA_LAP] for the time after the workout (and a free run). */
    val segmentIndex: Int,
    val startRunMs: Long,
    val endRunMs: Long,
    /** Active (timer) time in the lap, excluding pauses. */
    val activeMs: Long,
    val plannedMs: Long,
    val plannedDistanceM: Int? = null,
    val startDistanceM: Double = 0.0,
    val endDistanceM: Double = 0.0,
    val skipped: Boolean,
) {
    val distanceM: Double get() = endDistanceM - startDistanceM
}

sealed interface EngineEvent {
    /** [first] is null for a free run. */
    data class Started(val first: PlannedSegment?) : EngineEvent
    data class SegmentStarted(val segment: PlannedSegment, val afterSkip: Boolean) : EngineEvent
    data class LapCompleted(val lap: LapRecord) : EngineEvent
    /** [n] seconds left in the segment (5, 4, 3, 2, 1). */
    data class CountdownTick(val n: Int) : EngineEvent
    data class Halfway(val segment: PlannedSegment, val remainingMs: Long, val remainingM: Double?) : EngineEvent
    /** [remainingMs] is null when it can't be known (free run, after the workout, distance segments). */
    data class PeriodicStatus(val activeMs: Long, val remainingMs: Long?, val distanceM: Double) : EngineEvent
    /** The last segment has finished. Recording carries on as an extra lap until Stop. */
    data class PlanComplete(val activeMs: Long) : EngineEvent
    data object Paused : EngineEvent
    data object Resumed : EngineEvent
    data class Finished(val completed: Boolean, val activeMs: Long, val runMs: Long, val distanceM: Double) : EngineEvent
}

data class EngineStatus(
    /** Null after the workout (overtime) and in a free run. */
    val current: PlannedSegment?,
    val next: PlannedSegment?,
    val segmentRemainingMs: Long,
    /** Metres left in a distance segment; null for a time segment. */
    val segmentRemainingM: Double?,
    val segmentElapsedMs: Long,
    /** 0–1 through the current segment. */
    val segmentProgress: Float,
    val activeMs: Long,
    val runMs: Long,
    val distanceM: Double,
    /** Null when unknown (distance segments in the plan, free run, after the workout). */
    val workoutRemainingMs: Long?,
    val paused: Boolean,
    /** The plan is done (or it's a free run) and the run is carrying on until Stop. */
    val overtime: Boolean,
    val freeRun: Boolean,
    val finished: Boolean,
)

/** Everything needed to rebuild the engine after the app is killed. */
data class EngineSnapshot(
    val index: Int,
    val segStartActive: Long,
    val segStartRun: Long,
    val pausedTotal: Long,
    val pausedAt: Long?,
    val lastTick: Int,
    val halfwayFired: Boolean,
    val nextStatusAt: Long,
    val lapCount: Int,
    val started: Boolean,
    val finished: Boolean,
    val overtime: Boolean = false,
    val segStartDistance: Double = 0.0,
    val distance: Double = 0.0,
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "index" to index, "segStartActive" to segStartActive, "segStartRun" to segStartRun,
        "pausedTotal" to pausedTotal, "pausedAt" to pausedAt,
        "lastTick" to lastTick, "halfwayFired" to halfwayFired, "nextStatusAt" to nextStatusAt,
        "lapCount" to lapCount, "started" to started, "finished" to finished,
        "overtime" to overtime, "segStartDistance" to segStartDistance, "distance" to distance,
    )

    companion object {
        fun fromMap(m: Map<*, *>): EngineSnapshot {
            fun l(k: String) = (m[k] as Number).toLong()
            fun d(k: String) = (m[k] as? Number)?.toDouble() ?: 0.0
            return EngineSnapshot(
                index = l("index").toInt(), segStartActive = l("segStartActive"), segStartRun = l("segStartRun"),
                pausedTotal = l("pausedTotal"), pausedAt = (m["pausedAt"] as? Number)?.toLong(),
                lastTick = l("lastTick").toInt(),
                halfwayFired = m["halfwayFired"] == true, nextStatusAt = l("nextStatusAt"),
                lapCount = l("lapCount").toInt(), started = m["started"] == true, finished = m["finished"] == true,
                overtime = m["overtime"] == true, segStartDistance = d("segStartDistance"), distance = d("distance"),
            )
        }
    }
}

class WorkoutEngine(
    val plan: List<PlannedSegment>,
    private val settings: CueSettings = CueSettings(),
    private val emit: (EngineEvent) -> Unit,
) {
    companion object {
        /** Segment index used for the extra lap after the workout, and for a free run. */
        const val EXTRA_LAP = -1
    }

    init {
        require(plan.all { (it.segment.endsBy == EndsBy.TIME && it.durationMs > 0) || (it.isDistance && (it.distanceM ?: 0) > 0) }) {
            "Segments must end by time or by distance"
        }
    }

    val freeRun: Boolean = plan.isEmpty()
    val hasDistance: Boolean = plan.any { it.isDistance }
    val totalPlannedMs: Long = plan.sumOf { it.durationMs }

    private var index = 0
    private var segStartActive = 0L
    private var segStartRun = 0L
    private var segStartDistance = 0.0
    private var distance = 0.0
    private var pausedTotal = 0L
    private var pausedAt: Long? = null
    private var lastTick = Int.MAX_VALUE
    private var halfwayFired = false
    private var nextStatusAt = settings.periodicMs
    private var lapCount = 0
    private var started = false

    /** After the last segment (or a free run): recording until Stop. */
    var overtime = false
        private set

    var finished = false
        private set

    val paused: Boolean get() = pausedAt != null

    fun activeAt(runMs: Long): Long = (pausedAt ?: runMs) - pausedTotal

    fun start() {
        check(!started) { "Already started" }
        started = true
        if (freeRun) overtime = true
        emit(EngineEvent.Started(plan.firstOrNull()))
    }

    /** Advance to [runMs], with [distanceM] covered so far. Call often (several times a second at normal speed). */
    fun tick(runMs: Long, distanceM: Double = distance) {
        if (distanceM > distance) distance = distanceM
        if (!started || finished || paused) return
        val active = activeAt(runMs)

        if (!overtime) {
            // Close every segment whose end has passed (more than one only after a stall or recovery).
            while (true) {
                val seg = plan[index]
                if (seg.isDistance) {
                    val endDist = segStartDistance + seg.distanceM!!
                    if (distance < endDist) break
                    completeLap(endActive = active, endRun = runMs, endDistance = endDist, skipped = false)
                    if (!advance(startActive = active, startRun = runMs, startDistance = endDist, afterSkip = false)) break
                } else {
                    val end = segStartActive + seg.durationMs
                    if (active < end) break
                    completeLap(endActive = end, endRun = end + pausedTotal, endDistance = distance, skipped = false)
                    if (!advance(startActive = end, startRun = end + pausedTotal, startDistance = distance, afterSkip = false)) break
                }
            }
        }

        if (!overtime) {
            val seg = plan[index]
            if (seg.isDistance) {
                val d = seg.distanceM!!
                if (settings.halfway && !halfwayFired && d >= settings.halfwayMinM && distance - segStartDistance >= d / 2.0) {
                    halfwayFired = true
                    emit(EngineEvent.Halfway(seg, 0, segStartDistance + d - distance))
                }
            } else {
                val remaining = segStartActive + seg.durationMs - active
                if (settings.countdownBeforeChange && seg.durationMs >= (settings.countdownSeconds + 3) * 1000L) {
                    // Seconds left, rounded up: 5 from 5.0 s down to 4.001 s, and so on. One tick per second,
                    // and only the latest one after a stall, so beeps never pile up.
                    val n = ((remaining + 999) / 1000).toInt()
                    if (n in 1..settings.countdownSeconds && n < lastTick) {
                        lastTick = n
                        emit(EngineEvent.CountdownTick(n))
                    }
                }
                if (settings.halfway && !halfwayFired && seg.durationMs >= settings.halfwayMinMs &&
                    active - segStartActive >= seg.durationMs / 2
                ) {
                    halfwayFired = true
                    emit(EngineEvent.Halfway(seg, remaining, null))
                }
            }
        }

        if (settings.periodicStatus && active >= nextStatusAt) {
            while (nextStatusAt <= active) nextStatusAt += settings.periodicMs
            // Don't talk over an imminent segment change.
            val seg = if (overtime) null else plan[index]
            val remaining = seg?.takeIf { !it.isDistance }?.let { segStartActive + it.durationMs - active }
            val justCompleted = overtime && !freeRun && active - segStartActive < 10_000L // don't talk over "Run complete"
            if ((remaining == null || remaining > 10_000L) && !justCompleted) {
                emit(EngineEvent.PeriodicStatus(active, workoutRemaining(active), distance))
            }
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

    /** End the current segment now and move to the next. Does nothing after the workout or in a free run. */
    fun skip(runMs: Long) {
        if (!started || finished || overtime) return
        if (!paused) tick(runMs)
        if (finished || overtime) return
        val active = activeAt(runMs)
        completeLap(endActive = active, endRun = runMs, endDistance = distance, skipped = true)
        advance(startActive = active, startRun = runMs, startDistance = distance, afterSkip = true)
    }

    /**
     * Stop (the only way a run ends). The current segment, or the extra lap after the workout,
     * is kept as a lap if any time was spent in it.
     */
    fun end(runMs: Long) {
        if (!started || finished) return
        if (!paused) tick(runMs)
        if (finished) return
        val active = activeAt(runMs)
        if (active > segStartActive) completeLap(endActive = active, endRun = runMs, endDistance = distance, skipped = !overtime)
        finished = true
        emit(EngineEvent.Finished(completed = overtime, activeMs = active, runMs = runMs, distanceM = distance))
    }

    private fun workoutRemaining(active: Long): Long? {
        if (overtime || hasDistance) return null
        val seg = plan[index]
        val doneBefore = plan.take(index).sumOf { it.durationMs }
        val segElapsed = (active - segStartActive).coerceIn(0, seg.durationMs)
        return (totalPlannedMs - doneBefore - segElapsed).coerceAtLeast(0)
    }

    fun status(runMs: Long): EngineStatus {
        val active = activeAt(runMs)
        val seg = if (overtime || finished) null else plan.getOrNull(index)
        val segElapsed = (active - segStartActive).coerceAtLeast(0)
        val remainingMs = seg?.takeIf { !it.isDistance }?.let { (segStartActive + it.durationMs - active).coerceAtLeast(0) } ?: 0
        val remainingM = seg?.takeIf { it.isDistance }?.let { (segStartDistance + it.distanceM!! - distance).coerceAtLeast(0.0) }
        val progress = when {
            seg == null -> 0f
            seg.isDistance -> ((distance - segStartDistance) / seg.distanceM!!).toFloat()
            else -> segElapsed.toFloat() / seg.durationMs
        }.coerceIn(0f, 1f)
        return EngineStatus(
            current = seg,
            next = if (seg == null) null else plan.getOrNull(index + 1),
            segmentRemainingMs = remainingMs,
            segmentRemainingM = remainingM,
            segmentElapsedMs = segElapsed,
            segmentProgress = progress,
            activeMs = active,
            runMs = runMs,
            distanceM = distance,
            workoutRemainingMs = if (finished) null else workoutRemaining(active),
            paused = paused,
            overtime = overtime,
            freeRun = freeRun,
            finished = finished,
        )
    }

    fun snapshot() = EngineSnapshot(
        index, segStartActive, segStartRun, pausedTotal, pausedAt, lastTick,
        halfwayFired, nextStatusAt, lapCount, started, finished, overtime, segStartDistance, distance,
    )

    fun restore(s: EngineSnapshot) {
        require(s.index in 0..plan.size && (s.overtime || s.index < plan.size)) { "Snapshot doesn't match this workout" }
        index = s.index; segStartActive = s.segStartActive; segStartRun = s.segStartRun
        pausedTotal = s.pausedTotal; pausedAt = s.pausedAt
        lastTick = s.lastTick; halfwayFired = s.halfwayFired; nextStatusAt = s.nextStatusAt
        lapCount = s.lapCount; started = s.started; finished = s.finished
        overtime = s.overtime; segStartDistance = s.segStartDistance; distance = s.distance
    }

    private fun completeLap(endActive: Long, endRun: Long, endDistance: Double, skipped: Boolean) {
        val seg = if (overtime) null else plan[index]
        emit(
            EngineEvent.LapCompleted(
                LapRecord(
                    lapIndex = lapCount++,
                    segmentIndex = seg?.index ?: EXTRA_LAP,
                    startRunMs = segStartRun,
                    endRunMs = endRun,
                    activeMs = endActive - segStartActive,
                    plannedMs = seg?.durationMs ?: 0,
                    plannedDistanceM = seg?.distanceM,
                    startDistanceM = segStartDistance,
                    endDistanceM = endDistance,
                    skipped = skipped,
                )
            )
        )
    }

    /** Moves to the next segment. Returns false when the plan is done (now in overtime). */
    private fun advance(startActive: Long, startRun: Long, startDistance: Double, afterSkip: Boolean): Boolean {
        segStartActive = startActive
        segStartRun = startRun
        segStartDistance = startDistance
        lastTick = Int.MAX_VALUE
        halfwayFired = false
        if (index == plan.lastIndex) {
            // Reaching the end, even by skipping the final walk, completes the workout. Keep recording.
            index = plan.size
            overtime = true
            emit(EngineEvent.PlanComplete(startActive))
            return false
        }
        index++
        emit(EngineEvent.SegmentStarted(plan[index], afterSkip))
        return true
    }
}
