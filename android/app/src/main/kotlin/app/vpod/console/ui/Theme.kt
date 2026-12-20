package app.vpod.console.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/** Режим темы (раздел 9 ТЗ): системная / светлая / тёмная. */
const val THEME_SYSTEM = "system"
const val THEME_LIGHT = "light"
const val THEME_DARK = "dark"

private val LightColors = lightColorScheme(
    primary = Color(0xFF0E6E6A),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF9CF2EC),
    onPrimaryContainer = Color(0xFF00201E),
    secondary = Color(0xFF4A635F),
    onSecondary = Color.White,
    background = Color(0xFFF6F9F8),
    onBackground = Color(0xFF171D1C),
    surface = Color(0xFFF6F9F8),
    onSurface = Color(0xFF171D1C),
    surfaceVariant = Color(0xFFDAE5E3),
    onSurfaceVariant = Color(0xFF3F4948),
    error = Color(0xFFBA1A1A),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF4FD8D0),
    onPrimary = Color(0xFF003735),
    primaryContainer = Color(0xFF00504C),
    onPrimaryContainer = Color(0xFF9CF2EC),
    secondary = Color(0xFFB1CCC8),
    onSecondary = Color(0xFF1C3532),
    background = Color(0xFF0E1622),
    onBackground = Color(0xFFE0E3E2),
    surface = Color(0xFF0E1622),
    onSurface = Color(0xFFE0E3E2),
    surfaceVariant = Color(0xFF26323C),
    onSurfaceVariant = Color(0xFFBEC8C6),
    error = Color(0xFFFFB4AB),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

/**
 * Тема приложения: светлая/тёмная (по системной теме или выбору пользователя)
 * и динамические цвета Material You на Android 12+ (раздел 9 ТЗ).
 */
@Composable
fun VpodTheme(
    themeMode: String = THEME_SYSTEM,
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (themeMode) {
        THEME_LIGHT -> false
        THEME_DARK -> true
        else -> isSystemInDarkTheme()
    }
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }
    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}
