package com.ardi.djbasic

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Eight built-in DJ sounds, synthesised in code (no audio files needed). */
class Sampler {
    val names = listOf("KICK", "SNARE", "CLAP", "HAT", "SIREN", "LASER", "HORN", "RISE")

    private val rate = 44100
    private val tracks = ArrayList<AudioTrack?>()
    var volume = 0.85f

    /** In split-cue mode the sampler belongs to the master side only (right ear). */
    var rightOnly = false

    init {
        val rnd = Random(7)
        val data = listOf(kick(), snare(rnd), clap(rnd), hat(rnd), siren(), laser(), horn(), rise(rnd))
        for (d in data) tracks.add(makeTrack(d))
    }

    private fun makeTrack(d: ShortArray): AudioTrack? = try {
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(d.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        t.write(d, 0, d.size)
        t
    } catch (e: Exception) {
        null
    }

    @Suppress("DEPRECATION")
    fun play(i: Int) {
        val t = tracks.getOrNull(i) ?: return
        try {
            if (rightOnly) t.setStereoVolume(0f, volume) else t.setStereoVolume(volume, volume)
            t.stop()
            t.reloadStaticData()
            t.play()
        } catch (e: Exception) {
            // ignore
        }
    }

    fun setOutputDevice(device: AudioDeviceInfo?) {
        tracks.forEach {
            try {
                it?.setPreferredDevice(device)
            } catch (e: Exception) {
                // ignore
            }
        }
    }

    fun release() {
        tracks.forEach {
            try {
                it?.release()
            } catch (e: Exception) {
                // ignore
            }
        }
        tracks.clear()
    }

    private fun pcm(seconds: Float, f: (t: Float, i: Int) -> Float): ShortArray {
        val n = (seconds * rate).toInt()
        val out = ShortArray(n)
        for (i in 0 until n) {
            val v = f(i.toFloat() / rate, i).coerceIn(-1f, 1f)
            out[i] = (v * 30000f).toInt().toShort()
        }
        return out
    }

    private fun kick(): ShortArray {
        var phase = 0.0
        return pcm(0.45f) { t, _ ->
            val freq = 45.0 + 130.0 * exp(-t * 28.0)
            phase += 2.0 * PI * freq / rate
            (sin(phase) * exp(-t * 7.0)).toFloat() * 1.2f
        }
    }

    private fun snare(rnd: Random): ShortArray = pcm(0.25f) { t, _ ->
        val noise = rnd.nextFloat() * 2f - 1f
        val tone = sin(2.0 * PI * 190.0 * t).toFloat()
        (noise * 0.8f + tone * 0.5f) * exp(-t * 18.0).toFloat()
    }

    private fun clap(rnd: Random): ShortArray = pcm(0.3f) { t, _ ->
        val noise = rnd.nextFloat() * 2f - 1f
        val bursts = exp(-((t * 1000.0) % 11.0) * 0.5).toFloat()
        val env = if (t < 0.033f) bursts else exp(-(t - 0.033) * 16.0).toFloat()
        noise * env
    }

    private fun hat(rnd: Random): ShortArray {
        var prev = 0f
        return pcm(0.12f) { t, _ ->
            val n = rnd.nextFloat() * 2f - 1f
            val hp = n - prev
            prev = n
            hp * 0.7f * exp(-t * 40.0).toFloat()
        }
    }

    private fun siren(): ShortArray {
        var phase = 0.0
        return pcm(1.6f) { t, _ ->
            val freq = 900.0 + 350.0 * sin(2.0 * PI * 1.25 * t)
            phase += 2.0 * PI * freq / rate
            val env = if (t > 1.3f) ((1.6f - t) / 0.3f) else 1f
            (sin(phase) * 0.7).toFloat() * env
        }
    }

    private fun laser(): ShortArray {
        var phase = 0.0
        return pcm(0.35f) { t, _ ->
            val freq = 2400.0 * exp(-t * 9.0) + 160.0
            phase += 2.0 * PI * freq / rate
            (sin(phase) * exp(-t * 5.0)).toFloat() * 0.9f
        }
    }

    private fun horn(): ShortArray {
        val freqs = doubleArrayOf(440.0, 554.4, 659.3, 880.0)
        val phases = DoubleArray(freqs.size)
        return pcm(1.2f) { t, _ ->
            var s = 0.0
            for (k in freqs.indices) {
                val vib = 1.0 + 0.004 * sin(2.0 * PI * 6.0 * t)
                phases[k] += 2.0 * PI * freqs[k] * vib / rate
                val saw = (phases[k] / PI) % 2.0 - 1.0
                s += saw
            }
            val attack = minOf(1f, t / 0.02f)
            val release = if (t > 0.95f) (1.2f - t) / 0.25f else 1f
            (s / freqs.size * 0.9).toFloat() * attack * release
        }
    }

    private fun rise(rnd: Random): ShortArray {
        var phase = 0.0
        var lp = 0f
        return pcm(1.8f) { t, _ ->
            val k = t / 1.8f
            val freq = 150.0 + 2400.0 * k * k
            phase += 2.0 * PI * freq / rate
            val noise = rnd.nextFloat() * 2f - 1f
            lp += (0.02f + 0.4f * k) * (noise - lp)
            val env = k * k
            ((sin(phase) * 0.5).toFloat() + lp * 0.9f) * env
        }
    }
}
