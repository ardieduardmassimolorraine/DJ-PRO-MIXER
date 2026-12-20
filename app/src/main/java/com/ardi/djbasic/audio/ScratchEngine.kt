package com.ardi.djbasic.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min

/**
 * Real scratching. The normal player cannot play backwards or follow a finger, so this keeps a short
 * decoded window of the song (about 12 s around the playhead) in memory and plays it through its own
 * AudioTrack at whatever speed and direction the target position moves.
 */
class ScratchEngine(private val context: Context) {

    private var pcm: ShortArray = ShortArray(0)
    private var rate = 44100
    private var windowStartMs = 0.0
    private var windowEndMs = 0.0
    private var windowUri: Uri? = null

    @Volatile
    private var preparing = false

    @Volatile
    private var running = false
    private var thread: Thread? = null
    private var track: AudioTrack? = null

    @Volatile
    private var targetFrames = 0.0

    @Volatile
    private var posFrames = 0.0

    @Volatile
    var gain = 1f

    var device: AudioDeviceInfo? = null

    val isPreparing: Boolean get() = preparing

    /** True if the decoded window holds [ms] with a margin on both sides. */
    fun covers(uri: Uri, ms: Long): Boolean {
        if (windowUri != uri || pcm.isEmpty()) return false
        return ms >= windowStartMs + 1000.0 && ms <= windowEndMs - 1000.0
    }

    fun invalidate() {
        windowUri = null
        pcm = ShortArray(0)
    }

    /** Decode a window centred on [centerMs] in the background. */
    fun prepare(uri: Uri, centerMs: Long) {
        if (preparing) return
        preparing = true
        Thread {
            try {
                decodeWindow(uri, centerMs)
            } catch (t: Throwable) {
                // leave the old window in place
            } finally {
                preparing = false
            }
        }.start()
    }

