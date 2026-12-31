package fr.lawatture.auto

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.webkit.GeolocationPermissions
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import fr.lawatture.auto.carte.SourcePage
import fr.lawatture.auto.voiture.Destination
import org.json.JSONObject
import org.json.JSONTokener

/** Sur le téléphone : le site complet. On y prépare trajets, favoris et véhicule ; la voiture les retrouve. */
class MainActivity : ComponentActivity() {
    private lateinit var page: WebView
    private var chargee = false
    private var carte: SourcePage? = null
    private var geo: Pair<String, GeolocationPermissions.Callback>? = null
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        geo?.let { (o, c) -> c.invoke(o, Moteur.autorise(), false) }; geo = null; Moteur.ecouter()
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b); Moteur.init(this); Pages.sansServiceWorker()
        page = WebView(this).apply {
            settings.javaScriptEnabled = true; settings.domStorageEnabled = true; settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = object : Pages.Client(this@MainActivity) {
                override fun onPageFinished(v: WebView, url: String) { copierReglages(); nuitSysteme(); chargee = true; chercher(intent) }
                override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean {
                    if (r.url.toString().startsWith(Pages.SITE)) return false
                    try { startActivity(Intent(Intent.ACTION_VIEW, r.url)) } catch (_: ActivityNotFoundException) {}
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onGeolocationPermissionsShowPrompt(origine: String, c: GeolocationPermissions.Callback) {
                    if (Moteur.autorise()) return c.invoke(origine, true, false)
                    geo = origine to c; demander()
                }
            }
        }
        // marges posées sur un cadre : une WebView ignore les siennes
        val cadre = FrameLayout(this); cadre.addView(page); setContentView(cadre)
        // guidage : carte native sous la page (voir SourcePage) ; « adb shell setprop debug.lawatture.web 1 » garde la carte de la page
        val natif = runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, "debug.lawatture.web") != "1" }.getOrDefault(true)
        if (natif) carte = SourcePage(this, page, cadre).also { page.addJavascriptInterface(it.Pont(), "LWNatif") }
        page.addJavascriptInterface(Partage(this), "LWPartage")
        page.addJavascriptInterface(PontVoix(), "LWVoix")
        ViewCompat.setOnApplyWindowInsetsListener(cadre) { v, i -> val s = i.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(s.left, s.top, s.right, s.bottom); WindowInsetsCompat.CONSUMED }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() { if (page.canGoBack()) page.goBack() else moveTaskToBack(true) } })
        page.loadUrl(Pages.SITE + "index.html")
        if (!Moteur.autorise()) demander()
    }
    /** Annonces du guidage de la page (js/guidage.js, voice) : la WebView n'a pas de synthèse vocale. */
    private inner class PontVoix {
        @JavascriptInterface fun dire(t: String) = runOnUiThread { Moteur.voix.annoncer(t) }
        @JavascriptInterface fun taire() = runOnUiThread { Moteur.voix.taire() }
        @JavascriptInterface fun parle() = Moteur.voix.parle
        @JavascriptInterface fun souci() = Moteur.voix.diagnostic.orEmpty()
    }
    private fun demander() = permissions.launch(buildList { add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION); if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS) }.toTypedArray())
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); if (chargee) chercher(i) }
    /** « Ouvrir avec LaWatture » depuis une autre appli : l'adresse est placée dans la recherche du site. */
    private fun chercher(i: Intent?) {
        // lien LaWatture (trajet partagé, transfert) : la page lit le fragment de son adresse
        i?.data?.takeIf { it.scheme == "https" && it.host == Pages.HOTE }?.let { u ->
            setIntent(Intent()); u.encodedFragment?.let { page.evaluateJavascript("location.hash=${JSONObject.quote(it)}", null) }; return
        }
        val d = Destination.lire(i) ?: return; setIntent(Intent())
        // point reçu : ses coordonnées (et son nom), que la page reconnaît telles quelles au lieu de chercher le nom
        val t = d.lieu?.let { "${it.lat}, ${it.lon}" + if (it.nom != "Destination") " (${it.nom})" else "" } ?: d.recherche
        page.evaluateJavascript("(q=>{q.focus();q.value=${JSONObject.quote(t)};q.dispatchEvent(new Event('input',{bubbles:true}))})(document.querySelector('#q'))", null)
    }
    override fun onPause() { copierReglages(); carte?.premierPlan(false); super.onPause() }
    override fun onResume() { super.onResume(); carte?.premierPlan(true) }
    override fun onDestroy() { carte?.detruire(); page.destroy(); super.onDestroy() }

    /*
     * Mode jour / nuit « Auto » du site : il suit prefers-color-scheme, que la WebView lit dans le thème de l'appli
     * (values-night/styles.xml). L'activité n'est pas recréée au changement (configChanges="uiMode", pour ne pas
     * recharger la page en plein guidage), d'où l'état du téléphone envoyé aussi à la page, à chaque changement.
     */
    private fun nuitSysteme() {
        val nuit = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        page.evaluateJavascript("window.lwNuitSysteme&&lwNuitSysteme($nuit)", null)
    }
    override fun onConfigurationChanged(c: Configuration) { super.onConfigurationChanged(c); if (::page.isInitialized) nuitSysteme() }

    /** Recopie les réglages « ve:* » du site pour la voiture. evaluateJavascript rend une chaîne JSON, d'où la double lecture. */
    private fun copierReglages() = page.evaluateJavascript("JSON.stringify(Object.fromEntries(Object.entries(localStorage).filter(([k])=>k.startsWith('ve:'))))") { r ->
        (runCatching { JSONTokener(r).nextValue() }.getOrNull() as? String)?.let { if (it.length > 2) Moteur.synchroniser(it) }
    }
}
