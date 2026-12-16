package com.metalsyntax.paritykt.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.file.Files

class StoreTest {
    private lateinit var usd: Account
    private lateinit var ves: Account

    @Before fun setUp() {
        Store.initForTest(Files.createTempDirectory("parity").toFile())
        Store.setRates(Rates(usd = 40.0, eur = 44.0, updatedAt = nowIso()))
        usd = Account(name = "Zelle", currency = Currency.USD, balance = 100.0).also(Store::saveAccount)
        ves = Account(name = "Banco", currency = Currency.VES, balance = 4000.0).also(Store::saveAccount)
    }

    private fun bal(a: Account) = Store.data.account(a.id)!!.balance
    private fun tx(type: TxType, amount: Double, from: Account, to: Account? = null, fee: Double? = null) =
        Transaction(amount = amount, originalCurrency = from.currency, exchangeRate = 0.0, normalizedAmountUSD = 0.0, type = type,
            category = "food", accountId = from.id, toAccountId = to?.id, date = "2026-11-02T10:00", fee = fee)

    @Test fun expenseAndIncomeMoveBalanceAndNormalizeToUsd() {
        val e = tx(TxType.EXPENSE, 800.0, ves).also(Store::saveTx)
        assertEquals(3200.0, bal(ves), 1e-9)
        assertEquals(20.0, Store.data.transactions.first { it.id == e.id }.normalizedAmountUSD, 1e-9) // 800 Bs / 40
        Store.saveTx(tx(TxType.INCOME, 50.0, usd))
        assertEquals(150.0, bal(usd), 1e-9)
    }

    @Test fun editRevertsOldEffectAndDeleteRestoresAndLeavesTombstone() {
        val e = tx(TxType.EXPENSE, 30.0, usd).also(Store::saveTx)
        Store.saveTx(e.copy(amount = 10.0))
        assertEquals(90.0, bal(usd), 1e-9)
        Store.deleteTx(e.id)
        assertEquals(100.0, bal(usd), 1e-9)
        assertTrue(Store.data.tombstones.any { it.id == e.id })
    }

    @Test fun transferAcrossCurrenciesWithFee() {
        Store.saveTx(tx(TxType.TRANSFER, 10.0, usd, ves, fee = 0.5)) // 10 $ → 400 Bs, comisión 0,5 $
        assertEquals(89.5, bal(usd), 1e-9)
        assertEquals(4400.0, bal(ves), 1e-9)
    }

    @Test fun accountWithMovementsCannotBeDeleted() {
        Store.saveTx(tx(TxType.EXPENSE, 1.0, usd))
        assertFalse(Store.deleteAccount(usd.id))
    }

    @Test fun mergeKeepsNewestAndHonorsTombstones() {
        val a = tx(TxType.EXPENSE, 5.0, usd).also(Store::saveTx)
        val remoteEdit = Store.data.transactions.first().copy(note = "remoto", updatedAt = "2999-01-01T00:00:00Z")
        val dead = tx(TxType.EXPENSE, 7.0, usd)
        Store.merge(AppData(transactions = listOf(remoteEdit, dead), tombstones = listOf(Tombstone(dead.id, nowIso()))))
        assertEquals("remoto", Store.data.transactions.first { it.id == a.id }.note)
        assertFalse(Store.data.transactions.any { it.id == dead.id })
    }

    @Test fun backupRoundTripKeepsUnknownWebFields() {
        val t = tx(TxType.EXPENSE, 3.0, usd).copy(extra = org.json.JSONObject().put("fiscalTag", "NEUTRAL"))
        Store.saveTx(t)
        val back = Store.decode(Store.encode(Store.data))
        assertEquals("NEUTRAL", back.transactions.first { it.id == t.id }.extra.getString("fiscalTag"))
        assertEquals(Store.data.accounts.size, back.accounts.size)
    }

    @Test fun scheduledPostAdvancesDate() {
        val s = ScheduledPayment(name = "Alquiler", amount = 20.0, currency = Currency.USD, date = "2026-11-01", frequency = Frequency.MONTHLY, accountId = usd.id)
        Store.saveScheduled(s)
        assertTrue(Store.postScheduled(s))
        assertEquals(80.0, bal(usd), 1e-9)
        assertEquals("2026-12-01", Store.data.scheduled.first().date)
    }

    @Test fun scheduledInUsdPaidFromBolivarWalletIsConverted() {
        val s = ScheduledPayment(name = "Netflix", amount = 10.0, currency = Currency.USD, date = "2026-11-01", frequency = Frequency.MONTHLY, accountId = ves.id)
        Store.saveScheduled(s)
        assertTrue(Store.postScheduled(s))
        assertEquals(3600.0, bal(ves), 1e-9) // 10 $ × 40, no 10 Bs
    }

