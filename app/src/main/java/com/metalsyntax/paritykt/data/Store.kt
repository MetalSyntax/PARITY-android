package com.metalsyntax.paritykt.data

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.YearMonth

/** Reemplaza en su lugar (conserva el orden) o agrega al final. */
fun <T> List<T>.upsert(x: T, id: (T) -> Any): List<T> =
    if (any { id(it) == id(x) }) map { if (id(it) == id(x)) x else it } else this + x

/** Lápida de una transacción borrada: la sincronización mínima la propaga (mismo campo que la web). */
data class Tombstone(val id: String, val deletedAt: String)

/**
 * Borrado de cualquier otro elemento (lista, planificado, meta, presupuesto, billetera) para que la sincronización no lo
 * reviva. [id] es la clave del elemento (en presupuestos, categoría|mes). Va en «deletedItems» del JSON (la web lo ignora).
 */
data class Deleted(val kind: String, val id: String, val deletedAt: String)

/** Todo el estado de la app (inmutable): Compose recompone cuando [Store.data] cambia. */
data class AppData(
    val profile: UserProfile = UserProfile(),
    val accounts: List<Account> = emptyList(),
    val transactions: List<Transaction> = emptyList(),
    val scheduled: List<ScheduledPayment> = emptyList(),
    val budgets: List<Budget> = emptyList(),
    val goals: List<Goal> = emptyList(),
    val lists: List<ShoppingList> = emptyList(),
    val tombstones: List<Tombstone> = emptyList(),
    val deleted: List<Deleted> = emptyList(),
    val rates: Rates = Rates(),
) {
    fun account(id: String?) = accounts.firstOrNull { it.id == id }
    fun totalUsd() = accounts.sumOf { rates.toUsd(it.balance, it.currency) }
    fun monthTx(m: YearMonth = YearMonth.now()) = transactions.filter { it.date.startsWith(m.toString()) }
    /** Sobres del mes: los específicos de [m] más los generales que ese mes no reemplaza; sin los ocultos (limit < 0). */
    fun activeBudgets(m: YearMonth = YearMonth.now()): List<Budget> {
        val specific = budgets.filter { it.month == m.toString() }
        return (specific + budgets.filter { it.month == null && specific.none { s -> s.categoryId == it.categoryId } }).filter { it.limit >= 0 }
    }
    /** Gastado en la categoría en el mes; como la web, un gasto asignado a otro mes (budgetMonth) cuenta en ese mes. */
    fun spentUsd(categoryId: String, m: YearMonth = YearMonth.now()) = transactions.filter {
        it.type == TxType.EXPENSE && it.category == categoryId && (it.extra.optString("budgetMonth").ifBlank { it.date }).startsWith(m.toString())
    }.sumOf { it.normalizedAmountUSD }
    /** Gastado de un sobre: los personalizados de la web cuentan los gastos de su categoría padre (BudgetView.tsx). */
    fun spentUsd(b: Budget, m: YearMonth = YearMonth.now()) = spentUsd(b.parentId ?: b.categoryId, m)
}

/** Almacenamiento independiente de imágenes de recibos en `filesDir/receipts/{uuid}.jpg` para mantener `parity.json` ligero. */
object ReceiptStore {
    private var dir: File? = null

    fun init(filesDir: File) {
        dir = File(filesDir, "receipts")
    }

    fun file(name: String?): File? {
        val n = name?.trim()?.takeIf { it.isNotEmpty() && '/' !in it && '\\' !in it && it != "." && it != ".." } ?: return null
        return dir?.let { File(it, n) }
    }

    fun saveJpeg(bytes: ByteArray): String? {
        val base = dir ?: return null
        if (bytes.isEmpty()) return null
        base.mkdirs()
        val name = "${java.util.UUID.randomUUID()}.jpg"
        val target = File(base, name)
        val tmp = File(base, "$name.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
        return name
    }

    fun saveDataUrl(dataUrl: String?): String? {
        val raw = dataUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val payload = raw.substringAfter("base64,", raw)
        val bytes = runCatching { java.util.Base64.getMimeDecoder().decode(payload) }.getOrNull() ?: return null
        return saveJpeg(bytes)
    }

    fun delete(name: String?) { file(name)?.delete() }

    fun clearAll() { dir?.listFiles()?.forEach { it.delete() } }

    fun pruneOrphans(referenced: Set<String>) {
        dir?.listFiles()?.forEach { f -> if (f.isFile && f.name !in referenced) f.delete() }
    }
}

/**
 * Datos en filesDir/parity.json (escritura atómica: tmp + rename). Las operaciones actualizan los saldos como la web:
 * gasto resta, ingreso suma, transferencia mueve de una cuenta a otra (+ comisión). Editar = revertir y volver a aplicar.
 */
object Store {
    var data by mutableStateOf(AppData())
        private set
    var loadErrorFile by mutableStateOf<String?>(null)
        private set
    private lateinit var file: File
    private var onChange: (() -> Unit)? = null
    private val stateLock = Any()
    private val writeLock = Any()

