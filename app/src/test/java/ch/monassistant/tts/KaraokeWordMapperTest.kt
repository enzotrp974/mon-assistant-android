package ch.monassistant.tts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KaraokeWordMapperTest {

    @Test
    fun `tokenize preserves French accents ligatures apostrophes and hyphens`() {
        val text = "À bientôt à l'immeuble Henry-Moussard, œuvre prête jusqu'aujourd'hui !"
        val spans = KaraokeWordMapper.tokenize(text)

        assertEquals(
            listOf(
                "À",
                "bientôt",
                "à",
                "l'immeuble",
                "Henry-Moussard",
                "œuvre",
                "prête",
                "jusqu'aujourd'hui"
            ),
            spans.map { it.word }
        )

        for (span in spans) {
            assertEquals(span.word, text.substring(span.start, span.end))
        }
    }

    @Test
    fun `tokenize preserves typographic apostrophe and strips outer quote apostrophes`() {
        val text = "L’entreprise dit 'bonjour' aujourd’hui."
        val spans = KaraokeWordMapper.tokenize(text)

        assertEquals(
            listOf("L’entreprise", "dit", "bonjour", "aujourd’hui"),
            spans.map { it.word }
        )
    }

    @Test
    fun `tokenize handles Swiss CHF amounts numbers times phones and percentages`() {
        val text = "Devis CHF 1'250.50 à 14:30 (+41 79 123 45 67) avec 20% de rabais."
        val spans = KaraokeWordMapper.tokenize(text)

        assertEquals(
            listOf(
                "Devis",
                "CHF",
                "1'250.50",
                "à",
                "14:30",
                "+41",
                "79",
                "123",
                "45",
                "67",
                "avec",
                "20%",
                "de",
                "rabais"
            ),
            spans.map { it.word }
        )
    }

    @Test
    fun `tokenize preserves Portuguese diacritics and hyphenated enclitics`() {
        val text = "Olá João, amanhã digo-lhe que a construção está óptima em São Cristóvão!"
        val spans = KaraokeWordMapper.tokenize(text)

        assertEquals(
            listOf(
                "Olá",
                "João",
                "amanhã",
                "digo-lhe",
                "que",
                "a",
                "construção",
                "está",
                "óptima",
                "em",
                "São",
                "Cristóvão"
            ),
            spans.map { it.word }
        )
    }

    @Test
    fun `tokenize ignores standalone dashes and punctuation-only text`() {
        assertEquals(emptyList<WordSpan>(), KaraokeWordMapper.tokenize(""))
        assertEquals(emptyList<WordSpan>(), KaraokeWordMapper.tokenize("   --- ... !! ? "))

        val spans = KaraokeWordMapper.tokenize("Bonjour - merci")
        assertEquals(listOf("Bonjour", "merci"), spans.map { it.word })
    }

    @Test
    fun `snapToWordBounds snaps Samsung zero-length and partial ranges to full words`() {
        val text = "Bonjour l'immeuble Henry-Moussard !"
        // "Bonjour" = 0..7, "l'immeuble" = 8..18, "Henry-Moussard" = 19..33

        // Exact span
        val exact = KaraokeWordMapper.snapToWordBounds(text, 8, 18)
        assertNotNull(exact)
        assertEquals(8, exact!!.start)
        assertEquals(18, exact.end)

        // Zero-length range (common on some Samsung TTS engines)
        val zeroLen = KaraokeWordMapper.snapToWordBounds(text, 10, 10)
        assertNotNull(zeroLen)
        assertEquals(8, zeroLen!!.start)
        assertEquals(18, zeroLen.end)

        // Single character range mid-hyphen
        val partialHyphen = KaraokeWordMapper.snapToWordBounds(text, 24, 25)
        assertNotNull(partialHyphen)
        assertEquals(19, partialHyphen!!.start)
        assertEquals(33, partialHyphen.end)
    }

    @Test
    fun `snapToWordBounds handles gaps trailing punctuation and invalid bounds`() {
        val text = "Salut, monde."
        // "Salut" = 0..5, "monde" = 7..12

        // Gap right before "monde" snaps to "monde"
        val gap = KaraokeWordMapper.snapToWordBounds(text, 6, 7)
        assertEquals(7, gap?.start)
        assertEquals(12, gap?.end)

        // Trailing period snaps to final word "monde"
        val trailing = KaraokeWordMapper.snapToWordBounds(text, 12, 13)
        assertEquals(7, trailing?.start)
        assertEquals(12, trailing?.end)

        // Multi-word overlap snaps from first word start to last word end
        val multi = KaraokeWordMapper.snapToWordBounds(text, 2, 10)
        assertEquals(0, multi?.start)
        assertEquals(12, multi?.end)

        // Invalid indices
        assertNull(KaraokeWordMapper.snapToWordBounds(text, -1, 2))
        assertNull(KaraokeWordMapper.snapToWordBounds(text, text.length, text.length + 1))
        assertNull(KaraokeWordMapper.snapToWordBounds("", 0, 1))
    }

    @Test
    fun `estimateSchedule builds contiguous schedule scaled by speechRate`() {
        val text = "Bonjour, l'immeuble Henry-Moussard est prêt."
        val normal = KaraokeWordMapper.estimateSchedule(text, speechRate = 1.0f)
        val fast = KaraokeWordMapper.estimateSchedule(text, speechRate = 1.5f)
        val slow = KaraokeWordMapper.estimateSchedule(text, speechRate = 0.7f)

        assertEquals(5, normal.size)
        assertEquals(0L, normal.first().startDelayMs)

        // Contiguous delays
        for (i in 0 until normal.size - 1) {
            assertEquals(
                normal[i].startDelayMs + normal[i].durationMs,
                normal[i + 1].startDelayMs
            )
        }

        // Long word takes longer than short word ("est" vs "Henry-Moussard")
        val longWord = normal.first { it.span.word == "Henry-Moussard" }
        val shortWord = normal.first { it.span.word == "est" }
        assertTrue(longWord.durationMs > shortWord.durationMs)

        // Rate scaling
        val normalTotal = normal.last().startDelayMs + normal.last().durationMs
        val fastTotal = fast.last().startDelayMs + fast.last().durationMs
        val slowTotal = slow.last().startDelayMs + slow.last().durationMs
        assertTrue(fastTotal < normalTotal)
        assertTrue(normalTotal < slowTotal)

        assertEquals(emptyList<WordTiming>(), KaraokeWordMapper.estimateSchedule("   "))
    }

    @Test
    fun `findWordStartForTap snaps middle of word and whitespace to nearest word start`() {
        val text = "Bonjour l'immeuble Henry-Moussard"
        // "Bonjour" = 0..7, "l'immeuble" = 8..18, "Henry-Moussard" = 19..33
        assertEquals(0, KaraokeWordMapper.findWordStartForTap(text, 3))
        assertEquals(8, KaraokeWordMapper.findWordStartForTap(text, 12))
        assertEquals(8, KaraokeWordMapper.findWordStartForTap(text, 18)) // right edge of word stays on tapped word
        assertEquals(19, KaraokeWordMapper.findWordStartForTap(text, 25))
        assertEquals(0, KaraokeWordMapper.findWordStartForTap("", 0))
    }
}
