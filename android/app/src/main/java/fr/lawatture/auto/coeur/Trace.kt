package fr.lawatture.auto.coeur

import kotlin.math.*

/*
 * Portage Kotlin de js/guidage.js (géométrie, préparation du tracé, consignes).
 * Le guidage doit continuer quand la carte n'est plus affichée (autre appli à l'écran, téléphone verrouillé) :
 * il ne peut donc pas dépendre d'une page web. Le test PariteTest compare ce portage à guidage.js : si l'un
 * des deux change sans l'autre, le test échoue.
 */

/** Point géographique, dans l'ordre de GraphHopper : longitude, latitude. */
data class LL(val lon: Double, val lat: Double)

data class Arret(
    val nom: String, val lon: Double, val lat: Double,
    val recharge: Boolean = false, val socVise: Int = 80, val kw: Double = 0.0,
    val final: Boolean = false, val ci: Int = -1, val d: Double = 0.0, val t: Double = 0.0,
    /** Arrêt hors de la trace principale (détour) : rangs de la sortie et du retour (-1 : aucun détour), leurs distances. */
    val ea: Int = -1, val eb: Int = -1, val d0: Double = 0.0, val d1: Double = 0.0,
    /** Portion de la trace principale que le détour contourne : elle reprend sa place si la sortie est manquée. */
    val contourne: Chemin? = null,
) { val enDetour get() = ea >= 0 && eb > ea }

/**
 * Réponse GraphHopper, déjà lue (voir Api.kt). Temps en millisecondes, distances en mètres.
 * [alt] : altitude de chaque point de [coords] (m), si le serveur l'a donnée (elevation: true) ; sinon null.
 */
class Chemin(
    val coords: List<LL>, val distance: Double, val temps: Double,
    val consignes: List<ConsigneBrute>, val accroches: List<LL>,
    val details: Map<String, List<Detail>>,
    val alt: List<Double>? = null,
    /** Profil du serveur d'un tracé enregistré : ses recalculs restent dessus. */
    val profil: String? = null,
)
data class ConsigneBrute(val sign: Int, val rue: String, val ref: String, val sortie: Int, val a: Int, val b: Int, val distance: Double, val temps: Double,
    /** Panneaux (OpenStreetMap) : destinations, route annoncée, nom de l'échangeur. */
    val dest: String = "", val destRef: String = "", val jct: String = "")
data class Detail(val a: Int, val b: Int, val v: String)

class Consigne(val k: Int, val sign: Int, val rue: String, var ref: String, val sortie: Int, val a: Int, val b: Int, val temps: Double,
    val dest: String = "", val destRef: String = "", val jct: String = "") {
    var d = 0.0
    /** Fin de la manœuvre : sortie de l'anneau d'un rond-point (la consigne y reste affichée), sinon [d]. */
    var fin = 0.0
    /** Manœuvre d'un détour ; [vers] : l'arrêt que rejoint sa première manœuvre (« la borne … »). */
    var det = false; var vers = ""
    /** Direction des panneaux, deux noms au plus. */
    var dir = ""
    /** Sortie numérotée : numéro (« 3a »), et nom s'il n'est pas déjà parmi les directions (« Porte d’Angleterre »). */
    var num = ""; var nom = ""
    /** Angle réel de la manœuvre mesuré sur le tracé, positif vers la droite. */
    var delta = 0.0
    var genre = "straight"
    var dDebut = 0.0
    val dit = HashSet<String>()
}
data class Limite(val d0: Double, val d1: Double, val v: Int)
data class PointTrace(val ll: LL, val cap: Double, val t: Double, val i: Int)
data class Projection(val ecart: Double, val s: Double, val i: Int)

