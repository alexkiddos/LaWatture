package fr.lawatture.auto.coeur

import org.json.JSONObject
import java.time.OffsetDateTime
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Événement de trafic.json (Bison Futé, voir outils/trafic_build.py), avec ce qu'il faut pour le trajet.
 * [lv] : en cours (bouchon, accident, obstacle, météo, fermeture de moins de 48 h) ; sinon durable.
 * [dir] : section de chaussées séparées, orientée dans le sens de circulation concerné.
 * [json] : l'entité telle que lue, envoyée à la carte (assets/auto/carte.js) qui la dessine comme le site.
 */
class EvTrafic(val id: String, val k: String, val lv: Boolean, val dir: Boolean, val ligne: Boolean, val pts: List<LL>, val q: Int, val json: JSONObject)
/** Événement sur un tracé : [d] distance le long du tracé, [len] longueur concernée sur le tracé. */
class SurTrajet(val d: Double, val len: Double, val ev: EvTrafic)

/** Même logique que le site (js/app.js : loadTrafic, trafficAlong, trafficTag, navTraffic ; js/trafic.js). */
object Trafic {
    /** Fichier plus vieux : Bison Futé injoignable depuis trop longtemps, rien n'est affiché. */
    const val PERIME_MS = 45 * 60 * 1000L
    private const val EN_COURS_H = 48
    val TXT = mapOf("bouchon" to "Bouchon", "accident" to "Accident", "fermeture" to "Route fermée", "travaux" to "Travaux",
        "obstacle" to "Obstacle", "meteo" to "Conditions météo", "restriction" to "Restriction")
    private val MOTS = linkedMapOf("accident" to ("accident" to "accidents"), "fermeture" to ("route fermée" to "routes fermées"),
        "bouchon" to ("bouchon" to "bouchons"), "obstacle" to ("obstacle" to "obstacles"), "meteo" to ("alerte météo" to "alertes météo"),
        "travaux" to ("zone de travaux" to "zones de travaux"))

    private fun date(s: String?): Long? = s?.takeIf { it.isNotEmpty() }?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
    /** Heure de génération du fichier, en ms. */
    fun genere(j: JSONObject): Long? = date(j.optString("t"))

    fun lire(j: JSONObject, maintenant: Long): List<EvTrafic> {
        val f = j.optJSONObject("f")?.optJSONArray("features") ?: return emptyList()
        return (0 until f.length()).mapNotNull { i ->
            val x = f.optJSONObject(i) ?: return@mapNotNull null
            val p = x.optJSONObject("properties") ?: return@mapNotNull null; val g = x.optJSONObject("geometry") ?: return@mapNotNull null
            val c = g.optJSONArray("coordinates") ?: return@mapNotNull null
            val ligne = g.optString("type") == "LineString"
            val pts = if (ligne) (0 until c.length()).map { c.getJSONArray(it).let { a -> LL(a.getDouble(0), a.getDouble(1)) } } else listOf(LL(c.getDouble(0), c.getDouble(1)))
            if (pts.isEmpty() || ligne && pts.size < 2) return@mapNotNull null
            val k = p.optString("k", "restriction"); val deb = date(p.optString("deb"))
            val lv = k in setOf("bouchon", "accident", "obstacle", "meteo") || k == "fermeture" && deb != null && maintenant - deb < EN_COURS_H * 3600_000L
            EvTrafic(p.optString("id", "$i"), k, lv, p.optInt("dir", 0) == 1, ligne, pts, p.optInt("q", 0), x)
        }
    }

