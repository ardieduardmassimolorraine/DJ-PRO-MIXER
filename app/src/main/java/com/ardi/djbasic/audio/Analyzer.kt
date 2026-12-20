package com.ardi.djbasic.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

const val PEAKS_PER_SEC = 100

/** Result of analysing one track. peaks/lows have PEAKS_PER_SEC entries per second (0..255). */
class TrackInfo(
    val bpm: Float,
    val firstBeatMs: Float,
    val durationMs: Long,
    val peaks: ByteArray,
    val lows: ByteArray,
)

object Analyzer {
    private const val VERSION = 3
    private val interactivePool = Executors.newSingleThreadExecutor()
    private val batchPool = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    var cancelBatch = false

    /** Number of analyses queued or running. Other background decoding waits while this is above 0. */
    val pending = AtomicInteger(0)

    private fun key(uri: Uri): String = Integer.toHexString(uri.toString().hashCode())

    fun cachedBpm(context: Context, uri: Uri): Float =
        context.getSharedPreferences("bpm", Context.MODE_PRIVATE).getFloat(key(uri), 0f)

    /** Runs on a background thread, calls [done] on the main thread (null = could not decode). */
    fun analyze(context: Context, uri: Uri, batch: Boolean, done: (TrackInfo?) -> Unit) {
        val app = context.applicationContext
        val pool = if (batch) batchPool else interactivePool
        pending.incrementAndGet()
        pool.execute {
            if (batch && cancelBatch) {
                pending.decrementAndGet()
                main.post { done(null) }
                return@execute
            }
            val info = try {
                loadOrAnalyze(app, uri)
            } catch (t: Throwable) {
                null
            } finally {
                pending.decrementAndGet()
            }
            main.post { done(info) }
        }
    }

    private fun loadOrAnalyze(ctx: Context, uri: Uri): TrackInfo? {
        val file = File(ctx.filesDir, "an_" + key(uri) + ".bin")
        val cached = readCache(file)
        if (cached != null) return cached
        val info = decode(ctx, uri) ?: return null
        writeCache(file, info)
        ctx.getSharedPreferences("bpm", Context.MODE_PRIVATE).edit().putFloat(key(uri), info.bpm).apply()
        return info
    }

