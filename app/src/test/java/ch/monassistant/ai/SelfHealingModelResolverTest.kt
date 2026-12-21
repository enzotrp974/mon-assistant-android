package ch.monassistant.ai

import ch.monassistant.core.contracts.GeminiKeyValidator
import ch.monassistant.core.contracts.SecureKeyStore
import ch.monassistant.core.model.ApiKeyValidationResult
import ch.monassistant.core.model.GeminiModelConfig
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfHealingModelResolverTest {

    @Test
    fun `isRecoverableModelError matches 404 1007 1008 deprecated and rejects transient network errors`() {
        assertTrue(SelfHealingModelResolver.isRecoverableModelError("HTTP 404 model not found"))
        assertTrue(SelfHealingModelResolver.isRecoverableModelError("WebSocket closed 1008: model not supported"))
        assertTrue(SelfHealingModelResolver.isRecoverableModelError("1007 invalid model"))
        assertTrue(SelfHealingModelResolver.isRecoverableModelError("Model deprecated"))

        assertFalse(SelfHealingModelResolver.isRecoverableModelError("SocketTimeoutException"))
        assertFalse(SelfHealingModelResolver.isRecoverableModelError("429 quota exceeded"))
        assertFalse(SelfHealingModelResolver.isRecoverableModelError("401 unauthorized"))
    }

    @Test
    fun `refreshIfStale skips fresh models and refreshes after 7 days`() = runTest {
        var now = 1_000_000L
        val store = InMemoryKeyStore(
            apiKey = "AIzaTest",
            config = GeminiModelConfig(
                liveModel = "models/old-live",
                fastModel = "old-fast",
                lastModelRefreshMs = now - 1000L
            )
        )
        val validator = CountingValidator(
            ApiKeyValidationResult(
                isValid = true,
                detectedLiveModel = "models/new-live",
                detectedFastModel = "new-fast",
                message = "OK"
            )
        )
        val resolver = SelfHealingModelResolver(store, validator, clockMs = { now })

        // Fresh -> no call
        assertFalse(resolver.refreshIfStale())
        assertEquals(0, validator.calls)

        // Advance 8 days -> refreshes and saves new models
        now += SelfHealingModelResolver.MODEL_REFRESH_INTERVAL_MS + 60_000L
        assertTrue(resolver.refreshIfStale())
        assertEquals(1, validator.calls)
        assertEquals("models/new-live", store.getModelConfig().liveModel)
        assertEquals("new-fast", store.getModelConfig().fastModel)
        assertEquals(now, store.getModelConfig().lastModelRefreshMs)
    }

    @Test
    fun `healAfterModelError hot-swaps models and respects 5 minute cooldown`() = runTest {
        var now = 10_000_000L
        val store = InMemoryKeyStore(
            apiKey = "AIzaTest",
            config = GeminiModelConfig(liveModel = "models/deprecated-live", fastModel = "old-fast")
        )
        val validator = CountingValidator(
            ApiKeyValidationResult(
                isValid = true,
                detectedLiveModel = "models/gemini-live-next",
                detectedFastModel = "gemini-2.5-flash",
                message = "OK"
            )
        )
        val resolver = SelfHealingModelResolver(store, validator, clockMs = { now })

        assertTrue(resolver.healAfterModelError("1008 model not found"))
        assertEquals(1, validator.calls)
        assertEquals("models/gemini-live-next", store.getModelConfig().liveModel)

        // Concurrent caller within 30s shares the freshly healed models immediately (returns true, 0 extra HTTP calls)
        now += 5_000L
        assertTrue(resolver.healAfterModelError("404 model not found"))
        assertEquals(1, validator.calls)

        // Within cooldown (after 30s window) -> ignored
        now += 60_000L
        assertFalse(resolver.healAfterModelError("404 model not found"))
        assertEquals(1, validator.calls)

        // After cooldown -> allowed again
        now += SelfHealingModelResolver.ERROR_HEAL_COOLDOWN_MS
        validator.nextResult = ApiKeyValidationResult(
            isValid = true,
            detectedLiveModel = "models/gemini-live-next-2",
            detectedFastModel = "gemini-2.5-flash",
            message = "OK"
        )
        assertTrue(resolver.healAfterModelError("404 model not found"))
        assertEquals(2, validator.calls)
        assertEquals("models/gemini-live-next-2", store.getModelConfig().liveModel)
    }

    @Test
    fun `transient failed heal retries after 15s backoff instead of 5 minute lockout`() = runTest {
        var now = 50_000_000L
        val store = InMemoryKeyStore(
            apiKey = "AIzaTest",
            config = GeminiModelConfig(liveModel = "models/dead", fastModel = "old-fast")
        )
        val validator = CountingValidator(ApiKeyValidationResult(isValid = false, message = "Network error"))
        val resolver = SelfHealingModelResolver(store, validator, clockMs = { now })

        assertFalse(resolver.healAfterModelError("404 model not found"))
        assertEquals(1, validator.calls)

        // Still within 15s backoff
        now += 5_000L
        assertFalse(resolver.healAfterModelError("404 model not found"))
        assertEquals(1, validator.calls)

        // After 15s network is back -> succeeds immediately without waiting 5 minutes!
        now += SelfHealingModelResolver.FAILED_HEAL_BACKOFF_MS
        validator.nextResult = ApiKeyValidationResult(
            isValid = true,
            detectedLiveModel = "models/fresh",
            detectedFastModel = "gemini-2.5-flash",
            message = "OK"
        )
        assertTrue(resolver.healAfterModelError("404 model not found"))
        assertEquals(2, validator.calls)
        assertEquals("models/fresh", store.getModelConfig().liveModel)
    }

    @Test
    fun `parseLatestRelease detects newer version and extracts apk asset url`() {
        val json = """
            {
              "tag_name": "v2.1.0",
              "html_url": "https://github.com/enzotrp974/mon-assistant-android/releases/tag/v2.1.0",
              "assets": [
                {
                  "name": "MonAssistant-v2.1.0.apk",
                  "browser_download_url": "https://github.com/enzotrp974/mon-assistant-android/releases/download/v2.1.0/MonAssistant-v2.1.0.apk"
                }
              ]
            }
        """.trimIndent()

        val newer = SelfHealingModelResolver.parseLatestRelease(json, "2.0.0")
        assertTrue(newer.hasUpdate)
        assertEquals("v2.1.0", newer.latestVersion)
        assertTrue(newer.downloadUrl.endsWith(".apk"))

        val upToDate = SelfHealingModelResolver.parseLatestRelease(json, "2.1.0")
        assertFalse(upToDate.hasUpdate)
    }

    private class InMemoryKeyStore(
        private var apiKey: String,
        private var config: GeminiModelConfig
    ) : SecureKeyStore {
        override fun getApiKey(): String = apiKey
        override fun saveApiKey(apiKey: String) { this.apiKey = apiKey }
        override fun clearApiKey() { apiKey = "" }
        override fun hasApiKey(): Boolean = apiKey.isNotBlank()
        override fun getModelConfig(): GeminiModelConfig = config
        override fun saveModelConfig(config: GeminiModelConfig) { this.config = config }
    }

    private class CountingValidator(var nextResult: ApiKeyValidationResult) : GeminiKeyValidator {
        var calls: Int = 0
        override suspend fun validateAndDetectModels(apiKey: String): ApiKeyValidationResult {
            calls++
            return nextResult
        }
    }
}
