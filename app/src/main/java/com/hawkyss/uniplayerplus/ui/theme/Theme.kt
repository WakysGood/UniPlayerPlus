package com.hawkyss.uniplayerplus.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val UniDarkColorScheme = darkColorScheme(
    primary = UniPrimary,
    onPrimary = UniTextPrimary,
    primaryContainer = UniPrimaryVariant,
    onPrimaryContainer = UniTextPrimary,
    secondary = UniPrimary,
    onSecondary = UniTextPrimary,
    background = UniBackground,
    onBackground = UniTextPrimary,
    surface = UniSurface,
    onSurface = UniTextPrimary,
    surfaceVariant = UniSurfaceVariant,
    onSurfaceVariant = UniTextSecondary,
    outline = UniDivider,
    error = UniError,
    onError = UniBackground,
    inverseSurface = UniSurfaceVariant,
    inverseOnSurface = UniTextPrimary,
    inversePrimary = UniPrimaryVariant
)

@Composable
fun UniPlayerPlusTheme(
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = UniBackground.toArgb()
            window.navigationBarColor = UniBackground.toArgb()
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }
    }

    MaterialTheme(
        colorScheme = UniDarkColorScheme,
        typography = UniTypography,
        content = content
    )
}
