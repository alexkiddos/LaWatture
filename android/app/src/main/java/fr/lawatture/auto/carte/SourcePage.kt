package fr.lawatture.auto.carte

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.FrameLayout
import fr.lawatture.auto.coeur.Arret
import fr.lawatture.auto.coeur.Chemin
import fr.lawatture.auto.coeur.LL
import fr.lawatture.auto.coeur.Position
import fr.lawatture.auto.coeur.Trace
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView

/**
 * Téléphone, version hybride : l'interface reste la page web (bandeau, panneau, boutons, compteur), mais pendant le
 * guidage la carte est celle du moteur natif, posée sous la WebView rendue transparente. js/app.js pousse le tracé,
 * la position sur le tracé, la vue et les marges par window.LWNatif ; la carte MapLibre GL JS reste cachée et immobile.
 * Hors guidage : carte de la page, inchangée (la carte native est détruite, sa mémoire rendue).
 */
class SourcePage(private val act: Activity, private val page: WebView, private val cadre: FrameLayout) : SourceCarte() {
    private var trace0: Trace? = null
    private var s = -1.0; private var v = 0.0; private var zm = 0.0; private var fl: FlecheRoute? = null; private var fini = false
    private var vue0 = 0; private var orient0 = "3d"; private var fin: Double? = null
    private var nuit0 = false; private var fond0 = ""
    private var pos: Position? = null
    private var trafic0: List<PointTrafic> = emptyList(); private var vigil0: List<LL> = emptyList()
    private var haut: Double? = null

    override val trace get() = trace0
    override val sGps get() = s
    override val vGps get() = v
    override val zoomManoeuvre get() = zm
    override val fleche get() = fl
    override val arrive get() = fini
    override val finEtape get() = fin
    override val vue get() = vue0
    override val orient get() = orient0
    override val nuit get() = nuit0
    override val fond get() = fond0
    override val position get() = pos
    override val variantes = emptyList<VarianteCarte>()
    override val choisie = 0
    override val arretsApercu = emptyList<Arret>()
    override val bornes = emptyList<Pair<LL, String>>()
    override var semis: List<Pair<LL, String>> = emptyList(); private set
    override var peages: List<Pair<LL, String>> = emptyList(); private set
    override val hautSuivi get() = haut
    private var libre0 = false
    override val enRoute get() = libre0
    override var detours: List<Detour> = emptyList(); private set
    override var contournes: List<Contourne> = emptyList(); private set
    override var debut = 0; private set
    override fun trafic() = trafic0
    override fun vigil() = vigil0
    override var pose: LL? = null; private set

    private var mv: MapView? = null
    private var enAvant = true
    private val dens = act.resources.displayMetrics.density

    private fun ui(f: () -> Unit) = act.runOnUiThread { runCatching(f).onFailure { android.util.Log.w("LWNatif", "pont", it) } }

