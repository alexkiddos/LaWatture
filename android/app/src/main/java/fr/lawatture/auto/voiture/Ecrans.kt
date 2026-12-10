package fr.lawatture.auto.voiture

import android.Manifest
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import androidx.annotation.DrawableRes
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.*
import androidx.car.app.navigation.model.*
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import fr.lawatture.auto.Moteur
import fr.lawatture.auto.R
import fr.lawatture.auto.coeur.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Outils communs aux écrans. Les hôtes récents (niveau 7) montrent la carte à côté de la liste, les autres la liste seule. */
abstract class EcranBase(car: CarContext, protected val carte: EcranCarte) : Screen(car), Moteur.Ecouteur {
    private val niveau = car.carAppApiLevel
    protected fun icone(@DrawableRes id: Int, couleur: CarColor? = null): CarIcon =
        CarIcon.Builder(IconCompat.createWithResource(carContext, id)).apply { couleur?.let { setTint(it) } }.build()
    protected fun bouton(@DrawableRes id: Int, f: () -> Unit): Action = Action.Builder().setIcon(icone(id)).setOnClickListener { f() }.build()
    protected fun message(t: String) = CarToast.makeText(carContext, t, CarToast.LENGTH_LONG).show()
    protected val limiteListe: Int get() = if (niveau < 2) 6 else carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
    /** Bouton mis en avant (bleu) : un seul par écran. [min] : niveau à partir duquel l'hôte l'accepte dans ce modèle. */
    protected fun principal(titre: String, @DrawableRes id: Int? = null, min: Int = 4, f: () -> Unit): Action = Action.Builder().setTitle(titre).setOnClickListener { f() }.apply {
        id?.let { setIcon(icone(it)) }
        if (niveau >= min) { setFlags(Action.FLAG_PRIMARY); setBackgroundColor(CarColor.BLUE) } }.build()

    @Suppress("DEPRECATION")
    protected fun liste(titre: String, retour: Boolean, actions: ActionStrip?, l: ItemList?): Template {
        val b = ListTemplate.Builder(); if (l == null) b.setLoading(true) else b.setSingleList(l)
        val tete = if (retour) Action.BACK else Action.APP_ICON
        if (niveau >= 7) b.setHeader(Header.Builder().setTitle(titre).setStartHeaderAction(tete).build()) else { b.setTitle(titre).setHeaderAction(tete); actions?.let { b.setActionStrip(it) } }
        return avecCarte(b.build(), actions)
    }
    @Suppress("DEPRECATION")
    protected fun texte(titre: String, retour: Boolean, message: String, actions: List<Action>): Template {
        val b = MessageTemplate.Builder(message); actions.forEach { b.addAction(it) }
        val tete = if (retour) Action.BACK else Action.APP_ICON
        if (niveau >= 7) b.setHeader(Header.Builder().setTitle(titre).setStartHeaderAction(tete).build()) else b.setTitle(titre).setHeaderAction(tete)
        return avecCarte(b.build(), null)
    }
    private fun avecCarte(t: Template, actions: ActionStrip?): Template {
        if (niveau < 7) return t
        val b = MapWithContentTemplate.Builder().setContentTemplate(t).setMapController(MapController.Builder().setMapActionStrip(boutonsCarte()).build())
        actions?.let { b.setActionStrip(it) }
        return b.build()
    }
    /** Boutons posés sur la carte : icônes seules. PAN donne le déplacement aux voitures sans écran tactile. */
    protected fun boutonsCarte(): ActionStrip = ActionStrip.Builder().addAction(Action.PAN)
        .addAction(bouton(R.drawable.ic_plus) { carte.js("LW.zoom(1)") }).addAction(bouton(R.drawable.ic_moins) { carte.js("LW.zoom(-1)") })
        .addAction(bouton(R.drawable.ic_centrer) { carte.js("LW.recentrer()") }).build()