    private fun readCache(f: File): TrackInfo? {
        if (!f.exists()) return null
        return try {
            DataInputStream(f.inputStream().buffered()).use { d ->
                if (d.readInt() != VERSION) {
                    null
                } else {
                    val bpm = d.readFloat()
                    val first = d.readFloat()
                    val dur = d.readLong()
                    val n = d.readInt()
                    val peaks = ByteArray(n)
                    val lows = ByteArray(n)
                    d.readFully(peaks)
                    d.readFully(lows)
                    TrackInfo(bpm, first, dur, peaks, lows)
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun writeCache(f: File, info: TrackInfo) {
        try {
            DataOutputStream(f.outputStream().buffered()).use { d ->
                d.writeInt(VERSION)
                d.writeFloat(info.bpm)
                d.writeFloat(info.firstBeatMs)
                d.writeLong(info.durationMs)
                d.writeInt(info.peaks.size)
                d.write(info.peaks)
                d.write(info.lows)
            }
        } catch (e: Exception) {
            f.delete()
        }
    }

    // ---- decoding -------------------------------------------------------------------------

    private class FloatList {
        var a = FloatArray(4096)
        var n = 0
        fun add(v: Float) {
            if (n == a.size) a = a.copyOf(n * 2)
            a[n++] = v
        }
    }

    private class Feed(val sr: Int) {
        val winLen = max(1, sr / PEAKS_PER_SEC)
        val hopLen = max(64, (sr * 0.00581).toInt())
        private val lpA = (1.0 - exp(-2.0 * Math.PI * 180.0 / sr)).toFloat()
        private var lp = 0f
        private var peak = 0f
        private var lowPeak = 0f
        private var winN = 0
        private var eLow = 0f
        private var eHigh = 0f
        private var hopN = 0
        var total = 0L
        val peaks = FloatList()
        val lows = FloatList()
        val envL = FloatList()
        val envH = FloatList()

        fun add(x: Float) {
            lp += lpA * (x - lp)
            val hp = x - lp
            val ax = abs(x)
            if (ax > peak) peak = ax
            val al = abs(lp)
            if (al > lowPeak) lowPeak = al
            winN++
            if (winN >= winLen) {
                peaks.add(peak)
                lows.add(lowPeak)
                peak = 0f
                lowPeak = 0f
                winN = 0
            }
            eLow += lp * lp
            eHigh += hp * hp
            hopN++
            if (hopN >= hopLen) {
                envL.add(sqrt(eLow / hopLen))
                envH.add(sqrt(eHigh / hopLen))
                eLow = 0f
                eHigh = 0f
                hopN = 0
            }
            total++
        }
    }

    private fun decode(ctx: Context, uri: Uri): TrackInfo? {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, uri, null)
            var fmt: MediaFormat? = null
            var trackIdx = -1
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    fmt = f
                    trackIdx = i
                    break
                }
            }
            if (fmt == null || trackIdx < 0) return null
            ex.selectTrack(trackIdx)
            val mime = fmt.getString(MediaFormat.KEY_MIME) ?: return null
            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(fmt, null, null, 0)
            c.start()

            var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var floatPcm = false
            var feed: Feed? = null
            val bi = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var guard = 0

            while (!outputDone) {
                if (Thread.currentThread().isInterrupted) return null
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
                        val f = feed ?: Feed(sr).also { feed = it }
                        ob.position(bi.offset)
                        ob.limit(bi.offset + bi.size)
                        ob.order(ByteOrder.LITTLE_ENDIAN)
                        if (floatPcm) {
                            val fb = ob.asFloatBuffer()
                            val frames = fb.remaining() / ch
                            for (i in 0 until frames) {
                                var s = 0f
                                for (k in 0 until ch) s += fb.get()
                                f.add(s / ch)
                            }
                        } else {
                            val sb = ob.asShortBuffer()
                            val frames = sb.remaining() / ch
                            for (i in 0 until frames) {
                                var s = 0f
                                for (k in 0 until ch) s += sb.get() / 32768f
                                f.add(s / ch)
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
                    if (guard > 500 && inputDone) outputDone = true
                }
            }

            val fd = feed ?: return null
            if (fd.peaks.n < 100) return null
            return buildInfo(fd)
        } catch (e: Exception) {
            return null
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

    private fun buildInfo(fd: Feed): TrackInfo {
        val n = fd.peaks.n
        var maxP = 0.0001f
        for (i in 0 until n) if (fd.peaks.a[i] > maxP) maxP = fd.peaks.a[i]
        val peaks = ByteArray(n)
        val lows = ByteArray(n)
        for (i in 0 until n) {
            val p = (fd.peaks.a[i] / maxP).coerceIn(0f, 1f)
            val l = (fd.lows.a[i] / maxP).coerceIn(0f, 1f)
            peaks[i] = (Math.sqrt(p.toDouble()) * 255.0).toInt().coerceIn(0, 255).toByte()
            lows[i] = (Math.sqrt(l.toDouble()) * 255.0).toInt().coerceIn(0, 255).toByte()
        }
        val durationMs = fd.total * 1000L / fd.sr
        val hopSec = fd.hopLen.toDouble() / fd.sr
        val est = estimateBpm(fd, hopSec)
        return if (est != null) {
            TrackInfo(est[0].toFloat(), est[1].toFloat(), durationMs, peaks, lows)
        } else {
            TrackInfo(0f, 0f, durationMs, peaks, lows)
        }
    }

    // ---- tempo estimation -----------------------------------------------------------------

    /** Returns [bpm, firstBeatMs] or null. */
    private fun estimateBpm(fd: Feed, hopSec: Double): DoubleArray? {
        val total = min(fd.envL.n, fd.envH.n)
        if (total < 600) return null
        val limit = min(total, (240.0 / hopSec).toInt())

        val onset = FloatArray(limit)
        for (i in 1 until limit) {
            val dl = ln(1.0 + 100.0 * fd.envL.a[i]) - ln(1.0 + 100.0 * fd.envL.a[i - 1])
            val dh = ln(1.0 + 100.0 * fd.envH.a[i]) - ln(1.0 + 100.0 * fd.envH.a[i - 1])
            onset[i] = (max(0.0, dl) + 0.5 * max(0.0, dh)).toFloat()
        }
        // subtract a local average so only clear hits remain
        val w = max(2, (0.4 / hopSec).toInt())
        val pre = DoubleArray(limit + 1)
        for (i in 0 until limit) pre[i + 1] = pre[i] + onset[i]
        val o = FloatArray(limit)
        for (i in 0 until limit) {
            val a = max(0, i - w)
            val b = min(limit, i + w + 1)
            val mean = (pre[b] - pre[a]) / (b - a)
            o[i] = max(0f, onset[i] - mean.toFloat())
        }

        var bestScore = -1.0
        var bestBpm = 120.0
        var bestPhase = 0
        var bpm = 70.0
        while (bpm <= 180.0) {
            val r = score(o, limit, bpm, hopSec)
            val prior = exp(-0.5 * sq(ln(bpm / 120.0) / ln(2.0) / 0.55))
            val s = r[0] * prior
            if (s > bestScore) {
                bestScore = s
                bestBpm = bpm
                bestPhase = r[1].toInt()
            }
            bpm += 0.25
        }
        // refine
        var fine = bestBpm - 0.6
        var fineBest = -1.0
        while (fine <= bestBpm + 0.6) {
            val r = score(o, limit, fine, hopSec)
            if (r[0] > fineBest) {
                fineBest = r[0]
                bestBpm = fine
                bestPhase = r[1].toInt()
            }
            fine += 0.02
        }
        // DJ tracks are almost always whole-number BPM
        val rounded = bestBpm.roundToInt().toDouble()
        if (abs(bestBpm - rounded) < 0.12) {
            bestBpm = rounded
            bestPhase = score(o, limit, rounded, hopSec)[1].toInt()
        }
        return doubleArrayOf(bestBpm, bestPhase * hopSec * 1000.0)
    }

    private fun sq(x: Double) = x * x

    /** Mean onset strength on a beat grid; returns [score, bestPhaseInHops]. */
    private fun score(o: FloatArray, limit: Int, bpm: Double, hopSec: Double): DoubleArray {
        val period = 60.0 / (bpm * hopSec)
        val phases = ceil(period).toInt()
        var best = -1.0
        var bestPhase = 0
        for (ph in 0 until phases) {
            var sum = 0.0
            var cnt = 0
            var t = ph.toDouble()
            while (t < limit - 1) {
                sum += o[(t + 0.5).toInt()]
                cnt++
                t += period
            }
            if (cnt > 0) {
                val m = sum / cnt
                if (m > best) {
                    best = m
                    bestPhase = ph
                }
            }
        }
        return doubleArrayOf(best, bestPhase.toDouble())
    }
}