    /** Page → carte. Appelé par js/app.js (fil de la WebView) : tout est repassé au fil principal. */
    inner class Pont {
        @JavascriptInterface fun dispo() = true

        /** Début du guidage, ou nouveau tracé (recalcul, détour) : coordonnées [[lon,lat]…], arrêts, thème, vue. */
        @JavascriptInterface fun trace(j: String) = ui {
            val o = JSONObject(j); val c = o.getJSONArray("c")
            val ll = List(c.length()) { c.getJSONArray(it).let { p -> LL(p.getDouble(0), p.getDouble(1)) } }
            val a = o.optJSONArray("arrets") ?: JSONArray()
            val arrets = List(a.length()) { a.getJSONObject(it).let { q -> Arret(q.optString("nom"), q.getDouble("lon"), q.getDouble("lat"), recharge = q.optBoolean("r"), final = q.optBoolean("f"), ci = q.optInt("ci", -1)) } }
            if (ll.size < 2) return@ui
            detours = emptyList(); contournes = emptyList(); debut = 0; libre0 = false; s = -1.0; pos = null
            trace0 = Trace(Chemin(ll, 0.0, 0.0, emptyList(), emptyList(), emptyMap()), arrets)
            ouvrirCarte()
            carte?.carteChange()
        }
        /** Détours du tracé suivi : seg [[a,b,dessin]…] (voir Detour), ctr [{c:[[lon,lat]…],p:atténuée}…] ; à chaque changement d'étape. */
        @JavascriptInterface fun detours(j: String) = ui {
            val o = JSONObject(j); val s = o.getJSONArray("seg"); val c = o.getJSONArray("ctr")
            detours = List(s.length()) { s.getJSONArray(it).let { d -> Detour(d.getInt(0), d.getInt(1), d.getInt(2)) } }
            contournes = List(c.length()) { c.getJSONObject(it).let { d -> val l = d.getJSONArray("c"); Contourne(List(l.length()) { k -> l.getJSONArray(k).let { p -> LL(p.getDouble(0), p.getDouble(1)) } }, d.optInt("p") == 1) } }
            debut = o.optInt("deb", 0)
            carte?.detoursChange()
        }
        /** Chaque position du guidage : abscisse sur le tracé (-1 hors tracé), vitesse, manœuvre, vue, position GPS. */
        @JavascriptInterface fun etat(j: String) = ui {
            val o = JSONObject(j)
            s = if (o.optBoolean("sur", true)) o.optDouble("s", -1.0) else -1.0; v = o.optDouble("v", 0.0)
            zm = o.optDouble("zm", 0.0); fl = o.optJSONArray("fl")?.let { FlecheRoute(it.getDouble(0), it.getDouble(1), it.optInt(2) == 1) }; fini = o.optBoolean("fini")
            fin = if (o.has("fin") && !o.isNull("fin")) o.getDouble("fin") else null
            if (o.has("lon")) pos = Position(o.getDouble("lon"), o.getDouble("lat"), 10.0, v, if (o.has("cap") && !o.isNull("cap")) o.getDouble("cap") else null, System.currentTimeMillis())
            val nv = o.optInt("vue", 0); val no = o.optString("orient", "3d")
            val c = carte ?: return@ui
            if (no != orient0) { orient0 = no; c.styleChange() }
            if (nv != vue0) { vue0 = nv; c.carteChange() }
            c.position()
        }
        /** Bandeau, panneau (px CSS) ; h3 : place de la voiture en suivi, en fraction de la hauteur libre. */
        @JavascriptInterface fun marges(l: Double, t: Double, r: Double, b: Double, h3: Double) = ui {
            haut = h3.takeIf { it in 0.0..0.95 }
            carte?.marges = intArrayOf((l * dens).toInt(), (t * dens).toInt(), (r * dens).toInt(), (b * dens).toInt())
        }
        @JavascriptInterface fun style(nuit: Boolean, fond: String) = ui {
            val chg = nuit != nuit0 || fond != fond0; nuit0 = nuit; fond0 = fond
            if (chg) carte?.styleChange()
        }
        /** [[lon,lat,icône,rang]…] et [[lon,lat]…] : ce que la page dessinait sur sa propre carte. */
        @JavascriptInterface fun trafic(j: String) = ui {
            val a = JSONArray(j); trafic0 = List(a.length()) { a.getJSONArray(it).let { p -> PointTrafic(LL(p.getDouble(0), p.getDouble(1)), p.getString(2), p.optInt(3)) } }
            carte?.traficChange()
        }
        @JavascriptInterface fun vigil(j: String) = ui {
            val a = JSONArray(j); vigil0 = List(a.length()) { a.getJSONArray(it).let { p -> LL(p.getDouble(0), p.getDouble(1)) } }
            carte?.vigilChange()
        }
        /** Conduite sans trajet : la carte suit les positions reçues par etat(). */
        @JavascriptInterface fun libre() = ui { trace0 = null; detours = emptyList(); contournes = emptyList(); fl = null; s = -1.0; vue0 = 0; semis = emptyList(); peages = emptyList(); trafic0 = emptyList(); vigil0 = emptyList(); libre0 = true; ouvrirCarte(); carte?.toutChange() }
        /** Bornes le long du trajet : [[lon,lat,disponibilité]…]. */
        @JavascriptInterface fun bornes(j: String) = ui {
            val a = JSONArray(j); semis = List(a.length()) { a.getJSONArray(it).let { p -> LL(p.getDouble(0), p.getDouble(1)) to p.optString(2) } }
            carte?.bornesChange()
        }
        /** Prix des péages : [[lon,lat,texte]…]. */
        @JavascriptInterface fun peages(j: String) = ui {
            val a = JSONArray(j); peages = List(a.length()) { a.getJSONArray(it).let { p -> LL(p.getDouble(0), p.getDouble(1)) to p.getString(2) } }
            carte?.peagesChange()
        }
        /** Doigt posé sur la carte (et non sur un bouton ou un panneau de la page) : ses mouvements vont à la carte native. */
        @JavascriptInterface fun toucher() = ui { if (mv != null && !surCarte) { surCarte = true; attente.forEach { mv?.dispatchTouchEvent(it); it.recycle() }; attente.clear() } }
        /** Lieu affiché en (x, y), en px CSS : la page n'a que sa carte cachée. Réponse : lwLieu(n, lon, lat). */
        @JavascriptInterface fun lieu(x: Double, y: Double, n: Int) = ui {
            carte?.lieu((x * dens).toFloat(), (y * dens).toFloat())?.let { page.evaluateJavascript("window.lwLieu&&lwLieu($n,${it.lon},${it.lat})", null) }
        }
        /** Point posé sur la carte : [lon,lat], ou [] pour le retirer. */
        @JavascriptInterface fun point(j: String) = ui { val a = JSONArray(j); pose = if (a.length() == 2) LL(a.getDouble(0), a.getDouble(1)) else null; carte?.poseChange() }
        @JavascriptInterface fun recentrer() = ui { carte?.recentrer() }
        /** Boutons + et − (tablette en paysage). */
        @JavascriptInterface fun zoom(d: Int) = ui { carte?.zoom(d) }
        /** Fermée un peu plus tard : du guidage à la conduite sans trajet (ou l'inverse), la même carte sert, sans écran vide. */
        @JavascriptInterface fun fin() = ui { page.removeCallbacks(fermeture); enFermeture = true; page.postDelayed(fermeture, 400) }
    }

