package ch.monassistant.ai

import ch.monassistant.core.model.DraftCheck
import ch.monassistant.core.model.DraftCheckStatus
import ch.monassistant.core.model.DraftMessage
import ch.monassistant.core.model.MemoryEntry
import ch.monassistant.core.model.UserProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.text.Normalizer
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

internal enum class FactStatus { OK, CORRECTED, DOUBT }

/** Un point relu dans le message ; [isProven] exige une vraie source, jamais la parole du modèle. */
internal data class ReviewedFact(
    val text: String,
    val status: FactStatus,
    val correction: String = "",
    val detail: String = "",
    val isProven: Boolean
) {
    /** Même lieu, ou un morceau de ce lieu. « Régie de Carouge » n'est pas couverte par « Carouge ». */
    fun isCoveredBy(others: List<ReviewedFact>): Boolean {
        val mine = DraftProofreading.normalize(PlaceNameCheck.coreName(text))
        return others.any { other -> " $mine " in " ${DraftProofreading.normalize(PlaceNameCheck.coreName(other.text))} " }
    }
}

/**
 * Règles locales de la seconde lecture. Il ne peut pas repérer une erreur à l'écrit : rien n'est donc
 * annoncé « vérifié » sans vraie recherche internet, et un chiffre n'est jamais changé en silence.
 */
internal object DraftProofreading {

    const val MAX_CHECKS = 4
    private const val MAX_FRAGMENT_LENGTH = 90
    private const val MAX_EDIT_RATIO = 0.25
    private const val MIN_SOUNDS = 2

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val placeCues = Regex(
        "(?iu)\\b(rue|avenue|av\\.|chemin|ch\\.|route|rte|place|quai|boulevard|bd|impasse|allée|immeuble|" +
            "résidence|régie|entreprise|société|sàrl|gmbh|hôpital|clinique|école|restaurant|hôtel|rua|avenida|prédio)(?=\\s|$)"
    )
    private val properNoun = Regex("\\p{Lu}[\\p{L}]+(?:[-'’]\\p{L}+)*")
    /** « Je passe à Troinex » se vérifie ; « dis à Paulo » non. */
    private val goingSomewhere = Regex(
        "(?iu)\\b(passe|passer|passerai|vais|aller|irai|suis|serai|viens|venir|viendrai|arrive|arriverai|habite|travaille|" +
            "chantier|rendez-vous|livrer|vou|estou|passo|moro|trabalho)\\b[^.!?\\n]{0,30}?\\s(à|vers|em|no|na)\\s+$"
    )
    private val greetings = setOf(
        "bonjour", "bonsoir", "salut", "coucou", "cher", "chere", "chers", "cheres", "hello", "merci",
        "ola", "bom", "boa", "caro", "cara", "obrigado", "monsieur", "madame", "mme", "m", "mr", "senhor", "senhora"
    )
    private val commonCapitalized = greetings + setOf(
        "whatsapp", "gmail", "sms", "internet", "google", "noel", "paques", "suisse", "portugal", "france",
        "objet", "je", "vous", "tu", "nous"
    )

    /** Un message sans lieu ni nom nouveau part directement : inutile de le faire attendre. */
    fun needsWebCheck(draft: DraftMessage, profile: UserProfile, memories: List<MemoryEntry>): Boolean {
        val text = listOfNotNull(draft.subject, draft.body).joinToString("\n")
        val known = normalize(
            buildString {
                append(profile.firstName).append(' ').append(profile.fullName).append(' ')
                append(profile.signature).append(' ').append(profile.address).append(' ')
                memories.forEach { append(it.label).append(' ').append(it.value).append(' ') }
            }
        ).split(' ').toSet()

        val unknownNames = unknownProperNouns(text, known)
        if (unknownNames.isEmpty()) return false
        // Un simple prénom d'interlocuteur (« Dis à Paulo… ») ne se vérifie pas sur internet.
        return placeCues.containsMatchIn(text) || unknownNames.any { '-' in it } ||
            unknownNames.zipWithNext().any { (first, second) -> "$first $second" in text } ||
            unknownNames.any { name -> goingSomewhere.containsMatchIn(text.substringBefore(name)) }
    }

