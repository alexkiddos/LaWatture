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
    /** Distance de la prochaine manœuvre (m) ; arrivée atteinte. */
    abstract val distanceManoeuvre: Double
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
    abstract fun vigil(): List<Pair<LL, Int?>>
    /** Place de la voiture en suivi 3D, en fraction de la hauteur libre (null : réglage de la voiture). */
    open val hautSuivi: Double? = null
    open fun ouvrir() {}
    open fun fermer() {}
}

/** Android Auto : tout vient de Moteur ; les pastilles de l'écran central (vitesse, alertes) aussi. */
class MoteurSource(private val nuitVoiture: () -> Boolean, private val combine: Boolean) : SourceCarte(), Moteur.Ecouteur {
    override val trace get() = Moteur.guidage?.trace
    override val sGps get() = Moteur.guidage?.takeIf { it.surTrace }?.let { Moteur.etat?.s } ?: -1.0
    override val vGps get() = Moteur.etat?.vitesse ?: Moteur.derniere?.vitesse ?: 0.0
    override val distanceManoeuvre get() = Moteur.etat?.distance ?: 1e9
    override val arrive get() = Moteur.etat?.arrive ?: false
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
    override fun vigil(): List<Pair<LL, Int?>> {
        val g = Moteur.guidage
        if (g != null) return Moteur.vigilSurTrajet().map { g.trace.pointA(it.d).ll to it.v }
        val v = Moteur.variantes.getOrNull(Moteur.choisie) ?: return emptyList()
        val c = v.chemin.coords; val cum = DoubleArray(c.size); for (i in 1 until c.size) cum[i] = cum[i - 1] + Geo.dist(c[i - 1], c[i])
        return Vigilance.leLong(c, cum, Moteur.zonesVigil).map { aLaDistance(c, cum, it.d) to it.v }
    }

    override fun ouvrir() { Moteur.abonner(this); pastilles() }
    override fun fermer() { Moteur.desabonner(this) }
    override fun carteChange() { carte?.carteChange(); etatChange() }
    override fun bornesChange() { carte?.bornesChange() }
    override fun traficChange() { carte?.traficChange() }
    override fun vigilChange() { carte?.vigilChange() }
    override fun styleChange() { carte?.styleChange() }
    override fun position(f: Position) { carte?.position(); if (!combine && Moteur.guidage != null && Moteur.alerteVigilCourante != null) alerteVigil(Moteur.alerteVigilCourante) }
    override fun etatChange() {
        val e = Moteur.etat
        carte?.pastilleVitesse(if (Moteur.guidage != null && e != null) Phrases.rond(e.vitesse * 3.6) else -1, e?.limite ?: 0)
    }
    override fun alerteTrafic(x: SurTrajet?, texte: String?) {
        carte?.pastilleTrafic(x?.ev?.let { e -> CarteNative.iconeTrafic(e.k, e.json.optJSONObject("properties")?.optString("ty").orEmpty()) }, texte)
    }
    override fun alerteVigil(texte: String?) {
        val on = !texte.isNullOrEmpty(); val dans = on && texte!!.contains("encore")
        val g = Moteur.guidage; val s = g?.s ?: 0.0
        val z = if (on && g != null) Moteur.vigilSurTrajet().firstOrNull { it.d + it.len > s - 50 && it.d - s < 3100 } else null
        val t = if (!on) null else Regex("(encore|dans) (.+)$").find(texte!!)?.let { if (it.groupValues[1] == "encore") "encore " + it.groupValues[2] else "vigilance dans " + it.groupValues[2] } ?: "Zone de vigilance"
        carte?.pastilleVigil(t, dans, z?.v ?: 0, if (dans && z != null) ((z.d + z.len - s) / z.len).coerceIn(0.0, 1.0).toFloat() else 1f)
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
