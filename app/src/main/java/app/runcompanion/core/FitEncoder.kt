package app.runcompanion.core

import java.io.ByteArrayOutputStream

/*
 * Writes a FIT activity file (Garmin's binary format, which Strava accepts) for a recorded run.
 *
 * This is a small, self-contained encoder for exactly the messages a run needs:
 *   file_id → event(timer start) → record (1/s) interleaved with lap (one per segment)
 *   → event(timer stop) → session → activity
 * It was used instead of Garmin's FIT SDK so the core can be tested off-device and the build
 * has no extra dependency. Heart rate (Phase 2), and position, distance and speed (Phase 6) are
 * written when recorded; missing values use FIT's "invalid" marker so they're simply ignored.
 */

data class FitRecord(
    val timestampMs: Long,
    val heartRate: Int? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    /** Cumulative distance from the start of the run, in metres. */
    val distanceM: Double? = null,
    val speedMps: Double? = null,
)

data class FitLap(
    val startMs: Long,
    val endMs: Long,
    val timerMs: Long,
    val avgHr: Int? = null,
    val maxHr: Int? = null,
    val manual: Boolean = false,
    val distanceM: Double? = null,
)

data class FitActivity(
    val startMs: Long,
    val endMs: Long,
    val timerMs: Long,
    val laps: List<FitLap>,
    val records: List<FitRecord>,
    val avgHr: Int? = null,
    val maxHr: Int? = null,
    val distanceM: Double? = null,
    /** Local time offset from UTC in seconds, for the activity's local timestamp. */
    val utcOffsetSec: Int = 0,
)

object FitEncoder {

    /** FIT epoch is 1989-12-31T00:00:00Z. */
    private const val FIT_EPOCH_OFFSET_S = 631065600L

    fun fitTime(unixMs: Long): Long = unixMs / 1000 - FIT_EPOCH_OFFSET_S

    // Base types
    private const val ENUM = 0x00
    private const val UINT8 = 0x02
    private const val UINT16 = 0x84
    private const val UINT32 = 0x86
    private const val UINT32Z = 0x8C
    private const val SINT32 = 0x85

    private const val INVALID_UINT8 = 0xFF
    private const val INVALID_UINT16 = 0xFFFF
    private const val INVALID_UINT32 = 0xFFFFFFFFL
    private const val INVALID_SINT32 = 0x7FFFFFFF

    /** Degrees to FIT "semicircles". */
    fun semicircles(deg: Double): Int = Math.round(deg * (2147483648.0 / 180.0)).toInt()

    // Global message numbers
    private const val MSG_FILE_ID = 0
    private const val MSG_SESSION = 18
    private const val MSG_LAP = 19
    private const val MSG_RECORD = 20
    private const val MSG_EVENT = 21
    private const val MSG_ACTIVITY = 34

    private class Field(val num: Int, val size: Int, val type: Int)

    private class Def(val local: Int, val global: Int, val fields: List<Field>)

