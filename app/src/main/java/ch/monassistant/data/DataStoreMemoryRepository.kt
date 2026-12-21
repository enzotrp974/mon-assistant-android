package ch.monassistant.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import ch.monassistant.core.contracts.MemoryRepository
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.MemoryCategory
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.UserProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.text.Normalizer
import java.util.Locale

private val Context.monAssistantDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "mon_assistant_memory",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

const val MAX_RECENT_DRAFTS = 10
const val MAX_MEMORY_ENTRIES = 40

private val COMBINING_MARKS_REGEX = Regex("\\p{InCombiningDiacriticalMarks}+")
private val NON_ALNUM_REGEX = Regex("[^\\p{L}\\p{Nd}]+")
private val WHITESPACE_REGEX = Regex("\\s+")

internal val repositoryJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    isLenient = true
}

/**
 * Normalizes a memory label for deduplication across accents, casing, punctuation,
 * and extra whitespace (e.g. "Immeuble Henry-Moussard" == "immeuble henry moussard").
 */
fun normalizeMemoryLabel(label: String): String {
    val trimmed = label.trim()
    if (trimmed.isEmpty()) return ""
    val decomposed = Normalizer.normalize(trimmed, Normalizer.Form.NFD)
    val withoutAccents = COMBINING_MARKS_REGEX.replace(decomposed, "")
    val alnumSpaced = NON_ALNUM_REGEX.replace(withoutAccents.lowercase(Locale.ROOT), " ").trim()
    return alnumSpaced.ifEmpty {
        WHITESPACE_REGEX.replace(trimmed.lowercase(Locale.ROOT), " ")
    }
}

/**
 * Upserts [incoming] into [existing] memories, deduplicating by [MemoryEntry.id] or by
 * normalized `(category, label)`. Keeps the entry with the latest `updatedAtMs` and sorts
 * newest first.
 */
fun upsertMemoryEntry(
    existing: List<MemoryEntry>,
    incoming: MemoryEntry
): List<MemoryEntry> {
    val incomingNormLabel = normalizeMemoryLabel(incoming.label)
    val matching = mutableListOf<MemoryEntry>()
    val remaining = mutableListOf<MemoryEntry>()

    for (item in existing) {
        val sameId = incoming.id.isNotBlank() && item.id == incoming.id
        val sameSemanticKey = incomingNormLabel.isNotEmpty() &&
            item.category == incoming.category &&
            normalizeMemoryLabel(item.label) == incomingNormLabel

        if (sameId || sameSemanticKey) {
            matching.add(item)
        } else {
            remaining.add(item)
        }
    }

    val newestExisting = matching.maxByOrNull { it.updatedAtMs }
    val existingManual = matching.filter { !it.isAutoLearned }.maxByOrNull { it.updatedAtMs }
    val mergedUsageCount = (matching.maxOfOrNull { it.usageCount } ?: 0) + 1
    val anyManual = existingManual != null || !incoming.isAutoLearned

    val winner = when {
        // Never let an automatic heuristic overwrite a manual entry saved by Enzo.
        existingManual != null && incoming.isAutoLearned -> {
            existingManual.copy(
                usageCount = maxOf(existingManual.usageCount, mergedUsageCount),
                isAutoLearned = false
            )
        }
        newestExisting != null && incoming.updatedAtMs < newestExisting.updatedAtMs -> {
            newestExisting.copy(
                usageCount = maxOf(newestExisting.usageCount, mergedUsageCount),
                isAutoLearned = !anyManual
            )
        }
        else -> {
            incoming.copy(
                usageCount = if (matching.isEmpty()) incoming.usageCount.coerceAtLeast(1) else mergedUsageCount,
                isAutoLearned = !anyManual
            )
        }
    }

    val combined = (listOf(winner) + remaining).sortedWith(
        compareByDescending<MemoryEntry> { !it.isAutoLearned }
            .thenByDescending { it.usageCount }
            .thenByDescending { it.updatedAtMs }
    )

    // Keep all manual entries intact; cap auto-learned entries so total never exceeds MAX_MEMORY_ENTRIES.
    if (combined.size <= MAX_MEMORY_ENTRIES) {
        return combined.sortedByDescending { it.updatedAtMs }
    }
    val manual = combined.filter { !it.isAutoLearned }
    val autoBudget = (MAX_MEMORY_ENTRIES - manual.size).coerceAtLeast(0)
    val keptAuto = combined.filter { it.isAutoLearned }
        .sortedWith(compareByDescending<MemoryEntry> { it.usageCount }.thenByDescending { it.updatedAtMs })
        .take(autoBudget)

    return (manual + keptAuto).sortedByDescending { it.updatedAtMs }
}