    val ready get() = ::file.isInitialized

    fun clearLoadError() { loadErrorFile = null }

    fun init(ctx: Context, changed: () -> Unit) {
        file = File(ctx.filesDir, "parity.json")
        ReceiptStore.init(ctx.filesDir)
        Vault.init(ctx.filesDir)
        onChange = changed
        load()
    }

    /** Lee parity.json (cifrado o en claro). Un archivo ilegible se aparta, nunca se sobrescribe. */
    internal fun load() {
        val migrated = synchronized(stateLock) {
            loadErrorFile = null
            val bytes = runCatching { file.readBytes() }.getOrNull()
            val read = bytes?.let { b -> runCatching { decode(JSONObject(String(Vault.open(b)))) } }
            val loaded = read?.getOrNull() ?: AppData()
            // nunca pisar un archivo que no se pudo leer: se aparta intacto para recuperarlo y se notifica en UI
            if (read?.isFailure == true) {
                val backupName = "parity.unreadable.${System.currentTimeMillis()}.json"
                file.renameTo(File(file.parentFile, backupName))
                loadErrorFile = backupName
            }
            var receiptsMigrated = false
            val cleanedTx = loaded.transactions.map { t ->
                val ext = extractReceipt(t)
                if (ext !== t) receiptsMigrated = true
                ext
            }
            data = if (receiptsMigrated) loaded.copy(transactions = cleanedTx) else loaded
            ReceiptStore.pruneOrphans(data.transactions.mapNotNull { it.receiptFile }.toSet())
            if (receiptsMigrated || (bytes != null && Vault.enabled && !Vault.sealed(bytes) && data != AppData())) {
                commit(data) // migrar archivo en claro o recibos base64 heredados
            }
            postDueScheduledLocked()
            receiptsMigrated
        }
        if (migrated) onChange?.invoke()
    }

    /** Para pruebas: archivo en [dir], sin Context. */
    internal fun initForTest(dir: File) {
        synchronized(stateLock) {
            file = File(dir, "parity.json")
            ReceiptStore.init(dir)
            onChange = null
            loadErrorFile = null
            data = AppData()
            syncWrites = true
            Vault.enabled = false
        }
    }

    /** Un solo hilo de escritura: el estado cambia al instante y el archivo se escribe en orden, fuera del hilo principal. */
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var pendingWrite: AppData? = null
    internal var syncWrites = false // pruebas

    private val ioLock = Any()

    /** Escribe el estado pendiente más reciente (serializado con el hilo escritor: nunca pisa un guardado más nuevo). */
    private fun drainPending() {
        synchronized(ioLock) {
            val latest = synchronized(writeLock) {
                val v = pendingWrite
                pendingWrite = null // ráfagas de cambios: se escribe solo el último estado
                v
            } ?: return
            val tmp = File(file.path + ".tmp")
            tmp.writeBytes(Vault.seal(encode(latest).toString().toByteArray()))
            tmp.renameTo(file)
        }
    }

    private fun commit(d: AppData) {
        data = d
        synchronized(writeLock) { pendingWrite = d }
        if (syncWrites) drainPending() else writer.execute { drainPending() }
        onChange?.invoke()
    }

    /**
     * Vacía la cola de escritura AHORA, en el hilo que llama. Al salir la app (pausa/stop, antes del bloqueo
     * automático) garantiza que el último cambio quede en disco aunque el sistema mate el proceso en segundo
     * plano segundos después. Sin pendientes no hace nada.
     */
    fun flushPending() {
        if (syncWrites || !ready) return
        runCatching { drainPending() }
    }

    private fun extractReceipt(t: Transaction): Transaction {
        if (t.receiptFile != null || !t.extra.has("receipt")) return t
        val raw = t.extra.optString("receipt")
        if (raw.isBlank()) return t
        val saved = ReceiptStore.saveDataUrl(raw) ?: return t
        val nextExtra = JSONObject(t.extra.toString()).apply { remove("receipt") }
        return t.copy(receiptFile = saved, extra = nextExtra)
    }

    // ------------------------------------------------------------------------------------------ cuentas

