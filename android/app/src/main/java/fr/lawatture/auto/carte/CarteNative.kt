package fr.lawatture.auto.carte

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.Choreographer
import fr.lawatture.auto.Moteur
import fr.lawatture.auto.coeur.Geo
import fr.lawatture.auto.coeur.Position
import fr.lawatture.auto.coeur.Trace
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory as P
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * PROTOTYPE : la carte de guidage dessinée par le moteur natif de MapLibre (C++, Vulkan), sans WebView.
 * Mêmes styles (styles/day.json, night.json, recopiés dans les ressources), mêmes couleurs de tracé et même caméra
 * que assets/auto/carte.js : voiture en bas de l'écran, carte inclinée à 52°, recul selon la vitesse.
 * La voiture avance sur le tracé entre deux positions GPS (abscisse prédite avec la vitesse), image par image,
 * à une cadence calée sur le défilement réel (environ 2 px par image, de 8 à 24 images/s) ; à l'arrêt, plus aucune image.
 * Ce que carte.js fait en plus (bornes, trafic, vigilance, variantes, aperçu, gestes) n'est pas repris ici.
 */
class CarteNative(private val vue: MapView, private val nuit: Boolean, private val combine: Boolean = false, private val ipsMax: Double = if (combine) 10.0 else 24.0) : Moteur.Ecouteur {
    private var carte: MapLibreMap? = null
    private var style: Style? = null
    private var trace: Trace? = null
    private var restantDe = -1                     // premier point du tracé restant déjà envoyé (mise à jour à chaque nouveau segment)

    // abscisse sur le tracé : dernière connue (GPS), vitesse, instant ; affichée (prédite)
    private var sFix = 0.0; private var vFix = 0.0; private var tFix = 0L; private var sAff = -1.0
    private var capCam = Double.NaN; private var zoom = 16.0
    private var dernier = 0L; private var prochaine = 0L
    private var voiture: DoubleArray? = null
    private var actif = false; private var enPause = false
    var marges = intArrayOf(0, 0, 0, 0); set(v) { field = v; recalerMarges() }

    /** Nombre d'images demandées depuis l'ouverture (mesures). */
    var images = 0L; private set
    private var rendues = 0L
    private var plafondFps = -1

    init {
        vue.getMapAsync { m ->
            carte = m
            vue.addOnDidFinishRenderingFrameListener { _, _, _ -> rendues++ }
            m.uiSettings.apply { isCompassEnabled = false; isLogoEnabled = false; isAttributionEnabled = false; isRotateGesturesEnabled = false; isTiltGesturesEnabled = false }
            m.setStyle(Style.Builder().fromUri("asset://styles/${if (nuit || combine) "night" else "day"}.json")) { s ->
                style = s; couches(s); actif = true
                Moteur.abonner(this); carteChange(); Moteur.derniere?.let(::position); demander()
            }
        }
    }
    fun fermer() { actif = false; Moteur.desabonner(this); Choreographer.getInstance().removeFrameCallback(image) }
    fun pause(oui: Boolean) { enPause = oui; if (!oui) demander() }

