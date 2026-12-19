package fr.lawatture.auto

import fr.lawatture.auto.coeur.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Zones de vigilance : portions du tracé dans les disques de vigilance.json, comme js/vigilance.js (along). */
class VigilanceTest {
    /** Tracé droit vers l'est, 41 points espacés de 0,002° (≈ 157 m), à 45° N : ≈ 6,3 km. */
    private fun trace(): Trace {
        val c = List(41) { LL(0.002 * it, 45.0) }
        return Trace(Chemin(c, 6300.0, 300000.0, listOf(ConsigneBrute(0, "D 1", "", 0, 0, 40, 6300.0, 300000.0), ConsigneBrute(4, "", "", 0, 40, 40, 0.0, 0.0)),
            listOf(c.first(), c.last()), emptyMap()), emptyList())
    }
    private val kx = 111320 * Math.cos(45 * Math.PI / 180)
    private fun fichier(vararg z: String) = JSONObject("""{"t":"2026-12-19T20:00:00Z","zones":[${z.joinToString(",")}]}""")

    @Test fun lecture() {
        val l = Vigilance.lire(fichier("""{"c":[1.0,45.0],"r":1200,"v":80}""", """{"c":[1.1,45.1],"r":300}""", """{"c":[1.2],"r":300}"""))
        assertEquals(2, l.size); assertEquals(80, l[0].v); assertNull(l[1].v); assertEquals(1200.0, l[0].r, 0.0)
    }

    @Test fun traverseeDuDisque() {
        // disque de 1 200 m centré sur le tracé à 2 km du départ : traversée de 2 400 m (800 → 3 200 m)
        val z = """{"c":[${2000 / kx},45.0],"r":1200,"v":90}"""
        val s = Vigilance.leLong(trace(), Vigilance.lire(fichier(z)))
        assertEquals(1, s.size); assertEquals(800.0, s[0].d, 15.0); assertEquals(2400.0, s[0].len, 30.0); assertEquals(90, s[0].v)
    }

    @Test fun centreDecale() {
        // centre à 600 m du tracé (r/2) : la traversée garde 2·√(1200² − 600²) ≈ 2 078 m
        val z = """{"c":[${2000 / kx},${45.0 + 600 / 110540.0}],"r":1200}"""
        val s = Vigilance.leLong(trace(), Vigilance.lire(fichier(z))).single()
        assertEquals(2078.0, s.len, 30.0); assertNull(s.v)
    }

    @Test fun fusionEtBords() {
        val zs = fichier(
            """{"c":[${1500 / kx},45.0],"r":500,"v":90}""",                       // 1 000 → 2 000 m
            """{"c":[${2600 / kx},45.0],"r":500,"v":70}""",                       // 2 100 → 3 100 m : à 100 m, fusionnée
            """{"c":[${5000 / kx},${45.0 + 590 / 110540.0}],"r":600}""",           // effleure le tracé : trop court, ignorée
            """{"c":[${5000 / kx},${45.0 + 2000 / 110540.0}],"r":600}""")          // loin du tracé
        val s = Vigilance.leLong(trace(), Vigilance.lire(zs))
        assertEquals(1, s.size); assertEquals(1000.0, s[0].d, 15.0); assertEquals(2100.0, s[0].len, 30.0); assertEquals(70, s[0].v)
    }

    @Test fun pastilleEtAnnonce() {
        val x = VigilanceSurTrajet(2000.0, 1500.0, 80)
        assertEquals("Zone de vigilance · 80 km/h · dans 2,0 km", Vigilance.pastille(x, 0.0))
        assertEquals("Zone de vigilance · 80 km/h · encore 1,0 km", Vigilance.pastille(x, 2500.0))
        assertEquals("Zone de vigilance · dans 500 m", Vigilance.pastille(VigilanceSurTrajet(2000.0, 1500.0, null), 1500.0))
        assertNull(Vigilance.annonce(x, 1000.0))                                // trop loin
        assertEquals("Zone de vigilance, vitesse limitée à 80", Vigilance.annonce(x, 1700.0))
        assertNotNull(Vigilance.annonce(x, 2600.0))                             // déjà dedans : encore annoncée (une fois, voir Moteur)
        assertNull(Vigilance.annonce(x, 3400.0))                                // presque sortie
        assertSame(x, Vigilance.prochaine(listOf(x), 0.0)); assertNull(Vigilance.prochaine(listOf(x), -1500.0)); assertNull(Vigilance.prochaine(listOf(x), 3600.0))
    }
}