    private fun unknownProperNouns(text: String, known: Set<String>): List<String> {
        val result = mutableListOf<String>()
        text.lines().forEach { line ->
            properNoun.findAll(line).forEach { match ->
                val before = line.substring(0, match.range.first).trimEnd()
                val startsSentence = before.isEmpty() || before.last() in ".!?:«\""
                val words = normalize(match.value).split(' ').filter { it.isNotBlank() }
                val previousWord = normalize(before.substringAfterLast(' '))
                when {
                    startsSentence -> Unit
                    previousWord in greetings -> Unit
                    words.all { it in known || it in commonCapitalized } -> Unit
                    else -> result += match.value
                }
            }
        }
        return result.distinct()
    }

    /**
     * Applique la réponse du relecteur. [hasSearchEvidence] vient des métadonnées de Google, pas des
     * affirmations du modèle : sans recherche réelle, aucun fait n'est marqué vérifié ni corrigé.
     */
    fun applyReview(draft: DraftMessage, rawReview: String, hasSearchEvidence: Boolean): DraftMessage? =
        parseFacts(rawReview, hasSearchEvidence)?.let { applyFacts(draft, it) }

    fun parseFacts(rawReview: String, hasSearchEvidence: Boolean): List<ReviewedFact>? {
        val cleaned = rawReview.substringAfter("```json", rawReview).substringBefore("```").trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val root = runCatching { json.parseToJsonElement(cleaned.substring(start, end + 1)).jsonObject }
            .getOrNull() ?: return null
        val facts = root["faits"] as? JsonArray ?: return null
        return facts.mapNotNull { element ->
            val fact = element as? JsonObject ?: return@mapNotNull null
            val status = when (fact.string("statut").lowercase()) {
                "ok" -> FactStatus.OK
                "corrige", "corrigé" -> FactStatus.CORRECTED
                "doute" -> FactStatus.DOUBT
                else -> return@mapNotNull null
            }
            ReviewedFact(
                text = fact.string("texte").take(MAX_FRAGMENT_LENGTH),
                status = status,
                correction = fact.string("correction"),
                detail = fact.string("detail").take(160),
                isProven = hasSearchEvidence
            )
        }
    }

    fun applyFacts(draft: DraftMessage, facts: List<ReviewedFact>): DraftMessage {
        var subject = draft.subject
        var body = draft.body
        val checks = mutableListOf<DraftCheck>()
        var hasUnprovenClaim = false

        for (fact in facts) {
            val text = fact.text
            if (text.length < 2 || (text !in body && text !in subject.orEmpty())) continue
            when (fact.status) {
                FactStatus.OK -> if (fact.isProven) {
                    checks += DraftCheck(text, DraftCheckStatus.VERIFIED, fact.detail)
                } else {
                    hasUnprovenClaim = true
                }

                FactStatus.CORRECTED -> {
                    val replacement = fact.correction
                    val wholeWords = wholeWords(text)
                    when {
                        replacement.isBlank() || replacement == text -> Unit
                        fact.isProven && (isSafeSpellingFix(text, replacement) || soundsTheSame(text, replacement)) &&
                            (wholeWords.containsMatchIn(body) || wholeWords.containsMatchIn(subject.orEmpty())) -> {
                            body = wholeWords.replace(body) { replacement }
                            subject = subject?.let { wholeWords.replace(it) { replacement } }
                            checks += DraftCheck(replacement, DraftCheckStatus.CORRECTED, fact.detail)
                        }
                        else -> checks += DraftCheck(
                            label = text,
                            status = DraftCheckStatus.TO_CONFIRM,
                            detail = PlaceQuestions.found(replacement.take(MAX_FRAGMENT_LENGTH), draft.language)
                        )
                    }
                }

                FactStatus.DOUBT -> checks += DraftCheck(text, DraftCheckStatus.TO_CONFIRM, fact.detail)
            }
        }

        if (hasUnprovenClaim) checks += namesNotChecked
        return draft.copy(subject = subject, body = body, checks = mergeChecks(checks, draft.checks))
    }

