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
    protected val niveau = car.carAppApiLevel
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
        .addAction(bouton(R.drawable.ic_plus) { carte.zoom(1) }).addAction(bouton(R.drawable.ic_moins) { carte.zoom(-1) })
        .addAction(bouton(R.drawable.ic_centrer) { carte.recentrer() }).build()

    /** Heure dans [s] secondes. */
    protected fun heure(s: Double): String = LocalTime.now().plusSeconds(s.toLong()).format(HEURE)
    private companion object { val HEURE: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm") }

    /** S'abonne au moteur tant que l'écran est affiché. */
    protected fun suivreMoteur() = lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) { Moteur.abonner(this@EcranBase); invalidate() }
        override fun onStop(owner: LifecycleOwner) = Moteur.desabonner(this@EcranBase)
    })
    /**
     * Android Auto ferme l'appli si une tâche dépasse cinq écrans, ou si le cinquième est une liste. Le compte repart de zéro
     * sur l'écran de guidage ; avant le départ, une liste ne s'ouvre donc que depuis le troisième écran au plus.
     */
    protected val placePourListe get() = Moteur.guidage != null || screenManager.stackSize <= 3
    /** Distance dans un texte : la voiture choisit l'unité et le format. */
    protected fun avecDistance(m: Double, suite: String): CharSequence = SpannableString("  $suite").apply { setSpan(DistanceSpan.create(Modeles.distance(m)), 0, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE) }
    protected fun ouvrir(l: Lieu) = screenManager.push(ApercuEcran(carContext, carte, l.nom, listOf(Arret(l.nom, l.lon, l.lat))))
}

class AccueilEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    init { setMarker("accueil"); suivreMoteur() }
    override fun onGetTemplate(): Template {
        if (!Moteur.autorise()) return texte("LaWatture", false, "LaWatture a besoin de votre position pour vous guider. À l'arrêt, répondez à la demande sur le téléphone.",
            listOf(Action.Builder().setTitle("Autoriser").setOnClickListener(ParkedOnlyOnClickListener.create {
                val p = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) + if (Moteur.electrique) listOf("com.google.android.gms.permission.CAR_FUEL") else emptyList()
                carContext.requestPermissions(p) { _, _ -> Moteur.ecouter(); invalidate() }
            }).build()))
        val r = Moteur.reglages; val lignes = ArrayList<Row>()
        fun ligne(titre: String, detail: String, id: Int, f: () -> Unit) { lignes += Row.Builder().setTitle(titre.ifBlank { "Lieu" }).apply { if (detail.isNotBlank()) addText(detail) }
            .setImage(icone(id, CarColor.DEFAULT), Row.IMAGE_TYPE_ICON).setBrowsable(true).setOnClickListener { f() }.build() }
        val enRoute = Moteur.guidage != null
        // comme les grandes applis de navigation : la recherche d'abord, puis Domicile, Travail et les bornes
        if (!enRoute) ligne("Rechercher", "Adresse, ville, lieu", R.drawable.ic_recherche) { screenManager.push(RechercheEcran(carContext, carte, "")) }
        if (enRoute) {
            ligne("Reprendre le guidage", Moteur.etat?.prochain?.nom.orEmpty(), R.drawable.ic_fleche) { screenManager.push(GuidageEcran(carContext, carte)) }
            ligne("Arrêter le guidage", "Pour choisir une autre destination", R.drawable.ic_retirer) { Moteur.arreter(); invalidate() }
        }
        if (!enRoute) r.favoris.forEach { f -> ligne(f.lieu.nom, f.lieu.detail, when (f.genre) { "home" -> R.drawable.ic_maison; "work" -> R.drawable.ic_travail; else -> R.drawable.ic_etoile }) { ouvrir(f.lieu) } }
        if (Moteur.electrique && !enRoute) {
            ligne("Bornes autour de moi", Moteur.filtre.texte, R.drawable.ic_eclair) { screenManager.push(BornesEcran(carContext, carte, false)) }
            ligne("Batterie : ${Modeles.pct(Moteur.soc)}", if (Moteur.socVoiture) "Donnée par la voiture" else "Toucher pour régler", R.drawable.ic_batterie) { screenManager.push(BatterieEcran(carContext, carte)) }
        }
        if (!enRoute) r.trajets.forEach { t -> ligne(t.titre, "Trajet enregistré" + if (Moteur.electrique && t.recharges.isNotEmpty()) " · ${t.recharges.size} recharge${if (t.recharges.size > 1) "s" else ""}" else "", R.drawable.ic_trajet) { ouvrir(t) } }
        if (!enRoute) r.recents.forEach { l -> if (r.favoris.none { it.lieu.lon == l.lon && it.lieu.lat == l.lat }) ligne(l.nom, l.detail, R.drawable.ic_recent) { ouvrir(l) } }
        val l = ItemList.Builder().setNoItemsMessage("Ouvrez LaWatture sur le téléphone pour enregistrer vos favoris.")
        lignes.take(limiteListe).forEach { l.addItem(it) }
        return liste("LaWatture", false, ActionStrip.Builder().addAction(bouton(R.drawable.ic_affichage) { screenManager.push(ReglagesEcran(carContext, carte)) }).build(), l.build())
    }
    /** Trajet préparé sur le téléphone : départ de la position actuelle, mêmes étapes et points de passage, recharges replacées dans l'ordre. */
    private fun ouvrir(t: TrajetEnregistre) {
        class P(val lon: Double, val lat: Double, val nom: String, val passage: Boolean, val soc: Int?)
        val pts = t.points.drop(1).map { (l, via) -> P(l.lon, l.lat, l.nom, via, null) }.toMutableList()
        if (Moteur.electrique) {
            // place enregistrée par le téléphone : avant l'étape de rang « rang » (dans l'ordre des distances pour un même
            // tronçon). Trajets enregistrés avant : là où elle allonge le moins le chemin, en ligne droite (un aller-retour
            // peut alors la placer sur le mauvais tronçon)
            val (places, autres) = t.recharges.partition { it.rang != null && it.rang in 1 until t.points.size }
            val avant = places.groupBy { it.rang!! }
            for (r in avant.keys.sortedDescending()) avant.getValue(r).sortedBy { it.d ?: 0.0 }.asReversed().forEach { c -> pts.add(r - 1, P(c.lon, c.lat, "Recharge", false, c.soc)) }
            for (c in autres) {
                val ll = LL(c.lon, c.lat); val depart = t.points[0].first.ll
                val k = pts.indices.minByOrNull { i -> val a = if (i == 0) depart else LL(pts[i - 1].lon, pts[i - 1].lat); val b = LL(pts[i].lon, pts[i].lat); Geo.dist(a, ll) + Geo.dist(ll, b) - Geo.dist(a, b) } ?: continue
                pts.add(k, P(c.lon, c.lat, "Recharge", false, c.soc))
            }
        }
        // tracé figé sur le téléphone : suivi tel quel. Pas avec des recharges en mode VE : la voiture en fait des étapes
        // du trajet (détour par la borne), que le tracé enregistré ne contient pas
        val fige = t.trace?.takeIf { !Moteur.electrique || t.recharges.isEmpty() }?.let { runCatching { Lecture.trace(it) }.getOrNull() }
        screenManager.push(ApercuEcran(carContext, carte, t.titre, pts.filter { !it.passage }.map { Arret(it.nom, it.lon, it.lat, recharge = it.soc != null, socVise = it.soc ?: 80) }, pts.map { Demande(it.lon, it.lat, it.passage) }, fige))
    }
}

