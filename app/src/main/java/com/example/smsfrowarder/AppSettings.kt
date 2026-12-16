package com.example.smsfrowarder

import android.content.Context
import android.content.SharedPreferences

class AppSettings(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("app_settings", Context.MODE_PRIVATE)

    companion object {
        const val LANG_EN = "en"
        const val LANG_FA = "fa"

        const val THEME_LIGHT = "light"
        const val THEME_DARK  = "dark"

        private const val KEY_LANGUAGE    = "language"
        private const val KEY_THEME       = "theme"
        private const val KEY_SEND_DELAY  = "send_delay_seconds"

        const val DELAY_MIN     = 0
        const val DELAY_MAX     = 30
        const val DELAY_DEFAULT = 10
    }

    var language: String
        get()      = prefs.getString(KEY_LANGUAGE, LANG_EN) ?: LANG_EN
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value).apply()

    var theme: String
        get()      = prefs.getString(KEY_THEME, THEME_LIGHT) ?: THEME_LIGHT
        set(value) = prefs.edit().putString(KEY_THEME, value).apply()

    /** تأخیر نمایش دیالوگ تأیید ارسال (ثانیه)؛ 0 = ارسال فوری بدون دیالوگ */
    var sendDelaySeconds: Int
        get()      = prefs.getInt(KEY_SEND_DELAY, DELAY_DEFAULT)
        set(value) = prefs.edit().putInt(KEY_SEND_DELAY, value.coerceIn(DELAY_MIN, DELAY_MAX)).apply()
}
