package app.runcompanion.core

/*
 * Workout data model (spec section 5). Pure Kotlin, no Android imports, so it can be unit-tested
 * on any JVM. Segments end by time, or by distance once GPS is on (Phase 6).
 */

class WorkoutFormatException(message: String) : Exception(message)

enum class SegmentType(val json: String, val display: String) {
    WARMUP("warmup", "Warm-up"),
    RUN("run", "Run"),
    RECOVER("recover", "Recover"),
    COOLDOWN("cooldown", "Cool-down"),
    REST("rest", "Rest");

    /** Whether a change into this segment is "effort up" (two strong buzzes) or "ease off" (three short). */
    val isEffort: Boolean get() = this == RUN

    companion object {
        fun fromJson(s: String): SegmentType {
            val key = s.lowercase().replace("-", "").replace("_", "").replace(" ", "")
            return entries.firstOrNull { it.json == key }
                ?: throw WorkoutFormatException("Unknown segment type \"$s\" (use warmup, run, recover, cooldown or rest)")
        }
    }
}

enum class EndsBy(val json: String) {
    TIME("time"),
    LAP("lap"),          // Phase 4
    DISTANCE("distance"); // Phase 6

    companion object {
        fun fromJson(s: String): EndsBy =
            entries.firstOrNull { it.json.equals(s, ignoreCase = true) }
                ?: throw WorkoutFormatException("Unknown endsBy \"$s\" (use time or distance)")
    }
}

sealed interface Target {
    data class HrZone(val zone: Int) : Target                                  // Phase 2
    data class PaceRange(val fastSecPerKm: Int, val slowSecPerKm: Int) : Target // Phase 6
}

sealed interface Step

data class Segment(
    val type: SegmentType,
    val label: String? = null,
    val endsBy: EndsBy = EndsBy.TIME,
    /** Duration for time-based segments, in milliseconds. */
    val durationMs: Long = 0,
    /** Distance in metres for distance-based segments (Phase 6). */
    val distanceM: Int? = null,
    val target: Target? = null,
    /** Optional custom text spoken at the start of this segment instead of the default cue. */
    val cue: String? = null,
) : Step {
    /** The name used on screen and in voice cues: the label if set (e.g. "Walk"), otherwise the type. */
    val name: String get() = label?.takeIf { it.isNotBlank() } ?: type.display

    val isDistance: Boolean get() = endsBy == EndsBy.DISTANCE
}

data class RepeatBlock(
    val count: Int,
    val segments: List<Segment>,
) : Step

data class Workout(
    val id: Long = 0,
    val name: String,
    val notes: String = "",
    val steps: List<Step>,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
)
