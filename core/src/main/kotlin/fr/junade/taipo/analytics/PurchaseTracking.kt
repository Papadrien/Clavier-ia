package fr.junade.taipo.analytics

/**
 * Quand envoyer [AnalyticsEvents.PREMIUM_PURCHASED] (05/12/2026). Avant, l'événement ne partait que si Google Play rendait
 * l'achat dans la fenêtre de paiement, déjà payé : un paiement d'abord en attente (Pix, espèces, virement), terminé plus tard,
 * ou un achat dont l'écran s'était fermé avant la réponse, activait le pass au prochain [refresh][VIA_REFRESH] sans rien
 * mesurer (une vente du 04/12/2026 au Brésil manquait ainsi dans Aptabase).
 *
 * Règle : un achat payé et authentique est compté une fois, la première fois qu'il est vu **non encore confirmé**
 * (`isAcknowledged` faux) — que ce soit dans la fenêtre de paiement ou à une relecture. Un achat déjà confirmé a été vu par
 * une version précédente (ou sur un autre téléphone) : il n'est pas recompté, même après une réinstallation. La liste des
 * achats envoyés ([remember]) évite le double envoi entre la réponse de la fenêtre de paiement et une relecture faite avant
 * que la confirmation n'arrive chez Google Play.
 *
 * Logique pure, testée en JVM ; les identifiants retenus sont des empreintes du jeton d'achat, jamais le jeton lui-même.
 */
object PurchaseTracking {

    /** Achat rendu par la fenêtre de paiement de Google Play. */
    const val VIA_PURCHASE_FLOW = "purchase_flow"

    /** Achat trouvé en relisant les achats (paiement en attente terminé, écran fermé avant la réponse…). */
    const val VIA_REFRESH = "refresh"

    /** Nombre d'achats retenus : un seul produit, quelques achats au plus (remboursement puis rachat). */
    const val MAX_REMEMBERED = 10

    /** Faut-il envoyer l'événement pour cet achat (payé et authentique) ? */
    fun shouldSend(purchaseId: String, acknowledged: Boolean, alreadySent: Collection<String>): Boolean =
        purchaseId.isNotEmpty() && !acknowledged && purchaseId !in alreadySent

    /** Liste des achats envoyés, avec [purchaseId] ajouté en dernier ; les plus anciens sortent au-delà de [MAX_REMEMBERED]. */
    fun remember(alreadySent: List<String>, purchaseId: String): List<String> =
        (alreadySent.filter { it != purchaseId } + purchaseId).takeLast(MAX_REMEMBERED)
}
