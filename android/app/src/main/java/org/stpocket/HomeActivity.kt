package org.stpocket

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.stpocket.Ui.add
import org.stpocket.Ui.dp
import org.stpocket.Ui.toast
import java.io.File
import kotlin.math.abs
import kotlin.math.min

/** First screen: choose a machine, its TOS and its disks, and switch it on. */
class HomeActivity : BaseActivity() {
    override fun onResume() { super.onResume(); build() }

    private fun build() {
        val m = Machine.current
        val land = resources.displayMetrics.run { widthPixels > heightPixels }
        val root = LinearLayout(this).apply { orientation = if (land) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL; setBackgroundColor(Ui.CASE) }

        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val picture = MachineView(this) { step -> Store.setMachine((Store.machine + step + 6) % 6); build() }
        val picH = if (land) 0 else min((resources.displayMetrics.widthPixels * 0.60f).toInt(), dp(330))
        left.addView(picture, LinearLayout.LayoutParams(-1, picH, if (land) 1f else 0f))
        left.add(Ui.text(this, m.name, 27f, bold = true).apply { gravity = Gravity.CENTER })
        left.add(Ui.text(this, m.spec, 14f, Ui.SOFT).apply { gravity = Gravity.CENTER; setPadding(dp(16), 0, dp(16), dp(8)) })
        val chips = LinearLayout(this).apply { setPadding(dp(10), 0, dp(10), 0) }
        Machine.ALL.forEachIndexed { i, x ->
            val on = i == Store.machine
            chips.addView(TextView(this).apply {
                text = x.name; textSize = 14f; setTextColor(if (on) 0xFFFBF6EC.toInt() else Ui.INK); gravity = Gravity.CENTER
                background = Ui.plate(this@HomeActivity, if (on) Ui.DARK else Ui.PLATE, 6, if (on) 0 else Ui.LINE)
                setPadding(dp(13), 0, dp(13), 0)
                setOnClickListener { Store.setMachine(i); build() }
            }, LinearLayout.LayoutParams(-2, dp(40)).apply { marginEnd = dp(6) })
        }
        left.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; addView(chips)
            post { chips.getChildAt(Store.machine)?.let { c -> scrollTo(c.left + c.width / 2 - width / 2, 0) } }
        }, LinearLayout.LayoutParams(-2, dp(48)))

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(10), dp(14), dp(16)) }
        if (Emu.hasState(0)) {
            val r = Ui.row(this, "Continue", Emu.stateTitle(0)) { start(true) }
            BitmapFactory.decodeFile(Emu.thumb(0).path)?.let { b -> r.addView(ImageView(this).apply { setImageBitmap(b) }, 0, LinearLayout.LayoutParams(dp(80), dp(50)).apply { marginEnd = dp(12) }) }
            col.add(r)
        }
        val tos = Store.get("hatarib_tos")
        val info = Store.tosList().firstOrNull { it.value == tos }
        val fits = info == null || Store.machine in info.machines
        col.add(Ui.row(this, "TOS", (info?.title ?: "Missing") + if (fits) "" else "\nMade for another machine, it may not start on the ${m.name}", R.drawable.ic_chip) { startActivity(Intent(this, TosActivity::class.java)) }, 8)
        for ((k, n) in listOf("driveA" to "Drive A", "driveB" to "Drive B")) {
            val f = Store.str(k)?.takeIf { File(Store.disks, it).exists() }
            val row = Ui.row(this, n, f ?: "Empty", R.drawable.ic_disk) {
                launch(Intent(this, LibraryActivity::class.java).putExtra("pick", n)) { r -> Store.put(k, r.getStringExtra("file")); build() }
            }
            if (f != null) row.addView(Ui.icon(this, R.drawable.ic_eject, "Eject $n", Ui.SOFT) { Store.put(k, null); build() }, LinearLayout.LayoutParams(dp(48), dp(48)))
            col.add(row, 8)
        }
        col.add(Ui.row(this, "Hard disk", if (Store.get("hatarib_hardimg") == "<none>") "None" else Store.label("hatarib_hardimg") + ", " + Store.label("hatarib_hardtype"), R.drawable.ic_hard) { hard() }, 8)
        val two = LinearLayout(this)
        two.addView(Ui.row(this, "Memory", Store.label("hatarib_memory")) { choose("hatarib_memory") }, LinearLayout.LayoutParams(0, -1, 0.8f).apply { marginEnd = dp(8) })
        two.addView(Ui.row(this, "Monitor", Store.label("hatarib_monitor").substringBefore(" High").substringBefore(" Low")) { choose("hatarib_monitor") }, LinearLayout.LayoutParams(0, -1, 1f))
        col.add(two, 8)
        val more = LinearLayout(this)
        more.addView(Ui.button(this, "Disk library", R.drawable.ic_folder) { startActivity(Intent(this, LibraryActivity::class.java)) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        more.addView(Ui.button(this, "Settings", R.drawable.ic_settings) { startActivity(Intent(this, OptionsActivity::class.java)) }, LinearLayout.LayoutParams(0, -2, 1f))
        col.add(more, 8)

        val power = Ui.button(this, "Power on", R.drawable.ic_power, true) { start(false) }
        fun foot(c: LinearLayout) = c.addView(FrameLayout(this).apply { setPadding(dp(14), dp(8), dp(14), dp(12)); addView(power, -1, dp(54)) })
        if (land) {
            foot(left)
            root.addView(left, LinearLayout.LayoutParams(0, -1, 1f))
            root.addView(ScrollView(this).apply { addView(col) }, LinearLayout.LayoutParams(0, -1, 1f))
        } else {
            val inner = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; add(left); addView(col, LinearLayout.LayoutParams(min(resources.displayMetrics.widthPixels, dp(640)), -2)) }
            root.addView(ScrollView(this).apply { addView(inner) }, LinearLayout.LayoutParams(-1, 0, 1f))
            foot(root)
        }
        setContentView(root)
        Ui.insets(root)
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); build() }

    private fun start(resume: Boolean) = startActivity(Intent(this, EmuActivity::class.java).putExtra("resume", resume))

    private fun choose(key: String) {
        val o = Store.opt(key)
        Ui.pick(this, o.title, o.values.map { it.second }, o.values.indexOfFirst { it.first == Store.get(key) }) { Store.set(key, o.values[it].first); build() }
    }

    private fun hard() {
        val l = Store.hardList()
        val now = Store.get("hatarib_hardimg").removePrefix("hatarib/")
        val items = listOf("None") + l.map { it.name + if (it.isDirectory) "  (folder drive)" else "" } + listOf("Add a disk image file\u2026", "Add a folder as drive C\u2026")
        Ui.pick(this, "Hard disk", items, l.indexOfFirst { it.name == now } + 1) { i ->
            when {
                i == 0 -> { Store.selectHard(null); build() }
                i <= l.size -> { Store.selectHard(l[i - 1]); build() }
                i == l.size + 1 -> pickFiles { u ->
                    val uri = u.firstOrNull() ?: return@pickFiles
                    val n = Store.nameOf(uri)
                    if (Store.hardType(n) == null) toast("$n is not a hard disk image. Use ACSI, AHD, VHD, HD, SCSI, SHD or IDE.")
                    else Ui.busy(this, "Copying $n\u2026", { Store.copyIn(uri, Store.roms) }) { r -> r.onSuccess { Store.selectHard(it) }.onFailure { toast("The image could not be copied") }; build() }
                }
                else -> launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)) { d ->
                    Ui.busy(this, "Copying the folder\u2026", { Store.importFolder(d.data!!) }) { r ->
                        r.onSuccess { (f, n) -> Store.selectHard(f); toast("$n files copied. Writes are blocked until you turn off Hard Disk Write Protect in Settings, System.") }.onFailure { toast("The folder could not be copied") }
                        build()
                    }
                }
            }
        }
    }
}

