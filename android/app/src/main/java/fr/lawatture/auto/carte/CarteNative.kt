package fr.lawatture.auto.carte

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import fr.lawatture.auto.Moteur
import fr.lawatture.auto.coeur.Arret
import fr.lawatture.auto.coeur.EvTrafic
import fr.lawatture.auto.coeur.Geo
import fr.lawatture.auto.coeur.LL
import fr.lawatture.auto.coeur.Phrases
import fr.lawatture.auto.coeur.Position
import fr.lawatture.auto.coeur.SurTrajet
import fr.lawatture.auto.coeur.Trace
import fr.lawatture.auto.coeur.Vigilance
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.expressions.Expression.get
import org.maplibre.android.style.expressions.Expression.literal
import org.maplibre.android.style.expressions.Expression.stop
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory as P
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * La carte des écrans de la voiture (central et combiné), dessinée par le moteur natif de MapLibre (C++), sans WebView.
 * Reprend assets/auto/carte.js trait pour trait : mêmes styles, couleurs, largeurs, repères et caméra, mais lit l'état
 * d'une SourceCarte : Moteur dans la voiture (MoteurSource), la page web sur le téléphone (SourcePage).
 *
 * - Tracé suivi effacé derrière la voiture (partie parcourue pâlie, sans dégradé), variantes avec leur durée,
 *   repères d'étapes, bornes (liste et fond de carte), info trafic et zones de vigilance du tracé.
 * - Pastilles hors carte (écran central) : compteur de vitesse avec la limitation, anneau de vigilance, alerte trafic.
 * - Caméra : suivi 3D (cap en haut, 52°) ou 2D (nord en haut, voiture au centre), aperçus « étape » et « trajet », vue libre 10 s après un
 *   geste, cadrage des variantes ou des bornes, suivi au repos.
 * - Cadence calée sur le défilement réel (environ 2 px par image, 8 à 24 images/s, 4 à 10 au combiné), aucune image à
 *   l'arrêt ; le moteur est plafonné à cette cadence (il redessinait seul à 60 images/s après chaque déplacement).
 * Combiné : style de nuit, carte et tracé seulement (règle de Google), un peu plus de recul.
 */
