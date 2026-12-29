package org.stpocket

/** JNI bridge to front.c. Lifecycle, state and disk calls belong on the emulation thread. */
object Native {
    init { System.loadLibrary("stfront") }

    @JvmStatic external fun setDirs(system: String, save: String)
    @JvmStatic external fun setOption(key: String, value: String)
    @JvmStatic external fun queryOptions(): String?
    @JvmStatic external fun start(content: String?): Boolean
    @JvmStatic external fun stop()
    @JvmStatic external fun runFrame(audio: ShortArray): Int
    @JvmStatic external fun fps(): Double
    @JvmStatic external fun sampleRate(): Double
    @JvmStatic external fun setFastForward(on: Boolean)
    @JvmStatic external fun reset(cold: Boolean)
    @JvmStatic external fun cycleCpu()
    @JvmStatic external fun cpuMhz(): Int
    @JvmStatic external fun leds(): Int
    @JvmStatic external fun takeMessage(): String?
    @JvmStatic external fun saveState(): ByteArray?
    @JvmStatic external fun loadState(data: ByteArray): Boolean
    @JvmStatic external fun diskCount(): Int
    @JvmStatic external fun diskName(index: Int): String
    @JvmStatic external fun inserted(drive: Int): Int
    @JvmStatic external fun addDisk(path: String): Int
    @JvmStatic external fun insert(drive: Int, index: Int): Boolean
    @JvmStatic external fun key(code: Int, down: Boolean)
    @JvmStatic external fun pad(port: Int, bits: Int)
    @JvmStatic external fun axis(port: Int, axis: Int, value: Int)
    @JvmStatic external fun mouseMove(dx: Int, dy: Int)
    @JvmStatic external fun mouseButtons(bits: Int)
    @JvmStatic external fun releaseAll()
    @JvmStatic external fun midiEnable(input: Boolean, output: Boolean)
    @JvmStatic external fun midiPush(data: ByteArray, offset: Int, count: Int)
    @JvmStatic external fun midiPull(out: ByteArray): Int
    @JvmStatic external fun frameSize(): Int
    @JvmStatic external fun copyFrame(out: IntArray): Int
    @JvmStatic external fun glInit()
    @JvmStatic external fun glDraw(w: Int, h: Int, filter: Int, scale: Int)
    @JvmStatic external fun aspect(): Float
}

/** libretro joypad bit positions and the key codes used outside the keyboard table. */
object Pad {
    const val B = 0; const val Y = 1; const val SELECT = 2; const val START = 3
    const val UP = 4; const val DOWN = 5; const val LEFT = 6; const val RIGHT = 7
    const val A = 8; const val X = 9; const val L1 = 10; const val R1 = 11
    const val L2 = 12; const val R2 = 13; const val L3 = 14; const val R3 = 15
}