    /** Heure dans [s] secondes. */
    protected fun heure(s: Double): String = LocalTime.now().plusSeconds(s.toLong()).format(HEURE)
    private companion object { val HEURE: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm") }

    /** S'abonne au moteur tant que l'écran est affiché. */
    protected fun suivreMoteur() = lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) { Moteur.abonner(this@EcranBase); invalidate() }
        override fun onStop(owner: LifecycleOwner) = Moteur.desabonner(this@EcranBase)
    })
    /** Distance dans un texte : la voiture choisit l'unité et le format. */
    protected fun avecDistance(m: Double, suite: String): CharSequence = SpannableString("  $suite").apply { setSpan(DistanceSpan.create(Modeles.distance(m)), 0, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE) }
    protected fun ouvrir(l: Lieu) = screenManager.push(ApercuEcran(carContext, carte, l.nom, listOf(Arret(l.nom, l.lon, l.lat))))
}

class AccueilEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    init { setMarker("accueil"); suivreMoteur() }
    override fun onGetTemplate(): Template {
        if (!Moteur.autorise()) return texte("LaWatture", false, "LaWatture a besoin de votre position pour vous guider. À l'arrêt, répondez à la demande sur le téléphone.",
            listOf(Action.Builder().setTitle("Autoriser").setOnClickListener(ParkedOnlyOnClickListener.create {
                val p = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) + if (Moteur.reglages.electrique) listOf("com.google.android.gms.permission.CAR_FUEL") else emptyList()
                carContext.requestPermissions(p) { _, _ -> Moteur.ecouter(); invalidate() }
            }).build()))
        val r = Moteur.reglages; val lignes = ArrayList<Row>()
        fun ligne(titre: String, detail: String, id: Int, f: () -> Unit) { lignes += Row.Builder().setTitle(titre.ifBlank { "Lieu" }).apply { if (detail.isNotBlank()) addText(detail) }
            .setImage(icone(id, CarColor.DEFAULT), Row.IMAGE_TYPE_ICON).setBrowsable(true).setOnClickListener { f() }.build() }
        if (Moteur.guidage != null) ligne("Reprendre le guidage", Moteur.etat?.prochain?.nom.orEmpty(), R.drawable.ic_fleche) { screenManager.push(GuidageEcran(carContext, carte)) }
        if (r.electrique) {
            ligne("Bornes rapides autour de moi", "Disponibilité en direct", R.drawable.ic_eclair) { screenManager.push(BornesEcran(carContext, carte, false)) }
            ligne("Batterie : ${Modeles.pct(Moteur.soc)}", if (Moteur.socVoiture) "Donnée par la voiture" else "Toucher pour régler", R.drawable.ic_batterie) { screenManager.push(BatterieEcran(carContext, carte)) }
        }
        r.favoris.forEach { f -> ligne(f.lieu.nom, f.lieu.detail, when (f.genre) { "home" -> R.drawable.ic_maison; "work" -> R.drawable.ic_travail; else -> R.drawable.ic_etoile }) { ouvrir(f.lieu) } }
        r.trajets.forEach { t -> ligne(t.titre, "Trajet enregistré" + if (r.electrique && t.recharges.isNotEmpty()) " · ${t.recharges.size} recharge${if (t.recharges.size > 1) "s" else ""}" else "", R.drawable.ic_trajet) { ouvrir(t) } }
        r.recents.forEach { l -> if (r.favoris.none { it.lieu.lon == l.lon && it.lieu.lat == l.lat }) ligne(l.nom, l.detail, R.drawable.ic_recent) { ouvrir(l) } }
        val l = ItemList.Builder().setNoItemsMessage("Ouvrez LaWatture sur le téléphone pour enregistrer vos favoris.")
        lignes.take(limiteListe).forEach { l.addItem(it) }
        return liste("LaWatture", false, ActionStrip.Builder().addAction(Action.Builder().setTitle("Rechercher").setIcon(icone(R.drawable.ic_recherche))
            .setOnClickListener { screenManager.push(RechercheEcran(carContext, carte, "")) }.build())
            .addAction(bouton(R.drawable.ic_affichage) { screenManager.push(AffichageEcran(carContext, carte)) }).build(), l.build())
    }
    /** Trajet préparé sur le téléphone : départ de la position actuelle, mêmes étapes et points de passage, recharges replacées dans l'ordre. */
    private fun ouvrir(t: TrajetEnregistre) {
        class P(val lon: Double, val lat: Double, val nom: String, val passage: Boolean, val soc: Int?)
        val pts = t.points.drop(1).map { (l, via) -> P(l.lon, l.lat, l.nom, via, null) }.toMutableList()
        if (Moteur.reglages.electrique) for ((lon, lat, soc) in t.recharges) {
            // insérée là où elle allonge le moins le chemin, en ligne droite
            val ll = LL(lon, lat); val depart = t.points[0].first.ll
            val k = pts.indices.minByOrNull { i -> val a = if (i == 0) depart else LL(pts[i - 1].lon, pts[i - 1].lat); val b = LL(pts[i].lon, pts[i].lat); Geo.dist(a, ll) + Geo.dist(ll, b) - Geo.dist(a, b) } ?: continue
            pts.add(k, P(lon, lat, "Recharge", false, soc))
        }
        screenManager.push(ApercuEcran(carContext, carte, t.titre, pts.filter { !it.passage }.map { Arret(it.nom, it.lon, it.lat, recharge = it.soc != null, socVise = it.soc ?: 80) }, pts.map { Demande(it.lon, it.lat, it.passage) }))
    }
}

