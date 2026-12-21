package ch.monassistant.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreKeyboardContextBufferTest {

    @Test
    fun `stores and retrieves non-sensitive text within 15s TTL`() {
        var nowMs = 1_000L
        val buffer = PreKeyboardContextBuffer(ttlMs = 15_000L, clock = { nowMs })

        buffer.record("com.google.android.gm", "  Bonjour Monsieur, merci pour le devis.  ")
        assertFalse(buffer.isEmpty())

        nowMs += 15_000L
        assertEquals(
            "Bonjour Monsieur, merci pour le devis.",
            buffer.getForPackage("com.google.android.gm")
        )
    }

    @Test
    fun `expires entry after 15s TTL elapses`() {
        var nowMs = 10_000L
        val buffer = PreKeyboardContextBuffer(ttlMs = 15_000L, clock = { nowMs })

        buffer.record("com.google.android.gm", "Email reçu de Régie Naef")
        nowMs += 15_001L

        assertEquals("", buffer.getForPackage("com.google.android.gm"))
        assertTrue(buffer.isEmpty())
    }

    @Test
    fun `isolates stored text by package name`() {
        var nowMs = 5_000L
        val buffer = PreKeyboardContextBuffer(clock = { nowMs })

        buffer.record("com.google.android.gm", "Message Gmail")
        assertEquals("", buffer.getForPackage("com.whatsapp"))
        assertEquals("Message Gmail", buffer.getForPackage("com.google.android.gm"))
    }

    @Test
    fun `purge immediately wipes RAM buffer`() {
        val buffer = PreKeyboardContextBuffer(clock = { 1_000L })

        buffer.record("com.whatsapp", "On se voit demain à 8h ?")
        assertEquals("On se voit demain à 8h ?", buffer.getForPackage("com.whatsapp", 2_000L))

        buffer.purge()
        assertTrue(buffer.isEmpty(2_000L))
        assertEquals("", buffer.getForPackage("com.whatsapp", 2_000L))
    }

    @Test
    fun `blank update in same app preserves text while switching apps clears stale text`() {
        val buffer = PreKeyboardContextBuffer(clock = { 1_000L })

        buffer.record("com.google.android.gm", "Email important")
        buffer.record("com.google.android.gm", "   ")
        assertEquals("Email important", buffer.getForPackage("com.google.android.gm", 2_000L))

        buffer.record("com.whatsapp", "")
        assertEquals("", buffer.getForPackage("com.google.android.gm", 2_000L))
        assertTrue(buffer.isEmpty(2_000L))
    }

    @Test
    fun `caps stored text to prevent unbounded memory growth`() {
        val buffer = PreKeyboardContextBuffer(clock = { 1_000L })
        val hugeText = "A".repeat(8_000)

        buffer.record("com.google.android.gm", hugeText)
        assertEquals(4_000, buffer.getForPackage("com.google.android.gm", 2_000L).length)
    }
}
