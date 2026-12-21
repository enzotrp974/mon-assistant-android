package ch.monassistant.accessibility

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import ch.monassistant.core.contracts.ContactsLookup
import ch.monassistant.core.model.ContactMatch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.Normalizer

/**
 * Local on-demand ContactsContract lookup supporting accent-insensitive name
 * and organization matching without ever exporting the full address book.
 */
class AndroidContactsLookup(context: Context) : ContactsLookup {

    private val appContext = context.applicationContext

    private data class CandidateContact(
        val id: Long,
        val displayName: String,
        val company: String = ""
    )

    override suspend fun searchContacts(query: String, limit: Int): List<ContactMatch> {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || limit <= 0) return emptyList()

        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_CONTACTS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }

        return withContext(Dispatchers.IO) {
            try {
                queryContactsLocally(trimmed, limit)
            } catch (_: SecurityException) {
                emptyList()
            }
        }
    }

    private fun queryContactsLocally(query: String, limit: Int): List<ContactMatch> {
        val resolver = appContext.contentResolver
        val candidates = LinkedHashMap<Long, CandidateContact>()

        // 1. Native ContactsContract filter (handles display names, phones, and emails).
        val filterUri = Uri.withAppendedPath(
            ContactsContract.Contacts.CONTENT_FILTER_URI,
            Uri.encode(query)
        )
        resolver.query(
            filterUri,
            arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY
            ),
            null,
            null,
            null
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.Contacts._ID)
            val nameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
            while (cursor.moveToNext()) {
                val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                if (name.isNotBlank()) {
                    candidates[id] = CandidateContact(id = id, displayName = name)
                }
            }
        }

        // 2. Scan contacts + organizations for accent-folded / fuzzy / company queries.
        val orgByContactId = loadOrganizations()
        resolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(
                ContactsContract.Contacts._ID,
                ContactsContract.Contacts.DISPLAY_NAME_PRIMARY
            ),
            null,
            null,
            null
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.Contacts._ID)
            val nameIdx = cursor.getColumnIndex(ContactsContract.Contacts.DISPLAY_NAME_PRIMARY)
            while (cursor.moveToNext()) {
                val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                val name = if (nameIdx >= 0) cursor.getString(nameIdx).orEmpty() else ""
                val company = orgByContactId[id].orEmpty()
                if (name.isNotBlank() && (id in candidates || scoreMatch(query, name, company) > 0)) {
                    candidates[id] = CandidateContact(
                        id = id,
                        displayName = name,
                        company = company
                    )
                }
            }
        }

        val ranked = candidates.values
            .map { candidate ->
                val company = candidate.company.ifEmpty { orgByContactId[candidate.id].orEmpty() }
                candidate.copy(company = company) to scoreMatch(query, candidate.displayName, company)
            }
            .sortedByDescending { it.second }
            .take(limit)
            .map { it.first }

        return ranked.map { candidate ->
            ContactMatch(
                displayName = candidate.displayName,
                phoneNumbers = loadPhones(candidate.id),
                emails = loadEmails(candidate.id),
                company = candidate.company
            )
        }
    }

    private fun loadOrganizations(): Map<Long, String> {
        val result = HashMap<Long, String>()
        appContext.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.Data.CONTACT_ID,
                ContactsContract.CommonDataKinds.Organization.COMPANY
            ),
            "${ContactsContract.Data.MIMETYPE} = ?",
            arrayOf(ContactsContract.CommonDataKinds.Organization.CONTENT_ITEM_TYPE),
            null
        )?.use { cursor ->
            val idIdx = cursor.getColumnIndex(ContactsContract.Data.CONTACT_ID)
            val compIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Organization.COMPANY)
            while (cursor.moveToNext()) {
                val id = if (idIdx >= 0) cursor.getLong(idIdx) else continue
                val company = if (compIdx >= 0) cursor.getString(compIdx).orEmpty().trim() else ""
                if (company.isNotEmpty() && id !in result) {
                    result[id] = company
                }
            }
        }
        return result
    }

    private fun loadPhones(contactId: Long): List<String> {
        val phones = LinkedHashSet<String>()
        appContext.contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
            arrayOf(contactId.toString()),
            null
        )?.use { cursor ->
            val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
            while (cursor.moveToNext()) {
                val number = if (numIdx >= 0) cursor.getString(numIdx).orEmpty().trim() else ""
                if (number.isNotEmpty()) {
                    phones.add(number)
                }
            }
        }
        return phones.toList()
    }

    private fun loadEmails(contactId: Long): List<String> {
        val emails = LinkedHashSet<String>()
        appContext.contentResolver.query(
            ContactsContract.CommonDataKinds.Email.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Email.ADDRESS),
            "${ContactsContract.CommonDataKinds.Email.CONTACT_ID} = ?",
            arrayOf(contactId.toString()),
            null
        )?.use { cursor ->
            val addrIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Email.ADDRESS)
            while (cursor.moveToNext()) {
                val email = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty().trim() else ""
                if (email.isNotEmpty()) {
                    emails.add(email)
                }
            }
        }
        return emails.toList()
    }

    companion object {
        private val combiningMarks = Regex("\\p{InCombiningDiacriticalMarks}+")

        internal fun normalizeForSearch(value: String): String {
            val decomposed = Normalizer.normalize(value.trim().lowercase(), Normalizer.Form.NFD)
            return combiningMarks.replace(decomposed, "")
        }

        internal fun scoreMatch(query: String, displayName: String, company: String = ""): Int {
            val q = normalizeForSearch(query)
            if (q.isEmpty()) return 0

            val name = normalizeForSearch(displayName)
            val org = normalizeForSearch(company)

            var score = 0
            if (name == q) score += 100
            else if (name.startsWith(q)) score += 75
            else if (name.contains(q)) score += 50

            if (org.isNotEmpty()) {
                if (org == q) score += 80
                else if (org.startsWith(q)) score += 60
                else if (org.contains(q)) score += 40
            }

            val queryTokens = q.split(' ').filter { it.isNotBlank() }
            if (queryTokens.size > 1) {
                val combined = "$name $org"
                if (queryTokens.all { combined.contains(it) }) {
                    score += 45
                }
            }
            return score
        }
    }
}