object Geo {
    const val RAD = PI / 180
    fun dist(a: LL, b: LL): Double {
        val s = sin((b.lat - a.lat) * RAD / 2).pow(2) + cos(a.lat * RAD) * cos(b.lat * RAD) * sin((b.lon - a.lon) * RAD / 2).pow(2)
        return 12742e3 * asin(sqrt(s))
    }
    fun cap(a: LL, b: LL): Double {
        val y = sin((b.lon - a.lon) * RAD) * cos(b.lat * RAD)
        val x = cos(a.lat * RAD) * sin(b.lat * RAD) - sin(a.lat * RAD) * cos(b.lat * RAD) * cos((b.lon - a.lon) * RAD)
        return (atan2(y, x) / RAD + 360) % 360
    }
    /** Écart signé entre deux caps, entre -180 et 180. */
    fun tourne(a: Double, b: Double) = ((b - a) % 360 + 540) % 360 - 180
    fun ecartCap(a: Double, b: Double) = abs(tourne(b, a))
}

class Trace(val chemin: Chemin, arrets: List<Arret>) {
    val c = chemin.coords
    val n = c.size
    val cum = DoubleArray(n)
    val tcum = DoubleArray(n)
    val caps = DoubleArray(n)
    val consignes: List<Consigne>
    val limites: List<Limite>
    var arrets: List<Arret>; private set
    val total: Double get() = cum[n - 1]
    val temps: Double get() = tcum[n - 1]

    init {
        require(n >= 2) { "Tracé vide" }
        for (i in 1 until n) cum[i] = cum[i - 1] + Geo.dist(c[i - 1], c[i])
        for (i in 0 until n - 1) caps[i] = Geo.cap(c[i], c[i + 1])
        caps[n - 1] = caps[n - 2]
        // points confondus : cap du segment voisin, sinon cap 0 parasite
        for (i in 1 until n - 1) if (cum[i + 1] - cum[i] < 1) caps[i] = caps[i - 1]
        for (i in n - 3 downTo 0) if (cum[i + 1] - cum[i] < 1) caps[i] = caps[i + 1]
        consignes = chemin.consignes.mapIndexed { k, x -> Consigne(k, x.sign, x.rue, x.ref, x.sortie, x.a, x.b, x.temps / 1000, x.dest, x.destRef, x.jct) }
        if (consignes.isNotEmpty()) for (x in consignes) {
            val l = (cum[x.b] - cum[x.a]).let { if (it == 0.0) 1.0 else it }
            for (i in x.a + 1..x.b) tcum[i] = tcum[x.a] + x.temps * (cum[i] - cum[x.a]) / l
        } else for (i in 1 until n) tcum[i] = chemin.temps / 1000 * cum[i] / max(1.0, cum[n - 1])
        for (q in chemin.details["street_ref"].orEmpty()) for (x in consignes)
            if (x.ref.isEmpty() && q.v.isNotEmpty() && x.a >= q.a && x.a < q.b) x.ref = q.v
        for (x in consignes) x.d = cum[x.a]
        // rond-point : angle mesuré à la vraie sortie de l'anneau (détail « roundabout »), voir prepare() dans guidage.js
        val anneaux = chemin.details["roundabout"].orEmpty().filter { it.v == "true" }
        for (x in consignes) {
            val q = if (x.sign == 6) anneaux.firstOrNull { it.a <= x.a + 1 && it.b > x.a } else null
            val d = if (q != null) cum[q.a] else x.d
            val out = if (q != null) cum[min(q.b, max(x.b, x.a + 1))] else if (x.sign == 6) cum[x.b] else d
            val pres = if (q != null) 8.0 else 0.0; val loin = if (q != null) 45.0 else 30.0
            x.fin = if (q != null) max(x.d, out) else x.d
            // l'anneau n'a pas de numéro : celui de la route prise en sortant (à moins de 150 m, avant la consigne suivante)
            if (q != null && x.ref.isEmpty()) x.ref = chemin.details["street_ref"].orEmpty()
                .firstOrNull { it.v.isNotEmpty() && it.b > q.b && it.a < max(x.b, q.b + 1) && cum[max(it.a, q.b)] - cum[q.b] <= 150 }?.v.orEmpty()
            x.delta = if (d < 1 || out >= total - 1) 0.0
            else Geo.tourne(capEntre(max(0.0, d - loin), if (d > pres + 1) d - pres else d), capEntre(if (out + pres < total - 1) out + pres else out, out + loin))
            x.genre = Phrases.genre(x)
        }
        limites = chemin.details["max_speed"].orEmpty().mapNotNull { q ->
            val v = q.v.toDoubleOrNull()?.roundToInt() ?: 0
            if (v > 0) Limite(cum[q.a], cum[q.b], v) else null
        }
        val idx = indices(chemin.accroches.ifEmpty { listOf(c[0]) + arrets.map { LL(it.lon, it.lat) } })
        this.arrets = arrets.mapIndexed { k, a ->
            val i = if (a.ci >= 0) min(n - 1, a.ci) else idx.getOrElse(k + 1) { n - 1 }
            a.copy(ci = i, d = cum[i], t = tcum[i], d0 = if (a.enDetour) cum[min(n - 1, a.ea)] else 0.0, d1 = if (a.enDetour) cum[min(n - 1, a.eb)] else 0.0)
        }
        for (q in this.arrets) if (q.enDetour) {
            var prem = true
            for (x in consignes) if (x.sign != 4 && x.d >= q.d0 - 40 && x.d <= q.d1 + 10) {
                x.det = true
                if (prem && x.genre != "straight" && x.genre != "stop" && x.d < q.d) { x.vers = (if (q.recharge) "la borne " else "") + q.nom.ifEmpty { "l'étape" }; prem = false }
            }
        }
        val buts = this.arrets.map { it.nom }
        consignes.forEachIndexed { k, x ->
            Phrases.sortie(x, consignes.getOrNull(k - 1)); x.dir = Phrases.direction(x, buts)
            // bretelle qui porte encore le numéro de la route quittée : « sortie 3a vers la N 814 » tromperait
            if (x.num.isNotEmpty() && x.ref.isNotEmpty() && chemin.details["street_ref"].orEmpty().any { it.v == x.ref && it.a < x.a && it.b >= x.a }) x.ref = ""
        }
    }

