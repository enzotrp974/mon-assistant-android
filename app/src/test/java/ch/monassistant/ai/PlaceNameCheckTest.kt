package ch.monassistant.ai

import ch.monassistant.core.model.DraftCheckStatus
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.DraftMessage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PlaceNameCheckTest {

    @Test
    fun wrongSpellingIsReplacedByTheOfficialOne() = runTest {
        val review = check("henri mussard" to "Henri-Mussard")
            .review(guess("immeuble Henri Moussart", "Henri Moussard", "Henri Mussard"))

        val draft = DraftProofreading.applyFacts(draft("Je passe à l'immeuble Henri Moussart."), review.facts)

        assertEquals("Je passe à l'immeuble Henri-Mussard.", draft.body)
        assertEquals(DraftCheckStatus.CORRECTED, draft.checks.single().status)
        assertFalse(review.hasUnknownNames)
    }

    @Test
    fun existingPlaceIsLeftAloneAndProven() = runTest {
        val review = check("troinex" to "Troinex").review(guess("Troinex", "Troinex"))

        val draft = DraftProofreading.applyFacts(draft("Je suis à Troinex."), review.facts)

        assertEquals("Je suis à Troinex.", draft.body)
        assertEquals(DraftCheckStatus.VERIFIED, draft.checks.single().status)
    }

    @Test
    fun lowercaseStreetStaysLowercaseInTheSentence() = runTest {
        val review = check("rue de carouge" to "Rue de Carouge").review(guess("rue de Carrouge", "rue de Carouge"))

        val draft = DraftProofreading.applyFacts(draft("Je suis rue de Carrouge 12."), review.facts)

        assertEquals("Je suis rue de Carouge 12.", draft.body)
    }

    @Test
    fun twoRealPlacesAskTheUser() = runTest {
        val review = check("rue des bains" to "Rue des Bains", "rue des pains" to "Rue des Pains")
            .review(guess("rue des Baims", "rue des Bains", "rue des Pains"))

        val draft = DraftProofreading.applyFacts(draft("Rendez-vous rue des Baims."), review.facts)

        assertEquals("Rendez-vous rue des Baims.", draft.body)
        assertEquals(DraftCheckStatus.TO_CONFIRM, draft.checks.single().status)
    }

    @Test
    fun townsThatSoundTheSameAreToldApartByWhereTheyAre() = runTest {
        val offline = PlaceNameCheck({ throw IOException("panne") })
        val question = offline.review(guess("Carrouge")).facts.single()

        assertEquals(FactStatus.DOUBT, question.status)
        assertEquals("c'est dans le canton de Vaud, ou dans le canton de Genève ?", question.detail)

        val inGeneva = offline.review(guess("Carrouge"), lastWords = "Non, c'est à Genève")
        assertEquals("Je suis à Carouge.", DraftProofreading.applyFacts(draft("Je suis à Carrouge."), inGeneva.facts).body)

        val inVaud = offline.review(guess("Carrouge"), lastWords = "dans le canton de Vaud").facts.single()
        assertEquals(FactStatus.OK, inVaud.status)
    }

    @Test
    fun aNameThatSoundsRightIsFixedInsteadOfAskedAbout() = runTest {
        val offline = PlaceNameCheck({ throw IOException("panne") })
        mapOf("Mairin" to "Meyrin", "Vérié" to "Veyrier", "Onay" to "Onex").forEach { (heard, official) ->
            val fixed = DraftProofreading.applyFacts(draft("Je passe à $heard."), offline.review(guess(heard)).facts)
            assertEquals("Je passe à $official.", fixed.body)
            assertEquals(DraftCheckStatus.CORRECTED, fixed.checks.single().status)
        }
    }

    @Test
    fun theSameStreetNameInAnotherCantonIsNotProof() = runTest {
        val offline = PlaceNameCheck({ throw IOException("panne") })
        val fact = offline.review(guess("chemin de Muraz")).facts.single()
        assertEquals(FactStatus.DOUBT, fact.status)
        assertTrue(fact.detail, "Genève" in fact.detail && "Vaud" in fact.detail)
    }

    @Test
    fun aPortugueseMessageIsAskedAboutInPortuguese() = runTest {
        val offline = PlaceNameCheck({ throw IOException("panne") })
        val fact = offline.review(guess("Carrouge"), language = DraftLanguage.PORTUGUESE).facts.single()
        assertEquals("fica no cantão de Vaud, ou no cantão de Genebra?", fact.detail)

        val answered = offline.review(guess("Carrouge"), "é em Genebra", DraftLanguage.PORTUGUESE).facts.single()
        assertEquals("Carouge", answered.correction)
    }

    @Test
    fun aProvenTownDoesNotHideADoubtAboutACompany() {
        val town = ReviewedFact("Carouge", FactStatus.OK, isProven = true)
        val building = ReviewedFact("Henri-Mussard", FactStatus.OK, isProven = true)
        assertFalse(ReviewedFact("Régie de Carouge", FactStatus.DOUBT, isProven = true).isCoveredBy(listOf(town)))
        assertTrue(ReviewedFact("immeuble Henri-Mussard 12", FactStatus.DOUBT, isProven = true).isCoveredBy(listOf(building)))
    }

    @Test
    fun unrelatedSuggestionIsNeverUsed() = runTest {
        val review = check("lausanne" to "Lausanne").review(guess("Villa Bellerive", "Lausanne"))

        assertTrue(review.facts.isEmpty())
        assertTrue(review.hasUnknownNames)
    }

    @Test
    fun directoryOutageIsNotAProof() = runTest {
        val review = PlaceNameCheck({ throw IOException("panne") }, noLocalPlace).review(guess("Troinex", "Troinex"))

        assertTrue(review.facts.isEmpty())
        assertTrue(review.hasUnknownNames)
    }

    @Test
    fun theBuildingHeDictatedIsFoundWithoutAnyNetwork() = runTest {
        val offline = PlaceNameCheck({ throw IOException("panne") })
        val text = "Je passe mardi à l'immeuble Henri Moussart."
        val guesses = PlaceGuesses(PlacesByEar.streetsIn(text).map { PlaceGuess(it, emptyList()) }, hasOtherNames = false)

        val draft = DraftProofreading.applyFacts(draft(text), offline.review(guesses).facts)

        assertEquals("Je passe mardi à l'immeuble Henri-Mussard.", draft.body)
    }

    @Test
    fun expressTextGetsTheRealStreetName() {
        assertEquals(
            "J'arrive au 12 rue de Carouge, puis à l'immeuble Henri-Mussard.",
            PlaceNameCheck.withOfficialStreets("J'arrive au 12 rue de Carrouge, puis à l'immeuble Henri Moussart.")
        )
        assertEquals("La rue Zorglub est fermée.", PlaceNameCheck.withOfficialStreets("La rue Zorglub est fermée."))
    }

    @Test
    fun genericWordsAndNumbersAreNotSearched() {
        assertEquals("Henri Mussard", PlaceNameCheck.coreName("l'immeuble Henri Mussard"))
        assertEquals("chemin des Palettes", PlaceNameCheck.coreName("chemin des Palettes 12, 1212 Lancy"))
        assertEquals("Carouge", PlaceNameCheck.coreName("commune de Carouge"))
    }

    @Test
    fun guessesAreReadEvenWithTextAround() {
        val guesses = PlaceNameCheck.parseGuesses(
            """Voici : {"lieux":[{"texte":"Carrouge","orthographes":["Carouge"]}],"autres":["Régie Naef"]}"""
        )

        assertEquals(PlaceGuess("Carrouge", listOf("Carouge")), guesses?.places?.single())
        assertEquals(true, guesses?.hasOtherNames)
        assertNull(PlaceNameCheck.parseGuesses("désolé"))
    }

    /** Sans le répertoire livré avec l'app : seul l'annuaire en ligne répond. */
    private val noLocalPlace = { PlacesByEar(emptySequence()) }

    private fun check(vararg known: Pair<String, String>): PlaceNameCheck {
        val directory = known.toMap()
        return PlaceNameCheck({ name -> directory[name.lowercase()] }, noLocalPlace)
    }

    private fun guess(text: String, vararg spellings: String) =
        PlaceGuesses(listOf(PlaceGuess(text, spellings.toList())), hasOtherNames = false)

    private fun draft(body: String) = DraftMessage(id = "1", body = body)
}
