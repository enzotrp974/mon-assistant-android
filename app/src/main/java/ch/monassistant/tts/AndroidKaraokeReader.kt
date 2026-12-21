package ch.monassistant.tts

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import ch.monassistant.core.contracts.KaraokeReader
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.KaraokeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Android [TextToSpeech] implementation of [KaraokeReader] configured for normal media
 * playback (`USAGE_MEDIA` + `CONTENT_TYPE_SPEECH`) with French/Portuguese voice selection,
 * live `onRangeStart` word snapping, and a 450ms coroutine fallback timer for engines that
 * omit range callbacks.
 */
class AndroidKaraokeReader(
    context: Context
) : KaraokeReader {

    private data class SpeakRequest(
        val text: String,
        val language: DraftLanguage,
        val rate: Float
    )

    private val appContext: Context = context.applicationContext ?: context
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val utteranceSeq = AtomicLong(0L)

    private val _stateFlow = MutableStateFlow(KaraokeState())
    override val stateFlow: StateFlow<KaraokeState> = _stateFlow.asStateFlow()

    private var tts: TextToSpeech? = null
    private var isInitialized = false
    private var initFailed = false
    private var isShutdown = false

    private var pendingRequest: SpeakRequest? = null
    private var activeUtteranceId: String? = null
    private var activeText: String = ""
    private var activeLanguage: DraftLanguage = DraftLanguage.FRENCH
    private var activeSpans: List<WordSpan> = emptyList()
    private var activeSchedule: List<WordTiming> = emptyList()
    private var activeStartNanoTime: Long = 0L
    private var rangeReceivedForUtterance = false
    private var fallbackJob: Job? = null

    private val initListener = TextToSpeech.OnInitListener { status ->
        val toSpeak: SpeakRequest?
        synchronized(lock) {
            if (isShutdown) {
                try {
                    tts?.shutdown()
                } catch (_: Exception) {
                    // Ignore cleanup errors during shutdown.
                }
                tts = null
                return@OnInitListener
            }

            if (status == TextToSpeech.SUCCESS) {
                isInitialized = true
                initFailed = false
                configureAudioAttributes(tts)
                tts?.setOnUtteranceProgressListener(progressListener)
                toSpeak = pendingRequest
                pendingRequest = null
            } else {
                initFailed = true
                toSpeak = null
                pendingRequest = null
                activeUtteranceId = null
                _stateFlow.value = KaraokeState(
                    isSpeaking = false,
                    text = activeText,
                    language = activeLanguage
                )
            }
        }

        if (toSpeak != null) {
            startUtterance(toSpeak)
        }
    }

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            val schedule: List<WordTiming>
            val spans: List<WordSpan>
            val text: String
            val language: DraftLanguage
            val startNanos: Long
            var jobToCancel: Job? = null

            synchronized(lock) {
                if (isShutdown || utteranceId == null || utteranceId != activeUtteranceId) return
                activeStartNanoTime = System.nanoTime()
                startNanos = activeStartNanoTime
                rangeReceivedForUtterance = false
                schedule = activeSchedule
                spans = activeSpans
                text = activeText
                language = activeLanguage
                jobToCancel = fallbackJob
                fallbackJob = null

                val firstSpan = spans.firstOrNull()
                _stateFlow.value = KaraokeState(
                    isSpeaking = true,
                    text = text,
                    language = language,
                    highlightStart = firstSpan?.start ?: -1,
                    highlightEnd = firstSpan?.end ?: -1
                )
            }

            jobToCancel?.cancel()

            if (schedule.isEmpty()) return

            val newFallbackJob = scope.launch {
                delay(RANGE_FALLBACK_TIMEOUT_MS)

                for (timing in schedule) {
                    val shouldStop = synchronized(lock) {
                        isShutdown ||
                            utteranceId != activeUtteranceId ||
                            rangeReceivedForUtterance
                    }
                    if (!isActive || shouldStop) return@launch

                    val elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L
                    val waitMs = timing.startDelayMs - elapsedMs
                    if (waitMs > 0L) {
                        delay(waitMs)
                    } else if (
                        timing.startDelayMs + timing.durationMs <= elapsedMs &&
                        timing != schedule.last()
                    ) {
                        continue
                    }

                    val stillActive = synchronized(lock) {
                        !isShutdown &&
                            utteranceId == activeUtteranceId &&
                            !rangeReceivedForUtterance
                    }
                    if (!isActive || !stillActive) return@launch

                    _stateFlow.value = KaraokeState(
                        isSpeaking = true,
                        text = text,
                        language = language,
                        highlightStart = timing.span.start,
                        highlightEnd = timing.span.end
                    )
                }
            }

            synchronized(lock) {
                if (!isShutdown && utteranceId == activeUtteranceId && !rangeReceivedForUtterance) {
                    fallbackJob = newFallbackJob
                } else {
                    newFallbackJob.cancel()
                }
            }
        }

        override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
            var jobToCancel: Job? = null
            synchronized(lock) {
                if (isShutdown || utteranceId == null || utteranceId != activeUtteranceId) return
                rangeReceivedForUtterance = true
                jobToCancel = fallbackJob
                fallbackJob = null

                val snapped = KaraokeWordMapper.snapToWordBounds(
                    spans = activeSpans,
                    textLength = activeText.length,
                    rawStart = start,
                    rawEnd = end
                )
                if (snapped != null) {
                    _stateFlow.value = KaraokeState(
                        isSpeaking = true,
                        text = activeText,
                        language = activeLanguage,
                        highlightStart = snapped.start,
                        highlightEnd = snapped.end
                    )
                }
            }
            jobToCancel?.cancel()
        }

        override fun onDone(utteranceId: String?) {
            finishUtterance(utteranceId)
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            finishUtterance(utteranceId)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            finishUtterance(utteranceId)
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            finishUtterance(utteranceId)
        }
    }

    init {
        try {
            tts = TextToSpeech(appContext, initListener)
        } catch (_: Exception) {
            initFailed = true
        }
    }

    override fun speak(text: String, language: DraftLanguage, rate: Float) {
        val cleanedText = text.trim()
        if (cleanedText.isEmpty()) {
            stop()
            return
        }

        val clampedRate = rate.coerceIn(MIN_SPEECH_RATE, MAX_SPEECH_RATE)
        val request = SpeakRequest(cleanedText, language, clampedRate)

        var readyEngine: TextToSpeech? = null
        var jobToCancel: Job? = null

        synchronized(lock) {
            if (isShutdown) return
            jobToCancel = fallbackJob
            fallbackJob = null
            activeText = cleanedText
            activeLanguage = language
            activeSpans = KaraokeWordMapper.tokenize(cleanedText)
            activeSchedule = KaraokeWordMapper.estimateSchedule(activeSpans, cleanedText, clampedRate)

            if (initFailed) {
                activeUtteranceId = null
                pendingRequest = null
                _stateFlow.value = KaraokeState(
                    isSpeaking = false,
                    text = cleanedText,
                    language = language
                )
                return
            }

            if (!isInitialized || tts == null) {
                pendingRequest = request
                _stateFlow.value = KaraokeState(
                    isSpeaking = true,
                    text = cleanedText,
                    language = language
                )
                return
            }

            readyEngine = tts
        }

        jobToCancel?.cancel()
        if (readyEngine != null) {
            startUtterance(request)
        }
    }

    override fun stop() {
        var engine: TextToSpeech?
        var jobToCancel: Job?
        synchronized(lock) {
            pendingRequest = null
            activeUtteranceId = null
            rangeReceivedForUtterance = false
            jobToCancel = fallbackJob
            fallbackJob = null
            engine = tts
            _stateFlow.value = KaraokeState(
                isSpeaking = false,
                text = activeText,
                language = activeLanguage,
                highlightStart = -1,
                highlightEnd = -1
            )
        }
        jobToCancel?.cancel()
        try {
            engine?.stop()
        } catch (_: Exception) {
            // Ignore errors if TTS engine already unbound.
        }
    }

    override fun shutdown() {
        var engine: TextToSpeech?
        var jobToCancel: Job?
        synchronized(lock) {
            if (isShutdown) return
            isShutdown = true
            pendingRequest = null
            activeUtteranceId = null
            rangeReceivedForUtterance = false
            jobToCancel = fallbackJob
            fallbackJob = null
            engine = tts
            tts = null
            _stateFlow.value = KaraokeState(
                isSpeaking = false,
                text = activeText,
                language = activeLanguage,
                highlightStart = -1,
                highlightEnd = -1
            )
        }
        jobToCancel?.cancel()
        scope.cancel()
        try {
            engine?.setOnUtteranceProgressListener(null)
            engine?.stop()
            engine?.shutdown()
        } catch (_: Exception) {
            // Ignore cleanup exceptions during shutdown.
        }
    }

    private fun startUtterance(request: SpeakRequest) {
        val utteranceId = "monassistant_tts_${utteranceSeq.incrementAndGet()}"
        val engine: TextToSpeech?

        synchronized(lock) {
            if (isShutdown || !isInitialized || tts == null) return
            activeUtteranceId = utteranceId
            activeText = request.text
            activeLanguage = request.language
            activeSpans = KaraokeWordMapper.tokenize(request.text)
            activeSchedule = KaraokeWordMapper.estimateSchedule(activeSpans, request.text, request.rate)
            rangeReceivedForUtterance = false
            engine = tts
            _stateFlow.value = KaraokeState(
                isSpeaking = true,
                text = request.text,
                language = request.language
            )
        }

        val currentEngine = engine ?: return
        try {
            configureAudioAttributes(currentEngine)
            selectBestVoice(currentEngine, request.language)
            currentEngine.setSpeechRate(request.rate)
            val result = currentEngine.speak(
                request.text,
                TextToSpeech.QUEUE_FLUSH,
                null,
                utteranceId
            )
            if (result == TextToSpeech.ERROR) {
                finishUtterance(utteranceId)
            }
        } catch (_: Exception) {
            finishUtterance(utteranceId)
        }
    }

    private fun finishUtterance(utteranceId: String?) {
        var jobToCancel: Job? = null
        synchronized(lock) {
            if (utteranceId != null && utteranceId != activeUtteranceId) return
            activeUtteranceId = null
            rangeReceivedForUtterance = false
            jobToCancel = fallbackJob
            fallbackJob = null
            _stateFlow.value = KaraokeState(
                isSpeaking = false,
                text = activeText,
                language = activeLanguage,
                highlightStart = -1,
                highlightEnd = -1
            )
        }
        jobToCancel?.cancel()
    }

    private fun configureAudioAttributes(engine: TextToSpeech?) {
        if (engine == null) return
        try {
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            engine.setAudioAttributes(attributes)
        } catch (_: Exception) {
            // Some custom TTS engines ignore setAudioAttributes.
        }
    }

    private fun selectBestVoice(engine: TextToSpeech, language: DraftLanguage) {
        val preferredLocales = preferredLocalesFor(language)
        val bestVoice = try {
            findBestVoice(engine.voices, preferredLocales)
        } catch (_: Exception) {
            null
        }

        if (bestVoice != null) {
            try {
                engine.setVoice(bestVoice)
                engine.setLanguage(bestVoice.locale)
                return
            } catch (_: Exception) {
                // Fall back to setLanguage below.
            }
        }

        for (locale in preferredLocales) {
            try {
                if (engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) {
                    engine.setLanguage(locale)
                    return
                }
            } catch (_: Exception) {
                // Try next locale candidate.
            }
        }

        try {
            engine.setLanguage(Locale.forLanguageTag(language.bcp47))
        } catch (_: Exception) {
            // Ignore if engine cannot switch locale.
        }
    }

    private fun findBestVoice(
        voices: Set<Voice>?,
        preferredLocales: List<Locale>
    ): Voice? {
        if (voices.isNullOrEmpty()) return null
        val targetLang = preferredLocales.first().language

        val candidates = voices.filter { voice ->
            val locale = voice.locale ?: return@filter false
            val isNotInstalled = voice.features?.contains(
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED
            ) == true
            !isNotInstalled && locale.language.equals(targetLang, ignoreCase = true)
        }
        if (candidates.isEmpty()) return null

        return candidates.maxWithOrNull(
            compareBy<Voice>(
                { voiceLocaleRank(it.locale, preferredLocales) },
                { if (!it.isNetworkConnectionRequired) 1 else 0 },
                { it.quality }
            )
        )
    }

    private fun voiceLocaleRank(locale: Locale, preferredLocales: List<Locale>): Int {
        for (i in preferredLocales.indices) {
            val target = preferredLocales[i]
            val sameLang = locale.language.equals(target.language, ignoreCase = true)
            val sameCountry = target.country.isEmpty() ||
                locale.country.equals(target.country, ignoreCase = true)
            if (sameLang && sameCountry) {
                return preferredLocales.size - i
            }
        }
        return 0
    }

    private fun preferredLocalesFor(language: DraftLanguage): List<Locale> {
        return when (language) {
            DraftLanguage.FRENCH -> listOf(
                Locale.forLanguageTag("fr-CH"),
                Locale.forLanguageTag("fr-FR"),
                Locale.FRENCH
            )
            DraftLanguage.PORTUGUESE -> listOf(
                Locale.forLanguageTag("pt-PT"),
                Locale.forLanguageTag("pt-BR"),
                Locale.forLanguageTag("pt")
            )
        }
    }

    private companion object {
        const val RANGE_FALLBACK_TIMEOUT_MS = 450L
        const val MIN_SPEECH_RATE = 0.5f
        const val MAX_SPEECH_RATE = 2.0f
    }
}