    private val fileIdDef = Def(0, MSG_FILE_ID, listOf(
        Field(0, 1, ENUM),     // type
        Field(1, 2, UINT16),   // manufacturer
        Field(2, 2, UINT16),   // product
        Field(3, 4, UINT32Z),  // serial_number
        Field(4, 4, UINT32),   // time_created
    ))
    private val eventDef = Def(1, MSG_EVENT, listOf(
        Field(253, 4, UINT32), // timestamp
        Field(0, 1, ENUM),     // event
        Field(1, 1, ENUM),     // event_type
        Field(4, 1, UINT8),    // event_group
    ))
    private val recordDef = Def(2, MSG_RECORD, listOf(
        Field(253, 4, UINT32), // timestamp
        Field(0, 4, SINT32),   // position_lat (semicircles)
        Field(1, 4, SINT32),   // position_long
        Field(3, 1, UINT8),    // heart_rate
        Field(5, 4, UINT32),   // distance (m × 100)
        Field(6, 2, UINT16),   // speed (m/s × 1000)
    ))
    private val lapDef = Def(3, MSG_LAP, listOf(
        Field(254, 2, UINT16), // message_index
        Field(253, 4, UINT32), // timestamp
        Field(0, 1, ENUM),     // event
        Field(1, 1, ENUM),     // event_type
        Field(2, 4, UINT32),   // start_time
        Field(7, 4, UINT32),   // total_elapsed_time (s × 1000)
        Field(8, 4, UINT32),   // total_timer_time (s × 1000)
        Field(9, 4, UINT32),   // total_distance (m × 100)
        Field(13, 2, UINT16),  // avg_speed (m/s × 1000)
        Field(15, 1, UINT8),   // avg_heart_rate
        Field(16, 1, UINT8),   // max_heart_rate
        Field(24, 1, ENUM),    // lap_trigger
        Field(25, 1, ENUM),    // sport
    ))
    private val sessionDef = Def(4, MSG_SESSION, listOf(
        Field(254, 2, UINT16), // message_index
        Field(253, 4, UINT32), // timestamp
        Field(0, 1, ENUM),     // event
        Field(1, 1, ENUM),     // event_type
        Field(2, 4, UINT32),   // start_time
        Field(5, 1, ENUM),     // sport
        Field(6, 1, ENUM),     // sub_sport
        Field(7, 4, UINT32),   // total_elapsed_time
        Field(8, 4, UINT32),   // total_timer_time
        Field(9, 4, UINT32),   // total_distance (m × 100)
        Field(14, 2, UINT16),  // avg_speed (m/s × 1000)
        Field(16, 1, UINT8),   // avg_heart_rate
        Field(17, 1, UINT8),   // max_heart_rate
        Field(25, 2, UINT16),  // first_lap_index
        Field(26, 2, UINT16),  // num_laps
        Field(28, 1, ENUM),    // trigger
    ))
    private val activityDef = Def(5, MSG_ACTIVITY, listOf(
        Field(253, 4, UINT32), // timestamp
        Field(0, 4, UINT32),   // total_timer_time
        Field(1, 2, UINT16),   // num_sessions
        Field(2, 1, ENUM),     // type
        Field(3, 1, ENUM),     // event
        Field(4, 1, ENUM),     // event_type
        Field(5, 4, UINT32),   // local_timestamp
    ))

    private const val SPORT_RUNNING = 1
    private const val SUB_SPORT_GENERIC = 0
    private const val EVENT_TIMER = 0
    private const val EVENT_LAP = 9
    private const val EVENT_SESSION = 8
    private const val EVENT_ACTIVITY = 26
    private const val EVENT_TYPE_START = 0
    private const val EVENT_TYPE_STOP = 1
    private const val EVENT_TYPE_STOP_ALL = 4
    private const val LAP_TRIGGER_MANUAL = 0
    private const val LAP_TRIGGER_TIME = 1

    fun encode(a: FitActivity): ByteArray {
        val data = Writer()
        val start = fitTime(a.startMs)
        val end = fitTime(a.endMs)

        data.def(fileIdDef)
        data.msg(fileIdDef, 4 /* activity */, 255 /* development */, 1, 1L, start)

        data.def(eventDef)
        data.msg(eventDef, start, EVENT_TIMER, EVENT_TYPE_START, 0)

        data.def(recordDef)
        data.def(lapDef)

        // Interleave records and laps in time order, as watches do.
        var r = 0
        val records = a.records.sortedBy { it.timestampMs }
        a.laps.forEachIndexed { i, lap ->
            val lapEnd = fitTime(lap.endMs)
            while (r < records.size && fitTime(records[r].timestampMs) <= lapEnd) {
                val rec = records[r++]
                writeRecord(data, rec)
            }
            data.msg(
                lapDef, i, lapEnd, EVENT_LAP, EVENT_TYPE_STOP, fitTime(lap.startMs),
                lap.endMs - lap.startMs, lap.timerMs, dist(lap.distanceM), avgSpeed(lap.distanceM, lap.timerMs),
                lap.avgHr ?: INVALID_UINT8, lap.maxHr ?: INVALID_UINT8,
                if (lap.manual) LAP_TRIGGER_MANUAL else LAP_TRIGGER_TIME, SPORT_RUNNING,
            )
        }
        while (r < records.size) {
            val rec = records[r++]
            writeRecord(data, rec)
        }

        data.msg(eventDef, end, EVENT_TIMER, EVENT_TYPE_STOP_ALL, 0)

        data.def(sessionDef)
        data.msg(
            sessionDef, 0, end, EVENT_SESSION, EVENT_TYPE_STOP, start, SPORT_RUNNING, SUB_SPORT_GENERIC,
            a.endMs - a.startMs, a.timerMs, dist(a.distanceM), avgSpeed(a.distanceM, a.timerMs),
            a.avgHr ?: INVALID_UINT8, a.maxHr ?: INVALID_UINT8, 0, a.laps.size, 0,
        )

        data.def(activityDef)
        data.msg(activityDef, end, a.timerMs, 1, 0 /* manual */, EVENT_ACTIVITY, EVENT_TYPE_STOP, end + a.utcOffsetSec)

        val body = data.bytes()
        val out = ByteArrayOutputStream()
        val header = ByteArray(14)
        header[0] = 14
        header[1] = 0x20            // protocol 2.0
        putLe(header, 2, 2132, 2)   // profile 21.32
        putLe(header, 4, body.size.toLong(), 4)
        header[8] = '.'.code.toByte(); header[9] = 'F'.code.toByte(); header[10] = 'I'.code.toByte(); header[11] = 'T'.code.toByte()
        putLe(header, 12, crc(header, 0, 12).toLong(), 2)
        out.write(header)
        out.write(body)
        val all = out.toByteArray()
        val fileCrc = crc(all, 0, all.size)
        out.write(fileCrc and 0xFF)
        out.write((fileCrc shr 8) and 0xFF)
        return out.toByteArray()
    }

