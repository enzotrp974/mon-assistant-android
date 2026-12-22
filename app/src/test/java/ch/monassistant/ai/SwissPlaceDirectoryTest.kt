package ch.monassistant.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SwissPlaceDirectoryTest {

    @Test
    fun officialSpellingIsReadableAndWithoutHouseNumber() {
        val answer = results("Rue <b>Henri-MUSSARD 2</b> <b>1208 Genève</b>")

        assertEquals("Henri-Mussard", SwissPlaceDirectory.findOfficialName(answer, "henri mussard"))
        assertEquals("Rue Henri-Mussard", SwissPlaceDirectory.findOfficialName(answer, "rue Henri Mussard"))
    }

    @Test
    fun missingAccentIsRestored() {
        val answer = results("<b>Chêne-Bougeries (GE)</b>")

        assertEquals("Chêne-Bougeries", SwissPlaceDirectory.findOfficialName(answer, "chene bougeries"))
    }

    @Test
    fun approximateAnswerProvesNothing() {
        val answer = results("Rue <b>Henri-MUSSARD 2</b> <b>1208 Genève</b>", fuzzy = true)

        assertNull(SwissPlaceDirectory.findOfficialName(answer, "henri mussard"))
    }

    @Test
    fun partOfAWordOrAnotherOrderProvesNothing() {
        assertNull(SwissPlaceDirectory.findOfficialName(results("Rue de <b>Carouge 2</b>"), "caro"))
        assertNull(SwissPlaceDirectory.findOfficialName(results("Rue <b>Mussard-Henri 2</b>"), "henri mussard"))
    }

    @Test
    fun brokenAnswerProvesNothing() {
        assertNull(SwissPlaceDirectory.findOfficialName("<html>panne</html>", "carouge"))
        assertNull(SwissPlaceDirectory.findOfficialName("{}", "carouge"))
    }

    private fun results(label: String, fuzzy: Boolean = false): String {
        val prefix = if (fuzzy) "\"fuzzy\":\"true\"," else ""
        return """{$prefix"results":[{"attrs":{"origin":"address","label":"$label"}}]}"""
    }
}
