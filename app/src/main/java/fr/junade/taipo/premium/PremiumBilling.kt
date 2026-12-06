package fr.junade.taipo.premium

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import fr.junade.taipo.AppLog
import fr.junade.taipo.BuildConfig
import fr.junade.taipo.PremiumPass
import fr.junade.taipo.analytics.Analytics
import fr.junade.taipo.analytics.AnalyticsEvents
import fr.junade.taipo.analytics.AnalyticsPreferences
import fr.junade.taipo.analytics.AnalyticsProps
import fr.junade.taipo.analytics.PurchaseAmount
import fr.junade.taipo.analytics.PurchaseTracking
import java.security.MessageDigest

/**
 * Achat du pass premium avec Google Play Billing. Utilisé par les écrans de l'application seulement (accueil, écran du pass) :
 * le clavier ne lit que [PremiumPass], jamais Google Play.
 *
 * - [refresh] relit les achats (démarrage de l'accueil, retour dans l'application) : un achat trouvé active le pass, aucun achat
 *   (remboursement) le retire. Une erreur de Google Play ne change rien à l'état connu.
 * - [loadPrice] lit le prix affiché dans la Play Console (promotion comprise), dans la monnaie de l'utilisateur.
 * - [purchase] ouvre la fenêtre de paiement de Google Play ; le résultat arrive dans [Listener.onStateChanged].
 * - Tout achat reçu est confirmé ([acknowledge]) : sans confirmation, Google Play le rembourse au bout de 3 jours.
 * - Tout achat nouveau est mesuré ([trackIfNew]), qu'il arrive par la fenêtre de paiement ou par [refresh] (paiement en attente
 *   terminé plus tard) : voir [PurchaseTracking].
 * - Un achat n'active le pack que si sa signature est vérifiée ([PurchaseVerifier], clé publique de la Play Console dans
 *   `BuildConfig.PLAY_LICENSE_KEY`) : un achat inventé par une fausse bibliothèque Google Play est refusé (21/11/2026).
 *
 * Google Play Billing 9 répond sur un fil d'arrière-plan : chaque réponse est ramenée sur le fil principal ([onMain]) avant de
 * toucher à l'état ou à l'écran. Sans cela, l'écran du pass modifiait ses vues hors du fil principal : l'exception, avalée par
 * la bibliothèque, laissait l'écran figé (bouton « Restaurer » sans effet visible, 06/12/2026).
 */
class PremiumBilling(context: Context, private val listener: Listener) {

    /** État de l'achat, pour l'écran du pass. */
    enum class State { IDLE, PENDING, PURCHASED, CANCELLED, UNAVAILABLE, ERROR }

    interface Listener {
        fun onStateChanged(state: State) {}
        fun onPriceLoaded(formattedPrice: String) {}
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * Vrai après [close] : les réponses encore en route ne touchent plus l'écran fermé ([report]). L'état, lui, est toujours mis
     * à jour : un achat qui aboutit pendant la fermeture de l'écran active quand même le pack.
     */
    private var closed = false

    /** Exécute [block] sur le fil principal. */
    private fun onMain(block: () -> Unit) {
        mainHandler.post(block)
    }

    /**
     * Code court de la dernière erreur (06/12/2026), affiché avec le message d'erreur : les builds de publication n'écrivent rien
     * dans logcat, c'est le seul moyen de savoir pourquoi un achat est refusé chez un testeur. Rien de personnel : code de réponse
     * de Google Play, ou résultat de la vérification et fin de la clé publique compilée (publique elle aussi). Exemples :
     * `play-6` (lecture des achats), `flow-3` (fenêtre de paiement), `launch-7`, `sig-invalid-k…`, `sig-bad_key-k…`, `pkg`.
     */
    var lastErrorCode: String? = null
        private set

    /** Signale [state] à l'écran, s'il est encore ouvert. */
    private fun report(state: State) {
        if (!closed) listener.onStateChanged(state)
    }
    private var productDetails: ProductDetails? = null

    /** Origine de l'ouverture de l'écran du pass, reprise par l'événement d'achat. */
    var source: String = "home"

    private val client: BillingClient = BillingClient.newBuilder(appContext)
        .setListener { result, purchases -> onMain { onPurchasesUpdated(result, purchases) } }
        .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
        .build()

    private var connecting = false
    private val waiting = ArrayList<() -> Unit>()

    /** Exécute [action] une fois connecté à Google Play ; sans Google Play (appareil sans Play Store), signale UNAVAILABLE. */
    private fun whenReady(action: () -> Unit) {
        if (client.isReady) {
            action()
            return
        }
        waiting += action
        if (connecting) return
        connecting = true
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) = onMain {
                connecting = false
                if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    val pending = waiting.toList()
                    waiting.clear()
                    pending.forEach { it() }
                } else {
                    AppLog.w(TAG, "Google Play Billing indisponible : ${result.responseCode} ${result.debugMessage}")
                    waiting.clear()
                    report(State.UNAVAILABLE)
                }
            }

