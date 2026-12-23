package fr.lawatture.auto

import fr.lawatture.auto.coeur.Veille
import fr.lawatture.auto.coeur.Veille.Suite.*
import org.junit.Assert.*
import org.junit.Test

/** Guidage laissé sans « Fin » : le GPS ne doit pas rester allumé. */
class VeilleTest {
    private val min = 60_000L

    @Test fun enRouteRienNeSArrete() {
        val v = Veille()
        for (t in 0..600L) assertEquals(CONTINUER, v.suite(t * min, arrive = false, branche = true))
        assertNull(v.attente(600 * min))
    }
    @Test fun termineDeuxMinutesApresLArrivee() {
        val v = Veille()
        assertEquals(CONTINUER, v.suite(10 * min, arrive = true, branche = true)); assertEquals(2 * min, v.attente(10 * min))
        assertEquals(CONTINUER, v.suite(12 * min - 1, arrive = true, branche = true))
        assertEquals(TERMINER, v.suite(12 * min, arrive = true, branche = true))
    }
    @Test fun etapeAjouteeApresLArrivee() {
        val v = Veille(); v.suite(0, arrive = true, branche = true)
        assertEquals(CONTINUER, v.suite(min, arrive = false, branche = true)); assertNull(v.attente(min))
        assertEquals(CONTINUER, v.suite(5 * min, arrive = true, branche = true))      // nouvelle arrivée : le délai repart de zéro
    }
    @Test fun suspenduCinqMinutesApresLeDebranchement() {
        val v = Veille()
        assertEquals(CONTINUER, v.suite(0, arrive = false, branche = false)); assertEquals(5 * min, v.attente(0))
        assertEquals(CONTINUER, v.suite(4 * min, arrive = false, branche = false))
        assertEquals(SUSPENDRE, v.suite(5 * min, arrive = false, branche = false)); assertNull(v.attente(5 * min))
        assertFalse(v.perime(60 * min)); assertTrue(v.perime(4 * 60 * min))
    }
    @Test fun coupureCourte() {
        val v = Veille(); v.suite(0, arrive = false, branche = false)
        assertEquals(CONTINUER, v.suite(4 * min, arrive = false, branche = true))
        assertEquals(CONTINUER, v.suite(6 * min, arrive = false, branche = false))
    }
    @Test fun arriveEtDebranche() {
        val v = Veille(); v.suite(0, arrive = true, branche = false)
        assertEquals(2 * min, v.attente(0)); assertEquals(TERMINER, v.suite(2 * min, arrive = true, branche = false))
    }
}
