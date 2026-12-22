package ch.monassistant.ai

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.text.Normalizer

class PlacesFileTest {

    @Test
    fun soundsInTheFileMatchTheRules() {
        val file = File("src/main/resources/lieux.txt")
        val expected = PlacesByEar.withSounds(file.readLines())
        if (System.getenv("REGENERER_LIEUX") == "1") file.writeText(expected.joinToString("\n", postfix = "\n"))

        assertTrue(
            "Les règles de sonorité ont changé : relance REGENERER_LIEUX=1 ./gradlew testDebugUnitTest --tests '*PlacesFileTest'",
            file.readLines() == expected
        )
    }

    /** Un nom déjà juste ne devient jamais un autre lieu : « chemin de Lavaux » n'est pas « chemin de la Vaux ». */
    @Test
    fun officialNamesAreNeverRewrittenAsAnotherPlace() {
        val file = File("src/main/resources/lieux.txt").readLines().takeWhile { it != "#mots" }
        val nearby = file.drop(1).takeWhile { !it.startsWith("#") }.map { it.substringBefore('\t') }.toSet()
        fun letters(name: String) = name.lowercase().filter { it.isLetterOrDigit() }
        fun withoutAccents(name: String) = Normalizer.normalize(name.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").replace('-', ' ')
        fun sound(name: String) = PlacesByEar.withSounds(listOf(name)).first().substringAfter('\t')
        val byLetters = file.filterNot { it.startsWith("#") }.map { it.substringBefore('\t') }.distinct().groupBy(::letters)
        // Seuls les noms qui ont un presque jumeau, à l'espace ou à l'apostrophe près, peuvent être confondus.
        val rewritten = byLetters.values.filter { it.size > 1 }.flatten().mapNotNull { name ->
            val found = (PlacesByEar.shared.find(name) as? PlacesByEar.Match.Found)?.name ?: return@mapNotNull null
            val isSame = withoutAccents(found) == withoutAccents(name)
            val isLocalSpelling = name !in nearby && sound(found) == sound(name)
            if (isSame || isLocalSpelling) null else "$name → $found"
        }

        assertTrue("${rewritten.size} noms réécrits : ${rewritten.take(40)}", rewritten.isEmpty())
    }
}
