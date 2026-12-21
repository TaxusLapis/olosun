package io.github.taxuslapis.olosun

import android.content.Context
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiManager
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper

/**
 * Picks the notes out of a MIDI byte stream: [note] gets velocity 0 for a release. Handles running
 * status and messages cut in two; real-time bytes may arrive anywhere.
 */
class MidiParser(private val note: (pitch: Int, velocity: Int) -> Unit) {
    private var status = 0
    private var first = -1

    fun feed(data: ByteArray, offset: Int, count: Int) {
        for (i in offset until offset + count) {
            val b = data[i].toInt() and 0xff
            if (b >= 0xf8) continue // clock and friends
            if (b >= 0x80) {
                status = if (b < 0xf0) b else 0 // system messages end the running status
                first = -1
                continue
            }
            val kind = status and 0xf0
            if (kind == 0 || kind == 0xc0 || kind == 0xd0) continue // one data byte, no notes
            if (first < 0) {
                first = b
                continue
            }
            if (kind == 0x90) note(first, b)
            if (kind == 0x80) note(first, 0)
            first = -1
        }
    }
}

/** Listens to every MIDI device that sends, as long as the app runs; [note] comes on the main thread. */
class MidiInput(context: Context, private val note: (pitch: Int, velocity: Int) -> Unit) {
    private val manager = context.getSystemService(MidiManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val open = HashMap<Int, MidiDevice>()
    private val held = HashSet<Int>()

    private val callback = object : MidiManager.DeviceCallback() {
        override fun onDeviceAdded(info: MidiDeviceInfo) = connect(info)
        override fun onDeviceRemoved(info: MidiDeviceInfo) {
            open.remove(info.id)?.close()
            // a keyboard pulled out cannot send its releases any more
            held.toList().forEach { received(it, 0) }
        }
    }

    init {
        manager?.let { m ->
            m.registerDeviceCallback(callback, handler)
            @Suppress("DEPRECATION") // the replacement needs Android 13
            m.devices.forEach(::connect)
        }
    }

    private fun received(pitch: Int, velocity: Int) {
        if (velocity > 0) held += pitch else held -= pitch
        note(pitch, velocity)
    }

    private fun connect(info: MidiDeviceInfo) {
        if (info.outputPortCount == 0 || info.id in open) return
        manager?.openDevice(info, { device ->
            if (device == null || info.id in open) return@openDevice
            open[info.id] = device
            val parser = MidiParser { pitch, velocity -> handler.post { received(pitch, velocity) } }
            device.openOutputPort(0)?.connect(object : MidiReceiver() {
                override fun onSend(data: ByteArray, offset: Int, count: Int, timestamp: Long) = parser.feed(data, offset, count)
            })
        }, handler)
    }

    fun close() {
        manager?.unregisterDeviceCallback(callback)
        open.values.forEach { it.close() }
        open.clear()
    }
}
