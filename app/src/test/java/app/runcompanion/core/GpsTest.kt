package app.runcompanion.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Phase 6 and the 28 Nov changes: free run, distance segments, GPS maths, km readout, FIT with GPS. */
class GpsTest {

    private val startLat = -33.7735 // Eastwood
    private val startLon = 151.0815

    /** A fix [m] metres north of the start, [t] seconds in. */
    private fun fix(t: Double, m: Double, acc: Float = 5f, east: Double = 0.0): GpsFix {
        val (lat, lon) = Geo.offset(startLat, startLon, m, east)
        return GpsFix((t * 1000).toLong(), lat, lon, acc)
    }

    @Test
    fun geoDistance() {
        val (lat, lon) = Geo.offset(startLat, startLon, 1000.0, 0.0)
        assertEquals(1000.0, Geo.distanceM(startLat, startLon, lat, lon), 0.5)
        val (lat2, lon2) = Geo.offset(startLat, startLon, 0.0, 500.0)
        assertEquals(500.0, Geo.distanceM(startLat, startLon, lat2, lon2), 0.5)
    }

    @Test
    fun distanceTrackerCountsRunningAndIgnoresNoise() {
        val t = DistanceTracker()
        // 10 minutes at 3 m/s, one fix a second.
        for (s in 0..600) t.add(fix(s.toDouble(), s * 3.0))
        assertEquals(1800.0, t.distanceM, 2.0)
        // A wild jump (200 m in a second) is ignored, and so is an inaccurate fix.
        t.add(fix(601.0, 2003.0 + 200))
        t.add(fix(602.0, 1806.0, acc = 50f))
        assertEquals(1800.0, t.distanceM, 2.0)
    }

    @Test
    fun standingStillDoesNotAddUp() {
        val t = DistanceTracker()
        // Five minutes of GPS wandering ±2 m around one spot.
        for (s in 0..300) t.add(fix(s.toDouble(), if (s % 2 == 0) 1.5 else -1.5, east = if (s % 3 == 0) 1.0 else -1.0))
        assertTrue("wander added ${t.distanceM} m", t.distanceM < 10)
    }

    @Test
    fun slowWalkingStillCountsInFull() {
        val t = DistanceTracker()
        for (s in 0..300) t.add(fix(s.toDouble(), s * 1.2)) // 1.2 m/s, below the 4 m step each second
        assertEquals(360.0, t.distanceM, 5.0)
    }

    @Test
    fun gapAfterPauseSkipsTheDistanceCoveredWhilePaused() {
        val t = DistanceTracker()
        for (s in 0..100) t.add(fix(s.toDouble(), s * 3.0))
        t.gap() // paused, then walked 100 m before resuming
        for (s in 0..100) t.add(fix(200.0 + s, 400.0 + s * 3.0))
        assertEquals(600.0, t.distanceM, 2.0)
    }

    @Test
    fun paceSmoothing() {
        val p = PaceSmoother()
        assertNull(p.secPerKm())
        for (s in 0..60) p.add(s * 1000L, s * 3.0) // 3 m/s = 5:33 /km
        assertEquals(333, p.secPerKm())
        // Stopped for 40 s: pace goes blank rather than showing something silly.
        for (s in 61..100) p.add(s * 1000L, 180.0)
        assertNull(p.secPerKm())
    }

    @Test
    fun kilometreMarks() {
        val k = KmTracker()
        var mark: KmMark? = null
        for (s in 0..400) {
            k.update(s * 1000L, s * 3.0, 150)?.let { mark = it }
        }
        assertEquals(1, mark!!.km)
        assertEquals(334, mark!!.paceSecPerKm) // 1000 m is passed at 334 s (1002 m)
        assertEquals(150, mark!!.avgHr)
    }

    @Test
    fun kmReadoutWords() {
        val mark = KmMark(2, 342, 148)
        val run = Planner.plan(WorkoutCodec.parseLibrary(
            """{"name":"x","steps":[{"repeat":6,"steps":[{"type":"run","value":"6:00"},{"type":"recover","label":"Walk","value":"1:00"}]}]}"""
        ).single())[2]
        val seg = Speech.segmentLeft(run, 3 * 60_000L + 4_000, null)
        assertEquals("Run, 3 minutes left, 2 of 6", seg)
        assertEquals("2 kay. 152. Run, 3 minutes left, 2 of 6.", Speech.kmReadout(KmItem.DEFAULT, mark, 152, seg, 0))
        // Free run: no segment.
        assertEquals("2 kay. 152.", Speech.kmReadout(KmItem.DEFAULT, mark, 152, null, 0))
        val all = listOf(KmItem.ELAPSED, KmItem.LAST_KM_PACE, KmItem.LAST_KM_HR)
        assertEquals("12 minutes. pace 5 42. average 148.", Speech.kmReadout(all, mark, 152, seg, 12 * 60_000L + 30_000))
        assertEquals(KmItem.DEFAULT, KmItem.parse(KmItem.format(KmItem.DEFAULT)))
        assertEquals(listOf(KmItem.LAST_KM_PACE, KmItem.DISTANCE), KmItem.parse("pace,distance,bogus,pace"))
    }

