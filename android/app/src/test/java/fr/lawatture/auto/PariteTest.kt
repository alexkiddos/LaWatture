package fr.lawatture.auto

import fr.lawatture.auto.coeur.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs

/** Le moteur Kotlin doit répondre exactement comme js/guidage.js (données : node android/outils/parite.mjs). */
class PariteTest {
    private val j = JSONObject(javaClass.getResource("/parite.json")!!.readText())
    private fun arrets(c: JSONObject) = c.getJSONArray("stops").let { a -> List(a.length()) { i -> a.getJSONObject(i).let { Arret(it.getString("name"), it.getDouble("lon"), it.getDouble("lat"), final = it.has("final"), ea = it.optInt("ea", -1), eb = it.optInt("eb", -1)) } } }
    private fun JSONObject.d(k: String) = get(k).toString().toDouble()
    private fun cas(f: (String, JSONObject) -> Unit) { val a = j.getJSONArray("cas"); for (i in 0 until a.length()) a.getJSONObject(i).let { f(it.getString("nom"), it) } }

    @Test fun distancesDites() { val a = j.getJSONArray("dites"); for (i in 0 until a.length()) a.getJSONArray(i).let { assertEquals(it.getString(1), Phrases.distanceDite(it.getDouble(0))) } }

    @Test fun preparation() = cas { nom, c ->
        val r = Trace(Lecture.chemin(c.getJSONObject("path")), arrets(c)); val l = c.getJSONArray("consignes")
        assertEquals(nom, c.d("total"), r.total, 1e-3); assertEquals(nom, c.d("temps"), r.temps, 1e-3); assertEquals(l.length(), r.consignes.size)
        r.consignes.forEachIndexed { i, x -> val q = l.getJSONObject(i)
            assertEquals("$nom $i angle", q.d("delta"), x.delta, .05); assertEquals("$nom $i", q.getString("genre"), x.genre)
            assertEquals(q.getString("phrase"), Phrases.phrase(x)); assertEquals(q.getString("futur"), Phrases.phrase(x, true))
            assertEquals("$nom fin", q.d("fin"), x.fin, .01); assertEquals("$nom détour", q.getBoolean("det"), x.det); assertEquals("$nom direction", q.getString("dir"), x.dir)
            assertEquals("$nom sortie", listOf("num", "nom", "ref").map { q.getString(it) }, listOf(x.num, x.nom, x.ref))
            val fl = q.getJSONArray("fleche"); val f = r.fleche(x)
            if (fl.length() == 0) assertNull(f) else { assertEquals("$nom flèche", fl.getDouble(0), f!!.first, .01); assertEquals(fl.getDouble(1), f.second, .01) }
            val z = q.getJSONArray("zoom"); assertEquals(listOf(z.getDouble(0), z.getDouble(1), z.getDouble(2)), listOf(Phrases.zoom(x, 100.0, 5.0), Phrases.zoom(x, 200.0, 30.0), Phrases.zoom(x, 300.0, 5.0)))
            assertEquals(z.getDouble(3), Phrases.zoom(x, 300.0, 30.0), 1e-9); assertEquals(z.getDouble(4), Phrases.zoom(x, 420.0, 11.0, true), 1e-9); assertEquals(z.getDouble(5), Phrases.zoomVitesse(z.getDouble(6)), 1e-9) }
        c.getJSONArray("tangentes").let { a -> for (i in 0 until a.length()) a.getJSONArray(i).let { assertEquals("$nom tangente", 0.0, Geo.tourne(it.getDouble(2), r.tangente(it.getDouble(0), it.getDouble(1))), .01) } }
    }

