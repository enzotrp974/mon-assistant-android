package ch.monassistant.ai

import ch.monassistant.core.model.AppContextKind
import ch.monassistant.core.model.MemoryCategory
import ch.monassistant.core.model.ScreenContextSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoLearningEngineTest {

    @Test
    fun `inferSignatureFromBody extracts closing and first name automatically`() {
        val body = """
            Bonjour Madame,

            Je passe demain matin à 9h.

            Cordialement,
            Carlos
        """.trimIndent()

        val sig = AutoLearningEngine.inferSignatureFromBody(body)
        assertEquals("Cordialement,\nCarlos", sig)
        assertEquals("Carlos", AutoLearningEngine.inferFirstNameFromSignature(sig))
    }

    @Test
    fun `inferToneLabel distinguishes formal professional and friendly informal`() {
        assertEquals(
            "vouvoiement professionnel",
            AutoLearningEngine.inferToneLabel("Bonjour Madame, je vous confirme votre rendez-vous. Cordialement")
        )
        assertEquals(
            "tutoiement amical",
            AutoLearningEngine.inferToneLabel("Salut Paulo, tu arrives quand ? À tout à l'heure")
        )
    }

    @Test
    fun `inferRecipientLabel skips chrome labels and sensitive screens`() {
        val whatsapp = ScreenContextSnapshot(
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            kind = AppContextKind.WHATSAPP,
            currentScreenText = "Retour\nPaulo Mendes\nEn ligne"
        )
        assertEquals("Paulo Mendes", AutoLearningEngine.inferRecipientLabel(whatsapp))

        val sensitive = whatsapp.copy(isSensitive = true)
        assertEquals("", AutoLearningEngine.inferRecipientLabel(sensitive))
    }

    @Test
    fun `parseExtractedMemoriesJson parses clean json and caps to 2 auto-learned facts`() {
        val raw = """
            ```json
            [
              {"category": "BUILDING", "label": "Immeuble Henry-Moussard", "value": "Rue Henry-Moussard 12, 1205 Genève"},
              {"category": "HABIT", "label": "Régie Naef", "value": "Toujours vouvoyer en français"},
              {"category": "OTHER", "label": "Troisième fait", "value": "Doit être coupé par le plafond"}
            ]
            ```
        """.trimIndent()

        val parsed = AutoLearningEngine.parseExtractedMemoriesJson(raw)
        assertEquals(2, parsed.size)
        assertEquals(MemoryCategory.BUILDING, parsed[0].category)
        assertEquals("Immeuble Henry-Moussard", parsed[0].label)
        assertTrue(parsed[0].isAutoLearned)
        assertEquals(MemoryCategory.HABIT, parsed[1].category)
    }

    @Test
    fun `rejects false signatures, salutations-as-informal, inbox chrome, and IBAN or OTP secrets`() {
        // B2: sentence after "Merci beaucoup" must never become a signature or first name
        val falseSig = AutoLearningEngine.inferSignatureFromBody(
            "Merci beaucoup pour votre aide.\nJe passe mardi."
        )
        assertEquals("", falseSig)

        // "Meilleures salutations" must not trigger informal "salut"
        assertEquals(
            "vouvoiement professionnel",
            AutoLearningEngine.inferToneLabel("Meilleures salutations")
        )

        // Gmail inbox header must never become a learned contact
        val gmailInbox = ScreenContextSnapshot(
            packageName = "com.google.android.gm",
            appLabel = "Gmail",
            kind = AppContextKind.EMAIL_REPLY,
            currentScreenText = "Boîte de réception\nRégie Naef"
        )
        assertEquals("", AutoLearningEngine.inferRecipientLabel(gmailInbox))

        // Sensitive IBAN & 2FA code must be stripped locally before memory storage
        val sensitiveJson = """
            [
              {"category": "OTHER", "label": "Compte banque", "value": "CH93 0076 2011 6238 5295 7"},
              {"category": "OTHER", "label": "Code accès", "value": "Votre code est 482 910"},
              {"category": "BUILDING", "label": "Chantier Carouge", "value": "Rue Ancienne 42, Carouge"}
            ]
        """.trimIndent()
        val parsed = AutoLearningEngine.parseExtractedMemoriesJson(sensitiveJson)
        assertEquals(1, parsed.size)
        assertEquals("Chantier Carouge", parsed.single().label)
    }
}
