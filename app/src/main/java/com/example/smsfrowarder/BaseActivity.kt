package com.example.smsfrowarder

import android.content.Context
import android.content.res.Configuration
import android.os.Bundle
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import java.util.Locale

/**
 * Parent for every Activity.
 * - Wraps Context with the user's chosen locale.
 * - Opts out of edge-to-edge so the app does NOT extend under the status/nav bars.
 *   This prevents notch/punch-hole devices from rendering toolbar and bottom buttons
 *   behind system UI chrome when the launcher has enabled "full-screen" mode.
 */
abstract class BaseActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: Context) {
        val lang   = AppSettings(newBase).language
        val locale = Locale(lang)
        Locale.setDefault(locale)
        val config = Configuration(newBase.resources.configuration)
        config.setLocale(locale)
        super.attachBaseContext(newBase.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Explicitly disable edge-to-edge / full-screen decoration so the
        // system decorates the window with status bar and navigation bar insets.
        // This is the safest fix for notch/punch-hole overlap issues without
        // needing WindowInsetsController padding tweaks per-layout.
        WindowCompat.setDecorFitsSystemWindows(window, true)

        // Prevent the app from going full-screen even if the system/launcher
        // tries to push FLAG_FULLSCREEN on behalf of immersive mode.
        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)

        super.onCreate(savedInstanceState)
    }
}
