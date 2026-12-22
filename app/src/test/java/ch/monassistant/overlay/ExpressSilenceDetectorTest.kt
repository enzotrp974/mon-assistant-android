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
    fun `stops at max duration 60 s during continuous speech`() {
        val detector = SilenceDetector()

        assertEquals(SilenceDecision.CONTINUE, detector.onFrame(rms = 1500.0, elapsedMs = 500L))
        assertEquals(SilenceDecision.CONTINUE, detector.onFrame(rms = 1500.0, elapsedMs = 59_999L))
        assertEquals(
            SilenceDecision.STOP_MAX_DURATION,
            detector.onFrame(rms = 1500.0, elapsedMs = 60_000L)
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

    @Test
    fun `stops after his sentence even with an engine running behind him`() {
        val detector = SilenceDetector()
        var now = 0L
        fun play(rms: Double, durationMs: Long): SilenceDecision {
            val end = now + durationMs
            var decision = SilenceDecision.CONTINUE
            while (now < end && decision == SilenceDecision.CONTINUE) {
                now += 40L
                decision = detector.onFrame(rms, now)
            }
            return decision
        }

        assertEquals(SilenceDecision.CONTINUE, play(rms = 700.0, durationMs = 1_000L))
        assertEquals(SilenceDecision.CONTINUE, play(rms = 4_000.0, durationMs = 3_000L))
        assertEquals(SilenceDecision.CONTINUE, play(rms = 700.0, durationMs = 1_000L))
        assertEquals(SilenceDecision.CONTINUE, play(rms = 4_000.0, durationMs = 2_000L))
        assertEquals(SilenceDecision.STOP_SILENCE_AFTER_SPEECH, play(rms = 700.0, durationMs = 3_000L))
    }

    @Test
    fun `a bump on the phone does not hide the voice that follows`() {
        val detector = SilenceDetector()
        repeat(3) { detector.onFrame(rms = 15_000.0, elapsedMs = 40L * (it + 1)) }
        for (frame in 4..100) {
            assertEquals(SilenceDecision.CONTINUE, detector.onFrame(rms = 1_200.0, elapsedMs = 40L * frame))
        }
    }
}
