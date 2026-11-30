package app.runcompanion.service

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
import app.runcompanion.core.DistanceTracker
import app.runcompanion.core.EngineEvent
import app.runcompanion.core.GpsFix
import app.runcompanion.core.HrSummary
import app.runcompanion.core.HrTargetMonitor
import app.runcompanion.core.KmMark
import app.runcompanion.core.KmTracker
import app.runcompanion.core.PaceSmoother
import app.runcompanion.core.PaceTargetMonitor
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
 * media session that Phase 4 would use for volume-button announcements.
 *
 * Phase 6: when GPS is on it also runs as a location service, adds up distance from the GPS
 * readings, records position every second, and gives pace alerts and the kilometre readout.
 * In test mode there's no real GPS, so distance is simulated at a steady 6:00/km.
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
        /** Workout id meaning "free run": no workout, just record until Stop. */
        const val FREE_RUN_ID = -1L
        const val FREE_RUN_NAME = "Free run"
        /** Name of the lap recorded after the last segment, until Stop. */
        const val EXTRA_LAP_NAME = "After workout"
        private const val HR_USER = "workout"
        private const val GPS_USER = "workout"
        /** Test mode: simulated running speed, 6:00/km. */
        private const val TEST_MPS = 1000.0 / 360.0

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

    // Phase 6: GPS
    private lateinit var gps: GpsSensor
    /** The service is running as a location service (needed for GPS with the screen off). */
    private var locationForeground = false
    /** Distance is tracked for this run (GPS switched on; simulated in test mode). */
    private var distanceOn = false
    /** Real GPS readings are coming in (distance on, normal speed, location allowed). */
    private var gpsLive = false
    private var fixJob: Job? = null
    private val distance = DistanceTracker()
    private val pace = PaceSmoother()
    private val kms = KmTracker()
    private val paceMonitor = PaceTargetMonitor()
    private var pendingKm: KmMark? = null
    private var lastUsedFix: GpsFix? = null
    private var lastUsedFixReal = 0L
    private var gpsWaitingAnnounced = false
    private var gpsFoundAnnounced = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        repo = Repository.get(this)
        settings = SettingsStore.get(this)
        cues = CuePlayer(this) { settings.current }
        notification = WorkoutNotification(this)
        recovery = RecoveryStore(this)
        hr = HrSensor.get(this)
        gps = GpsSensor.get(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val s = settings.current
                if (!goForeground(withLocation = s.gps && s.testSpeed <= 1 && gps.hasPermission())) return START_NOT_STICKY
                if (engine == null && !starting) startWorkout(intent.getLongExtra(EXTRA_WORKOUT_ID, -1))
            }
            // A null intent means Android restarted us after killing the process.
            ACTION_RECOVER, null -> {
                if (engine == null && !starting) {
                    val r = if (recovery.exists()) recovery.load() else null
                    if (r == null) { recovery.clear(); stopSelf(); return START_NOT_STICKY }
                    if (!goForeground(withLocation = r.gpsWanted && r.speed <= 1 && gps.hasPermission())) {
                        notification.showResumePrompt()
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    recover(r)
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

    /**
     * Runs as a health service, plus a location service when GPS is wanted. Android only allows the
     * location part when the app is open (or has just been), so if that's refused the run carries on
     * without GPS rather than not at all.
     */
    private fun goForeground(withLocation: Boolean): Boolean {
        val n = notification.build(workoutName.ifEmpty { "workout" }, null, speed)
        if (withLocation) {
            try {
                startForeground(
                    WorkoutNotification.ID, n,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
                )
                locationForeground = true
                return true
            } catch (e: Exception) {
                Log.w(TAG, "Not allowed to use location in the foreground; carrying on without GPS", e)
            }
        }
        return try {
            startForeground(WorkoutNotification.ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
            locationForeground = false
            true
        } catch (e: Exception) {
            Log.e(TAG, "Not allowed to start the workout service in the foreground", e)
            false
        }
    }

    // ---- clock and distance ----

    /** Run-clock milliseconds since the workout started, multiplied by the test-mode speed. */
    private fun runClock(): Long = (SystemClock.elapsedRealtime() - startElapsed) * speed

    /** Metres covered by [activeMs] of active time: from GPS, or simulated in test mode. */
    private fun distanceAt(activeMs: Long): Double = when {
        !distanceOn -> 0.0
        speed > 1 -> activeMs * TEST_MPS / 1000.0
        else -> distance.distanceM
    }

    // ---- starting and recovering ----

    private fun startWorkout(id: Long) {
        starting = true
        startJob = scope.launch {
            val s = settings.current
            val free = id == FREE_RUN_ID
            val w = if (free) null else repo.getWorkout(id)
            if (!free && w == null) { stopEverything(); return@launch }
            workoutId = w?.id
            workoutName = w?.name ?: FREE_RUN_NAME
            stepsJson = if (w == null) "[]" else WorkoutCodec.stepsToJson(w.steps)
            speed = s.testSpeed.coerceIn(1, 60)
            plan = if (w == null) emptyList() else Planner.plan(w)
            distanceOn = s.gps && (speed > 1 || locationForeground)
            holdWakeAndSession()
            hr.acquire(HR_USER) // start connecting to the strap during the countdown
            startGps()
            notification.cancelResumePrompt()

            if (s.startCountdown) {
                for (n in 3 downTo 1) {
                    ActiveSession.state.value = ActiveState(0, workoutName, null, startCountdown = n, testSpeed = speed)
                    notification.update(notification.build(workoutName, null, speed, starting = n))
                    if (s.voiceOn) cues.speak(n.toString(), interrupt = true) else cues.beep(2)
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
            // Say so if there's no GPS fix yet; "GPS found" follows when there is.
            if (gpsLive && gps.state.value.link != GpsLink.GOOD) {
                cues.speak(Speech.GPS_WAITING)
                gpsWaitingAnnounced = true
            }
            saveRecovery()
            runLoop()
        }
    }

    private fun recover(r: RecoveryData) {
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
            // Distance carries on from where it was (if GPS can't restart, it stays there).
            distanceOn = r.gpsWanted
            distance.restore(r.engine.distance)
            kms.restore(r.kmLast, r.kmLastActiveMs)
        } catch (ex: Exception) {
            Log.e(TAG, "Couldn't recover workout", ex)
            recovery.clear()
            stopEverything()
            return
        }
        notification.cancelResumePrompt()
        holdWakeAndSession()
        hr.acquire(HR_USER)
        startGps()
        workoutRealStart = SystemClock.elapsedRealtime()
        val e = engine!!
        // Catch up silently on anything missed while the app was dead, recording the laps.
        catchingUp = true
        e.tick(runClock(), distanceAt(e.activeAt(runClock())))
        catchingUp = false
        if (!e.finished) {
            val st = e.status(runClock())
            cues.speak(Speech.resumedAfterRestart(st.current, st.segmentRemainingMs, st.segmentRemainingM))
            cues.buzz(Buzz.ALERT)
            runLoop()
        }
    }

    /** Real GPS on a normal-speed run with location allowed; test mode simulates distance instead. */
    private fun startGps() {
        gpsLive = distanceOn && speed == 1 && locationForeground
        if (!gpsLive) return
        gps.acquire(GPS_USER)
        fixJob?.cancel()
        fixJob = scope.launch { gps.fixes.collect { onFix(it) } }
    }

    private fun onFix(fix: GpsFix) {
        val e = engine ?: return // still in the start countdown
        if (e.paused || e.finished) return
        if (distance.add(fix)) {
            lastUsedFix = fix
            lastUsedFixReal = SystemClock.elapsedRealtime()
            if (gpsWaitingAnnounced && !gpsFoundAnnounced && fix.accuracyM <= GpsSensor.GOOD_ACCURACY_M) {
                gpsFoundAnnounced = true
                cues.speak(Speech.GPS_FOUND)
                cues.buzz(Buzz.ALERT)
            }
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
                // Phase 4: setPlaybackToRemote(VolumeProvider) here would turn the volume keys into announcement buttons.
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
                e.tick(now, distanceAt(e.activeAt(now)))
                recordSamples(e, now)
                heartRateTick(e, now)
                gpsTick(e, now)
                publish()
                val real = SystemClock.elapsedRealtime()
                if (real - lastSave >= 5_000) { saveRecovery(); lastSave = real }
                // Refresh the notification now and then (more often when it shows distance).
                if (real - lastNotify >= (if (distanceOn) 10_000 else 30_000)) { refreshNotification(); lastNotify = real }
                delay(if (speed > 1) 20L else 200L)
            }
        }
    }

    private fun recordSamples(e: WorkoutEngine, now: Long) {
        if (e.paused || e.finished) return
        val active = e.activeAt(now)
        val real = SystemClock.elapsedRealtime()
        // Position only from a recent reading that was good enough to count towards distance.
        val fix = lastUsedFix?.takeIf { gpsLive && real - lastUsedFixReal <= 3_000 }
        while (nextSampleActive <= active) {
            val sampleRun = now - (active - nextSampleActive)
            val bpm = hr.freshBpm()
            val d = if (distanceOn) distanceAt(nextSampleActive) else null
            sampleBuffer += SampleEntity(
                runId = runId, time = startWall + sampleRun, heartRate = bpm,
                latitude = fix?.lat, longitude = fix?.lon, speedMps = fix?.speedMps?.toDouble(),
                distanceM = d,
            )
            if (d != null) {
                pace.add(nextSampleActive, d)
                kms.update(nextSampleActive, d, bpm)?.let { pendingKm = it }
            }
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
                gpsWanted = distanceOn, kmLast = kms.lastKm, kmLastActiveMs = kms.lastKmActiveMs,
            )
        )
    }

    private fun publish() {
        val e = engine ?: return
        if (e.finished) return
        val bpm = hr.freshBpm()
        val s = settings.current
        val st = e.status(runClock())
        ActiveSession.state.value = ActiveState(
            runId, workoutName, st, testSpeed = speed,
            hr = bpm, hrZone = bpm?.let { s.hrZones()?.zoneOf(it) },
            hrLink = if (s.hrAddress != null) hr.state.value.link else null,
            gpsLink = if (gpsLive) gps.state.value.link else null,
            distanceM = if (distanceOn) st.distanceM else null,
            paceSecPerKm = if (distanceOn) pace.secPerKm() else null,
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

    /** Pace-target alerts and the kilometre readout (Phase 6). */
    private fun gpsTick(e: WorkoutEngine, now: Long) {
        if (!distanceOn || e.paused || e.finished) return
        val s = settings.current
        val st = e.status(now)
        val cur = st.current

        if (s.paceAlerts) {
            val target = cur?.segment?.target as? Target.PaceRange
            paceMonitor.update(st.activeMs, cur?.index ?: -1, target, pace.secPerKm())?.let {
                cues.speak(Speech.paceAlert(it))
                cues.buzz(Buzz.ALERT)
            }
        }

        val mark = pendingKm ?: return
        if (!s.kmReadout) { pendingKm = null; return }
        // Wait rather than clash with a countdown or a segment change, or talk over another cue.
        val nearChange = cur != null && !cur.isDistance && st.segmentRemainingMs <= (s.cueSettings().countdownSeconds + 2) * 1000L
        val justChanged = cur != null && st.segmentElapsedMs < 4_000
        if (nearChange || justChanged || cues.isSpeaking) return
        pendingKm = null
        val segment = cur?.let { Speech.segmentLeft(it, st.segmentRemainingMs, st.segmentRemainingM) }
        Speech.kmReadout(s.kmItemList(), mark, hr.freshBpm(), segment, st.activeMs)?.let { cues.speak(it) }
    }

    private fun refreshNotification() {
        val e = engine ?: return
        if (e.finished) return
        val st = e.status(runClock())
        notification.update(notification.build(workoutName, st, speed, distanceM = if (distanceOn) st.distanceM else null))
    }

    // ---- engine events → cues, recording and display ----

    private fun onEvent(event: EngineEvent) {
        val silent = catchingUp
        when (event) {
            is EngineEvent.Started -> {
                cues.speak(Speech.start(event.first), interrupt = true)
                cues.buzz(Buzz.START)
            }
            is EngineEvent.SegmentStarted -> if (!silent) {
                cues.speak(Speech.segment(event.segment), interrupt = true)
                cues.buzz(if (event.segment.segment.type.isEffort) Buzz.RUN else Buzz.EASE)
            }
            is EngineEvent.CountdownTick -> if (!silent) {
                cues.beep(event.n)
                cues.buzz(Buzz.TICK)
            }
            is EngineEvent.Halfway -> if (!silent) {
                cues.speak(event.remainingM?.let { Speech.halfwayDistance(it) } ?: Speech.halfway(event.remainingMs))
            }
            is EngineEvent.PeriodicStatus -> if (!silent) {
                cues.speak(Speech.status(event.activeMs, event.remainingMs, if (distanceOn) event.distanceM else null, hr.freshBpm()))
            }
            is EngineEvent.PlanComplete -> if (!silent) {
                cues.speak(Speech.COMPLETE, interrupt = true)
                cues.buzz(Buzz.COMPLETE)
            }
            is EngineEvent.Paused -> {
                cues.speak(Speech.PAUSED, interrupt = true)
                cues.buzz(Buzz.TICK)
                // Ground covered while paused isn't counted.
                distance.gap()
                pace.clear()
            }
            is EngineEvent.Resumed -> {
                cues.speak(Speech.RESUMED, interrupt = true)
                cues.buzz(Buzz.TICK)
            }
            is EngineEvent.LapCompleted -> saveLap(event)
            is EngineEvent.Finished -> {
                cues.speak(Speech.stopped(event.activeMs, if (distanceOn) event.distanceM else null), interrupt = true)
                cues.buzz(Buzz.ALERT)
                finishRun(event)
            }
        }
        if (event !is EngineEvent.CountdownTick && event !is EngineEvent.LapCompleted && !silent) {
            scope.launch { refreshNotification() } // after the engine has finished updating its state
        }
        if (event is EngineEvent.SegmentStarted || event is EngineEvent.PlanComplete ||
            event is EngineEvent.Paused || event is EngineEvent.Resumed
        ) saveRecovery()
    }

    private fun saveLap(event: EngineEvent.LapCompleted) {
        val lap = event.lap
        val seg = plan.getOrNull(lap.segmentIndex)
        val freeRun = plan.isEmpty()
        val d = if (distanceOn) lap.distanceM else null
        val entity = LapEntity(
            runId = runId, lapIndex = lap.lapIndex, segmentIndex = lap.segmentIndex,
            segmentType = seg?.segment?.type?.json ?: if (freeRun) "run" else "cooldown",
            segmentName = seg?.segment?.name ?: if (freeRun) FREE_RUN_NAME else EXTRA_LAP_NAME,
            repeatNumber = seg?.repeatNumber, repeatCount = seg?.repeatCount,
            startTime = startWall + lap.startRunMs, endTime = startWall + lap.endRunMs,
            activeMs = lap.activeMs, plannedMs = lap.plannedMs, skipped = lap.skipped,
            distanceM = d, avgPaceSecPerKm = Planner.paceSecPerKm(lap.activeMs, d)?.toDouble(),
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
                    repo.runs.deleteRun(id) // stopped before anything happened: nothing worth keeping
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
                            distanceM = if (distanceOn) event.distanceM else null,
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
            stopGps()
            // Let the final cue finish speaking before the service (and its voice) shut down.
            val deadline = SystemClock.elapsedRealtime() + 8_000
            delay(500)
            while (cues.isSpeaking && SystemClock.elapsedRealtime() < deadline) delay(200)
            stopEverything()
        }
    }

    private fun stopGps() {
        fixJob?.cancel()
        fixJob = null
        if (gpsLive) gps.release(GPS_USER)
        gpsLive = false
    }

    private fun stopEverything() {
        starting = false
        hr.release(HR_USER)
        stopGps()
        ActiveSession.state.value = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        // If we're destroyed mid-run (not via Stop), keep the recovery file so the run can carry on.
        engine?.let { if (!it.finished) { flushSamples(); saveRecovery() } }
        loop?.cancel()
        mediaSession?.release()
        wakeLock?.let { if (it.isHeld) it.release() }
        cues.shutdown()
        hr.release(HR_USER)
        stopGps()
        scope.cancel()
        super.onDestroy()
    }
}
