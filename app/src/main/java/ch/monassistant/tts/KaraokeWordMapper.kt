package ch.monassistant.tts

import kotlin.math.roundToLong

data class WordSpan(
    val start: Int,
    val end: Int,
    val word: String
)

data class WordTiming(
    val span: WordSpan,
    val startDelayMs: Long,
    val durationMs: Long
)

/**
 * Pure-Kotlin word tokenizer, TTS range snapper, and fallback timing estimator
 * tailored for French and Portuguese text (accents, apostrophes, hyphens, numbers/CHF).
 */
object KaraokeWordMapper {

    private const val MIN_RATE = 0.25f
    private const val MAX_RATE = 3.0f
    private const val BASE_MS_PER_WORD = 150.0
    private const val MS_PER_CHAR = 38.0
    private const val MIN_WORD_BASE_MS = 200.0
    private const val MAX_WORD_BASE_MS = 760.0
    private const val MIN_WORD_SCALED_MS = 80L
    private const val SHORT_PAUSE_MS = 130.0
    private const val SENTENCE_PAUSE_MS = 260.0

    /**
     * Tokenizes [text] into [WordSpan]s preserving French/Portuguese diacritics,
     * internal apostrophes (`l'immeuble`, `aujourd'hui`), internal hyphens
     * (`Henry-Moussard`, `faz-me`), decimal/grouped numbers (`1'250.50`, `14:30`),
     * leading `+` on numbers (`+41`), and trailing `%`/`°` on digits (`20%`).
     */
    fun tokenize(text: String): List<WordSpan> {
        if (text.isEmpty()) return emptyList()

        val spans = mutableListOf<WordSpan>()
        val length = text.length
        var index = 0

        while (index < length) {
            val ch = text[index]
            val startsPhonePrefix = ch == '+' &&
                index + 1 < length &&
                text[index + 1].isDigit() &&
                (index == 0 || !text[index - 1].isLetterOrDigit())

            if (ch.isLetterOrDigit() || startsPhonePrefix) {
                val start = index
                index++

                while (index < length) {
                    val current = text[index]
                    if (current.isLetterOrDigit()) {
                        index++
                        continue
                    }

                    val prev = text[index - 1]
                    val hasNext = index + 1 < length
                    val next = if (hasNext) text[index + 1] else '\u0000'

                    val isInternalWordConnector = hasNext &&
                        next.isLetterOrDigit() &&
                        (isApostrophe(current) || isHyphen(current))

                    val isInternalNumericSeparator = hasNext &&
                        prev.isDigit() &&
                        next.isDigit() &&
                        (current == '.' || current == ',' || current == ':')

                    val isTrailingNumericUnit = (current == '%' || current == '°') && prev.isDigit()

                    if (isInternalWordConnector || isInternalNumericSeparator || isTrailingNumericUnit) {
                        index++
                    } else {
                        break
                    }
                }

                spans.add(
                    WordSpan(
                        start = start,
                        end = index,
                        word = text.substring(start, index)
                    )
                )
            } else {
                index++
            }
        }

        return spans
    }

    /**
     * Snaps a raw TTS `(start, end)` range to full word boundaries in [text].
     * Handles engines that send `(start, start)` or partial intra-word slices.
     */
    fun snapToWordBounds(text: String, rawStart: Int, rawEnd: Int): WordSpan? {
        if (text.isEmpty() || rawStart < 0 || rawStart >= text.length) return null
        val spans = tokenize(text)
        return snapToWordBounds(spans, text.length, rawStart, rawEnd)
    }

