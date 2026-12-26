package fr.lawatture.auto.voiture

import android.annotation.SuppressLint
import android.app.Presentation
import android.graphics.Color
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.util.Log
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import fr.lawatture.auto.Moteur
import fr.lawatture.auto.Pages
import fr.lawatture.auto.coeur.Phrases
import fr.lawatture.auto.coeur.Position
import fr.lawatture.auto.coeur.SurTrajet
import fr.lawatture.auto.coeur.Trace
import fr.lawatture.auto.carte.CarteNative
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.MapLibreMapOptions
import android.widget.FrameLayout
import kotlin.math.max
import org.json.JSONArray
import org.json.JSONObject

/**
 * La carte d'un écran de la voiture. Android Auto prête une surface vide ; on y branche un écran virtuel, dans lequel
 * une page web (assets/auto/carte.html) dessine la carte avec les styles et le moteur du site.
 * Un exemplaire par écran : central et combiné.
 */
class EcranCarte(private val car: CarContext, private val combine: Boolean, vie: Lifecycle) : SurfaceCallback, DefaultLifecycleObserver, Moteur.Ecouteur {
    private var virtuel: VirtualDisplay? = null
    private var fenetre: Presentation? = null
    private var page: WebView? = null
    private var pret = false
    private var surface: SurfaceContainer? = null
    private var visible: Rect? = null
    private var traceEnvoye: Trace? = null
    // PROTOTYPE : carte native (MapLibre C++) au lieu de la page web ; « adb shell setprop debug.lawatture.web 1 » rend la page web
    private val natif = runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.lawatture.web") != "1" }.getOrDefault(true)
    private var vueNative: MapView? = null
    private var carteNative: CarteNative? = null

    init { vie.addObserver(this); car.getCarService(AppManager::class.java).setSurfaceCallback(this); Moteur.abonner(this) }
    /**
     * Processus recréé par Android avant que la voiture soit prête : la demande de surface faite à l'ouverture échoue
     * (« Could not retrieve host ») et l'écran resterait noir. Elle est refaite tant qu'aucune surface n'est arrivée.
     */
    override fun onStart(owner: LifecycleOwner) { if (surface == null) runCatching { car.getCarService(AppManager::class.java).setSurfaceCallback(this) } }
    override fun onDestroy(owner: LifecycleOwner) { Moteur.desabonner(this); fermer() }

    /**
     * Surface rendue (retour depuis une autre appli) : la page déjà chargée est rebranchée sur la nouvelle surface au
     * lieu d'être rechargée. Recharger, c'était environ 2 s de fond uni le temps que MapLibre relise style et tuiles,
     * et une caméra repartie de la vue de la France.
     */
    override fun onSurfaceAvailable(c: SurfaceContainer) {
        surface = c
        val v = virtuel; val s = c.surface
        if (v != null && s != null && c.width > 0 && c.height > 0) {
            v.resize(c.width, c.height, c.dpi); v.setSurface(s)
            pause(false); toutEnvoyer()                       // rien si la page n'a pas fini de charger : onPageFinished s'en chargera
            return
        }
        fermer(); ouvrir()
    }
    /** Surface reprise par l'hôte : l'écran virtuel et la page restent, débranchés et en pause, jusqu'au retour. */
    override fun onSurfaceDestroyed(c: SurfaceContainer) { runCatching { virtuel?.setSurface(null) }; surface = null; pause(true) }
    /** Autre appli à l'écran : la carte ne se dessine plus pour rien. Elle continue de recevoir les positions. */
    private fun pause(oui: Boolean) {
        carteNative?.let { it.pause(oui); if (oui) vueNative?.onPause() else vueNative?.onResume(); return }
        if (!pret) return                       // page en cours de chargement : onPageFinished s'en chargera
        js("LW.pause($oui)"); if (oui) page?.onPause() else page?.onResume()
    }
    override fun onVisibleAreaChanged(r: Rect) { visible = Rect(r); zone() }
    override fun onScroll(dx: Float, dy: Float) { if (combine) return; carteNative?.glisser(dx, dy) ?: js("LW.glisser($dx,$dy)") }
    override fun onFling(vx: Float, vy: Float) {}
    override fun onScale(x: Float, y: Float, f: Float) { if (combine) return; carteNative?.echelle(x, y, f) ?: js("LW.echelle($x,$y,$f)") }
    /** Boutons de la carte (écran central). */
    fun zoom(d: Int) { carteNative?.zoom(d) ?: js("LW.zoom($d)") }
    fun recentrer() { carteNative?.recentrer() ?: js("LW.recentrer()") }

