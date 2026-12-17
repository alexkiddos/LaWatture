package fr.lawatture.auto

import fr.lawatture.auto.coeur.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Tracé figé d'un trajet enregistré : lecture du format écrit par packPath (js/app.js) et jonction depuis la position. */
class FigeTest {
    private fun proche(a: LL, b: LL) = assertTrue("$a ≠ $b", Math.abs(a.lon - b.lon) < 1e-9 && Math.abs(a.lat - b.lat) < 1e-9)

    @Test fun polyligneGoogle() {
        // exemple de la documentation Google : (38.5, -120.2), (40.7, -120.95), (43.252, -126.453)
        val p = Lecture.polyligne("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertEquals(3, p.size); proche(LL(-120.2, 38.5), p[0]); proche(LL(-120.95, 40.7), p[1]); proche(LL(-126.453, 43.252), p[2])
    }

    @Test fun polyligneDuTelephone() {
        // chaîne produite par poly.enc dans app.js pour ces points
        val p = Lecture.polyligne("onsdH~bgIqBtFp|Fe~pDisxCyx`R")
        listOf(LL(-1.68, 48.11), LL(-1.68123, 48.11057), LL(-0.77, 48.07), LL(2.35221, 48.85661)).forEachIndexed { i, x -> proche(x, p[i]) }
    }

    @Test fun lectureDuTrace() {
        val t = JSONObject().put("v", 1).put("time", 6000000).put("distance", 90000).put("points", "onsdH~bgIqBtFp|Fe~pDisxCyx`R")
            .put("instructions", JSONArray().put(JSONObject().put("sign", 0).put("interval", JSONArray().put(0).put(3)).put("distance", 90000).put("time", 6000000).put("street_name", "N 157"))
                .put(JSONObject().put("sign", 4).put("interval", JSONArray().put(3).put(3)).put("distance", 0).put("time", 0)))
            .put("details", JSONObject().put("toll", JSONArray().put(JSONArray().put(0).put(3).put("no"))))
            .put("snapped_waypoints", JSONArray().put(JSONArray().put(-1.68).put(48.11)).put(JSONArray().put(2.35221).put(48.85661)))
        val c = Lecture.trace(t)
        assertEquals(4, c.coords.size); assertEquals(2, c.consignes.size); assertEquals(4, c.consignes[1].sign)
        assertEquals(2, c.accroches.size); assertEquals(90000.0, c.distance, 0.0); assertEquals("no", c.details["toll"]!![0].v)
    }

    /** Tracé en ligne droite de 11 points vers l'est, une consigne « continuez » puis l'arrivée. */
    private fun droit(): Chemin {
        val c = List(11) { LL(0.01 * it, 45.0) }
        return Chemin(c, 7850.0, 600000.0, listOf(ConsigneBrute(0, "D 1", "", 0, 0, 10, 7850.0, 600000.0), ConsigneBrute(4, "", "", 0, 10, 10, 0.0, 0.0)),
            listOf(c.first(), c.last()), mapOf("toll" to listOf(Detail(0, 10, "no"))))
    }

    @Test fun raccordAvantLaFin() {
        val c = droit()
        assertEquals(4, Fige.raccord(c, LL(0.041, 45.01)))           // à côté du 5e point
        assertEquals(9, Fige.raccord(c, LL(0.2, 45.0)))              // au-delà de la fin : dernier point avant l'arrivée
    }

    @Test fun jonction() {
        val c = droit(); val ici = LL(0.04, 44.99)
        val approche = Chemin(listOf(ici, LL(0.04, 44.995), LL(0.04, 45.0)), 1110.0, 90000.0,
            listOf(ConsigneBrute(0, "Rue", "", 0, 0, 2, 1110.0, 90000.0), ConsigneBrute(4, "", "", 0, 2, 2, 0.0, 0.0)), listOf(ici, LL(0.04, 45.0)), emptyMap())
        val j = Fige.joindre(c, 4, approche, ici)
        assertEquals(3 + 6, j.coords.size)                           // approche (3) + points 5 à 10 du tracé
        proche(ici, j.coords.first()); proche(c.coords.last(), j.coords.last())
        // l'arrivée de l'approche est retirée ; la consigne coupée devient « continuez » à partir du raccord
        assertEquals(listOf(0, 0, 4), j.consignes.map { it.sign })
        assertEquals(2, j.consignes[1].a); assertEquals(8, j.consignes[1].b); assertEquals(8, j.consignes[2].a)
        assertEquals(600000.0 * 6 / 10 + 90000.0, j.temps, 1.0)
        assertEquals(listOf(Detail(2, 8, "no")), j.details["toll"])
        assertEquals(2, j.accroches.size); proche(ici, j.accroches[0])
    }
}
