package app.runcompanion.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.runcompanion.data.Repository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Sync status values stored on each run (RunEntity.stravaStatus). Null means "never queued". */
object StravaStatus {
    const val WAITING = "waiting"
    const val UPLOADING = "uploading"
    const val UPLOADED = "uploaded"
    const val FAILED = "failed"
}

data class StravaAccount(
    val accessToken: String,
    val refreshToken: String,
    /** When the access token expires, in epoch seconds. */
    val expiresAt: Long,
    val athleteName: String,
    val athleteId: Long,
    val scope: String,
    val connectedAt: Long = System.currentTimeMillis(),
)

/** The connected Strava account, kept in the app's private storage. */
class StravaStore private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("strava", Context.MODE_PRIVATE)
    private val _account = MutableStateFlow(load())
    val account: StateFlow<StravaAccount?> = _account

    fun save(a: StravaAccount) {
        prefs.edit()
            .putString("accessToken", a.accessToken)
            .putString("refreshToken", a.refreshToken)
            .putLong("expiresAt", a.expiresAt)
            .putString("athleteName", a.athleteName)
            .putLong("athleteId", a.athleteId)
            .putString("scope", a.scope)
            .putLong("connectedAt", a.connectedAt)
            .apply()
        _account.value = a
    }

    fun clear() {
        prefs.edit().clear().apply()
        _account.value = null
    }

    /** Random value sent with the sign-in request and checked on the way back. */
    var pendingState: String?
        get() = prefs.getString("pendingState", null)
        set(v) { prefs.edit().putString("pendingState", v).apply() }

    private fun load(): StravaAccount? {
        val access = prefs.getString("accessToken", null) ?: return null
        return StravaAccount(
            accessToken = access,
            refreshToken = prefs.getString("refreshToken", "") ?: "",
            expiresAt = prefs.getLong("expiresAt", 0),
            athleteName = prefs.getString("athleteName", "Strava athlete") ?: "Strava athlete",
            athleteId = prefs.getLong("athleteId", 0),
            scope = prefs.getString("scope", "") ?: "",
            connectedAt = prefs.getLong("connectedAt", 0),
        )
    }

    companion object {
        @Volatile private var instance: StravaStore? = null
        fun get(context: Context): StravaStore = instance ?: synchronized(this) {
            instance ?: StravaStore(context.applicationContext).also { instance = it }
        }
    }
}

/** Phase 5: connecting the Strava account and queueing uploads. The upload itself is StravaUploadWorker. */
object StravaSync {
    private val tokenLock = Mutex()

    // ---- connecting ----

    /** Start sign-in: returns the page to open. */
    fun beginConnect(context: Context): android.net.Uri {
        val state = UUID.randomUUID().toString()
        StravaStore.get(context).pendingState = state
        return StravaApi.authorizeUri(state)
    }

    /**
     * Finish sign-in from the runcompanion://localhost/strava?code=…&scope=…&state=… redirect.
     * Returns a message to show.
     */
    suspend fun completeConnect(context: Context, uri: android.net.Uri): String = withContext(Dispatchers.IO) {
        val store = StravaStore.get(context)
        val error = uri.getQueryParameter("error")
        val code = uri.getQueryParameter("code")
        val scope = uri.getQueryParameter("scope").orEmpty()
        val state = uri.getQueryParameter("state")
        when {
            error != null -> return@withContext if (error == "access_denied") "Strava connection cancelled" else "Strava said: $error"
            code == null -> return@withContext "Strava didn't send a sign-in code"
            state == null || state != store.pendingState -> return@withContext "That Strava sign-in didn't come from this app. Try Connect again."
            !scope.split(',').contains("activity:write") ->
                return@withContext "Please tick \"Upload your activities\" on the Strava page, then try Connect again."
        }
        try {
            val account = StravaApi.exchangeCode(code!!).copy(scope = scope)
            store.save(account)
            store.pendingState = null
            "Connected to Strava as ${account.athleteName}"
        } catch (e: StravaHttpException) {
            "Strava sign-in failed (${e.code}). Check the API keys in local.properties."
        } catch (e: IOException) {
            "Couldn't reach Strava: ${e.message}"
        }
    }

    suspend fun disconnect(context: Context) = withContext(Dispatchers.IO) {
        val store = StravaStore.get(context)
        store.account.value?.let { runCatching { StravaApi.deauthorize(it.accessToken) } }
        store.clear()
    }

    /** A valid access token, refreshed if it expires within the hour. Null if not connected. */
    suspend fun freshToken(context: Context): String? = tokenLock.withLock {
        val store = StravaStore.get(context)
        val a = store.account.value ?: return@withLock null
        if (a.expiresAt - System.currentTimeMillis() / 1000 > 3600) return@withLock a.accessToken
        val fresh = withContext(Dispatchers.IO) { StravaApi.refresh(a) }
        store.save(fresh.copy(scope = a.scope, connectedAt = a.connectedAt))
        fresh.accessToken
    }

    // ---- uploading ----

    /** Called when a run is saved: queue it for upload if Strava is connected and it isn't a test run. */
    suspend fun onRunFinished(context: Context, runId: Long) {
        if (StravaStore.get(context).account.value == null) return
        val repo = Repository.get(context)
        val run = repo.runs.get(runId) ?: return
        if (run.isTest || !run.finished) return
        repo.setStravaStatus(runId, StravaStatus.WAITING, null)
        enqueue(context, runId, replace = false)
    }

    /** Upload button / Try again on the run summary. */
    suspend fun uploadNow(context: Context, runId: Long) {
        val repo = Repository.get(context)
        val run = repo.runs.get(runId) ?: return
        if (run.isTest) return
        repo.setStravaStatus(runId, StravaStatus.WAITING, null)
        enqueue(context, runId, replace = true)
    }

    fun cancel(context: Context, runId: Long) {
        WorkManager.getInstance(context).cancelUniqueWork(workName(runId))
    }

    private fun enqueue(context: Context, runId: Long, replace: Boolean) {
        val request = OneTimeWorkRequestBuilder<StravaUploadWorker>()
            .setInputData(workDataOf(StravaUploadWorker.KEY_RUN_ID to runId))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            workName(runId),
            if (replace) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request,
        )
    }

    private fun workName(runId: Long) = "strava-upload-$runId"
}
