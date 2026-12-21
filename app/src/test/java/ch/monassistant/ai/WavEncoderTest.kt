package ch.monassistant.ai

import ch.monassistant.audio.MediaAudioEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class WavEncoderTest {

    @Test
    fun `pcm16kToWav writes valid 44-byte RIFF WAVE header and preserves payload`() {
        val pcm = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x7F, 0x00, -1, -128)
        val wav = WavEncoder.pcm16kToWav(pcm)

        assertEquals(44 + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36 + pcm.size, buf.getInt(4))
        assertEquals(16, buf.getInt(16)) // PCM subchunk size
        assertEquals(1.toShort(), buf.getShort(20)) // AudioFormat = PCM
        assertEquals(1.toShort(), buf.getShort(22)) // Mono
        assertEquals(16_000, buf.getInt(24)) // SampleRate
        assertEquals(32_000, buf.getInt(28)) // ByteRate
        assertEquals(2.toShort(), buf.getShort(32)) // BlockAlign
        assertEquals(16.toShort(), buf.getShort(34)) // BitsPerSample
        assertEquals(pcm.size, buf.getInt(40)) // Data chunk size

        assertArrayEquals(pcm, wav.copyOfRange(44, wav.size))
    }

    @Test
    fun `pcm16kToWav handles empty audio`() {
        val wav = WavEncoder.pcm16kToWav(ByteArray(0))
        assertEquals(44, wav.size)
        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(36, buf.getInt(4))
        assertEquals(0, buf.getInt(40))
    }

    @Test
    fun `computeNormalizedRms returns 0 on silence and increases with signal amplitude`() {
        val silence = ByteArray(640)
        assertEquals(0f, MediaAudioEngine.computeNormalizedRms(silence), 0.0001f)

        val quiet = pcmFromConstantSample(400)
        val loud = pcmFromConstantSample(12_000)

        val quietLevel = MediaAudioEngine.computeNormalizedRms(quiet)
        val loudLevel = MediaAudioEngine.computeNormalizedRms(loud)

        assertTrue(quietLevel in 0.05f..0.7f)
        assertTrue(loudLevel > quietLevel)
        assertTrue(loudLevel <= 1f)
    }

    private fun pcmFromConstantSample(sample: Short): ByteArray {
        val out = ByteArray(640)
        val lo = (sample.toInt() and 0xFF).toByte()
        val hi = ((sample.toInt() shr 8) and 0xFF).toByte()
        var i = 0
        while (i < out.size) {
            out[i] = lo
            out[i + 1] = hi
            i += 2
        }
        return out
    }
}
