package ch.monassistant.ai

import java.text.Normalizer

/**
 * Rues, communes et localités de Suisse romande (répertoire officiel, © swisstopo), livrées avec l'app :
 * retrouver « Henri-Mussard » quand la dictée a entendu « Henri Moussart » ne dépend ni du réseau ni d'un quota.
 * Chaque ligne donne le nom et sa sonorité déjà calculée : le téléphone charge tout en une fraction de seconde.
 */
internal class PlacesByEar(lines: Sequence<String>) {

    sealed interface Match {
        /** [name] est l'orthographe officielle, qu'il l'ait déjà bien écrite ou non. */
        data class Found(val name: String) : Match
        /** [regions] suit l'ordre de [names] : à l'oreille, c'est souvent la seule différence. */
        data class Ambiguous(val names: List<String>, val regions: List<String>) : Match
    }

    private class Place(val name: String, val sound: String, val section: String) {
        val isNearby = section == HOME_SECTION
        val region = regionNames[section].orEmpty()
        val type = streetType(name)
        val core = if (type.isEmpty()) name else name.drop(type.length).trimStart()
        val plainCore = plain(core)
        val letters = plainCore.replace(" ", "")
        val plainName = if (type.isEmpty()) plainCore else plain(name)
    }

    private val places: List<Place>
    private val bySoundStart: Map<Char?, List<Place>>

    /** « Plainpalais » ou « Mussard » : un quartier n'existe souvent que dans le nom de ses rues. */
    private val nearbyWords: Map<String, List<String>>

    init {
        var section = ""
        val found = mutableListOf<Place>()
        val words = mutableMapOf<String, MutableList<String>>()
        for (line in lines) {
            if (line.startsWith("#")) {
                section = line
                continue
            }
            val name = line.substringBefore('\t')
            val sound = line.substringAfter('\t', "")
            if (section == WORDS_SECTION) words.getOrPut(sound) { mutableListOf() } += name
            else if (name.isNotBlank()) found += Place(name, sound, section)
        }
        places = found
        nearbyWords = words
        bySoundStart = places.groupBy { it.sound.firstOrNull() }
    }

    /** `null` : aucun lieu connu ne s'écrit ni ne se prononce ainsi. */
    fun find(spoken: String): Match? {
        val type = streetType(spoken)
        if (type.isNotEmpty()) return find(type, spoken.drop(type.length).trimStart())
        // « les Pâquis », « la Praille » : l'article reste comme il l'a dit.
        val article = leadingArticle.find(spoken)?.value.orEmpty()
        return when (val match = find("", spoken.drop(article.length))) {
            is Match.Found -> Match.Found(article + match.name)
            is Match.Ambiguous -> match.copy(names = match.names.map { article + it })
            null -> null
        }
    }

    private fun find(type: String, core: String): Match? {
        val plainCore = plain(core)
        if (plainCore.length < MIN_LETTERS) return null
        fun Place.hasSameType() = type.isEmpty() || plain(this.type) == plain(type)

        val sound = soundOf(core)
        // « Carrouge » existe dans le canton de Vaud, mais se dit comme Carouge : là, c'est à lui de choisir.
        val hasNearbyTwin = bySoundStart[sound.firstOrNull()].orEmpty()
            .any { it.isNearby && it.sound == sound && it.hasSameType() && (type.isEmpty() || particleOf(it.plainCore) == particleOf(plainCore)) }
        // « Beau-Soleil » ou « Beausoleil » : la même rue, l'écriture d'ici l'emporte.
        // Mais « Lavaux » n'est pas « la Vaux » : sans l'espace, il faut encore le même son.
        val letters = plainCore.replace(" ", "")
        fun Place.isSameName() = this.plainCore == plainCore || (this.letters == letters && this.sound == sound)
        places.filter { it.isSameName() && it.hasSameType() && (it.isNearby || !hasNearbyTwin) }
            .minWithOrNull(compareBy({ !it.isNearby }, { it.plainCore != plainCore }, { it.type.isNotEmpty() }))
            ?.let { return Match.Found(it.written(type)) }
        if (type.isEmpty()) officialPart(plainCore, nearbyOnly = hasNearbyTwin)?.let { return Match.Found(it) }
        if (sound.length < MIN_SOUNDS) return null
        // Sans « rue » ni « avenue » devant, ce peut être une personne : il faut entendre exactement le même nom.
        val tolerance = if (type.isNotEmpty() && sound.length >= SOUNDS_FOR_ONE_SLIP) 1 else 0
        val alike = bySoundStart[sound.first()].orEmpty().asSequence()
            .filter { it.hasSameType() && kotlin.math.abs(it.sound.length - sound.length) <= tolerance }
            .map { it to editDistance(it.sound, sound) }
            .filter { it.second <= tolerance }
            .map { (place, slip) -> Candidate(place, slip * SLIP_WEIGHT + editDistance(place.plainCore, plainCore)) }
            .filter { it.score <= maxOf(it.place.plainCore.length, plainCore.length) * MAX_SCORE_RATIO }
            .sortedWith(compareBy({ it.score }, { !it.place.isNearby }))
            .distinctBy { it.place.plainCore }
            .toList()
        val best = alike.firstOrNull() ?: return if (type.isEmpty()) loneWord(sound, plainCore) else null
        val rivals = alike.filter { it.score <= best.score + 1 && it.place.isNearby == best.place.isNearby }
        val hasNearerRival = !best.place.isNearby && alike.any { it.place.isNearby }
        return when {
            rivals.size > 1 -> hesitate(type, rivals[0].place, rivals[1].place)
            hasNearerRival -> hesitate(type, best.place, alike.first { it.place.isNearby }.place)
            else -> Match.Found(best.place.written(type))
        }
    }

