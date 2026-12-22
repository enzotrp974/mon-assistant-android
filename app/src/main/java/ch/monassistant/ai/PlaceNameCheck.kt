package ch.monassistant.ai

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.IOException

/** Un lieu repéré dans le message, avec les orthographes que Gemini juge possibles. */
internal data class PlaceGuess(val text: String, val spellings: List<String>)

internal data class PlaceGuesses(val places: List<PlaceGuess>, val hasOtherNames: Boolean)

/** Ce que l'annuaire a prouvé, et s'il reste des noms qu'il ne connaît pas (régie, entreprise, étranger). */
internal data class PlaceReview(val facts: List<ReviewedFact>, val hasUnknownNames: Boolean)

/**
 * Le répertoire officiel livré avec l'app retrouve le nom à l'oreille. S'il ne le connaît pas (reste de la
 * Suisse), Gemini propose des orthographes et l'annuaire en ligne tranche : le modèle n'a jamais le dernier mot.
 */
internal class PlaceNameCheck(
    private val directory: PlaceDirectory,
    private val placesByEar: () -> PlacesByEar = { PlacesByEar.shared }
) {

    /** [lastWords] : ce qu'il vient de dire. « À Genève » répond à la question posée sur un nom. */
    suspend fun review(guesses: PlaceGuesses, lastWords: String = ""): PlaceReview = coroutineScope {
        val facts = guesses.places.take(MAX_PLACES).map { place -> async { check(place, lastWords) } }.awaitAll()
        PlaceReview(
            facts = facts.filterNotNull(),
            hasUnknownNames = guesses.hasOtherNames || facts.any { it == null } || guesses.places.size > MAX_PLACES
        )
    }

    private suspend fun check(place: PlaceGuess, lastWords: String): ReviewedFact? = coroutineScope {
        val name = coreName(place.text)
        if (name.isBlank()) return@coroutineScope null
        when (val heard = placesByEar().find(name)) {
            is PlacesByEar.Match.Found -> return@coroutineScope proven(name, heard.name)
            is PlacesByEar.Match.Ambiguous -> return@coroutineScope settledBy(lastWords, heard)?.let { proven(name, it) }
                ?: doubt(name, heard.names, heard.regions)
            null -> Unit
        }
        lookUp(name)?.let { official -> return@coroutineScope proven(name, official) }

        val found = place.spellings.map(::coreName)
            .filter { it.isNotBlank() && DraftProofreading.isSafeSpellingFix(name, it) }
            .distinctBy { DraftProofreading.normalize(it) }
            .take(MAX_SPELLINGS)
            .map { spelling -> async { (placesByEar().find(spelling) as? PlacesByEar.Match.Found)?.name ?: lookUp(spelling) } }
            .awaitAll()
            .filterNotNull()
            .distinctBy { DraftProofreading.normalize(it) }
        when (found.size) {
            0 -> null
            1 -> proven(name, found.single())
            else -> doubt(name, found, regions = emptyList())
        }
    }

    private fun settledBy(lastWords: String, heard: PlacesByEar.Match.Ambiguous): String? {
        val said = " ${DraftProofreading.normalize(lastWords)} "
        return heard.names.zip(heard.regions).filter { (_, region) -> " ${DraftProofreading.normalize(region)} " in said }
            .map { it.first }.singleOrNull()
    }

    /** Il entend la question, il ne la lit pas : deux noms qui se disent pareil se distinguent par l'endroit. */
    private fun doubt(name: String, names: List<String>, regions: List<String>): ReviewedFact {
        val soundAlike = PlacesByEar.soundOf(names[0]) == PlacesByEar.soundOf(names[1])
        val question = when {
            !soundAlike -> "« ${names[0]} » ou « ${names[1]} » ?"
            regions.distinct().size == 2 -> "c'est ${canton(regions[0])}, ou ${canton(regions[1])} ?"
            else -> "c'est dans quelle ville ?"
        }
        return ReviewedFact(name, FactStatus.DOUBT, detail = question, isProven = true)
    }

    private fun canton(region: String) =
        "dans le canton ${if (region == "Valais" || region == "Jura") "du" else "de"} $region"

    private suspend fun lookUp(name: String): String? = try {
        directory.officialName(name)
    } catch (_: IOException) {
        null
    }

    private fun proven(name: String, official: String): ReviewedFact {
        val spelled = if (name.first().isLowerCase()) official.replaceFirstChar { it.lowercase() } else official
        return if (spelled.equals(name, ignoreCase = true)) {
            ReviewedFact(name, FactStatus.OK, detail = SOURCE, isProven = true)
        } else {
            ReviewedFact(name, FactStatus.CORRECTED, correction = spelled, detail = SOURCE, isProven = true)
        }
    }

    companion object {
        private const val MAX_PLACES = 4
        private const val MAX_SPELLINGS = 5
        private const val SOURCE = "répertoire officiel suisse"
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        /** « l'immeuble Henri Mussard » : l'annuaire connaît la rue, pas le mot « immeuble ». */
        private val genericStart = Regex(
            "(?iu)^(?:à |au |aux |dans |chez )?(?:l['’]|le |la |les )?" +
                "(?:immeuble|résidence|bâtiment|quartier|commune|village|ville)(?: de la | des | du | de | d['’]| )"
        )
        private val houseNumber = Regex("(?iu)[,\\s]+\\d+\\s?[a-z]?(?=$|[,\\s]).*$")

        internal fun coreName(text: String): String =
            text.trim().replace(genericStart, "").replace(houseNumber, "").trim(' ', ',', '.', '«', '»', '"')

        /** Mode express : les rues sont corrigées sur place, sans attendre ni poser de question. */
        fun withOfficialStreets(text: String, places: PlacesByEar = PlacesByEar.shared): String =
            PlacesByEar.streetsIn(text).map(::coreName).fold(text) { current, street ->
                when (val match = places.find(street)) {
                    is PlacesByEar.Match.Found -> current.replace(street, match.name)
                    else -> current
                }
            }

        fun parseGuesses(raw: String): PlaceGuesses? {
            val start = raw.indexOf('{')
            val end = raw.lastIndexOf('}')
            if (start < 0 || end <= start) return null
            val root = runCatching { json.parseToJsonElement(raw.substring(start, end + 1)).jsonObject }.getOrNull()
                ?: return null
            val places = root["lieux"] as? JsonArray ?: return null
            return PlaceGuesses(
                places = places.mapNotNull { element ->
                    val place = element as? JsonObject ?: return@mapNotNull null
                    val text = (place["texte"] as? JsonPrimitive)?.content?.trim().orEmpty()
                    if (text.length < 3) return@mapNotNull null
                    PlaceGuess(
                        text = text,
                        spellings = (place["orthographes"] as? JsonArray).orEmpty()
                            .mapNotNull { (it as? JsonPrimitive)?.content?.trim() }
                    )
                },
                hasOtherNames = (root["autres"] as? JsonArray).orEmpty().isNotEmpty()
            )
        }
    }
}
