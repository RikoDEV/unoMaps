package pl.unomaps

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

private const val RATE = 48_000

/** How long a chime sounds, in milliseconds. */
fun chimeLength(severe: Boolean): Int = if (severe) 3 * 150 + 2 * 100 else 2 * 120 + 80

/**
 * Two notes together, twice; for a severe warning a higher one three times. Android's own beep lasts 40 ms, which a
 * Bluetooth headset can miss altogether.
 */
fun chimeSamples(severe: Boolean): ShortArray {
    val beep = if (severe) 150 else 120
    val gap = if (severe) 100 else 80
    val notes = if (severe) listOf(1319.0) else listOf(600.0, 1200.0)
    val loud = if (severe) 0.8 else 0.5
    val samples = ShortArray(chimeLength(severe) * RATE / 1000)
    for (i in samples.indices) {
        val into = i % ((beep + gap) * RATE / 1000)
        val left = beep * RATE / 1000 - into
        if (left <= 0) continue
        // Eased in and out over 5 ms, or each end would click.
        val ease = min(1.0, min(into, left) / (RATE * 0.005))
        samples[i] = (notes.sumOf { sin(2 * PI * it * i / RATE) } / notes.size * loud * ease * Short.MAX_VALUE).toInt().toShort()
    }
    return samples
}

/** Plays `samples` from memory, over and over if `loop`. Throws a RuntimeException where the phone has no room for it. */
fun play(samples: ShortArray, attributes: AudioAttributes, session: Int, volume: Float = 1f, loop: Boolean = false): AudioTrack {
    val track = AudioTrack.Builder()
        .setAudioAttributes(attributes)
        .setAudioFormat(
            AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
        )
        .setTransferMode(AudioTrack.MODE_STATIC)
        .setBufferSizeInBytes(samples.size * 2)
        .setSessionId(session)
        .build()
    track.write(samples, 0, samples.size)
    if (loop) track.setLoopPoints(0, samples.size, -1)
    track.setVolume(volume)
    track.play()
    return track
}

/** Half a second of nothing. */
fun nothing() = ShortArray(RATE / 2)
