package com.ardi.djbasic

import android.content.Context
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper

/**
 * Opens every USB/BLE MIDI device that sends data (your DDJ-SB3 included) and
 * forwards channel messages to [onMessage] on the main thread.
 */
class MidiController(
    context: Context,
    private val onMessage: (status: Int, data1: Int, data2: Int) -> Unit,
    private val onState: (String) -> Unit,
) {
    private class Opened(val device: MidiDevice, val port: MidiOutputPort, val name: String)

    private val manager = context.getSystemService(Context.MIDI_SERVICE) as? MidiManager
    private val main = Handler(Looper.getMainLooper())
    private val opened = HashMap<Int, Opened>()
    private val opening = HashSet<Int>()

    private val receiver = object : MidiReceiver() {
        override fun onSend(data: ByteArray, offset: Int, count: Int, timestamp: Long) {
            var i = offset
            val end = offset + count
            while (i < end) {
                val status = data[i].toInt() and 0xFF
                // skip data bytes without a status, system messages, sysex and realtime
                if (status < 0x80 || status >= 0xF0) {
                    i++
                    continue
                }
                val type = status and 0xF0
                val len = if (type == 0xC0 || type == 0xD0) 1 else 2
                if (i + len >= end) break
                val d1 = data[i + 1].toInt() and 0x7F
                val d2 = if (len == 2) data[i + 2].toInt() and 0x7F else 0
                main.post { onMessage(status, d1, d2) }
                i += 1 + len
            }
        }
    }

    private val callback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(device: MidiDeviceInfo) {
            openDevice(device)
        }

        override fun onDeviceRemoved(device: MidiDeviceInfo) {
            closeDevice(device.id)
        }
    }

    @Suppress("DEPRECATION")
    fun start() {
        val m = manager
        if (m == null) {
            onState("MIDI not supported on this phone")
            return
        }
        m.registerDeviceCallback(callback, main)
        for (info in m.devices) openDevice(info)
        publishState()
    }

    fun stop() {
        manager?.unregisterDeviceCallback(callback)
        for (id in opened.keys.toList()) closeDevice(id)
    }

    private fun openDevice(info: MidiDeviceInfo) {
        val m = manager ?: return
        val id = info.id
        if (info.outputPortCount < 1 || opened.containsKey(id) || !opening.add(id)) return
        val name = info.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "MIDI device"
        m.openDevice(info, MidiManager.OnDeviceOpenedListener { dev ->
            opening.remove(id)
            if (dev == null) {
                onState("Could not open $name")
                return@OnDeviceOpenedListener
            }
            val port = dev.openOutputPort(0)
            if (port == null) {
                dev.close()
                return@OnDeviceOpenedListener
            }
            port.connect(receiver)
            opened[id] = Opened(dev, port, name)
            publishState()
        }, main)
    }

    private fun closeDevice(id: Int) {
        opening.remove(id)
        val o = opened.remove(id)
        if (o != null) {
            try {
                o.port.disconnect(receiver)
                o.port.close()
                o.device.close()
            } catch (e: Exception) {
                // ignore
            }
        }
        publishState()
    }

    fun hasDevices(): Boolean = opened.isNotEmpty()

    /** Everything Android's MIDI service reports, for the INFO screen. */
    @Suppress("DEPRECATION")
    fun describe(): String {
        val m = manager ?: return "  this phone has no MIDI service\n"
        val all = m.devices
        if (all.isEmpty()) return "  none - Android exposes no MIDI device\n"
        val sb = StringBuilder()
        for (info in all) {
            val name = info.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "MIDI device"
            val type = when (info.type) {
                MidiDeviceInfo.TYPE_USB -> "USB"
                MidiDeviceInfo.TYPE_BLUETOOTH -> "Bluetooth"
                else -> "virtual"
            }
            sb.append(
                String.format(
                    "  %s (%s)  sends=%d receives=%d  opened=%s\n",
                    name, type, info.outputPortCount, info.inputPortCount, opened.containsKey(info.id),
                ),
            )
        }
        return sb.toString()
    }

    private fun publishState() {
        if (opened.isEmpty()) {
            onState("MIDI: no device")
        } else {
            onState("MIDI: " + opened.values.joinToString { it.name })
        }
    }
}