/**
 * Prepends/updates [incoming] in [existing] drafts, deduplicating by [DraftMessage.id],
 * ordering newest first, and capping at [maxCount] entries (default [MAX_RECENT_DRAFTS]).
 */
fun addRecentDraft(
    existing: List<DraftMessage>,
    incoming: DraftMessage,
    maxCount: Int = MAX_RECENT_DRAFTS
): List<DraftMessage> {
    if (maxCount <= 0) return emptyList()
    val filtered = if (incoming.id.isNotBlank()) {
        existing.filterNot { it.id == incoming.id }
    } else {
        existing
    }
    return (listOf(incoming) + filtered)
        .sortedByDescending { it.createdAtMs }
        .take(maxCount)
}

fun decodeProfileOrDefault(raw: String?): UserProfile {
    if (raw.isNullOrBlank()) return UserProfile()
    return try {
        repositoryJson.decodeFromString<UserProfile>(raw)
    } catch (_: Exception) {
        UserProfile()
    }
}

fun decodeMemoriesOrEmpty(raw: String?): List<MemoryEntry> {
    if (raw.isNullOrBlank()) return emptyList()
    return try {
        repositoryJson.decodeFromString<List<MemoryEntry>>(raw)
    } catch (_: Exception) {
        emptyList()
    }
}

fun decodeDraftsOrEmpty(raw: String?): List<DraftMessage> {
    if (raw.isNullOrBlank()) return emptyList()
    return try {
        repositoryJson.decodeFromString<List<DraftMessage>>(raw)
            .sortedByDescending { it.createdAtMs }
            .take(MAX_RECENT_DRAFTS)
    } catch (_: Exception) {
        emptyList()
    }
}

/**
 * Jetpack DataStore Preferences implementation of [MemoryRepository] backed by JSON
 * serialization with corrupt-data resilience.
 */
class DataStoreMemoryRepository internal constructor(
    private val dataStore: DataStore<Preferences>
) : MemoryRepository {

    constructor(context: Context) : this(
        (context.applicationContext ?: context).monAssistantDataStore
    )

    private val safePreferencesFlow: Flow<Preferences> = dataStore.data
        .catch { exception ->
            if (exception is IOException) {
                emit(emptyPreferences())
            } else {
                throw exception
            }
        }

    override val profileFlow: Flow<UserProfile> = safePreferencesFlow.map { prefs ->
        decodeProfileOrDefault(prefs[KEY_USER_PROFILE])
    }

    override val memoriesFlow: Flow<List<MemoryEntry>> = safePreferencesFlow.map { prefs ->
        decodeMemoriesOrEmpty(prefs[KEY_MEMORIES])
    }

    override val recentDraftsFlow: Flow<List<DraftMessage>> = safePreferencesFlow.map { prefs ->
        decodeDraftsOrEmpty(prefs[KEY_RECENT_DRAFTS])
    }

    override suspend fun getProfile(): UserProfile = profileFlow.first()

    override suspend fun saveProfile(profile: UserProfile) {
        val encoded = repositoryJson.encodeToString(profile)
        dataStore.edit { prefs ->
            prefs[KEY_USER_PROFILE] = encoded
        }
    }

    override suspend fun getMemories(): List<MemoryEntry> = memoriesFlow.first()

    override suspend fun upsertMemory(entry: MemoryEntry) {
        dataStore.edit { prefs ->
            val current = decodeMemoriesOrEmpty(prefs[KEY_MEMORIES])
            val updated = upsertMemoryEntry(current, entry)
            prefs[KEY_MEMORIES] = repositoryJson.encodeToString(updated)
        }
    }

    override suspend fun deleteMemory(id: String) {
        dataStore.edit { prefs ->
            val current = decodeMemoriesOrEmpty(prefs[KEY_MEMORIES])
            val updated = current.filterNot { it.id == id }
            prefs[KEY_MEMORIES] = repositoryJson.encodeToString(updated)
        }
    }

    override suspend fun saveRecentDraft(draft: DraftMessage) {
        dataStore.edit { prefs ->
            val current = decodeDraftsOrEmpty(prefs[KEY_RECENT_DRAFTS])
            val updated = addRecentDraft(current, draft, MAX_RECENT_DRAFTS)
            prefs[KEY_RECENT_DRAFTS] = repositoryJson.encodeToString(updated)
        }
    }

    override suspend fun getRecentDrafts(): List<DraftMessage> = recentDraftsFlow.first()

    override suspend fun clearRecentDrafts() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_RECENT_DRAFTS)
        }
    }

    private companion object {
        val KEY_USER_PROFILE = stringPreferencesKey("user_profile_json")
        val KEY_MEMORIES = stringPreferencesKey("memories_json")
        val KEY_RECENT_DRAFTS = stringPreferencesKey("recent_drafts_json")
    }
}
