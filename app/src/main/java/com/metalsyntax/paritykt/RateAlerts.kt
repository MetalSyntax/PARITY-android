package com.metalsyntax.paritykt

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.*
import com.metalsyntax.paritykt.data.I18n
import com.metalsyntax.paritykt.data.Store
import com.metalsyntax.paritykt.data.t
import java.util.concurrent.TimeUnit

/**
 * Alerta de nueva tasa BCV (benchmark Arco App): cada 6 horas, con red, refresca las tasas y
 * avisa solo si la oficial cambió desde la última revisión. Se enciende en Ajustes → Tasas.
 */
object RateAlerts {
    fun enabled() = Store.ready && Store.data.profile.extra.optBoolean("rateAlerts", false)

    fun setEnabled(ctx: Context, on: Boolean) {
        val wm = WorkManager.getInstance(ctx)
        if (on) enqueue(ctx) else wm.cancelUniqueWork(WORK)
    }

    fun schedule(ctx: Context) {
        if (enabled()) enqueue(ctx)
    }

    private fun enqueue(ctx: Context) {
        val req = PeriodicWorkRequestBuilder<RateAlertWorker>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    private const val WORK = "rateAlerts"
}

class RateAlertWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        if (!Store.ready) { I18n.load(applicationContext); Store.init(applicationContext) {} }
        if (!RateAlerts.enabled()) return Result.success()
        val rates = runCatching { Store.refreshRates() }.getOrNull() ?: return Result.retry()
        refreshRatesWidget(applicationContext)
        val prefs = applicationContext.getSharedPreferences("parity_rates", Context.MODE_PRIVATE)
        val last = prefs.getFloat("lastBcv", 0f).toDouble()
        val now = rates.bcvUsd
        prefs.edit().putFloat("lastBcv", now.toFloat()).apply()
        if (now > 0 && last > 0 && kotlin.math.abs(now - last) > 0.001) notifyChanged(last, now)
        return Result.success()
    }

    private fun notifyChanged(old: Double, now: Double) {
        val ctx = applicationContext
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel("rates", t("kt_rate_alerts"), NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val pct = (now - old) / old * 100
        val b = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(ctx, "rates")
        else @Suppress("DEPRECATION") android.app.Notification.Builder(ctx)
        val fmt = java.text.NumberFormat.getNumberInstance(I18n.locale).apply { minimumFractionDigits = 2; maximumFractionDigits = 2 }
        nm.notify(200, b.setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(t("kt_rate_changed"))
            .setContentText("USD BCV: ${fmt.format(old)} → ${fmt.format(now)} Bs (${if (pct >= 0) "+" else ""}${"%.2f".format(pct)}%)")
            .setContentIntent(open).setAutoCancel(true).build())
    }
}
