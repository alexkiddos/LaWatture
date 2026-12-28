package fr.lawatture.auto.coeur

import kotlin.math.*

data class Position(val lon: Double, val lat: Double, val precision: Double, val vitesse: Double?, val cap: Double?, val t: Long) {
    val ll get() = LL(lon, lat)
}

/** État du guidage à un instant donné : tout ce qu'affichent l'écran central et le combiné. */
data class Etat(
    val s: Double, val consigne: Consigne?, val distance: Double, val suivante: Consigne?,
    val vitesse: Double, val limite: Int, val perdu: String?, val ecart: Double, val arrive: Boolean,
    val prochain: Arret, val prochainT: Double, val prochainD: Double,
    val arriveeT: Double, val arriveeD: Double, val route: String,
) {
    /** La manœuvre affichée appartient à un détour : bandeau vert. */
    val detour get() = perdu == null && !arrive && consigne?.det == true
}

/** Portage de la classe Session de js/guidage.js, sans affichage ni horloge : une position entre, un état sort. */
class Guidage(
    trace: Trace,
    private val dire: (texte: String, alerte: Boolean) -> Unit = { _, _ -> },
    private val evenement: (type: String, arret: Arret?) -> Unit = { _, _ -> },
) {
    var trace = trace; private set
    var s = 0.0; private set
    var v = 0.0; private set
    var ecart = 0.0; private set
    var perdu: String? = null; private set
    var arrive = false; private set
    var derniere: Position? = null; private set
    private var doute: Position? = null                    // position invraisemblable, en attente de confirmation
    /** Nombre d'étapes déjà atteintes sur le tracé en cours. */
    var atteints = 0; private set
    /** Borne où l'on est arrêté : ni « hors du tracé » ni « contresens » pendant les manœuvres de parking. */
    var aLaBorne: Arret? = null; private set
    private var mi = -1
    private var horsN = 0
    private var sensN = 0
    private var surN = 0                                  // hors du tracé : positions de suite revenues dessus

    val surTrace get() = horsN < 2
    /** Flèche et caméra collées au tracé ; sinon (hors du tracé, ou à contresens dessus) elles suivent la position et le cap du GPS. */
    val colle get() = surTrace && sensN < 2 && perdu == null
    val arretsRestants get() = trace.arrets.drop(atteints)

    fun demarrer() = maj(true)

    fun position(f: Position): Etat {
        if (arrive) return etat()
        val prec = derniere; derniere = f
        if (f.precision > 80 && prec != null && f.t - prec.t < 10000) return etat()
        // position impossible (plus de 300 m + 90 m/s) : ignorée tant que la suivante ne la confirme pas ; confirmée, on s'y place directement
        fun trop(a: Position) = Geo.dist(a.ll, f.ll) > 300 + 90 * max(0.0, (f.t - a.t) / 1000.0)
        var saut = false
        if (prec != null && trop(prec)) {
            val d = doute
            if (d == null || trop(d)) { doute = f; derniere = prec; return etat() }
            saut = true
        }
        doute = null
        val trou = prec != null && f.t - prec.t > 5000       // GPS muet plus de 5 s : on se replace aussi directement, même en arrière
        var brute = f.vitesse ?: prec?.let { Geo.dist(it.ll, f.ll) / max(.5, (f.t - it.t) / 1000.0) } ?: 0.0
        if (saut || brute > 90) brute = v                    // pas de vitesse absurde au compteur
        v = brute * .6 + v * .4
        // appareil sans cap : déduit du déplacement
        val cap = if (v <= 3) null else f.cap ?: prec?.takeIf { !saut && Geo.dist(it.ll, f.ll) > 5 }?.let { Geo.cap(it.ll, f.ll) }
        val loin = s + max(800.0, v * 40)
        // aller et retour d'un détour passent souvent par la même rue : l'arrêt suivant d'abord, la suite seulement si on n'est pas sur l'aller
        val borne = trace.arrets.getOrNull(atteints)?.d?.takeIf { it > s && it < loin }
        var m = trace.projeter(f.ll, s - 60, borne ?: loin, cap)
        if (borne != null && (m.ecart > 30 || cap != null && Geo.ecartCap(cap, trace.caps[m.i]) > 100)) m = trace.projeter(f.ll, s - 60, loin, cap)
        if (m.ecart > 60) { val g = trace.projeter(f.ll); if (g.ecart < m.ecart - 20) m = g }
        ecart = m.ecart
        val seuil = max(30.0, min(if (f.precision > 0) f.precision else 10.0, 50.0) * 1.5)
        val contresens = v > 4 && f.cap != null && Geo.ecartCap(f.cap, trace.caps[m.i]) > 120
        horsN = if (m.ecart > seuil) horsN + 1 else 0
        // croiser la route prévue (pont, tunnel, carrefour) n'est pas y revenir : trois positions de suite, dans son sens
        if (perdu == "off") {
            surN = if (m.ecart <= seuil && (cap == null || Geo.ecartCap(cap, trace.caps[m.i]) < 50)) surN + 1 else 0
            if (surN < 3) horsN = max(3, horsN)
        } else surN = 0
        sensN = if (contresens && m.ecart < seuil) sensN + 1 else 0
        if (surTrace) s = if (saut || trou) m.s else max(s - 30, m.s)
        suivreDetour(f, cap)?.let { return it }
        // jamais de recalcul automatique : on signale, le conducteur choisit
        // reparti : loin de la borne, ou déjà engagé sur le retour (ses premières manœuvres doivent s'afficher)
        aLaBorne?.let { val e = Geo.dist(LL(it.lon, it.lat), f.ll)
            if (v > 4 && (e > 250 || e > 60 && surTrace && ecart < 25 && s > it.d + 40)) { aLaBorne = null; horsN = 0; sensN = 0; evenement("depart", it) } }
        val p = if (aLaBorne != null) null else if (horsN >= 3) "off" else if (sensN >= 4) "wrong" else null
        if (p != null && perdu == null) {
            perdu = p
            dire(if (p == "off") "Vous avez quitté le tracé" else "Vous roulez dans le mauvais sens", true)
            evenement("lost", null)
        } else if (p == null && perdu != null && horsN == 0 && sensN == 0) { perdu = null; evenement("found", null) }
        return maj()
    }

    private fun maj(premier: Boolean = false): Etat {
        while (surTrace && atteints < trace.arrets.size && s >= trace.arrets[atteints].d - 30) {
            val a = trace.arrets[atteints++]
            if (a.final) {
                arrive = true
                dire("Vous êtes arrivé à destination" + if (a.nom.isNotEmpty()) ", ${a.nom}" else "", true)
                evenement("arrive", a); return etat()
            }
            if (a.recharge) aLaBorne = a
            dire("Étape atteinte : ${a.nom}", true); evenement("stop", a)
        }
        val dernierD = if (atteints > 0) trace.arrets[atteints - 1].d else Double.NEGATIVE_INFINITY
        var k = trace.consignes.indexOfFirst { it.fin > s + 2 && it.sign != -6 && !(it.sign == 5 && it.d <= dernierD + 31) }
        if (k < 0) k = trace.consignes.size - 1
        val x = trace.consignes.getOrNull(k)
        if (x != null && k != mi) { mi = k; x.dDebut = x.d - s }
        if (x != null && perdu == null && aLaBorne == null) annoncer(x, x.d - s, premier)
        return etat()
    }

    private fun annoncer(x: Consigne, dd: Double, premier: Boolean) {
        val vv = max(v, 8.0); val nx = trace.consignes.getOrNull(x.k + 1)
        val loin = if (vv > 25) 2000.0 else if (vv > 15) 1000.0 else 500.0
        val moyen = max(150.0, vv * 15); val ici = max(30.0, vv * 4.5)
        val puis = if (nx != null && nx.sign != 4 && nx.d - x.fin < 150 && x.sign != 4) ", puis " + Phrases.phrase(nx) else ""
        val alerte = x.sign == 4 || x.sign == 5
        fun d(niveau: String, texte: String) { if (x.dit.add(niveau)) dire(texte, alerte) }
        fun dans(suite: String) = "Dans ${Phrases.distanceDite(dd)}, ${Phrases.phrase(x, true)}$suite"
        when {
            premier && dd > moyen -> d("far", dans(""))
            dd <= ici -> if (!alerte) d("now", Phrases.majuscule(Phrases.phrase(x)) + puis)
            dd <= moyen && x.dDebut > moyen * 1.2 -> d("mid", dans(puis))
            dd <= loin && x.dDebut > loin * 1.1 && dd > moyen * 1.5 -> d("far", dans(""))
        }
    }

    fun etat(): Etat {
        val p = trace.pointA(s); val x = trace.consignes.getOrNull(mi)
        val prochain = trace.arrets.getOrNull(atteints) ?: trace.arrets.last(); val fin = trace.arrets.last()
        val nx = x?.let { trace.consignes.getOrNull(it.k + 1) }
        return Etat(s, x, if (x != null) max(0.0, (if (s < x.d) x.d else x.fin) - s) else 0.0,
            if (x != null && nx != null && nx.d - x.fin < 150 && x.sign != 4) nx else null,
            v, if (perdu != null) 0 else trace.limiteA(s), perdu, ecart, arrive,
            prochain, max(0.0, prochain.t - p.t), max(0.0, prochain.d - s),
            max(0.0, fin.t - p.t), max(0.0, fin.d - s), trace.routeA(s))
    }

    /* ----- détours (recharge, arrêt hors de la trace principale) : mêmes règles que navChgTick, checkMissed et detVue dans app.js ----- */
    private val engages = HashSet<String>()
    private var pres = 0
    private fun cle(a: Arret) = "${a.lon},${a.lat}"
    /** Sortie d'un détour prise ou manquée. Manquée : le détour est retiré, on continue sur la trace principale, sans requête. */
    private fun suivreDetour(f: Position, cap: Double?): Etat? {
        if (aLaBorne != null) return null
        val a = arretsRestants.firstOrNull() ?: return null; val c = a.contourne?.coords ?: return null
        if (!a.enDetour || cle(a) in engages || s < a.d0 - 300) return null
        val (e, sc, capC) = Detours.ecartA(c, f.ll)
        // la bretelle longe souvent la route sur 200 à 300 m : nettement plus près de la trace principale que du détour, deux fois de suite, suffit
        pres = if (sc >= 80 && e <= 12 && ecart - e > 12) pres + 1 else 0
        if (surTrace && ecart < 25 && s >= a.d0 && s < a.d - 30 && e > 40) { engages += cle(a); evenement("detour", a) }
        else if (sc >= 80 && (cap == null || Geo.ecartCap(cap, capC) < 60) && (ecart > 25 && e <= 20 || pres >= 2)) {
            pres = 0
            remplacer(Detours.sans(trace, a)); dire("Sortie vers ${if (a.recharge) "la borne " else ""}${a.nom} manquée", true); evenement("manque", a)
            return etat()
        }
        return null
    }
    /** Ce qui est montré du détour vers [a] : « tout », « aller », « retour » ou « » (terminé). */
    fun vueDetour(a: Arret, apercu: Boolean): String = when {
        !a.enDetour -> ""
        trace.arrets.indexOf(a) < atteints -> if (s < a.d1 + 20) "retour" else ""
        apercu -> "tout"
        cle(a) in engages || a.d0 - s < Detours.PROCHE -> "aller"
        else -> "tout"
    }
    fun engage(a: Arret) = cle(a) in engages || trace.arrets.indexOf(a) < atteints
    /** Tracé modifié plus loin (détour ajouté ou retiré), identique à la position : on y garde sa place et les arrêts atteints. */
    fun remplacer(nouveau: Trace) {
        val p = derniere?.ll ?: trace.pointA(s).ll
        val m = nouveau.projeter(p, s - 300, s + 300); s = m.s; ecart = m.ecart
        trace = nouveau; mi = -1; horsN = 0; sensN = 0; surN = 0; perdu = null
        maj()
    }

    /** Nouveau tracé qui part de la position actuelle (retour vers le tracé, recalcul demandé, borne ajoutée). */
    fun reprendre(nouveau: Trace) {
        trace = nouveau; s = 0.0; atteints = 0; mi = -1; horsN = 0; sensN = 0; perdu = null; arrive = false; aLaBorne = null; engages.clear()
        maj(true)
    }
}

