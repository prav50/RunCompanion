package app.runcompanion.core

/** The words spoken for each cue (spec section 6). Australian English. */
object Speech {

    /** "10 minutes", "1 minute 30 seconds", "45 seconds", "1 hour 5 minutes" */
    fun duration(ms: Long): String {
        val total = (ms + 500) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        val parts = ArrayList<String>()
        if (h > 0) parts += plural(h, "hour")
        if (m > 0) parts += plural(m, "minute")
        if (s > 0 && h == 0L) parts += plural(s, "second")
        if (parts.isEmpty()) parts += "0 seconds"
        return parts.joinToString(" ")
    }

    /** Whole minutes only, for totals: "34 minutes". Under a minute it falls back to seconds. */
    fun minutes(ms: Long): String {
        val total = ms / 1000
        if (total < 60) return plural(total, "second")
        val h = total / 3600
        val m = (total % 3600) / 60
        return if (h > 0) listOfNotNull(plural(h, "hour"), if (m > 0) plural(m, "minute") else null).joinToString(" ")
        else plural(m, "minute")
    }

    private fun plural(n: Long, word: String) = if (n == 1L) "1 $word" else "$n ${word}s"

    /** "6/2 × 6" → "6 and 2 times 6"; "5K plan — 3 × 10/1" → "5K plan, 3 times 10 and 1" */
    fun speakableName(name: String): String = name
        .replace(Regex("\\s*[—–]\\s*"), ", ")
        .replace(Regex("\\s*[×]\\s*"), " times ")
        .replace(Regex("(\\d)\\s*x\\s*(\\d)"), "$1 times $2")
        .replace(Regex("\\s*/\\s*"), " and ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** "Run. 10 minutes. Repeat 2 of 3." */
    fun segment(p: PlannedSegment): String {
        p.segment.cue?.let { return it }
        val sb = StringBuilder("${p.segment.name}. ${duration(p.durationMs)}.")
        if (p.firstInRepeat && p.repeatCount != null && p.repeatCount > 1) {
            sb.append(" Repeat ${p.repeatNumber} of ${p.repeatCount}.")
        }
        (p.segment.target as? Target.HrZone)?.let { sb.append(" Zone ${it.zone}.") }
        return sb.toString()
    }

    fun start(workoutName: String, first: PlannedSegment) =
        "Starting ${speakableName(workoutName)}. ${segment(first)}"

    fun countdown(seconds: Int) = "$seconds seconds"

    fun halfway(remainingMs: Long) = "Halfway. ${duration(remainingMs)} left."

    fun status(elapsedMs: Long, remainingMs: Long) =
        "${minutes(elapsedMs)} done. ${duration(remainingMs)} to go."

    fun complete(elapsedMs: Long) = "Workout complete. ${minutes(elapsedMs)}."

    fun ended(elapsedMs: Long) = "Workout ended. ${minutes(elapsedMs)}."

    fun resumedAfterRestart(p: PlannedSegment, remainingMs: Long) =
        "Workout resumed. ${p.segment.name}, ${duration(remainingMs)} left."

    // ---- Phase 2: heart rate ----

    /** "Heart rate 152, zone 3." */
    fun heartRate(bpm: Int, zone: Int?) = if (zone != null && zone > 0) "Heart rate $bpm, zone $zone." else "Heart rate $bpm."

    fun zoneAlert(a: ZoneAlert) =
        if (a.above) "Heart rate ${a.bpm}, above zone ${a.targetZone}. Ease off."
        else "Heart rate ${a.bpm}, below zone ${a.targetZone}. Pick it up."

    const val STRAP_LOST = "Heart rate strap disconnected."
    const val STRAP_CONNECTED = "Heart rate strap connected."

    const val PAUSED = "Paused."
    const val RESUMED = "Resumed."
}
