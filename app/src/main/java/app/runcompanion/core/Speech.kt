package app.runcompanion.core

/**
 * The words spoken for each cue (spec section 6). Australian English.
 * Kept brief (28 Nov): segment name, length, then position, e.g. "Run, 4 minutes, 1 of 3."
 */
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

    /** Roughly, for "time left": "3 minutes", "1 minute 30 seconds", "40 seconds". */
    fun timeLeft(ms: Long): String {
        val s = (ms + 500) / 1000
        return when {
            s >= 120 -> plural((s + 30) / 60, "minute")
            s >= 60 -> duration(((s + 5) / 10) * 10_000)
            s >= 10 -> plural(((s + 5) / 10) * 10, "second")
            else -> plural(s, "second")
        }
    }

    /** "400 metres", "1 kilometre", "1.5 kilometres" */
    fun distance(m: Int): String = when {
        m < 1000 -> plural(m.toLong(), "metre")
        m % 1000 == 0 -> plural((m / 1000).toLong(), "kilometre")
        else -> "%s kilometres".format("%.2f".format(m / 1000.0).trimEnd('0').trimEnd('.'))
    }

    /** Recorded distance for status calls: "3.4 kilometres". */
    fun kilometres(m: Double): String {
        val km = "%.1f".format(m / 1000)
        return if (km == "1.0") "1 kilometre" else "${km.removeSuffix(".0")} kilometres"
    }

    /** Pace in words the voice reads well: "5 42", "5 oh 5", "6 minutes" (never "5:42", which can come out as a time of day). */
    fun pace(secPerKm: Int): String {
        val m = secPerKm / 60
        val s = secPerKm % 60
        return when {
            s == 0 -> "$m minutes"
            s < 10 -> "$m oh $s"
            else -> "$m $s"
        }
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

    private fun target(t: Target?): String? = when (t) {
        is Target.HrZone -> "zone ${t.zone}"
        is Target.PaceRange -> "pace ${pace(t.fastSecPerKm)} to ${pace(t.slowSecPerKm)}"
        null -> null
    }

    /** "Run, 10 minutes, 2 of 3." / "Run, 400 metres, 2 of 6." */
    fun segment(p: PlannedSegment): String {
        p.segment.cue?.let { return it }
        val amount = p.distanceM?.let { distance(it) } ?: duration(p.durationMs)
        return listOfNotNull(p.segment.name, amount, p.position, target(p.segment.target)).joinToString(", ") + "."
    }

    /** "Run, 3 minutes left, 2 of 6" — for the kilometre readout. */
    fun segmentLeft(p: PlannedSegment, remainingMs: Long, remainingM: Double?): String {
        val left = if (p.isDistance) distance(((remainingM ?: 0.0) / 10).toInt() * 10) else timeLeft(remainingMs)
        return listOfNotNull(p.segment.name, "$left left", p.position).joinToString(", ")
    }

    /** Workout start: just the first segment ("Warm-up, 10 minutes."); free run: "Free run started." */
    fun start(first: PlannedSegment?) = first?.let { segment(it) } ?: FREE_RUN_STARTED

    fun halfway(remainingMs: Long) = "Halfway, ${duration(remainingMs)} left."

    fun halfwayDistance(remainingM: Double) = "Halfway, ${distance(((remainingM + 5) / 10).toInt() * 10)} left."

    /** "20 minutes, 3.4 kilometres, 28 minutes to go, heart rate 152." */
    fun status(activeMs: Long, remainingMs: Long?, distanceM: Double?, hr: Int?): String = listOfNotNull(
        minutes(activeMs),
        distanceM?.let { kilometres(it) },
        remainingMs?.let { "${duration(it)} to go" },
        hr?.let { "heart rate $it" },
    ).joinToString(", ") + "."

    /** Said when the last segment ends; the run carries on recording until Stop. */
    const val COMPLETE = "Run complete."

    /** Said when Stop is pressed: "Run stopped. 41 minutes, 6.2 kilometres." */
    fun stopped(activeMs: Long, distanceM: Double?) =
        "Run stopped. " + listOfNotNull(minutes(activeMs), distanceM?.takeIf { it >= 50 }?.let { kilometres(it) }).joinToString(", ") + "."

    fun resumedAfterRestart(p: PlannedSegment?, remainingMs: Long, remainingM: Double?) =
        if (p == null) "Run resumed." else "Run resumed. ${segmentLeft(p, remainingMs, remainingM)}."

    const val FREE_RUN_STARTED = "Free run started."

    // ---- Phase 2: heart rate ----

    /** "Heart rate 152, zone 3." */
    fun heartRate(bpm: Int, zone: Int?) = if (zone != null && zone > 0) "Heart rate $bpm, zone $zone." else "Heart rate $bpm."

    fun zoneAlert(a: ZoneAlert) =
        if (a.above) "Heart rate ${a.bpm}, above zone ${a.targetZone}. Ease off."
        else "Heart rate ${a.bpm}, below zone ${a.targetZone}. Pick it up."

    const val STRAP_LOST = "Heart rate strap disconnected."
    const val STRAP_CONNECTED = "Heart rate strap connected."

    // ---- Phase 6: GPS ----

    fun paceAlert(a: PaceAlert) =
        if (a.tooSlow) "Pace ${pace(a.paceSecPerKm)}, too slow." else "Pace ${pace(a.paceSecPerKm)}, too fast."

    /**
     * The kilometre readout: "2 kay. 152. Run, 3 minutes left, 2 of 6."
     * "kay" rather than "2K", which the voice can read as "two thousand".
     */
    fun kmReadout(items: List<KmItem>, mark: KmMark, hr: Int?, segment: String?, elapsedMs: Long): String? {
        val parts = items.mapNotNull { item ->
            when (item) {
                KmItem.DISTANCE -> "${mark.km} kay"
                KmItem.HEART_RATE -> hr?.toString()
                KmItem.SEGMENT -> segment
                KmItem.LAST_KM_PACE -> "pace ${pace(mark.paceSecPerKm)}"
                KmItem.LAST_KM_HR -> mark.avgHr?.let { "average $it" }
                KmItem.ELAPSED -> minutes(elapsedMs)
            }
        }
        return if (parts.isEmpty()) null else parts.joinToString(". ") + "."
    }

    const val GPS_WAITING = "Waiting for GPS."
    const val GPS_FOUND = "GPS found."

    const val PAUSED = "Paused."
    const val RESUMED = "Resumed."
}