    private fun decodeWindow(uri: Uri, centerMs: Long) {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(context, uri, null)
            var fmt: MediaFormat? = null
            var idx = -1
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                    fmt = f
                    idx = i
                    break
                }
            }
            if (fmt == null || idx < 0) return
            ex.selectTrack(idx)
            val startUs = ((centerMs - 6000L).coerceAtLeast(0L)) * 1000L
            ex.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val c = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME) ?: return)
            codec = c
            c.configure(fmt, null, null, 0)
            c.start()

            var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            val maxFrames = sr * 13
            var out = ShortArray(maxFrames * 2)
            var frames = 0
            var firstPtsUs = -1L
            val bi = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var guard = 0

            while (!outputDone && frames < maxFrames) {
                if (!inputDone) {
                    val ii = c.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val ib = c.getInputBuffer(ii)
                        val n = if (ib != null) ex.readSampleData(ib, 0) else -1
                        if (n < 0) {
                            c.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val oi = c.dequeueOutputBuffer(bi, 10_000)
                if (oi >= 0) {
                    guard = 0
                    val ob = c.getOutputBuffer(oi)
                    if (ob != null && bi.size > 0) {
                        if (firstPtsUs < 0L) firstPtsUs = bi.presentationTimeUs
                        ob.position(bi.offset)
                        ob.limit(bi.offset + bi.size)
                        ob.order(ByteOrder.LITTLE_ENDIAN)
                        if (floatPcm) {
                            val fb = ob.asFloatBuffer()
                            val n = fb.remaining() / ch
                            for (i in 0 until n) {
                                if (frames >= maxFrames) break
                                val l = fb.get()
                                var r = l
                                if (ch >= 2) r = fb.get()
                                for (k in 2 until ch) fb.get()
                                out[frames * 2] = (l.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                                out[frames * 2 + 1] = (r.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                                frames++
                            }
                        } else {
                            val sb = ob.asShortBuffer()
                            val n = sb.remaining() / ch
                            for (i in 0 until n) {
                                if (frames >= maxFrames) break
                                val l = sb.get()
                                var r = l
                                if (ch >= 2) r = sb.get()
                                for (k in 2 until ch) sb.get()
                                out[frames * 2] = l
                                out[frames * 2 + 1] = r
                                frames++
                            }
                        }
                    }
                    c.releaseOutputBuffer(oi, false)
                    if (bi.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = c.outputFormat
                    sr = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    floatPcm = nf.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        nf.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (oi == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    guard++
                    if (guard > 300 && inputDone) outputDone = true
                }
            }
            if (frames < sr || firstPtsUs < 0L) return
            if (out.size != frames * 2) out = out.copyOf(frames * 2)
            // swap in the new window (never while scratching: the thread keeps its own reference)
            if (!running) {
                rate = sr
                windowStartMs = firstPtsUs / 1000.0
                windowEndMs = windowStartMs + frames * 1000.0 / sr
                windowUri = uri
                pcm = out
            }
        } finally {
            try {
                codec?.stop()
            } catch (e: Exception) {
                // ignore
            }
            try {
                codec?.release()
            } catch (e: Exception) {
                // ignore
            }
            ex.release()
        }
    }

    /** Start playing the window from [ms]. Call only when [covers] is true. */
    fun begin(ms: Double) {
        if (running) return
        val data = pcm
        val sr = rate
        if (data.isEmpty()) return
        val startFrame = ((ms - windowStartMs) * sr / 1000.0).coerceIn(0.0, (data.size / 2 - 2).toDouble())
        posFrames = startFrame
        targetFrames = startFrame

        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sr)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build(),
            )
            .setBufferSizeInBytes(maxOf(minBuf, 2048 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        try {
            t.setPreferredDevice(device)
        } catch (e: Exception) {
            // ignore
        }
        track = t
        running = true
        t.play()
        thread = Thread { render(t, data, sr) }.also {
            it.priority = Thread.MAX_PRIORITY
            it.start()
        }
    }

    private fun render(t: AudioTrack, data: ShortArray, sr: Int) {
        val frames = data.size / 2
        val chunk = 256
        val buf = ShortArray(chunk * 2)
        val k = 1.0 / (0.022 * sr)
        var v = 0.0
        var amp = 0f
        var p = posFrames
        while (running) {
            val target = targetFrames.coerceIn(0.0, (frames - 2).toDouble())
            val g = gain
            for (i in 0 until chunk) {
                val desired = (target - p) * k
                v += (desired - v) * 0.03
                p += v
                if (p < 0.0) {
                    p = 0.0
                    v = 0.0
                }
                if (p > frames - 2) {
                    p = (frames - 2).toDouble()
                    v = 0.0
                }
                val a = min(1f, abs(v).toFloat() * 6f)
                amp += (a - amp) * 0.01f
                val ip = p.toInt()
                val fr = (p - ip).toFloat()
                val l = data[ip * 2] * (1f - fr) + data[ip * 2 + 2] * fr
                val r = data[ip * 2 + 1] * (1f - fr) + data[ip * 2 + 3] * fr
                buf[i * 2] = (l * amp * g).toInt().coerceIn(-32768, 32767).toShort()
                buf[i * 2 + 1] = (r * amp * g).toInt().coerceIn(-32768, 32767).toShort()
            }
            posFrames = p
            t.write(buf, 0, buf.size)
        }
    }

    /** Where the record is right now, in song milliseconds. */
    fun currentMs(): Double = windowStartMs + posFrames * 1000.0 / rate

    /** Position the finger / script wants, in song milliseconds. */
    fun setTarget(ms: Double) {
        targetFrames = (ms - windowStartMs) * rate / 1000.0
    }

    /** Stop and return where the record ended up, in song milliseconds. */
    fun end(): Double {
        running = false
        try {
            thread?.join(300)
        } catch (e: Exception) {
            // ignore
        }
        thread = null
        try {
            track?.stop()
        } catch (e: Exception) {
            // ignore
        }
        try {
            track?.release()
        } catch (e: Exception) {
            // ignore
        }
        track = null
        return windowStartMs + posFrames * 1000.0 / rate
    }

    fun release() {
        if (running) end()
        invalidate()
    }
}
