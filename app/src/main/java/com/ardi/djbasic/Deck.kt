package com.ardi.djbasic

import android.content.Context
import android.media.AudioDeviceInfo
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.ardi.djbasic.audio.Analyzer
import com.ardi.djbasic.audio.DjFxProcessor
import com.ardi.djbasic.audio.FxBank
import com.ardi.djbasic.audio.TrackInfo
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** One DJ deck: ExoPlayer plus the DSP chain, tempo/sync, loops and hot cues. */
class Deck(context: Context, private val monitor: Monitor, private val index: Int, bank: FxBank) {

    private val app = context.applicationContext
    val fx = DjFxProcessor()
    var onError: ((String) -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val player: ExoPlayer = buildPlayer()

    var uri: Uri? = null
        private set
    @Volatile
    var info: TrackInfo? = null
        private set
    var analyzing = false
        private set
    var hasTrack = false
        private set
    var trackName = ""
        private set
    var cuePointMs = 0L
        private set
    @Volatile
    var tempoPercent = 0f
        private set

    /** 8 hot cues, -1 = empty. */
    val cues = LongArray(8) { -1L }

    var loopStartMs = -1L
        private set
    var loopEndMs = -1L
        private set
    var loopActive = false
        private set
    private var loopMessage: PlayerMessage? = null

    private var cuePreview = false
    private var nudge = 0f
    private val nudgeReset = Runnable {
        nudge = 0f
        applyTempo()
    }

    var keylock = true
        set(value) {
            field = value
            applyTempo()
        }

    /** Channel fader, 0..1. */
    var channel = 0.85f
        set(value) {
            field = value.coerceIn(0f, 1f)
            applyVolume()
        }

    /** Gain contributed by the crossfader, 0..1. */
    var crossGain = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            applyVolume()
        }

    /** Master level, 0..1. */
    var master = 0.85f
        set(value) {
            field = value.coerceIn(0f, 1f)
            applyVolume()
        }

    val isPlaying: Boolean get() = player.playWhenReady

    val positionMs: Long get() = player.currentPosition.coerceAtLeast(0L)

    val durationMs: Long
        get() {
            val d = player.duration
            return if (d == C.TIME_UNSET || d < 0L) (info?.durationMs ?: 0L) else d
        }

    val bpm: Float get() = info?.bpm ?: 0f
    val beatMs: Double get() = if (bpm > 0f) 60000.0 / bpm else 0.0
    val speed: Float get() = (1f + tempoPercent / 100f) * (1f + nudge)
    val effectiveBpm: Float get() = bpm * (1f + tempoPercent / 100f)