    @Test fun guidage() = cas { nom, c ->
        val dit = ArrayList<String>(); val ev = ArrayList<String>()
        val g = Guidage(Trace(Lecture.chemin(c.getJSONObject("path")), arrets(c)), { t, _ -> dit += t }, { t, _ -> ev += t })
        fun lu(o: JSONObject, k: String) = o.getJSONArray(k).let { a -> List(a.length()) { a.getString(it) } }
        g.demarrer(); assertEquals(lu(c, "depart"), dit); dit.clear()
        val p = c.getJSONArray("positions")
        for (i in 0 until p.length()) {
            val o = p.getJSONObject(i); val f = o.getJSONObject("f"); val r = o.getJSONObject("r"); val t = "$nom position $i"
            fun n(k: String) = if (f.isNull(k)) null else f.d(k)
            val e = g.position(Position(f.d("lon"), f.d("lat"), f.d("acc"), n("speed"), n("heading"), f.d("t").toLong()))
            assertEquals(t, r.d("s"), e.s, .05); assertEquals(t, r.getInt("k"), e.consigne?.k ?: -1); assertEquals(t, r.d("dist"), e.distance, .05)
            assertEquals(t, r.getInt("apres"), e.suivante?.k ?: -1); assertEquals(t, r.d("v"), e.vitesse, 1e-6); assertEquals(t, r.getInt("limite"), e.limite)
            assertEquals(t, r.getString("perdu"), e.perdu ?: ""); assertEquals(t, r.getBoolean("arrive"), e.arrive)
            assertEquals(t, r.d("destT"), e.arriveeT, .05); assertEquals(t, r.d("destD"), e.arriveeD, .05); assertEquals(t, r.d("proT"), e.prochainT, .05)
            assertEquals(t, lu(o, "dit"), dit); dit.clear(); assertEquals(t, lu(o, "ev"), ev); ev.clear()
        }
        assertTrue(nom, g.arrive)
    }

