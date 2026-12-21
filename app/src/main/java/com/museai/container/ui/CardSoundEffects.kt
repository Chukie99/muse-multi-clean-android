package com.museai.container.ui

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Generates a short, soft tactile card-flick sound in memory (zero external assets).
 * Safe on all Android 8+ devices and non-blocking on Dispatchers.Default.
 */
object CardSoundEffects {
    @Volatile
    var enabled: Boolean = true

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private const val SAMPLE_RATE = 24000

    private val swapPcm: ShortArray by lazy {
        val durationMs = 55
        val count = (SAMPLE_RATE * durationMs) / 1000
        ShortArray(count) { i ->
            val t = i.toDouble() / SAMPLE_RATE
            val env = exp(-t * 65.0) * sin((i.toDouble() / count) * PI)
            // Soft ascending woody flick (420 Hz -> 680 Hz)
            val freq = 420.0 + (260.0 * (i.toDouble() / count))
            val wave = sin(2.0 * PI * freq * t) + 0.35 * sin(2.0 * PI * (freq * 1.5) * t)
            (wave * env * 9000.0).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    fun playCardSwap() {
        if (!enabled) return
        scope.launch {
            runCatching {
                val samples = swapPcm
                val bufferBytes = samples.size * 2
                val track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .build()

                track.write(samples, 0, samples.size)
                track.play()
                Thread.sleep(75)
                track.stop()
                track.release()
            }
        }
    }
}