    /** Change le niveau visé d'une recharge : le tracé ne bouge pas. */
    fun viser(a: Arret, soc: Int) { arrets = arrets.map { if (Arrets.meme(it, a)) it.copy(socVise = soc) else it } }

    private fun capEntre(d0: Double, d1: Double) = Geo.cap(pointA(d0).ll, pointA(d1).ll)

    /** Rang dans le tracé des points demandés, dans l'ordre. */
    private fun indices(w: List<LL>): List<Int> {
        val r = mutableListOf(0)
        for (j in 1 until w.size - 1) {
            var k = r[j - 1]; var mieux = Double.POSITIVE_INFINITY
            for (i in r[j - 1] until n) {
                val d = (c[i].lon - w[j].lon).pow(2) + (c[i].lat - w[j].lat).pow(2)
                if (d < mieux) { mieux = d; k = i }
            }
            r += k
        }
        return r + (n - 1)
    }

    fun segment(s: Double): Int {
        var lo = 0; var hi = n - 1
        while (hi - lo > 1) { val m = (lo + hi) shr 1; if (cum[m] <= s) lo = m else hi = m }
        return lo
    }

    fun pointA(s0: Double): PointTrace {
        val s = s0.coerceIn(0.0, total)
        val i = segment(s); val j = min(i + 1, n - 1); val l = cum[j] - cum[i]
        val t = if (l > 0) (s - cum[i]) / l else 0.0
        return PointTrace(LL(c[i].lon + (c[j].lon - c[i].lon) * t, c[i].lat + (c[j].lat - c[i].lat) * t), caps[i], tcum[i] + (tcum[j] - tcum[i]) * t, i)
    }

