package fr.lawatture.auto

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import fr.lawatture.auto.coeur.*
import org.json.JSONObject
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Le cœur de l'application en voiture : un seul exemplaire, quel que soit le nombre d'écrans. L'écran central et le
 * combiné sont deux « sessions » indépendantes pour Android Auto, et le combiné peut se retrouver seul (le conducteur
 * a ouvert une autre appli au centre) : aucun écran ne possède donc le guidage.
 *
 * Tout se passe sur le fil principal, sauf les requêtes ([fond]).
 */
@SuppressLint("StaticFieldLeak")                    // contexte de l'application, pas d'une activité
object Moteur {
    interface Ecouteur {
        /** Nouvel état à afficher (position, consigne, message). */
        fun etatChange() {}
        fun position(f: Position) {}
        /** Autre tracé suivi, variantes ou bornes : la carte doit tout redessiner. */
        fun carteChange() {}
        fun evenement(type: String, arret: Arret?) {}
        /** Fond de carte ou mode jour / nuit. */
        fun styleChange() {}
        /** Bornes semées sur la carte. */
        fun bornesChange() {}
        /** Info trafic : événements, réglages d'affichage ou tracé suivi. */
        fun traficChange() {}
        /** Pastille du guidage : prochain événement sur le tracé (null : aucun). */
        fun alerteTrafic(x: SurTrajet?, texte: String?) {}
        /** Zones de vigilance : chargées, ou réglage changé. */
        fun vigilChange() {}
        /** Pastille de la zone de vigilance en cours ou à venir (null : aucune). */
        fun alerteVigil(texte: String?) {}
    }

    private lateinit var ctx: Context
    private lateinit var prefs: SharedPreferences
    private val main = Handler(Looper.getMainLooper())
    private val executeur = Executors.newFixedThreadPool(3)
    private val ecouteurs = LinkedHashSet<Ecouteur>()
    val api = Api()
    lateinit var reglages: Reglages; private set
    lateinit var voix: Voix; private set

    var guidage: Guidage? = null; private set
    var etat: Etat? = null; private set
    var derniere: Position? = null; private set
    var variantes: List<Variante> = emptyList(); private set
    var choisie = 0; private set
    var arretsApercu: List<Arret> = emptyList(); private set
    var bornesAffichees: List<Borne> = emptyList(); private set
    var calcul = false; private set
    /**
     * Vue de la carte centrale en guidage, comme le bouton d'aperçu du site : 0 suivi, 1 jusqu'à la prochaine étape,
     * 2 tout le trajet restant. Sans étape intermédiaire, on passe directement du suivi au trajet complet.
     */
    var vue = 0; private set
    val apercu get() = vue != 0

    fun init(context: Context) {
        if (::ctx.isInitialized) return
        ctx = context.applicationContext
        prefs = ctx.getSharedPreferences("lawatture", Context.MODE_PRIVATE)
        reglages = Reglages(prefs.getString(CLE_WEB, null))
        voix = Voix(ctx); voix.mode = prefs.getString("voix", null) ?: reglages.voix
    }
    fun abonner(e: Ecouteur) { ecouteurs += e }
    fun desabonner(e: Ecouteur) { ecouteurs -= e }
    private fun prevenir(f: (Ecouteur) -> Unit) = ecouteurs.toList().forEach(f)
    private fun traceChange() { prevenir { it.carteChange(); it.traficChange() }; if (fondTrace !== traceFond()) actualiserFond(); alerte = null; alerteV = null; guidage?.let(::alerteTrafic); guidage?.let(::alerteVigil) }

    /** Travail hors du fil principal ; le résultat revient sur le fil principal. */
    fun <T> fond(travail: () -> T, suite: (Result<T>) -> Unit) { executeur.execute { val r = runCatching(travail); main.post { suite(r) } } }

    /* ------------------------------ Péages ------------------------------ */
    private val grillePeages by lazy { runCatching { Peages(JSONObject(ctx.assets.open("peages.json").use { it.reader().readText() })) }.getOrNull() }
    private val prixPeages = Collections.synchronizedMap(WeakHashMap<Chemin, PrixPeage>())
    /** Lecture de la grille et calcul : hors du fil principal. */
    private fun calculerPeage(c: Chemin) { runCatching { grillePeages?.let { prixPeages[c] = it.prix(c) } } }
    /** Prix des péages d'une variante, null tant qu'il n'est pas calculé. */
    fun peageDe(v: Variante): PrixPeage? = prixPeages[v.chemin]