    private fun buildPlayer(): ExoPlayer {
        val factory = object : DefaultRenderersFactory(app) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink? {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf<AudioProcessor>(fx))
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
            }
        }
        val p = ExoPlayer.Builder(app, factory).build()
        // Two decks must not fight over audio focus, so each player ignores it.
        p.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            false,
        )
        p.setHandleAudioBecomingNoisy(true)
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) p.pause()
            }

            override fun onPlayerError(error: PlaybackException) {
                onError?.invoke("Cannot play this file: ${error.errorCodeName}")
            }
        })
        return p
    }

    init {
        fx.bank = bank
        fx.deckBit = 1 shl index
        fx.bpmSource = { effectiveBpm }
        applyVolume()
        applyTempo()
    }

    fun load(uri: Uri, name: String) {
        cuePreview = false
        exitLoop()
        loopStartMs = -1L
        loopEndMs = -1L
        cues.fill(-1L)
        player.playWhenReady = false
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        cuePointMs = 0L
        trackName = name
        hasTrack = true
        this.uri = uri
        info = null
        analyzing = true
        applyTempo()
        applyVolume()
        Analyzer.analyze(app, uri, false) { result ->
            if (this.uri == uri) {
                info = result
                analyzing = false
            }
        }
    }

    fun play() {
        if (!hasTrack) return
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
        player.play()
    }

    fun pause() {
        player.pause()
    }

    fun togglePlay() {
        if (!hasTrack) return
        cuePreview = false
        if (player.playWhenReady) pause() else play()
    }

    /** CDJ-style cue: paused -> set cue here and preview while held; playing -> jump back to cue and pause. */
    fun cuePressed() {
        if (!hasTrack) return
        if (player.playWhenReady) {
            player.pause()
            player.seekTo(cuePointMs)
        } else {
            cuePointMs = positionMs
            cuePreview = true
            player.play()
        }
    }

    fun cueReleased() {
        if (cuePreview) {
            cuePreview = false
            player.pause()
            player.seekTo(cuePointMs)
        }
    }

    fun seekTo(ms: Long) {
        if (!hasTrack) return
        val dur = durationMs
        player.seekTo(if (dur > 0L) ms.coerceIn(0L, dur) else ms.coerceAtLeast(0L))
    }

    fun seekBy(deltaMs: Long) = seekTo(positionMs + deltaMs)

    // ---- hot cues -------------------------------------------------------------------------

    fun setCue(i: Int) {
        if (hasTrack && i in 0..7) cues[i] = snap(positionMs)
    }

    fun clearCue(i: Int) {
        if (i in 0..7) cues[i] = -1L
    }

    fun jumpCue(i: Int) {
        if (i in 0..7 && cues[i] >= 0L) seekTo(cues[i])
    }

    // ---- loops ----------------------------------------------------------------------------

    private var lastLoopJump = 0L

    /**
     * Loop wrap, belt and braces: ExoPlayer's timed message is exact when it fires, and a 6 ms poll
     * catches the cases where it cannot (for example OUT pressed at a point the player has already
     * passed, which is how a manual loop is made).
     */
    private val loopPoll = object : Runnable {
        override fun run() {
            if (!loopActive || loopEndMs <= loopStartMs) return
            if (player.playWhenReady) {
                val p = player.currentPosition
                if (p >= loopEndMs - 2L && p <= loopEndMs + 150L) loopJump()
            }
            handler.postDelayed(this, 6L)
        }
    }

    private fun loopJump() {
        val now = SystemClock.uptimeMillis()
        if (now - lastLoopJump < 40L) return
        lastLoopJump = now
        player.seekTo(loopStartMs)
    }

    private fun armLoop() {
        loopMessage?.cancel()
        loopMessage = null
        handler.removeCallbacks(loopPoll)
        if (!loopActive || loopEndMs <= loopStartMs) return
        loopMessage = player.createMessage { _, _ -> loopJump() }
            .setLooper(Looper.getMainLooper())
            .setPosition(loopEndMs)
            .setDeleteAfterDelivery(false)
            .send()
        handler.post(loopPoll)
    }

    /** Snap a position to the nearest beat when quantize is on and the BPM is known. */
    private fun snap(ms: Long): Long {
        if (!Prefs.quantize) return ms
        val i = info ?: return ms
        val bm = beatMs
        if (bm <= 0.0) return ms
        val k = Math.round((ms - i.firstBeatMs) / bm)
        return max(0L, (i.firstBeatMs + k * bm).roundToLong())
    }

    val hasLoop: Boolean get() = loopStartMs >= 0L && loopEndMs > loopStartMs

    fun loopIn() {
        if (!hasTrack) return
        loopStartMs = snap(positionMs)
        loopEndMs = -1L
        loopActive = false
        armLoop()
    }

    fun loopOut() {
        if (!hasTrack || loopStartMs < 0L) return
        val end = snap(positionMs)
        if (end <= loopStartMs + 30L) return
        loopEndMs = end
        loopActive = true
        armLoop()
    }

    fun exitLoop() {
        loopActive = false
        armLoop()
    }

    fun reloop() {
        if (hasLoop) {
            loopActive = true
            armLoop()
            if (positionMs > loopEndMs - 2L) seekTo(loopStartMs)
        }
    }

    /** LOOP button: leave the loop, or re-enter the last one, or start a fresh 4-beat loop. */
    fun toggleLoop() {
        if (!hasTrack) return
        when {
            loopActive -> exitLoop()
            hasLoop -> reloop()
            else -> autoLoop(4.0)
        }
    }

    fun autoLoop(beats: Double) {
        if (!hasTrack) return
        val unit = if (beatMs > 0.0) beatMs else 500.0
        val len = unit * beats
        val pos = positionMs.toDouble()
        var start = pos
        val first = info?.firstBeatMs?.toDouble() ?: 0.0
        if (beatMs > 0.0 && len >= beatMs) {
            val k = Math.round((pos - first) / beatMs)
            start = first + k * beatMs
        }
        var end = start + len
        if (end <= pos + 20.0) {
            start = pos
            end = pos + len
        }
        loopStartMs = max(0L, start.roundToLong())
        loopEndMs = end.roundToLong()
        loopActive = true
        armLoop()
    }

    fun loopBeats(): Double {
        if (loopEndMs <= loopStartMs || beatMs <= 0.0) return 0.0
        return (loopEndMs - loopStartMs) / beatMs
    }

    fun halveLoop() {
        if (hasLoop) {
            loopEndMs = loopStartMs + max(20L, (loopEndMs - loopStartMs) / 2)
            armLoop()
            if (loopActive && positionMs > loopEndMs) seekTo(loopStartMs)
        }
    }

    fun doubleLoop() {
        if (hasLoop) {
            loopEndMs = loopStartMs + (loopEndMs - loopStartMs) * 2
            armLoop()
        }
    }

    // ---- tempo, sync, jog -----------------------------------------------------------------

    fun setTempoPercent(percent: Float) {
        tempoPercent = percent
        applyTempo()
    }

    /** Tempo percent this deck needs to match [master]'s current BPM, or null if either BPM is unknown. */
    fun syncPercentFor(master: Deck): Float? {
        if (bpm <= 0f || master.bpm <= 0f) return null
        val target = master.effectiveBpm
        var ratio = target / bpm
        while (ratio > 1.41f) ratio /= 2f
        while (ratio < 0.70f) ratio *= 2f
        return ((ratio - 1f) * 100f).coerceIn(-50f, 50f)
    }

    /** Move this deck so its beats land on [master]'s beats. */
    fun alignPhaseTo(master: Deck) {
        val mine = info ?: return
        val theirs = master.info ?: return
        if (beatMs <= 0.0 || master.beatMs <= 0.0) return
        val mp = (master.positionMs - theirs.firstBeatMs) / master.beatMs
        val mFrac = mp - floor(mp)
        val my = (positionMs - mine.firstBeatMs) / beatMs
        val myFrac = my - floor(my)
        var d = myFrac - mFrac
        if (d > 0.5) d -= 1.0
        if (d < -0.5) d += 1.0
        seekTo((positionMs - d * beatMs).roundToLong())
    }

    /** Jog wheel: pitch-bend while playing, fine search while paused. delta is signed. */
    fun jog(delta: Int) {
        if (!hasTrack) return
        if (player.playWhenReady) {
            nudge = (delta / 64f * 0.4f).coerceIn(-0.1f, 0.1f)
            applyTempo()
            handler.removeCallbacks(nudgeReset)
            handler.postDelayed(nudgeReset, 90L)
        } else {
            seekBy(delta * 12L)
        }
    }

    /** band: 0 = low, 1 = mid, 2 = high. v: 0..1 with 0.5 flat. */
    fun setEq(band: Int, v: Float) {
        when (band) {
            0 -> fx.low = v
            1 -> fx.mid = v
            2 -> fx.high = v
        }
    }

    /** Pick where this deck's sound goes (phone speaker, USB audio, headphones). null = automatic. */
    fun setOutputDevice(device: AudioDeviceInfo?) {
        player.setPreferredAudioDevice(device)
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        loopMessage?.cancel()
        player.release()
    }

    /** Re-read the channel, master and headphone state and push it to the audio chain. */
    fun refreshGains() = applyVolume()

    private fun applyVolume() {
        val mg = (channel * channel * crossGain * master).coerceIn(0f, 1f)
        val m = monitor
        val cueOn = m.cue[index]
        if (m.split) {
            // left ear = cue (mono), right ear = master (mono)
            fx.mono = true
            fx.gainL = if (cueOn) m.hpVol else 0f
            fx.gainR = mg
        } else {
            fx.mono = false
            val g = if (!m.anyCue()) {
                mg
            } else {
                val mixM = min(1f, m.hpMix * 2f)
                val mixC = min(1f, (1f - m.hpMix) * 2f)
                mg * mixM + (if (cueOn) m.hpVol * mixC else 0f)
            }
            fx.gainL = g
            fx.gainR = g
        }
    }

    private fun applyTempo() {
        val s = speed.coerceIn(0.25f, 2f)
        val pitch = if (keylock) 1f else s
        player.playbackParameters = PlaybackParameters(s, pitch)
    }

    @Suppress("unused")
    private fun near(a: Float, b: Float) = abs(a - b) < 0.001f
}
