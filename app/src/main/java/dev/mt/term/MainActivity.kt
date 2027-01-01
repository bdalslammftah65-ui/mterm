package dev.mt.term

import android.app.*
import android.content.Intent
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.*
import java.io.File

class MainActivity : Activity() {
    private lateinit var term: TerminalView
    private lateinit var bar: LinearLayout
    private lateinit var keys: LinearLayout
    private var ctrlKey: Button? = null
    private var altKey: Button? = null
    private var current = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        term = TerminalView(this)
        bar = LinearLayout(this)
        keys = LinearLayout(this)
        term.onModifiers = { mark(ctrlKey, "Ctrl", term.ctrl); mark(altKey, "Alt", term.alt) }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            addView(HorizontalScrollView(context).apply { addView(bar) })
            addView(term, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(HorizontalScrollView(context).apply { addView(keys) })
            setOnApplyWindowInsetsListener { v, i ->
                val r = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(r.left, r.top, r.right, r.bottom); i
            }
        }
        setContentView(root)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        term.onTick = ::diagnose
        term.post { if (Sessions.tabs.isEmpty()) newTab() else select(0) }
    }

    override fun onResume() { super.onResume(); term.applyPrefs(); buildKeys() }

    private fun mark(key: Button?, label: String, on: Boolean) {
        key ?: return
        key.text = if (on) "● $label" else label
        key.backgroundTintList = if (on) android.content.res.ColorStateList.valueOf(0xffffb300.toInt()) else null
        key.setTextColor(if (on) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
    }
    private fun buildKeys() {
        term.ctrl = false; term.alt = false
        keys.removeAllViews(); ctrlKey = null; altKey = null
        for (k in Prefs(this).keys.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            keys.addView(when (k) {
                "CTRL" -> button("Ctrl") { term.ctrl = !term.ctrl }.also { ctrlKey = it }
                "ALT" -> button("Alt") { term.alt = !term.alt }.also { altKey = it }
                "ESC" -> button("Esc") { term.send("\u001b") }
                "TAB" -> button("Tab") { term.send("\t") }
                "UP" -> button("↑") { term.arrow('A') }
                "DOWN" -> button("↓") { term.arrow('B') }
                "RIGHT" -> button("→") { term.arrow('C') }
                "LEFT" -> button("←") { term.arrow('D') }
                else -> button(k) { term.send(k) }
            })
        }
    }
    private fun button(label: String, click: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; isFocusable = false; minWidth = 0; minimumWidth = 0
        setOnClickListener { click() }
    }
    private fun newTab() {
        val shell = Prefs(this).shell.takeIf { File(it).canExecute() } ?: Prefs.SHELL
        val h = NativeBridge.create(shell, filesDir.path, term.rows(), term.cols())
        if (h == 0L) { Toast.makeText(this, "تعذر فتح PTY", Toast.LENGTH_LONG).show(); return }
        Sessions.tabs.add(Tab(h, "sh ${Sessions.tabs.size + 1}"))
        select(Sessions.tabs.lastIndex)
        updateService()
    }
    private fun select(i: Int) {
        current = i.coerceIn(0, Sessions.tabs.lastIndex)
        term.handle = Sessions.tabs[current].handle
        term.requestFocus()
        renderTabs()
    }
    private fun close() {
        if (Sessions.tabs.isEmpty()) return
        val t = Sessions.tabs.removeAt(current)
        term.handle = 0
        NativeBridge.destroy(t.handle)
        if (Sessions.tabs.isEmpty()) { stopService(Intent(this, TerminalService::class.java)); finish() }
        else { select(current); updateService() }
    }
    private fun renderTabs() {
        bar.removeAllViews()
        Sessions.tabs.forEachIndexed { i, t ->
            bar.addView(button(if (i == current) "● ${t.name}" else t.name) { select(i) }.apply {
                setOnLongClickListener { rename(t); true }
            })
        }
        bar.addView(button("+") { newTab() })
        bar.addView(button("×") { close() })
        bar.addView(button("⚙") { startActivity(Intent(this, SettingsActivity::class.java)) })
    }
    private fun updateService() { startForegroundService(Intent(this, TerminalService::class.java)) }
    private fun rename(t: Tab) {
        val input = EditText(this).apply { setText(t.name) }
        AlertDialog.Builder(this).setTitle("اسم التبويب").setView(input)
            .setPositiveButton("حفظ") { _, _ -> t.name = input.text.toString(); renderTabs(); updateService() }.show()
    }
    private fun diagnose() {
        val t = Sessions.tabs.getOrNull(current) ?: return
        val code = NativeBridge.exitCode(t.handle)
        if (code == Int.MIN_VALUE || t.reported || isFinishing) return
        t.reported = true
        val msg = if (code == -9)
            "أُنهيت العملية بإشارة SIGKILL (9). الأسباب المحتملة: Phantom Process Killer، أو توفير البطارية، أو نقص الذاكرة، أو أمر kill يدوي. " +
            "استثنِ التطبيق من توفير البطارية، وفي أندرويد 14+ فعّل من خيارات المطور «تعطيل قيود العمليات الفرعية» إن وُجد."
        else if (code < 0) "انتهت العملية بالإشارة ${-code}." else "انتهت العملية برمز $code."
        val d = AlertDialog.Builder(this).setTitle(t.name).setMessage(msg).setPositiveButton("حسناً", null)
        if (code == -9) {
            d.setNeutralButton("البطارية") { _, _ -> open(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) }
            d.setNegativeButton("خيارات المطور") { _, _ -> open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
        }
        d.show()
    }
    private fun open(action: String) {
        runCatching { startActivity(Intent(action)) }.onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
    }
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.action == KeyEvent.ACTION_DOWN && e.isCtrlPressed && e.isShiftPressed) {
            val n = Sessions.tabs.size
            when (e.keyCode) {
                KeyEvent.KEYCODE_T -> { newTab(); return true }
                KeyEvent.KEYCODE_W -> { close(); return true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (n > 0) { select((current + 1) % n); return true }
                KeyEvent.KEYCODE_DPAD_LEFT -> if (n > 0) { select((current + n - 1) % n); return true }
            }
        }
        return super.dispatchKeyEvent(e)
    }
}