    /** Respaldo completo como lo arma la web (useGoogleDriveSync localData): todas las secciones deben entrar. */
    @Test fun webFullBackupImportsEverySection() {
        val web = org.json.JSONObject("""{
          "userId":"Ana","lastBackup":"2026-11-01T10:00:00.000Z","exchangeRate":40,
          "userProfile":{"id":"p1","name":"Ana","language":"es","rateType":"OFFICIAL"},
          "accounts":[{"id":"a1","name":"Zelle","currency":"USD","balance":120.5,"icon":"wallet"}],
          "transactions":[{"id":"t1","amount":10,"originalCurrency":"USD","exchangeRate":40,"normalizedAmountUSD":10,"type":"EXPENSE",
             "category":"food","accountId":"a1","note":"","date":"2026-11-01T12:00:00.000Z","receipt":"data:image/jpeg;base64,AAAA","fiscalTag":"NEUTRAL"}],
          "scheduledPayments":[{"id":"s1","name":"Alquiler","amount":"300","currency":"USD","date":"2026-11-05","frequency":"Monthly","type":"EXPENSE","category":"home","accountId":"a1","autoPost":false}],
          "budgets":[{"categoryId":"food","limit":200,"month":"2026-11"}],
          "goals":[{"id":"g1","name":"Moto","targetAmount":1500,"savedAmount":300,"deadline":"2027-06-01","icon":"flag","color":"#00897B","contributions":[]}],
          "shoppingItems":[],"shoppingLists":[{"id":"l1","name":"Mercado","items":[{"id":"i1","name":"Arroz","quantity":"2","completed":false}],"createdAt":"2026-11-01"}],
          "syncQueue":[]
        }""")
        val d = Store.decode(web)
        assertEquals(1, d.accounts.size); assertEquals(1, d.transactions.size); assertEquals(1, d.scheduled.size)
        assertEquals(1, d.budgets.size); assertEquals(1, d.goals.size); assertEquals(1, d.lists.size)
        assertEquals(300.0, d.scheduled.first().amount, 1e-9) // la web a veces guarda montos como texto
        assertEquals(Frequency.MONTHLY, d.scheduled.first().frequency)
        // el recibo y campos que el MVP no usa se conservan para devolverlos a la web
        assertTrue(Store.encode(d).getJSONArray("transactions").getJSONObject(0).has("receipt"))
        assertTrue(Store.encode(d).getJSONArray("goals").getJSONObject(0).has("contributions"))
    }

    @Test fun analysisMatchesWebRules() {
        val m = java.time.YearMonth.of(2026, 11)
        Store.saveTx(tx(TxType.INCOME, 100.0, usd).copy(category = "work"))
        Store.saveTx(tx(TxType.EXPENSE, 40.0, usd).copy(category = "home"))          // 40 % del ingreso → gasto excesivo
        repeat(7) { Store.saveTx(tx(TxType.EXPENSE, 2.0, usd).copy(category = "coffee")) } // 7 gastos de 2 → fuga hormiga
        val a = Store.data.analysis(m)
        assertEquals(100.0, a.income, 1e-9); assertEquals(54.0, a.expense, 1e-9); assertEquals(46.0, a.net, 1e-9)
        assertEquals(listOf("home", "coffee"), a.topExpenses.map { it.first.id })
        assertEquals(listOf(false to "home", true to "coffee"), a.leaks.map { it.impulse to it.category.id })
        val totals = Store.data.monthlyTotals(m)
        assertEquals(6, totals.size); assertEquals(m, totals.last().first); assertEquals(100.0, totals.last().second, 1e-9)
    }

    @Test fun editingKeepsOrderAndReorderPersists() {
        val c = Account(name = "Cash", currency = Currency.USD, balance = 1.0).also(Store::saveAccount)
        Store.saveAccount(usd.copy(name = "Zelle 2"))                      // editar no la manda al final
        assertEquals(listOf(usd.id, ves.id, c.id), Store.data.accounts.map { it.id })
        Store.reorderAccounts(Store.data.accounts.reversed())
        assertEquals(listOf(c.id, ves.id, usd.id), Store.data.accounts.map { it.id })
        val reread = Store.decode(Store.encode(Store.data))                  // el orden y el cliente sobreviven al JSON
        assertEquals(listOf(c.id, ves.id, usd.id), reread.accounts.map { it.id })
        Store.saveAccount(c.copy(payrollClient = "Acme"))
        assertEquals("Acme", Store.decode(Store.encode(Store.data)).accounts.first().payrollClient)
    }

