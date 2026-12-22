package ch.monassistant.ai

import ch.monassistant.core.contracts.ExpressAssistantClient
import ch.monassistant.core.contracts.DraftProofreader
import ch.monassistant.core.contracts.ModelSelfHealer
import ch.monassistant.core.contracts.SecureKeyStore
import ch.monassistant.core.model.DraftCheck
import ch.monassistant.core.model.DraftCheckStatus
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.GeminiModelConfig
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.QuickRewriteAction
import ch.monassistant.core.model.ScreenContextSnapshot
import ch.monassistant.core.model.UserProfile
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Pure Kotlin PCM 16 kHz 16-bit mono -> RIFF/WAVE container encoder.
 */
object WavEncoder {
    private const val SAMPLE_RATE = 16_000
    private const val CHANNELS = 1
    private const val BITS_PER_SAMPLE = 16
    private const val BYTE_RATE = SAMPLE_RATE * CHANNELS * (BITS_PER_SAMPLE / 8)
    private const val BLOCK_ALIGN = CHANNELS * (BITS_PER_SAMPLE / 8)

    fun pcm16kToWav(pcm16kBytes: ByteArray): ByteArray {
        val dataSize = pcm16kBytes.size
        val riffChunkSize = 36 + dataSize
        val wav = ByteArray(44 + dataSize)

        // "RIFF"
        wav[0] = 'R'.code.toByte()
        wav[1] = 'I'.code.toByte()
        wav[2] = 'F'.code.toByte()
        wav[3] = 'F'.code.toByte()
        writeIntLe(wav, 4, riffChunkSize)

        // "WAVE"
        wav[8] = 'W'.code.toByte()
        wav[9] = 'A'.code.toByte()
        wav[10] = 'V'.code.toByte()
        wav[11] = 'E'.code.toByte()

        // "fmt "
        wav[12] = 'f'.code.toByte()
        wav[13] = 'm'.code.toByte()
        wav[14] = 't'.code.toByte()
        wav[15] = ' '.code.toByte()
        writeIntLe(wav, 16, 16) // PCM subchunk size
        writeShortLe(wav, 20, 1) // AudioFormat = 1 (PCM)
        writeShortLe(wav, 22, CHANNELS)
        writeIntLe(wav, 24, SAMPLE_RATE)
        writeIntLe(wav, 28, BYTE_RATE)
        writeShortLe(wav, 32, BLOCK_ALIGN)
        writeShortLe(wav, 34, BITS_PER_SAMPLE)

        // "data"
        wav[36] = 'd'.code.toByte()
        wav[37] = 'a'.code.toByte()
        wav[38] = 't'.code.toByte()
        wav[39] = 'a'.code.toByte()
        writeIntLe(wav, 40, dataSize)

        if (dataSize > 0) {
            System.arraycopy(pcm16kBytes, 0, wav, 44, dataSize)
        }
        return wav
    }

