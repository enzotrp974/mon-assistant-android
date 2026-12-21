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
}
