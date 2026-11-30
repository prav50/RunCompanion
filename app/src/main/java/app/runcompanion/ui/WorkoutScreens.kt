package app.runcompanion.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.runcompanion.core.Planner
import app.runcompanion.core.Target
import app.runcompanion.core.Workout
import app.runcompanion.data.AppSettings
import app.runcompanion.service.ActiveSession
import app.runcompanion.service.GpsLink
import app.runcompanion.service.GpsSensor
import app.runcompanion.service.HrLink
import app.runcompanion.service.HrSensor
import app.runcompanion.service.WorkoutService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** "Z3" or "4:30–5:00", for a segment's target. */
fun targetLabel(t: Target?): String? = when (t) {
    is Target.HrZone -> "Z${t.zone}"
    is Target.PaceRange -> "${Planner.pace(t.fastSecPerKm)}–${Planner.pace(t.slowSecPerKm)}"
    null -> null
}

/** Preview: the segment list and total time, the cue switches, then Start (spec 4.2 step 1). Also used for a free run. */
@Composable
fun PreviewScreen(vm: AppViewModel, workoutId: Long) {
    val settings by vm.settings.state.collectAsState()
    val freeRun = workoutId == WorkoutService.FREE_RUN_ID
    var workout by remember { mutableStateOf<Workout?>(null) }
    LaunchedEffect(workoutId) { if (!freeRun) workout = vm.workout(workoutId) }
    val w = workout

    ScreenScaffold(if (freeRun) "Free run" else w?.name ?: "", onBack = { vm.back() }) {
        if (freeRun || w != null) PreviewBody(vm, w, workoutId, settings)
    }
}

@Composable
private fun ColumnScope.PreviewBody(vm: AppViewModel, w: Workout?, workoutId: Long, s: AppSettings) {
    val context = LocalContext.current
    val plan = remember(w) { w?.let { Planner.plan(it) } ?: emptyList() }
    val hasDistance = plan.any { it.isDistance }
    val testSpeed = s.testSpeed
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (w == null) {
            Text("Just run", fontSize = 40.sp, fontWeight = FontWeight.Black, color = C.Run)
            Text("No workout: time, heart rate and distance are recorded until you press Stop.", color = C.Dim, fontSize = 16.sp)
        } else {
            Text(Planner.totalLabel(w), fontSize = 40.sp, fontWeight = FontWeight.Black, color = C.Run)
            if (w.notes.isNotBlank()) Text(w.notes, color = C.Dim, fontSize = 16.sp)
        }
        if (s.hrAddress != null) {
            KeepStrapConnected("preview") // connect now, so heart rate is ready at the start
            val hr by remember { HrSensor.get(context) }.state.collectAsState()
            Notice(strapStatusText(hr), color = if (hr.bpm != null) C.Run else C.WarmCool)
        }
        when {
            !s.gps -> if (hasDistance) Notice("GPS is off: the distance segments will only end when you skip them.", color = C.Danger)
            testSpeed > 1 -> Notice("Test mode: distance is simulated at 6:00/km.", color = C.Test)
            else -> {
                KeepGpsOn("preview") // start looking now, so there's a fix by the time you press Start
                val gps by remember { GpsSensor.get(context) }.state.collectAsState()
                val fix = gpsFixAction(gps.link)
                Notice(gpsStatusText(gps), color = gpsColor(gps.link), action = fix?.first, onAction = fix?.second ?: {})
            }
        }
        if (testSpeed > 1) {
            Notice("Test mode: this run plays at ${testSpeed}× and is marked as a test.", color = C.Test)
        }
        if (s.allCuesOff) {
            Notice("Voice, beeps and vibration are all off: this run will give no cues at all.", color = C.Danger)
        }
    }
    LazyColumn(
        Modifier.weight(1f),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(plan) { p ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(C.Panel, RoundedCornerShape(10.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(6.dp).height(28.dp).background(segmentColor(p.segment.type)))
                Spacer(Modifier.width(12.dp))
                Text(p.segment.name, Modifier.weight(1f), fontSize = 19.sp, color = C.Text)
                targetLabel(p.segment.target)?.let { t ->
                    val zone = (p.segment.target as? Target.HrZone)?.zone
                    Text(t, color = if (zone != null) zoneColor(zone) else C.Easy, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(end = 12.dp))
                }
                if (p.repeatCount != null && p.repeatCount > 1) {
                    Text("${p.repeatNumber}/${p.repeatCount}", color = C.Dim, fontSize = 15.sp, modifier = Modifier.padding(end = 12.dp))
                }
                Text(Planner.segmentAmount(p.segment), fontSize = 19.sp, fontWeight = FontWeight.Bold, color = C.Text)
            }
        }
    }
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // The three cue switches (28 Nov), remembered until changed.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CueChip("Voice", s.voiceOn, Modifier.weight(1f)) { v -> vm.settings.update { it.copy(voiceOn = v) } }
            CueChip("Beeps", s.beepsOn, Modifier.weight(1f)) { v -> vm.settings.update { it.copy(beepsOn = v) } }
            CueChip("Vibration", s.vibration, Modifier.weight(1f)) { v -> vm.settings.update { it.copy(vibration = v) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CueChip("GPS", s.gps, Modifier.weight(1f)) { v -> vm.settings.update { it.copy(gps = v) } }
            CueChip("3-2-1 start", s.startCountdown, Modifier.weight(1f)) { v -> vm.settings.update { it.copy(startCountdown = v) } }
            CueChip("Km readout", s.kmReadout, Modifier.weight(1f), enabled = s.gps) { v -> vm.settings.update { it.copy(kmReadout = v) } }
        }
        BigButton(
            if (testSpeed > 1) "Start test (${testSpeed}×)" else "Start",
            { WorkoutService.start(context, workoutId) },
            Modifier.fillMaxWidth().padding(top = 4.dp),
            color = if (testSpeed > 1) C.Test else C.Run,
            minHeight = 80,
            fontSize = 28,
        )
    }
}