class CarteNative(
    private val vue: MapView, private val combine: Boolean, private val cadre: FrameLayout?,
    private val donnees: SourceCarte, private val ipsMax: Double = if (combine) 10.0 else 24.0, avecPastilles: Boolean = !combine,
    /** Téléphone : gestes de MapLibre (glisser avec élan, pincer, tourner, incliner, double appui) ; appelé avec le cap de la carte à chaque geste. */
    private val auGeste: ((Double) -> Unit)? = null,
    /** Pixels de l'écran par pixel de la carte (pixelRatio du MapView) ; par défaut, la densité de l'écran. */
    echelle0: Float? = null,
) {
    private val ctx: Context = vue.context
    private val dens = ctx.resources.displayMetrics.density
    private val ech = echelle0 ?: dens
    private var carte: MapLibreMap? = null
    private var style: Style? = null
    private var styleUri = ""
    private var actif = false; private var enPause = false

    // tracé suivi et effacement
    private var trace: Trace? = null
    private var blocs: List<Bloc> = emptyList()
    private var blocCourant = -1; private var effaceA = -1.0; private var effaceMax = 0.0
    private var debut = 0
    private class Bloc(val i: Int, val a: Int, val b: Int, val d0: Double, val t: Int)

    // abscisse sur le tracé : dernière connue (GPS), vitesse, instant ; affichée (prédite)
    private var sFix = -1.0; private var vFix = 0.0; private var tFix = 0L; private var sAff = -1.0
    private var capCam = Double.NaN; private var zoomSuivi = 16.0; private var zoomPlus = 0.0
    private var dernier = 0L; private var prochaine = 0L
    private var voiture: DoubleArray? = null
    private var camEnvoyee: CameraPosition? = null
    private var repos: Position? = null
    /** Dernière position affichée, et raccord en douceur (0,4 s) quand la voiture quitte ou rejoint le tracé. */
    private var montre: LL? = null; private var colle = false; private var raccord: LL? = null; private var raccordA = 0L
    /** Conduite sans trajet : la carte suit la voiture comme en guidage dès 15 km/h ; position affichée entre deux points du GPS. */
    private var conduite = false; private var vite = 0; private var lentA = 0L; private var aff: LL? = null

    /** Vue : suivi, libre (après un geste, 10 s en guidage), etape, trajet, cadre (variantes, bornes). */
    private var mode = "suivi"; private var libreJusque = 0L
    private var ecran = 0.0; private var capPrec: Double? = null; private var zPrec: Double? = null
    private var plafondFps = -1; private var animeJusque = 0L
    /** Geste en cours (ou son élan), et moment jusqu'auquel la carte garde 60 images/s pour suivre le doigt. */
    private var geste = false; private var fluideJusque = 0L

    /** Marges des bandeaux d'Android Auto, en pixels de l'écran. */
    var marges = intArrayOf(0, 0, 0, 0); set(v) { field = v; pastilles?.placer(); recadrer() }

    /** Images demandées depuis l'ouverture (mesures). */
    var images = 0L; private set

    private val pastilles = if (!avecPastilles || cadre == null) null else Pastilles(ctx).also { cadre.addView(it, FrameLayout.LayoutParams(-1, -1)) }
    init {
        cadre?.addView(TextView(ctx).apply { text = "© OpenStreetMap · OpenFreeMap"; textSize = 9f; alpha = .5f; setPadding(0, 0, (4 * dens).toInt(), (2 * dens).toInt()); tag = "source" },
            FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM))
        donnees.carte = this; donnees.ouvrir()
        vue.getMapAsync { m ->
            carte = m
            m.uiSettings.apply { setAllGesturesEnabled(auGeste != null); isCompassEnabled = false; isLogoEnabled = false; isAttributionEnabled = false }
            m.addOnCameraMoveStartedListener { r -> geste = r == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE; if (geste) { toucher(); auGeste?.invoke(m.cameraPosition.bearing) } }
            if (auGeste != null) m.addOnCameraMoveListener { if (geste) { toucher(); auGeste.invoke(m.cameraPosition.bearing) } }
            donnees.position?.let { m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(it.lat, it.lon), 14.0)) }
            chargerStyle()
        }
    }
    /**
     * Flèche du suivi : vue fixe posée sur la carte. Dans la carte (source « voiture »), elle est redessinée une image
     * après la caméra et tremble ; ici la caméra défile dessous. Hors suivi (aperçus, geste), retour à la carte.
     */
    private val cote = ((if (combine) COTE_COMBINE else COTE) * ech).toInt()
    private val flecheFixe = cadre?.let { f -> android.widget.ImageView(ctx).also {
        // sans vue qui couvre la carte, Android tient la fenêtre pour transparente au-dessus du SurfaceView et n'affiche pas
        // une flèche apparue après la mise en page (combiné ; ailleurs, les pastilles couvrent déjà tout)
        if (pastilles == null) f.addView(android.view.View(ctx), if (f.childCount > 0) 1 else 0, FrameLayout.LayoutParams(-1, -1))
        it.setImageBitmap(fleche().apply { density = Bitmap.DENSITY_NONE }); it.scaleType = android.widget.ImageView.ScaleType.FIT_XY; it.visibility = android.view.View.INVISIBLE
        f.addView(it, if (f.childCount > 0) 1 else 0, FrameLayout.LayoutParams(cote, cote, Gravity.TOP or Gravity.START)) } }
    /** Place la flèche au point visé par la caméra ([pad] : marges de la caméra). */
    private fun poserFleche(pad: DoubleArray, cap: Double, d3: Boolean) {
        val f = flecheFixe ?: return
        f.translationX = ((pad[0] + vue.width - pad[2]) / 2 - cote / 2.0).toFloat(); f.translationY = ((pad[1] + vue.height - pad[3]) / 2 - cote / 2.0).toFloat()
        f.rotation = if (d3) 0f else cap.toFloat(); f.scaleY = if (d3) cos(52 * PI / 180).toFloat() else 1f
        if (f.visibility != android.view.View.VISIBLE) { f.visibility = android.view.View.VISIBLE; src("voiture")?.setGeoJson(fc(emptyList())) }
    }
    private fun fermerFleche() { val f = flecheFixe ?: return; if (f.visibility == android.view.View.VISIBLE) { f.visibility = android.view.View.INVISIBLE; voiture = null } }

    fun fermer() { actif = false; flecheFixe?.let { cadre?.removeView(it) }; donnees.fermer(); donnees.carte = null; Choreographer.getInstance().removeFrameCallback(image) }
    fun pause(oui: Boolean) {
        if (oui == enPause) return
        enPause = oui
        if (!oui) { if (sFix >= 0) sAff = sFix; dernier = 0; camEnvoyee = null; demander() }
    }

    /* ------------------------------ style ------------------------------ */
    private fun nuit() = donnees.nuit
    private fun uri(): String {
        val f = donnees.fond
        return if (!combine && f == "liberty") "https://tiles.openfreemap.org/styles/liberty" else "asset://styles/${if (nuit()) "night" else "day"}${if (f == "liberty") "" else f}.json"
    }
    private fun chargerStyle() {
        val m = carte ?: return; val u = uri(); if (u == styleUri && style != null) return
        styleUri = u; style = null
        cadre?.findViewWithTag<TextView>("source")?.setTextColor(if (nuit()) Color.WHITE else Color.BLACK)
        pastilles?.nuit = nuit()
        m.setStyle(Style.Builder().fromUri(u)) { s ->
            style = s; couches(s); actif = true; blocCourant = -1; effaceA = -1.0; voiture = null; camEnvoyee = null
            envoyerTrace(); toutDessiner(); position(); recadrer(); demander()
        }
    }
    fun styleChange() { chargerStyle(); donnees.orient.let { if (it != orient) { orient = it; camEnvoyee = null; demander() } } }
    fun theme() = styleChange()
    private var orient = donnees.orient

    private fun couleurs() = if (nuit()) Triple("#5f9dff", "#1d2c40", "#4d6f9e") else Triple("#1f6fe5", "#ffffff", "#9cc0f0")
    /** Tracé suivi : [à parcourir, sa bordure, parcouru, sa bordure]. Bordure claire sur fond sombre, foncée sur fond clair. */
    private fun sombre() = nuit() && (combine || donnees.fond != "liberty")
    private fun couleursTrace() = if (sombre()) listOf("#3d8bff", "#d3e5ff", "#5f86a8", "#9dbad2")
        else listOf("#1f6fe5", "#0f3f8f", "#a9c6f2", "#7096cf")
    private fun largeur(a: Float, b: Float) = Expression.interpolate(Expression.linear(), Expression.zoom(), stop(5, a), stop(13, b))

    private fun couches(s: Style) {
        // sous les noms, mais au-dessus de tout le reste : Liberty a des flèches de sens unique avant ses ponts et ses bâtiments 3D
        val noms = s.layers.let { l -> l.getOrNull(l.indexOfLast { it !is SymbolLayer } + 1)?.id }
        fun pose(l: Layer) { if (noms != null) s.addLayerBelow(l, noms) else s.addLayer(l) }
        val (ligne, bord, alt) = couleurs()
        listOf("variantes", "semis", "bornes", "peages", "trafic", "vigil", "reperes", "durees", "proche", "contourne", "fleche", "voiture").forEach { s.addSource(GeoJsonSource(it)) }
        s.addSource(GeoJsonSource("trace"))
        val rond = arrayOf(P.lineJoin(Property.LINE_JOIN_ROUND), P.lineCap(Property.LINE_CAP_ROUND))
        pose(LineLayer("var-b", "variantes").withProperties(P.lineColor(bord), P.lineWidth(Expression.interpolate(Expression.linear(), Expression.zoom(), stop(5, 5f), stop(13, 8f))), *rond))
        pose(LineLayer("var", "variantes").withProperties(*rond,
            P.lineColor(Expression.switchCase(Expression.eq(get("choisi"), literal(1)), Expression.color(Color.parseColor(ligne)), Expression.color(Color.parseColor(alt)))),
            P.lineWidth(Expression.switchCase(Expression.eq(get("choisi"), literal(1)), literal(5.5f), literal(4.5f)))))
        // tracé entier en couleur vive, jamais modifié ; par-dessus, la partie parcourue en couleur pâle : tronçons finis
        // (« passe ») et tronçon en cours (« proche »), dont la fin suit la voiture et reste cachée sous sa flèche
        val (vif, vifB, pale, paleB) = couleursTrace(); val butt = arrayOf(P.lineJoin(Property.LINE_JOIN_ROUND), P.lineCap(Property.LINE_CAP_BUTT))
        val fin = largeur(5f, 9f); val gros = largeur(8f, 13f); val finP = largeur(5.4f, 9.4f); val grosP = largeur(8.6f, 13.6f)
        // portion de la trace principale contournée par un détour : vive tant que la sortie n'est pas prise, pâle ensuite
        fun selonP(a: String, b: String) = P.lineColor(Expression.switchCase(Expression.eq(get("p"), literal(1)), Expression.color(Color.parseColor(b)), Expression.color(Color.parseColor(a))))
        pose(LineLayer("contourne-b", "contourne").withProperties(selonP(vifB, paleB), P.lineWidth(gros), *rond))
        pose(LineLayer("contourne", "contourne").withProperties(selonP(vif, pale), P.lineWidth(fin), *rond))
        fun type(t: Int) = Expression.eq(get("t"), literal(t))
        pose(LineLayer("devant-b", "trace").withFilter(type(0)).withProperties(P.lineColor(vifB), P.lineWidth(gros), *rond))
        pose(LineLayer("devant", "trace").withFilter(type(0)).withProperties(P.lineColor(vif), P.lineWidth(fin), *rond))
        // détour : vert continu, un peu plus sombre le jour, plus clair la nuit (fond de carte vert sombre) ; mêmes couleurs que la page
        val (vert, vertB) = if (nuit() && (combine || donnees.fond != "liberty")) "#5fe08f" to "#0a3a22" else "#1a9150" to "#0a4526"
        pose(LineLayer("detour-b", "trace").withFilter(type(1)).withProperties(P.lineColor(vertB), P.lineWidth(largeur(7.5f, 12.5f)), *rond))
        pose(LineLayer("detour", "trace").withFilter(type(1)).withProperties(P.lineColor(vert), P.lineWidth(largeur(4.7f, 8.6f)), *rond))
        pose(LineLayer("engage-b", "trace").withFilter(type(2)).withProperties(P.lineColor(vertB), P.lineWidth(gros), *rond))
        pose(LineLayer("engage", "trace").withFilter(type(2)).withProperties(P.lineColor(vert), P.lineWidth(fin), *rond))
        pose(LineLayer("passe-b", "trace").withFilter(rien()).withProperties(P.lineColor(paleB), P.lineWidth(grosP), *rond))
        pose(LineLayer("proche-b", "proche").withProperties(P.lineColor(paleB), P.lineWidth(grosP), *butt))
        pose(LineLayer("passe", "trace").withFilter(rien()).withProperties(P.lineColor(pale), P.lineWidth(finP), *rond))
        pose(LineLayer("proche", "proche").withProperties(P.lineColor(pale), P.lineWidth(finP), *butt))
        // flèche blanche de la prochaine manœuvre, bordée de bleu (trace principale) ou de vert (détour)
        val lig = Expression.eq(Expression.geometryType(), literal("LineString"))
        val bordF = Expression.switchCase(Expression.eq(get("n"), literal("v")), Expression.color(Color.parseColor(vertB)), Expression.color(Color.parseColor("#0f3f8f")))
        pose(LineLayer("fleche-b", "fleche").withFilter(lig).withProperties(P.lineColor(bordF), P.lineWidth(12.5f), *rond).also { it.minZoom = 14f })
        pose(LineLayer("fleche", "fleche").withFilter(lig).withProperties(P.lineColor("#ffffff"), P.lineWidth(7.5f), *rond).also { it.minZoom = 14f })
        s.addImage("fl-b", x2(tete("#0f3f8f"))); s.addImage("fl-v", x2(tete(vertB)))
        pose(SymbolLayer("fleche-t", "fleche").withFilter(Expression.has("img")).withProperties(P.iconImage(get("img")), P.iconRotate(get("cap")), P.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
            P.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP), P.iconAllowOverlap(true), P.iconIgnorePlacement(true)).also { it.minZoom = 14f })
        flecheVue = null
        val etat = Expression.match(get("e"), Expression.color(Color.parseColor(if (nuit()) "#7b8485" else "#9aa3a5")),
            Expression.stop("free", Expression.color(Color.parseColor("#45b449"))), Expression.stop("busy", Expression.color(Color.parseColor("#e5484d"))))
        s.addLayer(CircleLayer("semis", "semis").withProperties(P.circleColor(etat), P.circleStrokeWidth(1.5f), P.circleStrokeColor(bord),
            P.circleSortKey(Expression.match(get("e"), literal(0), Expression.stop("free", 2), Expression.stop("busy", 1))),
            P.circleRadius(Expression.interpolate(Expression.linear(), Expression.zoom(), stop(6, 2.5f), stop(10, 4f), stop(15, 8f)))).also { it.maxZoom = 11f })
        // de près : pastille à éclair, comme sur la carte de la page
        for ((e, c) in listOf("free" to "#45b449", "busy" to "#e5484d", "nc" to if (nuit()) "#7b8485" else "#9aa3a5")) s.addImage("borne-$e", x2(iconeBorne(Color.parseColor(c), Color.parseColor(bord))))
        s.addLayer(SymbolLayer("semis-e", "semis").withProperties(P.iconAllowOverlap(true), P.iconIgnorePlacement(true),
            P.iconImage(Expression.match(get("e"), literal("borne-nc"), Expression.stop("free", "borne-free"), Expression.stop("busy", "borne-busy")))).also { it.minZoom = 11f })
        s.addLayer(CircleLayer("bornes", "bornes").withProperties(P.circleColor(etat), P.circleStrokeWidth(1.5f), P.circleStrokeColor(bord),
            P.circleRadius(Expression.interpolate(Expression.linear(), Expression.zoom(), stop(6, 4f), stop(13, 8f)))))
        if (!combine) {
            for (k in TRAFIC_ICONES) runCatching { ctx.assets.open("assets/trafic/$k.png").use { s.addImage("tri-$k", x2(BitmapFactory.decodeStream(it))) } }
            s.addLayer(SymbolLayer("trafic", "trafic").withProperties(P.iconImage(get("img")), P.iconAllowOverlap(true), P.symbolSortKey(get("rk")),
                P.iconSize(Expression.interpolate(Expression.linear(), Expression.zoom(), stop(5, .55f), stop(10, .72f), stop(14, .82f)))))
            for (v in listOf(0) + LIMITES) s.addImage("vigil-$v", x2(iconeVigil(v)))
            s.addLayer(SymbolLayer("vigil", "vigil").withProperties(P.iconImage(get("img")), P.iconAllowOverlap(true), P.iconAnchor(Property.ICON_ANCHOR_CENTER),
                P.iconSize(Expression.interpolate(Expression.linear(), Expression.zoom(), stop(8, .75f), stop(13, 1.05f)))).withProperties().also { it.minZoom = 8f })
        }
        s.addLayer(SymbolLayer("peages", "peages").withProperties(P.iconImage(get("img")), P.iconAnchor(Property.ICON_ANCHOR_BOTTOM), P.iconAllowOverlap(true), P.iconIgnorePlacement(true)))
        for ((n, b) in listOf("fin" to repere("#ffffff", 0), "etape" to repere("#ffffff", 1), "recharge" to repere("#1f9d55", 2))) s.addImage("rep-$n", x2(b))
        s.addLayer(SymbolLayer("reperes", "reperes").withProperties(P.iconImage(get("img")), P.iconAnchor(Property.ICON_ANCHOR_BOTTOM), P.iconAllowOverlap(true), P.iconIgnorePlacement(true)))
        s.addLayer(SymbolLayer("durees", "durees").withProperties(P.iconImage(get("img")), P.iconAllowOverlap(true), P.iconIgnorePlacement(true), P.symbolSortKey(get("choisi"))))
        s.addImage("voiture", x2(fleche())); flecheFixe?.setImageBitmap(fleche().apply { density = Bitmap.DENSITY_NONE })      // couleurs du jour ou de la nuit
        s.addLayer(SymbolLayer("voiture", "voiture").withProperties(P.iconImage("voiture"), P.iconRotate(get("cap")),
            P.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP), P.iconPitchAlignment(Property.ICON_PITCH_ALIGNMENT_MAP),
            P.iconAllowOverlap(true), P.iconIgnorePlacement(true), P.iconSize((if (combine) COTE_COMBINE else COTE) / 96f)))
    }
    /** Images dessinées à 2x : densité 320 pour que MapLibre les affiche à moitié de leur taille en pixels. */
    private fun x2(b: Bitmap) = b.also { it.density = 320 }
    /** Pointe de la flèche de manœuvre (72 px, pointe en haut, tige rejointe au centre), comme flTete() dans app.js. */
    private fun tete(bord: String): Bitmap {
        val b = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val t = Path().apply { moveTo(36f, 8f); lineTo(62f, 42f); lineTo(10f, 42f); close() }
        p.style = Paint.Style.STROKE; p.strokeWidth = 7f; p.strokeJoin = Paint.Join.ROUND; p.color = Color.parseColor(bord); c.drawPath(t, p)
        p.style = Paint.Style.FILL; p.color = Color.WHITE; c.drawPath(t, p); c.drawRect(28.5f, 34f, 43.5f, 47f, p)
        return b
    }
    private var flecheVue: FlecheRoute? = null
    private fun dessinerFleche() {
        val r = trace; val f = if (r == null || mode == "trajet") null else donnees.fleche
        if (f == flecheVue || style == null) return
        flecheVue = f
        if (f == null || r == null) { src("fleche")?.setGeoJson(fc(emptyList())); return }
        val a = r.pointA(f.a); val b = r.pointA(f.b); val n = if (f.vert) "v" else "b"
        val l = ArrayList<Point>(); l += pt(a.ll); for (i in a.i + 1..b.i) l += pt(r.c[i]); l += pt(b.ll)
        src("fleche")?.setGeoJson(fc(listOf(Feature.fromGeometry(LineString.fromLngLats(l)).apply { addStringProperty("n", n) },
            Feature.fromGeometry(pt(b.ll)).apply { addStringProperty("img", "fl-$n"); addNumberProperty("cap", Geo.cap(r.pointA(f.b - 6).ll, b.ll)) })))
    }
    private fun rien() = Expression.eq(get("i"), literal(-1))
    private fun src(id: String) = style?.getSource(id) as? GeoJsonSource
    private fun fc(l: List<Feature>) = FeatureCollection.fromFeatures(l)
    private fun pt(ll: LL) = Point.fromLngLat(ll.lon, ll.lat)

    /* ------------------------------ moteur → carte ------------------------------ */
    fun toutChange() = toutDessiner()
    private fun toutDessiner() { carteChange(); bornesChange(); peagesChange(); traficChange(); vigilChange() }

    fun carteChange() {
        if (style == null) return
        val g = donnees.trace
        if (g != null) {
            conduite = false
            if (g !== trace) nouveauTrace(g, max(0.0, donnees.sGps))
            val v = if (combine) 0 else donnees.vue
            val m = when (v) { 1 -> "etape"; 2 -> "trajet"; else -> "suivi" }
            if (m != mode || v != 0) { mode = m; libreJusque = 0; recadrer() }
        } else {
            if (trace != null) { trace = null; blocs = emptyList(); src("trace")?.setGeoJson(fc(emptyList())); src("proche")?.setGeoJson(fc(emptyList())); src("contourne")?.setGeoJson(fc(emptyList())); filtres(-1); sFix = -1.0; sAff = -1.0; mode = "suivi"; zoomPlus = 0.0
                if (donnees.enRoute ?: (vFix > 4.2)) { conduite = true; lentA = SystemClock.uptimeMillis() } }     // « Fin » en roulant : la conduite continue
            else if (donnees.enRoute == true) conduite = true
            reperes(if (donnees.variantes.isNotEmpty()) donnees.arretsApercu else emptyList())
            if (!combine) src("bornes")?.setGeoJson(points(donnees.bornes))
            variantes()
            if (mode != "libre") { mode = "suivi"; recadrer() }
        }
        noms(); dessinerFleche(); traficChange(); vigilChange(); demander()
    }
    /** Guidage : moins de noms sur la carte (hameaux, quartiers, commerces), pour lire ceux des rues. */
    private fun noms() { val v = P.visibility(if (trace != null) Property.NONE else Property.VISIBLE); for (id in listOf("place_minor", "poi_major")) style?.getLayer(id)?.setProperties(v)
        // aperçu d'un trajet : pas de bornes, elles cacheraient le tracé
        style?.getLayer("semis")?.minZoom = if (trace != null) 9f else 0f }
    private fun variantes() {
        val l = if (trace == null) donnees.variantes else emptyList(); val ch = donnees.choisie
        src("variantes")?.setGeoJson(fc(l.mapIndexed { i, v -> Feature.fromGeometry(LineString.fromLngLats(v.c.map(::pt))).apply { addNumberProperty("choisi", if (i == ch) 1 else 0) } }
            .sortedBy { it.getNumberProperty("choisi").toInt() }))
        // durée de chaque variante en bulle sur son tracé (choisie au milieu, les autres plus loin pour ne pas se chevaucher)
        val s = style ?: return
        val f = ArrayList<Feature>()
        if (!combine) l.forEachIndexed { i, v ->
            val c = v.c; val min = v.min; if (c.size < 2 || min <= 0) return@forEachIndexed
            val choisi = i == ch
            val p = aLaFraction(c, if (choisi) .5 else .62 + .08 * (i % 3))
            val txt = if (min >= 60) "${min / 60} h ${(min % 60).toString().padStart(2, '0')}" else "$min min"
            val id = "duree-$i-${if (choisi) 1 else 0}-$txt"
            if (s.getImage(id) == null) s.addImage(id, x2(bulleDuree(txt, choisi)))
            f += Feature.fromGeometry(pt(p)).apply { addStringProperty("img", id); addNumberProperty("choisi", if (choisi) 1 else 0) }
        }
        src("durees")?.setGeoJson(fc(f))
    }
    private fun reperes(l: List<Arret>) {
        src("reperes")?.setGeoJson(fc(l.map { a -> Feature.fromGeometry(Point.fromLngLat(a.lon, a.lat)).apply { addStringProperty("img", if (a.final) "rep-fin" else if (a.recharge) "rep-recharge" else "rep-etape") } }))
    }
    private fun points(l: List<Pair<LL, String>>) = fc(if (combine) emptyList() else l.map { (ll, e) -> Feature.fromGeometry(pt(ll)).apply { addStringProperty("e", e) } })
    fun bornesChange() { if (!combine && style != null) src("semis")?.setGeoJson(points(donnees.semis)) }

    /** Prix des péages du tracé suivi, en bulles pointées vers la route. */
    fun peagesChange() {
        val s = style ?: return; if (combine) return
        src("peages")?.setGeoJson(fc(donnees.peages.map { (ll, t) ->
            val id = "peage-$t"; if (s.getImage(id) == null) s.addImage(id, x2(bullePeage(t)))
            Feature.fromGeometry(pt(ll)).apply { addStringProperty("img", id) } }))
    }
    /** Info trafic : seulement les événements du tracé suivi ou de la variante choisie, une icône par événement. */
    fun traficChange() {
        if (combine || style == null) return
        src("trafic")?.setGeoJson(fc(donnees.trafic().map { x -> Feature.fromGeometry(pt(x.ll)).apply { addStringProperty("img", "tri-${x.cle}"); addNumberProperty("rk", x.rang) } }))
    }
    /** Zones de vigilance : pictogramme au début de chaque zone du tracé suivi, sinon de la variante choisie. */
    fun vigilChange() {
        if (combine || style == null) return
        src("vigil")?.setGeoJson(fc(donnees.vigil().map { (ll, v) -> vigilF(ll, v) }))
    }
    private fun vigilF(ll: LL, v: Int?) = Feature.fromGeometry(pt(ll)).apply { addStringProperty("img", "vigil-${if (v != null && v in LIMITES) v else 0}") }

    /* ----- pastilles de l'écran central, poussées par la source ----- */
    fun pastilleVitesse(kmh: Int, limite: Int) { val p = pastilles ?: return; p.vitesse = kmh; p.limite = limite; p.invalidate() }
    fun pastilleRue(t: String) { val p = pastilles ?: return; if (p.rue != t) { p.rue = t; p.invalidate() } }
    fun pastilleTrafic(icone: String?, texte: String?) {
        val p = pastilles ?: return
        p.alerte = texte; p.alerteIcone = icone?.let { k -> runCatching { ctx.assets.open("assets/trafic/$k.png").use { BitmapFactory.decodeStream(it) } }.getOrNull() }
        p.invalidate()
    }
    fun pastilleVigil(texte: String?, dans: Boolean, limite: Int, reste: Float) {
        val p = pastilles ?: return
        p.vigil = texte; p.vigilDans = dans; p.vigilLimite = limite; p.vigilReste = reste; p.invalidate()
    }

    /** Nouvelle position (GPS) : abscisse sur le tracé en guidage, sinon position libre. */
    fun position() {
        val f = donnees.position; val s = donnees.sGps
        // la même position peut être renvoyée (changement de vue, de boussole) : la prédiction part toujours de sa réception
        val neuve = f == null || repos.let { it == null || it.lon != f.lon || it.lat != f.lat } || (trace != null && s != sFix)
        if (trace != null && s >= 0) {
            if (sFix < 0) sAff = -1.0                    // retour sur le tracé : on s'y place directement, raccord en douceur
            if (s < max(sAff, effaceMax) - 60) { sAff = -1.0; effaceMax = s; effaceA = -1.0 }     // retour en arrière (demi-tour, GPS aberrant) : le tracé réapparaît devant la voiture
            sFix = s
        } else sFix = -1.0
        vFix = donnees.vGps; if (neuve) tFix = SystemClock.uptimeMillis()
        repos = f
        if (donnees.enRoute != null) { if (!conduite && donnees.enRoute == true && trace == null) { conduite = true; aff = null }; if (trace != null) conduite = false }
        else if (f != null && trace == null && donnees.variantes.isEmpty() && donnees.bornes.isEmpty()) {
            val v = f.vitesse ?: 0.0; vite = if (v > 4.2) vite + 1 else 0
            if (v > .8) lentA = tFix
            if (!conduite && vite >= 2) { conduite = true; aff = null; zoomSuivi = carte?.cameraPosition?.zoom ?: 14.0; camEnvoyee = null }
            else if (conduite && tFix - lentA > 90_000) { conduite = false; aff = null; if (mode == "suivi") recadrer() }
            if (!conduite && mode == "suivi") suivreRepos(f)
        } else { conduite = false; vite = 0 }
        dessinerFleche(); demander()
    }
    private fun enConduite() = conduite && trace == null && mode == "suivi" && donnees.variantes.isEmpty() && donnees.bornes.isEmpty()

    /* ------------------------------ tracé effacé derrière la voiture ------------------------------ */
    private fun nouveauTrace(r: Trace, s: Double) {
        trace = r; sFix = s; sAff = -1.0; effaceMax = s; effaceA = -1.0; blocCourant = -1; mode = "suivi"; libreJusque = 0; zoomPlus = 0.0
        decouper(r); envoyerTrace()
    }
    /** Tronçons de 3 km, coupés aussi au début et à la fin des détours ; t : 0 trace principale, 1 détour prévu, 2 détour engagé, 3 avant le dernier arrêt atteint, 4 caché. */
    private fun decouper(r: Trace) {
        val dets = donnees.detours; debut = donnees.debut.coerceIn(0, r.n - 2); val coupes = dets.flatMapTo(hashSetOf(debut)) { listOf(it.a, it.b) }
        val l = ArrayList<Bloc>(); var i = 0
        while (i < r.n - 1) {
            var b = i + 1; while (b < r.n - 1 && r.cum[b] - r.cum[i] < 3000 && b !in coupes) b++
            l += Bloc(l.size, i, b, r.cum[i], if (i < debut) 3 else dets.firstOrNull { i >= it.a && i < it.b }?.t ?: 0); i = b
        }
        blocs = l
    }
    /** Détour prévu, pris ou terminé : le tracé ne change pas, seulement son dessin. */
    fun detoursChange() { val r = trace ?: return; if (r !== donnees.trace) return; decouper(r); envoyerTrace(); demander() }
    /** Tracé, repères et effacement envoyés au style courant (nouveau tracé, ou style rechargé). */
    private fun envoyerTrace() {
        val r = trace ?: return
        src("trace")?.setGeoJson(fc(blocs.map { b -> Feature.fromGeometry(LineString.fromLngLats((b.a..b.b).map { pt(r.c[it]) })).apply { addNumberProperty("i", b.i); addNumberProperty("t", b.t) } }))
        src("contourne")?.setGeoJson(fc(donnees.contournes.filter { it.c.size > 1 }.map { x -> Feature.fromGeometry(LineString.fromLngLats(x.c.map(::pt))).apply { addNumberProperty("p", if (x.passee) 1 else 0) } }))
        reperes(r.arrets); src("variantes")?.setGeoJson(fc(emptyList())); src("durees")?.setGeoJson(fc(emptyList())); src("bornes")?.setGeoJson(fc(emptyList()))
        blocCourant = -1; effaceA = -1.0; effacer(effaceMax); flecheVue = null; src("fleche")?.setGeoJson(fc(emptyList())); dessinerFleche()
    }
    /** Tronçons entièrement parcourus (rang < k). */
    private fun filtres(k: Int) {
        val s = style ?: return
        for (id in listOf("passe", "passe-b")) (s.getLayer(id) as? LineLayer)?.setFilter(if (k <= 0) rien() else Expression.all(Expression.lt(get("i"), literal(k)), Expression.neq(get("t"), literal(3)), Expression.neq(get("t"), literal(4))))
    }
    private fun effacer(d: Double) {
        val r = trace ?: return; if (style == null || blocs.isEmpty()) return
        effaceMax = max(effaceMax, d)
        var k = blocs.size - 1; while (k > 0 && blocs[k].d0 > effaceMax) k--
        // « proche » part du tronçon précédent : il couvre encore la ligne vive pendant que le filtre s'applique
        val k0 = max(0, k - 1)
        if (k != blocCourant) { filtres(k0); blocCourant = k; effaceA = -1.0 }
        val mpp = 156543.03 * cos(r.c[0].lat * PI / 180) / 2.0.pow(carte?.cameraPosition?.zoom ?: 15.0) / ech
        if (effaceA >= 0 && abs(effaceMax - effaceA) < max(.3, mpp)) return
        effaceA = effaceMax
        val p = r.pointA(effaceMax); val fin = min(p.i, r.n - 2)
        val l = (max(blocs[k0].a, debut)..fin).mapTo(ArrayList()) { pt(r.c[it]) }; l += pt(p.ll)
        if (l.size < 2) { src("proche")?.setGeoJson(fc(emptyList())); return }
        src("proche")?.setGeoJson(Feature.fromGeometry(LineString.fromLngLats(l)))
    }

    /* ------------------------------ caméra ------------------------------ */
    private fun libreH(): Double = max(60.0, vue.height - marges[1] - marges[3].toDouble())
    private fun padSuivi(): DoubleArray { val h = vue.height.toDouble()
        return doubleArrayOf(marges[0].toDouble(), min(h - marges[3] - 50 * dens, marges[1] + libreH() * (donnees.hautSuivi ?: if (combine) .56 else .66)), marges[2].toDouble(), marges[3].toDouble()) }
    private fun padZone() = doubleArrayOf(marges[0].toDouble(), marges[1].toDouble(), marges[2].toDouble(), marges[3].toDouble())

    private fun animer(ms: Long) { animeJusque = SystemClock.uptimeMillis() + ms + 100; plafond(60); demander() }
    private fun plafond(n: Int) { if (n != plafondFps) { plafondFps = n; vue.setMaximumFps(n) } }

    private fun cadrer(pts: List<LL>, ms: Int = 500) {
        val m = carte ?: return; if (pts.isEmpty()) return
        val b = LatLngBounds.Builder(); pts.forEach { b.include(LatLng(it.lat, it.lon)) }
        if (pts.size == 1) b.include(LatLng(pts[0].lat + 1e-4, pts[0].lon + 1e-4))
        val w = vue.width; val h = vue.height
        var l = marges[0] + 36 * dens; var r = marges[2] + 36 * dens; var t = marges[1] + 48 * dens; var bo = marges[3] + 28 * dens
        if (l + r > w - 60 * dens) { l = 20 * dens; r = 20 * dens }
        if (t + bo > h - 60 * dens) { t = 12 * dens; bo = 12 * dens }
        camEnvoyee = null
        m.moveCamera(CameraUpdateFactory.paddingTo(0.0, 0.0, 0.0, 0.0))
        val c = m.getCameraForLatLngBounds(b.build(), intArrayOf(l.toInt(), t.toInt(), r.toInt(), bo.toInt()), 0.0, 0.0)
        if (c != null && c.zoom > 16.0) m.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(c).zoom(16.0).build()), ms)
        else m.animateCamera(CameraUpdateFactory.newLatLngBounds(b.build(), 0.0, 0.0, l.toInt(), t.toInt(), r.toInt(), bo.toInt()), ms)
        animer(ms.toLong())
    }
    private fun recadrer() {
        val m = carte ?: return; if (style == null) return
        val r = trace
        if (r != null) {
            val s0 = max(0.0, if (sFix >= 0) sFix else sAff)
            when (mode) {
                "trajet" -> cadrer(r.c.subList(r.segment(s0), r.n))
                "etape" -> { val fin = donnees.finEtape ?: r.total; cadrer(r.c.subList(r.segment(s0), min(r.n, r.segment(fin) + 2))) }
                else -> { camEnvoyee = null; demander() }
            }
            return
        }
        if (mode == "libre") return
        val va = donnees.variantes
        if (va.isNotEmpty()) return cadrer(va.flatMap { it.c })
        val bo = donnees.bornes
        if (bo.isNotEmpty()) return cadrer(bo.map { it.first } + listOfNotNull(donnees.position?.let { LL(it.lon, it.lat) }))
        if (conduite) { camEnvoyee = null; demander(); return }
        donnees.position?.let { f ->
            m.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(f.lat, f.lon)).zoom(14 + zoomPlus).bearing(0.0).tilt(0.0).padding(padZone()).build()), 500)
            animer(500)
        }
    }
    /** Hors guidage : la caméra ne suit la voiture que si elle s'écarte de plus de 2 px du centre (le GPS immobile bouge un peu). */
    private fun suivreRepos(f: Position) {
        val m = carte ?: return; val c = m.cameraPosition; val z = 14 + zoomPlus; val t = c.target ?: return
        val cl = cos(f.lat * PI / 180); val mpp = 156543.03 * cl / 2.0.pow(z) / dens
        val ecart = hypot((f.lon - t.longitude) * 111320 * cl, (f.lat - t.latitude) * 110540)
        val pad = c.padding; val memes = pad != null && padZone().indices.all { abs(pad[it] - padZone()[it]) < .5 }
        if (memes && abs(c.zoom - z) < .01 && abs(c.bearing) < .1 && c.tilt < .1 && ecart < 2 * mpp) return
        m.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder().target(LatLng(f.lat, f.lon)).zoom(z).bearing(0.0).tilt(0.0).padding(padZone()).build()), 900)
        animer(900)
    }

    /* ----- gestes et boutons (écran central) ----- */
    private fun toucher() {
        val t = SystemClock.uptimeMillis()
        // téléphone : c'est la page qui rappelle le suivi (bouton « Recentrer », délai, aperçus)
        if (auGeste == null && (trace != null || conduite)) libreJusque = t + 10_000
        mode = "libre"; camEnvoyee = null; fluideJusque = t + 400; plafond(60); demander()
    }
    fun zoom(d: Int) {
        val m = carte ?: return
        if ((trace != null || enConduite()) && mode == "suivi") { zoomPlus = (zoomPlus + d).coerceIn(-3.0, 3.0); camEnvoyee = null; demander(); return }
        if (trace == null && mode == "suivi" && donnees.variantes.isEmpty() && donnees.bornes.isEmpty()) { zoomPlus = (zoomPlus + d).coerceIn(-6.0, 4.0); recadrer(); return }
        toucher(); m.animateCamera(CameraUpdateFactory.zoomBy(d.toDouble()), 250); animer(250)
    }
    fun glisser(dx: Float, dy: Float) { val m = carte ?: return; toucher(); m.scrollBy(-dx, -dy, 0); demander() }
    fun echelle(x: Float, y: Float, f: Float) {
        val m = carte ?: return; toucher()
        m.moveCamera(if (x >= 0 && y >= 0) CameraUpdateFactory.zoomBy(log2(max(.2, f.toDouble())), android.graphics.Point(x.toInt(), y.toInt())) else CameraUpdateFactory.zoomBy(log2(max(.2, f.toDouble()))))
        demander()
    }
    fun recentrer() { orient = donnees.orient; mode = if (trace != null) when (if (combine) 0 else donnees.vue) { 1 -> "etape"; 2 -> "trajet"; else -> "suivi" } else "suivi"; libreJusque = 0; zoomPlus = 0.0; geste = false; camEnvoyee = null; carte?.cancelTransitions(); recadrer() }

    /* ------------------------------ boucle d'images ------------------------------ */
    private val image = Choreographer.FrameCallback { t -> etape(t / 1_000_000) }
    private var demande = false
    private fun demander() { if (actif && !enPause && !demande) { demande = true; Choreographer.getInstance().postFrameCallback(image) } }

    private fun etape(t: Long) {
        demande = false
        if (!actif || enPause) return
        val maint = SystemClock.uptimeMillis()
        if (t < prochaine && maint >= animeJusque) { demander(); return }
        val dt = if (dernier == 0L) 0.0 else min(.6, (t - dernier) / 1000.0); dernier = t
        val m = carte ?: return; val r = trace
        if (libreJusque in 1..maint) { libreJusque = 0; mode = "suivi"; camEnvoyee = null }

        // position affichée : prédite sur le tracé en guidage, sinon dernière position GPS
        // cap : tangente au tracé sous la voiture. La flèche est fixe à l'écran et toujours dans l'axe de la route, c'est la
        // carte qui tourne dessous ; lissage de 0,1 s seulement (raccords), compensé par la même avance.
        val ici: LL; val capCible: Double; val v: Double; val tau: Double; val libre = enConduite()
        if (r != null && sFix >= 0) {
            val pred = min(r.total, sFix + vFix * min(1.5, (maint - tFix) / 1000.0))
            sAff = if (sAff < 0) pred else max(sAff, sAff + (pred - sAff) * min(1.0, dt * 4))
            val sur = r.pointA(sAff).ll
            if (!colle) { colle = true; raccord = montre?.takeIf { Geo.dist(it, sur) < 300 }; raccordA = maint }
            ici = raccord?.let { a -> val e = ((maint - raccordA) / 400.0).coerceIn(0.0, 1.0).let { b -> b * (2 - b) }; if (e >= 1) raccord = null
                LL(a.lon + (sur.lon - a.lon) * e, a.lat + (sur.lat - a.lat) * e) } ?: sur
            aff = ici; v = vFix; capCible = r.tangente(sAff + v * .1, (v * .5).coerceIn(6.0, 14.0)); tau = .1
            effacer(sAff)
        } else {
            val f = repos ?: donnees.position ?: run { plafond(if (maint < animeJusque) 60 else 30); if (maint < animeJusque) demander(); return }
            v = if (r != null || libre) vFix else f.vitesse ?: 0.0; tau = .35
            capCible = f.cap?.takeIf { v > 1.5 } ?: (if (capCam.isNaN()) f.cap ?: 0.0 else capCam)
            if (r != null || libre) {
                // hors du tracé ou sans trajet : la position du GPS, prolongée dans son sens
                val m1 = v * min(1.5, (maint - tFix) / 1000.0); val k = capCible * PI / 180
                val but = LL(f.lon + m1 * sin(k) / (111320 * cos(f.lat * PI / 180)), f.lat + m1 * cos(k) / 110540); val e = 1 - exp(-dt / .4)
                ici = aff?.takeIf { Geo.dist(it, but) < 300 }?.let { LL(it.lon + (but.lon - it.lon) * e, it.lat + (but.lat - it.lat) * e) } ?: but; aff = ici
            } else ici = LL(f.lon, f.lat)
            colle = false; raccord = null
        }
        montre = ici
        capCam = if (capCam.isNaN()) capCible else capCam + Geo.tourne(capCam, capCible) * (1 - exp(-dt / tau))
        val brg = if (r != null || libre) capCam else capCible

        val suivi = flecheFixe != null && (r != null || libre) && mode == "suivi" && style != null
        if (!suivi) fermerFleche()
        val bouge = voiture?.let { abs(it[0] - ici.lon) > 1e-6 || abs(it[1] - ici.lat) > 1e-6 || abs(Geo.tourne(it[2], brg)) > .1 } ?: true
        if (bouge) { voiture = doubleArrayOf(ici.lon, ici.lat, brg); if (!suivi) src("voiture")?.setGeoJson(Feature.fromGeometry(pt(ici)).apply { addNumberProperty("cap", brg) }) }

        var zoom = m.cameraPosition.zoom
        if ((r != null || libre) && mode == "suivi" && dt > 0) {
            var z = Phrases.zoomVitesse(v)
            if (r != null) z = max(z, donnees.zoomManoeuvre)
            if (combine) z -= .2
            zoomSuivi += (z - zoomSuivi) * min(1.0, dt * .8)
            val d3 = orient != "2d"
            zoom = zoomSuivi + zoomPlus - if (d3) 0.0 else .3
            val pad = if (d3) padSuivi() else padZone()
            // 2D : nord en haut, voiture au centre de la zone libre (seule la flèche tourne) ; 3D : cap en haut, voiture basse
            val cam = CameraPosition.Builder().target(LatLng(ici.lat, ici.lon)).bearing(if (d3) capCam else 0.0).tilt(if (d3) 52.0 else 0.0).zoom(zoom).padding(pad).build()
            if (!memeCam(cam, camEnvoyee)) { camEnvoyee = cam; m.moveCamera(CameraUpdateFactory.newCameraPosition(cam)); images++ }
            poserFleche(pad, capCam, d3)
            defilement(dt, ici, zoom, d3, v)
        } else if (dt > 0) { capPrec = null; zPrec = null; defilement(dt, ici, zoom, false, v) }

        // cadence : environ 2 px de défilement par image, entre MINI et ipsMax ; aucune image à l'arrêt
        val anime = maint < animeJusque
        val ips = if (anime) 60.0 else if (v < .5 && !bouge) 0.0 else (ecran / 2).coerceIn(min(ipsMax, if (combine) 4.0 else 8.0), ipsMax)
        val fluide = maint < fluideJusque
        plafond(if (fluide) 60 else if (ips > 0) kotlin.math.ceil(ips).toInt() + 1 else 30)
        if (anime) demander()
        else if (fluide) { prochaine = t + 60; demander() }
        else if (ips > 0 || ((r != null || libre) && vFix > .5)) { prochaine = t + (1000 / max(ips, 4.0)).toLong() - 4; demander() }
    }
    /** Défilement estimé à l'écran (px/s) : translation, rotation au bord, zoom ; monte tout de suite, redescend en 0,5 s. */
    private fun defilement(dt: Double, ll: LL, zoom: Double, d3: Boolean, v: Double) {
        val R = .5 * hypot(vue.width.toDouble(), vue.height.toDouble()) / dens
        val mpp = 156543.03 * cos(ll.lat * PI / 180) / 2.0.pow(zoom)
        val tr = v / mpp * (if (d3) 1.8 else 1.0)
        val rot = if (d3) capPrec?.let { Geo.ecartCap(capCam, it) * PI / 180 * R / dt } ?: 0.0 else 0.0
        val zm = zPrec?.let { abs(zoom - it) * ln(2.0) * R / dt } ?: 0.0
        capPrec = if (d3) capCam else null; zPrec = zoom
        ecran = max(tr + rot + zm, ecran * exp(-dt / .5))
    }
    private fun memeCam(a: CameraPosition, b: CameraPosition?): Boolean {
        if (b == null) return false
        val pa = a.padding; val pb = b.padding
        return abs(a.zoom - b.zoom) < .002 && Geo.ecartCap(a.bearing, b.bearing) < .05 && abs(a.tilt - b.tilt) < .05 &&
            abs(a.target!!.latitude - b.target!!.latitude) < 1e-6 && abs(a.target!!.longitude - b.target!!.longitude) < 1e-6 &&
            (pa?.contentEquals(pb) ?: (pb == null))
    }

    /* ------------------------------ outils ------------------------------ */
    private fun aLaFraction(c: List<LL>, f: Double): LL {
        val d = DoubleArray(c.size); for (k in 1 until c.size) d[k] = d[k - 1] + hypot(c[k].lon - c[k - 1].lon, c[k].lat - c[k - 1].lat)
        val h = d.last() * f; var k = 1; while (k < c.size - 1 && d[k] < h) k++
        val t = if (d[k] > d[k - 1]) (h - d[k - 1]) / (d[k] - d[k - 1]) else 0.0
        return LL(c[k - 1].lon + t * (c[k].lon - c[k - 1].lon), c[k - 1].lat + t * (c[k].lat - c[k - 1].lat))
    }
    private fun aLaDistance(c: List<LL>, cum: DoubleArray, d: Double): LL {
        var i = 0; while (i < c.size - 2 && cum[i + 1] < d) i++
        val L = cum[i + 1] - cum[i]; val t = if (L > 0) ((d - cum[i]) / L).coerceIn(0.0, 1.0) else 0.0
        return LL(c[i].lon + t * (c[i + 1].lon - c[i].lon), c[i].lat + t * (c[i + 1].lat - c[i].lat))
    }

    /** Flèche de la voiture : disque bleu, flèche et bord blancs ; couleurs inversées sur carte sombre (CAR_SVG dans app.js). */
    private fun fleche(): Bitmap {
        val n = 192; val b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG); val k = n / 48f
        val bleu = Color.parseColor("#1a73e8"); val (bord, fond) = if (sombre()) bleu to Color.WHITE else Color.WHITE to bleu
        p.setShadowLayer(3 * k, 0f, 1.5f * k, Color.argb(90, 0, 0, 0)); p.color = bord; c.drawCircle(24 * k, 24 * k, 20 * k, p); p.clearShadowLayer()
        p.color = fond; c.drawCircle(24 * k, 24 * k, 17.4f * k, p)
        p.color = bord; c.drawPath(Path().apply { moveTo(24 * k, 10.5f * k); lineTo(35.5f * k, 35 * k); lineTo(24 * k, 29.6f * k); lineTo(12.5f * k, 35 * k); close() }, p)
        return b
    }
    /** Repères du site (bulle de 30×38) : arrivée (drapeau), étape (point), recharge (éclair sur vert), dessinés à 2x. */
    private fun repere(fond: String, type: Int): Bitmap {
        val k = 2f; val b = Bitmap.createBitmap((30 * k).toInt(), (38 * k).toInt(), Bitmap.Config.ARGB_8888); val c = Canvas(b); c.scale(k, k)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val bulle = Path().apply { moveTo(15f, 37f); cubicTo(9f, 29f, 2f, 23f, 2f, 14.5f); arcTo(RectF(2f, 1.5f, 28f, 27.5f), 180f, 180f); cubicTo(28f, 23f, 21f, 29f, 15f, 37f); close() }
        p.setShadowLayer(1.5f, 0f, 1f, Color.argb(90, 0, 0, 0)); p.color = Color.parseColor(fond); c.drawPath(bulle, p); p.clearShadowLayer()
        when (type) {
            0 -> { p.style = Paint.Style.STROKE; p.strokeWidth = 2f; p.color = Color.parseColor("#1b1c1c"); p.strokeJoin = Paint.Join.ROUND; p.strokeCap = Paint.Cap.ROUND
                c.drawPath(Path().apply { moveTo(10.5f, 22f); lineTo(10.5f, 8f); moveTo(10.5f, 8.5f); lineTo(20.5f, 8.5f); lineTo(18.5f, 12f); lineTo(20.5f, 15.5f); lineTo(10.5f, 15.5f) }, p) }
            1 -> { p.color = Color.parseColor("#1b1c1c"); c.drawCircle(15f, 14.5f, 4.5f, p) }
            else -> { p.color = Color.WHITE; c.drawPath(Path().apply { moveTo(16.5f, 6.5f); lineTo(9.5f, 16f); lineTo(14.5f, 16f); lineTo(13.5f, 22.5f); lineTo(20.5f, 13f); lineTo(15.5f, 13f); close() }, p) }
        }
        return b
    }
    /** Durée d'une variante : étiquette arrondie, bleue si choisie (dessinée à 2x). */
    private fun bulleDuree(txt: String, choisi: Boolean): Bitmap {
        val k = 2f; val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 16 * k; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        val w = p.measureText(txt) + 22 * k; val h = 28 * k; val m = 5 * k
        val b = Bitmap.createBitmap((w + 2 * m).toInt(), (h + 2 * m).toInt(), Bitmap.Config.ARGB_8888); val c = Canvas(b)
        val fond = if (choisi) "#5f9dff" else if (nuit()) "#24292b" else "#ffffff"; val enc = if (choisi) "#0b1b33" else if (nuit()) "#eef1f2" else "#1b1c1c"
        val r = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(fond); setShadowLayer(4 * k, 0f, 2 * k, Color.argb(90, 0, 0, 0)) }
        c.drawRoundRect(RectF(m, m, m + w, m + h), 11 * k, 11 * k, r)
        p.color = Color.parseColor(enc); c.drawText(txt, m + 11 * k, m + h / 2 - (p.descent() + p.ascent()) / 2, p)
        return b
    }
    /** Prix d'une portion à péage (.rt-toll-tag de la page) : bulle cerclée d'orange, pointe en bas. */
    private fun bullePeage(txt: String): Bitmap {
        val k = 2f; val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12.5f * k; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        val w = p.measureText(txt) + 20 * k; val h = 23 * k; val m = 2 * k; val pte = 5 * k
        val b = Bitmap.createBitmap((w + 2 * m).toInt(), (h + 2 * m + pte + 3 * k).toInt(), Bitmap.Config.ARGB_8888); val c = Canvas(b)
        val (fond, enc, cadre) = if (nuit()) Triple("#1d1f1f", "#ffd08a", "#f2a93b") else Triple("#fff1d6", "#7a4a00", "#e8901a")
        val x = m + w / 2; val f = Path().apply { addRoundRect(RectF(m, m, m + w, m + h), h / 2, h / 2, Path.Direction.CW) }
        f.op(Path().apply { moveTo(x - pte, m + h - k); lineTo(x, m + h + pte); lineTo(x + pte, m + h - k); close() }, Path.Op.UNION)
        c.drawPath(f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(fond) })
        c.drawPath(f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(cadre); style = Paint.Style.STROKE; strokeWidth = 1.5f * k })
        p.color = Color.parseColor(enc); c.drawText(txt, m + 10 * k, m + h / 2 - (p.descent() + p.ascent()) / 2, p)
        return b
    }
    /** Borne vue de près : pastille de la couleur de disponibilité, éclair sombre (44 px, soit 22). */
    private fun iconeBorne(fond: Int, bord: Int): Bitmap {
        val b = Bitmap.createBitmap(44, 44, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = bord; c.drawCircle(22f, 22f, 21f, p); p.color = fond; c.drawCircle(22f, 22f, 18.5f, p)
        val e = Path().apply { moveTo(13f, 2f); lineTo(4f, 14f); lineTo(11f, 14f); lineTo(10f, 22f); lineTo(19f, 10f); lineTo(12f, 10f); close() }
        c.translate(22f - 11.5f * 1.15f, 22f - 12f * 1.15f); c.scale(1.15f, 1.15f); p.color = Color.parseColor("#0f1a12"); c.drawPath(e, p)
        return b
    }
    /** Pictogramme de vigilance (js/vigilance.js) : panneau cerclé d'orange avec la limitation, sinon « ! » (64 px). */
    private fun iconeVigil(v: Int): Bitmap {
        val s = 64; val c0 = s / 2f; val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.setShadowLayer(3f, 0f, 1f, Color.argb(77, 0, 0, 0)); p.color = Color.WHITE; c.drawCircle(c0, c0, 29f, p); p.clearShadowLayer()
        p.color = Color.parseColor(ORANGE); c.drawCircle(c0, c0, 26.5f, p); p.color = Color.WHITE; c.drawCircle(c0, c0, 19.5f, p)
        if (v > 0) { p.color = Color.parseColor("#1c1c1c"); p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.DEFAULT_BOLD; p.textSize = if (v >= 100) 17f else 21f
            c.drawText(v.toString(), c0, c0 + 1 - (p.descent() + p.ascent()) / 2, p) }
        else { p.color = Color.parseColor(ORANGE); c.drawRoundRect(RectF(c0 - 3.2f, c0 - 12, c0 + 3.2f, c0 + 3), 3.2f, 3.2f, p); c.drawCircle(c0, c0 + 8.5f, 3.6f, p) }
        return b
    }

    /**
     * Pastilles hors carte de l'écran central (assets/auto/carte.html) : compteur de vitesse (74 px) avec la limitation
     * en cours toujours en coin, rouge au-delà de la limite ; anneau orange de vigilance qui se vide jusqu'à la fin de la
     * zone, distance, et limite de la zone en petit panneau orange si elle diffère de la limite en cours ; alerte trafic (icône et texte) en haut à gauche de la zone libre.
     */
    private inner class Pastilles(c: Context) : View(c) {
        var vitesse = -1; var limite = 0; var nuit = false; var rue = ""
        var alerte: String? = null; var alerteIcone: Bitmap? = null
        var vigil: String? = null; var vigilDans = false; var vigilLimite = 0; var vigilReste = 1f
        private val d = dens; private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun placer() = invalidate()
        override fun onDraw(c: Canvas) {
            val gauche = marges[0].toFloat(); val bas = height - marges[3].toFloat()
            if (vitesse >= 0) {
                val r = 37 * d; val cx = gauche + 12 * d + r; val cy = bas - 12 * d - r
                if (vigil != null) {
                    p.style = Paint.Style.STROKE; p.strokeWidth = 6 * d; val o = RectF(cx - r - 4 * d, cy - r - 4 * d, cx + r + 4 * d, cy + r + 4 * d)
                    p.alpha = 255; p.color = Color.argb(140, 60, 40, 10); c.drawArc(o, 0f, 360f, false, p)
                    p.color = Color.parseColor(ORANGE); if (!vigilDans) p.alpha = 128; c.drawArc(o, -90f, 360f * vigilReste, false, p); p.alpha = 255
                    p.style = Paint.Style.FILL
                }
                val trop = limite > 0 && vitesse > limite + 2
                p.setShadowLayer(8 * d, 0f, 2 * d, Color.argb(64, 0, 0, 0))
                p.color = if (trop) Color.parseColor("#d93036") else if (nuit) Color.parseColor("#24292b") else Color.WHITE; c.drawCircle(cx, cy, r, p); p.clearShadowLayer()
                val enc = if (trop) Color.WHITE else if (nuit) Color.parseColor("#f2f4f4") else Color.parseColor("#1b1c1c")
                p.color = enc; p.textAlign = Paint.Align.CENTER; p.typeface = Typeface.DEFAULT_BOLD; p.textSize = 26 * d; c.drawText(vitesse.toString(), cx, cy + 4 * d, p)
                p.typeface = Typeface.DEFAULT; p.textSize = 11 * d; p.alpha = 166; c.drawText("km/h", cx, cy + 18 * d, p); p.alpha = 255
                if (limite > 0) {
                    val lx = cx - r + 56 * d + 20 * d; val ly = cy - r - 16 * d + 20 * d
                    p.setShadowLayer(4 * d, 0f, d, Color.argb(51, 0, 0, 0)); p.color = Color.parseColor("#e5484d")
                    c.drawCircle(lx, ly, 20 * d, p); p.clearShadowLayer(); p.color = Color.WHITE; c.drawCircle(lx, ly, 15 * d, p)
                    p.color = Color.parseColor("#1b1c1c"); p.typeface = Typeface.DEFAULT_BOLD; p.textSize = 15 * d; c.drawText(limite.toString(), lx, ly - (p.descent() + p.ascent()) / 2, p)
                }
                vigil?.let { t ->
                    p.typeface = Typeface.DEFAULT_BOLD; p.textSize = 16 * d; p.textAlign = Paint.Align.LEFT
                    val pan = if (vigilLimite > 0 && vigilLimite != limite) 30 * d else 0f
                    val w = p.measureText(t) + 24 * d + pan; val x = cx - r + 92 * d; val y1 = cy + r - 2 * d
                    p.color = Color.parseColor("#1d1f1f"); p.setShadowLayer(8 * d, 0f, 2 * d, Color.argb(64, 0, 0, 0))
                    c.drawRoundRect(RectF(x, y1 - 32 * d, x + w, y1), 10 * d, 10 * d, p); p.clearShadowLayer()
                    p.color = Color.WHITE; c.drawText(t, x + 12 * d + pan, y1 - 16 * d - (p.descent() + p.ascent()) / 2, p)
                    if (pan > 0) {
                        val px = x + 20 * d; val py = y1 - 16 * d
                        p.color = Color.parseColor(ORANGE); c.drawCircle(px, py, 14 * d, p); p.color = Color.WHITE; c.drawCircle(px, py, 10 * d, p)
                        p.color = Color.parseColor("#1b1c1c"); p.textSize = 11 * d; p.textAlign = Paint.Align.CENTER; c.drawText(vigilLimite.toString(), px, py - (p.descent() + p.ascent()) / 2, p)
                    }
                }
            }
            if (rue.isNotEmpty()) {          // conduite sans trajet : nom de la route, en bas de la zone libre
                p.typeface = Typeface.DEFAULT_BOLD; p.textSize = 17 * d; p.textAlign = Paint.Align.LEFT; val x0 = gauche + 104 * d; val place = width - marges[2] - x0 - 12 * d
                var txt = rue; while (txt.length > 4 && p.measureText(txt) + 32 * d > place) txt = txt.dropLast(2) + "…"
                val w = p.measureText(txt) + 32 * d; val y = bas - 30 * d; val x = x0 + max(0f, (place - w) / 2)
                p.color = Color.parseColor("#143a7b"); p.setShadowLayer(8 * d, 0f, 2 * d, Color.argb(64, 0, 0, 0)); c.drawRoundRect(RectF(x, y - 20 * d, x + w, y + 20 * d), 19 * d, 19 * d, p); p.clearShadowLayer()
                p.color = Color.WHITE; c.drawText(txt, x + 16 * d, y - (p.descent() + p.ascent()) / 2, p)
            }
            alerte?.let { t ->
                p.typeface = Typeface.DEFAULT_BOLD; p.textSize = 18 * d; p.textAlign = Paint.Align.LEFT
                val maxW = (width - marges[0] - marges[2]) * .6f; var txt = t
                while (txt.length > 4 && p.measureText(txt) + 62 * d > maxW) txt = txt.dropLast(2) + "…"
                val x = gauche + 16 * d; val y = marges[1] + 16 * d; val w = p.measureText(txt) + 62 * d
                p.color = if (nuit) Color.parseColor("#24292b") else Color.WHITE; p.setShadowLayer(8 * d, 0f, 2 * d, Color.argb(64, 0, 0, 0))
                c.drawRoundRect(RectF(x, y, x + w, y + 46 * d), 23 * d, 23 * d, p); p.clearShadowLayer()
                alerteIcone?.let { c.drawBitmap(it, null, RectF(x + 5 * d, y + 5 * d, x + 41 * d, y + 41 * d), null) }
                p.color = if (nuit) Color.parseColor("#f2f4f4") else Color.parseColor("#1b1c1c"); c.drawText(txt, x + 51 * d, y + 23 * d - (p.descent() + p.ascent()) / 2, p)
            }
        }
    }

    companion object {
        private const val COTE = 56; private const val COTE_COMBINE = 49        // image de la voiture (dp) ; le disque en occupe 40/48
        private const val ORANGE = "#f08c00"
        private val LIMITES = listOf(20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120, 130)
        private val TRAFIC_ICONES = listOf("accident", "panne", "feu", "objet", "animal", "eboulement", "fermee", "sortie", "bouchon", "travaux", "manif", "neige", "brouillard", "vent", "inondation", "voie", "regle")
        private val RANG = mapOf("accident" to 6, "fermeture" to 5, "bouchon" to 4, "obstacle" to 3, "meteo" to 2, "travaux" to 1, "restriction" to 0)
        private val PAR_SOUS = mapOf("brokenDownVehicle" to "panne", "abandonedVehicle" to "panne", "vehicleOnFire" to "feu", "animalsOnTheRoad" to "animal",
            "objectOnTheRoad" to "objet", "peopleOnRoadway" to "objet", "rockfalls" to "eboulement", "fallenTrees" to "eboulement", "landslips" to "eboulement",
            "subsidence" to "eboulement", "flooding" to "inondation", "snowOnTheRoad" to "neige", "ice" to "neige", "blackIce" to "neige", "fog" to "brouillard",
            "strongWinds" to "vent", "demonstration" to "manif", "march" to "manif", "goSlowOperation" to "manif", "blockade" to "manif",
            "doNotUseExit" to "sortie", "doNotUseEntry" to "sortie", "serviceAreaClosed" to "sortie", "noOvertaking" to "regle", "weightRestrictionInOperation" to "regle")
        private val PAR_K = mapOf("accident" to "accident", "fermeture" to "fermee", "bouchon" to "bouchon", "travaux" to "travaux", "obstacle" to "objet", "meteo" to "neige", "restriction" to "voie")
        /** Cas d'un événement de trafic, comme iconKey de js/trafic.js (k : catégorie, ty : « Type/sousType » DATEX). */
        fun iconeTrafic(k: String, ty: String): String {
            val sub = PAR_SOUS[ty.split('/').getOrNull(1)]
            if (sub != null) {
                if (k == "accident" || k == "bouchon" || k == "travaux") return PAR_K.getValue(k)
                if (k == "fermeture" && sub != "sortie") return "fermee"
                if (k == "restriction" && sub !in listOf("regle", "manif", "sortie")) return "voie"
                return sub
            }
            return PAR_K[k] ?: "voie"
        }
    }
}
