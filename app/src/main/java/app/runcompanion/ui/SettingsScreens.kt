package app.runcompanion.ui

import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import app.runcompanion.BuildConfig
import app.runcompanion.core.ZoneAlert
import app.runcompanion.service.HrSensor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.graphics.Color
import app.runcompanion.data.LibraryBackup
import app.runcompanion.sync.StravaApi
import app.runcompanion.sync.StravaSync
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.FilterChip
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import app.runcompanion.core.PlannedSegment
import app.runcompanion.core.Segment
import app.runcompanion.core.SegmentType
import app.runcompanion.core.Speech
import app.runcompanion.data.NoEarphones
import app.runcompanion.data.Voice
import app.runcompanion.service.Buzz
import app.runcompanion.service.CuePlayer

private val savedFmt = SimpleDateFormat("EEE d MMM, h:mm a", Locale.forLanguageTag("en-AU"))

@Composable
private fun ToggleRow(title: String, subtitle: String? = null, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
            Text(title, fontSize = 18.sp, color = C.Text)
            subtitle?.let { Text(it, fontSize = 14.sp, color = C.Dim) }
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun RadioRow(title: String, selected: Boolean, onClick: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick)
        Text(title, fontSize = 18.sp, color = C.Text)
    }
}

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val s by vm.settings.state.collectAsState()
    var batteryOk by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        batteryOk = vm.isIgnoringBatteryOptimisations()
        onPauseOrDispose { }
    }
    val backup by vm.backup.state.collectAsState()
    val strava by vm.strava.account.collectAsState()
    val fitSave by vm.fitSave.state.collectAsState()
    val hrLive by remember { HrSensor.get(context) }.state.collectAsState()
    if (s.hrAddress != null) KeepStrapConnected("settings")
    var maxHrText by remember { mutableStateOf(if (s.maxHr > 0) s.maxHr.toString() else "") }
    var zonesText by remember { mutableStateOf(s.customZones) }
    val chooseFitFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            vm.fitSave.setFolder(uri)
        } catch (e: SecurityException) {
            vm.toast("The app can't keep saving to that folder. Try another one.")
        }
    }
    var confirmRestore by remember { mutableStateOf<Uri?>(null) }
    var confirmDisconnect by remember { mutableStateOf(false) }
    var restoreError by remember { mutableStateOf<String?>(null) }

    val chooseBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            vm.backup.setTarget(uri)
            vm.launch { if (vm.backup.saveNow(vm.repo)) vm.toast("Library backed up") }
        } catch (e: SecurityException) {
            vm.toast("That location doesn't allow the app to keep saving there. Try another folder.")
        }
    }
    val pickRestore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) confirmRestore = uri
    }

    ScreenScaffold("Settings", onBack = { vm.back() }) {
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                SectionTitle("Voice")
                Panel {
                    Voice.entries.forEach { v ->
                        RadioRow(v.label, s.voice == v) { vm.settings.update { it.copy(voice = v) } }
                    }
                    Text("Speaking speed: ${"%.1f".format(s.speechRate)}×", color = C.Text, fontSize = 16.sp)
                    Slider(
                        value = s.speechRate, valueRange = 0.7f..1.5f, steps = 7,
                        onValueChange = { v -> vm.settings.update { it.copy(speechRate = (v * 10).toInt() / 10f) } },
                    )
                    Text(
                        "If the accent doesn't change, install the voice in Settings → General management → Text-to-speech.",
                        color = C.Dim, fontSize = 14.sp,
                    )
                }
            }
            item {
                SectionTitle("Cues")
                Panel {
                    ToggleRow("Spoken 3-2-1 at start", checked = s.startCountdown) { v -> vm.settings.update { it.copy(startCountdown = v) } }
                    ToggleRow("5-second countdown before each change", "\"5 seconds\", then beeps at 3-2-1", s.countdownBeforeChange) { v ->
                        vm.settings.update { it.copy(countdownBeforeChange = v) }
                    }
                    ToggleRow("Halfway call", "In segments of 4 minutes or more", s.halfway) { v -> vm.settings.update { it.copy(halfway = v) } }
                    ToggleRow("Periodic status", "Elapsed time and time left", s.periodicStatus) { v -> vm.settings.update { it.copy(periodicStatus = v) } }
                    if (s.periodicStatus) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Every", color = C.Text)
                            listOf(2, 5, 10, 15).forEach { m ->
                                FilterChip(selected = s.periodicMinutes == m, onClick = { vm.settings.update { it.copy(periodicMinutes = m) } },
                                    label = { Text("$m min") })
                            }
                        }
                    }
                    ToggleRow("Vibration", checked = s.vibration) { v -> vm.settings.update { it.copy(vibration = v) } }
                    Text("With no earphones connected:", color = C.Text, fontSize = 16.sp)
                    NoEarphones.entries.forEach { n ->
                        RadioRow(n.label, s.noEarphones == n) { vm.settings.update { it.copy(noEarphones = n) } }
                    }
                    BigButton("Test cues", { vm.go(Screen.TestCues) }, Modifier.fillMaxWidth(), color = C.PanelHi, textColor = C.Text)
                }
            }
            item {
                SectionTitle("Battery")
                Panel {
                    Text(
                        if (batteryOk) "✓ Battery optimisation is off for this app." else "⚠ Battery optimisation is on: One UI may stop the app mid-run.",
                        color = if (batteryOk) C.Run else C.WarmCool, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                    )
                    if (!batteryOk) TextButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}")))
                    }) { Text("Turn off battery optimisation") }
                    Text(
                        "Also add Run Companion to Never sleeping apps: Settings → Battery → Background usage limits → Never sleeping apps.",
                        color = C.Dim, fontSize = 14.sp,
                    )
                    TextButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
                    }) { Text("Open app settings") }
                }
            }
            item {
                SectionTitle("Units")
                Panel { Text("Kilometres, min/km (metric)", color = C.Text, fontSize = 16.sp) }
            }
            item {
                SectionTitle("Heart rate")
                Panel {
                    Text(s.hrName ?: "No strap set up", color = C.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    if (s.hrAddress != null) Text(strapStatusText(hrLive), color = C.Dim, fontSize = 15.sp)
                    BigButton(
                        if (s.hrAddress == null) "Set up strap…" else "Change strap…", { vm.go(Screen.HrStrap) },
                        Modifier.fillMaxWidth(), color = C.PanelHi, textColor = C.Text,
                    )
                    Text("Zones", color = C.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    RadioRow("From my max heart rate", !s.useCustomZones) { vm.settings.update { it.copy(useCustomZones = false) } }
                    RadioRow("My own zones (e.g. from the Fenix 6)", s.useCustomZones) { vm.settings.update { it.copy(useCustomZones = true) } }
                    if (!s.useCustomZones) {
                        OutlinedTextField(
                            maxHrText,
                            { t ->
                                maxHrText = t.filter(Char::isDigit).take(3)
                                vm.settings.update { it.copy(maxHr = maxHrText.toIntOrNull() ?: 0) }
                            },
                            Modifier.fillMaxWidth(), label = { Text("Max heart rate (bpm)") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    } else {
                        OutlinedTextField(
                            zonesText,
                            { t ->
                                zonesText = t
                                vm.settings.update { it.copy(customZones = t) }
                            },
                            Modifier.fillMaxWidth(), label = { Text("Lowest bpm of zones 1 to 5") },
                            placeholder = { Text("120, 135, 150, 165, 178") }, singleLine = true,
                        )
                    }
                    val zones = s.hrZones()
                    if (zones == null) {
                        Text(
                            if (s.useCustomZones) "Enter five rising numbers, separated by commas." else "Enter a max heart rate between 100 and 230.",
                            color = C.WarmCool, fontSize = 14.sp,
                        )
                    } else {
                        (1..5).forEach { z -> Text("Zone $z: ${zones.label(z)}", color = zoneColor(z), fontSize = 16.sp, fontWeight = FontWeight.Bold) }
                    }
                    ToggleRow(
                        "Warn when outside a segment's target zone",
                        "After 20 s out of the zone, never in a segment's first minute, at most every 90 s",
                        s.zoneAlerts,
                    ) { v -> vm.settings.update { it.copy(zoneAlerts = v) } }
                }
            }
            item {
                SectionTitle("Strava")
                Panel {
                    val a = strava
                    when {
                        a != null -> {
                            Text("✓ Connected as ${a.athleteName}", color = C.Run, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            Text(
                                "Each finished run uploads automatically when there's a connection. Test runs are never uploaded.",
                                color = C.Dim, fontSize = 14.sp,
                            )
                            TextButton(onClick = { confirmDisconnect = true }) { Text("Disconnect Strava", color = C.Danger) }
                        }
                        !StravaApi.configured -> {
                            Text("Automatic upload is off", color = C.Text, fontSize = 18.sp)
                            Text(
                                "Strava now only gives API access to paid subscribers. Upload the saved FIT files by hand instead " +
                                    "(see FIT files below). If you subscribe later, see README → Connect Strava.",
                                color = C.Dim, fontSize = 14.sp,
                            )
                        }
                        else -> {
                            Text("Not connected", color = C.Text, fontSize = 18.sp)
                            Text("Sign in once and runs upload to Strava automatically.", color = C.Dim, fontSize = 14.sp)
                            BigButton("Connect with Strava", {
                                context.startActivity(Intent(Intent.ACTION_VIEW, StravaSync.beginConnect(context)))
                            }, Modifier.fillMaxWidth(), color = Color(0xFFFC4C02), textColor = Color.White)
                        }
                    }
                }
            }
            item {
                SectionTitle("FIT files")
                Panel {
                    ToggleRow(
                        "Save a FIT file after every run", "Ready to upload to Strava or Garmin Connect. Test runs are skipped.",
                        fitSave.enabled,
                    ) { vm.fitSave.setEnabled(it) }
                    if (fitSave.enabled) {
                        Text("Saving to ${fitSave.whereLabel}", color = C.Text, fontSize = 16.sp)
                        fitSave.lastSavedName?.let { Text("Last saved: $it", color = C.Dim, fontSize = 14.sp) }
                        fitSave.error?.let { Text("⚠ $it", color = C.Danger, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { chooseFitFolder.launch(null) }) { Text("Choose folder…") }
                            if (fitSave.folderUri != null) TextButton(onClick = { vm.fitSave.useDownloads() }) { Text("Use Downloads") }
                        }
                    }
                    Text(
                        "To upload: Strava → strava.com → ＋ → Upload activity → File. Garmin Connect → connect.garmin.com → " +
                            "Import Data (passes on to Strava if the two are linked).",
                        color = C.Dim, fontSize = 14.sp,
                    )
                }
            }
            item {
                SectionTitle("Library backup")
                Panel {
                    if (backup.uri == null) {
                        Text("Off", color = C.Text, fontSize = 18.sp)
                        Text(
                            "Choose a file once (for example in a Google Drive folder) and the app saves the whole library there " +
                                "after every change.",
                            color = C.Dim, fontSize = 14.sp,
                        )
                        BigButton("Choose backup file…", { chooseBackup.launch(LibraryBackup.FILE_NAME) }, Modifier.fillMaxWidth())
                    } else {
                        Text("Saving to ${backup.label ?: "backup file"}", color = C.Text, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(
                            backup.lastSavedAt?.let { "Last saved ${savedFmt.format(Date(it))}" } ?: "Not saved yet",
                            color = C.Dim, fontSize = 14.sp,
                        )
                        backup.error?.let { Text("⚠ Last save failed: $it", color = C.Danger, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = {
                                vm.launch { vm.toast(if (vm.backup.saveNow(vm.repo)) "Library backed up" else "Backup failed") }
                            }) { Text("Save now") }
                            TextButton(onClick = { chooseBackup.launch(LibraryBackup.FILE_NAME) }) { Text("Change file…") }
                            TextButton(onClick = { vm.backup.stop() }) { Text("Turn off", color = C.Dim) }
                        }
                    }
                    TextButton(onClick = { pickRestore.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) {
                        Text("Restore library from a backup file…")
                    }
                }
            }

            item {
                SectionTitle("Developer")
                Panel {
                    Text("Test mode", color = C.Text, fontSize = 18.sp)
                    Text("Plays workouts faster with every cue firing as normal. Test runs are marked and never uploaded.", color = C.Dim, fontSize = 14.sp)
                    listOf(1 to "Off (normal speed)", 10 to "10× speed", 30 to "30× speed").forEach { (v, label) ->
                        RadioRow(label, s.testSpeed == v) { vm.settings.update { it.copy(testSpeed = v) } }
                    }
                }
            }
            item {
                Text(
                    "Run Companion ${BuildConfig.VERSION_NAME} · build ${BuildConfig.VERSION_CODE}",
                    color = C.Dim, fontSize = 14.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 8.dp),
                )
            }
        }
    }

    confirmRestore?.let { uri ->
        AlertDialog(
            onDismissRequest = { confirmRestore = null },
            confirmButton = {
                TextButton(onClick = {
                    confirmRestore = null
                    vm.restoreFrom(uri) { restoreError = it }
                }) { Text("Replace library", color = C.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmRestore = null }) { Text("Cancel") } },
            title = { Text("Replace your workouts?") },
            text = { Text("Every workout on the phone is replaced with the ones in that file, and backups then save to it. Run history isn't affected.") },
        )
    }
    restoreError?.let { msg ->
        AlertDialog(
            onDismissRequest = { restoreError = null },
            confirmButton = { TextButton(onClick = { restoreError = null }) { Text("OK") } },
            title = { Text("Restore failed") },
            text = { Text(msg) },
        )
    }
    if (confirmDisconnect) {
        AlertDialog(
            onDismissRequest = { confirmDisconnect = false },
            confirmButton = {
                TextButton(onClick = {
                    confirmDisconnect = false
                    vm.launch { StravaSync.disconnect(context); vm.toast("Strava disconnected") }
                }) { Text("Disconnect", color = C.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDisconnect = false }) { Text("Cancel") } },
            title = { Text("Disconnect Strava?") },
            text = { Text("Runs stop uploading. Activities already on Strava stay there.") },
        )
    }
}

/** Preview every voice line and vibration pattern before a run (spec section 6). */
@Composable
fun TestCuesScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val cues = remember { CuePlayer(context) { vm.settings.current } }
    DisposableEffect(Unit) { onDispose { cues.shutdown() } }
    var earphones by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        earphones = cues.earphonesConnected()
        onPauseOrDispose { }
    }

    val run = PlannedSegment(1, Segment(SegmentType.RUN, durationMs = 600_000), 2, 3, firstInRepeat = true)
    val walk = PlannedSegment(2, Segment(SegmentType.RECOVER, label = "Walk", durationMs = 60_000), 2, 3)
    val warm = PlannedSegment(0, Segment(SegmentType.WARMUP, durationMs = 600_000))

    val lines: List<Triple<String, String, Buzz?>> = listOf(
        Triple("Workout start", Speech.start("5K plan — 3 × 10/1", warm), Buzz.START),
        Triple("Change to run", Speech.segment(run), Buzz.RUN),
        Triple("Change to walk", Speech.segment(walk), Buzz.EASE),
        Triple("Countdown", Speech.countdown(5), Buzz.TICK),
        Triple("Halfway", Speech.halfway(300_000), null),
        Triple("Periodic status", Speech.status(20 * 60_000L, 28 * 60_000L), null),
        Triple("Workout complete", Speech.complete(34 * 60_000L), Buzz.COMPLETE),
        Triple("Heart rate (periodic status)", Speech.heartRate(152, 3), null),
        Triple("Outside target zone", Speech.zoneAlert(ZoneAlert(168, 3, above = true)), Buzz.ALERT),
        Triple("Strap disconnected", Speech.STRAP_LOST, Buzz.ALERT),
    )

    ScreenScaffold("Test cues", onBack = { vm.back() }) {
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Notice(
                    if (earphones) "Earphones connected: cues play through them."
                    else "No earphones connected: " + if (vm.settings.current.noEarphones == NoEarphones.SPEAKER) "cues use the phone speaker." else "vibration only.",
                    color = if (earphones) C.Run else C.Easy,
                )
            }
            item { SectionTitle("Voice and vibration") }
            lines.forEach { (title, text, buzz) ->
                item {
                    Panel {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.foundation.layout.Column(Modifier.weight(1f)) {
                                Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = C.Text)
                                Text("\"$text\"", fontSize = 15.sp, color = C.Dim)
                            }
                            TextButton(onClick = { cues.speak(text, interrupt = true); buzz?.let(cues::buzz) }) { Text("▶ Play", fontSize = 18.sp) }
                        }
                    }
                }
            }
            item {
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Countdown beeps 3-2-1", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = C.Text)
                        TextButton(onClick = {
                            vm.launch {
                                for (n in 3 downTo 1) { cues.beep(n); cues.buzz(Buzz.TICK); kotlinx.coroutines.delay(1000) }
                            }
                        }) { Text("▶ Play", fontSize = 18.sp) }
                    }
                }
            }
            item { SectionTitle("Vibration only — try with the phone in the pouch") }
            Buzz.entries.forEach { b ->
                item {
                    Panel {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(b.label, Modifier.weight(1f), fontSize = 17.sp, color = C.Text)
                            TextButton(onClick = { cues.buzz(b) }) { Text("▶ Buzz", fontSize = 18.sp) }
                        }
                    }
                }
            }
        }
    }
}
