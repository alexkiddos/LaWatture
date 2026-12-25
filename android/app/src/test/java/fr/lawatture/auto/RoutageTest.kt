package fr.lawatture.auto

import fr.lawatture.auto.coeur.*
import org.junit.Assert.*
import org.junit.Test

/** Corrections faites après la réponse du serveur (toujours en mode rapide) : mêmes cas que tests/routage.spec.js. */
class RoutageTest {
    private fun nord(m: Double) = LL(2.0, 48.0 + m / 111195)
    private fun consigne(a: Int, b: Int, ms: Double) = ConsigneBrute(0, "", "", 0, a, b, 0.0, ms)

    @Test fun vitesseMaximale() {
        // 1 km à 50 km/h (72 s), puis 11 km à 132 km/h (300 s) : plafonnés à 110, 11 km prennent 360 s
        val c = Chemin(listOf(nord(0.0), nord(1000.0), nord(6500.0), nord(12000.0)), 12000.0, 372000.0,
            listOf(consigne(0, 1, 72000.0), consigne(1, 3, 300000.0), consigne(3, 3, 0.0)), emptyList(),
            mapOf("time" to listOf(Detail(0, 1, "72000"), Detail(1, 2, "150000"), Detail(2, 3, "150000"))))
        val r = Lecture.plafonner(c, 110)
        assertEquals(432000.0, r.temps, 100.0)
        assertEquals(72000.0, r.consignes[0].temps, 0.0); assertEquals(360000.0, r.consignes[1].temps, 100.0); assertEquals(0.0, r.consignes[2].temps, 0.0)
        assertFalse("time" in r.details)
        assertSame(c, Lecture.plafonner(c, 0))
    }

    @Test fun profilDuServeur() {
        assertEquals(listOf("car", "car", "car_110", "car_110"), listOf(0, 120, 110, 90).map { Lecture.profil(OptionsTrajet(vmax = it)) })
        assertEquals("car_sans_peage", Lecture.profil(OptionsTrajet(setOf("tolls"), 110)))
    }

    @Test fun departContresens() {
        val sud = Chemin(listOf(nord(0.0), nord(-500.0)), 500.0, 30000.0, emptyList(), emptyList(), emptyMap())
        assertTrue(Lecture.aContresens(sud, 0.0)); assertTrue(Lecture.aContresens(sud, 350.0))
        assertFalse(Lecture.aContresens(sud, 180.0)); assertFalse(Lecture.aContresens(sud, 90.0))
    }
}