    fun saveAccount(a: Account) = synchronized(stateLock) {
        commit(data.copy(accounts = data.accounts.upsert(a.copy(updatedAt = nowIso())) { it.id }))
    }
    /** Nuevo orden de las billeteras (arrastrar en Billetera). */
    fun reorderAccounts(order: List<Account>) = synchronized(stateLock) {
        commit(data.copy(accounts = order))
    }

    /** No se borra una cuenta con movimientos (quedarían huérfanos). */
    fun deleteAccount(id: String): Boolean = synchronized(stateLock) {
        if (data.transactions.any { it.accountId == id || it.toAccountId == id }) return@synchronized false
        commit(data.copy(accounts = data.accounts.filter { it.id != id }, deleted = gone("account", id)))
        true
    }

    // ------------------------------------------------------------------------------------------ transacciones

    fun usd(amount: Double, c: Currency) = data.rates.toUsd(amount, c)

    /** Nueva o editada (mismo id). La moneda es la de la cuenta de origen. */
    fun saveTx(t: Transaction) {
        if (!t.amount.isFinite() || t.amount <= 0.0) return
        if (t.fee != null && (!t.fee.isFinite() || t.fee < 0.0)) return
        synchronized(stateLock) {
            saveTxLocked(t)
        }
    }

    private fun saveTxLocked(t: Transaction) {
        val clean = extractReceipt(t)
        val old = data.transactions.firstOrNull { it.id == clean.id }
        var accounts = data.accounts
        if (old != null) accounts = apply(accounts, old, -1.0)
        // tasas del momento guardadas en la transacción (exchangeRate y euroRate de la web); al editar se conservan las originales
        val rate = old?.exchangeRate?.takeIf { it.isFinite() && it > 0 } ?: data.rates.snapshot().takeIf { it.isFinite() } ?: 0.0
        val eur = old?.extra?.optDouble("euroRate", 0.0)?.takeIf { it.isFinite() && it > 0 } ?: data.rates.eur.takeIf { it.isFinite() } ?: 0.0
        val nextExtra = JSONObject(clean.extra.toString()).put("euroRate", eur).apply {
            if (clean.receiptFile != null) remove("receipt")
        }
        val fixed = clean.copy(
            updatedAt = nowIso(),
            normalizedAmountUSD = usd(clean.amount, clean.originalCurrency),
            exchangeRate = rate,
            extra = nextExtra,
        )
        accounts = apply(accounts, fixed, 1.0)
        commit(data.copy(accounts = accounts, transactions = data.transactions.upsert(fixed) { it.id }))
    }

    fun deleteTx(id: String) = synchronized(stateLock) {
        val t = data.transactions.firstOrNull { it.id == id } ?: return@synchronized
        commit(data.copy(accounts = apply(data.accounts, t, -1.0), transactions = data.transactions.filter { it.id != id },
            tombstones = (data.tombstones + Tombstone(id, nowIso())).takeLast(2000)))
    }

    /**
     * Efecto de una transacción en los saldos (applyTransactionDelta de la web): la de origen descuenta el monto + la comisión
     * (gasto y transferencia), convertido de la moneda de la transacción a la de la cuenta con la tasa guardada en la
     * transacción; la de destino de una transferencia recibe el monto convertido.
     */
    private fun apply(accounts: List<Account>, t: Transaction, sign: Double): List<Account> = accounts.map { a ->
        val fee = if (t.type != TxType.INCOME) t.fee ?: 0.0 else 0.0
        val isSrc = a.id == t.accountId
        val isDst = a.id == t.toAccountId && t.type == TxType.TRANSFER
        val delta = when {
            isSrc && isDst -> -convertAt(fee, t.originalCurrency, a.currency, t)
            isSrc && t.type == TxType.INCOME -> convertAt(t.amount, t.originalCurrency, a.currency, t)
            isSrc -> -convertAt(t.amount + fee, t.originalCurrency, a.currency, t)
            isDst -> convertAt(t.amount, t.originalCurrency, a.currency, t)
            else -> 0.0
        }
        if (delta == 0.0) a else a.copy(balance = a.balance + sign * delta, updatedAt = nowIso())
    }

    /** Conversión con las tasas de la transacción (exchangeRate = Bs por $, euroRate = Bs por €), para que editar o borrar revierta exacto. */
    private fun convertAt(amount: Double, from: Currency, to: Currency, t: Transaction): Double {
        if (!amount.isFinite() || amount == 0.0) return 0.0
        if (from == to || (from.usdLike && to.usdLike)) return amount
        val usd = t.exchangeRate.takeIf { it.isFinite() && it > 0 } ?: data.rates.usd.takeIf { it.isFinite() && it > 0 } ?: 1.0
        val eur = t.extra.optDouble("euroRate", 0.0).takeIf { it.isFinite() && it > 0 } ?: data.rates.eur.takeIf { it.isFinite() && it > 0 } ?: usd
        val ves = when (from) { Currency.VES -> amount; Currency.EUR -> amount * eur; else -> amount * usd }
        val res = when (to) {
            Currency.VES -> ves
            Currency.EUR -> if (eur > 0) ves / eur else ves
            else -> if (usd > 0) ves / usd else ves
        }
        return if (res.isFinite()) res else 0.0
    }


