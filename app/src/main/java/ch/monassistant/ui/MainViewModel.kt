package ch.monassistant.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ch.monassistant.BuildConfig
import ch.monassistant.ai.PromptBuilder
import ch.monassistant.audio.VoiceActivity
import ch.monassistant.core.contracts.AutoLearner
import ch.monassistant.core.contracts.ExpressAssistantClient
import ch.monassistant.core.contracts.GeminiKeyValidator
import ch.monassistant.core.contracts.KaraokeReader
import ch.monassistant.core.contracts.LiveAssistantSession
import ch.monassistant.core.contracts.MemoryRepository
import ch.monassistant.core.contracts.ModelSelfHealer
import ch.monassistant.core.contracts.ScreenContextProvider
import ch.monassistant.core.contracts.SecureKeyStore
import ch.monassistant.core.model.ApiKeyValidationResult
import ch.monassistant.core.model.AppContextKind
import ch.monassistant.core.model.DraftCheckStatus
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.GeminiModelConfig
import ch.monassistant.core.model.InsertionResult
import ch.monassistant.core.model.KaraokeState
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.PermissionSnapshot
import ch.monassistant.core.model.PinnedInsertionTarget
import ch.monassistant.core.model.QuickRewriteAction
import ch.monassistant.core.model.ScreenContextSnapshot
import ch.monassistant.core.model.UpdateCheckResult
import ch.monassistant.core.model.UserProfile
import ch.monassistant.core.model.VoiceSessionState
import ch.monassistant.core.model.VoiceUiEvent
import ch.monassistant.core.runtime.LaunchIntents
import ch.monassistant.core.runtime.MonAssistantRuntime
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AppRoute {
    LOADING,
    ENZO_SETUP,
    DAD_ONBOARDING,
    ASSISTANT_MAIN
}

enum class AssistantScreenMode {
    CONVERSATION,
    DRAFT_REVIEW
}

data class MainUiState(
    val route: AppRoute = AppRoute.LOADING,
    val profile: UserProfile = UserProfile(),
    val memories: List<MemoryEntry> = emptyList(),
    val recentDrafts: List<DraftMessage> = emptyList(),
    val permissions: PermissionSnapshot = PermissionSnapshot(),
    val apiKeyInput: String = "",
    val hasSavedApiKey: Boolean = false,
    val modelConfig: GeminiModelConfig = GeminiModelConfig(),
    val isValidatingKey: Boolean = false,
    val keyValidationResult: ApiKeyValidationResult? = null,
    val assistantMode: AssistantScreenMode = AssistantScreenMode.CONVERSATION,
    val isSoundEnabled: Boolean = true,
    val sessionState: VoiceSessionState = VoiceSessionState.IDLE,
    val audioLevel: Float = 0f,
    val lastUserTranscript: String = "",
    val lastAssistantMessage: String = "",
    val webVerificationQuery: String? = null,
    val sessionErrorMessage: String? = null,
    val fallbackNotice: String? = null,
    val isFallbackActive: Boolean = false,
    val activeContext: ScreenContextSnapshot = ScreenContextSnapshot(),
    val pinnedTarget: PinnedInsertionTarget? = null,
    val isContextDismissed: Boolean = false,
    val currentDraft: DraftMessage? = null,
    val previousDraftBeforeRewrite: DraftMessage? = null,
    val rewritingAction: QuickRewriteAction? = null,
    val karaokeState: KaraokeState = KaraokeState(),
    val insertionFeedback: String? = null,
    val isFeedbackWarning: Boolean = false,
    val showHiddenSettings: Boolean = false,
    val showRecentDrafts: Boolean = false,
    val shouldFinishToTargetApp: Boolean = false,
    val isDemoPreviewMode: Boolean = false,
    val demoOnboardingCompleted: Boolean = false,
    val isCheckingUpdate: Boolean = false,
    val updateCheckResult: UpdateCheckResult? = null,
    val reviewPhase: ReviewPhase = ReviewPhase.OFF,
    val isProofreading: Boolean = false,
    /** Il a dit « c'est bon » : l'écran doit coller (ou copier) le message, une seule fois. */
    val shouldUseAcceptedDraft: Boolean = false
) {
    /** Un champ attend le texte dans une autre application. */
    val canInsert: Boolean
        get() = !isContextDismissed && activeContext.hasTargetField

    /** L'écran d'où il vient montre un message auquel répondre. */
    val hasReceivedMessage: Boolean
        get() = canInsert &&
            activeContext.kind in setOf(AppContextKind.EMAIL_REPLY, AppContextKind.WHATSAPP, AppContextKind.SMS) &&
            (activeContext.preKeyboardText.isNotBlank() || activeContext.currentScreenText.isNotBlank())
}

