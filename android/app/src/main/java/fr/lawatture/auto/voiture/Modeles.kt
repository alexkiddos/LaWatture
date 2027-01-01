package fr.lawatture.auto.voiture

import androidx.car.app.CarContext
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.Maneuver
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.core.graphics.drawable.IconCompat
import fr.lawatture.auto.Moteur
import fr.lawatture.auto.R
import fr.lawatture.auto.coeur.Arret
import fr.lawatture.auto.coeur.Consigne
import fr.lawatture.auto.coeur.Etat
import fr.lawatture.auto.coeur.Phrases
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.max

/** Traduction de l'état du guidage dans les objets d'Android Auto, pour l'écran central comme pour le combiné. */
object Modeles {
    /** Bleu nuit du bandeau de manœuvre du site. */
    val BANDEAU: CarColor = CarColor.createCustom(0xFF143A7B.toInt(), 0xFF143A7B.toInt())
    /** Vert des manœuvres d'un détour (recharge, étape hors de la trace principale), comme sur le téléphone. */
    val BANDEAU_DETOUR: CarColor = CarColor.createCustom(0xFF17713C.toInt(), 0xFF17713C.toInt())
    fun bandeau(e: Etat?) = if (e?.detour == true) BANDEAU_DETOUR else BANDEAU

    fun distance(m: Double): Distance = when {
        m >= 10000 -> Distance.create(Phrases.rond(m / 1000).toDouble(), Distance.UNIT_KILOMETERS)
        m >= 1000 -> Distance.create(Phrases.rond(m / 100) / 10.0, Distance.UNIT_KILOMETERS_P1)
        m >= 300 -> Distance.create(Phrases.rond(m / 50) * 50.0, Distance.UNIT_METERS)
        else -> Distance.create(Phrases.rond(m / 10) * 10.0, Distance.UNIT_METERS)
    }
    fun duree(s: Double): String { val m = max(1, Phrases.rond(s / 60)); return if (m < 60) "$m min" else "${m / 60} h ${(m % 60).toString().padStart(2, '0')}" }
    fun pct(p: Double): String { val r = Phrases.rond(p); return (if (r < 0) "−${-r}" else "$r") + " %" }

    /** Type normalisé de la manœuvre : c'est lui que dessinent les combinés sans carte et les affichages tête haute. */
    fun type(x: Consigne): Int = when (x.genre) {
        "flag", "stop" -> Maneuver.TYPE_DESTINATION
        "roundabout" -> if (x.sortie > 0) Maneuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW_WITH_ANGLE else Maneuver.TYPE_ROUNDABOUT_ENTER_CCW
        "keep-right" -> Maneuver.TYPE_KEEP_RIGHT
        "keep-left" -> Maneuver.TYPE_KEEP_LEFT
        "uturn" -> if (x.sign == 8 || x.delta > 0) Maneuver.TYPE_U_TURN_RIGHT else Maneuver.TYPE_U_TURN_LEFT
        "slight-right" -> Maneuver.TYPE_TURN_SLIGHT_RIGHT
        "slight-left" -> Maneuver.TYPE_TURN_SLIGHT_LEFT
        "turn-right" -> Maneuver.TYPE_TURN_NORMAL_RIGHT
        "turn-left" -> Maneuver.TYPE_TURN_NORMAL_LEFT
        "follow-right" -> if (x.delta < 60) Maneuver.TYPE_TURN_SLIGHT_RIGHT else Maneuver.TYPE_TURN_NORMAL_RIGHT
        "follow-left" -> if (x.delta > -60) Maneuver.TYPE_TURN_SLIGHT_LEFT else Maneuver.TYPE_TURN_NORMAL_LEFT
        "sharp-right" -> Maneuver.TYPE_TURN_SHARP_RIGHT
        "sharp-left" -> Maneuver.TYPE_TURN_SHARP_LEFT
        else -> Maneuver.TYPE_STRAIGHT
    }
    /** Rond-point pris dans le sens inverse des aiguilles d'une montre : 90° = à droite, 180° = en face, 270° = à gauche. */
    fun angleSortie(x: Consigne) = Phrases.rond(180 - x.delta).coerceIn(1, 360)

    private fun manoeuvre(x: Consigne): Maneuver {
        val b = Maneuver.Builder(type(x)).setIcon(CarIcon.Builder(IconCompat.createWithBitmap(Picto.bitmap(x, 128))).build())
        if (x.genre == "roundabout" && x.sortie > 0) b.setRoundaboutExitNumber(x.sortie).setRoundaboutExitAngle(angleSortie(x))
        return b.build()
    }
    fun etape(x: Consigne, e: Etat?): Step {
        val nom = if (x.sign == 4 || x.sign == 5) e?.prochain?.nom.orEmpty() else ""
        val texte = nom.ifEmpty { Phrases.route(x) }.ifEmpty { Phrases.majuscule(Phrases.phrase(x)) }
        // sortie vers un détour : son but ; sinon la direction des panneaux ; versions plus courtes si la place manque
        val but = if (x.sign == 4 || x.sign == 5) "" else if (x.vers.isNotEmpty()) "Sortie vers ${x.vers}" else x.dir
        val cue = CarText.Builder(if (but.isEmpty()) texte else if (Phrases.route(x).isEmpty()) but else "$texte · $but")
        if (x.num.isNotEmpty()) {                                           // le numéro de sortie reste dans toutes les versions
            if (but.isNotEmpty()) { cue.addVariant("Sortie ${x.num} · $but"); cue.addVariant("Sortie ${x.num} · ${but.split(',')[0]}") }
            cue.addVariant("Sortie ${x.num}")
        } else if (but.isNotEmpty()) { cue.addVariant(but); cue.addVariant(texte) }
        val b = Step.Builder(cue.build()).setManeuver(manoeuvre(x))
        Phrases.route(x).let { if (it.isNotEmpty()) b.setRoad(it) }
        return b.build()
    }
    private fun estime(m: Double, s: Double) = TravelEstimate.Builder(distance(m), ZonedDateTime.now().plusSeconds(s.toLong())).setRemainingTime(Duration.ofSeconds(s.toLong()))