    // ------------------------------------------------------------------------------------------ planificado

    fun saveScheduled(s: ScheduledPayment) = synchronized(stateLock) {
        saveScheduledLocked(s)
    }

    private fun saveScheduledLocked(s: ScheduledPayment) =
        commit(data.copy(scheduled = data.scheduled.upsert(s.copy(updatedAt = nowIso())) { it.id }))

    fun deleteScheduled(id: String) = synchronized(stateLock) {
        deleteScheduledLocked(id)
    }

    private fun deleteScheduledLocked(id: String) =
        commit(data.copy(scheduled = data.scheduled.filter { it.id != id }, deleted = gone("scheduled", id)))

    /** Registra el pago como transacción y avanza a la próxima fecha (los de una vez se eliminan). */
    fun postScheduled(s: ScheduledPayment, accountId: String? = s.accountId): Boolean = synchronized(stateLock) {
        postScheduledLocked(s, accountId)
    }

    private fun postScheduledLocked(s: ScheduledPayment, accountId: String? = s.accountId): Boolean {
        if (!s.amount.isFinite() || s.amount <= 0.0) return false
        val acc = data.account(accountId) ?: return false
        saveTxLocked(Transaction(amount = s.amount, originalCurrency = s.currency, exchangeRate = 0.0, normalizedAmountUSD = 0.0,
            type = s.type, category = s.category, accountId = acc.id, note = s.name, date = LocalDate.parse(s.date).atStartOfDay().toString(), scheduledId = s.id))
        if (s.frequency == Frequency.ONCE) deleteScheduledLocked(s.id) else saveScheduledLocked(s.copy(date = next(LocalDate.parse(s.date), s.frequency).toString()))
        return true
    }

    fun next(d: LocalDate, f: Frequency): LocalDate = when (f) {
        Frequency.WEEKLY -> d.plusWeeks(1)
        Frequency.BIWEEKLY -> d.plusWeeks(2)
        Frequency.YEARLY -> d.plusYears(1)
        else -> d.plusMonths(1)
    }

    /** Al abrir: los automáticos vencidos se registran solos (hasta ponerse al día). */
    private fun postDueScheduledLocked() {
        val today = LocalDate.now()
        val failedIds = mutableSetOf<String>()
        repeat(60) { // tope de seguridad
            val due = data.scheduled.firstOrNull {
                it.id !in failedIds && it.autoPost && it.accountId != null &&
                    runCatching { !LocalDate.parse(it.date).isAfter(today) }.getOrDefault(false)
            } ?: return
            if (!postScheduledLocked(due)) {
                failedIds += due.id
                saveScheduledLocked(due.copy(autoPost = false))
            }
        }
    }

    // ------------------------------------------------------------------------------------------ presupuesto y metas

    /** Un presupuesto es único por categoría + mes (month = null: general, vale para todos los meses), como la web. */
    fun saveBudget(b: Budget) = synchronized(stateLock) {
        commit(data.copy(budgets = data.budgets.upsert(b.copy(updatedAt = nowIso())) { it.key }))
    }
    fun deleteBudget(b: Budget) = synchronized(stateLock) {
        commit(data.copy(budgets = data.budgets.filter { it.key != b.key }, deleted = gone("budget", b.key)))
    }

    /**
     * Quitar un sobre del mes [m] (BudgetView.tsx): el específico del mes se borra; uno general se oculta en ese mes
     * con limit = -1, sin tocar los demás meses.
     */
    fun removeBudget(b: Budget, m: YearMonth) = synchronized(stateLock) {
        if (b.month == m.toString()) commit(data.copy(budgets = data.budgets.filter { it.key != b.key }, deleted = gone("budget", b.key)))
        else commit(data.copy(budgets = data.budgets.upsert(Budget(b.categoryId, -1.0, m.toString()).copy(updatedAt = nowIso())) { it.key }))
    }

    /** Copia los sobres del mes anterior al mes [m]. */
    fun copyBudgets(from: YearMonth, m: YearMonth) = synchronized(stateLock) {
        commit(data.copy(budgets = data.activeBudgets(from)
            .map { it.copy(month = m.toString(), updatedAt = nowIso()) }.fold(data.budgets) { acc, b -> acc.upsert(b) { it.key } }))
    }
    /** Se llama cuando una meta pasa a lograda (Modern celebra). */
    var onGoalReached: ((Goal) -> Unit)? = null