    /* ------------------------------ Réglages ------------------------------ */
    private const val CLE_WEB = "web"
    /** Réglages de l'appli web recopiés depuis le téléphone : favoris, trajets enregistrés, véhicule, options. */
    fun synchroniser(json: String) {
        if (json == prefs.getString(CLE_WEB, null)) return
        val avant = reglages.batterie; val voixAvant = reglages.voix; val themeAvant = reglages.theme; val fondAvant = reglages.fond; val filtreAvant = reglages.filtre
        val traficAvant = reglages.trafic; val vigilAvant = reglages.vigil
        val modeAvant = reglages.electrique; val eviterAvant = reglages.options.eviter; val vmaxAvant = reglages.options.vmax
        val vehiculeAvant = reglages.vehiculeId; val tempAvant = reglages.temperature; val orientAvant = reglages.orient
        prefs.edit().putString(CLE_WEB, json).apply(); reglages = Reglages(json)
        if (reglages.batterie != avant) prefs.edit().remove("batterie").apply()      // réglée sur le téléphone : elle l'emporte
        if (reglages.filtre != filtreAvant) prefs.edit().remove("filtre").apply()
        if (reglages.theme != themeAvant) prefs.edit().remove("theme").apply()
        if (reglages.fond != fondAvant) prefs.edit().remove("fond").apply()
        if (reglages.voix != voixAvant) { voix.mode = reglages.voix; prefs.edit().remove("voix").apply() }
        if (reglages.trafic != traficAvant) prefs.edit().remove("trafic").apply()
        if (reglages.orient != orientAvant) prefs.edit().remove("orient").apply()
        if (reglages.vigil != vigilAvant) prefs.edit().remove("vigil").apply()
        if (reglages.electrique != modeAvant) prefs.edit().remove("mode").apply()
        if (reglages.options.eviter != eviterAvant) profilSuivi = null
        if (reglages.options.eviter != eviterAvant) prefs.edit().remove("eviter").apply()
        if (reglages.options.vmax != vmaxAvant) prefs.edit().remove("vmax").apply()
        if (reglages.vehiculeId != vehiculeAvant) prefs.edit().remove("vehicule").apply()
        if (reglages.temperature != tempAvant) prefs.edit().remove("temp").apply()
        planCle = emptyList()
        prevenir { it.styleChange(); it.etatChange() }; actualiserFond(); actualiserTrafic(true); actualiserVigil(true)
    }
    /** Affichage de la carte : réglé dans la voiture, sinon comme sur le téléphone. Changé sur le téléphone, c'est lui qui l'emporte. */
    var theme: String get() = prefs.getString("theme", null) ?: reglages.theme
        set(v) { prefs.edit().putString("theme", v).apply(); prevenir { it.styleChange() } }
    /** Suivi en guidage : « 3d » (cap en haut, vue inclinée) ou « 2d » (nord en haut, à plat), comme la boussole du site. */
    var orient: String get() = prefs.getString("orient", null) ?: reglages.orient
        set(v) { prefs.edit().putString("orient", v).apply(); prevenir { it.styleChange() } }
    var fondCarte: String get() = prefs.getString("fond", null) ?: reglages.fond
        set(v) { prefs.edit().putString("fond", v).apply(); prevenir { it.styleChange() } }
    var bornesSurCarte: Boolean get() = prefs.getBoolean("bornes", true)
        set(v) { prefs.edit().putBoolean("bornes", v).apply(); actualiserFond() }
    /** Info trafic sur la carte, la pastille et les annonces : réglée dans la voiture, sinon comme sur le téléphone. */
    var traficAffiche: Boolean get() = if (prefs.contains("trafic")) prefs.getBoolean("trafic", true) else reglages.trafic
        set(v) { prefs.edit().putBoolean("trafic", v).apply(); actualiserTrafic(true) }
    /** Travaux et restrictions durables : masqués par défaut, sauf sur le trajet. */
    /** Zones de vigilance : masquées par défaut ; réglées dans la voiture, sinon comme sur le téléphone. */
    var vigilAffichee: Boolean get() = if (prefs.contains("vigil")) prefs.getBoolean("vigil", false) else reglages.vigil
        set(v) { prefs.edit().putBoolean("vigil", v).apply(); actualiserVigil(true) }
    /*
     * Options du trajet, mode et véhicule : même logique que l'affichage. Réglés dans la voiture, ils y restent ;
     * sinon (ou changés depuis sur le téléphone) ce sont ceux du téléphone. Appliqués au prochain calcul d'itinéraire :
     * l'aperçu en cours est recalculé, un guidage en cours garde son tracé.
     */
    var electrique: Boolean get() = prefs.getString("mode", null)?.let { it == "ev" } ?: reglages.electrique
        set(v) { prefs.edit().putString("mode", if (v) "ev" else "nav").apply(); optionsChange(); actualiserFond() }
    val options: OptionsTrajet get() = OptionsTrajet(
        prefs.getString("eviter", null)?.let { s -> s.split(',').filter { it.isNotEmpty() }.toSet() } ?: reglages.options.eviter,
        if (prefs.contains("vmax")) prefs.getInt("vmax", 0) else reglages.options.vmax)
    /** Profil de la variante suivie en guidage : les recalculs et les détours restent dessus. */
    private var profilSuivi: String? = null
    private val optionsSuivi get() = options.copy(profil = profilSuivi)
    fun eviter(k: String, oui: Boolean) { profilSuivi = null; val e = options.eviter.toMutableSet(); if (oui) e += k else e -= k
        prefs.edit().putString("eviter", e.sorted().joinToString(",")).apply(); optionsChange() }
    var vmax: Int get() = options.vmax
        set(v) { prefs.edit().putInt("vmax", v).apply(); optionsChange() }
    var vehiculeId: String get() = prefs.getString("vehicule", null)?.takeIf { id -> reglages.vehicules.any { it.first == id } } ?: reglages.vehiculeId
        set(v) { prefs.edit().putString("vehicule", v).apply(); optionsChange() }
    val vehicule: Vehicule get() = reglages.vehiculeDe(vehiculeId)
    var temperature: Double get() = if (prefs.contains("temp")) prefs.getFloat("temp", 15f).toDouble() else reglages.temperature
        set(v) { prefs.edit().putFloat("temp", v.toFloat()).apply(); optionsChange() }
    val modeleEnergie get() = Energie(vehicule, temperature, options.vmax)
    fun regleVoix(m: String) { voix.mode = m; prefs.edit().putString("voix", m).apply(); prevenir { it.etatChange() } }
    private val REGLES_VOITURE = listOf("mode", "eviter", "vmax", "vehicule", "temp", "voix", "theme", "fond", "bornes", "filtre", "trafic", "vigil", "orient")
    /** Vrai si au moins un réglage a été changé dans la voiture. */
    val reglesDansLaVoiture get() = REGLES_VOITURE.any(prefs::contains)
    /** Oublie tout ce qui a été réglé dans la voiture : les réglages du téléphone s'appliquent de nouveau. */
    fun reglagesDuTelephone() {
        prefs.edit().apply { REGLES_VOITURE.forEach(::remove) }.apply(); voix.mode = reglages.voix
        optionsChange(); actualiserFond(); actualiserTrafic(true); actualiserVigil(true); prevenir { it.styleChange() }
    }
    private fun optionsChange() {
        planCle = emptyList(); guidage?.let { suivre(it, soc) }
        if (guidage == null && (variantes.isNotEmpty() || calcul || erreurApercu != null)) reessayer()
        prevenir { it.etatChange(); it.carteChange() }
    }
    /** Filtre de bornes : "" = celui du téléphone, "*" = aucun, sinon le nom d'une sélection « Mes réseaux ». */
    var choixFiltre: String get() = prefs.getString("filtre", null).orEmpty()
        set(v) { prefs.edit().putString("filtre", v).apply(); actualiserFond() }
    val filtre: FiltreBornes get() { val f = reglages.filtre; val c = choixFiltre
        return if (c == "*") FiltreBornes() else reglages.selections.find { it.nom == c }?.let { f.copy(reseaux = it.reseaux, exclure = it.exclure) } ?: f }
    fun voixSuivante(): String { voix.mode = when (voix.mode) { "tout" -> "alertes"; "alertes" -> "muet"; else -> "tout" }
        prefs.edit().putString("voix", voix.mode).apply(); prevenir { it.etatChange() }; return voix.mode }

