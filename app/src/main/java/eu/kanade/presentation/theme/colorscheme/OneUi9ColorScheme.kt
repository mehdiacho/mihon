package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

/**
 * Colors for One UI 9 theme.
 *
 * Dark mode uses deep charcoal glass layers (#0E0F12 canvas, #181A1F cards, #22252C elevated)
 * paired with One UI Blue (#4E8BFF) and crisp emerald download badges (#34D399).
 * Light mode uses frosted porcelain (#F3F5F9 canvas, #FFFFFF cards) with vivid #2563EB accents.
 */
internal object OneUi9ColorScheme : BaseColorScheme() {

    override val darkScheme = darkColorScheme(
        primary = Color(0xFF4E8BFF),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFF1A2D4F),
        onPrimaryContainer = Color(0xFFDCE8FF),
        inversePrimary = Color(0xFF2563EB),
        secondary = Color(0xFF4E8BFF), // Unread badge
        onSecondary = Color(0xFFFFFFFF), // Unread badge text
        secondaryContainer = Color(0xFF1E2D47), // Navigation pill active capsule
        onSecondaryContainer = Color(0xFFDCE8FF), // Navigation pill active icon
        tertiary = Color(0xFF34D399), // Downloaded badge
        onTertiary = Color(0xFF042F1E), // Downloaded badge text
        tertiaryContainer = Color(0xFF0D3B2A),
        onTertiaryContainer = Color(0xFFA7F3D0),
        background = Color(0xFF0E0F12),
        onBackground = Color(0xFFF4F6FA),
        surface = Color(0xFF0E0F12),
        onSurface = Color(0xFFF4F6FA),
        surfaceVariant = Color(0xFF181A1F),
        onSurfaceVariant = Color(0xFF9CA3B2),
        surfaceTint = Color(0xFF4E8BFF),
        inverseSurface = Color(0xFFF4F6FA),
        inverseOnSurface = Color(0xFF0E0F12),
        error = Color(0xFFF87171),
        onError = Color(0xFF3B0A0A),
        errorContainer = Color(0xFF5C1515),
        onErrorContainer = Color(0xFFFEE2E2),
        outline = Color(0xFF3A3F4B),
        outlineVariant = Color(0xFF252932),
        surfaceContainerLowest = Color(0xFF0B0C0F),
        surfaceContainerLow = Color(0xFF14161B),
        surfaceContainer = Color(0xFF181A1F), // Grouped cards & floating pill base
        surfaceContainerHigh = Color(0xFF22252C), // Dialogs & sheets
        surfaceContainerHighest = Color(0xFF2B2F38),
    )

    override val lightScheme = lightColorScheme(
        primary = Color(0xFF2563EB),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFDBEAFE),
        onPrimaryContainer = Color(0xFF0F2557),
        inversePrimary = Color(0xFF60A5FA),
        secondary = Color(0xFF2563EB), // Unread badge
        onSecondary = Color(0xFFFFFFFF), // Unread badge text
        secondaryContainer = Color(0xFFDBEAFE), // Navigation pill active capsule
        onSecondaryContainer = Color(0xFF1D4ED8), // Navigation pill active icon
        tertiary = Color(0xFF059669), // Downloaded badge
        onTertiary = Color(0xFFFFFFFF), // Downloaded badge text
        tertiaryContainer = Color(0xFFD1FAE5),
        onTertiaryContainer = Color(0xFF064E3B),
        background = Color(0xFFF3F5F9),
        onBackground = Color(0xFF0F172A),
        surface = Color(0xFFF3F5F9),
        onSurface = Color(0xFF0F172A),
        surfaceVariant = Color(0xFFE6EAF2),
        onSurfaceVariant = Color(0xFF5A6478),
        surfaceTint = Color(0xFF2563EB),
        inverseSurface = Color(0xFF181A1F),
        inverseOnSurface = Color(0xFFF4F6FA),
        error = Color(0xFFDC2626),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFEE2E2),
        onErrorContainer = Color(0xFF7F1D1D),
        outline = Color(0xFFCBD5E1),
        outlineVariant = Color(0xFFE2E8F0),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF8FAFC),
        surfaceContainer = Color(0xFFFFFFFF), // Grouped cards & floating pill base
        surfaceContainerHigh = Color(0xFFEEF2F7),
        surfaceContainerHighest = Color(0xFFE2E8F0),
    )
}