    /** Saut GPS : un point isolé est ignoré, un saut confirmé ou un GPS muet replacent la voiture directement, même en arrière. */
    /** Détour vers une borne : inséré, retiré à l'identique, reconnu dans un trajet d'un bloc, sortie prise ou manquée. */
    @Test fun detourGuide() {
        val base = Trace(Chemin(List(401) { LL(2.0 + it * .0005, 48.0) }, 14900.0, 6e5, listOf(ConsigneBrute(0, "N 13", "", 0, 0, 400, 14900.0, 6e5), ConsigneBrute(4, "", "", 0, 400, 400, 0.0, 0.0)), emptyList(), emptyMap()), listOf(Arret("B", 2.2, 48.0, final = true)))
        // sortie à 2.08, borne à (2.09, 48.005), retour à 2.10
        val d = listOf(LL(2.06, 48.0), LL(2.07, 48.0), LL(2.08, 48.0), LL(2.082, 48.002), LL(2.09, 48.005), LL(2.098, 48.002), LL(2.10, 48.0), LL(2.11, 48.0), LL(2.12, 48.0))
        val c = Chemin(d, 0.0, 0.0, listOf(ConsigneBrute(0, "N 13", "", 0, 0, 2, 1.0, 6e4), ConsigneBrute(7, "D 1", "", 0, 2, 4, 1.0, 6e4), ConsigneBrute(5, "", "", 0, 4, 4, 0.0, 0.0), ConsigneBrute(0, "D 1", "", 0, 4, 6, 1.0, 6e4), ConsigneBrute(7, "N 13", "", 0, 6, 8, 1.0, 6e4), ConsigneBrute(4, "", "", 0, 8, 8, 0.0, 0.0)), emptyList(), emptyMap())
        val b = Arret("Volt", 2.09, 48.005, recharge = true)
        val r = Detours.inserer(base, c, b, base.projeter(d.first()).s, base.projeter(d.last()).s)!!; val a = r.arrets.first()
        assertEquals(listOf("Volt", "B"), r.arrets.map { it.nom }); assertTrue(a.enDetour); assertEquals(base.projeter(LL(2.08, 48.0)).s, a.d0, 40.0)
        assertEquals("la borne Volt", r.consignes.first { it.det }.vers); assertFalse(r.consignes.last { it.sign != 4 }.let { it.det && it.d > a.d1 + 10 })
        assertEquals(base.total, Detours.sans(r, a).total, 1.0); assertEquals(1, Detours.sans(r, a).arrets.size)
        assertEquals("consignes d'origine", base.consignes.map { it.sign to it.rue }, Detours.sans(r, a).consignes.map { it.sign to it.rue })
        // retour sur la trace principale avant la sortie (2.10 → 2.095) : portion refaite, détour gardé jusqu'à ce qu'on dépasse la sortie
        val d2 = listOf(LL(2.06, 48.0), LL(2.08, 48.0), LL(2.10, 48.0), LL(2.099, 48.003), LL(2.09, 48.005), LL(2.082, 48.002), LL(2.085, 48.0), LL(2.095, 48.0), LL(2.105, 48.0), LL(2.12, 48.0))
        val c2 = Chemin(d2, 0.0, 0.0, listOf(ConsigneBrute(0, "N 13", "", 0, 0, 2, 1.0, 6e4), ConsigneBrute(7, "D 1", "", 0, 2, 6, 1.0, 6e4), ConsigneBrute(7, "N 13", "", 0, 6, 9, 1.0, 6e4), ConsigneBrute(4, "", "", 0, 9, 9, 0.0, 0.0)), emptyList(), emptyMap())
        val r2 = Detours.inserer(base, c2, b, base.projeter(d2.first()).s, base.projeter(d2.last()).s)!!; val a2 = r2.arrets.first()
        assertTrue(a2.enDetour); assertTrue(r2.total > base.total); assertTrue(a2.d0 < a2.d && a2.d < a2.d1); assertEquals(base.total, Detours.sans(r2, a2).total, 1.0)
        val bloc = Trace(r.chemin, r.arrets.map { it.copy(ea = -1, eb = -1, contourne = null) }); val m = Detours.marquer(bloc, base).arrets.first()
        assertTrue("reconnu", m.enDetour); assertEquals(a.d0, m.d0, 60.0); assertEquals(a.d1, m.d1, 60.0)
        fun roule(lat: (Double) -> Double, fin: Double): Triple<Guidage, List<String>, Double> {
            val ev = ArrayList<String>(); val g = Guidage(r, { _, _ -> }, { t, _ -> ev += t }); g.demarrer(); var t = 0L; var lon = 2.075; var vu = 0.0
            while (lon < fin) { t += 1000; g.position(Position(lon, lat(lon), 5.0, 22.0, null, t)); if (vu == 0.0 && ev.isNotEmpty()) vu = lon; lon += .0003 }
            return Triple(g, ev, vu)
        }
        val (g1, e1, vu) = roule({ 48.0 }, 2.095); assertEquals("manquée", listOf("manque"), e1); assertTrue("vite : $vu", vu < 2.084); assertNull(g1.perdu); assertEquals("B", g1.arretsRestants.first().nom)
        val (g2, e2, _) = roule({ x -> if (x < 2.08) 48.0 else if (x < 2.082) 48.0 + (x - 2.08) else 48.002 + (x - 2.082) * .375 }, 2.087); assertEquals("prise", listOf("detour"), e2); assertEquals("aller", g2.vueDetour(a, false)); assertEquals("tout", g2.vueDetour(a, true))
    }

    @Test fun sautGps() = cas { nom, c ->
        val r = Trace(Lecture.chemin(c.getJSONObject("path")), arrets(c).filter { it.final }); if (r.total < 5000) return@cas
        val g = Guidage(r, { _, _ -> }, { _, _ -> }); g.demarrer(); var t = 1_000_000L
        fun va(d: Double, dt: Long = 1000) = r.pointA(d).ll.let { t += dt; g.position(Position(it.lon, it.lat, 5.0, 20.0, null, t)) }
        for (i in 0..5) va(1000.0 + 20 * i)
        assertEquals("$nom isolé", 1100.0, va(4000.0).s, 5.0); assertEquals("$nom reprise", 1140.0, va(1140.0).s, 5.0)
        va(4000.0); assertEquals("$nom avant", 4020.0, va(4020.0).s, 5.0)
        va(1200.0); assertEquals("$nom arrière", 1220.0, va(1220.0).s, 5.0)
        assertEquals("$nom muet", 600.0, va(600.0, 60000).s, 5.0)
    }

