package ch.monassistant.core.contracts

import ch.monassistant.core.model.ApiKeyValidationResult
import ch.monassistant.core.model.ContactMatch
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.GeminiModelConfig
import ch.monassistant.core.model.InsertionResult
import ch.monassistant.core.model.KaraokeState
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.NotificationSnippet
import ch.monassistant.core.model.PinnedInsertionTarget
import ch.monassistant.core.model.QuickRewriteAction
import ch.monassistant.core.model.ScreenContextSnapshot
import ch.monassistant.core.model.UpdateCheckResult
import ch.monassistant.core.model.UserProfile
import ch.monassistant.core.model.VoiceSessionState
import ch.monassistant.core.model.VoiceUiEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

interface SecureKeyStore {
    fun getApiKey(): String
    fun saveApiKey(apiKey: String)
    fun clearApiKey()
    fun hasApiKey(): Boolean
    fun getModelConfig(): GeminiModelConfig
    fun saveModelConfig(config: GeminiModelConfig)
}

interface MemoryRepository {
    val profileFlow: Flow<UserProfile>
    val memoriesFlow: Flow<List<MemoryEntry>>
    val recentDraftsFlow: Flow<List<DraftMessage>>

    suspend fun getProfile(): UserProfile
    suspend fun saveProfile(profile: UserProfile)
    suspend fun getMemories(): List<MemoryEntry>
    suspend fun upsertMemory(entry: MemoryEntry)
    suspend fun deleteMemory(id: String)
    suspend fun saveRecentDraft(draft: DraftMessage)
    suspend fun getRecentDrafts(): List<DraftMessage>
    suspend fun clearRecentDrafts()
}

interface ContactsLookup {
    suspend fun searchContacts(query: String, limit: Int = 5): List<ContactMatch>
}

interface NotificationBuffer {
    fun recentNotifications(limit: Int = 8): List<NotificationSnippet>
    fun record(snippet: NotificationSnippet)
    fun clear()
}

interface ScreenContextProvider {
    val latestSnapshotFlow: StateFlow<ScreenContextSnapshot>
    val keyboardVisibleFlow: StateFlow<Boolean>
    val sensitiveScreenFlow: StateFlow<Boolean>

    fun currentSnapshot(): ScreenContextSnapshot
    fun refreshCurrentSnapshot(): ScreenContextSnapshot = currentSnapshot()
    fun pinCurrentTarget(preferFocusedFieldOnly: Boolean = false): PinnedInsertionTarget? = null
    suspend fun requestInsertText(
        subject: String?,
        body: String,
        pinnedTarget: PinnedInsertionTarget? = null,
        preferFocusedFieldOnly: Boolean = false
    ): InsertionResult

    fun scheduleInsertAfterBackground(
        subject: String?,
        body: String,
        pinnedTarget: PinnedInsertionTarget? = null,
        onResult: (InsertionResult) -> Unit = {}
    ) {
        onResult(InsertionResult.FAILED)
    }

    suspend fun requestUndoLastInsert(): Boolean
}

interface ExpressAssistantClient {
    suspend fun transformAudio(
        pcm16kBytes: ByteArray,
        context: ScreenContextSnapshot,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): Result<String>

    suspend fun transformText(
        spokenText: String,
        context: ScreenContextSnapshot,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): Result<String>

    suspend fun rewriteDraft(
        draft: DraftMessage,
        action: QuickRewriteAction,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): Result<DraftMessage> = Result.failure(UnsupportedOperationException("Réécriture rapide indisponible"))
}

/** Seconde lecture d'un brouillon : noms, adresses et dates vérifiés avant d'être lus à voix haute. */
interface DraftProofreader {
    fun needsWebCheck(draft: DraftMessage, profile: UserProfile, memories: List<MemoryEntry>): Boolean

    suspend fun proofread(
        draft: DraftMessage,
        spokenByUser: String,
        profile: UserProfile,
        memories: List<MemoryEntry>
    ): DraftMessage
}

interface LiveAssistantSession {
    val stateFlow: StateFlow<VoiceSessionState>
    val eventsFlow: SharedFlow<VoiceUiEvent>
    val isMutedFlow: StateFlow<Boolean>
    val audioLevelFlow: StateFlow<Float>

    fun start(
        context: ScreenContextSnapshot,
        profile: UserProfile,
        memories: List<MemoryEntry>,
        startMuted: Boolean = false
    )

    fun sendTextTurn(text: String)

    /** Consigne de l'application (jamais montrée comme une phrase de l'utilisateur). */
    fun sendInstruction(text: String) = Unit
    fun setMuted(muted: Boolean)
    fun setPaused(paused: Boolean)
    fun stop()
}

interface GeminiKeyValidator {
    suspend fun validateAndDetectModels(apiKey: String): ApiKeyValidationResult
}

interface KaraokeReader {
    val stateFlow: StateFlow<KaraokeState>
    fun speak(text: String, language: DraftLanguage, rate: Float = 0.94f)
    fun speakFrom(fullText: String, startCharIndex: Int, language: DraftLanguage, rate: Float = 0.94f) {
        speak(fullText, language, rate)
    }
    fun stop()
    fun shutdown()
}

interface ModelSelfHealer {
    suspend fun refreshIfStale(): Boolean
    suspend fun healAfterModelError(errorReason: String): Boolean
    suspend fun checkAppUpdate(currentVersionName: String): UpdateCheckResult
}

interface AutoLearner {
    fun learnInBackground(
        validatedDraft: DraftMessage,
        context: ScreenContextSnapshot,
        profile: UserProfile,
        editHints: List<String> = emptyList()
    )
}
