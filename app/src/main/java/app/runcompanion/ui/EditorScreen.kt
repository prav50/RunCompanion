package app.runcompanion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.runcompanion.core.EndsBy
import app.runcompanion.core.Planner
import app.runcompanion.core.RepeatBlock
import app.runcompanion.core.Segment
import app.runcompanion.core.SegmentType
import app.runcompanion.core.Step
import app.runcompanion.core.Target
import app.runcompanion.core.Workout
import app.runcompanion.core.WorkoutCodec
import app.runcompanion.core.WorkoutFormatException

/* Editable copies of the model. Durations are kept as text so the fields can be half-typed. */

private var keySeq = 0L

private data class ESeg(
    val key: Long = keySeq++,
    val type: SegmentType = SegmentType.RUN,
    val label: String = "",
    /** Phase 6: ends after a distance instead of a time. */
    val byDistance: Boolean = false,
    val minutes: String = "5",
    val seconds: String = "0",
    val metres: String = "400",
    val cue: String = "",
    /** Heart-rate zone target (kept as-is so editing never loses it). */
    val hrTarget: Target.HrZone? = null,
    /** Phase 6: pace range target, as typed ("4:30" to "5:00" per km). */
    val usePace: Boolean = false,
    val paceFast: String = "",
    val paceSlow: String = "",
) {
    fun durationMs(): Long? {
        val m = minutes.trim().ifEmpty { "0" }.toIntOrNull() ?: return null
        val s = seconds.trim().ifEmpty { "0" }.toIntOrNull() ?: return null
        if (m < 0 || s !in 0..59) return null
        val ms = (m * 60L + s) * 1000
        return if (ms >= 1000) ms else null
    }

    fun distanceM(): Int? = metres.trim().toIntOrNull()?.takeIf { it in 50..100_000 }

    /** The pace target, or null if not set; throws if it's set but can't be read. */
    fun paceTarget(): Target.PaceRange? {
        if (!usePace) return null
        val a = (WorkoutCodec.parseDuration(paceFast.trim()) / 1000).toInt()
        val b = (WorkoutCodec.parseDuration(paceSlow.trim()) / 1000).toInt()
        if (a !in 120..1800 || b !in 120..1800) throw WorkoutFormatException("pace")
        return Target.PaceRange(minOf(a, b), maxOf(a, b))
    }

    /** The segment, or the reason it can't be saved yet. */
    fun toSegment(): Pair<Segment?, String?> {
        val target: Target? = try { paceTarget() ?: hrTarget } catch (e: WorkoutFormatException) {
            return null to "Check the pace targets: type them like 4:30 and 5:00 (min:sec per km)."
        }
        val name = label.trim().ifEmpty { null }
        val c = cue.trim().ifEmpty { null }
        return if (byDistance) {
            val d = distanceM() ?: return null to "Check the distances: each needs 50 m to 100,000 m."
            Segment(type, name, EndsBy.DISTANCE, distanceM = d, target = target, cue = c) to null
        } else {
            val ms = durationMs() ?: return null to "Check the times: each segment needs at least 1 second (seconds 0–59)."
            Segment(type, name, durationMs = ms, target = target, cue = c) to null
        }
    }

    companion object {
        fun from(s: Segment): ESeg {
            val pace = s.target as? Target.PaceRange
            return ESeg(
                type = s.type, label = s.label ?: "",
                byDistance = s.isDistance,
                minutes = if (s.isDistance) "5" else (s.durationMs / 60_000).toString(),
                seconds = if (s.isDistance) "0" else ((s.durationMs / 1000) % 60).toString(),
                metres = (s.distanceM ?: 400).toString(),
                cue = s.cue ?: "",
                hrTarget = s.target as? Target.HrZone,
                usePace = pace != null,
                paceFast = pace?.let { Planner.pace(it.fastSecPerKm) } ?: "",
                paceSlow = pace?.let { Planner.pace(it.slowSecPerKm) } ?: "",
            )
        }
    }
}

private sealed interface EStep { val key: Long }
private data class EOne(val seg: ESeg) : EStep { override val key get() = seg.key }
private data class ERepeat(override val key: Long = keySeq++, val count: Int = 3, val segs: List<ESeg>) : EStep

private fun toEdit(steps: List<Step>): List<EStep> = steps.map {
    when (it) {
        is Segment -> EOne(ESeg.from(it))
        is RepeatBlock -> ERepeat(count = it.count, segs = it.segments.map(ESeg::from))
    }
}

private fun <T> List<T>.moved(i: Int, d: Int): List<T> {
    val j = i + d
    if (j !in indices) return this
    val m = toMutableList(); val x = m.removeAt(i); m.add(j, x); return m
}

private fun <T> List<T>.replaced(i: Int, v: T): List<T> = toMutableList().also { it[i] = v }
private fun <T> List<T>.removed(i: Int): List<T> = toMutableList().also { it.removeAt(i) }