    /** « Revenir » : le tracé recomposé garde longueur, durée, étapes et manœuvres de la trace principale après le raccord. */
    @Test fun retourAuTrace() = cas { nom, c ->
        val r = Trace(Lecture.chemin(c.getJSONObject("path")), arrets(c).map { it.copy(ea = -1, eb = -1) })
        for (part in listOf(.1, .33, .7)) {
            val sj = r.total * part; val i = minOf(r.n - 2, r.segment(sj) + 1); val j = r.pointA(sj).ll
            val a = LL(j.lon + .004, j.lat + .003); val m = LL(j.lon + .004, j.lat)
            val retour = Chemin(listOf(a, m, j), 600.0, 60000.0, listOf(ConsigneBrute(0, "", "", 0, 0, 1, 300.0, 30000.0), ConsigneBrute(2, "Rue du retour", "", 0, 1, 2, 300.0, 30000.0), ConsigneBrute(4, "", "", 0, 2, 2, 0.0, 0.0)), emptyList(), emptyMap())
            val reste = r.arrets.filter { it.ci >= i }
            val n = Trace(Recomposer.retour(retour, r, sj), reste.map { it.copy(ci = it.ci - i + 3) })
            val tete = Geo.dist(a, m) + Geo.dist(m, j) + Geo.dist(j, r.c[i])
            assertEquals("$nom longueur", tete + r.total - r.cum[i], n.total, .5)
            assertEquals("$nom durée", 60 + r.temps - r.tcum[i], n.temps, 2.0)
            assertEquals(1, n.consignes.count { it.sign == 4 }); assertEquals(n.total, n.arrets.last().d, .01)
            n.consignes.zipWithNext().forEach { (x, y) -> assertEquals("$nom consignes jointives", x.b, y.a) }
            val avant = r.consignes.filter { it.a > i }.map { it.genre to Phrases.phrase(it).substringBefore(", direction") }
            assertEquals("$nom manœuvres", avant, n.consignes.takeLast(avant.size).map { it.genre to Phrases.phrase(it).substringBefore(", direction") })
            reste.zip(n.arrets).forEach { (x, y) -> assertEquals(r.total - x.d, n.total - y.d, .01) }
        }
    }

    @Test fun destinations() {
        fun d(s: String, r: String) = fr.lawatture.auto.voiture.Destination.analyser(s, r)
        assertEquals(2.35, d("geo", "48.85,2.35")!!.lieu!!.lon, 0.0); assertEquals("Café", d("geo", "0,0?q=48.85,2.35(Café)")!!.lieu!!.nom)
        assertEquals("gare de Lyon", d("geo", "0,0?q=gare de Lyon")!!.recherche); assertEquals("Rouen", d("google.navigation", "q=Rouen&mode=d")!!.recherche)
        assertNull(d("geo", "0,0")); assertNull(d("https", "48,2"))
    }

    @Test fun reglages() {
        val web = JSONObject().put("ve:mode", "\"ev\"").put("ve:navSoc", "72").put("ve:plan", "{\"stops\":\"fewest\",\"soc\":5,\"avoid\":[\"tolls\",\"ferries\"],\"vmax\":120}")
            .put("ve:bookmarks", "[{\"kind\":\"work\",\"name\":\"Bureau\",\"label\":\"Lyon\",\"lon\":4.8,\"lat\":45.7},{\"kind\":\"home\",\"name\":\"Maison\",\"lon\":2.3,\"lat\":48.8},{\"kind\":\"home\",\"name\":\"Vide\"}]").put("ve:history", "pas du json")
        val r = Reglages(web.toString())
        assertTrue(r.electrique); assertEquals(72.0, r.batterie, 0.0); assertEquals(setOf("tolls", "ferries"), r.options.eviter); assertEquals(120, r.options.vmax)
        assertEquals(listOf("Maison", "Bureau"), r.favoris.map { it.lieu.nom }); assertTrue(r.recents.isEmpty())
        assertEquals(52.0, Reglages(null).vehicule.kwh, 0.0); assertFalse(Reglages("{").electrique)
    }

