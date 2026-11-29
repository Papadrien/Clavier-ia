package fr.junade.taipo.analytics

import java.math.BigDecimal
import java.util.Locale

/**
 * Montant d'un achat pour l'événement [AnalyticsEvents.PREMIUM_PURCHASED] (29/11/2026), dans la devise affichée à l'écran du pass
 * (celle de Google Play pour le pays de l'acheteur, pas une conversion) :
 * - `currency` : code ISO 4217 en minuscules (« eur », « usd », « jpy ») ;
 * - `price` : montant lisible (« 2.99 », « 450 ») ;
 * - `price_cents` : montant en centièmes d'unité de la devise (299 pour 2,99 €, 45 000 pour 450 ¥), un nombre que le tableau
 *   de bord d'Aptabase peut additionner (à ne pas additionner entre devises différentes).
 *
 * Données de Google Play (`priceAmountMicros`, `priceCurrencyCode`), jamais un texte de l'utilisateur. Logique pure, testée en JVM.
 */
object PurchaseAmount {

    private const val MICROS_PER_CENT = 10_000L
    private val currencyRegex = Regex("^[A-Za-z]{3}$")

    /** Propriétés de l'achat ; vide si le montant ou la devise sont invalides (mieux vaut un événement sans prix qu'un faux prix). */
    fun props(priceAmountMicros: Long, currencyCode: String?): Array<Pair<String, Any?>> {
        if (priceAmountMicros < 0 || currencyCode == null || !currencyRegex.matches(currencyCode)) return emptyArray()
        val price = BigDecimal.valueOf(priceAmountMicros).movePointLeft(6).stripTrailingZeros().toPlainString()
        return arrayOf(
            "currency" to currencyCode.lowercase(Locale.ROOT),
            "price" to price,
            "price_cents" to priceAmountMicros / MICROS_PER_CENT,
        )
    }
}