    @Test fun unreadableFileIsSetAsideNotOverwritten() {
        val dir = Files.createTempDirectory("parity-bad").toFile()
        Store.initForTest(dir)
        java.io.File(dir, "parity.json").writeText("{ no es json")
        Store.load()
        assertTrue(dir.listFiles()!!.any { it.name.startsWith("parity.unreadable.") && it.readText() == "{ no es json" })
        Store.saveAccount(Account(name = "Nueva", currency = Currency.USD, balance = 0.0)) // escribir después no toca la copia
        assertTrue(dir.listFiles()!!.any { it.name.startsWith("parity.unreadable.") && it.readText() == "{ no es json" })
    }

    @Test fun webJsonExportBringsScheduledBudgetsGoalsAndLegacyItems() {
        // forma del «Respaldo JSON» de la web ya corregido (DataPortabilityView): igual que la copia de Drive
        val o = org.json.JSONObject("""{"version":3,"userProfile":{"name":"Ana"},"accounts":[],"transactions":[],
          "scheduledPayments":[{"id":"s1","name":"Alquiler","amount":300,"currency":"USD","date":"2026-11-05","frequency":"Monthly","type":"EXPENSE","category":"home"}],
          "budgets":[{"categoryId":"food","limit":250,"month":"2026-11"}],
          "goals":[{"id":"g1","name":"Fondo","targetAmount":620,"savedAmount":254,"deadline":"2027-02-28","icon":"flag","color":"#fff"}],
          "shoppingLists":[],"shoppingItems":[{"id":"i1","name":"Arroz","quantity":"2","completed":false,"price":1.5}]}""")
        val d = Store.decode(o)
        assertEquals(listOf("Alquiler"), d.scheduled.map { it.name }); assertEquals(Frequency.MONTHLY, d.scheduled.first().frequency)
        assertEquals(250.0, d.budgets.single().limit, 1e-9); assertEquals("2026-11", d.budgets.single().month)
        assertEquals(254.0, d.goals.single().savedAmount, 1e-9)
        assertEquals(listOf("Arroz"), d.lists.single().items.map { it.name })
    }

    @Test fun budgetsAreUniquePerMonthAndGeneralOnesCanBeHiddenPerMonth() {
        val nov = java.time.YearMonth.of(2026, 11); val dec = nov.plusMonths(1)
        Store.saveBudget(Budget("food", 100.0))                    // general
        Store.saveBudget(Budget("food", 250.0, "2026-11"))         // específico de noviembre: no pisa el general
        assertEquals(2, Store.data.budgets.size)
        assertEquals(listOf(250.0), Store.data.activeBudgets(nov).map { it.limit })
        assertEquals(listOf(100.0), Store.data.activeBudgets(dec).map { it.limit })
        Store.removeBudget(Store.data.activeBudgets(dec).single(), dec)   // quitar el general solo en diciembre
        assertTrue(Store.data.activeBudgets(dec).isEmpty())
        assertEquals(listOf(250.0), Store.data.activeBudgets(nov).map { it.limit })
        Store.copyBudgets(nov, dec)
        assertEquals(listOf(250.0), Store.data.activeBudgets(dec).map { it.limit })
    }

    @Test fun calculatorEvaluatesWithPrecedence() {
        assertEquals(14.0, Calc.eval("2+3×4")!!, 1e-9)
        assertEquals(2.5, Calc.eval("10÷4")!!, 1e-9)
        assertEquals(1.5, Calc.eval("3,5-2")!!, 1e-9)
        assertEquals(null, Calc.eval("5+"))
        assertEquals(null, Calc.eval("5÷0"))
    }

    @Test fun expenseInOtherCurrencyWithFeeUsesTransactionRate() {
        // gasto de 10 $ desde la cuenta en Bs con 1 $ de comisión, a 40 Bs/$ → -440 Bs
        val e = tx(TxType.EXPENSE, 10.0, ves).copy(originalCurrency = Currency.USD, fee = 1.0).also(Store::saveTx)
        assertEquals(3560.0, bal(ves), 1e-9)
        Store.setRates(Rates(usd = 50.0, eur = 55.0, updatedAt = nowIso()))   // la tasa cambia después
        Store.deleteTx(e.id)                                                   // revertir usa la tasa guardada
        assertEquals(4000.0, bal(ves), 1e-9)
    }

