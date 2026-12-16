package com.metalsyntax.paritykt.data

import com.metalsyntax.paritykt.ui.parseAmount
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class RegressionSecurityTest {

    private lateinit var usdAcc: Account
    private lateinit var vesAcc: Account
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("reg_test").toFile()
        Store.initForTest(tempDir)
        Store.setRates(Rates(usd = 40.0, eur = 44.0, updatedAt = nowIso()))
        usdAcc = Account(id = "acc-usd", name = "Zelle", currency = Currency.USD, balance = 1000.0).also(Store::saveAccount)
        vesAcc = Account(id = "acc-ves", name = "Banesco", currency = Currency.VES, balance = 40000.0).also(Store::saveAccount)
    }

    @Test
    fun testParseAmount_handlesAllLocalesCorrectly() {
        // Formato anglosajón
        assertEquals(1234.56, parseAmount("1,234.56")!!, 1e-4)
        assertEquals(1000.0, parseAmount("1,000")!!, 1e-4)
        assertEquals(1500.5, parseAmount("1,500.50")!!, 1e-4)

        // Formato latinoamericano / europeo
        assertEquals(1234.56, parseAmount("1.234,56")!!, 1e-4)
        assertEquals(50.25, parseAmount("50,25")!!, 1e-4)
        assertEquals(50.25, parseAmount("50.25")!!, 1e-4)
    }

    @Test
    fun testZeroRate_doesNotProduceInfinity() {
        Store.setRates(Rates(usd = 0.0, eur = 0.0))
        val tx = Transaction(
            id = "tx-safe", amount = 100.0, originalCurrency = Currency.VES,
            exchangeRate = 0.0, normalizedAmountUSD = 0.0, type = TxType.TRANSFER,
            category = "transfer", accountId = vesAcc.id, toAccountId = usdAcc.id,
            date = "2026-11-18T10:00:00"
        )
        Store.saveTx(tx)
        val usdBal = Store.data.account(usdAcc.id)!!.balance
        assertTrue("El saldo debe ser un número finito", usdBal.isFinite())
        assertFalse("El saldo no puede ser infinito", usdBal.isInfinite())
    }

    @Test
    fun testSelfTransfer_preservesFundsMinusFee() {
        val selfTx = Transaction(
            id = "tx-self", amount = 200.0, originalCurrency = Currency.USD,
            exchangeRate = 1.0, normalizedAmountUSD = 200.0, type = TxType.TRANSFER,
            category = "transfer", accountId = usdAcc.id, toAccountId = usdAcc.id,
            date = "2026-11-18T10:00:00", fee = 5.0
        )
        Store.saveTx(selfTx)
        val finalBal = Store.data.account(usdAcc.id)!!.balance
        // Debe descontar únicamente la comisión de 5.0, conservando los 200.0
        assertEquals(995.0, finalBal, 1e-9)
    }

    @Test
    fun testNegativeExpense_isRejectedOrNormalized() {
        val glitchTx = Transaction(
            id = "tx-neg", amount = -500.0, originalCurrency = Currency.USD,
            exchangeRate = 1.0, normalizedAmountUSD = -500.0, type = TxType.EXPENSE,
            category = "food", accountId = usdAcc.id, date = "2026-11-18T10:00:00"
        )
        Store.saveTx(glitchTx)
        val afterBal = Store.data.account(usdAcc.id)!!.balance
        // No debe inflar el saldo a 1500.0
        assertEquals(1000.0, afterBal, 1e-9)
    }

    @Test
    fun testOrphanedPayment_doesNotBlockOtherScheduledPayments() {
        val broken = ScheduledPayment(
            id = "s-orphan", name = "Rota", amount = 10.0, currency = Currency.USD,
            date = "2026-11-01", frequency = Frequency.MONTHLY, accountId = "no-existe", autoPost = true
        )
        val valid = ScheduledPayment(
            id = "s-valid", name = "Valida", amount = 50.0, currency = Currency.USD,
            date = "2026-11-01", frequency = Frequency.MONTHLY, accountId = usdAcc.id, autoPost = true
        )
        Store.saveScheduled(broken)
        Store.saveScheduled(valid)

        Store.load()

        val validProcessed = Store.data.transactions.any { it.scheduledId == "s-valid" }
        assertTrue("El pago válido debió haberse procesado a pesar del pago roto", validProcessed)
        assertFalse("El pago huérfano debe desactivarse para no bloquear", Store.data.scheduled.first { it.id == "s-orphan" }.autoPost)
    }

    @Test
    fun testPinExternalTimeout_expiresAfterWindow() {
        val t0 = 1_000_000L
        Pin.markExternal(t0)
        assertTrue(Pin.consumeExternal(t0 + 10_000L))
        assertFalse(Pin.shouldLockOnResume(t0 + 60_000L))

        Pin.markExternal(t0)
        assertFalse(Pin.consumeExternal(t0 + Pin.EXTERNAL_TIMEOUT_MS + 1L))

        Pin.markExternal(t0)
        assertTrue(Pin.consumeExternal(t0 + 100L))
        assertTrue(Pin.shouldLockOnResume(t0 + Pin.EXTERNAL_TIMEOUT_MS + 500L))
    }

    @Test
    fun testVault_truncatedKeyFileIsRejectedAndLockClearsKey() {
        val truncated = File(tempDir, "vault.key").apply { writeBytes(ByteArray(12)) }
        assertFalse(Vault.isValidKeyFile(truncated))
        val valid = File(tempDir, "vault_ok.key").apply { writeBytes(ByteArray(60)) }
        assertTrue(Vault.isValidKeyFile(valid))
        Vault.lock()
        assertFalse(Vault.isKeyLoaded())
    }

    @Test
    fun testStoreLoadError_setsUiNotificationFileName() {
        File(tempDir, "parity.json").writeText("{ corrupt json")
        Store.load()
        assertNotNull(Store.loadErrorFile)
        assertTrue(Store.loadErrorFile!!.startsWith("parity.unreadable."))
        Store.clearLoadError()
        assertNull(Store.loadErrorFile)
    }

    @Test
    fun testReceiptsDecoupledFromJson() {
        val dataUrl = "data:image/jpeg;base64,/9j/4AAQSkZJRg=="
        val tx = Transaction(
            id = "tx-rec", amount = 25.0, originalCurrency = Currency.USD,
            exchangeRate = 40.0, normalizedAmountUSD = 25.0, type = TxType.EXPENSE,
            category = "food", accountId = usdAcc.id, date = "2026-11-18T10:00:00",
            extra = org.json.JSONObject().put("receipt", dataUrl)
        )
        Store.saveTx(tx)
        val stored = Store.data.transactions.first { it.id == "tx-rec" }
        assertNotNull(stored.receiptFile)
        assertFalse(stored.extra.has("receipt"))
        assertTrue(ReceiptStore.file(stored.receiptFile)!!.exists())
        val jsonOnDisk = File(tempDir, "parity.json").readText()
        assertFalse(jsonOnDisk.contains(dataUrl))
        assertTrue(jsonOnDisk.contains(stored.receiptFile!!))
    }

    @Test
    fun testFlushPending_persistsLatestCommitSynchronously() {
        // con la escritura asíncrona real, flushPending deja el último cambio en disco al volver el hilo que llama
        Store.syncWrites = false
        try {
            Store.saveAccount(Account(id = "acc-flush", name = "Flush", currency = Currency.USD, balance = 5.0))
            Store.flushPending()
            assertTrue(File(tempDir, "parity.json").readText().contains("acc-flush"))
            Store.flushPending() // sin pendientes: no hace nada ni falla
        } finally {
            Store.syncWrites = true
        }
    }

    @Test
    fun testConcurrentSaveTx_isThreadSafe() {
        val pool = Executors.newFixedThreadPool(8)
        val count = 100
        repeat(count) { i ->
            pool.submit {
                Store.saveTx(
                    Transaction(
                        id = "tx-c-$i", amount = 1.0, originalCurrency = Currency.USD,
                        exchangeRate = 40.0, normalizedAmountUSD = 1.0, type = TxType.EXPENSE,
                        category = "food", accountId = usdAcc.id, date = "2026-11-18T10:00:00"
                    )
                )
            }
        }
        pool.shutdown()
        assertTrue(pool.awaitTermination(15, TimeUnit.SECONDS))
        assertEquals(count, Store.data.transactions.size)
        assertEquals(1000.0 - count, Store.data.account(usdAcc.id)!!.balance, 1e-9)
    }
}