/**
 * Recherche d'un lieu. Sans [ajout] : le lieu choisi ouvre l'aperçu, qui remplace la recherche dans la pile (Android Auto
 * limite la pile à cinq écrans : garder la recherche dessous privait l'aperçu de la liste des arrêts et de ses ajouts).
 * Avec [ajout] : le lieu devient une étape du trajet affiché ou du guidage en cours.
 */
class RechercheEcran(car: CarContext, carte: EcranCarte, private val depart: String, private val ajout: Boolean = false) : EcranBase(car, carte) {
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
        }).setHeaderAction(Action.BACK).setSearchHint(if (ajout) "Étape à ajouter" else "Adresse, ville, lieu").setShowKeyboardByDefault(depart.isBlank())
        if (depart.isNotBlank()) b.setInitialSearchText(depart)
        val l = ItemList.Builder(); if (erreur.isNotEmpty()) l.setNoItemsMessage(erreur)
        resultats.orEmpty().take(limiteListe).forEach { x -> l.addItem(Row.Builder().setTitle(x.nom.ifBlank { "Lieu" }).apply { if (x.detail.isNotBlank()) addText(x.detail) }.setBrowsable(true).setOnClickListener { choisir(x) }.build()) }
        return b.setItemList(l.build()).build()
    }
    private fun choisir(x: Lieu) {
        if (!ajout) { if (screenManager.stackSize > 1) screenManager.pop(); return ouvrir(x) }
        val nom = x.nom.ifBlank { "Étape" }
        Moteur.ajouterEtape(x) { e -> message(e ?: "Étape ajoutée : $nom") }
        screenManager.popTo(if (Moteur.guidage != null) "guidage" else "apercu")
    }
}