    /**
     * Événements sur le tracé : un point à moins de 35 m (40 m pour un événement ponctuel) ; une section doit en plus
     * être parallèle au tracé sur au moins deux points et, orientée (dir), aller dans le même sens que nous.
     */
    fun leLong(r: Trace, l: List<EvTrafic>): List<SurTrajet> {
        if (l.isEmpty() || r.n < 2) return emptyList()
        val grille = HashMap<Long, MutableList<Int>>()
        fun cle(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)
        for (i in 0 until r.n - 1) {
            val a = r.c[i]; val b = r.c[i + 1]
            val x0 = floor(min(a.lon, b.lon) * 100).toInt(); val x1 = floor(max(a.lon, b.lon) * 100).toInt()
            val y0 = floor(min(a.lat, b.lat) * 100).toInt(); val y1 = floor(max(a.lat, b.lat) * 100).toInt()
            if ((x1 - x0 + 1) * (y1 - y0 + 1) > 400) continue
            for (x in x0..x1) for (y in y0..y1) grille.getOrPut(cle(x, y)) { ArrayList() } += i
        }
        class Proj(val dist: Double, val d: Double, val i: Int)
        fun proche(q: LL): Proj? {
            val cx = floor(q.lon * 100).toInt(); val cy = floor(q.lat * 100).toInt()
            val kx = 111320 * cos(q.lat * Geo.RAD); val ky = 110540.0
            var best: Proj? = null; val vus = HashSet<Int>()
            for (x in cx - 1..cx + 1) for (y in cy - 1..cy + 1) for (i in grille[cle(x, y)].orEmpty()) {
                if (!vus.add(i)) continue
                val a = r.c[i]; val b = r.c[i + 1]
                val ax = (b.lon - a.lon) * kx; val ay = (b.lat - a.lat) * ky; val px = (q.lon - a.lon) * kx; val py = (q.lat - a.lat) * ky
                val l2 = ax * ax + ay * ay; val t = if (l2 > 0) ((px * ax + py * ay) / l2).coerceIn(0.0, 1.0) else 0.0
                val dist = hypot(px - t * ax, py - t * ay)
                if (best == null || dist < best.dist) best = Proj(dist, r.cum[i] + t * (r.cum[i + 1] - r.cum[i]), i)
            }
            return best
        }
        val res = ArrayList<SurTrajet>()
        for (e in l) {
            val ok = ArrayList<Double>()
            e.pts.forEachIndexed { k, q ->
                val m = proche(q) ?: return@forEachIndexed
                if (m.dist > (if (e.ligne) 35.0 else 40.0)) return@forEachIndexed
                if (e.ligne) {
                    val cr = Geo.cap(r.c[m.i], r.c[m.i + 1]); val ce = if (k < e.pts.size - 1) Geo.cap(q, e.pts[k + 1]) else Geo.cap(e.pts[k - 1], q)
                    val diff = Geo.ecartCap(cr, ce)
                    if (if (e.dir) diff > 60 else min(diff, 180 - diff) > 45) return@forEachIndexed
                }
                ok += m.d
            }
            if (ok.isEmpty() || e.ligne && ok.size < min(2, e.pts.size)) continue
            res += SurTrajet(ok.min(), ok.max() - ok.min(), e)
        }
        return res.sortedBy { it.d }
    }

    /** « 1 bouchon · 2 zones de travaux » (deux catégories au plus), vide s'il n'y a rien. */
    fun resume(l: List<SurTrajet>): String {
        val n = l.groupingBy { it.ev.k }.eachCount()
        val parts = MOTS.filter { (k, _) -> (n[k] ?: 0) > 0 }.map { (k, m) -> val x = n.getValue(k); "$x ${if (x > 1) m.second else m.first}" }
        return parts.take(2).joinToString(" · ") + if (parts.size > 2) "…" else ""
    }

    /** Prochain événement à moins de 30 km (restrictions exclues), y compris celui dans lequel on se trouve. */
    fun prochain(l: List<SurTrajet>, s: Double) = l.firstOrNull { it.ev.k != "restriction" && it.d + it.len > s - 30 && it.d - s < 30000 }

    /** Texte de la pastille du guidage : « Bouchon 1,2 km · dans 4,0 km », « Bouchon · encore 800 m ». */
    fun pastille(x: SurTrajet, s: Double): String {
        val t = TXT[x.ev.k] ?: "Événement"
        if (x.d <= s) return "$t · encore ${distance(x.d + x.len - s)}"
        val ext = if (x.len > 300) x.len else x.ev.q.toDouble()
        return "$t${if (ext > 0) " " + distance(ext) else ""} · dans ${distance(x.d - s)}"
    }
    /** « 300 m », « 1,2 km », « 12 km », comme fmtDist de js/guidage.js. */
    fun distance(d: Double): String = when {
        d >= 10000 -> "${Phrases.rond(d / 1000)} km"
        d >= 1000 -> String.format(java.util.Locale.FRANCE, "%.1f km", Phrases.rond(d / 100) / 10.0)
        d >= 300 -> "${Phrases.rond(d / 50) * 50} m"
        else -> "${max(0, Phrases.rond(d / 10) * 10)} m"
    }
    /** Annonce vers 2 km, une fois, pour les événements en cours et les fermetures. */
    fun annonce(x: SurTrajet, s: Double): String? {
        val dd = x.d - s
        if (!(x.ev.lv || x.ev.k == "fermeture") || dd >= 2000 || dd <= 100) return null
        return "Attention, ${(TXT[x.ev.k] ?: "événement").lowercase()} dans ${Phrases.distanceDite(dd)}"
    }
}