    /**
     * Snaps a raw TTS `(start, end)` range against precomputed [spans] for a text of [textLength].
     */
    fun snapToWordBounds(
        spans: List<WordSpan>,
        textLength: Int,
        rawStart: Int,
        rawEnd: Int
    ): WordSpan? {
        if (spans.isEmpty() || rawStart < 0 || rawStart >= textLength) return null

        val effectiveEnd = maxOf(rawEnd.coerceAtMost(textLength), rawStart + 1)
        val overlapping = spans.filter { it.start < effectiveEnd && it.end > rawStart }

        if (overlapping.isNotEmpty()) {
            val first = overlapping.first()
            val last = overlapping.last()
            return if (first == last) {
                first
            } else {
                WordSpan(
                    start = first.start,
                    end = last.end,
                    word = "" // Composite multi-word span; callers highlight by [start, end).
                )
            }
        }

        // If TTS landed on whitespace or punctuation between words, snap to the upcoming word,
        // or to the final word if we're in trailing punctuation at the end of the utterance.
        return spans.firstOrNull { it.start >= rawStart } ?: spans.last()
    }

    /**
     * Resolves a tapped character index to the exact start offset of the tapped word
     * (for tap-to-read jumping inside KaraokeTextCard).
     * Tapping the right edge of a word keeps the reader on that word instead of skipping ahead.
     */
    fun findWordStartForTap(text: String, tappedIndex: Int): Int {
        if (text.isEmpty()) return 0
        val spans = tokenize(text)
        if (spans.isEmpty()) return 0
        val clamped = tappedIndex.coerceIn(0, text.length)
        // Direct hit inside a word [start, end)
        spans.firstOrNull { clamped in it.start until it.end }?.let { return it.start }
        // Right edge of a word (Compose getOffsetForPosition returns span.end on right edge)
        spans.firstOrNull { clamped == it.end }?.let { return it.start }
        // Otherwise snap to the next word, or the last word if past the end.
        return (spans.firstOrNull { it.start > clamped } ?: spans.last()).start
    }

    /**
     * Estimates a word-by-word highlight schedule scaled by [speechRate] for TTS engines
     * that do not emit `onRangeStart`.
     */
    fun estimateSchedule(text: String, speechRate: Float = 1.0f): List<WordTiming> {
        val spans = tokenize(text)
        return estimateSchedule(spans, text, speechRate)
    }

    /**
     * Estimates a word-by-word highlight schedule from precomputed [spans].
     */
    fun estimateSchedule(
        spans: List<WordSpan>,
        text: String,
        speechRate: Float = 1.0f
    ): List<WordTiming> {
        if (spans.isEmpty()) return emptyList()

        val safeRate = speechRate.coerceIn(MIN_RATE, MAX_RATE)
        val timings = ArrayList<WordTiming>(spans.size)
        var elapsedMs = 0L

        for (i in spans.indices) {
            val span = spans[i]
            val baseWordMs = (BASE_MS_PER_WORD + span.word.length * MS_PER_CHAR)
                .coerceIn(MIN_WORD_BASE_MS, MAX_WORD_BASE_MS)

            val gapEnd = if (i + 1 < spans.size) spans[i + 1].start else text.length
            val trailingGap = if (span.end < gapEnd) text.substring(span.end, gapEnd) else ""
            val pauseMs = when {
                trailingGap.any { it == '.' || it == '!' || it == '?' || it == '\n' } -> SENTENCE_PAUSE_MS
                trailingGap.any { it == ',' || it == ';' || it == ':' } -> SHORT_PAUSE_MS
                else -> 0.0
            }

            val durationMs = ((baseWordMs + pauseMs) / safeRate)
                .roundToLong()
                .coerceAtLeast(MIN_WORD_SCALED_MS)

            timings.add(
                WordTiming(
                    span = span,
                    startDelayMs = elapsedMs,
                    durationMs = durationMs
                )
            )
            elapsedMs += durationMs
        }

        return timings
    }

    private fun isApostrophe(ch: Char): Boolean {
        return ch == '\'' || ch == '\u2019' || ch == '\u02BC'
    }

    private fun isHyphen(ch: Char): Boolean {
        return ch == '-' || ch == '\u2010' || ch == '\u2011'
    }
}
