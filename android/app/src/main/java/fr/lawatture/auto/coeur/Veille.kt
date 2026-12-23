package fr.lawatture.auto.coeur

/**
 * Quand couper le GPS d'un guidage que personne n'a terminé. Sans cette limite, un trajet fini sans appuyer sur « Fin »
 * gardait le GPS allumé des heures, voiture débranchée. Les instants sont en millisecondes, donnés par l'appelant.
 *
 * - arrivé depuis [ARRIVE_MS] : guidage terminé ;
 * - voiture débranchée depuis [DEBRANCHE_MS] : guidage suspendu (GPS coupé, trajet gardé), repris si elle revient avant
 *   [REPRISE_MS]. Une recharge ou une pause, voiture éteinte, ne fait donc pas perdre le trajet.
 */
class Veille {
    enum class Suite { CONTINUER, SUSPENDRE, TERMINER }
    private var arriveLe: Long? = null
    private var debrancheLe: Long? = null

    fun oublier() { arriveLe = null; debrancheLe = null }
    /** Ce qu'il faut faire maintenant, selon l'état actuel du guidage. */
    fun suite(maintenant: Long, arrive: Boolean, branche: Boolean): Suite {
        arriveLe = if (arrive) arriveLe ?: maintenant else null
        debrancheLe = if (branche) null else debrancheLe ?: maintenant
        return when {
            arriveLe.let { it != null && maintenant - it >= ARRIVE_MS } -> Suite.TERMINER
            debrancheLe.let { it != null && maintenant - it >= DEBRANCHE_MS } -> Suite.SUSPENDRE
            else -> Suite.CONTINUER
        }
    }
    /** Temps jusqu'à la prochaine échéance ; null si rien n'est prévu. À lire après [suite]. */
    fun attente(maintenant: Long): Long? =
        listOfNotNull(arriveLe?.plus(ARRIVE_MS), debrancheLe?.plus(DEBRANCHE_MS)).filter { it > maintenant }.minOrNull()?.minus(maintenant)
    /** La voiture revient : trop tard pour reprendre le trajet ? */
    fun perime(maintenant: Long) = debrancheLe.let { it != null && maintenant - it >= REPRISE_MS }

    companion object {
        const val ARRIVE_MS = 2 * 60_000L
        const val DEBRANCHE_MS = 5 * 60_000L
        const val REPRISE_MS = 4 * 3600_000L
    }
}
