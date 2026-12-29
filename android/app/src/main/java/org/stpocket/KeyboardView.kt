package org.stpocket

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SoundEffectConstants
import android.view.View
import kotlin.math.min

enum class KeyKind { NORMAL, MOD, FN, RETURN }

/** A key in key-width units. */
class Key(val code: Int, val x: Float, val y: Float, val w: Float, val h: Float = 1f, val kind: KeyKind = KeyKind.NORMAL)

/** The ST's 94/95-key layout in blocks that can be placed next to or under each other. */
object KeyLayout {
    const val MAIN_W = 15.5f; const val MAIN_H = 6f
    const val SIDE_W = 7.4f; const val SIDE_H = 5f

    const val SHIFT_L = 304; const val SHIFT_R = 303; const val CTRL = 306; const val ALT = 308

    fun fkeys() = (0 until 10).map { Key(282 + it, 0.2f + it * 1.5f, 0f, 1.5f, 0.78f, KeyKind.FN) }

    fun main(iso: Boolean): List<Key> {
        val out = fkeys().toMutableList()
        fun row(y: Float, x0: Float, codes: List<Int>, w: Float = 1f): Float {
            var x = x0
            codes.forEach { out += Key(it, x, y, w); x += w }
            return x
        }
        out += Key(27, 0f, 1f, 1f, kind = KeyKind.MOD)
        out += Key(8, row(1f, 1f, listOf(49, 50, 51, 52, 53, 54, 55, 56, 57, 48, 45, 61, 96)), 1f, 1.5f, kind = KeyKind.MOD)
        out += Key(9, 0f, 2f, 1.5f, kind = KeyKind.MOD)
        row(2f, 1.5f, "qwertyuiop".map { it.code } + listOf(91, 93))
        out += Key(127, 14.5f, 2f, 1f, kind = KeyKind.MOD)
        out += Key(CTRL, 0f, 3f, 2f, kind = KeyKind.MOD)
        row(3f, 2f, "asdfghjkl".map { it.code } + listOf(59, 39))
        out += Key(13, 13f, 2f, 1.5f, 2f, KeyKind.RETURN)
        out += Key(92, 14.5f, 3f, 1f)
        out += Key(SHIFT_L, 0f, 4f, if (iso) 1.5f else 2.5f, kind = KeyKind.MOD)
        if (iso) out += Key(60, 1.5f, 4f, 1f)
        out += Key(SHIFT_R, row(4f, 2.5f, "zxcvbnm".map { it.code } + listOf(44, 46, 47)), 4f, 2f, kind = KeyKind.MOD)
        out += Key(ALT, 1f, 5f, 2f, kind = KeyKind.MOD)
        out += Key(32, 3f, 5f, 8.5f)
        out += Key(301, 11.5f, 5f, 2f, kind = KeyKind.MOD)
        return out
    }

    /** Help/Undo, the cursor block and the numeric keypad. */
    fun side(): List<Key> {
        val out = mutableListOf(
            Key(316, 0f, 0f, 1.5f, kind = KeyKind.MOD), Key(279, 1.5f, 0f, 1.5f, kind = KeyKind.MOD),
            Key(277, 0f, 1f, 1f, kind = KeyKind.MOD), Key(273, 1f, 1f, 1f, kind = KeyKind.MOD), Key(278, 2f, 1f, 1f, kind = KeyKind.MOD),
            Key(276, 0f, 2f, 1f, kind = KeyKind.MOD), Key(274, 1f, 2f, 1f, kind = KeyKind.MOD), Key(275, 2f, 2f, 1f, kind = KeyKind.MOD))
        val x = 3.4f
        listOf(listOf(280, 281, 267, 268), listOf(263, 264, 265, 269), listOf(260, 261, 262, 270), listOf(257, 258, 259))
            .forEachIndexed { y, r -> r.forEachIndexed { i, c -> out += Key(c, x + i, y.toFloat(), 1f) } }
        out += Key(256, x, 4f, 2f); out += Key(266, x + 2, 4f, 1f)
        out += Key(271, x + 3, 3f, 1f, 2f, KeyKind.MOD)
        return out
    }

    private val NAMES = mapOf(27 to "Esc", 9 to "Tab", CTRL to "Control", SHIFT_L to "Shift", SHIFT_R to "Shift", ALT to "Alternate",
        301 to "CapsLock", 8 to "Backspace", 127 to "Delete", 13 to "Return", 316 to "Help", 279 to "Undo", 277 to "Insert", 278 to "Clr\nHome",
        273 to "\u2191", 274 to "\u2193", 275 to "\u2192", 276 to "\u2190", 280 to "(", 281 to ")", 267 to "/", 268 to "*", 269 to "-", 270 to "+",
        271 to "Enter", 266 to ".", 32 to "")

