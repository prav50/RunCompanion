package app.runcompanion.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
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
import app.runcompanion.service.HrLink
import app.runcompanion.service.HrSensor
import app.runcompanion.service.ActiveSession
import app.runcompanion.service.WorkoutService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Preview: the segment list and total time, then Start (spec 4.2 step 1). */
@Composable
fun PreviewScreen(vm: AppViewModel, workoutId: Long) {
    val settings by vm.settings.state.collectAsState()
    var workout by remember { mutableStateOf<Workout?>(null) }
    LaunchedEffect(workoutId) { workout = vm.workout(workoutId) }
    val w = workout

    ScreenScaffold(w?.name ?: "", onBack = { vm.back() }) {
        if (w != null) PreviewBody(vm, w, settings.testSpeed, settings.startCountdown)
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.PreviewBody(vm: AppViewModel, w: Workout, testSpeed: Int, startCountdown: Boolean) {
    val context = LocalContext.current
    val settingsHasStrap = vm.settings.state.collectAsState().value.hrAddress != null
    run {
        val plan = remember(w) { Planner.plan(w) }
        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(Planner.shortDuration(Planner.totalMs(w)), fontSize = 40.sp, fontWeight = FontWeight.Black, color = C.Run)
            if (w.notes.isNotBlank()) Text(w.notes, color = C.Dim, fontSize = 16.sp)
            if (settingsHasStrap) {
                KeepStrapConnected("preview") // connect now, so heart rate is ready at the start
                val hr by remember { HrSensor.get(context) }.state.collectAsState()
                Notice(strapStatusText(hr), color = if (hr.bpm != null) C.Run else C.WarmCool)
            }
            if (testSpeed > 1) {
                Notice("Test mode: this run plays at ${testSpeed}× and is marked as a test.", color = C.Test)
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
                        .background(C.Panel, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.width(6.dp).height(28.dp).background(segmentColor(p.segment.type)))
                    Spacer(Modifier.width(12.dp))
                    Text(p.segment.name, Modifier.weight(1f), fontSize = 19.sp, color = C.Text)
                    (p.segment.target as? Target.HrZone)?.let { t ->
                        Text("Z${t.zone}", color = zoneColor(t.zone), fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(end = 12.dp))
                    }
                    if (p.repeatCount != null && p.repeatCount > 1) {
                        Text("${p.repeatNumber}/${p.repeatCount}", color = C.Dim, fontSize = 15.sp, modifier = Modifier.padding(end = 12.dp))
                    }
                    Text(Planner.shortDuration(p.durationMs), fontSize = 19.sp, fontWeight = FontWeight.Bold, color = C.Text)
                }
            }
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Spoken 3-2-1 countdown", Modifier.weight(1f), fontSize = 17.sp, color = C.Text)
                Switch(checked = startCountdown, onCheckedChange = { v -> vm.settings.update { it.copy(startCountdown = v) } })
            }
            BigButton(
                if (testSpeed > 1) "Start test (${testSpeed}×)" else "Start",
                { WorkoutService.start(context, w.id) },
                Modifier.fillMaxWidth(),
                color = if (testSpeed > 1) C.Test else C.Run,
                minHeight = 80,
                fontSize = 28,
            )
        }
    }
}

/** Active workout (spec section 7.4): big, glanceable, with a touch lock for the pouch. */
@Composable
fun ActiveScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val state by ActiveSession.state.collectAsState()
    var locked by remember { mutableStateOf(false) }
    var confirmEnd by remember { mutableStateOf(false) }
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
        Column(
            Modifier.fillMaxSize().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { vm.home() }) { Text("‹ Workouts", color = C.Dim, fontSize = 16.sp) }
                Spacer(Modifier.weight(1f))
                if (a.testSpeed > 1) Text("TEST ${a.testSpeed}×", color = C.Test, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            }
            Text(a.workoutName, color = C.Dim, fontSize = 18.sp)
            Spacer(Modifier.height(12.dp))
            Text(
                if (st.paused) "PAUSED" else (cur?.segment?.name ?: "").uppercase(),
                color = if (st.paused) C.WarmCool else color,
                fontSize = 64.sp, fontWeight = FontWeight.Black, textAlign = TextAlign.Center, lineHeight = 66.sp,
            )
            if (cur?.repeatCount != null && cur.repeatCount > 1) {
                Text("Repeat ${cur.repeatNumber} of ${cur.repeatCount}", color = C.Text, fontSize = 22.sp)
            }
            Text(
                Planner.clock(st.segmentRemainingMs),
                color = C.Text, fontSize = 112.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
            )
            val progress = cur?.let { (st.segmentElapsedMs.toFloat() / it.durationMs).coerceIn(0f, 1f) } ?: 0f
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(10.dp),
                color = color, trackColor = C.PanelHi,
            )
            Spacer(Modifier.height(16.dp))
            Text(
                st.next?.let { "Next: ${it.segment.name} · ${Planner.shortDuration(it.durationMs)}" } ?: "Last segment",
                color = C.Text, fontSize = 22.sp,
            )
            Text(
                "Elapsed ${Planner.elapsedClock(st.activeMs)}   ·   Left ${Planner.clock(st.workoutRemainingMs)}",
                color = C.Dim, fontSize = 18.sp, modifier = Modifier.padding(top = 6.dp),
            )
            if (a.hrLink != null) {
                val target = (cur?.segment?.target as? Target.HrZone)?.zone
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 10.dp)) {
                    Text(
                        "♥ ${a.hr ?: "--"}",
                        color = if (a.hr != null) zoneColor(a.hrZone) else C.Dim,
                        fontSize = 60.sp, fontWeight = FontWeight.Black,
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
                    Modifier.weight(1f), color = if (st.paused) C.Run else C.WarmCool, minHeight = 88, fontSize = 26,
                )
                BigButton("Skip", { WorkoutService.send(context, WorkoutService.ACTION_SKIP) }, Modifier.weight(1f),
                    color = C.PanelHi, textColor = C.Text, minHeight = 88, fontSize = 26)
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BigButton("🔒 Lock", { locked = true }, Modifier.weight(1f), color = C.PanelHi, textColor = C.Text, minHeight = 72)
                BigButton("End", { confirmEnd = true }, Modifier.weight(1f), color = C.Danger, textColor = Color.White, minHeight = 72)
            }
        }

        if (locked) LockOverlay(onUnlock = { locked = false })
        }
    }

    if (confirmEnd) {
        AlertDialog(
            onDismissRequest = { confirmEnd = false },
            confirmButton = {
                TextButton(onClick = { confirmEnd = false; WorkoutService.send(context, WorkoutService.ACTION_END) }) {
                    Text("End workout", color = C.Danger, fontSize = 18.sp)
                }
            },
            dismissButton = { TextButton(onClick = { confirmEnd = false }) { Text("Keep going", fontSize = 18.sp) } },
            title = { Text("End this workout?") },
            text = { Text("The run so far is saved.") },
        )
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
            modifier = Modifier.padding(32.dp).background(C.PanelHi, androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).padding(16.dp),
        )
    }
}
