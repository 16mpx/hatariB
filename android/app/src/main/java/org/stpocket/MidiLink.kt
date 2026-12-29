package org.stpocket

import android.content.Context
import android.content.pm.PackageManager
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.media.midi.MidiReceiver
import android.os.Handler
import android.os.Looper

/** Connects the ST's MIDI ports to a USB, Bluetooth or virtual MIDI device. */
object MidiLink {
    private lateinit var app: Context
    private var device: MidiDevice? = null
    @Volatile private var out: MidiInputPort? = null
    private val buf = ByteArray(1024)

    fun init(ctx: Context) { app = ctx.applicationContext }
    private val manager: MidiManager? get() =
        if (app.packageManager.hasSystemFeature(PackageManager.FEATURE_MIDI)) app.getSystemService(Context.MIDI_SERVICE) as? MidiManager else null

    private fun name(d: MidiDeviceInfo) = d.properties.getString(MidiDeviceInfo.PROPERTY_NAME) ?: "MIDI device ${d.id}"
    @Suppress("DEPRECATION")
    private fun all() = manager?.devices?.toList() ?: emptyList()
    fun names() = all().map(::name).distinct()

    fun open() {
        val want = Store.str("midi") ?: return
        val info = all().firstOrNull { name(it) == want } ?: return
        manager?.openDevice(info, { d ->
            if (d == null) return@openDevice
            device = d
            // Android names ports from the device's side: its input port is our MIDI OUT
            out = if (info.inputPortCount > 0) d.openInputPort(0) else null
            val inp = if (info.outputPortCount > 0) d.openOutputPort(0) else null
            inp?.connect(object : MidiReceiver() {
                override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) = Native.midiPush(msg, offset, count)
            })
            Native.midiEnable(inp != null, out != null)
        }, Handler(Looper.getMainLooper()))
    }

    fun pump() {
        val o = out ?: return
        while (true) {
            val n = Native.midiPull(buf)
            if (n == 0) return
            runCatching { o.send(buf, 0, n) }
        }
    }

    fun close() {
        Native.midiEnable(false, false)
        out?.runCatching { close() }; out = null
        device?.runCatching { close() }; device = null
    }
}