class MainViewModel(
    private val keyStore: SecureKeyStore?,
    private val memoryRepository: MemoryRepository?,
    private val keyValidator: GeminiKeyValidator?,
    private val karaokeReader: KaraokeReader?,
    private val liveSessionFactory: (() -> LiveAssistantSession)?,
    private val screenProviderResolver: () -> ScreenContextProvider,
    private val expressClient: ExpressAssistantClient? = null,
    private val modelSelfHealer: ModelSelfHealer? = null,
    private val autoLearner: AutoLearner? = null
) : ViewModel() {

    constructor() : this(
        keyStore = MonAssistantRuntime.keyStore,
        memoryRepository = MonAssistantRuntime.memoryRepository,
        keyValidator = MonAssistantRuntime.keyValidator,
        karaokeReader = MonAssistantRuntime.karaokeReader,
        liveSessionFactory = MonAssistantRuntime.liveSessionFactory,
        screenProviderResolver = { MonAssistantRuntime.screenProvider() },
        expressClient = MonAssistantRuntime.expressClient,
        modelSelfHealer = MonAssistantRuntime.modelSelfHealer,
        autoLearner = MonAssistantRuntime.autoLearner
    )

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private var activeLiveSession: LiveAssistantSession? = null
    private var sessionCollectionJob: Job? = null
    private var rewriteJob: Job? = null
    private var reviewTimerJob: Job? = null
    private var draftOriginContext: ScreenContextSnapshot? = null
    private var pendingAutoStart: Boolean = false
    private var resumeMicAfterFallbackTts: Boolean = false

    /** Ses derniers mots, gardés même effacés de l'écran : ils disent dans quelle langue lui parler. */
    private var lastSpokenWords = ""
    private var wasKaraokeSpeaking: Boolean = false
    private val sessionEditHints = mutableListOf<String>()

    init {
        val savedKey = keyStore?.getApiKey().orEmpty()
        val savedConfig = keyStore?.getModelConfig() ?: GeminiModelConfig()
        _uiState.update {
            it.copy(
                apiKeyInput = savedKey,
                hasSavedApiKey = keyStore?.hasApiKey() == true || savedKey.isNotBlank(),
                modelConfig = savedConfig
            )
        }

        observePersistence()
        observeKaraoke()
    }

    private fun observePersistence() {
        val repo = memoryRepository
        if (repo == null) {
            _uiState.update { state ->
                state.copy(route = resolveRoute(state.profile))
            }
            return
        }

        viewModelScope.launch {
            val initialProfile = runCatching { repo.getProfile() }.getOrDefault(UserProfile())
            applyProfile(initialProfile)
            repo.profileFlow.collect { profile ->
                applyProfile(profile)
            }
        }

        viewModelScope.launch {
            repo.memoriesFlow.collect { entries ->
                _uiState.update { it.copy(memories = entries) }
            }
        }

        viewModelScope.launch {
            repo.recentDraftsFlow.collect { drafts ->
                _uiState.update { it.copy(recentDrafts = drafts.take(10)) }
            }
        }
    }

    private fun observeKaraoke() {
        val reader = karaokeReader ?: return
        viewModelScope.launch {
            reader.stateFlow.collect { karaoke ->
                val justFinished = wasKaraokeSpeaking && !karaoke.isSpeaking
                wasKaraokeSpeaking = karaoke.isSpeaking
                _uiState.update { it.copy(karaokeState = karaoke) }
                if (justFinished) onReviewSpeechFinished()
                if (justFinished && resumeMicAfterFallbackTts) {
                    resumeMicAfterFallbackTts = false
                    activeLiveSession?.setPaused(false)
                }
            }
        }
    }

    private fun applyProfile(profile: UserProfile) {
        val currentState = _uiState.value
        val newRoute = resolveRoute(
            profile = profile,
            demoPreviewMode = currentState.isDemoPreviewMode,
            demoOnboardingCompleted = currentState.demoOnboardingCompleted
        )
        _uiState.update { current ->
            current.copy(
                profile = profile,
                route = newRoute
            )
        }
        if (pendingAutoStart && newRoute == AppRoute.ASSISTANT_MAIN) {
            pendingAutoStart = false
            startVoiceSession()
        }
    }

    private fun resolveRoute(
        profile: UserProfile,
        demoPreviewMode: Boolean = false,
        demoOnboardingCompleted: Boolean = false
    ): AppRoute {
        return when {
            !profile.enzoSetupCompleted && !demoPreviewMode -> AppRoute.ENZO_SETUP
            !profile.dadOnboardingCompleted && !(demoPreviewMode && demoOnboardingCompleted) -> AppRoute.DAD_ONBOARDING
            else -> AppRoute.ASSISTANT_MAIN
        }
    }

    fun onLaunchIntent(
        mode: String?,
        autoStart: Boolean,
        explicitSnapshot: ScreenContextSnapshot? = null,
        pinnedTarget: PinnedInsertionTarget? = null
    ) {
        val snapshot = when (mode) {
            LaunchIntents.MODE_LIVE_CONTEXT -> {
                explicitSnapshot ?: pickBestContextSnapshot()
            }
            LaunchIntents.MODE_STANDALONE -> {
                explicitSnapshot ?: ScreenContextSnapshot(kind = AppContextKind.STANDALONE)
            }
            else -> {
                explicitSnapshot ?: ScreenContextSnapshot(kind = AppContextKind.STANDALONE)
            }
        }

        val target = if (mode == LaunchIntents.MODE_LIVE_CONTEXT) pinnedTarget else null
        if (mode == LaunchIntents.MODE_LIVE_CONTEXT && !isSameConversation(_uiState.value.pinnedTarget, target)) {
            // Le mail d'avant ne doit pas pouvoir se coller dans cette conversation ; il reste dans l'historique.
            startNewMessage()
        }

        _uiState.update {
            it.copy(
                activeContext = snapshot,
                pinnedTarget = target,
                isContextDismissed = false,
                insertionFeedback = null,
                shouldFinishToTargetApp = false
            )
        }

        if (autoStart) {
            if (_uiState.value.route == AppRoute.ASSISTANT_MAIN) {
                pendingAutoStart = false
                startVoiceSession()
            } else {
                pendingAutoStart = true
            }
        }
    }

    private fun isSameConversation(previous: PinnedInsertionTarget?, next: PinnedInsertionTarget?): Boolean =
        previous != null && next != null && next.windowFingerprint.isNotBlank() &&
            previous.packageName == next.packageName &&
            previous.fieldViewId == next.fieldViewId &&
            previous.windowFingerprint == next.windowFingerprint

    private fun pickBestContextSnapshot(): ScreenContextSnapshot {
        val providerSnap = screenProviderResolver().currentSnapshot()
        val runtimeSnap = MonAssistantRuntime.latestContextSnapshot.value
        return when {
            providerSnap.capturedAtMs >= runtimeSnap.capturedAtMs && providerSnap.hasTargetField -> providerSnap
            runtimeSnap.hasTargetField -> runtimeSnap
            else -> providerSnap
        }
    }

    fun refreshPermissions(snapshot: PermissionSnapshot) {
        _uiState.update { it.copy(permissions = snapshot) }
    }

    // --- Enzo Setup & Key Management ---

    fun updateApiKeyInput(value: String) {
        _uiState.update {
            it.copy(
                apiKeyInput = value,
                keyValidationResult = null
            )
        }
    }

    fun validateAndSaveApiKey() {
        val key = _uiState.value.apiKeyInput.trim()
        if (key.isEmpty()) {
            _uiState.update {
                it.copy(
                    keyValidationResult = ApiKeyValidationResult(
                        isValid = false,
                        message = "Colle ou scanne d'abord la clé API Gemini."
                    )
                )
            }
            return
        }

        val validator = keyValidator
        if (validator == null) {
            keyStore?.saveApiKey(key)
            _uiState.update {
                it.copy(
                    hasSavedApiKey = true,
                    keyValidationResult = ApiKeyValidationResult(
                        isValid = true,
                        detectedLiveModel = it.modelConfig.liveModel,
                        detectedFastModel = it.modelConfig.fastModel,
                        message = "Clé enregistrée localement."
                    )
                )
            }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isValidatingKey = true, keyValidationResult = null) }
            val result = runCatching { validator.validateAndDetectModels(key) }
                .getOrElse { error ->
                    ApiKeyValidationResult(
                        isValid = false,
                        message = error.message ?: "Impossible de vérifier la clé."
                    )
                }

            if (result.isValid) {
                keyStore?.saveApiKey(key)
                val updatedConfig = _uiState.value.modelConfig.copy(
                    liveModel = result.detectedLiveModel,
                    fastModel = result.detectedFastModel
                )
                keyStore?.saveModelConfig(updatedConfig)
                _uiState.update {
                    it.copy(
                        isValidatingKey = false,
                        hasSavedApiKey = true,
                        modelConfig = updatedConfig,
                        keyValidationResult = result
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isValidatingKey = false,
                        keyValidationResult = result
                    )
                }
            }
        }
    }

    fun completeEnzoSetup() {
        val updated = _uiState.value.profile.copy(enzoSetupCompleted = true)
        _uiState.update { it.copy(isDemoPreviewMode = false, demoOnboardingCompleted = false) }
        saveProfileInternal(updated)
    }

    /** Permet à Enzo de prévisualiser les écrans sans marquer l'installation ou l'accueil comme terminés. */
    fun enterDemoPreviewMode() {
        _uiState.update { current ->
            current.copy(
                isDemoPreviewMode = true,
                demoOnboardingCompleted = false,
                route = resolveRoute(
                    profile = current.profile,
                    demoPreviewMode = true,
                    demoOnboardingCompleted = false
                )
            )
        }
    }

    // --- Dad Onboarding ---

    fun speakOnboardingWelcome(welcomeText: String) {
        if (!_uiState.value.isSoundEnabled) return
        karaokeReader?.speak(
            text = welcomeText,
            language = DraftLanguage.FRENCH,
            rate = _uiState.value.profile.preferredSpeechRate
        )
    }

    fun toggleOnboardingWelcome(welcomeText: String) {
        if (_uiState.value.karaokeState.isSpeaking) {
            karaokeReader?.stop()
        } else {
            karaokeReader?.speak(
                text = welcomeText,
                language = DraftLanguage.FRENCH,
                rate = _uiState.value.profile.preferredSpeechRate
            )
        }
    }

    fun completeDadOnboarding(firstName: String, signature: String) {
        karaokeReader?.stop()
        if (_uiState.value.isDemoPreviewMode && !_uiState.value.profile.enzoSetupCompleted) {
            // En mode démo, avancer uniquement en mémoire pour préserver l'effet surprise de Papa.
            _uiState.update { current ->
                current.copy(
                    demoOnboardingCompleted = true,
                    route = resolveRoute(
                        profile = current.profile,
                        demoPreviewMode = true,
                        demoOnboardingCompleted = true
                    )
                )
            }
            return
        }
        val cleanFirstName = firstName.trim()
        val cleanSignature = signature.trim()
        val updated = _uiState.value.profile.copy(
            firstName = cleanFirstName.ifBlank { _uiState.value.profile.firstName },
            signature = cleanSignature.ifBlank { _uiState.value.profile.signature },
            dadOnboardingCompleted = true
        )
        saveProfileInternal(updated)

        val state = _uiState.value
        val canTalk = state.hasSavedApiKey && state.permissions.hasMic && state.isSoundEnabled
        if (canTalk && liveSessionFactory != null) {
            startVoiceSession()
            activeLiveSession?.sendInstruction(PromptBuilder.buildFirstMeetingInstruction(updated))
        }
    }

    /** « Lis-moi son message » : il lit mal ce qu'on lui écrit, pas seulement ce qu'il écrit. */
    fun readReceivedMessage() {
        if (!_uiState.value.hasReceivedMessage) return
        val isTalking = activeLiveSession != null &&
            _uiState.value.sessionState !in setOf(VoiceSessionState.IDLE, VoiceSessionState.ERROR)
        if (!isTalking) startVoiceSession()
        if (_uiState.value.sessionState == VoiceSessionState.PAUSED) activeLiveSession?.setPaused(false)
        activeLiveSession?.sendInstruction(PromptBuilder.READ_RECEIVED_MESSAGE_INSTRUCTION)
    }

    fun resetDadOnboarding() {
        karaokeReader?.stop()
        stopVoiceSession()
        val updated = _uiState.value.profile.copy(dadOnboardingCompleted = false)
        _uiState.update { it.copy(showHiddenSettings = false, demoOnboardingCompleted = false) }
        saveProfileInternal(updated)
    }

    fun reopenEnzoSetup() {
        karaokeReader?.stop()
        stopVoiceSession()
        val updated = _uiState.value.profile.copy(enzoSetupCompleted = false)
        _uiState.update {
            it.copy(
                showHiddenSettings = false,
                isDemoPreviewMode = false,
                demoOnboardingCompleted = false
            )
        }
        saveProfileInternal(updated)
    }

    // --- Sound & Live Voice Conversation ---

    fun toggleSound() {
        setSoundEnabled(!_uiState.value.isSoundEnabled)
    }

    fun setSoundEnabled(enabled: Boolean) {
        _uiState.update { it.copy(isSoundEnabled = enabled) }
        activeLiveSession?.setMuted(!enabled)
        if (!enabled) {
            // Sans le son, il ne peut plus entendre la question : la relecture redevient manuelle.
            val phase = _uiState.value.reviewPhase
            if (phase == ReviewPhase.READING || phase == ReviewPhase.ASKING) stopVoiceSession()
            karaokeReader?.stop()
        }
    }

    fun startVoiceSession() = openVoiceSession(reviewedDraft = null)

    /** Avec [reviewedDraft], le message reste affiché pendant qu'il dit ce qu'il veut changer. */
    private fun openVoiceSession(reviewedDraft: DraftMessage?) {
        val currentState = _uiState.value
        val hasKey = keyStore?.hasApiKey() == true || currentState.hasSavedApiKey
        if (!hasKey) {
            showCannotTalk(
                "Il me manque ma clé pour me connecter. Enzo peut l'ajouter : appui long sur « Mon Assistant ».",
                keepDraftVisible = reviewedDraft != null
            )
            return
        }

        val factory = liveSessionFactory
        if (factory == null) {
            showCannotTalk("Le moteur vocal n'est pas encore prêt.", keepDraftVisible = reviewedDraft != null)
            return
        }

        karaokeReader?.stop()
        resumeMicAfterFallbackTts = false
        stopActiveSessionOnly()
        if (reviewedDraft == null) lastSpokenWords = ""

        val baseContext = if (currentState.isContextDismissed) {
            ScreenContextSnapshot(kind = AppContextKind.STANDALONE)
        } else {
            currentState.activeContext
        }
        val sessionContext = if (reviewedDraft != null) {
            baseContext.copy(
                existingDraft = reviewedDraft.body,
                existingSubject = reviewedDraft.subject.orEmpty(),
                isReviewingDraft = true,
                pendingDoubts = reviewedDraft.doubts
            )
        } else {
            baseContext
        }

        val session = factory.invoke()
        activeLiveSession = session

        _uiState.update {
            it.copy(
                assistantMode = if (reviewedDraft != null) {
                    AssistantScreenMode.DRAFT_REVIEW
                } else {
                    AssistantScreenMode.CONVERSATION
                },
                reviewPhase = if (reviewedDraft != null) ReviewPhase.LISTENING else ReviewPhase.OFF,
                isProofreading = false,
                shouldUseAcceptedDraft = false,
                sessionState = VoiceSessionState.CONNECTING,
                audioLevel = 0f,
                lastUserTranscript = "",
                lastAssistantMessage = "",
                webVerificationQuery = null,
                sessionErrorMessage = null,
                fallbackNotice = null,
                isFallbackActive = false,
                insertionFeedback = null
            )
        }

        val voiceActivity = VoiceActivity()
        sessionCollectionJob = viewModelScope.launch {
            launch {
                session.stateFlow.collect { voiceState ->
                    _uiState.update { it.copy(sessionState = voiceState) }
                }
            }
            launch {
                session.audioLevelFlow.collect { level ->
                    _uiState.update { it.copy(audioLevel = level.coerceIn(0f, 1f)) }
                    val state = _uiState.value
                    val isHisTurn = state.reviewPhase == ReviewPhase.LISTENING && state.sessionState == VoiceSessionState.LISTENING
                    if (isHisTurn && voiceActivity.isVoice(level)) restartListeningTimer()
                }
            }
            launch {
                session.eventsFlow.collect { event ->
                    handleVoiceEvent(event)
                }
            }
        }

        session.start(
            context = sessionContext,
            profile = currentState.profile,
            memories = currentState.memories,
            startMuted = !currentState.isSoundEnabled
        )
        restartListeningTimer()
    }

    private fun showCannotTalk(message: String, keepDraftVisible: Boolean) {
        _uiState.update {
            if (keepDraftVisible) {
                it.copy(insertionFeedback = message, isFeedbackWarning = true, reviewPhase = ReviewPhase.OFF)
            } else {
                it.copy(
                    assistantMode = AssistantScreenMode.CONVERSATION,
                    sessionState = VoiceSessionState.ERROR,
                    insertionFeedback = null,
                    sessionErrorMessage = message
                )
            }
        }
    }

    private suspend fun handleVoiceEvent(event: VoiceUiEvent) {
        when (event) {
            is VoiceUiEvent.TranscriptUser -> {
                restartListeningTimer()
                if (event.text.isNotBlank()) lastSpokenWords = event.text
                _uiState.update {
                    it.copy(
                        lastUserTranscript = event.text,
                        lastAssistantMessage = if (it.reviewPhase == ReviewPhase.LISTENING) "" else it.lastAssistantMessage,
                        webVerificationQuery = null
                    )
                }
            }

            is VoiceUiEvent.TranscriptAssistant -> {
                // Pendant la lecture ou la question du téléphone, une seule voix parle.
                if (_uiState.value.reviewPhase in SPEAKING_PHASES) return
                restartListeningTimer()
                _uiState.update {
                    it.copy(
                        lastAssistantMessage = event.text,
                        webVerificationQuery = null
                    )
                }
                val stateNow = _uiState.value
                if (stateNow.isFallbackActive && stateNow.isSoundEnabled && event.text.isNotBlank()) {
                    resumeMicAfterFallbackTts = true
                    activeLiveSession?.setPaused(true)
                    karaokeReader?.speak(
                        text = event.text,
                        language = DraftLanguage.guess(event.text),
                        rate = stateNow.profile.preferredSpeechRate
                    )
                }
            }

            is VoiceUiEvent.WebVerificationStarted -> {
                _uiState.update {
                    it.copy(webVerificationQuery = event.query)
                }
            }

            VoiceUiEvent.ProofreadingStarted -> {
                _uiState.update { it.copy(isProofreading = true) }
            }

            VoiceUiEvent.ProofreadingCancelled -> {
                _uiState.update { it.copy(isProofreading = false) }
            }

            VoiceUiEvent.DraftAccepted -> {
                // Lancé à part : fermer la conversation annule la collecte en cours.
                viewModelScope.launch { onDraftAcceptedByVoice() }
            }

            is VoiceUiEvent.ConnectionFallback -> {
                _uiState.update {
                    it.copy(
                        fallbackNotice = event.reason,
                        isFallbackActive = true
                    )
                }
            }

            is VoiceUiEvent.SessionError -> {
                val phase = _uiState.value.reviewPhase
                // Coupure pendant la lecture : il n'a rien à savoir, une nouvelle connexion s'ouvrira après.
                if (phase in SPEAKING_PHASES) return
                stopActiveSessionOnly()
                resumeMicAfterFallbackTts = false
                reviewTimerJob?.cancel()
                _uiState.update {
                    it.copy(
                        sessionState = VoiceSessionState.ERROR,
                        sessionErrorMessage = event.message,
                        webVerificationQuery = null,
                        isProofreading = false,
                        reviewPhase = ReviewPhase.OFF,
                        insertionFeedback = if (phase == ReviewPhase.LISTENING) event.message else it.insertionFeedback,
                        isFeedbackWarning = phase == ReviewPhase.LISTENING || it.isFeedbackWarning
                    )
                }
                // Il lit mal : un message d'erreur seulement écrit ne lui dirait rien.
                if (_uiState.value.isSoundEnabled) {
                    karaokeReader?.speak(
                        event.message, DraftLanguage.FRENCH, _uiState.value.profile.preferredSpeechRate
                    )
                }
            }

            is VoiceUiEvent.DraftProposed -> {
                onDraftProposed(event.draft)
            }
        }
    }

    private suspend fun onDraftProposed(proposed: DraftMessage) {
        rewriteJob?.cancel()
        rewriteJob = null
        resumeMicAfterFallbackTts = false
        draftOriginContext = _uiState.value.activeContext

        // Pendant une retouche, « l'objet n'a pas changé » arrive souvent comme un objet absent.
        val previous = _uiState.value.currentDraft
            ?.takeIf { _uiState.value.reviewPhase != ReviewPhase.OFF }
        val draft = if (proposed.subject == null && previous?.subject != null) {
            proposed.copy(subject = previous.subject)
        } else {
            proposed
        }

        runCatching { memoryRepository?.saveRecentDraft(draft) }
        val updatedDrafts = listOf(draft) + _uiState.value.recentDrafts.filterNot { it.id == draft.id }
        val willRead = _uiState.value.isSoundEnabled && karaokeReader != null
        // Micro en pause pendant la lecture (sinon il s'entendrait lui-même), conversation gardée ouverte.
        if (willRead) activeLiveSession?.setPaused(true)

        _uiState.update {
            it.copy(
                currentDraft = draft,
                previousDraftBeforeRewrite = previous?.takeIf { old -> old.body != draft.body },
                rewritingAction = null,
                recentDrafts = updatedDrafts.take(10),
                assistantMode = AssistantScreenMode.DRAFT_REVIEW,
                audioLevel = 0f,
                webVerificationQuery = null,
                isProofreading = false,
                lastAssistantMessage = draft.spokenSummary.orEmpty().ifBlank { it.lastAssistantMessage },
                insertionFeedback = null
            )
        }

        if (willRead) {
            startReviewReading(draft)
        } else {
            viewModelScope.launch { stopVoiceSession() }
        }
    }

    // --- Relecture à deux : lire, demander, écouter ---

    private fun startReviewReading(draft: DraftMessage, startCharIndex: Int = 0) {
        reviewTimerJob?.cancel()
        _uiState.update { it.copy(reviewPhase = ReviewPhase.READING) }
        val rate = _uiState.value.profile.preferredSpeechRate
        val text = buildDraftSpokenText(draft)
        if (startCharIndex > 0) {
            karaokeReader?.speakFrom(text, startCharIndex, draft.language, rate)
        } else {
            karaokeReader?.speak(text, draft.language, rate)
        }
        guardAgainstSilentVoice(ReviewPhase.READING)
    }

    private fun onReviewSpeechFinished() {
        when (_uiState.value.reviewPhase) {
            ReviewPhase.READING -> askClosingQuestion()
            ReviewPhase.ASKING -> listenForAnswer()
            ReviewPhase.PASTING -> useAcceptedDraft()
            ReviewPhase.OFF, ReviewPhase.LISTENING -> Unit
        }
    }

    private fun askClosingQuestion() {
        val draft = _uiState.value.currentDraft ?: return
        val language = reviewLanguage(draft)
        _uiState.update { it.copy(reviewPhase = ReviewPhase.ASKING) }
        karaokeReader?.speak(
            text = ReviewSpeech.closingQuestion(draft, language),
            language = language,
            rate = _uiState.value.profile.preferredSpeechRate
        )
        guardAgainstSilentVoice(ReviewPhase.ASKING)
    }

    private fun listenForAnswer() {
        val session = activeLiveSession
        val sessionState = session?.stateFlow?.value
        if (session == null || sessionState == VoiceSessionState.IDLE || sessionState == VoiceSessionState.ERROR) {
            openVoiceSession(reviewedDraft = _uiState.value.currentDraft)
            return
        }
        // Sa phrase d'avant disparaît aussi : à sa place reste écrit ce qu'il doit confirmer.
        _uiState.update {
            it.copy(reviewPhase = ReviewPhase.LISTENING, lastAssistantMessage = "", lastUserTranscript = "")
        }
        session.setPaused(false)
        restartListeningTimer()
    }

    /** Voix du téléphone absente ou muette : on passe à la suite au lieu de rester bloqué. */
    private fun guardAgainstSilentVoice(phase: ReviewPhase) {
        reviewTimerJob?.cancel()
        reviewTimerJob = viewModelScope.launch {
            delay(SILENT_VOICE_TIMEOUT_MS)
            if (_uiState.value.reviewPhase == phase && !_uiState.value.karaokeState.isSpeaking) {
                if (phase == ReviewPhase.PASTING) useAcceptedDraft() else listenForAnswer()
            }
        }
    }

    /** Il ne répond pas : le micro se ferme tout seul, le message reste affiché avec ses boutons. */
    private fun restartListeningTimer() {
        if (_uiState.value.reviewPhase != ReviewPhase.LISTENING) return
        reviewTimerJob?.cancel()
        reviewTimerJob = viewModelScope.launch {
            var isBusy = true
            while (isBusy) {
                delay(REVIEW_SILENCE_TIMEOUT_MS)
                val state = _uiState.value
                if (state.reviewPhase != ReviewPhase.LISTENING) return@launch
                isBusy = state.sessionState in BUSY_STATES || state.karaokeState.isSpeaking || state.isProofreading
            }
            stopVoiceSession()
        }
    }

    private fun onDraftAcceptedByVoice() {
        val state = _uiState.value
        val draft = state.currentDraft ?: return
        if (state.reviewPhase != ReviewPhase.LISTENING) return
        val language = reviewLanguage(draft)
        stopVoiceSession()
        _uiState.update { it.copy(reviewPhase = ReviewPhase.PASTING) }
        if (!state.isSoundEnabled || karaokeReader == null) {
            useAcceptedDraft()
            return
        }
        karaokeReader.speak(
            text = ReviewSpeech.accepted(willPaste = state.canInsert, language = language),
            language = language,
            rate = state.profile.preferredSpeechRate
        )
        guardAgainstSilentVoice(ReviewPhase.PASTING)
    }

    private fun useAcceptedDraft() {
        reviewTimerJob?.cancel()
        _uiState.update { it.copy(reviewPhase = ReviewPhase.OFF, shouldUseAcceptedDraft = true) }
    }

    fun consumeAcceptedDraft() {
        _uiState.update { it.copy(shouldUseAcceptedDraft = false) }
    }

    /** Sa langue à lui, sauf si un doute est formulé dans la langue du message. */
    private fun reviewLanguage(draft: DraftMessage): DraftLanguage {
        if (draft.checks.any { it.status == DraftCheckStatus.TO_CONFIRM }) return draft.language
        return if (lastSpokenWords.isBlank()) draft.language else DraftLanguage.guess(lastSpokenWords)
    }

    /** Lecture demandée d'un geste : elle garde la conversation ouverte s'il y en a une. */
    private fun readDraftOnRequest(draft: DraftMessage, startCharIndex: Int = 0) {
        val session = activeLiveSession
        if (session != null && _uiState.value.reviewPhase != ReviewPhase.OFF && _uiState.value.isSoundEnabled) {
            session.setPaused(true)
            startReviewReading(draft, startCharIndex)
            return
        }
        if (session != null) stopVoiceSession()
        val rate = _uiState.value.profile.preferredSpeechRate
        if (startCharIndex > 0) {
            karaokeReader?.speakFrom(buildDraftSpokenText(draft), startCharIndex, draft.language, rate)
        } else {
            karaokeReader?.speak(buildDraftSpokenText(draft), draft.language, rate)
        }
    }

    fun togglePauseSession() {
        val session = activeLiveSession ?: return
        val paused = _uiState.value.sessionState == VoiceSessionState.PAUSED
        session.setPaused(!paused)
    }

    fun stopVoiceSession() {
        resumeMicAfterFallbackTts = false
        reviewTimerJob?.cancel()
        stopActiveSessionOnly()
        _uiState.update {
            it.copy(
                sessionState = VoiceSessionState.IDLE,
                audioLevel = 0f,
                webVerificationQuery = null,
                isFallbackActive = false,
                isProofreading = false,
                reviewPhase = ReviewPhase.OFF,
                // Micro fermé, une question restée à l'écran attendrait une réponse que personne n'entend.
                lastAssistantMessage = "",
                lastUserTranscript = ""
            )
        }
    }

    fun onAppBackgrounded() {
        rewriteJob?.cancel()
        rewriteJob = null
        stopVoiceSession()
        karaokeReader?.stop()
        _uiState.update { it.copy(rewritingAction = null) }
    }

    fun startNewMessage() {
        rewriteJob?.cancel()
        rewriteJob = null
        draftOriginContext = null
        stopVoiceSession()
        karaokeReader?.stop()
        sessionEditHints.clear()
        lastSpokenWords = ""
        _uiState.update {
            it.copy(
                currentDraft = null,
                previousDraftBeforeRewrite = null,
                rewritingAction = null,
                assistantMode = AssistantScreenMode.CONVERSATION,
                sessionState = VoiceSessionState.IDLE,
                lastUserTranscript = "",
                lastAssistantMessage = "",
                insertionFeedback = null,
                isFeedbackWarning = false,
                sessionErrorMessage = null,
                fallbackNotice = null,
                isFallbackActive = false
            )
        }
    }

    private fun stopActiveSessionOnly() {
        sessionCollectionJob?.cancel()
        sessionCollectionJob = null
        activeLiveSession?.stop()
        activeLiveSession = null
    }

    fun dismissContext() {
        _uiState.update {
            it.copy(
                isContextDismissed = true,
                pinnedTarget = null,
                activeContext = ScreenContextSnapshot(kind = AppContextKind.STANDALONE)
            )
        }
    }

    // --- Draft Review & Karaoke ---

    fun toggleKaraokePlayback() {
        val draft = _uiState.value.currentDraft ?: return
        if (_uiState.value.karaokeState.isSpeaking) {
            // Il coupe la voix : on ne le relance pas avec une question.
            stopVoiceSession()
            karaokeReader?.stop()
        } else {
            readDraftOnRequest(draft)
        }
    }

    fun speakDraftFromCharOffset(charOffset: Int) {
        val stateNow = _uiState.value
        val draft = stateNow.currentDraft ?: return
        if (!stateNow.isSoundEnabled) {
            _uiState.update {
                it.copy(
                    insertionFeedback = "Son coupé — touche « Son coupé » en haut pour écouter.",
                    isFeedbackWarning = false
                )
            }
            return
        }
        readDraftOnRequest(draft, charOffset.coerceAtLeast(0))
    }

    fun quickRewriteDraft(action: QuickRewriteAction) {
        val draft = _uiState.value.currentDraft ?: return
        if (_uiState.value.rewritingAction != null) return

        val hasKey = keyStore?.hasApiKey() == true || _uiState.value.hasSavedApiKey
        val client = expressClient
        if (!hasKey || client == null) {
            val msg = "Ajoute la clé Gemini dans les réglages pour utiliser cette retouche."
            _uiState.update {
                it.copy(
                    insertionFeedback = msg,
                    isFeedbackWarning = true
                )
            }
            if (_uiState.value.isSoundEnabled) {
                karaokeReader?.speak(msg, DraftLanguage.FRENCH, _uiState.value.profile.preferredSpeechRate)
            }
            return
        }

        // La conversation ouverte ne connaît pas cette retouche : une nouvelle s'ouvrira avec le bon texte.
        stopVoiceSession()
        karaokeReader?.stop()
        rewriteJob?.cancel()
        sessionEditHints.add(action.labelFr)
        _uiState.update {
            it.copy(
                rewritingAction = action,
                insertionFeedback = null,
                isFeedbackWarning = false
            )
        }

        val sourceDraftId = draft.id
        rewriteJob = viewModelScope.launch {
            val stateNow = _uiState.value
            val result = runCatching {
                client.rewriteDraft(
                    draft = draft,
                    action = action,
                    profile = stateNow.profile,
                    memories = stateNow.memories
                )
            }.getOrElse { Result.failure(it) }

            // Guard against stale results if Dad started a new message or left draft review.
            val latest = _uiState.value
            if (latest.assistantMode != AssistantScreenMode.DRAFT_REVIEW ||
                latest.currentDraft?.id != sourceDraftId
            ) {
                _uiState.update { it.copy(rewritingAction = null) }
                return@launch
            }

            result.fold(
                onSuccess = { rewritten ->
                    val isDemo = isDemoDraft(draft) || isDemoDraft(rewritten)
                    val safeRewritten = if (isDemo && !rewritten.id.startsWith("demo-")) {
                        rewritten.copy(id = "demo-${rewritten.id}")
                    } else {
                        rewritten
                    }
                    if (!isDemo) {
                        runCatching { memoryRepository?.saveRecentDraft(safeRewritten) }
                    }
                    val updatedDrafts = if (isDemo) {
                        _uiState.value.recentDrafts
                    } else {
                        (listOf(safeRewritten) + _uiState.value.recentDrafts.filterNot { it.id == safeRewritten.id }).take(10)
                    }
                    _uiState.update {
                        it.copy(
                            currentDraft = safeRewritten,
                            previousDraftBeforeRewrite = draft,
                            recentDrafts = updatedDrafts,
                            rewritingAction = null,
                            insertionFeedback = null,
                            isFeedbackWarning = false
                        )
                    }
                    readThenAsk(safeRewritten)
                },
                onFailure = {
                    val friendlyError = "Je n'ai pas pu modifier le message, ton texte est intact."
                    _uiState.update {
                        it.copy(
                            rewritingAction = null,
                            insertionFeedback = friendlyError,
                            isFeedbackWarning = true
                        )
                    }
                    if (_uiState.value.isSoundEnabled) {
                        karaokeReader?.speak(
                            text = friendlyError,
                            language = DraftLanguage.FRENCH,
                            rate = _uiState.value.profile.preferredSpeechRate
                        )
                    }
                }
            )
        }
    }

    fun undoQuickRewrite() {
        val previous = _uiState.value.previousDraftBeforeRewrite ?: return
        rewriteJob?.cancel()
        rewriteJob = null
        stopVoiceSession()
        karaokeReader?.stop()
        _uiState.update {
            it.copy(
                currentDraft = previous,
                previousDraftBeforeRewrite = null,
                rewritingAction = null,
                insertionFeedback = "Message précédent restauré.",
                isFeedbackWarning = false
            )
        }
        readThenAsk(previous)
    }

    private fun readThenAsk(draft: DraftMessage) {
        val state = _uiState.value
        if (!state.isSoundEnabled) return
        if (!isDemoDraft(draft) && state.permissions.hasMic) {
            startReviewReading(draft)
        } else {
            readDraftOnRequest(draft)
        }
    }

    fun onDraftUsedByCopyOrShare() {
        val draft = _uiState.value.currentDraft ?: return
        if (_uiState.value.reviewPhase != ReviewPhase.OFF) {
            stopVoiceSession()
            karaokeReader?.stop()
        }
        triggerAutoLearning(draft)
    }

    private fun triggerAutoLearning(draft: DraftMessage) {
        if (isDemoDraft(draft)) return
        val stateNow = _uiState.value
        val contextForDraft = draftOriginContext ?: ScreenContextSnapshot(kind = AppContextKind.STANDALONE)
        autoLearner?.learnInBackground(
            validatedDraft = draft,
            context = contextForDraft,
            profile = stateNow.profile,
            editHints = sessionEditHints.toList()
        )
    }

    private fun isDemoDraft(draft: DraftMessage): Boolean {
        return draft.id == DEMO_DRAFT.id || draft.id.startsWith("demo-")
    }

    fun checkForAppUpdate(currentVersionName: String = BuildConfig.VERSION_NAME) {
        val healer = modelSelfHealer ?: return
        if (_uiState.value.isCheckingUpdate) return
        _uiState.update { it.copy(isCheckingUpdate = true, updateCheckResult = null) }
        viewModelScope.launch {
            val res = runCatching { healer.checkAppUpdate(currentVersionName) }
                .getOrDefault(UpdateCheckResult(hasUpdate = false, message = "Vérification impossible."))
            _uiState.update { it.copy(isCheckingUpdate = false, updateCheckResult = res) }
        }
    }

    fun openDraftReviewIfAvailable() {
        if (_uiState.value.currentDraft == null) return
        stopVoiceSession()
        _uiState.update { it.copy(assistantMode = AssistantScreenMode.DRAFT_REVIEW) }
    }

    fun modifyDraftByVoice() {
        val draft = _uiState.value.currentDraft ?: return startVoiceSession()
        val phase = _uiState.value.reviewPhase
        if (phase in SPEAKING_PHASES && activeLiveSession != null) {
            // Il n'attend pas la fin de la lecture : la conversation est déjà ouverte.
            _uiState.update { it.copy(reviewPhase = ReviewPhase.LISTENING) }
            karaokeReader?.stop()
            listenForAnswer()
        } else {
            openVoiceSession(reviewedDraft = draft)
        }
    }

    /** Dans cet ordre : arrêter la lecture pendant la conversation poserait la question ou rouvrirait le micro. */
    fun closeConversationBeforePasting() {
        stopVoiceSession()
        karaokeReader?.stop()
    }

    fun scheduleBackgroundInsert() {
        val draft = _uiState.value.currentDraft ?: return
        val pinned = _uiState.value.pinnedTarget
        closeConversationBeforePasting()
        screenProviderResolver().scheduleInsertAfterBackground(
            subject = draft.subject,
            body = draft.body,
            pinnedTarget = pinned
        ) { result ->
            when (result) {
                InsertionResult.INSERTED_DIRECTLY,
                InsertionResult.INSERTED_VIA_PASTE -> {
                    triggerAutoLearning(draft)
                    _uiState.update {
                        it.copy(
                            insertionFeedback = "Texte collé !",
                            isFeedbackWarning = false
                        )
                    }
                }
                InsertionResult.COPIED_ONLY -> {
                    _uiState.update {
                        it.copy(
                            insertionFeedback = "Copié dans le presse-papiers.",
                            isFeedbackWarning = false
                        )
                    }
                }
                InsertionResult.FAILED -> {
                    _uiState.update {
                        it.copy(
                            insertionFeedback = "Collage impossible ici, utilise Copier.",
                            isFeedbackWarning = true
                        )
                    }
                }
            }
        }
    }

    fun insertCurrentDraft() {
        val draft = _uiState.value.currentDraft ?: return
        val pinned = _uiState.value.pinnedTarget
        closeConversationBeforePasting()
        viewModelScope.launch {
            val result = runCatching {
                screenProviderResolver().requestInsertText(draft.subject, draft.body, pinnedTarget = pinned)
            }.getOrDefault(InsertionResult.FAILED)

            when (result) {
                InsertionResult.INSERTED_DIRECTLY,
                InsertionResult.INSERTED_VIA_PASTE -> {
                    triggerAutoLearning(draft)
                    _uiState.update {
                        it.copy(
                            insertionFeedback = "Texte collé !",
                            isFeedbackWarning = false,
                            shouldFinishToTargetApp = true
                        )
                    }
                }
                InsertionResult.COPIED_ONLY -> {
                    _uiState.update {
                        it.copy(
                            insertionFeedback = "Copié dans le presse-papiers.",
                            isFeedbackWarning = false
                        )
                    }
                }
                InsertionResult.FAILED -> {
                    _uiState.update {
                        it.copy(
                            insertionFeedback = "Collage impossible ici, utilise Copier.",
                            isFeedbackWarning = true
                        )
                    }
                }
            }
        }
    }

    fun consumeFinishToTargetApp() {
        _uiState.update { it.copy(shouldFinishToTargetApp = false) }
    }

    fun showInsertionFeedback(message: String, isWarning: Boolean = false) {
        _uiState.update { it.copy(insertionFeedback = message, isFeedbackWarning = isWarning) }
    }

    // --- Recent Drafts & Hidden Settings ---

    fun setShowRecentDrafts(visible: Boolean) {
        _uiState.update { it.copy(showRecentDrafts = visible) }
    }

    fun openRecentDraft(draft: DraftMessage) {
        draftOriginContext = null
        // Un ancien message n'était pas forcément pour cette personne : il se copie, il ne se colle pas tout seul.
        dismissContext()
        showDraftForReview(draft)
    }

    /** Aperçu de la relecture Karaoké : marche sans clé API et n'entre pas dans l'historique. */
    fun loadDemoDraft() {
        draftOriginContext = null
        _uiState.update { it.copy(showHiddenSettings = false) }
        showDraftForReview(DEMO_DRAFT)
    }

    private fun showDraftForReview(draft: DraftMessage) {
        rewriteJob?.cancel()
        rewriteJob = null
        stopVoiceSession()
        karaokeReader?.stop()
        _uiState.update {
            it.copy(
                currentDraft = draft,
                previousDraftBeforeRewrite = null,
                rewritingAction = null,
                assistantMode = AssistantScreenMode.DRAFT_REVIEW,
                showRecentDrafts = false,
                insertionFeedback = null
            )
        }
        if (_uiState.value.isSoundEnabled) {
            karaokeReader?.speak(
                text = buildDraftSpokenText(draft),
                language = draft.language,
                rate = _uiState.value.profile.preferredSpeechRate
            )
        }
    }

    fun clearRecentDrafts() {
        viewModelScope.launch {
            runCatching { memoryRepository?.clearRecentDrafts() }
            _uiState.update { it.copy(recentDrafts = emptyList()) }
        }
    }

    fun setShowHiddenSettings(visible: Boolean) {
        _uiState.update { it.copy(showHiddenSettings = visible) }
    }

    fun saveProfileSettings(updated: UserProfile) {
        saveProfileInternal(updated)
    }

    fun updateModelConfig(config: GeminiModelConfig, speechRate: Float) {
        keyStore?.saveModelConfig(config)
        val updatedProfile = _uiState.value.profile.copy(
            preferredVoiceName = config.voiceName,
            preferredSpeechRate = speechRate
        )
        _uiState.update { it.copy(modelConfig = config) }
        saveProfileInternal(updatedProfile)
    }

    fun upsertMemory(entry: MemoryEntry) {
        viewModelScope.launch {
            runCatching { memoryRepository?.upsertMemory(entry) }
            _uiState.update { state ->
                val withoutExisting = state.memories.filterNot { it.id == entry.id }
                state.copy(memories = listOf(entry) + withoutExisting)
            }
        }
    }

    fun deleteMemory(id: String) {
        viewModelScope.launch {
            runCatching { memoryRepository?.deleteMemory(id) }
            _uiState.update { state ->
                state.copy(memories = state.memories.filterNot { it.id == id })
            }
        }
    }

    private fun saveProfileInternal(updated: UserProfile) {
        _uiState.update {
            it.copy(
                profile = updated,
                route = resolveRoute(
                    profile = updated,
                    demoPreviewMode = it.isDemoPreviewMode,
                    demoOnboardingCompleted = it.demoOnboardingCompleted
                )
            )
        }
        viewModelScope.launch {
            runCatching { memoryRepository?.saveProfile(updated) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        stopActiveSessionOnly()
    }

    companion object {
        private const val REVIEW_SILENCE_TIMEOUT_MS = 14_000L
        private const val SILENT_VOICE_TIMEOUT_MS = 6_000L
        private val SPEAKING_PHASES = setOf(ReviewPhase.READING, ReviewPhase.ASKING, ReviewPhase.PASTING)
        private val BUSY_STATES =
            setOf(VoiceSessionState.CONNECTING, VoiceSessionState.THINKING, VoiceSessionState.SPEAKING)

        const val SUBJECT_PREFIX = "Objet : "
        const val SUBJECT_BODY_SEPARATOR = ".\n\n"

        fun buildDraftSpokenText(draft: DraftMessage): String {
            val cleanSubject = draft.subject?.trim().orEmpty()
            return if (cleanSubject.isNotBlank()) {
                "$SUBJECT_PREFIX$cleanSubject$SUBJECT_BODY_SEPARATOR${draft.body}"
            } else {
                draft.body
            }
        }
    }
}
