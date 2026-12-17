package com.ardi.djbasic

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.ardi.djbasic.databinding.ActivityMainBinding
import java.util.Locale
import kotlin.math.min

class MainActivity : ComponentActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var decks: List<Deck>
    private lateinit var controllers: List<DeckController>
    private lateinit var midi: MidiController

    private val ui = Handler(Looper.getMainLooper())
    private var pendingDeck = 0
    private var midiState = ""
    private var lastMidi = ""
    private var shownStatus = ""

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) loadTrack(pendingDeck, uri)
    }

    private val actions = object : MidiMapper.Actions {
        override fun play(deck: Int) {
            decks.getOrNull(deck)?.togglePlay()
        }

        override fun cue(deck: Int, down: Boolean) {
            val d = decks.getOrNull(deck) ?: return
            if (down) d.cuePressed() else d.cueReleased()
        }

        override fun load(deck: Int) {
            requestLoad(deck)
        }

        override fun tempo(deck: Int, fader: Float) {
            controllers.getOrNull(deck)?.setTempoFader(fader, true)
        }

        override fun volume(deck: Int, v: Float) {
            controllers.getOrNull(deck)?.setVolume(v, true)
        }

        override fun eq(deck: Int, band: Int, v: Float) {
            controllers.getOrNull(deck)?.setEq(band, v, true)
        }

        override fun crossfader(v: Float) {
            setCrossfader(v, true)
        }
    }

    private val mapper = MidiMapper(actions)

    private val tick = object : Runnable {
        override fun run() {
            controllers.forEach { it.refresh() }
            val status = if (lastMidi.isEmpty()) midiState else "$midiState    last: $lastMidi"
            if (status != shownStatus) {
                shownStatus = status
                binding.midiStatus.text = status
            }
            ui.postDelayed(this, 50L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        decks = listOf(Deck(this), Deck(this))
        decks.forEach { d -> d.onError = { msg -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show() } }

        controllers = listOf(
            DeckController(decks[0], binding.deckA, getColor(R.color.deck_a)) { requestLoad(0) },
            DeckController(decks[1], binding.deckB, getColor(R.color.deck_b)) { requestLoad(1) },
        )

        binding.crossfader.vertical = false
        binding.crossfader.accent = Color.WHITE
        binding.crossfader.detentCenter = true
        binding.crossfader.value = 0.5f
        binding.crossfader.onChange = { v -> setCrossfader(v, false) }
        setCrossfader(0.5f, false)

        midi = MidiController(
            context = this,
            onMessage = { status, d1, d2 ->
                lastMidi = String.format(Locale.US, "%02X %02X %02X", status, d1, d2)
                mapper.onMessage(status, d1, d2)
            },
            onState = { s -> midiState = s },
        )
        midi.start()

        ui.post(tick)
    }

    override fun onDestroy() {
        ui.removeCallbacks(tick)
        midi.stop()
        decks.forEach { it.release() }
        super.onDestroy()
    }

    private fun requestLoad(deck: Int) {
        pendingDeck = deck
        picker.launch(arrayOf("audio/*"))
    }

    private fun loadTrack(deck: Int, uri: Uri) {
        decks[deck].load(uri, displayName(uri))
    }

    /** Crossfader: 0 = all A, 1 = all B. Both decks at full volume in the middle. */
    private fun setCrossfader(v: Float, updateView: Boolean) {
        if (updateView) binding.crossfader.value = v
        decks[0].crossGain = min(1f, (1f - v) * 2f)
        decks[1].crossGain = min(1f, v * 2f)
    }

    private fun displayName(uri: Uri): String {
        var name: String? = null
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0)
            }
        } catch (e: Exception) {
            // fall back to the URI
        }
        return (name ?: uri.lastPathSegment ?: "Track").substringBeforeLast('.')
    }
}
