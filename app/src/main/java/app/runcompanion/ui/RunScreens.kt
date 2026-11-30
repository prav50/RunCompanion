package app.runcompanion.ui

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import app.runcompanion.core.PlannedSegment
import app.runcompanion.core.Planner
import app.runcompanion.core.SegmentType
import app.runcompanion.core.WorkoutCodec
import app.runcompanion.data.LapEntity
import app.runcompanion.data.RunEntity
import app.runcompanion.data.fitFileName
import app.runcompanion.sync.StravaApi
import app.runcompanion.sync.StravaStatus
import app.runcompanion.sync.StravaSync
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val dateFmt = SimpleDateFormat("EEE d MMM yyyy, h:mm a", Locale.forLanguageTag("en-AU"))

/** Run summary (spec section 7.5): totals, the route (Phase 6) and a table of segments, with FIT export. */
@Composable
fun SummaryScreen(vm: AppViewModel, runId: Long) {
    val context = LocalContext.current
    val run by remember(runId) { vm.repo.runs.observe(runId) }.collectAsState(initial = null)
    val laps by remember(runId) { vm.repo.runs.observeLaps(runId) }.collectAsState(initial = emptyList())
    var confirmDelete by remember { mutableStateOf(false) }
    val strava by vm.strava.account.collectAsState()
    val fitSave by vm.fitSave.state.collectAsState()
    var route by remember(runId) { mutableStateOf<List<Pair<Double, Double>>>(emptyList()) }
    LaunchedEffect(runId) {
        route = vm.repo.runs.samples(runId).mapNotNull { s -> s.latitude?.let { lat -> s.longitude?.let { lon -> lat to lon } } }
    }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        vm.launch {
            val bytes = vm.repo.buildFit(runId)
            if (bytes == null) { vm.toast("Nothing to export"); return@launch }
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) }
            vm.toast("FIT file saved")
        }
    }

    fun share(r: RunEntity) = vm.launch {
        val bytes = vm.repo.buildFit(runId) ?: return@launch
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, fitFileName(r)).apply { writeBytes(bytes) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/octet-stream")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(send, "Share FIT file"))
    }

    ScreenScaffold("Run summary", onBack = { if (vm.stack.size > 1) vm.back() else vm.home() }) {
        val r = run
        if (r == null) {
            Text("Nothing was recorded for this run.", color = C.Dim, fontSize = 18.sp, modifier = Modifier.padding(16.dp))
        } else {
            // The workout as it was run, for the planned distance of distance segments.
            val plan = remember(r.workoutStepsJson) {
                runCatching { Planner.plan(WorkoutCodec.parseStepsJson(r.workoutStepsJson)) }.getOrDefault(emptyList())
            }
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Text(r.workoutName, fontSize = 30.sp, fontWeight = FontWeight.Black, color = C.Text)
                    Text(dateFmt.format(Date(r.startTime)), color = C.Dim, fontSize = 16.sp)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        if (plan.isNotEmpty()) Badge(if (r.completed) "Completed" else "Ended early", if (r.completed) C.Run else C.WarmCool)
                        if (r.isTest) Badge("Test ${r.testSpeed}× — not uploaded", C.Test)
                    }
                }
                item {
                    Panel {
                        r.distanceM?.let { d ->
                            Row {
                                Stat("Distance", Planner.km(d), Modifier.weight(1f))
                                Stat("Avg pace", Planner.pace(Planner.paceSecPerKm(r.timerMs, d)) + " /km", Modifier.weight(1f))
                            }
                        }
                        Row {
                            Stat("Total time", Planner.elapsedClock(r.elapsedMs), Modifier.weight(1f))
                            Stat("Moving time", Planner.elapsedClock(r.timerMs), Modifier.weight(1f))
                        }
                        Row {
                            Stat("Segments", "${laps.size}", Modifier.weight(1f))
                            Stat("Paused", Planner.elapsedClock((r.elapsedMs - r.timerMs).coerceAtLeast(0)), Modifier.weight(1f))
                        }
                        if (r.avgHr != null) Row {
                            Stat("Avg heart rate", "${r.avgHr}", Modifier.weight(1f))
                            Stat("Max heart rate", "${r.maxHr ?: "—"}", Modifier.weight(1f))
                        }
                    }
                }
                if (route.size >= 2) item {
                    Panel {
                        Text("Route", color = C.Dim, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        RouteShape(route)
                        Text("Green: start · red: finish. Strava and Garmin Connect show it on a map.", color = C.Dim, fontSize = 13.sp)
                    }
                } else if (r.distanceM != null && !r.isTest) item {
                    Text("No GPS positions were recorded for this run.", color = C.Dim, fontSize = 14.sp)
                }
                item {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
                        Text("#", Modifier.width(32.dp), color = C.Dim)
                        Text("Segment", Modifier.weight(1f), color = C.Dim)
                        Text("Plan", Modifier.width(72.dp), color = C.Dim, textAlign = TextAlign.End)
                        Text("Actual", Modifier.width(80.dp), color = C.Dim, textAlign = TextAlign.End)
                    }
                    HorizontalDivider(color = C.PanelHi)
                }
                items(laps, key = { it.id }) { LapRow(it, plan.getOrNull(it.segmentIndex)) }
                if (strava == null && !StravaApi.configured) item {
                    ManualUploadPanel(r, fitSave.enabled, fitSave.whereLabel)
                } else item {
                    StravaPanel(
                        run = r,
                        connected = strava != null,
                        onUpload = { vm.launch { StravaSync.uploadNow(context, r.id) } },
                        onOpen = { id -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.strava.com/activities/$id"))) },
                        onSettings = { vm.go(Screen.Settings) },
                    )
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 8.dp)) {
                        BigButton("Save FIT file…", { saver.launch(fitFileName(r)) }, Modifier.fillMaxWidth())
                        BigButton("Share FIT file…", { share(r) }, Modifier.fillMaxWidth(), color = C.PanelHi, textColor = C.Text)
                        TextButton(onClick = { confirmDelete = true }) { Text("Delete this run", color = C.Danger) }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    vm.launch { StravaSync.cancel(context, runId); vm.repo.runs.deleteRun(runId); vm.back() }
                }) { Text("Delete", color = C.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
            title = { Text("Delete this run?") },
            text = { Text("This can't be undone.") },
        )
    }
}

