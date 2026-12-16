package com.metalsyntax.paritykt.sync

import android.content.Context
import com.metalsyntax.paritykt.ui.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Sincronización automática con Google Drive (modo Dev, como el auto-sync de la web):
 * - al abrir la app: baja, mezcla y sube (completa);
 * - 30 s después del último cambio (agregar / editar / borrar): solo sube el respaldo del día;
 * - al salir de la app con un cambio pendiente: lo sube enseguida.
 * Se activa sola después de la primera sincronización manual con el botón (que es la que concede el permiso).
 * Sin conexión o sin permiso no muestra nada: lo intenta en el siguiente evento.
 */
object AutoDrive {
    const val DEBOUNCE_MS = 30_000L
    private val lock = Mutex()
    private var pending: Job? = null
    @Volatile private var syncing = false
    @Volatile private var needsSyncAgain = false
    @Volatile private var mergingRemote = false

    fun enabled(ctx: Context) = Prefs.dev && Sync.lastDrive(ctx) != null

    fun <T> withRemoteMerge(block: () -> T): T {
        mergingRemote = true
        return try { block() } finally { mergingRemote = false }
    }

    private fun scheduleDebounce(ctx: Context, scope: CoroutineScope) {
        val appCtx = ctx.applicationContext
        synchronized(this) {
            pending?.cancel()
            pending = scope.launch {
                delay(DEBOUNCE_MS)
                synchronized(this@AutoDrive) { pending = null }
                run(appCtx, scope, pull = false)
            }
        }
    }

    private fun run(ctx: Context, scope: CoroutineScope, pull: Boolean) {
        val appCtx = ctx.applicationContext
        if (!enabled(appCtx) || !online(appCtx)) return // sin red: la app sigue 100 % local y lo intenta en el siguiente evento
        Sync.silentToken(appCtx) { token ->
            token ?: return@silentToken
            scope.launch(Dispatchers.IO) {
                lock.withLock {
                    syncing = true
                    try {
                        runCatching { Sync.driveSync(appCtx, token, pull) }
                    } finally {
                        syncing = false
                    }
                }
                if (needsSyncAgain) {
                    needsSyncAgain = false
                    scheduleDebounce(appCtx, scope)
                }
            }
        }
    }

    fun onOpen(ctx: Context, scope: CoroutineScope) = run(ctx, scope, pull = true)

    /** Llamar en cada cambio de datos; los cambios que trae la propia mezcla no reprograman. */
    fun onChange(ctx: Context, scope: CoroutineScope) {
        if (mergingRemote || !enabled(ctx)) return
        if (syncing) {
            needsSyncAgain = true
            return
        }
        scheduleDebounce(ctx, scope)
    }

    fun onBackground(ctx: Context, scope: CoroutineScope) {
        val hadPending = synchronized(this) {
            val active = pending?.isActive == true
            if (active) {
                pending?.cancel()
                pending = null
            }
            active
        }
        if (hadPending || (needsSyncAgain && !syncing)) {
            needsSyncAgain = false
            run(ctx, scope, pull = false)
        }
    }
}
