package pl.unomaps

import android.app.Application
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.content.edit
import com.stadiamaps.ferrostar.core.SpokenInstructionObserver
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import uniffi.ferrostar.SpokenInstruction

private const val MUSIC_WAS = "musicWas"
private const val MUSIC_SET = "musicSet"
/** As much as a voice can be raised before it is mostly distortion. */
private const val MOST_BOOST = 3_000

/** Most urgent first. */
enum class Priority { Danger, Turn, Warning, Info }

/** How much the driver wants to hear: nothing, everything but the turns, or all of it. */
enum class SoundMode(val label: Int, val icon: Int) {
    Muted(R.string.sound_muted, R.drawable.ic_volume_off),
    Alerts(R.string.sound_alerts, R.drawable.ic_volume_alerts),
    All(R.string.sound_all, R.drawable.ic_volume),
}

/**
 * Everything the app says or sounds: one thing at a time, chimes and words alike, the most urgent next, with music
 * turned down or paused meanwhile, as far as the driver chose.
 * The navigation library speaks its turns through it too.
 */
class Voice(private val app: Application) : SpokenInstructionObserver {
    /** Words to speak, or without them a chime. */
    private class Saying(
        val text: String?, val priority: Priority, val order: Long, val at: Long,
        val quiet: Boolean = false, val severe: Boolean = false,
    )

    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)
    private var tts: TextToSpeech? = null
    private var ready = false
    private val queue = mutableListOf<Saying>()
    private var speaking: Saying? = null
    private var order = 0L
    private var focus: AudioFocusRequest? = null
    /** The chime being sounded, and what is made louder for it. */
    private var tone: ToneGenerator? = null
    private var toneLouder: LoudnessEnhancer? = null

    /** Music has been made to give way, and has not had its place back yet. */
    private var held = false

    /** What makes up, in millibels, for the media volume turned down under the app's own sound. */
    private var boost = 0
    private var enhancer: LoudnessEnhancer? = null
    private val session by lazy { audio.generateAudioSessionId() }
    private val prefs = app.getSharedPreferences("settings", Context.MODE_PRIVATE)

    init {
        // Ended while the music was turned down, the app gives it back on starting.
        restore()
    }
    private val muted = MutableStateFlow(false)
    var mode = SoundMode.All
        set(value) {
            field = value
            muted.value = value == SoundMode.Muted
            if (value == SoundMode.Muted) stopAndClearQueue() else if (value == SoundMode.Alerts) stopTurns()
        }
    var settings = WarningSettings()
        set(value) {
            field = value
            tts?.setAudioAttributes(attributes())
        }

    override val muteState: StateFlow<Boolean> get() = muted

    override fun setMuted(isMuted: Boolean) {
        muted.value = isMuted
        if (isMuted) stopAndClearQueue()
    }

    private fun stopTurns() {
        main.post {
            queue.removeAll { it.priority == Priority.Turn }
            if (speaking?.priority == Priority.Turn) {
                silence()
                next()
            }
        }
    }

    override fun onSpokenInstructionTrigger(spokenInstruction: SpokenInstruction) =
        say(spokenInstruction.text, Priority.Turn)

    override fun stopAndClearQueue() {
        main.post {
            queue.clear()
            silence()
            release()
        }
    }

    /** `quiet` speaks more softly, for what nobody has confirmed; `test` is heard whatever the mode. */
    fun say(text: String, priority: Priority, quiet: Boolean = false, test: Boolean = false) {
        main.post {
            if (!test && (muted.value || (mode == SoundMode.Alerts && priority == Priority.Turn))) return@post
            start()
            // An older turn is about a place further back: the new one takes over.
            if (priority == Priority.Turn) {
                queue.removeAll { it.priority == Priority.Turn }
                if (speaking?.priority == Priority.Turn) silence()
            }
            add(Saying(text, priority, order++, System.currentTimeMillis(), quiet = quiet))
        }
    }

    private fun add(saying: Saying) {
        queue += saying
        val now = speaking
        // Danger and turns do not wait for chatter.
        if (now != null && saying.priority <= Priority.Turn && now.priority > saying.priority) silence()
        next()
    }

    /** Cuts off whatever is being heard. */
    private fun silence() {
        if (speaking == null) return
        speaking = null
        tts?.stop()
        endTone()
    }

    private fun endTone() {
        toneLouder?.release()
        toneLouder = null
        tone?.release()
        tone = null
    }

    /** Waits its turn like words do; give it the priority of what is said after it, so that it stays in front. */
    fun chime(severe: Boolean = false, priority: Priority = Priority.Warning, test: Boolean = false) {
        main.post {
            if (muted.value && !test) return@post
            add(Saying(null, priority, order++, System.currentTimeMillis(), severe = severe))
        }
    }

    private fun sound(chime: Saying) {
        val length = if (chime.severe) 1_200 else 400
        val stream = if (output == Output.Media) AudioManager.STREAM_MUSIC else AudioManager.STREAM_VOICE_CALL
        val generator = try {
            ToneGenerator(stream, (if (chime.severe) 100 else 80) * settings.volume / 100)
        } catch (failed: RuntimeException) {
            Log.w("unoMaps", "no chime", failed)
            speaking = null
            next()
            return
        }
        tone = generator
        toneLouder = amplify(generator.audioSessionId)
        generator.startTone(
            if (chime.severe) ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD else ToneGenerator.TONE_PROP_BEEP2, length,
        )
        // A breath after it, before the words.
        main.postDelayed({
            if (speaking !== chime) return@postDelayed
            speaking = null
            endTone()
            next()
        }, length + 200L)
    }

    fun start() {
        if (tts != null) return
        tts = TextToSpeech(app) { status ->
            main.post {
                if (status != TextToSpeech.SUCCESS) {
                    Log.w("unoMaps", "no speech engine, status $status")
                    return@post
                }
                val result = tts?.setLanguage(Locale.getDefault())
                Log.i("unoMaps", "speech language ${Locale.getDefault()}, result $result")
                tts?.setAudioAttributes(attributes())
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String) {
                        heard("started $utteranceId")
                    }
                    override fun onDone(utteranceId: String) = finished(utteranceId)

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String) = finished(utteranceId)
                })
                ready = true
                next()
            }
        }
    }

    fun shutdown() {
        main.post {
            queue.clear()
            silence()
            ready = false
            tts?.shutdown()
            tts = null
            release()
        }
    }

    /**
     * An intercom lets a call through whatever else it is doing, and music through only if nothing else is. So a
     * motorcycle with a headset connected is spoken to as in a call, unless the phone's own speaker was asked for.
     */
    private val output: Output
        get() = if (Rider.on && settings.output != Output.Speaker && headset()) Output.Call else settings.output

    private fun headset() = Build.VERSION.SDK_INT >= 31 &&
        audio.availableCommunicationDevices.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }

    private fun attributes() = AudioAttributes.Builder()
        .setUsage(
            if (output == Output.Media) AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
            else AudioAttributes.USAGE_VOICE_COMMUNICATION,
        )
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Sends call-type audio to the speaker or to the car's hands-free link, where Android lets an app choose. */
    private fun route() {
        if (Build.VERSION.SDK_INT < 31 || output == Output.Media) return
        val wanted = if (output == Output.Speaker) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        else AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        audio.availableCommunicationDevices.firstOrNull { it.type == wanted }?.let(audio::setCommunicationDevice)
    }

    private fun next() {
        if (speaking != null) return
        // A turn or a warning that has waited this long is about somewhere already passed.
        queue.removeAll { System.currentTimeMillis() - it.at > 15_000 }
        val saying = queue.minWithOrNull(compareBy<Saying> { it.priority }.thenBy { it.order })
        if (saying == null) {
            release()
            return
        }
        // Words wait for the speech engine, and what is behind them waits too.
        if (saying.text != null && !ready) return
        queue.remove(saying)
        speaking = saying
        hold()
        route()
        if (saying.text == null) {
            heard(if (saying.severe) "chime, severe" else "chime")
            sound(saying)
            return
        }
        tts?.setAudioAttributes(attributes())
        heard("${saying.priority}: ${saying.text}")
        val volume = settings.volume / 100f * if (saying.quiet) 0.6f else 1f
        if (enhancer == null) enhancer = amplify(session)
        val options = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume)
            // The engine plays it, in a session of ours, so that it can be made louder.
            putInt(TextToSpeech.Engine.KEY_PARAM_SESSION_ID, session)
        }
        if (tts?.speak(saying.text, TextToSpeech.QUEUE_FLUSH, options, saying.order.toString()) != TextToSpeech.SUCCESS) {
            speaking = null
            release()
        }
    }

    /** Debug builds only: what was sounded, to check without ears. Road names say where the driver is. */
    private fun heard(what: String) {
        if (BuildConfig.DEBUG) Log.i("unoMaps", "sound $what")
    }

    private fun finished(id: String) {
        main.post {
            if (speaking?.order.toString() != id) return@post
            speaking = null
            next()
        }
    }

    /**
     * Makes music give way. All the way means pausing it. Part of the way means turning the media volume down, as
     * Android does not say how far another app is lowered when asked to.
     */
    private fun hold() {
        if (held) return
        held = true
        val cut = if (settings.quietMusic) settings.musicCut else 0
        when {
            cut <= 0 -> {}
            cut >= 100 -> ask(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            !audio.isMusicActive -> {}
            // Where the volume cannot be set, the system's own lowering has to do.
            !lower(cut) -> ask(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        }
    }

    private fun ask(gain: Int) {
        focus = AudioFocusRequest.Builder(gain).setAudioAttributes(attributes()).build()
            .also { audio.requestAudioFocus(it) }
    }

    private fun lower(cut: Int): Boolean {
        if (audio.isVolumeFixed) return false
        val was = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        // Never off: the app's own sound may be playing at this volume.
        val to = (was * (100 - cut) / 100f).roundToInt().coerceAtLeast(1)
        if (to >= was) return true
        try {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, to, 0)
        } catch (refused: SecurityException) {
            return false
        }
        prefs.edit { putInt(MUSIC_WAS, was).putInt(MUSIC_SET, to) }
        // Spoken over the music's own volume, the app has to make up what it took from it.
        boost = if (output == Output.Media) lost(was, to) else 0
        return true
    }

    /** How much quieter the media volume became, in millibels. */
    private fun lost(was: Int, to: Int): Int {
        val device = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET }
            ?.type ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        fun decibels(index: Int) = audio.getStreamVolumeDb(AudioManager.STREAM_MUSIC, index, device)
        val millibels = (decibels(was) - decibels(to)) * 100
        return if (millibels.isFinite()) millibels.roundToInt().coerceIn(0, MOST_BOOST) else MOST_BOOST
    }

    /** Null where nothing needs making up, or the phone has no such effect. */
    private fun amplify(into: Int): LoudnessEnhancer? = if (boost == 0) null else try {
        LoudnessEnhancer(into).apply {
            setTargetGain(boost)
            enabled = true
        }
    } catch (failed: RuntimeException) {
        Log.w("unoMaps", "cannot make the voice louder", failed)
        null
    }

    /** Puts the media volume back, unless someone has set it since. */
    private fun restore() {
        val was = prefs.getInt(MUSIC_WAS, -1)
        if (was < 0) return
        if (audio.getStreamVolume(AudioManager.STREAM_MUSIC) == prefs.getInt(MUSIC_SET, -1)) {
            runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, was, 0) }
        }
        prefs.edit { remove(MUSIC_WAS).remove(MUSIC_SET) }
    }

    /** Gives the audio back, once nothing is being said or sounded. */
    private fun release() {
        if (speaking != null) return
        held = false
        boost = 0
        enhancer?.release()
        enhancer = null
        restore()
        focus?.let(audio::abandonAudioFocusRequest)
        focus = null
        if (Build.VERSION.SDK_INT >= 31 && output != Output.Media) audio.clearCommunicationDevice()
    }
}
