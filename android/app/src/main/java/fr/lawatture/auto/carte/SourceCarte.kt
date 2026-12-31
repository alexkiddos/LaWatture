package fr.lawatture.auto.carte

import fr.lawatture.auto.Moteur
import fr.lawatture.auto.coeur.Arret
import fr.lawatture.auto.coeur.Geo
import fr.lawatture.auto.coeur.LL
import fr.lawatture.auto.coeur.Phrases
import fr.lawatture.auto.coeur.Position
import fr.lawatture.auto.coeur.SurTrajet
import fr.lawatture.auto.coeur.Trace
import fr.lawatture.auto.coeur.Vigilance

class VarianteCarte(val c: List<LL>, val min: Int)
/** Portion [a, b] (rangs de points) du tracé suivi qui quitte la trace principale ; [t], son dessin : 1 prévu, 2 engagé, 4 caché. */
class Detour(val a: Int, val b: Int, val t: Int)
/** Flèche blanche de la prochaine manœuvre : portion [a, b] du tracé (m) ; [vert] : manœuvre d'un détour. */
data class FlecheRoute(val a: Double, val b: Double, val vert: Boolean)
/** Portion de la trace principale contournée par un détour ; passee : atténuée (sortie proche ou prise). */
class Contourne(val c: List<LL>, val passee: Boolean)
class PointTrafic(val ll: LL, val cle: String, val rang: Int)

/**
 * Ce que dessine la carte native, d'où qu'il vienne : du moteur Kotlin (Android Auto, MoteurSource) ou de la page web
 * du téléphone (SourcePage, poussée par js/app.js pendant le guidage). La source prévient la carte quand quelque chose change.
 */
abstract class SourceCarte {
    var carte: CarteNative? = null

    /** Tracé suivi (null hors guidage). */
    abstract val trace: Trace?
    /** Abscisse connue sur le tracé (m), -1 hors du tracé ; vitesse (m/s). */
    abstract val sGps: Double
    abstract val vGps: Double
    /** Zoom demandé par la prochaine manœuvre (0 : selon la vitesse), sa flèche sur la route ; arrivée atteinte. */
    abstract val zoomManoeuvre: Double
    abstract val fleche: FlecheRoute?
    abstract val arrive: Boolean
    /** Aperçu « étape » : abscisse de la prochaine étape. */
    abstract val finEtape: Double?
    /** 0 suivi, 1 aperçu jusqu'à la prochaine étape, 2 trajet complet. */
    abstract val vue: Int
    abstract val orient: String
    abstract val nuit: Boolean
    abstract val fond: String
    abstract val position: Position?
    abstract val variantes: List<VarianteCarte>
    abstract val choisie: Int
    abstract val arretsApercu: List<Arret>
    abstract val bornes: List<Pair<LL, String>>
    abstract val semis: List<Pair<LL, String>>
    abstract fun trafic(): List<PointTrafic>
    abstract fun vigil(): List<LL>
    /** Place de la voiture en suivi 3D, en fraction de la hauteur libre (null : réglage de la voiture). */
    open val hautSuivi: Double? = null
    open val detours: List<Detour> = emptyList()
    /** Prix des portions à péage du tracé (téléphone). */
    open val peages: List<Pair<LL, String>> = emptyList()
    open val contournes: List<Contourne> = emptyList()
    /** Rang du dernier arrêt atteint : ce qui le précède n'est plus dessiné (repartir par la même route : le parcouru cacherait la suite). */
    open val debut: Int get() = 0
    /** Conduite sans trajet : décidée par la source (page du téléphone) ; null : par la carte, selon la vitesse. */
    open val enRoute: Boolean? = null
    /** Point posé sur la carte par un appui long (téléphone). */
    open val pose: LL? get() = null
    open fun ouvrir() {}
    open fun fermer() {}
}

