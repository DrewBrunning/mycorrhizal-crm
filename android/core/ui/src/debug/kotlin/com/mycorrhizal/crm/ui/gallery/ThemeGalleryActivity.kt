package com.mycorrhizal.crm.ui.gallery

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.mycorrhizal.crm.ui.theme.DEFAULT_THEME_ID

/**
 * Debug-only host for [ThemeGalleryScreen]. Theme and mode come from intent extras:
 * `--es theme professional --ez dark true`. Unknown ids fall back to the default theme.
 */
class ThemeGalleryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val themeId = intent.getStringExtra(EXTRA_THEME) ?: DEFAULT_THEME_ID
        val dark = intent.getBooleanExtra(EXTRA_DARK, false)
        setContent { ThemeGalleryScreen(themeId = themeId, darkTheme = dark) }
    }

    companion object {
        const val EXTRA_THEME = "theme"
        const val EXTRA_DARK = "dark"
    }
}