class RechercheEcran(car: CarContext, carte: EcranCarte, private val depart: String) : EcranBase(car, carte) {
    private val main = Handler(Looper.getMainLooper())
    private var resultats: List<Lieu>? = emptyList(); private var erreur = ""; private var n = 0
    init { if (depart.isNotBlank()) chercher(depart, 0) }
    private fun chercher(q: String, delai: Long) {
        main.removeCallbacksAndMessages(null); val m = ++n
        if (q.trim().length < 3) { resultats = emptyList(); erreur = ""; return invalidate() }
        main.postDelayed({ Moteur.fond({ Moteur.api.chercher(q.trim(), Moteur.derniere?.ll) }) { r -> if (m == n) { resultats = r.getOrDefault(emptyList()); erreur = if (r.isFailure) "Recherche impossible : vérifiez la connexion." else "Aucun résultat."; invalidate() } } }, delai)
    }
    override fun onGetTemplate(): Template {
        val b = SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(t: String) = chercher(t, 350)
            override fun onSearchSubmitted(t: String) = chercher(t, 0)
        }).setHeaderAction(Action.BACK).setSearchHint("Adresse, ville, lieu").setShowKeyboardByDefault(depart.isBlank())
        if (depart.isNotBlank()) b.setInitialSearchText(depart)
        val l = ItemList.Builder(); if (erreur.isNotEmpty()) l.setNoItemsMessage(erreur)
        resultats.orEmpty().take(limiteListe).forEach { x -> l.addItem(Row.Builder().setTitle(x.nom.ifBlank { "Lieu" }).apply { if (x.detail.isNotBlank()) addText(x.detail) }.setBrowsable(true).setOnClickListener { ouvrir(x) }.build()) }
        return b.setItemList(l.build()).build()
    }
}

