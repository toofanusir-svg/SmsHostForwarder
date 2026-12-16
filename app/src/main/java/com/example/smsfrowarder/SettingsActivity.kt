package com.example.smsfrowarder

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.SeekBar
import android.widget.TextView

class SettingsActivity : BaseActivity() {

    private lateinit var settings: AppSettings

    private lateinit var rgLanguage:  RadioGroup
    private lateinit var rbEn:        RadioButton
    private lateinit var rbFa:        RadioButton
    private lateinit var rgTheme:     RadioGroup
    private lateinit var rbLight:     RadioButton
    private lateinit var rbDark:      RadioButton
    private lateinit var sbDelay:     SeekBar
    private lateinit var tvDelayVal:  TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        settings = AppSettings(this)

        rgLanguage  = findViewById(R.id.rgLanguage)
        rbEn        = findViewById(R.id.rbLangEn)
        rbFa        = findViewById(R.id.rbLangFa)
        rgTheme     = findViewById(R.id.rgTheme)
        rbLight     = findViewById(R.id.rbThemeLight)
        rbDark      = findViewById(R.id.rbThemeDark)
        sbDelay     = findViewById(R.id.sbSendDelay)
        tvDelayVal  = findViewById(R.id.tvSendDelayValue)

        if (settings.language == AppSettings.LANG_FA) rbFa.isChecked = true
        else rbEn.isChecked = true

        if (settings.theme == AppSettings.THEME_DARK) rbDark.isChecked = true
        else rbLight.isChecked = true

        sbDelay.max      = AppSettings.DELAY_MAX
        sbDelay.progress = settings.sendDelaySeconds
        updateDelayLabel(settings.sendDelaySeconds)

        sbDelay.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, v: Int, fromUser: Boolean) {
                updateDelayLabel(v)
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        findViewById<Button>(R.id.btnApplySettings).setOnClickListener { applyAndRestart() }
    }

    private fun updateDelayLabel(seconds: Int) {
        tvDelayVal.text = if (seconds == 0)
            getString(R.string.delay_instant)
        else
            getString(R.string.delay_seconds, seconds)
    }

    private fun applyAndRestart() {
        val newLang  = if (rbFa.isChecked) AppSettings.LANG_FA else AppSettings.LANG_EN
        val newTheme = if (rbDark.isChecked) AppSettings.THEME_DARK else AppSettings.THEME_LIGHT
        val newDelay = sbDelay.progress

        val langChanged  = newLang  != settings.language
        val themeChanged = newTheme != settings.theme

        settings.language         = newLang
        settings.theme            = newTheme
        settings.sendDelaySeconds = newDelay

        if (themeChanged) App.applyTheme(newTheme)

        if (langChanged || themeChanged) {
            startActivity(Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            })
        } else {
            finish()
        }
    }
}