    private fun ouvrir() {
        val c = surface ?: return; val s = c.surface ?: return
        if (c.width <= 0 || c.height <= 0) return
        val dm = car.getSystemService(DisplayManager::class.java) ?: return
        val v = dm.createVirtualDisplay(if (combine) "LaWatture-combine" else "LaWatture-central", c.width, c.height, c.dpi, s, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY) ?: return
        virtuel = v
        if (natif) { ouvrirNatif(v); return }
        val p = Presentation(car, v.display); val w = creerPage(p)
        p.setContentView(w)
        try { p.show() } catch (e: RuntimeException) { Log.e("LaWatture", "Carte impossible à afficher", e); fermer(); return }
        fenetre = p; page = w
        // dernière position et mode nuit dans l'adresse : si la page doit être rechargée, elle part déjà au bon endroit
        val ici = Moteur.derniere?.let { "&lon=${it.lon}&lat=${it.lat}" } ?: ""
        val nuit = when (Moteur.theme) { "night" -> true; "day" -> false; else -> car.isDarkMode }
        w.loadUrl(Pages.CARTE + (if (combine) "combine" else "central") + ici + if (nuit) "&nuit=1" else "")
    }
    @SuppressLint("SetJavaScriptEnabled")          // page et scripts livrés avec l'application
    private fun creerPage(p: Presentation) = WebView(p.context).apply {
        settings.javaScriptEnabled = true
        val nuit = combine || when (Moteur.theme) { "night" -> true; "day" -> false; else -> car.isDarkMode }
        setBackgroundColor(if (nuit) Color.rgb(41, 104, 104) else Color.rgb(215, 231, 196))
        isVerticalScrollBarEnabled = false; isHorizontalScrollBarEnabled = false
        webViewClient = object : Pages.Client(p.context) {
            override fun onPageFinished(v: WebView, url: String) { if (v === page) { pret = true; toutEnvoyer(); if (surface == null) pause(true) } }
            // carte fermée par le système (mémoire) : on la rouvre, le guidage n'a pas été interrompu
            override fun onRenderProcessGone(v: WebView, d: RenderProcessGoneDetail): Boolean { if (v === page) v.post { fermer(); ouvrir() }; return true }
        }
    }
    private fun ouvrirNatif(v: VirtualDisplay) {
        MapLibre.getInstance(car)
        val p = Presentation(car, v.display)
        // Beaucoup d'écrans de voiture (et le DHU) annoncent 160 dpi : la carte serait dessinée à l'échelle 1, vue lointaine
        // et noms minuscules. Échelle d'au moins 1,3, comme carte.js (ECHELLE).
        val d = p.context.resources.displayMetrics.density
        val m = MapView(p.context, MapLibreMapOptions.createFromAttributes(p.context).pixelRatio(max(d, 1.3f)).textureMode(false))
        m.onCreate(null)
        val nuit = combine || when (Moteur.theme) { "night" -> true; "day" -> false; else -> car.isDarkMode }
        m.setBackgroundColor(if (nuit) Color.rgb(41, 104, 104) else Color.rgb(215, 231, 196))
        val cadre = FrameLayout(p.context); cadre.addView(m, FrameLayout.LayoutParams(-1, -1))
        p.setContentView(cadre)
        try { p.show() } catch (e: RuntimeException) { Log.e("LaWatture", "Carte impossible à afficher", e); fermer(); return }
        m.onStart(); m.onResume()
        fenetre = p; vueNative = m
        carteNative = CarteNative(m, combine, cadre, fr.lawatture.auto.carte.MoteurSource({ when (Moteur.theme) { "night" -> true; "day" -> false; else -> car.isDarkMode } }, combine), echelle0 = max(d, 1.3f)); zone()
        if (surface == null) pause(true)
    }
    private fun fermer() {
        carteNative?.fermer(); carteNative = null
        vueNative?.let { it.onPause(); it.onStop(); it.onDestroy() }; vueNative = null
        pret = false; traceEnvoye = null
        page?.destroy(); page = null
        runCatching { fenetre?.dismiss() }; fenetre = null
        virtuel?.release(); virtuel = null
    }