object Recomposer {
    /**
     * « Revenir » : le trajet de retour rejoint la trace principale à la distance [sRejoint], puis la suit telle quelle.
     * La consigne « arrivée » du trajet de retour disparaît : ce n'est qu'un raccord.
     */
    fun retour(retour: Chemin, principal: Trace, sRejoint: Double): Chemin {
        val i = min(principal.n - 2, principal.segment(sRejoint) + 1)
        val p = principal.chemin
        val tete = retour.coords; val dec = tete.size - i           // rang d'un point de la trace principale dans le nouveau tracé
        val coords = tete + p.coords.subList(i, p.coords.size)
        val ins = ArrayList<ConsigneBrute>()
        val fin = tete.size                                           // le raccord (dernier point du retour → premier repris)
        val r = retour.consignes.filter { it.sign != 4 && it.b > it.a }
        r.forEachIndexed { k, x -> ins += if (k == r.size - 1) x.copy(b = fin) else x }
        for (x in p.consignes) {
            if (x.b < i || (x.b == i && x.sign != 4 && x.sign != 5 && x.b > x.a)) continue
            val a = max(x.a, i); val b = max(x.b, a)
            val part = principal.cum[x.b] - principal.cum[x.a]
            val garde = if (part > 0) (principal.cum[b] - principal.cum[a]) / part else if (x.b > x.a) 0.0 else 1.0
            // consigne entamée : sa manœuvre est derrière nous, il en reste « continuez »
            ins += x.copy(sign = if (x.a < i) 0 else x.sign, a = a + dec, b = b + dec, distance = x.distance * garde, temps = x.temps * garde)
        }
        val details = (retour.details.keys + p.details.keys).associateWith { k ->
            retour.details[k].orEmpty() + p.details[k].orEmpty().filter { it.b > i }.map { Detail(max(it.a, i) + dec, it.b + dec, it.v) }
        }
        val alt = if (retour.alt != null && p.alt != null) retour.alt + p.alt.subList(i, p.alt.size) else null
        return Chemin(coords, ins.sumOf { it.distance }, ins.sumOf { it.temps }, ins, emptyList(), details, alt)
    }
}