    fun legend(code: Int, map: Map<Int, String>): String = when (code) {
        in 282..291 -> "F${code - 281}"
        in 256..265 -> "${code - 256}"
        else -> NAMES[code] ?: map[code] ?: ""
    }
}

/** Draws keycaps. Shared by the live keyboard and the pictures on the first screen. */
class KeyArt(private val m: Machine) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif-condensed", Typeface.NORMAL) }
    private val path = Path()

    private fun color(k: Key) = when (k.kind) { KeyKind.FN -> m.fn; KeyKind.MOD, KeyKind.RETURN -> m.mod; else -> m.key }

    fun well(c: Canvas, r: RectF, u: Float) {
        p.shader = null; p.color = shade(m.case, -0.62f)
        c.drawRoundRect(r, u * 0.16f, u * 0.16f, p)
    }

    /** r is the key's cell. kx/ky are the unit sizes; legends are skipped when they would be unreadable. */
    fun key(c: Canvas, k: Key, r: RectF, kx: Float, ky: Float, map: Map<Int, String>, down: Boolean, locked: Boolean = false) {
        val base = if (locked) mix(color(k), 0xFFE0A83A.toInt(), 0.55f) else color(k)
        val g = min(kx, ky) * 0.035f
        val o = RectF(r.left + g, r.top + g, r.right - g, r.bottom - g)
        val rad = min(kx, ky) * 0.10f
        val slant = if (k.kind == KeyKind.FN && m.wedge) r.height() * 0.42f else 0f
        // skirt
        p.shader = null; p.color = shade(base, if (down) -0.42f else -0.30f)
        cap(c, k, o, rad, slant, kx, ky, g, 0f)
        // dished top, moved up by the skirt so the key reads as standing proud
        val lift = if (down) 0.10f else 0.055f
        val top = RectF(o.left + kx * 0.085f, o.top + ky * lift, o.right - kx * 0.085f, o.bottom - ky * (if (down) 0.13f else 0.19f))
        val hi = if (down) shade(base, -0.10f) else shade(base, 0.05f)
        p.shader = LinearGradient(0f, top.top, 0f, top.bottom, intArrayOf(shade(hi, -0.07f), hi, shade(hi, 0.05f)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        cap(c, k, top, rad * 1.2f, slant * 0.82f, kx, ky, g, 1f)
        p.shader = null
        if (min(kx, ky) > 11f) legend(c, k, top, kx, ky, KeyLayout.legend(k.code, map))
    }

    private fun cap(c: Canvas, k: Key, r: RectF, rad: Float, slant: Float, kx: Float, ky: Float, g: Float, inset: Float) {
        when {
            k.kind == KeyKind.RETURN -> {
                // the ST's backwards-L Return: narrow on the upper row, wide on the lower one
                val step = kx * 0.5f
                val mid = r.top + (r.height() - ky) + if (inset > 0) ky * 0.02f else -g
                path.reset()
                path.addRoundRect(r.left + step, r.top, r.right, r.bottom, rad, rad, Path.Direction.CW)
                val low = Path().apply { addRoundRect(r.left, mid + g * 2, r.right, r.bottom, rad, rad, Path.Direction.CW) }
                path.op(low, Path.Op.UNION)
                c.drawPath(path, p)
            }
            slant > 0 -> {
                path.reset()
                path.moveTo(r.left + slant, r.top); path.lineTo(r.right, r.top)
                path.lineTo(r.right - slant, r.bottom); path.lineTo(r.left, r.bottom); path.close()
                c.drawPath(path, p)
            }
            else -> c.drawRoundRect(r, rad, rad, p)
        }
    }

    private fun legend(c: Canvas, k: Key, r: RectF, kx: Float, ky: Float, s: String) {
        if (s.isEmpty()) return
        t.color = m.ink
        val u = min(kx * 1.25f, ky)
        fun fit(txt: String, size: Float, w: Float) { t.textSize = size; val mw = t.measureText(txt); if (mw > w) t.textSize = size * w / mw }
        fun put(txt: String, x: Float, y: Float) = c.drawText(txt, x, y - (t.ascent() + t.descent()) / 2, t)
        val cx = r.centerX()
        if (k.kind == KeyKind.RETURN) { fit(s, u * 0.34f, r.width() * 0.9f); put(s, cx, r.bottom - ky * 0.42f); return }
        val named = k.kind != KeyKind.NORMAL || k.code >= 256
        when {
            named && '\n' in s -> { val (a, b) = s.split('\n'); fit("Home", u * 0.28f, r.width() * 0.94f); put(a, cx, r.top + r.height() * 0.3f); put(b, cx, r.top + r.height() * 0.7f) }
            s.length == 1 -> { fit(s, u * 0.52f, r.width()); put(s, cx, r.centerY()) }
            named -> { fit(s, u * 0.34f, r.width() * 0.92f); put(s, cx, r.centerY()) }
            s[0].isLetter() && !s[1].isLetterOrDigit() || s[0].isLetter() && s[1].isLetter() -> {
                fit(s.take(1).uppercase(), u * 0.48f, r.width() * 0.6f); put(s.take(1).uppercase(), r.left + r.width() * 0.36f, r.top + r.height() * 0.42f)
                t.textSize = u * 0.30f; put(s.substring(1), r.left + r.width() * 0.76f, r.top + r.height() * 0.72f)
            }
            else -> { t.textSize = u * 0.37f; put(s.substring(1), cx, r.top + r.height() * 0.27f); put(s.take(1), cx, r.top + r.height() * 0.73f) }
        }
    }

    companion object {
        fun mix(a: Int, b: Int, f: Float): Int {
            fun ch(s: Int) = (((a shr s) and 255) * (1 - f) + ((b shr s) and 255) * f).toInt().coerceIn(0, 255) shl s
            return (0xFF shl 24) or ch(16) or ch(8) or ch(0)
        }
        fun shade(c: Int, f: Float) = if (f < 0) mix(c, 0xFF15120F.toInt(), -f) else mix(c, 0xFFFFFFFF.toInt(), f)
    }
}

/** The touch keyboard. FULL is the whole keyboard in one piece, STACK puts the keypad under the main block, SIDE is keypad and cursor keys only. */
@SuppressLint("ViewConstructor")
class KeyboardView(ctx: Context) : View(ctx) {
    enum class Mode { AUTO, SIDE }

    var mode = Mode.AUTO
        set(v) { field = v; rebuild() }
    private var machine = Machine.current
    private var art = KeyArt(machine)
    private var map = KeyLegends.maps[0]

    private class Placed(val k: Key, val r: RectF, val ux: Float, val uy: Float)
    private var keys: List<Placed> = emptyList()
    private var wells: List<RectF> = emptyList()
    private var cache: Bitmap? = null
    private val held = HashMap<Int, Placed>()     // pointer id -> key
    private val latched = HashSet<Int>()          // one-shot modifiers waiting for a key
    private val locked = HashSet<Int>()           // double-tapped modifiers
    private val used = HashSet<Int>()             // modifiers used as chords while held
    private var lastTap = 0L; private var lastMod = 0

    init { contentDescription = "Atari ST keyboard" }

    fun refresh() {
        machine = Machine.current
        art = KeyArt(machine)
        map = KeyLegends.maps[Store.int("hatarib_osk_layout").coerceIn(0, KeyLegends.maps.size - 1)]
        rebuild()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = rebuild()

    private fun rebuild() {
        releaseAll()
        cache = null
        val w = width.toFloat(); val h = height.toFloat()
        if (w < 10 || h < 10) return
        val d = resources.displayMetrics.density
        val pad = 7 * d
        val out = mutableListOf<Placed>(); val well = mutableListOf<RectF>()
        fun block(ks: List<Key>, x: Float, y: Float, ux: Float, uy: Float) = ks.forEach {
            out += Placed(it, RectF(x + it.x * ux, y + it.y * uy, x + (it.x + it.w) * ux, y + (it.y + it.h) * uy), ux, uy)
        }
        fun frame(x: Float, y: Float, cw: Float, ch: Float) { well += RectF(x - 3 * d, y - 3 * d, x + cw + 3 * d, y + ch + 3 * d) }
        val main = KeyLayout.main(map.containsKey(60)); val side = KeyLayout.side()
        val iw = w - 2 * pad; val ih = h - 2 * pad
        fun sideAt(x: Float, y: Float, ux: Float, uy: Float) {
            block(side, x, y, ux, uy)
            frame(x, y, 3 * ux, 3 * uy); frame(x + 3.4f * ux, y, 4 * ux, 5 * uy)
        }
        if (mode == Mode.SIDE) {
            val ux = min(iw / KeyLayout.SIDE_W, 74 * d); val uy = min(ih / KeyLayout.SIDE_H, ux * 1.15f)
            sideAt((w - ux * KeyLayout.SIDE_W) / 2, (h - uy * KeyLayout.SIDE_H) / 2, ux, uy)
        } else if (iw / ih > 1.55f) {
            val gap = 0.35f
            val tw = KeyLayout.MAIN_W + gap + KeyLayout.SIDE_W
            val ux = iw / tw; val uy = min(ih / KeyLayout.MAIN_H, ux * 1.5f)
            val y = (h - uy * KeyLayout.MAIN_H) / 2
            block(main, pad, y, ux, uy)
            val sx = pad + (KeyLayout.MAIN_W + gap) * ux
            frame(pad, y + uy, KeyLayout.MAIN_W * ux, 5 * uy)
            sideAt(sx, y + uy, ux, uy)
        } else {
            val ux = iw / KeyLayout.MAIN_W
            val lowX = iw / KeyLayout.SIDE_W
            val gap = 9 * d
            val both = ih - gap
            // share the height; the keypad only shows when its keys stay finger-sized
            var uy = min(both / (KeyLayout.MAIN_H + KeyLayout.SIDE_H * 0.88f), ux * 1.95f)
            val low = min((both - uy * KeyLayout.MAIN_H) / KeyLayout.SIDE_H, 46 * d)
            val stack = low >= 24 * d
            if (!stack) uy = min(ih / KeyLayout.MAIN_H, ux * 2.1f)
            val total = uy * KeyLayout.MAIN_H + if (stack) gap + low * KeyLayout.SIDE_H else 0f
            val y = (h - total) / 2
            block(main, pad, y, ux, uy)
            frame(pad, y + uy, KeyLayout.MAIN_W * ux, 5 * uy)
            if (stack) sideAt(pad, y + uy * KeyLayout.MAIN_H + gap, lowX, low)
        }
        keys = out; wells = well
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (width < 10 || height < 10) return
        val b = cache ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { bmp ->
            val bc = Canvas(bmp)
            bc.drawColor(machine.case)
            wells.forEach { art.well(bc, it, 20 * resources.displayMetrics.density) }
            keys.forEach { art.key(bc, it.k, it.r, it.ux, it.uy, map, false) }
            cache = bmp
        }
        c.drawBitmap(b, 0f, 0f, null)
        for (k in keys) {
            val down = held.values.any { it === k } || k.k.code in latched
            val lock = k.k.code in locked
            if (down || lock) art.key(c, k.k, k.r, k.ux, k.uy, map, true, lock)
        }
    }

    private fun isMod(code: Int) = code == KeyLayout.SHIFT_L || code == KeyLayout.SHIFT_R || code == KeyLayout.CTRL || code == KeyLayout.ALT

    private fun press(id: Int, k: Placed) {
        held[id] = k
        val c = k.k.code
        if (Store.flag("haptic", true)) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        if (Store.flag("click", false)) playSoundEffect(SoundEffectConstants.CLICK)
        if (isMod(c)) {
            used.remove(c)
            if (locked.remove(c)) { Native.key(c, false); lastMod = 0; held.remove(id) }
            else if (c !in latched) Native.key(c, true)
        } else {
            held.values.forEach { if (isMod(it.k.code)) used += it.k.code }
            Native.key(c, true)
        }
        invalidate()
    }

    private fun release(id: Int) {
        val k = held.remove(id) ?: return
        val c = k.k.code
        if (isMod(c)) {
            val now = System.currentTimeMillis()
            when {
                c in used -> { latched.remove(c); Native.key(c, false) }           // held as part of a chord
                c in latched && lastMod == c && now - lastTap < 400 -> { latched.remove(c); locked += c }
                c in latched -> { latched.remove(c); Native.key(c, false) }
                else -> latched += c                                              // stays down for the next key
            }
            lastMod = c; lastTap = now
        } else {
            Native.key(c, false)
            latched.forEach { Native.key(it, false) }
            latched.clear()
        }
        invalidate()
    }

    fun releaseAll() {
        held.values.forEach { Native.key(it.k.code, false) }
        (latched + locked).forEach { Native.key(it, false) }
        held.clear(); latched.clear(); locked.clear(); used.clear()
        invalidate()
    }

    private fun hit(x: Float, y: Float): Placed? {
        keys.firstOrNull { it.k.kind != KeyKind.RETURN && it.r.contains(x, y) }?.let { return it }
        keys.firstOrNull { it.k.kind == KeyKind.RETURN && it.r.contains(x, y) }?.let { return it }
        val s = 10 * resources.displayMetrics.density
        return keys.minByOrNull { dist(it.r, x, y) }?.takeIf { dist(it.r, x, y) < s }
    }
    private fun dist(r: RectF, x: Float, y: Float) = maxOf(r.left - x, x - r.right, r.top - y, y - r.bottom)

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val i = e.actionIndex
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> hit(e.getX(i), e.getY(i))?.let { press(e.getPointerId(i), it) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> release(e.getPointerId(i))
            MotionEvent.ACTION_CANCEL -> releaseAll()
        }
        return true
    }
}
