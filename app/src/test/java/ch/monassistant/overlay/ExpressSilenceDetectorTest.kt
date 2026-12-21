package ch.monassistant.overlay

import ch.monassistant.overlay.ExpressAudioRecorder.SilenceDecision
import ch.monassistant.overlay.ExpressAudioRecorder.SilenceDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExpressSilenceDetectorTest {

    @Test
    fun `computeRms computes expected root mean square`() {
        val silence = shortArrayOf(0, 0, 0, 0)
        assertEquals(0.0, ExpressAudioRecorder.computeRms(silence, silence.size), 0.001)

        val constant = shortArrayOf(1000, -1000, 1000, -1000)
        assertEquals(1000.0, ExpressAudioRecorder.computeRms(constant, constant.size), 0.001)
    }

    @Test
    fun `stops after 1800ms of silence following detected speech`() {
        val detector = SilenceDetector()

        // Initial silence before speech
        assertEquals(SilenceDecision.CONTINUE, detector.onFrame(rms = 100.0, elapsedMs = 300L))
        assertFalse(detector.hasDetectedSpeech)

        // Speech detected
        assertEquals(SilenceDecision.CONTINUE, detector.onFrame(rms = 1200.0, elapsedMs = 600L))
        assertTrue(detector.hasDetectedSpeech)
        assertEquals(SilenceDecision.CONTINUE, detector.onFrame(rms = 900.0, elapsedMs = 1_200L))

        // Silence < 1800ms keeps recording
        assertEquals(SilenceDecision.CONTINUE, detector.onFrame(rms = 120.0, elapsedMs = 2_999L))

        // Silence >= 1800ms triggers auto-stop
        assertEquals(
            SilenceDecision.STOP_SILENCE_AFTER_SPEECH,
            detector.onFrame(rms = 120.0, elapsedMs = 3_000L)
        )
    }

    @Test
    fun `stops at max duration 15000ms during continuous speech`() {
        val detector = SilenceDetector()

        assertEquals(SilenceDecision.CONTINUE, detector.onFrame(rms = 1500.0, elapsedMs = 500L))
        assertEquals(SilenceDecision.CONTINUE, detector.onFrame(rms = 1500.0, elapsedMs = 14_999L))
        assertEquals(
            SilenceDecision.STOP_MAX_DURATION,
            detector.onFrame(rms = 1500.0, elapsedMs = 15_000L)
        )
    }

    @Test
    fun `stops on no speech timeout when user remains silent`() {
        val detector = SilenceDetector()

        assertEquals(SilenceDecision.CONTINUE, detector.onFrame(rms = 80.0, elapsedMs = 7_999L))
        assertEquals(
            SilenceDecision.STOP_NO_SPEECH_TIMEOUT,
            detector.onFrame(rms = 80.0, elapsedMs = 8_000L)
        )
        assertFalse(detector.hasDetectedSpeech)
    }
}
