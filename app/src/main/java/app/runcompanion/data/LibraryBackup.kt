package app.runcompanion.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import app.runcompanion.core.WorkoutCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException

data class BackupState(
    /** The backup file the app writes to (a persisted document Uri), or null when backup is off. */
    val uri: String? = null,
    /** Human-readable name of the file and where it lives, e.g. "run-companion-workouts.json · Google Drive". */
    val label: String? = null,
    val lastSavedAt: Long? = null,
    /** Message from the last failed save, cleared by the next successful one. */
    val error: String? = null,
)

/**
 * Automatic library backup (spec section 4.1). After every change to the library the whole library is
 * written to one file, in the same format as the export. The file is chosen once with the system file
 * picker, so it can live in Google Drive, and the app keeps permission to write to it.
 */
class LibraryBackup private constructor(private val context: Context) {

    private val prefs = context.getSharedPreferences("backup", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<BackupState> = _state

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private var watching = false

    /** True once the first-launch choice (restore or starter workouts) has been made. */
    val setupDone: Boolean get() = prefs.getBoolean("setupDone", false)
    fun markSetupDone() = prefs.edit().putBoolean("setupDone", true).apply()

    /** Save the library after every change, about 1.5 s after the last edit. Safe to call more than once. */
    @OptIn(FlowPreview::class)
    fun watch(repo: Repository) {
        synchronized(this) { if (watching) return; watching = true }
        scope.launch {
            repo.libraryChanges()
                .distinctUntilChanged()
                .drop(1) // the first value is just the library as it is at start-up
                .debounce(1_500)
                .collect { saveNow(repo) }
        }
    }

    /** Write the library to the backup file now. Returns false if backup is off or the save failed. */
    suspend fun saveNow(repo: Repository): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val uri = _state.value.uri?.let(Uri::parse) ?: return@withLock false
            try {
                val bytes = repo.exportLibraryJson().toByteArray()
                write(uri, bytes)
                set(_state.value.copy(lastSavedAt = System.currentTimeMillis(), error = null))
                true
            } catch (e: SecurityException) {
                set(_state.value.copy(error = "The app no longer has permission to write the backup file. Choose it again in Settings."))
                false
            } catch (e: Exception) {
                set(_state.value.copy(error = e.message ?: e.javaClass.simpleName))
                false
            }
        }
    }

    /** Use [uri] (just chosen in the file picker) as the backup file from now on. */
    fun setTarget(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        context.contentResolver.takePersistableUriPermission(uri, flags)
        releaseOld(except = uri)
        set(BackupState(uri = uri.toString(), label = describe(uri)))
    }

    /** Turn backup off. The file itself is left where it is. */
    fun stop() {
        releaseOld(except = null)
        set(BackupState())
    }

    /**
     * Replace the whole library with the workouts in [uri], then keep saving to that file. The file is
     * checked before anything is deleted, so a bad file leaves the library untouched.
     * Returns the number of workouts restored. Throws WorkoutFormatException for an invalid file.
     */
    suspend fun restore(repo: Repository, uri: Uri): Int = withContext(Dispatchers.IO) {
        val text = context.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
            ?: throw FileNotFoundException("Couldn't open that file")
        val list = WorkoutCodec.parseLibrary(text)
        mutex.withLock { repo.replaceAllWorkouts(list) }
        try {
            setTarget(uri)
        } catch (e: SecurityException) {
            // The provider only gave read access: the restore worked, but we can't save back to this file.
            set(_state.value.copy(error = "Restored, but the app can't save back to that file. Choose a backup file in Settings."))
        }
        markSetupDone()
        list.size
    }

    private fun write(uri: Uri, bytes: ByteArray) {
        val resolver = context.contentResolver
        // "wt" (write + truncate) is the safe mode; a few providers only accept plain "w".
        val out = try {
            resolver.openOutputStream(uri, "wt")
        } catch (e: IllegalArgumentException) {
            resolver.openOutputStream(uri, "w")
        } catch (e: FileNotFoundException) {
            if (e.message?.contains("mode", ignoreCase = true) == true) resolver.openOutputStream(uri, "w") else throw e
        } ?: throw FileNotFoundException("The backup file couldn't be opened. Was it deleted or moved?")
        out.use { it.write(bytes) }
    }

    private fun describe(uri: Uri): String {
        val name = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: "Backup file"
        val where = when {
            uri.authority?.contains("com.google.android.apps.docs") == true -> "Google Drive"
            uri.authority == "com.android.externalstorage.documents" -> "Phone storage"
            uri.authority?.contains("downloads") == true -> "Downloads"
            else -> null
        }
        return if (where != null) "$name · $where" else name
    }

    private fun releaseOld(except: Uri?) {
        val old = _state.value.uri?.let(Uri::parse) ?: return
        if (old == except) return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                old, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
    }

    private fun set(s: BackupState) {
        prefs.edit().apply {
            putString("uri", s.uri)
            putString("label", s.label)
            if (s.lastSavedAt != null) putLong("lastSavedAt", s.lastSavedAt) else remove("lastSavedAt")
            putString("error", s.error)
        }.apply()
        _state.value = s
    }

    private fun load() = BackupState(
        uri = prefs.getString("uri", null),
        label = prefs.getString("label", null),
        lastSavedAt = if (prefs.contains("lastSavedAt")) prefs.getLong("lastSavedAt", 0) else null,
        error = prefs.getString("error", null),
    )

    companion object {
        const val FILE_NAME = "run-companion-workouts.json"

        @Volatile private var instance: LibraryBackup? = null
        fun get(context: Context): LibraryBackup = instance ?: synchronized(this) {
            instance ?: LibraryBackup(context.applicationContext).also { instance = it }
        }
    }
}