    /*
     * Gestes : la WebView couvre la carte et reçoit tout. La page dit si le doigt s'est posé sur la carte (Pont.toucher) ;
     * les événements gardés en attendant sa réponse, puis les suivants, sont recopiés à la carte, qui les traite elle-même
     * (élan, pincer, tourner, incliner, double appui).
     */
    private var surCarte = false; private val attente = ArrayList<MotionEvent>(); private var geste0 = 0L
    @SuppressLint("ClickableViewAccessibility")
    private val doigts = View.OnTouchListener { _, e ->
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { attente.forEach { it.recycle() }; attente.clear(); surCarte = false }
        if (surCarte) mv?.dispatchTouchEvent(e) else if (attente.size < 60) attente.add(MotionEvent.obtain(e))
        false
    }
    /** La page passe en vue libre ; prévenue à chaque geste, deux fois par seconde au plus. */
    private fun geste(cap: Double) {
        val t = SystemClock.uptimeMillis(); if (t - geste0 < 500) return
        geste0 = t; page.evaluateJavascript("window.lwGeste&&lwGeste($cap)", null)
    }

    private var enFermeture = false; private val fermeture = Runnable { fermerCarte() }
    private fun ouvrirCarte() {
        val reprise = enFermeture; enFermeture = false; page.removeCallbacks(fermeture)
        if (mv != null) { if (reprise) { carte?.recentrer(); page.evaluateJavascript("window.lwNatifPret&&lwNatifPret()", null) }; return }
        org.maplibre.android.MapLibre.getInstance(act)
        val m = MapView(act, MapLibreMapOptions.createFromAttributes(act).textureMode(false))
        m.onCreate(null); m.setBackgroundColor(if (nuit0) Color.rgb(41, 104, 104) else Color.rgb(215, 231, 196))
        val boite = FrameLayout(act); boite.addView(m, FrameLayout.LayoutParams(-1, -1))
        cadre.addView(boite, 0, FrameLayout.LayoutParams(-1, -1))
        m.onStart(); if (enAvant) m.onResume()
        page.setBackgroundColor(Color.TRANSPARENT)
        mv = m
        CarteNative(m, false, boite, this, avecPastilles = false, auGeste = ::geste)
        page.setOnTouchListener(doigts)
        page.evaluateJavascript("window.lwNatifPret&&lwNatifPret()", null)
    }
    private fun fermerCarte() {
        enFermeture = false; page.removeCallbacks(fermeture)
        val m = mv ?: return
        page.setOnTouchListener(null); attente.forEach { it.recycle() }; attente.clear(); surCarte = false
        carte?.fermer(); mv = null; pose = null; trace0 = null; s = -1.0
        page.setBackgroundColor(Color.WHITE)
        m.onPause(); m.onStop(); m.onDestroy()
        (m.parent as? View)?.let { cadre.removeView(it) }
    }
    fun premierPlan(oui: Boolean) {
        enAvant = oui; val m = mv ?: return
        if (oui) { m.onResume(); carte?.pause(false) } else { carte?.pause(true); m.onPause() }
    }
    fun detruire() = fermerCarte()
}
