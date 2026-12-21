package ch.monassistant.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidContactsLookupMatcherTest {

    @Test
    fun `matches accented Portuguese and French names insensitively`() {
        assertEquals("jose", AndroidContactsLookup.normalizeForSearch("José"))
        assertEquals("francois", AndroidContactsLookup.normalizeForSearch("François"))

        val score = AndroidContactsLookup.scoreMatch("Jose", "José Ferreira", "")
        assertTrue("Expected positive score for accent-folded match", score > 0)
    }

    @Test
    fun `ranks exact name and company matches appropriately`() {
        val exact = AndroidContactsLookup.scoreMatch("Jean Dupont", "Jean Dupont", "Régie Naef")
        val partial = AndroidContactsLookup.scoreMatch("Naef", "Jean Dupont", "Régie Naef")
        val multiToken = AndroidContactsLookup.scoreMatch("jean naef", "Jean Dupont", "Régie Naef")
        val miss = AndroidContactsLookup.scoreMatch("Plombier XYZ", "Jean Dupont", "Régie Naef")

        assertTrue(exact > partial)
        assertTrue(partial > 0)
        assertTrue(multiToken > 0)
        assertEquals(0, miss)
    }
}
