package ch.monassistant.ai

import ch.monassistant.core.contracts.AutoLearner
import ch.monassistant.core.contracts.MemoryRepository
import ch.monassistant.core.contracts.SecureKeyStore
import ch.monassistant.core.model.AppContextKind
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.GeminiModelConfig
import ch.monassistant.core.model.MemoryCategory
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.ScreenContextSnapshot
import ch.monassistant.core.model.UserProfile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Silent, background auto-improvement engine:
 * Learns durable preferences (recipient tone/language, verified buildings/addresses,
 * preferred signature, recurring habits) from validated messages without ever asking
 * Dad to fill out a form or adding latency to message pasting.
 */
class AutoLearningEngine(
    private val keyStore: SecureKeyStore,
    private val memoryRepository: MemoryRepository,
    private val httpClient: OkHttpClient = defaultOkHttpClient()
) : AutoLearner {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun learnInBackground(
        validatedDraft: DraftMessage,
        context: ScreenContextSnapshot,
        profile: UserProfile,
        editHints: List<String>
    ) {
        if (context.isSensitive || validatedDraft.body.isBlank()) return

        scope.launch {
            runCatching {
                // 1) Instant deterministic local learning (works even offline):
                // infer signature if profile still empty, and remember per-contact tone/language.
                applyLocalHeuristics(validatedDraft, context, profile)

                // 2) Lightweight Gemini Fast structured extraction (max 2 durable facts):
                val apiKey = keyStore.getApiKey().trim()
                if (apiKey.isNotBlank() && validatedDraft.body.length >= MIN_BODY_LEN_FOR_REMOTE_LEARN) {
                    val existing = memoryRepository.getMemories()
                    val learned = extractDurableMemoriesRemotely(
                        apiKey = apiKey,
                        draft = validatedDraft,
                        context = context,
                        existing = existing,
                        editHints = editHints
                    )
                    learned.take(MAX_FACTS_PER_MESSAGE).forEach { entry ->
                        memoryRepository.upsertMemory(entry)
                    }
                }
            }
        }
    }

    private suspend fun applyLocalHeuristics(
        draft: DraftMessage,
        context: ScreenContextSnapshot,
        profile: UserProfile
    ) {
        // Learn signature automatically on first real signed message if Dad never typed one!
        if (profile.signature.isBlank()) {
            val inferredSig = inferSignatureFromBody(draft.body)
            if (inferredSig.isNotBlank()) {
                val firstName = profile.firstName.ifBlank { inferFirstNameFromSignature(inferredSig) }
                memoryRepository.saveProfile(
                    profile.copy(
                        firstName = firstName,
                        signature = inferredSig
                    )
                )
            }
        }

        // Remember recipient tone & language for WhatsApp / Mail / SMS automatically.
        val contactLabel = inferRecipientLabel(context)
        if (contactLabel.isNotBlank()) {
            val tone = inferToneLabel(draft.body)
            val value = "${draft.language.displayName}, $tone (${context.appLabel.ifBlank { context.kind.name }})"
            memoryRepository.upsertMemory(
                MemoryEntry(
                    id = "auto-contact-${UUID.randomUUID()}",
                    category = MemoryCategory.CONTACT,
                    label = contactLabel,
                    value = value,
                    updatedAtMs = System.currentTimeMillis(),
                    usageCount = 1,
                    isAutoLearned = true
                )
            )
        }
    }

    private fun extractDurableMemoriesRemotely(
        apiKey: String,
        draft: DraftMessage,
        context: ScreenContextSnapshot,
        existing: List<MemoryEntry>,
        editHints: List<String>
    ): List<MemoryEntry> {
        val modelId = keyStore.getModelConfig().fastModel.trim().removePrefix("models/")
            .ifBlank { GeminiModelConfig.DEFAULT_FAST_MODEL }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent"

        val prompt = PromptBuilder.buildAutoLearningPrompt(
            draft = draft,
            context = context,
            existingMemories = existing,
            editHints = editHints
        )

        val payload = buildJsonObject {
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", prompt) })
                    })
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", 0.1)
                put("responseMimeType", "application/json")
            })
        }

        val request = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("x-goog-api-key", apiKey)
            .build()

        return httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return emptyList()
            val raw = response.body?.string().orEmpty()
            val text = GeminiRestExpressClient.extractCandidateText(raw)
            parseExtractedMemoriesJson(text)
        }
    }

    companion object {
        private const val MIN_BODY_LEN_FOR_REMOTE_LEARN = 28
        private const val MAX_FACTS_PER_MESSAGE = 2
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        private val closingPrefixes = listOf(
            "cordialement",
            "meilleures salutations",
            "avec mes meilleures salutations",
            "bien cordialement",
            "salutations distinguées",
            "bonne journée",
            "merci beaucoup",
            "um abraço",
            "cumprimentos"
        )

        fun inferToneLabel(body: String): String {
            val lower = body.lowercase()
            val formalMarkers = listOf("vous", "votre", "vos", "madame", "monsieur", "cordialement", "salutations")
            val informalMarkers = listOf(" tu ", " ton ", " ta ", " tes ", "salut", "coucou", "olá", "abraço", "beijinho")
            val formalScore = formalMarkers.count { lower.contains(it) }
            val informalScore = informalMarkers.count { lower.contains(it) }
            return when {
                formalScore > informalScore -> "vouvoiement professionnel"
                informalScore > formalScore -> "tutoiement amical"
                else -> "ton naturel"
            }
        }

        fun inferSignatureFromBody(body: String): String {
            val lines = body.lines().map { it.trim() }.filter { it.isNotBlank() }
            if (lines.size < 2) return ""
            val lastTwo = lines.takeLast(2)
            val prevLower = lastTwo[0].lowercase()
            if (closingPrefixes.any { prevLower.startsWith(it) } && lastTwo[1].length in 2..36) {
                return "${lastTwo[0]}\n${lastTwo[1]}"
            }
            return ""
        }

        fun inferFirstNameFromSignature(signature: String): String {
            val lastLine = signature.lines().lastOrNull()?.trim().orEmpty()
            val token = lastLine.split(' ').firstOrNull().orEmpty()
            return if (token.length in 2..20 && token.all { it.isLetter() || it == '-' }) token else ""
        }

        fun inferRecipientLabel(context: ScreenContextSnapshot): String {
            if (context.kind == AppContextKind.STANDALONE ||
                context.kind == AppContextKind.SEARCH_BAR ||
                context.isSensitive
            ) {
                return ""
            }
            val candidate = context.currentScreenText.lineSequence()
                .map { it.trim() }
                .firstOrNull { line ->
                    line.length in 3..42 &&
                        !line.contains("@") &&
                        line.none { it.isDigit() } &&
                        line.lowercase() !in setOf(
                            "retour", "back", "nouveau message", "message", "écrire un message",
                            "rechercher", "objet", "envoyer", "en ligne", "online"
                        )
                }
            return candidate.orEmpty()
        }

        fun parseExtractedMemoriesJson(rawModelText: String): List<MemoryEntry> {
            val cleaned = rawModelText.trim()
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            if (cleaned.isBlank()) return emptyList()

            val element = runCatching { json.parseToJsonElement(cleaned) }.getOrNull() ?: return emptyList()
            val arr: JsonArray = when (element) {
                is JsonArray -> element
                is JsonObject -> (element["memories"] as? JsonArray) ?: (element["items"] as? JsonArray) ?: return emptyList()
                else -> return emptyList()
            }

            val now = System.currentTimeMillis()
            return arr.mapNotNull { item ->
                val obj = item as? JsonObject ?: return@mapNotNull null
                val catRaw = (obj["category"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                val label = (obj["label"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
                val value = (obj["value"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
                if (label.length < 2 || value.length < 2 || label.length > 80 || value.length > 220) {
                    return@mapNotNull null
                }
                val category = runCatching { MemoryCategory.valueOf(catRaw.trim().uppercase()) }
                    .getOrDefault(MemoryCategory.OTHER)
                MemoryEntry(
                    id = "auto-${UUID.randomUUID()}",
                    category = category,
                    label = label,
                    value = value,
                    updatedAtMs = now,
                    usageCount = 1,
                    isAutoLearned = true
                )
            }.take(MAX_FACTS_PER_MESSAGE)
        }

        private fun defaultOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .build()
        }
    }
}