    fun saveGoal(g: Goal) {
        val reached = synchronized(stateLock) {
            val was = data.goals.firstOrNull { it.id == g.id }?.completed == true
            val ng = g.copy(updatedAt = nowIso(), completed = g.savedAmount >= g.targetAmount)
            commit(data.copy(goals = data.goals.upsert(ng) { it.id }))
            if (!was && ng.completed) ng else null
        }
        reached?.let { onGoalReached?.invoke(it) }
    }

    /** Aporta [amount] (en la moneda de [accountId]) a la meta [goalId], descuenta la billetera y deja traza en movimientos y en la meta. */
    fun contributeToGoal(goalId: String, accountId: String, amount: Double, note: String = ""): Boolean {
        if (!amount.isFinite() || amount <= 0.0) return false
        val reached = synchronized(stateLock) {
            val goal = data.goals.firstOrNull { it.id == goalId } ?: return false
            val account = data.accounts.firstOrNull { it.id == accountId } ?: return false
            val rate = data.rates.snapshot().takeIf { it.isFinite() } ?: 0.0
            val eur = data.rates.eur.takeIf { it.isFinite() } ?: 0.0
            val normUsd = usd(amount, account.currency)
            val date = nowIso()
            val tx = Transaction(
                amount = amount,
                originalCurrency = account.currency,
                exchangeRate = rate,
                normalizedAmountUSD = normUsd,
                type = TxType.EXPENSE,
                category = "savings",
                accountId = account.id,
                note = note.trim().ifEmpty { t("kt_goal_contrib_note", goal.name) },
                date = date,
                extra = JSONObject().put("goalId", goal.id),
            )
            saveTxLocked(tx)
            val contrib = GoalContribution(
                accountId = account.id,
                amount = amount,
                originalCurrency = account.currency,
                exchangeRate = rate,
                euroRate = eur.takeIf { it > 0 },
                normalizedAmountUSD = normUsd,
                date = date,
                transactionId = tx.id,
                note = note.trim().takeIf { it.isNotEmpty() },
            )
            val newSaved = goal.savedAmount + normUsd
            val was = goal.completed
            val ng = goal.copy(
                savedAmount = newSaved,
                completed = newSaved >= goal.targetAmount,
                contributions = goal.contributions + contrib,
                updatedAt = date,
            )
            commit(data.copy(goals = data.goals.upsert(ng) { it.id }))
            if (!was && ng.completed) ng else null
        }
        reached?.let { onGoalReached?.invoke(it) }
        return true
    }

    /** Devuelve un aporte específico de [goalId] hacia [toAccountId] (por defecto la cuenta de origen), registrando el ingreso y conservando la traza. */
    fun returnGoalContribution(goalId: String, contributionId: String, toAccountId: String? = null): Boolean {
        synchronized(stateLock) {
            val goal = data.goals.firstOrNull { it.id == goalId } ?: return false
            val contrib = goal.contributions.firstOrNull { it.id == contributionId } ?: return false
            val targetAcc = (toAccountId?.let { id -> data.accounts.firstOrNull { it.id == id } })
                ?: data.accounts.firstOrNull { it.id == contrib.accountId }
                ?: data.accounts.firstOrNull()
                ?: return false
            val rate = data.rates.snapshot().takeIf { it.isFinite() } ?: 0.0
            val eur = data.rates.eur.takeIf { it.isFinite() } ?: 0.0
            val syntheticTx = Transaction(
                amount = contrib.amount,
                originalCurrency = contrib.originalCurrency,
                exchangeRate = contrib.exchangeRate.takeIf { it > 0 } ?: rate,
                normalizedAmountUSD = contrib.normalizedAmountUSD,
                type = TxType.INCOME,
                category = "savings",
                accountId = targetAcc.id,
                date = nowIso(),
                extra = JSONObject().apply { (contrib.euroRate ?: eur.takeIf { it > 0 })?.let { put("euroRate", it) } },
            )
            val returnAmount = convertAt(contrib.amount, contrib.originalCurrency, targetAcc.currency, syntheticTx)
            if (!returnAmount.isFinite() || returnAmount <= 0.0) return false
            val date = nowIso()
            val tx = Transaction(
                amount = returnAmount,
                originalCurrency = targetAcc.currency,
                exchangeRate = rate,
                normalizedAmountUSD = contrib.normalizedAmountUSD,
                type = TxType.INCOME,
                category = "savings",
                accountId = targetAcc.id,
                note = t("kt_goal_return_note", goal.name),
                date = date,
                extra = JSONObject().put("goalId", goal.id).put("returnOfContributionId", contrib.id).put("fromAccountId", contrib.accountId),
            )
            saveTxLocked(tx)
            val ret = GoalReturn(
                contributionId = contrib.id,
                fromAccountId = contrib.accountId,
                toAccountId = targetAcc.id,
                amount = returnAmount,
                originalCurrency = targetAcc.currency,
                exchangeRate = rate,
                euroRate = eur.takeIf { it > 0 },
                normalizedAmountUSD = contrib.normalizedAmountUSD,
                date = date,
                transactionId = tx.id,
            )
            val newSaved = (goal.savedAmount - contrib.normalizedAmountUSD).coerceAtLeast(0.0)
            val ng = goal.copy(
                savedAmount = newSaved,
                completed = newSaved >= goal.targetAmount,
                contributions = goal.contributions.filter { it.id != contrib.id },
                returns = goal.returns + ret,
                updatedAt = date,
            )
            commit(data.copy(goals = data.goals.upsert(ng) { it.id }))
            return true
        }
    }