class ApercuEcran(car: CarContext, carte: EcranCarte, private val titre: String, arrets: List<Arret>, passages: List<Demande> = emptyList()) : EcranBase(car, carte) {
    private var parti = false
    init {
        setMarker("apercu"); suivreMoteur(); Moteur.preparer(arrets, passages)
        lifecycle.addObserver(object : DefaultLifecycleObserver { override fun onDestroy(owner: LifecycleOwner) { if (!parti) Moteur.oublierApercu() } })
    }
    override fun carteChange() = invalidate()
    override fun onGetTemplate(): Template {
        Moteur.erreurApercu?.let { return texte(titre, true, it, listOf(Action.Builder().setTitle("Réessayer").setOnClickListener { Moteur.preparer() }.build())) }
        val v = Moteur.variantes
        if (v.isEmpty()) return liste(titre, true, null, null)
        val l = ItemList.Builder(); val noms = HashSet<String>()
        v.take(limiteListe).forEach { x ->
            val plan = Moteur.planDe(x); val r = plan.trace; val elec = Moteur.reglages.electrique; val peage = x.chemin.details["toll"].orEmpty().filter { it.v == "all" }.sumOf { r.cum[it.b] - r.cum[it.a] }
            val route = principale(x, r); val arrivee = heure(x.chemin.temps / 1000 + if (elec) plan.charge else 0.0)
            val nom = when (x.id) { "rapide" -> "Le plus rapide"; "eco" -> "Sans péage"; "court" -> "Le plus court"; else -> "Autre route" }
            val n = plan.arrets.count { it.recharge }
            val soc = if (elec) " · ${Modeles.pct(plan.etapes.last().soc)} à l'arrivée" + (if (n > 0) " · $n recharge${if (n > 1) "s" else ""}" else "") else ""
            l.addItem(Row.Builder().setTitle(SpannableString("  · $nom").apply { setSpan(DurationSpan.create((x.chemin.temps / 1000).toLong()), 0, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE) })
                .addText(avecDistance(x.chemin.distance, (if (route.isNotEmpty()) "· par $route " else "") + if (peage > 500) "· ${Phrases.rond(peage / 1000)} km à péage" else "· sans péage"))
                .addText("Arrivée $arrivee$soc").build()); noms += nom
        }
        l.setOnSelectedListener { Moteur.choisir(it) }.setSelectedIndex(Moteur.choisie)
        return liste(titre, true, ActionStrip.Builder().addAction(principal("Démarrer", R.drawable.ic_fleche, min = 7) {
            parti = true; Moteur.demarrer(); screenManager.popToRoot(); screenManager.push(GuidageEcran(carContext, carte)) })
            .apply { if (Moteur.reglages.electrique || Moteur.arretsApercu.size > 1) addAction(bouton(R.drawable.ic_arrets) { screenManager.push(ArretsEcran(carContext, carte)) }) }.build(), l.build())
    }
    /** Numéro de route suivi le plus longtemps. */
    private fun principale(v: Variante, r: Trace) = v.chemin.details["street_ref"].orEmpty().filter { it.v.isNotEmpty() }
        .groupBy { Phrases.refCourte(it.v) }.mapValues { (_, l) -> l.sumOf { r.cum[it.b] - r.cum[it.a] } }.maxByOrNull { it.value }?.key.orEmpty()
}

class GuidageEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    init { setMarker("guidage"); suivreMoteur() }
    private var ferme = false
    private fun terminer() { if (ferme) return; ferme = true; Moteur.arreter(); screenManager.popToRoot() }
    override fun etatChange() { if (Moteur.guidage == null) { if (!ferme) { ferme = true; screenManager.popToRoot() } } else invalidate() }
    private fun reponse(e: String?) { if (e != null) message(e) }

    override fun evenement(type: String, arret: Arret?) {
        when (type) {
            "stop" -> if (arret?.recharge == true && Moteur.reglages.electrique) message("Recharge jusqu'à ${arret.socVise} % prévue")
            "lost" -> if (carContext.carAppApiLevel >= 5) carContext.getCarService(AppManager::class.java).showAlert(
                Alert.Builder(ALERTE, CarText.create("Hors du tracé"), 12000).setSubtitle(CarText.create("Revenir sur la trace principale ?")).setIcon(icone(R.drawable.ic_retour))
                    .addAction(principal("Revenir") { Moteur.revenir(::reponse); carContext.getCarService(AppManager::class.java).dismissAlert(ALERTE) })
                    .addAction(Action.Builder().setTitle("Non").setOnClickListener { carContext.getCarService(AppManager::class.java).dismissAlert(ALERTE) }.build()).build())
            "found" -> if (carContext.carAppApiLevel >= 5) carContext.getCarService(AppManager::class.java).dismissAlert(ALERTE)
        }
    }
    override fun onGetTemplate(): Template {
        val e = Moteur.etat; val b = NavigationTemplate.Builder().setBackgroundColor(Modeles.BANDEAU)
        val fin = Action.Builder().setTitle("Fin").setOnClickListener { terminer() }.build()
        val haut = ActionStrip.Builder()
        if (e?.perdu != null && !Moteur.calcul) haut.addAction(principal("Revenir", R.drawable.ic_retour) { Moteur.revenir(::reponse) })
            .addAction(Action.Builder().setTitle("Recalculer").setOnClickListener { Moteur.recalculer(::reponse) }.build())
        else {
            haut.addAction(bouton(when (Moteur.voix.mode) { "tout" -> R.drawable.ic_son; "alertes" -> R.drawable.ic_son_alertes; else -> R.drawable.ic_muet }) {
                message(when (Moteur.voixSuivante()) { "tout" -> "Toutes les annonces"; "alertes" -> "Alertes seulement"; else -> "Voix coupée" }) })
            haut.addAction(bouton(if (Moteur.apercu) R.drawable.ic_fleche else R.drawable.ic_trajet) { Moteur.basculerApercu() })
            if (Moteur.reglages.electrique || (Moteur.guidage?.arretsRestants?.size ?: 0) > 1) haut.addAction(bouton(R.drawable.ic_arrets) { screenManager.push(ArretsEcran(carContext, carte)) })
        }
        b.setActionStrip(haut.addAction(fin).build())
        if (carContext.carAppApiLevel >= 2) b.setMapActionStrip(boutonsCarte()).setPanModeListener { if (!it) carte.js("LW.recentrer()") }
        infos(e)?.let { b.setNavigationInfo(it) }
        if (e != null && !e.arrive) b.setDestinationTravelEstimate(Modeles.arrivee(e, carContext.carAppApiLevel))
        return b.build()
    }
    companion object {
        private const val ALERTE = 1
        /** Bandeau de manœuvre, le même pour les deux écrans. */
        fun infos(e: Etat?): NavigationTemplate.NavigationInfo? {
            if (e == null) return null
            if (Moteur.calcul) return RoutingInfo.Builder().setLoading(true).build()
            if (e.arrive) return MessageInfo.Builder("Vous êtes arrivé").setText(e.prochain.nom.ifEmpty { "Destination" }).build()
            Moteur.guidage?.aLaBorne?.let { return MessageInfo.Builder("Recharge jusqu'à ${it.socVise} %").setText(it.nom).build() }
            if (e.perdu != null) return MessageInfo.Builder(if (e.perdu == "off") "Hors du tracé" else "Mauvais sens").setText("Tracé à ${Phrases.distanceDite(e.ecart)}").build()
            val x = e.consigne ?: return null
            return RoutingInfo.Builder().setCurrentStep(Modeles.etape(x, e), Modeles.distance(e.distance)).apply { e.suivante?.let { setNextStep(Modeles.etape(it, e)) } }.build()
        }
    }
}

