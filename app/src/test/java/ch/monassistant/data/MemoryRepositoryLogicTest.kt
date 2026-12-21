package ch.monassistant.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import ch.monassistant.core.model.DraftLanguage
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.MemoryCategory
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.UserProfile
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MemoryRepositoryLogicTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun `normalizeMemoryLabel collapses accents punctuation casing and whitespace`() {
        assertEquals(
            normalizeMemoryLabel("Immeuble Henry-Moussard"),
            normalizeMemoryLabel("  immeuble   henry moussard ")
        )
        assertEquals(
            normalizeMemoryLabel("Résidence Étoile"),
            normalizeMemoryLabel("residence etoile")
        )
        assertNotEquals(
            normalizeMemoryLabel("Chantier Carouge"),
            normalizeMemoryLabel("Chantier Meyrin")
        )
    }

    @Test
    fun `upsertMemoryEntry deduplicates by normalized category and label or by id`() {
        val initial = listOf(
            MemoryEntry(
                id = "m1",
                category = MemoryCategory.BUILDING,
                label = "Immeuble Henry-Moussard",
                value = "Rue Henry-Moussard 12",
                updatedAtMs = 100L
            ),
            MemoryEntry(
                id = "m2",
                category = MemoryCategory.CONTACT,
                label = "Immeuble Henry-Moussard",
                value = "Concierge Michel",
                updatedAtMs = 150L
            )
        )

        // Different id, same category + normalized label -> deduplicates BUILDING entry, keeps CONTACT entry
        val afterSemanticUpsert = upsertMemoryEntry(
            existing = initial,
            incoming = MemoryEntry(
                id = "m3",
                category = MemoryCategory.BUILDING,
                label = "immeuble henry moussard",
                value = "Rue Henry-Moussard 12, Genève",
                updatedAtMs = 300L
            )
        )

        assertEquals(2, afterSemanticUpsert.size)
        assertEquals("m3", afterSemanticUpsert.first().id)
        assertEquals("Rue Henry-Moussard 12, Genève", afterSemanticUpsert.first().value)
        assertEquals("m2", afterSemanticUpsert[1].id)

        // Same id with renamed label -> deduplicates by id
        val afterIdUpsert = upsertMemoryEntry(
            existing = afterSemanticUpsert,
            incoming = MemoryEntry(
                id = "m2",
                category = MemoryCategory.CONTACT,
                label = "Michel Concierge",
                value = "079 000 00 00",
                updatedAtMs = 500L
            )
        )

        assertEquals(2, afterIdUpsert.size)
        assertEquals("m2", afterIdUpsert.first().id)
        assertEquals("079 000 00 00", afterIdUpsert.first().value)
    }

    @Test
    fun `upsertMemoryEntry preserves newer timestamp when stale update arrives`() {
        val existing = listOf(
            MemoryEntry(
                id = "m1",
                category = MemoryCategory.ADDRESS,
                label = "Bureau",
                value = "Nouvelle adresse",
                updatedAtMs = 500L
            )
        )

        val result = upsertMemoryEntry(
            existing = existing,
            incoming = MemoryEntry(
                id = "m1",
                category = MemoryCategory.ADDRESS,
                label = "Bureau",
                value = "Ancienne adresse",
                updatedAtMs = 200L
            )
        )

        assertEquals(1, result.size)
        assertEquals("Nouvelle adresse", result.first().value)
        assertEquals(500L, result.first().updatedAtMs)
    }

    @Test
    fun `addRecentDraft caps at 10 newest first and deduplicates by id`() {
        var drafts = emptyList<DraftMessage>()
        for (i in 1..12) {
            drafts = addRecentDraft(
                existing = drafts,
                incoming = DraftMessage(
                    id = "d$i",
                    body = "Message $i",
                    createdAtMs = 1000L + i
                )
            )
        }

        assertEquals(10, drafts.size)
        assertEquals("d12", drafts.first().id)
        assertEquals("d3", drafts.last().id)

        // Updating d5 moves it to top without exceeding 10 items
        val updated = addRecentDraft(
            existing = drafts,
            incoming = DraftMessage(
                id = "d5",
                body = "Message 5 modifié",
                createdAtMs = 2000L
            )
        )
        assertEquals(10, updated.size)
        assertEquals("d5", updated.first().id)
        assertEquals("Message 5 modifié", updated.first().body)
        assertEquals(1, updated.count { it.id == "d5" })
    }

    @Test
    fun `addRecentDraft preserves newest-first order when timestamps match`() {
        var drafts = emptyList<DraftMessage>()
        drafts = addRecentDraft(drafts, DraftMessage(id = "a", body = "A", createdAtMs = 1000L))
        drafts = addRecentDraft(drafts, DraftMessage(id = "b", body = "B", createdAtMs = 1000L))
        drafts = addRecentDraft(drafts, DraftMessage(id = "c", body = "C", createdAtMs = 1000L))

        assertEquals(listOf("c", "b", "a"), drafts.map { it.id })
    }

    @Test
    fun `corrupt JSON decoding falls back safely without crashing`() {
        assertEquals(UserProfile(), decodeProfileOrDefault("{not-valid-json"))
        assertEquals(emptyList<MemoryEntry>(), decodeMemoriesOrEmpty("[{\"id\":"))
        assertEquals(emptyList<DraftMessage>(), decodeDraftsOrEmpty("corrupt"))
        assertEquals(UserProfile(), decodeProfileOrDefault(null))
        assertEquals(emptyList<MemoryEntry>(), decodeMemoriesOrEmpty(""))
        assertEquals(emptyList<DraftMessage>(), decodeDraftsOrEmpty("   "))
    }

    @Test
    fun `DataStoreMemoryRepository persists profile memories and capped recent drafts`() = runTest {
        val storeFile = File(tempFolder.root, "repo_test.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { storeFile }
        )
        val repository = DataStoreMemoryRepository(dataStore)

        val profile = UserProfile(
            firstName = "Manuel",
            signature = "Cordialement,\nManuel",
            enzoSetupCompleted = true,
            dadOnboardingCompleted = true
        )
        repository.saveProfile(profile)
        assertEquals(profile, repository.getProfile())

        repository.upsertMemory(
            MemoryEntry(
                id = "1",
                category = MemoryCategory.BUILDING,
                label = "Immeuble Henry-Moussard",
                value = "Genève",
                updatedAtMs = 100L
            )
        )
        repository.upsertMemory(
            MemoryEntry(
                id = "2",
                category = MemoryCategory.BUILDING,
                label = "immeuble henry moussard",
                value = "Rue Henry-Moussard 12, Genève",
                updatedAtMs = 200L
            )
        )
        val memories = repository.getMemories()
        assertEquals(1, memories.size)
        assertEquals("Rue Henry-Moussard 12, Genève", memories.first().value)

        repository.deleteMemory("2")
        assertTrue(repository.getMemories().isEmpty())

        for (i in 1..12) {
            repository.saveRecentDraft(
                DraftMessage(
                    id = "draft-$i",
                    subject = "Objet $i",
                    body = "Corps $i",
                    language = DraftLanguage.FRENCH,
                    createdAtMs = i.toLong()
                )
            )
        }
        val drafts = repository.getRecentDrafts()
        assertEquals(10, drafts.size)
        assertEquals("draft-12", drafts.first().id)
        assertEquals("draft-3", drafts.last().id)

        repository.clearRecentDrafts()
        assertTrue(repository.getRecentDrafts().isEmpty())
    }
}