    /** Retira un monto libre [amount] (en la moneda de [toAccountId]) desde [goalId] hacia [toAccountId], dejando traza de ingreso y retorno. */
    fun withdrawFromGoal(goalId: String, toAccountId: String, amount: Double, note: String = ""): Boolean {
        if (!amount.isFinite() || amount <= 0.0) return false
        synchronized(stateLock) {
            val goal = data.goals.firstOrNull { it.id == goalId } ?: return false
            if (goal.savedAmount <= 0.0) return false
            val targetAcc = data.accounts.firstOrNull { it.id == toAccountId } ?: return false
            val rate = data.rates.snapshot().takeIf { it.isFinite() } ?: 0.0
            val eur = data.rates.eur.takeIf { it.isFinite() } ?: 0.0
            val normUsd = usd(amount, targetAcc.currency)
            if (!normUsd.isFinite() || normUsd <= 0.0) return false
            val date = nowIso()
            val tx = Transaction(
                amount = amount,
                originalCurrency = targetAcc.currency,
                exchangeRate = rate,
                normalizedAmountUSD = normUsd,
                type = TxType.INCOME,
                category = "savings",
                accountId = targetAcc.id,
                note = note.trim().ifEmpty { t("kt_goal_return_note", goal.name) },
                date = date,
                extra = JSONObject().put("goalId", goal.id),
            )
            saveTxLocked(tx)
            val ret = GoalReturn(
                contributionId = null,
                fromAccountId = null,
                toAccountId = targetAcc.id,
                amount = amount,
                originalCurrency = targetAcc.currency,
                exchangeRate = rate,
                euroRate = eur.takeIf { it > 0 },
                normalizedAmountUSD = normUsd,
                date = date,
                transactionId = tx.id,
                note = note.trim().takeIf { it.isNotEmpty() },
            )
            val newSaved = (goal.savedAmount - normUsd).coerceAtLeast(0.0)
            val ng = goal.copy(
                savedAmount = newSaved,
                completed = newSaved >= goal.targetAmount,
                returns = goal.returns + ret,
                updatedAt = date,
            )
            commit(data.copy(goals = data.goals.upsert(ng) { it.id }))
            return true
        }
    }

    /** Deshacer un borrado: vuelve a aplicar la transacción y quita su lápida (para que la sincronización no la borre de nuevo). */
    fun restoreTx(t: Transaction) {
        if (!t.amount.isFinite() || t.amount <= 0.0) return
        if (t.fee != null && (!t.fee.isFinite() || t.fee < 0.0)) return
        synchronized(stateLock) {
            commit(data.copy(tombstones = data.tombstones.filter { it.id != t.id }))
            saveTxLocked(t)
        }
    }
    fun deleteGoal(id: String) = synchronized(stateLock) {
        commit(data.copy(goals = data.goals.filter { it.id != id }, deleted = gone("goal", id)))
    }

    // ------------------------------------------------------------------------------------------ compras

    fun saveList(l: ShoppingList) = synchronized(stateLock) {
        commit(data.copy(lists = data.lists.upsert(l.copy(updatedAt = nowIso())) { it.id }))
    }
    fun deleteList(id: String) = synchronized(stateLock) {
        commit(data.copy(lists = data.lists.filter { it.id != id }, deleted = gone("list", id)))
    }

    private fun gone(kind: String, id: String) = (data.deleted.filter { !(it.kind == kind && it.id == id) } + Deleted(kind, id, nowIso())).takeLast(2000)

