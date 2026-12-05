package app.varesa

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color as GraphicsColor
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Varesa theme computation.
 *
 * Supports:
 * - Dark / light / system appearance ([VaresaStore.appearanceMode]).
 * - Manual accent colour selection ([VaresaStore.accentColor]).
 * - Dynamic Material You colours derived from the wallpaper (API 31+), falling back
 *   to the default Varesa colours on older devices or when dynamic colour is unavailable.
 *
 * Resolution priority:
 *   1. Manual accent colour (used as the primary, light/dark per appearance mode).
 *   2. Dynamic Material You colour (API 31+, light/dark per appearance mode).
 *   3. Default custom Varesa colours.
 */
object VaresaTheme {

    private const val DEFAULT_DARK_PRIMARY = 0xFFB58AFF.toInt()   // VaresaViolet
    private const val DEFAULT_LIGHT_PRIMARY = 0xFF8050C8.toInt()

    private const val BACKGROUND_DARK = 0xFF101016.toInt()
    private const val SURFACE_DARK = 0xFF1D1B28.toInt()
    private const val BACKGROUND_LIGHT = 0xFFF5F1FA.toInt()
    private const val SURFACE_LIGHT = 0xFFFFFFFF.toInt()

    /** Resolves whether the UI should currently be dark for the given appearance mode. */
    fun isDarkMode(context: Context, appearanceMode: String): Boolean = when (appearanceMode) {
        "system" ->
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        else -> appearanceMode == "dark"
    }

    /**
     * Builds the Material3 [ColorScheme] for Varesa given the current appearance mode
     * and optional manual accent colour.
     */
    fun colorScheme(context: Context, appearanceMode: String, accentColor: String?): ColorScheme {
        val dark = isDarkMode(context, appearanceMode)
        return when {
            accentColor != null -> manualAccentScheme(dark, accentColor!!)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> dynamicScheme(context, dark)
            else -> defaultScheme(dark)
        }
    }

    private fun manualAccentScheme(dark: Boolean, accentHex: String): ColorScheme {
        val primary = parseColor(accentHex)
        return if (dark) {
            darkColorScheme(
                primary = primary,
                background = Color(BACKGROUND_DARK),
                surface = Color(SURFACE_DARK),
            )
        } else {
            lightColorScheme(
                primary = primary,
                background = Color(BACKGROUND_LIGHT),
                surface = Color(SURFACE_LIGHT),
            )
        }
    }

    @SuppressLint("NewApi")
    private fun dynamicScheme(context: Context, dark: Boolean): ColorScheme =
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)

    private fun defaultScheme(dark: Boolean): ColorScheme =
        if (dark) {
            darkColorScheme(
                primary = Color(DEFAULT_DARK_PRIMARY),
                background = Color(BACKGROUND_DARK),
                surface = Color(SURFACE_DARK),
            )
        } else {
            lightColorScheme(
                primary = Color(DEFAULT_LIGHT_PRIMARY),
                background = Color(BACKGROUND_LIGHT),
                surface = Color(SURFACE_LIGHT),
            )
        }

    private fun parseColor(hex: String): Color = Color(GraphicsColor.parseColor(hex))
}
