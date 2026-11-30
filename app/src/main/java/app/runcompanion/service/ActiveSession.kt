package app.runcompanion.service

import android.content.Context
import android.provider.Settings
import android.util.AtomicFile
import app.runcompanion.core.EngineSnapshot
import app.runcompanion.core.EngineStatus
import app.runcompanion.core.Json
import java.io.File

/** Live state of the running workout, shared in-process between the service and the screens. */
data class ActiveState(
    val runId: Long,
    val workoutName: String,
    val status: EngineStatus?,
    /** 3, 2, 1 while the optional start countdown runs; null otherwise. */
    val startCountdown: Int? = null,
    val testSpeed: Int = 1,
    // Phase 2: live heart rate. hrLink is null when no strap is set up.
    val hr: Int? = null,
    val hrZone: Int? = null,
    val hrLink: HrLink? = null,
    // Phase 6: GPS. gpsLink is null when GPS isn't used for this run.
    val gpsLink: GpsLink? = null,
    val distanceM: Double? = null,
    val paceSecPerKm: Int? = null,
)

object ActiveSession {
    val state = kotlinx.coroutines.flow.MutableStateFlow<ActiveState?>(null)
    /** Set when a run finishes, so the app can open its summary. */
    val finishedRunId = kotlinx.coroutines.flow.MutableStateFlow<Long?>(null)
}

/** What's saved to disk every few seconds so a killed workout can carry on where it was (spec 4.2). */
data class RecoveryData(
    val runId: Long,
    val workoutId: Long?,
    val workoutName: String,
    val stepsJson: String,
    val speed: Int,
    val startWall: Long,
    val startElapsed: Long,
    val bootCount: Int,
    val nextSampleActive: Long,
    val engine: EngineSnapshot,
    // Phase 6
    val gpsWanted: Boolean = false,
    val kmLast: Int = 0,
    val kmLastActiveMs: Long = 0,
)

class RecoveryStore(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "active_run.json"))
    private val resolver = context.contentResolver

    fun bootCount(): Int = Settings.Global.getInt(resolver, Settings.Global.BOOT_COUNT, -1)

    fun exists(): Boolean = file.baseFile.exists()

    fun save(d: RecoveryData) {
        val json = Json.write(
            linkedMapOf(
                "runId" to d.runId, "workoutId" to d.workoutId, "workoutName" to d.workoutName,
                "stepsJson" to d.stepsJson, "speed" to d.speed, "startWall" to d.startWall,
                "startElapsed" to d.startElapsed, "bootCount" to d.bootCount,
                "nextSampleActive" to d.nextSampleActive, "engine" to d.engine.toMap(),
                "gpsWanted" to d.gpsWanted, "kmLast" to d.kmLast, "kmLastActiveMs" to d.kmLastActiveMs,
            ),
            pretty = false,
        )
        val out = file.startWrite()
        try {
            out.write(json.toByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
        }
    }

    fun load(): RecoveryData? = try {
        val m = Json.parse(String(file.readFully())) as Map<*, *>
        fun l(k: String) = (m[k] as Number).toLong()
        RecoveryData(
            runId = l("runId"), workoutId = (m["workoutId"] as? Number)?.toLong(),
            workoutName = m["workoutName"] as String, stepsJson = m["stepsJson"] as String,
            speed = l("speed").toInt(), startWall = l("startWall"), startElapsed = l("startElapsed"),
            bootCount = l("bootCount").toInt(), nextSampleActive = l("nextSampleActive"),
            engine = EngineSnapshot.fromMap(m["engine"] as Map<*, *>),
            gpsWanted = m["gpsWanted"] == true,
            kmLast = (m["kmLast"] as? Number)?.toInt() ?: 0,
            kmLastActiveMs = (m["kmLastActiveMs"] as? Number)?.toLong() ?: 0,
        )
    } catch (e: Exception) {
        null
    }

    fun clear() = file.delete()
}
