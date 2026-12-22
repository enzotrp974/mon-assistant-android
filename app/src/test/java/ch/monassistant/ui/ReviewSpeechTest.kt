package ch.monassistant.ui

import ch.monassistant.core.model.DraftCheck
import ch.monassistant.core.model.DraftCheckStatus
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.DraftMessage
import org.junit.Assert.assertEquals
import org.junit.Test

class ReviewSpeechTest {

    @Test
    fun aDoubtAlreadyAskedIsTheLastThingHeHears() {
        val draft = DraftMessage(
            id = "1",
            body = "Je suis à Carrouge.",
            checks = listOf(
                DraftCheck("Carrouge", DraftCheckStatus.TO_CONFIRM, "c'est dans le canton de Vaud, ou dans le canton de Genève ?"),
                DraftCheck("Noms", DraftCheckStatus.NOT_CHECKED)
            )
        )
        assertEquals(
            "Je n'ai pas pu vérifier tous les noms. J'ai un doute : Carrouge, " +
                "c'est dans le canton de Vaud, ou dans le canton de Genève ?",
            ReviewSpeech.closingQuestion(draft, DraftLanguage.FRENCH)
        )
    }
}