    // ------------------------------------------------------------------------------------------ perfil y tasas

    fun saveProfile(p: UserProfile) = synchronized(stateLock) {
        commit(data.copy(profile = p.copy(updatedAt = nowIso())))
    }
    fun setRates(r: Rates) = synchronized(stateLock) {
        commit(data.copy(rates = r))
    }

    /**
     * Tasas de ve.dolarapi.com (la fuente de la web): oficial BCV y paralela (modo Dev), dólar y euro.
     * La tasa en uso ([Rates.usd]/[Rates.eur]) es la oficial, o la paralela si el usuario la eligió. La manual no se pisa.
     * Bloqueante: llamar fuera del hilo principal.
     */
    fun refreshRates(): Rates {
        fun get(url: String): Map<String, Double> {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            val a = JSONArray(c.inputStream.bufferedReader().use { it.readText() })
            return (0 until a.length()).map { a.getJSONObject(it) }.associate { it.optString("fuente") to it.optDouble("promedio", 0.0) }
        }
        // Binance P2P real (USDT/VES, anuncios de venta): mediana de los primeros precios; sin red queda la paralela
        fun binanceP2p(): Double = runCatching {
            val c = URL("https://p2p.binance.com/bapi/c2c/v2/friendly/c2c/adv/search").openConnection() as HttpURLConnection
            c.requestMethod = "POST"; c.connectTimeout = 10_000; c.readTimeout = 10_000
            c.setRequestProperty("Content-Type", "application/json")
            c.doOutput = true
            c.outputStream.use { it.write("""{"asset":"USDT","fiat":"VES","tradeType":"BUY","page":1,"rows":10,"payTypes":[],"publisherType":null}""".toByteArray()) }
            val root = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            val arr = root.optJSONArray("data") ?: return@runCatching 0.0
            val prices = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optJSONObject("adv")?.optString("price")?.toDoubleOrNull() }
                .filter { it > 0 }.sorted()
            if (prices.isEmpty()) 0.0 else if (prices.size % 2 == 1) prices[prices.size / 2]
            else (prices[prices.size / 2 - 1] + prices[prices.size / 2]) / 2
        }.getOrDefault(0.0)
        val p2p = binanceP2p()
        if (data.rates.manual) {
            // con tasa manual solo se refresca el P2P de referencia (no se pisa la tasa en uso)
            if (p2p <= 0) return data.rates
            return synchronized(stateLock) {
                val r = data.rates.copy(p2pUsd = p2p)
                commit(data.copy(rates = r)); r
            }
        }
        val usd = get("https://ve.dolarapi.com/v1/dolares")
        val eur = runCatching { get("https://ve.dolarapi.com/v1/euros") }.getOrDefault(emptyMap())
        return synchronized(stateLock) {
            if (data.rates.manual) return@synchronized data.rates
            val par = data.rates.parallel
            val r = data.rates.copy(bcvUsd = usd["oficial"] ?: 0.0, bcvEur = eur["oficial"] ?: 0.0, usdPar = usd["paralelo"] ?: 0.0,
                eurPar = eur["paralelo"] ?: 0.0, p2pUsd = if (p2p > 0) p2p else data.rates.p2pUsd, updatedAt = nowIso()).let { it.copy(usd = if (par && it.usdPar > 0) it.usdPar else it.bcvUsd,
                eur = if (par && it.eurPar > 0) it.eurPar else it.bcvEur) }
            commit(data.copy(rates = r))
            r
        }
    }

    // ------------------------------------------------------------------------------------------ respaldo

    /** Reemplaza todo (restaurar un respaldo completo). */
    fun replaceAll(d: AppData) = synchronized(stateLock) {
        val cleaned = d.copy(
            transactions = d.transactions.map(::extractReceipt),
            rates = if (d.rates.usd > 0) d.rates else data.rates,
        )
        commit(cleaned)
        ReceiptStore.pruneOrphans(cleaned.transactions.mapNotNull { it.receiptFile }.toSet())
    }