    /** Réseaux regroupés et filtres : mêmes réponses que le code de js/app.js. */
    @Test fun filtresEtReseaux() {
        val o = j.getJSONObject("reseaux"); val st = o.getJSONArray("stations"); fun textes(a: org.json.JSONArray) = List(a.length()) { a.getString(it) }
        val b = List(st.length()) { i -> st.getJSONObject(i).let { Borne(i, 2.0, 48.0, it.d("kw"), it.getInt("stalls"), textes(it.getJSONArray("nets"))) } }
        val r = Reseaux(b); val g = o.getJSONArray("groupes")
        for (i in 0 until g.length()) g.getJSONArray(i).let { assertEquals(it.getString(0), it.getString(1), r.groupe(it.getString(0))) }
        val e = o.getJSONArray("essais")
        for (i in 0 until e.length()) { val x = e.getJSONObject(i); val f = Reglages(JSONObject().put("ve:filters", x.getJSONObject("filtre").toString()).toString()).filtre
            val garde = x.getJSONArray("gardes"); assertEquals("$f", List(garde.length()) { garde.getInt(it) }, b.map { if (f.passe(it, r)) 1 else 0 }) }
    }
    @Test fun reseauxPreferes() {
        val l = listOf("Electra" to 150.0, "Electra A7" to 150.0, "Ionity" to 300.0, "Lidl" to 150.0).mapIndexed { i, (n, kw) -> Borne(i, 2.0, 48.0, kw, 4, listOf(n)) }; val r = Reseaux(l)
        val g = Reglages(JSONObject().put("ve:netPref", "{\"Electra\":\"prefer\",\"Lidl\":\"avoid\"}").put("ve:netPresets", "[{\"name\":\"Autoroute\",\"nets\":[\"Ionity\",\"Electra\"],\"mode\":\"only\"}]").toString())
        assertEquals(listOf(Avis.PREFERE, Avis.PREFERE, Avis.NEUTRE, Avis.EVITE), l.map { avis(it, r, g.avisReseaux) })
        assertEquals("Autoroute", g.selections.single().nom)
        // deux bornes dans la même portion : la préférée passe devant la plus puissante
        val q = listOf(BorneTrajet(l[2], 1000.0, 0.0), BorneTrajet(l[1], 2000.0, 900.0, preferee = true), BorneTrajet(l[3], 60000.0, 0.0))
        assertEquals(listOf(1, 3), Bornes.choisir(q, 0.0, 100000.0, 6).map { it.borne.id })
    }

    /** Détour et bornes écartées : mêmes règles que js/app.js. */
    @Test fun detours() {
        val b = Borne(0, 2.35224, 48.0, 150.0, 4, listOf("X")); fun t(m: Double) = BorneTrajet(b, 0.0, m).detour
        assertEquals("sur le trajet", t(299.0)); assertEquals("détour +1 min", t(300.0)); assertEquals("détour +4 min", t(1500.0)); assertEquals("détour +8 min", t(3000.0))
        assertEquals("2.3522,48.0000", b.cle); assertTrue(b.cle in Reglages("{\"ve:chBan\":\"[\\\"2.3522,48.0000\\\"]\"}").bornesEcartees)
    }

    @Test fun bornesSurLeTrajet() {
        val c = List(200) { LL(2.0 + it * .01, 48.0) }; val r = Trace(Chemin(c, 0.0, 1.0, emptyList(), emptyList(), emptyMap()), listOf(Arret("B", c.last().lon, c.last().lat, final = true)))
        fun b(id: Int, lon: Double, lat: Double, kw: Double = 150.0) = Borne(id, lon, lat, kw, 4, listOf("X"))
        val l = listOf(b(0, 3.2, 48.02), b(1, 2.5, 47.99), b(2, 2.5, 48.05), b(3, 2.6, 48.0, 22.0), b(4, 5.0, 48.0))
        assertEquals(listOf(1, 0), Bornes.surTrajet(l, r, 0.0, r.total, 3000.0).map { it.borne.id })
        assertTrue(Bornes.surTrajet(l, r, r.total / 2, r.total, 3000.0).all { abs(it.borne.lon - 3.2) < .01 })
    }