    /* ------------------------------ Batterie ------------------------------ */
    // dernier niveau connu et énergie dépensée depuis (cumul sur le tracé en cours)
    private var energie: Energie? = null
    private var cumul = DoubleArray(0)
    private var socRef = -1.0
    private var sRef = 0.0
    /** Niveau saisi pendant la recharge : il remplace le niveau visé au moment de repartir. */
    private var regleeALaBorne = false
    /** Vrai quand la voiture donne elle-même son niveau. */
    var socVoiture = false; private set
    val soc: Double get() {
        val base = if (socRef >= 0) socRef else prefs.getFloat("batterie", -1f).let { if (it >= 0) it.toDouble() else reglages.batterie }
        val g = guidage ?: return base; val e = energie ?: return base
        return max(0.0, base - e.pctEntre(g.trace, cumul, sRef, g.s))
    }
    fun fixerBatterie(v: Double, voiture: Boolean = false) {
        if (socVoiture && !voiture) return
        if (!voiture && guidage?.aLaBorne != null) regleeALaBorne = true
        socVoiture = voiture; socRef = v.coerceIn(0.0, 100.0); sRef = guidage?.s ?: 0.0
        if (!voiture) prefs.edit().putFloat("batterie", socRef.toFloat()).apply()
        prevenir { it.etatChange() }
    }
    private var planCle: List<Any?> = emptyList()
    private var planGarde: Plan? = null
    /** Prévisions du guidage en cours, sinon de la variante choisie. Gardées tant que rien n'a changé. */
    val plan: Plan? get() {
        val g = guidage; val v = variantes.getOrNull(choisie)
        val cle = if (g != null) listOf(g, g.trace, g.trace.arrets, g.s, socRef, sRef, g.atteints, bornes) else listOf(v, arretsApercu, soc, reglages, bornes)
        if (cle == planCle) return planGarde
        planGarde = if (g != null) energie?.let { Plan(g.trace, cumul, it, g.s, soc, g.arretsRestants, ::kw) } else v?.let { planDe(it) }
        planCle = cle; return planGarde
    }
    fun planDe(v: Variante): Plan { val r = traceDe(v); val e = modeleEnergie; return Plan(r, e.cumul(r), e, 0.0, soc, r.arrets, ::kw) }
    private fun kw(a: Arret) = if (a.kw > 0) a.kw else borneProche(a)?.kw ?: 0.0
    fun socA(d: Double, hors: Double = 0.0): Double = plan?.socA(d, hors) ?: soc
    /** Temps de charge des recharges qui restent, en secondes : compté dans l'heure d'arrivée, comme sur le site. */
    fun chargeRestante(): Double = if (electrique) plan?.charge ?: 0.0 else 0.0

    /* ------------------------------ Position ------------------------------ */
    private var ecoute: LocationListener? = null
    private var demandes = 0
    fun autorise() = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    /** Chaque session qui s'ouvre demande la position, et la rend en se fermant. */
    fun ouvrirPosition() {
        if (demandes == 0 && guidage != null && veille.perime(SystemClock.elapsedRealtime())) arreter()     // trajet d'il y a longtemps : pas repris
        demandes++; suspendu = false; ecouter(); veiller()
    }
    fun fermerPosition() { demandes = max(0, demandes - 1); libererPosition(); veiller() }

    // Guidage laissé sans « Fin » : terminé peu après l'arrivée, suspendu peu après le débranchement (voir Veille). Vérifié
    // à chaque position et par une minuterie, le GPS pouvant se taire (parking couvert).
    private val veille = Veille()
    private var suspendu = false
    private val veilleur = Runnable { veiller() }
    private fun veiller() {
        main.removeCallbacks(veilleur)
        val g = guidage ?: return veille.oublier()
        val t = SystemClock.elapsedRealtime()
        when (veille.suite(t, g.arrive, demandes > 0)) {
            Veille.Suite.TERMINER -> return arreter()
            Veille.Suite.SUSPENDRE -> if (!suspendu) { suspendu = true; simulation?.arreter(); simulation = null; voix.taire(); libererPosition() }
            Veille.Suite.CONTINUER -> {}
        }
        veille.attente(t)?.let { main.postDelayed(veilleur, it) }
    }
    @SuppressLint("MissingPermission")
    fun ecouter() {
        if (ecoute != null || demandes == 0 && (guidage == null || suspendu) || !autorise()) return
        ServiceGuidage.demarrer(ctx)
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return
        val source = source(lm)
        val l = object : LocationListener {
            override fun onLocationChanged(l: Location) { if (simulation == null) recevoir(Position(l.longitude, l.latitude, if (l.hasAccuracy()) l.accuracy.toDouble() else 10.0,
                if (l.hasSpeed()) l.speed.toDouble() else null, if (l.hasBearing()) l.bearing.toDouble() else null, l.time)) }
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
            @Deprecated("Appelé seulement avant Android 10") override fun onStatusChanged(p: String?, s: Int, e: android.os.Bundle?) {}
        }
        ecoute = l
        runCatching { demander(lm, source, l); lm.getLastKnownLocation(source)?.let(l::onLocationChanged) }.onFailure { ecoute = null; cadence = 0L }
    }
    /** Une position par seconde en guidage ou en roulant (la carte suit la voiture) ; toutes les 5 s à l'arrêt, où elle ne sert qu'à la situer. */
    private var roule = false; private var rouleA = 0L
    private var cadence = 0L
    @SuppressLint("MissingPermission")
    private fun demander(lm: LocationManager, source: String, l: LocationListener) {
        val ms = if (guidage != null || roule) 1000L else 5000L
        // haute précision demandée explicitement : le fournisseur fusionné se contente sinon d'une position approximative
        if (Build.VERSION.SDK_INT >= 31) lm.requestLocationUpdates(source, LocationRequest.Builder(ms).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build(), ContextCompat.getMainExecutor(ctx), l)
        else lm.requestLocationUpdates(source, ms, 0f, l, Looper.getMainLooper())
        cadence = ms
    }
    /** Début ou fin du guidage : même écoute, autre cadence (une nouvelle demande du même écouteur remplace la précédente). */
    private fun ajusterCadence() {
        val l = ecoute ?: return ecouter()
        if (cadence == (if (guidage != null || roule) 1000L else 5000L)) return
        val lm = ctx.getSystemService(LocationManager::class.java) ?: return
        runCatching { demander(lm, source(lm), l) }
    }
    private fun source(lm: LocationManager) = if (Build.VERSION.SDK_INT >= 31 && lm.hasProvider(LocationManager.FUSED_PROVIDER)) LocationManager.FUSED_PROVIDER else LocationManager.GPS_PROVIDER
    private fun libererPosition() {
        if (demandes > 0 || guidage != null && !suspendu) return
        ecoute?.let { ctx.getSystemService(LocationManager::class.java)?.removeUpdates(it) }; ecoute = null; cadence = 0L
        ServiceGuidage.arreter(ctx)
    }
    private var recue = 0L
    val gpsFaible get() = guidage != null && SystemClock.elapsedRealtime() - recue > 6000 || (derniere?.precision ?: 0.0) > 40
    private fun recevoir(brute: Position) {
        // appareil qui ne donne ni vitesse ni cap : déduits du déplacement (en guidage, Guidage s'en charge)
        val av = derniere; val f = if (guidage != null || av == null || brute.vitesse != null || brute.t <= av.t || brute.t - av.t > 15_000) brute else {
            val m = Geo.dist(av.ll, brute.ll); val v = m / ((brute.t - av.t) / 1000.0)
            if (v > 90) brute else brute.copy(vitesse = v, cap = brute.cap ?: if (m > 5) Geo.cap(av.ll, brute.ll) else av.cap) }
        derniere = f; recue = SystemClock.elapsedRealtime()
        val g = guidage
        if (g != null) { etat = g.position(f); if (g.perdu == "off" && !g.arrive) conduire(f, true) else libre = null } else conduire(f)
        prevenir { it.position(f) }
        if (fondPerime(f)) actualiserFond()
        if (g != null && electrique && SystemClock.elapsedRealtime() - occupeeLe > 120_000) {
            occupeeLe = SystemClock.elapsedRealtime(); fond({ chargerBornes() }) { if (it.isSuccess) verifierOccupee() } }
        actualiserTrafic(); actualiserVigil()
        if (g != null) { alerteTrafic(g); alerteVigil(g); prevenir { it.etatChange() }; veiller() }
    }