/**
 * Détours vers une borne ou une étape, comme detourFor(), slicePath() et composePath() dans app.js : la trace principale ne
 * change pas, seule la portion qui la quitte réellement est ajoutée, et elle garde ce qu'elle remplace (Arret.contourne).
 */
object Detours {
    const val PROCHE = 1000.0
    private const val TH = 15.0

    /** Portion [a, b] d'un tracé (points, consignes et détails recoupés). */
    fun tranche(r: Trace, a: Int, b: Int): Chemin {
        val p = r.chemin; val n = r.n; val ins = ArrayList<Pair<ConsigneBrute, Boolean>>()
        for (x in p.consignes) {
            val zero = x.a == x.b
            if (if (zero) !(x.a >= a && (x.a < b || x.a == n - 1 && b == n - 1)) else !(x.a < b && x.b > a)) continue
            val na = max(x.a, a); val nb = min(x.b, b)
            val f = if (zero) 1.0 else (r.cum[nb] - r.cum[na]) / (r.cum[x.b] - r.cum[x.a]).let { if (it == 0.0) 1.0 else it }
            val coupe = na > x.a                                   // consigne commencée avant : « continuez »
            ins += x.copy(sign = if (coupe) 0 else x.sign, a = na - a, b = nb - a, distance = x.distance * f, temps = x.temps * f) to coupe
        }
        val garde = ins.filter { (y, c) -> !(c && ins.any { (z, cz) -> z !== y && !cz && z.a == y.a }) }.map { it.first }
        val det = p.details.mapValues { (_, l) -> l.filter { it.a < b && it.b > a }.map { Detail(max(it.a, a) - a, min(it.b, b) - a, it.v) } }
        return Chemin(p.coords.subList(a, b + 1), r.cum[b] - r.cum[a], garde.sumOf { it.temps }, garde, emptyList(), det, p.alt?.subList(a, b + 1))
    }
    /**
     * [fondre] : une consigne coupée à un raccord (« continuez » sur la même route) est rendue à celle qui la précède. Pour un
     * détour retiré : la trace retrouve ses consignes d'origine, sans « tout droit » à l'endroit de l'ancienne sortie.
     */
    fun joindre(l: List<Chemin>, fondre: Boolean = false): Chemin {
        val c = ArrayList<LL>(); val ins = ArrayList<ConsigneBrute>(); val det = HashMap<String, ArrayList<Detail>>(); val alt = ArrayList<Double>(); val z = l.all { it.alt != null }
        for (p in l) {
            val off = max(0, c.size - 1); val saut = if (c.isEmpty()) 0 else 1
            c += p.coords.drop(saut); if (z) alt += p.alt!!.drop(saut)
            p.consignes.forEachIndexed { i, x ->
                val av = ins.lastOrNull()
                if (fondre && i == 0 && x.a == 0 && x.sign == 0 && av != null && av.b == off && av.rue == x.rue && av.ref == x.ref) ins[ins.size - 1] = av.copy(b = x.b + off, distance = av.distance + x.distance, temps = av.temps + x.temps)
                else ins += x.copy(a = x.a + off, b = x.b + off)
            }
            p.details.forEach { (k, d) -> det.getOrPut(k) { ArrayList() } += d.map { Detail(it.a + off, it.b + off, it.v) } }
        }
        return Chemin(c, l.sumOf { it.distance }, l.sumOf { it.temps }, ins, emptyList(), det, if (z) alt else null)
    }
    /** Remplace la portion [mi, mr] de [r] par [m] ; arrêts et autres détours décalés. Null si un arrêt ou un détour y est pris. */
    private fun remplacer(r: Trace, mi: Int, mr: Int, m: Chemin, nouveau: Arret?, sauf: Arret? = null): Trace? {
        val dec = m.coords.size - 1 - (mr - mi)
        val a = ArrayList<Arret>()
        for (q in r.arrets) {
            if (q === sauf) continue
            val deb = if (q.enDetour) q.ea else q.ci; val fin = if (q.enDetour) q.eb else q.ci
            if (fin <= mi) a += q else if (deb >= mr) a += q.copy(ci = q.ci + dec, ea = if (q.enDetour) q.ea + dec else -1, eb = if (q.enDetour) q.eb + dec else -1) else return null
        }
        if (nouveau != null) a.add(a.indexOfFirst { it.ci > nouveau.ci }.let { if (it < 0) a.size else it }, nouveau)
        val l = listOfNotNull(if (mi > 0) tranche(r, 0, mi) else null, m, if (mr < r.n - 1) tranche(r, mr, r.n - 1) else null)
        return Trace(joindre(l, fondre = nouveau == null), a)
    }
    /** Bornes de la requête : [départ, retour] sur la trace principale, sans dépasser les arrêts voisins ni un détour prévu. */
    fun bornes(r: Trace, ici: Double, d: Double, hors: Double, large: Boolean = false): Pair<Double, Double> {
        val span = max(4000.0, hors * 3).let { if (large) max(15_000.0, it * 2) else it }
        var lo = ici + 300; var hi = r.total
        for (q in r.arrets) { val a = if (q.enDetour) q.d0 else q.d; val b = if (q.enDetour) q.d1 else q.d
            if (b < d) lo = max(lo, b + if (q.enDetour) 20 else 200) else if (a > d) hi = min(hi, a - if (q.enDetour) 20 else 200) }
        return min(max(lo, d - span), d) to max(min(hi, d + span), d)
    }
    /** Détour impossible ou anormalement long (autoroute : la bonne sortie est plus loin) : à recalculer sur une portion plus large. */
    fun aElargir(r: Trace, t: Trace?, hors: Double) = if (t == null) hors >= 100 else t.total - r.total >= max(6000.0, hors * 4)
    /** Insère dans [r] le détour [c] (calculé de dA à dB en passant par [a]). Null : pas de vrai détour, ou arrêts trop proches. */
    fun inserer(r: Trace, c: Chemin, a: Arret, dA: Double, dB: Double): Trace? {
        val t = Trace(c, emptyList()); val lo = dA - 300; val hi = dB + 300
        fun off(i: Int) = r.projeter(t.c[i], lo, hi).ecart
        var e = 0; while (e < t.n - 1 && off(e + 1) < TH) e++
        var q = t.n - 1; while (q > e + 1 && off(q - 1) < TH) q--
        if (e >= t.n - 2 || q <= e + 1) return null
        c.consignes.firstOrNull { it.a < e && it.b > e && it.sign != 0 && t.cum[e] - t.cum[it.a] < 400 }?.let { e = it.a }
        val ci = (e..q).minByOrNull { Geo.dist(t.c[it], LL(a.lon, a.lat)) } ?: return null
        val mi = r.segment(r.projeter(t.c[e], lo, hi).s)
        // tracé rejoint par un échangeur situé avant la sortie : une portion est refaite, le détour finit quand on dépasse la sortie
        while (q < t.n - 1 && r.projeter(t.c[q], lo, hi).s <= r.cum[min(r.n - 1, mi + 1)]) q++
        val sr = r.projeter(t.c[q], lo, hi).s; val j = r.segment(sr)
        val mr = min(r.n - 1, if (r.cum[j] >= sr - .5) j else j + 1)
        if (mr <= mi) return null
        return remplacer(r, mi, mr, tranche(t, e, q), a.copy(ci = mi + ci - e, ea = mi, eb = mi + q - e, contourne = tranche(r, mi, mr)))
    }
    /** Le même trajet sans le détour vers [a]. */
    fun sans(r: Trace, a: Arret): Trace { val c = a.contourne; return (if (c != null && a.enDetour) remplacer(r, a.ea, a.eb, c, null, a) else null) ?: r }
    /**
     * Trajet calculé d'un bloc en passant par des bornes (départ avec recharges, retour vers une sortie manquée) : portions qui
     * quittent [base], le même trajet sans elles, reconnues comme détours ([lesquels] : arrêts concernés). Aucun effet sur le tracé.
     */
    fun marquer(r: Trace, base: Trace, d0: Double = 0.0, lesquels: (Arret) -> Boolean = { it.recharge }): Trace {
        var change = false; var libre = 0
        val l = r.arrets.map { a ->
            if (a.final || a.enDetour || !lesquels(a)) return@map a.also { if (!it.final) libre = it.ci }
            val ici = base.projeter(LL(a.lon, a.lat), d0).s; val lo = max(d0, ici - 30_000); val hi = ici + 30_000
            fun off(i: Int) = base.projeter(r.c[i], lo, hi).ecart
            // croiser la trace principale (pont, tunnel) n'est pas la rejoindre : il faut y rester 150 m, dans son sens
            fun dessus(i: Int): Boolean { val p = base.projeter(r.c[i], lo, hi); return p.ecart < TH && Geo.ecartCap(r.caps[i], base.caps[p.i]) < 60 }
            fun reste(i: Int, pas: Int): Boolean { var k = i; while (k in 1 until r.n - 1 && abs(r.cum[k] - r.cum[i]) < 150) { if (!dessus(k)) return false; k += pas }; return true }
            var e = a.ci; while (e > libre && !(off(e) < TH && reste(e, -1))) e--
            var q = a.ci; while (q < r.n - 1 && !(off(q) < TH && reste(q, 1))) q++
            if (e >= a.ci || q <= a.ci || e <= libre || q >= r.n - 1) return@map a.also { libre = it.ci }
            r.chemin.consignes.firstOrNull { it.a in (libre + 1) until e && it.b > e && it.sign != 0 && r.cum[e] - r.cum[it.a] < 400 }?.let { e = it.a }
            val mi = base.segment(base.projeter(r.c[e], lo, hi).s); val sr = base.projeter(r.c[q], lo, hi).s; val j = base.segment(sr)
            val mr = min(base.n - 1, if (base.cum[j] >= sr - .5) j else j + 1)
            if (mr <= mi || r.cum[q] - r.cum[e] > 60_000) return@map a.also { libre = it.ci }
            change = true; libre = q
            a.copy(ea = e, eb = q, contourne = tranche(base, mi, mr))
        }
        return if (change) Trace(r.chemin, l) else r
    }
    /** Écart d'une position à une ligne, distance parcourue sur elle et cap à cet endroit. */
    fun ecartA(c: List<LL>, p: LL): Triple<Double, Double, Double> {
        val kx = cos(p.lat * Geo.RAD); val m = 111195.0; var r = Triple(Double.POSITIVE_INFINITY, 0.0, 0.0); var cum = 0.0
        for (i in 0 until c.size - 1) {
            val ax = (c[i].lon - p.lon) * kx * m; val ay = (c[i].lat - p.lat) * m; val dx = (c[i + 1].lon - c[i].lon) * kx * m; val dy = (c[i + 1].lat - c[i].lat) * m
            val l2 = dx * dx + dy * dy; val t = if (l2 > 0) (-(ax * dx + ay * dy) / l2).coerceIn(0.0, 1.0) else 0.0; val l = sqrt(l2)
            val off = hypot(ax + dx * t, ay + dy * t); if (off < r.first) r = Triple(off, cum + l * t, Geo.cap(c[i], c[i + 1])); cum += l
        }
        return r
    }
}