    @Test
    fun spokenWords() {
        assertEquals("400 metres", Speech.distance(400))
        assertEquals("1 kilometre", Speech.distance(1000))
        assertEquals("1.5 kilometres", Speech.distance(1500))
        assertEquals("3.4 kilometres", Speech.kilometres(3_440.0))
        assertEquals("5 42", Speech.pace(342))
        assertEquals("5 oh 5", Speech.pace(305))
        assertEquals("6 minutes", Speech.pace(360))
        assertEquals("20 minutes, 3.4 kilometres, 28 minutes to go, heart rate 152.",
            Speech.status(20 * 60_000L, 28 * 60_000L, 3_440.0, 152))
        assertEquals("20 minutes.", Speech.status(20 * 60_000L, null, null, null))
        assertEquals("Free run started.", Speech.start(null))
        assertEquals("Pace 5 42, too slow.", Speech.paceAlert(PaceAlert(342, Target.PaceRange(300, 330), tooSlow = true)))
        assertEquals("40 seconds", Speech.timeLeft(38_000))
        assertEquals("1 minute 30 seconds", Speech.timeLeft(88_000))
    }

    @Test
    fun freeRunRecordsUntilStop() {
        val events = mutableListOf<EngineEvent>()
        val e = WorkoutEngine(emptyList(), CueSettings(periodicStatus = true, periodicMs = 5 * 60_000L)) { events += it }
        e.start()
        assertEquals(EngineEvent.Started(null), events[0])
        assertTrue(e.overtime && e.freeRun)
        var t = 0L
        while (t < 12 * 60_000L) { t += 1000; e.tick(t, t / 1000 * 3.0) }
        val st = e.status(t)
        assertNull(st.current)
        assertNull(st.workoutRemainingMs)
        assertEquals(2160.0, st.distanceM, 0.01)
        val statuses = events.filterIsInstance<EngineEvent.PeriodicStatus>()
        assertEquals(listOf(5 * 60_000L, 10 * 60_000L), statuses.map { it.activeMs })
        assertTrue(statuses.all { it.remainingMs == null })
        e.end(t)
        val lap = events.filterIsInstance<EngineEvent.LapCompleted>().single().lap
        assertEquals(WorkoutEngine.EXTRA_LAP, lap.segmentIndex)
        assertEquals(2160.0, lap.distanceM, 0.01)
        val fin = events.last() as EngineEvent.Finished
        assertTrue(fin.completed)
        assertEquals(2160.0, fin.distanceM, 0.01)
    }

    @Test
    fun distanceSegments() {
        val w = WorkoutCodec.parseLibrary(
            """{"name":"6 × 400","steps":[{"type":"warmup","label":"Walk","value":"2:00"},
               {"repeat":2,"steps":[{"type":"run","endsBy":"distance","value":400,"target":{"pace":"4:30-5:00"}},
                                    {"type":"recover","label":"Walk","value":"1:30"}]}]}"""
        ).single()
        assertEquals("2 min walk · 2 × (400 m run / 1:30 walk)", Planner.summary(w))
        assertEquals("5 min + 800 m", Planner.totalLabel(w))
        val plan = Planner.plan(w)
        assertEquals("Run, 400 metres, 1 of 2, pace 4 30 to 5 minutes.", Speech.segment(plan[1]))
        // Round-trips through the file format.
        assertEquals(w.steps, WorkoutCodec.parseLibrary(WorkoutCodec.libraryToJson(listOf(w))).single().steps)

        val events = mutableListOf<Pair<Long, EngineEvent>>()
        var t = 0L
        val e = WorkoutEngine(plan, CueSettings()) { events += t to it }
        e.start()
        // Walk 2 min at 1.5 m/s, then run at 4 m/s.
        var d = 0.0
        while (!e.overtime && t < 60 * 60_000L) {
            t += 250
            d += if (e.status(t).current?.segment?.type == SegmentType.RUN) 1.0 else 0.375
            e.tick(t, d)
        }
        val laps = events.mapNotNull { (it.second as? EngineEvent.LapCompleted)?.lap }
        assertEquals(5, laps.size)
        assertEquals(120_000L, laps[0].activeMs)
        assertEquals(180.0, laps[0].distanceM, 0.5)
        assertEquals(400.0, laps[1].distanceM, 0.01) // the lap ends exactly at 400 m…
        assertEquals(100_000L, laps[1].activeMs, )   // …after 100 s at 4 m/s
        assertEquals(90_000L, laps[2].activeMs)
        assertEquals(400.0, laps[3].distanceM, 0.01)
        // No countdown beeps on distance segments; the time segments still get theirs.
        assertEquals(15, events.count { it.second is EngineEvent.CountdownTick })
        // During a distance segment the screen gets metres left, and the total time left is unknown.
        val e2 = WorkoutEngine(plan, CueSettings()) {}
        e2.start(); e2.tick(120_000, 180.0); e2.tick(150_000, 300.0)
        val st = e2.status(150_000)
        assertEquals(280.0, st.segmentRemainingM!!, 0.01)
        assertEquals(0.3f, st.segmentProgress, 0.001f)
        assertNull(st.workoutRemainingMs)
        // Skipping a distance segment works too.
        e2.skip(160_000)
        assertEquals("Walk", e2.status(160_000).current!!.segment.name)
    }