    /* ------------------------ Conduite sans trajet ------------------------ */
    /** Vitesse (m/s), limitation et nom de la route sous la voiture ; null à l'arrêt et en guidage sur le tracé. */
    class Libre(val v: Double, val limite: Int, val rue: String)
    var libre: Libre? = null; private set
    private var route: Trace? = null; private var routeLe = 0L; private var routeEnCours = false
    /** Limitation et nom : un court trajet demandé au serveur droit devant, lu à la position, redemandé quand on en sort (lbLimite dans app.js). */
    private fun conduire(f: Position, hors: Boolean = false) {
        val t = SystemClock.elapsedRealtime(); val v = f.vitesse ?: 0.0
        if (v > 3) { rouleA = t; if (!roule) { roule = true; ajusterCadence() } } else if (roule && t - rouleA > 90_000) { roule = false; ajusterCadence() }
        if (!roule && !hors) { if (libre != null) { libre = null; prevenir { it.etatChange() } }; return }
        val r = route; val m = r?.projeter(f.ll)?.takeIf { it.ecart < 25 }
        libre = Libre(v, if (m != null) r.limiteA(m.s) else 0, if (m != null) r.consignes.lastOrNull { it.d <= m.s + 1 && it.sign != 4 }?.let(Phrases::route).orEmpty() else "")
        prevenir { it.etatChange() }
        val cap = f.cap ?: return
        if (demandes == 0 || variantes.isNotEmpty() || routeEnCours || t - routeLe < 8000 || m != null && r!!.total - m.s > v * 6) return
        routeEnCours = true; routeLe = t; val d = max(600.0, v * 60); val k = cap * Geo.RAD
        val la = Demande(f.lon + d * kotlin.math.sin(k) / (111320 * kotlin.math.cos(f.lat * Geo.RAD)), f.lat + d * kotlin.math.cos(k) / 110540)
        fond({ Trace(api.depuis(listOf(Demande(f.lon, f.lat), la), cap, OptionsTrajet()), listOf(Arret("", la.lon, la.lat, final = true))) }) { x -> routeEnCours = false; x.onSuccess { route = it } }
    }

    /* ------------------------------- Trajet ------------------------------- */
    private var apercuN = 0
    private var passagesApercu: List<Demande> = emptyList()
    private var figeApercu: Chemin? = null
    var erreurApercu: String? = null; private set
    /**
     * Calcule les variantes depuis la position actuelle ; la fin est signalée par carteChange(). Avec un tracé figé
     * (trajet enregistré, voir Fige) : une seule variante, ce tracé, rejoint depuis la position si on en est loin.
     */
    fun preparer(arrets: List<Arret> = arretsApercu, passages: List<Demande> = passagesApercu, fige: Chemin? = null) {
        val n = ++apercuN; erreurApercu = null; calcul = true; variantes = emptyList(); choisie = 0; bornesAffichees = emptyList()
        arretsApercu = arrets.mapIndexed { i, a -> a.copy(final = i == arrets.size - 1, ci = -1) }; passagesApercu = passages; figeApercu = fige
        val ici = derniere
        if (fige != null) {
            if (ici == null || Geo.dist(fige.coords.first(), ici.ll) < Fige.PROCHE) { calcul = false; variantes = listOf(Variante("enregistre", fige, fige.profil)); traceChange()
                fond({ calculerPeage(fige) }) { if (n == apercuN) prevenir { it.traficChange() } }; return }
            val k = Fige.raccord(fige, ici.ll); val o = options.copy(profil = fige.profil)
            prevenir { it.carteChange() }
            fond({ Fige.joindre(fige, k, api.depuis(listOf(Demande(ici.lon, ici.lat), Demande(fige.coords[k].lon, fige.coords[k].lat)), null, o), ici.ll).also(::calculerPeage) }) { r ->
                if (n != apercuN) return@fond
                calcul = false; variantes = r.getOrNull()?.let { listOf(Variante("enregistre", it, fige.profil)) }.orEmpty(); erreurApercu = r.exceptionOrNull()?.let { it.message ?: "Calcul impossible" }
                traceChange()
            }
            return
        }
        if (ici == null) { calcul = false; erreurApercu = "Position inconnue : attendez le signal GPS."; prevenir { it.carteChange() }; return }
        val pts = listOf(Demande(ici.lon, ici.lat)) + Arrets.demandes(arrets, passages); val o = options
        prevenir { it.carteChange() }
        fond({ grillePeages }) {}                              // grille lue pendant le calcul d'itinéraire
        fond({ api.variantes(pts, o).onEach { calculerPeage(it.chemin) } }) { r ->
            if (n != apercuN) return@fond
            calcul = false; variantes = r.getOrNull().orEmpty(); erreurApercu = r.exceptionOrNull()?.let { it.message ?: "Calcul impossible" }
            traceChange()
        }
    }
    /** Nouvel essai après un échec, avec le même tracé figé s'il y en avait un. */
    fun reessayer() = preparer(arretsApercu, passagesApercu, figeApercu)
    fun choisir(k: Int) { if (k in variantes.indices && k != choisie) { choisie = k; traceChange() } }
    fun oublierApercu() { apercuN++; calcul = false; variantes = emptyList(); arretsApercu = emptyList(); passagesApercu = emptyList(); figeApercu = null; erreurApercu = null; bornesAffichees = emptyList(); traceChange() }
    fun montrerBornes(b: List<Borne>) { bornesAffichees = b; prevenir { it.carteChange() } }
    /** Tracé d'une variante, arrêts recalés dessus : chacun au point le plus proche, dans l'ordre (utile avec des points de passage). */
    fun traceDe(v: Variante) = v.chemin.let { c -> Trace(Chemin(c.coords, c.distance, c.temps, c.consignes, emptyList(), c.details, c.alt), arretsApercu) }