class BornesEcran(car: CarContext, carte: EcranCarte, private val trajet: Boolean) : EcranBase(car, carte) {
    private var bornes: List<BorneTrajet>? = null; private var erreur: String? = null
    init {
        val fini = { r: Result<List<BorneTrajet>> -> bornes = r.getOrNull(); erreur = r.exceptionOrNull()?.let { "Bornes indisponibles : vérifiez la connexion." }; if (!trajet) Moteur.montrerBornes(bornes.orEmpty().map { it.borne }); invalidate() }
        if (trajet) Moteur.bornesSurTrajet(limiteListe, fini) else Moteur.bornesAutour(limiteListe, fini)
        lifecycle.addObserver(object : DefaultLifecycleObserver { override fun onDestroy(owner: LifecycleOwner) { if (!trajet && Moteur.variantes.isEmpty()) Moteur.montrerBornes(emptyList()) } })
    }
    override fun onGetTemplate(): Template {
        val titre = if (trajet) "Bornes sur le trajet" else "Bornes rapides autour de moi"
        erreur?.let { return texte(titre, true, it, emptyList()) }
        val b = bornes ?: return liste(titre, true, null, null)
        val l = ItemList.Builder().setNoItemsMessage("Aucune borne rapide trouvée."); val ici = Moteur.guidage?.s ?: 0.0
        b.forEach { x -> val q = x.borne; val libres = q.libres
            val dispo = if (libres == null) "${q.points} points" else "$libres/${maxOf(q.points, q.suivis)} libres"
            l.addItem(Row.Builder().setTitle(q.titre).addText(avecDistance(if (trajet) x.d - ici else x.d, (if (trajet) "· ${x.detour} " else "") + "· ${Phrases.rond(q.kw)} kW"))
                .addText(if (trajet) "${Modeles.pct(Moteur.socA(x.d, x.hors))} à l'arrivée · $dispo" else dispo + q.adresse.ifEmpty { q.reseaux.joinToString(" · ") }.let { if (it.isEmpty()) "" else " · $it" })
                .setImage(icone(R.drawable.ic_eclair, when (q.etat) { "free" -> CarColor.GREEN; "busy" -> CarColor.RED; else -> CarColor.DEFAULT }), Row.IMAGE_TYPE_ICON)
                .setOnClickListener { choisir(x) }.build()) }
        return liste(titre, true, null, l.build())
    }
    private fun choisir(x: BorneTrajet) {
        if (!trajet) return screenManager.push(ApercuEcran(carContext, carte, x.borne.titre, listOf(Arret(x.borne.titre, x.borne.lon, x.borne.lat))))
        Moteur.ajouterBorne(x) { e -> message(e ?: "Recharge ajoutée : ${x.borne.titre}") }; screenManager.popTo(if (Moteur.guidage != null) "guidage" else "apercu")
    }
}

