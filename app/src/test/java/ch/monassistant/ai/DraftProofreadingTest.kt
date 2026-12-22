package ch.monassistant.ai

import ch.monassistant.core.model.DraftCheckStatus
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.MemoryCategory
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class DraftProofreadingTest {

    private fun draft(body: String) = DraftMessage(id = "d", body = body)
    private fun review(fact: String) = """{"faits":[$fact]}"""
    private val none = emptyList<MemoryEntry>()

    @Test
    fun `web check runs for places and full names but not for a friend's first name`() {
        fun needs(body: String, memories: List<MemoryEntry> = none) =
            DraftProofreading.needsWebCheck(draft(body), UserProfile(firstName = "Carlos"), memories)

        assertTrue(needs("Bonjour, je passe à l'immeuble Henry-Moussard demain."))
        assertTrue(needs("Je serai à la rue de Carouge à 9h."))
        assertTrue(needs("J'ai parlé avec Jean Dupraz ce matin."))
        assertFalse(needs("Bonjour Madame,\nje passe mardi matin.\nMerci,\nCarlos"))
        assertTrue(needs("Je passerai demain matin à Troinex."))
        assertFalse(needs("Salut, dis à Paulo que j'arrive en retard."))
        val known = listOf(MemoryEntry("1", MemoryCategory.BUILDING, "Immeuble Henry-Moussard", "Genève"))
        assertFalse(needs("Bonjour, je passe à l'immeuble Henry-Moussard demain.", known))
    }

    @Test
    fun `nothing is called verified or corrected without a real search`() {
        val source = draft("Je passe rue de Caruge.")
        val ok = """{"texte":"rue de Caruge","statut":"ok"}"""
        val fix = """{"texte":"rue de Caruge","statut":"corrige","correction":"rue de Carouge"}"""

        // « Trouvé » sans recherche réelle : on le lui dit, on ne le cache pas.
        val claimed = DraftProofreading.applyReview(source, review(ok), false)!!
        assertEquals(DraftCheckStatus.NOT_CHECKED, claimed.checks.single().status)
        val unproven = DraftProofreading.applyReview(source, review(fix), false)!!
        assertEquals(source.body, unproven.body)
        assertEquals(DraftCheckStatus.TO_CONFIRM, unproven.checks.single().status)

        val proven = DraftProofreading.applyReview(source, "```json\n${review(fix)}\n```", true)!!
        assertEquals("Je passe rue de Carouge.", proven.body)
        assertEquals(DraftCheckStatus.CORRECTED, proven.checks.single().status)
    }

    @Test
    fun `a number is never changed silently`() {
        val source = draft("Rendez-vous au 12 rue de Carouge.")
        val fix = """{"texte":"12 rue de Carouge","statut":"corrige","correction":"21 rue de Carouge"}"""
        val result = DraftProofreading.applyReview(source, review(fix), true)!!
        assertEquals(source.body, result.body)
        assertEquals(DraftCheckStatus.TO_CONFIRM, result.checks.single().status)
        assertFalse(DraftProofreading.isSafeSpellingFix("Moussard", "Régie Naef"))
    }

    @Test
    fun `a fix never turns one town into another nor touches the inside of a word`() {
        assertFalse(DraftProofreading.isSafeSpellingFix("Nyon", "Lyon"))
        assertFalse(DraftProofreading.isSafeSpellingFix("Vernier", "Veyrier"))
        assertTrue(DraftProofreading.isSafeSpellingFix("Henri Moussart", "Henry-Moussard"))
        val source = draft("Valérie passe au Vall.")
        val fix = """{"texte":"Val","statut":"corrige","correction":"Vals"}"""
        assertEquals(source.body, DraftProofreading.applyReview(source, review(fix), true)!!.body)
    }

    @Test
    fun `facts absent from the message and broken answers are ignored`() {
        val source = draft("Bonjour.")
        val ghost = """{"texte":"rue du Lac","statut":"doute","detail":"?"}"""
        assertTrue(DraftProofreading.applyReview(source, review(ghost), true)!!.checks.isEmpty())
        assertNull(DraftProofreading.applyReview(source, "Tout est bon !", true))
        assertNull(DraftProofreading.applyReview(source, "{\"faits\": [", true))
    }

    @Test
    fun `weekday that does not match the date is flagged in french and portuguese`() {
        val today = LocalDate.of(2026, 12, 22)
        assertTrue(DateCoherence.check("Je passe jeudi 14 janvier à 9h.", today).isEmpty())
        val wrong = DateCoherence.check("Je passe mardi 14 janvier à 9h.", today).single()
        assertEquals("mardi 14 janvier", wrong.label)
        assertEquals("le 14 janvier est un jeudi", wrong.detail)
        assertTrue(DateCoherence.check("Passo terça-feira, 14 de janeiro.", today).single().detail.contains("quinta"))
        assertEquals("cette date n'existe pas", DateCoherence.check("mardi 31 novembre", today).single().detail)
        assertTrue(DateCoherence.check("Je passe mardi à 14h.", today).isEmpty())
        // Sans mois : aucun 27 proche n'est un mardi, mais le 29 décembre en est un.
        assertEquals("le prochain 27 est un dimanche", DateCoherence.check("Je passe mardi 27 à 9h.", today).single().detail)
        assertTrue(DateCoherence.check("Je passe mardi 29 à 9h.", today).isEmpty())
        assertTrue(DateCoherence.check("Je passe mardi 14h30, mardi 14 personnes, mardi 14.01.", today).isEmpty())
    }

    @Test
    fun `current date is written in full french`() {
        assertEquals("mardi 22 décembre 2026, 14:05", DateCoherence.describeNow(LocalDateTime.of(2026, 12, 22, 14, 5)))
    }

    @Test
    fun `search evidence comes from google metadata only`() {
        assertFalse(GeminiRestExpressClient.hasSearchEvidence("""{"candidates":[{"content":{"parts":[{"text":"trouvé sur Google"}]}}]}"""))
        assertTrue(
            GeminiRestExpressClient.hasSearchEvidence(
                """{"candidates":[{"groundingMetadata":{"groundingChunks":[{"web":{"uri":"https://ge.ch"}}]}}]}"""
            )
        )
    }

    @Test
    fun `conversation prompt knows the date and review rules`() {
        val prompt = PromptBuilder.buildProofreadPrompt(draft("Bonjour"), "je passe à dix heures", UserProfile(), none)
        assertTrue(prompt.contains("je passe à dix heures"))
        assertTrue(prompt.contains("\"faits\""))
        val live = PromptBuilder.buildLiveSystemInstruction(
            ch.monassistant.core.model.ScreenContextSnapshot(existingDraft = "Salut Paulo", isReviewingDraft = true),
            UserProfile(), none
        )
        assertTrue(live.contains("Nous sommes le"))
        assertTrue(live.contains("finish_draft"))
        assertTrue(live.contains("déjà affiché devant lui"))
    }

    @Test
    fun `a new connection after a cut knows what was said`() {
        assertEquals("", PromptBuilder.buildConversationSoFar(emptyList()))
        val recap = PromptBuilder.buildConversationSoFar(listOf("user" to "Dis-lui que je passe jeudi", "model" to "À quelle heure ?"))
        assertTrue(recap.contains("- Lui : Dis-lui que je passe jeudi\n- Toi : À quelle heure ?"))
    }

    @Test
    fun `language is guessed from whole words`() {
        fun guess(text: String) = ch.monassistant.core.model.DraftLanguage.guess(text).name
        assertEquals("PORTUGUESE", guess("Está bom, obrigado"))
        assertEquals("PORTUGUESE", guess("Não, quero mudar a hora para amanhã"))
        assertEquals("FRENCH", guess("C'est bon merci"))
        assertEquals("FRENCH", guess("Je passe à la rue de Carouge avec Paulo"))
        assertEquals("FRENCH", guess(""))
    }
}
