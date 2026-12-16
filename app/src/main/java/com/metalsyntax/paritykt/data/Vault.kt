package com.metalsyntax.paritykt.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

/**
 * Cifrado en reposo de parity.json: AES-256-GCM con una clave del Android Keystore (no se puede extraer del teléfono).
 * Formato: "PEN1" + IV(12) + texto cifrado. Los archivos sin cabecera (versiones anteriores) se leen en claro y se
 * vuelven a escribir cifrados en el siguiente guardado. Los respaldos exportados siguen en JSON plano (compatibles con la web).
 */
object Vault {
    private val MAGIC = "PEN1".toByteArray()
    private const val ALIAS = "parity_data"
    internal var enabled = true // pruebas JVM: sin Keystore
    private var dir: java.io.File? = null
    @Volatile private var dataKey: SecretKey? = null

    /** Carpeta donde vive vault.key (la clave de datos envuelta). Llamar antes de leer o escribir. */
    fun init(filesDir: java.io.File) { dir = filesDir }

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }

    /**
     * Cifrado de sobre: una clave de datos aleatoria de 256 bits, guardada en vault.key envuelta (AES-GCM) por la clave del
     * Keystore. El Keystore descifra solo 32 bytes; el archivo grande se cifra en memoria (el Keystore es lento con MB).
     */
    @Synchronized private fun key(): SecretKey {
        dataKey?.let { return it }
        val f = java.io.File(dir ?: error("Vault.init"), "vault.key")
        val raw = if (isValidKeyFile(f)) {
            val w = f.readBytes()
            if (w.size >= 28) {
                Cipher.getInstance("AES/GCM/NoPadding")
                    .apply { init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, w, 0, 12)) }
                    .doFinal(w, 12, w.size - 12)
            } else {
                f.delete()
                generateAndWriteKey(f)
            }
        } else {
            if (f.exists()) f.delete()
            generateAndWriteKey(f)
        }
        return javax.crypto.spec.SecretKeySpec(raw, "AES").also { dataKey = it }
    }

    internal fun isValidKeyFile(f: java.io.File) = f.exists() && f.length() >= 28L

    private fun generateAndWriteKey(f: java.io.File): ByteArray =
        ByteArray(32).also(SecureRandom()::nextBytes).also { k ->
            val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, keystoreKey()) }
            val tmp = java.io.File(f.path + ".tmp")
            tmp.writeBytes(c.iv + c.doFinal(k))
            tmp.renameTo(f)
        }

    /** Purga la clave en memoria al bloquear la app para no dejarla expuesta en RAM. */
    @Synchronized fun lock() {
        dataKey?.let { k -> runCatching { k.destroy() } }
        dataKey = null
    }

    internal fun isKeyLoaded() = dataKey != null

    fun sealed(bytes: ByteArray) = bytes.size >= 16 && bytes.copyOfRange(0, 4).contentEquals(MAGIC)

    fun seal(plain: ByteArray): ByteArray {
        if (!enabled) return plain
        val iv = ByteArray(12).also(SecureRandom()::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        return MAGIC + iv + c.doFinal(plain)
    }

    fun open(bytes: ByteArray): ByteArray {
        if (!sealed(bytes)) return bytes // archivo viejo, en claro
        return runCatching {
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 4, 12)) }.doFinal(bytes, 16, bytes.size - 16)
        }.getOrElse { // archivos de la primera versión cifrada: directo con la clave del Keystore
            Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, bytes, 4, 12)) }.doFinal(bytes, 16, bytes.size - 16)
        }
    }
}

/**
 * PIN de la app (Ajustes → Seguridad, como la web): se guarda solo el hash PBKDF2-SHA256 con sal aleatoria.
 * Tras 5 intentos fallidos se bloquea 30 s.
 */
object Pin {
    private lateinit var sp: android.content.SharedPreferences
    const val EXTERNAL_TIMEOUT_MS = 120_000L
    var enabled by mutableStateOf(false); private set
    var lockOnExit by mutableStateOf(true); private set
    /** Desbloquear también con huella/rostro (el PIN sigue como respaldo). */
    var biometric by mutableStateOf(false); private set
    var locked by mutableStateOf(false)
    /** La app abrió otra (cámara, galería, dictado, archivos): ventana de gracia con timeout para no bloquear indefinidamente. */
    @Volatile private var externalActionTime = 0L
    @Volatile private var externalGraceUntil = 0L
    var fails by mutableIntStateOf(0); private set
    private var until = 0L

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("security", Context.MODE_PRIVATE)
        enabled = sp.contains("hash")
        lockOnExit = sp.getBoolean("lockOnExit", true)
        biometric = sp.getBoolean("biometric", false)
        fails = sp.getInt("fails", 0)
        until = sp.getLong("until", 0L)
        locked = enabled
        if (locked) Vault.lock()
    }

    fun lock() {
        locked = true
        Vault.lock()
    }

    fun markExternal(now: Long = System.currentTimeMillis()) {
        externalActionTime = now
    }

    fun consumeExternal(now: Long = System.currentTimeMillis()): Boolean {
        val t = externalActionTime
        externalActionTime = 0L
        val valid = t > 0L && (now - t) in 0L until EXTERNAL_TIMEOUT_MS
        if (valid) externalGraceUntil = now + EXTERNAL_TIMEOUT_MS
        return valid
    }

    fun shouldLockOnResume(now: Long = System.currentTimeMillis()): Boolean {
        val g = externalGraceUntil
        externalGraceUntil = 0L
        externalActionTime = 0L
        return g > 0L && now > g
    }

    private fun hash(pin: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), salt, 120_000, 256)).encoded

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    fun set(pin: String) {
        val salt = ByteArray(16).also(SecureRandom()::nextBytes)
        fails = 0; until = 0L
        sp.edit().putString("salt", hex(salt)).putString("hash", hex(hash(pin, salt)))
            .putInt("fails", 0).putLong("until", 0L).apply()
        enabled = true; locked = false
    }

    fun clear() {
        fails = 0; until = 0L
        sp.edit().remove("salt").remove("hash").remove("biometric").remove("fails").remove("until").apply()
        enabled = false; locked = false; biometric = false
    }

    @JvmName("applyBiometric") fun setBiometric(v: Boolean) { biometric = v; sp.edit().putBoolean("biometric", v).apply() }

    /** Segundos de espera si hay bloqueo por intentos; 0 si se puede intentar. */
    fun waitSeconds() = ((until - System.currentTimeMillis()) / 1000).coerceAtLeast(0)

    fun check(pin: String): Boolean {
        if (waitSeconds() > 0) return false
        val salt = sp.getString("salt", null)?.let(::unhex) ?: return false
        val expected = sp.getString("hash", null)?.let(::unhex) ?: return false
        val ok = MessageDigest.isEqual(hash(pin, salt), expected)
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

    @JvmName("applyLockOnExit") fun setLockOnExit(v: Boolean) { lockOnExit = v; sp.edit().putBoolean("lockOnExit", v).apply() }
}