/** Android Auto : tout vient de Moteur ; les pastilles de l'écran central (vitesse, alertes) aussi. */
class MoteurSource(private val nuitVoiture: () -> Boolean, private val combine: Boolean) : SourceCarte(), Moteur.Ecouteur {
    override val trace get() = Moteur.guidage?.trace
    override val sGps get() = Moteur.guidage?.takeIf { it.colle }?.let { Moteur.etat?.s } ?: -1.0
    override val vGps get() = Moteur.etat?.vitesse ?: Moteur.derniere?.vitesse ?: 0.0
    private var approche: Any? = null            // manœuvre dont l'approche a commencé
    override val zoomManoeuvre: Double get() {
        val e = Moteur.etat; val x = e?.consigne
        val z = if (e == null || x == null || e.arrive || e.perdu != null) 0.0 else Phrases.zoom(x, e.distance, e.vitesse, approche === x)
        approche = if (z > 0) x else null; return z
    }
    override val fleche: FlecheRoute? get() {
        val g = Moteur.guidage ?: return null; val e = Moteur.etat ?: return null
        if (e.arrive || e.perdu != null || g.aLaBorne != null || e.distance > 1500) return null
        return g.trace.fleche(e.consigne)?.let { (a, b) -> FlecheRoute(a, b, e.consigne?.det == true) }
    }
    // détours : dessin selon ce qui est à montrer (Guidage.vueDetour), relu à chaque position
    private var cleDet = ""
    override var detours: List<Detour> = emptyList(); private set
    override var contournes: List<Contourne> = emptyList(); private set
    private fun lireDetours(): Boolean {
        val g = Moteur.guidage; val l = g?.trace?.arrets?.filter { it.enDetour }.orEmpty().map { Triple(it, g!!.vueDetour(it, vue == 2), if (g.engage(it)) 2 else 1) }
        val k = "${System.identityHashCode(g?.trace)}|" + l.joinToString { "${it.first.ea}${it.second}${it.third}" }
        if (k == cleDet) return false
        cleDet = k
        detours = l.flatMap { (a, v, t) -> if (v.isEmpty()) emptyList() else listOf(Detour(a.ea, a.ci, t), Detour(a.ci, a.eb, if (v == "aller") 4 else t)) }
        contournes = l.filter { it.second.isNotEmpty() }.mapNotNull { (a, v, t) -> a.contourne?.let { Contourne(it.coords, v != "tout" || t == 2) } }
        return true
    }
    override val arrive get() = Moteur.etat?.arrive ?: false
    override val debut get() = Moteur.guidage?.let { g -> g.trace.arrets.getOrNull(g.atteints - 1)?.ci } ?: 0
    override fun evenement(type: String, arret: Arret?) { if (type == "stop") { lireDetours(); carte?.detoursChange() } }
    override val finEtape get() = Moteur.guidage?.arretsRestants?.firstOrNull()?.d
    override val vue get() = if (combine) 0 else Moteur.vue
    override val orient get() = Moteur.orient
    override val nuit get() = combine || nuitVoiture()
    override val fond get() = Moteur.fondCarte
    override val position get() = Moteur.derniere
    override val variantes get() = Moteur.variantes.map { VarianteCarte(it.chemin.coords, Phrases.rond(it.chemin.temps / 60000)) }
    override val choisie get() = Moteur.choisie
    override val arretsApercu get() = Moteur.arretsApercu
    override val bornes get() = Moteur.bornesAffichees.map { LL(it.lon, it.lat) to it.etat }
    override val semis get() = Moteur.bornesFond.map { LL(it.lon, it.lat) to it.etat }
    override fun trafic(): List<PointTrafic> {
        val route = Moteur.guidage != null || Moteur.variantes.isNotEmpty()
        val l = if (route && Moteur.trafic.isNotEmpty()) Moteur.traficSurTrajet() else emptyList()
        return l.map { x -> val e = x.ev
            PointTrafic(if (e.ligne && e.pts.size > 1) milieu(e.pts) else e.pts.first(), CarteNative.iconeTrafic(e.k, e.json.optJSONObject("properties")?.optString("ty").orEmpty()),
                (RANG[e.k] ?: 0) + if (e.lv) 10 else 0) }
    }
    override fun vigil(): List<LL> {
        val g = Moteur.guidage
        if (g != null) return Moteur.vigilSurTrajet().map { g.trace.pointA(it.d).ll }
        val v = Moteur.variantes.getOrNull(Moteur.choisie) ?: return emptyList()
        val c = v.chemin.coords; val cum = DoubleArray(c.size); for (i in 1 until c.size) cum[i] = cum[i - 1] + Geo.dist(c[i - 1], c[i])
        return Vigilance.leLong(c, cum, Moteur.zonesVigil).map { aLaDistance(c, cum, it.d) }
    }

