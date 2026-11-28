package dev.ghostlink.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Paleta tirada da logomarca: fantasma branco, letreiro em gradiente roxo,
// TV/monitor em ciano, tudo sobre preto.
object GhostColors {
    val Purple = Color(0xFF8B5CF6)        // roxo do letreiro (realce principal)
    val PurpleDeep = Color(0xFF5B21B6)    // roxo escuro do gradiente
    val PurpleGlow = Color(0xFFC4B5FD)    // roxo claro (texto sobre roxo)
    val Cyan = Color(0xFF4DD0E1)          // ciano da TV/monitor (realce secundário)
    val CyanDeep = Color(0xFF0E3A42)
    val Ghost = Color(0xFFF5F3FF)         // branco do fantasma
    val Ink = Color(0xFF07060C)           // preto de fundo
    val Surface = Color(0xFF120F1C)       // cartões
    val SurfaceHigh = Color(0xFF1B1626)   // cartões elevados
    val Danger = Color(0xFFFF6B6B)
    val Warn = Color(0xFFFFB454)
    val Ok = Color(0xFF4ADE80)
}

private val Colors = darkColorScheme(
    primary = GhostColors.Purple,
    onPrimary = GhostColors.Ink,
    primaryContainer = GhostColors.PurpleDeep,
    onPrimaryContainer = GhostColors.PurpleGlow,
    secondary = GhostColors.Cyan,
    onSecondary = GhostColors.Ink,
    secondaryContainer = GhostColors.CyanDeep,
    onSecondaryContainer = Color(0xFFB8F0F5),
    tertiary = GhostColors.PurpleGlow,
    background = GhostColors.Ink,
    onBackground = GhostColors.Ghost,
    surface = GhostColors.Surface,
    onSurface = GhostColors.Ghost,
    surfaceContainer = GhostColors.Surface,
    surfaceContainerHigh = GhostColors.SurfaceHigh,
    surfaceVariant = GhostColors.SurfaceHigh,
    onSurfaceVariant = Color(0xFFB7AECB),
    outline = Color(0xFF3A3350),
    error = GhostColors.Danger,
    onError = GhostColors.Ink,
    errorContainer = Color(0xFF4A1F1C),
)

@Composable
fun GhostLinkTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, typography = Typography(), content = content)
}
