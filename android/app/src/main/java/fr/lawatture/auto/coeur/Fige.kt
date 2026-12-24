package fr.lawatture.auto.coeur

/**
 * Tracé figé d'un trajet enregistré sur le téléphone (voir « Tracé figé » dans js/app.js) : la voiture le suit tel quel,
 * sans recalcul ni variantes. Loin de son départ, seul le chemin pour le rejoindre est calculé (comme joinPath).
 */
object Fige {
    /** Plus loin que ça du départ enregistré, on calcule le chemin pour rejoindre le tracé. */
    const val PROCHE = 150.0

    /** Point du tracé le plus proche de [p], avant la fin du premier tronçon (on ne saute pas d'étape). */
    fun raccord(c: Chemin, p: LL): Int {
        val fin = c.accroches.getOrNull(1)?.let { w -> c.coords.indices.minByOrNull { Geo.dist(c.coords[it], w) } } ?: (c.coords.size - 1)
        return (0 until maxOf(1, fin)).minByOrNull { Geo.dist(c.coords[it], p) } ?: 0
    }

    /** [approche] (position → point [k] du tracé), puis le tracé à partir de [k] ; l'arrivée de l'approche est retirée. */
    fun joindre(c: Chemin, k: Int, approche: Chemin, depart: LL): Chemin {
        val n0 = approche.coords.size - 1
        val cum = DoubleArray(c.coords.size).also { for (i in 1 until it.size) it[i] = it[i - 1] + Geo.dist(c.coords[i - 1], c.coords[i]) }
        val avant = approche.consignes.let { l -> if (l.lastOrNull()?.sign == 4) l.dropLast(1) else l }
        // consignes commencées avant le raccord : « continuez », durée et distance au prorata
        val suite = c.consignes.filter { it.b > k || (it.a == it.b && it.a >= k) }.map { x ->
            val a = maxOf(x.a, k); val f = if (cum[x.b] > cum[x.a]) (cum[x.b] - cum[a]) / (cum[x.b] - cum[x.a]) else 1.0
            x.copy(sign = if (a > x.a) 0 else x.sign, a = a - k + n0, b = x.b - k + n0, distance = x.distance * f, temps = x.temps * f) }
        val det = (approche.details.keys + c.details.keys).associateWith { cle ->
            approche.details[cle].orEmpty() + c.details[cle].orEmpty().filter { it.b > k }.map { Detail(maxOf(it.a, k) - k + n0, it.b - k + n0, it.v) } }
        return Chemin(approche.coords + c.coords.drop(k + 1), approche.distance + cum.last() - cum[k], approche.temps + suite.sumOf { it.temps },
            avant + suite, listOf(depart) + c.accroches.drop(1), det,
            if (approche.alt != null && c.alt != null) approche.alt + c.alt.drop(k + 1) else null)
    }
}
