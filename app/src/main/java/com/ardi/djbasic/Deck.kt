package com.ardi.djbasic

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.audiofx.Equalizer
import android.net.Uri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/** One DJ deck: a player plus tempo, channel volume, crossfader gain and a 3-band EQ. */
class Deck(context: Context) {

    var onError: ((String) -> Unit)? = null

    private val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext).build()
    private var equalizer: Equalizer? = null

    /** EQ positions 0..1, index 0 = low, 1 = mid, 2 = high. 0.5 = flat. */
    private val eq = floatArrayOf(0.5f, 0.5f, 0.5f)
    private var cuePreview = false

    var hasTrack = false
        private set
    var trackName = ""
        private set
    var cuePointMs = 0L
        private set
    var tempoPercent = 0f
        private set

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

    val isPlaying: Boolean get() = player.playWhenReady

    val positionMs: Long get() = player.currentPosition.coerceAtLeast(0L)

    val durationMs: Long
        get() {
            val d = player.duration
            return if (d == C.TIME_UNSET || d < 0L) 0L else d
        }

    init {
        // Two decks must not fight over audio focus, so each player ignores it.
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            false,
        )
        player.setHandleAudioBecomingNoisy(true)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) player.pause()
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                attachEq(audioSessionId)
            }

            override fun onPlayerError(error: PlaybackException) {
                onError?.invoke("Cannot play this file: ${error.errorCodeName}")
            }
        })
        attachEq(player.audioSessionId)
        applyVolume()
        applyTempo()
    }

    fun load(uri: Uri, name: String) {
        cuePreview = false
        player.playWhenReady = false
        player.setMediaItem(MediaItem.fromUri(uri))
        player.prepare()
        cuePointMs = 0L
        trackName = name
        hasTrack = true
        applyTempo()
        applyVolume()
    }

    fun togglePlay() {
        if (!hasTrack) return
        cuePreview = false
        if (player.playWhenReady) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0L)
            player.play()
        }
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

    fun setTempoPercent(percent: Float) {
        tempoPercent = percent
        applyTempo()
    }

    /** band: 0 = low, 1 = mid, 2 = high. v: 0..1 with 0.5 flat. */
    fun setEq(band: Int, v: Float) {
        if (band !in 0..2) return
        eq[band] = v.coerceIn(0f, 1f)
        applyEq()
    }

    /** Pick where this deck's sound goes (phone speaker, USB audio, headphones). null = automatic. */
    fun setOutputDevice(device: AudioDeviceInfo?) {
        player.setPreferredAudioDevice(device)
    }

    fun release() {
        try {
            equalizer?.release()
        } catch (e: Exception) {
            // ignore
        }
        equalizer = null
        player.release()
    }

    private fun applyVolume() {
        player.volume = (channel * channel * crossGain).coerceIn(0f, 1f)
    }

    private fun applyTempo() {
        val speed = (1f + tempoPercent / 100f).coerceIn(0.25f, 2f)
        val pitch = if (keylock) 1f else speed
        player.playbackParameters = PlaybackParameters(speed, pitch)
    }

    private fun attachEq(sessionId: Int) {
        try {
            equalizer?.release()
        } catch (e: Exception) {
            // ignore
        }
        equalizer = null
        if (sessionId == C.AUDIO_SESSION_ID_UNSET) return
        try {
            val e = Equalizer(0, sessionId)
            e.setEnabled(true)
            equalizer = e
            applyEq()
        } catch (t: Throwable) {
            // Some devices have no system equalizer; the deck still works without EQ.
            equalizer = null
        }
    }

    private fun applyEq() {
        val e = equalizer ?: return
        try {
            val range = e.bandLevelRange
            val minLevel = range[0].toInt()
            val maxLevel = range[1].toInt()
            for (i in 0 until e.numberOfBands.toInt()) {
                val hz = e.getCenterFreq(i.toShort()) / 1000
                val v = when {
                    hz < 250 -> eq[0]
                    hz < 3000 -> eq[1]
                    else -> eq[2]
                }
                val level = if (v >= 0.5f) {
                    maxLevel * (v - 0.5f) * 2f
                } else {
                    minLevel * (0.5f - v) * 2f
                }
                e.setBandLevel(i.toShort(), level.toInt().toShort())
            }
        } catch (t: Throwable) {
            // ignore
        }
    }
}
