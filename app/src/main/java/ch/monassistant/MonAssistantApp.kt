package ch.monassistant

import android.app.Application
import ch.monassistant.accessibility.AndroidContactsLookup
import ch.monassistant.ai.AutoLearningEngine
import ch.monassistant.ai.GeminiApiKeyValidator
import ch.monassistant.ai.GeminiLiveSession
import ch.monassistant.ai.GeminiRestExpressClient
import ch.monassistant.ai.SelfHealingModelResolver
import ch.monassistant.core.runtime.MonAssistantRuntime
import ch.monassistant.data.DataStoreMemoryRepository
import ch.monassistant.data.EncryptedApiKeyStore
import ch.monassistant.tts.AndroidKaraokeReader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MonAssistantApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()

        val keyStore = EncryptedApiKeyStore(context = this)
        val memoryRepository = DataStoreMemoryRepository(this)
        val contactsLookup = AndroidContactsLookup(this)
        val keyValidator = GeminiApiKeyValidator()
        val modelSelfHealer = SelfHealingModelResolver(keyStore, keyValidator)
        val expressClient = GeminiRestExpressClient(keyStore, modelSelfHealer = modelSelfHealer)
        val autoLearner = AutoLearningEngine(keyStore, memoryRepository)
        val karaokeReader = AndroidKaraokeReader(this)

        MonAssistantRuntime.keyStore = keyStore
        MonAssistantRuntime.memoryRepository = memoryRepository
        MonAssistantRuntime.contactsLookup = contactsLookup
        MonAssistantRuntime.expressClient = expressClient
        MonAssistantRuntime.keyValidator = keyValidator
        MonAssistantRuntime.karaokeReader = karaokeReader
        MonAssistantRuntime.modelSelfHealer = modelSelfHealer
        MonAssistantRuntime.autoLearner = autoLearner
        MonAssistantRuntime.liveSessionFactory = {
            GeminiLiveSession(
                keyStore = keyStore,
                contactsLookup = contactsLookup,
                memoryRepository = memoryRepository,
                modelSelfHealer = modelSelfHealer,
                proofreader = expressClient
            )
        }

        // Silent weekly model refresh (zero maintenance: auto-adopts newer Gemini models if needed).
        appScope.launch {
            runCatching { modelSelfHealer.refreshIfStale() }
        }
    }
}
