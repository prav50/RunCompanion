package app.runcompanion.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeartRateTest {

    @Test fun zonesFromMaxHr() {
        val z = HrZones.fromMax(180)
        assertEquals(listOf(90, 108, 126, 144, 162), z.lows)
        assertEquals(0, z.zoneOf(80))
        assertEquals(1, z.zoneOf(90))
        assertEquals(3, z.zoneOf(143))
        assertEquals(4, z.zoneOf(144))
        assertEquals(5, z.zoneOf(200))
        assertEquals(126..143, z.range(3))
    }

    @Test fun parseCustomZones() {
        assertEquals(listOf(120, 135, 150, 165, 178), HrZones.parse("120, 135,150 165;178")!!.lows)
        assertNull(HrZones.parse("120,135,150,165"))       // only four
        assertNull(HrZones.parse("120,110,150,165,178"))   // not rising
        assertNull(HrZones.parse("120,135,abc,165,178"))
    }

    @Test fun parseMeasurement() {
        assertEquals(72, HrMeasurement.parse(byteArrayOf(0x00, 72)))
        // 16-bit value, with RR intervals after it (as the H10 sends)
        assertEquals(200, HrMeasurement.parse(byteArrayOf(0x11, 200.toByte(), 0x00, 0x10, 0x03)))
        assertNull(HrMeasurement.parse(byteArrayOf(0x00, 0)))
        assertNull(HrMeasurement.parse(byteArrayOf(0x00)))
    }

    @Test fun summary() {
        assertNull(HrSummary.of(emptyList()))
        assertEquals(HrSummary(151, 160), HrSummary.of(listOf(140, 152, 160, 151)))
    }

    @Test fun monitorWaitsThenAlertsAndRepeats() {
        val zones = HrZones.fromMax(180) // zone 2 = 108–125
        val m = HrTargetMonitor(graceMs = 60_000, outForMs = 20_000, repeatMs = 90_000)
        // Within the grace period: nothing, however high.
        for (t in 0L until 60_000L step 1000) assertNull(m.update(t, 0, 2, 170, zones))
        // Out of zone from 60 s: alert once it has lasted 20 s.
        var first: ZoneAlert? = null
        var at = 0L
        for (t in 60_000L..100_000L step 1000) {
            m.update(t, 0, 2, 170, zones)?.let { if (first == null) { first = it; at = t } }
        }
        assertNotNull(first)
        assertTrue(first!!.above)
        assertEquals(80_000L, at)
        // No repeat within 90 s…
        for (t in 101_000L until 170_000L step 1000) assertNull(m.update(t, 0, 2, 170, zones))
        // …then it repeats.
        assertNotNull(m.update(170_000L, 0, 2, 170, zones))
    }

    @Test fun monitorResetsWhenBackInZoneOrNewSegment() {
        val zones = HrZones.fromMax(180)
        val m = HrTargetMonitor(graceMs = 0, outForMs = 20_000, repeatMs = 90_000)
        for (t in 0L until 15_000L step 1000) assertNull(m.update(t, 0, 2, 100, zones)) // below zone 2
        assertNull(m.update(15_000L, 0, 2, 115, zones))                                  // back in zone
        for (t in 16_000L until 35_000L step 1000) assertNull(m.update(t, 0, 2, 100, zones))
        assertNotNull(m.update(36_000L, 0, 2, 100, zones))
        // No target: never alerts.
        for (t in 40_000L..200_000L step 1000) assertNull(m.update(t, 1, null, 200, zones))
    }
}
