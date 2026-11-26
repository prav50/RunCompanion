package app.runcompanion.service

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import app.runcompanion.core.EngineEvent
import app.runcompanion.core.HrSummary
import app.runcompanion.core.HrTargetMonitor
import app.runcompanion.core.Target
import app.runcompanion.core.PlannedSegment
import app.runcompanion.core.Planner
import app.runcompanion.core.Speech
import app.runcompanion.core.WorkoutCodec
import app.runcompanion.core.WorkoutEngine
import app.runcompanion.data.LapEntity
import app.runcompanion.data.Repository
import app.runcompanion.data.RunEntity
import app.runcompanion.data.SampleEntity
import app.runcompanion.data.SettingsStore
import app.runcompanion.data.FitAutoSave
import app.runcompanion.sync.StravaSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The single foreground workout service (spec section 9, decision 3). It owns the engine, keeps the
 * CPU awake with the screen off, turns engine events into cues, records the run and holds the
 * media session that Phase 4 will use for volume-button announcements.
 */
class WorkoutService : Service() {

    companion object {
        private const val TAG = "WorkoutService"
        const val ACTION_START = "app.runcompanion.START"
        const val ACTION_RECOVER = "app.runcompanion.RECOVER"
        const val ACTION_PAUSE = "app.runcompanion.PAUSE"
        const val ACTION_RESUME = "app.runcompanion.RESUME"
        const val ACTION_SKIP = "app.runcompanion.SKIP"
        const val ACTION_END = "app.runcompanion.END"
        const val EXTRA_WORKOUT_ID = "workoutId"
        private const val HR_USER = "workout"

        fun start(context: Context, workoutId: Long) {
            context.startForegroundService(
                Intent(context, WorkoutService::class.java).setAction(ACTION_START).putExtra(EXTRA_WORKOUT_ID, workoutId)
            )
        }

        fun recover(context: Context) {
            context.startForegroundService(Intent(context, WorkoutService::class.java).setAction(ACTION_RECOVER))
        }

        fun send(context: Context, action: String) {
            if (ActiveSession.state.value == null) return
            context.startService(Intent(context, WorkoutService::class.java).setAction(action))
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val db = Dispatchers.IO.limitedParallelism(1) // keeps database writes in order

    private lateinit var repo: Repository
    private lateinit var settings: SettingsStore
    private lateinit var cues: CuePlayer
    private lateinit var notification: WorkoutNotification
    private lateinit var recovery: RecoveryStore

    private var engine: WorkoutEngine? = null
    private var plan: List<PlannedSegment> = emptyList()
    private var workoutId: Long? = null
    private var workoutName = ""
    private var stepsJson = ""
    private var runId = 0L
    private var speed = 1
    private var startWall = 0L
    private var startElapsed = 0L
    private var nextSampleActive = 0L
    private val sampleBuffer = ArrayList<SampleEntity>()
    private var catchingUp = false
    private var loop: Job? = null
    private var starting = false
    private var startJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var mediaSession: MediaSession? = null

    // Phase 2: heart rate
    private lateinit var hr: HrSensor
    private val hrMonitor = HrTargetMonitor()
    private var workoutRealStart = 0L
    private var strapEverConnected = false
    private var strapLostSince: Long? = null
    private var strapLostAnnounced = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        repo = Repository.get(this)
        settings = SettingsStore.get(this)
        cues = CuePlayer(this) { settings.current }
        notification = WorkoutNotification(this)
        recovery = RecoveryStore(this)
        hr = HrSensor.get(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (!goForeground()) return START_NOT_STICKY
                if (engine == null && !starting) startWorkout(intent.getLongExtra(EXTRA_WORKOUT_ID, -1))
            }
            // A null intent means Android restarted us after killing the process.
            ACTION_RECOVER, null -> {
                if (engine == null && !starting) {
                    if (!recovery.exists()) { stopSelf(); return START_NOT_STICKY }
                    if (!goForeground()) {
                        notification.showResumePrompt()
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    recover()
                }
            }
            ACTION_PAUSE -> engine?.pause(runClock())
            ACTION_RESUME -> engine?.resume(runClock())
            ACTION_SKIP -> engine?.skip(runClock())
            ACTION_END -> if (engine == null && starting) { startJob?.cancel(); stopEverything() } else engine?.end(runClock())
        }
        publish()
        return START_STICKY
    }

    private fun goForeground(): Boolean = try {
        startForeground(
            WorkoutNotification.ID,
            notification.build(workoutName.ifEmpty { "workout" }, null, speed),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH,
        )
        true
    } catch (e: ForegroundServiceStartNotAllowedException) {
        Log.w(TAG, "Not allowed to start in the foreground", e)
        false
    } catch (e: SecurityException) {
        Log.e(TAG, "Missing permission for a health foreground service", e)
        false
    }

    // ---- clock ----

    /** Run-clock milliseconds since the workout started, multiplied by the test-mode speed. */
    private fun runClock(): Long = (SystemClock.elapsedRealtime() - startElapsed) * speed

    // ---- starting and recovering ----

    private fun startWorkout(id: Long) {
        starting = true
        startJob = scope.launch {
            val w = repo.getWorkout(id)
            if (w == null) { stopEverything(); return@launch }
            val s = settings.current
            workoutId = w.id; workoutName = w.name; stepsJson = WorkoutCodec.stepsToJson(w.steps)
            speed = s.testSpeed.coerceIn(1, 60)
            plan = Planner.plan(w)
            holdWakeAndSession()
            hr.acquire(HR_USER) // start connecting to the strap during the countdown
            notification.cancelResumePrompt()

            if (s.startCountdown) {
                for (n in 3 downTo 1) {
                    ActiveSession.state.value = ActiveState(0, workoutName, null, startCountdown = n, testSpeed = speed)
                    notification.update(notification.build(workoutName, null, speed, starting = n))
                    cues.speak(n.toString(), interrupt = true)
                    cues.buzz(Buzz.TICK)
                    delay(1000)
                }
            }

            startWall = System.currentTimeMillis()
            startElapsed = SystemClock.elapsedRealtime()
            workoutRealStart = startElapsed
            nextSampleActive = 0
            runId = withContext(db) {
                repo.runs.insertRun(
                    RunEntity(
                        workoutId = workoutId, workoutName = workoutName, workoutStepsJson = stepsJson,
                        startTime = startWall, isTest = speed > 1, testSpeed = speed,
                    )
                )
            }
            val e = WorkoutEngine(plan, s.cueSettings(), ::onEvent)
            engine = e
            starting = false
            e.start()
            saveRecovery()
            runLoop()
        }
    }

    private fun recover() {
        val r = recovery.load()
        if (r == null) { recovery.clear(); stopEverything(); return }
        try {
            runId = r.runId; workoutId = r.workoutId; workoutName = r.workoutName; stepsJson = r.stepsJson
            speed = r.speed; startWall = r.startWall; nextSampleActive = r.nextSampleActive
            // Same boot: the monotonic clock is still valid. After a reboot, fall back to wall-clock time.
            startElapsed = if (r.bootCount == recovery.bootCount() && SystemClock.elapsedRealtime() >= r.startElapsed) r.startElapsed
            else SystemClock.elapsedRealtime() - (System.currentTimeMillis() - r.startWall)
            plan = Planner.plan(WorkoutCodec.parseStepsJson(r.stepsJson))
            val e = WorkoutEngine(plan, settings.current.cueSettings(), ::onEvent)
            e.restore(r.engine)
            engine = e
        } catch (ex: Exception) {
            Log.e(TAG, "Couldn't recover workout", ex)
            recovery.clear()
            stopEverything()
            return
        }
        notification.cancelResumePrompt()
        holdWakeAndSession()
        hr.acquire(HR_USER)
        workoutRealStart = SystemClock.elapsedRealtime()
        val e = engine!!
        // Catch up silently on anything missed while the app was dead, recording the laps.
        catchingUp = true
        e.tick(runClock())
        catchingUp = false
        if (!e.finished) {
            val st = e.status(runClock())
            st.current?.let { cues.speak(Speech.resumedAfterRestart(it, st.segmentRemainingMs)) }
            cues.buzz(Buzz.ALERT)
            runLoop()
        }
    }

    private fun holdWakeAndSession() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RunCompanion:workout")
                .apply { acquire(6 * 60 * 60 * 1000L) } // safety timeout: 6 hours
        }
        if (mediaSession == null) {
            mediaSession = MediaSession(this, "RunCompanion").apply {
                // Phase 4: setPlaybackToRemote(VolumeProvider) here turns the volume keys into announcement buttons.
                setPlaybackState(
                    PlaybackState.Builder()
                        .setState(PlaybackState.STATE_PLAYING, 0, 1f)
                        .setActions(PlaybackState.ACTION_PLAY_PAUSE)
                        .build()
                )
                setCallback(object : MediaSession.Callback() {})
                isActive = true
            }
        }
    }

    // ---- main loop ----

    private fun runLoop() {
        loop?.cancel()
        loop = scope.launch {
            var lastSave = SystemClock.elapsedRealtime()
            var lastNotify = lastSave
            while (isActive) {
                val e = engine ?: break
                if (e.finished) break
                val now = runClock()
                e.tick(now)
                recordSamples(e, now)
                heartRateTick(e, now)
                publish()
                val real = SystemClock.elapsedRealtime()
                if (real - lastSave >= 5_000) { saveRecovery(); lastSave = real }
                // Refresh the elapsed time shown in the notification now and then.
                if (real - lastNotify >= 30_000) { refreshNotification(); lastNotify = real }
                delay(if (speed > 1) 20L else 200L)
            }
        }
    }

    private fun recordSamples(e: WorkoutEngine, now: Long) {
        if (e.paused || e.finished) return
        val active = e.activeAt(now)
        while (nextSampleActive <= active) {
            val sampleRun = now - (active - nextSampleActive)
            // Phase 6 adds location and speed.
            sampleBuffer += SampleEntity(runId = runId, time = startWall + sampleRun, heartRate = hr.freshBpm())
            nextSampleActive += 1000
        }
        if (sampleBuffer.size >= 30) flushSamples()
    }

    private fun flushSamples() {
        if (sampleBuffer.isEmpty()) return
        val batch = ArrayList(sampleBuffer)
        sampleBuffer.clear()
        scope.launch(db) { repo.runs.insertSamples(batch) }
    }

    private fun saveRecovery() {
        val e = engine ?: return
        if (e.finished) return
        recovery.save(
            RecoveryData(
                runId, workoutId, workoutName, stepsJson, speed, startWall, startElapsed,
                recovery.bootCount(), nextSampleActive, e.snapshot(),
            )
        )
    }

    private fun publish() {
        val e = engine ?: return
        if (e.finished) return
        val bpm = hr.freshBpm()
        val s = settings.current
        ActiveSession.state.value = ActiveState(
            runId, workoutName, e.status(runClock()), testSpeed = speed,
            hr = bpm, hrZone = bpm?.let { s.hrZones()?.zoneOf(it) },
            hrLink = if (s.hrAddress != null) hr.state.value.link else null,
        )
    }

    /** Strap dropout / reconnection announcements and target-zone warnings (Phase 2). */
    private fun heartRateTick(e: WorkoutEngine, now: Long) {
        val s = settings.current
        if (s.hrAddress == null || e.paused || e.finished) return
        val bpm = hr.freshBpm()
        val real = SystemClock.elapsedRealtime()
        if (bpm != null) {
            // Say so if it came back after a dropout, or connected late (more than 20 s into the run).
            if (strapLostAnnounced || (!strapEverConnected && real - workoutRealStart > 20_000)) {
                cues.speak(Speech.STRAP_CONNECTED)
                cues.buzz(Buzz.ALERT)
            }
            strapEverConnected = true
            strapLostSince = null
            strapLostAnnounced = false
        } else if (strapEverConnected && !strapLostAnnounced) {
            val since = strapLostSince ?: real.also { strapLostSince = it }
            if (real - since >= 10_000) {
                strapLostAnnounced = true
                cues.speak(Speech.STRAP_LOST)
                cues.buzz(Buzz.ALERT)
            }
        }
        if (!s.zoneAlerts) return
        val cur = e.status(now).current ?: return
        val target = (cur.segment.target as? Target.HrZone)?.zone
        hrMonitor.update(e.activeAt(now), cur.index, target, bpm, s.hrZones())?.let {
            cues.speak(Speech.zoneAlert(it))
            cues.buzz(Buzz.ALERT)
        }
    }

    private fun refreshNotification() {
        val e = engine ?: return
        if (e.finished) return
        notification.update(notification.build(workoutName, e.status(runClock()), speed))
    }

    // ---- engine events → cues, recording and display ----

    private fun onEvent(event: EngineEvent) {
        val silent = catchingUp
        when (event) {
            is EngineEvent.Started -> {
                cues.speak(Speech.start(workoutName, event.first), interrupt = true)
                cues.buzz(Buzz.START)
            }
            is EngineEvent.SegmentStarted -> if (!silent) {
                cues.speak(Speech.segment(event.segment), interrupt = true)
                cues.buzz(if (event.segment.segment.type.isEffort) Buzz.RUN else Buzz.EASE)
            }
            is EngineEvent.CountdownAnnounce -> if (!silent) {
                cues.speak(Speech.countdown(event.seconds))
                cues.buzz(Buzz.TICK)
            }
            is EngineEvent.CountdownTick -> if (!silent) {
                cues.beep(event.n)
                cues.buzz(Buzz.TICK)
            }
            is EngineEvent.Halfway -> if (!silent) cues.speak(Speech.halfway(event.remainingMs))
            is EngineEvent.PeriodicStatus -> if (!silent) {
                val hrText = hr.freshBpm()?.let { " " + Speech.heartRate(it, settings.current.hrZones()?.zoneOf(it)) } ?: ""
                cues.speak(Speech.status(event.activeMs, event.remainingMs) + hrText)
            }
            is EngineEvent.Paused -> {
                cues.speak(Speech.PAUSED, interrupt = true)
                cues.buzz(Buzz.TICK)
            }
            is EngineEvent.Resumed -> {
                cues.speak(Speech.RESUMED, interrupt = true)
                cues.buzz(Buzz.TICK)
            }
            is EngineEvent.LapCompleted -> saveLap(event)
            is EngineEvent.Finished -> {
                cues.speak(if (event.completed) Speech.complete(event.activeMs) else Speech.ended(event.activeMs), interrupt = true)
                cues.buzz(Buzz.COMPLETE)
                finishRun(event)
            }
        }
        if (event !is EngineEvent.CountdownTick && event !is EngineEvent.LapCompleted && !silent) {
            scope.launch { refreshNotification() } // after the engine has finished updating its state
        }
        if (event is EngineEvent.SegmentStarted || event is EngineEvent.Paused || event is EngineEvent.Resumed) saveRecovery()
    }

    private fun saveLap(event: EngineEvent.LapCompleted) {
        val lap = event.lap
        val seg = plan[lap.segmentIndex]
        val entity = LapEntity(
            runId = runId, lapIndex = lap.lapIndex, segmentIndex = lap.segmentIndex,
            segmentType = seg.segment.type.json, segmentName = seg.segment.name,
            repeatNumber = seg.repeatNumber, repeatCount = seg.repeatCount,
            startTime = startWall + lap.startRunMs, endTime = startWall + lap.endRunMs,
            activeMs = lap.activeMs, plannedMs = lap.plannedMs, skipped = lap.skipped,
        )
        scope.launch(db) { repo.runs.insertLap(entity) }
    }

    private fun finishRun(event: EngineEvent.Finished) {
        loop?.cancel()
        flushSamples()
        recovery.clear()
        val id = runId
        scope.launch {
            withContext(db) {
                val run = repo.runs.get(id) ?: return@withContext
                if (repo.runs.laps(id).isEmpty()) {
                    repo.runs.deleteRun(id) // ended before anything happened: nothing worth keeping
                } else {
                    // Phase 2: average and max heart rate for the run and for each lap.
                    val readings = repo.runs.samples(id).filter { it.heartRate != null }
                    val runHr = HrSummary.of(readings.map { it.heartRate!! })
                    if (runHr != null) {
                        repo.runs.updateLaps(repo.runs.laps(id).map { l ->
                            val lapHr = HrSummary.of(readings.filter { it.time >= l.startTime && it.time < l.endTime }.map { it.heartRate!! })
                            l.copy(avgHr = lapHr?.avg, maxHr = lapHr?.max)
                        })
                    }
                    repo.runs.updateRun(
                        run.copy(
                            endTime = startWall + event.runMs, elapsedMs = event.runMs, timerMs = event.activeMs,
                            completed = event.completed, finished = true,
                            avgHr = runHr?.avg, maxHr = runHr?.max,
                        )
                    )
                    // Phase 5: queue the upload (only if Strava is connected and this isn't a test run).
                    runCatching { StravaSync.onRunFinished(this@WorkoutService, id) }
                        .onFailure { Log.w(TAG, "Couldn't queue Strava upload", it) }
                    // Save a FIT file for uploading to Strava or Garmin Connect by hand.
                    runCatching { FitAutoSave.get(this@WorkoutService).onRunFinished(repo, id) }
                        .onFailure { Log.w(TAG, "Couldn't save FIT file", it) }
                }
            }
            ActiveSession.finishedRunId.value = id
            ActiveSession.state.value = null
            // Let the final cue finish speaking before the service (and its voice) shut down.
            val deadline = SystemClock.elapsedRealtime() + 8_000
            delay(500)
            while (cues.isSpeaking && SystemClock.elapsedRealtime() < deadline) delay(200)
            stopEverything()
        }
    }

    private fun stopEverything() {
        starting = false
        hr.release(HR_USER)
        ActiveSession.state.value = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        // If we're destroyed mid-run (not via finish), keep the recovery file so the run can carry on.
        engine?.let { if (!it.finished) { flushSamples(); saveRecovery() } }
        loop?.cancel()
        mediaSession?.release()
        wakeLock?.let { if (it.isHeld) it.release() }
        cues.shutdown()
        hr.release(HR_USER)
        scope.cancel()
        super.onDestroy()
    }
}