class ApercuEcran(car: CarContext, carte: EcranCarte, private val titre: String, arrets: List<Arret>, passages: List<Demande> = emptyList(), fige: Chemin? = null) : EcranBase(car, carte) {
    private var parti = false
    private var echec = false
    init {
        setMarker("apercu"); suivreMoteur(); Moteur.preparer(arrets, passages, fige)
        lifecycle.addObserver(object : DefaultLifecycleObserver { override fun onDestroy(owner: LifecycleOwner) { if (!parti) Moteur.oublierApercu() } })
    }
    override fun carteChange() = invalidate()
    override fun traficChange() = invalidate()          // résumé « ⚠ 1 bouchon » des variantes
    override fun onGetTemplate(): Template {
        val v = Moteur.variantes
        if (Moteur.erreurApercu != null) echec = true
        // échec puis nouvel essai : même liste, même ligne, pour ne pas compter un écran de plus
        if (v.isEmpty()) return if (!echec) liste(titre, true, null, null) else liste(titre, true, null, ItemList.Builder().addItem(Row.Builder().setTitle("Réessayer")
            .addText(Moteur.erreurApercu ?: "Calcul en cours…").setOnClickListener { if (Moteur.erreurApercu != null) Moteur.reessayer() }.build()).build())
        val l = ItemList.Builder(); val elec = Moteur.electrique
        v.take(limiteListe).forEach { x ->
            val plan = Moteur.planDe(x); val r = plan.trace; val peage = x.chemin.details["toll"].orEmpty().filter { it.v == "all" }.sumOf { r.cum[it.b] - r.cum[it.a] }; val prix = Moteur.peageDe(x)
            val route = principale(x, r); val arrivee = heure(x.chemin.temps / 1000 + if (elec) plan.charge else 0.0)
            val nom = if (x.id != "enregistre" && x === v.first()) "Recommandé" else when (x.id) { "enregistre" -> "Tracé enregistré"; "equilibre" -> "Équilibré"; "court" -> "Économe"; "eco" -> "Sans péage"; else -> "Autre route" }
            val n = plan.arrets.count { it.recharge }
            val soc = if (elec) " · ${Modeles.pct(plan.etapes.last().soc)} à l'arrivée" + (if (n > 0) " · $n recharge${if (n > 1) "s" else ""}" else "") else ""
            val trafic = Trafic.resume(Moteur.traficSur(x)).let { if (it.isNotEmpty()) " · ⚠ $it" else "" }
            l.addItem(Row.Builder().setTitle(SpannableString("  · $nom").apply { setSpan(DurationSpan.create((x.chemin.temps / 1000).toLong()), 0, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE) })
                .addText(avecDistance(x.chemin.distance, (if (route.isNotEmpty()) "· par $route " else "") + when { prix != null && prix.total < .005 || peage <= 500 && prix == null -> "· sans péage"; prix != null -> "· péages ${prix.texte()}"; else -> "· ${Phrases.rond(peage / 1000)} km à péage" }))
                .addText("Arrivée $arrivee$soc$trafic").build())
        }
        l.setOnSelectedListener { Moteur.choisir(it) }.setSelectedIndex(Moteur.choisie)
        return liste(titre, true, ActionStrip.Builder().addAction(principal("Démarrer", R.drawable.ic_fleche, min = 7) {
            parti = true; Moteur.demarrer(); screenManager.popToRoot(); screenManager.push(GuidageEcran(carContext, carte)) })
            .apply { if (echec && screenManager.stackSize > 2) return@apply
                if (elec && niveau >= 7 && screenManager.stackSize <= 3) addAction(bouton(R.drawable.ic_eclair) { screenManager.push(BornesEcran(carContext, carte, true)) })
                addAction(bouton(R.drawable.ic_arrets) { screenManager.push(ArretsEcran(carContext, carte)) }) }.build(), l.build())
    }
    /** Numéro de route suivi le plus longtemps. */
    private fun principale(v: Variante, r: Trace) = v.chemin.details["street_ref"].orEmpty().filter { it.v.isNotEmpty() }
        .groupBy { Phrases.refCourte(it.v) }.mapValues { (_, l) -> l.sumOf { r.cum[it.b] - r.cum[it.a] } }.maxByOrNull { it.value }?.key.orEmpty()
}

class GuidageEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    private var ferme = false
    init {
        setMarker("guidage"); suivreMoteur()
        // guidage terminé pendant que l'écran était caché : on ne le montre pas vide, on revient à l'accueil
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { if (Moteur.guidage == null && !ferme) { ferme = true; screenManager.popToRoot() } }
        })
    }
    private var deplacement = false
    private fun terminer() { if (ferme) return; ferme = true; Moteur.arreter(); screenManager.popToRoot() }
    override fun etatChange() { if (Moteur.guidage == null) { if (!ferme) { ferme = true; screenManager.popToRoot() } } else invalidate() }
    private fun reponse(e: String?) { if (e != null) message(e) }

    override fun evenement(type: String, arret: Arret?) {
        when (type) {
            "stop" -> if (arret?.recharge == true && Moteur.electrique) message("Recharge jusqu'à ${arret.socVise} % prévue")
            "lost" -> if (carContext.carAppApiLevel >= 5) carContext.getCarService(AppManager::class.java).showAlert(
                Alert.Builder(ALERTE, CarText.create("Hors du tracé"), 12000).setSubtitle(CarText.create("Revenir sur la trace principale ?")).setIcon(icone(R.drawable.ic_retour))
                    .addAction(principal("Revenir") { Moteur.revenir(::reponse); carContext.getCarService(AppManager::class.java).dismissAlert(ALERTE) })
                    .addAction(Action.Builder().setTitle("Non").setOnClickListener { carContext.getCarService(AppManager::class.java).dismissAlert(ALERTE) }.build()).build())
            "found" -> if (carContext.carAppApiLevel >= 5) carContext.getCarService(AppManager::class.java).dismissAlert(ALERTE)
            "occupee" -> alerteOccupee()
            "manque" -> alerteManquee()
        }
    }
    /** Sortie vers une recharge ou une étape manquée : le guidage continue sur la trace principale ; « Y revenir » recalcule. */
    private fun alerteManquee() {
        val a = Moteur.manquee ?: return; val e = Moteur.etat; val titre = "Sortie vers ${a.nom} manquée"
        val sous = if (a.recharge && Moteur.electrique && e != null) "${Modeles.pct(Moteur.socA(e.s + e.prochainD))} prévus à ${e.prochain.nom.ifBlank { "l'arrivée" }}" else "Le guidage continue sans cet arrêt"
        if (carContext.carAppApiLevel < 5) { message("$titre · $sous"); Moteur.continuerSans(); return }
        val am = carContext.getCarService(AppManager::class.java)
        am.showAlert(Alert.Builder(MANQUEE, CarText.create(titre), 20000).setSubtitle(CarText.create(sous)).setIcon(icone(if (a.recharge) R.drawable.ic_eclair else R.drawable.ic_retour))
            .addAction(principal(if (a.recharge) "Continuer sans la borne" else "Continuer") { am.dismissAlert(MANQUEE); Moteur.continuerSans() })
            .addAction(Action.Builder().setTitle("Y revenir").setOnClickListener { am.dismissAlert(MANQUEE); Moteur.revenirManquee(::reponse) }.build()).build())
    }
    /** Rapides de la prochaine recharge tous occupés (Moteur.occupee) : « Y aller » vers l'autre borne, ou « Garder ». */
    private fun alerteOccupee() {
        val o = Moteur.occupee ?: return; val x = o.autre
        val fin = { e: String? -> message(e ?: x?.let { "Recharge remplacée : ${it.borne.titre}" } ?: "Recharge gardée") }
        if (carContext.carAppApiLevel < 5) { message("${o.arret.nom} : rapides occupés" + (x?.let { " · ${it.borne.titre} : ${it.borne.dispo(3..4).texte}" } ?: "")); Moteur.repondreOccupee(false) {}; return }
        val am = carContext.getCarService(AppManager::class.java)
        val ici = Moteur.guidage?.s ?: 0.0
        val sous = x?.let { "${it.borne.titre}, ${Phrases.km(maxOf(0.0, it.d - ici))} · ${it.borne.dispo(3..4).texte}" } ?: "Aucune autre borne rapide libre à proximité"
        val a = Alert.Builder(OCCUPEE, CarText.create("${o.arret.nom} : rapides occupés"), 30000).setSubtitle(CarText.create(sous))
            .setIcon(icone(R.drawable.ic_eclair, CarColor.RED))
        if (x != null) a.addAction(principal("Y aller") { am.dismissAlert(OCCUPEE); Moteur.repondreOccupee(true) { e -> fin(e) } })
        a.addAction(Action.Builder().setTitle(if (x != null) "Garder" else "OK").setOnClickListener { am.dismissAlert(OCCUPEE); Moteur.repondreOccupee(false) {} }.build())
        am.showAlert(a.build())
    }
    override fun onGetTemplate(): Template {
        val e = Moteur.etat; val b = NavigationTemplate.Builder().setBackgroundColor(Modeles.bandeau(Moteur.etat))
        val fin = Action.Builder().setTitle("Fin").setOnClickListener { terminer() }.build()
        val haut = ActionStrip.Builder()
        if (e?.perdu != null && !Moteur.calcul) haut.addAction(principal("Revenir", R.drawable.ic_retour) { Moteur.revenir(::reponse) })
            .addAction(Action.Builder().setTitle("Recalculer").setOnClickListener { Moteur.recalculer(::reponse) }.build())
        else haut.addAction(bouton(R.drawable.ic_arrets) { screenManager.push(ArretsEcran(carContext, carte)) })
        // fond de carte, jour / nuit, trafic, vigilance et bornes changeables en route, comme le bouton calques du site
        // (4 boutons au plus : Revenir, Recalculer, Affichage, Fin hors du tracé)
        haut.addAction(bouton(R.drawable.ic_affichage) { screenManager.push(AffichageEcran(carContext, carte)) })
        b.setActionStrip(haut.addAction(fin).build())
        // colonne de droite, comme les grandes applis de navigation : déplacer, voix, vue du trajet, boussole (suivi 3D cap
        // en haut / 2D nord en haut, comme sur le site) ; en mode déplacement (4 boutons au plus), zoom + et −, recentrer.
        // Recentrer n'est pas dans la colonne du guidage : la vue revient seule au suivi 10 s après un geste, ou à la sortie
        // du déplacement, et le bouton de la vue du trajet ramène au suivi.
        if (carContext.carAppApiLevel >= 2) b.setMapActionStrip(if (deplacement) boutonsCarte() else ActionStrip.Builder().addAction(Action.PAN)
            .addAction(bouton(when (Moteur.voix.mode) { "tout" -> R.drawable.ic_son; "alertes" -> R.drawable.ic_son_alertes; else -> R.drawable.ic_muet }) {
                val m = Moteur.voixSuivante(); val t = when (m) { "tout" -> "Toutes les annonces"; "alertes" -> "Alertes seulement"; else -> "Voix coupée" }
                message(if (m == "muet") t else Moteur.voix.essayer(t) ?: t) })
            .addAction(bouton(if (Moteur.vue == 2) R.drawable.ic_fleche else R.drawable.ic_trajet) { Moteur.basculerApercu()
                message(when (Moteur.vue) { 1 -> "Aperçu jusqu'à ${Moteur.etat?.prochain?.nom?.ifBlank { null } ?: "la prochaine étape"}"; 2 -> "Aperçu du trajet complet"; else -> "Suivi" }) })
            .addAction(bouton(if (Moteur.orient == "2d") R.drawable.ic_boussole_2d else R.drawable.ic_boussole) {
                Moteur.orient = if (Moteur.orient == "2d") "3d" else "2d"; carte.recentrer()
                message(if (Moteur.orient == "2d") "Suivi 2D : nord en haut" else "Suivi 3D : cap en haut"); invalidate() }).build())
            .setPanModeListener { deplacement = it; if (!it) carte.recentrer(); invalidate() }
        infos(e)?.let { b.setNavigationInfo(it) }
        if (e != null && !e.arrive) b.setDestinationTravelEstimate(Modeles.arrivee(e, carContext.carAppApiLevel, carContext))
        return b.build()
    }
    companion object {
        private const val ALERTE = 1
        private const val OCCUPEE = 2
        private const val MANQUEE = 3
        /** Bandeau de manœuvre, le même pour les deux écrans. */
        fun infos(e: Etat?): NavigationTemplate.NavigationInfo? {
            if (e == null) return null
            if (Moteur.calcul) return RoutingInfo.Builder().setLoading(true).build()
            if (e.arrive) return MessageInfo.Builder("Vous êtes arrivé").setText(e.prochain.nom.ifEmpty { "Destination" }).build()
            // à la borne : disponibilité de ses points rapides sous le nom, éclair coloré (libres / total, âge du statut)
            Moteur.guidage?.aLaBorne?.let { a -> val d = Moteur.borneDe(a)?.dispo(3..4)?.takeIf { it.total > 0 }
                val m = MessageInfo.Builder("Recharge jusqu'à ${a.socVise} %").setText(if (d == null) a.nom else "${a.nom} · ${d.texte}" + if (d.etat != "none") " · ${Phrases.ilYa(Moteur.borneDe(a)?.age ?: 0)}" else "")
                return m.build() }
            if (e.perdu != null) return MessageInfo.Builder(if (e.perdu == "off") "Hors du tracé" else "Mauvais sens").setText("Tracé à ${Phrases.distanceDite(e.ecart)}").build()
            val x = e.consigne ?: return null
            return RoutingInfo.Builder().setCurrentStep(Modeles.etape(x, e), Modeles.distance(e.distance)).apply { e.suivante?.let { setNextStep(Modeles.etape(it, e)) } }.build()
        }
    }
}

