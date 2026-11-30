package app.runcompanion.core

/**
 * Reads and writes the workout library file format (spec sections 4.1, 4.4 and 5):
 *
 *   { "workouts": [ { "name": "...", "notes": "...", "steps": [ ... ] } ] }
 *
 * A single workout object, or a bare list of workouts, is also accepted on import.
 */
object WorkoutCodec {


    fun parseLibrary(text: String): List<Workout> {
        val root = try { Json.parse(text) } catch (e: WorkoutFormatException) {
            throw WorkoutFormatException("Not valid JSON: ${e.message}")
        }
        val list: List<*> = when (root) {
            is Map<*, *> -> when {
                root["workouts"] is List<*> -> root["workouts"] as List<*>
                root.containsKey("steps") -> listOf(root)
                else -> throw WorkoutFormatException("Expected a \"workouts\" list")
            }
            is List<*> -> root
            else -> throw WorkoutFormatException("Expected a \"workouts\" list")
        }
        if (list.isEmpty()) throw WorkoutFormatException("The file has no workouts")
        return list.mapIndexed { i, w ->
            val m = w as? Map<*, *> ?: throw WorkoutFormatException("Workout ${i + 1} is not an object")
            try { parseWorkout(m) } catch (e: WorkoutFormatException) {
                val name = (m["name"] as? String) ?: "#${i + 1}"
                throw WorkoutFormatException("Workout \"$name\": ${e.message}")
            }
        }
    }

