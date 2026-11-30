package app.runcompanion.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CoreTest {

    private fun starter(name: String) = StarterWorkouts.load().first { it.name == name }

    @Test
    fun starterWorkoutTotalsMatchSpec() {
        val expected = mapOf(
            "6/2 × 6" to 53, "6/1 × 6" to 47, "6/1 × 7" to 54,
            "8/1 × 7" to 68, "10/1 × 3" to 38, "35 min continuous" to 40,
        )
        val all = StarterWorkouts.load()
        assertEquals(6, all.size)
        for (w in all) assertEquals(w.name, expected[w.name]!! * 60_000L, Planner.totalMs(w))
    }

    @Test
    fun summaryText() {
        assertEquals("5 min walk · 6 × (6 min run / 2 min walk)", Planner.summary(starter("6/2 × 6")))
        assertEquals("5 min walk · 35 min run", Planner.summary(starter("35 min continuous")))
    }

    @Test
    fun libraryRoundTrip() {
        val all = StarterWorkouts.load()
        val again = WorkoutCodec.parseLibrary(WorkoutCodec.libraryToJson(all))
        assertEquals(all.map { it.name to it.steps }, again.map { it.name to it.steps })
        val steps = WorkoutCodec.parseStepsJson(WorkoutCodec.stepsToJson(all[0].steps))
        assertEquals(all[0].steps, steps)
    }

    @Test
    fun specExampleWorkoutParses() {
        val w = WorkoutCodec.parseLibrary(
            """{ "name": "5K plan — 3 × 10/1", "steps": [
                { "type": "warmup", "endsBy": "time", "value": "10:00" },
                { "repeat": 3, "steps": [
                  { "type": "run", "endsBy": "time", "value": "10:00" },
                  { "type": "recover", "endsBy": "time", "value": "1:00" } ]},
                { "type": "cooldown", "endsBy": "time", "value": "5:00" } ] }"""
        ).single()
        assertEquals(48 * 60_000L, Planner.totalMs(w))
        assertEquals("10 min warm-up · 3 × (10 min run / 1 min recover) · 5 min cool-down", Planner.summary(w))
        assertEquals("Warm-up, 10 minutes.", Speech.start(Planner.plan(w)[0]))
        assertEquals("Run, 10 minutes, 2 of 3.", Speech.segment(Planner.plan(w)[3]))
        assertEquals("Recover, 1 minute, 2 of 3.", Speech.segment(Planner.plan(w)[4]))
    }

    @Test
    fun badFilesGiveClearErrors() {
        fun err(json: String): String = try { WorkoutCodec.parseLibrary(json); fail("should fail"); "" }
        catch (e: WorkoutFormatException) { e.message!! }
        assertTrue(err("""{"workouts":[{"name":"A","steps":[{"type":"jog","value":"1:00"}]}]}""").contains("Unknown segment type"))
        assertTrue(err("""{"workouts":[{"name":"A","steps":[{"type":"run","endsBy":"distance","value":10}]}]}""").contains("between 50 m"))
        assertTrue(err("""{"workouts":[{"name":"A","steps":[{"type":"run","endsBy":"lap"}]}]}""").contains("lap-press"))
        assertTrue(err("""{"workouts":[{"name":"A","steps":[{"type":"run","value":"1:75"}]}]}""").contains("bad time"))
        assertTrue(err("""{"workouts": [""").contains("Not valid JSON"))
    }

    @Test
    fun speechPhrases() {
        assertEquals("6 and 2 times 6", Speech.speakableName("6/2 × 6"))
        assertEquals("1 minute 30 seconds", Speech.duration(90_000))
        assertEquals("Run stopped. 34 minutes.", Speech.stopped(34 * 60_000L + 20_000, null))
        assertEquals("Run stopped. 41 minutes, 6.2 kilometres.", Speech.stopped(41 * 60_000L, 6_240.0))
        assertEquals("Walk, 5 minutes.", Speech.segment(Planner.plan(starter("6/2 × 6"))[0]))
        assertEquals("Run, 6 minutes, 1 of 6.", Speech.segment(Planner.plan(starter("6/2 × 6"))[1]))
        assertEquals("Walk, 2 minutes, 1 of 6.", Speech.segment(Planner.plan(starter("6/2 × 6"))[2]))
        // No filler words, and the workout name isn't read out.
        for (w in StarterWorkouts.load()) for (p in Planner.plan(w)) {
            val t = Speech.segment(p)
            assertTrue(t, !t.contains("Repeat") && !t.contains("Starting") && !t.contains(w.name))
        }
    }

    private class Recorder {
        val events = mutableListOf<Pair<Long, EngineEvent>>()
        var now = 0L
        val emit: (EngineEvent) -> Unit = { events += now to it }
        inline fun <reified T : EngineEvent> of() = events.filter { it.second is T }
    }

    /** Runs until the plan is done (the engine then waits for Stop) or [untilMs]. */
    private fun runToEnd(engine: WorkoutEngine, rec: Recorder, stepMs: Long = 100, untilMs: Long = 10_000_000) {
        while (!engine.overtime && !engine.finished && rec.now < untilMs) {
            rec.now += stepMs
            engine.tick(rec.now)
        }
    }

    @Test
    fun engineRunsWholeWorkoutOnTime() {
        val w = starter("10/1 × 3")
        val rec = Recorder()
        val e = WorkoutEngine(Planner.plan(w), CueSettings(), rec.emit)
        e.start()
        runToEnd(e, rec)
        val laps = rec.of<EngineEvent.LapCompleted>().map { (it.second as EngineEvent.LapCompleted).lap }
        assertEquals(7, laps.size)
        // Every segment change happens within 100 ms of the planned time.
        var t = 0L
        for ((i, lap) in laps.withIndex()) {
            t += lap.plannedMs
            assertEquals(t, lap.endRunMs)
            assertEquals(lap.plannedMs, lap.activeMs)
            assertEquals(i, lap.segmentIndex)
        }
        val changes = rec.of<EngineEvent.SegmentStarted>()
        assertEquals(6, changes.size)
        for ((i, c) in changes.withIndex()) assertTrue(c.first - laps[i].endRunMs in 0..100)
        // No automatic end: "Run complete", then it keeps going until Stop.
        val done = rec.events.last()
        assertEquals(EngineEvent.PlanComplete(38 * 60_000L), done.second)
        assertTrue(!e.finished && e.overtime)
        assertTrue(rec.of<EngineEvent.Finished>().isEmpty())
        // Five beeps (5-4-3-2-1) before every one of the 7 ends, and no spoken countdown.
        assertEquals(35, rec.of<EngineEvent.CountdownTick>().size)
        // Carry on for 3 more minutes, then Stop: one extra lap, and the run counts as completed.
        rec.now += 3 * 60_000L; e.tick(rec.now)
        assertEquals(null, e.status(rec.now).current)
        assertEquals(null, e.status(rec.now).workoutRemainingMs)
        e.skip(rec.now) // does nothing after the workout
        e.end(rec.now)
        val extra = (rec.of<EngineEvent.LapCompleted>().last().second as EngineEvent.LapCompleted).lap
        assertEquals(WorkoutEngine.EXTRA_LAP, extra.segmentIndex)
        assertEquals(3 * 60_000L, extra.activeMs)
        val fin = rec.events.last().second as EngineEvent.Finished
        assertTrue(fin.completed)
        assertEquals(41 * 60_000L, fin.activeMs)
        assertEquals(8, rec.of<EngineEvent.LapCompleted>().size)
    }

    @Test
    fun countdownTiming() {
        val rec = Recorder()
        val e = WorkoutEngine(Planner.plan(starter("6/1 × 6")), CueSettings(), rec.emit)
        e.start()
        runToEnd(e, rec, untilMs = 5 * 60_000L)
        val ticks = rec.of<EngineEvent.CountdownTick>().take(5)
        assertEquals((5 downTo 1).map { 5 * 60_000L - it * 1000L }, ticks.map { it.first })
        assertEquals(listOf(5, 4, 3, 2, 1), ticks.map { (it.second as EngineEvent.CountdownTick).n })
    }

    @Test
    fun pauseSkipAndEnd() {
        val rec = Recorder()
        val e = WorkoutEngine(Planner.plan(starter("6/2 × 6")), CueSettings(), rec.emit)
        e.start()
        rec.now = 60_000; e.tick(rec.now)
        e.pause(rec.now)
        rec.now = 180_000; e.tick(rec.now) // 2 min paused, nothing should happen
        assertEquals(60_000L, e.status(rec.now).activeMs)
        e.resume(rec.now)
        rec.now = 180_000 + 4 * 60_000; e.tick(rec.now) // warm-up (5 min active) ends exactly now
        val lap0 = (rec.of<EngineEvent.LapCompleted>().single().second as EngineEvent.LapCompleted).lap
        assertEquals(5 * 60_000L, lap0.activeMs)
        assertEquals(7 * 60_000L, lap0.endRunMs)
        rec.now += 30_000; e.skip(rec.now)  // skip 30 s into the first run
        val lap1 = (rec.of<EngineEvent.LapCompleted>()[1].second as EngineEvent.LapCompleted).lap
        assertTrue(lap1.skipped)
        assertEquals(30_000L, lap1.activeMs)
        assertEquals("Walk", e.status(rec.now).current!!.segment.name)
        rec.now += 10_000; e.end(rec.now)
        val fin = rec.events.last().second as EngineEvent.Finished
        assertTrue(!fin.completed)
        assertEquals(5 * 60_000L + 40_000, fin.activeMs)
        assertEquals(3, rec.of<EngineEvent.LapCompleted>().size)
    }

    @Test
    fun snapshotRestoreContinuesExactly() {
        val plan = Planner.plan(starter("8/1 × 7"))
        val a = Recorder()
        val e1 = WorkoutEngine(plan, CueSettings(), a.emit)
        e1.start()
        runToEnd(e1, a, untilMs = 20 * 60_000L)
        val snap = EngineSnapshot.fromMap(Json.parse(Json.write(e1.snapshot().toMap())) as Map<*, *>)
        // App "dies" for 3 minutes, then a new engine picks up from the snapshot.
        val b = Recorder()
        b.now = a.now + 3 * 60_000L
        val e2 = WorkoutEngine(plan, CueSettings(), b.emit)
        e2.restore(snap)
        e2.tick(b.now)
        runToEnd(e2, b)
        val lapsA = a.of<EngineEvent.LapCompleted>().size
        val lapsB = b.of<EngineEvent.LapCompleted>().size
        assertEquals(15, lapsA + lapsB)
        assertEquals(EngineEvent.PlanComplete(68 * 60_000L), b.events.last().second)
        // Restoring in overtime carries on there.
        val snap2 = EngineSnapshot.fromMap(Json.parse(Json.write(e2.snapshot().toMap())) as Map<*, *>)
        val e3 = WorkoutEngine(plan, CueSettings(), b.emit)
        e3.restore(snap2)
        assertTrue(e3.overtime)
        b.now += 60_000; e3.end(b.now)
        assertEquals(69 * 60_000L, (b.events.last().second as EngineEvent.Finished).activeMs)
    }

    @Test
    fun optionalCues() {
        val rec = Recorder()
        val s = CueSettings(halfway = true, periodicStatus = true, periodicMs = 10 * 60_000L)
        val e = WorkoutEngine(Planner.plan(starter("35 min continuous")), s, rec.emit)
        e.start()
        runToEnd(e, rec)
        val halfway = rec.of<EngineEvent.Halfway>()
        assertEquals(listOf(150_000L, 5 * 60_000L + 1_050_000L), halfway.map { it.first })
        assertEquals(listOf(600_000L, 1_200_000L, 1_800_000L), rec.of<EngineEvent.PeriodicStatus>().map { it.first })
        assertEquals(30 * 60_000L, (rec.of<EngineEvent.PeriodicStatus>()[0].second as EngineEvent.PeriodicStatus).remainingMs)
    }

    @Test
    fun fitFileStructure() {
        val start = 1_795_640_400_000L // 2026-11-26 06:20 Sydney
        val laps = listOf(FitLap(start, start + 300_000, 300_000), FitLap(start + 300_000, start + 660_000, 360_000))
        val records = (0..660).map { FitRecord(start + it * 1000L) }
        val bytes = FitEncoder.encode(FitActivity(start, start + 660_000, 660_000, laps, records))
        assertEquals(14, bytes[0].toInt())
        assertEquals(".FIT", String(bytes, 8, 4))
        // A file whose trailing CRC is included checks to zero.
        assertEquals(0, FitEncoder.crc(bytes, 0, bytes.size))
    }
}
