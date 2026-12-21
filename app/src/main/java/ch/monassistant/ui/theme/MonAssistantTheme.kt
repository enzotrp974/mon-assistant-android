package ch.monassistant.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object MonAssistantColors {
    val WarmPaper = Color(0xFFF7F4EE)
    val CrispWhite = Color(0xFFFFFFFF)
    val WarmSurfaceVariant = Color(0xFFEFEAE0)
    val WarmBorder = Color(0xFFDDD6C7)

    val DeepEmerald = Color(0xFF165B4C)
    val EmeraldPressed = Color(0xFF0F4438)
    val EmeraldSoft = Color(0xFFD9EDE7)
    val EmeraldInk = Color(0xFF0B3B30)

    val KaraokeHighlightBg = Color(0xFFFDE68A)
    val InkDark = Color(0xFF1B1F1D)
    val InkMuted = Color(0xFF4A524D)

    val Terracotta = Color(0xFFC2410C)
    val TerracottaSoft = Color(0xFFFFEDD5)

    val SuccessGreen = Color(0xFF15803D)
    val SuccessSoft = Color(0xFFDCFCE7)

    val ErrorRed = Color(0xFFB91C1C)
    val ErrorSoft = Color(0xFFFEE2E2)
}

object MonAssistantTextStyles {
    val DraftBody = TextStyle(
        fontSize = 26.sp,
        lineHeight = 38.sp,
        fontWeight = FontWeight.Normal,
        color = MonAssistantColors.InkDark
    )

    val AssistantSpeech = TextStyle(
        fontSize = 22.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Normal,
        color = MonAssistantColors.InkDark
    )

    val StatusHero = TextStyle(
        fontSize = 26.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.Bold,
        color = MonAssistantColors.InkDark
    )

    val BigButtonLabel = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Bold
    )
}

private val MonAssistantColorScheme = lightColorScheme(
    primary = MonAssistantColors.DeepEmerald,
    onPrimary = Color.White,
    primaryContainer = MonAssistantColors.EmeraldSoft,
    onPrimaryContainer = MonAssistantColors.EmeraldInk,
    secondary = MonAssistantColors.Terracotta,
    onSecondary = Color.White,
    secondaryContainer = MonAssistantColors.TerracottaSoft,
    onSecondaryContainer = MonAssistantColors.Terracotta,
    background = MonAssistantColors.WarmPaper,
    onBackground = MonAssistantColors.InkDark,
    surface = MonAssistantColors.CrispWhite,
    onSurface = MonAssistantColors.InkDark,
    surfaceVariant = MonAssistantColors.WarmSurfaceVariant,
    onSurfaceVariant = MonAssistantColors.InkMuted,
    outline = MonAssistantColors.WarmBorder,
    error = MonAssistantColors.ErrorRed,
    onError = Color.White,
    errorContainer = MonAssistantColors.ErrorSoft,
    onErrorContainer = MonAssistantColors.ErrorRed
)

private val MonAssistantTypography = Typography(
    headlineMedium = TextStyle(
        fontSize = 26.sp,
        lineHeight = 34.sp,
        fontWeight = FontWeight.Bold,
        color = MonAssistantColors.InkDark
    ),
    titleLarge = TextStyle(
        fontSize = 22.sp,
        lineHeight = 28.sp,
        fontWeight = FontWeight.Bold,
        color = MonAssistantColors.InkDark
    ),
    titleMedium = TextStyle(
        fontSize = 19.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        color = MonAssistantColors.InkDark
    ),
    bodyLarge = TextStyle(
        fontSize = 18.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Normal,
        color = MonAssistantColors.InkDark
    ),
    bodyMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.Normal,
        color = MonAssistantColors.InkMuted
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