    val namesNotChecked = DraftCheck(
        label = "Noms et adresses",
        status = DraftCheckStatus.NOT_CHECKED,
        detail = "pas tous vérifiés"
    )

    /** « Val » ne doit pas toucher « Valérie ». */
    private fun wholeWords(text: String) =
        Regex("(?<![\\p{L}\\p{Nd}])${Regex.escape(text)}(?![\\p{L}\\p{Nd}])")

    /** Les doutes d'abord, puis les corrections : c'est ce qu'il doit entendre. */
    fun mergeChecks(vararg groups: List<DraftCheck>): List<DraftCheck> {
        val order = listOf(
            DraftCheckStatus.TO_CONFIRM,
            DraftCheckStatus.CORRECTED,
            DraftCheckStatus.NOT_CHECKED,
            DraftCheckStatus.VERIFIED
        )
        return groups.flatMap { it }
            .sortedBy { order.indexOf(it.status) }
            .distinctBy { normalize(it.label) }
            .take(MAX_CHECKS)
    }

    /**
     * Une correction automatique reste une retouche d'orthographe : mêmes chiffres, même première lettre,
     * texte très proche. « Nyon » et « Lyon » sont deux villes : là, on lui demande.
     */
    fun isSafeSpellingFix(from: String, to: String): Boolean {
        if (from.length < 3 || to.length > MAX_FRAGMENT_LENGTH || '\n' in to) return false
        if (from.filter(Char::isDigit) != to.filter(Char::isDigit)) return false
        val a = normalize(from)
        val b = normalize(to)
        if (a.firstOrNull() != b.firstOrNull()) return false
        return levenshtein(a, b) <= maxOf(a.length, b.length) * MAX_EDIT_RATIO
    }

    /** « Mairin » et « Meyrin » se disent pareil : lui demander lequel choisir n'aurait aucun sens. */
    private fun soundsTheSame(from: String, to: String): Boolean =
        to.length <= MAX_FRAGMENT_LENGTH && '\n' !in to && from.filter(Char::isDigit) == to.filter(Char::isDigit) &&
            PlacesByEar.soundOf(from).let { it.length >= MIN_SOUNDS && it == PlacesByEar.soundOf(to) }

    private fun levenshtein(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(current[j - 1] + 1, previous[j] + 1, previous[j - 1] + cost)
            }
            previous = current
        }
        return previous[b.length]
    }

    fun normalize(text: String): String {
        return Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
    }

    private fun JsonObject.string(key: String): String =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim().orEmpty()
}

/** Dates du message : « mardi 14 janvier » alors que le 14 est un jeudi se voit sans internet. */
internal object DateCoherence {

    private val frenchDays = listOf("lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche")
    private val portugueseDays = listOf(
        "segunda-feira", "terça-feira", "quarta-feira", "quinta-feira", "sexta-feira", "sábado", "domingo"
    )
    private val frenchMonths = listOf(
        "janvier", "février", "mars", "avril", "mai", "juin", "juillet", "août", "septembre", "octobre",
        "novembre", "décembre"
    )
    private val portugueseMonths = listOf(
        "janeiro", "fevereiro", "março", "abril", "maio", "junho", "julho", "agosto", "setembro", "outubro",
        "novembro", "dezembro"
    )

    private val datePattern = Regex(
        "(?iu)(${(frenchDays + portugueseDays).joinToString("|")}),?\\s+(?:le\\s+|dia\\s+)?(\\d{1,2})(?:er)?\\s+(?:de\\s+)?" +
            "(${(frenchMonths + portugueseMonths).joinToString("|")})(?:\\s+(?:de\\s+)?(\\d{4}))?"
    )

    /** « mardi 14 » sans mois, seulement quand la suite montre que 14 est bien un jour (pas « 14h »). */
    private val dayOnlyPattern = Regex(
        "(?iu)(${(frenchDays + portugueseDays).joinToString("|")})\\s+(?:le\\s+|dia\\s+)?(\\d{1,2})" +
            "(?=\\s*(?:$|[,;!?)\\n]|\\.(?!\\d))|\\s+(?:à|au|vers|pour|après|avant|dès|matin|midi|soir|prochain|et|ou|si|" +
            "dans|chez|entre|às|ao|de manhã|à tarde)(?!\\p{L}))"
    )

