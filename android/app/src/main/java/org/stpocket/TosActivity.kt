package org.stpocket

import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import org.stpocket.Ui.add
import org.stpocket.Ui.dp
import org.stpocket.Ui.toast

/** TOS ROMs: the three built-in EmuTOS images plus any number of imported ones. */
class TosActivity : BaseActivity() {
    override fun onCreate(s: Bundle?) { super.onCreate(s); build() }

    private fun build() {
        val col = Ui.page(this, "TOS")
        col.add(Ui.button(this, "Add TOS images", R.drawable.ic_plus, true) { add() })
        col.add(Ui.text(this, "Pick one or more .img, .rom, .bin or .tos files, or ZIP files that hold them. Atari's own TOS is not included with the app.", 14f, Ui.SOFT), 8)
        val now = Store.get("hatarib_tos")
        for (t in Store.tosList()) {
            val fits = Store.machine in t.machines
            val row = Ui.row(this, t.title, t.detail + if (fits) "" else "\nNot made for the ${Machine.current.name}", if (t.value == now) R.drawable.ic_check else R.drawable.ic_chip) {
                Store.set("hatarib_tos", t.value); build()
            }
            if (t.value == now) row.background = Ui.plate(this, 0xFFF4F0E6.toInt(), 8, Ui.INK)
            if (t.file != null) row.addView(Ui.icon(this, R.drawable.ic_trash, "Remove ${t.title}", Ui.SOFT) {
                Ui.confirm(this, "Remove ${t.title}?", "The copy inside this app is deleted. Your original file stays where it is.", "Remove") {
                    t.file.delete()
                    if (t.value == now) Store.set("hatarib_tos", Machine.current.tos)
                    build()
                }
            }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { gravity = Gravity.CENTER_VERTICAL })
            col.add(row, 8)
        }
    }

    private fun add() = pickFiles { u ->
        Ui.busy(this, "Reading\u2026", { Store.importTos(u) }) { r ->
            val (ok, bad) = r.getOrDefault(emptyList<String>() to listOf("The file"))
            val only = ok.singleOrNull()?.let { n -> Store.tosList().firstOrNull { it.value == "hatarib/$n" } }
            if (only != null && Store.machine in only.machines) Store.set("hatarib_tos", only.value)
            toast(listOfNotNull(if (ok.isNotEmpty()) "Added ${ok.joinToString()}" else null, if (bad.isNotEmpty()) "Not a TOS image: ${bad.joinToString()}" else null).joinToString("\n"))
            build()
        }
    }
}