    fun demarrer() {
        val v = variantes.getOrNull(choisie) ?: return
        val s = soc; profilSuivi = v.profil
        val g = Guidage(traceDe(v), { t, a -> voix.dire(t, a) }, ::evenement)
        variantes = emptyList(); bornesAffichees = emptyList(); vue = 0
        guidage = g; suivre(g, s); etat = g.demarrer(); veille.oublier(); suspendu = false
        ajusterCadence(); Trajet.debut()
        traceChange(); prevenir { it.etatChange() }
        derniere?.let { if (simulation == null) etat = g.position(it) }
        reconnaitreDetours(g, null)
    }
    /**
     * Recharges du trajet calculé d'un bloc : les portions qui quittent la trace principale sont reconnues en le comparant au même
     * trajet sans elles ([base], demandé une fois au départ), pour les montrer en vert comme sur le téléphone. Sans réponse : rien ne change.
     */
    private fun reconnaitreDetours(g: Guidage, base: Trace?) {
        val r = g.trace; if (r.arrets.none { it.recharge && !it.final && !it.enDetour }) return
        val o = optionsSuivi; val p = listOf(r.c.first().let { Demande(it.lon, it.lat) }) + r.arrets.filter { !it.recharge || it.final }.map { Demande(it.lon, it.lat) }
        fond({ Detours.marquer(r, base ?: Trace(api.depuis(p, null, o), emptyList())) }) { x ->
            val n = x.getOrNull(); if (n == null || n === r || guidage !== g || g.trace !== r) return@fond
            echanger(g, n)
        }
    }
    /** Même trajet, détour ajouté, retiré ou reconnu : la position et la batterie prévue sont gardées. */
    private fun echanger(g: Guidage, n: Trace) { val s = soc; g.remplacer(n); suivre(g, s); etat = g.etat(); traceChange(); prevenir { it.etatChange() } }
    private fun suivre(g: Guidage, s: Double) { val e = modeleEnergie; energie = e; cumul = e.cumul(g.trace); socRef = s; sRef = g.s }
    private fun evenement(type: String, a: Arret?) {
        if (type == "stop") regleeALaBorne = false
        // sortie manquée : le guidage a déjà repris la trace principale (Guidage.suivreDetour) ; prévisions et carte suivent
        if (type == "manque") guidage?.let { g -> manquee = a; suivre(g, soc); etat = g.etat(); traceChange() }
        if (type == "depart" && a != null && !socVoiture && !regleeALaBorne) { socRef = max(soc, a.socVise.toDouble()); sRef = guidage?.s ?: 0.0 }
        prevenir { it.evenement(type, a) }
    }
    fun arreter() {
        if (guidage == null) return
        val s = soc; simulation?.arreter(); simulation = null
        guidage = null; etat = null; energie = null; socRef = s; sRef = 0.0; calcul = false; requete++; vue = 0
        if (!socVoiture) prefs.edit().putFloat("batterie", s.toFloat()).apply()
        voix.taire(); Trajet.fin(); ServiceGuidage.finGuidage(); suspendu = false; veiller(); libererPosition(); if (ecoute != null) ajusterCadence(); dits.clear(); alerte = null; alerteV = null; prevenir { it.alerteTrafic(null, null); it.alerteVigil(null) }
        traceChange(); prevenir { it.etatChange() }
    }
    fun basculerApercu() {
        val etapes = guidage?.arretsRestants?.size ?: 0
        vue = when (vue) { 0 -> if (etapes > 1) 1 else 2; 1 -> 2; else -> 0 }
        prevenir { it.carteChange(); it.etatChange() }
    }
    /** Dernière recharge ou étape dont la sortie a été manquée, tant que le conducteur n'a pas répondu. */
    var manquee: Arret? = null; private set
    /** « Y revenir » : nouveau trajet qui repasse par l'arrêt manqué ; ce qui quitte la trace principale est montré comme détour. */
    fun revenirManquee(fini: (String?) -> Unit) {
        val a = manquee ?: return; manquee = null; val base = guidage?.trace ?: return
        recalcul({ g, f -> complet(g, f, listOf(a.copy(ea = -1, eb = -1, contourne = null)) + g.arretsRestants).let { Detours.marquer(it, base, max(0.0, g.s - 100)) { x -> x.recharge || Arrets.meme(x, a) } } }, fini)
    }
    fun continuerSans() { manquee = null }
    /** Arrivée finale du trajet suivi (null hors guidage). */
    val arriveeFinale: Arret? get() = guidage?.trace?.arrets?.lastOrNull()

    private var requete = 0
    private fun recalcul(travail: (Guidage, Position) -> Trace, fini: (String?) -> Unit) {
        val g = guidage ?: return; val f = derniere ?: return fini("Position inconnue")
        val n = ++requete; calcul = true; prevenir { it.etatChange() }
        fond({ travail(g, f) }) { r ->
            if (n != requete || guidage !== g) return@fond
            calcul = false
            r.onSuccess { val s = soc; g.reprendre(it); suivre(g, s); derniere?.let { p -> etat = g.position(p) }; traceChange() }
            prevenir { it.etatChange() }; fini(r.exceptionOrNull()?.let { it.message ?: "Calcul impossible" })
        }
    }
    private fun capDe(f: Position, v: Double) = if (f.cap != null && v > 3) f.cap else null

    /** « Revenir » : court trajet de retour vers la trace principale, rejointe environ 1 km plus loin. Le reste ne change pas. */
    fun revenir(fini: (String?) -> Unit) = recalcul({ g, f ->
        val r = g.trace; val a = g.arretsRestants; val p = r.projeter(f.ll, max(0.0, g.s - 60))
        // rejointe avant la prochaine étape, et avant la sortie de son détour
        val pro = a.firstOrNull(); val borne = min((if (pro != null && pro.enDetour && pro.d0 > g.s + 100) pro.d0 else pro?.d ?: r.total) - 60, r.total - 60); val sj = min(max(p.s, g.s) + 1000, borne)
        if (sj <= g.s + 30) complet(g, f, a) else {
            val j = r.pointA(sj); val c = api.depuis(listOf(Demande(f.lon, f.lat), Demande(j.ll.lon, j.ll.lat)), capDe(f, g.v), optionsSuivi)
            val i = min(r.n - 2, r.segment(sj) + 1)
            val k = c.coords.size - i
            Trace(Recomposer.retour(c, r, sj), a.map { val d = it.enDetour && it.ea >= i; it.copy(ci = max(it.ci, i) + k, ea = if (d) it.ea + k else -1, eb = if (d) it.eb + k else -1, contourne = if (d) it.contourne else null) })
        }
    }, fini)
    private fun complet(g: Guidage, f: Position, a: List<Arret>, ajoute: Arret? = null): Trace {
        val c = api.depuis(listOf(Demande(f.lon, f.lat)) + a.map { Demande(it.lon, it.lat) }, capDe(f, g.v), optionsSuivi)
        val t = Trace(c, a.map { it.copy(ci = -1, ea = -1, eb = -1, contourne = null) })
        // les détours restent en vert : reconnus en comparant au même trajet sans eux (sans réponse : tout en bleu)
        val det = a.filter { it === ajoute || it.enDetour && !it.final && !g.engage(it) }; if (det.isEmpty()) return t
        return runCatching {
            val sans = a.filter { x -> det.none { it === x } }
            val base = Trace(api.depuis(listOf(Demande(f.lon, f.lat)) + sans.map { Demande(it.lon, it.lat) }, capDe(f, g.v), optionsSuivi), emptyList())
            Detours.marquer(t, base) { x -> det.any { Arrets.meme(it, x) } }
        }.getOrDefault(t)
    }
    /** Nouveau trajet complet, seulement sur demande. */
    fun recalculer(fini: (String?) -> Unit) = recalcul({ g, f -> complet(g, f, g.arretsRestants) }, fini)

