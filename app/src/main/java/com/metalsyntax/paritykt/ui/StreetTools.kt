package com.metalsyntax.paritykt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.metalsyntax.paritykt.data.*
import org.json.JSONObject

/**
 * Herramientas de calle (benchmark La Mandarina): Cuenta Real y Pago Mixto,
 * conectadas a las cuentas de Parity (registran el gasto al instante).
 */

private fun streetTx(amount: Double, currency: Currency, accountId: String, category: String, note: String, extra: JSONObject): Transaction =
    Transaction(amount = amount, originalCurrency = currency, exchangeRate = 0.0, normalizedAmountUSD = 0.0,
        type = TxType.EXPENSE, category = category, accountId = accountId, note = note, date = nowIso(), extra = extra)

/** Moneda de la transacción desde un monto en [from], expresada en la moneda de la cuenta destino. */
private fun inAccount(amount: Double, from: Currency, accountCurrency: Currency): Double {
    val r = Store.data.rates
    val usdRate = r.bcvUsd.takeIf { it > 0 } ?: r.usd
    return Street.round2(Street.convert(amount, from, accountCurrency, usdRate, r.bcvEur.takeIf { it > 0 } ?: r.eur))
}

@Composable
private fun CurrencyChips(selected: Currency, onPick: (Currency) -> Unit) {
    Row(Modifier.clip(CircleShape).background(Surface1).padding(4.dp)) {
        listOf(Currency.USD, Currency.VES).forEach { c ->
            val on = c == selected
            Text(c.name, Modifier.clip(CircleShape).background(if (on) Brand else Color.Transparent).tap(onClick = { onPick(c) })
                .padding(horizontal = 14.dp, vertical = 7.dp),
                style = MaterialTheme.typography.labelMedium, color = if (on) Color.White else Muted)
        }
    }
}

@Composable
private fun AccountAndCategoryPickers(
    accountId: String?, onAccount: (String) -> Unit,
    category: String, onCategory: (String) -> Unit, accountLabel: String = "wallet",
) {
    val d = Store.data
    Picker(t(accountLabel), d.accounts.map { it.id to "${it.name} · ${it.currency.name}" }, accountId, onSelect = onAccount)
    Spacer(Modifier.height(10.dp))
    val cats = remember { CATEGORIES.filter { !it.income && it.id != "transfer" } }
    Picker(t("category"), cats.map { it.id to it.name }, category, onSelect = onCategory)
}

@Composable
fun CuentaRealSheet(onDismiss: () -> Unit, onSaved: (String) -> Unit) {
    val d = Store.data
    var subtotal by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf(Currency.USD) }
    var people by remember { mutableIntStateOf(1) }
    var charges by remember { mutableStateOf(Street.defaultCharges().map { Triple(it.key, trimPct(it.pct), it.enabled) }) }
    var accountId by remember { mutableStateOf(d.accounts.firstOrNull { it.currency == Currency.USD }?.id ?: d.accounts.firstOrNull()?.id) }
    var category by remember { mutableStateOf("food") }
    val sub = parseAmount(subtotal) ?: 0.0
    val bill = Street.bill(sub, charges.map { Street.BillCharge(it.first, parseAmount(it.second) ?: 0.0, it.third) }, people)
    val acc = d.account(accountId)

    TitledSheet(t("kt_real_bill"), onDismiss = onDismiss) {
        if (d.accounts.isEmpty()) { EmptyNote(t("kt_first_wallet")); return@TitledSheet }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Field(subtotal, { subtotal = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, t("kt_subtotal"), number = true, suffix = if (currency == Currency.VES) "Bs" else "$") }
            Spacer(Modifier.width(10.dp)); CurrencyChips(currency) { currency = it }
        }
        Spacer(Modifier.height(6.dp))
        charges.forEachIndexed { i, (key, pct, enabled) ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Toggle(enabled) { v -> charges = charges.mapIndexed { j, c -> if (j == i) c.copy(third = v) else c } }
                Spacer(Modifier.width(8.dp))
                Text(t(key), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = if (enabled) Ink else Muted)
                Field(pct, { v -> charges = charges.mapIndexed { j, c -> if (j == i) c.copy(second = v.filter { ch -> ch.isDigit() || ch == '.' || ch == ',' }) else c } },
                    "%", number = true, suffix = "%", modifier = Modifier.width(84.dp))
            }
        }
        LinkText("+ ${t("kt_igtf")}", Brand, Modifier.padding(top = 2.dp)) {
            if (charges.none { it.first == "kt_igtf" }) charges = charges + Triple("kt_igtf", "3", false)
            else charges = charges.map { if (it.first == "kt_igtf") it.copy(third = !it.third) else it }
        }
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(t("kt_people_q"), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = Ink)
            Stepper(people) { people = it.coerceIn(1, 50) }
        }
        Spacer(Modifier.height(12.dp))
        GlassCard(Modifier.fillMaxWidth(), radius = 18.dp, color = Bg) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                BillLine(t("kt_subtotal"), sub, currency)
                bill.lines.forEach { (key, v) -> BillLine(t(key), v, currency) }
                HorizontalDivider(color = Surface1)
                BillLine(t("total"), bill.total, currency, bold = true)
                BillLine(t("kt_per_person"), bill.perPerson, currency, bold = true, color = Brand)
            }
        }
        Spacer(Modifier.height(14.dp))
        AccountAndCategoryPickers(accountId ?: "", { accountId = it }, category, { category = it })
        Spacer(Modifier.height(16.dp))
        BrandButton(t("kt_register_my_part"), Modifier.fillMaxWidth().height(52.dp), Icons.Outlined.ReceiptLong,
            enabled = sub > 0 && acc != null) {
            val a = acc ?: return@BrandButton
            val amount = inAccount(bill.perPerson, currency, a.currency)
            val extra = JSONObject()
                .put("streetTool", "cuentaReal").put("subtotal", sub).put("currency", currency.name)
                .put("people", bill.people).put("total", bill.total)
                .put("charges", JSONObject().also { o -> bill.lines.forEach { (k, v) -> o.put(k, v) } })
            Store.saveTx(streetTx(amount, a.currency, a.id, category,
                "${t("kt_bill_note")} · ${num(sub)} ${if (currency == Currency.VES) "Bs" else "$"} / ${bill.people}", extra))
            onSaved(t("kt_bill_done"))
        }
    }
}

