package com.metalsyntax.paritykt.data

/**
 * Cálculos de las «herramientas de calle» (benchmark Monto / La Mandarina / Arco):
 * Cuenta Real (IVA, servicio, propina, IGTF y división entre personas),
 * Pago Mixto (parte a BCV + resto a P2P/USDT) y la brecha BCV↔P2P.
 * Lógica pura y sin Android: se prueba sola en StreetTest.
 */
object Street {

    fun gapPct(bcv: Double, p2p: Double): Double? = if (bcv > 0 && p2p > 0) (p2p - bcv) / bcv * 100 else null

    /** Convierte entre monedas de Parity con las tasas dadas (VES por USD/EUR). */
    fun convert(amount: Double, from: Currency, to: Currency, usdRate: Double, eurRate: Double): Double {
        if (from == to || (from.usdLike && to.usdLike)) return amount
        val ves = when (from) {
            Currency.VES -> amount
            Currency.EUR -> amount * eurRate
            else -> amount * usdRate
        }
        val res = when (to) {
            Currency.VES -> ves
            Currency.EUR -> if (eurRate > 0) ves / eurRate else ves
            else -> if (usdRate > 0) ves / usdRate else ves
        }
        return if (res.isFinite()) res else 0.0
    }

    /** Un cargo de la Cuenta Real: IVA/servicio/propina/IGTF con % editable. */
    data class BillCharge(val key: String, val pct: Double, val enabled: Boolean)

    /** Desglose de la Cuenta Real: cada cargo activo sobre el subtotal, total y parte por persona. */
    data class Bill(
        val subtotal: Double,
        val lines: List<Pair<String, Double>>, // clave i18n del cargo → monto
        val total: Double,
        val people: Int,
        val perPerson: Double,
    )

    fun bill(subtotal: Double, charges: List<BillCharge>, people: Int): Bill {
        val p = people.coerceAtLeast(1)
        val lines = charges.filter { it.enabled && it.pct > 0 }
            .map { it.key to round2(subtotal * it.pct / 100) }
        val total = round2(subtotal + lines.sumOf { it.second })
        return Bill(subtotal, lines, total, p, round2(total / p))
    }

    /** Cargos por defecto de un comercio en Venezuela: IVA 16, servicio 10, propina 10, IGTF 3 (apagado). */
    fun defaultCharges() = listOf(
        BillCharge("kt_iva", 16.0, true),
        BillCharge("kt_service", 10.0, true),
        BillCharge("kt_tip", 10.0, true),
        BillCharge("kt_igtf", 3.0, false),
    )

    /**
     * Pago Mixto: del total (en USD), [bcvPartUsd] se paga a tasa BCV (en bolívares)
     * y el resto a P2P (en divisas/USDT). Devuelve (Bs a BCV, USD a P2P, Bs equiv. del resto a P2P).
     */
    data class Mixed(val bcvVes: Double, val p2pUsd: Double, val p2pVes: Double)

    fun mixedPayment(totalUsd: Double, bcvPartUsd: Double, bcvRate: Double, p2pRate: Double): Mixed {
        val bcvPart = bcvPartUsd.coerceIn(0.0, totalUsd.coerceAtLeast(0.0))
        val rest = (totalUsd - bcvPart).coerceAtLeast(0.0)
        return Mixed(round2(bcvPart * bcvRate), round2(rest), round2(rest * p2pRate))
    }

    fun round2(v: Double) = Math.round(v * 100) / 100.0
}
