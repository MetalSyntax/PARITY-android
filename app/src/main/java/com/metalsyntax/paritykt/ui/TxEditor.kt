package com.metalsyntax.paritykt.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import kotlinx.coroutines.launch
import androidx.compose.animation.core.animateFloat
import com.metalsyntax.paritykt.data.*
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONObject
import androidx.compose.runtime.saveable.rememberSaveable

/**
 * Agregar / editar transacción a pantalla completa, como AddTransaction.tsx de la web: tipo, monto grande con teclado propio
 * (y calculadora), moneda, comisión fija y %, nota, billetera / categoría / fecha y Guardar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TxEditor(initial: Transaction?, type0: TxType, autoScan: Boolean = false, startCurrency: Currency? = null, onDone: () -> Unit) {
    val d = Store.data
    if (d.accounts.isEmpty()) {
        Confirm(t("kt_first_wallet"), t("kt_first_wallet_desc"), t("done"), onDismiss = onDone, onConfirm = onDone)
        return
    }
    var type by rememberSaveable { mutableStateOf(initial?.type ?: type0) }
    // empezar en una moneda (pulsación larga en +): se elige una billetera de esa moneda si hay
    var accountId by rememberSaveable { mutableStateOf(initial?.accountId ?: startCurrency?.let { c -> d.accounts.firstOrNull { it.currency == c }?.id } ?: d.accounts.first().id) }
    var toId by rememberSaveable { mutableStateOf(initial?.toAccountId ?: d.accounts.getOrNull(1)?.id) }
    var currency by rememberSaveable { mutableStateOf(initial?.originalCurrency ?: startCurrency ?: d.account(accountId)?.currency ?: d.accounts.first().currency) }
    var amount by rememberSaveable { mutableStateOf(initial?.amount?.let { trimNum(it) } ?: "") }
    var caret by rememberSaveable { mutableIntStateOf(-1) }           // posición del cursor en el monto; -1 = al final
    var convertTo by rememberSaveable { mutableStateOf<Currency?>(null) } // moneda elegida con monto ya escrito: ¿convertir?
    var fee by rememberSaveable { mutableStateOf(initial?.fee?.takeIf { it > 0 }?.let { trimNum(it) } ?: "") }
    var percent by rememberSaveable { mutableStateOf("") }
    var calc by rememberSaveable { mutableStateOf(false) }
    var cat by rememberSaveable { mutableStateOf(initial?.category ?: if (type0 == TxType.INCOME) "income" else "food") }
    var note by rememberSaveable { mutableStateOf(initial?.note ?: "") }
    var date by rememberSaveable { mutableStateOf(initial?.date?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() } ?: LocalDate.now()) }
    var pick by rememberSaveable { mutableStateOf<String?>(null) } // "wallet" | "to" | "category" | "date"
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // factura digitalizada: archivo JPEG independiente (`receiptFile`) + datos leídos por el OCR (`invoiceData`)
    var receiptFile by rememberSaveable { mutableStateOf(initial?.receiptFile) }
    var legacyReceipt by remember { mutableStateOf(if (initial?.receiptFile == null) initial?.extra?.optString("receipt")?.takeIf { it.isNotBlank() } else null) }
    // factura y revisión del escaneo como JSON guardable: si el sistema recrea la pantalla, el borrador no se pierde
    var invoiceJson by rememberSaveable { mutableStateOf(initial?.extra?.optJSONObject("invoiceData")?.toString()) }
    val invoice = remember(invoiceJson) { invoiceJson?.let { j -> runCatching { JSONObject(j) }.getOrNull() }?.let(InvoiceData::from) }
    var reviewFile by rememberSaveable { mutableStateOf<String?>(null) }
    var reviewInvJson by rememberSaveable { mutableStateOf<String?>(null) }
    val reviewInvoice = remember(reviewInvJson) { reviewInvJson?.let { j -> runCatching { JSONObject(j) }.getOrNull() }?.let(InvoiceData::from) }
    val review = reviewFile?.let { ScannedReceipt(it, reviewInvoice ?: InvoiceData()) }
    var attachMenu by rememberSaveable { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    var catTouched by rememberSaveable { mutableStateOf(initial != null) } // la categoría elegida a mano no se sugiere encima
    val opened = remember { System.currentTimeMillis() }                  // métrica A/B: tiempo hasta guardar
    val actions = rememberReceiptActions(onDictated = { s ->
        if (Feature.SMART.on) {
            // Registro inteligente interpreta el dictado: «20 dólares de comida ayer» → monto, moneda, categoría, fecha y nota
            val p = VoiceParse.parse(s)
            p.amount?.let { if (amount.isEmpty()) amount = trimNum(it) }
            p.currency?.let { currency = it }
            p.category?.takeIf { type == TxType.EXPENSE }?.let { cat = it; catTouched = true }
            p.date?.let { date = it }
            note = (note.trim() + " " + p.note).trim()
        } else note = (note.trim() + " " + s).trim()
    }) { r ->
        if (r == null) toast(ctx, t("kt_scan_failed")) else { reviewFile = r.receiptFile; reviewInvJson = r.invoice.toJson().toString() }
    }
    // Modern: «Factura» del Inicio abre directo la cámara (una sola vez, aunque Android recree la pantalla)
    var autoDone by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (autoScan && !autoDone) { autoDone = true; actions.camera() } }
    // Modern: categoría sugerida por la nota o el comercio de compras anteriores
    LaunchedEffect(note) { if (Feature.SMART.on && !catTouched && type == TxType.EXPENSE) d.suggestCategory(note)?.let { cat = it } }

    val value = if (Calc.isExpression(amount)) Calc.eval(amount) else parseAmount(amount)
    val feeTotal = (parseAmount(fee) ?: 0.0) + (value ?: 0.0) * (parseAmount(percent) ?: 0.0) / 100
    val hasFee = type != TxType.INCOME
    val ok = value != null && value > 0 && (type != TxType.TRANSFER || (toId != null && toId != accountId))
    val typeColor = when (type) { TxType.EXPENSE -> Expense; TxType.INCOME -> Income; else -> Brand }
    val acc = d.account(accountId) ?: d.accounts.firstOrNull() ?: run {
        onDone()
        return
    }

    fun key(k: String) { editAmount(amount, caret, k).let { (a, c) -> amount = a; caret = c } }
    fun save() {
        val v = value ?: return
        val time = if (initial != null && initial.date.take(10) == date.toString()) initial.date else LocalDateTime.of(date, java.time.LocalTime.now().withNano(0)).toString()
        if (initial == null) Metrics.recordSave(System.currentTimeMillis() - opened, receiptFile != null || legacyReceipt != null)
        Store.saveTx((initial ?: Transaction(amount = 0.0, originalCurrency = currency, exchangeRate = 0.0, normalizedAmountUSD = 0.0, type = type,
            category = cat, accountId = acc.id, date = time)).copy(
            amount = v, originalCurrency = currency, type = type, accountId = acc.id, date = time, note = note.trim(),
            category = if (type == TxType.TRANSFER) "transfer" else cat, toAccountId = if (type == TxType.TRANSFER) toId else null,
            fee = if (hasFee && feeTotal > 0) feeTotal else null,
            receiptFile = receiptFile,
            extra = JSONObject().also { r -> initial?.extra?.let { e -> e.keys().forEach { k -> r.put(k, e.get(k)) } } }.apply {
                if (receiptFile != null) remove("receipt") else if (legacyReceipt != null) put("receipt", legacyReceipt) else remove("receipt")
                invoice?.let { put("invoiceData", it.toJson()) } ?: remove("invoiceData")
            }))
        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
        onDone()
    }

    Dialog(onDismissRequest = onDone, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // el teclado de Android se superpone (no redimensiona ni empuja la pantalla)
        val view = androidx.compose.ui.platform.LocalView.current
        SideEffect { (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING) }
        Column(Modifier.fillMaxSize().background(Bg).systemBarsPadding().padding(horizontal = 16.dp)) {
            // encabezado
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundIcon(Icons.Outlined.ArrowBack, t("back"), onDone)
                Spacer(Modifier.width(14.dp))
                Text(if (initial == null) t("add_transaction") else t("kt_edit_tx"), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, color = Ink, maxLines = 1)
                if (initial != null) RoundIcon(Icons.Outlined.Delete, t("delete"), { confirmDelete = true }, tint = Expense, bg = Expense.copy(alpha = 0.12f))
            }
            // tipo: Gasto (punto rojo) / Ingresos / Transferencias
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Surface1).padding(4.dp)) {
                listOf(TxType.EXPENSE to t("expense"), TxType.INCOME to t("income"), TxType.TRANSFER to t("transfer")).forEach { (k, label) ->
                    val on = k == type
                    val bg by animateColorAsState(if (on) Bg else Color.Transparent, label = "type")
                    Row(Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(14.dp)).background(bg).tap(onClick = {
                        type = k; if (k == TxType.INCOME && !category(cat).income) cat = "income"; if (k == TxType.EXPENSE && category(cat).income) cat = "food"
                    }), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                        if (on) { Box(Modifier.size(6.dp).clip(CircleShape).background(when (k) { TxType.EXPENSE -> Expense; TxType.INCOME -> Income; else -> Brand })); Spacer(Modifier.width(6.dp)) }
                        Text(label, style = MaterialTheme.typography.labelMedium, color = if (on) Ink else Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            val sc = androidx.compose.foundation.rememberScrollState()
            Box(Modifier.weight(1f)) {
            Column(Modifier.verticalScroll(sc)) {
                // monto grande
                Column(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (currency == Currency.VES) "Bs" else symbol(currency), style = MaterialTheme.typography.headlineMedium, color = Muted)
                        Spacer(Modifier.width(14.dp))
                        AmountCaret(amount, caret, MaterialTheme.typography.displayMedium, typeColor) { caret = it }
                    }
                    val usd = value?.let { Store.usd(it, currency) } ?: 0.0
                    Text(if (Calc.isExpression(amount)) "= ${value?.let(::num) ?: "…"}" else if (currency == Currency.VES) "≈ ${money(usd)}" else "≈ ${money(inDisplay(usd, Currency.VES), Currency.VES)}",
                        style = MaterialTheme.typography.labelMedium, color = Muted)
                }
                // moneda de la transacción
                Row(Modifier.align(Alignment.CenterHorizontally).padding(vertical = 10.dp).clip(CircleShape).background(Surface1).padding(4.dp)) {
                    Currency.entries.forEach { c ->
                        val on = c == currency
                        Text(c.name, Modifier.clip(CircleShape).background(if (on) Brand else Color.Transparent).tap(onClick = { if (c != currency && value != null && value > 0 && !Calc.isExpression(amount)) convertTo = c else currency = c }).padding(horizontal = 14.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.labelMedium, color = if (on) Color.White else Muted)
                    }
                }
                // Modern: gastos frecuentes a un toque (plantillas)
                if (Feature.TEMPLATES.on && initial == null && amount.isEmpty() && type == TxType.EXPENSE) {
                    val tpl = remember(d.transactions) { d.templates() }
                    if (tpl.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(bottom = 10.dp).horizontalScroll(androidx.compose.foundation.rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        tpl.forEach { tp ->
                            val c = category(tp.category)
                            Row(Modifier.tap(onClick = {
                                amount = trimNum(tp.amount); currency = tp.currency; cat = tp.category; catTouched = true; note = tp.note
                                if (d.account(tp.accountId) != null) accountId = tp.accountId
                                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                            }).clip(CircleShape).background(Surface1).padding(start = 6.dp, end = 14.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Bubble(icon(c.icon), catColor(c), 28.dp); Spacer(Modifier.width(8.dp))
                                Text("${tp.note} · ${num(tp.amount)}", style = MaterialTheme.typography.labelMedium, color = Ink, maxLines = 1)
                            }
                        }
                    }
                }
                OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), placeholder = { Text(t("notePlaceholder")) }, singleLine = true,
                    shape = RoundedCornerShape(18.dp), colors = fieldColors(Surface1), leadingIcon = { Icon(Icons.Outlined.EditNote, null) },
                    trailingIcon = {
                        Row {
                            IconButton(actions.dictate) { Icon(Icons.Outlined.Mic, t("kt_dictate"), tint = Brand) }
                            Box {
                                IconButton({ attachMenu = true }) { Icon(Icons.Outlined.PhotoCamera, t("kt_scan_receipt"), tint = Brand) }
                                DropdownMenu(attachMenu, { attachMenu = false }, Modifier.background(Surface2)) {
                                    DropdownMenuItem({ Text(t("kt_take_photo"), color = Ink) }, { attachMenu = false; actions.camera() },
                                        leadingIcon = { Icon(Icons.Outlined.PhotoCamera, null, tint = Brand) })
                                    DropdownMenuItem({ Text(t("kt_from_gallery"), color = Ink) }, { attachMenu = false; actions.gallery() },
                                        leadingIcon = { Icon(Icons.Outlined.PhotoLibrary, null, tint = Brand) })
                                }
                            }
                        }
                    })
                AnimatedVisibility(actions.scanning) { Box(Modifier.padding(top = 10.dp)) { ScanningBanner() } }
                Spacer(Modifier.height(10.dp))
                // deslizador horizontal como la web: billetera (o desde ⇄ hasta) / categoría / fecha / comisiones, con el nombre completo
                Row(Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    PickChip(if (type == TxType.TRANSFER) t("from") else t("wallet"), acc.name, { AccountTile(acc.icon, 40.dp) }) { pick = "wallet" }
                    if (type == TxType.TRANSFER) {
                        val to = d.account(toId)
                        RoundIcon(Icons.Outlined.SwapHoriz, t("kt_swap"), {
                            toId?.let { t0 -> val from = accountId; accountId = t0; toId = from; d.account(t0)?.let { currency = it.currency } }
                        }, tint = Muted, size = 36.dp)
                        PickChip(t("to"), to?.name ?: "—", { AccountTile(to?.icon ?: "wallet", 40.dp) }) { pick = "to" }
                    } else {
                        val c = category(cat)
                        PickChip(t("category"), c.name, { Bubble(icon(c.icon), catColor(c), 40.dp) }) { pick = "category" }
                    }
                    PickChip(t("date"), if (date == LocalDate.now()) t("today") else date.format(DateTimeFormatter.ofPattern("d MMM", ES)),
                        { Bubble(Icons.Outlined.CalendarMonth, Brand, 40.dp) }) { pick = "date" }
                    val activeReceipt = receiptFile ?: legacyReceipt
                    if (activeReceipt != null) {
                        PickChip(t("receipt"), invoice?.let { t("kt_items_found", it.items.size) } ?: t("kt_attached"),
                            { Bubble(Icons.Outlined.Receipt, Brand, 40.dp) }) { reviewFile = activeReceipt; reviewInvJson = (invoice ?: InvoiceData()).toJson().toString() }
                    }
                    if (hasFee) PickChip(t("commissions"), if (feeTotal > 0) "${num(feeTotal)} ${currency.name}" else "—",
                        { Bubble(Icons.Outlined.Percent, Warning, 40.dp) }, selected = feeTotal > 0) { pick = "fee" }
                }
            }
            // aviso de que hay más campos abajo (nota, billetera, categoría, fecha) cuando el teclado los tapa
            androidx.compose.animation.AnimatedVisibility(sc.canScrollForward, Modifier.align(Alignment.BottomCenter),
                enter = androidx.compose.animation.fadeIn(), exit = androidx.compose.animation.fadeOut()) {
                Box(Modifier.fillMaxWidth().height(56.dp).background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Bg))),
                    contentAlignment = Alignment.BottomCenter) {
                    val bounce by androidx.compose.animation.core.rememberInfiniteTransition(label = "hint").animateFloat(0f, 5f,
                        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(700), androidx.compose.animation.core.RepeatMode.Reverse), label = "y")
                    Row(Modifier.offset(y = (-bounce).dp).clip(CircleShape).background(Surface2).tap(onClick = { scope.launch { sc.animateScrollTo(sc.maxValue) } })
                        .padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.KeyboardArrowDown, null, tint = Brand, modifier = Modifier.size(16.dp)); Spacer(Modifier.width(4.dp))
                        Text(t("kt_scroll_more"), style = MaterialTheme.typography.labelSmall, color = Ink)
                    }
                }
            }
            }
            // calculadora (operaciones) y teclado numérico
            AnimatedVisibility(calc) {
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("+", "−", "×", "÷").forEach { op -> Key(op, Modifier.weight(1f), small = true, color = Brand) { key(op) } }
                    Key("=", Modifier.weight(1f), small = true, color = Brand) { value?.let { amount = trimNum(it); caret = -1 } }
                }
            }
            Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf(".", "0", "⌫")).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { row.forEach { k -> Key(k, Modifier.weight(1f)) { key(k) } } }
                }
            }
            Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp).tap(onClick = { calc = !calc }).clip(RoundedCornerShape(18.dp)).background(if (calc) Brand else Surface1), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Calculate, t("kt_calculator"), tint = if (calc) Color.White else Muted)
                }
                BrandButton(t("save").uppercase(ES), Modifier.weight(1f).height(56.dp), Icons.Outlined.Check, ok) { save() } // no ::save: Compose memoriza la referencia sin claves y guardaba el primer monto tecleado
            }
        }
        // dentro del Dialog: si se crean fuera, Android las dibuja detrás de esta ventana
        when (pick) {
            "wallet", "to" -> TitledSheet(t("selectWallet"), onDismiss = { pick = null }) {
                Spacer(Modifier.height(10.dp))
                d.accounts.filter { pick == "wallet" || it.id != accountId }.forEach { a ->
                    ListRow(a.name, subtitle = money(a.balance, a.currency), leading = { AccountTile(a.icon) }, color = Bg,
                        trailingSlot = { if ((if (pick == "wallet") accountId else toId) == a.id) Icon(Icons.Outlined.CheckCircle, null, tint = Brand) }) {
                        if (pick == "wallet") { accountId = a.id; currency = a.currency; if (toId == a.id) toId = d.accounts.firstOrNull { it.id != a.id }?.id } else toId = a.id
                        pick = null
                    }
                }
            }
            "category" -> TitledSheet(t("selectCategory"), onDismiss = { pick = null }, scroll = false) {
                Spacer(Modifier.height(10.dp))
                LazyVerticalGrid(GridCells.Fixed(4), Modifier.heightIn(max = 520.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(CATEGORIES.filter { it.id != "transfer" && it.income == (type == TxType.INCOME) }, key = { it.id }) { c ->
                        val on = c.id == cat
                        Column(Modifier.tap(onClick = { cat = c.id; catTouched = true; pick = null }).clip(RoundedCornerShape(16.dp)).background(if (on) catColor(c).copy(alpha = 0.22f) else Bg)
                            .padding(vertical = 12.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(icon(c.icon), null, tint = catColor(c), modifier = Modifier.size(24.dp))
                            Spacer(Modifier.height(6.dp))
                            Text(c.name, style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.sp, lineHeight = 11.sp), color = if (on) Ink else Muted,
                                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            // comisiones en ventana emergente como billetera / categoría / fecha
            "fee" -> TitledSheet(t("commissions"), onDismiss = { pick = null }) {
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Field(fee, { fee = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, t("fixed"), number = true, modifier = Modifier.weight(1f), suffix = currency.name)
                    Field(percent, { percent = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, "%", number = true, modifier = Modifier.weight(1f), suffix = "%")
                }
                Row(Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(18.dp)).background(Bg).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Caps(t("commissions")); Text("${num(feeTotal)} ${currency.name}", style = MaterialTheme.typography.titleMedium, color = Warning)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Caps(t("total")); Text("${num((value ?: 0.0) + feeTotal)} ${currency.name}", style = MaterialTheme.typography.titleMedium, color = Brand)
                    }
                }
                Spacer(Modifier.height(14.dp))
                BrandButton(t("done"), Modifier.fillMaxWidth().height(52.dp), Icons.Outlined.Check) { pick = null }
                if (feeTotal > 0) LinkText(t("kt_clear"), Muted, Modifier.padding(top = 10.dp)) { fee = ""; percent = "" }
            }
            "date" -> {
                val st = rememberDatePickerState(initialSelectedDateMillis = date.atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli())
                DatePickerDialog(onDismissRequest = { pick = null },
                    confirmButton = { TextButton(onClick = { st.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneId.of("UTC")).toLocalDate() }; pick = null }) { Text(t("done"), color = Brand) } },
                    dismissButton = { TextButton(onClick = { pick = null }) { Text(t("cancel"), color = Muted) } }) { DatePicker(st) }
            }
        }
        review?.let { sc ->
            ReceiptReview(sc, currency, onRemove = if (sc.receiptFile == (receiptFile ?: legacyReceipt)) { { receiptFile = null; legacyReceipt = null; invoiceJson = null; reviewFile = null; reviewInvJson = null } } else null, onUse = { inv ->
                receiptFile = sc.receiptFile; legacyReceipt = null; invoiceJson = inv.toJson().toString(); reviewFile = null; reviewInvJson = null
                inv.currency?.let { currency = it }
                inv.total?.takeIf { it > 0 }?.let { amount = trimNum(Math.round(it * 100) / 100.0) }
                if (note.isBlank()) inv.merchant?.let { note = it }
                inv.invoiceDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }?.takeIf { !it.isAfter(LocalDate.now()) }?.let { date = it }
                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
            }) { reviewFile = null; reviewInvJson = null }
        }
        convertTo?.let { c ->
            val v = value
            if (v == null) convertTo = null
            else ConvertDialog(v, currency, c, onConvert = { amount = trimNum(it); caret = -1; currency = c; convertTo = null },
                onKeep = { currency = c; convertTo = null }, onDismiss = { convertTo = null })
        }
        if (confirmDelete && initial != null) Confirm(t("kt_delete_q"), t("kt_cannot_undo"), t("delete"), danger = true, onDismiss = { confirmDelete = false }) {
            Store.deleteTx(initial.id); confirmDelete = false; onDone()
        }
    }

}

/** Número sin ceros sobrantes para editar en el teclado (12.5, no 12,50). */
private fun trimNum(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()

/**
 * Tecla del teclado del monto aplicada en la posición del cursor ([caret] −1 = al final): lo de la izquierda cambia y lo de
 * la derecha se conserva. Devuelve el monto nuevo y el cursor nuevo.
 */
fun editAmount(amount: String, caret: Int, k: String): Pair<String, Int> {
    val pos = if (caret < 0 || caret > amount.length) amount.length else caret
    val left = amount.substring(0, pos); val right = amount.substring(pos)
    val number = left.takeLastWhile { it.isDigit() || it == '.' } + right.takeWhile { it.isDigit() || it == '.' }
    val newLeft = when (k) {
        "⌫" -> left.dropLast(1)
        "." -> if ('.' in number) left else if (left.isEmpty() || left.last() in "+−×÷") left + "0." else "$left."
        else -> if (k in "+−×÷" && (left.isEmpty() || left.last() in "+−×÷.")) left else left + k
    }
    return newLeft + right to if (caret < 0 || right.isEmpty()) -1 else newLeft.length
}

/** Cambiar de moneda con un monto ya escrito: convertir con la tasa actual (270 $ → Bs) o solo cambiar la moneda. */
@Composable
private fun ConvertDialog(value: Double, from: Currency, to: Currency, onConvert: (Double) -> Unit, onKeep: () -> Unit, onDismiss: () -> Unit) {
    val converted = Math.round(inDisplay(Store.usd(value, from), to) * 100) / 100.0
    fun label(v: Double, c: Currency) = "${num(v)} ${if (c == Currency.VES) "Bs" else c.name}"
    Confirm(t("kt_convert_title"), t("kt_convert_text", label(value, from), label(converted, to)), t("kt_convert_yes", label(converted, to)),
        onDismiss = onDismiss, content = {
            TextButton(onClick = onKeep) { Text(t("kt_convert_keep", label(value, to)), color = Brand) }
        }) { onConvert(converted) }
}

/**
 * Monto grande con cursor: tocar una posición del número mueve el cursor ahí (para corregir el principio sin borrar todo).
 * Se encoge si no cabe, como AutoText.
 */
@Composable
private fun AmountCaret(text: String, caret: Int, style: androidx.compose.ui.text.TextStyle, color: Color, onCaret: (Int) -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    val pos = if (caret < 0 || caret > text.length) text.length else caret
    val blink by androidx.compose.animation.core.rememberInfiniteTransition(label = "caret").animateFloat(1f, 0f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(530), androidx.compose.animation.core.RepeatMode.Reverse), label = "blink")
    Text(text.ifEmpty { "0" },
        Modifier.pointerInput(text) {
            detectTapGestures { o -> layout?.let { l -> if (text.isNotEmpty()) { val p = l.getOffsetForPosition(o).coerceIn(0, text.length); onCaret(if (p >= text.length) -1 else p) } } }
        }.drawWithContent {
            drawContent()
            val l = layout
            if (l != null && text.isNotEmpty()) {
                val r = l.getCursorRect(pos)
                drawLine(color.copy(alpha = if (caret < 0) blink * 0.45f else blink), Offset(r.left, r.top + r.height * 0.15f), Offset(r.left, r.bottom - r.height * 0.15f), 3.dp.toPx())
            }
        },
        style = style.copy(fontSize = style.fontSize * scale), color = color, maxLines = 1, softWrap = false,
        onTextLayout = { layout = it; if (it.hasVisualOverflow && scale > 0.5f) scale *= 0.9f })
}

