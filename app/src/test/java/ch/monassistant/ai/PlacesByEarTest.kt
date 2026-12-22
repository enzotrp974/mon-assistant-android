package ch.monassistant.ai

import ch.monassistant.ai.PlacesByEar.Match
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Sur le vrai répertoire livré avec l'app. */
class PlacesByEarTest {

    private val places = PlacesByEar.shared

    @Test
    fun misheardStreetsAreFoundByEar() {
        val expected = mapOf(
            "Henri Moussart" to "Henri-Mussard",
            "rue de Carrouge" to "rue de Carouge",
            "avenue Vendt" to "avenue Wendt",
            "chemin de Beausoleil" to "chemin de Beau-Soleil",
            "chemin de Lavaux" to "chemin de Lavaux",
            "chemin de Chantemerle" to "chemin de Chantemerle",
            "chemin de la Louette" to "chemin de la Louette",
            "Lavaux" to "Lavaux",
            "chemin des Palète" to "chemin des Palettes",
            "route de Shaine" to "route de Chêne",
            "rue Prevaut Martin" to "rue Prévost-Martin",
            "avenue du Maille" to "avenue du Mail",
            "rue Rotchild" to "rue Rothschild",
            "avenue de la Praye" to "avenue de la Praille"
        )
        expected.forEach { (heard, official) -> assertEquals(heard, Match.Found(official), places.find(heard)) }
    }

    @Test
    fun misheardTownsAndDistrictsAreFoundByEar() {
        val expected = mapOf(
            "Troinè" to "Troinex",
            "Plein Palais" to "Plainpalais",
            "Vernié" to "Vernier",
            "Champelle" to "Champel",
            "Satigni" to "Satigny",
            "les Paquis" to "les Pâquis",
            "la praille" to "la Praille",
            "Lozane" to "Lausanne"
        )
        expected.forEach { (heard, official) -> assertEquals(heard, Match.Found(official), places.find(heard)) }
    }

    @Test
    fun correctNamesAreNeverChanged() {
        listOf(
            "rue de Lyon", "rue du Midi", "rue de la Gare", "Nyon", "Lyon", "Meyrin", "Veyrier", "Vernier", "Morges",
            "La Chaux-de-Fonds", "Plan-les-Ouates", "Jonction"
        ).forEach { name -> assertEquals(Match.Found(name), places.find(name)) }
    }

    @Test
    fun twoTownsThatSoundAlikeAreHisChoice() {
        assertEquals(Match.Ambiguous(listOf("Carrouge", "Carouge"), listOf("Vaud", "Genève")), places.find("Carrouge"))
    }

    @Test
    fun peopleShopsAndForeignTownsAreNotPlaces() {
        listOf("Marie Dupont", "Marc Favre", "Paulo Silva", "Migros", "Lisbonne", "Porto", "Villa Bellerive", "ok")
            .forEach { name -> assertNull(name, places.find(name)) }
    }

    @Test
    fun streetsAreSpottedInAMessageWithoutGemini() {
        assertEquals(
            listOf("immeuble Henri Moussart", "rue de Carrouge"),
            PlacesByEar.streetsIn("Je passe à l'immeuble Henri Moussart puis au 12 rue de Carrouge, avec Marie.")
        )
        assertEquals(emptyList<String>(), PlacesByEar.streetsIn("Je suis dans la rue, en route pour la maison."))
    }
}
