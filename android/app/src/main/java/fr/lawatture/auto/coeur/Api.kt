package fr.lawatture.auto.coeur

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Lieu(val nom: String, val detail: String, val lon: Double, val lat: Double) { val ll get() = LL(lon, lat) }
/** [profil] : celui du trajet suivi, pour qu'un recalcul reste sur la variante choisie. */
data class OptionsTrajet(val eviter: Set<String> = emptySet(), val vmax: Int = 0, val profil: String? = null)
/** Point demandé ; passage = point de passage sans arrêt. */
data class Demande(val lon: Double, val lat: Double, val passage: Boolean = false)
class Variante(val id: String, val chemin: Chemin, val profil: String? = null)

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
        for (k in listOf("street_ref", "toll", "max_speed", "roundabout", "time", "street_destination", "road_class_link")) det?.optJSONArray(k)?.let { a ->
            details[k] = List(a.length()) { i -> a.getJSONArray(i).let { Detail(it.getInt(0), it.getInt(1), if (it.isNull(2)) "" else it.get(2).toString()) } } }
        return Chemin(coords(p.getJSONObject("points")), p.optDouble("distance", 0.0), p.optDouble("time", 0.0),
            List(ins.length()) { i -> ins.getJSONObject(i).let { x -> val v = x.getJSONArray("interval")
                ConsigneBrute(x.getInt("sign"), texte(x, "street_name"), texte(x, "street_ref"), x.optInt("exit_number", 0), v.getInt(0), v.getInt(1), x.optDouble("distance", 0.0), x.optDouble("time", 0.0),
                    texte(x, "street_destination"), texte(x, "street_destination_ref"), texte(x, "motorway_junction")) } },
            coords(p.optJSONObject("snapped_waypoints")), details, alts(p.getJSONObject("points")), p.optString("profil").ifEmpty { null })
    }
    /** Direction après un rond-point ou un virage, route rejointe au bout d'une bretelle : panneaux() dans js/routage.js. */
    fun panneaux(p: Chemin): Chemin {
        val liens = p.details["road_class_link"] ?: return p
        fun loin(a: Int, b: Int, max: Double): Boolean { var m = 0.0; var i = a; while (i < b && m <= max) { m += Geo.dist(p.coords[i], p.coords[i + 1]); i++ }; return m > max }
        val l = p.consignes.mapIndexed { k, x ->
            if (k == 0 || x.sign == 4 || x.sign == 5) return@mapIndexed x
            val anneau = if (x.sign == 6) p.details["roundabout"].orEmpty().firstOrNull { it.v == "true" && it.a <= x.a + 1 && it.b > x.a } ?: return@mapIndexed x else null
            val s = anneau?.b ?: x.a; var dest = x.dest; var ref = x.destRef
            if (dest.isEmpty()) p.details["street_destination"].orEmpty().firstOrNull { it.v.isNotEmpty() && it.b > s && it.a < maxOf(x.b, s + 1) }
                ?.let { if (!loin(s, it.a, if (anneau != null) 40.0 else 60.0)) dest = it.v }
            if (x.ref.isEmpty() && ref.isEmpty() && x.rue.isEmpty()) {
                val lien = liens.firstOrNull { it.v == "true" && it.a <= s && it.b > s }; val y = p.consignes.getOrNull(k + 1)
                if (lien != null && (y == null || y.sign == 4 || y.a >= lien.b) && !loin(s, lien.b, 2500.0))
                    p.details["street_ref"].orEmpty().firstOrNull { it.v.isNotEmpty() && it.b > lien.b }?.let { if (!loin(lien.b, it.a, 150.0)) ref = it.v }
            }
            if (dest == x.dest && ref == x.destRef) x else x.copy(dest = dest, destRef = ref)
        }
        return Chemin(p.coords, p.distance, p.temps, l, p.accroches, p.details - "street_destination" - "road_class_link", p.alt, p.profil)
    }
    /**
     * Vitesse maximale : durées allongées là où le profil prévoit plus vite, d'après le détail « time » (durée de chaque
     * portion), comme plafonner() dans js/routage.js.
     */
    fun plafonner(p: Chemin, vmax: Int): Chemin {
        val t = p.details["time"]; if (t == null || vmax <= 0) return p
        val plus = DoubleArray(p.consignes.size); var total = 0.0; var k = 0
        for (x in t) {
            val m = (x.a until x.b).sumOf { Geo.dist(p.coords[it], p.coords[it + 1]) }
            val d = m * 3600 / vmax - (x.v.toDoubleOrNull() ?: continue); if (d <= 0) continue
            while (k < plus.size - 1 && p.consignes[k + 1].a <= x.a) k++
            if (k < plus.size) plus[k] += d
            total += d
        }
        return Chemin(p.coords, p.distance, p.temps + total, p.consignes.mapIndexed { i, c -> c.copy(temps = c.temps + plus[i]) }, p.accroches, p.details - "time")
    }
    /**
     * Profil du serveur, comme profil() dans js/routage.js : « Éviter les péages » passe avant le profil du trajet suivi. La vitesse
     * maximale ne change pas le profil : les durées sont corrigées (plafonner), puis les variantes comparées (trier).
     */
    fun profil(o: OptionsTrajet) = if ("tolls" in o.eviter) "car_sans_peage" else o.profil ?: "car"
    /** Longueur à péage d'un tracé (m). */
    fun peage(c: Chemin) = c.details["toll"].orEmpty().filter { it.v.isNotEmpty() && !it.v.equals("no", true) }
        .sumOf { x -> (x.a until x.b).sumOf { Geo.dist(c.coords[it], c.coords[it + 1]) } }
    /**
     * Tri des variantes, même règle que trier() dans js/routage.js : « car » en tête, sauf si une autre va plus vite de plus
     * d'une minute ; les suivantes ne sont gardées que si elles font gagner des kilomètres (3 %, entre 1 et 15 km) ou 30 km de péage
     * face à chacune des précédentes, sans durer plus de 1,3 fois la première ; « sans péage » si la première est payante.
     */
    fun trier(l: List<Variante>): List<Variante> {
        class X(val v: Variante) { val t = v.chemin.temps; val d = v.chemin.distance; val p = peage(v.chemin) }
        val x = l.map(::X); val car = x.firstOrNull { it.v.id == "rapide" } ?: x.firstOrNull() ?: return emptyList()
        val vite = x.minByOrNull { it.t }!!; val tete = if (vite.t < car.t - 60000) vite else car; val r = mutableListOf(tete)
        for (y in x.filter { it !== tete }.sortedBy { it.t })
            if (if (y.v.id == "eco") tete.p > 0 && r.none { it.p < 1000 && it.t <= y.t + 60000 }
                else y.t <= tete.t * 1.3 && r.all { it.d - y.d >= (it.d * .03).coerceIn(1000.0, 15000.0) || it.p - y.p >= 30000 }) r += y
        return r.map { it.v }
    }
    /** Le tracé part-il à l'opposé du cap de la voiture ? (comme aContresens() dans js/guidage.js) */
    fun aContresens(p: Chemin, cap: Double): Boolean {
        val c = p.coords; var d = 0.0; var i = 0
        while (i < c.size - 1 && d < 40) { d += Geo.dist(c[i], c[i + 1]); i++ }
        return d >= 40 && Geo.ecartCap(Geo.cap(c[0], c[i]), cap) > 120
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
    private companion object { val ATTENTES = longArrayOf(1000, 3000) }
    private val gh = "https://api.lawatture.fr/route"
    private val data = "https://raw.githubusercontent.com/alexkiddos/LaWatture/data/"

    /** Réponse d'erreur du serveur (pas de nouvel essai, sauf 502/503/504 : serveur qui redémarre). */
    private class ReponseServeur(m: String, val code: Int) : IOException(m)

    /**
     * Réseau qui décroche (en voiture surtout) ou serveur qui redémarre : 2 nouveaux essais, après 1 s puis 3 s,
     * avant de signaler l'échec (« Réessayer »). Au pire ≈ 3 × 8 s de connexion + 4 s.
     */
    private fun ouvrir(url: String, corps: String? = null): String {
        for (k in 0..ATTENTES.size) {
            try { return ouvrir1(url, corps) }
            catch (e: IOException) { if (k == ATTENTES.size || e is ReponseServeur && e.code !in 502..504) throw e }
            Thread.sleep(ATTENTES[k])
        }
        error("inaccessible")
    }

    private fun ouvrir1(url: String, corps: String?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000; c.readTimeout = 25000
            c.setRequestProperty("User-Agent", "LaWatture-AndroidAuto")
            if (corps != null) {
                c.requestMethod = "POST"; c.doOutput = true; c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(corps.toByteArray()) }
            }
            if (c.responseCode !in 200..299) {
                val e = c.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                throw ReponseServeur(runCatching { JSONObject(e).getString("message") }.getOrDefault("réponse du serveur ${c.responseCode}"), c.responseCode)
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

    /**
     * Toujours le mode rapide de GraphHopper, comme js/routage.js : un profil préparé sur le serveur et aucun réglage dans la
     * requête (ni custom_model, ni ch.disable, ni headings, ni pass_through).
     */
    private fun requete(pts: List<Demande>, o: OptionsTrajet): JSONObject {
        val details = listOf("street_ref", "toll", "max_speed", "roundabout", "street_destination", "road_class_link") + if (o.vmax > 0) listOf("time") else emptyList()
        return JSONObject().put("points", JSONArray(pts.map { JSONArray(listOf(it.lon, it.lat)) })).put("profile", Lecture.profil(o))
            .put("points_encoded", false).put("instructions", true).put("locale", "fr").put("elevation", true).put("details", JSONArray(details))
    }
    private fun chemins(p: JSONObject, o: OptionsTrajet, strict: Boolean = false): List<Chemin> {
        val rep = try { ouvrir(gh, p.toString()) } catch (e: IOException) {
            // trajet suivi « Équilibré » ou « Économe » dont le profil manque sur le serveur : profil « car »
            if (strict || p.getString("profile") !in setOf("car_equilibre", "car_court") || e.message?.contains("does not exist") != true) throw e
            ouvrir(gh, JSONObject(p.toString()).put("profile", "car").toString())
        }
        val a = JSONObject(rep).optJSONArray("paths") ?: JSONArray()
        if (a.length() == 0) throw IOException("Impossible de calculer l'itinéraire.")
        return List(a.length()) { Lecture.panneaux(Lecture.plafonner(Lecture.chemin(a.getJSONObject(it)), o.vmax)) }
    }
    /**
     * Trois profils demandés en même temps (« car », « car_equilibre », « car_court »), puis le trajet sans péage seulement si « car »
     * emprunte des péages, comme variantes() dans js/routage.js. Que des requêtes rapides : pas d'« autres couloirs »
     * (alternative_route), 4 à 13 s pour Lille → Marseille sur le serveur. Une variante en échec est ignorée, sauf « car ».
     */
    fun variantes(pts: List<Demande>, o: OptionsTrajet): List<Variante> {
        fun une(id: String, q: OptionsTrajet, strict: Boolean = false) = Variante(id, chemins(requete(pts, q), q, strict).first(), Lecture.profil(q))
        if ("tolls" in o.eviter) return listOf(une("rapide", o))
        fun autre(id: String, profil: String) = runCatching { une(id, o.copy(profil = profil), true) }.getOrNull()
        val plus = java.util.Collections.synchronizedList(mutableListOf<Variante>())
        val fils = listOf("equilibre" to "car_equilibre", "court" to "car_court").map { (id, p) -> kotlin.concurrent.thread { autre(id, p)?.let(plus::add) } }
        val rapide = une("rapide", o.copy(profil = "car"))
        fils.forEach { it.join() }
        if (Lecture.peage(rapide.chemin) > 0) autre("eco", "car_sans_peage")?.let(plus::add)
        return Lecture.trier(listOf(rapide) + plus)
    }

    /**
     * Un seul tracé. Si [cap] (celui de la voiture) est à l'opposé du départ du tracé, le départ a sans doute été accroché à la
     * chaussée d'en face : nouvel essai 15 puis 30 m plus à droite, comme route() dans js/guidage.js.
     */
    fun depuis(pts: List<Demande>, cap: Double?, o: OptionsTrajet): Chemin {
        val c = chemins(requete(pts, o), o).first()
        if (cap == null || !Lecture.aContresens(c, cap)) return c
        val p = pts.first(); val a = (cap + 90) * Geo.RAD
        for (m in listOf(15.0, 30.0)) try {
            val q = Demande(p.lon + m * Math.sin(a) / (111195 * Math.cos(p.lat * Geo.RAD)), p.lat + m * Math.cos(a) / 111195)
            val r = chemins(requete(listOf(q) + pts.drop(1), o), o).first()
            if (!Lecture.aContresens(r, cap)) return r
        } catch (_: IOException) { /* essai suivant */ }
        return c
    }

    fun bornes(): Pair<String, List<Borne>> = JSONObject(ouvrir(data + "stations.json")).let { it.getString("v") to Lecture.bornes(it) }
    fun dispo(v: String, b: List<Borne>): Boolean { val j = JSONObject(ouvrir(data + "status.json")); if (j.getString("v") != v) return false; Lecture.dispo(j, b); return true }
    /** Info trafic Bison Futé (outils/trafic_build.py). */
    fun trafic(): JSONObject = JSONObject(ouvrir(data + "trafic.json"))
    /** Zones de vigilance (outils/vigilance_build.py) : le texte brut, envoyé tel quel à la carte de la voiture. */
    fun vigilance(): String = ouvrir(data + "vigilance.json")
    fun details(v: String, tuile: String, b: List<Borne>) { val j = JSONObject(ouvrir(data + "details/$tuile.json")); if (j.getString("v") == v) Lecture.details(j, b) }
}
