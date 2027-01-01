package dev.mt.term

import android.app.*
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.*
import android.widget.*
import java.io.File

class SettingsActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var shell: EditText
    private lateinit var keys: EditText
    private lateinit var list: LinearLayout
    private var skipSave = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 16, 32, 32) }

        title("المظهر والخط")
        lateinit var themeButton: Button
        themeButton = button("الثيم: ${prefs.theme.name}") {
            AlertDialog.Builder(this)
                .setSingleChoiceItems(Prefs.THEMES.map { it.name }.toTypedArray(), prefs.themeIndex) { d, i ->
                    prefs.themeIndex = i; themeButton.text = "الثيم: ${prefs.theme.name}"; d.dismiss()
                }.show()
        }
        val size = label("حجم الخط: ${prefs.fontSize.toInt()}")
        list.addView(SeekBar(this).apply {
            min = 8; max = 40; progress = prefs.fontSize.toInt()
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, v: Int, user: Boolean) {
                    if (user) { prefs.fontSize = v.toFloat(); size.text = "حجم الخط: $v" }
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        })

        title("الطرفية والشل")
        label("مسار الشل (يطبق على التبويبات الجديدة)")
        shell = field(prefs.shell)
        list.addView(Switch(this).apply {
            text = "إبقاء الشاشة مضاءة"; isChecked = prefs.keepScreenOn
            setOnCheckedChangeListener { _, on -> prefs.keepScreenOn = on }
        })
        label("أزرار الشريط (افصل بينها بمسافة):\nESC TAB CTRL ALT HOME END PGUP PGDN\nUP DOWN LEFT RIGHT CLR")
        keys = field(prefs.keys)

        title("النسخ الاحتياطي والاستعادة")
        button("تصدير نسخة احتياطية tar.gz") {
            save()
            pick(Intent.ACTION_CREATE_DOCUMENT, 1)
        }
        button("استعادة نسخة احتياطية") {
            confirm("ستُستبدل الإعدادات والملفات المتطابقة بالأسماء. أغلق البرامج التي تعدّل الملفات أولاً.") {
                pick(Intent.ACTION_OPEN_DOCUMENT, 2)
            }
        }
        title("")
        button("إعادة الإعدادات الافتراضية") { confirm("إعادة ضبط كل الإعدادات؟") { prefs.reset(); reload() } }

        setContentView(ScrollView(this).apply {
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            addView(list)
            setOnApplyWindowInsetsListener { v, i ->
                val r = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                v.setPadding(r.left, r.top, r.right, r.bottom); i
            }
        })
    }

    private fun label(s: String) = TextView(this).also { it.text = s; list.addView(it) }
    private fun title(s: String) { label(s).apply { textSize = 20f; setPadding(0, 40, 0, 12) } }
    private fun button(s: String, click: () -> Unit) =
        Button(this).also { it.text = s; it.isAllCaps = false; it.setOnClickListener { click() }; list.addView(it) }
    private fun field(s: String) = EditText(this).also {
        it.setText(s); it.isSingleLine = true; it.textDirection = View.TEXT_DIRECTION_LTR; list.addView(it)
    }
    private fun confirm(message: String, yes: () -> Unit) {
        AlertDialog.Builder(this).setMessage(message)
            .setPositiveButton("متابعة") { _, _ -> yes() }.setNegativeButton("إلغاء", null).show()
    }
    private fun pick(action: String, code: Int) {
        val i = Intent(action).addCategory(Intent.CATEGORY_OPENABLE)
        i.type = if (code == 1) "application/gzip" else "*/*"
        if (code == 1) i.putExtra(Intent.EXTRA_TITLE, "termus-backup-${System.currentTimeMillis()}.tar.gz")
        startActivityForResult(i, code)
    }
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        val uri: Uri = data?.data ?: return
        if (result != RESULT_OK) return
        val status = TextView(this).apply { text = "جارٍ العمل…"; setPadding(48, 32, 48, 32) }
        val dialog = AlertDialog.Builder(this).setView(status).setCancelable(false).show()
        val manager = BackupManager(this)
        val progress = { n: Int -> if (n % 20 == 0) runOnUiThread { status.text = "عولج $n ملف…" } }
        Thread {
            val outcome = runCatching { if (code == 1) manager.export(uri, progress) else manager.restore(uri, progress) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                dialog.dismiss()
                AlertDialog.Builder(this)
                    .setMessage(outcome.getOrElse { "فشلت العملية: ${it.message}" })
                    .setPositiveButton("حسناً") { _, _ -> if (code == 2 && outcome.isSuccess) reload() }
                    .setCancelable(false).show()
            }
        }.start()
    }
    private fun reload() { skipSave = true; recreate() }
    private fun save() {
        val path = shell.text.toString().trim()
        if (File(path).let { it.isFile && it.canExecute() }) prefs.shell = path
        else Toast.makeText(this, "مسار الشل غير قابل للتنفيذ، لم يُحفظ", Toast.LENGTH_LONG).show()
        prefs.keys = keys.text.toString()
    }
    override fun onPause() { if (!skipSave) save(); super.onPause() }
}
