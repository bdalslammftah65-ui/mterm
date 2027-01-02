package dev.mt.term

import android.app.*
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.*
import android.provider.Settings
import android.view.*
import android.widget.*
import java.io.File

class MainActivity : Activity() {
    private lateinit var term: TerminalView
    private lateinit var keyBar: LinearLayout
    private var ctrlKey: TextView? = null
    private var altKey: TextView? = null
    private var current = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        term = TerminalView(this)
        term.onModifiers = { mark(ctrlKey, term.ctrl); mark(altKey, term.alt) }

        val menuBtn = TextView(this).apply {
            text = "\u2630"
            textSize = 18f
            setTextColor(0x99ffffff.toInt())
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener { showMenu() }
        }

        val termBox = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(term, FrameLayout.LayoutParams(-1, -1))
            addView(menuBtn, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        }

        keyBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(2), dp(2), dp(2), dp(4))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setBackgroundColor(Color.BLACK)
            addView(termBox, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(keyBar, LinearLayout.LayoutParams(-1, -2))
            setOnApplyWindowInsetsListener { v, i ->
                val r = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(r.left, r.top, r.right, r.bottom); i
            }
        }
        setContentView(root)
        window.statusBarColor = Color.BLACK
        window.navigationBarColor = Color.BLACK
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        term.onTick = ::diagnose
        term.post { boot(termBox) }
    }

    private fun boot(termBox: FrameLayout) {
        if (Sessions.tabs.isNotEmpty()) { select(0); return }
        if (AlpineSetup.isReady(this)) { newTab(); return }
        if (!AlpineSetup.isBundled(this)) {
            Toast.makeText(this, "Alpine: ${AlpineSetup.lastError}", Toast.LENGTH_LONG).show()
            newTab()
            return
        }

        val ar = Strings.of(this).isArabic
        val overlay = TextView(this).apply {
            text = if (ar) "جاري تجهيز البيئة..." else "Setting up Linux environment..."
            textSize = 15f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(0xe6000000.toInt())
        }
        termBox.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        Thread {
            val ok = AlpineSetup.installIfNeeded(applicationContext)
            runOnUiThread {
                termBox.removeView(overlay)
                if (!ok) Toast.makeText(this, "Alpine: ${AlpineSetup.lastError}", Toast.LENGTH_LONG).show()
                if (!isFinishing && Sessions.tabs.isEmpty()) newTab()
            }
        }.start()
    }

    override fun onResume() { super.onResume(); term.applyPrefs(); buildKeys() }

    private fun buildKeys() {
        keyBar.removeAllViews()
        ctrlKey = null
        altKey = null
        val names = Prefs(this).keys.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (names.isEmpty()) return
        names.chunked((names.size + 1) / 2).forEach { group ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            group.forEach { row.addView(makeKey(it)) }
            keyBar.addView(row, LinearLayout.LayoutParams(-1, dp(38)))
        }
        mark(ctrlKey, term.ctrl)
        mark(altKey, term.alt)
    }

    private fun makeKey(name: String): View = when (name.uppercase()) {
        "ESC" -> keyText("ESC") { term.send("\u001b") }
        "TAB" -> keyText("TAB") { term.send("\t") }
        "CTRL" -> keyText("CTRL") { term.ctrl = !term.ctrl }.also { ctrlKey = it }
        "ALT" -> keyText("ALT") { term.alt = !term.alt }.also { altKey = it }
        "HOME" -> keyText("HOME") { term.send("\u001b[H") }
        "END" -> keyText("END") { term.send("\u001b[F") }
        "PGUP" -> keyText("PGUP") { term.send("\u001b[5~") }
        "PGDN" -> keyText("PGDN") { term.send("\u001b[6~") }
        "UP" -> keyIcon(R.drawable.ic_arrow_up) { term.arrow('A') }
        "DOWN" -> keyIcon(R.drawable.ic_arrow_down) { term.arrow('B') }
        "RIGHT" -> keyIcon(R.drawable.ic_arrow_right) { term.arrow('C') }
        "LEFT" -> keyIcon(R.drawable.ic_arrow_left) { term.arrow('D') }
        "CLR" -> keyText("CLR") { term.clearLine() }.apply {
            setTextColor(0xffff6b6b.toInt())
            setOnLongClickListener { term.clearScreen(); true }
        }
        else -> keyText(name) { term.send(name) }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun keyText(label: String, click: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 12f
        gravity = Gravity.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        setTextColor(0xffdddddd.toInt())
        isFocusable = false
        layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
        setOnClickListener { click() }
    }

    private fun keyIcon(resId: Int, click: () -> Unit) = ImageButton(this).apply {
        setImageResource(resId)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        background = null
        isFocusable = false
        layoutParams = LinearLayout.LayoutParams(0, -1, 1f)
        setOnClickListener { click() }
    }

    private fun mark(key: TextView?, on: Boolean) {
        key ?: return
        key.setTextColor(if (on) 0xff00e676.toInt() else 0xffdddddd.toInt())
        key.setBackgroundColor(if (on) 0xff1b2e22.toInt() else Color.TRANSPARENT)
    }

    private fun showMenu() {
        val t = Strings.of(this)
        val items = mutableListOf<String>()
        Sessions.tabs.forEachIndexed { i, tab -> items.add(if (i == current) "\u25cf ${tab.name}" else tab.name) }
        val newIdx = items.size; items.add(t.newSession)
        val renameIdx = items.size; items.add(t.renameSession)
        val closeIdx = items.size; items.add(t.closeSession)
        val settingsIdx = items.size; items.add(t.openSettings)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(t.appName)
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    newIdx -> newTab()
                    renameIdx -> Sessions.tabs.getOrNull(current)?.let(::rename)
                    closeIdx -> close()
                    settingsIdx -> startActivity(Intent(this, SettingsActivity::class.java))
                    else -> select(which)
                }
            }.show()
    }

    private fun newTab() {
        val customShell = Prefs(this).shell
        val shell = when {
            customShell != Prefs.SHELL && File(customShell).canExecute() -> customShell
            AlpineSetup.isReady(this) -> AlpineSetup.launcher(this).path
            File(customShell).canExecute() -> customShell
            else -> Prefs.SHELL
        }
        val h = NativeBridge.create(shell, filesDir.path, term.rows(), term.cols())
        if (h == 0L) { Toast.makeText(this, Strings.of(this).ptyFail, Toast.LENGTH_LONG).show(); return }
        Sessions.tabs.add(Tab(h, "sh ${Sessions.tabs.size + 1}"))
        select(Sessions.tabs.lastIndex)
        updateService()
    }
    private fun select(i: Int) {
        current = i.coerceIn(0, Sessions.tabs.lastIndex)
        term.handle = Sessions.tabs[current].handle
        term.requestFocus()
    }
    private fun close() {
        if (Sessions.tabs.isEmpty()) return
        val tab = Sessions.tabs.removeAt(current)
        term.handle = 0
        NativeBridge.destroy(tab.handle)
        if (Sessions.tabs.isEmpty()) { stopService(Intent(this, TerminalService::class.java)); finish() }
        else { select(current); updateService() }
    }
    private fun updateService() { startForegroundService(Intent(this, TerminalService::class.java)) }
    private fun rename(tab: Tab) {
        val t = Strings.of(this)
        val input = EditText(this).apply { setText(tab.name) }
        AlertDialog.Builder(this).setTitle(t.sessionNameTitle).setView(input)
            .setPositiveButton(t.saveBtn) { _, _ -> tab.name = input.text.toString(); updateService() }.show()
    }
    private fun diagnose() {
        val tab = Sessions.tabs.getOrNull(current) ?: return
        val code = NativeBridge.exitCode(tab.handle)
        if (code == Int.MIN_VALUE || tab.reported || isFinishing) return
        tab.reported = true
        val t = Strings.of(this)
        val msg = when {
            code == -9 -> t.sigkillMsg
            code < 0 -> t.signalFmt.format(-code)
            else -> t.exitCodeFmt.format(code)
        }
        val d = AlertDialog.Builder(this).setTitle(tab.name).setMessage(msg).setPositiveButton(t.okBtn, null)
        if (code == -9) {
            d.setNeutralButton(t.batteryBtn) { _, _ -> open(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) }
            d.setNegativeButton(t.devOptsBtn) { _, _ -> open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS) }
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