    /** Projection d'une position sur le tracé entre s0 et s1 ; cap : départage un aller-retour sur la même rue. */
    fun projeter(p: LL, s0: Double = 0.0, s1: Double = Double.POSITIVE_INFINITY, cap: Double? = null): Projection {
        val kx = cos(p.lat * Geo.RAD); val m = 111195.0
        val i0 = segment(max(0.0, s0)); val i1 = min(n - 2, segment(min(total, s1)) + 1)
        var r = Projection(Double.POSITIVE_INFINITY, 0.0, 0); var eff = Double.POSITIVE_INFINITY
        for (i in i0..i1) {
            val ax = (c[i].lon - p.lon) * kx * m; val ay = (c[i].lat - p.lat) * m
            val dx = (c[i + 1].lon - p.lon) * kx * m - ax; val dy = (c[i + 1].lat - p.lat) * m - ay
            val l2 = dx * dx + dy * dy
            val t = if (l2 > 0) (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0) else 0.0
            val off = hypot(ax + dx * t, ay + dy * t)
            val pen = if (cap != null && Geo.ecartCap(caps[i], cap) > 100) 40.0 else 0.0
            if (off + pen < eff) { eff = off + pen; r = Projection(off, cum[i] + (cum[i + 1] - cum[i]) * t, i) }
        }
        return r
    }

    /** Tangente au tracé en s, mesurée entre r mètres derrière et r mètres devant (tangent() dans guidage.js) : cap de la flèche et de la caméra 3D. */
    fun tangente(s0: Double, r: Double): Double {
        val s = s0.coerceIn(0.0, total); val a = pointA(s - r).ll; val b = pointA(s + r).ll
        return if (Geo.dist(a, b) < r * .5) caps[segment(s)] else Geo.cap(a, b)
    }
    /** Portion du tracé couverte par la flèche blanche de la manœuvre (arrowOf() dans guidage.js), ou null. */
    fun fleche(x: Consigne?): Pair<Double, Double>? {
        if (x == null || x.genre == "straight" || x.genre == "flag" || x.genre == "stop") return null
        val nx = consignes.getOrNull(x.k + 1)
        val f = min(min(total, x.fin + if (abs(x.sign) == 7) 90 else 38), if (nx != null && nx.sign != 5 && nx.sign != 4 && nx.d - x.fin > 20) nx.d - 4 else Double.POSITIVE_INFINITY)
        return if (f - x.d < 8) null else max(0.0, x.d - 28) to f
    }

    fun limiteA(s: Double) = limites.firstOrNull { s >= it.d0 && s < it.d1 }?.v ?: 0
    /** Route suivie à la distance s : numéro ou nom, pour le combiné. */
    fun routeA(s: Double): String = consignes.lastOrNull { it.d <= s + 1 }?.let { Phrases.refCourte(it.ref).ifEmpty { it.rue } } ?: ""
}