    /* ------------------------------- Arrêts ------------------------------- */
    /**
     * Ajoute [n] au guidage en cours, en détour comme sur le téléphone : une requête (trace principale → arrêt → trace principale),
     * le reste ne change pas. À défaut (arrêts trop proches, borne au bord du tracé) : trajet recalculé depuis la position.
     * [sans] : arrêt remplacé.
     */
    private fun ajouter(n: Arret, sans: Arret?, fini: (String?) -> Unit) {
        val g = guidage ?: return; val f = derniere ?: return fini("Position inconnue"); val o = optionsSuivi; val q = ++requete; calcul = true; prevenir { it.etatChange() }
        val r = if (sans != null) Detours.sans(g.trace, sans) else g.trace; val entier = sans == null || r !== g.trace; val s0 = g.s
        fond({
            val m = r.projeter(LL(n.lon, n.lat), s0)
            fun essai(large: Boolean): Trace? {
                val (dA, dB) = Detours.bornes(r, s0, m.s, m.ecart, large); val a = r.pointA(dA); val b = r.pointA(dB)
                return if (dB > dA + 500) Detours.inserer(r, api.depuis(listOf(Demande(a.ll.lon, a.ll.lat), Demande(n.lon, n.lat), Demande(b.ll.lon, b.ll.lat)), a.cap, o), n.copy(ci = -1), dA, dB) else null
            }
            val d = if (entier && g.perdu == null && m.s > s0 + 400 && m.ecart < 15_000) essai(false).let { x ->
                if (!Detours.aElargir(r, x, m.ecart)) x else listOfNotNull(x, runCatching { essai(true) }.getOrNull()).minByOrNull { it.total } } else null
            d ?: complet(g, f, (g.arretsRestants.filter { it !== sans } + n).sortedBy { it.d }, n)
        }) { x ->
            if (q != requete || guidage !== g) return@fond
            calcul = false
            x.onSuccess { t -> val s = soc; if (t.arrets.any { Arrets.meme(it, n) && it.enDetour }) g.remplacer(t) else g.reprendre(t); suivre(g, s); derniere?.let { p -> etat = g.position(p) }; traceChange() }
            prevenir { it.etatChange() }; fini(x.exceptionOrNull()?.let { it.message ?: "Calcul impossible" })
        }
    }
    /** Ajoute une recharge : au guidage en cours (en détour, voir ajouter), sinon au trajet affiché avant le départ. */
    fun ajouterBorne(b: BorneTrajet, fini: (String?) -> Unit) {
        val n = Arret(b.borne.titre, b.borne.lon, b.borne.lat, recharge = true, kw = b.borne.kw, d = b.d)
        if (guidage != null) return ajouter(n, null, fini)
        val v = variantes.getOrNull(choisie) ?: return fini("Trajet indisponible")
        val (a, p) = Arrets.ajouter(arretsApercu, passagesApercu, n, traceDe(v)); preparer(a, p); fini(null)
    }
    /** Remplace la recharge [a] par la borne [b], même niveau visé : en route comme avant le départ. */
    fun remplacerBorne(a: Arret, b: BorneTrajet, fini: (String?) -> Unit) {
        val n = Arret(b.borne.titre, b.borne.lon, b.borne.lat, recharge = true, socVise = a.socVise, kw = b.borne.kw, d = b.d); val g = guidage
        if (Arrets.meme(n, a)) return fini("Cette borne est déjà la recharge prévue")
        if (g != null) {
            val x = g.arretsRestants.firstOrNull { Arrets.meme(it, a) } ?: return fini("Cette recharge est déjà passée")
            return if (g.engage(x)) fini("Détour déjà commencé : la recharge reste prévue") else ajouter(n, x, fini)
        }
        val v = variantes.getOrNull(choisie) ?: return fini("Trajet indisponible")
        val (l, p) = Arrets.ajouter(arretsApercu, passagesApercu, n, traceDe(v)); val (l2, p2) = Arrets.retirer(l, p, a); preparer(l2, p2); fini(null)
    }
    /**
     * Ajoute une étape (un lieu cherché), placée selon son point le plus proche sur le tracé : au guidage en cours (en
     * détour, comme une recharge), sinon au trajet affiché avant le départ.
     */
    fun ajouterEtape(l: Lieu, fini: (String?) -> Unit) {
        val g = guidage
        if (g != null) {
            val n = Arret(l.nom, l.lon, l.lat, d = g.trace.projeter(l.ll, g.s).s)
            return ajouter(n, null, fini)
        }
        val v = variantes.getOrNull(choisie) ?: return fini("Trajet indisponible")
        val r = traceDe(v); val n = Arret(l.nom, l.lon, l.lat, d = r.projeter(l.ll).s)
        val (a, p) = Arrets.ajouter(arretsApercu, passagesApercu, n, r); preparer(a, p); fini(null)
    }
    /** Retire une étape ou une recharge, jamais l'arrivée. */
    fun retirer(a: Arret, fini: (String?) -> Unit) {
        val g = guidage; val avant = g?.arretsRestants ?: arretsApercu
        val (l, p) = Arrets.retirer(avant, if (g == null) passagesApercu else emptyList(), a)
        if (l.size == avant.size) return fini("Cet arrêt est déjà passé")
        if (g == null) { preparer(l, p); fini(null) }
        else if (a.enDetour && !g.engage(a) && Detours.sans(g.trace, a) !== g.trace) { echanger(g, Detours.sans(g.trace, a)); fini(null) }      // détour retiré : aucune requête
        else recalcul({ q, f -> complet(q, f, Arrets.retirer(q.arretsRestants, emptyList(), a).first) }, fini)
    }
    /** Niveau de batterie visé à une recharge : prévisions refaites, tracé inchangé, aucune requête. */
    fun viser(a: Arret, v: Int) {
        val s = v.coerceIn(20, 100); val g = guidage
        if (g != null) g.trace.viser(a, s) else arretsApercu = arretsApercu.map { if (Arrets.meme(it, a)) it.copy(socVise = s) else it }
        prevenir { it.etatChange() }
    }

    /* ------------------------------- Bornes ------------------------------- */
    private var bornes: List<Borne> = emptyList()
    private var versionBornes = ""
    @Volatile private var reseaux = Reseaux(emptyList())
    private var dispoLe = 0L
    private val tuiles = HashSet<String>()
    private fun borneProche(a: Arret) = bornes.minByOrNull { (it.lon - a.lon) * (it.lon - a.lon) + (it.lat - a.lat) * (it.lat - a.lat) }
    /** Borne d'une recharge du trajet (à 150 m près), pour sa disponibilité ; null si les bornes ne sont pas encore chargées. */
    fun borneDe(a: Arret): Borne? = borneProche(a)?.takeIf { Geo.dist(it.ll, LL(a.lon, a.lat)) < 150 }