    private fun writeRecord(data: Writer, rec: FitRecord) {
        val hasPos = rec.lat != null && rec.lon != null
        data.msg(
            recordDef, fitTime(rec.timestampMs),
            if (hasPos) semicircles(rec.lat!!) else INVALID_SINT32,
            if (hasPos) semicircles(rec.lon!!) else INVALID_SINT32,
            rec.heartRate ?: INVALID_UINT8,
            dist(rec.distanceM),
            rec.speedMps?.let { Math.round(it * 1000).coerceIn(0, 0xFFFE) } ?: INVALID_UINT16,
        )
    }

    private fun dist(m: Double?): Long = m?.let { Math.round(it * 100) } ?: INVALID_UINT32

    private fun avgSpeed(m: Double?, timerMs: Long): Int =
        if (m == null || timerMs <= 0) INVALID_UINT16 else Math.round(m / (timerMs / 1000.0) * 1000).toInt().coerceIn(0, 0xFFFE)

    private fun putLe(b: ByteArray, off: Int, v: Long, size: Int) {
        for (i in 0 until size) b[off + i] = ((v shr (8 * i)) and 0xFF).toByte()
    }

    private class Writer {
        private val out = ByteArrayOutputStream()

        fun def(d: Def) {
            out.write(0x40 or d.local)
            out.write(0)            // reserved
            out.write(0)            // little-endian
            out.write(d.global and 0xFF)
            out.write((d.global shr 8) and 0xFF)
            out.write(d.fields.size)
            for (f in d.fields) {
                out.write(f.num); out.write(f.size); out.write(f.type)
            }
        }

        /** Values in the same order as the definition's fields. Times in ms are scaled to s × 1000 by the caller. */
        fun msg(d: Def, vararg values: Number) {
            require(values.size == d.fields.size) { "Field count mismatch for message ${d.global}" }
            out.write(d.local)
            d.fields.forEachIndexed { i, f ->
                val v = values[i].toLong()
                for (b in 0 until f.size) out.write(((v shr (8 * b)) and 0xFF).toInt())
            }
        }

        fun bytes(): ByteArray = out.toByteArray()
    }

    private val CRC_TABLE = intArrayOf(
        0x0000, 0xCC01, 0xD801, 0x1400, 0xF001, 0x3C00, 0x2800, 0xE401,
        0xA001, 0x6C00, 0x7800, 0xB401, 0x5000, 0x9C01, 0x8801, 0x4400,
    )

    fun crc(bytes: ByteArray, from: Int, to: Int): Int {
        var crc = 0
        for (i in from until to) {
            val byte = bytes[i].toInt() and 0xFF
            var tmp = CRC_TABLE[crc and 0xF]
            crc = (crc shr 4) and 0x0FFF
            crc = crc xor tmp xor CRC_TABLE[byte and 0xF]
            tmp = CRC_TABLE[crc and 0xF]
            crc = (crc shr 4) and 0x0FFF
            crc = crc xor tmp xor CRC_TABLE[(byte shr 4) and 0xF]
        }
        return crc
    }
}
