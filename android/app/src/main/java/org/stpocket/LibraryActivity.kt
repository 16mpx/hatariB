package org.stpocket

import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import org.stpocket.Ui.add
import org.stpocket.Ui.dp
import org.stpocket.Ui.toast
import java.io.File

/** Floppy images. With "pick" set it returns one file for a drive, otherwise it manages the collection. */
class LibraryActivity : BaseActivity() {
    private val pick by lazy { intent.getStringExtra("pick") }
    private val chosen = LinkedHashSet<String>()
    private var choosing = false

    override fun onCreate(s: Bundle?) { super.onCreate(s); build() }

    private fun build() {
        val col = Ui.page(this, pick?.let { "Disk for $it" } ?: "Disk library")
        val row = LinearLayout(this)
        if (choosing) {
            row.addView(Ui.button(this, "Make set (${chosen.size})", 0, true) { makeSet() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            row.addView(Ui.button(this, "Cancel") { choosing = false; chosen.clear(); build() }, LinearLayout.LayoutParams(0, -2, 1f))
        } else {
            row.addView(Ui.button(this, "Add disks", R.drawable.ic_plus, true) { add() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
            row.addView(Ui.button(this, "Blank disk", R.drawable.ic_disk) {
                Ui.ask(this, "Name for the blank disk", "My disk", "Create") { Store.newBlankDisk(it); build() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        col.add(row)
        val list = Store.diskList()
        if (choosing) col.add(Ui.text(this, "Tap the disks of one game in order. The set loads them together, so you can swap them while playing.", 14f, Ui.SOFT), 8)
        else {
            col.add(Ui.text(this, "ST, MSA, DIM, STX, IPF, CTR, M3U and ZIP. Disks a program writes to are kept as a changed copy; the image you added stays as it was.", 14f, Ui.SOFT), 8)
            if (pick == null && list.size > 1) col.add(Ui.button(this, "Make a multi-disk set") { choosing = true; build() }, 8)
        }
        for (f in list) {
            val type = Store.ext(f.name).uppercase()
            val sub = "$type, ${f.length() / 1024} KB" + if (Store.savedCopy(f) != null) ". Has a changed copy" else ""
            val at = chosen.indexOf(f.name)
            val r = Ui.row(this, f.nameWithoutExtension, sub, if (at >= 0) R.drawable.ic_check else if (type.startsWith("M3U")) R.drawable.ic_folder else R.drawable.ic_disk) {
                when {
                    choosing -> { if (!type.startsWith("M3U") && !type.startsWith("Z")) { if (!chosen.remove(f.name)) chosen += f.name; build() } else toast("Sets and ZIP files cannot go inside another set") }
                    pick != null -> { setResult(RESULT_OK, Intent().putExtra("file", f.name)); finish() }
                    else -> options(f)
                }
            }
            if (!choosing) r.addView(Ui.icon(this, R.drawable.ic_more, "More for ${f.name}", Ui.SOFT) { options(f) }, LinearLayout.LayoutParams(dp(48), dp(48)))
            col.add(r, 8)
        }
    }

    private fun options(f: File) {
        val saved = Store.savedCopy(f)
        val items = mutableListOf<Pair<String, () -> Unit>>()
        if (pick == null) {
            items += "Put in drive A of the ${Machine.current.name}" to { Store.setDrive("driveA", f.name); toast("Drive A: ${f.name}") }
            items += "Put in drive B of the ${Machine.current.name}" to { Store.setDrive("driveB", f.name); toast("Drive B: ${f.name}") }
            if (!Emu.running) items += "Start now" to { Store.setDrive("driveA", f.name); startActivity(Intent(this, EmuActivity::class.java)) }
        }
        items += "Export" to { export(f) }
        if (saved != null) {
            items += "Export changed copy" to { export(saved) }
            items += "Undo all changes" to { Ui.confirm(this, "Undo all changes?", "The changed copy of ${f.name} is deleted, including anything saved on it.", "Delete copy") { saved.delete(); build() } }
        }
        items += "Rename" to {
            Ui.ask(this, "Rename", f.nameWithoutExtension, "Rename") { n ->
                val clean = n.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                val to = File(f.parentFile, "$clean.${f.extension}")
                if (to.exists()) toast("That name is taken")
                else if (f.renameTo(to)) {
                    // the core finds a changed copy by name, so it has to follow
                    saved?.renameTo(File(saved.parentFile, "$clean.${saved.extension}"))
                    Store.renamed(f.name, to.name)
                }
                build()
            }
        }
        items += "Delete" to { Ui.confirm(this, "Delete ${f.name}?", "The disk and its changed copy are removed from this app.", "Delete") { f.delete(); saved?.delete(); build() } }
        Ui.menu(this, f.name, items)
    }

    private fun export(f: File) = launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream").putExtra(Intent.EXTRA_TITLE, f.name)) { r ->
        Ui.busy(this, "Exporting\u2026", { Store.copyOut(f, r.data!!) }) { toast(if (it.isSuccess) "Exported ${f.name}" else "The export failed") }
    }

    private fun makeSet() {
        if (chosen.size < 2) return toast("Choose at least two disks")
        val first = chosen.first().substringBeforeLast('.').replace(Regex("(?i)[ _-]*(\\(?dis[ck] ?(1|a).*)$"), "").ifBlank { "Game" }
        Ui.ask(this, "Name for the set", first, "Create") { n ->
            Store.makeSet(n, chosen.map { File(Store.disks, it) }); choosing = false; chosen.clear(); build()
        }
    }

    private fun add() = pickFiles { uris ->
        Ui.busy(this, "Adding\u2026", {
            val bad = mutableListOf<String>(); var n = 0; var hard = 0
            for (u in uris) {
                val name = Store.nameOf(u)
                when {
                    Store.isFloppy(name) -> { Store.copyIn(u, Store.disks); n++ }
                    Store.hardType(name) != null -> { Store.copyIn(u, Store.roms); hard++ }
                    else -> bad += name
                }
            }
            Triple(n, hard, bad)
        }) { r ->
            r.onSuccess { (n, hard, bad) ->
                toast(listOfNotNull(if (n > 0) "Added $n ${if (n == 1) "disk" else "disks"}" else null, if (hard > 0) "Added $hard hard disk image(s), choose them under Hard disk" else null,
                    if (bad.isNotEmpty()) "Not a disk image: ${bad.joinToString()}" else null).joinToString("\n"))
            }.onFailure { toast("The files could not be read") }
            build()
        }
    }
}
