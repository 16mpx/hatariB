package org.stpocket

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.stpocket.Ui.add
import org.stpocket.Ui.dp
import org.stpocket.Ui.toast
import java.io.File
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.min

/** The running machine: monitor, drive lights and the four control panels, in either orientation. */
class EmuActivity : BaseActivity(), Emu.Listener {
    private enum class Panel { KEYS, JOY, NUM, MOUSE, NONE }

    private lateinit var stage: Stage
    private var dialog: Dialog? = null
    private var inside = false // opening one of our own screens

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        stage = Stage(this)
        setContentView(stage)
        Emu.listener = this
        if (!Emu.running) {
            if ((s != null || intent.getBooleanExtra("resume", false)) && Emu.hasState(0)) Emu.load(0) { ok -> if (!ok) toast("The last session could not be restored") }
            else Emu.powerOn(drive("driveA"), drive("driveB"))
        }
    }

    private fun drive(k: String) = Store.str(k)?.let { File(Store.disks, it) }?.takeIf { it.exists() }

    override fun onResume() {
        super.onResume()
        inside = false
        Emu.listener = this
        stage.refresh()
        stage.gl.onResume()
        if (dialog == null) Emu.pause(false)
    }
    override fun onPause() { super.onPause(); Emu.pause(true); stage.release(); stage.gl.onPause() }
    override fun onStop() { super.onStop(); if (!inside && !isFinishing && Store.flag("autosave", true)) Emu.autoSave() }
    override fun onDestroy() {
        if (Emu.listener === this) Emu.listener = null
        dialog?.dismiss()
        if (isFinishing) Emu.powerOff()
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    override fun onWindowFocusChanged(has: Boolean) {
        super.onWindowFocusChanged(has)
        if (has) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
    }

    // ---- emulator events ----
    private var aspect = 0f
    override fun onFrame() {
        stage.gl.requestRender()
        val a = Native.aspect()
        if (a != aspect) { aspect = a; stage.post { stage.requestLayout() } }
    }
    override fun onLeds(bits: Int) { stage.leds.bits = bits; stage.leds.invalidate() }
    override fun onMessage(text: String, error: Boolean) = stage.say(text, error)
    override fun onStopped() { if (!Emu.running && !isFinishing) finish() }

    // ---- physical input ----
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode == KeyEvent.KEYCODE_BACK) { if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) menu(); return true }
        if (e.keyCode == KeyEvent.KEYCODE_MENU) { if (e.action == KeyEvent.ACTION_UP) menu(); return true }
        return HardInput.key(e) || super.dispatchKeyEvent(e)
    }
    override fun dispatchGenericMotionEvent(e: MotionEvent) = HardInput.motion(e) || super.dispatchGenericMotionEvent(e)

    // ---- menus ----
    private fun show(d: Dialog) {
        dialog = d
        Emu.pause(true)
        stage.release()
        d.setOnDismissListener { if (dialog === d) { dialog = null; if (!isFinishing && !inside) Emu.pause(false) } }
        d.show()
    }

    private fun menu() {
        if (dialog != null) return
        val d = Dialog(this, R.style.Sheet)
        val grid = GridLayout(this)
        val land = resources.displayMetrics.run { widthPixels > heightPixels }
        val cols = if (land) 6 else 3
        grid.columnCount = cols
        val width = min(resources.displayMetrics.widthPixels - dp(24), dp(if (land) 660 else 420))
        fun tile(icon: Int, name: String, stay: Boolean = false, act: () -> Unit) {
            val t = TextView(this).apply {
                text = name; textSize = 14f; gravity = Gravity.CENTER; setTextColor(Ui.INK)
                val dr = getDrawable(icon)!!.mutate().apply { setTint(if (name == "Power off") Ui.RED else Ui.INK); setBounds(0, 0, dp(26), dp(26)) }
                setCompoundDrawables(null, dr, null, null); compoundDrawablePadding = dp(6)
                background = Ui.plate(this@EmuActivity); setPadding(dp(4), dp(13), dp(4), dp(10))
                setOnClickListener { if (!stay) d.dismiss(); act() }
            }
            grid.addView(t, GridLayout.LayoutParams().apply { this.width = (width - dp(24)) / cols - dp(8); height = dp(86); setMargins(dp(4), dp(4), dp(4), dp(4)) })
        }
        tile(R.drawable.ic_play, "Resume") {}
        tile(R.drawable.ic_disk, "Disks") { disks() }
        tile(R.drawable.ic_save, "Save state") { slots(true) }
        tile(R.drawable.ic_load, "Load state") { slots(false) }
        tile(R.drawable.ic_reset, "Reset button") { Emu.post { Native.reset(false) } }
        tile(R.drawable.ic_cold, "Cold start") { Emu.post { Native.reset(true) } }
        tile(R.drawable.ic_fast, if (Emu.fast) "Normal speed" else "Fast forward") { fast() }
        tile(R.drawable.ic_chip, "CPU ${Emu.cpuMhz} MHz") { Emu.post { Native.cycleCpu() } }
        tile(R.drawable.ic_sound, if (Store.flag("mute", false)) "Sound on" else "Mute") { Store.put("mute", !Store.flag("mute", false)) }
        tile(R.drawable.ic_camera, "Screenshot") { screenshot() }
        tile(R.drawable.ic_settings, "Settings") { open(Intent(this, OptionsActivity::class.java)) }
        tile(R.drawable.ic_power, "Power off") { powerOff() }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(14), dp(12), dp(14)); background = Ui.plate(this@EmuActivity, Ui.CASE, 14, 0)
            add(Ui.text(this@EmuActivity, "${Machine.current.name}, ${Store.label("hatarib_memory")}, ${Store.label("hatarib_tos")}", 14f, Ui.SOFT).apply { setPadding(dp(6), 0, 0, dp(6)); maxLines = 1 })
            add(grid)
        }
        d.setContentView(ScrollView(this).apply { addView(col) })
        d.window?.setLayout(width, -2)
        show(d)
    }

    private fun powerOff() {
        Emu.powerOff()
        Emu.deleteState(0)
        finish()
    }

    private fun open(i: Intent) { inside = true; startActivity(i) }

    fun fast() { Emu.setFast(!Emu.fast); stage.sync() }

    fun disks() = Emu.disks { box -> if (!isFinishing) diskDialog(box) }

    private fun diskDialog(box: Emu.DiskBox) {
        fun name(i: Int) = box.names.getOrNull(i) ?: "Empty"
        show(AlertDialog.Builder(this, R.style.Dialog).setTitle("Disk drives")
            .setItems(arrayOf("Drive A:  ${name(box.a)}", "Drive B:  ${name(box.b)}", "Swap A and B")) { _, i ->
                if (i < 2) driveDialog(i, box)
                else Emu.post({ Native.insert(0, -1); Native.insert(1, -1); if (box.b >= 0) Native.insert(0, box.b); if (box.a >= 0) Native.insert(1, box.a) }) { stage.say("Drives swapped", false) }
            }.setNegativeButton("Close", null).create())
    }

    private fun driveDialog(drive: Int, box: Emu.DiskBox) {
        val letter = "AB"[drive]
        val inBox = box.names.withIndex().filter { !it.value.startsWith("<") }
        val items = listOf("Add from the disk library") + inBox.map { it.value + when (it.index) { box.a -> "  (in A)"; box.b -> "  (in B)"; else -> "" } } + "Eject"
        show(AlertDialog.Builder(this, R.style.Dialog).setTitle("Drive $letter").setItems(items.toTypedArray()) { _, i ->
            when {
                i == 0 -> {
                    inside = true
                    launch(Intent(this, LibraryActivity::class.java).putExtra("pick", "Drive $letter")) { r ->
                        val f = File(Store.disks, r.getStringExtra("file")!!)
                        Emu.insertNew(drive, f) { stage.say("$letter: ${it.names.getOrNull(if (drive == 0) it.a else it.b) ?: "that disk could not be read"}", false) }
                    }
                }
                i == items.size - 1 -> Emu.insert(drive, -1) { stage.say("Drive $letter is empty", false) }
                else -> Emu.insert(drive, inBox[i - 1].index) { stage.say("$letter: ${inBox[i - 1].value}", false) }
            }
        }.setNegativeButton("Cancel", null).create())
    }

    private fun slots(save: Boolean) {
        val d = Dialog(this, R.style.Sheet)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(14), dp(12), dp(14)); background = Ui.plate(this@EmuActivity, Ui.CASE, 14, 0)
            add(Ui.text(this@EmuActivity, if (save) "Save state" else "Load state", 19f, bold = true))
        }
        for (i in 1..10) {
            val has = Emu.hasState(i)
            if (!save && !has) continue
            val f = Emu.stateFile(i)
            val row = Ui.row(this, "Slot $i", if (has) (Emu.stateTitle(i) ?: "") + "\n" + java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(f.lastModified()) else "Empty") {
                fun go() {
                    d.dismiss()
                    if (save) Emu.save(i) { stage.say(if (it) "Saved in slot $i" else "The state could not be saved", !it) }
                    else Emu.load(i) { stage.refresh(); stage.say(if (it) "Slot $i loaded" else "Slot $i could not be loaded", !it) }
                }
                if (save && has) Ui.confirm(this, "Replace slot $i?", "The state saved there now will be lost.", "Replace") { go() } else go()
            }
            if (has) BitmapFactory.decodeFile(Emu.thumb(i).path)?.let { b -> row.addView(ImageView(this).apply { setImageBitmap(b) }, 0, LinearLayout.LayoutParams(dp(80), dp(50)).apply { marginEnd = dp(12) }) }
            col.add(row, 8)
        }
        if (col.childCount == 1) col.add(Ui.text(this, "Nothing saved yet. Use Save state first.", 15f, Ui.SOFT), 10)
        d.setContentView(ScrollView(this).apply { addView(col) })
        d.window?.setLayout(min(resources.displayMetrics.widthPixels - dp(24), dp(460)), -2)
        show(d)
    }

    private fun screenshot() {
        val b = Emu.screenshot() ?: return
        val name = "st-" + java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date()) + ".png"
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/png").putExtra(Intent.EXTRA_TITLE, name)
        inside = true
        launch(i) { r -> runCatching { contentResolver.openOutputStream(r.data!!)!!.use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }.onSuccess { stage.say("Screenshot saved", false) }.onFailure { stage.say("The screenshot could not be saved", true) } }
    }

    // ---- layout ----

    /** Drive lights: A, B and hard disk. */
    private class Leds(ctx: Context) : View(ctx) {
        var bits = 0
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        init { p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD); p.textAlign = Paint.Align.CENTER; contentDescription = "Drive lights" }
        override fun onDraw(c: Canvas) {
            val d = resources.displayMetrics.density
            val cw = width / 3f
            for (i in 0..2) {
                val on = bits and (1 shl i) != 0
                val x = cw * i + cw / 2
                p.color = if (on) 0xFF46D65C.toInt() else 0xFF2B4A2E.toInt()
                c.drawRoundRect(x - 6 * d, height / 2f - 7 * d, x + 6 * d, height / 2f - 2 * d, d, d, p)
                p.color = if (Machine.current.case and 255 > 128) 0xFF5A4E42.toInt() else 0xFFD8D4C8.toInt()
                p.textSize = 10 * d
                c.drawText(arrayOf("A", "B", "HD")[i], x, height / 2f + 10 * d, p)
            }
        }
    }

    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    private inner class Stage(ctx: Context) : ViewGroup(ctx) {
        val gl = GLSurfaceView(ctx)
        val leds = Leds(ctx)
        private val badge = TextView(ctx).apply { textSize = 15f; typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD_ITALIC); gravity = Gravity.CENTER_VERTICAL; maxLines = 1; letterSpacing = 0.06f }
        private val note = TextView(ctx).apply { textSize = 14f; setTextColor(0xFFF5F0E6.toInt()); background = Ui.plate(ctx, 0xE6211E1B.toInt(), 8, 0); setPadding(dp(12), dp(8), dp(12), dp(8)); visibility = GONE; maxLines = 3 }
        private val keys = KeyboardView(ctx)
        private val num = KeyboardView(ctx).apply { mode = KeyboardView.Mode.SIDE; contentDescription = "Numeric keypad and cursor keys" }
        private val joy = JoystickView(ctx)
        private val mouse = MouseView(ctx)
        private val screenMouse = TouchMouse(gl)
        private val ink get() = Ui.INK
        private val bMenu = Ui.icon(ctx, R.drawable.ic_menu, "Menu", ink) { menu() }
        private val bDisk = Ui.icon(ctx, R.drawable.ic_disk, "Disks", ink) { disks() }
        private val bFast = Ui.icon(ctx, R.drawable.ic_fast, "Fast forward", ink) { fast() }
        private val tabs = listOf(
            Triple(Panel.KEYS, R.drawable.ic_keyboard, "Keyboard"), Triple(Panel.JOY, R.drawable.ic_joystick, "Joystick"),
            Triple(Panel.NUM, R.drawable.ic_keypad, "Keypad"), Triple(Panel.MOUSE, R.drawable.ic_mouse, "Mouse"),
        ).map { (p, i, n) -> p to Ui.icon(ctx, i, n, ink) { choose(p) } }
        private var panel = Panel.values().getOrElse(Store.num("panel", 0)) { Panel.KEYS }
        private val bezel = RectF()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var inL = 0; private var inT = 0; private var inR = 0; private var inB = 0

        init {
            setWillNotDraw(false)
            gl.setEGLContextClientVersion(2)
            gl.preserveEGLContextOnPause = true
            gl.setRenderer(object : GLSurfaceView.Renderer {
                private var w = 0; private var h = 0
                override fun onSurfaceCreated(g: GL10?, c: EGLConfig?) = Native.glInit()
                override fun onSurfaceChanged(g: GL10?, nw: Int, nh: Int) { w = nw; h = nh }
                override fun onDrawFrame(g: GL10?) = Native.glDraw(w, h, Store.num("filter", 0), Store.num("scale", 0))
            })
            gl.renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
            gl.contentDescription = "Atari screen, works as a trackpad"
            gl.setOnTouchListener { v, e ->
                if (Build.VERSION.SDK_INT >= 26 && e.isFromSource(InputDevice.SOURCE_MOUSE) && Store.get("hatarib_host_mouse") != "0") { if (e.action == MotionEvent.ACTION_DOWN) v.requestPointerCapture(); true }
                else screenMouse.handle(e)
            }
            if (Build.VERSION.SDK_INT >= 26) gl.setOnCapturedPointerListener { _, e ->
                Native.mouseMove(e.x.toInt(), e.y.toInt())
                val b = e.buttonState
                Native.mouseButtons((if (b and MotionEvent.BUTTON_PRIMARY != 0) 1 else 0) or (if (b and MotionEvent.BUTTON_SECONDARY != 0) 2 else 0))
                true
            }
            gl.isFocusable = true
            joy.mouse = TouchMouse(joy)
            addView(gl)
            listOf(badge, leds, bFast, bDisk, bMenu).forEach { addView(it) }
            tabs.forEach { addView(it.second) }
            listOf(keys, joy, num, mouse).forEach { addView(it) }
            addView(note)
            sync()
        }

        fun refresh() {
            badge.text = Machine.current.badge
            badge.setTextColor(Ui.INK)
            keys.refresh(); num.refresh(); joy.refresh(); mouse.invalidate()
            sync(); requestLayout(); invalidate(); gl.requestRender()
        }

        fun release() { keys.releaseAll(); num.releaseAll(); joy.release(); mouse.release(); screenMouse.cancel() }

        private fun choose(p: Panel) {
            release()
            panel = if (panel == p) Panel.NONE else p
            Store.put("panel", panel.ordinal)
            sync(); requestLayout()
        }

        fun sync() {
            keys.visibility = if (panel == Panel.KEYS) VISIBLE else GONE
            joy.visibility = if (panel == Panel.JOY) VISIBLE else GONE
            num.visibility = if (panel == Panel.NUM) VISIBLE else GONE
            mouse.visibility = if (panel == Panel.MOUSE) VISIBLE else GONE
            tabs.forEach { it.second.isSelected = it.first == panel }
            bFast.isSelected = Emu.fast
        }

        private val hide = Runnable { note.visibility = GONE }
        fun say(s: String, error: Boolean) {
            note.text = s
            note.background = Ui.plate(context, if (error) 0xF0822317.toInt() else 0xE6211E1B.toInt(), 8, 0)
            note.visibility = VISIBLE
            removeCallbacks(hide); postDelayed(hide, if (error) 10000 else 2600)
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onApplyWindowInsets(i: android.view.WindowInsets): android.view.WindowInsets {
            if (Build.VERSION.SDK_INT >= 28) i.displayCutout.let { c -> inL = c?.safeInsetLeft ?: 0; inT = c?.safeInsetTop ?: 0; inR = c?.safeInsetRight ?: 0; inB = c?.safeInsetBottom ?: 0 }
            requestLayout()
            return i
        }

        override fun onMeasure(ws: Int, hs: Int) { setMeasuredDimension(MeasureSpec.getSize(ws), MeasureSpec.getSize(hs)) }

        private fun put(v: View, l: Int, t: Int, r: Int, b: Int) {
            if (v.visibility == GONE) return
            v.measure(MeasureSpec.makeMeasureSpec(maxOf(0, r - l), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(maxOf(0, b - t), MeasureSpec.EXACTLY))
            v.layout(l, t, r, b)
        }

        override fun onLayout(ch: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l; val h = b - t
            if (h >= w) portrait(w, h) else landscape(w, h)
            if (note.visibility != GONE) {
                val g = gl
                note.measure(MeasureSpec.makeMeasureSpec(g.width - dp(24), MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(dp(120), MeasureSpec.AT_MOST))
                val x = g.left + (g.width - note.measuredWidth) / 2
                note.layout(x, g.top + dp(10), x + note.measuredWidth, g.top + dp(10) + note.measuredHeight)
            }
        }

        private fun shape() = if (Store.num("scale", 0) == 2) 4f / 3 else Native.aspect().takeIf { it > 0.3f } ?: 1.4f

        private fun portrait(w: Int, h: Int) {
            joy.overlay = false
            val bar = dp(46); val top = maxOf(inT, dp(4)); val m = dp(9)
            put(badge, dp(14), top, w - dp(48 * 3 + 80), top + bar)
            put(leds, w - dp(48 * 3 + 78), top, w - dp(48 * 3 + 4), top + bar)
            listOf(bFast, bDisk, bMenu).forEachIndexed { i, v -> put(v, w - dp(48 * (3 - i)) - dp(4), top, w - dp(48 * (2 - i)) - dp(4), top + bar) }
            val tab = dp(48)
            val y0 = top + bar + m
            val room = h - inB - y0 - tab - m
            val open = panel != Panel.NONE
            var sw = w - 2 * m; var sh = (sw / shape()).toInt()
            val cap = if (open) (room * 0.52f).toInt() else room - m
            if (sh > cap) { sh = cap; sw = (sh * shape()).toInt() }
            val x = (w - sw) / 2
            val y = if (open) y0 else y0 + (room - sh) / 2 - m
            put(gl, x, y, x + sw, y + sh)
            bezel.set(x - m * 0.75f, y - m * 0.75f, x + sw + m * 0.75f, y + sh + m * 0.75f)
            val ty = if (open) y + sh + m else h - inB - tab
            val tw = w / tabs.size
            tabs.forEachIndexed { i, (_, v) -> put(v, i * tw + dp(4), ty + dp(1), (i + 1) * tw - dp(4), ty + tab - dp(3)) }
            listOf(keys, joy, num, mouse).forEach { put(it, 0, ty + tab, w, h - inB) }
        }

        private fun landscape(w: Int, h: Int) {
            joy.overlay = true
            val rail = dp(54); val x0 = inL
            val n = 3 + tabs.size
            val bh = min(dp(48), (h - dp(56)) / n)
            put(badge, 0, 0, 0, 0)
            put(leds, x0, dp(4), x0 + rail, dp(34))
            var y = dp(38)
            (listOf(bMenu, bDisk, bFast) + tabs.map { it.second }).forEachIndexed { i, v -> if (i == 3) y += dp(8); put(v, x0 + dp(4), y, x0 + rail - dp(4), y + bh); y += bh }
            val sx = x0 + rail; val sr = w - inR
            when (panel) {
                Panel.KEYS -> {
                    val kh = min((h * 0.54f).toInt(), dp(300))
                    put(gl, sx, 0, sr, h - kh)
                    put(keys, sx, h - kh, sr, h)
                }
                Panel.NUM -> {
                    val kw = min(((sr - sx) * 0.42f).toInt(), dp(420))
                    put(gl, sx, 0, sr - kw, h); put(num, sr - kw, 0, sr, h)
                }
                Panel.MOUSE -> {
                    val kw = min(((sr - sx) * 0.34f).toInt(), dp(320))
                    put(gl, sx, 0, sr - kw, h); put(mouse, sr - kw, 0, sr, h)
                }
                else -> { put(gl, sx, 0, w, h); put(joy, sx, 0, sr, h) }
            }
            bezel.setEmpty()
        }

        override fun onDraw(c: Canvas) {
            c.drawColor(Machine.current.case)
            if (!bezel.isEmpty) {
                val d = resources.displayMetrics.density
                paint.color = 0xFF2A2724.toInt()
                c.drawRoundRect(bezel, 7 * d, 7 * d, paint)
            }
        }
    }
}