    /** Mezcla (sincronización mínima): gana el updatedAt más nuevo; las lápidas borran. */
    fun merge(incoming: AppData) = synchronized(stateLock) {
        fun <T> m(a: List<T>, b: List<T>, key: (T) -> String, ts: (T) -> String) =
            (a + b).groupBy(key).values.map { v -> v.maxBy(ts) }
        val cleanIncomingTx = incoming.transactions.map(::extractReceipt)
        val dead = (data.tombstones + incoming.tombstones).map { it.id }.toSet()
        // borrados de ambos lados (el más reciente por elemento); un elemento editado después del borrado sigue vivo
        val deleted = (data.deleted + incoming.deleted).groupBy { it.kind + "/" + it.id }.values.map { v -> v.maxBy { it.deletedAt } }
        val del = deleted.associate { (it.kind + "/" + it.id) to it.deletedAt }
        fun alive(kind: String, key: String, updatedAt: String) = del["$kind/$key"]?.let { updatedAt > it } ?: true
        commit(data.copy(
            accounts = m(data.accounts, incoming.accounts, { it.id }, { it.updatedAt }).filter { alive("account", it.id, it.updatedAt) },
            transactions = m(data.transactions, cleanIncomingTx, { it.id }, { it.updatedAt }).filter { it.id !in dead },
            scheduled = m(data.scheduled, incoming.scheduled, { it.id }, { it.updatedAt }).filter { alive("scheduled", it.id, it.updatedAt) },
            budgets = m(data.budgets, incoming.budgets, { it.key }, { it.updatedAt }).filter { alive("budget", it.key, it.updatedAt) },
            goals = m(data.goals, incoming.goals, { it.id }, { it.updatedAt }).filter { alive("goal", it.id, it.updatedAt) },
            lists = m(data.lists, incoming.lists, { it.id }, { it.updatedAt }).filter { alive("list", it.id, it.updatedAt) },
            tombstones = (data.tombstones + incoming.tombstones).distinctBy { it.id }.takeLast(2000),
            deleted = deleted.sortedBy { it.deletedAt }.takeLast(2000),
            profile = if (incoming.profile.updatedAt > data.profile.updatedAt) incoming.profile else data.profile,
        ))
    }

    fun encode(d: AppData): JSONObject = JSONObject()
        .put("version", 3).put("date", nowIso())
        .put("userProfile", Json.profile(d.profile))
        .put("accounts", JSONArray(d.accounts.map(Json::account)))
        .put("transactions", JSONArray(d.transactions.map(Json::tx)))
        .put("scheduledPayments", JSONArray(d.scheduled.map(Json::scheduled)))
        .put("budgets", JSONArray(d.budgets.map(Json::budget)))
        .put("goals", JSONArray(d.goals.map(Json::goal)))
        .put("shoppingLists", JSONArray(d.lists.map(Json::list)))
        .put("deletedTransactions", JSONArray(d.tombstones.map { JSONObject().put("id", it.id).put("deletedAt", it.deletedAt) }))
        .put("deletedItems", JSONArray(d.deleted.map { JSONObject().put("type", it.kind).put("id", it.id).put("deletedAt", it.deletedAt) }))
        .put("rates", JSONObject().put("usd", d.rates.usd).put("eur", d.rates.eur).put("updatedAt", d.rates.updatedAt ?: "").put("manual", d.rates.manual)
            .put("bcvUsd", d.rates.bcvUsd).put("bcvEur", d.rates.bcvEur).put("usdPar", d.rates.usdPar).put("eurPar", d.rates.eurPar).put("parallel", d.rates.parallel).put("p2pUsd", d.rates.p2pUsd))

    fun decode(o: JSONObject) = AppData(
        Json.profile(o.optJSONObject("userProfile")),
        Json.arr(o, "accounts", Json::account), Json.arr(o, "transactions", Json::tx), Json.arr(o, "scheduledPayments", Json::scheduled),
        Json.arr(o, "budgets", Json::budget), Json.arr(o, "goals", Json::goal),
        // respaldos viejos de la web: productos sueltos («shoppingItems») sin listas → una lista
        Json.arr(o, "shoppingLists", Json::list).ifEmpty {
            o.optJSONArray("shoppingItems")?.takeIf { it.length() > 0 }?.let { listOf(Json.list(JSONObject().put("id", "legacy-items").put("name", "Lista de compras").put("items", it))) }.orEmpty()
        },
        Json.arr(o, "deletedTransactions") { Tombstone(it.getString("id"), it.optString("deletedAt")) },
        Json.arr(o, "deletedItems") { Deleted(it.getString("type"), it.getString("id"), it.optString("deletedAt")) },
        o.optJSONObject("rates")?.let { Rates(it.optDouble("usd", 0.0), it.optDouble("eur", 0.0), it.optString("updatedAt").ifEmpty { null }, it.optBoolean("manual"),
            it.optDouble("bcvUsd", it.optDouble("usd", 0.0)), it.optDouble("bcvEur", it.optDouble("eur", 0.0)), it.optDouble("usdPar", 0.0),
            it.optDouble("eurPar", 0.0), it.optBoolean("parallel"), it.optDouble("p2pUsd", 0.0)) } ?: Rates(),
    )
}