/** How to get this run onto Strava or Garmin Connect by hand (the free route). */
@Composable
private fun ManualUploadPanel(run: RunEntity, autoSaveOn: Boolean, where: String) {
    Panel {
        Text("Upload to Strava or Garmin Connect", color = C.Dim, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        if (run.isTest) {
            Text("Test run: no FIT file was saved automatically.", color = C.Dim, fontSize = 16.sp)
        } else if (autoSaveOn) {
            Text("FIT file saved to $where:", color = C.Text, fontSize = 16.sp)
            Text(fitFileName(run), color = C.Run, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            "Strava: strava.com → ＋ → Upload activity → File, and pick the FIT file.\n" +
                "Garmin Connect: connect.garmin.com → ＋ (or the cloud icon) → Import Data. If Garmin is linked to Strava, it goes on to Strava too.",
            color = C.Dim, fontSize = 14.sp,
        )
    }
}

/** Phase 5: where this run stands with Strava, with Upload / Try again / Open in Strava. */
@Composable
private fun StravaPanel(run: RunEntity, connected: Boolean, onUpload: () -> Unit, onOpen: (Long) -> Unit, onSettings: () -> Unit) {
    Panel {
        Text("Strava", color = C.Dim, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        when {
            run.isTest -> Text("Test runs are never uploaded.", color = C.Dim, fontSize = 16.sp)
            run.stravaStatus == StravaStatus.UPLOADED -> {
                Text("✓ On Strava", color = C.Run, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                run.stravaError?.let { Text(it, color = C.Dim, fontSize = 14.sp) }
                run.stravaActivityId?.let { id ->
                    BigButton("Open in Strava", { onOpen(id) }, Modifier.fillMaxWidth(), color = C.PanelHi, textColor = C.Text)
                }
            }
            run.stravaStatus == StravaStatus.UPLOADING -> Text("Uploading…", color = C.Text, fontSize = 18.sp)
            run.stravaStatus == StravaStatus.WAITING -> {
                Text("Waiting to upload: it goes as soon as there's a connection.", color = C.Text, fontSize = 16.sp)
                run.stravaError?.let { Text(it, color = C.Dim, fontSize = 14.sp) }
                if (connected) TextButton(onClick = onUpload) { Text("Try now") }
            }
            run.stravaStatus == StravaStatus.FAILED -> {
                Text("✗ Upload failed", color = C.Danger, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                run.stravaError?.let { Text(it, color = C.Dim, fontSize = 14.sp) }
                if (connected) BigButton("Try again", onUpload, Modifier.fillMaxWidth())
                else TextButton(onClick = onSettings) { Text("Connect Strava in Settings") }
            }
            !connected -> {
                Text("Not uploaded. Connect Strava in Settings to upload runs automatically.", color = C.Dim, fontSize = 16.sp)
                TextButton(onClick = onSettings) { Text("Open Settings") }
            }
            else -> {
                Text("Not uploaded (recorded before Strava was connected).", color = C.Dim, fontSize = 16.sp)
                BigButton("Upload to Strava", onUpload, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun LapRow(l: LapEntity, planned: PlannedSegment?) {
    val type = runCatching { SegmentType.fromJson(l.segmentType) }.getOrDefault(SegmentType.RUN)
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("${l.lapIndex + 1}", Modifier.width(32.dp), color = C.Dim, fontSize = 16.sp)
        Column(Modifier.weight(1f)) {
            Text(l.segmentName, color = segmentColor(type), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            val extra = listOfNotNull(
                if (l.repeatCount != null && l.repeatCount > 1) "repeat ${l.repeatNumber}/${l.repeatCount}" else null,
                if (l.skipped) "skipped" else null,
                l.distanceM?.takeIf { it > 0 }?.let { d ->
                    Planner.km(d) + (l.avgPaceSecPerKm?.let { " · ${Planner.pace(it.toInt())} /km" } ?: "")
                },
                l.avgHr?.let { "♥ avg $it, max ${l.maxHr}" },
            )
            if (extra.isNotEmpty()) Text(extra.joinToString(" · "), color = C.Dim, fontSize = 13.sp)
        }
        val plannedText = when {
            planned?.distanceM != null -> Planner.shortDistance(planned.distanceM!!)
            l.plannedMs > 0 -> Planner.elapsedClock(l.plannedMs)
            else -> "—" // the time after the workout, or a free run
        }
        Text(plannedText, Modifier.width(72.dp), color = C.Dim, fontSize = 16.sp, textAlign = TextAlign.End)
        Text(Planner.elapsedClock(l.activeMs), Modifier.width(80.dp), color = C.Text, fontSize = 18.sp, textAlign = TextAlign.End, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, color = C.Dim, fontSize = 14.sp)
        Text(value, color = C.Text, fontSize = 28.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun Badge(text: String, color: Color) {
    Text(
        text, color = Color.Black, fontSize = 13.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier
            .padding(vertical = 2.dp)
            .background(color, RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/** History (spec section 7.6): past runs, newest first. */
@Composable
fun HistoryScreen(vm: AppViewModel) {
    val runs by vm.repo.runs.observeHistory().collectAsState(initial = emptyList())
    ScreenScaffold("History", onBack = { vm.back() }) {
        if (runs.isEmpty()) {
            Text("No runs yet. Finished workouts appear here.", color = C.Dim, fontSize = 18.sp, modifier = Modifier.padding(16.dp))
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(runs, key = { it.id }) { r ->
                Panel(Modifier.clickable { vm.go(Screen.Summary(r.id)) }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(r.workoutName, fontSize = 20.sp, fontWeight = FontWeight.Bold, color = C.Text)
                            Text(dateFmt.format(Date(r.startTime)), fontSize = 14.sp, color = C.Dim)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(Planner.elapsedClock(r.timerMs), fontSize = 22.sp, fontWeight = FontWeight.Bold, color = C.Text)
                            r.distanceM?.takeIf { it > 0 }?.let { Text(Planner.km(it), fontSize = 15.sp, color = C.Run) }
                            when {
                                r.isTest -> Text("TEST", color = C.Test, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                !r.completed -> Text("ended early", color = C.WarmCool, fontSize = 13.sp)
                            }
                            when (r.stravaStatus) {
                                StravaStatus.UPLOADED -> Text("✓ Strava", color = C.Run, fontSize = 13.sp)
                                StravaStatus.WAITING, StravaStatus.UPLOADING -> Text("⏳ Strava", color = C.Dim, fontSize = 13.sp)
                                StravaStatus.FAILED -> Text("✗ Strava", color = C.Danger, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }
    }
}