    @Test fun drivePrunesOnlyOldDailyAndLegacySyncFiles() {
        val today = java.time.LocalDate.of(2026, 11, 2)
        val p = com.metalsyntax.paritykt.sync.Sync::pruneable
        assertFalse(p("parity_sync_2026-11-02.json", today))                 // el de hoy
        assertFalse(p("parity_sync_2026-10-05.json", today))                 // dentro de 30 días
        assertTrue(p("parity_sync_2026-09-30.json", today))                  // más viejo
        assertTrue(p("parity_sync_2026-11-03T00-10-20.963Z.json", today))    // formato viejo de la app
        assertFalse(p("parity_sync_raro.json", today))                       // nombres desconocidos no se tocan
    }

    @Test fun deletedListsDoNotComeBackOnSyncUnlessEditedLater() {
        val old = ShoppingList(name = "Chinos", updatedAt = "2026-11-01T10:00:00Z")
        Store.merge(AppData(lists = listOf(old)))                       // llega de Drive
        Store.deleteList(old.id)                                         // el usuario la borra
        Store.merge(AppData(lists = listOf(old)))                       // Drive todavía la tiene
        assertTrue(Store.data.lists.isEmpty())
        assertTrue(Store.decode(Store.encode(Store.data)).deleted.any { it.kind == "list" && it.id == old.id }) // el borrado viaja en el JSON
        Store.merge(AppData(lists = listOf(old.copy(name = "Chinos 2", updatedAt = "2099-01-01T00:00:00Z")))) // editada después en otro lado
        assertEquals(listOf("Chinos 2"), Store.data.lists.map { it.name })
    }

    @Test fun webListWithoutUpdatedAtStaysDeleted() {
        val web = Store.decode(org.json.JSONObject("""{"shoppingLists":[{"id":"L1","name":"Emporium","items":[],"createdAt":"2026-10-01T00:00:00Z"}]}"""))
        Store.merge(web); Store.deleteList("L1"); Store.merge(web)
        assertTrue(Store.data.lists.isEmpty())
    }

    @Test fun goalContributionAndReturnPreserveFullTraceability() {
        val g = Goal(name = "Viaje", targetAmount = 100.0, deadline = "2027-01-01")
        Store.saveGoal(g)

        // Aporte desde cuenta en Bs (400 Bs a 40 Bs/$ = 10 USD)
        assertTrue(Store.contributeToGoal(g.id, ves.id, 400.0, "Primer aporte"))
        assertEquals(3600.0, bal(ves), 1e-9)
        var savedGoal = Store.data.goals.single { it.id == g.id }
        assertEquals(10.0, savedGoal.savedAmount, 1e-9)
        assertEquals(1, savedGoal.contributions.size)
        val c1 = savedGoal.contributions.single()
        assertEquals(ves.id, c1.accountId)
        assertEquals(400.0, c1.amount, 1e-9)
        assertTrue(c1.transactionId != null)
        assertEquals(TxType.EXPENSE, Store.data.transactions.single { it.id == c1.transactionId }.type)

        // Devolver el aporte hacia otra billetera (USD): 400 Bs -> 10 USD
        assertTrue(Store.returnGoalContribution(g.id, c1.id, usd.id))
        assertEquals(110.0, bal(usd), 1e-9)
        savedGoal = Store.data.goals.single { it.id == g.id }
        assertEquals(0.0, savedGoal.savedAmount, 1e-9)
        assertTrue(savedGoal.contributions.isEmpty())
        assertEquals(1, savedGoal.returns.size)
        val r1 = savedGoal.returns.single()
        assertEquals(ves.id, r1.fromAccountId)
        assertEquals(usd.id, r1.toAccountId)
        assertEquals(10.0, r1.amount, 1e-9)
        assertEquals(TxType.INCOME, Store.data.transactions.single { it.id == r1.transactionId }.type)

        // Aporte que completa la meta y retiro parcial
        assertTrue(Store.contributeToGoal(g.id, usd.id, 100.0))
        savedGoal = Store.data.goals.single { it.id == g.id }
        assertTrue(savedGoal.completed)
        assertEquals(10.0, bal(usd), 1e-9)

        assertTrue(Store.withdrawFromGoal(g.id, usd.id, 25.0, "Emergencia"))
        savedGoal = Store.data.goals.single { it.id == g.id }
        assertFalse(savedGoal.completed)
        assertEquals(75.0, savedGoal.savedAmount, 1e-9)
        assertEquals(35.0, bal(usd), 1e-9)
        assertEquals(2, savedGoal.returns.size)

        // Round-trip JSON conserva aportes y retiros
        val decoded = Store.decode(Store.encode(Store.data)).goals.single { it.id == g.id }
        assertEquals(1, decoded.contributions.size)
        assertEquals(2, decoded.returns.size)
        assertEquals(ves.id, decoded.returns.first().fromAccountId)
        assertEquals(usd.id, decoded.returns.first().toAccountId)
    }
}
