package com.ardi.djbasic

import android.view.View

/**
 * MIDI learn. Every on-screen control registers itself here. In learn mode you tap a control on the
 * screen, then press or turn something on your controller, and that message is bound to the control.
 * Bindings are stored in the settings and checked before the built-in DDJ-SB3 map.
 */
class MidiLearn {

    class Ctl(
        val id: String,
        val label: String,
        val view: View,
        val button: ((Boolean) -> Unit)?,
        val value: ((Float) -> Unit)?,
    )

    val controls = LinkedHashMap<String, Ctl>()
    private val map = HashMap<Int, String>()

    var learning = false
        private set
    var target: Ctl? = null
        private set
    var onStatus: ((String) -> Unit)? = null

    init {
        load()
    }

    fun addButton(id: String, label: String, view: View, handler: (Boolean) -> Unit) {
        controls[id] = Ctl(id, label, view, handler, null)
    }

    fun addValue(id: String, label: String, view: View, handler: (Float) -> Unit) {
        controls[id] = Ctl(id, label, view, null, handler)
    }

    val bindingCount: Int get() = map.size

    fun start() {
        learning = true
        select(null)
        onStatus?.invoke("MIDI LEARN: tap a control on screen, then press or turn it on your controller")
    }

    fun stop() {
        learning = false
        select(null)
    }

    fun select(c: Ctl?) {
        target?.view?.alpha = 1f
        target = c
        if (c != null) {
            c.view.alpha = 0.4f
            onStatus?.invoke("Selected: ${c.label}  -  now press or turn the control on your controller")
        }
    }

    /** The smallest registered, visible control under a screen point. */
    fun hit(x: Int, y: Int): Ctl? {
        var best: Ctl? = null
        var bestArea = Long.MAX_VALUE
        val loc = IntArray(2)
        for (c in controls.values) {
            val v = c.view
            if (!v.isShown) continue
            v.getLocationOnScreen(loc)
            if (x >= loc[0] && x <= loc[0] + v.width && y >= loc[1] && y <= loc[1] + v.height) {
                val area = v.width.toLong() * v.height
                if (area < bestArea) {
                    bestArea = area
                    best = c
                }
            }
        }
        return best
    }

    fun clearAll() {
        map.clear()
        save()
    }

    private fun key(status: Int, d1: Int): Int {
        var t = status and 0xF0
        if (t == 0x80) t = 0x90
        return (t shl 16) or ((status and 0x0F) shl 8) or d1
    }

    /** Returns true if the message was consumed (learned, or bound to a control). */
    fun handle(status: Int, d1: Int, d2: Int): Boolean {
        val type = status and 0xF0
        if (type != 0x80 && type != 0x90 && type != 0xB0) return false
        val isCc = type == 0xB0

        if (learning) {
            val t = target ?: return true
            if (t.value != null && !isCc) {
                onStatus?.invoke("${t.label} is a knob or fader - move one on the controller")
                return true
            }
            val released = if (isCc) d2 == 0 else (type == 0x80 || d2 == 0)
            if (released) return true
            val k = key(status, d1)
            val it = map.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (e.value == t.id || e.key == k) it.remove()
            }
            map[k] = t.id
            save()
            val name = if (isCc) "CC" else "NOTE"
            val msg = "Learned: ${t.label}  =  $name ${d1.toString(16).uppercase()} ch ${(status and 0x0F) + 1}"
            select(null)
            onStatus?.invoke("$msg   -   tap the next control")
            return true
        }

        val id = map[key(status, d1)] ?: return false
        val c = controls[id] ?: return false
        val b = c.button
        val v = c.value
        if (b != null) {
            val down = if (isCc) d2 >= 64 else (type == 0x90 && d2 > 0)
            b(down)
        } else if (v != null && isCc) {
            v(d2 / 127f)
        }
        return true
    }

    private fun save() {
        val sb = StringBuilder()
        for ((k, id) in map) sb.append(k).append(':').append(id).append(';')
        Prefs.store?.edit()?.putString("midi_map", sb.toString())?.apply()
    }

    private fun load() {
        val raw = Prefs.store?.getString("midi_map", "") ?: ""
        for (part in raw.split(';')) {
            val i = part.indexOf(':')
            if (i <= 0) continue
            val k = part.substring(0, i).toIntOrNull() ?: continue
            map[k] = part.substring(i + 1)
        }
    }
}
