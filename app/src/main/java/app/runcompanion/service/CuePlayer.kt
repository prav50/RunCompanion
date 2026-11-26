package app.runcompanion.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import app.runcompanion.data.AppSettings
import app.runcompanion.data.NoEarphones
import app.runcompanion.data.Voice
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/** Vibration patterns (spec section 6). Pulses are 300 ms or longer so they can be felt through a pouch. */
enum class Buzz(val label: String, val timings: LongArray, val amplitudes: IntArray) {
    START("Workout start: one long buzz", longArrayOf(0, 900), intArrayOf(0, 255)),
    RUN("Change to run: two strong buzzes", longArrayOf(0, 500, 250, 500), intArrayOf(0, 255, 0, 255)),
    EASE("Change to walk / recover: three short buzzes", longArrayOf(0, 300, 200, 300, 200, 300), intArrayOf(0, 200, 0, 200, 0, 200)),
    TICK("Countdown: light tick", longArrayOf(0, 120), intArrayOf(0, 140)),
    ALERT("Alert: one short buzz", longArrayOf(0, 300), intArrayOf(0, 220)),
    COMPLETE("Workout complete: two long buzzes", longArrayOf(0, 900, 300, 900), intArrayOf(0, 255, 0, 255)),
}

/**
 * Plays every cue: text-to-speech, countdown beeps and vibration.
 * Other audio (if any) is ducked while a cue plays and restored afterwards.
 */
class CuePlayer(context: Context, private val settings: () -> AppSettings) : TextToSpeech.OnInitListener {

    private val audio = context.getSystemService(AudioManager::class.java)
    private val vibrator: Vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator

    private val speechAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(speechAttributes)
        .setWillPauseWhenDucked(false)
        .build()

    private val tts = TextToSpeech(context.applicationContext, this)
    private var ready = false
    private var appliedVoice: Voice? = null
    private val pendingUntilReady = ArrayList<String>()
    private val inFlight = AtomicInteger(0)
    private var tone: ToneGenerator? = null
    private var nextId = 0

    override fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) return
        ready = true
        tts.setAudioAttributes(speechAttributes)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) = finished()
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = finished()
            override fun onError(utteranceId: String?, errorCode: Int) = finished()
            override fun onStop(utteranceId: String?, interrupted: Boolean) = finished()
        })
        applyVoice()
        pendingUntilReady.forEach { speak(it) }
        pendingUntilReady.clear()
    }

    private fun finished() {
        if (inFlight.decrementAndGet() <= 0) {
            inFlight.set(0)
            audio.abandonAudioFocusRequest(focusRequest)
        }
    }

    private fun applyVoice() {
        val v = settings().voice
        if (v == appliedVoice) return
        appliedVoice = v
        val locale = Locale.Builder().setLanguage(v.language).setRegion(v.country).build()
        tts.setLanguage(locale)
        // Prefer an offline voice for this accent, so cues work with no signal.
        tts.voices
            ?.filter { it.locale.language == locale.language && it.locale.country == locale.country && !it.isNetworkConnectionRequired }
            ?.maxByOrNull { it.quality }
            ?.let { tts.setVoice(it) }
    }

    /** True when earphones (Bluetooth, wired or USB) are connected. */
    fun earphonesConnected(): Boolean = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        it.type in setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_BROADCAST,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID,
        )
    }

    private fun audioAllowed(): Boolean = earphonesConnected() || settings().noEarphones == NoEarphones.SPEAKER

    /** Speak [text]. With [interrupt], anything still queued is dropped first (used at segment changes). */
    fun speak(text: String, interrupt: Boolean = false) {
        if (!ready) { pendingUntilReady += text; return }
        if (!audioAllowed()) return
        applyVoice()
        tts.setSpeechRate(settings().speechRate)
        audio.requestAudioFocus(focusRequest)
        if (interrupt && tts.isSpeaking) {
            tts.stop() // fires onStop for each queued utterance, which balances the counter
        }
        inFlight.incrementAndGet()
        val result = tts.speak(text, TextToSpeech.QUEUE_ADD, Bundle(), "cue${nextId++}")
        if (result != TextToSpeech.SUCCESS) finished()
    }

    /** Countdown beep: short for 3 and 2, longer and higher for 1. */
    fun beep(n: Int) {
        if (!audioAllowed()) return
        val t = tone ?: runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 90) }.getOrNull()?.also { tone = it } ?: return
        if (n <= 1) t.startTone(ToneGenerator.TONE_PROP_BEEP2, 350) else t.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
    }

    fun buzz(b: Buzz) {
        if (!settings().vibration) return
        val amps = if (vibrator.hasAmplitudeControl()) b.amplitudes
        else IntArray(b.amplitudes.size) { if (b.amplitudes[it] == 0) 0 else VibrationEffect.DEFAULT_AMPLITUDE }
        // Alarm usage so the buzz is delivered with the screen off and in Do Not Disturb.
        vibrator.vibrate(
            VibrationEffect.createWaveform(b.timings, amps, -1),
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
        )
    }

    val isSpeaking: Boolean get() = ready && (tts.isSpeaking || inFlight.get() > 0)

    fun shutdown() {
        tts.stop()
        tts.shutdown()
        tone?.release()
        audio.abandonAudioFocusRequest(focusRequest)
    }
}