    @Test
    fun paceTargetAlerts() {
        val m = PaceTargetMonitor()
        val target = Target.PaceRange(270, 300)
        var alerts = 0
        // 30 s grace, then too slow (5:30) for 20 s → one alert, then at most every 90 s.
        for (s in 0..200) m.update(s * 1000L, 1, target, 330)?.let { alerts++; assertTrue(it.tooSlow) }
        assertEquals(2, alerts) // at 50 s and 140 s
        // Back in range: quiet.
        assertNull(m.update(201_000, 1, target, 290))
        // New segment resets the grace period.
        assertNull(m.update(202_000, 2, target, 200))
    }

    /** Reads back the records of a FIT file (just enough to check what Strava will see). */
    private fun readRecords(bytes: ByteArray): List<Map<Int, Long>> {
        val defs = HashMap<Int, Pair<Int, List<Pair<Int, Int>>>>()
        val out = ArrayList<Map<Int, Long>>()
        var i = bytes[0].toInt()
        val end = bytes.size - 2
        while (i < end) {
            val h = bytes[i++].toInt() and 0xFF
            val local = h and 0x0F
            if (h and 0x40 != 0) {
                i += 2
                val global = (bytes[i].toInt() and 0xFF) or ((bytes[i + 1].toInt() and 0xFF) shl 8); i += 2
                val n = bytes[i++].toInt() and 0xFF
                val fields = (0 until n).map { val f = bytes[i].toInt() and 0xFF; val sz = bytes[i + 1].toInt() and 0xFF; i += 3; f to sz }
                defs[local] = global to fields
            } else {
                val (global, fields) = defs[local]!!
                val values = HashMap<Int, Long>()
                for ((f, sz) in fields) {
                    var v = 0L
                    for (b in 0 until sz) v = v or ((bytes[i + b].toLong() and 0xFF) shl (8 * b))
                    if (sz == 4 && f in 0..1) v = v.toInt().toLong() // signed
                    values[f] = v; i += sz
                }
                if (global == 20) out += values
            }
        }
        return out
    }

    @Test
    fun fitFileCarriesGps() {
        val start = 1_795_640_400_000L
        val records = (0..300).map { s ->
            val (lat, lon) = Geo.offset(startLat, startLon, s * 3.0, 0.0)
            FitRecord(start + s * 1000L, 140, lat, lon, s * 3.0, 3.0)
        } + FitRecord(start + 301_000L, 141) // a record with no fix
        val laps = listOf(FitLap(start, start + 301_000, 301_000, distanceM = 900.0))
        val bytes = FitEncoder.encode(FitActivity(start, start + 301_000, 301_000, laps, records, distanceM = 900.0))
        assertEquals(0, FitEncoder.crc(bytes, 0, bytes.size))
        val recs = readRecords(bytes)
        assertEquals(302, recs.size)
        val r = recs[100]
        assertEquals(30_000L, r[5]) // 300.00 m
        assertEquals(3000L, r[6])   // 3.000 m/s
        assertEquals(140L, r[3])
        val lat = r[0]!! * 180.0 / 2147483648.0
        assertEquals(Geo.offset(startLat, startLon, 300.0, 0.0).first, lat, 1e-6)
        val last = recs.last()
        assertEquals(0x7FFFFFFFL, last[0]) // no position: FIT's "invalid" marker
        assertEquals(0xFFFFFFFFL, last[5])
    }
}
