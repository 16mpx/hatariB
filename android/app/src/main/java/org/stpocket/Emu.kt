package org.stpocket

import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Owns the emulation thread. The core is only ever touched from there. */
object Emu {
    class DiskBox(val names: List<String>, val a: Int, val b: Int)

    interface Listener {
        fun onFrame() {}
        fun onLeds(bits: Int) {}
        fun onMessage(text: String, error: Boolean) {}
        fun onStopped() {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val jobs = ConcurrentLinkedQueue<() -> Unit>()
    private val lock = Object()
    private var thread: Thread? = null
    @Volatile private var quit = false
    @Volatile private var optionsDirty = false
    @Volatile var listener: Listener? = null
    @Volatile var paused = false; private set
    @Volatile var fast = false; private set
    @Volatile var cpuMhz = 8; private set
    val running get() = thread != null

    /** Files handed to the core, in the order of its disk list. */
    private val loaded = mutableListOf<String>()

    // ---- control, from the UI thread ----

    fun powerOn(a: File?, b: File?, restore: File? = null, more: List<String> = emptyList()) {
        if (thread != null) return
        quit = false; paused = false; fast = false
        jobs.clear()
        thread = Thread(null, { loop(a, b, restore, more) }, "emulation", 16L shl 20).apply { start() }
    }

    /** Stops the machine; the core writes changed floppies on the way out. */
    fun powerOff() {
        val t = thread ?: return
        quit = true
        wake()
        t.join(8000)
    }

    fun pause(on: Boolean) { paused = on; if (on) releaseInput(); wake() }
    fun setFast(on: Boolean) { fast = on; post { Native.setFastForward(on) } }
    fun optionsChanged() { optionsDirty = true; wake() }
    private fun wake() = synchronized(lock) { lock.notifyAll() }

    /** Runs a job on the emulation thread and the result on the UI thread. */
    fun <T> post(job: () -> T, done: (T) -> Unit) { jobs.add { val r = job(); main.post { done(r) } }; wake() }
    fun post(job: () -> Unit) { jobs.add(job); wake() }

    private fun push() {
        Store.pushOptions()
        Store.hardMissing?.let { say("$it can't be reached, so there is no hard disk", true) }
    }

    private fun say(s: String, error: Boolean = false) = main.post { listener?.onMessage(s, error) }

    // ---- input ----

    private val touch = IntArray(4)
    private val hard = IntArray(4)
    fun touchPad(port: Int, bits: Int) { touch[port] = bits; Native.pad(port, bits or hard[port]) }
    fun hardPad(port: Int, bits: Int) { hard[port] = bits; Native.pad(port, bits or touch[port]) }
    private fun releaseInput() { touch.fill(0); hard.fill(0); Native.releaseAll() }

    // ---- emulation thread ----

    private fun loop(a: File?, b: File?, restore: File?, more: List<String>) {
        var audio: Audio? = null
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY)
        try {
            push()
            optionsDirty = false
            loaded.clear()
            MidiLink.open()
            if (!Native.start(a?.path)) { say("The emulator core could not start", true); return }
            a?.let { loaded += it.path }
            if (b != null) insertFile(1, b)
            for (p in more) if (p !in loaded && File(p).exists()) { if (Native.addDisk(p) >= 0) loaded += p }
            if (restore != null) {
                repeat(2) { Native.runFrame(ShortArray(16384)) }
                if (!Native.loadState(readState(restore))) say("That state could not be restored", true)
            }
            audio = Audio()
            val buf = ShortArray(32768)
            var led = -1
            var skip = 0
            while (!quit) {
                while (true) (jobs.poll() ?: break).invoke()
                if (optionsDirty) { optionsDirty = false; push() }
                if (paused) {
                    audio.idle()
                    synchronized(lock) { if (paused && !quit && jobs.isEmpty() && !optionsDirty) lock.wait(500) }
                    continue
                }
                val n = Native.runFrame(buf)
                MidiLink.pump()
                val l = Native.leds()
                if (l != led) { led = l; cpuMhz = Native.cpuMhz(); main.post { listener?.onLeds(l) } }
                Native.takeMessage()?.let { m -> say(m.substring(1), m[0] >= '3') }
                if (fast) {
                    val speed = Store.num("ffspeed", 4)
                    if (++skip >= speed || speed == 0 && skip >= 8) { skip = 0; listener?.onFrame() }
                    audio.fast(speed)
                } else {
                    listener?.onFrame()
                    audio.play(buf, n)
                }
            }
        } catch (t: Throwable) {
            android.util.Log.e("stpocket", "emulation thread", t)
            say("Emulation stopped: ${t.message}", true)
        } finally {
            while (true) (jobs.poll() ?: break).runCatching { invoke() }
            audio?.close()
            Native.stop()
            MidiLink.close()
            thread = null
            main.post { listener?.onStopped() }
        }
    }

    /** Plays each frame with blocking writes, so the sound card clock sets the speed. */
    private class Audio {
        private var rate = 0
        private var track: AudioTrack? = null
        private var next = 0L