/** Bornes autour de la voiture, ou sur le trajet ; [remplace] : la borne choisie prend la place de cette recharge. */
class BornesEcran(car: CarContext, carte: EcranCarte, private val trajet: Boolean, private val remplace: Arret? = null) : EcranBase(car, carte) {
    private var bornes: List<BorneTrajet>? = null; private var erreur: String? = null; private var filtre: FiltreBornes? = null; private var n = 0
    init { lifecycle.addObserver(object : DefaultLifecycleObserver {
        // rechargée au retour de l'écran des filtres
        override fun onStart(owner: LifecycleOwner) { if (filtre != Moteur.filtre) charger() }
        override fun onDestroy(owner: LifecycleOwner) { if (!trajet && Moteur.variantes.isEmpty()) Moteur.montrerBornes(emptyList()) }
    }) }
    private fun charger() {
        filtre = Moteur.filtre; bornes = null; val m = ++n
        val fini = { r: Result<List<BorneTrajet>> -> if (m == n) { bornes = r.getOrNull(); erreur = r.exceptionOrNull()?.let { "Bornes indisponibles : vérifiez la connexion." }; if (!trajet) Moteur.montrerBornes(bornes.orEmpty().map { it.borne }); invalidate() } }
        if (trajet) Moteur.bornesSurTrajet(limiteListe, fini) else Moteur.bornesAutour(limiteListe, fini)
    }
    override fun onGetTemplate(): Template {
        val titre = if (remplace != null) "Remplacer la recharge" else if (trajet) "Bornes sur le trajet" else "Bornes autour de moi"
        val b = (bornes ?: if (erreur == null) return liste(titre, true, null, null) else emptyList()).filterNot { remplace != null && it.borne.lon == remplace.lon && it.borne.lat == remplace.lat }
        val l = ItemList.Builder().setNoItemsMessage(erreur ?: "Aucune borne avec ces filtres : ${Moteur.filtre.texte}."); val ici = Moteur.guidage?.s ?: 0.0
        val plan = Moteur.plan.let { p -> if (remplace != null) p?.sans(remplace) else p }        // batterie sans la recharge à remplacer
        b.forEach { x -> val q = x.borne
            // libres / total des points de la puissance voulue (rapides d'une station rapide, ou filtre de puissance) ;
            // l'éclair coloré de la ligne dit libre, occupée ou inconnue
            val d = q.dispo(q.classes(Moteur.filtre.vitesse)); val dispo = d.texte.ifEmpty { "${q.points} points" }
            l.addItem(Row.Builder().setTitle((if (x.preferee) "★ " else "") + q.titre).addText(avecDistance(if (trajet) x.d - ici else x.d, (if (trajet) "· ${x.detour} " else "") + "· ${Phrases.rond(q.kw)} kW"))
                .addText(if (trajet) "${Modeles.pct(plan?.socA(x.d, x.hors) ?: Moteur.soc)} à l'arrivée · $dispo" else dispo + q.adresse.ifEmpty { q.reseaux.joinToString(" · ") }.let { if (it.isEmpty()) "" else " · $it" })
                .setImage(icone(R.drawable.ic_eclair, when (d.etat) { "free" -> CarColor.GREEN; "busy" -> CarColor.RED; else -> CarColor.DEFAULT }), Row.IMAGE_TYPE_ICON)
                .setOnClickListener { choisir(x) }.build()) }
        val f = if (placePourListe) ActionStrip.Builder().addAction(bouton(R.drawable.ic_filtre) { screenManager.push(FiltresEcran(carContext, carte)) }).build() else null
        return liste(titre, true, f, l.build())
    }
    private fun choisir(x: BorneTrajet) {
        if (!trajet) return screenManager.push(ApercuEcran(carContext, carte, x.borne.titre, listOf(Arret(x.borne.titre, x.borne.lon, x.borne.lat))))
        if (remplace != null) Moteur.remplacerBorne(remplace, x) { e -> message(e ?: "Recharge remplacée : ${x.borne.titre}") }
        else Moteur.ajouterBorne(x) { e -> message(e ?: "Recharge ajoutée : ${x.borne.titre}") }
        screenManager.popTo(if (Moteur.guidage != null) "guidage" else "apercu")
    }
}

