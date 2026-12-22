package ch.monassistant.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceActivityTest {

    @Test
    fun `a steady engine is not a voice, speaking over it is`() {
        val detector = VoiceActivity()
        repeat(100) { frame -> assertFalse(detector.isVoice(if (frame % 2 == 0) 0.40f else 0.45f)) }
        assertTrue(detector.isVoice(0.7f))
    }

    @Test
    fun `a long sentence in a quiet room stays a voice`() {
        val detector = VoiceActivity()
        repeat(50) { assertFalse(detector.isVoice(0.05f)) }
        // Trente secondes de parole, avec un petit creux entre les mots.
        val heard = (1..750).count { frame -> detector.isVoice(if (frame % 12 == 0) 0.1f else 0.6f) }
        assertTrue(heard > 650)
    }
}
