package com.ardi.djbasic

import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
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
    private lateinit var usbHost: UsbMidiHost

    private val ui = Handler(Looper.getMainLooper())
    private var pendingDeck = 0
    private var midiState = ""
    private var lastMidi = ""
    private var messageCount = 0
    private var tickCount = 0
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
            tickCount++
            if (tickCount % 40 == 0) usbHost.scan()
            val status = "$midiState  |  ${usbHost.status}  |  msgs $messageCount  $lastMidi"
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

        binding.btnOut.setOnClickListener { chooseOutput() }
        binding.btnInfo.setOnClickListener { showInfo() }

        midi = MidiController(
            context = this,
            onMessage = { status, d1, d2 -> onMidi(status, d1, d2) },
            onState = { s -> midiState = s },
        )
        usbHost = UsbMidiHost(
            context = this,
            midiHandled = { midi.hasDevices() },
            onMessage = { status, d1, d2 -> onMidi(status, d1, d2) },
        )
        midi.start()
        usbHost.start()

        ui.post(tick)
    }

    override fun onDestroy() {
        ui.removeCallbacks(tick)
        usbHost.stop()
        midi.stop()
        decks.forEach { it.release() }
        super.onDestroy()
    }

    private fun onMidi(status: Int, d1: Int, d2: Int) {
        messageCount++
        lastMidi = String.format(Locale.US, "%02X %02X %02X", status, d1, d2)
        mapper.onMessage(status, d1, d2)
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

    // ---- sound output -------------------------------------------------------------------

    private fun outputDevices(): List<AudioDeviceInfo> {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
    }

    private fun typeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Phone earpiece"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Headphone jack"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB audio"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
        else -> "Other ($type)"
    }

    private fun outputLabel(d: AudioDeviceInfo): String = typeName(d.type) + ": " + d.productName

    private fun chooseOutput() {
        val devs = outputDevices()
        val labels = ArrayList<String>()
        labels.add("Automatic (Android decides)")
        devs.forEach { labels.add(outputLabel(it)) }
        AlertDialog.Builder(this)
            .setTitle("Sound output")
            .setItems(labels.toTypedArray()) { _, which ->
                val dev = if (which == 0) null else devs[which - 1]
                decks.forEach { it.setOutputDevice(dev) }
                Toast.makeText(this, "Sound: " + labels[which], Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    // ---- connection info ----------------------------------------------------------------

    private fun report(): String {
        val sb = StringBuilder()
        sb.append("PHONE: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
            .append(", Android ").append(Build.VERSION.RELEASE).append('\n')
        sb.append("MIDI support: ").append(packageManager.hasSystemFeature(PackageManager.FEATURE_MIDI)).append('\n')
        sb.append("USB host support: ").append(packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)).append("\n\n")
        sb.append("MIDI DEVICES (Android MIDI service)\n").append(midi.describe()).append('\n')
        sb.append("USB DEVICES\n").append(usbHost.describeDevices()).append('\n')
        sb.append("USB DIRECT MODE: ").append(usbHost.status).append("\n\n")
        sb.append("SOUND OUTPUTS\n")
        outputDevices().forEach { sb.append("  ").append(outputLabel(it)).append('\n') }
        sb.append("\nMIDI messages received: ").append(messageCount)
        sb.append("   last: ").append(if (lastMidi.isEmpty()) "-" else lastMidi)
        return sb.toString()
    }

    private fun showInfo() {
        usbHost.retry()
        val tv = TextView(this)
        tv.text = report()
        tv.typeface = Typeface.MONOSPACE
        tv.textSize = 11f
        tv.setTextColor(Color.parseColor("#EAF0FF"))
        tv.setPadding(40, 20, 40, 20)
        tv.setTextIsSelectable(true)
        val sv = ScrollView(this)
        sv.addView(tv)
        AlertDialog.Builder(this)
            .setTitle("Connection info")
            .setView(sv)
            .setPositiveButton("Close", null)
            .show()
    }
}
