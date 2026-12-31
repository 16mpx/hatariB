package org.stpocket

import android.os.Bundle
import android.widget.LinearLayout
import android.widget.Switch
import org.stpocket.Ui.add
import org.stpocket.Ui.toast

/** Every option the core reports, by its own categories, plus the app's settings. */
class OptionsActivity : BaseActivity() {
    private var cat: String? = null

    override fun onCreate(s: Bundle?) { super.onCreate(s); cat = s?.getString("cat"); build() }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); o.putString("cat", cat) }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (cat != null) { cat = null; build() } else @Suppress("DEPRECATION") super.onBackPressed() }

    private fun build() {
        when (val c = cat) {
            null -> top()
            "app" -> appPage()
            "about" -> about()
            else -> corePage(c)
        }
    }

    private fun top() {
        val col = Ui.page(this, "Settings")
        fun go(k: String, t: String, s: String, i: Int) = col.add(Ui.row(this, t, s, i) { cat = k; build() }, 8)
        go("app", "Picture, sound and touch", "Filters, scaling, joystick size, MIDI, IPF support", R.drawable.ic_settings)
        val icons = mapOf("system" to R.drawable.ic_chip, "input" to R.drawable.ic_keyboard, "video" to R.drawable.ic_monitor, "audio" to R.drawable.ic_sound, "advanced" to R.drawable.ic_settings)
        Store.categories.forEach { go(it.key, if (Store.isOwnPage(it.key)) "${it.title} (${Machine.current.name})" else it.title, it.info.replace("Input pad", "Button mapping for pad").replace(" customization", ""), icons[it.key] ?: R.drawable.ic_joystick) }
        go("about", "About and licences", "hatariB, Hatari, EmuTOS", R.drawable.ic_help)
    }

    private fun corePage(c: String) {
        val col = Ui.page(this, Store.categories.first { it.key == c }.title)
        val own = Store.isOwnPage(c)
        col.add(Ui.text(this, if (own) "These settings belong to the ${Machine.current.name}. The other machines keep their own." else "These settings are the same for every machine.", 14f, Ui.SOFT))
        for (o in Store.options(c)) {
            val now = Store.get(o.key)
            val restart = o.info.startsWith("Causes restart!!")
            val note = o.info.removePrefix("Causes restart!!").trim().replace(" system/hatarib/", " the app").replace("system/hatarib/", "the app").replace("Retropad", "Pad")
                .replace("RetroArch logs", "Android log").replace("retropad", "pad")
            val label = (o.values.firstOrNull { it.first == now }?.second ?: now)
            val sub = (if (restart) "Restarts the machine. " else "") + note
            val title = o.title.replace("Retropad", "Pad")
            if (o.values.map { it.first } == listOf("0", "1") && o.values.map { it.second } == listOf("Off", "On")) toggle(col, title, sub, now == "1") { Store.set(o.key, if (it) "1" else "0") }
            else col.add(Ui.row(this, "$title: $label", sub) {
                Ui.pick(this, title, o.values.map { it.second }, o.values.indexOfFirst { it.first == now }) { i -> Store.set(o.key, o.values[i].first); keep { build() } }
            }, 8)
        }
        col.add(Ui.button(this, "Reset this page") { Ui.confirm(this, "Reset this page?", if (own) "All options on this page go back to their defaults for the ${Machine.current.name}." else "All options on this page go back to their defaults.", "Reset") { Store.resetOptions(c); build() } }, 16)
    }

    /** Rebuilds without losing the scroll position. */
    private fun keep(f: () -> Unit) {
        fun sv() = ((findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as? LinearLayout)?.getChildAt(1))
        val y = sv()?.scrollY ?: 0
        f()
        sv()?.let { v -> v.post { v.scrollTo(0, y) } }
    }

    private fun toggle(col: LinearLayout, title: String, sub: String?, on: Boolean, set: (Boolean) -> Unit) {
        val sw = Switch(this).apply { isChecked = on; isClickable = false; isFocusable = false }
        val r = Ui.row(this, title, sub) { sw.isChecked = !sw.isChecked; set(sw.isChecked) }
        r.addView(sw)
        r.contentDescription = title
        col.add(r, 8)
    }

    private fun appPage() {
        val col = Ui.page(this, "Picture, sound and touch")
        fun list(title: String, key: String, def: Int, items: List<Pair<Int, String>>, sub: String? = null) {
            val now = Store.num(key, def)
            col.add(Ui.row(this, "$title: ${items.firstOrNull { it.first == now }?.second ?: now}", sub) {
                Ui.pick(this, title, items.map { it.second }, items.indexOfFirst { it.first == now }) { Store.put(key, items[it].first); if (key == "orientation") recreate() else keep { build() } }
            }, 8)
        }
        fun flag(title: String, key: String, def: Boolean, sub: String?) = toggle(col, title, sub, Store.flag(key, def)) { Store.put(key, it) }
        fun head(s: String) = col.add(Ui.text(this, s, 15f, Ui.SOFT, true), 18)

        head("Picture")
        list("Filter", "filter", 0, listOf(0 to "Sharp", 1 to "Smooth", 2 to "Pixels", 3 to "Monitor scanlines", 4 to "Curved monitor"))
        list("Scaling", "scale", 0, listOf(0 to "Fit", 1 to "Whole multiples", 2 to "4:3", 3 to "Stretch"), "Fit uses the pixel shape chosen under Video, Pixel Aspect Ratio.")
        list("Orientation", "orientation", 0, listOf(0 to "Follow the device", 1 to "Portrait", 2 to "Landscape"))
        head("Sound")
        flag("Mute", "mute", false, null)
        list("Volume", "volume", 100, (10 downTo 1).map { it * 10 to "${it * 10}%" })
        list("Sound buffer", "latency", 80, listOf(40, 60, 80, 120, 160, 240).map { it to "$it ms" }, "Raise it if the sound crackles. Applies at the next power on.")
        head("Touch controls")
        list("Direction control", "dpad", 0, listOf(0 to "Joystick", 1 to "Four-direction pad"), "You can also switch with STICK and ARROWS next to the joystick.")
        flag("Four directions only", "fourway", false, "Turns off diagonals on the four-direction pad. When this is off, press between two arrows for a diagonal.")
        list("Joystick size", "joysize", 100, listOf(70, 85, 100, 115, 130, 150).map { it to "$it%" })
        list("Overlay strength", "overlay", 55, listOf(25, 40, 55, 70, 85, 100).map { it to "$it%" }, "How solid the joystick or pad looks over the picture in landscape.")
        flag("Left-handed controls", "lefty", false, "Puts the stick or pad on the right and the fire button on the left.")
        flag("Show all pad buttons", "padbuttons", false, "Adds X, Y, L1 to R3, Select and Start above the joystick, labelled with what they are mapped to.")
        list("Touch mouse speed", "touchspeed", 100, listOf(50, 75, 100, 125, 150, 200).map { it to "$it%" })
        flag("Vibrate on touch", "haptic", true, null)
        flag("Key click", "click", false, "Plays the Android key sound. The ST has its own click too.")
        head("Running")
        list("Fast forward", "ffspeed", 4, listOf(2 to "2x", 4 to "4x", 8 to "8x", 0 to "As fast as possible"))
        flag("Keep my session", "autosave", true, "Saves the machine when you leave the app, so Continue brings it back.")
        head("Connections")
        val midi = MidiLink.names()
        col.add(Ui.row(this, "MIDI: ${Store.str("midi") ?: "Not connected"}", "Sends the ST's MIDI ports to a USB, Bluetooth or software instrument. Applies at the next power on.") {
            val l = listOf("Not connected") + midi
            if (midi.isEmpty()) toast("No MIDI device found")
            else Ui.pick(this, "MIDI device", l, l.indexOf(Store.str("midi")).coerceAtLeast(0)) { Store.put("midi", if (it == 0) null else l[it]); keep { build() } }
        }, 8)
        val caps = java.io.File(Store.system, "capsimg.so")
        col.add(Ui.row(this, "IPF and CTR disks: ${if (caps.exists()) "ready" else "need a library"}", "These formats need capsimg.so 5.1 for Android from the Software Preservation Society, which its licence does not let this app include. Tap to add the file for ${android.os.Build.SUPPORTED_ABIS[0]}.") {
            pickFiles { u ->
                val d = u.firstOrNull()?.let { x -> runCatching { contentResolver.openInputStream(x)!!.use { it.readBytes() } }.getOrNull() } ?: return@pickFiles
                val bits = if (android.os.Process.is64Bit()) 2 else 1
                if (d.size < 64 || d[0] != 0x7F.toByte() || d[1] != 'E'.code.toByte() || d[4].toInt() != bits) toast("That file is not a ${if (bits == 2) 64 else 32}-bit Android library")
                else { caps.writeBytes(d); toast("IPF support added. It is used from the next power on."); keep { build() } }
            }
        }, 8)
    }

    private fun about() {
        val col = Ui.page(this, "About and licences")
        fun para(s: String) = col.add(Ui.text(this, s, 15f), 10)
        para("ST Pocket is an Android front end for hatariB by Brad Smith, which is built on the Hatari emulator by Thomas Huth, Nicolas Pomarede and many others.")
        para("The app and the emulator are free software under the GNU General Public License, version 2. The full source, with the changes made to hatariB, is at github.com/16mpx/hatariB.")
        para("EmuTOS is the free operating system by the EmuTOS development team, also under the GPL. zlib is by Jean-loup Gailly and Mark Adler.")
        para("This app is not connected with Atari. Machine names are only used to say what is emulated.")
        col.add(Ui.text(this, runCatching { assets.open("LICENSE.txt").bufferedReader().readText() }.getOrDefault(""), 11f, Ui.SOFT).apply { typeface = android.graphics.Typeface.MONOSPACE }, 20)
    }
}
