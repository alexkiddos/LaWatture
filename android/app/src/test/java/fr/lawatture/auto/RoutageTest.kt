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

    /** Même cas que tests/routage.spec.js : rond-point avec direction sur la route de sortie, puis bretelle vers l'A 84. */
    @Test fun panneaux() {
        fun c(suite: Boolean) = Chemin(listOf(0.0, 500.0, 530.0, 1500.0, 1800.0, 5000.0).map(::nord), 5000.0, 4000.0,
            listOf(consigne(0, 1, 1.0), consigne(1, 3, 1.0).copy(sign = 6), consigne(3, if (suite) 4 else 5, 1.0).copy(sign = 7)) +
                (if (suite) listOf(consigne(4, 5, 1.0).copy(sign = 7)) else emptyList()) + consigne(5, 5, 0.0).copy(sign = 4), emptyList(),
            mapOf("roundabout" to listOf(Detail(1, 2, "true")), "street_destination" to listOf(Detail(2, 3, "Toutes directions;Caen")),
                "road_class_link" to listOf(Detail(0, 3, "false"), Detail(3, if (suite) 5 else 4, "true")), "street_ref" to listOf(Detail(4, 5, "A 84"))))
        val r = Lecture.panneaux(c(false)); val t = Trace(r, listOf(Arret("X", 2.0, 48.1, final = true)))
        assertEquals(setOf("roundabout", "street_ref"), r.details.keys)
        assertEquals("au rond-point, continuez, direction Caen", Phrases.phrase(t.consignes[1]))
        assertEquals("serrez à droite vers l'A 84", Phrases.phrase(t.consignes[2])); assertEquals("vers A 84", Phrases.route(t.consignes[2]))
        assertEquals("", Lecture.panneaux(c(true)).consignes[2].destRef)          // une autre manœuvre avant la fin de la bretelle
    }

    /** Mêmes cas que tests/routage.spec.js : sortie numérotée. */
    @Test fun sorties() {
        fun t(sign: Int, jct: String, dest: String = "", destRef: String = "", ref: String = "", refs: List<Detail> = emptyList(), suite: String = "") =
            Trace(Chemin(listOf(0.0, 1000.0, 2000.0, 5000.0).map(::nord), 5000.0, 4000.0, listOf(consigne(0, 1, 1.0),
                consigne(1, 2, 1.0).copy(sign = sign, jct = jct, dest = dest, destRef = destRef, ref = ref), consigne(2, 3, 1.0).copy(sign = 7, jct = suite),
                consigne(3, 3, 0.0).copy(sign = 4)), emptyList(), mapOf("street_ref" to refs)), listOf(Arret("X", 2.0, 48.1, final = true))).consignes
        fun v(l: List<Consigne>, phrase: String, route: String) { assertEquals(phrase, Phrases.phrase(l[1])); assertEquals(route, Phrases.route(l[1])) }
        v(t(7, "Sortie 21 · Tours-Centre", "Tours-Centre;Amboise"), "prenez la sortie 21, direction Tours-Centre", "Sortie 21")
        val j = "Sortie 3a · Porte d’Angleterre"
        val l = t(7, j, "Ouistreham", ref = "N 814", refs = listOf(Detail(0, 2, "N 814")), suite = j)
        v(l, "prenez la sortie 3a, direction Ouistreham", "Sortie 3a · Porte d’Angleterre"); assertEquals("", l[2].num)
        v(t(-7, "Sortie 8 · Bessin"), "prenez la sortie 8 à gauche, Bessin", "Sortie 8 · Bessin")
        v(t(7, "Sortie 40", destRef = "N 174"), "prenez la sortie 40 vers la N 174", "Sortie 40 · vers N 174")
        v(t(7, "La Haie Tondue"), "serrez à droite, direction La Haie Tondue", "")
        v(t(7, "Sortie 16", ref = "A 84", refs = listOf(Detail(1, 2, "A 84"))), "prenez la sortie 16 vers l'A 84", "Sortie 16 · A 84")
    }

    @Test fun profilDuServeur() {
        assertEquals(List(3) { "car" }, listOf(0, 120, 90).map { Lecture.profil(OptionsTrajet(vmax = it)) })
        assertEquals("car_court", Lecture.profil(OptionsTrajet(vmax = 110, profil = "car_court")))
        assertEquals("car_sans_peage", Lecture.profil(OptionsTrajet(setOf("tolls"), 110, "car_court")))
    }

    // tracé droit vers le nord : km, minutes, km à péage au début
    private fun v(id: String, km: Double, min: Double, peage: Double = 0.0) = Variante(id, Chemin(
        if (peage > 0) listOf(nord(0.0), nord(peage * 1000), nord(km * 1000)) else listOf(nord(0.0), nord(km * 1000)), km * 1000, min * 60000, emptyList(), emptyList(),
        if (peage > 0) mapOf("toll" to listOf(Detail(0, 1, "all"), Detail(1, 2, "no"))) else emptyMap()))
    private fun tri(vararg l: Variante) = Lecture.trier(l.toList()).map { it.id }

    @Test fun triDesVariantes() {
        assertEquals(153000.0, Lecture.peage(v("rapide", 360.0, 221.0, 153.0).chemin), 200.0)
        // Bordeaux : les quatre ; Paris : trois tracés presque identiques
        assertEquals(listOf("rapide", "equilibre", "court", "eco"), tri(v("rapide", 697.0, 402.0, 308.0), v("eco", 644.0, 513.0), v("court", 631.0, 427.0, 203.0), v("equilibre", 649.0, 411.0, 203.0)))
        assertEquals(listOf("rapide", "eco"), tri(v("rapide", 360.0, 221.0, 153.0), v("equilibre", 357.0, 222.0, 153.0), v("court", 356.6, 221.0, 153.0), v("eco", 349.0, 285.0)))
        assertEquals(listOf("rapide", "equilibre"), tri(v("rapide", 917.0, 516.0, 648.0), v("equilibre", 894.0, 518.0, 595.0), v("court", 889.0, 518.2, 595.0)))
        assertEquals(listOf("rapide", "court"), tri(v("rapide", 514.0, 298.0, 309.0), v("equilibre", 505.0, 299.0, 287.0), v("court", 479.0, 322.0, 196.0)))
        assertEquals(listOf("rapide", "court"), tri(v("rapide", 200.0, 120.0, 80.0), v("court", 180.0, 140.0), v("eco", 181.0, 141.0)))
        // trop long ; plus rapide de moins d'une minute, puis de plus d'une minute
        assertEquals(listOf("rapide"), tri(v("rapide", 100.0, 60.0), v("court", 80.0, 80.0)))
        assertEquals(listOf("rapide", "court"), tri(v("rapide", 100.0, 60.0), v("court", 90.0, 59.5)))
        assertEquals(listOf("court"), tri(v("rapide", 120.0, 80.0), v("court", 90.0, 67.5)))
        assertTrue(Lecture.trier(emptyList()).isEmpty())
    }

    @Test fun departContresens() {
        val sud = Chemin(listOf(nord(0.0), nord(-500.0)), 500.0, 30000.0, emptyList(), emptyList(), emptyMap())
        assertTrue(Lecture.aContresens(sud, 0.0)); assertTrue(Lecture.aContresens(sud, 350.0))
        assertFalse(Lecture.aContresens(sud, 180.0)); assertFalse(Lecture.aContresens(sud, 90.0))
    }
}
