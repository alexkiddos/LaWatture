package fr.lawatture.auto

import fr.lawatture.auto.coeur.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Info trafic : lecture de trafic.json et événements sur le tracé, avec les mêmes règles que js/app.js (trafficAlong). */
class TraficTest {
    private val maintenant = java.time.OffsetDateTime.parse("2026-12-18T15:00:00+01:00").toInstant().toEpochMilli()
    /** Tracé droit vers l'est, 11 points espacés de 0,01° (≈ 785 m), à 45° N. */
    private fun trace(): Trace {
        val c = List(11) { LL(0.01 * it, 45.0) }
        return Trace(Chemin(c, 7850.0, 600000.0, listOf(ConsigneBrute(0, "D 1", "", 0, 0, 10, 7850.0, 600000.0), ConsigneBrute(4, "", "", 0, 10, 10, 0.0, 0.0)),
            listOf(c.first(), c.last()), emptyMap()), emptyList())
    }
    private fun pt(lon: Double, lat: Double) = JSONArray().put(lon).put(lat)
    private fun ev(id: String, k: String, geom: JSONObject, extra: JSONObject.() -> Unit = {}) = JSONObject().put("type", "Feature").put("geometry", geom)
        .put("properties", JSONObject().put("id", id).put("k", k).apply(extra))
    private fun ligne(vararg p: Pair<Double, Double>) = JSONObject().put("type", "LineString").put("coordinates", JSONArray().apply { p.forEach { put(pt(it.first, it.second)) } })
    private fun point(lon: Double, lat: Double) = JSONObject().put("type", "Point").put("coordinates", pt(lon, lat))
    private fun fichier(vararg f: JSONObject) = JSONObject().put("t", "2026-12-18T14:50:00+00:00").put("f", JSONObject().put("type", "FeatureCollection").put("features", JSONArray().apply { f.forEach { put(it) } }))

    private val m = 0.0001        // ≈ 11 m en latitude

    @Test fun lectureEtEnCours() {
        val l = Trafic.lire(fichier(
            ev("b", "bouchon", ligne(0.02 to 45.0, 0.03 to 45.0)) { put("q", 900) },
            ev("f1", "fermeture", point(0.05, 45.0)) { put("deb", "2026-12-18T10:00:00+01:00") },
            ev("f2", "fermeture", point(0.05, 45.0)) { put("deb", "2026-11-01T00:00:00+01:00") },
            ev("t", "travaux", point(0.05, 45.0))), maintenant)
        assertEquals(listOf("b", "f1", "f2", "t"), l.map { it.id })
        assertEquals(listOf(true, true, false, false), l.map { it.lv })      // fermeture de plus de 48 h : durable
        assertEquals(900, l[0].q); assertTrue(l[0].ligne)
    }

    @Test fun surLeTrajet() {
        val l = Trafic.lire(fichier(
            ev("sur", "bouchon", ligne(0.02 to 45.0 + m, 0.025 to 45.0 + m, 0.03 to 45.0 + m)),          // le long du tracé, à 11 m
            ev("loin", "bouchon", ligne(0.02 to 45.001, 0.03 to 45.001)),                                 // 110 m à côté
            ev("croise", "accident", ligne(0.05 to 44.99, 0.05 to 45.0, 0.05 to 45.01)),                  // route qui coupe le tracé
            ev("point", "obstacle", point(0.07, 45.0 + 3 * m)),                                            // 33 m : sur le trajet
            ev("enface", "bouchon", ligne(0.09 to 45.0 + m, 0.08 to 45.0 + m)) { put("dir", 1) },          // chaussée d'en face
            ev("memesens", "bouchon", ligne(0.08 to 45.0 - m, 0.09 to 45.0 - m)) { put("dir", 1) }), maintenant)
        val s = Trafic.leLong(trace(), l)
        assertEquals(listOf("sur", "point", "memesens"), s.map { it.ev.id })
        assertEquals(1570.0, s[0].d, 20.0); assertEquals(785.0, s[0].len, 20.0)
        assertEquals("2 bouchons · 1 obstacle", Trafic.resume(s))
    }

    @Test fun pastilleEtAnnonce() {
        val e = Trafic.lire(fichier(ev("b", "bouchon", ligne(0.02 to 45.0, 0.03 to 45.0)) { put("q", 900) }), maintenant)
        val x = Trafic.leLong(trace(), e).single()
        assertEquals("Bouchon 800 m · dans 1,6 km", Trafic.pastille(x, 0.0))
        assertEquals("Bouchon · encore 400 m", Trafic.pastille(x, 1960.0))
        assertNull(Trafic.annonce(x, -1000.0))                                // trop loin
        assertEquals("Attention, bouchon dans 1,6 kilomètre", Trafic.annonce(x, 0.0))
        assertNull(Trafic.annonce(x, 1500.0))                                 // déjà dedans
        assertSame(x, Trafic.prochain(listOf(x), 0.0)); assertNull(Trafic.prochain(listOf(x), 3000.0))
    }
}
