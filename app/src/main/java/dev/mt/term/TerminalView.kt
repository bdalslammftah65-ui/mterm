package dev.mt.term

import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.*
import android.view.inputmethod.*
import android.widget.*
import kotlin.math.hypot

class TerminalView(c: Context) : View(c) {
    var handle = 0L
        set(v) { field = v; scroll = 0; last = -1; clearSelection(); fit(); invalidate() }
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

    // حالة التحديد المباشر على الشاشة (مثل Termux)
    private var selecting = false
    private var selR1 = 0
    private var selC1 = 0
    private var selR2 = 0
    private var selC2 = 0
    private var dragHandle = 0
    private var selPopup: PopupWindow? = null
    private val handleColor = 0xff2196f3.toInt()
    private val handleRadius = 11 * resources.displayMetrics.density
    private val handleTouch = 30 * resources.displayMetrics.density
    private val handlePath = Path()

    companion object {
        private const val CP_MASK = 0x001F_FFFF
        private const val BIT_BOLD = 1 shl 24
        private const val BIT_UNDERLINE = 1 shl 25
    }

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
            if (selecting) { clearSelection(); return true }
            requestFocus()
            context.getSystemService(InputMethodManager::class.java).showSoftInput(this@TerminalView, 0)
            return true
        }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, x: Float, y: Float): Boolean {
            if (selecting) return true
            dy -= y
            val lines = (dy / ch).toInt()
            if (lines != 0) { dy -= lines * ch; scroll = (scroll + lines).coerceIn(0, history); invalidate() }
            return true
        }
        override fun onLongPress(e: MotionEvent) = startSelectionAt(e.x, e.y)
    })
    private val zoom = ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            if (selecting) return false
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
    override fun onDetachedFromWindow() { removeCallbacks(tick); dismissPopup(); super.onDetachedFromWindow() }
    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { clearSelection(); fit() }
    fun rows() = ((height - paddingTop - paddingBottom) / ch).toInt().coerceAtLeast(2)
    fun cols() = ((width - paddingLeft - paddingRight) / cw).toInt().coerceAtLeast(2)
    private fun fit() { if (handle != 0L && width > 0) NativeBridge.resize(handle, rows(), cols()) }

    private fun handlePosStart(): PointF {
        val (r1, c1) = orderedSelection().first
        return PointF(paddingLeft + c1 * cw, paddingTop + (r1 + 1) * ch)
    }

    private fun handlePosEnd(): PointF {
        val (_, end) = orderedSelection()
        return PointF(paddingLeft + (end.second + 1) * cw, paddingTop + (end.first + 1) * ch)
    }

    private fun orderedSelection(): Pair<Pair<Int, Int>, Pair<Int, Int>> {
        val a = selR1 to selC1
        val b = selR2 to selC2
        return if (a.first < b.first || (a.first == b.first && a.second <= b.second)) a to b else b to a
    }

    private fun isSelected(r: Int, col: Int): Boolean {
        if (!selecting) return false
        val (s, e) = orderedSelection()
        if (r < s.first || r > e.first) return false
        if (s.first == e.first) return col in s.second..e.second
        return when (r) {
            s.first -> col >= s.second
            e.first -> col <= e.second
            else -> true
        }
    }

    private fun clampRow(y: Float) = ((y - paddingTop) / ch).toInt().coerceIn(0, (rows() - 1).coerceAtLeast(0))
    private fun clampCol(x: Float) = ((x - paddingLeft) / cw).toInt().coerceIn(0, (cols() - 1).coerceAtLeast(0))

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (selecting) {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val h1 = handlePosStart()
                    val h2 = handlePosEnd()
                    val d1 = hypot(e.x - (h1.x - handleRadius * 0.5f), e.y - (h1.y + handleRadius))
                    val d2 = hypot(e.x - (h2.x + handleRadius * 0.5f), e.y - (h2.y + handleRadius))
                    dragHandle = when {
                        d1 <= handleTouch && d1 <= d2 -> 1
                        d2 <= handleTouch -> 2
                        else -> 0
                    }
                    if (dragHandle != 0) {
                        dismissPopup()
                        return true
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (dragHandle != 0) {
                        val r = clampRow(e.y)
                        val col = clampCol(e.x)
                        if (dragHandle == 1) { selR1 = r; selC1 = col } else { selR2 = r; selC2 = col }
                        invalidate()
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragHandle != 0) {
                        dragHandle = 0
                        showSelectionBar()
                        return true
                    }
                }
            }
        }
        zoom.onTouchEvent(e)
        if (!zoom.isInProgress) gestures.onTouchEvent(e)
        return true
    }

    private fun snapshot(): Boolean {
        if (handle == 0L) return false
        var n = NativeBridge.snapshot(handle, scroll, frame)
        if (n < 0) { frame = IntArray(-n); n = NativeBridge.snapshot(handle, scroll, frame) }
        return n > 0
    }

    private fun startSelectionAt(x: Float, y: Float) {
        if (!snapshot()) return
        val r = clampRow(y).coerceAtMost((frame[0] - 1).coerceAtLeast(0))
        val cols = frame[1]
        val col = clampCol(x).coerceAtMost((cols - 1).coerceAtLeast(0))
        val row = 5 + r * cols * 3
        fun cpAt(i: Int) = frame[row + i * 3] and CP_MASK
        fun isWord(cp: Int) = cp != 0 && cp != 32

        var c1 = col
        var c2 = col
        if (isWord(cpAt(col))) {
            while (c1 > 0 && isWord(cpAt(c1 - 1))) c1--
            while (c2 + 1 < cols && isWord(cpAt(c2 + 1))) c2++
        } else {
            var lastNonSpace = cols - 1
            while (lastNonSpace > 0 && !isWord(cpAt(lastNonSpace))) lastNonSpace--
            if (isWord(cpAt(lastNonSpace))) {
                c1 = 0; c2 = lastNonSpace
            } else {
                c1 = 0; c2 = (cols - 1).coerceAtLeast(0)
            }
        }
        selecting = true
        selR1 = r; selC1 = c1
        selR2 = r; selC2 = c2
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        invalidate()
        showSelectionBar()
    }

    private fun selectedText(): String {
        if (!snapshot()) return ""
        val rows = frame[0]; val cols = frame[1]
        val (s, e) = orderedSelection()
        val sb = StringBuilder()
        for (r in s.first.coerceIn(0, rows - 1)..e.first.coerceIn(0, rows - 1)) {
            val from = if (r == s.first) s.second.coerceIn(0, cols - 1) else 0
            val to = if (r == e.first) e.second.coerceIn(0, cols - 1) else cols - 1
            val line = StringBuilder()
            for (col in from..to) {
                val cp = frame[5 + (r * cols + col) * 3] and CP_MASK
                if (cp != 0) line.appendCodePoint(cp)
            }
            sb.append(line.toString().trimEnd())
            if (r < e.first) sb.append('\n')
        }
        return sb.toString()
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

    private fun dismissPopup() {
        selPopup?.dismiss()
        selPopup = null
    }

    private fun clearSelection() {
        if (!selecting && selPopup == null) return
        selecting = false
        dragHandle = 0
        dismissPopup()
        invalidate()
    }

    private fun showSelectionBar() {
        dismissPopup()
        val ar = isAr()
        val d = resources.displayMetrics.density
        val bar = LinearLayout(context).apply {
            layoutDirection = if (ar) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            background = GradientDrawable().apply { setColor(0xff2b2b2b.toInt()); cornerRadius = 18 * d }
            setPadding((6 * d).toInt(), (2 * d).toInt(), (6 * d).toInt(), (2 * d).toInt())
        }
        val popup = PopupWindow(bar, -2, -2)
        popup.elevation = 8 * d
        fun item(label: String, action: () -> Unit) {
            bar.addView(TextView(context).apply {
                text = label
                textSize = 13.5f
                setTextColor(Color.WHITE)
                setPadding((14 * d).toInt(), (10 * d).toInt(), (14 * d).toInt(), (10 * d).toInt())
                setOnClickListener { action() }
            })
        }
        item(if (ar) "نسخ" else "Copy") {
            val txt = selectedText()
            if (txt.isNotEmpty()) copy(txt)
            clearSelection()
        }
        item(if (ar) "لصق" else "Paste") {
            clearSelection()
            paste()
        }
        item(if (ar) "الكل" else "All") {
            if (snapshot()) {
                selR1 = 0; selC1 = 0
                selR2 = (frame[0] - 1).coerceAtLeast(0)
                selC2 = (frame[1] - 1).coerceAtLeast(0)
                invalidate()
                showSelectionBar()
            }
        }

        val (start, _) = orderedSelection()
        val pos = IntArray(2)
        getLocationInWindow(pos)
        bar.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
        val bx = (pos[0] + paddingLeft + start.second * cw).toInt()
            .coerceIn((8 * d).toInt(), (width - bar.measuredWidth - 8 * d).toInt().coerceAtLeast(0))
        val byAbove = (pos[1] + paddingTop + start.first * ch - bar.measuredHeight - 10 * d).toInt()
        val byBelow = (pos[1] + paddingTop + (start.first + 1) * ch + 28 * d).toInt()
        val by = if (byAbove >= (8 * d).toInt()) byAbove else byBelow
        selPopup = popup
        popup.showAtLocation(this, Gravity.NO_GRAVITY, bx, by)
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

    private fun drawHandle(g: Canvas, x: Float, y: Float, isStart: Boolean) {
        val r = handleRadius
        val cx = if (isStart) x - r * 0.5f else x + r * 0.5f
        val cy = y + r
        p.color = handleColor
        p.isFakeBoldText = false
        p.isUnderlineText = false
        g.drawCircle(cx, cy, r, p)
        handlePath.reset()
        handlePath.moveTo(x, y)
        handlePath.lineTo(x, cy)
        handlePath.lineTo(cx, cy - r)
        handlePath.close()
        g.drawPath(handlePath, p)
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
            fun rawOf(i: Int) = if (i in 0 until cols) s[row + i * 3] else 0
            fun code(i: Int) = rawOf(i) and CP_MASK
            fun attr(i: Int) = rawOf(i) and (BIT_BOLD or BIT_UNDERLINE)
            fun textColor(i: Int): Int {
                val fg = s[row + i * 3 + 1]
                return if (fg == 0) theme.fg else fg
            }
            fun fgOf(i: Int) = if ((r == curRow && i == curCol) || isSelected(r, i)) Color.BLACK else textColor(i)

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

            // رسم الخلفيات والمؤشر والتحديد في مستطيلات مدمجة
            p.isFakeBoldText = false
            p.isUnderlineText = false
            var start = 0
            var color = 0
            for (v in 0..cols) {
                val bg = when {
                    v == cols -> 0
                    isSelected(r, src[v]) -> Color.WHITE
                    r == curRow && src[v] == curCol -> Color.WHITE
                    else -> s[row + src[v] * 3 + 2]
                }
                if (bg != color) {
                    if (color != 0) { p.color = color; g.drawRect(ox + start * cw, y, ox + v * cw, y + ch, p) }
                    start = v; color = bg
                }
            }

            // رسم النصوص: العربية كمقطع واحد مع فصل الألوان والسمات، وASCII مدمجاً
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
                    var segStart = v
                    var segColor = fgOf(src[v])
                    var segAttr = attr(src[v])
                    for (k in (v + 1)..vEnd) {
                        val nextColor = if (k < vEnd) fgOf(src[k]) else segColor + 1
                        val nextAttr = if (k < vEnd) attr(src[k]) else -1
                        if (nextColor != segColor || nextAttr != segAttr) {
                            g.save()
                            g.clipRect(ox + segStart * cw, y, ox + k * cw, y + ch)
                            p.color = segColor
                            p.isFakeBoldText = (segAttr and BIT_BOLD) != 0
                            p.isUnderlineText = (segAttr and BIT_UNDERLINE) != 0
                            drawArabicRun(g, len, left, width, y + base)
                            g.restore()
                            segStart = k
                            segColor = nextColor
                            segAttr = nextAttr
                        }
                    }
                    p.isFakeBoldText = false
                    p.isUnderlineText = false
                    v = vEnd
                } else if (cp0 in 33..126) {
                    val fg = fgOf(l0)
                    val at = attr(l0)
                    val runStart = v
                    var len = 0
                    while (v < cols) {
                        val ln = src[v]
                        val cpn = code(ln)
                        if (cpn == 32 && attr(ln) == at) {
                            chars[len++] = ' '
                            v++
                        } else if (cpn in 33..126 && fgOf(ln) == fg && attr(ln) == at) {
                            chars[len++] = cpn.toChar()
                            v++
                        } else break
                    }
                    p.color = fg
                    p.isFakeBoldText = (at and BIT_BOLD) != 0
                    p.isUnderlineText = (at and BIT_UNDERLINE) != 0
                    g.drawText(chars, 0, len, ox + runStart * cw, y + base, p)
                    p.isFakeBoldText = false
                    p.isUnderlineText = false
                } else {
                    val at = attr(l0)
                    p.color = fgOf(l0)
                    p.isFakeBoldText = (at and BIT_BOLD) != 0
                    p.isUnderlineText = (at and BIT_UNDERLINE) != 0
                    drawCell(g, cp0, ox + v * cw, y + base)
                    p.isFakeBoldText = false
                    p.isUnderlineText = false
                    v++
                }
            }
        }

        if (selecting) {
            val h1 = handlePosStart()
            val h2 = handlePosEnd()
            drawHandle(g, h1.x, h1.y, true)
            drawHandle(g, h2.x, h2.y, false)
        }
    }

    private fun write(text: String) {
        if (handle == 0L || text.isEmpty()) return
        clearSelection()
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
