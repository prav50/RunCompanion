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
        assertEquals("Starting 5K plan, 3 times 10 and 1. Warm-up. 10 minutes.", Speech.start(w.name, Planner.plan(w)[0]))
        assertEquals("Run. 10 minutes. Repeat 2 of 3.", Speech.segment(Planner.plan(w)[3]))
        assertEquals("Recover. 1 minute.", Speech.segment(Planner.plan(w)[4]))
    }

    @Test
    fun badFilesGiveClearErrors() {
        fun err(json: String): String = try { WorkoutCodec.parseLibrary(json); fail("should fail"); "" }
        catch (e: WorkoutFormatException) { e.message!! }
        assertTrue(err("""{"workouts":[{"name":"A","steps":[{"type":"jog","value":"1:00"}]}]}""").contains("Unknown segment type"))
        assertTrue(err("""{"workouts":[{"name":"A","steps":[{"type":"run","endsBy":"distance","value":400}]}]}""").contains("Phase 6"))
        assertTrue(err("""{"workouts":[{"name":"A","steps":[{"type":"run","value":"1:75"}]}]}""").contains("bad time"))
        assertTrue(err("""{"workouts": [""").contains("Not valid JSON"))
    }

    @Test
    fun speechPhrases() {
        assertEquals("6 and 2 times 6", Speech.speakableName("6/2 × 6"))
        assertEquals("1 minute 30 seconds", Speech.duration(90_000))
        assertEquals("Workout complete. 34 minutes.", Speech.complete(34 * 60_000L + 20_000))
        assertEquals("Walk. 5 minutes.", Speech.segment(Planner.plan(starter("6/2 × 6"))[0]))
        assertEquals("Run. 6 minutes. Repeat 1 of 6.", Speech.segment(Planner.plan(starter("6/2 × 6"))[1]))
    }

    private class Recorder {
        val events = mutableListOf<Pair<Long, EngineEvent>>()
        var now = 0L
        val emit: (EngineEvent) -> Unit = { events += now to it }
        inline fun <reified T : EngineEvent> of() = events.filter { it.second is T }
    }

    private fun runToEnd(engine: WorkoutEngine, rec: Recorder, stepMs: Long = 100, untilMs: Long = 10_000_000) {
        while (!engine.finished && rec.now < untilMs) {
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
        val fin = rec.events.last().second as EngineEvent.Finished
        assertTrue(fin.completed)
        assertEquals(38 * 60_000L, fin.activeMs)
        // One "5 seconds" announcement and three ticks before every one of the 7 ends.
        assertEquals(7, rec.of<EngineEvent.CountdownAnnounce>().size)
        assertEquals(21, rec.of<EngineEvent.CountdownTick>().size)
    }

    @Test
    fun countdownTiming() {
        val rec = Recorder()
        val e = WorkoutEngine(Planner.plan(starter("6/1 × 6")), CueSettings(), rec.emit)
        e.start()
        runToEnd(e, rec, untilMs = 5 * 60_000L)
        assertEquals(5 * 60_000L - 5000, rec.of<EngineEvent.CountdownAnnounce>().first().first)
        assertEquals(listOf(5 * 60_000L - 3000, 5 * 60_000L - 2000, 5 * 60_000L - 1000),
            rec.of<EngineEvent.CountdownTick>().take(3).map { it.first })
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
        assertEquals(68 * 60_000L, (b.events.last().second as EngineEvent.Finished).activeMs)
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
