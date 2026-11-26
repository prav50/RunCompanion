package app.runcompanion.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import app.runcompanion.core.Planner
import app.runcompanion.core.Workout
import app.runcompanion.core.WorkoutCodec
import app.runcompanion.data.Repository
import app.runcompanion.data.RunEntity
import kotlinx.coroutines.delay
import java.io.IOException

/**
 * Uploads one run to Strava as a FIT file (spec Phase 5). WorkManager runs it only when there's a
 * connection, keeps it across reboots, and retries with back-off, so a run recorded offline goes up
 * once the phone is back on Wi-Fi or mobile data.
 */
class StravaUploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    companion object {
        const val KEY_RUN_ID = "runId"
        private const val MAX_ATTEMPTS = 10
    }

    private val repo = Repository.get(applicationContext)

    override suspend fun doWork(): Result {
        val runId = inputData.getLong(KEY_RUN_ID, -1)
        val run = repo.runs.get(runId) ?: return Result.success() // deleted meanwhile
        if (run.isTest || run.stravaStatus == StravaStatus.UPLOADED) return Result.success()

        return try {
            val token = StravaSync.freshToken(applicationContext)
                ?: return fail(runId, "Strava isn't connected. Connect it in Settings, then try again.")
            repo.setStravaStatus(runId, StravaStatus.UPLOADING, null)

            val previousUploadId = run.stravaUploadId
            var upload: StravaUpload = if (previousUploadId != null) {
                StravaApi.uploadStatus(token, previousUploadId) // sent on an earlier try: just check on it
            } else {
                val fit = repo.buildFit(runId) ?: return fail(runId, "Nothing was recorded for this run.")
                StravaApi.upload(token, fit, activityName(run), description(run), externalId(run)).also {
                    repo.setStravaUploadId(runId, it.id)
                }
            }

            // Strava processes the file in the background; it usually takes a few seconds.
            var polls = 0
            while (upload.activityId == null && upload.error == null && polls < 20) {
                delay(3_000)
                upload = StravaApi.uploadStatus(token, upload.id)
                polls++
            }

            val activityId = upload.activityId
            val error = upload.error
            when {
                activityId != null -> {
                    repo.setStravaUploaded(runId, activityId, null)
                    Result.success()
                }
                error != null && error.contains("duplicate", ignoreCase = true) -> {
                    // Already on Strava (e.g. uploaded by hand earlier): link to that activity instead.
                    val existing = Regex("""activit(?:y|ies)/?\s*(\d+)""").find(error)?.groupValues?.get(1)?.toLongOrNull()
                    if (existing != null) repo.setStravaUploaded(runId, existing, "Already on Strava")
                    else repo.setStravaUploaded(runId, null, "Already on Strava")
                    Result.success()
                }
                error != null -> {
                    repo.setStravaUploadId(runId, null) // a retry must send the file again
                    fail(runId, "Strava couldn't read the file: $error")
                }
                else -> retryOrFail(runId, "Strava is still processing the upload")
            }
        } catch (e: StravaHttpException) {
            when {
                e.code == 401 -> fail(runId, "Strava sign-in has expired. Disconnect and connect again in Settings.")
                e.code == 429 || e.code >= 500 -> retryOrFail(runId, "Strava is busy (${e.code})")
                else -> fail(runId, "Strava refused the upload (${e.code})")
            }
        } catch (e: IOException) {
            retryOrFail(runId, "No connection to Strava")
        }
    }

    private suspend fun fail(runId: Long, message: String): Result {
        repo.setStravaStatus(runId, StravaStatus.FAILED, message)
        return Result.failure()
    }

    private suspend fun retryOrFail(runId: Long, message: String): Result {
        if (runAttemptCount + 1 >= MAX_ATTEMPTS) return fail(runId, "$message. Gave up after $MAX_ATTEMPTS tries.")
        repo.setStravaStatus(runId, StravaStatus.WAITING, "$message — will try again.")
        return Result.retry()
    }

    private fun activityName(run: RunEntity) = run.workoutName

    private fun description(run: RunEntity): String {
        val plan = runCatching {
            Planner.summary(Workout(name = run.workoutName, steps = WorkoutCodec.parseStepsJson(run.workoutStepsJson)))
        }.getOrNull()
        return listOfNotNull(
            plan,
            if (!run.completed) "Ended early." else null,
            "Recorded with Run Companion.",
        ).joinToString("\n")
    }

    private fun externalId(run: RunEntity) = "runcompanion-${run.id}-${run.startTime}"
}
