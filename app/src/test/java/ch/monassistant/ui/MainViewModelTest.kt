package ch.monassistant.ui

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
import ch.monassistant.core.model.DraftCheck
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var keyStore: FakeSecureKeyStore
    private lateinit var memoryRepo: FakeMemoryRepository
    private lateinit var keyValidator: FakeGeminiKeyValidator
    private lateinit var karaokeReader: FakeKaraokeReader
    private lateinit var liveSession: FakeLiveAssistantSession
    private lateinit var screenProvider: FakeScreenContextProvider
    private lateinit var expressClient: FakeExpressClient
    private lateinit var modelSelfHealer: FakeModelSelfHealer
    private lateinit var autoLearner: FakeAutoLearner

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        keyStore = FakeSecureKeyStore(initialKey = "AIzaTestKey123")
        memoryRepo = FakeMemoryRepository()
        keyValidator = FakeGeminiKeyValidator()
        karaokeReader = FakeKaraokeReader()
        liveSession = FakeLiveAssistantSession()
        screenProvider = FakeScreenContextProvider()
        expressClient = FakeExpressClient()
        modelSelfHealer = FakeModelSelfHealer()
        autoLearner = FakeAutoLearner()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(): MainViewModel {
        return MainViewModel(
            keyStore = keyStore,
            memoryRepository = memoryRepo,
            keyValidator = keyValidator,
            karaokeReader = karaokeReader,
            liveSessionFactory = { liveSession },
            screenProviderResolver = { screenProvider },
            expressClient = expressClient,
            modelSelfHealer = modelSelfHealer,
            autoLearner = autoLearner
        )
    }

    @Test
    fun `routing transitions cleanly from setup to onboarding to main`() = runTest {
        val vm = createViewModel()
        advanceUntilIdle()

        assertEquals(AppRoute.ENZO_SETUP, vm.uiState.value.route)

        vm.completeEnzoSetup()
        advanceUntilIdle()
        assertEquals(AppRoute.DAD_ONBOARDING, vm.uiState.value.route)
        assertTrue(vm.uiState.value.profile.enzoSetupCompleted)

        vm.completeDadOnboarding(firstName = "Carlos", signature = "Cordialement,\nCarlos")
        advanceUntilIdle()
        assertEquals(AppRoute.ASSISTANT_MAIN, vm.uiState.value.route)
        assertTrue(vm.uiState.value.profile.dadOnboardingCompleted)
        assertEquals("Carlos", vm.uiState.value.profile.firstName)
        assertEquals("Cordialement,\nCarlos", vm.uiState.value.profile.signature)

        vm.resetDadOnboarding()
        advanceUntilIdle()
        assertEquals(AppRoute.DAD_ONBOARDING, vm.uiState.value.route)
        assertFalse(vm.uiState.value.profile.dadOnboardingCompleted)
    }

    @Test
    fun `sound on triggers auto-karaoke and saves draft when DraftProposed`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(
                firstName = "Carlos",
                enzoSetupCompleted = true,
                dadOnboardingCompleted = true,
                preferredSpeechRate = 0.92f
            )
        )
        val vm = createViewModel()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isSoundEnabled)
        vm.startVoiceSession()
        advanceUntilIdle()

        assertFalse(liveSession.lastStartMuted == true)

        val draft = DraftMessage(
            id = "draft-1",
            subject = "Devis Immeuble Henry-Moussard",
            body = "Bonjour Madame, je passerai mardi matin pour vérifier la façade.",
            language = DraftLanguage.FRENCH
        )
        liveSession.emitEvent(VoiceUiEvent.DraftProposed(draft))
        advanceUntilIdle()

        assertEquals(AssistantScreenMode.DRAFT_REVIEW, vm.uiState.value.assistantMode)
        assertEquals(draft, vm.uiState.value.currentDraft)
        assertEquals(1, karaokeReader.speakCalls.size)
        assertEquals(MainViewModel.buildDraftSpokenText(draft), karaokeReader.speakCalls.first().text)
        assertTrue(karaokeReader.speakCalls.first().text.contains("Objet : Devis Immeuble Henry-Moussard"))
        assertEquals(0.92f, karaokeReader.speakCalls.first().rate, 0.001f)
        assertEquals(1, vm.uiState.value.recentDrafts.size)
        // Le micro ne doit jamais entendre la lecture, mais la conversation reste ouverte.
        assertEquals(VoiceSessionState.PAUSED, liveSession.stateFlow.value)
        assertEquals(ReviewPhase.READING, vm.uiState.value.reviewPhase)
    }

    @Test
    fun `muted mode never triggers auto-karaoke on DraftProposed unless user taps read aloud`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(
                enzoSetupCompleted = true,
                dadOnboardingCompleted = true
            )
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.setSoundEnabled(false)
        assertFalse(vm.uiState.value.isSoundEnabled)

        vm.startVoiceSession()
        advanceUntilIdle()
        assertEquals(true, liveSession.lastStartMuted)

        val draft = DraftMessage(
            id = "draft-muted",
            body = "Bonjour, merci pour votre message. Je vous confirme le rendez-vous.",
            language = DraftLanguage.FRENCH
        )
        liveSession.emitEvent(VoiceUiEvent.DraftProposed(draft))
        advanceUntilIdle()

        assertEquals(AssistantScreenMode.DRAFT_REVIEW, vm.uiState.value.assistantMode)
        assertEquals(0, karaokeReader.speakCalls.size)

        // Manual tap on "Lire à voix haute" works even while muted
        vm.toggleKaraokePlayback()
        advanceUntilIdle()
        assertEquals(1, karaokeReader.speakCalls.size)
        assertTrue(vm.uiState.value.karaokeState.isSpeaking)

        // Tapping again ("Arrêter") stops playback
        vm.toggleKaraokePlayback()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.karaokeState.isSpeaking)
    }

    @Test
    fun `muting mid-playback immediately stops karaoke and mutes live session`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.startVoiceSession()
        advanceUntilIdle()
        karaokeReader.speak("Lecture en cours", DraftLanguage.FRENCH, 0.94f)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.karaokeState.isSpeaking)

        vm.toggleSound()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isSoundEnabled)
        assertTrue(liveSession.isMutedFlow.value)
        assertFalse(vm.uiState.value.karaokeState.isSpeaking)
    }

    @Test
    fun `demo opens karaoke review without api key and is never saved`() = runTest {
        keyStore = FakeSecureKeyStore(initialKey = "")
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        val vm = createViewModel()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.hasSavedApiKey)

        vm.setShowHiddenSettings(true)
        vm.loadDemoDraft()
        advanceUntilIdle()

        val state = vm.uiState.value
        assertFalse(state.showHiddenSettings)
        assertEquals(AssistantScreenMode.DRAFT_REVIEW, state.assistantMode)
        assertTrue(state.currentDraft?.subject.orEmpty().contains("Henry-Moussard"))
        assertEquals(
            MainViewModel.buildDraftSpokenText(state.currentDraft!!),
            karaokeReader.speakCalls.single().text
        )
        assertTrue(state.recentDrafts.isEmpty())
    }

    @Test
    fun `demo stays silent when sound is off`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        val vm = createViewModel()
        advanceUntilIdle()
        vm.setSoundEnabled(false)

        vm.loadDemoDraft()
        advanceUntilIdle()

        assertEquals(AssistantScreenMode.DRAFT_REVIEW, vm.uiState.value.assistantMode)
        assertEquals(0, karaokeReader.speakCalls.size)
    }

    @Test
    fun `insertCurrentDraft inserts subject and body and requests finish to target app`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        val context = ScreenContextSnapshot(
            packageName = "com.google.android.gm",
            appLabel = "Gmail",
            kind = AppContextKind.EMAIL_NEW,
            hasEmptySubjectField = true,
            capturedAtMs = 1000L
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onLaunchIntent(LaunchIntents.MODE_LIVE_CONTEXT, autoStart = false, explicitSnapshot = context)
        vm.startVoiceSession()
        advanceUntilIdle()

        val draft = DraftMessage(
            id = "d-insert",
            subject = "Intervention mardi",
            body = "Bonjour, je serai sur place à 9h00.",
            language = DraftLanguage.FRENCH
        )
        liveSession.emitEvent(VoiceUiEvent.DraftProposed(draft))
        advanceUntilIdle()

        vm.insertCurrentDraft()
        advanceUntilIdle()

        assertEquals("Intervention mardi", screenProvider.lastInsertedSubject)
        assertEquals("Bonjour, je serai sur place à 9h00.", screenProvider.lastInsertedBody)
        assertTrue(vm.uiState.value.shouldFinishToTargetApp)
    }

    @Test
    fun `modifyDraftByVoice opens a session on the displayed draft when none is alive`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.startVoiceSession()
        advanceUntilIdle()
        val draft = DraftMessage(
            id = "d-mod",
            subject = "Objet initial",
            body = "Corps initial du message.",
            language = DraftLanguage.FRENCH
        )
        liveSession.emitEvent(VoiceUiEvent.DraftProposed(draft))
        advanceUntilIdle()
        vm.toggleKaraokePlayback() // « Arrêter » : la relecture à deux s'arrête aussi
        advanceUntilIdle()
        assertEquals(ReviewPhase.OFF, vm.uiState.value.reviewPhase)

        vm.modifyDraftByVoice()
        runCurrent()

        assertEquals(AssistantScreenMode.DRAFT_REVIEW, vm.uiState.value.assistantMode)
        assertEquals(ReviewPhase.LISTENING, vm.uiState.value.reviewPhase)
        assertTrue(liveSession.lastStartedContext?.isReviewingDraft == true)
        assertEquals("Corps initial du message.", liveSession.lastStartedContext?.existingDraft)
        assertEquals("Objet initial", liveSession.lastStartedContext?.existingSubject)
    }

    @Test
    fun `validateAndSaveApiKey saves key and detected models when valid`() = runTest {
        keyStore.clearApiKey()
        keyValidator.nextResult = ApiKeyValidationResult(
            isValid = true,
            detectedLiveModel = "models/gemini-live-test",
            detectedFastModel = "gemini-fast-test",
            message = "Clé valide !"
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.updateApiKeyInput("  AIzaValidKey999  ")
        vm.validateAndSaveApiKey()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.hasSavedApiKey)
        assertEquals("AIzaValidKey999", keyStore.getApiKey())
        assertEquals("models/gemini-live-test", keyStore.getModelConfig().liveModel)
        assertEquals("gemini-fast-test", keyStore.getModelConfig().fastModel)
    }

    @Test
    fun `fallback mode speaks assistant clarifying questions when sound is on and resumes mic after`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.startVoiceSession()
        advanceUntilIdle()

        liveSession.emitEvent(VoiceUiEvent.ConnectionFallback("Mode secours activé"))
        liveSession.emitEvent(VoiceUiEvent.TranscriptAssistant("C'est pour quel immeuble ?"))
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isFallbackActive)
        assertEquals(1, karaokeReader.speakCalls.size)
        assertEquals("C'est pour quel immeuble ?", karaokeReader.speakCalls.single().text)
        assertEquals(VoiceSessionState.PAUSED, liveSession.stateFlow.value)

        // When TTS finishes, mic automatically resumes
        karaokeReader.stop()
        advanceUntilIdle()
        assertEquals(VoiceSessionState.LISTENING, liveSession.stateFlow.value)
    }

    @Test
    fun `startNewMessage exits draft review cleanly and stops karaoke`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.loadDemoDraft()
        advanceUntilIdle()
        assertEquals(AssistantScreenMode.DRAFT_REVIEW, vm.uiState.value.assistantMode)
        assertTrue(vm.uiState.value.karaokeState.isSpeaking)

        vm.startNewMessage()
        advanceUntilIdle()
        assertEquals(AssistantScreenMode.CONVERSATION, vm.uiState.value.assistantMode)
        assertEquals(null, vm.uiState.value.currentDraft)
        assertFalse(vm.uiState.value.karaokeState.isSpeaking)
    }

    @Test
    fun `enterDemoPreviewMode and completing onboarding in demo never persists dadOnboardingCompleted`() = runTest {
        val vm = createViewModel()
        advanceUntilIdle()
        assertEquals(AppRoute.ENZO_SETUP, vm.uiState.value.route)

        vm.enterDemoPreviewMode()
        advanceUntilIdle()
        assertEquals(AppRoute.DAD_ONBOARDING, vm.uiState.value.route)
        assertFalse(vm.uiState.value.profile.enzoSetupCompleted)

        // Clicking "C'est parti !" in demo reaches main screen in memory without ruining Dad's surprise!
        vm.completeDadOnboarding("Test", "Sig")
        advanceUntilIdle()
        assertEquals(AppRoute.ASSISTANT_MAIN, vm.uiState.value.route)
        assertFalse(memoryRepo.getProfile().dadOnboardingCompleted)
        assertFalse(memoryRepo.getProfile().enzoSetupCompleted)
    }

    @Test
    fun `starting a fresh voice session after fallback resets isFallbackActive so Live audio is not spoken twice`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.startVoiceSession()
        advanceUntilIdle()
        liveSession.emitEvent(VoiceUiEvent.ConnectionFallback("Mode secours"))
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isFallbackActive)

        val draft = DraftMessage(id = "d-1", body = "Bonjour.", language = DraftLanguage.FRENCH)
        liveSession.emitEvent(VoiceUiEvent.DraftProposed(draft))
        advanceUntilIdle()
        vm.toggleKaraokePlayback()
        advanceUntilIdle()
        karaokeReader.speakCalls.clear()

        // Modify by voice starts a fresh Live session -> must reset isFallbackActive!
        vm.modifyDraftByVoice()
        runCurrent()
        assertFalse(vm.uiState.value.isFallbackActive)

        liveSession.emitEvent(VoiceUiEvent.TranscriptAssistant("D'accord, je modifie."))
        runCurrent()
        assertEquals(0, karaokeReader.speakCalls.size)
        assertEquals(VoiceSessionState.LISTENING, liveSession.stateFlow.value)
    }

    @Test
    fun `onAppBackgrounded stops active voice session and karaoke`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.startVoiceSession()
        advanceUntilIdle()
        assertEquals(VoiceSessionState.LISTENING, vm.uiState.value.sessionState)

        vm.onAppBackgrounded()
        advanceUntilIdle()
        assertEquals(VoiceSessionState.IDLE, vm.uiState.value.sessionState)
        assertTrue(liveSession.stoppedCount >= 1)
    }

    @Test
    fun `speakDraftFromCharOffset starts karaoke at exact tapped offset`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.loadDemoDraft()
        advanceUntilIdle()
        karaokeReader.speakFromCalls.clear()

        vm.speakDraftFromCharOffset(24)
        advanceUntilIdle()

        assertEquals(1, karaokeReader.speakFromCalls.size)
        assertEquals(24, karaokeReader.speakFromCalls.single().startCharIndex)

        // M8: When sound is muted, tapping a word never speaks aloud in public!
        vm.setSoundEnabled(false)
        karaokeReader.speakFromCalls.clear()
        vm.speakDraftFromCharOffset(10)
        advanceUntilIdle()
        assertEquals(0, karaokeReader.speakFromCalls.size)
    }

    @Test
    fun `quickRewriteDraft is reversible via undoQuickRewrite and keeps demo out of history and learning`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.loadDemoDraft()
        advanceUntilIdle()
        val originalBody = vm.uiState.value.currentDraft!!.body
        karaokeReader.speakCalls.clear()

        expressClient.nextRewriteResult = Result.success(
            DraftMessage(
                id = "rewritten-1",
                subject = "Commande Henry-Moussard",
                body = "Bom dia, podem encomendar o material para o edifício Henry-Moussard.",
                language = DraftLanguage.PORTUGUESE
            )
        )

        vm.quickRewriteDraft(QuickRewriteAction.TO_PORTUGUESE)
        advanceUntilIdle()

        assertEquals(null, vm.uiState.value.rewritingAction)
        assertEquals(DraftLanguage.PORTUGUESE, vm.uiState.value.currentDraft?.language)
        assertTrue(vm.uiState.value.currentDraft!!.id.startsWith("demo-"))
        assertTrue(vm.uiState.value.recentDrafts.isEmpty())
        assertEquals(1, karaokeReader.speakCalls.size)

        // Copying rewritten demo never pollutes AutoLearner
        vm.onDraftUsedByCopyOrShare()
        assertEquals(0, autoLearner.calls)

        // V2+ #1: 1-tap undo restores original draft and reads it back
        karaokeReader.speakCalls.clear()
        vm.undoQuickRewrite()
        advanceUntilIdle()
        assertEquals(originalBody, vm.uiState.value.currentDraft?.body)
        assertEquals(null, vm.uiState.value.previousDraftBeforeRewrite)
        assertEquals(1, karaokeReader.speakCalls.size)
    }

    @Test
    fun `failed quickRewrite keeps original draft intact and speaks friendly error aloud`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.loadDemoDraft()
        advanceUntilIdle()
        val originalBody = vm.uiState.value.currentDraft!!.body
        karaokeReader.speakCalls.clear()

        expressClient.nextRewriteResult = Result.failure(IllegalStateException("400 bad"))
        vm.quickRewriteDraft(QuickRewriteAction.SHORTER)
        advanceUntilIdle()

        assertEquals(originalBody, vm.uiState.value.currentDraft?.body)
        assertTrue(vm.uiState.value.isFeedbackWarning)
        assertEquals(1, karaokeReader.speakCalls.size)
        assertTrue(karaokeReader.speakCalls.single().text.contains("intact"))
    }

    @Test
    fun `onDraftUsedByCopyOrShare triggers background auto-learning`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.startVoiceSession()
        advanceUntilIdle()
        liveSession.emitEvent(
            VoiceUiEvent.DraftProposed(
                DraftMessage(id = "d-learn", body = "Bonjour Madame, je passe mardi matin.", language = DraftLanguage.FRENCH)
            )
        )
        advanceUntilIdle()

        vm.onDraftUsedByCopyOrShare()
        advanceUntilIdle()

        assertEquals(1, autoLearner.calls)
        assertEquals("d-learn", autoLearner.lastDraft?.id)
    }

    @Test
    fun `checkForAppUpdate exposes update check result from ModelSelfHealer`() = runTest {
        memoryRepo.seedProfile(
            UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true)
        )
        modelSelfHealer.nextUpdate = UpdateCheckResult(
            hasUpdate = true,
            latestVersion = "v2.1.0",
            downloadUrl = "https://example.com/app.apk",
            message = "Nouvelle version v2.1.0 disponible !"
        )
        val vm = createViewModel()
        advanceUntilIdle()

        vm.checkForAppUpdate()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isCheckingUpdate)
        assertEquals(true, vm.uiState.value.updateCheckResult?.hasUpdate)
        assertEquals("v2.1.0", vm.uiState.value.updateCheckResult?.latestVersion)
    }

    // --- Relecture à deux ---

    private val mailContext = ScreenContextSnapshot(
        packageName = "com.google.android.gm",
        appLabel = "Gmail",
        kind = AppContextKind.EMAIL_REPLY,
        preKeyboardText = "Bonjour, pouvez-vous passer mardi ? Mme Rochat",
        capturedAtMs = 1L
    )

    /** Amène l'écran au moment où l'assistant a lu le message, posé sa question, et écoute. */
    private suspend fun TestScope.viewModelListeningTo(draft: DraftMessage): MainViewModel {
        memoryRepo.seedProfile(UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true))
        val vm = createViewModel()
        runCurrent()
        vm.onLaunchIntent(LaunchIntents.MODE_LIVE_CONTEXT, autoStart = true, explicitSnapshot = mailContext)
        runCurrent()
        liveSession.emitEvent(VoiceUiEvent.DraftProposed(draft))
        runCurrent()
        karaokeReader.finish()
        runCurrent()
        karaokeReader.finish()
        runCurrent()
        return vm
    }

    private val simpleDraft = DraftMessage(id = "d1", subject = "Rendez-vous", body = "Bonjour, je passe mardi.")

    @Test
    fun `after reading it asks whether to change something then listens in the same conversation`() = runTest {
        val vm = viewModelListeningTo(simpleDraft)

        assertEquals(2, karaokeReader.speakCalls.size)
        assertTrue(karaokeReader.speakCalls.last().text.contains("Tu veux changer quelque chose"))
        assertEquals(ReviewPhase.LISTENING, vm.uiState.value.reviewPhase)
        assertEquals(VoiceSessionState.LISTENING, liveSession.stateFlow.value)
        assertEquals(1, liveSession.startCount)
        assertEquals(AssistantScreenMode.DRAFT_REVIEW, vm.uiState.value.assistantMode)
    }

    @Test
    fun `saying it is fine closes the mic and asks the screen to paste exactly once`() = runTest {
        val vm = viewModelListeningTo(simpleDraft)

        liveSession.emitEvent(VoiceUiEvent.DraftAccepted)
        runCurrent()
        assertEquals(ReviewPhase.PASTING, vm.uiState.value.reviewPhase)
        assertEquals(VoiceSessionState.IDLE, liveSession.stateFlow.value)
        assertTrue(karaokeReader.speakCalls.last().text.contains("C'est toi qui l'envoies"))
        assertFalse(vm.uiState.value.shouldUseAcceptedDraft)

        karaokeReader.finish()
        runCurrent()
        assertTrue(vm.uiState.value.shouldUseAcceptedDraft)
        vm.consumeAcceptedDraft()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.shouldUseAcceptedDraft)
    }

    @Test
    fun `an acceptance heard while the message is being read is ignored`() = runTest {
        memoryRepo.seedProfile(UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true))
        val vm = createViewModel()
        runCurrent()
        vm.startVoiceSession()
        runCurrent()
        liveSession.emitEvent(VoiceUiEvent.DraftProposed(simpleDraft))
        runCurrent()
        liveSession.emitEvent(VoiceUiEvent.DraftAccepted)
        runCurrent()

        assertEquals(ReviewPhase.READING, vm.uiState.value.reviewPhase)
        assertFalse(vm.uiState.value.shouldUseAcceptedDraft)
    }

    @Test
    fun `a spoken change keeps the subject and can be reverted`() = runTest {
        val vm = viewModelListeningTo(simpleDraft)

        liveSession.emitEvent(
            VoiceUiEvent.DraftProposed(DraftMessage(id = "d2", body = "Bonjour, je passe mercredi."))
        )
        runCurrent()

        assertEquals("Bonjour, je passe mercredi.", vm.uiState.value.currentDraft?.body)
        assertEquals("Rendez-vous", vm.uiState.value.currentDraft?.subject)
        assertEquals("d1", vm.uiState.value.previousDraftBeforeRewrite?.id)
        assertEquals(ReviewPhase.READING, vm.uiState.value.reviewPhase)
        assertEquals(1, liveSession.startCount)
    }

    @Test
    fun `silence closes the mic but keeps the message on screen`() = runTest {
        val vm = viewModelListeningTo(simpleDraft)

        advanceTimeBy(10_000)
        liveSession.emitEvent(VoiceUiEvent.TranscriptUser("Euh"))
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(ReviewPhase.LISTENING, vm.uiState.value.reviewPhase)

        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(ReviewPhase.OFF, vm.uiState.value.reviewPhase)
        assertEquals(VoiceSessionState.IDLE, liveSession.stateFlow.value)
        assertEquals("d1", vm.uiState.value.currentDraft?.id)
    }

    @Test
    fun `doubts and corrections are said aloud`() = runTest {
        viewModelListeningTo(
            simpleDraft.copy(
                checks = listOf(
                    DraftCheck("mardi 14 janvier", DraftCheckStatus.TO_CONFIRM, "le 14 janvier est un jeudi"),
                    DraftCheck("rue de Carouge", DraftCheckStatus.CORRECTED)
                )
            )
        )
        val question = karaokeReader.speakCalls.last().text
        assertTrue(question, question.contains("mardi 14 janvier, le 14 janvier est un jeudi."))
        assertTrue(question, question.contains("J'ai corrigé rue de Carouge."))
    }

    @Test
    fun `with a doubt it asks what to write and never suggests saying it is fine`() = runTest {
        val vm = viewModelListeningTo(
            simpleDraft.copy(checks = listOf(DraftCheck("mardi 14", DraftCheckStatus.TO_CONFIRM, "c'est un jeudi")))
        )
        assertTrue(karaokeReader.speakCalls.last().text.endsWith("Qu'est-ce que je mets ?"))

        // Une session rouverte plus tard doit connaître ce doute, pas seulement le texte.
        vm.stopVoiceSession()
        vm.modifyDraftByVoice()
        runCurrent()
        assertEquals(listOf("mardi 14 : c'est un jeudi"), liveSession.lastStartedContext?.pendingDoubts)
    }

    @Test
    fun `an error closes the microphone for good`() = runTest {
        val vm = viewModelListeningTo(simpleDraft)
        liveSession.emitEvent(VoiceUiEvent.SessionError("Pas de connexion"))
        runCurrent()
        liveSession.setPaused(false)
        runCurrent()

        assertEquals(VoiceSessionState.ERROR, vm.uiState.value.sessionState)
        assertEquals("Pas de connexion", vm.uiState.value.insertionFeedback)
        assertEquals(ReviewPhase.OFF, vm.uiState.value.reviewPhase)
        assertTrue(liveSession.stoppedCount > 0)
    }

    @Test
    fun `its question stays written until he answers`() = runTest {
        val vm = viewModelListeningTo(simpleDraft)
        assertEquals("", vm.uiState.value.lastAssistantMessage)
        liveSession.emitEvent(VoiceUiEvent.TranscriptAssistant("Tu veux quelle heure ?"))
        runCurrent()
        assertEquals("Tu veux quelle heure ?", vm.uiState.value.lastAssistantMessage)
        liveSession.emitEvent(VoiceUiEvent.TranscriptUser("Dix heures"))
        runCurrent()
        assertEquals("", vm.uiState.value.lastAssistantMessage)
    }

    @Test
    fun `yesterday's mail cannot be pasted into another conversation`() = runTest {
        val vm = viewModelListeningTo(simpleDraft)
        val regie = PinnedInsertionTarget("com.google.android.gm", "body", windowFingerprint = "Régie")
        val paulo = PinnedInsertionTarget("com.whatsapp", "entry", windowFingerprint = "Paulo")

        vm.onLaunchIntent(LaunchIntents.MODE_LIVE_CONTEXT, false, mailContext, regie)
        vm.loadDemoDraft()
        vm.onLaunchIntent(LaunchIntents.MODE_LIVE_CONTEXT, false, mailContext, regie)
        runCurrent()
        assertTrue("même conversation : son message reste là", vm.uiState.value.currentDraft != null)

        vm.onLaunchIntent(LaunchIntents.MODE_LIVE_CONTEXT, false, mailContext, paulo)
        runCurrent()
        assertEquals(null, vm.uiState.value.currentDraft)
        assertTrue(vm.uiState.value.recentDrafts.any { it.id == "d1" })
    }

    @Test
    fun `a dropped connection during reading reopens silently on the same draft`() = runTest {
        memoryRepo.seedProfile(UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true))
        val vm = createViewModel()
        runCurrent()
        vm.startVoiceSession()
        runCurrent()
        liveSession.emitEvent(VoiceUiEvent.DraftProposed(simpleDraft))
        runCurrent()
        liveSession.fail()
        liveSession.emitEvent(VoiceUiEvent.SessionError("coupure"))
        runCurrent()
        assertEquals(null, vm.uiState.value.sessionErrorMessage)

        karaokeReader.finish()
        runCurrent()
        karaokeReader.finish()
        runCurrent()
        assertEquals(2, liveSession.startCount)
        assertEquals("Bonjour, je passe mardi.", liveSession.lastStartedContext?.existingDraft)
        assertEquals(ReviewPhase.LISTENING, vm.uiState.value.reviewPhase)
    }

    @Test
    fun `muting during the reading closes the conversation`() = runTest {
        memoryRepo.seedProfile(UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true))
        val vm = createViewModel()
        runCurrent()
        vm.startVoiceSession()
        runCurrent()
        liveSession.emitEvent(VoiceUiEvent.DraftProposed(simpleDraft))
        runCurrent()
        vm.toggleSound()
        runCurrent()
        assertEquals(ReviewPhase.OFF, vm.uiState.value.reviewPhase)
        assertEquals(1, karaokeReader.speakCalls.size)
        assertEquals(VoiceSessionState.IDLE, liveSession.stateFlow.value)
    }

    @Test
    fun `pasting during the reading neither asks nor reopens the microphone`() = runTest {
        memoryRepo.seedProfile(UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true))
        val vm = createViewModel()
        runCurrent()
        vm.startVoiceSession()
        runCurrent()
        liveSession.emitEvent(VoiceUiEvent.DraftProposed(simpleDraft))
        runCurrent()
        assertEquals(ReviewPhase.READING, vm.uiState.value.reviewPhase)
        vm.scheduleBackgroundInsert()
        karaokeReader.finish()
        advanceUntilIdle()
        assertEquals(1, karaokeReader.speakCalls.size)
        assertEquals(ReviewPhase.OFF, vm.uiState.value.reviewPhase)
        assertEquals(VoiceSessionState.IDLE, liveSession.stateFlow.value)
    }

    @Test
    fun `opening an old message reads it without starting a conversation`() = runTest {
        memoryRepo.seedProfile(UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true))
        val vm = createViewModel()
        runCurrent()
        vm.openRecentDraft(simpleDraft)
        runCurrent()
        karaokeReader.finish()
        advanceUntilIdle()
        assertEquals(1, karaokeReader.speakCalls.size)
        assertEquals(0, liveSession.startCount)
    }

    @Test
    fun `first launch introduces itself by voice once the mic is allowed`() = runTest {
        memoryRepo.seedProfile(UserProfile(enzoSetupCompleted = true))
        val vm = createViewModel()
        runCurrent()
        vm.refreshPermissions(PermissionSnapshot(hasMic = true))
        vm.completeDadOnboarding("", "")
        runCurrent()
        assertEquals(1, liveSession.startCount)
        assertTrue(liveSession.instructions.single().contains("comment il s'appelle"))
    }

    @Test
    fun `received message can be read aloud only when replying`() = runTest {
        memoryRepo.seedProfile(UserProfile(enzoSetupCompleted = true, dadOnboardingCompleted = true))
        val vm = createViewModel()
        runCurrent()
        vm.readReceivedMessage()
        assertEquals(0, liveSession.startCount)

        vm.onLaunchIntent(LaunchIntents.MODE_LIVE_CONTEXT, autoStart = true, explicitSnapshot = mailContext)
        runCurrent()
        vm.readReceivedMessage()
        assertEquals(1, liveSession.startCount)
        assertEquals(1, liveSession.instructions.size)
    }

    // --- Fakes ---

    private class FakeSecureKeyStore(initialKey: String = "") : SecureKeyStore {
        private var key: String = initialKey
        private var config: GeminiModelConfig = GeminiModelConfig()

        override fun getApiKey(): String = key
        override fun saveApiKey(apiKey: String) { key = apiKey }
        override fun clearApiKey() { key = "" }
        override fun hasApiKey(): Boolean = key.isNotBlank()
        override fun getModelConfig(): GeminiModelConfig = config
        override fun saveModelConfig(config: GeminiModelConfig) { this.config = config }
    }

    private class FakeMemoryRepository : MemoryRepository {
        private val _profile = MutableStateFlow(UserProfile())
        private val _memories = MutableStateFlow<List<MemoryEntry>>(emptyList())
        private val _drafts = MutableStateFlow<List<DraftMessage>>(emptyList())

        override val profileFlow: Flow<UserProfile> = _profile.asStateFlow()
        override val memoriesFlow: Flow<List<MemoryEntry>> = _memories.asStateFlow()
        override val recentDraftsFlow: Flow<List<DraftMessage>> = _drafts.asStateFlow()

        fun seedProfile(profile: UserProfile) {
            _profile.value = profile
        }

        override suspend fun getProfile(): UserProfile = _profile.value
        override suspend fun saveProfile(profile: UserProfile) {
            _profile.value = profile
        }

        override suspend fun getMemories(): List<MemoryEntry> = _memories.value
        override suspend fun upsertMemory(entry: MemoryEntry) {
            _memories.value = listOf(entry) + _memories.value.filterNot { it.id == entry.id }
        }

        override suspend fun deleteMemory(id: String) {
            _memories.value = _memories.value.filterNot { it.id == id }
        }

        override suspend fun saveRecentDraft(draft: DraftMessage) {
            _drafts.value = (listOf(draft) + _drafts.value.filterNot { it.id == draft.id }).take(10)
        }

        override suspend fun getRecentDrafts(): List<DraftMessage> = _drafts.value
        override suspend fun clearRecentDrafts() {
            _drafts.value = emptyList()
        }
    }

    private class FakeGeminiKeyValidator : GeminiKeyValidator {
        var nextResult = ApiKeyValidationResult(isValid = true, message = "OK")
        override suspend fun validateAndDetectModels(apiKey: String): ApiKeyValidationResult = nextResult
    }

    private class FakeKaraokeReader : KaraokeReader {
        data class SpeakCall(val text: String, val language: DraftLanguage, val rate: Float)
        data class SpeakFromCall(val text: String, val startCharIndex: Int, val language: DraftLanguage, val rate: Float)

        private val _state = MutableStateFlow(KaraokeState())
        override val stateFlow: StateFlow<KaraokeState> = _state.asStateFlow()

        val speakCalls = mutableListOf<SpeakCall>()
        val speakFromCalls = mutableListOf<SpeakFromCall>()

        override fun speak(text: String, language: DraftLanguage, rate: Float) {
            speakCalls.add(SpeakCall(text, language, rate))
            _state.value = KaraokeState(
                isSpeaking = true,
                text = text,
                language = language,
                highlightStart = 0,
                highlightEnd = text.indexOf(' ').let { if (it > 0) it else text.length }
            )
        }

        override fun speakFrom(fullText: String, startCharIndex: Int, language: DraftLanguage, rate: Float) {
            speakFromCalls.add(SpeakFromCall(fullText, startCharIndex, language, rate))
            _state.value = KaraokeState(
                isSpeaking = true,
                text = fullText,
                language = language,
                highlightStart = startCharIndex,
                highlightEnd = (startCharIndex + 5).coerceAtMost(fullText.length)
            )
        }

        override fun stop() {
            _state.value = _state.value.copy(isSpeaking = false, highlightStart = -1, highlightEnd = -1)
        }

        fun finish() {
            _state.value = _state.value.copy(
                isSpeaking = false, highlightStart = -1, highlightEnd = -1, completedNaturally = true
            )
        }

        override fun shutdown() {
            stop()
        }
    }

    private class FakeExpressClient : ExpressAssistantClient {
        var nextRewriteResult: Result<DraftMessage> = Result.failure(IllegalStateException("Not configured"))

        override suspend fun transformAudio(
            pcm16kBytes: ByteArray,
            context: ScreenContextSnapshot,
            profile: UserProfile,
            memories: List<MemoryEntry>
        ): Result<String> = Result.failure(UnsupportedOperationException())

        override suspend fun transformText(
            spokenText: String,
            context: ScreenContextSnapshot,
            profile: UserProfile,
            memories: List<MemoryEntry>
        ): Result<String> = Result.failure(UnsupportedOperationException())

        override suspend fun rewriteDraft(
            draft: DraftMessage,
            action: QuickRewriteAction,
            profile: UserProfile,
            memories: List<MemoryEntry>
        ): Result<DraftMessage> = nextRewriteResult
    }

    private class FakeModelSelfHealer : ModelSelfHealer {
        var nextUpdate = UpdateCheckResult(hasUpdate = false, message = "Déjà à jour")
        override suspend fun refreshIfStale(): Boolean = false
        override suspend fun healAfterModelError(errorReason: String): Boolean = false
        override suspend fun checkAppUpdate(currentVersionName: String): UpdateCheckResult = nextUpdate
    }

    private class FakeAutoLearner : AutoLearner {
        var calls: Int = 0
        var lastDraft: DraftMessage? = null
        override fun learnInBackground(
            validatedDraft: DraftMessage,
            context: ScreenContextSnapshot,
            profile: UserProfile,
            editHints: List<String>
        ) {
            calls++
            lastDraft = validatedDraft
        }
    }

    private class FakeLiveAssistantSession : LiveAssistantSession {
        private val _state = MutableStateFlow(VoiceSessionState.IDLE)
        private val _events = MutableSharedFlow<VoiceUiEvent>(extraBufferCapacity = 16)
        private val _isMuted = MutableStateFlow(false)
        private val _audioLevel = MutableStateFlow(0f)

        override val stateFlow: StateFlow<VoiceSessionState> = _state.asStateFlow()
        override val eventsFlow: SharedFlow<VoiceUiEvent> = _events.asSharedFlow()
        override val isMutedFlow: StateFlow<Boolean> = _isMuted.asStateFlow()
        override val audioLevelFlow: StateFlow<Float> = _audioLevel.asStateFlow()

        var lastStartedContext: ScreenContextSnapshot? = null
        var lastStartMuted: Boolean? = null
        var stoppedCount: Int = 0
        var startCount: Int = 0

        fun fail() {
            _state.value = VoiceSessionState.ERROR
        }

        override fun start(
            context: ScreenContextSnapshot,
            profile: UserProfile,
            memories: List<MemoryEntry>,
            startMuted: Boolean
        ) {
            startCount++
            lastStartedContext = context
            lastStartMuted = startMuted
            _isMuted.value = startMuted
            _state.value = VoiceSessionState.LISTENING
        }

        val instructions = mutableListOf<String>()

        override fun sendTextTurn(text: String) = Unit

        override fun sendInstruction(text: String) {
            instructions += text
        }

        override fun setMuted(muted: Boolean) {
            _isMuted.value = muted
        }

        override fun setPaused(paused: Boolean) {
            _state.value = if (paused) VoiceSessionState.PAUSED else VoiceSessionState.LISTENING
        }

        override fun stop() {
            stoppedCount++
            _state.value = VoiceSessionState.IDLE
        }

        suspend fun emitEvent(event: VoiceUiEvent) {
            _events.emit(event)
        }
    }

    private class FakeScreenContextProvider : ScreenContextProvider {
        private val _snapshot = MutableStateFlow(ScreenContextSnapshot())
        private val _keyboardVisible = MutableStateFlow(false)
        private val _sensitive = MutableStateFlow(false)

        override val latestSnapshotFlow: StateFlow<ScreenContextSnapshot> = _snapshot.asStateFlow()
        override val keyboardVisibleFlow: StateFlow<Boolean> = _keyboardVisible.asStateFlow()
        override val sensitiveScreenFlow: StateFlow<Boolean> = _sensitive.asStateFlow()

        var lastInsertedSubject: String? = null
        var lastInsertedBody: String? = null

        override fun currentSnapshot(): ScreenContextSnapshot = _snapshot.value

        override suspend fun requestInsertText(
            subject: String?,
            body: String,
            pinnedTarget: PinnedInsertionTarget?,
            preferFocusedFieldOnly: Boolean
        ): InsertionResult {
            lastInsertedSubject = subject
            lastInsertedBody = body
            return InsertionResult.INSERTED_DIRECTLY
        }

        override suspend fun requestUndoLastInsert(): Boolean = true
    }
}
