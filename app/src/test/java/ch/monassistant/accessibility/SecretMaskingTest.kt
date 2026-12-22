package ch.monassistant.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretMaskingTest {

    @Test
    fun `codes, passwords and account numbers never leave the screen`() {
        assertEquals("Votre code est [masqué]", SecretMasking.mask("Votre code est 482913"))
        assertEquals("[masqué]", SecretMasking.mask("482 913"))
        assertFalse("0076" in SecretMasking.mask("Versez sur CH93 0076 2011 6238 5295 7 svp"))
        assertFalse("4242" in SecretMasking.mask("Carte 4242 4242 4242 4242"))
        assertFalse("Soleil12" in SecretMasking.mask("Mot de passe : Soleil12"))
    }

    @Test
    fun `an ordinary message stays readable`() {
        val message = "Bonjour, rendez-vous mardi 14 à 9h30, 12 rue de Carouge, 1205 Genève. Tél. 079 123 45 67."
        assertEquals(message, SecretMasking.mask(message))
    }

    @Test
    fun `presence and time do not change the conversation, the contact does`() {
        fun print(vararg labels: String) =
            InsertionGuard.computeWindowFingerprint(labels.map { ObservedNode(text = it) })
        assertEquals(print("Paulo", "en ligne"), print("Paulo", "vu aujourd'hui à 14:23"))
        assertEquals(print("Paulo", "en ligne"), print("12", "Paulo"))
        assertNotEquals(print("Paulo", "en ligne"), print("Régie", "en ligne"))
        assertTrue(print("Paulo").isNotBlank())
    }
}