/** Arrêts du trajet, avant le départ ou en route : heure, batterie à l'arrivée et au départ, durée de chaque recharge. */
class ArretsEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    private var cle = ""
    init { suivreMoteur() }
    // seulement quand la liste change : une liste redessinée à chaque position serait refusée par Android Auto
    override fun etatChange() { if (signature() != cle) invalidate() }
    private fun signature() = "${Moteur.calcul}" + Moteur.plan?.arrets?.joinToString { "${it.nom}${it.socVise}" }
    override fun onGetTemplate(): Template {
        cle = signature(); val titre = "Arrêts du trajet"; val elec = Moteur.reglages.electrique
        val plan = Moteur.plan
        if (Moteur.calcul || plan == null) return liste(titre, true, null, null)
        val l = ItemList.Builder().setNoItemsMessage("Aucun arrêt.")
        if (elec) l.addItem(Row.Builder().setTitle("Ajouter une recharge").setImage(icone(R.drawable.ic_plus, CarColor.DEFAULT), Row.IMAGE_TYPE_ICON).setBrowsable(true)
            .setOnClickListener { screenManager.push(BornesEcran(carContext, carte, true)) }.build())
        if (elec) l.addItem(Row.Builder().setTitle("Batterie actuelle").addText(Modeles.pct(Moteur.soc) + if (Moteur.socVoiture) " · donnée par la voiture" else " · toucher pour régler").setImage(icone(R.drawable.ic_batterie, CarColor.DEFAULT), Row.IMAGE_TYPE_ICON)
            .setBrowsable(true).setOnClickListener { screenManager.push(BatterieEcran(carContext, carte)) }.build())
        // liste trop longue pour la voiture : les premiers arrêts, et toujours l'arrivée
        val place = limiteListe - if (elec) 2 else 0
        (if (plan.etapes.size <= place) plan.etapes else plan.etapes.take(place - 1) + plan.etapes.last()).forEach { p -> val a = p.arret
            val b = Row.Builder().setTitle(a.nom.ifBlank { "Étape" }).addText(avecDistance(p.d, "· ${heure(p.t)}"))
                .setImage(icone(if (a.recharge) R.drawable.ic_eclair else R.drawable.ic_arrets, if (a.recharge) CarColor.GREEN else CarColor.DEFAULT), Row.IMAGE_TYPE_ICON)
            if (elec) b.addText(resume(p))
            if (!a.final) b.setBrowsable(true).setOnClickListener { screenManager.push(ArretEcran(carContext, carte, a)) }
            l.addItem(b.build()) }
        return liste(titre, true, null, l.build())
    }
    companion object {
        fun resume(p: Prevision) = if (p.arret.recharge) "${Modeles.pct(p.soc)} → ${Modeles.pct(p.socDepart)}" + (if (p.minutes > 0) " · ${p.minutes} min de charge" else " · recharge inutile") else "${Modeles.pct(p.soc)} à l'arrivée"
    }
}