/** Picture of the selected computer, drawn from the same keycaps as the live keyboard. Swipe to change machine. */
@SuppressLint("ViewConstructor")
class MachineView(ctx: Context, private val swipe: (Int) -> Unit) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val m = Machine.current
    private val art = KeyArt(m)
    private var x0 = 0f
    init { contentDescription = "${m.name}. Swipe to change machine" }

    private fun plastic(c: Canvas, r: RectF, rad: Float, top: Float = 0.10f, bottom: Float = -0.08f) {
        p.color = 0xFF000000.toInt()
        p.shader = LinearGradient(0f, r.top, 0f, r.bottom, KeyArt.shade(m.case, top), KeyArt.shade(m.case, bottom), Shader.TileMode.CLAMP)
        c.drawRoundRect(r, rad, rad, p); p.shader = null
    }

    private fun shadow(c: Canvas, r: RectF, u: Float) {
        for (i in 3 downTo 1) { p.color = 0x14000000; c.drawRoundRect(r.left - i * u * 0.05f, r.top + u * 0.3f, r.right + i * u * 0.05f, r.bottom + i * u * 0.14f, u * 0.5f, u * 0.5f, p) }
    }

    private fun keyboard(c: Canvas, x: Float, y: Float, u: Float) {
        val map = KeyLegends.maps[Store.int("hatarib_osk_layout").coerceIn(0, KeyLegends.maps.size - 1)]
        val sx = x + (KeyLayout.MAIN_W + 0.35f) * u
        val g = 0.12f * u
        art.well(c, RectF(x - g, y + u - g, x + KeyLayout.MAIN_W * u + g, y + 6 * u + g), u)
        art.well(c, RectF(sx - g, y + u - g, sx + 3 * u + g, y + 4 * u + g), u)
        art.well(c, RectF(sx + 3.4f * u - g, y + u - g, sx + 7.4f * u + g, y + 6 * u + g), u)
        fun put(ks: List<Key>, ox: Float, oy: Float) = ks.forEach { art.key(c, it, RectF(ox + it.x * u, oy + it.y * u, ox + (it.x + it.w) * u, oy + (it.y + it.h) * u), u, u, map, false) }
        put(KeyLayout.main(map.containsKey(60)), x, y)
        put(KeyLayout.side(), sx, y + u)
    }

    private fun badge(c: Canvas, s: String, x: Float, y: Float, size: Float) {
        p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC); p.textSize = size; p.color = 0xFF4A4036.toInt()
        c.drawText(s, x, y, p)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val kw = KeyLayout.MAIN_W + 0.35f + KeyLayout.SIDE_W
        if (m.wedge) {
            // one-piece case: ribbed rear deck, slanted function keys, keyboard, front lip
            val u = min((w * 0.92f) / (kw + 1.3f), h * 0.92f / 10.6f)
            val r = RectF((w - (kw + 1.3f) * u) / 2, (h - 10.4f * u) / 2, (w + (kw + 1.3f) * u) / 2, (h + 10.4f * u) / 2)
            shadow(c, r, u); plastic(c, r, u * 0.45f)
            val y = r.top + 0.45f * u; val b = r.top + 2.75f * u
            p.color = KeyArt.shade(m.case, -0.30f); p.strokeWidth = u * 0.13f
            var x = r.left + 1.6f * u
            while (x < r.right - 0.5f * u) { c.drawLine(x, y, x - (b - y) * 0.42f, b, p); x += u * 0.42f }
            keyboard(c, r.left + 0.65f * u, r.top + 3.05f * u, u)
            badge(c, m.badge, r.left + 0.75f * u, r.bottom - 0.42f * u, 0.72f * u)
            p.color = 0xFF46C65A.toInt(); c.drawRoundRect(r.right - 1.9f * u, r.bottom - 0.78f * u, r.right - 1.0f * u, r.bottom - 0.56f * u, u * 0.1f, u * 0.1f, p)
        } else {
            // desktop box with the floppy slot, and the detached keyboard in front
            val u = min((w * 0.90f) / (kw + 1.2f), h * 0.94f / 13.2f)
            val top = (h - 13f * u) / 2
            val bw = if (m.name == "TT") 19f else 16.5f
            val r = RectF((w - bw * u) / 2, top, (w + bw * u) / 2, top + 4.7f * u)
            shadow(c, r, u); plastic(c, r, u * 0.3f, 0.08f, -0.10f)
            p.color = KeyArt.shade(m.case, -0.22f); p.strokeWidth = u * 0.09f
            for (i in 0..3) c.drawLine(r.left + 0.5f * u, r.top + (0.5f + i * 0.34f) * u, r.right - 0.5f * u, r.top + (0.5f + i * 0.34f) * u, p)
            c.drawLine(r.left, r.top + 2f * u, r.right, r.top + 2f * u, p)
            val f = RectF(r.right - 6.6f * u, r.top + 2.6f * u, r.right - 0.9f * u, r.top + 3.9f * u)
            p.color = KeyArt.shade(m.case, -0.12f); c.drawRoundRect(f, u * 0.15f, u * 0.15f, p)
            p.color = 0xFF24211E.toInt(); c.drawRoundRect(f.left + 0.4f * u, f.top + 0.3f * u, f.right - 0.4f * u, f.top + 0.52f * u, u * 0.08f, u * 0.08f, p)
            p.color = KeyArt.shade(m.case, -0.28f); c.drawRoundRect(f.right - 1.4f * u, f.bottom - 0.46f * u, f.right - 0.5f * u, f.bottom - 0.16f * u, u * 0.06f, u * 0.06f, p)
            p.color = 0xFF46C65A.toInt(); c.drawRoundRect(f.left + 0.45f * u, f.bottom - 0.4f * u, f.left + 0.95f * u, f.bottom - 0.2f * u, u * 0.05f, u * 0.05f, p)
            badge(c, m.badge, r.left + 0.7f * u, r.top + 3.5f * u, 0.95f * u)
            val k = RectF((w - (kw + 1.1f) * u) / 2, top + 5.5f * u, (w + (kw + 1.1f) * u) / 2, top + 12.7f * u)
            shadow(c, k, u); plastic(c, k, u * 0.4f)
            keyboard(c, k.left + 0.55f * u, k.top + 0.5f * u, u)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x0 = e.x; return true }
            MotionEvent.ACTION_MOVE -> if (abs(e.x - x0) > dp()) parent.requestDisallowInterceptTouchEvent(true)
            MotionEvent.ACTION_UP -> if (abs(e.x - x0) > 3 * dp()) swipe(if (e.x < x0) 1 else -1)
        }
        return true
    }
    private fun dp() = 16 * resources.displayMetrics.density
}
