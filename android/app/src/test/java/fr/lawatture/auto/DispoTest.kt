package fr.lawatture.auto

import fr.lawatture.auto.coeur.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Disponibilité par classe de puissance, comme availOf() de js/app.js (tests/dispo.spec.js côté site). */
class DispoTest {
    private val stations = JSONObject("""{"v":"x","nets":["Lidl","Ville"],"cols":["lon","lat","kw","n","nets","pc"],
        "rows":[[2.353,48.857,120,4,[0],[0,2,2,0]],[2.356,48.858,22,2,[1],[0,2,0,0]],[2.36,48.86,50,3,[0]]]}""")
    private val statut = JSONObject("""{"v":"x","f":2,"s":[[0,2,4,3,[[2,2,2],[3,0,2]]],[1,1,2,90,[[2,1,2]]],[2,1,3,5]]}""")

    @Test fun rapidesOccupesMalgreLesLentsLibres() {
        val b = Lecture.bornes(stations); Lecture.dispo(statut, b)
        val d = b[0].dispo()
        assertEquals("busy", d.etat); assertEquals("0/2", d.texte); assertFalse(d.ancien)
        assertEquals("busy", b[0].etat)
        // filtre « 22 kW et plus » : les 22 kW comptent
        val f = b[0].dispo(b[0].classes(2)); assertEquals("free", f.etat); assertEquals("2/4", f.texte)
        assertEquals("2/2", b[0].dispo(1..2).texte)
    }

    @Test fun stationLenteEtStatutAncien() {
        val b = Lecture.bornes(stations); Lecture.dispo(statut, b)
        val d = b[1].dispo(); assertEquals("free", d.etat); assertEquals("1/2", d.texte); assertTrue(d.ancien)
    }

    @Test fun anciennesDonneesSansDetail() {
        val b = Lecture.bornes(stations); Lecture.dispo(statut, b)
        val d = b[2].dispo(); assertEquals("free", d.etat); assertEquals("1/3", d.texte)
        // pas de statut : inconnu, total des points
        Lecture.dispo(JSONObject("""{"v":"x","f":2,"s":[]}"""), b)
        assertEquals("none", b[0].dispo().etat); assertEquals("?/2", b[0].dispo().texte)
    }
}
