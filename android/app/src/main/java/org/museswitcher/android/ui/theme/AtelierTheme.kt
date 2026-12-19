package org.museswitcher.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val AtelierPrimaryLight = Color(0xFF0064E0)
val AtelierPrimaryDark = Color(0xFF3B82F6)
val AtelierOnline = Color(0xFF0E9F6E)
val AtelierWarn = Color(0xFFC27803)
val AtelierDanger = Color(0xFFD92D4B)

private val LightColors = lightColorScheme(
    primary = AtelierPrimaryLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE6F0FF),
    onPrimaryContainer = Color(0xFF003B8E),
    secondary = Color(0xFF4B5565),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6F0FF),
    onSecondaryContainer = Color(0xFF0047A8),
    tertiary = AtelierOnline,
    background = Color(0xFFF6F4EF),
    onBackground = Color(0xFF14171F),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF14171F),
    surfaceVariant = Color(0xFFEFEDE6),
    onSurfaceVariant = Color(0xFF5A6475),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAF9F6),
    surfaceContainer = Color(0xFFF6F4EF),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFEFEDE6),
    outline = Color(0xFFE4E0D6),
    outlineVariant = Color(0xFFECE8DF),
    error = AtelierDanger,
)

// Tema gelap hitam beneran (permintaan Baginda Raja 2026-12-20:
// bukan navy, latar #000000, kartu abu sangat gelap netral,
// aksen biru tetap untuk tombol/aktif).
private val DarkColors = darkColorScheme(
    primary = AtelierPrimaryDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF12233F),
    onPrimaryContainer = Color(0xFFBFD7FF),
    secondary = Color(0xFFA3A3A3),
    onSecondary = Color(0xFF000000),
    secondaryContainer = Color(0xFF1C1C1C),
    onSecondaryContainer = Color(0xFFD4D4D4),
    tertiary = Color(0xFF34D399),
    background = Color(0xFF000000),
    onBackground = Color(0xFFF5F5F5),
    surface = Color(0xFF0A0A0A),
    onSurface = Color(0xFFF5F5F5),
    surfaceVariant = Color(0xFF161616),
    onSurfaceVariant = Color(0xFFA3A3A3),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0D0D0D),
    surfaceContainer = Color(0xFF111111),
    surfaceContainerHigh = Color(0xFF161616),
    surfaceContainerHighest = Color(0xFF242424),
    outline = Color(0xFF2E2E2E),
    outlineVariant = Color(0xFF1F1F1F),
    error = Color(0xFFFB7185),
)

@Composable
fun MuseAtelierTheme(
    darkModePref: String,
    content: @Composable () -> Unit,
) {
    val useDark = when (darkModePref) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (useDark) DarkColors else LightColors,
        content = content,
    )
}