    private fun couches(s: Style) {
        val clair = !(nuit || combine)
        val ligne = if (clair) "#1f6fe5" else "#5f9dff"; val bord = if (clair) "#ffffff" else "#1d2c40"
        val largeur = { a: Float, b: Float -> Expression.interpolate(Expression.linear(), Expression.zoom(), Expression.stop(5, a), Expression.stop(13, b)) }
        s.addSource(GeoJsonSource("trajet"))
        s.addLayer(LineLayer("trajet-b", "trajet").withProperties(P.lineColor(bord), P.lineWidth(largeur(6f, 13f)), P.lineCap(Property.LINE_CAP_ROUND), P.lineJoin(Property.LINE_JOIN_ROUND)))
        s.addLayer(LineLayer("trajet", "trajet").withProperties(P.lineColor(ligne), P.lineWidth(largeur(4f, 9f)), P.lineCap(Property.LINE_CAP_ROUND), P.lineJoin(Property.LINE_JOIN_ROUND)))
        s.addImage("voiture", fleche())
        s.addSource(GeoJsonSource("voiture"))
        s.addLayer(SymbolLayer("voiture", "voiture").withProperties(P.iconImage("voiture"), P.iconRotate(Expression.get("cap")),
            P.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP), P.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            P.iconAllowOverlap(true), P.iconIgnorePlacement(true), P.iconSize(1f)))
    }
    /** Même pastille que CAR_SVG du site : disque blanc, disque bleu, flèche blanche. */
    private fun fleche(): Bitmap {
        val n = 96; val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val k = n / 48f
        p.color = Color.WHITE; c.drawCircle(24 * k, 24 * k, 21 * k, p)
        p.color = Color.parseColor("#1a73e8"); c.drawCircle(24 * k, 24 * k, 17.5f * k, p)
        p.color = Color.WHITE
        c.drawPath(Path().apply { moveTo(24 * k, 11.5f * k); lineTo(33 * k, 34 * k); lineTo(24 * k, 29 * k); lineTo(15 * k, 34 * k); close() }, p)
        return b
    }

    /* ----- moteur → carte ----- */
    override fun carteChange() {
        val g = Moteur.guidage
        if (g?.trace !== trace) { trace = g?.trace; restantDe = -1; sAff = -1.0; if (trace == null) (style?.getSource("trajet") as? GeoJsonSource)?.setGeoJson(null as Feature?) }
        demander()
    }
    override fun position(f: Position) {
        val g = Moteur.guidage; val e = Moteur.etat
        if (g != null && e != null && trace != null && g.surTrace) {
            if (sAff >= 0 && e.s < sAff - 60) sAff = -1.0            // recalcul ou retour en arrière : on repart de la position
            sFix = e.s; vFix = e.vitesse; tFix = SystemClock.uptimeMillis()
            restant()
        } else { sFix = -1.0; vFix = f.vitesse ?: 0.0; tFix = SystemClock.uptimeMillis(); libre = f }
        demander()
    }
    private var libre: Position? = null

    /** Tracé restant : depuis le début du segment où se trouve la voiture (le reste est effacé, comme sur le site). */
    private fun restant() {
        val r = trace ?: return; val i = r.pointA(sFix).i
        if (i == restantDe) return
        restantDe = i
        val pts = (i until r.n).map { Point.fromLngLat(r.c[it].lon, r.c[it].lat) }
        if (pts.size >= 2) (style?.getSource("trajet") as? GeoJsonSource)?.setGeoJson(LineString.fromLngLats(pts))
    }

    /* ----- boucle d'images ----- */
    private val image = Choreographer.FrameCallback { t -> etape(t / 1_000_000) }
    private var demande = false
    private fun demander() { if (actif && !enPause && !demande) { demande = true; Choreographer.getInstance().postFrameCallback(image) } }

    private fun etape(t: Long) {
        demande = false
        if (!actif || enPause) return
        if (t < prochaine) { demander(); return }
        val dt = if (dernier == 0L) 0.0 else min(.6, (t - dernier) / 1000.0); dernier = t
        val m = carte ?: return; val r = trace
        val ici: DoubleArray; val capCible: Double; val v: Double
        if (r != null && sFix >= 0) {
            val pred = min(r.total, sFix + vFix * min(1.5, (SystemClock.uptimeMillis() - tFix) / 1000.0))
            sAff = if (sAff < 0) pred else max(sAff, sAff + (pred - sAff) * min(1.0, dt * 4))
            val p = r.pointA(sAff); val q = r.pointA(min(r.total, sAff + 40))
            ici = doubleArrayOf(p.ll.lon, p.ll.lat); capCible = if (q.ll != p.ll) Geo.cap(p.ll, q.ll) else p.cap; v = vFix
        } else {
            val f = libre ?: Moteur.derniere ?: return
            ici = doubleArrayOf(f.lon, f.lat); capCible = f.cap ?: (if (capCam.isNaN()) 0.0 else capCam); v = f.vitesse ?: 0.0
        }
        capCam = if (capCam.isNaN()) capCible else capCam + Geo.tourne(capCam, capCible) * min(1.0, dt * 2)
        var z = if (v > 25) 15.2 else if (v > 16.5) 15.8 else if (v > 8) 16.5 else 16.8
        val x = Moteur.etat; if (r != null && x != null && x.distance < 220 && !x.arrive) z = max(z, 16.8)
        if (combine) z -= .2
        zoom += (z - zoom) * min(1.0, dt * .8)

        val bouge = voiture?.let { abs(it[0] - ici[0]) > 1e-6 || abs(it[1] - ici[1]) > 1e-6 || abs(Geo.tourne(it[2], capCam)) > .1 } ?: true
        if (bouge) {
            voiture = doubleArrayOf(ici[0], ici[1], capCam)
            (style?.getSource("voiture") as? GeoJsonSource)?.setGeoJson(Feature.fromGeometry(Point.fromLngLat(ici[0], ici[1])).apply { addNumberProperty("cap", capCam) })
            m.moveCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(ici[1], ici[0])).bearing(capCam).tilt(52.0).zoom(zoom).padding(padding()).build()))
            images++
            if (images % 60 == 0L) android.util.Log.i("LWNatif", "img=$images rendues=$rendues")
        }
        // cadence : environ 2 px de défilement par image (mètres par pixel au zoom courant, plus en bas de la vue inclinée)
        val mpp = 156543.03 * cos(ici[1] * PI / 180) / 2.0.pow(zoom) / vue.resources.displayMetrics.density
        val pxs = v / mpp * 1.6
        val ips = if (v < .5 && !bouge) 0.0 else (pxs / 2).coerceIn(min(ipsMax, if (combine) 4.0 else 8.0), ipsMax)
        // le moteur redessine de lui-même (fondu des étiquettes, tuiles) jusqu'à 60 i/s après chaque déplacement : on le plafonne à notre cadence
        val plafond = if (ips > 0) kotlin.math.ceil(ips).toInt() + 1 else 30
        if (plafond != plafondFps) { plafondFps = plafond; vue.setMaximumFps(plafond) }
        if (ips > 0 || (r != null && sFix >= 0 && vFix > .5)) { prochaine = t + (1000 / max(ips, 4.0)).toLong() - 4; demander() }
    }
    private fun padding(): DoubleArray {
        val h = vue.height.toDouble(); val (l, tp, rt, b) = marges.map { it.toDouble() }
        val libreH = max(60.0, h - tp - b)
        return doubleArrayOf(l, min(h - b - 50, tp + libreH * (if (combine) .56 else .66)), rt, b)
    }
    private fun recalerMarges() { voiture = null; demander() }
}
