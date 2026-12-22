package ch.monassistant.ai

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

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
}
