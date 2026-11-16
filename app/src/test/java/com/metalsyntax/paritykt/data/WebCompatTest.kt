package com.metalsyntax.paritykt.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.YearMonth

/** Datos que vienen de la web y antes la app Kotlin perdía o mostraba mal. */
class WebCompatTest {
    private fun exp(cat: String, usd: Double, date: String, extra: JSONObject = JSONObject()) = Transaction(amount = usd, originalCurrency = Currency.USD,
        exchangeRate = 1.0, normalizedAmountUSD = usd, type = TxType.EXPENSE, category = cat, accountId = "a", date = date, extra = extra)

    @Test fun customEnvelopeCountsParentCategoryAndBudgetMonth() {
        val b = Budget("custom_1", 100.0, extra = JSONObject().put("customName", "Viaje").put("parentCategoryId", "food").put("customIcon", "plane"))
        val d = AppData(budgets = listOf(b), transactions = listOf(
            exp("food", 20.0, "2026-11-03T10:00"),
            exp("food", 5.0, "2026-10-30T10:00", JSONObject().put("budgetMonth", "2026-11")), // asignado a noviembre
            exp("food", 7.0, "2026-11-04T10:00", JSONObject().put("budgetMonth", "2026-12")), // movido a diciembre
            exp("transport", 50.0, "2026-11-05T10:00"),
        ))
        assertEquals(25.0, d.spentUsd(b, YearMonth.of(2026, 11)), 1e-9)
        assertEquals(7.0, d.spentUsd(b, YearMonth.of(2026, 12)), 1e-9)
        assertEquals("Viaje", b.shownCategory.key)
        assertEquals("plane", b.shownCategory.icon)
    }

    @Test fun shoppingItemKeepsWebFieldsOnSave() {
        val web = JSONObject("""{"id":"l1","name":"Mercado","items":[{"id":"i1","name":"Arroz","quantity":"2","completed":false,"categoryId":"food","price":3.5}]}""")
        val again = Json.list(Json.list(web)).getJSONArray("items").getJSONObject(0)
        assertEquals("food", again.getString("categoryId"))
        assertEquals(3.5, again.getDouble("price"), 1e-9)
    }
}
