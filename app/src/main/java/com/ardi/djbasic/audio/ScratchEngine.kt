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
import android.os.SystemClock
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin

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
    private var atStart = false
    private var atEnd = false
    private var lastTryMs = 0L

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

    /** True if the decoded window holds [ms] with a margin on both sides (no margin at the song's ends). */
    fun covers(uri: Uri, ms: Long): Boolean {
        if (windowUri != uri || pcm.isEmpty()) return false
        val lo = if (atStart) windowStartMs - 1.0 else windowStartMs + 1000.0
        val hi = if (atEnd) windowEndMs + 1.0 else windowEndMs - 1000.0
        return ms >= lo && ms <= hi
    }

    fun invalidate() {
        windowUri = null
        pcm = ShortArray(0)
    }

    /** Decode a window centred on [centerMs] in the background. */
    fun prepare(uri: Uri, centerMs: Long) {
        if (preparing) return
        // never compete with the track analysis, and never retry in a tight loop
        if (Analyzer.pending.get() > 0) return
        val now = SystemClock.uptimeMillis()
        if (now - lastTryMs < 2500L) return
        lastTryMs = now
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
                atStart = windowStartMs < 60.0
                atEnd = frames < maxFrames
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

    /** A scripted scratch pattern, evaluated sample by sample on the audio thread. */
    class Script(
        val baseMs: Double,
        val periodMs: Double,
        val ampMs: Double,
        /** 0 = sine push-pull, 1 = forward stroke then snap back, 2 = backward stroke then snap forward */
        val shape: Int,
        /** 0 = always on, 1 = only the forward stroke is heard, 2 = only the backward stroke, 3 = chopped like a fader flick */
        val gate: Int,
    )

    @Volatile
    private var script: Script? = null

    @Volatile
    private var releaseSpeed = Double.NaN

    @Volatile
    private var velEst = 0.0

    @Volatile
    private var lastTouchNs = 0L

    @Volatile
    private var lastTargetFrames = 0.0

    @Volatile
    private var startSpeed = 0.0

    /** Start playing the window from [ms]. [speed] is how fast the record was turning (1.0 = normal). */
    fun begin(ms: Double, speed: Double) {
        if (running) return
        val data = pcm
        val sr = rate
        if (data.isEmpty()) return
        val startFrame = ((ms - windowStartMs) * sr / 1000.0).coerceIn(2.0, (data.size / 2 - 4).toDouble())
        posFrames = startFrame
        targetFrames = startFrame
        lastTargetFrames = startFrame
        velEst = 0.0
        lastTouchNs = 0L
        releaseSpeed = Double.NaN
        script = null
        startSpeed = speed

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
            .setBufferSizeInBytes(maxOf(minBuf, CHUNK * 4 * 4))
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

    private fun cubic(d: ShortArray, ip: Int, f: Float, ch: Int): Float {
        val y0 = d[(ip - 1) * 2 + ch].toFloat()
        val y1 = d[ip * 2 + ch].toFloat()
        val y2 = d[(ip + 1) * 2 + ch].toFloat()
        val y3 = d[(ip + 2) * 2 + ch].toFloat()
        val c1 = 0.5f * (y2 - y0)
        val c2 = y0 - 2.5f * y1 + 2f * y2 - 0.5f * y3
        val c3 = 0.5f * (y3 - y0) + 1.5f * (y1 - y2)
        return ((c3 * f + c2) * f + c1) * f + y1
    }

    private fun render(t: AudioTrack, data: ShortArray, sr: Int) {
        val frames = data.size / 2
        val maxP = (frames - 4).toDouble()
        val buf = ShortArray(CHUNK * 2)
        val aVel = 1.0 - exp(-1.0 / (0.005 * sr))
        val aAmp = 1.0 - exp(-1.0 / (0.004 * sr))
        val aScr = 1.0 - exp(-1.0 / (0.0025 * sr))
        val corrK = 1.0 / (0.15 * sr)
        var p = posFrames
        var vS = startSpeed // source frames per output frame (1.0 = normal speed)
        var amp = if (abs(vS) > 0.15) 1.0 else 0.0
        var gateS = 1.0
        var scriptT = 0.0
        var lastScript: Script? = null
        while (running) {
            val nowNs = System.nanoTime()
            val touchAge = if (lastTouchNs == 0L) 9.0 else (nowNs - lastTouchNs) / 1e9
            val target = targetFrames
            val g = gain
            val sc = script
            if (sc !== lastScript) {
                lastScript = sc
                scriptT = 0.0
            }
            val rel = releaseSpeed
            val relOn = !rel.isNaN()
            val vEst = velEst / sr
            val perFrames = if (sc != null) sc.periodMs * sr / 1000.0 else 1.0
            val ampFrames = if (sc != null) sc.ampMs * sr / 1000.0 else 0.0
            val baseFrames = if (sc != null) (sc.baseMs - windowStartMs) * sr / 1000.0 else 0.0
            for (i in 0 until CHUNK) {
                val prev = p
                var chop = true
                if (sc != null) {
                    val ph = scriptT / perFrames
                    val fr = ph - floor(ph)
                    val x = when (sc.shape) {
                        0 -> sin(2.0 * Math.PI * fr)
                        1 -> fr
                        else -> -fr
                    }
                    scriptT += 1.0
                    p += (baseFrames + ampFrames * x - p) * aScr
                    vS = p - prev
                    if (sc.gate == 3) chop = floor(ph * 4.0).toInt() % 2 == 0
                } else {
                    val vCmd = when {
                        relOn -> rel
                        touchAge > 0.04 -> 0.0
                        else -> vEst
                    }
                    vS += (vCmd - vS) * aVel
                    val corr = if (!relOn && touchAge < 0.25) (target - p) * corrK else 0.0
                    p += vS + corr
                }
                if (p < 2.0) {
                    p = 2.0
                    vS = 0.0
                } else if (p > maxP) {
                    p = maxP
                    vS = 0.0
                }
                val gateT = when (sc?.gate ?: 0) {
                    1 -> if (vS > 0.03) 1.0 else 0.0
                    2 -> if (vS < -0.03) 1.0 else 0.0
                    3 -> if (chop) 1.0 else 0.0
                    else -> 1.0
                }
                gateS += (gateT - gateS) * aAmp
                // a record that is held makes no sound; below walking speed it fades out
                val ampT = min(1.0, abs(vS) / 0.12)
                amp += (ampT - amp) * aAmp
                val ip = p.toInt()
                val f = (p - ip).toFloat()
                val a = (amp * gateS * g).toFloat()
                buf[i * 2] = (cubic(data, ip, f, 0) * a).toInt().coerceIn(-32768, 32767).toShort()
                buf[i * 2 + 1] = (cubic(data, ip, f, 1) * a).toInt().coerceIn(-32768, 32767).toShort()
            }
            posFrames = p
            t.write(buf, 0, buf.size)
        }
    }

    /** Where the record is right now, in song milliseconds. */
    fun currentMs(): Double = windowStartMs + posFrames * 1000.0 / rate

    /** Position the finger wants, in song milliseconds. Call on every touch move. */
    fun setTarget(ms: Double) {
        val tf = (ms - windowStartMs) * rate / 1000.0
        val now = System.nanoTime()
        val last = lastTouchNs
        if (last != 0L) {
            val dt = (now - last) / 1e9
            if (dt >= 0.002) {
                val inst = ((tf - lastTargetFrames) / dt).coerceIn(-10.0 * rate, 10.0 * rate)
                velEst = if (dt > 0.1) inst * 0.5 else velEst * 0.4 + inst * 0.6
                lastTargetFrames = tf
                lastTouchNs = now
            }
        } else {
            lastTargetFrames = tf
            lastTouchNs = now
        }
        targetFrames = tf
        releaseSpeed = Double.NaN
        script = null
    }

    /** Hold the record still (finger down, not moving). */
    fun hold() {
        script = null
        releaseSpeed = Double.NaN
        velEst = 0.0
        lastTouchNs = 0L
        targetFrames = posFrames
    }

    fun startScript(s: Script) {
        releaseSpeed = Double.NaN
        script = s
    }

    fun stopScript() {
        script = null
    }

    /** Let the record go: it speeds back up to [speed] by itself. */
    fun releaseTo(speed: Double) {
        script = null
        releaseSpeed = speed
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
        script = null
        releaseSpeed = Double.NaN
        return windowStartMs + posFrames * 1000.0 / rate
    }

    fun release() {
        if (running) end()
        invalidate()
    }

    private companion object {
        const val CHUNK = 128
    }
}
