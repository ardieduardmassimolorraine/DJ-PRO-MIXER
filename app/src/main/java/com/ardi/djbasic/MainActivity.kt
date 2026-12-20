package com.ardi.djbasic

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.ardi.djbasic.databinding.ActivityMainBinding
import com.ardi.djbasic.audio.FxBank
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class MainActivity : ComponentActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var decks: List<Deck>
    private lateinit var controllers: List<DeckController>
    private lateinit var library: LibraryController
    private lateinit var sampler: Sampler
    private lateinit var midi: MidiController
    private lateinit var usbHost: UsbMidiHost
    private lateinit var fxController: FxController
    private lateinit var learn: MidiLearn
    private lateinit var stages: List<StageController>
    private var themeShown = 0
    private val monitor = Monitor()
    private val bank = FxBank()
    private var crossValue = 0.5f
    private var learnTouchBlocked = false

    private var pendingDeck = 0
    private var midiState = ""
    private var lastMidi = ""
    private var messageCount = 0
    private var frameCount = 0
    private var shownStatus = ""

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            loadTrack(pendingDeck, uri, displayName(uri))
            library.hide()
        }
    }

    private val folderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: Exception) {
                // the folder still works for this run
            }
            library.addFolder(uri)
        }
    }

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) library.refresh()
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

        override fun sync(deck: Int) {
            controllers.getOrNull(deck)?.syncPressed()
        }

        override fun pad(deck: Int, index: Int, down: Boolean) {
            controllers.getOrNull(deck)?.padEvent(index, down)
        }

        override fun jog(deck: Int, delta: Int) {
            decks.getOrNull(deck)?.jog(delta)
        }

        override fun tempo(deck: Int, fader: Float) {
            controllers.getOrNull(deck)?.setTempoFader(fader, true, true)
        }

        override fun volume(deck: Int, v: Float) {
            controllers.getOrNull(deck)?.setVolume(v, true)
        }

        override fun trim(deck: Int, v: Float) {
            controllers.getOrNull(deck)?.setTrim(v, true)
        }

        override fun filter(deck: Int, v: Float) {
            controllers.getOrNull(deck)?.setFilter(v, true)
        }

        override fun eq(deck: Int, band: Int, v: Float) {
            controllers.getOrNull(deck)?.setEq(band, v, true)
        }

        override fun crossfader(v: Float) {
            setCrossfader(v, true)
        }
    }

    private val mapper = MidiMapper(actions)

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (themeShown == 0) {
                controllers[0].refresh(binding.waveA)
                controllers[1].refresh(binding.waveB)
            } else {
                stages.forEach { it.refresh() }
            }
            frameCount++
            if (frameCount % 120 == 0) usbHost.scan()
            val status = "$midiState  |  ${usbHost.status}  |  msgs $messageCount  $lastMidi"
            if (status != shownStatus) {
                shownStatus = status
                binding.midiStatus.text = status
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.init(this)
        applyKeepScreenOn()
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        monitor.hpMix = Prefs.hpMix
        monitor.hpVol = Prefs.hpVol
        learn = MidiLearn()
        decks = listOf(Deck(this, monitor, 0, bank), Deck(this, monitor, 1, bank))
        decks.forEach { d -> d.onError = { msg -> Toast.makeText(this, msg, Toast.LENGTH_LONG).show() } }
        sampler = Sampler()

        val colorA = getColor(R.color.deck_a)
        val colorB = getColor(R.color.deck_b)
        controllers = listOf(
            DeckController(decks[0], { decks[1] }, binding.deckA, binding.stripA, sampler, colorA, "A") { requestLoad(0) },
            DeckController(decks[1], { decks[0] }, binding.deckB, binding.stripB, sampler, colorB, "B") { requestLoad(1) },
        )
        stages = listOf(
            StageController(decks[0], { decks[1] }, binding.stage.stageA, colorA, "A", { requestLoad(0) }, { controllers[0].syncPressed() }),
            StageController(decks[1], { decks[0] }, binding.stage.stageB, colorB, "B", { requestLoad(1) }, { controllers[1].syncPressed() }),
        )
        binding.waveA.deck = decks[0]
        binding.waveA.accent = colorA
        binding.waveB.deck = decks[1]
        binding.waveB.accent = colorB

        val xf = binding.bottom.crossfader
        xf.vertical = false
        xf.accent = Color.WHITE
        xf.detentCenter = true
        xf.value = 0.5f
        xf.onChange = { v -> setCrossfader(v, false) }
        setCrossfader(0.5f, false)

        binding.knobMaster.detent = false
        binding.knobMaster.accent = Color.WHITE
        binding.knobMaster.value = 0.85f
        binding.knobMaster.onChange = { v -> setMaster(v) }
        setMaster(0.85f)

        library = LibraryController(
            context = this,
            ui = binding.library,
            onLoad = { deck, track ->
                loadTrack(deck, track.uri, track.title)
                library.hide()
            },
            onFiles = { picker.launch(arrayOf("audio/*")) },
            needPermission = {
                val p = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
                permission.launch(p)
            },
            onAddFolder = { folderPicker.launch(null) },
        )

        binding.btnLib.setOnClickListener { library.show() }
        binding.btnMenu.setOnClickListener { showMenu() }
        binding.btnQuant.setOnClickListener { setQuantize(!Prefs.quantize) }
        binding.stage.stLib.setOnClickListener { library.show() }
        binding.stage.stMenu.setOnClickListener { showMenu() }
        binding.stage.stQuant.setOnClickListener { setQuantize(!Prefs.quantize) }
        setQuantize(Prefs.quantize)
        binding.learnDone.setOnClickListener { stopLearn() }

        fxController = FxController(binding.bottom, bank, monitor, decks, sampler)
        controllers[0].register(learn, "A", "DECK A")
        controllers[1].register(learn, "B", "DECK B")
        fxController.register(learn)
        learn.addValue("master", "MASTER LEVEL", binding.knobMaster) {
            binding.knobMaster.value = it
            setMaster(it)
        }
        learn.addValue("xfader", "CROSSFADER", binding.bottom.crossfader) { setCrossfader(it, true) }
        learn.onStatus = { binding.learnText.text = it }

        applyZoom()
        applyTheme(Prefs.theme)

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

        Choreographer.getInstance().postFrameCallback(frame)
    }

    override fun onDestroy() {
        Choreographer.getInstance().removeFrameCallback(frame)
        usbHost.stop()
        midi.stop()
        sampler.release()
        decks.forEach { it.release() }
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (learn.learning) stopLearn() else if (library.isVisible) library.hide() else super.onBackPressed()
    }

    private fun onMidi(status: Int, d1: Int, d2: Int) {
        messageCount++
        lastMidi = String.format(Locale.US, "%02X %02X %02X", status, d1, d2)
        if (learn.handle(status, d1, d2)) return
        mapper.onMessage(status, d1, d2)
    }

    private fun requestLoad(deck: Int) {
        pendingDeck = deck
        library.show(deck)
    }

    private fun loadTrack(deck: Int, uri: Uri, name: String) {
        decks[deck].load(uri, name)
        pendingDeck = deck
    }

    /** Crossfader: 0 = all A, 1 = all B. The curve is a setting. */
    private fun setCrossfader(v: Float, updateView: Boolean) {
        crossValue = v
        if (updateView) binding.bottom.crossfader.value = v
        val a: Float
        val b: Float
        when (Prefs.curve) {
            1 -> {
                a = cos(v * PI / 2.0).toFloat()
                b = sin(v * PI / 2.0).toFloat()
            }

            2 -> {
                a = min(1f, (1f - v) / 0.03f)
                b = min(1f, v / 0.03f)
            }

            else -> {
                a = min(1f, (1f - v) * 2f)
                b = min(1f, v * 2f)
            }
        }
        decks[0].crossGain = a
        decks[1].crossGain = b
    }

    private fun setMaster(v: Float) {
        decks.forEach { it.master = v }
        sampler.volume = v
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

    // ---- menu, learn, settings ------------------------------------------------------------

    private fun applyKeepScreenOn() {
        if (Prefs.keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun applyZoom() {
        binding.waveA.windowMs = Prefs.zoomMs
        binding.waveB.windowMs = Prefs.zoomMs
        binding.stage.stageA.stWave.windowMs = Prefs.zoomMs
        binding.stage.stageB.stWave.windowMs = Prefs.zoomMs
    }

    private fun setQuantize(on: Boolean) {
        Prefs.quantize = on
        Ui.style(binding.btnQuant, on, getColor(R.color.fx))
        Ui.style(binding.stage.stQuant, on, getColor(R.color.fx))
    }

    /** 0 = classic mixer, 1 = big waveforms, 2 = big discs. */
    private fun applyTheme(theme: Int) {
        themeShown = theme
        val stage = binding.stage.root
        binding.mainContent.visibility = if (theme == 0) View.VISIBLE else View.GONE
        stage.visibility = if (theme == 0) View.GONE else View.VISIBLE
        if (theme == 0) return
        val discs = theme == 2
        val lay = binding.stage.stageDecks
        lay.orientation = if (discs) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val gap = (4 * resources.displayMetrics.density).toInt()
        for ((i, v) in listOf(binding.stage.stageA.root, binding.stage.stageB.root).withIndex()) {
            val lp = LinearLayout.LayoutParams(
                if (discs) 0 else LinearLayout.LayoutParams.MATCH_PARENT,
                if (discs) LinearLayout.LayoutParams.MATCH_PARENT else 0,
                1f,
            )
            if (i == 1) {
                if (discs) lp.marginStart = gap else lp.topMargin = gap
            }
            v.layoutParams = lp
        }
        stages.forEach { it.setTheme(theme) }
    }

    private fun startLearn() {
        if (themeShown != 0) applyTheme(0)
        learn.start()
        binding.learnBar.visibility = View.VISIBLE
    }

    private fun stopLearn() {
        learn.stop()
        binding.learnBar.visibility = View.GONE
        if (Prefs.theme != 0) applyTheme(Prefs.theme)
        Toast.makeText(this, "MIDI learn saved (" + learn.bindingCount + " controls)", Toast.LENGTH_SHORT).show()
    }

    private fun inside(v: View, x: Float, y: Float): Boolean {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return x >= loc[0] && x <= loc[0] + v.width && y >= loc[1] && y <= loc[1] + v.height
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (learn.learning) {
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                if (inside(binding.learnBar, ev.rawX, ev.rawY)) {
                    learnTouchBlocked = false
                } else {
                    learnTouchBlocked = true
                    learn.select(learn.hit(ev.rawX.toInt(), ev.rawY.toInt()))
                }
            }
            if (learnTouchBlocked) return true
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun showMenu() {
        val d = resources.displayMetrics.density
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding((18 * d).toInt(), (8 * d).toInt(), (18 * d).toInt(), (8 * d).toInt())
        var dlg: AlertDialog? = null

        fun switchRow(label: String, checked: Boolean, change: (Boolean) -> Unit) {
            val sw = Switch(this)
            sw.text = label
            sw.isChecked = checked
            sw.textSize = 13f
            sw.setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
            sw.setOnCheckedChangeListener { _, c -> change(c) }
            col.addView(sw)
        }

        fun buttonRow(label: String, click: (Button) -> Unit) {
            val b = Button(this)
            b.text = label
            b.isAllCaps = false
            b.setOnClickListener { click(b) }
            col.addView(b)
        }

        val themeNames = arrayOf("Classic mixer", "Big waveforms", "Big discs")
        buttonRow("Theme: " + themeNames[Prefs.theme]) { b ->
            Prefs.theme = (Prefs.theme + 1) % 3
            applyTheme(Prefs.theme)
            b.text = "Theme: " + themeNames[Prefs.theme]
        }
        switchRow("Quantize: snap cues and loops to the beat", Prefs.quantize) { setQuantize(it) }
        val loopNames = arrayOf("1/2 beat", "1 beat", "2 beats", "4 beats", "8 beats", "16 beats")
        buttonRow("Auto loop length: " + loopNames[Prefs.autoLoop]) { b ->
            Prefs.autoLoop = (Prefs.autoLoop + 1) % loopNames.size
            b.text = "Auto loop length: " + loopNames[Prefs.autoLoop]
        }
        switchRow("Keep screen on", Prefs.keepScreenOn) {
            Prefs.keepScreenOn = it
            applyKeepScreenOn()
        }
        val zoomNames = arrayOf("4 s", "7 s", "12 s")
        buttonRow("Waveform zoom: " + zoomNames[Prefs.zoom]) { b ->
            Prefs.zoom = (Prefs.zoom + 1) % 3
            applyZoom()
            b.text = "Waveform zoom: " + zoomNames[Prefs.zoom]
        }
        val curveNames = arrayOf("smooth", "equal power", "sharp cut (scratch)")
        buttonRow("Crossfader curve: " + curveNames[Prefs.curve]) { b ->
            Prefs.curve = (Prefs.curve + 1) % 3
            setCrossfader(crossValue, false)
            b.text = "Crossfader curve: " + curveNames[Prefs.curve]
        }
        buttonRow("Sound output...") {
            dlg?.dismiss()
            chooseOutput()
        }
        buttonRow("MIDI learn: map any control to your controller") {
            dlg?.dismiss()
            startLearn()
        }
        buttonRow("Reset learned MIDI (" + learn.bindingCount + ")") { b ->
            learn.clearAll()
            b.text = "Reset learned MIDI (0)"
        }
        buttonRow("Connection info") {
            dlg?.dismiss()
            showInfo()
        }

        val sv = ScrollView(this)
        sv.addView(col)
        dlg = AlertDialog.Builder(this)
            .setTitle("Menu")
            .setView(sv)
            .setPositiveButton("Close", null)
            .create()
        dlg?.show()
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
                sampler.setOutputDevice(dev)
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
