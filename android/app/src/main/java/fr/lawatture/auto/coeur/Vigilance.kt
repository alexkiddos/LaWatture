package fr.lawatture.auto.coeur

import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Zone de vigilance de vigilance.json (outils/vigilance_build.py) : un disque dont le centre est décalé au hasard.
 * Aucune position de radar : le code de la route interdit de les signaler, les aides à la conduite signalent des zones.
 */
class ZoneVigilance(val lon: Double, val lat: Double, val r: Double, val v: Int?)
/** Portion du tracé dans une ou plusieurs zones : [d] distance le long du tracé, [len] longueur, [v] limitation la plus basse. */
class VigilanceSurTrajet(val d: Double, val len: Double, val v: Int?)

/** Même logique que le site (js/vigilance.js : along ; js/app.js : navVigil). */
object Vigilance {
    private const val MIN_LEN = 250.0
    private const val JOINT = 150.0

    fun lire(j: JSONObject): List<ZoneVigilance> {
        val z = j.optJSONArray("zones") ?: return emptyList()
        return (0 until z.length()).mapNotNull { i ->
            val x = z.optJSONObject(i) ?: return@mapNotNull null; val c = x.optJSONArray("c") ?: return@mapNotNull null
            val r = x.optDouble("r", 0.0); if (c.length() < 2 || r <= 0) return@mapNotNull null
            ZoneVigilance(c.getDouble(0), c.getDouble(1), r, x.optInt("v", 0).takeIf { it > 0 })
        }
    }

    /** Portions du tracé qui traversent un disque ; zones qui se touchent fusionnées, portions trop courtes ignorées. */
    fun leLong(r: Trace, zones: List<ZoneVigilance>): List<VigilanceSurTrajet> = leLong(r.c, r.cum, zones)

    fun leLong(c: List<LL>, cum: DoubleArray, zones: List<ZoneVigilance>): List<VigilanceSurTrajet> {
        if (zones.isEmpty() || c.size < 2) return emptyList()
        fun cle(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)
        val grille = HashMap<Long, MutableList<ZoneVigilance>>()
        for (z in zones) grille.getOrPut(cle(floor(z.lon * 20).toInt(), floor(z.lat * 20).toInt())) { ArrayList() } += z
        class Iv(val a: Double, val b: Double, val v: Int?)
        val iv = ArrayList<Iv>()
        for (i in 0 until c.size - 1) {
            val a = c[i]; val b = c[i + 1]; val segL = cum[i + 1] - cum[i]; if (segL <= 0) continue
            val x0 = floor(min(a.lon, b.lon) * 20).toInt() - 1; val x1 = floor(max(a.lon, b.lon) * 20).toInt() + 1
            val y0 = floor(min(a.lat, b.lat) * 20).toInt() - 1; val y1 = floor(max(a.lat, b.lat) * 20).toInt() + 1
            if ((x1 - x0 + 1) * (y1 - y0 + 1) > 64) continue
            for (x in x0..x1) for (y in y0..y1) for (z in grille[cle(x, y)].orEmpty()) {
                val kx = 111320 * cos(z.lat * Geo.RAD); val ky = 110540.0
                val px = (a.lon - z.lon) * kx; val py = (a.lat - z.lat) * ky; val ux = (b.lon - a.lon) * kx; val uy = (b.lat - a.lat) * ky
                val qa = ux * ux + uy * uy; val qb = 2 * (px * ux + py * uy); val qc = px * px + py * py - z.r * z.r
                val disc = qb * qb - 4 * qa * qc; if (disc <= 0 || qa == 0.0) continue
                val sq = sqrt(disc); val t0 = max(0.0, (-qb - sq) / (2 * qa)); val t1 = min(1.0, (-qb + sq) / (2 * qa))
                if (t1 > t0) iv += Iv(cum[i] + t0 * segL, cum[i] + t1 * segL, z.v)
            }
        }
        iv.sortBy { it.a }
        val res = ArrayList<VigilanceSurTrajet>()
        var d = 0.0; var e = -1.0; var v: Int? = null; var ouvert = false
        fun fermer() { if (ouvert && e - d >= MIN_LEN) res += VigilanceSurTrajet(d, e - d, v) }
        for (x in iv) {
            if (ouvert && x.a <= e + JOINT) { e = max(e, x.b); if (x.v != null && (v == null || x.v < v!!)) v = x.v }
            else { fermer(); d = x.a; e = x.b; v = x.v; ouvert = true }
        }
        fermer()
        return res
    }

    /** Zone en cours, ou la prochaine à moins de 3 km. */
    fun prochaine(l: List<VigilanceSurTrajet>, s: Double) = l.firstOrNull { it.d + it.len > s && it.d - s < 3000 }

    /** « Zone de vigilance · 80 km/h · dans 1,2 km », « Zone de vigilance · encore 800 m ». */
    fun pastille(x: VigilanceSurTrajet, s: Double): String {
        val lim = x.v?.let { " · $it km/h" } ?: ""
        return if (x.d <= s) "Zone de vigilance$lim · encore ${Trafic.distance(x.d + x.len - s)}"
        else "Zone de vigilance$lim · dans ${Trafic.distance(x.d - s)}"
    }
    /** Annonce une fois, à l'approche (moins de 400 m) ou à l'entrée de la zone. */
    fun annonce(x: VigilanceSurTrajet, s: Double): String? {
        if (x.d - s >= 400 || x.d + x.len - s <= 200) return null
        return "Zone de vigilance" + (x.v?.let { ", vitesse limitée à $it" } ?: "")
    }
}