        private fun open(r: Int) {
            close()
            rate = r
            track = runCatching {
                val min = AudioTrack.getMinBufferSize(r, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
                val want = maxOf(min, r * 4 * Store.num("latency", 80) / 1000)
                val b = AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    .setAudioFormat(AudioFormat.Builder().setSampleRate(r).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(want)
                if (Build.VERSION.SDK_INT >= 26) b.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                b.build().apply { check(state == AudioTrack.STATE_INITIALIZED) }
            }.getOrNull()
        }

        fun play(buf: ShortArray, n: Int) {
            val r = Native.sampleRate().toInt()
            if (r != rate) open(r)
            val t = track
            if (t == null || n == 0) return pace(1.0)
            t.setVolume(if (Store.flag("mute", false)) 0f else Store.num("volume", 100) / 100f)
            if (t.playState != AudioTrack.PLAYSTATE_PLAYING) t.play()
            if (t.write(buf, 0, n) < 0) { rate = 0; pace(1.0) } else next = System.nanoTime()
        }

        fun fast(speed: Int) { if (speed > 0) pace(1.0 / speed) }

        private fun pace(f: Double) {
            val step = (1e9 / Native.fps().coerceAtLeast(1.0) * f).toLong()
            val now = System.nanoTime()
            next = maxOf(next + step, now - 5 * step)
            val d = next - now
            if (d > 0) Thread.sleep(d / 1_000_000, (d % 1_000_000).toInt())
        }

        fun idle() { track?.let { if (it.playState == AudioTrack.PLAYSTATE_PLAYING) it.pause() } }
        fun close() { track?.runCatching { release() }; track = null; rate = 0 }
    }

    // ---- disks ----

    private fun insertFile(drive: Int, f: File): Boolean {
        val i = Native.addDisk(f.path)
        if (i < 0) return false
        loaded += f.path
        return Native.insert(drive, i)
    }

    private fun box() = DiskBox((0 until Native.diskCount()).map { Native.diskName(it) }, Native.inserted(0), Native.inserted(1))
    fun disks(done: (DiskBox) -> Unit) = post({ box() }, done)
    fun insert(drive: Int, index: Int, done: (DiskBox) -> Unit) = post({ Native.insert(drive, index); box() }, done)
    fun insertNew(drive: Int, f: File, done: (DiskBox) -> Unit) = post({
        // a file that is already in the box is only moved
        val at = (0 until Native.diskCount()).firstOrNull { Native.diskName(it) == f.name }
        if (at != null) Native.insert(drive, at) else insertFile(drive, f)
        box()
    }, done)

    // ---- save states ----

    fun stateFile(slot: Int) = File(Store.states, if (slot == 0) "auto.st8" else "slot$slot.st8")
    private fun side(f: File, e: String) = File(f.path.removeSuffix(".st8") + e)
    fun thumb(slot: Int) = side(stateFile(slot), ".png")
    fun stateTitle(slot: Int): String? = runCatching { JSONObject(side(stateFile(slot), ".json").readText()).getString("title") }.getOrNull()

    private fun readState(f: File) = GZIPInputStream(f.inputStream().buffered(65536)).use { it.readBytes() }

    /** Emulation thread only. */
    private fun writeState(slot: Int): Boolean {
        val d = Native.saveState() ?: return false
        val f = stateFile(slot)
        val tmp = File(f.path + ".part")
        object : GZIPOutputStream(tmp.outputStream(), 65536) { init { def.setLevel(1) } }.use { it.write(d) }
        val names = box()
        val title = Machine.current.name + ", " + (names.names.getOrNull(names.a)?.let { Store.run { it.substringBeforeLast('.') } } ?: "no disk")
        val meta = JSONObject().put("title", title).put("disks", JSONArray(loaded)).put("options", JSONObject().apply { Store.SESSION_KEYS.forEach { put(it, Store.get(it)) } })
        screenshot()?.let { s ->
            Bitmap.createScaledBitmap(s, 240, 150, true).run { thumb(slot).outputStream().use { compress(Bitmap.CompressFormat.PNG, 100, it) } }
        }
        side(f, ".json").writeText(meta.toString())
        return tmp.renameTo(f)
    }

    fun save(slot: Int, done: (Boolean) -> Unit) = post({ runCatching { writeState(slot) }.getOrDefault(false) }, done)

    /**
     * Restores a slot. If it was made with another machine or other disks, the settings are put back and
     * the machine restarts first. Returns through done whether a restart is needed by the caller.
     */
    fun load(slot: Int, done: (Boolean) -> Unit) {
        val f = stateFile(slot)
        val m = runCatching { JSONObject(side(f, ".json").readText()) }.getOrNull() ?: return done(false)
        val o = m.getJSONObject("options")
        val disks = m.getJSONArray("disks").let { a -> (0 until a.length()).map { a.getString(it) } }
        val same = running && Store.SESSION_KEYS.all { o.optString(it) == Store.get(it) } && loaded.containsAll(disks)
        if (same) return post({ runCatching { Native.loadState(readState(f)) }.getOrDefault(false) }, done)
        powerOff()
        Store.prefs.edit().apply { Store.SESSION_KEYS.forEach { if (o.has(it)) putString("o.$it", o.getString(it)) } }.apply()
        val first = disks.firstOrNull()?.let(::File)?.takeIf { it.exists() }
        powerOn(first, null, f, disks)
        done(true)
    }

    fun hasState(slot: Int) = stateFile(slot).exists()
    fun deleteState(slot: Int) { stateFile(slot).delete(); thumb(slot).delete(); side(stateFile(slot), ".json").delete() }

    /** Keeps the session safe when the app leaves the screen; waits briefly so Android cannot kill it half-way. */
    fun autoSave() {
        if (!running) return
        val done = java.util.concurrent.CountDownLatch(1)
        post { runCatching { writeState(0) }; done.countDown() }
        done.await(3, java.util.concurrent.TimeUnit.SECONDS)
    }

    fun screenshot(): Bitmap? {
        val s = Native.frameSize(); val w = s shr 16; val h = s and 0xFFFF
        if (w <= 0 || h <= 0) return null
        val px = IntArray(maxOf(w * h, 2048 * 1024))
        val r = Native.copyFrame(px)
        if (r == 0) return null
        return Bitmap.createBitmap(px, r shr 16, r and 0xFFFF, Bitmap.Config.ARGB_8888)
    }
}