/** Arrêts du trajet, avant le départ ou en route : heure, batterie à l'arrivée et au départ, durée de chaque recharge. */
class ArretsEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    private var cle = ""
    init { suivreMoteur() }
    // seulement quand la liste change : une liste redessinée à chaque position serait refusée par Android Auto
    override fun etatChange() { if (signature() != cle) invalidate() }
    private fun signature() = "${Moteur.calcul}" + Moteur.plan?.arrets?.joinToString { "${it.nom}${it.socVise}${if (it.recharge) Moteur.borneDe(it)?.dispo(3..4)?.texte else ""}" }
    override fun onGetTemplate(): Template {
        cle = signature(); val titre = "Arrêts du trajet"; val elec = Moteur.electrique
        val plan = Moteur.plan
        if (Moteur.calcul || plan == null) return liste(titre, true, null, null)
        val l = ItemList.Builder().setNoItemsMessage("Aucun arrêt.")
        val ajout = placePourListe
        if (ajout) l.addItem(Row.Builder().setTitle("Ajouter une étape").addText("Adresse, ville, lieu").setImage(icone(R.drawable.ic_recherche, CarColor.DEFAULT), Row.IMAGE_TYPE_ICON).setBrowsable(true)
            .setOnClickListener { screenManager.push(RechercheEcran(carContext, carte, "", ajout = true)) }.build())
        if (ajout && elec) l.addItem(Row.Builder().setTitle("Ajouter une recharge").setImage(icone(R.drawable.ic_plus, CarColor.DEFAULT), Row.IMAGE_TYPE_ICON).setBrowsable(true)
            .setOnClickListener { screenManager.push(BornesEcran(carContext, carte, true)) }.build())
        if (elec) l.addItem(Row.Builder().setTitle("Batterie actuelle").addText(Modeles.pct(Moteur.soc) + if (Moteur.socVoiture) " · donnée par la voiture" else " · toucher pour régler").setImage(icone(R.drawable.ic_batterie, CarColor.DEFAULT), Row.IMAGE_TYPE_ICON)
            .setBrowsable(true).setOnClickListener { screenManager.push(BatterieEcran(carContext, carte)) }.build())
        // liste trop longue pour la voiture : les premiers arrêts, et toujours l'arrivée
        // titre : résumé de l'arrivée (heure, distance totale, batterie, nombre de recharges)
        val der = plan.etapes.lastOrNull(); val nr = plan.etapes.count { it.arret.recharge }
        val titreR = if (der == null) titre else "Arrivée ${heure(der.t)} · ${Phrases.km(der.d)}" + (if (elec) " · ${Modeles.pct(der.soc)}" else "") +
            if (nr > 0) " · $nr recharge${if (nr > 1) "s" else ""}" else ""
        val place = limiteListe - (if (elec) 1 else 0) - (if (ajout) 1 else 0) - if (ajout && elec) 1 else 0
        val etapes = if (plan.etapes.size <= place) plan.etapes else plan.etapes.take(place - 1) + plan.etapes.last()
        etapes.forEach { p -> val a = p.arret
            // distance depuis l'étape précédente, puis depuis la position entre parenthèses : en fin de ligne, discrètes
            val avant = plan.etapes.getOrNull(plan.etapes.indexOf(p) - 1)?.d ?: 0.0
            val km = "+${Phrases.km(p.d - avant)} (${Phrases.km(p.d)})"
            val d = if (a.recharge) Moteur.borneDe(a)?.dispo(3..4)?.takeIf { it.total > 0 } else null
            val b = Row.Builder().setTitle(a.nom.ifBlank { "Étape" } + " · ${heure(p.t)}")
                .setImage(icone(if (a.recharge) R.drawable.ic_eclair else R.drawable.ic_arrets, when { !a.recharge -> CarColor.DEFAULT; d?.etat == "busy" -> CarColor.RED; d?.etat == "free" || d == null -> CarColor.GREEN; else -> CarColor.DEFAULT }), Row.IMAGE_TYPE_ICON)
            b.addText(listOfNotNull(if (elec) resume(p) else null, d?.texte, km).joinToString(" · "))
            if (!a.final) b.setBrowsable(true).setOnClickListener { screenManager.push(ArretEcran(carContext, carte, a)) }
            l.addItem(b.build()) }
        return liste(titreR, true, null, l.build())
    }
    companion object {
        fun resume(p: Prevision) = if (p.arret.recharge) "${Modeles.pct(p.soc)} → ${Modeles.pct(p.socDepart)}" + (if (p.minutes > 0) " · ${p.minutes} min de charge" else " · recharge inutile") else "${Modeles.pct(p.soc)} à l'arrivée"
    }
}

/** Fiche courte avec deux boutons, plus − et + en haut : ce modèle est accepté en dernier écran, contrairement à une liste. */
abstract class FicheEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    @Suppress("DEPRECATION")
    protected fun fiche(titre: String, lignes: List<Pair<String, String>>, actions: List<Action>, pas: ((Int) -> Unit)?): Template {
        val p = Pane.Builder(); lignes.forEach { (t, d) -> p.addRow(Row.Builder().setTitle(t).addText(d).build()) }; actions.forEach { p.addAction(it) }
        val b = PaneTemplate.Builder(p.build()).setTitle(titre).setHeaderAction(Action.BACK)
        if (pas != null) b.setActionStrip(ActionStrip.Builder().addAction(bouton(R.drawable.ic_moins) { pas(-1) }).addAction(bouton(R.drawable.ic_plus) { pas(1) }).build())
        return b.build()
    }
}

