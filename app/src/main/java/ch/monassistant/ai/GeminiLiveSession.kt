package ch.monassistant.ai

import ch.monassistant.audio.MediaAudioEngine
import ch.monassistant.core.contracts.ContactsLookup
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Real-time Gemini Live API session (BidiGenerateContent WebSocket) with local tool handling
 * (`propose_draft`, `search_contacts`, `save_memory`) + Google Search grounding, plus automatic
 * resilient fallback to Gemini REST generateContent if WebSocket fails or drops.
 */
class GeminiLiveSession(
    private val keyStore: SecureKeyStore,
    private val contactsLookup: ContactsLookup,
    private val memoryRepository: MemoryRepository,
    private val audioEngine: MediaAudioEngine = MediaAudioEngine(),
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
    private val modelSelfHealer: ModelSelfHealer? = null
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

    private val restClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .readTimeout(35, TimeUnit.SECONDS)
            .writeTimeout(35, TimeUnit.SECONDS)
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
                    "Clé API Gemini manquante. Ouvre les réglages pour la configurer."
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
        pendingTextTurns.clear()
        clearTranscriptBuffers()
        resetFallbackState()

        audioEngine.setMuted(startMuted)
        audioEngine.setPaused(false)
        _stateFlow.value = VoiceSessionState.CONNECTING

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        sessionScope = scope

        val wsRequest = Request.Builder()
            .url(LIVE_WS_ENDPOINT)
            .header("x-goog-api-key", apiKey)
            .build()

        webSocket = httpClient.newWebSocket(wsRequest, createWebSocketListener(scope))
    }

    override fun sendTextTurn(text: String) {
        val clean = text.trim()
        if (clean.isBlank() || !active.get()) return

        emitEvent(VoiceUiEvent.TranscriptUser(clean))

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
        this.paused.set(paused)
        audioEngine.setPaused(paused)
        if (paused) {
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
            if (_stateFlow.value == VoiceSessionState.PAUSED) {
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
                val systemPrompt = PromptBuilder.buildLiveSystemInstruction(
                    context = currentContext,
                    profile = currentProfile,
                    memories = currentMemories
                )
                val setupJson = LiveProtocolParser.buildSetupMessage(
                    model = currentModelConfig.liveModel,
                    voiceName = currentProfile.preferredVoiceName.ifBlank { currentModelConfig.voiceName },
                    systemInstruction = systemPrompt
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
                if (active.get() && code != 1000 && this@GeminiLiveSession.webSocket === webSocket) {
                    handleLiveDisconnect(scope, webSocket, "$code $reason", "Connexion vocale interrompue, passage en mode secours.")
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (active.get() && code != 1000 && this@GeminiLiveSession.webSocket === webSocket) {
                    handleLiveDisconnect(scope, webSocket, "$code $reason", "Connexion vocale fermée, passage en mode secours.")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!active.get() || this@GeminiLiveSession.webSocket !== webSocket) return
                val code = response?.code
                if (code == 401 || code == 403) {
                    active.set(false)
                    audioEngine.stop()
                    _stateFlow.value = VoiceSessionState.ERROR
                    emitEvent(
                        VoiceUiEvent.SessionError("Clé API Gemini refusée. Vérifie la clé dans les réglages.")
                    )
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
                        val wsRequest = Request.Builder()
                            .url(LIVE_WS_ENDPOINT)
                            .header("x-goog-api-key", currentApiKey)
                            .build()
                        this@GeminiLiveSession.webSocket = httpClient.newWebSocket(wsRequest, createWebSocketListener(scope))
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
                    if (query.isNotBlank()) {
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
                    _stateFlow.value = if (paused.get()) VoiceSessionState.PAUSED else VoiceSessionState.LISTENING
                }
                is LiveServerEvent.ToolCall -> {
                    _stateFlow.value = VoiceSessionState.THINKING
                    scope.launch {
                        val responses = executeToolCalls(event.calls)
                        if (active.get() && !fallbackMode.get() && this@GeminiLiveSession.webSocket === socket) {
                            socket.send(LiveProtocolParser.buildToolResponse(responses))
                        }
                    }
                }
                is LiveServerEvent.ToolCallCancellation -> Unit
                is LiveServerEvent.GoAway -> {
                    // Server asked to wind down; fallback keeps Dad uninterrupted once socket closes
                    activateFallback("Relais automatique vers le mode secours pour continuer sans coupure.")
                }
                is LiveServerEvent.ServerError -> {
                    activateFallback("Incident vocal temporaire, passage en mode secours.")
                }
            }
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
                if (fallbackMode.get()) {
                    onFallbackAudioCaptured(pcm16k)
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
            val resultObj = when (call.name) {
                LiveProtocolParser.TOOL_PROPOSE_DRAFT -> handleProposeDraftTool(call.args)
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

    private suspend fun handleProposeDraftTool(args: JsonObject): JsonObject {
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

        val draft = DraftMessage(
            id = UUID.randomUUID().toString(),
            subject = subject,
            body = body,
            language = language,
            spokenSummary = spokenSummary,
            targetPackage = currentContext.packageName.takeIf { it.isNotBlank() }
        )

        runCatching { memoryRepository.saveRecentDraft(draft) }
        emitEvent(VoiceUiEvent.DraftProposed(draft))

        return buildJsonObject {
            put("status", "proposed")
            put("draft_id", draft.id)
        }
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

    private fun onFallbackAudioCaptured(pcm16k: ByteArray) {
        if (fallbackProcessingTurn.get() || paused.get()) return

        val level = MediaAudioEngine.computeNormalizedRms(pcm16k)
        val now = System.currentTimeMillis()
        var completedUtterance: ByteArray? = null

        synchronized(fallbackLock) {
            if (level >= FALLBACK_SPEECH_THRESHOLD) {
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
                        isAboveSpeechThreshold = level >= FALLBACK_SPEECH_THRESHOLD,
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
        var modelId = currentModelConfig.fastModel.trim().removePrefix("models/")
            .ifBlank { GeminiModelConfig.DEFAULT_FAST_MODEL }
        var url = "https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent"
        val systemPrompt = PromptBuilder.buildFallbackConversationPrompt(
            context = currentContext,
            profile = currentProfile,
            memories = currentMemories
        )

        synchronized(fallbackLock) {
            fallbackHistory.add(userContent)
            trimFallbackHistorySafely(fallbackHistory, maxEntries = 16)
        }

        var includeGoogleSearch = true
        var restHealAttempted = false
        repeat(3) {
            if (!active.get()) return
            val contentsSnapshot = synchronized(fallbackLock) {
                buildJsonArray { fallbackHistory.forEach { add(it) } }
            }

            var responseJson = executeFallbackRestCall(
                url = url,
                systemPrompt = systemPrompt,
                contentsSnapshot = contentsSnapshot,
                includeGoogleSearch = includeGoogleSearch
            ).let { result ->
                if (result.httpCode == 400 && includeGoogleSearch) {
                    // Some Gemini Flash endpoints reject combining googleSearch + functionDeclarations;
                    // retry seamlessly with functionDeclarations alone.
                    includeGoogleSearch = false
                    executeFallbackRestCall(
                        url = url,
                        systemPrompt = systemPrompt,
                        contentsSnapshot = contentsSnapshot,
                        includeGoogleSearch = false
                    )
                } else {
                    result
                }
            }

            // Self-heal REST fallback model automatically if Google deprecates or renames fastModel.
            if (!responseJson.isSuccess &&
                !responseJson.networkError &&
                !restHealAttempted &&
                (responseJson.httpCode == 404 || responseJson.httpCode == 400) &&
                modelSelfHealer != null
            ) {
                restHealAttempted = true
                val healed = runCatching {
                    modelSelfHealer?.healAfterModelError("${responseJson.httpCode} ${responseJson.body}") ?: false
                }.getOrDefault(false)
                if (healed) {
                    currentModelConfig = keyStore.getModelConfig()
                    modelId = currentModelConfig.fastModel.trim().removePrefix("models/")
                        .ifBlank { GeminiModelConfig.DEFAULT_FAST_MODEL }
                    url = "https://generativelanguage.googleapis.com/v1beta/models/$modelId:generateContent"
                    responseJson = executeFallbackRestCall(
                        url = url,
                        systemPrompt = systemPrompt,
                        contentsSnapshot = contentsSnapshot,
                        includeGoogleSearch = includeGoogleSearch
                    )
                }
            }

            if (responseJson.networkError) {
                emitEvent(
                    VoiceUiEvent.SessionError(
                        "Pas de connexion internet pour le moment. Réessaie dès que le réseau revient."
                    )
                )
                return
            }
            if (!responseJson.isSuccess) {
                emitEvent(
                    VoiceUiEvent.SessionError(
                        "Le serveur Gemini est temporairement indisponible (${responseJson.httpCode})."
                    )
                )
                return
            }

            val parsed = parseFallbackRestCandidate(responseJson.body) ?: return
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
        }
    }

    private data class RestCallResult(
        val isSuccess: Boolean,
        val httpCode: Int = 0,
        val body: String = "",
        val networkError: Boolean = false
    )

    private fun executeFallbackRestCall(
        url: String,
        systemPrompt: String,
        contentsSnapshot: JsonArray,
        includeGoogleSearch: Boolean
    ): RestCallResult {
        val requestBody = buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray {
                    add(buildJsonObject {
                        put("text", systemPrompt)
                    })
                })
            })
            put("contents", contentsSnapshot)
            if (includeGoogleSearch) {
                put("tools", LiveProtocolParser.buildLiveToolsJsonArray())
                put("toolConfig", buildJsonObject {
                    put("includeServerSideToolInvocations", true)
                })
            } else {
                put("tools", LiveProtocolParser.buildFunctionDeclarationsOnlyToolsJsonArray())
            }
        }

        val request = Request.Builder()
            .url(url)
            .post(requestBody.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("x-goog-api-key", currentApiKey)
            .build()

        return try {
            restClient.newCall(request).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                RestCallResult(isSuccess = resp.isSuccessful, httpCode = resp.code, body = raw)
            }
        } catch (_: IOException) {
            RestCallResult(isSuccess = false, networkError = true)
        }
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
        private const val LIVE_WS_ENDPOINT =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        internal const val FALLBACK_SPEECH_THRESHOLD = 0.18f
        internal const val FALLBACK_SILENCE_STOP_MS = 1_400L
        internal const val FALLBACK_MAX_UTTERANCE_MS = 15_000L
        internal const val FALLBACK_MAX_AUDIO_BYTES = 16_000 * 2 * 16 // ~16s @ 16kHz 16-bit mono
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