    /**
     * Rapides tous occupés à la prochaine recharge prévue (relevé toutes les 2 min en route) : une alerte par borne, tant
     * qu'elle ne redevient pas libre. [autre] : la borne rapide libre la plus proche d'elle sur le trajet, atteignable avec
     * 10 % de réserve, comme checkBusy() du site.
     */
    class Occupee(val arret: Arret, val autre: BorneTrajet?)
    var occupee: Occupee? = null; private set
    private var occupeeLe = 0L
    private val occupeesVues = HashSet<String>()
    private fun verifierOccupee() {
        val g = guidage ?: return; if (!electrique || g.aLaBorne != null || occupee != null) return
        val a = g.arretsRestants.firstOrNull { it.recharge && !it.final } ?: return
        val b = borneDe(a) ?: return; val d = b.dispo(3..4)
        if (d.etat != "busy" || d.ancien) { if (d.etat == "free") occupeesVues.remove(b.cle); return }
        if (a.d - g.s < 1500 || !occupeesVues.add(b.cle)) return
        val non = reglages.bornesEcartees; val pref = reglages.avisReseaux; val r = g.trace
        val autre = Bornes.surTrajet(bornes, r, g.s + 1000, min(r.total, a.d + 60_000), 3000.0) {
            it.rapide && it !== b && it.dispo(3..4).etat == "free" && it.cle !in non && avis(it, reseaux, pref) != Avis.EVITE }
            .filter { x -> socA(x.d, x.hors) >= 10 && g.arretsRestants.none { Geo.dist(LL(it.lon, it.lat), x.borne.ll) < 150 } }
            .minByOrNull { abs(it.d - a.d) }
        occupee = Occupee(a, autre)
        voix.dire(if (autre != null) "Bornes rapides occupées à ${a.nom}. ${autre.borne.titre} est libre." else "Bornes rapides occupées à ${a.nom}", true)
        prevenir { it.evenement("occupee", a) }
    }
    /** Réponse à l'alerte : [aller] remplace la recharge par l'autre borne (même niveau visé), sinon on la garde. */
    fun repondreOccupee(aller: Boolean, fini: (String?) -> Unit) {
        val o = occupee ?: return; occupee = null
        val x = o.autre; if (!aller || x == null) return fini(null)
        val n = Arret(x.borne.titre, x.borne.lon, x.borne.lat, recharge = true, socVise = o.arret.socVise, kw = x.borne.kw, d = x.d)
        ajouter(n, guidage?.arretsRestants?.firstOrNull { Arrets.meme(it, o.arret) }, fini)
    }
    @Synchronized private fun chargerBornes(): List<Borne> {
        if (bornes.isEmpty()) api.bornes().let { (v, l) -> versionBornes = v; bornes = l; reseaux = Reseaux(l); tuiles.clear() }
        if (System.currentTimeMillis() - dispoLe > 120_000) runCatching {
            if (!api.dispo(versionBornes, bornes)) api.bornes().let { (v, l) -> versionBornes = v; bornes = l; reseaux = Reseaux(l); tuiles.clear(); api.dispo(v, l) }     // stations republiées entre-temps
            dispoLe = System.currentTimeMillis()
        }
        return bornes
    }
    private fun nommer(l: List<Borne>) = l.map { it.tuile }.distinct().forEach { t -> if (tuiles.add(t)) runCatching { api.details(versionBornes, t, bornes) }.onFailure { tuiles.remove(t) } }
    fun bornesAutour(max: Int, fini: (Result<List<BorneTrajet>>) -> Unit) { val p = derniere?.ll ?: return fini(Result.failure(IllegalStateException("Position inconnue")))
        val f = filtre; val r = reglages
        fond({ Bornes.autour(chargerBornes(), p, max) { f.passe(it, reseaux) && it.cle !in r.bornesEcartees }.also { l -> nommer(l.map { it.first }) }.map { BorneTrajet(it.first, it.second, 0.0, avis(it.first, reseaux, r.avisReseaux) == Avis.PREFERE) } }, fini) }
    /** Bornes à venir (3 km du tracé au plus) selon les filtres, sans les réseaux « Éviter » ; les « Préférer » passent devant. */
    fun bornesSurTrajet(max: Int, fini: (Result<List<BorneTrajet>>) -> Unit) { val q0 = plan ?: return fini(Result.failure(IllegalStateException("Trajet indisponible"))); val r = q0.trace; val s = q0.s; val non = reglages.bornesEcartees
        val f = filtre; val pref = reglages.avisReseaux
        fond({ val toutes = chargerBornes()
            val l = Bornes.surTrajet(toutes, r, s + 450, r.total, 3000.0) { f.passe(it, reseaux) && it.etat != "busy" && it.cle !in non && avis(it, reseaux, pref) != Avis.EVITE }
                .map { BorneTrajet(it.borne, it.d, it.hors, avis(it.borne, reseaux, pref) == Avis.PREFERE) }
            Bornes.choisir(l, s, r.total, max).also { q -> nommer(q.map { it.borne }) } }, fini) }

    /** Bornes rapides montrées sur la carte centrale : le long du tracé choisi ou suivi, sinon autour de la voiture. */
    var bornesFond: List<Borne> = emptyList(); private set
    private var fondN = 0
    private var fondLe = 0L
    private var fondOu: LL? = null
    private var fondTrace: Any? = null
    private fun traceFond(): Any? = guidage?.trace ?: variantes.getOrNull(choisie)
    private fun fondPerime(f: Position) = electrique && bornesSurCarte && (SystemClock.elapsedRealtime() - fondLe > 180_000 || fondTrace !== traceFond() ||
        traceFond() == null && fondOu.let { it == null || Geo.dist(it, f.ll) > 5000 })
    fun actualiserFond() {
        val n = ++fondN; fondLe = SystemClock.elapsedRealtime(); fondTrace = traceFond(); fondOu = derniere?.ll
        val p = derniere?.ll
        if (!electrique || !bornesSurCarte || p == null) { bornesFond = emptyList(); return prevenir { it.bornesChange() } }
        val r = guidage?.trace ?: variantes.getOrNull(choisie)?.let(::traceDe); val s = guidage?.s ?: 0.0; val non = reglages.bornesEcartees; val f = filtre
        val garder = { b: Borne -> f.passe(b, reseaux) && b.cle !in non }
        fond({ val l = chargerBornes(); (if (r != null) Bornes.surTrajet(l, r, s, r.total, 3000.0, garder).map { it.borne } else Bornes.autour(l, p, 150, garder).map { it.first }) }) { x ->
            if (n != fondN) return@fond
            x.onSuccess { bornesFond = it; prevenir { e -> e.bornesChange() } }       // sans réseau : on garde les bornes déjà affichées
        }
    }

