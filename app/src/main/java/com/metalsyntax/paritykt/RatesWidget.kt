package com.metalsyntax.paritykt

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.metalsyntax.paritykt.data.I18n
import com.metalsyntax.paritykt.data.Store
import com.metalsyntax.paritykt.data.t
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.NumberFormat

/**
 * Widget de tasas en la pantalla de inicio (benchmark Arco App, Jetpack Glance):
 * USD BCV, EUR BCV, USDT P2P con su brecha, y acceso rápido a «+ Gasto».
 * Muestra las últimas tasas guardadas (sin red no se queda en blanco).
 */
class ParityRatesWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Responsive(setOf(DpSize(180.dp, 110.dp), DpSize(320.dp, 200.dp)))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        withContext(Dispatchers.IO) {
            if (!Store.ready) { I18n.load(context); Store.init(context) {} }
        }
        provideContent { RatesWidgetContent(context) }
    }
}

class RatesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = ParityRatesWidget()
}

/** Repinta todas las instancias del widget (tras refrescar tasas). Llamar en corrutina. */
suspend fun refreshRatesWidget(ctx: Context) {
    val ids = runCatching { GlanceAppWidgetManager(ctx).getGlanceIds(ParityRatesWidget::class.java) }.getOrDefault(emptyList())
    ids.forEach { ParityRatesWidget().update(ctx, it) }
}

private val nf get() = NumberFormat.getNumberInstance(I18n.locale).apply {
    minimumFractionDigits = 2; maximumFractionDigits = 2
}

@Composable
private fun WidgetRateLine(label: String, v: Double, color: Color) {
    Row(GlanceModifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(label, GlanceModifier.defaultWeight(),
            style = TextStyle(color = ColorProvider(Color(0xFF9CA3AF)), fontSize = 12.sp))
        Text(if (v != 0.0) nf.format(v) else "—",
            style = TextStyle(color = ColorProvider(color), fontSize = 13.sp, fontWeight = FontWeight.Bold))
    }
}

@Composable
private fun RatesWidgetContent(context: Context) {
    val r = Store.data.rates
    val gap = r.gapPct
    val updated = r.updatedAt?.let { if (it.length >= 16) it.substring(11, 16) else it.take(10) }
    Box(
        GlanceModifier.fillMaxSize().background(ColorProvider(Color(0xFF111418)))
            .clickable(actionStartActivity(Intent(context, MainActivity::class.java))),
        contentAlignment = Alignment.TopStart,
    ) {
        Column(GlanceModifier.padding(14.dp)) {
            Row(GlanceModifier.fillMaxWidth()) {
                Text("Parity", GlanceModifier.defaultWeight(),
                    style = TextStyle(color = ColorProvider(Color.White), fontSize = 14.sp, fontWeight = FontWeight.Bold))
                Text("+ ${t("expense")}", GlanceModifier.clickable(
                    actionStartActivity(Intent(context, MainActivity::class.java).putExtra("open", "newTx"))),
                    style = TextStyle(color = ColorProvider(Color(0xFF34D399)), fontSize = 13.sp, fontWeight = FontWeight.Bold))
            }
            Spacer(GlanceModifier.height(6.dp))
            WidgetRateLine("USD BCV", r.bcvUsd.takeIf { it > 0 } ?: r.usd, Color(0xFF34D399))
            WidgetRateLine("EUR BCV", r.bcvEur.takeIf { it > 0 } ?: r.eur, Color(0xFF60A5FA))
            WidgetRateLine(t("kt_p2p_rate"), r.p2pUsdEff, Color(0xFFF59E0B))
            if (gap != null) WidgetRateLine(t("kt_gap"), gap, Color(0xFFF59E0B))
            if (updated != null) Text("${t("kt_widget_updated")} $updated",
                style = TextStyle(color = ColorProvider(Color(0xFF6B7280)), fontSize = 10.sp))
        }
    }
}
