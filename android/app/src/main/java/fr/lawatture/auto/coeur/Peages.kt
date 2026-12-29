package fr.lawatture.auto.coeur

import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Prix d'un tracé : [sur] euros tirés des grilles, [estime] euros estimés au kilomètre (0 : prix exact). */
class PrixPeage(val sur: Double, val estime: Double) {
    val total get() = sur + estime
    /** « 7,30 € », ou « ≈ 8 € » (euro supérieur) si une partie est estimée, comme eurP dans js/app.js. */
    fun texte(): String {
        if (estime > 0) return "≈ ${max(1, ceil(total - 1e-6).toInt())} €"
        val r = Math.round(total); return (if (abs(total - r) < .005) "$r" else String.format(Locale.FRANCE, "%.2f", total)) + " €"
    }
}

/** Péages d'un tracé (voiture, classe 1, sans badge) d'après peages.json : même calcul que js/peages.js, comparé par PeagesTest. */
class Peages(t: JSONObject) {
    private class Point(val lon: Double, val lat: Double, val noms: List<String>, val osm: String, val ouvrage: Int?, val fixe: Double?)
    private class Periode(val de: String, val a: String, val prix: Double)
    private class Ouvrage(val nom: String, val base: Double, val creux: Double?, val periodes: List<Periode>, val a86: Boolean, val a355: Boolean, val zone: List<Double>?)
    private class Tranche(val texte: String, val prix: Double)
    private class Passage(val j: Int, val e: Double, var d: Double, var noms: List<String>, var osm: String, val ouvrage: Int?, var fixe: Double?, val hx: Double, val hy: Double) {
        var deux = false
        val connu get() = noms.isNotEmpty() || ouvrage != null || fixe != null
    }
    private class Ligne(val inconnu: Boolean, val eur: Double, val d0: Double, val d: Double)

    private fun <T> JSONArray.liste(f: (Int) -> T) = List(length(), f)
    private fun JSONArray.nombre(i: Int) = if (isNull(i)) null else getDouble(i)
    private val points = t.getJSONArray("points").let { a -> a.liste { i -> a.getJSONArray(i).let { p -> Point(p.getDouble(0), p.getDouble(1),
        p.getJSONArray(2).let { n -> n.liste(n::getString) }, p.optString(3), if (p.isNull(4)) null else p.getInt(4), p.nombre(5)) } } }
    private val prix = t.getJSONObject("prix").let { o -> HashMap<String, Double>(o.length() * 2).also { m -> for (k in o.keys()) m[k] = o.getDouble(k) } }
    private val km = t.getJSONObject("km").let { o -> o.keys().asSequence().associateWith(o::getDouble) }
    private val ouvrages = t.getJSONArray("ouvrages").let { a -> a.liste { i -> a.getJSONObject(i).let { o -> Ouvrage(o.getString("n"), o.getDouble("base"),
        if (o.has("creux")) o.getDouble("creux") else null,
        o.optJSONArray("p")?.let { p -> p.liste { k -> p.getJSONArray(k).let { Periode(it.getString(0), it.getString(1), it.getDouble(2)) } } }.orEmpty(),
        o.has("a86"), o.has("a355"), o.optJSONArray("z")?.takeIf { o.has("sensunique") }?.let { z -> z.liste(z::getDouble) }) } } }
    private val a86 = t.getJSONArray("a86").let { a -> a.liste { i -> a.getJSONArray(i).let { r -> r.liste(r::getString) } } }
    private val a355 = t.getJSONArray("a355").let { a -> a.liste { i -> a.getJSONArray(i).let { Tranche(it.getString(0).lowercase(Locale.FRANCE), it.getDouble(1)) } } }
    private val duo = t.getJSONObject("duo").let { o -> o.keys().asSequence().associateWith { k -> o.getJSONObject(k).let { mapOf("O" to it.getDouble("O"), "E" to it.getDouble("E"), "T" to it.getDouble("T")) } } }
    private fun case(x: Int, y: Int) = x.toLong() shl 32 or (y.toLong() and 0xffffffffL)
    private val grille = HashMap<Long, MutableList<Int>>().also { g -> points.forEachIndexed { i, p -> g.getOrPut(case(floor(p.lon * 100).toInt(), floor(p.lat * 100).toInt())) { ArrayList() } += i } }

