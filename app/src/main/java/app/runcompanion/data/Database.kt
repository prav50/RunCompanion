package app.runcompanion.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/*
 * Local database (spec section 9, decision 6). Heart-rate, GPS and sync fields exist from day one
 * and stay empty until Phases 2, 5 and 6 fill them, so no restructuring is needed later.
 */

@Entity(tableName = "workouts")
data class WorkoutEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val notes: String,
    /** The steps, in the same JSON shape as the import/export file. */
    val stepsJson: String,
    val position: Int,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(tableName = "runs")
data class RunEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val workoutId: Long?,
    val workoutName: String,
    /** A copy of the workout as it was run, so later edits don't change history. */
    val workoutStepsJson: String,
    val startTime: Long,
    val endTime: Long? = null,
    /** Wall-clock span including pauses. */
    val elapsedMs: Long = 0,
    /** Active (moving) time, excluding pauses. */
    val timerMs: Long = 0,
    val completed: Boolean = false,
    val finished: Boolean = false,
    val isTest: Boolean = false,
    val testSpeed: Int = 1,
    // Phase 2
    val avgHr: Int? = null,
    val maxHr: Int? = null,
    // Phase 6
    val distanceM: Double? = null,
    // Phase 5: sync status per service
    val stravaStatus: String? = null,
    val stravaActivityId: Long? = null,
    /** Strava's id for an upload still being processed, so a retry checks on it instead of sending again. */
    val stravaUploadId: Long? = null,
    /** Last error or note from syncing, shown on the run summary. */
    val stravaError: String? = null,
)

@Entity(tableName = "laps", indices = [Index("runId")])
data class LapEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val runId: Long,
    val lapIndex: Int,
    val segmentIndex: Int,
    val segmentType: String,
    val segmentName: String,
    val repeatNumber: Int?,
    val repeatCount: Int?,
    val startTime: Long,
    val endTime: Long,
    val activeMs: Long,
    val plannedMs: Long,
    val skipped: Boolean,
    // Phase 2
    val avgHr: Int? = null,
    val maxHr: Int? = null,
    // Phase 6
    val distanceM: Double? = null,
    val avgPaceSecPerKm: Double? = null,
)

@Entity(tableName = "samples", indices = [Index("runId")])
data class SampleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val runId: Long,
    val time: Long,
    val heartRate: Int? = null,   // Phase 2
    val latitude: Double? = null, // Phase 6
    val longitude: Double? = null,
    val speedMps: Double? = null,
    /** Distance covered since the start of the run, in metres (Phase 6). */
    val distanceM: Double? = null,
)

@Dao
interface WorkoutDao {
    @Query("SELECT * FROM workouts ORDER BY position, id")
    fun observeAll(): Flow<List<WorkoutEntity>>

    @Query("SELECT * FROM workouts ORDER BY position, id")
    suspend fun all(): List<WorkoutEntity>

    @Query("SELECT * FROM workouts WHERE id = :id")
    suspend fun get(id: Long): WorkoutEntity?

    @Query("SELECT COUNT(*) FROM workouts")
    suspend fun count(): Int

    @Query("SELECT COALESCE(MAX(position), -1) FROM workouts")
    suspend fun maxPosition(): Int

    @Insert
    suspend fun insert(w: WorkoutEntity): Long

    @Update
    suspend fun update(w: WorkoutEntity)

    @Update
    suspend fun updateAll(w: List<WorkoutEntity>)

    @Query("DELETE FROM workouts WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM workouts")
    suspend fun deleteAll()
}

@Dao
abstract class RunDao {
    @Query("SELECT * FROM runs WHERE finished = 1 ORDER BY startTime DESC")
    abstract fun observeHistory(): Flow<List<RunEntity>>

    @Query("SELECT * FROM runs WHERE id = :id")
    abstract fun observe(id: Long): Flow<RunEntity?>

    @Query("SELECT * FROM runs WHERE id = :id")
    abstract suspend fun get(id: Long): RunEntity?

    @Query("SELECT * FROM laps WHERE runId = :runId ORDER BY lapIndex")
    abstract fun observeLaps(runId: Long): Flow<List<LapEntity>>

    @Query("SELECT * FROM laps WHERE runId = :runId ORDER BY lapIndex")
    abstract suspend fun laps(runId: Long): List<LapEntity>

    @Query("SELECT * FROM samples WHERE runId = :runId ORDER BY time")
    abstract suspend fun samples(runId: Long): List<SampleEntity>

    @Insert
    abstract suspend fun insertRun(r: RunEntity): Long

    @Query("UPDATE runs SET stravaStatus = :status, stravaError = :error WHERE id = :runId")
    abstract suspend fun setStravaStatus(runId: Long, status: String?, error: String?)

    @Query("UPDATE runs SET stravaUploadId = :uploadId WHERE id = :runId")
    abstract suspend fun setStravaUploadId(runId: Long, uploadId: Long?)

    @Query("UPDATE runs SET stravaStatus = 'uploaded', stravaActivityId = :activityId, stravaUploadId = NULL, stravaError = :note WHERE id = :runId")
    abstract suspend fun setStravaUploaded(runId: Long, activityId: Long?, note: String?)

    @Update
    abstract suspend fun updateRun(r: RunEntity)

    @Insert
    abstract suspend fun insertLap(l: LapEntity): Long

    @Update
    abstract suspend fun updateLaps(l: List<LapEntity>)

    @Insert
    abstract suspend fun insertSamples(s: List<SampleEntity>)

    @Query("DELETE FROM samples WHERE runId = :runId")
    abstract suspend fun deleteSamples(runId: Long)

    @Query("DELETE FROM laps WHERE runId = :runId")
    abstract suspend fun deleteLaps(runId: Long)

    @Query("DELETE FROM runs WHERE id = :runId")
    abstract suspend fun deleteRunRow(runId: Long)

    @Transaction
    open suspend fun deleteRun(runId: Long) {
        deleteSamples(runId)
        deleteLaps(runId)
        deleteRunRow(runId)
    }
}

@Database(
    entities = [WorkoutEntity::class, RunEntity::class, LapEntity::class, SampleEntity::class],
    version = 3,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun workouts(): WorkoutDao
    abstract fun runs(): RunDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        /** Phase 5: two new sync columns on runs. Existing runs and workouts are kept. */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE runs ADD COLUMN stravaUploadId INTEGER")
                db.execSQL("ALTER TABLE runs ADD COLUMN stravaError TEXT")
            }
        }

        /** Phase 6: distance on each sample. Existing runs are kept. */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE samples ADD COLUMN distanceM REAL")
            }
        }

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "runcompanion.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build().also { instance = it }
        }
    }
}
