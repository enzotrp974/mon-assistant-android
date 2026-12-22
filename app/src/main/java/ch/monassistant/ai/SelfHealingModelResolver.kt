package ch.monassistant.ai

import ch.monassistant.core.contracts.GeminiKeyValidator
import ch.monassistant.core.contracts.ModelSelfHealer
import ch.monassistant.core.contracts.SecureKeyStore
import ch.monassistant.core.model.GeminiModelConfig
import ch.monassistant.core.model.UpdateCheckResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

/**
 * Zero-maintenance model self-healer:
 * 1) Silently refreshes active Gemini Live & Fast models once every 7 days when online.
 * 2) Immediately auto-discovers replacement models if Google deprecates a preview model (404/400/1007/1008).
 * 3) On-demand GitHub Releases checker in Enzo's hidden settings (never runs in background).
 */
class SelfHealingModelResolver(
    private val keyStore: SecureKeyStore,
    private val validator: GeminiKeyValidator,
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) : ModelSelfHealer {

    private val healMutex = Mutex()

    @Volatile
    private var lastSuccessfulHealMs: Long = 0L

    @Volatile
    private var lastFailedHealMs: Long = 0L

    override suspend fun refreshIfStale(): Boolean {
        val apiKey = keyStore.getApiKey().trim()
        if (apiKey.isBlank()) return false

        val current = keyStore.getModelConfig()
        val ageMs = clockMs() - current.lastModelRefreshMs
        val usesRetiredModel = GeminiModelConfig.isRetired(current.liveModel) ||
            GeminiModelConfig.isRetired(current.fastModel)
        if (!usesRetiredModel && current.lastModelRefreshMs > 0L && ageMs in 0 until MODEL_REFRESH_INTERVAL_MS) {
            return false
        }

        return healMutex.withLock {
            val recheck = keyStore.getModelConfig()
            val recheckAge = clockMs() - recheck.lastModelRefreshMs
            if (recheck.lastModelRefreshMs != current.lastModelRefreshMs &&
                recheckAge in 0 until MODEL_REFRESH_INTERVAL_MS
            ) {
                return@withLock false
            }
            discoverAndSaveModels(apiKey)
        }
    }

    override suspend fun healAfterModelError(errorReason: String): Boolean {
        if (!isRecoverableModelError(errorReason)) return false
        val apiKey = keyStore.getApiKey().trim()
        if (apiKey.isBlank()) return false

        return healMutex.withLock {
            val now = clockMs()
            // If another concurrent request just healed the models in the last 30s,
            // tell this caller to retry immediately with the newly saved models.
            if (lastSuccessfulHealMs > 0L && (now - lastSuccessfulHealMs) in 0 until RECENT_HEAL_SHARE_WINDOW_MS) {
                return@withLock true
            }
            // Short backoff after a transient discovery failure so a brief network drop
            // never locks out self-healing for 5 minutes.
            if (lastFailedHealMs > 0L && (now - lastFailedHealMs) in 0 until FAILED_HEAL_BACKOFF_MS) {
                return@withLock false
            }
            // After a full successful heal, avoid hammering /models repeatedly on unrelated 400s.
            if (lastSuccessfulHealMs > 0L && (now - lastSuccessfulHealMs) in RECENT_HEAL_SHARE_WINDOW_MS until ERROR_HEAL_COOLDOWN_MS) {
                return@withLock false
            }

            val changed = discoverAndSaveModels(apiKey)
            if (changed) {
                lastSuccessfulHealMs = clockMs()
                lastFailedHealMs = 0L
            } else {
                lastFailedHealMs = clockMs()
            }
            changed
        }
    }

    override suspend fun checkAppUpdate(currentVersionName: String): UpdateCheckResult {
        return withContext(Dispatchers.IO) {
            val request = Request.Builder()
                .url(GITHUB_LATEST_RELEASE_URL)
                .get()
                .header("Accept", "application/vnd.github+json")
                .build()

            try {
                httpClient.newCall(request).execute().use { response ->
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext UpdateCheckResult(
                            hasUpdate = false,
                            message = "Impossible de vérifier les mises à jour (code ${response.code})."
                        )
                    }
                    parseLatestRelease(raw, currentVersionName)
                }
            } catch (_: IOException) {
                UpdateCheckResult(
                    hasUpdate = false,
                    message = "Pas de connexion internet pour vérifier les mises à jour."
                )
            } catch (_: Throwable) {
                UpdateCheckResult(
                    hasUpdate = false,
                    message = "Vérification impossible pour le moment."
                )
            }
        }
    }

    private suspend fun discoverAndSaveModels(apiKey: String): Boolean {
        val result = runCatching { validator.validateAndDetectModels(apiKey) }.getOrNull()
            ?: return false
        if (!result.isValid) return false

        val current = keyStore.getModelConfig()
        val updated = current.copy(
            liveModel = result.detectedLiveModel.ifBlank { current.liveModel },
            fastModel = result.detectedFastModel.ifBlank { current.fastModel },
            lastModelRefreshMs = clockMs()
        )
        keyStore.saveModelConfig(updated)
        return updated.liveModel != current.liveModel || updated.fastModel != current.fastModel
    }

    companion object {
        const val MODEL_REFRESH_INTERVAL_MS = 7L * 24L * 60L * 60L * 1000L
        const val ERROR_HEAL_COOLDOWN_MS = 5L * 60L * 1000L
        const val RECENT_HEAL_SHARE_WINDOW_MS = 30_000L
        const val FAILED_HEAL_BACKOFF_MS = 15_000L
        private const val GITHUB_LATEST_RELEASE_URL =
            "https://api.github.com/repos/enzotrp974/mon-assistant-android/releases/latest"

        private val json = Json { ignoreUnknownKeys = true }

        fun isRecoverableModelError(reason: String): Boolean {
            val lower = reason.lowercase()
            return lower.contains("404") ||
                lower.contains("not found") ||
                lower.contains("not supported") ||
                lower.contains("deprecated") ||
                lower.contains("1007") ||
                lower.contains("1008") ||
                lower.contains("invalid model") ||
                lower.contains("models/")
        }

        fun parseLatestRelease(rawJson: String, currentVersionName: String): UpdateCheckResult {
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                ?: return UpdateCheckResult(hasUpdate = false, message = "Réponse GitHub illisible.")

            val tagName = (root["tag_name"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            val htmlUrl = (root["html_url"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            val apkUrl = (root["assets"] as? JsonArray)
                ?.mapNotNull { it as? JsonObject }
                ?.firstOrNull { asset ->
                    val name = (asset["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                    name.endsWith(".apk", ignoreCase = true)
                }
                ?.let { (it["browser_download_url"] as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
                ?: htmlUrl

            val cleanRemote = tagName.trim().removePrefix("v").removePrefix("V")
            val cleanLocal = currentVersionName.trim().removePrefix("v").removePrefix("V")

            if (cleanRemote.isBlank()) {
                return UpdateCheckResult(hasUpdate = false, message = "Aucune version trouvée.")
            }

            val isNewer = compareSemver(cleanRemote, cleanLocal) > 0
            return if (isNewer) {
                UpdateCheckResult(
                    hasUpdate = true,
                    latestVersion = tagName,
                    downloadUrl = apkUrl,
                    message = "Nouvelle version $tagName disponible !"
                )
            } else {
                UpdateCheckResult(
                    hasUpdate = false,
                    latestVersion = tagName,
                    downloadUrl = apkUrl,
                    message = "Déjà à jour ($currentVersionName)."
                )
            }
        }

        internal fun compareSemver(a: String, b: String): Int {
            val partsA = a.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val partsB = b.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
            val maxLen = maxOf(partsA.size, partsB.size)
            for (i in 0 until maxLen) {
                val va = partsA.getOrElse(i) { 0 }
                val vb = partsB.getOrElse(i) { 0 }
                if (va != vb) return va.compareTo(vb)
            }
            return 0
        }

        private fun defaultOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .build()
        }
    }
}
