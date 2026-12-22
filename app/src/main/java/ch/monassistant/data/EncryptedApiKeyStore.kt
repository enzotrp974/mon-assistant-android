package ch.monassistant.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import ch.monassistant.core.contracts.SecureKeyStore
import ch.monassistant.core.model.GeminiModelConfig
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.KeyStore
import java.util.concurrent.ConcurrentHashMap

/**
 * Stores the Gemini API key and model configuration in [EncryptedSharedPreferences]
 * backed by Android Keystore AES256-GCM.
 *
 * Recovers gracefully if Keystore material or encrypted prefs become corrupted
 * (for example after an emulator snapshot restore or device backup restore) without
 * crashing app startup or ever persisting secrets in plaintext.
 */
class EncryptedApiKeyStore(
    context: Context
) : SecureKeyStore {

    private val appContext: Context = context.applicationContext ?: context
    private val lock = Any()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    @Volatile
    private var prefs: SharedPreferences = createPreferencesWithRecovery()

    override fun getApiKey(): String = synchronized(lock) {
        readStringLocked(KEY_GEMINI_API_KEY)?.trim().orEmpty()
    }

    override fun saveApiKey(apiKey: String) = synchronized(lock) {
        val normalized = apiKey.trim()
        if (normalized.isEmpty()) {
            removeKeyLocked(KEY_GEMINI_API_KEY)
        } else {
            writeStringLocked(KEY_GEMINI_API_KEY, normalized)
        }
    }

    override fun clearApiKey() = synchronized(lock) {
        removeKeyLocked(KEY_GEMINI_API_KEY)
    }

    override fun hasApiKey(): Boolean = getApiKey().isNotBlank()

    override fun getModelConfig(): GeminiModelConfig = synchronized(lock) {
        val raw = readStringLocked(KEY_MODEL_CONFIG)
        if (raw.isNullOrBlank()) {
            return@synchronized GeminiModelConfig()
        }
        return@synchronized try {
            val decoded = json.decodeFromString<GeminiModelConfig>(raw)
            // Un ancien réglage d'usine, jamais confirmé auprès de Google, suit les nouveaux modèles.
            val neverDetected = decoded.lastModelRefreshMs <= 0L
            fun isObsolete(model: String) =
                model.isBlank() || (neverDetected && GeminiModelConfig.isRetired(model))
            GeminiModelConfig(
                liveModel = decoded.liveModel.takeUnless(::isObsolete)
                    ?: GeminiModelConfig.DEFAULT_LIVE_MODEL,
                fastModel = decoded.fastModel.takeUnless(::isObsolete)
                    ?: GeminiModelConfig.DEFAULT_FAST_MODEL,
                voiceName = decoded.voiceName.ifBlank { GeminiModelConfig.DEFAULT_VOICE_NAME },
                lastModelRefreshMs = decoded.lastModelRefreshMs.coerceAtLeast(0L)
            )
        } catch (_: Exception) {
            GeminiModelConfig()
        }
    }

    override fun saveModelConfig(config: GeminiModelConfig) = synchronized(lock) {
        val sanitized = GeminiModelConfig(
            liveModel = config.liveModel.ifBlank { GeminiModelConfig.DEFAULT_LIVE_MODEL },
            fastModel = config.fastModel.ifBlank { GeminiModelConfig.DEFAULT_FAST_MODEL },
            voiceName = config.voiceName.ifBlank { GeminiModelConfig.DEFAULT_VOICE_NAME },
            lastModelRefreshMs = config.lastModelRefreshMs.coerceAtLeast(0L)
        )
        writeStringLocked(KEY_MODEL_CONFIG, json.encodeToString(sanitized))
    }

    private fun readStringLocked(key: String): String? {
        return try {
            prefs.getString(key, null)
        } catch (_: Exception) {
            prefs = recoverAfterRuntimeFailure()
            try {
                prefs.getString(key, null)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun writeStringLocked(key: String, value: String) {
        try {
            prefs.edit().putString(key, value).apply()
        } catch (_: Exception) {
            prefs = recoverAfterRuntimeFailure()
            try {
                prefs.edit().putString(key, value).apply()
            } catch (_: Exception) {
                // Never crash or fall back to plaintext SharedPreferences.
            }
        }
    }

    private fun removeKeyLocked(key: String) {
        try {
            prefs.edit().remove(key).apply()
        } catch (_: Exception) {
            prefs = recoverAfterRuntimeFailure()
            try {
                prefs.edit().remove(key).apply()
            } catch (_: Exception) {
                // Ignore if underlying store is unusable.
            }
        }
    }

    private fun createPreferencesWithRecovery(): SharedPreferences {
        try {
            return openEncryptedPrefs()
        } catch (_: Exception) {
            deleteCorruptedPrefsQuietly()
        }

        try {
            return openEncryptedPrefs()
        } catch (_: Exception) {
            deleteMasterKeyQuietly()
            deleteCorruptedPrefsQuietly()
        }

        return try {
            openEncryptedPrefs()
        } catch (_: Exception) {
            InMemorySharedPreferences()
        }
    }

    private fun recoverAfterRuntimeFailure(): SharedPreferences {
        deleteCorruptedPrefsQuietly()
        return try {
            openEncryptedPrefs()
        } catch (_: Exception) {
            deleteMasterKeyQuietly()
            deleteCorruptedPrefsQuietly()
            try {
                openEncryptedPrefs()
            } catch (_: Exception) {
                InMemorySharedPreferences()
            }
        }
    }

    private fun openEncryptedPrefs(): SharedPreferences {
        val masterKey = MasterKey.Builder(appContext)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appContext,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun deleteCorruptedPrefsQuietly() {
        try {
            appContext.deleteSharedPreferences(PREFS_NAME)
        } catch (_: Exception) {
            // Best-effort cleanup.
        }
    }

    private fun deleteMasterKeyQuietly() {
        try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (keyStore.containsAlias(MasterKey.DEFAULT_MASTER_KEY_ALIAS)) {
                keyStore.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
            }
        } catch (_: Exception) {
            // Best-effort cleanup.
        }
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val values = ConcurrentHashMap<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(values)

        override fun getString(key: String?, defValue: String?): String? =
            (key?.let { values[it] } as? String) ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (key?.let { values[it] } as? Set<String>)?.toMutableSet() ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            (key?.let { values[it] } as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            (key?.let { values[it] } as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            (key?.let { values[it] } as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (key?.let { values[it] } as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = key != null && values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = EditorImpl(values)

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = Unit

        private class EditorImpl(
            private val target: ConcurrentHashMap<String, Any?>
        ) : SharedPreferences.Editor {
            private val staged = HashMap<String, Any?>()
            private var clearRequested = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = values?.toSet()
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) staged[key] = null
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearRequested = true
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearRequested) {
                    target.clear()
                }
                for ((k, v) in staged) {
                    if (v == null) target.remove(k) else target[k] = v
                }
            }
        }
    }

    private companion object {
        const val PREFS_NAME = "mon_assistant_secure_prefs"
        const val KEY_GEMINI_API_KEY = "gemini_api_key"
        const val KEY_MODEL_CONFIG = "gemini_model_config"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }
}
