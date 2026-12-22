package ch.monassistant.ai

import ch.monassistant.audio.MediaAudioEngine
import ch.monassistant.audio.VoiceActivity
import ch.monassistant.core.contracts.ContactsLookup
import ch.monassistant.core.contracts.DraftProofreader
import ch.monassistant.core.contracts.LiveAssistantSession
import ch.monassistant.core.contracts.MemoryRepository
import ch.monassistant.core.contracts.ModelSelfHealer
import ch.monassistant.core.contracts.SecureKeyStore
import ch.monassistant.core.model.AppContextKind
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.GeminiModelConfig
import ch.monassistant.core.model.MemoryCategory
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.ScreenContextSnapshot
import ch.monassistant.core.model.UserProfile
import ch.monassistant.core.model.VoiceSessionState
import ch.monassistant.core.model.VoiceUiEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Real-time Gemini Live API session (BidiGenerateContent WebSocket) with local tool handling
 * (`propose_draft`, `finish_draft`, `search_contacts`, `save_memory`, `save_profile`) + Google Search grounding, plus automatic
 * resilient fallback to Gemini REST generateContent if WebSocket fails or drops.
 */
class GeminiLiveSession(
    private val keyStore: SecureKeyStore,
    private val contactsLookup: ContactsLookup,
    private val memoryRepository: MemoryRepository,
    private val audioEngine: MediaAudioEngine = MediaAudioEngine(),
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
    private val modelSelfHealer: ModelSelfHealer? = null,
    private val proofreader: DraftProofreader? = null
) : LiveAssistantSession {

    private val _stateFlow = MutableStateFlow(VoiceSessionState.IDLE)
    override val stateFlow: StateFlow<VoiceSessionState> = _stateFlow.asStateFlow()

    private val _eventsFlow = MutableSharedFlow<VoiceUiEvent>(
        replay = 0,
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    override val eventsFlow: SharedFlow<VoiceUiEvent> = _eventsFlow.asSharedFlow()

    override val isMutedFlow: StateFlow<Boolean> = audioEngine.isMutedFlow
    override val audioLevelFlow: StateFlow<Float> = audioEngine.audioLevelFlow

    private val active = AtomicBoolean(false)
    private val setupCompleted = AtomicBoolean(false)
    private val fallbackMode = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val liveModelHealAttempted = AtomicBoolean(false)
    private val liveModelHealInProgress = AtomicBoolean(false)

    /** Passe à false si Google refuse un réglage récent : on repart alors avec le réglage minimal. */
    private val conversationTuning = AtomicBoolean(true)
    private val resumeAttempts = AtomicInteger(0)
    private val latestDraftRequest = AtomicInteger(0)
    private val proofreadingCount = AtomicInteger(0)

    @Volatile
    private var resumptionHandle: String? = null

    /** Dernier brouillon montré : sans lui, il n'y a rien à valider. */
    @Volatile
    private var reviewableDraft = false
    @Volatile
    private var shownDraft: DraftMessage? = null
    @Volatile
    private var draftShownAtNanos = 0L

    /** Un « c'est bon » dit devant un doute est revérifié une fois, jamais deux. */
    @Volatile
    private var hasInsistedOnDoubt = false
    @Volatile
    private var insistedAtNanos = 0L
    @Volatile
    private var hasSpokenSinceDoubt = false

    private val cancelledToolCalls: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val runningProofreads = ConcurrentHashMap<String, Job>()
    private val voiceActivity = VoiceActivity()

    @Volatile
    private var restTools = RestTools.SEARCH_WITH_SERVER_FLAG

    private val restClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    @Volatile
    private var sessionScope: CoroutineScope? = null

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var currentContext: ScreenContextSnapshot = ScreenContextSnapshot()

    @Volatile
    private var currentProfile: UserProfile = UserProfile()

    @Volatile
    private var currentMemories: List<MemoryEntry> = emptyList()

    @Volatile
    private var currentApiKey: String = ""

    @Volatile
    private var currentModelConfig: GeminiModelConfig = GeminiModelConfig()

    private val pendingTextTurns = ConcurrentLinkedQueue<String>()
    private val userTranscriptBuffer = StringBuilder()
    private val assistantTranscriptBuffer = StringBuilder()
    private val liveTranscriptTurns = mutableListOf<Pair<String, String>>()

    // Fallback REST conversation state
    private val fallbackLock = Any()
    private val fallbackHistory = mutableListOf<JsonObject>()
    private val fallbackVadBuffer = ByteArrayOutputStream()
    private var fallbackSpeechActive = false
    private var fallbackLastSpeechMs = 0L
    private var fallbackSpeechStartMs = 0L
    private val fallbackProcessingTurn = AtomicBoolean(false)

    override fun start(
        context: ScreenContextSnapshot,
        profile: UserProfile,
        memories: List<MemoryEntry>,
        startMuted: Boolean
    ) {
        stop()

        val apiKey = keyStore.getApiKey().trim()
        if (apiKey.isBlank()) {
            _stateFlow.value = VoiceSessionState.ERROR
            emitEvent(
                VoiceUiEvent.SessionError(
                    "Il me manque ma clé pour me connecter. Demande de l'aide pour la remettre."
                )
            )
            return
        }

        currentApiKey = apiKey
        currentModelConfig = keyStore.getModelConfig()
        currentContext = context
        currentProfile = profile
        currentMemories = memories

        active.set(true)
        setupCompleted.set(false)
        fallbackMode.set(false)
        paused.set(false)
        liveModelHealAttempted.set(false)
        liveModelHealInProgress.set(false)
        conversationTuning.set(true)
        resumeAttempts.set(0)
        latestDraftRequest.set(0)
        proofreadingCount.set(0)
        resumptionHandle = null
        reviewableDraft = context.isReviewingDraft
        shownDraft = null
        hasInsistedOnDoubt = false
        cancelledToolCalls.clear()
        runningProofreads.clear()
        restTools = RestTools.SEARCH_WITH_SERVER_FLAG
        pendingTextTurns.clear()
        clearTranscriptBuffers()
        resetFallbackState()

        audioEngine.setMuted(startMuted)
        audioEngine.setPaused(false)
        _stateFlow.value = VoiceSessionState.CONNECTING

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        sessionScope = scope

        openLiveSocket(scope)
    }

    private fun openLiveSocket(scope: CoroutineScope) {
        val wsRequest = Request.Builder()
            .url(GeminiEndpoints.live)
            .header("x-goog-api-key", currentApiKey)
            .build()
        webSocket = httpClient.newWebSocket(wsRequest, createWebSocketListener(scope))
    }

    override fun sendTextTurn(text: String) {
        val clean = text.trim()
        if (clean.isBlank() || !active.get()) return
        emitEvent(VoiceUiEvent.TranscriptUser(clean))
        sendUserContent(clean)
    }

    override fun sendInstruction(text: String) {
        val clean = text.trim()
        if (clean.isBlank() || !active.get()) return
        sendUserContent(clean)
    }

    private fun sendUserContent(clean: String) {
        if (fallbackMode.get()) {
            sessionScope?.launch {
                processFallbackTextTurn(clean)
            }
            return
        }

        if (!setupCompleted.get()) {
            pendingTextTurns.offer(clean)
            return
        }

        val socket = webSocket
        if (socket != null) {
            _stateFlow.value = VoiceSessionState.THINKING
            socket.send(LiveProtocolParser.buildClientTextTurn(clean, turnComplete = true))
        } else {
            activateFallback("Connexion vocale perdue, passage en mode secours.")
            sessionScope?.launch {
                processFallbackTextTurn(clean)
            }
        }
    }

    override fun setMuted(muted: Boolean) {
        audioEngine.setMuted(muted)
        if (muted && _stateFlow.value == VoiceSessionState.SPEAKING) {
            _stateFlow.value = if (paused.get()) VoiceSessionState.PAUSED else VoiceSessionState.LISTENING
        }
    }

    override fun setPaused(paused: Boolean) {
        val wasPaused = this.paused.getAndSet(paused)
        audioEngine.setPaused(paused)
        if (paused) {
            if (!wasPaused && setupCompleted.get() && !fallbackMode.get()) {
                webSocket?.send(LiveProtocolParser.buildAudioStreamEnd())
            }
            audioEngine.flushPlayback()
            synchronized(fallbackLock) {
                fallbackVadBuffer.reset()
                fallbackSpeechActive = false
            }
            if (_stateFlow.value == VoiceSessionState.LISTENING ||
                _stateFlow.value == VoiceSessionState.SPEAKING
            ) {
                _stateFlow.value = VoiceSessionState.PAUSED
            }
        } else if (active.get()) {
            val isWaitingForNothing = _stateFlow.value == VoiceSessionState.THINKING &&
                !fallbackProcessingTurn.get() && proofreadingCount.get() == 0
            if (_stateFlow.value == VoiceSessionState.PAUSED || isWaitingForNothing) {
                _stateFlow.value = VoiceSessionState.LISTENING
            }
        }
    }

    override fun stop() {
        active.set(false)
        setupCompleted.set(false)
        fallbackMode.set(false)
        paused.set(false)
        pendingTextTurns.clear()

        val ws = webSocket
        webSocket = null
        runCatching { ws?.close(1000, "Session terminée") }

        audioEngine.stop()
        sessionScope?.cancel()
        sessionScope = null

        clearTranscriptBuffers()
        resetFallbackState()
        _stateFlow.value = VoiceSessionState.IDLE
    }

    private fun createWebSocketListener(scope: CoroutineScope): WebSocketListener {
        return object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                if (!active.get() || this@GeminiLiveSession.webSocket !== webSocket) return
                val handle = resumptionHandle.takeIf { conversationTuning.get() }
                val systemPrompt = if (handle == null) {
                    buildInstructionWithConversationSoFar()
                } else {
                    PromptBuilder.buildLiveSystemInstruction(currentContext, currentProfile, currentMemories)
                }
                val setupJson = LiveProtocolParser.buildSetupMessage(
                    model = currentModelConfig.liveModel,
                    voiceName = currentProfile.preferredVoiceName.ifBlank { currentModelConfig.voiceName },
                    systemInstruction = systemPrompt,
                    withConversationTuning = conversationTuning.get(),
                    resumptionHandle = handle
                )
                webSocket.send(setupJson)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (!active.get() || this@GeminiLiveSession.webSocket !== webSocket) return
                handleRawServerMessage(scope, webSocket, text)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                if (!active.get() || this@GeminiLiveSession.webSocket !== webSocket) return
                handleRawServerMessage(scope, webSocket, bytes.utf8())
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                // Notre propre arrêt met d'abord `webSocket` à null : ici, c'est toujours le serveur qui ferme.
                if (active.get() && this@GeminiLiveSession.webSocket === webSocket) {
                    handleLiveDisconnect(scope, webSocket, "$code $reason", "Connexion vocale interrompue, passage en mode secours.")
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (active.get() && this@GeminiLiveSession.webSocket === webSocket) {
                    handleLiveDisconnect(scope, webSocket, "$code $reason", "Connexion vocale fermée, passage en mode secours.")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!active.get() || this@GeminiLiveSession.webSocket !== webSocket) return
                val code = response?.code
                if (code == 401 || code == 403) {
                    endWithError(KEY_REFUSED_MESSAGE)
                    return
                }
                handleLiveDisconnect(
                    scope,
                    webSocket,
                    "${code ?: ""} ${t.message.orEmpty()}",
                    "Connexion vocale indisponible, passage en mode secours."
                )
            }
        }
    }

    private fun handleLiveDisconnect(
        scope: CoroutineScope,
        failedSocket: WebSocket,
        diagnosticReason: String,
        fallbackMessage: String
    ) {
        if (liveModelHealInProgress.get()) {
            // A self-heal reconnect is already in flight (e.g. triggered by onClosing just before onClosed).
            return
        }
        if (reconnectWithoutRecentSettings(scope, diagnosticReason) || resumeConversation(scope)) return

        val healer = modelSelfHealer
        if (!setupCompleted.get() &&
            healer != null &&
            SelfHealingModelResolver.isRecoverableModelError(diagnosticReason) &&
            liveModelHealAttempted.compareAndSet(false, true)
        ) {
            liveModelHealInProgress.set(true)
            scope.launch {
                try {
                    val healed = runCatching { healer.healAfterModelError(diagnosticReason) }.getOrDefault(false)
                    if (healed && active.get() && !fallbackMode.get() && this@GeminiLiveSession.webSocket === failedSocket) {
                        currentModelConfig = keyStore.getModelConfig()
                        openLiveSocket(scope)
                    } else {
                        activateFallback(fallbackMessage)
                    }
                } finally {
                    liveModelHealInProgress.set(false)
                }
            }
            return
        }
        activateFallback(fallbackMessage)
    }

    /** 1007 avant la fin de la connexion : un réglage n'est pas accepté, pas forcément le modèle. */
    private fun reconnectWithoutRecentSettings(scope: CoroutineScope, reason: String): Boolean {
        if (setupCompleted.get() || !reason.startsWith("1007")) return false
        if (!conversationTuning.compareAndSet(true, false)) return false
        resumptionHandle = null
        openLiveSocket(scope)
        return true
    }

    /** Une erreur affichée ferme aussi le micro : sinon il parlerait à une app qui ne répond plus. */
    private fun endWithError(message: String) {
        active.set(false)
        audioEngine.stop()
        _stateFlow.value = VoiceSessionState.ERROR
        emitEvent(VoiceUiEvent.SessionError(message))
    }

    private fun contextWithShownDraft(): ScreenContextSnapshot = shownDraft?.let {
        currentContext.copy(
            existingDraft = it.body,
            existingSubject = it.subject.orEmpty(),
            isReviewingDraft = true,
            pendingDoubts = it.doubts
        )
    } ?: currentContext

    /** Sans reprise possible côté Gemini, la nouvelle connexion doit connaître le brouillon et ce qui s'est dit. */
    private fun buildInstructionWithConversationSoFar(): String {
        val turns = synchronized(fallbackLock) { liveTranscriptTurns.toList() }
        return PromptBuilder.buildLiveSystemInstruction(contextWithShownDraft(), currentProfile, currentMemories) +
            PromptBuilder.buildConversationSoFar(turns)
    }

    /** Coupure en pleine conversation : on la reprend où elle en était, avec la même voix. */
    private fun resumeConversation(scope: CoroutineScope): Boolean {
        if (fallbackMode.get()) return false
        if (!setupCompleted.get() || resumeAttempts.incrementAndGet() > MAX_RESUME_ATTEMPTS) return false
        setupCompleted.set(false)
        audioEngine.flushPlayback()
        // La phrase coupée en route fait partie de ce que la nouvelle connexion doit savoir.
        snapshotCompletedLiveTurn()
        clearTranscriptBuffers()
        openLiveSocket(scope)
        return true
    }

    private fun handleRawServerMessage(
        scope: CoroutineScope,
        socket: WebSocket,
        rawJson: String
    ) {
        val events = LiveProtocolParser.parseServerMessage(rawJson)
        for (event in events) {
            if (!active.get()) return
            when (event) {
                LiveServerEvent.SetupComplete -> onLiveSetupComplete(socket)
                is LiveServerEvent.AudioChunk -> {
                    if (!isMutedFlow.value && !paused.get()) {
                        _stateFlow.value = VoiceSessionState.SPEAKING
                        audioEngine.enqueueOutputAudio(event.pcmBytes)
                    }
                }
                is LiveServerEvent.InputTranscript -> {
                    val combined = appendTranscriptFragment(userTranscriptBuffer, event.text)
                    if (combined.isNotEmpty()) {
                        hasSpokenSinceDoubt = true
                        emitEvent(VoiceUiEvent.TranscriptUser(combined))
                    }
                }
                is LiveServerEvent.OutputTranscript -> {
                    val combined = appendTranscriptFragment(assistantTranscriptBuffer, event.text)
                    if (combined.isNotEmpty()) {
                        emitEvent(VoiceUiEvent.TranscriptAssistant(combined))
                    }
                }
                is LiveServerEvent.ModelText -> {
                    if (assistantTranscriptBuffer.isEmpty()) {
                        val combined = appendTranscriptFragment(assistantTranscriptBuffer, event.text)
                        if (combined.isNotEmpty()) {
                            emitEvent(VoiceUiEvent.TranscriptAssistant(combined))
                        }
                    }
                }
                is LiveServerEvent.WebSearchQueries -> {
                    val query = event.queries.firstOrNull().orEmpty()
                    // Google cite souvent sa recherche avec sa réponse : elle est alors finie, et c'est à lui de parler.
                    val hasAlreadyAnswered = synchronized(assistantTranscriptBuffer) { assistantTranscriptBuffer.isNotEmpty() }
                    if (query.isNotBlank() && !hasAlreadyAnswered) {
                        emitEvent(VoiceUiEvent.WebVerificationStarted(query))
                    }
                }
                LiveServerEvent.Interrupted -> {
                    audioEngine.flushPlayback()
                    synchronized(assistantTranscriptBuffer) { assistantTranscriptBuffer.clear() }
                    _stateFlow.value = if (paused.get()) VoiceSessionState.PAUSED else VoiceSessionState.LISTENING
                }
                LiveServerEvent.TurnComplete -> {
                    snapshotCompletedLiveTurn()
                    clearTranscriptBuffers()
                    showWaitingState()
                }
                is LiveServerEvent.ToolCall -> {
                    _stateFlow.value = VoiceSessionState.THINKING
                    scope.launch {
                        val responses = executeToolCalls(event.calls).filterNot { it.id in cancelledToolCalls }
                        if (responses.isEmpty()) {
                            // Gemini a annulé sa demande (il a repris la parole) : répondre couperait la connexion.
                            if (active.get() && _stateFlow.value == VoiceSessionState.THINKING) showWaitingState()
                            return@launch
                        }
                        if (active.get() && !fallbackMode.get() && this@GeminiLiveSession.webSocket === socket) {
                            socket.send(LiveProtocolParser.buildToolResponse(responses))
                            if (responses.none(::needsSpokenReply)) showWaitingState()
                        }
                    }
                }
                is LiveServerEvent.ToolCallCancellation -> {
                    cancelledToolCalls.addAll(event.ids)
                    event.ids.forEach { runningProofreads[it]?.cancel() }
                }
                is LiveServerEvent.SessionResumption -> resumptionHandle = event.handle
                // Google prévient avant de couper : la reprise se fait quand la connexion se ferme vraiment.
                is LiveServerEvent.GoAway -> Unit
                is LiveServerEvent.ServerError -> {
                    activateFallback("Incident vocal temporaire, passage en mode secours.")
                }
            }
        }
    }

    /** Rien à dire ni à lire : il écoute, sauf si une vérification est encore en cours. */
    private fun showWaitingState() {
        _stateFlow.value = when {
            proofreadingCount.get() > 0 -> VoiceSessionState.THINKING
            paused.get() -> VoiceSessionState.PAUSED
            else -> VoiceSessionState.LISTENING
        }
    }

    private fun onLiveSetupComplete(socket: WebSocket) {
        if (!setupCompleted.compareAndSet(false, true)) return
        val started = ensureAudioCaptureStarted()
        if (started) {
            _stateFlow.value = if (paused.get()) VoiceSessionState.PAUSED else VoiceSessionState.LISTENING
        }

        while (true) {
            val queued = pendingTextTurns.poll() ?: break
            socket.send(LiveProtocolParser.buildClientTextTurn(queued, turnComplete = true))
        }
    }

    private fun ensureAudioCaptureStarted(): Boolean {
        return audioEngine.start(
            onAudioCaptured = { pcm16k ->
                if (!active.get() || paused.get()) return@start
                val isVoice = voiceActivity.isVoice(MediaAudioEngine.computeNormalizedRms(pcm16k))
                if (fallbackMode.get()) {
                    onFallbackAudioCaptured(pcm16k, isVoice)
                } else if (setupCompleted.get()) {
                    val ws = webSocket ?: return@start
                    ws.send(LiveProtocolParser.buildRealtimeAudioInput(pcm16k))
                }
            },
            onError = { errMsg ->
                if (active.get()) {
                    emitEvent(VoiceUiEvent.SessionError(errMsg))
                    _stateFlow.value = VoiceSessionState.ERROR
                }
            }
        )
    }

    private suspend fun executeToolCalls(calls: List<LiveFunctionCall>): List<LiveFunctionResponsePayload> {
        val responses = mutableListOf<LiveFunctionResponsePayload>()
        for (call in calls) {
            if (call.id in cancelledToolCalls) continue
            val resultObj = when (call.name) {
                LiveProtocolParser.TOOL_PROPOSE_DRAFT -> handleProposeDraftTool(call.id, call.args)
                LiveProtocolParser.TOOL_FINISH_DRAFT -> handleFinishDraftTool()
                LiveProtocolParser.TOOL_SAVE_PROFILE -> handleSaveProfileTool(call.args)
                LiveProtocolParser.TOOL_SEARCH_CONTACTS -> handleSearchContactsTool(call.args)
                LiveProtocolParser.TOOL_SAVE_MEMORY -> handleSaveMemoryTool(call.args)
                else -> buildJsonObject {
                    put("status", "unsupported")
                }
            }
            responses += LiveFunctionResponsePayload(
                id = call.id,
                name = call.name,
                response = resultObj
            )
        }
        return responses
    }

    private suspend fun handleProposeDraftTool(callId: String, args: JsonObject): JsonObject {
        val body = args.stringArg("body").trim()
        if (body.isBlank()) {
            return buildJsonObject {
                put("status", "error")
                put("message", "Le corps du message est vide.")
            }
        }
        val rawSubject = args.stringArg("subject").trim().takeIf { it.isNotBlank() }
        val subject = if (currentContext.hasEmptySubjectField || currentContext.kind == AppContextKind.STANDALONE) {
            rawSubject
        } else {
            null
        }
        val language = DraftLanguage.fromCode(args.stringArg("language"))
        val spokenSummary = args.stringArg("spoken_summary").trim().takeIf { it.isNotBlank() }

        val written = DraftMessage(
            id = UUID.randomUUID().toString(),
            subject = subject,
            body = body,
            language = language,
            spokenSummary = spokenSummary,
            targetPackage = currentContext.packageName.takeIf { it.isNotBlank() }
        )

        val requestNumber = latestDraftRequest.incrementAndGet()
        runningProofreads.values.forEach { it.cancel() }
        val draft = proofreadUnlessCancelled(callId, written)
        // Il a déjà demandé autre chose pendant la vérification : seul le dernier brouillon compte.
        if (draft == null || requestNumber != latestDraftRequest.get() || callId in cancelledToolCalls || !active.get()) {
            if (active.get() && proofreadingCount.get() == 0) emitEvent(VoiceUiEvent.ProofreadingCancelled)
            return buildJsonObject {
                put("status", "replaced_by_newer_draft")
                put("scheduling", "SILENT")
            }
        }

        runCatching { memoryRepository.saveRecentDraft(draft) }
        reviewableDraft = true
        shownDraft = draft
        draftShownAtNanos = System.nanoTime()
        hasInsistedOnDoubt = false
        // Avant de répondre à Gemini : sinon sa voix pourrait démarrer par-dessus la lecture.
        if (!isMutedFlow.value) setPaused(true)
        emitEvent(VoiceUiEvent.DraftProposed(draft))

        return buildJsonObject {
            put("status", "displayed_and_being_read_aloud")
            put("displayed_body", draft.body)
            draft.subject?.let { put("displayed_subject", it) }
            put("to_confirm_with_user", buildJsonArray {
                draft.doubts.forEach { add(JsonPrimitive(it)) }
            })
            put(
                "instruction",
                "Le téléphone lit ce texte puis lui demande si c'est bon ou s'il veut changer quelque chose. Ne dis rien, attends sa réponse."
            )
            put("scheduling", "SILENT")
        }
    }

    /** `null` si une demande plus récente ou Gemini lui-même a rendu cette vérification inutile. */
    private suspend fun proofreadUnlessCancelled(callId: String, written: DraftMessage): DraftMessage? = coroutineScope {
        val proofread = async { proofreadBeforeShowing(written) }
        runningProofreads[callId] = proofread
        try {
            proofread.await()
        } catch (cancelled: CancellationException) {
            ensureActive()
            null
        } finally {
            runningProofreads.remove(callId, proofread)
        }
    }

    private suspend fun proofreadBeforeShowing(draft: DraftMessage): DraftMessage {
        val reader = proofreader ?: return draft
        proofreadingCount.incrementAndGet()
        return try {
            if (reader.needsWebCheck(draft, currentProfile, currentMemories)) {
                emitEvent(VoiceUiEvent.ProofreadingStarted)
            }
            reader.proofread(draft, spokenByUserSoFar(), currentProfile, currentMemories)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            draft
        } finally {
            proofreadingCount.decrementAndGet()
        }
    }

    private fun spokenByUserSoFar(): String {
        val current = synchronized(userTranscriptBuffer) { userTranscriptBuffer.toString().trim() }
        return synchronized(fallbackLock) {
            (liveTranscriptTurns.filter { it.first == "user" }.map { it.second } + current)
                .filter { it.isNotBlank() }
                .joinToString("\n")
        }
    }

    /**
     * Pendant la lecture, le micro est en pause : une validation à ce moment-là ne vient pas de lui.
     * Juste après l'affichage, elle répond à la version d'avant : il n'a pas encore entendu celle-ci.
     */
    private fun handleFinishDraftTool(): JsonObject {
        val isJustShown = System.nanoTime() - draftShownAtNanos < MIN_NANOS_BEFORE_ACCEPT
        val accepted = reviewableDraft && !paused.get() && proofreadingCount.get() == 0 && !isJustShown
        val doubts = contextWithShownDraft().pendingDoubts
        if (accepted && doubts.isNotEmpty() && !hasAnsweredDoubt()) {
            if (!hasInsistedOnDoubt) {
                hasInsistedOnDoubt = true
                hasSpokenSinceDoubt = false
                insistedAtNanos = System.nanoTime()
            }
            return buildJsonObject {
                put("status", STATUS_DOUBT_PENDING)
                put("to_confirm_with_user", buildJsonArray { doubts.forEach { add(JsonPrimitive(it)) } })
                put(
                    "instruction",
                    "Pose-lui la question en une phrase très simple et attends sa réponse. Ensuite seulement : corrige avec " +
                        "`propose_draft`, ou rappelle `finish_draft` s'il veut garder le texte tel quel."
                )
            }
        }
        if (accepted) emitEvent(VoiceUiEvent.DraftAccepted)
        return buildJsonObject {
            put("status", if (accepted) "accepted" else "too_early")
            put("scheduling", "SILENT")
        }
    }

    /** Rappeler l'outil dans la foulée n'est pas une réponse : il faut que lui ait reparlé. */
    private fun hasAnsweredDoubt(): Boolean {
        if (!hasInsistedOnDoubt) return false
        val sinceQuestion = System.nanoTime() - insistedAtNanos
        return sinceQuestion > NANOS_TO_ANSWER_DOUBT || (hasSpokenSinceDoubt && sinceQuestion > MIN_NANOS_BEFORE_ACCEPT)
    }

    /** Après un brouillon ou une validation, le téléphone prend le relais ; un doute, lui, demande une question. */
    private fun needsSpokenReply(response: LiveFunctionResponsePayload): Boolean =
        response.name !in TOOLS_WITHOUT_REPLY ||
            (response.response["status"] as? JsonPrimitive)?.content == STATUS_DOUBT_PENDING

    private suspend fun handleSaveProfileTool(args: JsonObject): JsonObject {
        val firstName = args.stringArg("first_name").trim().take(60)
        val signature = args.stringArg("signature").trim().take(300)
        val phone = args.stringArg("phone").trim().take(40)
        val address = args.stringArg("address").trim().take(200)
        if (listOf(firstName, signature, phone, address).all { it.isBlank() }) {
            return buildJsonObject { put("status", "ignored") }
        }
        // On relit le profil enregistré : les réglages ont pu changer depuis le début de la conversation.
        val saved = runCatching { memoryRepository.getProfile() }.getOrDefault(currentProfile)
        val updated = saved.copy(
            firstName = firstName.ifBlank { saved.firstName },
            signature = signature.ifBlank { saved.signature },
            phone = phone.ifBlank { saved.phone },
            address = address.ifBlank { saved.address }
        )
        val isSaved = runCatching { memoryRepository.saveProfile(updated) }.isSuccess
        if (isSaved) currentProfile = updated
        return buildJsonObject { put("status", if (isSaved) "saved" else "error") }
    }

    private suspend fun handleSearchContactsTool(args: JsonObject): JsonObject {
        val query = args.stringArg("query").trim()
        if (query.isBlank()) {
            return buildJsonObject {
                put("contacts", buildJsonArray {})
            }
        }
        val matches = runCatching { contactsLookup.searchContacts(query, limit = 5) }
            .getOrDefault(emptyList())

        return buildJsonObject {
            put("contacts", buildJsonArray {
                matches.forEach { contact ->
                    add(buildJsonObject {
                        put("displayName", contact.displayName)
                        put("company", contact.company)
                        put("phoneNumbers", buildJsonArray {
                            contact.phoneNumbers.forEach { add(JsonPrimitive(it)) }
                        })
                        put("emails", buildJsonArray {
                            contact.emails.forEach { add(JsonPrimitive(it)) }
                        })
                    })
                }
            })
        }
    }

    private suspend fun handleSaveMemoryTool(args: JsonObject): JsonObject {
        val categoryRaw = args.stringArg("category").trim().uppercase()
        val label = args.stringArg("label").trim()
        val value = args.stringArg("value").trim()

        if (label.isBlank() || value.isBlank() ||
            AutoLearningEngine.isSensitiveMemoryText(label) ||
            AutoLearningEngine.isSensitiveMemoryText(value)
        ) {
            return buildJsonObject {
                put("status", "ignored")
            }
        }

        val category = MemoryCategory.entries.firstOrNull { it.name == categoryRaw }
            ?: MemoryCategory.OTHER
        val entry = MemoryEntry(
            id = UUID.randomUUID().toString(),
            category = category,
            label = label,
            value = value,
            isAutoLearned = true
        )
        runCatching { memoryRepository.upsertMemory(entry) }

        return buildJsonObject {
            put("status", "saved")
            put("category", category.name)
            put("label", label)
            put("value", value)
        }
    }

    private fun activateFallback(reason: String) {
        if (!active.get()) return
        if (!fallbackMode.compareAndSet(false, true)) return

        val oldSocket = webSocket
        webSocket = null
        runCatching { oldSocket?.close(1000, "Bascule mode secours") }
        audioEngine.flushPlayback()

        // Transfer all Live transcript turns into REST fallback history so context is never lost.
        snapshotCompletedLiveTurn()
        seedFallbackHistoryFromLiveTranscripts()

        emitEvent(VoiceUiEvent.ConnectionFallback(reason))
        val started = ensureAudioCaptureStarted()
        if (started) {
            _stateFlow.value = if (paused.get()) VoiceSessionState.PAUSED else VoiceSessionState.LISTENING
        }

        while (true) {
            val queued = pendingTextTurns.poll() ?: break
            sessionScope?.launch {
                processFallbackTextTurn(queued)
            }
        }
    }

    private fun onFallbackAudioCaptured(pcm16k: ByteArray, isVoice: Boolean) {
        if (fallbackProcessingTurn.get() || paused.get()) return

        val now = System.currentTimeMillis()
        var completedUtterance: ByteArray? = null

        synchronized(fallbackLock) {
            if (isVoice) {
                if (!fallbackSpeechActive) {
                    fallbackSpeechActive = true
                    fallbackSpeechStartMs = now
                    fallbackVadBuffer.reset()
                }
                fallbackLastSpeechMs = now
                fallbackVadBuffer.write(pcm16k)
            } else if (fallbackSpeechActive) {
                fallbackVadBuffer.write(pcm16k)
            }

            if (fallbackSpeechActive) {
                val silentFor = now - fallbackLastSpeechMs
                val totalDuration = now - fallbackSpeechStartMs
                if (shouldFlushFallbackUtterance(
                        isAboveSpeechThreshold = isVoice,
                        silentDurationMs = silentFor,
                        totalDurationMs = totalDuration,
                        bufferedBytes = fallbackVadBuffer.size()
                    )
                ) {
                    completedUtterance = fallbackVadBuffer.toByteArray()
                    fallbackVadBuffer.reset()
                    fallbackSpeechActive = false
                }
            }
        }

        val audioTurn = completedUtterance ?: return
        if (audioTurn.size < MIN_FALLBACK_AUDIO_BYTES) return

        sessionScope?.launch {
            processFallbackAudioTurn(audioTurn)
        }
    }

    private suspend fun processFallbackAudioTurn(pcm16kBytes: ByteArray) {
        if (!active.get() || !fallbackProcessingTurn.compareAndSet(false, true)) return
        try {
            _stateFlow.value = VoiceSessionState.THINKING
            val wavBytes = WavEncoder.pcm16kToWav(pcm16kBytes)
            val base64Wav = Base64.getEncoder().encodeToString(wavBytes)
            val userContent = buildJsonObject {
                put("role", "user")
                put("parts", buildJsonArray {
                    add(buildJsonObject {
                        put("inlineData", buildJsonObject {
                            put("mimeType", "audio/wav")
                            put("data", base64Wav)
                        })
                    })
                    add(buildJsonObject {
                        put("text", "Réponds à ce message vocal de l'utilisateur.")
                    })
                })
            }
            runFallbackGenerateContentTurn(userContent)
        } finally {
            fallbackProcessingTurn.set(false)
            if (active.get()) {
                _stateFlow.value = if (paused.get()) VoiceSessionState.PAUSED else VoiceSessionState.LISTENING
            }
        }
    }

    private suspend fun processFallbackTextTurn(text: String) {
        if (!active.get() || !fallbackProcessingTurn.compareAndSet(false, true)) return
        try {
            _stateFlow.value = VoiceSessionState.THINKING
            val userContent = buildJsonObject {
                put("role", "user")
                put("parts", buildJsonArray {
                    add(buildJsonObject {
                        put("text", text)
                    })
                })
            }
            runFallbackGenerateContentTurn(userContent)
        } finally {
            fallbackProcessingTurn.set(false)
            if (active.get()) {
                _stateFlow.value = if (paused.get()) VoiceSessionState.PAUSED else VoiceSessionState.LISTENING
            }
        }
    }

    private suspend fun runFallbackGenerateContentTurn(userContent: JsonObject) {
        hasSpokenSinceDoubt = true
        val systemPrompt = PromptBuilder.buildFallbackConversationPrompt(
            context = contextWithShownDraft(),
            profile = currentProfile,
            memories = currentMemories
        )

        synchronized(fallbackLock) {
            fallbackHistory.add(userContent)
            trimFallbackHistorySafely(fallbackHistory, maxEntries = 16)
        }

        // Un même tour finit avec le modèle qui l'a commencé : ses appels d'outils portent sa signature.
        var isOnBackupModel = false
        repeat(3) {
            if (!active.get()) return
            val contents = synchronized(fallbackLock) {
                buildJsonArray { fallbackHistory.forEach { add(it) } }
            }
            var backupReply: WebReply? = null
            suspend fun askBackup(): WebReply =
                askRest(GeminiModelConfig.BACKUP_FAST_MODEL, systemPrompt, contents, RestTools.FUNCTIONS_ONLY)
                    .also { backupReply = it }

            val reply = if (isOnBackupModel) {
                askBackup()
            } else {
                firstGoodReply(BACKUP_AFTER_MS, main = { askMainRestModel(systemPrompt, contents) }, backup = ::askBackup)
            }
            isOnBackupModel = reply === backupReply

            if (GeminiRestExpressClient.isKeyRefusal(reply.code, reply.body)) {
                endWithError(KEY_REFUSED_MESSAGE)
                return
            }
            if (!reply.isSuccess) {
                endWithError(
                    when (reply.code) {
                        0 -> "Pas de connexion internet pour le moment. Réessaie dès que le réseau revient."
                        429 -> "J'ai trop travaillé d'un coup. Attends une minute, puis réessaie."
                        else -> "Je n'arrive pas à répondre pour le moment. Réessaie dans une minute."
                    }
                )
                return
            }

            val parsed = parseFallbackRestCandidate(reply.body)
                ?.takeIf { it.text.isNotBlank() || it.functionCalls.isNotEmpty() }
            if (parsed == null) {
                // Réponse vide : sans un mot, il croirait que l'app est bloquée.
                emitEvent(VoiceUiEvent.TranscriptAssistant("Je n'ai pas bien compris. Tu peux répéter ?"))
                return
            }
            synchronized(fallbackLock) {
                fallbackHistory.add(parsed.modelContent)
            }

            val text = parsed.text.trim()
            if (text.isNotEmpty()) {
                emitEvent(VoiceUiEvent.TranscriptAssistant(text))
            }

            if (parsed.functionCalls.isEmpty()) {
                return
            }

            val toolResults = executeToolCalls(parsed.functionCalls)
            val functionResponseContent = buildJsonObject {
                put("role", "user")
                put("parts", buildJsonArray {
                    toolResults.forEach { res ->
                        add(buildJsonObject {
                            put("functionResponse", buildJsonObject {
                                if (res.id.isNotBlank()) {
                                    put("id", res.id)
                                }
                                put("name", res.name)
                                put("response", res.response)
                            })
                        })
                    }
                })
            }
            synchronized(fallbackLock) {
                fallbackHistory.add(functionResponseContent)
            }
            // Le téléphone prend le relais (lecture ou collage) : rien à ajouter tant qu'il n'a pas parlé.
            if (toolResults.none(::needsSpokenReply)) return
        }
    }

    private enum class RestTools { SEARCH_WITH_SERVER_FLAG, SEARCH, FUNCTIONS_ONLY }

    /** Si Google a retiré ou renommé le modèle, on en trouve un autre et on recommence une fois. */
    private suspend fun askMainRestModel(systemPrompt: String, contents: JsonArray): WebReply {
        val reply = askWithBestTools(systemPrompt, contents)
        val isModelRefused = (reply.code == 400 || reply.code == 404) &&
            !GeminiRestExpressClient.isKeyRefusal(reply.code, reply.body)
        if (!isModelRefused || modelSelfHealer?.healAfterModelError("${reply.code} ${reply.body}") != true) return reply
        currentModelConfig = keyStore.getModelConfig()
        restTools = RestTools.SEARCH_WITH_SERVER_FLAG
        return askWithBestTools(systemPrompt, contents)
    }

    /** Recherche refusée par le modèle (400) ou par une clé gratuite (429) : on descend d'un cran. */
    private suspend fun askWithBestTools(systemPrompt: String, contents: JsonArray): WebReply {
        val model = currentModelConfig.fastModel.trim().removePrefix("models/")
            .ifBlank { GeminiModelConfig.DEFAULT_FAST_MODEL }
        if (SearchAllowance.isRefused) restTools = RestTools.FUNCTIONS_ONLY
        while (true) {
            val attempted = restTools
            val reply = askRest(model, systemPrompt, contents, attempted)
            if (attempted == RestTools.FUNCTIONS_ONLY) return reply
            restTools = when {
                reply.code == 429 -> RestTools.FUNCTIONS_ONLY
                reply.code == 400 && !GeminiRestExpressClient.isKeyRefusal(reply.code, reply.body) ->
                    RestTools.entries[attempted.ordinal + 1]
                else -> return reply
            }
        }
    }

    private suspend fun askRest(
        model: String,
        systemPrompt: String,
        contents: JsonArray,
        tools: RestTools
    ): WebReply {
        val payload = buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray { add(buildJsonObject { put("text", systemPrompt) }) })
            })
            put("contents", contents)
            if (tools == RestTools.FUNCTIONS_ONLY) {
                put("tools", LiveProtocolParser.buildFunctionDeclarationsOnlyToolsJsonArray())
            } else {
                put("tools", LiveProtocolParser.buildLiveToolsJsonArray())
            }
            if (tools == RestTools.SEARCH_WITH_SERVER_FLAG) {
                put("toolConfig", buildJsonObject { put("includeServerSideToolInvocations", true) })
            }
        }
        return restClient.postToGemini(GeminiEndpoints.generateContent(model), currentApiKey, payload)
    }

    private data class FallbackParsedCandidate(
        val modelContent: JsonObject,
        val text: String,
        val functionCalls: List<LiveFunctionCall>
    )

    private fun parseFallbackRestCandidate(rawJson: String): FallbackParsedCandidate? {
        val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
            ?: return null
        val candidates = root["candidates"] as? JsonArray ?: return null
        val first = candidates.firstOrNull() as? JsonObject ?: return null
        val content = first["content"] as? JsonObject ?: return null
        val parts = content["parts"] as? JsonArray ?: return null

        val textBuilder = StringBuilder()
        val calls = mutableListOf<LiveFunctionCall>()

        parts.forEach { el ->
            val part = el as? JsonObject ?: return@forEach
            val isThought = (part["thought"] as? JsonPrimitive)?.booleanOrNull == true
            if (!isThought) {
                val txt = (part["text"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (!txt.isNullOrBlank()) {
                    if (textBuilder.isNotEmpty()) textBuilder.append(' ')
                    textBuilder.append(txt.trim())
                }
            }
            val fc = part["functionCall"] as? JsonObject
            if (fc != null) {
                val id = (fc["id"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
                val name = (fc["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if (!name.isNullOrBlank()) {
                    val args = (fc["args"] as? JsonObject) ?: buildJsonObject {}
                    calls += LiveFunctionCall(id = id, name = name, args = args)
                }
            }
        }

        return FallbackParsedCandidate(
            modelContent = content,
            text = textBuilder.toString(),
            functionCalls = calls
        )
    }

    private fun appendTranscriptFragment(buffer: StringBuilder, fragment: String): String {
        return synchronized(buffer) {
            val current = buffer.toString()
            when {
                current.isEmpty() -> buffer.append(fragment)
                fragment.startsWith(current) -> {
                    buffer.clear()
                    buffer.append(fragment)
                }
                else -> buffer.append(fragment)
            }
            buffer.toString().trim()
        }
    }

    private fun snapshotCompletedLiveTurn() {
        val userText = synchronized(userTranscriptBuffer) { userTranscriptBuffer.toString().trim() }
        val assistantText = synchronized(assistantTranscriptBuffer) { assistantTranscriptBuffer.toString().trim() }
        synchronized(fallbackLock) {
            if (userText.isNotBlank()) {
                liveTranscriptTurns.add("user" to userText)
            }
            if (assistantText.isNotBlank()) {
                liveTranscriptTurns.add("model" to assistantText)
            }
            while (liveTranscriptTurns.size > 12) {
                liveTranscriptTurns.removeAt(0)
            }
        }
    }

    private fun seedFallbackHistoryFromLiveTranscripts() {
        synchronized(fallbackLock) {
            if (fallbackHistory.isNotEmpty() || liveTranscriptTurns.isEmpty()) return
            for ((role, text) in liveTranscriptTurns) {
                fallbackHistory.add(
                    buildJsonObject {
                        put("role", role)
                        put("parts", buildJsonArray {
                            add(buildJsonObject {
                                put("text", text)
                            })
                        })
                    }
                )
            }
            trimFallbackHistorySafely(fallbackHistory, maxEntries = 14)
        }
    }

    private fun clearTranscriptBuffers() {
        synchronized(userTranscriptBuffer) { userTranscriptBuffer.clear() }
        synchronized(assistantTranscriptBuffer) { assistantTranscriptBuffer.clear() }
    }

    private fun resetFallbackState() {
        synchronized(fallbackLock) {
            fallbackHistory.clear()
            liveTranscriptTurns.clear()
            fallbackVadBuffer.reset()
            fallbackSpeechActive = false
            fallbackLastSpeechMs = 0L
            fallbackSpeechStartMs = 0L
        }
        fallbackProcessingTurn.set(false)
    }

    private fun emitEvent(event: VoiceUiEvent) {
        _eventsFlow.tryEmit(event)
    }

    private fun JsonObject.stringArg(key: String): String {
        return (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    }

    companion object {
        private const val MAX_RESUME_ATTEMPTS = 5
        private const val MIN_NANOS_BEFORE_ACCEPT = 1_500_000_000L
        private const val NANOS_TO_ANSWER_DOUBT = 6_000_000_000L
        private const val BACKUP_AFTER_MS = 6_000L
        private const val STATUS_DOUBT_PENDING = "doubt_pending"
        private const val KEY_REFUSED_MESSAGE =
            "Ma clé ne marche plus, je ne peux pas t'aider pour le moment. Demande de l'aide pour la remettre."
        private val TOOLS_WITHOUT_REPLY =
            setOf(LiveProtocolParser.TOOL_PROPOSE_DRAFT, LiveProtocolParser.TOOL_FINISH_DRAFT)
        private val json = Json { ignoreUnknownKeys = true }

        internal const val FALLBACK_SILENCE_STOP_MS = 1_400L
        internal const val FALLBACK_MAX_UTTERANCE_MS = 45_000L
        internal const val FALLBACK_MAX_AUDIO_BYTES = 16_000 * 2 * 46 // ~46 s @ 16kHz 16-bit mono
        private const val MIN_FALLBACK_AUDIO_BYTES = 16_000 // ~0.5s @ 16kHz 16-bit mono

        internal fun shouldFlushFallbackUtterance(
            isAboveSpeechThreshold: Boolean,
            silentDurationMs: Long,
            totalDurationMs: Long,
            bufferedBytes: Int
        ): Boolean {
            if (totalDurationMs >= FALLBACK_MAX_UTTERANCE_MS) return true
            if (bufferedBytes >= FALLBACK_MAX_AUDIO_BYTES) return true
            return !isAboveSpeechThreshold && silentDurationMs >= FALLBACK_SILENCE_STOP_MS
        }

        internal fun trimFallbackHistorySafely(history: MutableList<JsonObject>, maxEntries: Int) {
            while (history.size > maxEntries) {
                history.removeAt(0)
            }
            while (history.isNotEmpty() && !isPlainUserTurn(history.first())) {
                history.removeAt(0)
            }
        }

        private fun isPlainUserTurn(content: JsonObject): Boolean {
            val role = (content["role"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (role != "user") return false
            val parts = content["parts"] as? JsonArray ?: return false
            return parts.none { part -> (part as? JsonObject)?.containsKey("functionResponse") == true }
        }

        private fun defaultOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS) // Required for persistent WebSockets
                .writeTimeout(15, TimeUnit.SECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build()
        }
    }
}
