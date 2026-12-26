package fr.lawatture.auto.carte

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import fr.lawatture.auto.Moteur
import fr.lawatture.auto.coeur.Arret
import fr.lawatture.auto.coeur.Phrases
import fr.lawatture.auto.coeur.Position
import org.maplibre.android.MapLibre
import org.maplibre.android.maps.MapView
import java.util.Locale

/**
 * PROTOTYPE : guidage sur le téléphone avec la carte native (CarteNative), sans WebView.
 * Lancement (essais) : adb shell am start -n fr.lawatture.auto/.carte.GuidageNatif --ed lat 49.3036 --ed lon -1.2475 --es nom Carentan
 * Le trajet est calculé depuis la position actuelle par le moteur de l'appli (le même que pour Android Auto), puis
 * le guidage démarre seul. Bandeau : prochaine manœuvre ; bas : arrivée, durée et distance restantes, vitesse.
 */
class GuidageNatif : ComponentActivity(), Moteur.Ecouteur {
    private lateinit var vue: MapView
    private lateinit var carte: CarteNative
    private lateinit var haut: TextView
    private lateinit var bas: TextView
    private var demande = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        MapLibre.getInstance(this); Moteur.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // essais : --ef ratio 2 (résolution de rendu), --ef ips 12 (cadence maximale)
        val ratio = intent.getFloatExtra("ratio", 0f)
        vue = if (ratio > 0) MapView(this, org.maplibre.android.maps.MapLibreMapOptions.createFromAttributes(this).pixelRatio(ratio)) else MapView(this)
        vue.onCreate(b)
        val nuit = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        carte = CarteNative(vue, false, null, MoteurSource({ nuit }, false), ipsMax = intent.getFloatExtra("ips", 24f).toDouble())
        haut = TextView(this).apply { setTextColor(Color.WHITE); textSize = 22f; typeface = Typeface.DEFAULT_BOLD; setPadding(40, 28, 40, 28); setBackgroundColor(Color.parseColor("#1a3f8a")); text = "Calcul du trajet…" }
        bas = TextView(this).apply { setTextColor(Color.WHITE); textSize = 18f; setPadding(40, 24, 40, 24); setBackgroundColor(Color.parseColor("#202124")); gravity = Gravity.CENTER_VERTICAL }
        val cadre = FrameLayout(this)
        cadre.addView(vue)
        cadre.addView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(haut) }, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
        cadre.addView(bas, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        setContentView(cadre)
        ViewCompat.setOnApplyWindowInsetsListener(cadre) { v, i -> val s = i.getInsets(WindowInsetsCompat.Type.systemBars())
            haut.setPadding(40, 28 + s.top, 40, 28); bas.setPadding(40, 24, 40, 24 + s.bottom); WindowInsetsCompat.CONSUMED }
        cadre.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> carte.marges = intArrayOf(0, haut.height, 0, bas.height) }
        Moteur.abonner(this); Moteur.ouvrirPosition()
        Moteur.derniere?.let(::position)
    }

    private fun destination() = Arret(intent.getStringExtra("nom") ?: "Carentan", intent.getDoubleExtra("lon", -1.2475), intent.getDoubleExtra("lat", 49.3036))

    override fun position(f: Position) {
        if (Moteur.guidage == null && !demande) { demande = true; Moteur.preparer(listOf(destination())) }
    }
    override fun carteChange() {
        if (Moteur.guidage == null && Moteur.variantes.isNotEmpty()) Moteur.demarrer()
        Moteur.erreurApercu?.let { haut.text = it }
    }
    override fun etatChange() {
        val e = Moteur.etat ?: return
        val x = e.consigne
        haut.text = if (x != null) "${Phrases.distanceDite(e.distance)} · ${Phrases.majuscule(Phrases.phrase(x))}" else e.route
        val min = (e.arriveeT / 60).toInt(); val arr = java.util.Calendar.getInstance().apply { add(java.util.Calendar.SECOND, e.arriveeT.toInt()) }
        bas.text = String.format(Locale.FRANCE, "Arrivée %02d:%02d · %d min · %.1f km · %d km/h", arr.get(11), arr.get(12), min, e.arriveeD / 1000, Phrases.rond(e.vitesse * 3.6))
    }

    override fun onStart() { super.onStart(); vue.onStart() }
    override fun onResume() { super.onResume(); vue.onResume(); carte.pause(false) }
    override fun onPause() { carte.pause(true); vue.onPause(); super.onPause() }
    override fun onStop() { vue.onStop(); super.onStop() }
    override fun onLowMemory() { super.onLowMemory(); vue.onLowMemory() }
    override fun onSaveInstanceState(o: Bundle) { super.onSaveInstanceState(o); vue.onSaveInstanceState(o) }
    override fun onDestroy() {
        carte.fermer(); Moteur.desabonner(this)
        if (Moteur.guidage != null) Moteur.arreter()
        Moteur.fermerPosition(); vue.onDestroy(); super.onDestroy()
    }
}
