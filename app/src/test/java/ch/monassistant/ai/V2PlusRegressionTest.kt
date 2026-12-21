package ch.monassistant.ai

import ch.monassistant.core.model.AppContextKind
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.MemoryCategory
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.QuickRewriteAction
import ch.monassistant.core.model.ScreenContextSnapshot
import ch.monassistant.core.model.UserProfile
import ch.monassistant.data.upsertMemoryEntry
import ch.monassistant.tts.KaraokeWordMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class V2PlusRegressionTest {

    @Test
    fun `B1 PromptBuilder includes existingDraft and existingSubject even in STANDALONE mode`() {
        val standaloneWithDraft = ScreenContextSnapshot(
            kind = AppContextKind.STANDALONE,
            existingSubject = "Passage mardi",
            existingDraft = "Bonjour Madame, je passerai mardi matin."
        )
        val prompt = PromptBuilder.buildLiveSystemInstruction(
            context = standaloneWithDraft,
            profile = UserProfile(),
            memories = emptyList()
        )
        assertTrue(prompt.contains("Passage mardi"))
        assertTrue(prompt.contains("Bonjour Madame, je passerai mardi matin."))
    }

    @Test
    fun `B3 parseRewrittenDraft rejects malformed json or blank body instead of corrupting message`() {
        val original = DraftMessage(
            id = "demo-henry-moussard",
            subject = "Objet test",
            body = "Bonjour Madame, je passe mardi.",
            language = DraftLanguage.FRENCH
        )

        val badJson = runCatching {
            GeminiRestExpressClient.parseRewrittenDraft("{not valid json", original, QuickRewriteAction.SHORTER)
        }
        assertTrue(badJson.isFailure)
        assertTrue(badJson.exceptionOrNull() is IOException)

        val emptyBody = runCatching {
            GeminiRestExpressClient.parseRewrittenDraft("""{"body": "   "}""", original, QuickRewriteAction.SHORTER)
        }
        assertTrue(emptyBody.isFailure)

        // Valid demo rewrite preserves demo- prefix so demo never leaks into history or learning
        val goodDemo = GeminiRestExpressClient.parseRewrittenDraft(
            """{"subject": "Passagem terça", "body": "Bom dia, passo terça de manhã.", "language": "pt"}""",
            original,
            QuickRewriteAction.TO_PORTUGUESE
        )
        assertTrue(goodDemo.id.startsWith("demo-"))
        assertEquals("Passagem terça", goodDemo.subject)
        assertEquals(DraftLanguage.PORTUGUESE, goodDemo.language)
    }

    @Test
    fun `M1 auto-learned memory never overwrites manual Enzo entry and respects 40 entry cap`() {
        val manual = MemoryEntry(
            id = "manual-paulo",
            category = MemoryCategory.CONTACT,
            label = "Paulo",
            value = "Collègue plombier, +41 79 111 22 33",
            updatedAtMs = 1000L,
            isAutoLearned = false
        )
        val autoOverwriteAttempt = MemoryEntry(
            id = "auto-paulo",
            category = MemoryCategory.CONTACT,
            label = "Paulo",
            value = "Français, ton naturel (WhatsApp)",
            updatedAtMs = 9999L,
            isAutoLearned = true
        )

        val merged = upsertMemoryEntry(listOf(manual), autoOverwriteAttempt)
        assertEquals(1, merged.size)
        assertEquals("Collègue plombier, +41 79 111 22 33", merged.single().value)
        assertFalse(merged.single().isAutoLearned)

        // Add 45 auto-learned entries -> manual entry preserved, total capped at 40
        var list = merged
        for (i in 1..45) {
            list = upsertMemoryEntry(
                list,
                MemoryEntry(
                    id = "auto-$i",
                    category = MemoryCategory.OTHER,
                    label = "Note $i",
                    value = "Valeur $i",
                    updatedAtMs = 2000L + i,
                    isAutoLearned = true
                )
            )
        }
        assertEquals(40, list.size)
        assertTrue(list.any { it.id == "manual-paulo" && !it.isAutoLearned })
    }

    @Test
    fun `right-edge word tap keeps reader on tapped word instead of skipping to next word`() {
        val text = "Bonjour l'immeuble Henry-Moussard"
        // "Bonjour" = 0..7, "l'immeuble" = 8..18
        assertEquals(0, KaraokeWordMapper.findWordStartForTap(text, 7))
        assertEquals(8, KaraokeWordMapper.findWordStartForTap(text, 18))
    }
}
