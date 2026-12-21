package ch.monassistant.ai

import ch.monassistant.core.model.AppContextKind
import ch.monassistant.core.model.MemoryCategory
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.NotificationSnippet
import ch.monassistant.core.model.ScreenContextSnapshot
import ch.monassistant.core.model.UserProfile
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptBuilderTest {

    @Test
    fun `live system instruction includes tutoiement, portuguese reassurance, and ambient context framing`() {
        val context = ScreenContextSnapshot(
            packageName = "com.google.android.gm",
            appLabel = "Gmail",
            kind = AppContextKind.EMAIL_NEW,
            preKeyboardText = "De : Régie Du Lac — Demande de passage",
            currentScreenText = "Nouveau message",
            existingDraft = "Bonjour,",
            hasEmptySubjectField = true,
            isSensitive = false,
            recentNotifications = listOf(
                NotificationSnippet(
                    packageName = "com.whatsapp",
                    appLabel = "WhatsApp",
                    sender = "Marc",
                    text = "Tu passes demain ?",
                    timestampMs = 1000L
                )
            )
        )
        val profile = UserProfile(
            firstName = "Antonio",
            signature = "Cordialement,\nAntonio Silva"
        )
        val memories = listOf(
            MemoryEntry(
                id = "1",
                category = MemoryCategory.BUILDING,
                label = "Immeuble Henry-Moussard",
                value = "Rue Henry-Moussard 12, Genève"
            )
        )

        val prompt = PromptBuilder.buildLiveSystemInstruction(context, profile, memories)

        assertTrue(prompt.contains("Tutoie-le"))
        assertTrue(prompt.contains("portugais"))
        assertTrue(prompt.contains("français impeccable"))
        assertTrue(prompt.contains("googleSearch"))
        assertTrue(prompt.contains("Immeuble Henry-Moussard"))
        assertTrue(prompt.contains(PromptBuilder.AMBIENT_CONTEXT_HEADER))
        assertTrue(prompt.contains("hasEmptySubjectField = true"))
        assertTrue(prompt.contains("Génère un Objet court et professionnel"))
        assertTrue(prompt.contains("Antonio Silva"))
        assertTrue(prompt.contains("Régie Du Lac"))
    }

    @Test
    fun `live system instruction omits subject generation when hasEmptySubjectField is false`() {
        val context = ScreenContextSnapshot(
            packageName = "com.google.android.gm",
            appLabel = "Gmail",
            kind = AppContextKind.EMAIL_REPLY,
            existingSubject = "Re: Devis chantier",
            hasEmptySubjectField = false
        )

        val prompt = PromptBuilder.buildLiveSystemInstruction(context, UserProfile(), emptyList())

        assertTrue(prompt.contains("ne génère PAS d'objet"))
    }

    @Test
    fun `sensitive context strictly excludes screen text and notifications`() {
        val context = ScreenContextSnapshot(
            packageName = "com.ubs.swidKXJ.android",
            appLabel = "UBS",
            kind = AppContextKind.GENERIC_TEXT,
            preKeyboardText = "SECRET IBAN CH93",
            currentScreenText = "Solde 99999 CHF",
            existingDraft = "MotDePasse123",
            isSensitive = true,
            recentNotifications = listOf(
                NotificationSnippet("com.ubs", "UBS", "UBS", "Code SMS 448811", 10L)
            )
        )

        val livePrompt = PromptBuilder.buildLiveSystemInstruction(context, UserProfile(), emptyList())
        val expressPrompt = PromptBuilder.buildExpressSystemInstruction(context, UserProfile(), emptyList())

        assertFalse(livePrompt.contains("SECRET IBAN"))
        assertFalse(livePrompt.contains("Solde 99999"))
        assertFalse(livePrompt.contains("MotDePasse123"))
        assertFalse(livePrompt.contains("448811"))
        assertFalse(livePrompt.contains(PromptBuilder.AMBIENT_CONTEXT_HEADER))

        assertFalse(expressPrompt.contains("SECRET IBAN"))
        assertFalse(expressPrompt.contains("448811"))
        assertFalse(expressPrompt.contains(PromptBuilder.AMBIENT_CONTEXT_HEADER))
    }

    @Test
    fun `express prompt instructs clean output only with no chatter`() {
        val context = ScreenContextSnapshot(
            packageName = "com.google.android.apps.maps",
            appLabel = "Maps",
            kind = AppContextKind.SEARCH_BAR
        )

        val prompt = PromptBuilder.buildExpressSystemInstruction(context, UserProfile(), emptyList())

        assertTrue(prompt.contains("UNIQUEMENT le texte final"))
        assertTrue(prompt.contains("ZÉRO bavardage"))
        assertTrue(prompt.contains("barre de recherche"))
        assertTrue(prompt.contains("Google Search"))
    }
}