/** Un arrêt : niveau visé et remplacement s'il s'agit d'une recharge, et retrait. */
class ArretEcran(car: CarContext, carte: EcranCarte, private val arret: Arret) : FicheEcran(car, carte) {
    override fun onGetTemplate(): Template {
        val titre = arret.nom.ifBlank { "Étape" }
        val p = Moteur.plan?.etapes?.find { Arrets.meme(it.arret, arret) } ?: return fiche(titre, listOf("Arrêt" to "Déjà passé"), emptyList(), null)
        val lignes = mutableListOf("Arrivée prévue" to heure(p.t) + if (Moteur.electrique) " · ${ArretsEcran.resume(p)}" else "")
        if (arret.recharge) Moteur.borneDe(arret)?.let { b -> val d = b.dispo(3..4).takeIf { it.total > 0 } ?: b.dispo(1..4)
            if (d.total > 0) lignes += "Points rapides libres" to (d.texte + if (d.etat != "none") " · ${Phrases.ilYa(b.age)}" else " · pas de données")
            val l = b.dispo(1..2); if (b.rapide && l.total > 0) lignes += "Points lents libres" to l.texte }
        if (arret.recharge) lignes += "Niveau visé" to "${p.arret.socVise} % · boutons − et + en haut"
        val retirer = Action.Builder().setTitle("Retirer").setIcon(icone(R.drawable.ic_retirer)).setOnClickListener {
            Moteur.retirer(arret) { e -> message(e ?: "Arrêt retiré : $titre") }
            screenManager.popTo(if (Moteur.guidage != null) "guidage" else "apercu") }.build()
        // la liste des bornes s'ouvre depuis le guidage ou l'aperçu : Android Auto limite le nombre d'écrans empilés
        val remplacer = if (!arret.recharge) null else Action.Builder().setTitle("Remplacer").setIcon(icone(R.drawable.ic_eclair)).setOnClickListener {
            screenManager.popTo(if (Moteur.guidage != null) "guidage" else "apercu"); screenManager.push(BornesEcran(carContext, carte, true, arret)) }.build()
        return fiche(titre, lignes, listOfNotNull(remplacer, retirer), if (!arret.recharge) null else { d -> Moteur.viser(arret, p.arret.socVise + 5 * d); invalidate() })
    }
}

class BatterieEcran(car: CarContext, carte: EcranCarte) : FicheEcran(car, carte) {
    private fun regler(d: Int) { Moteur.fixerBatterie(Phrases.rond(Moteur.soc).toDouble() + d); invalidate() }
    override fun onGetTemplate(): Template = if (Moteur.socVoiture) fiche("Batterie", listOf("Niveau actuel" to "${Modeles.pct(Moteur.soc)} · donné par la voiture"), emptyList(), null)
        else fiche("Batterie", listOf("Niveau actuel" to Modeles.pct(Moteur.soc), "Réglage fin" to "Boutons − et + en haut : 1 % à la fois"),
            listOf(Action.Builder().setTitle("− 5 %").setOnClickListener { regler(-5) }.build(), Action.Builder().setTitle("+ 5 %").setOnClickListener { regler(5) }.build()), ::regler)
}

/** Filtres de bornes : ceux du téléphone, une sélection « Mes réseaux », ou aucun. */
class FiltresEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    override fun onGetTemplate(): Template {
        val r = Moteur.reglages; val l = ItemList.Builder(); val choix = ArrayList<String>()
        fun ligne(cle: String, titre: String, f: FiltreBornes) { choix += cle; l.addItem(Row.Builder().setTitle(titre).addText(f.texte).build()) }
        ligne("", "Filtres du téléphone", r.filtre)
        r.selections.take(limiteListe - 2).forEach { ligne(it.nom, it.nom, r.filtre.copy(reseaux = it.reseaux, exclure = it.exclure)) }
        ligne("*", "Aucun filtre", FiltreBornes())
        l.setOnSelectedListener { Moteur.choixFiltre = choix[it]; screenManager.pop() }.setSelectedIndex(choix.indexOf(Moteur.choixFiltre).coerceAtLeast(0))
        return liste("Filtres des bornes", true, null, l.build())
    }
}

/** Fond de carte, jour ou nuit, bornes sur la carte. Le combiné garde le fond choisi, toujours en version nuit. */
/**
 * Réglages de la voiture (bouton de l'accueil). Chaque réglage reprend celui du téléphone tant qu'il n'a pas été changé
 * ici ; changé ensuite sur le téléphone, c'est celui du téléphone qui l'emporte.
 */
class ReglagesEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    override fun onGetTemplate(): Template {
        val l = ItemList.Builder()
        fun choix(titre: String, valeurs: List<Pair<String, String>>, actuel: String, f: (String) -> Unit) { val k = valeurs.indexOfFirst { it.first == actuel }
            l.addItem(Row.Builder().setTitle(titre).addText(valeurs.getOrElse(k) { valeurs[0] }.second + " · toucher pour changer").setOnClickListener { f(valeurs[(k + 1) % valeurs.size].first); invalidate() }.build()) }
        fun sous(titre: String, detail: String, e: () -> Screen) = l.addItem(Row.Builder().setTitle(titre).addText(detail).setBrowsable(true).setOnClickListener { screenManager.push(e()) }.build())
        choix("Mode", listOf("nav" to "Guidage", "ev" to "Électrique"), if (Moteur.electrique) "ev" else "nav") { Moteur.electrique = it == "ev" }
        sous("Options du trajet", OptionsEcran.resume()) { OptionsEcran(carContext, carte) }
        if (Moteur.electrique) sous("Véhicule", "${Moteur.vehicule.nom} · ${Phrases.rond(Moteur.temperature)} °C") { VehiculeEcran(carContext, carte) }
        // changer la voix la fait entendre : on vérifie tout de suite que les annonces sortent dans la voiture
        choix("Voix", listOf("tout" to "Toutes les annonces", "alertes" to "Alertes seulement", "muet" to "Coupée"), Moteur.voix.mode) {
            Moteur.regleVoix(it)
            if (it != "muet") Moteur.voix.essayer(if (it == "tout") "Toutes les annonces" else "Alertes seulement")?.let(::message) }
        sous("Affichage", "Carte, info trafic, vigilance${if (Moteur.electrique) ", bornes" else ""}") { AffichageEcran(carContext, carte) }
        if (Moteur.reglesDansLaVoiture) l.addItem(Row.Builder().setTitle("Reprendre les réglages du téléphone").addText("Oublie ce qui a été changé dans la voiture")
            .setOnClickListener { Moteur.reglagesDuTelephone(); invalidate() }.build())
        return liste("Réglages", true, null, l.build())
    }
}