    private fun writeIntLe(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = (value and 0xFF).toByte()
        dest[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dest[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dest[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeShortLe(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = (value and 0xFF).toByte()
        dest[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}

/**
 * Gemini REST generateContent client for inline Express dictation and text cleanup.
 * Uses x-goog-api-key header (never query parameter, never logged) and Google Search grounding.
 */
class GeminiRestExpressClient(
    private val keyStore: SecureKeyStore,
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
    private val modelSelfHealer: ModelSelfHealer? = null
) : ExpressAssistantClient, DraftProofreader {

    private val placeNameCheck by lazy { PlaceNameCheck(SwissPlaceDirectory(httpClient)) }

    override suspend fun transformAudio(
        pcm16kBytes: ByteArray,
        context: ScreenContextSnapshot,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): Result<String> {
        if (pcm16kBytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("Aucun son n'a été capturé."))
        }
        val wavBytes = WavEncoder.pcm16kToWav(pcm16kBytes)
        val base64Wav = Base64.getEncoder().encodeToString(wavBytes)

        val parts = buildJsonArray {
            add(buildJsonObject {
                put("inlineData", buildJsonObject {
                    put("mimeType", "audio/wav")
                    put("data", base64Wav)
                })
            })
            add(buildJsonObject {
                put("text", PromptBuilder.buildExpressUserPrompt(null))
            })
        }
        val systemInstruction = PromptBuilder.buildExpressSystemInstruction(context, profile, memories)
        return writeWithRealStreets(systemInstruction, parts)
    }

    override suspend fun transformText(
        spokenText: String,
        context: ScreenContextSnapshot,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): Result<String> {
        if (spokenText.isBlank()) {
            return Result.failure(IllegalArgumentException("Le texte est vide."))
        }
        val parts = buildJsonArray {
            add(buildJsonObject {
                put("text", PromptBuilder.buildExpressUserPrompt(spokenText))
            })
        }
        val systemInstruction = PromptBuilder.buildExpressSystemInstruction(context, profile, memories)
        return writeWithRealStreets(systemInstruction, parts)
    }

    override suspend fun rewriteDraft(
        draft: DraftMessage,
        action: QuickRewriteAction,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): Result<DraftMessage> {
        val prompt = PromptBuilder.buildQuickRewritePrompt(draft, action, profile, memories)
        val parts = buildJsonArray {
            add(buildJsonObject { put("text", prompt) })
        }
        val rawResult = executeGenerateContent(
            systemInstruction = "Tu renvoies uniquement un objet JSON valide sans aucun texte autour.",
            userParts = parts,
            useGoogleSearch = false,
            expectJson = true
        )
        return rawResult.mapCatching { rawText ->
            parseRewrittenDraft(rawText, draft, action)
        }
    }

    override fun needsWebCheck(
        draft: DraftMessage,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): Boolean = DraftProofreading.needsWebCheck(draft, profile, memories)

    /**
     * Seconde lecture avec Google Search. Ne lève jamais d'erreur : en cas d'échec, le brouillon
     * revient intact et l'absence de vérification est dite clairement.
     */
    override suspend fun proofread(
        draft: DraftMessage,
        spokenByUser: String,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): DraftMessage {
        val dateChecks = DateCoherence.check(listOfNotNull(draft.subject, draft.body).joinToString("\n"))
        if (!needsWebCheck(draft, profile, memories)) {
            return draft.copy(checks = DraftProofreading.mergeChecks(dateChecks, draft.checks))
        }

        val (places, search) = coroutineScope {
            val placesJob = async { withTimeoutOrNull(PROOFREAD_TIMEOUT_MS) { reviewPlaces(draft, spokenByUser, profile, memories) } }
            val searchJob = async { withTimeoutOrNull(PROOFREAD_TIMEOUT_MS) { reviewWithSearch(draft, spokenByUser, profile, memories) } }
            placesJob.await() to searchJob.await()
        }
        // L'annuaire officiel passe avant la recherche : elle ne complète que ce qu'il ne connaît pas.
        val facts = places?.facts.orEmpty().let { proven -> proven + search.orEmpty().filterNot { it.isCoveredBy(proven) } }
        val reviewed = DraftProofreading.applyFacts(draft, facts)
        val isIncomplete = search == null && (places == null || places.hasUnknownNames || places.facts.isEmpty())
        val result = if (isIncomplete) {
            reviewed.copy(checks = DraftProofreading.mergeChecks(reviewed.checks, listOf(DraftProofreading.namesNotChecked)))
        } else {
            reviewed
        }
        return result.copy(checks = DraftProofreading.mergeChecks(dateChecks, result.checks))
    }

    /** Gemini propose les orthographes (sans recherche, donc même avec une clé gratuite), l'annuaire tranche. */
    private suspend fun reviewPlaces(
        draft: DraftMessage,
        spokenByUser: String,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): PlaceReview? {
        val streets = PlacesByEar.streetsIn(listOfNotNull(draft.subject, draft.body).joinToString("\n"))
        val answer = withTimeoutOrNull(PLACES_TIMEOUT_MS) {
            requestGenerateContent(
                systemInstruction = "Tu connais très bien les rues et les communes suisses. Tu réponds uniquement par un objet JSON valide.",
                userParts = textParts(PromptBuilder.buildPlaceSpellingsPrompt(draft, spokenByUser, profile, memories)),
                useGoogleSearch = false,
                expectJson = true,
                backupAfterMs = PLACES_BACKUP_AFTER_MS
            ).getOrNull()
        }
        val guesses = answer?.let { PlaceNameCheck.parseGuesses(extractCandidateText(it)) }
        // Sans Gemini, les rues et les immeubles se repèrent tout seuls ; le reste est annoncé comme non vérifié.
        val missed = streets.filter { street -> guesses?.places.orEmpty().none { it.text in street || street in it.text } }
        return withContext(Dispatchers.Default) {
            placeNameCheck.review(
                PlaceGuesses(
                    places = guesses?.places.orEmpty() + missed.map { PlaceGuess(it, emptyList()) },
                    hasOtherNames = guesses?.hasOtherNames ?: needsWebCheck(
                        draft.copy(body = missed.fold(draft.body) { body, street -> body.replace(street, "") }),
                        profile,
                        memories
                    )
                ),
                lastWords = spokenByUser.trim().substringAfterLast('\n'),
                language = draft.language
            )
        }
    }

    /** `null` : pas de vraie recherche (clé gratuite, réseau, délai). */
    private suspend fun reviewWithSearch(
        draft: DraftMessage,
        spokenByUser: String,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): List<ReviewedFact>? {
        val answer = requestGenerateContent(
            systemInstruction = "Tu es un relecteur rigoureux. Tu réponds uniquement par un objet JSON valide.",
            userParts = textParts(PromptBuilder.buildProofreadPrompt(draft, spokenByUser, profile, memories)),
            isSearchRequired = true
        ).getOrNull() ?: return null
        return DraftProofreading.parseFacts(extractCandidateText(answer), hasSearchEvidence(answer))
    }

    private fun textParts(text: String): JsonArray = buildJsonArray {
        add(buildJsonObject { put("text", text) })
    }

    /** Le répertoire des rues se charge pendant que Gemini écrit : la correction ne coûte pas d'attente. */
    private suspend fun writeWithRealStreets(systemInstruction: String, parts: JsonArray): Result<String> = coroutineScope {
        val places = async(Dispatchers.Default) { PlacesByEar.shared }
        executeGenerateContent(systemInstruction, parts).map { text ->
            withContext(Dispatchers.Default) { PlaceNameCheck.withOfficialStreets(text, places.await()) }
        }
    }

    private suspend fun executeGenerateContent(
        systemInstruction: String,
        userParts: JsonArray,
        useGoogleSearch: Boolean = true,
        expectJson: Boolean = false
    ): Result<String> {
        return requestGenerateContent(systemInstruction, userParts, useGoogleSearch, expectJson)
            .mapCatching { body ->
                val extracted = extractCandidateText(body)
                check(extracted.isNotBlank()) { "Je n'ai rien entendu de compréhensible, réessaie." }
                if (expectJson) extracted else cleanExpressOutput(extracted)
            }
    }

    /**
     * Renvoie la réponse brute de Google, avec les preuves de recherche. Recherche refusée, modèle saturé
     * ou trop lent : on se passe de la recherche, puis on change de modèle, plutôt que d'afficher une erreur.
     */
    private suspend fun requestGenerateContent(
        systemInstruction: String,
        userParts: JsonArray,
        useGoogleSearch: Boolean = true,
        expectJson: Boolean = false,
        isSearchRequired: Boolean = false,
        backupAfterMs: Long = BACKUP_AFTER_MS
    ): Result<String> {
        val apiKey = keyStore.getApiKey().trim()
        if (apiKey.isBlank()) return Result.failure(IllegalStateException("Clé API Gemini manquante."))
        if (isSearchRequired && SearchAllowance.isRefused) return Result.failure(IllegalStateException(SEARCH_REFUSED))

        suspend fun send(model: String, withSearch: Boolean, withTuning: Boolean = true): WebReply {
            val payload = buildPayload(model, systemInstruction, userParts, withSearch, expectJson, withTuning)
            return httpClient.postToGemini(GeminiEndpoints.generateContent(model), apiKey, payload)
        }

        suspend fun askMainModel(): WebReply {
            var withSearch = useGoogleSearch && !SearchAllowance.isRefused
            var reply = send(mainModel(), withSearch)
            if (reply.code == 429 && withSearch) {
                if (isSearchRequired) {
                    SearchAllowance.markRefused()
                    return reply
                }
                withSearch = false
                reply = send(mainModel(), withSearch = false)
                // Sans recherche la même demande passe : c'est bien la recherche que cette clé n'a pas.
                if (reply.isSuccess) SearchAllowance.markRefused()
            }
            val isKeyRefused = isKeyRefusal(reply.code, reply.body)
            if (reply.code == 400 && !isKeyRefused) {
                // Un modèle peut refuser un réglage facultatif : on réessaie sans, avant de changer de modèle.
                reply = send(mainModel(), withSearch, withTuning = false)
            }
            if ((reply.code == 400 || reply.code == 404) && !isKeyRefused &&
                modelSelfHealer?.healAfterModelError("${reply.code} ${reply.body}") == true
            ) {
                reply = send(mainModel(), withSearch, withTuning = false)
            }
            return reply
        }

        return try {
            val reply = if (isSearchRequired) {
                askMainModel()
            } else {
                firstGoodReply(
                    backupAfterMs = backupAfterMs,
                    main = ::askMainModel,
                    backup = { send(GeminiModelConfig.BACKUP_FAST_MODEL, withSearch = false, withTuning = false) }
                )
            }
            when {
                reply.isSuccess -> Result.success(reply.body)
                reply.code == 0 -> Result.failure(IOException("Pas de connexion internet pour le moment."))
                isKeyRefusal(reply.code, reply.body) ->
                    Result.failure(IllegalStateException("Clé API Gemini refusée (${reply.code})."))
                reply.code == 429 -> Result.failure(IllegalStateException("Quota Gemini atteint (429)."))
                else -> Result.failure(IllegalStateException("Erreur Gemini (${reply.code})."))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            Result.failure(IllegalStateException("Impossible de préparer le texte pour le moment."))
        }
    }

    private fun mainModel(): String = keyStore.getModelConfig().fastModel.trim().removePrefix("models/")
        .ifBlank { GeminiModelConfig.DEFAULT_FAST_MODEL }

    private fun buildPayload(
        model: String,
        systemInstruction: String,
        userParts: JsonArray,
        withSearch: Boolean,
        expectJson: Boolean,
        withTuning: Boolean
    ): JsonObject = buildJsonObject {
        put("systemInstruction", buildJsonObject { put("parts", textParts(systemInstruction)) })
        put("contents", buildJsonArray {
            add(buildJsonObject {
                put("role", "user")
                put("parts", userParts)
            })
        })
        if (withSearch) {
            put("tools", buildJsonArray { add(buildJsonObject { put("googleSearch", buildJsonObject {}) }) })
        }
        put("generationConfig", buildJsonObject {
            if (withTuning && !GeminiModelConfig.isRetired(model)) {
                // « low » : le niveau de réflexion le plus rapide admis par les modèles actuels.
                put("thinkingConfig", buildJsonObject { put("thinkingLevel", "low") })
            }
            if (expectJson) put("responseMimeType", "application/json")
        })
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        private const val SEARCH_REFUSED = "Cette clé n'a pas droit à la recherche Google."

        /** La relecture ne doit jamais faire attendre plus longtemps que ce qu'un humain accepte. */
        private const val PROOFREAD_TIMEOUT_MS = 9_000L
        private const val BACKUP_AFTER_MS = 6_000L
        private const val PLACES_BACKUP_AFTER_MS = 1_500L
        private const val PLACES_TIMEOUT_MS = 6_000L

        internal fun isKeyRefusal(code: Int, body: String): Boolean =
            code == 401 || code == 403 || (code == 400 && body.contains("API key", ignoreCase = true))

        /** Vrai si Google atteste une recherche réelle, indépendamment de ce que le modèle affirme. */
        internal fun hasSearchEvidence(rawJson: String): Boolean {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return false
            val candidate = (root["candidates"] as? JsonArray)?.firstOrNull() as? JsonObject ?: return false
            val grounding = candidate["groundingMetadata"] as? JsonObject ?: return false
            return listOf("groundingChunks", "webSearchQueries")
                .any { (grounding[it] as? JsonArray)?.isNotEmpty() == true }
        }

        internal fun parseRewrittenDraft(
            rawText: String,
            original: DraftMessage,
            action: QuickRewriteAction
        ): DraftMessage {
            val cleaned = rawText.trim()
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            val obj = runCatching { json.parseToJsonElement(cleaned).jsonObject }.getOrNull()
                ?: throw IOException("Réponse de reformulation invalide.")
            val newBody = (obj["body"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: throw IOException("Message reformulé vide.")
            val newSubjectRaw = (obj["subject"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
            val newSubject = when {
                !newSubjectRaw.isNullOrBlank() -> newSubjectRaw
                !original.subject.isNullOrBlank() -> original.subject
                else -> null
            }
            val langRaw = (obj["language"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val newLanguage = when (action) {
                QuickRewriteAction.TO_PORTUGUESE -> DraftLanguage.PORTUGUESE
                QuickRewriteAction.TO_FRENCH -> DraftLanguage.FRENCH
                else -> if (!langRaw.isNullOrBlank()) DraftLanguage.fromCode(langRaw) else original.language
            }
            val newId = if (original.id.startsWith("demo-")) {
                "demo-${UUID.randomUUID()}"
            } else {
                UUID.randomUUID().toString()
            }
            return original.copy(
                id = newId,
                subject = newSubject,
                body = newBody,
                language = newLanguage,
                createdAtMs = System.currentTimeMillis(),
                checks = original.checks.filter { it.label in newBody || it.label in newSubject.orEmpty() }
            )
        }

        fun extractCandidateText(rawJson: String): String {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return ""
            val candidates = root["candidates"] as? JsonArray ?: return ""
            val firstCandidate = candidates.firstOrNull() as? JsonObject ?: return ""
            val content = firstCandidate["content"] as? JsonObject ?: return ""
            val parts = content["parts"] as? JsonArray ?: return ""

            return parts.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val isThought = (obj["thought"] as? JsonPrimitive)?.booleanOrNull == true
                if (isThought) return@mapNotNull null
                (obj["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            }.joinToString("").trim()
        }

        fun cleanExpressOutput(raw: String): String {
            var cleaned = raw.trim()
            if (cleaned.length >= 2 &&
                ((cleaned.startsWith("\"") && cleaned.endsWith("\"")) ||
                    (cleaned.startsWith("«") && cleaned.endsWith("»")))
            ) {
                cleaned = cleaned.substring(1, cleaned.length - 1).trim()
            }
            return cleaned
        }

        private fun defaultOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(35, TimeUnit.SECONDS)
                .writeTimeout(35, TimeUnit.SECONDS)
                .build()
        }
    }
}