@Composable
fun EditorScreen(vm: AppViewModel, workoutId: Long?) {
    var loaded by remember { mutableStateOf(workoutId == null) }
    var name by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var steps by remember {
        mutableStateOf<List<EStep>>(
            listOf(
                EOne(ESeg(type = SegmentType.WARMUP, label = "Walk", minutes = "5")),
                ERepeat(count = 3, segs = listOf(ESeg(type = SegmentType.RUN, minutes = "6"), ESeg(type = SegmentType.RECOVER, label = "Walk", minutes = "1"))),
            )
        )
    }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(workoutId) {
        if (workoutId != null) {
            vm.workout(workoutId)?.let { w -> name = w.name; notes = w.notes; steps = toEdit(w.steps) }
            loaded = true
        }
    }

    /** Pure: returns the workout, or the reason it can't be saved yet. */
    fun build(): Pair<Workout?, String?> {
        if (name.isBlank()) return null to "Give the workout a name."
        val out = ArrayList<Step>()
        for (s in steps) {
            when (s) {
                is EOne -> {
                    val (seg, problem) = s.seg.toSegment()
                    out += seg ?: return null to problem
                }
                is ERepeat -> {
                    if (s.segs.isEmpty()) return null to "A repeat block is empty."
                    out += RepeatBlock(s.count, s.segs.map { e ->
                        val (seg, problem) = e.toSegment()
                        seg ?: return null to problem
                    })
                }
            }
        }
        if (out.isEmpty()) return null to "Add at least one segment."
        return Workout(id = workoutId ?: 0, name = name.trim(), notes = notes.trim(), steps = out) to null
    }

    val preview = remember(name, notes, steps) { build().first }

    ScreenScaffold(if (workoutId == null) "New workout" else "Edit workout", onBack = { vm.back() }, actions = {
        TextButton(onClick = {
            val (w, problem) = build()
            error = problem
            if (w == null) return@TextButton
            vm.launch { vm.repo.save(w); vm.back() }
        }) { Text("Save", fontSize = 18.sp, fontWeight = FontWeight.Bold, color = C.Run) }
    }) {
        if (loaded) LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
            }
            item {
                OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(), label = { Text("Notes (optional)") })
            }
            item {
                val total = preview?.let { Planner.totalLabel(it) } ?: "—"
                Text("Total: $total", color = C.Run, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                preview?.let { Text(Planner.summary(it), color = C.Dim, fontSize = 14.sp) }
                error?.let { Text(it, color = C.Danger, fontSize = 15.sp) }
            }
            itemsIndexed(steps, key = { _, s -> s.key }) { i, s ->
                when (s) {
                    is EOne -> SegmentEditor(
                        s.seg,
                        onChange = { steps = steps.replaced(i, EOne(it)) },
                        onUp = { steps = steps.moved(i, -1) },
                        onDown = { steps = steps.moved(i, +1) },
                        onDelete = { steps = steps.removed(i) },
                    )
                    is ERepeat -> RepeatEditor(
                        s,
                        onChange = { steps = steps.replaced(i, it) },
                        onUp = { steps = steps.moved(i, -1) },
                        onDown = { steps = steps.moved(i, +1) },
                        onDelete = { steps = steps.removed(i) },
                    )
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { steps = steps + EOne(ESeg()) }, Modifier.weight(1f)) { Text("+ Segment") }
                    OutlinedButton(onClick = {
                        steps = steps + ERepeat(segs = listOf(ESeg(type = SegmentType.RUN), ESeg(type = SegmentType.RECOVER, label = "Walk", minutes = "1")))
                    }, Modifier.weight(1f)) { Text("+ Repeat block") }
                }
            }
        }
    }
}

@Composable
private fun RowControls(onUp: () -> Unit, onDown: () -> Unit, onDelete: () -> Unit) {
    Row {
        TextButton(onClick = onUp) { Text("↑", fontSize = 20.sp) }
        TextButton(onClick = onDown) { Text("↓", fontSize = 20.sp) }
        TextButton(onClick = onDelete) { Text("✕", fontSize = 18.sp, color = C.Danger) }
    }
}