    private fun hesitate(type: String, vararg places: Place) =
        Match.Ambiguous(places.map { it.written(type) }, places.map { it.region })

    private fun loneWord(sound: String, plainCore: String): Match? {
        val words = nearbyWords[sound].orEmpty().sortedBy { editDistance(plain(it), plainCore) }
        return when (words.size) {
            0 -> null
            1 -> Match.Found(words.single())
            else -> Match.Ambiguous(words.take(2), List(2) { HOME_REGION })
        }
    }

    private class Candidate(val place: Place, val score: Int)

    /** « Plainpalais » n'est pas une commune, mais « Plaine de Plainpalais » en donne l'orthographe. */
    private fun officialPart(plainCore: String, nearbyOnly: Boolean): String? {
        val whole = " $plainCore "
        val pattern = Regex("(?<![\\p{L}])" + plainCore.split(' ').joinToString("[ '’-]+") { Regex.escape(it) } + "(?![\\p{L}])")
        return places.asSequence().filter { (it.isNearby || !nearbyOnly) && whole in " ${it.plainName} " }.firstNotNullOfOrNull { place ->
            pattern.find(foldLetters(place.name))?.let { place.name.substring(it.range) }
        }
    }

    private fun Place.written(spokenType: String): String =
        if (spokenType.isEmpty()) core.replace(leadingParticle, "").replace(leadingArticle, "") else "$spokenType $core"

