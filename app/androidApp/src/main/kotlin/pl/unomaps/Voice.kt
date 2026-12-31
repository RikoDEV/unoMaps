package pl.unomaps

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioTrack
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
/** How long Bluetooth takes to wake, how long at most to make a call's link, and how far behind the phone it plays. */
private const val WAKE_MS = 500L
private const val LINK_MS = 3_000L
private const val BEHIND_MS = 350L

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
    /** The chime being sounded. */
    private var tone: AudioTrack? = null

    /**
     * Silence, played from before the first sound until after the last. Bluetooth sleeps while nothing plays, and what
     * comes while it wakes is lost; and Android keeps a call's link only for an app that is playing something.
     */
    private var carrier: AudioTrack? = null
    /** When the way to the ear can be used, by `uptimeMillis`; 0 while a call's link is still being made. */
    private var openAt = 0L
    /** When waiting for that link is given up. */
    private var giveUpAt = 0L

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
        tone = try {
            play(chimeSamples(chime.severe), attributes(), session, settings.volume / 100f)
        } catch (failed: RuntimeException) {
            Log.w("unoMaps", "no chime", failed)
            null
        }
        // A breath after it, before the words.
        main.postDelayed({
            if (speaking !== chime) return@postDelayed
            endTone()
            done()
        }, chimeLength(chime.severe) + 200L)
    }

    /** What was heard is over; the last of it may still be on its way through the air. */
    private fun done() {
        speaking = null
        if (queue.isNotEmpty() || carrier == null) next() else main.postDelayed(::next, BEHIND_MS)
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
    private fun route(): Boolean {
        if (Build.VERSION.SDK_INT < 31 || output == Output.Media) return false
        return audio.availableCommunicationDevices.firstOrNull { it.type == wanted }?.let(audio::setCommunicationDevice) == true
    }

    private val wanted get() = if (output == Output.Speaker) AudioDeviceInfo.TYPE_BUILTIN_SPEAKER else AudioDeviceInfo.TYPE_BLUETOOTH_SCO

    private fun bluetooth() = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
    }

    /** Opens the way to the ear, unless it is open since the sound before this one. */
    private fun open() {
        if (carrier != null) return
        val now = SystemClock.uptimeMillis()
        openAt = now
        val media = output == Output.Media
        // Music playing on keeps Bluetooth awake; music just paused does not.
        if (media && (!bluetooth() || focus == null && audio.isMusicActive)) return
        carrier = try {
            play(nothing(), attributes(), session, loop = true)
        } catch (failed: RuntimeException) {
            Log.w("unoMaps", "nothing to keep the sound open with", failed)
            null
        }
        if (media) {
            openAt = now + WAKE_MS
        } else if (route()) {
            openAt = 0
            giveUpAt = now + LINK_MS
        }
    }

    /** Sounds it once it can be heard, unless something more urgent has taken over by then. */
    private fun whenOpen(saying: Saying) {
        if (speaking !== saying) return
        val now = SystemClock.uptimeMillis()
        if (openAt == 0L && Build.VERSION.SDK_INT >= 31) {
            // Android names the device only once the link is up. A moment more, for the headset to switch over.
            if (audio.communicationDevice?.type == wanted) openAt = now + if (output == Output.Call) 300 else 0
            else if (now >= giveUpAt) openAt = now
        }
        if (openAt == 0L || now < openAt) main.postDelayed({ whenOpen(saying) }, 50) else begin(saying)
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
        open()
        whenOpen(saying)
    }

    private fun begin(saying: Saying) {
        if (enhancer == null) enhancer = amplify(session)
        if (saying.text == null) {
            heard(if (saying.severe) "chime, severe" else "chime")
            sound(saying)
            return
        }
        tts?.setAudioAttributes(attributes())
        heard("${saying.priority}: ${saying.text}")
        val volume = settings.volume / 100f * if (saying.quiet) 0.6f else 1f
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
            done()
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
    @SuppressLint("WrongConstant") // The type of an output just listed is one the volume can be asked for.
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
        carrier?.release()
        carrier = null
        restore()
        focus?.let(audio::abandonAudioFocusRequest)
        focus = null
        if (Build.VERSION.SDK_INT >= 31 && output != Output.Media) audio.clearCommunicationDevice()
    }
}