    fun parseWorkout(m: Map<*, *>): Workout {
        val name = (m["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw WorkoutFormatException("missing \"name\"")
        val steps = parseSteps(m["steps"], nested = false)
        if (steps.isEmpty()) throw WorkoutFormatException("has no steps")
        return Workout(name = name, notes = (m["notes"] as? String) ?: "", steps = steps)
    }

    /** Parses only the steps array; used for the database column. */
    fun parseStepsJson(text: String): List<Step> = parseSteps(Json.parse(text), nested = false)

    private fun parseSteps(v: Any?, nested: Boolean): List<Step> {
        val list = v as? List<*> ?: throw WorkoutFormatException("\"steps\" must be a list")
        return list.map { s ->
            val m = s as? Map<*, *> ?: throw WorkoutFormatException("each step must be an object")
            if (m.containsKey("repeat")) {
                if (nested) throw WorkoutFormatException("repeat blocks can't be nested")
                val count = (m["repeat"] as? Number)?.toInt()
                    ?: throw WorkoutFormatException("\"repeat\" must be a number")
                if (count < 1 || count > 99) throw WorkoutFormatException("repeat count must be 1–99")
                val inner = parseSteps(m["steps"], nested = true).map { it as Segment }
                if (inner.isEmpty()) throw WorkoutFormatException("a repeat block has no steps")
                RepeatBlock(count, inner)
            } else parseSegment(m)
        }
    }

    private fun parseSegment(m: Map<*, *>): Segment {
        val type = SegmentType.fromJson(m["type"] as? String ?: throw WorkoutFormatException("a step is missing \"type\""))
        val endsBy = EndsBy.fromJson((m["endsBy"] as? String) ?: "time")
        if (endsBy == EndsBy.LAP) throw WorkoutFormatException("lap-press segments aren't supported (use time or distance)")
        val durationMs = if (endsBy == EndsBy.TIME) parseDuration(m["value"]) else 0L
        if (endsBy == EndsBy.TIME && durationMs < 1000) throw WorkoutFormatException("a segment must be at least 1 second")
        val distance = if (endsBy == EndsBy.DISTANCE) parseDistance(m["value"]) else null
        val target = (m["target"] as? Map<*, *>)?.let { t ->
            when {
                t["hrZone"] is Number -> Target.HrZone((t["hrZone"] as Number).toInt())
                t["pace"] is String -> parsePace(t["pace"] as String)
                else -> null
            }
        }
        return Segment(
            type = type,
            label = (m["label"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
            endsBy = endsBy,
            durationMs = durationMs,
            distanceM = distance,
            target = target,
            cue = (m["cue"] as? String)?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    /** Accepts "m:ss", "h:mm:ss" or a plain number of seconds. */
    fun parseDuration(v: Any?): Long {
        return when (v) {
            is Number -> (v.toDouble() * 1000).toLong()
            is String -> {
                val parts = v.trim().split(":")
                val nums = parts.map { it.trim().toIntOrNull() ?: throw WorkoutFormatException("bad time \"$v\"") }
                val secs = when (nums.size) {
                    1 -> nums[0]
                    2 -> nums[0] * 60 + nums[1]
                    3 -> nums[0] * 3600 + nums[1] * 60 + nums[2]
                    else -> throw WorkoutFormatException("bad time \"$v\"")
                }
                if (nums.size > 1 && nums.drop(1).any { it >= 60 }) throw WorkoutFormatException("bad time \"$v\"")
                secs * 1000L
            }
            else -> throw WorkoutFormatException("a time segment needs a \"value\" like \"5:00\"")
        }
    }

    /** Metres, as a number (400) or text ("400", "400 m", "1.5 km"). */
    fun parseDistance(v: Any?): Int {
        val m = when (v) {
            is Number -> v.toDouble()
            is String -> {
                val t = v.trim().lowercase().replace(" ", "")
                when {
                    t.endsWith("km") -> t.removeSuffix("km").toDoubleOrNull()?.times(1000)
                    t.endsWith("m") -> t.removeSuffix("m").toDoubleOrNull()
                    else -> t.toDoubleOrNull()
                }
            }
            else -> null
        } ?: throw WorkoutFormatException("a distance segment needs a \"value\" in metres, like 400")
        val r = Math.round(m).toInt()
        if (r < 50 || r > 100_000) throw WorkoutFormatException("a distance must be between 50 m and 100 km")
        return r
    }

    private fun parsePace(s: String): Target.PaceRange {
        val (a, b) = s.split("-").map { parseDuration(it.trim()) / 1000 }.let {
            if (it.size != 2) throw WorkoutFormatException("pace must look like \"5:00-5:30\"") else it[0] to it[1]
        }
        return Target.PaceRange(minOf(a, b).toInt(), maxOf(a, b).toInt())
    }

    fun formatDuration(ms: Long): String {
        val total = (ms / 1000).toInt()
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    // ---- writing ----

    fun libraryToJson(workouts: List<Workout>): String =
        Json.write(mapOf("workouts" to workouts.map { workoutToMap(it) }))

    fun workoutToMap(w: Workout): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        m["name"] = w.name
        if (w.notes.isNotBlank()) m["notes"] = w.notes
        m["steps"] = stepsToList(w.steps)
        return m
    }

    fun stepsToJson(steps: List<Step>): String = Json.write(stepsToList(steps), pretty = false)

    private fun stepsToList(steps: List<Step>): List<Any?> = steps.map { s ->
        when (s) {
            is RepeatBlock -> linkedMapOf("repeat" to s.count, "steps" to s.segments.map { segmentToMap(it) })
            is Segment -> segmentToMap(s)
        }
    }

    private fun segmentToMap(s: Segment): Map<String, Any?> {
        val m = LinkedHashMap<String, Any?>()
        m["type"] = s.type.json
        s.label?.let { m["label"] = it }
        m["endsBy"] = s.endsBy.json
        m["value"] = when (s.endsBy) {
            EndsBy.TIME -> formatDuration(s.durationMs)
            EndsBy.DISTANCE -> s.distanceM
            EndsBy.LAP -> null
        }
        when (val t = s.target) {
            is Target.HrZone -> m["target"] = mapOf("hrZone" to t.zone)
            is Target.PaceRange -> m["target"] = mapOf("pace" to "${formatDuration(t.fastSecPerKm * 1000L)}-${formatDuration(t.slowSecPerKm * 1000L)}")
            null -> {}
        }
        s.cue?.let { m["cue"] = it }
        return m
    }
}
