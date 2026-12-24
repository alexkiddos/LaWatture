package fr.lawatture.auto.coeur

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Lieu(val nom: String, val detail: String, val lon: Double, val lat: Double) { val ll get() = LL(lon, lat) }
data class OptionsTrajet(val eviter: Set<String> = emptySet(), val vmax: Int = 0)
/** Point demandé ; passage = point de passage sans arrêt. */
data class Demande(val lon: Double, val lat: Double, val passage: Boolean = false)
class Variante(val id: String, val chemin: Chemin)

/** Lecture des réponses, séparée du réseau pour être testée sans lui. */
object Lecture {
    private fun JSONArray.ll(i: Int) = getJSONArray(i).let { LL(it.getDouble(0), it.getDouble(1)) }
    private fun coords(o: JSONObject?) = o?.optJSONArray("coordinates")?.let { a -> List(a.length()) { a.ll(it) } }.orEmpty()
    /** 3e coordonnée de chaque point (altitude), seulement si tous les points l'ont. */
    private fun alts(o: JSONObject?): List<Double>? = o?.optJSONArray("coordinates")?.let { a ->
        if (a.length() == 0 || (0 until a.length()).any { a.getJSONArray(it).length() < 3 }) null else List(a.length()) { a.getJSONArray(it).getDouble(2) } }
    private fun texte(o: JSONObject, k: String) = if (o.isNull(k)) "" else o.optString(k, "")
    fun chemin(p: JSONObject): Chemin {
        val ins = p.optJSONArray("instructions") ?: JSONArray()
        val det = p.optJSONObject("details"); val details = HashMap<String, List<Detail>>()
        for (k in listOf("street_ref", "toll", "max_speed", "roundabout")) det?.optJSONArray(k)?.let { a ->
            details[k] = List(a.length()) { i -> a.getJSONArray(i).let { Detail(it.getInt(0), it.getInt(1), if (it.isNull(2)) "" else it.get(2).toString()) } } }
        return Chemin(coords(p.getJSONObject("points")), p.optDouble("distance", 0.0), p.optDouble("time", 0.0),
            List(ins.length()) { i -> ins.getJSONObject(i).let { x -> val v = x.getJSONArray("interval")
                ConsigneBrute(x.getInt("sign"), texte(x, "street_name"), texte(x, "street_ref"), x.optInt("exit_number", 0), v.getInt(0), v.getInt(1), x.optDouble("distance", 0.0), x.optDouble("time", 0.0)) } },
            coords(p.optJSONObject("snapped_waypoints")), details, alts(p.getJSONObject("points")))
    }
    /** Polyligne (format Google/GraphHopper, précision 1e-5) → points, comme poly.dec dans app.js. */
    fun polyligne(t: String): List<LL> {
        val r = ArrayList<LL>(); var i = 0; var x = 0; var y = 0
        fun d(): Int { var v = 0; var sh = 0; var b: Int; do { b = t[i++].code - 63; v = v or ((b and 0x1f) shl sh); sh += 5 } while (b >= 0x20); return if (v and 1 != 0) (v shr 1).inv() else v shr 1 }
        while (i < t.length) { y += d(); x += d(); r += LL(x / 1e5, y / 1e5) }
        return r
    }
    /** Altitudes d'un tracé enregistré (champ « ele », au décimètre, par différences), comme poly.decZ dans app.js. */
    fun altitudes(t: String): List<Double> {
        val r = ArrayList<Double>(); var i = 0; var z = 0
        fun d(): Int { var v = 0; var sh = 0; var b: Int; do { b = t[i++].code - 63; v = v or ((b and 0x1f) shl sh); sh += 5 } while (b >= 0x20); return if (v and 1 != 0) (v shr 1).inv() else v shr 1 }
        while (i < t.length) { z += d(); r += z / 10.0 }
        return r
    }
    /** Tracé figé d'un trajet enregistré (« trace » de ve:plans, voir packPath dans app.js) : réponse GraphHopper, géométrie en polyligne. */
    fun trace(t: JSONObject): Chemin {
        val pts = polyligne(t.getString("points")); val z = t.optString("ele", "").takeIf { it.isNotEmpty() }?.let(::altitudes)?.takeIf { it.size == pts.size }
        val c = JSONArray(); pts.forEachIndexed { k, it -> c.put(JSONArray().put(it.lon).put(it.lat).apply { if (z != null) put(z[k]) }) }
        val p = JSONObject(t.toString()).put("points", JSONObject().put("coordinates", c))
            .put("snapped_waypoints", JSONObject().put("coordinates", t.optJSONArray("snapped_waypoints") ?: JSONArray()))
        return chemin(p)
    }
    /**
     * stations.json : { v, nets, rows: [[lon, lat, kw, points, [réseaux], [points par classe de puissance]], …] } ;
     * le rang sert d'identifiant. La 6e colonne manque dans les anciennes données.
     */
    fun bornes(j: JSONObject): List<Borne> {
        val nets = j.getJSONArray("nets"); val rows = j.getJSONArray("rows")
        return List(rows.length()) { i -> val r = rows.getJSONArray(i); val k = r.getJSONArray(4)
            val pc = r.optJSONArray(5)?.takeIf { it.length() == 4 }?.let { a -> IntArray(4) { a.optInt(it, 0) } }
            Borne(i, r.getDouble(0), r.getDouble(1), r.optDouble(2, 0.0), r.optInt(3, 0), List(k.length()) { nets.getString(k.getInt(it)) }, pc) }
    }
    /**
     * status.json : [rang, libres, renseignés, âge en minutes, [[classe, libres, renseignés], …]] ; plus de 7 jours = sans
     * donnée, comme sur le site. Le 5e élément (détail par classe de puissance) manque dans les anciennes données.
     */
    fun dispo(j: JSONObject, b: List<Borne>) {
        b.forEach { it.libres = null; it.suivis = 0; it.parClasse = null; it.age = 0 }
        val s = j.getJSONArray("s")
        for (i in 0 until s.length()) { val r = s.getJSONArray(i); val x = b.getOrNull(r.getInt(0)) ?: continue
            if (r.getInt(2) > 0 && r.optInt(3, 0) <= 7 * 1440) {
                x.libres = r.getInt(1); x.suivis = r.getInt(2); x.age = r.optInt(3, 0)
                r.optJSONArray(4)?.let { c -> x.parClasse = Array(4) { IntArray(2) }.also { o ->
                    for (k in 0 until c.length()) { val e = c.optJSONArray(k) ?: continue; val n = e.optInt(0, 0)
                        if (n in 1..4) o[n - 1] = intArrayOf(e.optInt(1, 0), e.optInt(2, 0)) } } }
            } }
    }
    fun details(j: JSONObject, b: List<Borne>) {
        val cols = j.getJSONArray("cols"); val ix = (0 until cols.length()).associateBy { cols.getString(it) }; val rows = j.getJSONArray("rows")
        for (i in 0 until rows.length()) { val r = rows.getJSONArray(i); val x = b.getOrNull(r.getInt(ix.getValue("i"))) ?: continue
            x.lieu = r.optString(ix.getValue("site"), ""); x.adresse = r.optString(ix.getValue("addr"), "") }
    }
}

