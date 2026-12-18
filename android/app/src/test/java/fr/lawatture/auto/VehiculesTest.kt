package fr.lawatture.auto

import fr.lawatture.auto.coeur.Reglages
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/** Véhicules du téléphone (ve:cars), choisis ensuite dans la voiture (Réglages → Véhicule). */
class VehiculesTest {
    private val cars = """{"active":"b","list":[{"id":"a","name":"Zoé","kwh":52},{"id":"b","name":"ID.3","kwh":77}]}"""
    private val r = Reglages(JSONObject().put("ve:cars", cars).put("ve:temp", "4").toString())

    @Test fun liste() {
        assertEquals(listOf("a" to "Zoé", "b" to "ID.3"), r.vehicules)
        assertEquals("b", r.vehiculeId); assertEquals(77.0, r.vehicule.kwh, 0.0)
        assertEquals(4.0, r.temperature, 0.0)
    }
    @Test fun choisiDansLaVoiture() {
        assertEquals("Zoé", r.vehiculeDe("a").nom); assertEquals(52.0, r.vehiculeDe("a").kwh, 0.0)
        assertEquals("ID.3", r.vehiculeDe("inconnu").nom)                   // disparu du téléphone : celui du téléphone
    }
    @Test fun sansVehicule() {
        val v = Reglages(null)
        assertEquals(emptyList<Pair<String, String>>(), v.vehicules); assertEquals("", v.vehiculeId); assertEquals(52.0, v.vehicule.kwh, 0.0)
    }
}