            override fun onBillingServiceDisconnected() = onMain {
                connecting = false // reconnexion à la prochaine demande
            }
        })
    }

    /** Relit les achats chez Google Play et met [PremiumPass] à jour. */
    fun refresh() = whenReady {
        val params = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
        client.queryPurchasesAsync(params) { result, purchases -> onMain { onPurchasesRead(result, purchases) } }
    }

    private fun onPurchasesRead(result: BillingResult, purchases: List<Purchase>) {
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            AppLog.w(TAG, "Lecture des achats impossible : ${result.responseCode} ${result.debugMessage}")
            lastErrorCode = "play-${result.responseCode}"
            // Sans réponse, l'écran ne resterait pas sur « Restauration… » : l'erreur est affichée, l'état connu ne change pas.
            report(State.ERROR)
            return
        }
        val pass = purchases.filter { PremiumPass.PRODUCT_ID in it.products }
        val bought = pass.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }
        val decisions = bought.map { it to trust(it) }
        val owned = decisions.firstOrNull { it.second == PurchaseTrust.Decision.TRUSTED }?.first
        if (owned == null && decisions.any { it.second == PurchaseTrust.Decision.UNKNOWN }) {
            // Vérification impossible (clé illisible) : l'état connu reste tel quel, le pack n'est pas retiré aux vrais acheteurs.
            report(State.ERROR)
            return
        }
        // Un achat refusé (signature fausse) ne compte pas : s'il n'y en a pas d'autre, le pack est retiré.
        PremiumPass.setPurchased(appContext, owned != null)
        owned?.let { trackIfNew(it, PurchaseTracking.VIA_REFRESH) }
        owned?.let(::acknowledge)
        report(
            when {
                owned != null -> State.PURCHASED
                pass.any { it.purchaseState == Purchase.PurchaseState.PENDING } -> State.PENDING
                decisions.isNotEmpty() -> State.ERROR // seulement des achats refusés
                else -> State.IDLE
            },
        )
    }

    /** Achat authentique de ce pack, pour cette application ? Voir [PurchaseTrust]. */
    private fun trust(purchase: Purchase): PurchaseTrust.Decision {
        val verification = PurchaseVerifier.verify(BuildConfig.PLAY_LICENSE_KEY, purchase.originalJson, purchase.signature)
        val decision = PurchaseTrust.decide(verification, purchase.packageName == appContext.packageName, BuildConfig.DEBUG)
        if (decision != PurchaseTrust.Decision.TRUSTED) {
            AppLog.w(TAG, "Achat non retenu : vérification $verification, décision $decision")
            lastErrorCode = if (purchase.packageName != appContext.packageName) {
                "pkg"
            } else {
                "sig-${verification.name.lowercase()}-k${BuildConfig.PLAY_LICENSE_KEY.dropLast(KEY_EXPONENT_LENGTH).takeLast(KEY_HINT_LENGTH)}"
            }
        }
        return decision
    }

    /** Prix du pass tel que Google Play l'affiche (ex. « 2,99 € »). */
    fun loadPrice() = whenReady {
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(PremiumPass.PRODUCT_ID)
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()
        client.queryProductDetailsAsync(params) { result, details ->
            onMain {
                if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                    AppLog.w(TAG, "Prix du pass introuvable : ${result.responseCode} ${result.debugMessage}")
                    return@onMain
                }
                val found = details.productDetailsList.firstOrNull { it.productId == PremiumPass.PRODUCT_ID } ?: return@onMain
                productDetails = found
                if (!closed) found.oneTimePurchaseOfferDetails?.formattedPrice?.let(listener::onPriceLoaded)
            }
        }
    }

    /** Ouvre la fenêtre de paiement de Google Play (le produit doit avoir été lu par [loadPrice]). */
    fun purchase(activity: Activity) = whenReady {
        val details = productDetails
        if (details == null) {
            report(State.UNAVAILABLE)
            return@whenReady
        }
        val params = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(details).build()))
            .build()
        val result = client.launchBillingFlow(activity, params)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            AppLog.w(TAG, "Fenêtre de paiement non ouverte : ${result.responseCode} ${result.debugMessage}")
            lastErrorCode = "launch-${result.responseCode}"
            report(State.ERROR)
        }
    }

    private fun onPurchasesUpdated(result: BillingResult, purchases: List<Purchase>?) {
        when (result.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                val pass = purchases.orEmpty().filter { PremiumPass.PRODUCT_ID in it.products }
                val bought = pass.filter { it.purchaseState == Purchase.PurchaseState.PURCHASED }
                val owned = bought.firstOrNull { trust(it) == PurchaseTrust.Decision.TRUSTED }
                when {
                    owned != null -> {
                        PremiumPass.setPurchased(appContext, true)
                        trackIfNew(owned, PurchaseTracking.VIA_PURCHASE_FLOW)
                        acknowledge(owned)
                        report(State.PURCHASED)
                    }
                    bought.isNotEmpty() -> report(State.ERROR) // achat refusé (signature) ou invérifiable
                    pass.isNotEmpty() -> report(State.PENDING) // paiement en attente (espèces, virement…)
                    else -> report(State.IDLE)
                }
            }
            // Déjà acheté : l'achat est relu chez Google Play et vérifié comme les autres, pas accepté sur parole.
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> refresh()
            BillingClient.BillingResponseCode.USER_CANCELED -> report(State.CANCELLED)
            else -> {
                AppLog.w(TAG, "Achat échoué : ${result.responseCode} ${result.debugMessage}")
                lastErrorCode = "flow-${result.responseCode}"
                report(State.ERROR)
            }
        }
    }

    /** Achats en cours d'envoi (fiche produit en lecture) : évite un double envoi avant qu'ils soient retenus. */
    private val sending = HashSet<String>()

    /**
     * Envoie [AnalyticsEvents.PREMIUM_PURCHASED] pour un achat payé et authentique, une seule fois ([PurchaseTracking]). [via] :
     * fenêtre de paiement ou relecture ; `source` (écran d'où vient l'achat) n'est connue que dans la fenêtre de paiement.
     * Montant et devise : ceux de la fiche du pass chez Google Play (lue si l'écran ne l'a pas encore fait).
     */
    private fun trackIfNew(purchase: Purchase, via: String) {
        val id = purchaseId(purchase.purchaseToken)
        val preferences = AnalyticsPreferences(appContext)
        if (!PurchaseTracking.shouldSend(id, purchase.isAcknowledged, preferences.sentPurchases + sending)) return
        sending += id
        withProductDetails { details ->
            val offer = details?.oneTimePurchaseOfferDetails
            val amount = offer?.let { PurchaseAmount.props(it.priceAmountMicros, it.priceCurrencyCode) }.orEmpty()
            val origin = if (via == PurchaseTracking.VIA_PURCHASE_FLOW) listOf("source" to source) else emptyList()
            val props = AnalyticsProps.of(origin + ("via" to via) + amount)
            if (Analytics.track(appContext, AnalyticsEvents.PREMIUM_PURCHASED, props)) {
                preferences.sentPurchases = PurchaseTracking.remember(preferences.sentPurchases, id)
            }
            sending -= id
        }
    }

    /** Fiche du pass chez Google Play (déjà lue, ou lue maintenant) ; null si elle est introuvable. */
    private fun withProductDetails(action: (ProductDetails?) -> Unit) {
        productDetails?.let { return action(it) }
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(PremiumPass.PRODUCT_ID)
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        val params = QueryProductDetailsParams.newBuilder().setProductList(listOf(product)).build()
        client.queryProductDetailsAsync(params) { result, details ->
            onMain {
                val found = if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                    details.productDetailsList.firstOrNull { it.productId == PremiumPass.PRODUCT_ID }
                } else {
                    null
                }
                if (found != null) productDetails = found
                action(found)
            }
        }
    }

    private fun acknowledge(purchase: Purchase) {
        if (purchase.isAcknowledged) return
        val params = AcknowledgePurchaseParams.newBuilder().setPurchaseToken(purchase.purchaseToken).build()
        client.acknowledgePurchase(params) { result ->
            if (result.responseCode != BillingClient.BillingResponseCode.OK) {
                AppLog.w(TAG, "Confirmation de l'achat impossible (relancée au prochain démarrage) : ${result.responseCode}")
            }
        }
    }

    /** À appeler quand l'écran se ferme. */
    fun close() {
        closed = true
        waiting.clear()
        client.endConnection()
    }

    private companion object {
        const val TAG = "PremiumBilling"

        /** Caractères de la clé publique repris dans [lastErrorCode] : assez pour reconnaître la clé compilée. */
        const val KEY_HINT_LENGTH = 6

        /** Fin commune à toutes les clés RSA de Google Play (exposant, `IQIDAQAB`) : sautée pour que l'indice distingue les clés. */
        const val KEY_EXPONENT_LENGTH = 8

        /** Empreinte courte du jeton d'achat : retenue sur l'appareil à la place du jeton lui-même. */
        fun purchaseId(token: String): String {
            if (token.isEmpty()) return ""
            val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
            return digest.take(8).joinToString("") { "%02x".format(it) }
        }
    }
}
