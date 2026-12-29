package fr.lawatture.auto

import fr.lawatture.auto.coeur.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

/** Prix des péages : le calcul Kotlin doit donner les mêmes montants que js/peages.js (données : node android/outils/parite.mjs). */
class PeagesTest {
    private val peages = Peages(JSONObject(File("../../peages.json").readText()))

    @Test fun commeLeSite() {
        val a = JSONObject(javaClass.getResource("/parite.json")!!.readText()).getJSONArray("peages"); assertTrue(a.length() > 100)
        for (i in 0 until a.length()) a.getJSONObject(i).let { x ->
            val p = Lecture.chemin(x.getJSONObject("path")); val r = x.getJSONArray("prix")
            for (k in 0 until r.length()) r.getJSONArray(k).let { q ->
                val y = peages.prix(p) { _ -> LocalDateTime.parse(q.getString(0)) }
                assertEquals("trajet $i, ${q.getString(0)}", q.getDouble(1), y.sur, 1e-6); assertEquals("trajet $i, estimation", q.getDouble(2), y.estime, 1e-6)
            }
        }
    }
    @Test fun montants() {
        assertEquals("7,30 €", PrixPeage(7.3, 0.0).texte()); assertEquals("8 €", PrixPeage(8.0, 0.0).texte()); assertEquals("≈ 9 €", PrixPeage(7.3, 1.2).texte())
    }
}
