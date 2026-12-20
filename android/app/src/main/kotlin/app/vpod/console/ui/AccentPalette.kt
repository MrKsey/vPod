package app.vpod.console.ui

import androidx.compose.ui.graphics.Color

/**
 * Акцентные цвета карточек хостов (16 цветов, этап 15): для светлой и тёмной
 * темы используются разные оттенки, чтобы цвет оставался читаемым на фоне.
 * Значение -1 в hosts.accentColor — цвет по умолчанию (primary темы).
 */
object AccentPalette {
    const val NONE = -1
    const val COUNT = 16

    /** Индексы 0..15: красный, розовый, фиолетовый, … оранжевый. */
    private val lightColors = listOf(
        Color(0xFFD32F2F), // Red
        Color(0xFFC2185B), // Pink
        Color(0xFF7B1FA2), // Purple
        Color(0xFF512DA8), // Deep purple
        Color(0xFF303F9F), // Indigo
        Color(0xFF1976D2), // Blue
        Color(0xFF0288D1), // Light blue
        Color(0xFF0097A7), // Cyan
        Color(0xFF00796B), // Teal
        Color(0xFF388E3C), // Green
        Color(0xFF689F38), // Light green
        Color(0xFFAFB42B), // Lime
        Color(0xFFFBC02D), // Yellow
        Color(0xFFFFA000), // Amber
        Color(0xFFF57C00), // Orange
        Color(0xFFE64A19), // Deep orange
    )

    private val darkColors = listOf(
        Color(0xFFEF5350), // Red
        Color(0xFFF06292), // Pink
        Color(0xFFBA68C8), // Purple
        Color(0xFF9575CD), // Deep purple
        Color(0xFF7986CB), // Indigo
        Color(0xFF64B5F6), // Blue
        Color(0xFF4FC3F7), // Light blue
        Color(0xFF4DD0E1), // Cyan
        Color(0xFF4DB6AC), // Teal
        Color(0xFF81C784), // Green
        Color(0xFFAED581), // Light green
        Color(0xFFDCE775), // Lime
        Color(0xFFFFF176), // Yellow
        Color(0xFFFFD54F), // Amber
        Color(0xFFFFB74D), // Orange
        Color(0xFFFF8A65), // Deep orange
    )

    val names = listOf(
        "Red", "Pink", "Purple", "Deep purple", "Indigo", "Blue", "Light blue", "Cyan",
        "Teal", "Green", "Light green", "Lime", "Yellow", "Amber", "Orange", "Deep orange",
    )

    /** Цвет по индексу для текущей темы; null — цвет по умолчанию. */
    fun color(index: Int, darkTheme: Boolean): Color? {
        if (index !in 0 until COUNT) return null
        return if (darkTheme) darkColors[index] else lightColors[index]
    }

    /** Все цвета для выбора в диалоге/мастере. */
    fun colors(darkTheme: Boolean): List<Color> = if (darkTheme) darkColors else lightColors
}