    private fun couple(a: List<String>, b: List<String>): Double? {
        for (x in a) for (y in b) (prix["$x|$y"] ?: prix["$y|$x"])?.let { return it }
        return null
    }

    // jours fériés (Pâques : algorithme de Meeus) ; alsace : Vendredi saint et 26 décembre en plus
    private fun ferie(t: LocalDateTime, alsace: Boolean = false): Boolean {
        val y = t.year; val a = y % 19; val b = y / 100; val c = y % 100
        val h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30; val l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7
        val n = h + l - 7 * ((a + 11 * h + 22 * l) / 451) + 114
        val q = ChronoUnit.DAYS.between(LocalDate.of(y, n / 31, n % 31 + 1), t.toLocalDate()).toInt(); val k = t.monthValue * 100 + t.dayOfMonth
        return q in FETES || k in DATES || alsace && (q == -2 || k == 1226)
    }
    private fun saison(o: Ouvrage, t: LocalDateTime): Double {
        val h = t.hour; val semaine = t.dayOfWeek != DayOfWeek.SATURDAY && t.dayOfWeek != DayOfWeek.SUNDAY
        if (o.creux != null && semaine && !ferie(t) && (h in 10..15 || h >= 21 || h < 6)) return o.creux
        val j = "%02d-%02d".format(Locale.ROOT, t.monthValue, t.dayOfMonth)
        return o.periodes.firstOrNull { j >= it.de && j <= it.a }?.prix ?: o.base
    }
    private fun heure(s: String) = HEURE.find(s)!!.let { it.groupValues[1].toInt() + (it.groupValues[2].toIntOrNull() ?: 0) / 60.0 }
    private fun jour(t: LocalDateTime, alsace: Boolean = false) = if (ferie(t, alsace)) 0 else t.dayOfWeek.value % 7      // 0 : dimanche
    // tarif selon l'entrée, reconnue à la latitude de la première gare franchie : Vélizy au sud, Rueil au nord, Vaucresson (A13) entre les deux
    private fun duplex(t: LocalDateTime, lat: Double): Double? {
        val j = JOURS[jour(t)]; val h = t.hour + t.minute / 60.0
        return a86.firstOrNull { it[0].startsWith(j) && it[1] == "non" && h >= heure(it[2]) && h < heure(it[3]) }?.get(if (lat < 48.8) 9 else if (lat > 48.85) 5 else 7)?.replace(',', '.')?.toDoubleOrNull()
    }
    // libellés officiels « du lundi au jeudi, de 09h00 à 15h29, les samedis de… »
    private fun ittenheim(t: LocalDateTime): Double? {
        val j = jour(t, true); val m = t.hour * 60 + t.minute
        for (x in a355) {
            var js: Set<Int>? = null
            for (r in TRANCHES.findAll(x.texte)) {
                val g = r.groupValues
                if (g[3].isNotEmpty()) { if (js != null && j in js && m >= g[3].toInt() * 60 + g[4].toInt() && m <= g[5].toInt() * 60 + g[6].toInt()) return x.prix }
                else js = if (g[0].startsWith("tous")) (0..6).toSet() else if (g[1].isNotEmpty()) (1..(SEMAINE[g[1]] ?: 0)).toSet() else setOfNotNull(SEMAINE[g[2]])
            }
        }
        return null
    }

