package app.runcompanion.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.runcompanion.core.Workout
import app.runcompanion.core.WorkoutFormatException
import app.runcompanion.data.LibraryBackup
import app.runcompanion.data.FitAutoSave
import app.runcompanion.data.Repository
import app.runcompanion.data.SettingsStore
import app.runcompanion.service.ActiveSession
import app.runcompanion.service.RecoveryStore
import app.runcompanion.service.WorkoutService
import app.runcompanion.sync.StravaStore
import app.runcompanion.sync.StravaSync
import kotlinx.coroutines.launch

sealed interface Screen {
    data object Library : Screen
    data class Editor(val workoutId: Long?) : Screen
    data class Preview(val workoutId: Long) : Screen
    data object Active : Screen
    data class Summary(val runId: Long) : Screen
    data object History : Screen
    data object Settings : Screen
    data object TestCues : Screen
    data object HrStrap : Screen
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    val repo = Repository.get(app)
    val settings = SettingsStore.get(app)
    val library = repo.library
    val backup = LibraryBackup.get(app)
    val strava = StravaStore.get(app)
    val fitSave = FitAutoSave.get(app)

    /** Fresh install: ask whether to restore the library from a backup file or start with the starter workouts. */
    var firstRun by mutableStateOf(false)

    val stack = mutableStateListOf<Screen>(Screen.Library)
    val screen: Screen get() = stack.last()

    init {
        backup.watch(repo)
        viewModelScope.launch {
            when {
                repo.workoutCount() > 0 -> backup.markSetupDone() // existing install, or already set up
                !backup.setupDone -> firstRun = true
            }
        }
    }

    fun startWithStarterWorkouts() = launch {
        firstRun = false
        repo.seedIfEmpty()
        backup.markSetupDone()
    }

    /** Replace the library with the workouts in a backup file, then keep backing up to that file. */
    fun restoreFrom(uri: Uri, onError: (String) -> Unit) = launch {
        try {
            val n = backup.restore(repo, uri)
            firstRun = false
            toast("Restored $n workout${if (n == 1) "" else "s"}")
        } catch (e: WorkoutFormatException) {
            onError(e.message ?: "That file isn't a workout library.")
        } catch (e: Exception) {
            onError("Couldn't read that file: ${e.message}")
        }
    }

    fun go(s: Screen) { stack.add(s) }
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    fun replaceTop(s: Screen) { stack[stack.lastIndex] = s }
    fun home() { stack.clear(); stack.add(Screen.Library) }

    fun toast(msg: String) = Toast.makeText(getApplication(), msg, Toast.LENGTH_LONG).show()

    fun launch(block: suspend () -> Unit) = viewModelScope.launch { block() }

    suspend fun workout(id: Long): Workout? = repo.getWorkout(id)

    fun isIgnoringBatteryOptimisations(): Boolean {
        val app = getApplication<Application>()
        return app.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(app.packageName)
    }
}

class MainActivity : ComponentActivity() {

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleStravaRedirect(intent)
        // Notifications show the workout on the lock screen; physical activity backs the workout service;
        // location is for GPS during runs (Phase 6). Android only asks for ones not yet decided.
        permissions.launch(
            arrayOf(
                Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.ACTIVITY_RECOGNITION,
                Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION,
            )
        )
        resumeInterruptedWorkout(this)
        setContent { RunCompanionTheme { App() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleStravaRedirect(intent)
    }

    /** The Strava sign-in page sends us back to runcompanion://localhost/strava?code=… */
    private fun handleStravaRedirect(intent: Intent?) {
        if (intent == null) return
        val uri = intent.data ?: return
        if (uri.scheme != "runcompanion" || uri.path != "/strava") return
        intent.data = null // don't handle it again
        val app = applicationContext
        lifecycleScope.launch {
            val message = StravaSync.completeConnect(app, uri)
            Toast.makeText(app, message, Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        resumeInterruptedWorkout(this)
    }

    private fun resumeInterruptedWorkout(context: Context) {
        // If Android killed the app mid-run and couldn't restart it, carry on now that we're open.
        if (ActiveSession.state.value == null && RecoveryStore(context).exists()) WorkoutService.recover(context)
    }
}

@Composable
fun App(vm: AppViewModel = viewModel()) {
    val active by ActiveSession.state.collectAsState()
    val finishedRun by ActiveSession.finishedRunId.collectAsState()
    val running = active != null

    // When a workout starts (or is recovered), show it.
    LaunchedEffect(running) {
        if (running && vm.screen != Screen.Active) vm.go(Screen.Active)
    }
    // When it finishes, swap the active screen for the run summary.
    LaunchedEffect(finishedRun) {
        val id = finishedRun ?: return@LaunchedEffect
        ActiveSession.finishedRunId.value = null
        vm.stack.removeAll { it == Screen.Active || it is Screen.Preview }
        vm.go(Screen.Summary(id))
    }

    BackHandler(enabled = vm.stack.size > 1) { vm.back() }

    when (val s = vm.screen) {
        Screen.Library -> LibraryScreen(vm)
        is Screen.Editor -> EditorScreen(vm, s.workoutId)
        is Screen.Preview -> PreviewScreen(vm, s.workoutId)
        Screen.Active -> ActiveScreen(vm)
        is Screen.Summary -> SummaryScreen(vm, s.runId)
        Screen.History -> HistoryScreen(vm)
        Screen.Settings -> SettingsScreen(vm)
        Screen.TestCues -> TestCuesScreen(vm)
        Screen.HrStrap -> HrStrapScreen(vm)
    }
}
