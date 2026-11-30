package app.runcompanion.data

import android.content.Context
import androidx.room.withTransaction
import app.runcompanion.core.FitActivity
import app.runcompanion.core.FitEncoder
import app.runcompanion.core.FitLap
import app.runcompanion.core.FitRecord
import app.runcompanion.core.StarterWorkouts
import app.runcompanion.core.Workout
import app.runcompanion.core.WorkoutCodec
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.TimeZone

class Repository(context: Context) {

    private val db = AppDatabase.get(context)
    private val workouts = db.workouts()
    val runs = db.runs()

    // ---- workouts ----

    val library: Flow<List<Workout>> = workouts.observeAll().map { list -> list.mapNotNull { it.toWorkoutOrNull() } }

    suspend fun seedIfEmpty() {
        if (workouts.count() == 0) addAll(StarterWorkouts.load())
    }

    suspend fun getWorkout(id: Long): Workout? = workouts.get(id)?.toWorkoutOrNull()

    suspend fun allWorkouts(): List<Workout> = workouts.all().mapNotNull { it.toWorkoutOrNull() }

    suspend fun save(w: Workout): Long {
        val now = System.currentTimeMillis()
        return if (w.id == 0L) {
            workouts.insert(
                WorkoutEntity(
                    name = w.name, notes = w.notes, stepsJson = WorkoutCodec.stepsToJson(w.steps),
                    position = workouts.maxPosition() + 1, createdAt = now, updatedAt = now,
                )
            )
        } else {
            val existing = workouts.get(w.id) ?: return save(w.copy(id = 0))
            workouts.update(existing.copy(name = w.name, notes = w.notes, stepsJson = WorkoutCodec.stepsToJson(w.steps), updatedAt = now))
            w.id
        }
    }

    suspend fun addAll(list: List<Workout>) {
        for (w in list) save(w.copy(id = 0))
    }

    suspend fun duplicate(id: Long) {
        val w = getWorkout(id) ?: return
        save(w.copy(id = 0, name = "${w.name} (copy)"))
    }

    suspend fun delete(id: Long) = workouts.delete(id)

    suspend fun workoutCount(): Int = workouts.count()

    /** Emits whenever the library changes (add, edit, delete, reorder, import). Used by the automatic backup. */
    fun libraryChanges(): Flow<List<WorkoutEntity>> = workouts.observeAll()

    /** Restore: replace the whole library, in the file's order. */
    suspend fun replaceAllWorkouts(list: List<Workout>) {
        db.withTransaction {
            workouts.deleteAll()
            addAll(list)
        }
    }

    /** Move a workout up (-1) or down (+1) in the list. */
    suspend fun move(id: Long, delta: Int) {
        val list = workouts.all().toMutableList()
        val i = list.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j !in list.indices) return
        val item = list.removeAt(i)
        list.add(j, item)
        workouts.updateAll(list.mapIndexed { p, w -> w.copy(position = p) })
    }

    suspend fun exportLibraryJson(): String = WorkoutCodec.libraryToJson(allWorkouts())

    private fun WorkoutEntity.toWorkoutOrNull(): Workout? = try {
        Workout(id = id, name = name, notes = notes, steps = WorkoutCodec.parseStepsJson(stepsJson), createdAt = createdAt, updatedAt = updatedAt)
    } catch (e: Exception) {
        null
    }

    // ---- runs ----

    suspend fun setStravaStatus(runId: Long, status: String?, error: String?) = runs.setStravaStatus(runId, status, error)
    suspend fun setStravaUploadId(runId: Long, uploadId: Long?) = runs.setStravaUploadId(runId, uploadId)
    suspend fun setStravaUploaded(runId: Long, activityId: Long?, note: String?) = runs.setStravaUploaded(runId, activityId, note)

    suspend fun buildFit(runId: Long): ByteArray? {
        val run = runs.get(runId) ?: return null
        val laps = runs.laps(runId)
        val samples = runs.samples(runId)
        val end = run.endTime ?: laps.lastOrNull()?.endTime ?: return null
        return FitEncoder.encode(
            FitActivity(
                startMs = run.startTime,
                endMs = end,
                timerMs = run.timerMs,
                laps = laps.map { FitLap(it.startTime, it.endTime, it.activeMs, it.avgHr, it.maxHr, distanceM = it.distanceM) },
                records = samples.map { FitRecord(it.time, it.heartRate, it.latitude, it.longitude, it.distanceM, it.speedMps) },
                avgHr = run.avgHr,
                maxHr = run.maxHr,
                distanceM = run.distanceM,
                utcOffsetSec = TimeZone.getDefault().getOffset(run.startTime) / 1000,
            )
        )
    }

    companion object {
        @Volatile private var instance: Repository? = null
        fun get(context: Context): Repository = instance ?: synchronized(this) {
            instance ?: Repository(context.applicationContext).also { instance = it }
        }
    }
}