    private val HEURE: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    /** Temps jusqu'à l'arrivée finale, recharges comprises (mêmes prévisions que l'écran « Arrêts »). */
    private fun tempsFinal(e: Etat) = Moteur.plan?.etapes?.lastOrNull()?.t ?: e.arriveeT
    private fun nomDe(a: Arret) = a.nom.ifBlank { if (a.final) "Arrivée" else "Étape" }

    /**
     * Tuile du bas, lisible en conduite. En suivi et en aperçu de l'étape : la prochaine étape (recharge, étape ou arrivée),
     * avec heure, temps et distance jusqu'à elle, son nom, et l'heure d'arrivée finale quand ce n'est pas encore l'arrivée
     * (« Creully · arrivée 00:06 »), comme le panneau du site. En aperçu du trajet complet : l'arrivée finale.
     * En mode Électrique, la batterie prévue, et pour une recharge la disponibilité de ses points rapides (« 2/6 ») avec un
     * éclair coloré. Texte sur les hôtes de niveau 5 et plus ; la voiture prend une version plus courte si la place manque.
     */
    fun arrivee(e: Etat, niveau: Int, ctx: CarContext? = null, apercu: Boolean = true): TravelEstimate {
        val fin = Moteur.arriveeFinale
        val toutLeTrajet = apercu && Moteur.vue == 2 && fin != null && !e.prochain.final
        val a = if (toutLeTrajet) fin!! else e.prochain
        val dist = if (toutLeTrajet) e.arriveeD else e.prochainD
        val b = estime(dist, if (toutLeTrajet) tempsFinal(e) else e.prochainT)
        if (niveau < 5) return b.build()
        val infos = ArrayList<String>()
        var d: fr.lawatture.auto.coeur.Dispo? = null; var p = 100.0
        if (Moteur.electrique) {
            p = Moteur.socA(e.s + dist); infos += pct(p)
            d = if (a.recharge) Moteur.borneDe(a)?.dispo(3..4)?.takeIf { it.total > 0 } else null
            d?.let { infos += it.texte }
        }
        val suite = if (!a.final && fin != null) "arrivée ${ZonedDateTime.now().plusSeconds(tempsFinal(e).toLong()).format(HEURE)}" else null
        val nom = nomDe(a); val info = infos.joinToString(" · ")
        val variantes = listOfNotNull(
            listOfNotNull(nom, info.ifEmpty { null }, suite).joinToString(" · "),
            listOfNotNull(nom, info.ifEmpty { null }).joinToString(" · "),
            info.ifEmpty { nom })
            .distinct()
        val t = CarText.Builder(variantes[0]); variantes.drop(1).forEach { t.addVariant(it) }
        b.setTripText(t.build())
        if (d != null && ctx != null) runCatching {
            b.setTripIcon(CarIcon.Builder(IconCompat.createWithResource(ctx, R.drawable.ic_eclair))
                .setTint(when (d.etat) { "free" -> CarColor.GREEN; "busy" -> CarColor.RED; else -> CarColor.DEFAULT }).build())
        }
        if (Moteur.electrique && p < 5) b.setRemainingDistanceColor(CarColor.RED)
        return b.build()
    }

    fun trajet(e: Etat, calcul: Boolean): Trip {
        val b = Trip.Builder()
        // prochaine étape puis arrivée finale : le tableau de bord et le combiné voient tout le reste du trajet
        b.addDestination(Destination.Builder().setName(nomDe(e.prochain)).build(), estime(e.prochainD, e.prochainT).build())
        Moteur.arriveeFinale?.takeIf { !e.prochain.final }?.let { f ->
            b.addDestination(Destination.Builder().setName(nomDe(f)).build(), estime(e.arriveeD, tempsFinal(e)).build()) }
        if (e.route.isNotEmpty()) b.setCurrentRoad(e.route)
        val x = e.consigne
        if (calcul || x == null || e.perdu != null) return b.setLoading(calcul || e.perdu != null).build()
        val r = Moteur.guidage?.trace
        fun temps(c: Consigne) = if (r == null) 0.0 else max(0.0, r.tcum[c.a] - r.pointA(e.s).t)
        b.addStep(etape(x, e), estime(e.distance, temps(x)).build())
        e.suivante?.let { b.addStep(etape(it, e), estime(it.d - e.s, temps(it)).build()) }
        return b.build()
    }
}