@Composable
private fun BillLine(label: String, v: Double, c: Currency, bold: Boolean = false, color: Color = Ink) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = if (bold) Ink else Muted,
            fontWeight = if (bold) FontWeight.Bold else null)
        Text(money(v, c), style = MaterialTheme.typography.bodyMedium, color = color, fontWeight = if (bold) FontWeight.Bold else null)
    }
}

@Composable
fun PagoMixtoSheet(onDismiss: () -> Unit, onSaved: (String) -> Unit) {
    val d = Store.data
    val r = d.rates
    var total by remember { mutableStateOf("") }
    var bcvPart by remember { mutableStateOf("") }
    var accountBs by remember { mutableStateOf(d.accounts.firstOrNull { it.currency == Currency.VES }?.id ?: d.accounts.firstOrNull()?.id) }
    var accountFx by remember { mutableStateOf(d.accounts.firstOrNull { it.currency.usdLike }?.id ?: d.accounts.firstOrNull()?.id) }
    var category by remember { mutableStateOf("food") }
    val totalUsd = parseAmount(total) ?: 0.0
    val mixed = Street.mixedPayment(totalUsd, parseAmount(bcvPart) ?: 0.0, r.bcvUsd.takeIf { it > 0 } ?: r.usd, r.p2pUsdEff)
    val accBs = d.account(accountBs); val accFx = d.account(accountFx)
    val gap = r.gapPct

    TitledSheet(t("kt_mixed_payment"), onDismiss = onDismiss) {
        if (d.accounts.isEmpty()) { EmptyNote(t("kt_first_wallet")); return@TitledSheet }
        GlassCard(Modifier.fillMaxWidth(), radius = 18.dp, color = Bg) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                BillLine("USD BCV", r.bcvUsd, Currency.VES)
                BillLine(t("kt_p2p_rate"), r.p2pUsdEff, Currency.VES)
                if (gap != null) BillLine(t("kt_gap"), gap, Currency.USD, color = Warning)
            }
        }
        Spacer(Modifier.height(14.dp))
        Field(total, { total = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, t("kt_total_bill"), number = true, suffix = "$")
        Spacer(Modifier.height(10.dp))
        Field(bcvPart, { bcvPart = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, t("kt_mixed_bcv_part"), number = true, suffix = "$")
        Spacer(Modifier.height(12.dp))
        GlassCard(Modifier.fillMaxWidth(), radius = 18.dp, color = Bg) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                BillLine(t("kt_mixed_bcv_note"), mixed.bcvVes, Currency.VES, bold = true)
                BillLine(t("kt_mixed_p2p_note"), mixed.p2pUsd, Currency.USD, bold = true, color = Brand)
                BillLine("≈ Bs · P2P", mixed.p2pVes, Currency.VES)
            }
        }
        Spacer(Modifier.height(14.dp))
        Caps(t("kt_mixed_bcv_note")); Spacer(Modifier.height(6.dp))
        AccountAndCategoryPickers(accountBs ?: "", { accountBs = it }, category, { category = it })
        Spacer(Modifier.height(14.dp))
        Caps(t("kt_mixed_p2p_note")); Spacer(Modifier.height(6.dp))
        Picker(t("wallet"), d.accounts.map { it.id to "${it.name} · ${it.currency.name}" }, accountFx, onSelect = { accountFx = it })
        Spacer(Modifier.height(16.dp))
        BrandButton(t("kt_register_mixed"), Modifier.fillMaxWidth().height(52.dp), Icons.Outlined.Payments,
            enabled = totalUsd > 0 && (parseAmount(bcvPart) ?: 0.0) <= totalUsd && accBs != null && accFx != null) {
            val base = JSONObject().put("streetTool", "pagoMixto").put("totalUsd", totalUsd).put("bcvUsd", r.bcvUsd).put("p2pUsd", r.p2pUsdEff)
            if (mixed.bcvVes > 0 && accBs != null) {
                val amt = inAccount(mixed.bcvVes, Currency.VES, accBs.currency)
                Store.saveTx(streetTx(amt, accBs.currency, accBs.id, category, t("kt_mixed_bcv_note"),
                    JSONObject(base.toString()).put("part", "bcv").put("partUsd", parseAmount(bcvPart) ?: 0.0)))
            }
            if (mixed.p2pUsd > 0 && accFx != null) {
                val amt = inAccount(mixed.p2pUsd, Currency.USD, accFx.currency)
                Store.saveTx(streetTx(amt, accFx.currency, accFx.id, category, t("kt_mixed_p2p_note"),
                    JSONObject(base.toString()).put("part", "p2p").put("partUsd", mixed.p2pUsd)))
            }
            onSaved(t("kt_mixed_done"))
        }
    }
}

private fun trimPct(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