    /** Cabines et portiques franchis, dans l'ordre du tracé ; la même cabine reprise plus loin (demi-tour) compte à nouveau. */
    private fun franchis(c: List<LL>, cum: DoubleArray): List<Passage> {
        val vus = LinkedHashMap<Long, Passage>(); val m = 1e-4
        for (i in 1 until c.size) {
            val a = c[i - 1]; val b = c[i]; val kx = cos(a.lat * Geo.RAD) * 111320; val ky = 111200.0
            val ux = (b.lon - a.lon) * kx; val uy = (b.lat - a.lat) * ky; val l = hypot(ux, uy); cum[i] = cum[i - 1] + l
            for (x in floor((min(a.lon, b.lon) - m) * 100).toInt()..floor((max(a.lon, b.lon) + m) * 100).toInt())
                for (y in floor((min(a.lat, b.lat) - m) * 100).toInt()..floor((max(a.lat, b.lat) + m) * 100).toInt())
                    for (j in grille[case(x, y)] ?: continue) {
                        val p = points[j]; val vx = (p.lon - a.lon) * kx; val vy = (p.lat - a.lat) * ky
                        val s = if (l > 0) ((vx * ux + vy * uy) / (l * l)).coerceIn(0.0, 1.0) else 0.0; val e = hypot(vx - s * ux, vy - s * uy)
                        if (e > SEUIL) continue
                        val d = cum[i - 1] + s * l; var n = 0
                        while (true) { val q = vus[case(j, n)] ?: break; if (abs(q.d - d) <= 30) break; n++ }
                        val q = vus[case(j, n)]; val ll = if (l > 0) l else 1.0
                        if (q == null || q.e > e) vus[case(j, n)] = Passage(j, e, d, p.noms, p.osm, p.ouvrage, p.fixe, ux / ll, uy / ll)
                    }
        }
        return vus.values.sortedBy { it.d }
    }
    /** Cabines voisines d'une même gare réunies ; [Passage.deux] : gare franchie deux fois (sortie puis nouvelle entrée). */
    private fun gares(l: List<Passage>): MutableList<Passage> {
        val g = ArrayList<Passage>()
        for (x in l) {
            val p = g.lastOrNull()
            if (p == null || x.d - p.d >= 700 || !(x.osm == p.osm || x.osm.isEmpty() || p.osm.isEmpty())) { g += x; continue }
            val deux = p.deux || (p.connu && x.connu && (x.j == p.j || x.d - p.d > 150 || (x.hx * p.hx + x.hy * p.hy < .3 && x.d - p.d > 40)))
            if (!p.connu && x.connu) g[g.size - 1] = x
            g.last().deux = deux
        }
        // A79 : portiques Ouest + Est franchis à la suite = tarif « transit », un seul = tarif de l'entrée ou de la sortie
        var i = 0
        while (i < g.size) {
            val m = PORTIQUE.find(g[i].osm); val u = m?.let { duo[it.groupValues[1]] }
            if (u != null) {
                val nom = m.groupValues[1]; val v = g.getOrNull(i + 1); val transit = v != null && v.osm.startsWith("$nom ") && v.osm != g[i].osm
                g[i].noms = emptyList(); g[i].fixe = if (transit) u["T"] else u[if (m.groupValues[2] == "Ouest") "O" else "E"]
                if (transit) { g[i].osm = nom; g.removeAt(i + 1) }
            }
            i++
        }
        return g
    }