@Composable
private fun Key(k: String, modifier: Modifier, small: Boolean = false, color: Color = Ink, onClick: () -> Unit) {
    Box(modifier.height(if (small) 44.dp else 58.dp).tap(onClick = onClick).clip(RoundedCornerShape(18.dp)).background(Surface1), contentAlignment = Alignment.Center) {
        if (k == "⌫") Icon(Icons.Outlined.Backspace, t("kt_erase"), tint = Ink)
        else Text(k, style = if (small) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall, color = color)
    }
}

@Composable
private fun PickChip(label: String, value: String, leading: @Composable () -> Unit, selected: Boolean = false, onClick: () -> Unit) {
    // tarjeta del deslizador: mínimo 150 dp como la web (min-w-[140px]) y hasta 220 dp para que el nombre se lea
    Row(Modifier.height(64.dp).widthIn(min = 150.dp, max = 220.dp).tap(onClick = onClick).clip(RoundedCornerShape(18.dp))
        .background(if (selected) Warning.copy(alpha = 0.15f) else Surface1).padding(start = 10.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        leading(); Spacer(Modifier.width(10.dp))
        Column {
            Text(label.uppercase(ES), style = MaterialTheme.typography.labelSmall, color = Muted, maxLines = 1)
            Text(value, style = MaterialTheme.typography.titleSmall, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
