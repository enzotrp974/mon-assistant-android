package ch.monassistant.ai

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FallbackResilienceTest {

    @Test
    fun `shouldFlushFallbackUtterance caps continuous noise at max utterance duration or byte limit`() {
        // Continuous noise above threshold still flushes at max duration
        assertTrue(
            GeminiLiveSession.shouldFlushFallbackUtterance(
                isAboveSpeechThreshold = true,
                silentDurationMs = 0L,
                totalDurationMs = GeminiLiveSession.FALLBACK_MAX_UTTERANCE_MS,
                bufferedBytes = 32_000
            )
        )
        // Continuous noise above threshold still flushes at max byte cap
        assertTrue(
            GeminiLiveSession.shouldFlushFallbackUtterance(
                isAboveSpeechThreshold = true,
                silentDurationMs = 0L,
                totalDurationMs = 2_000L,
                bufferedBytes = GeminiLiveSession.FALLBACK_MAX_AUDIO_BYTES
            )
        )
        // Below threshold before silence timeout does not flush prematurely
        assertFalse(
            GeminiLiveSession.shouldFlushFallbackUtterance(
                isAboveSpeechThreshold = false,
                silentDurationMs = 400L,
                totalDurationMs = 3_000L,
                bufferedBytes = 32_000
            )
        )
        // Below threshold after silence timeout flushes cleanly
        assertTrue(
            GeminiLiveSession.shouldFlushFallbackUtterance(
                isAboveSpeechThreshold = false,
                silentDurationMs = GeminiLiveSession.FALLBACK_SILENCE_STOP_MS,
                totalDurationMs = 3_000L,
                bufferedBytes = 32_000
            )
        )
    }

    @Test
    fun `trimFallbackHistorySafely always starts on a plain user turn never model or functionResponse`() {
        val history = mutableListOf<JsonObject>(
            turn("model", "Réponse orpheline"),
            functionResponseTurn("search_contacts"),
            turn("user", "Bonjour"),
            turn("model", "Salut"),
            turn("user", "Écris un mail")
        )
        GeminiLiveSession.trimFallbackHistorySafely(history, maxEntries = 4)

        assertEquals("user", history.first()["role"]!!.jsonPrimitive.content)
        assertEquals(3, history.size)
    }

    @Test
    fun `GeminiApiKeyValidator builds paginated pageSize=1000 URLs and parses nextPageToken`() {
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000",
            GeminiApiKeyValidator.buildModelsPageUrl(null)
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000&pageToken=abc123",
            GeminiApiKeyValidator.buildModelsPageUrl("abc123")
        )
        assertEquals(
            "page-2-token",
            GeminiApiKeyValidator.extractNextPageToken("""{"models":[],"nextPageToken":"page-2-token"}""")
        )
    }

    private fun turn(role: String, text: String): JsonObject = buildJsonObject {
        put("role", role)
        put("parts", buildJsonArray {
            add(buildJsonObject { put("text", text) })
        })
    }

    private fun functionResponseTurn(name: String): JsonObject = buildJsonObject {
        put("role", "user")
        put("parts", buildJsonArray {
            add(buildJsonObject {
                put("functionResponse", buildJsonObject {
                    put("name", name)
                    put("response", buildJsonObject { put("ok", JsonPrimitive(true)) })
                })
            })
        })
    }
}
