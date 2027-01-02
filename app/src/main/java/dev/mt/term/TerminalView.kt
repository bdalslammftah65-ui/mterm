package dev.mt.term

import android.app.AlertDialog
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.*
import android.view.inputmethod.*
import android.widget.*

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
    private var chars = CharArray(512)
    private var src = IntArray(256)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = runCatching { Typeface.createFromFile("/system/fonts/DroidSansMono.ttf") }.getOrDefault(Typeface.MONOSPACE)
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
        override fun onLongPress(e: MotionEvent) = showClipMenu(e.x, e.y)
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

    private fun snapshot(): Boolean {
        if (handle == 0L) return false
        var n = NativeBridge.snapshot(handle, scroll, frame)
        if (n < 0) { frame = IntArray(-n); n = NativeBridge.snapshot(handle, scroll, frame) }
        return n > 0
    }

    private fun screenLines(): List<String> {
        if (!snapshot()) return emptyList()
        val rows = frame[0]; val cols = frame[1]
        return (0 until rows).map { r ->
            val line = StringBuilder()
            for (col in 0 until cols) {
                val cp = frame[5 + (r * cols + col) * 3]
                if (cp != 0) line.appendCodePoint(cp)
            }
            line.toString().trimEnd()
        }.dropLastWhile { it.isEmpty() }
    }

    private fun isAr() = Strings.of(context).isArabic

    private fun copy(text: String) {
        context.getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("terminal", text))
        Toast.makeText(context, if (isAr()) "تم النسخ" else "Copied", Toast.LENGTH_SHORT).show()
    }

    private fun paste() {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip ?: return
        if (clip.itemCount > 0)
            write(clip.getItemAt(0).coerceToText(context).toString().replace("\r\n", "\n").replace('\n', '\r'))
    }

    private fun showClipMenu(x: Float, y: Float) {
        val ar = isAr()
        val d = resources.displayMetrics.density
        val bar = LinearLayout(context).apply {
            layoutDirection = if (ar) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            background = GradientDrawable().apply { setColor(0xff2b2b2b.toInt()); cornerRadius = 8 * d }
        }
        val popup = PopupWindow(bar, -2, -2)
        popup.isOutsideTouchable = true
        popup.elevation = 6 * d
        fun item(label: String, action: () -> Unit) {
            bar.addView(TextView(context).apply {
                text = label
                textSize = 13f
                setTextColor(Color.WHITE)
                setPadding((14 * d).toInt(), (8 * d).toInt(), (14 * d).toInt(), (8 * d).toInt())
                setOnClickListener { popup.dismiss(); action() }
            })
        }
        item(if (ar) "لصق" else "Paste") { paste() }
        item(if (ar) "نسخ" else "Copy") { copy(screenLines().joinToString("\n")) }
        item(if (ar) "تحديد" else "Select") { selectLines() }
        val pos = IntArray(2)
        getLocationInWindow(pos)
        popup.showAtLocation(this, Gravity.NO_GRAVITY,
            (pos[0] + x - 90 * d).toInt().coerceAtLeast(0),
            (pos[1] + y - 56 * d).toInt().coerceAtLeast(0))
    }

    private fun selectLines() {
        val ar = isAr()
        val lines = screenLines()
        val checked = BooleanArray(lines.size)
        AlertDialog.Builder(context)
            .setMultiChoiceItems(lines.toTypedArray(), checked) { _, i, on -> checked[i] = on }
            .setPositiveButton(if (ar) "نسخ" else "Copy") { _, _ ->
                val text = lines.filterIndexed { i, _ -> checked[i] }.joinToString("\n")
                if (text.isNotEmpty()) copy(text)
            }
            .setNegativeButton(if (ar) "إلغاء" else "Cancel", null)
            .show()
    }

    // الأرقام العربية تُستثنى لأنها تُكتب من اليسار لليمين
    private fun isRtl(cp: Int) =
        (cp in 0x0600..0x06FF || cp in 0x0750..0x077F || cp in 0x08A0..0x08FF) &&
        cp !in 0x0660..0x0669 && cp !in 0x06F0..0x06F9

    private fun ensureChars(need: Int) {
        if (chars.size < need) chars = CharArray(need * 2)
    }

    private fun drawArabicRun(g: Canvas, len: Int, boxLeft: Float, boxWidth: Float, y: Float) {
        p.fontFeatureSettings = null
        val w = p.measureText(chars, 0, len).coerceAtLeast(1f)
        val scale = (boxWidth / w).coerceAtMost(1.25f)
        p.textScaleX = scale
        val drawX = boxLeft + boxWidth - w * scale
        g.drawTextRun(chars, 0, len, 0, len, drawX, y, true, p)
        p.textScaleX = 1f
        p.fontFeatureSettings = "'liga' off"
    }

    private fun drawCell(g: Canvas, cp: Int, x: Float, y: Float) {
        val units = Character.toChars(cp, chars, 0)
        var left = x
        if (cp < 0x1100) {
            val w = p.measureText(chars, 0, units)
            if (w > cw) p.textScaleX = cw / w else left += (cw - w) / 2
        }
        g.drawText(chars, 0, units, left, y, p)
        p.textScaleX = 1f
    }

    override fun onDraw(g: Canvas) {
        g.drawColor(theme.bg)
        if (!snapshot()) return
        val s = frame
        val rows = s[0]; val cols = s[1]; val curRow = s[2]; val curCol = s[3]
        history = s[4]
        if (src.size < cols) src = IntArray(cols)
        ensureChars(cols * 2)
        val ox = paddingLeft.toFloat()
        val oy = paddingTop.toFloat()

        for (r in 0 until rows) {
            val row = 5 + r * cols * 3
            val y = oy + r * ch
            fun code(i: Int) = if (i in 0 until cols) s[row + i * 3] else 0
            fun textColor(i: Int): Int {
                val fg = s[row + i * 3 + 1]
                return if (fg == 0) theme.fg else fg
            }
            fun fgOf(i: Int) = if (r == curRow && i == curCol) Color.BLACK else textColor(i)

            // حساب خريطة الأعمدة (عكس المقاطع العربية للمؤشر والخلفيات)
            for (i in 0 until cols) src[i] = i
            var a = 0
            while (a < cols) {
                if (!isRtl(code(a))) { a++; continue }
                var end = a + 1
                var i = a + 1
                while (i < cols && (isRtl(code(i)) || code(i) == 32)) {
                    if (isRtl(code(i))) end = i + 1
                    i++
                }
                if (r == curRow && curCol in end until cols && (end until curCol).all { code(it) == 32 }) end = curCol + 1
                for (k in a until end) src[k] = a + end - 1 - k
                a = end
            }

            // رسم الخلفيات والمؤشر في مستطيلات مدمجة
            var start = 0
            var color = 0
            for (v in 0..cols) {
                val bg = when {
                    v == cols -> 0
                    r == curRow && src[v] == curCol -> Color.WHITE
                    else -> s[row + src[v] * 3 + 2]
                }
                if (bg != color) {
                    if (color != 0) { p.color = color; g.drawRect(ox + start * cw, y, ox + v * cw, y + ch, p) }
                    start = v; color = bg
                }
            }

            // رسم النصوص: العربية كمقطع واحد، وASCII مدمجاً
            var v = 0
            while (v < cols) {
                val l0 = src[v]
                val cp0 = code(l0)
                if (cp0 == 32 || cp0 == 0) { v++; continue }

                if (isRtl(cp0)) {
                    var vEnd = v + 1
                    while (vEnd < cols) {
                        val cpn = code(src[vEnd])
                        if (isRtl(cpn) || (cpn == 32 && vEnd + 1 < cols && isRtl(code(src[vEnd + 1])))) {
                            vEnd++
                        } else break
                    }
                    val lo = (v until vEnd).minOf { src[it] }
                    val hi = (v until vEnd).maxOf { src[it] }
                    var len = 0
                    for (idx in lo..hi) {
                        val cp = code(idx)
                        if (cp != 0) len += Character.toChars(cp, chars, len)
                    }
                    val left = ox + v * cw
                    val width = (vEnd - v) * cw
                    // رسم كل مقطع لوني داخل النص العربي مع الحفاظ على وصل الحروف
                    var segStart = v
                    var segColor = fgOf(src[v])
                    for (k in (v + 1)..vEnd) {
                        val nextColor = if (k < vEnd) fgOf(src[k]) else segColor + 1
                        if (nextColor != segColor) {
                            g.save()
                            g.clipRect(ox + segStart * cw, y, ox + k * cw, y + ch)
                            p.color = segColor
                            drawArabicRun(g, len, left, width, y + base)
                            g.restore()
                            segStart = k
                            segColor = nextColor
                        }
                    }
                    v = vEnd
                } else if (cp0 in 33..126) {
                    val fg = fgOf(l0)
                    val runStart = v
                    var len = 0
                    while (v < cols) {
                        val ln = src[v]
                        val cpn = code(ln)
                        if (cpn == 32) {
                            chars[len++] = ' '
                            v++
                        } else if (cpn in 33..126 && fgOf(ln) == fg) {
                            chars[len++] = cpn.toChar()
                            v++
                        } else break
                    }
                    p.color = fg
                    g.drawText(chars, 0, len, ox + runStart * cw, y + base, p)
                } else {
                    p.color = fgOf(l0)
                    drawCell(g, cp0, ox + v * cw, y + base)
                    v++
                }
            }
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
