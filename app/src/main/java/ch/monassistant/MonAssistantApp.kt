package ch.monassistant

import android.app.Application
import ch.monassistant.accessibility.AndroidContactsLookup
import ch.monassistant.ai.GeminiApiKeyValidator
import ch.monassistant.ai.GeminiLiveSession
import ch.monassistant.ai.GeminiRestExpressClient
import ch.monassistant.core.runtime.MonAssistantRuntime
import ch.monassistant.data.DataStoreMemoryRepository
import ch.monassistant.data.EncryptedApiKeyStore
import ch.monassistant.tts.AndroidKaraokeReader

class MonAssistantApp : Application() {
    override fun onCreate() {
        super.onCreate()

        val keyStore = EncryptedApiKeyStore(
            context = this,
            fallbackDefaultKey = BuildConfig.LOCAL_DEFAULT_GEMINI_KEY
        )
        val memoryRepository = DataStoreMemoryRepository(this)
        val contactsLookup = AndroidContactsLookup(this)
        val expressClient = GeminiRestExpressClient(keyStore)
        val keyValidator = GeminiApiKeyValidator()
        val karaokeReader = AndroidKaraokeReader(this)

        MonAssistantRuntime.keyStore = keyStore
        MonAssistantRuntime.memoryRepository = memoryRepository
        MonAssistantRuntime.contactsLookup = contactsLookup
        MonAssistantRuntime.expressClient = expressClient
        MonAssistantRuntime.keyValidator = keyValidator
        MonAssistantRuntime.karaokeReader = karaokeReader
        MonAssistantRuntime.liveSessionFactory = {
            GeminiLiveSession(
                keyStore = keyStore,
                contactsLookup = contactsLookup,
                memoryRepository = memoryRepository
            )
        }
    }
}
