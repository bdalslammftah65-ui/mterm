package dev.mt.term

import android.content.*
import android.graphics.*
import android.text.InputType
import android.view.*
import android.view.inputmethod.*

class TerminalView(c: Context) : View(c) {
    var handle = 0L
        set(v) { field = v; scroll = 0; last = -1; fit(); invalidate() }
    var onModifiers: () -> Unit = {}
    var ctrl = false
        set(v) { field = v; onModifiers() }
    var alt = false
        set(v) { field = v; onModifiers() }
    var onTick: () -> Unit = {}
    private var theme = Prefs.THEMES[1]
    private var scroll = 0
    private var history = 0
    private var last = -1
    private var dy = 0f
    private var frame = IntArray(8192)
    private var chars = CharArray(256)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        textSize = 13 * resources.displayMetrics.scaledDensity
        fontFeatureSettings = "'liga' off"
    }
    private var cw = 1f
    private var ch = 1f
    private var base = 0f
    private val padX = (8 * resources.displayMetrics.density).toInt()
    private val padY = (6 * resources.displayMetrics.density).toInt()

    fun applyPrefs() {
        val prefs = Prefs(context)
        theme = prefs.theme
        keepScreenOn = prefs.keepScreenOn
        p.textSize = prefs.fontSize * resources.displayMetrics.scaledDensity
        measureFont(); fit(); invalidate()
    }

    private val tick = object : Runnable {
        override fun run() {
            if (handle != 0L) NativeBridge.generation(handle).let { if (it != last) { last = it; invalidate() } }
            onTick()
            postDelayed(this, 33)
        }
    }
    private val gestures = GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapUp(e: MotionEvent): Boolean {
            requestFocus()
            context.getSystemService(InputMethodManager::class.java).showSoftInput(this@TerminalView, 0)
            return true
        }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, x: Float, y: Float): Boolean {
            dy -= y
            val lines = (dy / ch).toInt()
            if (lines != 0) { dy -= lines * ch; scroll = (scroll + lines).coerceIn(0, history); invalidate() }
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return
            if (clip.itemCount > 0) write(clip.getItemAt(0).coerceToText(context).toString().replace('\n', '\r'))
        }
    })
    private val zoom = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val density = resources.displayMetrics.scaledDensity
            p.textSize = (p.textSize * d.scaleFactor).coerceIn(8 * density, 40 * density)
            measureFont(); fit(); invalidate(); return true
        }
        override fun onScaleEnd(d: ScaleGestureDetector) {
            Prefs(context).fontSize = p.textSize / resources.displayMetrics.scaledDensity
        }
    })

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setPadding(padX, padY, padX, padY)
        measureFont()
    }
    private fun measureFont() {
        cw = p.measureText("0123456789abcdef") / 16f
        ch = p.fontSpacing * 1.05f
        base = -p.ascent()
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) = fit()
    fun rows() = ((height - paddingTop - paddingBottom) / ch).toInt().coerceAtLeast(2)
    fun cols() = ((width - paddingLeft - paddingRight) / cw).toInt().coerceAtLeast(2)
    private fun fit() { if (handle != 0L && width > 0) NativeBridge.resize(handle, rows(), cols()) }
    override fun onTouchEvent(e: MotionEvent): Boolean { zoom.onTouchEvent(e); if (!zoom.isInProgress) gestures.onTouchEvent(e); return true }

    override fun onDraw(g: Canvas) {
        g.drawColor(theme.bg)
        if (handle == 0L) return
        var n = NativeBridge.snapshot(handle, scroll, frame)
        if (n < 0) { frame = IntArray(-n); n = NativeBridge.snapshot(handle, scroll, frame) }
        if (n <= 0) return
        val s = frame
        val rows = s[0]; val cols = s[1]; val curRow = s[2]; val curCol = s[3]
        history = s[4]
        if (chars.size < cols * 2) chars = CharArray(cols * 2)
        val ox = paddingLeft.toFloat()
        val oy = paddingTop.toFloat()
        for (r in 0 until rows) {
            val row = 5 + r * cols * 3
            val y = oy + r * ch
            var start = 0
            var color = 0
            for (col in 0..cols) {
                val bg = when {
                    col == cols -> 0
                    r == curRow && col == curCol -> theme.cursor
                    else -> s[row + col * 3 + 2]
                }
                if (bg != color) {
                    if (color != 0) { p.color = color; g.drawRect(ox + start * cw, y, ox + col * cw, y + ch, p) }
                    start = col; color = bg
                }
            }
            var len = 0
            var runStart = 0
            var runColor = 0
            fun flushRun() {
                if (len > 0) { p.color = runColor; g.drawText(chars, 0, len, ox + runStart * cw, y + base, p) }
                len = 0
            }
            for (col in 0 until cols) {
                val cp = s[row + col * 3]
                var fg = s[row + col * 3 + 1]
                if (fg == 0) fg = theme.fg
                if (r == curRow && col == curCol) fg = theme.bg
                if (cp == 32) {
                    if (len > 0) chars[len++] = ' '
                } else if (cp in 33..126) {
                    if (len > 0 && fg != runColor) flushRun()
                    if (len == 0) { runStart = col; runColor = fg }
                    chars[len++] = cp.toChar()
                } else {
                    flushRun()
                    val count = Character.toChars(cp, chars, 0)
                    p.color = fg
                    g.drawText(chars, 0, count, ox + col * cw, y + base, p)
                }
            }
            flushRun()
        }
    }

    private fun write(text: String) {
        if (handle == 0L || text.isEmpty()) return
        scroll = 0
        NativeBridge.write(handle, text.toByteArray()); invalidate()
    }
    private fun consume() { if (ctrl) ctrl = false; if (alt) alt = false }

    /** يمسح السطر/السكربت الحالي فوراً دون ضغط مطول (Ctrl+E ثم Ctrl+U) */
    fun clearLine() {
        consume()
        write("\u0005\u0015")
    }

    /** يمسح شاشة الطرفية بالكامل (Ctrl+L) */
    fun clearScreen() {
        consume()
        write("\u000c")
    }

    fun send(text: String, hwCtrl: Boolean = false, hwAlt: Boolean = false) {
        if (text.isEmpty()) return
        var t = text
        if ((ctrl || hwCtrl) && t.length == 1 && (t[0] == ' ' || t[0].code in 63..126))
            t = (if (t[0] == '?') 127 else t[0].code and 31).toChar().toString()
        if (alt || hwAlt) t = "\u001b$t"
        consume()
        write(t)
    }
    fun arrow(key: Char, hwCtrl: Boolean = false, hwAlt: Boolean = false, shift: Boolean = false) {
        if (handle == 0L) return
        val mod = 1 + (if (shift) 1 else 0) + (if (alt || hwAlt) 2 else 0) + (if (ctrl || hwCtrl) 4 else 0)
        val seq = when {
            mod > 1 -> "\u001b[1;$mod$key"
            NativeBridge.appCursor(handle) -> "\u001bO$key"
            else -> "\u001b[$key"
        }
        consume()
        write(seq)
    }

    override fun onCheckIsTextEditor() = true
    override fun onCreateInputConnection(a: EditorInfo): InputConnection {
        a.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        a.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN
        return object : BaseInputConnection(this, false) {
            override fun commitText(t: CharSequence, pos: Int): Boolean { send(t.toString().replace('\n', '\r')); return true }
            override fun deleteSurroundingText(before: Int, after: Int): Boolean { repeat(before) { send("\u007f") }; return true }
        }
    }
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        val c = e.isCtrlPressed
        val a = e.isAltPressed
        val arrowKey = when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> 'A'
            KeyEvent.KEYCODE_DPAD_DOWN -> 'B'
            KeyEvent.KEYCODE_DPAD_RIGHT -> 'C'
            KeyEvent.KEYCODE_DPAD_LEFT -> 'D'
            else -> null
        }
        if (arrowKey != null) { arrow(arrowKey, c, a, e.isShiftPressed); return true }
        val text = when (code) {
            KeyEvent.KEYCODE_ENTER -> "\r"
            KeyEvent.KEYCODE_DEL -> "\u007f"
            KeyEvent.KEYCODE_TAB -> "\t"
            KeyEvent.KEYCODE_ESCAPE -> "\u001b"
            else -> {
                val u = e.getUnicodeChar(e.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv())
                if (u == 0) return super.onKeyDown(code, e)
                String(Character.toChars(u))
            }
        }
        send(text, c, a); return true
    }
}