    /** Paris → Rouen d'essai avec le véhicule par défaut à 15 °C : le site affiche 69 % à l'arrivée. */
    @Test fun batterie() {
        val c = List(401) { i -> val t = i / 400.0; LL(2.3522 + (1.0993 - 2.3522) * t, 48.8566 + (49.4431 - 48.8566) * t + Math.sin(t * 18) * .02) }
        fun q(a: Int, b: Int, ms: Double) = ConsigneBrute(0, "", "", 0, a, b, 0.0, ms)
        val r = Trace(Chemin(c, 120000.0, 6e6, listOf(q(0, 20, 3e5), q(20, 200, 2.7e6), q(200, 400, 3e6)), emptyList(), emptyMap()), listOf(Arret("Rouen", 1.0993, 49.4431, final = true)))
        val e = Reglages(null).energie
        assertEquals(69, Phrases.rond(100 - e.pctEntre(r, e.cumul(r), 0.0, r.total)))
    }

    /** Ajout puis retrait d'arrêts sur une ligne droite A → étape → B, avec et sans points de passage. */
    @Test fun arrets() {
        val c = List(201) { LL(2.0 + it * .01, 48.0) }; fun q(a: Int, b: Int, s: Int) = ConsigneBrute(s, "", "", 0, a, b, 0.0, (b - a) * 3e4)
        val etape = Arret("Étape", 3.0, 48.0); val fin = Arret("B", 4.0, 48.0, final = true); val base = listOf(etape, fin)
        fun trace(l: List<Arret>) = Trace(Chemin(c, 0.0, 6e6, listOf(q(0, 200, 0), q(200, 200, 4)), emptyList(), emptyMap()), l)
        val r = trace(base); fun borne(lon: Double) = Arret("R$lon", lon, 48.0, recharge = true, kw = 150.0, d = r.projeter(LL(lon, 48.0)).s)
        val passages = listOf(Demande(2.4, 48.0, true), Demande(3.0, 48.0), Demande(3.6, 48.0, true), Demande(4.0, 48.0))
        for (pass in listOf(emptyList(), passages)) for ((lon, rang, rangP) in listOf(Triple(2.2, 0, 0), Triple(2.6, 0, 1), Triple(3.4, 1, 2), Triple(3.8, 1, 3))) {
            val n = borne(lon); val (l, p) = Arrets.ajouter(base, pass, n, r)
            assertEquals("$lon", rang, l.indexOf(n)); if (pass.isNotEmpty()) { assertEquals("$lon", rangP, p.indexOfFirst { it.lon == lon }); assertEquals(5, p.size) }
            val (l2, p2) = Arrets.retirer(l, p, n); assertEquals(base, l2); assertEquals(pass, p2)
        }
        assertEquals(1, Arrets.retirer(base, passages, etape).first.size); assertEquals(3, Arrets.retirer(base, passages, etape).second.size)
        assertEquals(2, Arrets.retirer(base, passages, fin).first.size)                                   // l'arrivée ne se retire pas

        val e = Reglages(null).energie; val avec = trace(Arrets.ajouter(base, emptyList(), borne(3.4), r).first); val cum = e.cumul(avec)
        val plan = Plan(avec, cum, e, 0.0, 60.0, avec.arrets); val sans = Plan(r, cum, e, 0.0, 60.0, r.arrets)
        assertEquals(listOf("Étape", "R3.4", "B"), plan.etapes.map { it.arret.nom }); val x = plan.etapes[1]
        assertTrue(x.soc < 60 && x.socDepart == 80.0 && x.minutes > 3); assertEquals(x.minutes * 60.0, plan.charge, 0.0)
        assertEquals(plan.etapes.last().soc, plan.socA(avec.total), 1e-9); assertEquals(sans.etapes.last().soc + 80 - x.soc, plan.etapes.last().soc, 1e-6)
        assertEquals(sans.etapes.last().t + x.minutes * 60, plan.etapes.last().t, 1e-6)                    // l'heure d'arrivée compte la charge
        avec.viser(x.arret, 95); assertEquals(95.0, Plan(avec, cum, e, 0.0, 60.0, avec.arrets).etapes[1].socDepart, 0.0)
    }
}