/** Accès réseau. Toutes ces fonctions bloquent : à appeler hors du fil principal. */
class Api {
    private val gh = "https://api.lawatture.fr/route"
    private val data = "https://raw.githubusercontent.com/alexkiddos/LaWatture/data/"

    private fun ouvrir(url: String, corps: String? = null): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10000; c.readTimeout = 25000
            c.setRequestProperty("User-Agent", "LaWatture-AndroidAuto")
            if (corps != null) {
                c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(corps.toByteArray()) }
            }
            if (c.responseCode !in 200..299) {
                val e = c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw IOException(runCatching { JSONObject(e).getString("message") }.getOrDefault("réponse du serveur ${c.responseCode}"))
            }
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    fun chercher(q: String, centre: LL?): List<Lieu> {
        val c = centre ?: LL(2.4, 46.6); val t = URLEncoder.encode(q, "UTF-8")
        fun lire(u: String, f: (JSONObject) -> Pair<String, String>): List<Lieu> {
            val a = JSONObject(ouvrir(u)).optJSONArray("features") ?: JSONArray()
            return List(a.length()) { i -> val x = a.getJSONObject(i); val g = x.getJSONObject("geometry").getJSONArray("coordinates")
                val (n, d) = f(x.getJSONObject("properties")); Lieu(n, d, g.getDouble(0), g.getDouble(1)) }
        }
        return sansDoublons(try {
            lire("https://photon.komoot.io/api/?q=$t&bbox=-5.2,41.3,9.6,51.1&lat=${c.lat}&lon=${c.lon}&lang=fr&limit=7") { p ->
                val ville = p.optString("city").ifEmpty { p.optString("town") }.ifEmpty { p.optString("village") }
                var nom = p.optString("name").ifEmpty { p.optString("street") }
                if (p.has("housenumber") && p.has("street") && !p.has("name")) nom = p.optString("housenumber") + " " + p.optString("street")
                if (nom.isEmpty()) nom = ville
                nom to listOf(if (ville != nom) ville else "", p.optString("postcode")).filter { it.isNotEmpty() }.joinToString(" ")
            }
        } catch (e: Exception) {
            lire("https://data.geopf.fr/geocodage/search?q=$t&lat=${c.lat}&lon=${c.lon}&limit=7") { p ->
                p.optString("name").ifEmpty { p.optString("label") } to listOf(p.optString("postcode"), p.optString("city")).filter { it.isNotEmpty() }.joinToString(" ") }
        })
    }
    /** Même nom et même détail à moins de 2 km : un seul lieu (Photon rend souvent le lieu-dit et la localité). */
    fun sansDoublons(l: List<Lieu>): List<Lieu> = l.fold(ArrayList()) { acc, x ->
        if (acc.none { it.nom == x.nom && it.detail == x.detail && Geo.dist(it.ll, x.ll) < 2000 }) acc += x; acc }

    private fun regle(si: String, vararg v: Pair<String, Any>) = JSONObject().put("if", si).apply { v.forEach { put(it.first, it.second) } }
    private fun requete(pts: List<Demande>, o: OptionsTrajet, variante: String, details: List<String>): JSONObject {
        val prio = JSONArray(); val vit = JSONArray()
        if ("tolls" in o.eviter || variante == "eco") prio.put(regle("toll == ALL", "multiply_by" to if (variante == "eco") "0.02" else "0.1"))
        if ("highways" in o.eviter) prio.put(regle("road_class == MOTORWAY", "multiply_by" to "0.1"))
        if ("ferries" in o.eviter) prio.put(regle("road_environment == FERRY", "multiply_by" to "0"))
        if (o.vmax > 0) vit.put(regle("true", "limit_to" to o.vmax.toString()))
        val cm = JSONObject()
        if (prio.length() > 0) cm.put("priority", prio)
        if (vit.length() > 0) cm.put("speed", vit)
        if (variante == "court") cm.put("distance_influence", 200)
        val p = JSONObject().put("points", JSONArray(pts.map { JSONArray(listOf(it.lon, it.lat)) })).put("profile", "car")
            .put("points_encoded", false).put("instructions", true).put("locale", "fr").put("elevation", true).put("details", JSONArray(details))
        if (cm.length() > 0) p.put("custom_model", cm).put("ch.disable", true)
        if (pts.drop(1).dropLast(1).any { it.passage }) p.put("pass_through", true).put("ch.disable", true)
        if (variante == "autres") p.put("algorithm", "alternative_route").put("alternative_route.max_paths", 3)
            .put("alternative_route.max_weight_factor", 1.6).put("alternative_route.max_share_factor", 0.75)
        return p
    }
    private val complets = listOf("street_ref", "toll", "max_speed", "roundabout")
    private fun chemins(p: JSONObject): List<Chemin> {
        val a = JSONObject(ouvrir(gh, p.toString())).optJSONArray("paths") ?: JSONArray()
        if (a.length() == 0) throw IOException("Impossible de calculer l'itinéraire.")
        return List(a.length()) { Lecture.chemin(a.getJSONObject(it)) }
    }

    /** Variantes triées par durée, doublons retirés (1 % en distance et 1,5 min), 3 au plus, comme sur le site. */
    fun variantes(pts: List<Demande>, o: OptionsTrajet): List<Variante> {
        val ids = buildList { add("rapide"); if ("tolls" !in o.eviter) add("eco"); add("court"); if (pts.size == 2) add("autres") }
        val ex = java.util.concurrent.Executors.newFixedThreadPool(ids.size)
        try {
            var erreur: Throwable? = null
            val tout = ids.map { id -> id to ex.submit<List<Chemin>> {
                try { chemins(requete(pts, o, id, complets)) }
                catch (e: IOException) { if (id == "autres") chemins(requete(pts, o, id, complets).put("ch.disable", true)) else chemins(requete(pts, o, id, complets.take(2))) }
            } }.flatMap { (id, f) -> try { f.get().let { l -> if (id == "autres") l.drop(1) else l.take(1) }.map { Variante(id, it) } } catch (e: java.util.concurrent.ExecutionException) { erreur = e.cause; emptyList() } }
            if (tout.isEmpty()) throw erreur ?: IOException("Impossible de calculer l'itinéraire.")
            return tri(tout)
        } finally { ex.shutdown() }
    }
    fun tri(l: List<Variante>) = l.sortedBy { it.chemin.temps }.fold(listOf<Variante>()) { r, v ->
        if (r.any { Math.abs(it.chemin.distance - v.chemin.distance) < it.chemin.distance * .01 && Math.abs(it.chemin.temps - v.chemin.temps) < 90000 }) r else r + v }.take(3)

    /** Un seul tracé, avec le cap au départ (et à l'arrivée) pour éviter les demi-tours. */
    fun depuis(pts: List<Demande>, caps: List<Double?>, o: OptionsTrajet): Chemin {
        val base = requete(pts, o, "rapide", complets).put("ch.disable", true)
        if (caps.any { it != null }) try {
            val h = JSONArray(); pts.indices.forEach { i -> val c = caps.getOrNull(i); if (c != null) h.put(Phrases.rond(c) % 360) else h.put("NaN") }
            return chemins(JSONObject(base.toString()).put("headings", h).put("heading_penalty", 300)).first()
        } catch (_: IOException) { /* caps refusés par le serveur : second essai sans eux */ }
        return chemins(base).first()
    }

    fun bornes(): Pair<String, List<Borne>> = JSONObject(ouvrir(data + "stations.json")).let { it.getString("v") to Lecture.bornes(it) }
    fun dispo(v: String, b: List<Borne>): Boolean { val j = JSONObject(ouvrir(data + "status.json")); if (j.getString("v") != v) return false; Lecture.dispo(j, b); return true }
    /** Info trafic Bison Futé (outils/trafic_build.py). */
    fun trafic(): JSONObject = JSONObject(ouvrir(data + "trafic.json"))
    /** Zones de vigilance (outils/vigilance_build.py) : le texte brut, envoyé tel quel à la carte de la voiture. */
    fun vigilance(): String = ouvrir(data + "vigilance.json")
    fun details(v: String, tuile: String, b: List<Borne>) { val j = JSONObject(ouvrir(data + "details/$tuile.json")); if (j.getString("v") == v) Lecture.details(j, b) }
}