/** Un arrêt : niveau visé s'il s'agit d'une recharge, et retrait. */
class ArretEcran(car: CarContext, carte: EcranCarte, private val arret: Arret) : EcranBase(car, carte) {
    override fun onGetTemplate(): Template {
        val titre = arret.nom.ifBlank { "Étape" }
        val p = Moteur.plan?.etapes?.find { Arrets.meme(it.arret, arret) } ?: return texte(titre, true, "Cet arrêt est déjà passé.", emptyList())
        val l = ItemList.Builder().addItem(Row.Builder().setTitle("Arrivée prévue").addText(heure(p.t) + if (Moteur.reglages.electrique) " · ${ArretsEcran.resume(p)}" else "").build())
        if (arret.recharge) for (d in listOf(5, -5)) l.addItem(Row.Builder().setTitle(if (d > 0) "Charger plus (+ 5 %)" else "Charger moins (− 5 %)").setImage(icone(if (d > 0) R.drawable.ic_plus else R.drawable.ic_moins, CarColor.DEFAULT), Row.IMAGE_TYPE_ICON)
            .setOnClickListener { Moteur.viser(arret, (Moteur.plan?.etapes?.find { Arrets.meme(it.arret, arret) } ?: p).arret.socVise + d); invalidate() }.build())
        l.addItem(Row.Builder().setTitle(if (arret.recharge) "Retirer cette recharge" else "Retirer cette étape").setImage(icone(R.drawable.ic_retirer, CarColor.RED), Row.IMAGE_TYPE_ICON).setOnClickListener {
            Moteur.retirer(arret) { e -> message(e ?: "Arrêt retiré : $titre") }
            screenManager.popTo(if (Moteur.guidage != null) "guidage" else "apercu") }.build())
        return liste(titre, true, null, l.build())
    }
}

class BatterieEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    override fun onGetTemplate(): Template {
        val l = ItemList.Builder().addItem(Row.Builder().setTitle("Niveau actuel").addText(Modeles.pct(Moteur.soc) + if (Moteur.socVoiture) " · donné par la voiture" else "").build())
        if (!Moteur.socVoiture) for (d in listOf(5, -5, 1, -1)) l.addItem(Row.Builder().setTitle((if (d > 0) "+ $d" else "− ${-d}") + " %").setImage(icone(if (d > 0) R.drawable.ic_plus else R.drawable.ic_moins, CarColor.DEFAULT), Row.IMAGE_TYPE_ICON)
            .setOnClickListener { Moteur.fixerBatterie(Phrases.rond(Moteur.soc).toDouble() + d); invalidate() }.build())
        return liste("Batterie", true, null, l.build())
    }
}

/** Fond de carte, jour ou nuit, bornes sur la carte. Le combiné garde le fond choisi, toujours en version nuit. */
class AffichageEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    override fun onGetTemplate(): Template {
        val l = ItemList.Builder()
        fun choix(titre: String, valeurs: List<Pair<String, String>>, actuel: String, f: (String) -> Unit) { val k = valeurs.indexOfFirst { it.first == actuel }
            l.addItem(Row.Builder().setTitle(titre).addText(valeurs.getOrElse(k) { valeurs[0] }.second + " · toucher pour changer").setOnClickListener { f(valeurs[(k + 1) % valeurs.size].first); invalidate() }.build()) }
        choix("Fond de carte", listOf("" to "Standard", "-carto" to "Carto", "liberty" to "Liberty"), Moteur.fondCarte) { Moteur.fondCarte = it }
        choix("Mode", listOf("auto" to "Auto", "day" to "Jour", "night" to "Nuit"), Moteur.theme) { Moteur.theme = it }
        if (Moteur.reglages.electrique) choix("Bornes rapides sur la carte", listOf("oui" to "Affichées", "non" to "Masquées"), if (Moteur.bornesSurCarte) "oui" else "non") { Moteur.bornesSurCarte = it == "oui" }
        return liste("Affichage", true, null, l.build())
    }
}

/**
 * Combiné. Seule la carte y est garantie : selon la voiture, la manœuvre et l'heure d'arrivée sont dessinées par-dessus
 * ou ignorées. Aucune saisie n'y est possible ; la barre d'actions est obligatoire dans le modèle, d'où l'icône seule.
 */
class CombineEcran(car: CarContext) : Screen(car), Moteur.Ecouteur {
    init { lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) { Moteur.abonner(this@CombineEcran); invalidate() }
        override fun onStop(owner: LifecycleOwner) = Moteur.desabonner(this@CombineEcran)
    }) }
    override fun etatChange() = invalidate()
    override fun onGetTemplate(): Template {
        val b = NavigationTemplate.Builder().setActionStrip(ActionStrip.Builder().addAction(Action.APP_ICON).build()).setBackgroundColor(Modeles.BANDEAU)
        val e = Moteur.etat
        GuidageEcran.infos(e)?.let { b.setNavigationInfo(it) }
        if (e != null && !e.arrive) b.setDestinationTravelEstimate(Modeles.arrivee(e, carContext.carAppApiLevel))
        return b.build()
    }
}
