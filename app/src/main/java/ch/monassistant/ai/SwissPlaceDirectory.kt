package ch.monassistant.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.text.Normalizer

/** Nom de rue, de quartier ou de commune tel que l'écrit la Confédération, ou `null` s'il n'existe pas. */
internal fun interface PlaceDirectory {
    @Throws(IOException::class)
    suspend fun officialName(name: String): String?
}

/**
 * Annuaire officiel suisse (swisstopo) : gratuit, sans clé ni compte. Il ne reçoit que le nom du lieu,
 * jamais le message. C'est une preuve, là où un modèle peut se tromper avec assurance.
 */
internal class SwissPlaceDirectory(private val httpClient: OkHttpClient) : PlaceDirectory {

    override suspend fun officialName(name: String): String? {
        val url = SEARCH_URL.toHttpUrl().newBuilder()
            .addQueryParameter("searchText", name)
            .addQueryParameter("type", "locations")
            .addQueryParameter("limit", "8")
            .build()
        val reply = httpClient.fetch(Request.Builder().url(url).build())
        if (!reply.isSuccess) throw IOException("Annuaire indisponible (${reply.code})")
        return findOfficialName(reply.body, name)
    }

    companion object {
        private const val SEARCH_URL = "https://api3.geo.admin.ch/rest/services/api/SearchServer"
        private const val MIN_LETTERS = 4
        private val json = Json { ignoreUnknownKeys = true }
        private val htmlTag = Regex("<[^>]+>")

        /** Tous les mots doivent se suivre dans un résultat exact ; une réponse « approchante » ne prouve rien. */
        internal fun findOfficialName(rawJson: String, name: String): String? {
            val words = fold(name).split(Regex("[^\\p{L}\\p{Nd}]+")).filter { it.isNotBlank() }
            if (words.sumOf { it.length } < MIN_LETTERS) return null
            val root = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull() ?: return null
            if ((root["fuzzy"] as? JsonPrimitive)?.content == "true") return null
            val pattern = Regex(
                words.joinToString("[^\\p{L}\\p{Nd}]{1,3}", "(?<![\\p{L}\\p{Nd}])", "(?![\\p{L}\\p{Nd}])") { Regex.escape(it) }
            )
            return (root["results"] as? JsonArray).orEmpty().firstNotNullOfOrNull { result ->
                val attrs = (result as? JsonObject)?.get("attrs") as? JsonObject
                val label = (attrs?.get("label") as? JsonPrimitive)?.content?.replace(htmlTag, "").orEmpty()
                val readable = Normalizer.normalize(label, Normalizer.Form.NFC)
                pattern.find(fold(readable))?.let { readable.substring(it.range).withoutCapitals() }
            }
        }

        /** Minuscules sans accents, une lettre pour une lettre : les positions restent celles du texte. */
        private fun fold(text: String): String =
            Normalizer.normalize(text, Normalizer.Form.NFC).map { char ->
                Normalizer.normalize(char.toString(), Normalizer.Form.NFD).first().lowercaseChar()
            }.joinToString("")

        /** L'annuaire écrit « Rue Henri-MUSSARD ». */
        private fun String.withoutCapitals(): String = Regex("\\p{Lu}{3,}").replace(this) { match ->
            match.value.first() + match.value.drop(1).lowercase()
        }
    }
}
