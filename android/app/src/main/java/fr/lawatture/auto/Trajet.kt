package fr.lawatture.auto

import android.util.Log
import androidx.car.app.CarContext
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import fr.lawatture.auto.voiture.Modeles

/**
 * Lien avec l'ordinateur de bord : annonce à la voiture qu'un guidage est en cours et lui envoie la prochaine manœuvre.
 * C'est ce qu'affichent les combinés qui n'acceptent pas de carte, et les affichages tête haute.
 * C'est aussi navigationStarted() qui donne à l'appli l'écran du combiné.
 */
object Trajet : Moteur.Ecouteur {
    private class Lien(val ctx: CarContext, val combine: Boolean)
    private val liens = ArrayList<Lien>()
    private var actif: Lien? = null

    fun attacher(ctx: CarContext, combine: Boolean) {
        liens += Lien(ctx, combine); Moteur.abonner(this); log("attacher ${nom(combine)}, guidage=${Moteur.guidage != null}")
        val nm = ctx.getCarService(NavigationManager::class.java)
        nm.setNavigationManagerCallback(object : NavigationManagerCallback {
            // une autre appli prend le guidage
            override fun onStopNavigation() { log("onStopNavigation (${nom(combine)})"); Moteur.arreter(); finSignalee(nm) }
            override fun onAutoDriveEnabled() { log("onAutoDriveEnabled"); Moteur.simuler() }
        })
        if (Moteur.guidage != null) debut()
    }
    fun detacher(ctx: CarContext) {
        val l = liens.find { it.ctx === ctx } ?: return
        liens -= l; log("detacher ${nom(l.combine)}, actif=${actif === l}")
        if (actif === l) { terminer(l); actif = null; if (Moteur.guidage != null) debut() }      // l'autre écran prend le relais
        runCatching { ctx.getCarService(NavigationManager::class.java).clearNavigationManagerCallback() }
        if (liens.isEmpty()) Moteur.desabonner(this)
    }
    /** Le lien de l'écran central de préférence, celui du combiné s'il est seul. */
    fun debut() {
        val l = liens.find { !it.combine } ?: liens.firstOrNull() ?: return
        if (actif === l) return
        actif?.let(::terminer); actif = l
        log("navigationStarted (${nom(l.combine)})")
        runCatching { l.ctx.getCarService(NavigationManager::class.java).navigationStarted() }.onFailure { actif = null; Log.w(TAG, "navigationStarted refusé", it) }
        etatChange()
    }
    fun fin() { actif?.let(::terminer); actif = null }
    private fun terminer(l: Lien) { log("navigationEnded (${nom(l.combine)})"); runCatching { l.ctx.getCarService(NavigationManager::class.java).navigationEnded() } }

    /**
     * Guidage arrêté par l'hôte (onStopNavigation) : la bibliothèque Car App se croit déjà arrêtée et son navigationEnded()
     * ne transmet rien. Android Auto, qui ne reçoit jamais la fin, garde alors le dernier trajet en bandeau sur nos écrans
     * (« 210 m · Boulevard de la Saline », figé). On transmet la fin quand même, en rétablissant l'état de la bibliothèque
     * le temps de l'appel. Sans effet sur le guidage de l'autre appli (vérifié avec Google Maps sur le DHU).
     */
    private fun finSignalee(nm: NavigationManager) {
        runCatching {
            NavigationManager::class.java.getDeclaredField("mIsNavigating").apply { isAccessible = true }.setBoolean(nm, true)
            nm.navigationEnded(); log("navigationEnded transmis après onStopNavigation")
        }.onFailure { Log.w(TAG, "navigationEnded après onStopNavigation impossible", it) }
    }

    private const val TAG = "LaWatture"
    /** Journal des échanges avec l'hôte : adb logcat -s LaWatture */
    private fun log(t: String) { Log.d(TAG, "Trajet : $t") }
    private fun nom(combine: Boolean) = if (combine) "combiné" else "central"

    override fun etatChange() {
        val l = actif ?: return; val e = Moteur.etat ?: return
        runCatching { l.ctx.getCarService(NavigationManager::class.java).updateTrip(Modeles.trajet(e, Moteur.calcul)) }.onFailure { Log.w(TAG, "updateTrip refusé", it) }
        ServiceGuidage.actualiser(e)
    }
}
