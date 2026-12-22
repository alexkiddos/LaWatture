package fr.lawatture.auto

import fr.lawatture.auto.coeur.*
import org.junit.Assert.*
import org.junit.Test

/** Résultats de recherche dans la voiture : un même lieu rendu deux fois par Photon n'apparaît qu'une fois. */
class RechercheTest {
    private val api = Api()

    @Test fun memeLieuDeuxFois() {
        val l = listOf(
            Lieu("Tourville", "Teurthéville-Bocage 50630", -1.4710, 49.5870),
            Lieu("Tourville", "Lestre 50310", -1.3130, 49.5240),
            Lieu("Tourville", "Teurthéville-Bocage 50630", -1.4690, 49.5880),
        )
        val r = api.sansDoublons(l)
        assertEquals(2, r.size)
        assertEquals(listOf("Teurthéville-Bocage 50630", "Lestre 50310"), r.map { it.detail })
    }

    @Test fun memeNomLoinGarde() {
        // même nom et même détail, mais à plus de 2 km : deux lieux distincts
        val l = listOf(Lieu("Rue de la Gare", "Caen", -0.37, 49.18), Lieu("Rue de la Gare", "Caen", -0.30, 49.18))
        assertEquals(2, api.sansDoublons(l).size)
    }
}
