package dev.mt.term

import android.content.Context
import org.json.JSONObject

class Theme(val name: String, val bg: Int, val fg: Int, val cursor: Int)

class Prefs(c: Context) {
    private val sp = c.applicationContext.getSharedPreferences("mterm", Context.MODE_PRIVATE)

    var lang: String
        get() = sp.getString("lang", "system") ?: "system"
        set(v) = sp.edit().putString("lang", v).apply()
    var themeIndex: Int
        get() = sp.getInt("theme", 0).coerceIn(0, THEMES.lastIndex)
        set(v) = sp.edit().putInt("theme", v).apply()
    val theme get() = THEMES[themeIndex]
    var fontSize: Float
        get() = sp.getFloat("font", 14f).coerceIn(8f, 40f)
        set(v) = sp.edit().putFloat("font", v.coerceIn(8f, 40f)).apply()
    var shell: String
        get() = sp.getString("shell", SHELL) ?: SHELL
        set(v) = sp.edit().putString("shell", v).apply()
    var keepScreenOn: Boolean
        get() = sp.getBoolean("awake", false)
        set(v) = sp.edit().putBoolean("awake", v).apply()
    var keys: String
        get() = sp.getString("bar_keys", KEYS) ?: KEYS
        set(v) = sp.edit().putString("bar_keys", v.trim().ifEmpty { KEYS }).apply()

    fun reset() = sp.edit().clear().apply()

    fun toJson(): String = JSONObject()
        .put("lang", lang)
        .put("theme", themeIndex).put("font", fontSize.toDouble())
        .put("shell", shell).put("awake", keepScreenOn).put("bar_keys", keys).toString()

    fun fromJson(text: String) {
        val j = JSONObject(text)
        lang = j.optString("lang", "system")
        themeIndex = j.optInt("theme", 0)
        fontSize = j.optDouble("font", 14.0).toFloat()
        shell = j.optString("shell", SHELL)
        keepScreenOn = j.optBoolean("awake", false)
        keys = j.optString("bar_keys", KEYS)
    }

    companion object {
        const val SHELL = "/system/bin/sh"
        const val KEYS = "ESC / - HOME UP END PGUP TAB CTRL ALT LEFT DOWN RIGHT CLR"
        val LANGS = listOf("system", "ar", "en")
        val THEMES = listOf(
            Theme("Dark", 0xff101010.toInt(), 0xffdddddd.toInt(), 0xffaaaaaa.toInt()),
            Theme("OLED Black", 0xff000000.toInt(), 0xffdddddd.toInt(), 0xffaaaaaa.toInt()),
            Theme("Dracula", 0xff282a36.toInt(), 0xfff8f8f2.toInt(), 0xffbd93f9.toInt()),
            Theme("Light", 0xfffafafa.toInt(), 0xff202020.toInt(), 0xff555555.toInt()))
    }
}
