package ch.monassistant.ai

import ch.monassistant.core.model.GeminiModelConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiApiKeyValidatorTest {

    @Test
    fun `selectBestModels prefers gemini-live-1 and gemini-4-hydrogen when available`() {
        val json = """
            {
              "models": [
                { "name": "models/gemini-2.0-flash", "supportedGenerationMethods": ["generateContent"] },
                { "name": "models/gemini-4-live", "supportedGenerationMethods": ["bidiGenerateContent"] },
                { "name": "models/gemini-live-1", "supportedGenerationMethods": ["bidiGenerateContent"] },
                { "name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent"] },
                { "name": "models/gemini-4-hydrogen", "supportedGenerationMethods": ["generateContent"] }
              ]
            }
        """.trimIndent()

        val parsed = GeminiApiKeyValidator.parseModelsResponse(json)
        val selected = GeminiApiKeyValidator.selectBestModels(parsed)

        assertEquals("models/gemini-live-1", selected.liveModel)
        assertEquals("gemini-4-hydrogen", selected.fastModel)
    }

    @Test
    fun `selectBestModels falls back to gemini-2_5-flash and any bidiGenerateContent model`() {
        val json = """
            {
              "models": [
                { "name": "models/gemini-2.5-flash-preview-tts", "supportedGenerationMethods": ["generateContent"] },
                { "name": "models/gemini-2.5-flash-native-audio-preview-09-2025", "supportedGenerationMethods": ["bidiGenerateContent"] },
                { "name": "models/gemini-2.5-flash", "supportedGenerationMethods": ["generateContent"] },
                { "name": "models/gemini-2.0-flash", "supportedGenerationMethods": ["generateContent"] }
              ]
            }
        """.trimIndent()

        val parsed = GeminiApiKeyValidator.parseModelsResponse(json)
        val selected = GeminiApiKeyValidator.selectBestModels(parsed)

        assertEquals("models/gemini-2.5-flash-native-audio-preview-09-2025", selected.liveModel)
        assertEquals("gemini-2.5-flash", selected.fastModel)
    }

    @Test
    fun `selectBestModels picks generic bidiGenerateContent model if preferred names absent`() {
        val models = listOf(
            RemoteGeminiModel("models/gemini-experimental-realtime", listOf("bidiGenerateContent")),
            RemoteGeminiModel("models/gemini-2.0-flash-001", listOf("generateContent"))
        )

        val selected = GeminiApiKeyValidator.selectBestModels(models)
        assertEquals("models/gemini-experimental-realtime", selected.liveModel)
        assertEquals("gemini-2.0-flash-001", selected.fastModel)
    }

    @Test
    fun `selectBestModels returns defaults on empty or malformed input`() {
        assertTrue(GeminiApiKeyValidator.parseModelsResponse("invalid").isEmpty())

        val selected = GeminiApiKeyValidator.selectBestModels(emptyList())
        assertEquals(GeminiModelConfig.DEFAULT_LIVE_MODEL, selected.liveModel)
        assertEquals(GeminiModelConfig.DEFAULT_FAST_MODEL, selected.fastModel)
    }
}
