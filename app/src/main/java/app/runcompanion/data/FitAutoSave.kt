package app.runcompanion.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val fileFmt = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US)

/** e.g. "2026-11-27_0612_6-1_x_7.fit". Used for every FIT file the app writes. */
fun fitFileName(run: RunEntity): String {
    val clean = run.workoutName.replace("×", "x").replace(Regex("[^A-Za-z0-9 ._-]"), "-").replace(' ', '_')
    return "${fileFmt.format(Date(run.startTime))}_${clean}${if (run.isTest) "_TEST" else ""}.fit"
}

data class FitSaveState(
    val enabled: Boolean = true,
    /** A folder chosen in the system picker, or null for the default Downloads › Run Companion. */
    val folderUri: String? = null,
    val folderLabel: String? = null,
    val lastSavedName: String? = null,
    val error: String? = null,
) {
    val whereLabel: String get() = folderLabel ?: DEFAULT_LABEL

    companion object {
        const val DEFAULT_LABEL = "Downloads › Run Companion"
    }
}

/**
 * Saves a FIT file for every finished run (test runs excepted), ready to upload to Strava or
 * Garmin Connect by hand. Automatic Strava upload needs a paid Strava subscription, so this is the
 * free route. Files go to Downloads › Run Companion unless another folder is chosen in Settings.
 */
class FitAutoSave private constructor(private val context: Context) {

    private val prefs = context.getSharedPreferences("fitsave", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<FitSaveState> = _state

    fun setEnabled(on: Boolean) = set(_state.value.copy(enabled = on, error = null))

    /** Use a folder picked with the system folder picker. */
    fun setFolder(tree: Uri) {
        context.contentResolver.takePersistableUriPermission(
            tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
        releaseOld()
        set(_state.value.copy(folderUri = tree.toString(), folderLabel = describe(tree), error = null))
    }

    /** Back to the default, Downloads › Run Companion. */
    fun useDownloads() {
        releaseOld()
        set(_state.value.copy(folderUri = null, folderLabel = null, error = null))
    }

    /** Called when a run is saved. Returns the file name, or null if nothing was written. */
    suspend fun onRunFinished(repo: Repository, runId: Long): String? = withContext(Dispatchers.IO) {
        if (!_state.value.enabled) return@withContext null
        val run = repo.runs.get(runId) ?: return@withContext null
        if (run.isTest) return@withContext null
        val bytes = repo.buildFit(runId) ?: return@withContext null
        val name = fitFileName(run)
        try {
            val folder = _state.value.folderUri?.let(Uri::parse)
            if (folder != null) writeToFolder(folder, name, bytes) else writeToDownloads(name, bytes)
            set(_state.value.copy(lastSavedName = name, error = null))
            name
        } catch (e: SecurityException) {
            set(_state.value.copy(error = "No permission to write to ${_state.value.whereLabel}. Choose the folder again in Settings."))
            null
        } catch (e: Exception) {
            set(_state.value.copy(error = "Couldn't save $name: ${e.message ?: e.javaClass.simpleName}"))
            null
        }
    }

    private fun writeToFolder(tree: Uri, name: String, bytes: ByteArray) {
        val resolver = context.contentResolver
        val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val doc = DocumentsContract.createDocument(resolver, parent, "application/octet-stream", name)
            ?: throw FileNotFoundException("The folder didn't accept a new file")
        resolver.openOutputStream(doc, "w")?.use { it.write(bytes) } ?: throw FileNotFoundException("Couldn't open the new file")
    }

    private fun writeToDownloads(name: String, bytes: ByteArray) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Run Companion")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw FileNotFoundException("Couldn't create the file in Downloads")
        resolver.openOutputStream(uri, "w")?.use { it.write(bytes) } ?: throw FileNotFoundException("Couldn't open the new file")
        resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
    }

    private fun describe(tree: Uri): String = runCatching {
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: "Chosen folder"

    private fun releaseOld() {
        val old = _state.value.folderUri?.let(Uri::parse) ?: return
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                old, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
    }

    private fun set(s: FitSaveState) {
        prefs.edit()
            .putBoolean("enabled", s.enabled)
            .putString("folderUri", s.folderUri)
            .putString("folderLabel", s.folderLabel)
            .putString("lastSavedName", s.lastSavedName)
            .putString("error", s.error)
            .apply()
        _state.value = s
    }

    private fun load() = FitSaveState(
        enabled = prefs.getBoolean("enabled", true),
        folderUri = prefs.getString("folderUri", null),
        folderLabel = prefs.getString("folderLabel", null),
        lastSavedName = prefs.getString("lastSavedName", null),
        error = prefs.getString("error", null),
    )

    companion object {
        @Volatile private var instance: FitAutoSave? = null
        fun get(context: Context): FitAutoSave = instance ?: synchronized(this) {
            instance ?: FitAutoSave(context.applicationContext).also { instance = it }
        }
    }
}
