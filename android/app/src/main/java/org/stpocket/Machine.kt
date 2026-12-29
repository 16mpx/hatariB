package org.stpocket

/** What each emulated computer looks like and what it starts with. Order matches hatarib_machine. */
class Machine(
    val name: String, val badge: String, val spec: String,
    val tos: String, val monitor: String, val memory: String,
    val case: Int, val key: Int, val mod: Int, val fn: Int, val ink: Int,
    /** One-piece computer with the keyboard and the slanted function keys built in. */
    val wedge: Boolean,
) {
    companion object {
        private const val U192 = "<etos192uk>"
        private const val U1024 = "<etos1024k>"
        val ALL = listOf(
            Machine("ST", "1040ST", "68000 at 8 MHz, 1985", U192, "1", "1024",
                0xFFD3CFC2.toInt(), 0xFFE6E2D7.toInt(), 0xFFBDB8AB.toInt(), 0xFFC6C1B4.toInt(), 0xFF4A3B30.toInt(), true),
            Machine("Mega ST", "MEGA ST", "68000 at 8 MHz with blitter, 1987", U192, "1", "2048",
                0xFFCFCBBE.toInt(), 0xFFE3DFD4.toInt(), 0xFFB8B3A6.toInt(), 0xFFB8B3A6.toInt(), 0xFF463A30.toInt(), false),
            Machine("STE", "1040STE", "68000 at 8 MHz, 4096 colours, DMA sound, 1989", U1024, "1", "1024",
                0xFFD7D4C9.toInt(), 0xFFEAE7DD.toInt(), 0xFFC2BEB2.toInt(), 0xFFCAC6BA.toInt(), 0xFF43382F.toInt(), true),
            Machine("Mega STE", "MEGA STE", "68000 at 16 MHz with cache, 1991", U1024, "1", "4096",
                0xFFBFBEB8.toInt(), 0xFFDEDDD6.toInt(), 0xFFA9A8A1.toInt(), 0xFFA9A8A1.toInt(), 0xFF35332F.toInt(), false),
            Machine("TT", "TT030", "68030 at 32 MHz with FPU, 1990", U1024, "2", "4096",
                0xFFC8C6BE.toInt(), 0xFFE0DED6.toInt(), 0xFFAEACA4.toInt(), 0xFFAEACA4.toInt(), 0xFF36332E.toInt(), false),
            Machine("Falcon", "FALCON030", "68030 at 16 MHz with DSP, 1992", U1024, "2", "4096",
                0xFFC9C8C3.toInt(), 0xFF5A5B5E.toInt(), 0xFF47484B.toInt(), 0xFF4E4F53.toInt(), 0xFFECEAE4.toInt(), true),
        )
        val current get() = ALL[Store.machine.coerceIn(0, 5)]
    }
}