    override fun ouvrir() { Moteur.abonner(this); pastilles() }
    override fun fermer() { Moteur.desabonner(this) }
    override fun carteChange() { val d = lireDetours(); carte?.carteChange(); if (d) carte?.detoursChange(); etatChange() }
    override fun bornesChange() { carte?.bornesChange() }
    override fun traficChange() { carte?.traficChange() }
    override fun vigilChange() { carte?.vigilChange() }
    override fun styleChange() { carte?.styleChange() }
    override fun position(f: Position) { if (lireDetours()) carte?.detoursChange(); carte?.position(); if (!combine && Moteur.guidage != null && Moteur.alerteVigilCourante != null) alerteVigil(Moteur.alerteVigilCourante) }
    override fun etatChange() {
        val e = Moteur.etat
        if (Moteur.guidage != null && e != null) { val l = Moteur.libre       // hors du tracé : la limitation et le nom de la route réellement suivie
            carte?.pastilleVitesse(Phrases.rond(e.vitesse * 3.6), l?.limite ?: e.limite); carte?.pastilleRue(if (vue == 0) l?.rue.orEmpty() else "") }
        else Moteur.libre.let { l -> carte?.pastilleVitesse(if (l == null) -1 else Phrases.rond(l.v * 3.6), l?.limite ?: 0); carte?.pastilleRue(l?.rue.orEmpty()) }
    }
    override fun alerteTrafic(x: SurTrajet?, texte: String?) {
        carte?.pastilleTrafic(x?.ev?.let { e -> CarteNative.iconeTrafic(e.k, e.json.optJSONObject("properties")?.optString("ty").orEmpty()) }, texte)
    }
    override fun alerteVigil(texte: String?) {
        val on = !texte.isNullOrEmpty(); val dans = on && texte!!.contains("encore")
        val g = Moteur.guidage; val s = g?.s ?: 0.0
        val z = if (on && g != null) Moteur.vigilSurTrajet().firstOrNull { it.d + it.len > s - 50 && it.d - s < 3100 } else null
        val t = if (!on) null else Regex("(encore|dans) (.+)$").find(texte!!)?.let { if (it.groupValues[1] == "encore") "encore " + it.groupValues[2] else "vigilance dans " + it.groupValues[2] } ?: "Zone de vigilance"
        carte?.pastilleVigil(t, dans, if (dans && z != null) ((z.d + z.len - s) / z.len).coerceIn(0.0, 1.0).toFloat() else 1f)
    }
    private fun pastilles() { etatChange(); Moteur.alerteCourante.let { (x, t) -> alerteTrafic(x, t) }; alerteVigil(Moteur.alerteVigilCourante) }

    companion object {
        private val RANG = mapOf("accident" to 6, "fermeture" to 5, "bouchon" to 4, "obstacle" to 3, "meteo" to 2, "travaux" to 1, "restriction" to 0)
        /** Point au milieu d'une ligne (en longueur). */
        fun milieu(c: List<LL>): LL {
            val d = DoubleArray(c.size); for (k in 1 until c.size) d[k] = d[k - 1] + kotlin.math.hypot(c[k].lon - c[k - 1].lon, c[k].lat - c[k - 1].lat)
            val h = d.last() / 2; var k = 1; while (k < c.size - 1 && d[k] < h) k++
            val t = if (d[k] > d[k - 1]) (h - d[k - 1]) / (d[k] - d[k - 1]) else 0.0
            return LL(c[k - 1].lon + t * (c[k].lon - c[k - 1].lon), c[k - 1].lat + t * (c[k].lat - c[k - 1].lat))
        }
        fun aLaDistance(c: List<LL>, cum: DoubleArray, d: Double): LL {
            var i = 0; while (i < c.size - 2 && cum[i + 1] < d) i++
            val L = cum[i + 1] - cum[i]; val t = if (L > 0) ((d - cum[i]) / L).coerceIn(0.0, 1.0) else 0.0
            return LL(c[i].lon + t * (c[i + 1].lon - c[i].lon), c[i].lat + t * (c[i + 1].lat - c[i].lat))
        }
    }
}