    /** Prix du tracé [p] ; [quand] : heure de passage à une distance (m) du départ. */
    fun prix(p: Chemin, quand: (Double) -> LocalDateTime): PrixPeage {
        val c = p.coords; val cum = DoubleArray(c.size); val touches = franchis(c, cum)
        val segs = p.details["toll"].orEmpty().filter { it.v == "all" }
        val g = gares(touches.filter { x -> segs.any { x.d > cum[it.a] - 1500 && x.d < cum[it.b] + 1500 } })
        // Gondreville (A19/A77) : prix différent selon que l'on vient de ou part vers le nord ou le sud de l'A77
        g.forEachIndexed { i, x ->
            if (x.osm != "Gondreville") return@forEachIndexed
            val but = x.d + if (i > 0 && couple(g[i - 1].noms, x.noms) != null) 5000 else -5000
            val nord = c[cum.indexOfFirst { it >= but }.let { if (it < 0) c.size - 1 else it }].lat > 48.0608
            x.noms = x.noms.filter { (it.endsWith("/N") || it.endsWith("NORD")) == nord }
        }

        val l = ArrayList<Ligne>(); val vus = HashMap<String, Passage>(); var entree: Passage? = null
        fun ligne(eur: Double?, d0: Double, d: Double) { l += Ligne(eur == null, eur ?: 0.0, d0, d) }
        fun seule() { entree?.let { ligne(it.fixe, it.d, it.d) }; entree = null }
        for ((i, x) in g.withIndex()) {
            val suivante = g.getOrNull(i + 1)
            if (x.ouvrage != null) {
                seule()
                val o = ouvrages[x.ouvrage]; val t = quand(x.d); val av = vus[o.nom]
                val eur = (if (o.a86) duplex(t, points[x.j].lat) else null) ?: (if (o.a355) ittenheim(t) else null) ?: saison(o, t)
                // plusieurs portiques du même ouvrage : un seul prix, sauf au retour ou bien plus loin
                if (av == null || x.d - av.d > 20000 || x.hx * av.hx + x.hy * av.hy < -.3) { vus[o.nom] = x; ligne(eur, x.d, x.d) }
                else vus[o.nom] = Passage(av.j, av.e, x.d, av.noms, av.osm, av.ouvrage, av.fixe, av.hx, av.hy)
                continue
            }
            val e = entree
            if (e != null) {
                val r = couple(e.noms, x.noms)
                if (r != null) {
                    ligne(r, e.d, x.d); entree = null
                    // la sortie est aussi une entrée : demi-tour à la gare, ou autoroute payante sans interruption jusqu'à la suivante
                    if (suivante != null) {
                        val suite = segs.sumOf { max(0.0, min(cum[it.b], suivante.d) - max(cum[it.a], x.d)) } > .8 * (suivante.d - x.d)
                        val apres = g.getOrNull(i + 2)
                        if ((x.deux || suite) && suivante.fixe == null && (suivante.deux || apres == null || couple(suivante.noms, apres.noms) == null) && couple(x.noms, suivante.noms) != null) entree = x
                    }
                    continue
                }
                seule()
            }
            if (suivante != null && couple(x.noms, suivante.noms) != null) { entree = x; continue }
            ligne(x.fixe, x.d, x.d)
        }
        seule()

        // morceaux payants proches d'une gare sans prix : tarif au km de la route
        val refs = p.details["street_ref"].orEmpty()
        fun parKm(i: Int): Double = refs.firstOrNull { i >= it.a && i < it.b }?.v?.split(';', ',')?.firstNotNullOfOrNull { km[it.filterNot(Char::isWhitespace).uppercase(Locale.FRANCE)]?.takeIf { x -> x > 0 } } ?: TARIF_KM
        var eurKm = 0.0; var mKm = 0.0
        if (l.any { it.inconnu }) for (s in segs) for (i in s.a until s.b) {
            val m = (cum[i] + cum[i + 1]) / 2; var bd = 9e4; var inconnu = true
            for (x in l) { val d = if (m >= x.d0 && m <= x.d) -1.0 else min(abs(m - x.d0), abs(m - x.d)); if (d < bd) { bd = d; inconnu = x.inconnu } }
            if (inconnu) { val q = cum[i + 1] - cum[i]; mKm += q; eurKm += q / 1000 * parKm(i) }
        }
        // ouvrage gratuit au retour (île de Ré) : pas d'estimation
        val libre = segs.any { s -> ouvrages.any { o -> o.zone != null && hypot((c[s.a].lon - o.zone[1]) * 77, (c[s.a].lat - o.zone[0]) * 111) < o.zone[2] } }
        if (mKm < 1500 || (libre && mKm < 6000)) eurKm = 0.0
        return PrixPeage(l.sumOf { it.eur }, eurKm)
    }
    /** Prix d'un trajet qui part à [depart] : heures de passage d'après la durée du tracé, sans les arrêts. */
    fun prix(p: Chemin, depart: LocalDateTime = LocalDateTime.now()) = prix(p) { d -> depart.plusSeconds((p.temps / 1000 * d / max(1.0, p.distance)).toLong()) }

    private companion object {
        const val TARIF_KM = .105
        const val SEUIL = 3.0
        val FETES = setOf(1, 39, 50)
        val DATES = setOf(101, 501, 508, 714, 815, 1101, 1111, 1225)
        val JOURS = listOf("Dimanches", "Lundi", "Mardi", "Mercredi", "Jeudi", "Vendredi", "Samedi")
        val SEMAINE = mapOf("lundi" to 1, "mardi" to 2, "mercredi" to 3, "jeudi" to 4, "vendredi" to 5, "samedi" to 6, "dimanche" to 0)
        val HEURE = Regex("(\\d+)H(\\d*)")
        val PORTIQUE = Regex("^(.*) (Ouest|Est)$")
        val TRANCHES = Regex("tous les jours|du lundi au (\\w+?)(?=\\s*de|,| )|les (vendredi|samedi|dimanche)s?|(?:et )?de\\s*(\\d+)h(\\d+) à (\\d+)h(\\d+)")
    }
}
