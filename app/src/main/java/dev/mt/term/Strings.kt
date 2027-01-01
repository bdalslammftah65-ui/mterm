package dev.mt.term

import android.content.Context
import java.util.Locale

class Texts(
    val isArabic: Boolean,
    val appName: String,
    val langTitle: String,
    val langSystem: String,
    val langArabic: String,
    val langEnglish: String,
    val appearanceTitle: String,
    val themePrefix: String,
    val fontSizePrefix: String,
    val terminalTitle: String,
    val shellLabel: String,
    val keepScreenOn: String,
    val keysLabel: String,
    val backupTitle: String,
    val exportBtn: String,
    val restoreBtn: String,
    val restoreWarn: String,
    val resetBtn: String,
    val resetWarn: String,
    val continueBtn: String,
    val cancelBtn: String,
    val okBtn: String,
    val saveBtn: String,
    val working: String,
    val processedFmt: String,
    val failedFmt: String,
    val badShell: String,
    val newSession: String,
    val renameSession: String,
    val closeSession: String,
    val openSettings: String,
    val sessionNameTitle: String,
    val ptyFail: String,
    val sigkillMsg: String,
    val signalFmt: String,
    val exitCodeFmt: String,
    val batteryBtn: String,
    val devOptsBtn: String,
    val backupPrefix: String,
)

object Strings {
    private val AR = Texts(
        isArabic = true,
        appName = "أونيكس",
        langTitle = "اللغة",
        langSystem = "تلقائي (حسب النظام)",
        langArabic = "العربية",
        langEnglish = "English",
        appearanceTitle = "المظهر والخط",
        themePrefix = "الثيم",
        fontSizePrefix = "حجم الخط",
        terminalTitle = "الطرفية والشل",
        shellLabel = "مسار الشل (يطبق على التبويبات الجديدة)",
        keepScreenOn = "إبقاء الشاشة مضاءة",
        keysLabel = "أزرار الشريط (افصل بينها بمسافة):\nESC TAB CTRL ALT HOME END PGUP PGDN\nUP DOWN LEFT RIGHT CLR",
        backupTitle = "النسخ الاحتياطي والاستعادة",
        exportBtn = "تصدير نسخة احتياطية tar.gz",
        restoreBtn = "استعادة نسخة احتياطية",
        restoreWarn = "ستُستبدل الإعدادات والملفات المتطابقة بالأسماء. أغلق البرامج التي تعدّل الملفات أولاً.",
        resetBtn = "إعادة الإعدادات الافتراضية",
        resetWarn = "إعادة ضبط كل الإعدادات؟",
        continueBtn = "متابعة",
        cancelBtn = "إلغاء",
        okBtn = "حسناً",
        saveBtn = "حفظ",
        working = "جارٍ العمل…",
        processedFmt = "عولج %d ملف…",
        failedFmt = "فشلت العملية: %s",
        badShell = "مسار الشل غير قابل للتنفيذ، لم يُحفظ",
        newSession = "+ جلسة جديدة",
        renameSession = "إعادة تسمية الجلسة",
        closeSession = "× إغلاق الجلسة الحالية",
        openSettings = "⚙ الإعدادات والنسخ الاحتياطي",
        sessionNameTitle = "اسم الجلسة",
        ptyFail = "تعذر فتح PTY",
        sigkillMsg = "أُنهيت العملية بإشارة SIGKILL (9). الأسباب المحتملة: Phantom Process Killer، أو توفير البطارية، أو نقص الذاكرة، أو أمر kill يدوي. استثنِ التطبيق من توفير البطارية، وفي أندرويد 14+ فعّل من خيارات المطور «تعطيل قيود العمليات الفرعية» إن وُجد.",
        signalFmt = "انتهت العملية بالإشارة %d.",
        exitCodeFmt = "انتهت العملية برمز %d.",
        batteryBtn = "البطارية",
        devOptsBtn = "خيارات المطور",
        backupPrefix = "onyx-backup"
    )

    private val EN = Texts(
        isArabic = false,
        appName = "Onyx",
        langTitle = "Language",
        langSystem = "System default",
        langArabic = "العربية",
        langEnglish = "English",
        appearanceTitle = "Appearance & Font",
        themePrefix = "Theme",
        fontSizePrefix = "Font size",
        terminalTitle = "Terminal & Shell",
        shellLabel = "Shell path (applies to new sessions)",
        keepScreenOn = "Keep screen on",
        keysLabel = "Key bar buttons (space-separated):\nESC TAB CTRL ALT HOME END PGUP PGDN\nUP DOWN LEFT RIGHT CLR",
        backupTitle = "Backup & Restore",
        exportBtn = "Export tar.gz backup",
        restoreBtn = "Restore backup",
        restoreWarn = "Matching files and settings will be overwritten. Close programs editing files first.",
        resetBtn = "Reset to defaults",
        resetWarn = "Reset all settings?",
        continueBtn = "Continue",
        cancelBtn = "Cancel",
        okBtn = "OK",
        saveBtn = "Save",
        working = "Working…",
        processedFmt = "Processed %d files…",
        failedFmt = "Operation failed: %s",
        badShell = "Shell path is not executable, not saved",
        newSession = "+ New session",
        renameSession = "Rename session",
        closeSession = "× Close current session",
        openSettings = "⚙ Settings & Backup",
        sessionNameTitle = "Session name",
        ptyFail = "Failed to open PTY",
        sigkillMsg = "Process was killed with SIGKILL (9). Possible causes: Phantom Process Killer, battery optimization, low memory, or manual kill. Exempt the app from battery optimization, and on Android 14+ enable \"Disable child process restrictions\" in Developer Options if available.",
        signalFmt = "Process exited with signal %d.",
        exitCodeFmt = "Process exited with code %d.",
        batteryBtn = "Battery",
        devOptsBtn = "Developer options",
        backupPrefix = "onyx-backup"
    )

    fun of(context: Context): Texts = when (Prefs(context).lang) {
        "ar" -> AR
        "en" -> EN
        else -> if (Locale.getDefault().language == "ar") AR else EN
    }

    fun langLabel(t: Texts, code: String): String = when (code) {
        "ar" -> t.langArabic
        "en" -> t.langEnglish
        else -> t.langSystem
    }
}
