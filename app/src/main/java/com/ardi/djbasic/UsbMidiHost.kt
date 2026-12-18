package com.ardi.djbasic

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat

/**
 * Fallback for phones whose Android MIDI service does not expose the USB controller.
 * Talks to the controller directly over USB host: asks permission, claims the MIDI
 * interface and reads USB-MIDI packets from its bulk IN endpoint.
 */
class UsbMidiHost(
    private val context: Context,
    private val midiHandled: () -> Boolean,
    private val onMessage: (status: Int, data1: Int, data2: Int) -> Unit,
) {
    private class Found(val itf: UsbInterface, val input: UsbEndpoint)

    private val usb = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val main = Handler(Looper.getMainLooper())
    private val asked = HashSet<Int>()

    @Volatile
    private var running = false
    private var connection: UsbDeviceConnection? = null
    private var claimed: UsbInterface? = null
    private var currentId = -1
    private var registered = false

    var status = "USB: scanning"
        private set

    val active: Boolean get() = connection != null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            val dev = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            when (intent.action) {
                ACTION_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (dev != null && granted) {
                        open(dev)
                    } else {
                        status = "USB: permission denied"
                    }
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    if (dev != null && dev.deviceId == currentId) close()
                }
            }
        }
    }

    fun start() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        registered = true
        scan()
    }

    fun stop() {
        if (registered) {
            try {
                context.unregisterReceiver(receiver)
            } catch (e: Exception) {
                // ignore
            }
            registered = false
        }
        close()
    }

    /** Forget earlier permission refusals and look again. */
    fun retry() {
        asked.clear()
        scan()
    }

    fun scan() {
        if (connection != null) return
        if (midiHandled()) {
            status = "USB: not needed (Android MIDI works)"
            return
        }
        var sawMidi = false
        for (dev in usb.deviceList.values) {
            if (find(dev) == null) continue
            sawMidi = true
            if (usb.hasPermission(dev)) {
                open(dev)
                return
            }
            if (asked.add(dev.deviceId)) {
                status = "USB: asking permission - tap Allow"
                usb.requestPermission(dev, permissionIntent())
                return
            }
        }
        if (!sawMidi) status = "USB: no MIDI device found"
    }

    fun describeDevices(): String {
        val list = usb.deviceList.values
        if (list.isEmpty()) return "  none - the phone sees no USB device at all\n"
        val sb = StringBuilder()
        for (dev in list) {
            sb.append(
                String.format(
                    "  %s  %04X:%04X  permission=%s\n",
                    nameOf(dev), dev.vendorId, dev.productId, usb.hasPermission(dev),
                ),
            )
            for (i in 0 until dev.interfaceCount) {
                val itf = dev.getInterface(i)
                sb.append(
                    String.format(
                        "    if%d alt%d class=%d sub=%d endpoints=%d\n",
                        itf.id, itf.alternateSetting, itf.interfaceClass, itf.interfaceSubclass, itf.endpointCount,
                    ),
                )
            }
            sb.append("    MIDI interface found: ").append(find(dev) != null).append('\n')
        }
        return sb.toString()
    }

    private fun permissionIntent(): PendingIntent {
        val i = Intent(ACTION_PERMISSION).setPackage(context.packageName)
        return PendingIntent.getBroadcast(context, 0, i, PendingIntent.FLAG_MUTABLE)
    }

    private fun nameOf(dev: UsbDevice): String {
        val n = try {
            dev.productName
        } catch (e: Exception) {
            null
        }
        return n ?: dev.deviceName
    }

    private fun find(dev: UsbDevice): Found? {
        var fallback: Found? = null
        for (i in 0 until dev.interfaceCount) {
            val itf = dev.getInterface(i)
            var input: UsbEndpoint? = null
            for (e in 0 until itf.endpointCount) {
                val ep = itf.getEndpoint(e)
                if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK && ep.direction == UsbConstants.USB_DIR_IN) {
                    input = ep
                    break
                }
            }
            if (input == null) continue
            if (itf.interfaceClass == UsbConstants.USB_CLASS_AUDIO && itf.interfaceSubclass == 3) {
                return Found(itf, input)
            }
            if (itf.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC && fallback == null) {
                fallback = Found(itf, input)
            }
        }
        return fallback
    }

    private fun open(dev: UsbDevice) {
        if (connection != null) return
        val f = find(dev)
        if (f == null) {
            status = "USB: no MIDI interface on this device"
            return
        }
        val conn = try {
            usb.openDevice(dev)
        } catch (e: Exception) {
            null
        }
        if (conn == null) {
            status = "USB: could not open device"
            return
        }
        if (!conn.claimInterface(f.itf, true)) {
            conn.close()
            status = "USB: could not claim MIDI interface"
            return
        }
        conn.setInterface(f.itf)
        connection = conn
        claimed = f.itf
        currentId = dev.deviceId
        running = true
        status = "USB: connected " + nameOf(dev)
        val t = Thread { readLoop(conn, f.input) }
        t.isDaemon = true
        t.start()
    }

    private fun close() {
        running = false
        val conn = connection
        val itf = claimed
        connection = null
        claimed = null
        currentId = -1
        if (conn != null) {
            try {
                if (itf != null) conn.releaseInterface(itf)
                conn.close()
            } catch (e: Exception) {
                // ignore
            }
            status = "USB: disconnected"
        }
    }

    private fun readLoop(conn: UsbDeviceConnection, ep: UsbEndpoint) {
        val buf = ByteArray(maxOf(ep.maxPacketSize, 64))
        while (running) {
            val n = conn.bulkTransfer(ep, buf, buf.size, 100)
            if (n <= 0) {
                try {
                    Thread.sleep(5)
                } catch (e: InterruptedException) {
                    return
                }
                continue
            }
            var i = 0
            while (i + 3 < n) {
                val cin = buf[i].toInt() and 0x0F
                val b1 = buf[i + 1].toInt() and 0xFF
                val b2 = buf[i + 2].toInt() and 0x7F
                val b3 = buf[i + 3].toInt() and 0x7F
                when (cin) {
                    0x8, 0x9, 0xA, 0xB, 0xE -> main.post { onMessage(b1, b2, b3) }
                    0xC, 0xD -> main.post { onMessage(b1, b2, 0) }
                }
                i += 4
            }
        }
    }

    companion object {
        private const val ACTION_PERMISSION = "com.ardi.djbasic.USB_PERMISSION"
    }
}