    /* ----------------------------- Info trafic ----------------------------- */
    // trafic.json (branche data, comme les bornes), relu toutes les 5 min au plus, au fil des positions.
    // Plus de 45 min sans fichier frais : plus rien d'affiché (voir Trafic.PERIME_MS).
    private var traficLu: List<EvTrafic> = emptyList()
    private var traficGenere = 0L
    private var traficLe = 0L
    private var traficN = 0
    val trafic: List<EvTrafic> get() = if (traficAffiche && System.currentTimeMillis() - traficGenere < Trafic.PERIME_MS) traficLu else emptyList()
    fun actualiserTrafic(force: Boolean = false) {
        if (!traficAffiche) { if (force) { traficLe = 0; alerte = null; prevenir { it.traficChange(); it.alerteTrafic(null, null) } }; return }
        val now = SystemClock.elapsedRealtime()
        if (force) prevenir { it.traficChange() }
        if (!force && traficLe != 0L && now - traficLe < 5 * 60_000) return
        if (force && traficLe != 0L && now - traficLe < 60_000) return
        traficLe = now; val n = ++traficN
        fond({ val j = api.trafic(); (Trafic.genere(j) ?: 0L) to Trafic.lire(j, System.currentTimeMillis()) }) { r ->
            if (n != traficN) return@fond
            r.onSuccess { (t, l) -> traficGenere = t; traficLu = l; surCle = null; prevenir { it.traficChange() }; guidage?.let(::alerteTrafic) }
        }
    }
    // événements sur le tracé suivi (ou la variante choisie), gardés tant que ni le tracé ni les données ne changent
    private var surCle: List<Any?>? = null
    private var surListe: List<SurTrajet> = emptyList()
    fun traficSurTrajet(): List<SurTrajet> {
        val g = guidage; val v = variantes.getOrNull(choisie); val l = trafic
        val cle = listOf(g?.trace ?: v, l)
        if (cle == surCle) return surListe
        surCle = cle; surListe = (g?.trace ?: v?.let(::traceDe))?.let { Trafic.leLong(it, l) }.orEmpty()
        return surListe
    }
    fun traficSur(v: Variante): List<SurTrajet> = Trafic.leLong(traceDe(v), trafic)
    private var alerte: String? = null
    private var alerteX: SurTrajet? = null
    /** Pastille en cours (pour un écran qui s'ouvre pendant le guidage). */
    val alerteCourante get() = alerteX to alerte
    private val dits = HashSet<String>()
    private fun alerteTrafic(g: Guidage) {
        val x = if (g.arrive) null else Trafic.prochain(traficSurTrajet(), g.s)
        val t = x?.let { Trafic.pastille(it, g.s) }
        alerteX = x
        if (t != alerte) { alerte = t; prevenir { it.alerteTrafic(x, t) } }
        // une fois par événement, sans couper une consigne en cours (réessayé au point suivant)
        val a = x?.let { Trafic.annonce(it, g.s) }
        if (x != null && a != null && x.ev.id !in dits && !voix.parle) { dits += x.ev.id; voix.dire(a, true) }
    }

    /* ------------------------- Zones de vigilance ------------------------- */
    // vigilance.json (branche data) : lu une fois, il ne change qu'une fois par an. Ni position ni type de radar :
    // des disques au centre décalé (voir outils/vigilance_build.py et js/vigilance.js).
    private var zonesLues: List<ZoneVigilance>? = null
    /** Texte de vigilance.json, pour la carte de la voiture, qui y cherche elle-même les portions du tracé. */
    var zonesJson: String? = null; private set
    private var zonesLe = 0L
    val zonesVigil: List<ZoneVigilance> get() = if (vigilAffichee) zonesLues.orEmpty() else emptyList()
    fun actualiserVigil(force: Boolean = false) {
        if (force) { vigilCle = null; alerteV = null; prevenir { it.vigilChange(); it.alerteVigil(null) }; guidage?.let(::alerteVigil) }
        if (!vigilAffichee || zonesLues != null) return
        val now = System.currentTimeMillis(); if (zonesLe != 0L && now - zonesLe < 10 * 60_000) return     // échec : nouvel essai dans 10 min
        zonesLe = now
        fond({ val t = api.vigilance(); t to Vigilance.lire(JSONObject(t)) }) { r ->
            r.onSuccess { (t, l) -> zonesJson = t; zonesLues = l; vigilCle = null; prevenir { it.vigilChange() }; guidage?.let(::alerteVigil) }
        }
    }
    private var vigilCle: List<Any?>? = null
    private var vigilListe: List<VigilanceSurTrajet> = emptyList()
    fun vigilSurTrajet(): List<VigilanceSurTrajet> {
        val g = guidage; val l = zonesVigil
        val cle = listOf(g?.trace, l)
        if (cle == vigilCle) return vigilListe
        vigilCle = cle; vigilListe = g?.trace?.let { Vigilance.leLong(it, l) }.orEmpty()
        return vigilListe
    }
    private var alerteV: String? = null
    val alerteVigilCourante get() = alerteV
    private fun alerteVigil(g: Guidage) {
        val x = if (g.arrive) null else Vigilance.prochaine(vigilSurTrajet(), g.s)
        val t = x?.let { Vigilance.pastille(it, g.s) }
        if (t != alerteV) { alerteV = t; prevenir { it.alerteVigil(t) } }
        val a = x?.let { Vigilance.annonce(it, g.s) }; val id = x?.let { "vigil:" + Phrases.rond(it.d) }
        if (a != null && id != null && id !in dits && !voix.parle) { dits += id; voix.dire(a, true) }
    }

    /* ----------------------------- Simulation ----------------------------- */
    // demandée par l'hôte (onAutoDriveEnabled) pour les essais sans rouler, notamment la vérification par Google
    private var simulation: Simulation? = null
    fun simuler() { if (guidage != null && simulation == null) simulation = Simulation().also { it.demarrer() } }
    private class Simulation : Runnable {
        private var arret = 0L; private var attente: Arret? = null
        fun demarrer() { main.post(this) }
        fun arreter() = main.removeCallbacks(this)
        override fun run() {
            val g = guidage ?: return; val r = g.trace
            val p = r.pointA(g.s); val q = r.pointA(min(r.total, g.s + 50))
            val v = (if (q.t > p.t) 50 / (q.t - p.t) else 14.0).coerceIn(4.0, 37.0)
            val b = g.aLaBorne                                       // à une borne : cinq secondes d'attente, puis on repart
            if (b != null && attente !== b) { attente = b; arret = SystemClock.elapsedRealtime() }
            val pause = b != null && SystemClock.elapsedRealtime() - arret < 5000
            val s = if (pause) g.s else min(r.total, g.s + v); val k = r.pointA(s)
            recevoir(Position(k.ll.lon, k.ll.lat, 5.0, if (pause) 0.0 else v, k.cap, System.currentTimeMillis()))
            if (!g.arrive) main.postDelayed(this, 1000)
        }
    }
}