    companion object {
        private const val HOME_SECTION = "#GE"
        private const val HOME_REGION = "Genève"
        private const val WORDS_SECTION = "#mots"
        private val regionNames = mapOf(
            HOME_SECTION to HOME_REGION, "#VD" to "Vaud", "#VS" to "Valais", "#FR" to "Fribourg",
            "#NE" to "Neuchâtel", "#JU" to "Jura"
        )
        private const val MIN_LETTERS = 3
        private const val MIN_LONE_WORD = 6
        private const val MIN_SOUNDS = 2
        private const val SOUNDS_FOR_ONE_SLIP = 5
        private const val SLIP_WEIGHT = 2
        private const val MAX_SCORE_RATIO = 0.5
        private val leadingParticle = Regex("^(?:de la |de l['’]|des |du |de |d['’])", RegexOption.IGNORE_CASE)
        private val leadingArticle = Regex("^(?:la |le |les |l['’])", RegexOption.IGNORE_CASE)
        private val plainParticle = Regex("^(?:de la|de l|des|du|de|d|la|les|le|l) ")

        /** « rue de la Gare » et « rue des Gares » ne se confondent pas à l'oreille. */
        private fun particleOf(plainCore: String) = plainParticle.find(plainCore)?.value.orEmpty()

        private val particles = setOf("de", "du", "des", "d", "la", "le", "les", "l", "a", "au", "aux", "en", "et")
        private val typeWords = listOf(
            "rue", "avenue", "chemin", "route", "boulevard", "place", "quai", "sentier", "impasse", "allée", "passage",
            "promenade", "square", "cours", "rampe", "esplanade", "ruelle", "clos", "montée", "faubourg", "cité"
        ).map(::foldLetters)

        val shared: PlacesByEar by lazy {
            val stream = checkNotNull(PlacesByEar::class.java.getResourceAsStream("/lieux.txt")) { "lieux.txt absent" }
            stream.bufferedReader().useLines { PlacesByEar(it) }
        }

        private val anyType = (typeWords + listOf("allée", "montée", "cité", "immeuble", "résidence")).joinToString("|")
        private const val PARTICLE = "(?:de la |de l['’]|des |du |de |d['’]|la |le |les )"
        private const val CAPITALIZED = "\\p{Lu}[\\p{L}'’-]*"
        private val streetInText = Regex("(?<!\\p{L})(?i:$anyType) $PARTICLE?$CAPITALIZED(?: $PARTICLE?$CAPITALIZED)*")

        /** « rue de Carrouge », « immeuble Henri Moussart » : assez clair pour s'en passer de Gemini. */
        fun streetsIn(text: String): List<String> = streetInText.findAll(text).map { it.value }.toList()

        private fun streetType(name: String): String {
            val first = name.substringBefore(' ')
            return if (first.length < name.length && foldLetters(first) in typeWords) first else ""
        }

        /** Une lettre pour une lettre, sans accent ni majuscule : les positions ne bougent pas. */
        private fun foldLetters(text: String): String = buildString(text.length) {
            for (char in text) append(foldLetter(char))
        }

        private fun foldLetter(char: Char): Char =
            if (char.code < 128) char.lowercaseChar()
            else Normalizer.normalize(char.toString(), Normalizer.Form.NFD).first().lowercaseChar()

        private fun plain(text: String): String = buildString(text.length) {
            for (char in text) {
                val letter = foldLetter(char)
                if (letter in 'a'..'z' || letter in '0'..'9') append(letter) else if (isNotEmpty() && last() != ' ') append(' ')
            }
        }.trimEnd()

        /** Ajoute au fichier brut la sonorité de chaque nom, et les mots de chez lui qui peuvent s'entendre seuls. */
        internal fun withSounds(lines: List<String>): List<String> {
            val names = lines.map { it.substringBefore('\t') }.filter { it.isNotBlank() }.takeWhile { it != WORDS_SECTION }
            val nearbyWords = names.drop(1).takeWhile { !it.startsWith("#") }
                .flatMap { coreOf(it).split(' ', '-', '\'', '’') }
                .filter { it.length >= MIN_LONE_WORD && it.first().isUpperCase() }
                .distinct().sorted()
            return names.map { if (it.startsWith("#")) it else "$it\t${soundOf(coreOf(it))}" } +
                WORDS_SECTION + nearbyWords.map { "$it\t${soundOf(it)}" }
        }

        private fun coreOf(name: String): String = name.drop(streetType(name).length).trimStart()

        /** Ce qu'on entend en français : lettres muettes retirées, façons d'écrire un même son réunies. */
        internal fun soundOf(text: String): String = text.lowercase()
            .split(Regex("[^\\p{L}\\p{Nd}]+"))
            .filter { it.isNotEmpty() && foldLetters(it) !in particles }
            .joinToString("") { soundOfWord(it) }

        private val soundRules = listOf(
            "[éèêë]" to "E", "ç" to "s", "[œæ]" to "E",
            "sch|sh|ch" to "C", "ph" to "f", "h" to "",
            "(?<=[aeou])ill?(?=e|$)" to "j", "ay(?=[aeou])" to "aj",
            "eau|au|ô" to "o", "ou|oû" to "u", "oi|oy" to "W",
            "(?:ain|ein|in|im|un|yn)(?![aeiouyEoun])" to "I",
            "(?:an|en|am|em)(?![aeiouyEmn])" to "A",
            "(?:on|om)(?![aeiouyEmn])" to "O",
            "ai|aî|ei|ay|ey" to "E", "(?:er|ez|et|ets)$" to "E",
            "e(?=([bcdfglmnprst])\\1)" to "E", "e(?=[lrsxc][bcdfgklmnpqrstv])" to "E", "e(?=[lfck]$)" to "E", "ex$" to "E",
            "ge(?=[aou])" to "j", "g(?=[eiyE])" to "j", "gu(?=[eiyE])" to "g",
            "c(?=[eiyE])" to "s", "qu|q|ck|c" to "k", "x$" to "", "[zx]" to "s", "[wv]" to "v", "[yïî]" to "i",
            "[âà]" to "a", "[ûùü]" to "u", "eu" to "e"
        ).map { (pattern, sound) -> Regex(pattern) to sound }
        private val repeated = Regex("(.)\\1+")
        private val silentEnd = Regex("(?<=.{2})[etdspx]+$")

        private fun soundOfWord(word: String): String {
            val heard = soundRules.fold(word) { current, (pattern, sound) -> pattern.replace(current, sound) }
            val withoutSilentEnd = silentEnd.replace(repeated.replace(heard, "$1"), "")
            return withoutSilentEnd.take(1) + withoutSilentEnd.drop(1).replace("e", "")
        }

        private fun editDistance(a: String, b: String): Int {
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
    }
}
