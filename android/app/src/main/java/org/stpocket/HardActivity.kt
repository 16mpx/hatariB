package org.stpocket

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.LinearLayout
import org.stpocket.Ui.add
import org.stpocket.Ui.dp
import org.stpocket.Ui.toast

/** Hard disks: images and folders, each either used where it is or copied into the app. */
class HardActivity : BaseActivity() {
    override fun onCreate(s: Bundle?) { super.onCreate(s); build() }

    private fun build() {
        val col = Ui.page(this, "Hard disk of the ${Machine.current.name}")
        val now = Store.get("hatarib_hardimg")
        fun entry(title: String, sub: String?, value: String, icon: Int, select: () -> Unit, remove: (() -> Unit)?) {
            val on = value == now
            val row = Ui.row(this, title, sub, if (on) R.drawable.ic_check else icon) { select(); build() }
            if (on) row.background = Ui.plate(this, 0xFFF4F0E6.toInt(), 8, Ui.INK)
            if (remove != null) row.addView(Ui.icon(this, R.drawable.ic_trash, "Remove $title", Ui.SOFT) { remove() }, LinearLayout.LayoutParams(dp(48), dp(48)))
            col.add(row, 8)
        }
        entry("None", null, "<none>", R.drawable.ic_hard, { Store.selectHard(null) }, null)
        for (l in Store.links()) entry(l.name, "On ${l.place}, used where it is" + if (l.tree) "\nFolder as drive C" else "", l.value, if (l.tree) R.drawable.ic_folder else R.drawable.ic_hard, { Store.selectHard(l) }) {
            Ui.confirm(this, "Remove ${l.name} from the list?", "The original on the ${l.place} is not deleted.", "Remove") { Store.unlink(l); build() }
        }
        for (f in Store.hardList()) entry(f.name, "Copied into the app" + if (f.isDirectory) "\nFolder as drive C" else ", ${(f.length() + 524288) / 1048576} MB", "hatarib/${f.name}", if (f.isDirectory) R.drawable.ic_folder else R.drawable.ic_hard, { Store.selectHard(f) }) {
            Ui.confirm(this, "Delete the copy of ${f.name}?", "The copy inside this app is deleted, with everything the Atari saved on it. Your original stays where it is.", "Delete") {
                Store.forgetEverywhere("hatarib_hardimg", "hatarib/${f.name}")
                Ui.busy(this, "Deleting\u2026", { f.deleteRecursively() }) { build() }
            }
        }
        col.add(Ui.button(this, "Add a disk image", R.drawable.ic_plus) { addImage() }, 16)
        col.add(Ui.button(this, "Add a folder as drive C", R.drawable.ic_plus) { addFolder() }, 8)
        val wp = Store.opt("hatarib_hard_readonly")
        col.add(Ui.row(this, "Write protection", when (Store.get(wp.key)) {
            "0" -> "Off. Atari programs can change the hard disk"
            "1" -> "On. Nothing on the hard disk can change"
            else -> Store.label(wp.key)
        }) { Ui.pick(this, "Write protection", wp.values.map { it.second }, wp.values.indexOfFirst { it.first == Store.get(wp.key) }) { Store.set(wp.key, wp.values[it].first); build() } }, 16)
    }

    private fun addImage() = launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")) { r ->
        val u = r.data ?: return@launch
        val n = Store.nameOf(u)
        if (Store.hardType(n) == null) Ui.tell(this, "$n is not a hard disk image", "The name has to end in ACSI, AHD, VHD, HD, SCSI, SHD or IDE.")
        else ask(n, u, false, r.flags) {
            Ui.busy(this, "Copying $n\u2026", { Store.copyIn(u, Store.roms) }) { c -> c.onSuccess { Store.selectHard(it) }.onFailure { toast("The image could not be copied") }; build() }
        }
    }

    private fun addFolder() = launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)) { r ->
        val u = r.data ?: return@launch
        ask(Store.treeName(u), u, true, r.flags) {
            Ui.busy(this, "Copying the folder\u2026", { Store.importFolder(u) }) { c -> c.onSuccess { (f, n) -> Store.selectHard(f); toast("$n files copied") }.onFailure { toast("The folder could not be copied") }; build() }
        }
    }

    private fun ask(name: String, u: Uri, tree: Boolean, flags: Int, copy: () -> Unit) = Ui.choose(this, name, listOf(
        Triple("Use it where it is", "Takes no extra space. If you turn write protection off, the Atari changes your original. An SD card has to stay in the device.") {
            Ui.busy(this, "Opening $name\u2026", { Store.link(u, tree, flags) }) { r ->
                val l = r.getOrNull()
                if (l != null) { Store.selectHard(l); build() }
                else Ui.tell(this, "$name can't be used where it is", "This storage only allows copying. Add it again and choose Copy it into the app.")
            }
        },
        Triple("Copy it into the app", "Takes extra space on the device. Your original never changes, and you can take the card out.", copy)))
}
