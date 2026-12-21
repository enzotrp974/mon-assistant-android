package ch.monassistant.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MonAssistantContrastTest {

    private fun contrast(a: Color, b: Color): Float {
        val light = maxOf(a.luminance(), b.luminance())
        val dark = minOf(a.luminance(), b.luminance())
        return (light + 0.05f) / (dark + 0.05f)
    }

    private fun assertAaa(name: String, text: Color, background: Color) {
        val ratio = contrast(text, background)
        assertTrue("$name : contraste $ratio, il faut au moins 7", ratio >= 7f)
    }

    /** Une couleur dans la typographie écrase celle des boutons : texte noir sur émeraude. */
    @Test
    fun `typography never forces a text color`() {
        val t = MonAssistantTypography
        val material = listOf(
            t.displayLarge, t.displayMedium, t.displaySmall,
            t.headlineLarge, t.headlineMedium, t.headlineSmall,
            t.titleLarge, t.titleMedium, t.titleSmall,
            t.bodyLarge, t.bodyMedium, t.bodySmall,
            t.labelLarge, t.labelMedium, t.labelSmall
        )
        val custom = with(MonAssistantTextStyles) {
            listOf(
                DraftBody, DraftSubject, AssistantSpeech, AssistantSpeechMuted,
                StatusHero, Hint, BigButtonLabel, ButtonLabel
            )
        }
        (material + custom).forEach { assertEquals(Color.Unspecified, it.color) }
    }

    @Test
    fun `every button role is AAA, enabled and disabled`() {
        AssistantButtonRole.entries.forEach { assertAaa(it.name, it.content, it.container) }
        assertAaa("désactivé", DisabledButtonContent, DisabledButtonContainer)
    }

    @Test
    fun `material color pairs are AAA`() {
        val c = MonAssistantColorScheme
        assertAaa("primary", c.onPrimary, c.primary)
        assertAaa("primaryContainer", c.onPrimaryContainer, c.primaryContainer)
        assertAaa("secondary", c.onSecondary, c.secondary)
        assertAaa("secondaryContainer", c.onSecondaryContainer, c.secondaryContainer)
        assertAaa("tertiary", c.onTertiary, c.tertiary)
        assertAaa("tertiaryContainer", c.onTertiaryContainer, c.tertiaryContainer)
        assertAaa("surface", c.onSurface, c.surface)
        assertAaa("background", c.onBackground, c.background)
        assertAaa("surfaceVariant", c.onSurfaceVariant, c.surfaceVariant)
        assertAaa("error", c.onError, c.error)
        assertAaa("errorContainer", c.onErrorContainer, c.errorContainer)
    }

    @Test
    fun `text colors are AAA on their backgrounds`() = with(MonAssistantColors) {
        assertAaa("encre sur papier", InkDark, WarmPaper)
        assertAaa("encre douce sur papier", InkMuted, WarmPaper)
        assertAaa("encre douce sur blanc", InkMuted, CrispWhite)
        assertAaa("émeraude sur papier", DeepEmerald, WarmPaper)
        assertAaa("mot surligné", InkDark, KaraokeHighlightBg)
        assertAaa("succès", SuccessInk, SuccessSoft)
        assertAaa("alerte", TerracottaInk, TerracottaSoft)
        assertAaa("alerte sur blanc", TerracottaInk, CrispWhite)
        assertAaa("erreur", ErrorInk, ErrorSoft)
        assertAaa("annuler le collage", KaraokeHighlightBg, EmeraldInk)
    }

    @Test
    fun `touchable outlines reach 3 to 1`() = with(MonAssistantColors) {
        assertTrue(contrast(ControlBorder, WarmPaper) >= 3f)
        assertTrue(contrast(ControlBorder, CrispWhite) >= 3f)
    }
}
