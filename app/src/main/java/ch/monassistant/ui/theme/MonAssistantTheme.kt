package ch.monassistant.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.sp

/**
 * Palette « papier chaud / émeraude ».
 *
 * Rôles : émeraude = agir / actif, terracotta = son coupé / pause / attention,
 * vert « Success » = c'est fait, rouge = erreur. Les couleurs *Ink* sont celles du texte posé
 * sur le fond *Soft* de la même famille (contraste AAA vérifié par MonAssistantContrastTest).
 */
object MonAssistantColors {
    val WarmPaper = Color(0xFFF7F4EE)
    val CrispWhite = Color(0xFFFFFFFF)
    val WarmSurfaceVariant = Color(0xFFEFEAE0)

    /** Filet décoratif (cartes, séparateurs). */
    val WarmBorder = Color(0xFFDDD6C7)

    /** Contour d'un élément qu'on peut toucher : au moins 3:1 sur papier et sur blanc. */
    val ControlBorder = Color(0xFF857D6C)

    val DeepEmerald = Color(0xFF165B4C)
    val EmeraldPressed = Color(0xFF0F4438)
    val EmeraldSoft = Color(0xFFD9EDE7)
    val EmeraldInk = Color(0xFF0B3B30)

    val KaraokeHighlightBg = Color(0xFFFDE68A)
    val InkDark = Color(0xFF1B1F1D)
    val InkMuted = Color(0xFF414844)

    val Terracotta = Color(0xFFC2410C)
    val TerracottaSoft = Color(0xFFFFEDD5)
    val TerracottaInk = Color(0xFF7C2D12)

    val SuccessGreen = Color(0xFF15803D)
    val SuccessSoft = Color(0xFFDCFCE7)
    val SuccessInk = Color(0xFF14532D)

    val ErrorRed = Color(0xFF991B1B)
    val ErrorSoft = Color(0xFFFEE2E2)
    val ErrorInk = Color(0xFF7F1D1D)
}

/**
 * Aucun style ne fixe de couleur : `MaterialTheme` diffuse `bodyLarge` comme style par défaut, et
 * une couleur posée ici écraserait le `contentColor` des boutons (texte noir sur fond émeraude).
 * La couleur vient donc toujours du conteneur, ou du paramètre `color` de `Text`.
 */
object MonAssistantTextStyles {
    val DraftBody = TextStyle(
        fontSize = 27.sp,
        lineHeight = 41.sp,
        fontWeight = FontWeight.Normal,
        letterSpacing = 0.1.sp,
        lineBreak = LineBreak.Paragraph
    )

    val DraftSubject = TextStyle(
        fontSize = 22.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold
    )

    val AssistantSpeech = TextStyle(
        fontSize = 24.sp,
        lineHeight = 35.sp,
        fontWeight = FontWeight.Normal
    )

    /** Son coupé : le texte remplace la voix, il passe donc en très gros. */
    val AssistantSpeechMuted = TextStyle(
        fontSize = 28.sp,
        lineHeight = 41.sp,
        fontWeight = FontWeight.Medium
    )

    val StatusHero = TextStyle(
        fontSize = 28.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold
    )

    val Hint = TextStyle(
        fontSize = 20.sp,
        lineHeight = 29.sp,
        fontWeight = FontWeight.Normal
    )

    val BigButtonLabel = TextStyle(
        fontSize = 21.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.Bold
    )

    val ButtonLabel = TextStyle(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Bold
    )
}

internal val MonAssistantColorScheme = lightColorScheme(
    primary = MonAssistantColors.DeepEmerald,
    onPrimary = Color.White,
    primaryContainer = MonAssistantColors.EmeraldSoft,
    onPrimaryContainer = MonAssistantColors.EmeraldInk,
    // Puces, curseurs et boutons « tonal » utilisent secondary : même famille émeraude.
    secondary = MonAssistantColors.DeepEmerald,
    onSecondary = Color.White,
    secondaryContainer = MonAssistantColors.EmeraldSoft,
    onSecondaryContainer = MonAssistantColors.EmeraldInk,
    tertiary = MonAssistantColors.TerracottaInk,
    onTertiary = Color.White,
    tertiaryContainer = MonAssistantColors.TerracottaSoft,
    onTertiaryContainer = MonAssistantColors.TerracottaInk,
    background = MonAssistantColors.WarmPaper,
    onBackground = MonAssistantColors.InkDark,
    surface = MonAssistantColors.CrispWhite,
    onSurface = MonAssistantColors.InkDark,
    surfaceVariant = MonAssistantColors.WarmSurfaceVariant,
    onSurfaceVariant = MonAssistantColors.InkMuted,
    surfaceTint = MonAssistantColors.DeepEmerald,
    surfaceBright = MonAssistantColors.CrispWhite,
    surfaceDim = MonAssistantColors.WarmSurfaceVariant,
    surfaceContainerLowest = MonAssistantColors.CrispWhite,
    surfaceContainerLow = MonAssistantColors.WarmPaper,
    surfaceContainer = MonAssistantColors.WarmPaper,
    surfaceContainerHigh = MonAssistantColors.WarmPaper,
    surfaceContainerHighest = MonAssistantColors.WarmSurfaceVariant,
    outline = MonAssistantColors.ControlBorder,
    outlineVariant = MonAssistantColors.WarmBorder,
    error = MonAssistantColors.ErrorRed,
    onError = Color.White,
    errorContainer = MonAssistantColors.ErrorSoft,
    onErrorContainer = MonAssistantColors.ErrorInk
)

internal val MonAssistantTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 28.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.Bold
    ),
    titleLarge = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold
    ),
    titleMedium = TextStyle(
        fontSize = 19.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyLarge = TextStyle(
        fontSize = 18.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Normal
    ),
    bodyMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal
    ),
    labelLarge = TextStyle(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold
    )
)

@Composable
fun MonAssistantTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MonAssistantColorScheme,
        typography = MonAssistantTypography,
        content = content
    )
}