object Phrases {
    private fun plat(t: String) = java.text.Normalizer.normalize(t, java.text.Normalizer.Form.NFD).replace(Regex("[\\u0300-\\u036f]"), "").lowercase()
    private val SORTIE = Regex("^Sortie (\\d\\S*)(?: · (.+))?$")
    /** Numéro et nom de la sortie, écrits par le serveur « Sortie 3a · Porte d’Angleterre » : sortie() dans guidage.js. */
    fun sortie(x: Consigne, prec: Consigne?) {
        val m = SORTIE.find(x.jct)
        x.num = if (m != null && x.sign !in 4..6 && prec?.jct != x.jct) m.groupValues[1] else ""
        fun s(t: String) = plat(t).replace(Regex("[^a-z0-9]"), "")
        x.nom = m?.groupValues?.get(2)?.takeIf { x.num.isNotEmpty() && it.isNotEmpty() && s(it) !in s(x.dest) }.orEmpty()
    }
    private val TOUTES = Regex("(toutes|autres) directions", RegexOption.IGNORE_CASE)
    /** Direction des panneaux : deux noms au plus, d'abord celui d'une étape du trajet ; sinon le nom de l'échangeur. */
    fun direction(x: Consigne, buts: List<String>): String {
        val tous = x.dest.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val l = tous.filter { !TOUTES.matches(it) }.ifEmpty { tous }          // « Toutes directions » seulement à défaut de ville
        if (l.isEmpty()) return if (SORTIE.containsMatchIn(x.jct)) "" else x.jct
        val b = buts.map(::plat).filter { it.isNotEmpty() }
        val (vus, autres) = l.partition { t -> val p = plat(t); b.any { it.contains(p) || p.split(' ', '-')[0] == it.split(' ', ',', '-')[0] } }
        return (vus + autres).take(2).joinToString(", ")
    }
    /** Valeur lue sur une ligne brisée, constante aux deux bouts : brisee() dans guidage.js. */
    private fun brisee(x: Double, vararg l: Pair<Double, Double>): Double {
        if (x <= l[0].first) return l[0].second
        for (i in 1 until l.size) { val (a, p) = l[i - 1]; val (b, q) = l[i]; if (x <= b) return p + (q - p) * (x - a) / (b - a) }
        return l.last().second
    }
    /** Zoom du suivi selon la vitesse (m/s), continu : zoomVitesse() dans guidage.js. */
    fun zoomVitesse(v: Double) = brisee(v, 7.0 to 16.8, 14.0 to 16.4, 19.0 to 15.8, 28.0 to 15.2)
    /** Zoom à l'approche d'une manœuvre (0 : selon la vitesse), zoomOf() dans guidage.js ; [deja] : approche déjà commencée. */
    fun zoom(x: Consigne?, dist: Double, v: Double, deja: Boolean = false): Double =
        if (x == null || x.genre == "straight" && x.sign != 5 || dist > (if (deja) 450.0 else (v * 12).coerceIn(150.0, 400.0))) 0.0
        else if (x.sign == 6) 17.4 else brisee(v, 8.0 to 17.4, 14.0 to 16.9)
    fun genre(x: Consigne): String {
        val s = x.sign
        when (s) {
            4 -> return "flag"; 5 -> return "stop"; 6 -> return "roundabout"; 7 -> return "keep-right"; -7 -> return "keep-left"
            -98, -8, 8 -> return "uturn"
        }
        // « continuez » alors que la route tourne nettement : le virage est dessiné et annoncé
        if (s == 0 && abs(x.delta) >= 40) return if (x.delta > 0) "follow-right" else "follow-left"
        if (abs(s) !in 1..3) return "straight"                        // 0, -6 et codes non gérés
        if (x.delta == 0.0) return (if (abs(s) == 1) "slight-" else if (abs(s) == 3) "sharp-" else "turn-") + if (s > 0) "right" else "left"
        val a = abs(x.delta)
        if (a >= 160) return "uturn"
        return (if (a < 40) "slight-" else if (a < 125) "turn-" else "sharp-") + if (x.delta > 0) "right" else "left"
    }
    private val BASE = mapOf(
        "turn-right" to "tournez à droite", "turn-left" to "tournez à gauche",
        "slight-right" to "tournez légèrement à droite", "slight-left" to "tournez légèrement à gauche",
        "sharp-right" to "tournez fortement à droite", "sharp-left" to "tournez fortement à gauche",
        "keep-right" to "serrez à droite", "keep-left" to "serrez à gauche", "uturn" to "faites demi-tour",
        "follow-right" to "suivez la route à droite", "follow-left" to "suivez la route à gauche",
        "straight" to "continuez tout droit", "roundabout" to "au rond-point",
        "flag" to "vous êtes arrivé à destination", "stop" to "vous êtes arrivé à l'étape",
    )
    private fun rang(n: Int) = when (n) { 1 -> "première"; 2 -> "deuxième"; 3 -> "troisième"; 4 -> "quatrième"; 5 -> "cinquième"; else -> "${n}e" }
    private val REF = Regex("^([ADNEM])[\\s\\u00a0]?(\\d)")
    fun refCourte(ref: String) = if (ref.isEmpty()) "" else ref.split(';', ',')[0].trim().replace(REF, "$1 $2")
    /** Texte affiché : « A 13 · Avenue de Caen » ; « vers A 7 » : route rejointe plus loin ; « Sortie 3a · Porte d’Angleterre ». */
    fun route(x: Consigne): String = voie(x).let { v -> if (x.num.isEmpty()) v else listOf("Sortie ${x.num}", v.ifEmpty { x.nom }).filter { it.isNotEmpty() }.joinToString(" · ") }
    private fun voie(x: Consigne): String = listOf(if (x.ref.isEmpty() && x.destRef.isNotEmpty()) "vers ${refCourte(x.destRef)}" else refCourte(x.ref), if (x.rue != x.ref) x.rue else "").filter { it.isNotEmpty() }.joinToString(" · ")
    fun phrase(x: Consigne, futur: Boolean = false): String {
        if (futur && x.sign == 4) return "vous arriverez à destination"
        if (futur && x.sign == 5) return "vous arriverez à l'étape"
        var p = if (x.num.isNotEmpty()) "prenez la sortie ${x.num}${if (x.sign < 0) " à gauche" else ""}" else BASE[x.genre] ?: BASE.getValue("straight")
        if (x.sign == 6) p += if (x.sortie > 0) ", prenez la ${rang(x.sortie)} sortie" else ", continuez"
        if (x.sign == 4 || x.sign == 5) return p
        val ref = refCourte(x.ref.ifEmpty { x.destRef }); val nom = if (x.rue != x.ref) x.rue else ""
        val sur = if (ref.isNotEmpty()) (if (Regex("^[AE]\\s").containsMatchIn(ref)) "l'" else "la ") + ref else nom
        if (sur.isNotEmpty()) p += (if (x.sign == 6 || x.num.isNotEmpty() || x.ref.isEmpty() && x.destRef.isNotEmpty()) " vers " else " sur ") + sur
        if (x.vers.isNotEmpty()) return "$p, pour rejoindre ${x.vers}"
        if (x.dir.isNotEmpty()) p += ", direction ${x.dir.split(',')[0]}"
        else if (x.nom.isNotEmpty() && sur.isEmpty()) p += ", ${x.nom}"  // nom de la sortie : dit seulement sans route ni direction
        return p
    }
    fun distanceDite(d: Double): String {
        if (d >= 950) {
            val k = rond(d / 100) / 10.0
            return "${if (k % 1.0 == 0.0) k.toInt().toString() else k.toString().replace('.', ',')} kilomètre${if (k >= 2) "s" else ""}"
        }
        return "${if (d >= 200) rond(d / 50) * 50 else max(10, rond(d / 10) * 10)} mètres"
    }
    fun majuscule(t: String) = t.replaceFirstChar { it.uppercase() }
    /** Âge d'un statut de borne, comme ago() du site : « il y a 5 min », « il y a 2 h ». */
    fun ilYa(min: Int): String = if (min < 1) "à l'instant" else if (min < 60) "il y a $min min" else if (min < 48 * 60) "il y a ${rond(min / 60.0)} h" else "il y a ${rond(min / 1440.0)} j"
    /** Distance écrite courte : « 850 m », « 4,2 km », « 31 km ». */
    fun km(m: Double): String = if (m < 1000) "${rond(m / 50) * 50} m" else if (m < 10000) (rond(m / 100) / 10.0).toString().replace('.', ',') + " km" else "${rond(m / 1000)} km"
    /** Math.round de JavaScript (0,5 vers le haut). */
    fun rond(v: Double) = floor(v + 0.5).toInt()
}