@Composable
private fun SegmentEditor(
    seg: ESeg,
    onChange: (ESeg) -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onDelete: () -> Unit,
    inRepeat: Boolean = false,
) {
    var typeMenu by remember { mutableStateOf(false) }
    var zoneMenu by remember { mutableStateOf(false) }
    Panel(if (inRepeat) Modifier.padding(start = 12.dp) else Modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { typeMenu = true }) {
                    Text("${seg.type.display} ▾", color = segmentColor(seg.type), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
                DropdownMenu(expanded = typeMenu, onDismissRequest = { typeMenu = false }) {
                    SegmentType.entries.forEach { t ->
                        DropdownMenuItem(text = { Text(t.display) }, onClick = { typeMenu = false; onChange(seg.copy(type = t)) })
                    }
                }
            }
            Box {
                val zone = seg.hrTarget?.zone
                TextButton(onClick = { zoneMenu = true }) {
                    Text(
                        when {
                            zone != null -> "♥ Z$zone ▾"
                            seg.usePace -> "Pace ▾"
                            else -> "Target ▾"
                        },
                        color = if (zone != null) zoneColor(zone) else if (seg.usePace) C.Easy else C.Dim, fontSize = 17.sp,
                    )
                }
                DropdownMenu(expanded = zoneMenu, onDismissRequest = { zoneMenu = false }) {
                    DropdownMenuItem(text = { Text("No target") }, onClick = {
                        zoneMenu = false; onChange(seg.copy(hrTarget = null, usePace = false))
                    })
                    (1..5).forEach { z ->
                        DropdownMenuItem(text = { Text("Heart rate zone $z") }, onClick = {
                            zoneMenu = false; onChange(seg.copy(hrTarget = Target.HrZone(z), usePace = false))
                        })
                    }
                    DropdownMenuItem(text = { Text("Pace range (needs GPS)") }, onClick = {
                        zoneMenu = false
                        onChange(seg.copy(hrTarget = null, usePace = true, paceFast = seg.paceFast.ifEmpty { "5:00" }, paceSlow = seg.paceSlow.ifEmpty { "5:30" }))
                    })
                }
            }
            RowControls(onUp, onDown, onDelete)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Ends after", color = C.Dim, fontSize = 15.sp)
            FilterChip(selected = !seg.byDistance, onClick = { onChange(seg.copy(byDistance = false)) }, label = { Text("Time") })
            FilterChip(selected = seg.byDistance, onClick = { onChange(seg.copy(byDistance = true)) }, label = { Text("Distance (GPS)") })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (seg.byDistance) {
                OutlinedTextField(
                    seg.metres, { onChange(seg.copy(metres = it.filter(Char::isDigit).take(6))) }, Modifier.width(140.dp),
                    label = { Text("metres") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            } else {
                OutlinedTextField(
                    seg.minutes, { onChange(seg.copy(minutes = it.filter(Char::isDigit).take(3))) }, Modifier.width(96.dp),
                    label = { Text("min") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    seg.seconds, { onChange(seg.copy(seconds = it.filter(Char::isDigit).take(2))) }, Modifier.width(96.dp),
                    label = { Text("sec") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            OutlinedTextField(
                seg.label, { onChange(seg.copy(label = it)) }, Modifier.weight(1f),
                label = { Text("Spoken name") }, placeholder = { Text(seg.type.display) }, singleLine = true,
            )
        }
        if (seg.usePace) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Pace", color = C.Easy, fontSize = 16.sp)
                OutlinedTextField(
                    seg.paceFast, { onChange(seg.copy(paceFast = it.filter { c -> c.isDigit() || c == ':' }.take(5))) }, Modifier.width(100.dp),
                    label = { Text("from") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    seg.paceSlow, { onChange(seg.copy(paceSlow = it.filter { c -> c.isDigit() || c == ':' }.take(5))) }, Modifier.width(100.dp),
                    label = { Text("to") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                Text("min/km", color = C.Dim, fontSize = 15.sp)
            }
        }
        OutlinedTextField(
            seg.cue, { onChange(seg.copy(cue = it)) }, Modifier.fillMaxWidth(),
            label = { Text("Custom cue (optional)") }, placeholder = { Text("Replaces the spoken cue for this segment") },
        )
    }
}

@Composable
private fun RepeatEditor(
    r: ERepeat,
    onChange: (ERepeat) -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onDelete: () -> Unit,
) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Repeat", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = C.Text)
            TextButton(onClick = { if (r.count > 1) onChange(r.copy(count = r.count - 1)) }) { Text("−", fontSize = 24.sp) }
            Text("${r.count} ×", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = C.Run)
            TextButton(onClick = { if (r.count < 99) onChange(r.copy(count = r.count + 1)) }) { Text("+", fontSize = 24.sp) }
            Box(Modifier.weight(1f))
            RowControls(onUp, onDown, onDelete)
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            r.segs.forEachIndexed { i, s ->
                SegmentEditor(
                    s,
                    onChange = { onChange(r.copy(segs = r.segs.replaced(i, it))) },
                    onUp = { onChange(r.copy(segs = r.segs.moved(i, -1))) },
                    onDown = { onChange(r.copy(segs = r.segs.moved(i, +1))) },
                    onDelete = { onChange(r.copy(segs = r.segs.removed(i))) },
                    inRepeat = true,
                )
            }
        }
        OutlinedButton(onClick = { onChange(r.copy(segs = r.segs + ESeg())) }, Modifier.fillMaxWidth()) { Text("+ Segment in this repeat") }
    }
}