    /* ----- application → page ----- */
    fun js(code: String) { if (pret) page?.evaluateJavascript("$code;", null) }
    private fun toutEnvoyer() { theme(); zone(); carteChange(); bornesChange(); traficChange(); Moteur.alerteCourante.let { (x, t) -> alerteTrafic(x, t) }; vigilChange(); alerteVigil(Moteur.alerteVigilCourante); Moteur.derniere?.let(::position) }
    fun theme() {
        carteNative?.let { it.theme(); return }
        val nuit = when (Moteur.theme) { "night" -> true; "day" -> false; else -> car.isDarkMode }
        js("LW.theme($nuit,${JSONObject.quote(Moteur.fondCarte)})"); js("LW.orient('${Moteur.orient}')")
    }
    override fun styleChange() = theme()
    override fun bornesChange() { if (!combine) js("LW.semis(${bornes(Moteur.bornesFond)})") }
    /** Info trafic : écran central seulement (Google ne laisse que la carte et le tracé au combiné). on : 1 sur le trajet, 0 hors trajet, -1 sans trajet. */
    override fun traficChange() {
        if (combine || !pret) return
        val route = Moteur.guidage != null || Moteur.variantes.isNotEmpty()
        val sur = if (route) Moteur.traficSurTrajet().map { it.ev.id }.toSet() else emptySet()
        val l = JSONArray(Moteur.trafic.map { e -> JSONObject(e.json.toString()).also { it.getJSONObject("properties").put("on", if (!route) -1 else if (e.id in sur) 1 else 0) } })
        js("LW.trafic($l)")
    }
    override fun alerteTrafic(x: SurTrajet?, texte: String?) {
        val ty = x?.ev?.json?.optJSONObject("properties")?.optString("ty") ?: ""
        if (!combine) js("LW.alerte(${x?.ev?.k?.let { JSONObject.quote(it) } ?: "null"},${texte?.let { JSONObject.quote(it) } ?: "null"},${JSONObject.quote(ty)})")
    }
    /** Zones de vigilance : écran central seulement ; la page cherche elle-même les portions du tracé (js/vigilance.js). */
    override fun vigilChange() {
        if (combine || !pret) return
        val t = if (Moteur.vigilAffichee) Moteur.zonesJson else null
        js("LW.vigil(${t ?: "null"})")
    }
    override fun alerteVigil(texte: String?) { if (!combine) js("LW.alerteVigil(${texte?.let { JSONObject.quote(it) } ?: "null"})") }
    private fun bornes(l: List<fr.lawatture.auto.coeur.Borne>) = JSONArray(l.map { JSONObject().put("lon", it.lon).put("lat", it.lat).put("e", it.etat) })
    private fun zone() { val c = surface ?: return; val r = visible ?: return
        carteNative?.let { if (!r.isEmpty) it.marges = intArrayOf(r.left, r.top, c.width - r.right, c.height - r.bottom); return }
        if (!r.isEmpty) js("LW.zone(${r.left},${r.top},${c.width - r.right},${c.height - r.bottom})") }

    override fun position(f: Position) {
        js("LW.fix(${f.lon},${f.lat},${f.precision},${f.vitesse ?: "null"},${f.cap ?: "null"},${f.t})")
        val e = Moteur.etat
        if (!combine && e != null) js("LW.vitesse(${Phrases.rond(e.vitesse * 3.6)},${e.limite})")
    }
    override fun carteChange() {
        if (!pret) return
        val g = Moteur.guidage
        if (g != null) {
            if (traceEnvoye !== g.trace) { traceEnvoye = g.trace; js("LW.trajet(${json(g.trace)},${g.s})") }
            // aperçu sur l'écran central seulement ; « étape » : de la voiture jusqu'à la prochaine étape
            val v = if (combine) 0 else Moteur.vue
            js(when (v) { 1 -> "LW.vue('etape',${g.arretsRestants.firstOrNull()?.d ?: g.trace.total})"; 2 -> "LW.vue('trajet')"; else -> "LW.vue('suivi')" })
            return
        }
        if (traceEnvoye != null) { traceEnvoye = null; js("LW.fin()") }
        if (combine) return
        js("LW.bornes(${bornes(Moteur.bornesAffichees)})")
        js("LW.variantes(${JSONArray(Moteur.variantes.mapIndexed { i, v -> JSONObject().put("c", coords(v.chemin.coords)).put("choisi", i == Moteur.choisie).put("min", Phrases.rond(v.chemin.temps / 60000)).put("arrets", arrets(Moteur.arretsApercu)) })})")
    }
    private fun coords(l: List<fr.lawatture.auto.coeur.LL>) = JSONArray(l.map { JSONArray(listOf(it.lon, it.lat)) })
    private fun arrets(l: List<fr.lawatture.auto.coeur.Arret>) = JSONArray(l.map { JSONObject().put("name", it.nom).put("lon", it.lon).put("lat", it.lat).put("ci", it.ci.takeIf { i -> i >= 0 } ?: JSONObject.NULL).put("final", it.final).put("recharge", it.recharge) })
    /** Tracé au format de GraphHopper, celui que lit js/guidage.js. */
    private fun json(r: Trace): JSONObject = JSONObject().put("coords", coords(r.c)).put("temps", r.temps * 1000).put("arrets", arrets(r.arrets))
        .put("consignes", JSONArray(r.chemin.consignes.map { JSONObject().put("sign", it.sign).put("street_name", it.rue).put("street_ref", it.ref).put("exit_number", it.sortie)
            .put("interval", JSONArray(listOf(it.a, it.b))).put("distance", it.distance).put("time", it.temps) }))
        .put("details", JSONObject())
}