@Composable
private fun CueChip(label: String, on: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    FilterChip(
        selected = on && enabled,
        onClick = { onChange(!on) },
        enabled = enabled,
        label = { Text((if (on && enabled) "✓ " else "") + label, fontSize = 16.sp, maxLines = 1) },
        modifier = modifier.height(44.dp),
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = C.Run.copy(alpha = 0.22f),
            selectedLabelColor = C.Text,
            labelColor = C.Dim,
        ),
    )
}

/** Active workout (spec section 7.4): big, glanceable, with a touch lock for the pouch. */
@Composable
fun ActiveScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val state by ActiveSession.state.collectAsState()
    var locked by remember { mutableStateOf(false) }
    var confirmStop by remember { mutableStateOf(false) }
    val a = state

    Box(
        Modifier
            .fillMaxSize()
            .background(C.Bg)
            .safeDrawingPadding()
    ) {
        val st = a?.status
        if (a == null) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("No workout running", color = C.Dim, fontSize = 20.sp)
                TextButton(onClick = { vm.home() }) { Text("Back to workouts") }
            }
        } else if (a.startCountdown != null || st == null) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(a.workoutName, color = C.Dim, fontSize = 22.sp)
                Text(a.startCountdown?.toString() ?: "…", color = C.Run, fontSize = 180.sp, fontWeight = FontWeight.Black)
            }
        } else {
            val cur = st.current
            val color = cur?.let { segmentColor(it.segment.type) } ?: C.Run
            val showDistance = a.distanceM != null
            Column(
                Modifier.fillMaxSize().padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { vm.home() }) { Text("‹ Workouts", color = C.Dim, fontSize = 16.sp) }
                    Spacer(Modifier.weight(1f))
                    if (a.gpsLink != null && a.gpsLink != GpsLink.GOOD) {
                        Text(if (a.gpsLink == GpsLink.WEAK) "GPS weak" else "No GPS", color = gpsColor(a.gpsLink),
                            fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(end = 8.dp))
                    }
                    if (a.testSpeed > 1) Text("TEST ${a.testSpeed}×", color = C.Test, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                }
                Text(a.workoutName, color = C.Dim, fontSize = 18.sp)
                Spacer(Modifier.height(8.dp))
                val clockSize = if (showDistance) 92.sp else 112.sp
                if (cur == null) {
                    // After the last segment, or a free run: the clock counts up until Stop.
                    Text(
                        when {
                            st.paused -> "PAUSED"
                            st.freeRun -> "FREE RUN"
                            else -> "RUN COMPLETE"
                        },
                        color = if (st.paused) C.WarmCool else C.Run,
                        fontSize = 52.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, lineHeight = 56.sp,
                    )
                    if (!st.freeRun) Text("Recording until you press Stop", color = C.Text, fontSize = 20.sp)
                    Text(
                        Planner.elapsedClock(st.activeMs),
                        color = C.Text, fontSize = clockSize, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                    )
                } else {
                    Text(
                        if (st.paused) "PAUSED" else cur.segment.name.uppercase(),
                        color = if (st.paused) C.WarmCool else color,
                        fontSize = 64.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, lineHeight = 66.sp,
                    )
                    val sub = listOfNotNull(cur.position, targetLabel(cur.segment.target)?.let { "target $it" })
                    if (sub.isNotEmpty()) Text(sub.joinToString(" · "), color = C.Text, fontSize = 22.sp)
                    Text(
                        st.segmentRemainingM?.let { "${it.toInt()} m" } ?: Planner.clock(st.segmentRemainingMs),
                        color = C.Text, fontSize = clockSize, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                    )
                    LinearProgressIndicator(
                        progress = { st.segmentProgress },
                        modifier = Modifier.fillMaxWidth().height(10.dp),
                        color = color, trackColor = C.PanelHi,
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        st.next?.let { "Next: ${it.segment.name} · ${Planner.segmentAmount(it.segment)}" } ?: "Last segment",
                        color = C.Text, fontSize = 22.sp,
                    )
                    Text(
                        listOfNotNull(
                            "Elapsed ${Planner.elapsedClock(st.activeMs)}",
                            st.workoutRemainingMs?.let { "Left ${Planner.clock(it)}" },
                        ).joinToString("   ·   "),
                        color = C.Dim, fontSize = 18.sp, modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (showDistance) {
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                        BigStat(Planner.km(a.distanceM ?: 0.0), "distance")
                        BigStat(Planner.pace(a.paceSecPerKm), "pace /km")
                    }
                }
                if (a.hrLink != null) {
                    val target = (cur?.segment?.target as? Target.HrZone)?.zone
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        Text(
                            "♥ ${a.hr ?: "--"}",
                            color = if (a.hr != null) zoneColor(a.hrZone) else C.Dim,
                            fontSize = if (showDistance) 48.sp else 60.sp, fontWeight = FontWeight.Black,
                        )
                        Column(Modifier.padding(start = 14.dp)) {
                            Text(
                                when {
                                    a.hr == null && a.hrLink == HrLink.CONNECTED -> "no reading"
                                    a.hr == null -> "strap not connected"
                                    a.hrZone == null -> "bpm"
                                    a.hrZone == 0 -> "below zone 1"
                                    else -> "Zone ${a.hrZone}"
                                },
                                color = C.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold,
                            )
                            target?.let { t ->
                                val off = a.hr != null && a.hrZone != null && a.hrZone != t
                                Text("Target zone $t", color = if (off) C.WarmCool else C.Dim, fontSize = 17.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BigButton(
                        if (st.paused) "Resume" else "Pause",
                        { WorkoutService.send(context, if (st.paused) WorkoutService.ACTION_RESUME else WorkoutService.ACTION_PAUSE) },
                        Modifier.weight(1f), color = if (st.paused) C.Run else C.WarmCool, minHeight = 80, fontSize = 26,
                    )
                    // Nothing to skip after the last segment or in a free run.
                    if (cur != null) {
                        BigButton("Skip", { WorkoutService.send(context, WorkoutService.ACTION_SKIP) }, Modifier.weight(1f),
                            color = C.PanelHi, textColor = C.Text, minHeight = 80, fontSize = 26)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BigButton("🔒 Lock", { locked = true }, Modifier.weight(1f), color = C.PanelHi, textColor = C.Text, minHeight = 72)
                    BigButton("Stop", { confirmStop = true }, Modifier.weight(1f), color = C.Danger, textColor = Color.White, minHeight = 72)
                }
            }

            if (locked) LockOverlay(onUnlock = { locked = false })
        }
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            confirmButton = {
                TextButton(onClick = { confirmStop = false; WorkoutService.send(context, WorkoutService.ACTION_END) }) {
                    Text("Stop and save", color = C.Danger, fontSize = 18.sp)
                }
            },
            dismissButton = { TextButton(onClick = { confirmStop = false }) { Text("Keep going", fontSize = 18.sp) } },
            title = { Text("Stop this run?") },
            text = { Text("The run is saved and its FIT file written.") },
        )
    }
}

@Composable
private fun BigStat(value: String, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = C.Text, fontSize = 40.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
        Text(label, color = C.Dim, fontSize = 15.sp)
    }
}

/** Covers the screen so sweaty or pocket touches do nothing. Hold for 1.5 s to unlock. */
@Composable
private fun LockOverlay(onUnlock: () -> Unit) {
    val scope = rememberCoroutineScope()
    var holding by remember { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.55f))
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    holding = true
                    val job = scope.launch { delay(1500); onUnlock() }
                    tryAwaitRelease()
                    job.cancel()
                    holding = false
                })
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Text(
            if (holding) "Keep holding…" else "🔒 Locked — press and hold anywhere to unlock",
            color = C.Text, fontSize = 20.sp, textAlign = TextAlign.Center,
            modifier = Modifier.padding(32.dp).background(C.PanelHi, RoundedCornerShape(12.dp)).padding(16.dp),
        )
    }
}
