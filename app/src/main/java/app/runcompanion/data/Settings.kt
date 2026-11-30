package app.runcompanion.data

import android.content.Context
import android.content.SharedPreferences
import app.runcompanion.core.CueSettings
import app.runcompanion.core.HrZones
import app.runcompanion.core.KmItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class Voice(val label: String, val language: String, val country: String) {
    AUSTRALIAN("Australian English", "en", "AU"),
    BRITISH("British English", "en", "GB"),
}

/** What to do when no earphones are connected. */
enum class NoEarphones(val label: String) {
    SPEAKER("Use the phone speaker"),
    VIBRATE_ONLY("Vibration only"),
}

data class AppSettings(
    val voice: Voice = Voice.AUSTRALIAN,
    val speechRate: Float = 1.0f,
    val startCountdown: Boolean = true,
    val countdownBeforeChange: Boolean = true,
    val halfway: Boolean = false,
    val periodicStatus: Boolean = false,
    val periodicMinutes: Int = 5,
    val noEarphones: NoEarphones = NoEarphones.SPEAKER,
    // The three cue switches (28 Nov): each on or off on its own, in Settings and on Preview.
    val voiceOn: Boolean = true,
    val beepsOn: Boolean = true,
    val vibration: Boolean = true,
    /** Developer setting: 1 = normal, 10 or 30 = test mode. */
    val testSpeed: Int = 1,
    // Phase 2: heart-rate strap and zones
    val hrAddress: String? = null,
    val hrName: String? = null,
    /** 0 = not set. */
    val maxHr: Int = 0,
    val useCustomZones: Boolean = false,
    /** Lowest bpm of zones 1–5, e.g. "120,135,150,165,178" (copied from the Fenix 6). */
    val customZones: String = "",
    val zoneAlerts: Boolean = true,
    // Phase 6: GPS
    val gps: Boolean = true,
    val paceAlerts: Boolean = true,
    /** Spoken readout at each kilometre (off by default). */
    val kmReadout: Boolean = false,
    /** What the readout says, in order, e.g. "distance,hr,segment". */
    val kmItems: String = KmItem.format(KmItem.DEFAULT),
) {
    /** True if no cue at all would reach you during a run. */
    val allCuesOff: Boolean get() = !voiceOn && !beepsOn && !vibration

    fun kmItemList(): List<KmItem> = KmItem.parse(kmItems)

    /** The zones in use, or null if neither max HR nor custom zones are set. */
    fun hrZones(): HrZones? = when {
        useCustomZones -> HrZones.parse(customZones)
        maxHr in 100..230 -> HrZones.fromMax(maxHr)
        else -> null
    }

    fun cueSettings() = CueSettings(
        countdownBeforeChange = countdownBeforeChange,
        countdownSeconds = 5,
        halfway = halfway,
        periodicStatus = periodicStatus,
        periodicMs = periodicMinutes * 60_000L,
    )
}

class SettingsStore private constructor(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(load())
    val state: StateFlow<AppSettings> = _state

    val current: AppSettings get() = _state.value

    fun update(f: (AppSettings) -> AppSettings) {
        val s = f(_state.value)
        prefs.edit()
            .putString("voice", s.voice.name)
            .putFloat("speechRate", s.speechRate)
            .putBoolean("startCountdown", s.startCountdown)
            .putBoolean("countdownBeforeChange", s.countdownBeforeChange)
            .putBoolean("halfway", s.halfway)
            .putBoolean("periodicStatus", s.periodicStatus)
            .putInt("periodicMinutes", s.periodicMinutes)
            .putString("noEarphones", s.noEarphones.name)
            .putBoolean("voiceOn", s.voiceOn)
            .putBoolean("beepsOn", s.beepsOn)
            .putBoolean("vibration", s.vibration)
            .putInt("testSpeed", s.testSpeed)
            .putString("hrAddress", s.hrAddress)
            .putString("hrName", s.hrName)
            .putInt("maxHr", s.maxHr)
            .putBoolean("useCustomZones", s.useCustomZones)
            .putString("customZones", s.customZones)
            .putBoolean("zoneAlerts", s.zoneAlerts)
            .putBoolean("gps", s.gps)
            .putBoolean("paceAlerts", s.paceAlerts)
            .putBoolean("kmReadout", s.kmReadout)
            .putString("kmItems", s.kmItems)
            .apply()
        _state.value = s
    }

    private fun load(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            voice = runCatching { Voice.valueOf(prefs.getString("voice", d.voice.name)!!) }.getOrDefault(d.voice),
            speechRate = prefs.getFloat("speechRate", d.speechRate),
            startCountdown = prefs.getBoolean("startCountdown", d.startCountdown),
            countdownBeforeChange = prefs.getBoolean("countdownBeforeChange", d.countdownBeforeChange),
            halfway = prefs.getBoolean("halfway", d.halfway),
            periodicStatus = prefs.getBoolean("periodicStatus", d.periodicStatus),
            periodicMinutes = prefs.getInt("periodicMinutes", d.periodicMinutes),
            noEarphones = runCatching { NoEarphones.valueOf(prefs.getString("noEarphones", d.noEarphones.name)!!) }.getOrDefault(d.noEarphones),
            voiceOn = prefs.getBoolean("voiceOn", d.voiceOn),
            beepsOn = prefs.getBoolean("beepsOn", d.beepsOn),
            vibration = prefs.getBoolean("vibration", d.vibration),
            testSpeed = prefs.getInt("testSpeed", d.testSpeed),
            hrAddress = prefs.getString("hrAddress", null),
            hrName = prefs.getString("hrName", null),
            maxHr = prefs.getInt("maxHr", d.maxHr),
            useCustomZones = prefs.getBoolean("useCustomZones", d.useCustomZones),
            customZones = prefs.getString("customZones", d.customZones) ?: "",
            zoneAlerts = prefs.getBoolean("zoneAlerts", d.zoneAlerts),
            gps = prefs.getBoolean("gps", d.gps),
            paceAlerts = prefs.getBoolean("paceAlerts", d.paceAlerts),
            kmReadout = prefs.getBoolean("kmReadout", d.kmReadout),
            kmItems = prefs.getString("kmItems", d.kmItems) ?: d.kmItems,
        )
    }

    companion object {
        @Volatile private var instance: SettingsStore? = null
        fun get(context: Context): SettingsStore = instance ?: synchronized(this) {
            instance ?: SettingsStore(context.applicationContext).also { instance = it }
        }
    }
}