/** Options du trajet : appliquées au prochain calcul (l'aperçu en cours est recalculé, pas un guidage en cours). */
class OptionsEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    companion object {
        private val EVITER = listOf("tolls" to "Péages")
        fun resume(): String { val o = Moteur.options
            val e = EVITER.filter { it.first in o.eviter }.map { it.second.lowercase() }
            return listOfNotNull(if (e.isNotEmpty()) "Sans " + e.joinToString(", ") else null, if (o.vmax > 0) "${o.vmax} km/h au plus" else null).joinToString(" · ").ifEmpty { "Aucune restriction" } }
    }
    override fun onGetTemplate(): Template {
        val l = ItemList.Builder(); val o = Moteur.options
        for ((k, nom) in EVITER) l.addItem(Row.Builder().setTitle(nom).addText((if (k in o.eviter) "Évités" else "Autorisés") + " · toucher pour changer")
            .setOnClickListener { Moteur.eviter(k, k !in Moteur.options.eviter); invalidate() }.build())
        val v = listOf(0, 120, 110, 100, 90); val i = v.indexOf(o.vmax).coerceAtLeast(0)
        l.addItem(Row.Builder().setTitle("Vitesse maximale").addText((if (o.vmax > 0) "${o.vmax} km/h" else "Libre") + " · toucher pour changer")
            .setOnClickListener { Moteur.vmax = v[(i + 1) % v.size]; invalidate() }.build())
        if (Moteur.guidage != null) l.addItem(Row.Builder().setTitle("Guidage en cours").addText("Les options s'appliqueront au prochain recalcul").build())
        return liste("Options du trajet", true, null, l.build())
    }
}

/** Véhicule utilisé pour les prévisions de batterie, et température extérieure. */
class VehiculeEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    override fun onGetTemplate(): Template {
        val l = ItemList.Builder(); val t = Phrases.rond(Moteur.temperature)
        val temps = listOf(-10, -5, 0, 5, 10, 15, 20, 25, 30, 35); val k = temps.indexOfFirst { it >= t }.let { if (it < 0) temps.size - 1 else it }
        l.addItem(Row.Builder().setTitle("Température extérieure").addText("$t °C · toucher pour changer")
            .setOnClickListener { Moteur.temperature = temps[(k + 1) % temps.size].toDouble(); invalidate() }.build())
        Moteur.reglages.vehicules.take(limiteListe - 1).forEach { (id, nom) ->
            l.addItem(Row.Builder().setTitle(nom).addText(if (id == Moteur.vehiculeId) "Choisi" else "Toucher pour le choisir")
                .setOnClickListener { Moteur.vehiculeId = id; invalidate() }.build()) }
        if (Moteur.reglages.vehicules.isEmpty()) l.addItem(Row.Builder().setTitle(Moteur.vehicule.nom).addText("Ajoutez vos véhicules sur le téléphone").build())
        return liste("Véhicule", true, null, l.build())
    }
}

class AffichageEcran(car: CarContext, carte: EcranCarte) : EcranBase(car, carte) {
    override fun onGetTemplate(): Template {
        val l = ItemList.Builder()
        fun choix(titre: String, valeurs: List<Pair<String, String>>, actuel: String, f: (String) -> Unit) { val k = valeurs.indexOfFirst { it.first == actuel }
            l.addItem(Row.Builder().setTitle(titre).addText(valeurs.getOrElse(k) { valeurs[0] }.second + " · toucher pour changer").setOnClickListener { f(valeurs[(k + 1) % valeurs.size].first); invalidate() }.build()) }
        choix("Fond de carte", listOf("" to "Standard", "-carto" to "Carto", "liberty" to "Liberty"), Moteur.fondCarte) { Moteur.fondCarte = it }
        choix("Mode", listOf("auto" to "Auto", "day" to "Jour", "night" to "Nuit"), Moteur.theme) { Moteur.theme = it }
        choix("Info trafic", listOf("oui" to "Affichée", "non" to "Masquée"), if (Moteur.traficAffiche) "oui" else "non") { Moteur.traficAffiche = it == "oui" }
        choix("Zones de vigilance", listOf("oui" to "Affichées", "non" to "Masquées"), if (Moteur.vigilAffichee) "oui" else "non") { Moteur.vigilAffichee = it == "oui" }
        if (Moteur.electrique) choix("Bornes sur la carte", listOf("oui" to "Affichées", "non" to "Masquées"), if (Moteur.bornesSurCarte) "oui" else "non") { Moteur.bornesSurCarte = it == "oui" }
        if (Moteur.electrique) l.addItem(Row.Builder().setTitle("Filtres des bornes").addText(Moteur.filtre.texte).setBrowsable(true).setOnClickListener { screenManager.push(FiltresEcran(carContext, carte)) }.build())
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
        val b = NavigationTemplate.Builder().setActionStrip(ActionStrip.Builder().addAction(Action.APP_ICON).build()).setBackgroundColor(Modeles.bandeau(Moteur.etat))
        val e = Moteur.etat
        GuidageEcran.infos(e)?.let { b.setNavigationInfo(it) }
        if (e != null && !e.arrive) b.setDestinationTravelEstimate(Modeles.arrivee(e, carContext.carAppApiLevel, apercu = false))   // combiné : toujours la prochaine étape
        return b.build()
    }
}
