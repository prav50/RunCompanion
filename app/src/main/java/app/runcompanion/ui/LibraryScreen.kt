package app.runcompanion.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import app.runcompanion.core.Planner
import app.runcompanion.core.Workout
import app.runcompanion.core.WorkoutCodec
import app.runcompanion.core.WorkoutFormatException
import app.runcompanion.data.LibraryBackup
import app.runcompanion.service.ActiveSession
import app.runcompanion.service.WorkoutService

@Composable
fun LibraryScreen(vm: AppViewModel) {
    val context = LocalContext.current
    val workouts by vm.library.collectAsState(initial = emptyList())
    val settings by vm.settings.state.collectAsState()
    val active by ActiveSession.state.collectAsState()
    var batteryOk by remember { mutableStateOf(true) }
    var menuOpen by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Workout?>(null) }
    val backup by vm.backup.state.collectAsState()

    val restorer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.restoreFrom(uri) { importError = it }
    }

    LifecycleResumeEffect(Unit) {
        batteryOk = vm.isIgnoringBatteryOptimisations()
        onPauseOrDispose { }
    }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        vm.launch {
            try {
                val text = context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() }
                val list = WorkoutCodec.parseLibrary(text)
                vm.repo.addAll(list)
                vm.toast("Imported ${list.size} workout${if (list.size == 1) "" else "s"}")
            } catch (e: WorkoutFormatException) {
                importError = e.message
            } catch (e: Exception) {
                importError = "Couldn't read that file: ${e.message}"
            }
        }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        vm.launch {
            val json = vm.repo.exportLibraryJson()
            context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(json.toByteArray()) }
            vm.toast("Library exported")
        }
    }

    ScreenScaffold("Workouts", onBack = null, actions = {
        TextButton(onClick = { vm.go(Screen.History) }) { Text("History", fontSize = 16.sp) }
        Box {
            TextButton(onClick = { menuOpen = true }) { Text("⋯", fontSize = 24.sp) }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(text = { Text("Import workouts…") }, onClick = {
                    menuOpen = false; importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                })
                DropdownMenuItem(text = { Text("Export library…") }, onClick = {
                    menuOpen = false; exporter.launch("run-companion-workouts.json")
                })
                DropdownMenuItem(text = { Text("Test cues") }, onClick = { menuOpen = false; vm.go(Screen.TestCues) })
                DropdownMenuItem(text = { Text("Settings") }, onClick = { menuOpen = false; vm.go(Screen.Settings) })
            }
        }
    }) {
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            active?.let { a ->
                item {
                    Notice("Workout in progress: ${a.workoutName}", color = C.Run, action = "Open") { vm.go(Screen.Active) }
                }
            }
            if (!batteryOk) item {
                Notice(
                    "One UI may stop the app mid-run. Allow it to run in the background (and add it to Never sleeping apps).",
                    action = "Fix",
                ) {
                    context.startActivity(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
                    )
                }
            }
            backup.error?.let { err ->
                item {
                    Notice("Library backup failed: $err", color = C.Danger, action = "Settings") { vm.go(Screen.Settings) }
                }
            }
            if (settings.testSpeed > 1) item {
                Notice("Test mode is on: workouts play at ${settings.testSpeed}× speed.", color = C.Test, action = "Settings") {
                    vm.go(Screen.Settings)
                }
            }
            // Free run (28 Nov): no workout, just record until Stop.
            item {
                Panel {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Free run", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = C.Text)
                            Text("No workout: just run, and press Stop when you're done", fontSize = 15.sp, color = C.Dim)
                        }
                    }
                    BigButton("Start", { vm.go(Screen.Preview(WorkoutService.FREE_RUN_ID)) }, Modifier.fillMaxWidth().padding(top = 4.dp),
                        color = C.Easy)
                }
            }
            items(workouts, key = { it.id }) { w ->
                WorkoutRow(
                    w,
                    onStart = { vm.go(Screen.Preview(w.id)) },
                    onEdit = { vm.go(Screen.Editor(w.id)) },
                    onDuplicate = { vm.launch { vm.repo.duplicate(w.id) } },
                    onUp = { vm.launch { vm.repo.move(w.id, -1) } },
                    onDown = { vm.launch { vm.repo.move(w.id, +1) } },
                    onDelete = { deleting = w },
                )
            }
            item {
                BigButton("+ New workout", { vm.go(Screen.Editor(null)) }, Modifier.fillMaxWidth(), color = C.PanelHi, textColor = C.Text)
            }
        }
    }

    if (vm.firstRun) {
        AlertDialog(
            onDismissRequest = { vm.startWithStarterWorkouts() },
            confirmButton = {
                TextButton(onClick = { restorer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) {
                    Text("Restore from backup…")
                }
            },
            dismissButton = { TextButton(onClick = { vm.startWithStarterWorkouts() }) { Text("Starter workouts") } },
            title = { Text("Welcome to Run Companion") },
            text = {
                Text(
                    "Restore your workouts from a backup file (${LibraryBackup.FILE_NAME}, for example in Google Drive), " +
                        "or start with the six starter workouts?"
                )
            },
        )
    }

    importError?.let { msg ->
        AlertDialog(
            onDismissRequest = { importError = null },
            confirmButton = { TextButton(onClick = { importError = null }) { Text("OK") } },
            title = { Text("Import failed") },
            text = { Text(msg) },
        )
    }
    deleting?.let { w ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            confirmButton = {
                TextButton(onClick = { vm.launch { vm.repo.delete(w.id) }; deleting = null }) { Text("Delete", color = C.Danger) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
            title = { Text("Delete \"${w.name}\"?") },
            text = { Text("Past runs of this workout stay in your history.") },
        )
    }
}

@Composable
private fun WorkoutRow(
    w: Workout,
    onStart: () -> Unit,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onUp: () -> Unit,
    onDown: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(w.name, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = C.Text)
                Text(Planner.totalLabel(w), fontSize = 18.sp, color = C.Run, fontWeight = FontWeight.Bold)
            }
            Box {
                TextButton(onClick = { menu = true }) { Text("⋯", fontSize = 24.sp, color = C.Dim) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Edit") }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text("Duplicate") }, onClick = { menu = false; onDuplicate() })
                    DropdownMenuItem(text = { Text("Move up") }, onClick = { menu = false; onUp() })
                    DropdownMenuItem(text = { Text("Move down") }, onClick = { menu = false; onDown() })
                    DropdownMenuItem(text = { Text("Delete", color = C.Danger) }, onClick = { menu = false; onDelete() })
                }
            }
        }
        Text(Planner.summary(w), fontSize = 15.sp, color = C.Dim)
        BigButton("Start", onStart, Modifier.fillMaxWidth().padding(top = 4.dp))
    }
}
