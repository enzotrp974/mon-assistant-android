package ch.monassistant.ai

import ch.monassistant.core.contracts.GeminiKeyValidator
import ch.monassistant.core.model.ApiKeyValidationResult
import ch.monassistant.core.model.GeminiModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

data class RemoteGeminiModel(
    val name: String,
    val supportedGenerationMethods: List<String>
)

/**
 * Validates the Gemini API key via GET /v1beta/models (x-goog-api-key header, never logged)
 * and auto-detects the best available Live and Fast models.
 */
class GeminiApiKeyValidator(
    private val httpClient: OkHttpClient = defaultOkHttpClient()
) : GeminiKeyValidator {

    override suspend fun validateAndDetectModels(apiKey: String): ApiKeyValidationResult {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank()) {
            return ApiKeyValidationResult(
                isValid = false,
                message = "La clé API Gemini est vide."
            )
        }

        return withContext(Dispatchers.IO) {
            try {
                val allModels = mutableListOf<RemoteGeminiModel>()
                var pageToken: String? = null
                var pageCount = 0

                while (pageCount < MAX_MODEL_PAGES) {
                    pageCount++
                    val pageUrl = buildModelsPageUrl(pageToken)
                    val request = Request.Builder()
                        .url(pageUrl)
                        .get()
                        .header("x-goog-api-key", cleanKey)
                        .build()

                    val pageResult = httpClient.newCall(request).execute().use { response ->
                        val body = response.body?.string().orEmpty()
                        when {
                            response.isSuccessful -> {
                                allModels += parseModelsResponse(body)
                                Pair(true, extractNextPageToken(body))
                            }
                            response.code == 400 || response.code == 401 || response.code == 403 -> {
                                return@withContext ApiKeyValidationResult(
                                    isValid = false,
                                    message = "Clé API invalide ou refusée par Google (code ${response.code})."
                                )
                            }
                            else -> {
                                return@withContext ApiKeyValidationResult(
                                    isValid = false,
                                    message = "Impossible de vérifier la clé pour le moment (code ${response.code})."
                                )
                            }
                        }
                    }

                    pageToken = pageResult.second
                    if (pageToken.isNullOrBlank()) break
                }

                val selection = selectBestModels(allModels)
                ApiKeyValidationResult(
                    isValid = true,
                    detectedLiveModel = selection.liveModel,
                    detectedFastModel = selection.fastModel,
                    message = "Clé valide ! Modèles prêts (${selection.fastModel} et ${selection.liveModel.removePrefix("models/")})."
                )
            } catch (_: IOException) {
                ApiKeyValidationResult(
                    isValid = false,
                    message = "Pas de connexion internet pour tester la clé."
                )
            } catch (_: Throwable) {
                ApiKeyValidationResult(
                    isValid = false,
                    message = "Erreur inattendue pendant la vérification de la clé."
                )
            }
        }
    }

    data class SelectedModels(
        val liveModel: String,
        val fastModel: String
    )

    companion object {
        private val MODELS_ENDPOINT = GeminiEndpoints.models
        private const val MAX_MODEL_PAGES = 5

        internal fun buildModelsPageUrl(pageToken: String?): String {
            return if (pageToken.isNullOrBlank()) {
                "$MODELS_ENDPOINT?pageSize=1000"
            } else {
                "$MODELS_ENDPOINT?pageSize=1000&pageToken=$pageToken"
            }
        }

        internal fun extractNextPageToken(rawJson: String): String? {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return null
            return (root["nextPageToken"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
        }

        private val LIVE_PRIORITY = listOf(
            "gemini-live-1",
            "gemini-4-live",
            "gemini-3.8-live",
            "gemini-2.5-flash-native-audio",
            "gemini-2.5-flash-live",
            "gemini-2.0-flash-live",
            "gemini-2.0-flash-exp"
        )

        private val FAST_PRIORITY = listOf(
            "gemini-3.8-flash",
            "gemini-4-hydrogen",
            "gemini-3.6-flash",
            "gemini-3.5-flash",
            "gemini-2.5-flash",
            "gemini-2.0-flash"
        )

        private val json = Json { ignoreUnknownKeys = true }

        fun parseModelsResponse(rawJson: String): List<RemoteGeminiModel> {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return emptyList()
            val modelsArr = root["models"] as? JsonArray ?: return emptyList()

            return modelsArr.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val name = (obj["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                    ?: return@mapNotNull null
                val methods = (obj["supportedGenerationMethods"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                    .orEmpty()
                RemoteGeminiModel(name = name, supportedGenerationMethods = methods)
            }
        }

        fun selectBestModels(models: List<RemoteGeminiModel>): SelectedModels {
            if (models.isEmpty()) {
                return SelectedModels(
                    liveModel = GeminiModelConfig.DEFAULT_LIVE_MODEL,
                    fastModel = GeminiModelConfig.DEFAULT_FAST_MODEL
                )
            }

            val selectedLive = pickLiveModel(models)
            val selectedFast = pickFastModel(models)
            return SelectedModels(
                liveModel = selectedLive,
                fastModel = selectedFast
            )
        }

        private fun pickLiveModel(models: List<RemoteGeminiModel>): String {
            val bidiCapable = models.filter { model ->
                model.supportedGenerationMethods.any {
                    it.equals("bidiGenerateContent", ignoreCase = true)
                }
            }
            // Les variantes « translate » ne font que traduire : elles n'ont ni outils ni conversation.
            val pool = (if (bidiCapable.isNotEmpty()) bidiCapable else models)
                .filterNot { it.name.contains("translate", ignoreCase = true) }

            for (preferred in LIVE_PRIORITY) {
                val match = pool.firstOrNull { model ->
                    val short = model.name.removePrefix("models/").lowercase()
                    short == preferred || short.startsWith("$preferred-") || short.contains(preferred)
                }
                if (match != null) {
                    return LiveProtocolParser.normalizeLiveModelName(match.name)
                }
            }

            val anyBidi = bidiCapable.firstOrNull { !it.name.contains("translate", ignoreCase = true) }
            if (anyBidi != null) {
                return LiveProtocolParser.normalizeLiveModelName(anyBidi.name)
            }

            return GeminiModelConfig.DEFAULT_LIVE_MODEL
        }

        private fun pickFastModel(models: List<RemoteGeminiModel>): String {
            val genCapable = models.filter { model ->
                val short = model.name.removePrefix("models/").lowercase()
                val supportsGenerate = model.supportedGenerationMethods.isEmpty() ||
                    model.supportedGenerationMethods.any { it.equals("generateContent", ignoreCase = true) }
                val excluded = short.contains("-tts") ||
                    short.contains("-image") ||
                    short.contains("imagen") ||
                    short.contains("veo") ||
                    short.contains("embedding") ||
                    short.contains("native-audio") ||
                    short.contains("-live")
                supportsGenerate && !excluded
            }

            for (preferred in FAST_PRIORITY) {
                val exactOrStable = genCapable.firstOrNull { model ->
                    val short = model.name.removePrefix("models/").lowercase()
                    short == preferred
                }
                if (exactOrStable != null) {
                    return exactOrStable.name.removePrefix("models/")
                }
                val variant = genCapable.firstOrNull { model ->
                    val short = model.name.removePrefix("models/").lowercase()
                    short.startsWith("$preferred-") && !short.contains("lite")
                }
                if (variant != null) {
                    return variant.name.removePrefix("models/")
                }
            }

            val anyFlashOrHydrogen = genCapable.firstOrNull { model ->
                val short = model.name.removePrefix("models/").lowercase()
                short.contains("hydrogen") || short.contains("flash")
            }
            if (anyFlashOrHydrogen != null) {
                return anyFlashOrHydrogen.name.removePrefix("models/")
            }

            return genCapable.firstOrNull()?.name?.removePrefix("models/")
                ?: GeminiModelConfig.DEFAULT_FAST_MODEL
        }

        private fun defaultOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()
        }
    }
}