    fun check(text: String, today: LocalDate = LocalDate.now()): List<DraftCheck> =
        checkFullDates(text, today) + checkDaysWithoutMonth(text, today)

    private fun checkDaysWithoutMonth(text: String, today: LocalDate): List<DraftCheck> {
        return dayOnlyPattern.findAll(text).mapNotNull { match ->
            val (dayName, dayNumber) = match.destructured
            val written = indexIn(frenchDays, portugueseDays, dayName)
            // Le mois n'est pas écrit : un seul mois proche qui colle suffit.
            val nearby = (-1L..2L).mapNotNull { offset ->
                val month = today.plusMonths(offset)
                runCatching { month.withDayOfMonth(dayNumber.toInt()) }.getOrNull()
            }
            if (nearby.any { it.dayOfWeek.value - 1 == written }) return@mapNotNull null
            val next = nearby.firstOrNull { !it.isBefore(today) }
            val isPortuguese = portugueseDays.any { it.equals(dayName, ignoreCase = true) }
            val detail = when {
                next == null && isPortuguese -> "esta data não existe"
                next == null -> "cette date n'existe pas"
                isPortuguese -> "o próximo dia $dayNumber é ${portugueseDays[next.dayOfWeek.value - 1]}"
                else -> "le prochain $dayNumber est un ${frenchDays[next.dayOfWeek.value - 1]}"
            }
            DraftCheck(match.value, DraftCheckStatus.TO_CONFIRM, detail)
        }.toList()
    }

    private fun checkFullDates(text: String, today: LocalDate): List<DraftCheck> {
        return datePattern.findAll(text).mapNotNull { match ->
            val (dayName, dayNumber, monthName, year) = match.destructured
            val isPortuguese = portugueseDays.any { it.equals(dayName, ignoreCase = true) }
            val month = indexIn(frenchMonths, portugueseMonths, monthName) + 1
            val date = resolveDate(dayNumber.toInt(), month, year.toIntOrNull(), today)
                ?: return@mapNotNull DraftCheck(
                    match.value,
                    DraftCheckStatus.TO_CONFIRM,
                    if (isPortuguese) "esta data não existe" else "cette date n'existe pas"
                )
            val written = indexIn(frenchDays, portugueseDays, dayName)
            val real = date.dayOfWeek.value - 1
            if (written == real) return@mapNotNull null
            val detail = if (isPortuguese) {
                "o dia $dayNumber de $monthName é ${portugueseDays[real]}"
            } else {
                "le $dayNumber $monthName est un ${frenchDays[real]}"
            }
            DraftCheck(match.value, DraftCheckStatus.TO_CONFIRM, detail)
        }.toList()
    }

    /** Sans année écrite, on prend l'occurrence la plus proche d'aujourd'hui. */
    private fun resolveDate(day: Int, month: Int, year: Int?, today: LocalDate): LocalDate? {
        val years = if (year != null) listOf(year) else listOf(today.year, today.year + 1, today.year - 1)
        return years.mapNotNull {
            try {
                LocalDate.of(it, month, day)
            } catch (_: DateTimeException) {
                null
            }
        }.minByOrNull { abs(it.toEpochDay() - today.toEpochDay()) }
    }

    private fun indexIn(french: List<String>, portuguese: List<String>, value: String): Int {
        val index = french.indexOfFirst { it.equals(value, ignoreCase = true) }
        return if (index >= 0) index else portuguese.indexOfFirst { it.equals(value, ignoreCase = true) }
    }

    private val nowFormatter = DateTimeFormatter.ofPattern("EEEE d MMMM yyyy, HH:mm", Locale.FRENCH)

    /** « mardi 22 décembre 2026, 14:05 » : sans cette ligne, « demain » ne veut rien dire pour Gemini. */
    fun describeNow(now: LocalDateTime = LocalDateTime.now()): String = nowFormatter.format(now)
}
