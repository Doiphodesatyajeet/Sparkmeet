package com.example.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Lightweight, zero-asset sound effects synthesizer and manager for SparkMeet.
 * Generates pleasant, non-intrusive micro-audio cues with zero APK bloat.
 * Respects app sound settings, system ringer/vibrate/silent states, and reduced motion.
 */
object SparkSoundManager {

    private const val PREFS_NAME = "sparkmeet_prefs"
    private const val KEY_SOUND_EFFECTS = "sound_effects_enabled"
    private const val SAMPLE_RATE = 44100

    private val soundScope = CoroutineScope(Dispatchers.Default)

    /**
     * Checks if sound effects are enabled in user settings.
     */
    fun isSoundEnabled(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_SOUND_EFFECTS, true)
    }

    /**
     * Updates the sound effects setting.
     */
    fun setSoundEnabled(context: Context, enabled: Boolean) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean(KEY_SOUND_EFFECTS, enabled).apply()
    }

    /**
     * Determines whether sound should play based on app setting and system audio state.
     */
    private fun canPlaySound(context: Context): Boolean {
        if (!isSoundEnabled(context)) return false

        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return true
        val ringerMode = audioManager.ringerMode
        return ringerMode == AudioManager.RINGER_MODE_NORMAL
    }

    /**
     * Checks if reduced motion / animation is preferred by the user.
     */
    fun isReducedMotionEnabled(context: Context): Boolean {
        return try {
            val scale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f
            )
            scale == 0f
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Play a very short, subtle message send pop (60ms).
     */
    fun playMessageSendSound(context: Context) {
        if (!canPlaySound(context)) return
        soundScope.launch {
            try {
                val durationMs = 60
                val numSamples = (SAMPLE_RATE * (durationMs / 1000.0)).toInt()
                val samples = ShortArray(numSamples)

                for (i in 0 until numSamples) {
                    val t = i.toDouble() / SAMPLE_RATE
                    val freq = 700.0 + (t / 0.06) * 450.0 // 700Hz to 1150Hz soft chirp
                    val envelope = exp(-t * 45.0) // quick soft decay
                    val sampleVal = (sin(2.0 * PI * freq * t) * envelope * Short.MAX_VALUE * 0.35).toInt()
                    samples[i] = sampleVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }

                playPcmBuffer(samples)
            } catch (e: Exception) {
                Log.d("SparkSoundManager", "Notice playing message send sound: ${e.message}")
            }
        }
    }

    /**
     * Play a subtle, soft like pop (45ms).
     */
    fun playLikeSound(context: Context) {
        if (!canPlaySound(context)) return
        soundScope.launch {
            try {
                val durationMs = 45
                val numSamples = (SAMPLE_RATE * (durationMs / 1000.0)).toInt()
                val samples = ShortArray(numSamples)

                for (i in 0 until numSamples) {
                    val t = i.toDouble() / SAMPLE_RATE
                    val freq = 580.0 + (t / 0.045) * 220.0
                    val envelope = exp(-t * 55.0)
                    val sampleVal = (sin(2.0 * PI * freq * t) * envelope * Short.MAX_VALUE * 0.28).toInt()
                    samples[i] = sampleVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }

                playPcmBuffer(samples)
            } catch (e: Exception) {
                Log.d("SparkSoundManager", "Notice playing like sound: ${e.message}")
            }
        }
    }

    /**
     * Play a short, pleasant match success chime (C5 -> E5 -> G5 chord, 260ms).
     */
    fun playMatchSound(context: Context) {
        if (!canPlaySound(context)) return
        soundScope.launch {
            try {
                val durationMs = 280
                val numSamples = (SAMPLE_RATE * (durationMs / 1000.0)).toInt()
                val samples = ShortArray(numSamples)

                val freqs = doubleArrayOf(523.25, 659.25, 783.99) // C5, E5, G5

                for (i in 0 until numSamples) {
                    val t = i.toDouble() / SAMPLE_RATE
                    var wave = 0.0
                    for (f in freqs) {
                        wave += sin(2.0 * PI * f * t) * 0.33
                    }
                    val envelope = exp(-t * 9.5)
                    val sampleVal = (wave * envelope * Short.MAX_VALUE * 0.45).toInt()
                    samples[i] = sampleVal.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }

                playPcmBuffer(samples)
            } catch (e: Exception) {
                Log.d("SparkSoundManager", "Notice playing match sound: ${e.message}")
            }
        }
    }

    private fun playPcmBuffer(samples: ShortArray) {
        try {
            val minBufferSize = AudioTrack.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            // Ensure buffer size meets or exceeds hardware HAL requirements (preventing EVENT_MORE_DATA underrun)
            val bufferSizeBytes = maxOf(samples.size * 2, if (minBufferSize > 0) minBufferSize else 4096)
            val paddedSampleCount = bufferSizeBytes / 2
            val finalSamples = if (paddedSampleCount > samples.size) {
                ShortArray(paddedSampleCount).also {
                    System.arraycopy(samples, 0, it, 0, samples.size)
                }
            } else {
                samples
            }

            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()

            val format = AudioFormat.Builder()
                .setSampleRate(SAMPLE_RATE)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()

            val track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSizeBytes)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            track.write(finalSamples, 0, finalSamples.size)
            track.play()

            // Calculate duration and release track safely in background without aborting active HAL buffer
            val durationMs = (finalSamples.size * 1000L / SAMPLE_RATE) + 250L
            soundScope.launch {
                kotlinx.coroutines.delay(durationMs)
                try {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.stop()
                    }
                    track.release()
                } catch (ignored: Exception) {}
            }
        } catch (e: Exception) {
            Log.d("SparkSoundManager", "Notice playing audio buffer: ${e.message}")
        }
    }
}
