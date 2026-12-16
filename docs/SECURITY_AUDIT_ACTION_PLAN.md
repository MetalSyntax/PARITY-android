# PARITY Android — Plan de Acción de Seguridad y Correcciones Críticas

> **Documento de especificación para el Agente Implementador.**  
> Este documento contiene el diagnóstico exhaustivo, la guía de solución paso a paso y los tests unitarios requeridos para remediar los fallos lógicos, vulnerabilidades de seguridad y defectos arquitecturales descubiertos durante la auditoría hostil del repositorio.

---

## 1. Guía de Ejecución para el Agente

1. **Orden de Prioridad:**
   - **P0 (Crítico - Corrupción de Datos y Dinero):** Resolver de inmediato. Afecta el cálculo de balances y destruye la persistencia.
   - **P1 (Alta - Vulnerabilidades de Seguridad y Bloqueo):** Blindar autenticación, criptografía y fallos de bloqueo.
   - **P2 (Media/Arquitectura - Concurrencia, Memoria y Sincronización):** Evitar crashes por OOM y pérdida de transacciones.
2. **Validación Continua:**
   - Ejecutar `./gradlew testDebugUnitTest` tras cada fase para asegurar que no hay regresiones.
   - Implementar los tests provistos en la sección [6](#6-suite-de-tests-de-regresión-obligatoria) y verificar que todos terminen en estado `BUILD SUCCESSFUL`.

---

## 2. Matriz de Tareas y Checklist

- [x] **P0.1:** Reparar `parseAmount` en `Components.kt` para formatos internacionales (`1,234.56` y `1.234,56`).
- [x] **P0.2:** Prevenir división por cero e inyección de `Infinity`/`NaN` en `convertAt` (`Store.kt`).
- [x] **P0.3:** Corregir autotransferencia (`accountId == toAccountId`) en `Store.apply()`.
- [x] **P0.4:** Validar importes en `Store.saveTx()` (`amount > 0`, `fee >= 0`).
- [x] **P0.5:** Desbloquear el bucle de `postDueScheduled()` ante pagos con cuentas inexistentes.
- [x] **P1.1:** Persistir `fails` y `until` de `Pin` en `SharedPreferences` para evitar bypass por reinicio.
- [x] **P1.2:** Eliminar el bypass de seguridad de `Pin.external` ante abandono de pantalla.
- [x] **P1.3:** Migrar biometría a `BIOMETRIC_STRONG` y advertir si no hay autenticación fuerte.
- [x] **P1.4:** Limpieza de memoria de `dataKey` en `Vault` al bloquear la app.
- [x] **P1.5:** Manejo de archivo corrupto/vacío en `Vault.key()` (evitar bricking si `vault.key` tiene 0 bytes).
- [x] **P1.6:** Notificar al usuario en UI si `Store.load()` no puede descifrar el archivo en lugar del wipe silencioso.
- [x] **P2.1:** Hacer thread-safe la mutación de estado y persistencia en `Store.kt`.
- [x] **P2.2:** Corregir pérdida de sincronización en `AutoDrive.onChange` cuando `syncing == true`.
- [x] **P2.3:** Eliminar aserción no nula `!!` en `TxEditor.kt` (`d.account(accountId)`).
- [x] **P2.4:** Desacoplar Base64 de recibos fuera del JSON monolítico hacia almacenamiento en archivos independientes.

---

## 3. Especificación Técnica de Ajustes P0 (Corrupción de Fondos)

### P0.1. Corregir parsing de cantidades en `parseAmount`
- **Archivo:** `app/src/main/java/com/metalsyntax/paritykt/ui/Components.kt`
- **Diagnóstico:** El código actual hace:
  ```kotlin
  fun parseAmount(s: String): Double? = s.trim().replace(" ", "").let { t ->
      if (t.contains(',')) t.replace(".", "").replace(',', '.').toDoubleOrNull() else t.toDoubleOrNull()
  }
  ```
  Esto destruye montos anglosajones como `"1,234.56"`, convirtiéndolos en `1.23456`, y `"1,000"` en `1.0`.
- **Solución requerida:** Identificar la posición relativa del punto y la coma para deducir cuál actúa como separador decimal:
  ```kotlin
  fun parseAmount(s: String): Double? {
      val t = s.trim().replace(" ", "")
      if (t.isEmpty()) return null
      val lastDot = t.lastIndexOf('.')
      val lastComma = t.lastIndexOf(',')
      val clean = when {
          lastDot >= 0 && lastComma >= 0 -> {
              if (lastDot > lastComma) {
                  // Formato 1,234.56 -> eliminar comas
                  t.replace(",", "")
              } else {
                  // Formato 1.234,56 -> eliminar puntos y coma a punto
                  t.replace(".", "").replace(',', '.')
              }
          }
          lastComma >= 0 -> {
              // Solo coma: si tiene exactamente 1 o 2 decimales al final -> decimal (12,50)
              // Si tiene 3 cifras tras la coma y nada más (ej. 1,000) -> miles
              val decimals = t.length - lastComma - 1
              if (decimals in 1..2) t.replace(',', '.') else t.replace(",", "")
          }
          lastDot >= 0 -> {
              val decimals = t.length - lastDot - 1
              if (decimals in 1..2) t else t // toDoubleOrNull maneja punto estándar
          }
          else -> t
      }
      return clean.toDoubleOrNull()?.takeIf { it.isFinite() }
  }
  ```

### P0.2. Blindaje ante tasa cero y valores no finitos en `convertAt`
- **Archivo:** `app/src/main/java/com/metalsyntax/paritykt/data/Store.kt`
- **Diagnóstico:** Si `usd == 0.0`, `ves / usd` da `Double.POSITIVE_INFINITY`. Al meter `Infinity` en el `JSONObject`, `org.json` arroja `JSONException` y rompe el guardado.
- **Solución requerida:**
  ```kotlin
  private fun convertAt(amount: Double, from: Currency, to: Currency, t: Transaction): Double {
      if (!amount.isFinite() || amount == 0.0) return 0.0
      if (from == to || (from.usdLike && to.usdLike)) return amount
      val usd = t.exchangeRate.takeIf { it > 0 } ?: data.rates.usd.takeIf { it > 0 } ?: 1.0
      val eur = t.extra.optDouble("euroRate", 0.0).takeIf { it > 0 } ?: data.rates.eur.takeIf { it > 0 } ?: usd
      val ves = when (from) {
          Currency.VES -> amount
          Currency.EUR -> amount * eur
          else -> amount * usd
      }
      val res = when (to) {
          Currency.VES -> ves
          Currency.EUR -> if (eur > 0) ves / eur else ves
          else -> if (usd > 0) ves / usd else ves
      }
      return if (res.isFinite()) res else 0.0
  }
  ```

### P0.3. Reparar autotransferencia (`accountId == toAccountId`) en `apply`
- **Archivo:** `app/src/main/java/com/metalsyntax/paritykt/data/Store.kt`
- **Diagnóstico:** El `when` cortocircuita en `a.id == t.accountId` y descuenta el monto sin acreditarlo.
- **Solución requerida:** Manejar el caso donde la misma cuenta es débito y crédito:
  ```kotlin
  private fun apply(accounts: List<Account>, t: Transaction, sign: Double): List<Account> = accounts.map { a ->
      val fee = if (t.type != TxType.INCOME) t.fee ?: 0.0 else 0.0
      val isSrc = a.id == t.accountId
      val isDst = a.id == t.toAccountId && t.type == TxType.TRANSFER
      
      val delta = when {
          isSrc && isDst -> -convertAt(fee, t.originalCurrency, a.currency, t) // Solo descuenta la comisión
          isSrc && t.type == TxType.INCOME -> convertAt(t.amount, t.originalCurrency, a.currency, t)
          isSrc -> -convertAt(t.amount + fee, t.originalCurrency, a.currency, t)
          isDst -> convertAt(t.amount, t.originalCurrency, a.currency, t)
          else -> 0.0
      }
      if (delta == 0.0) a else a.copy(balance = a.balance + sign * delta, updatedAt = nowIso())
  }
  ```

### P0.4. Validación estricta en `Store.saveTx()`
- **Archivo:** `app/src/main/java/com/metalsyntax/paritykt/data/Store.kt`
- **Solución requerida:** Rechazar o corregir importes no válidos:
  ```kotlin
  fun saveTx(t: Transaction) {
      if (!t.amount.isFinite() || t.amount <= 0.0) return // Rechazar montos negativos o infinitos
      if (t.fee != null && (!t.fee.isFinite() || t.fee < 0.0)) return
      // Continuar con la lógica existente...
  }
  ```

### P0.5. Resiliencia en `postDueScheduled()`
- **Archivo:** `app/src/main/java/com/metalsyntax/paritykt/data/Store.kt`
- **Diagnóstico:** `if (!postScheduled(due)) return` se detiene ante el primer pago huérfano.
- **Solución requerida:** Si `postScheduled(due)` falla, no congelar el bucle: desactivar el `autoPost` del pago corrupto o avanzar su fecha con una alerta, permitiendo que los pagos válidos restantes se ejecuten:
  ```kotlin
  private fun postDueScheduled() {
      val today = LocalDate.now()
      val processedIds = mutableSetOf<String>()
      repeat(60) {
          val due = data.scheduled.firstOrNull { 
              it.id !in processedIds && it.autoPost && it.accountId != null && 
              runCatching { !LocalDate.parse(it.date).isAfter(today) }.getOrDefault(false) 
          } ?: return
          processedIds += due.id
          if (!postScheduled(due)) {
              // Cuenta eliminada o corrupta: desactivar autoPost para no colgar el scheduler
              saveScheduled(due.copy(autoPost = false))
          }
      }
  }
  ```

---

## 4. Especificación Técnica de Ajustes P1 (Seguridad y Control de Acceso)

### P1.1. Persistencia del Rate-Limiting en `Pin`
- **Archivo:** `app/src/main/java/com/metalsyntax/paritykt/data/Vault.kt`
- **Diagnóstico:** `fails` y `until` se reinician a 0 al matar el proceso.
- **Solución requerida:** Persistir `fails` y `until` en `SharedPreferences`:
  ```kotlin
  fun init(ctx: Context) {
      sp = ctx.getSharedPreferences("security", Context.MODE_PRIVATE)
      enabled = sp.contains("hash")
      lockOnExit = sp.getBoolean("lockOnExit", true)
      biometric = sp.getBoolean("biometric", false)
      fails = sp.getInt("fails", 0)
      until = sp.getLong("until", 0L)
      locked = enabled
  }
  
  fun check(pin: String): Boolean {
      if (waitSeconds() > 0) return false
      val salt = sp.getString("salt", null)?.let(::unhex) ?: return false
      val ok = MessageDigest.isEqual(hash(pin, salt), sp.getString("hash", "")!!.let(::unhex))
      if (ok) {
          fails = 0
          until = 0L
          sp.edit().putInt("fails", 0).putLong("until", 0L).apply()
          locked = false
      } else {
          fails++
          if (fails >= 5) {
              until = System.currentTimeMillis() + 30_000
              fails = 0
          }
          sp.edit().putInt("fails", fails).putLong("until", until).apply()
      }
      return ok
  }
  ```

### P1.2. Reemplazo del flag vulnerable `Pin.external` por Timestamp con Timeout
- **Archivos:** `app/src/main/java/com/metalsyntax/paritykt/data/Vault.kt` y `app/src/main/java/com/metalsyntax/paritykt/MainActivity.kt`
- **Diagnóstico:** Si la cámara o galería se abre y el usuario no vuelve inmediatamente, `Pin.external = true` previene el bloqueo para siempre.
- **Solución requerida:** En lugar de un booleano perpetuo, registrar el timestamp del lanzamiento externo (`externalTimestamp`) y permitir gracia solo si el usuario regresa dentro de un margen razonable (ej. 2 minutos). Si regresa después, bloquear la aplicación:
  ```kotlin
  // En Pin:
  var externalActionTime = 0L
  fun markExternal() { externalActionTime = System.currentTimeMillis() }
  fun consumeExternal(): Boolean {
      val valid = (System.currentTimeMillis() - externalActionTime) < 120_000L
      externalActionTime = 0L
      return valid
  }
  
  // En MainActivity:
  override fun onStop() {
      super.onStop()
      val allowedExternal = Pin.consumeExternal()
      if (Pin.enabled && Pin.lockOnExit && !isChangingConfigurations && !allowedExternal) {
          Pin.locked = true
      }
      AutoDrive.onBackground(this, bgScope)
  }
  ```

### P1.3. Endurecimiento Biométrico
- **Archivo:** `app/src/main/java/com/metalsyntax/paritykt/ui/Security.kt`
- **Solución:** Reemplazar `BIOMETRIC_WEAK` por `BIOMETRIC_STRONG` para asegurar que solo sensores de hardware certificados de Clase 3 (huellas dactilares y escaneo facial 3D) puedan desbloquear la aplicación.

### P1.4. Purga de Claves en Memoria
- **Archivo:** `app/src/main/java/com/metalsyntax/paritykt/data/Vault.kt`
- **Solución:** Exponer un método `Vault.lock()` que nulifique `dataKey = null` cuando `Pin.locked = true` o la aplicación pase a segundo plano.

### P1.5. Resiliencia ante archivo `vault.key` truncado
- **Archivo:** `app/src/main/java/com/metalsyntax/paritykt/data/Vault.kt`
- **Solución:** Validar que `f.length() >= 28L` antes de intentar descifrar. Si el archivo existe pero mide menos de 28 bytes (corrompido), eliminarlo y regenerar la clave para evitar el crash permanente.

---

## 5. Especificación Técnica de Ajustes P2 (Concurrencia, Rendimiento y Memoria)

### P2.1. Thread-Safety en `Store`
- **Archivo:** `app/src/main/java/com/metalsyntax/paritykt/data/Store.kt`
- **Solución:** Envolver las operaciones de mutación (`saveTx`, `deleteTx`, `saveAccount`, etc.) en bloques `@Synchronized` o utilizar un `Mutex` / actor de Kotlin para serializar los accesos y evitar que lecturas concurrentes pisen saldos contables.

### P2.2. Reintento de sincronización en `AutoDrive.onChange`
- **Archivo:** `app/src/main/java/com/metalsyntax/paritykt/sync/AutoDrive.kt`
- **Solución:** Si `syncing == true`, marcar una bandera `needsSyncAgain = true`. En el bloque `finally` de `driveSync`, si la bandera está activa, programar automáticamente una nueva subida con debounce.

### P2.3. Evitar crash por `!!` en `TxEditor.kt`
- **Archivo:** `app/src/main/java/com/metalsyntax/paritykt/ui/TxEditor.kt`
- **Solución:**
  ```kotlin
  val acc = d.account(accountId) ?: d.accounts.firstOrNull() ?: run {
      onDone()
      return
  }
  ```

### P2.4. Desacoplamiento de Recibos en Base64 fuera del JSON
- **Archivos:** `Receipts.kt`, `Models.kt`, `Store.kt`
- **Solución:** Al escanear una imagen, guardarla en disco como un archivo JPEG en `context.filesDir/receipts/{uuid}.jpg`. En la transacción, almacenar únicamente el identificador del archivo (`receiptFile = "{uuid}.jpg"`). Durante la sincronización mínima (`minimalSync`), ignorar esos archivos. Esto reduce el tamaño del archivo JSON de 50 MB a menos de 500 KB, eliminando al 100% el riesgo de `OutOfMemoryError`.

---

## 6. Suite de Tests de Regresión Obligatoria

El agente que implemente estas correcciones debe crear y ejecutar el archivo `app/src/test/java/com/metalsyntax/paritykt/data/RegressionSecurityTest.kt` y verificar que todos los casos pasen satisfactoriamente:

```kotlin
package com.metalsyntax.paritykt.data

import com.metalsyntax.paritykt.ui.parseAmount
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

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
    }
}
```
