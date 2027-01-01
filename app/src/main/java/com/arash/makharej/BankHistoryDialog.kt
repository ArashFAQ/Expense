package com.arash.makharej

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun digitsOf(n: Int) = Fa.toFa(n.toString())
private fun bankDate(day: Int) = digitsOf(day % 100) + " " + Fa.monthName(day / 100) + " " + digitsOf(day / 10000)

private data class BankPeriod(
    val chart: WealthChartData, val days: List<Long>, val incoming: Long, val outgoing: Long,
    val opening: Long?, val firstDay: Int, val end: Int
)

private suspend fun readPeriod(
    dao: BankCloseDao, bank: String, bounds: HistoryBounds, daily: Boolean, ym: Int, events: List<CashEvent>
): BankPeriod = withContext(Dispatchers.Default) {
    val y = ym / 100
    val months = if (daily) ym..ym else (y * 100 + 1)..(y * 100 + 12)
    val start = months.first * 100 + 1
    val end = minOf(bounds.today, months.last * 100 + JalaliCal.monthLength(y, months.last % 100))
    val changes = dao.range(bank, start, end).associateBy { it.day }
    val opening = dao.prior(bank, start)
    var value = opening
    val days = mutableListOf<Long>()
    val values = mutableListOf<Long?>()
    val titles = mutableListOf<String>()
    val labels = mutableListOf<String?>()
    val last = if (daily) end % 100 else end / 100 % 100
    for (month in months) {
        for (d in 1..JalaliCal.monthLength(y, month % 100)) {
            val day = month * 100 + d
            value = if (day > end) null else changes[day]?.rial ?: value
            value?.let { days.add(it) }
            if (daily) {
                values.add(value)
                titles.add(bankDate(day))
                labels.add(if (d == last || ((d == 1 || d % 5 == 0) && kotlin.math.abs(last - d) > 2)) digitsOf(d) else null)
            }
        }
        if (!daily) {
            values.add(if (month <= end / 100) value else null)
            titles.add(Fa.monthName(month) + " " + digitsOf(y))
            labels.add(Fa.monthName(month))
        }
    }
    val chart = WealthChartData(daily, values.size, last - 1, values, emptyList(), emptyList(),
        labels, titles, if (daily) "روز قبل" else "ماه قبل", 0, "")
    val first = maxOf(bounds.start, start)
    val from = JalaliCal.toMillis(y, first / 100 % 100, first % 100, 0, 0)
    val until = minOf(System.currentTimeMillis(), JalaliCal.toMillis(y, end / 100 % 100, end % 100, 23, 59) + 59999L)
    val movements = events.filter { it.at in from..until }
    BankPeriod(chart, days, movements.sumOf { it.delta.coerceAtLeast(0L) },
        movements.sumOf { -it.delta.coerceAtMost(0L) }, opening, first, end)
}

@Composable
internal fun BankHistoryDialog(
    db: AppDb, current: Tx, txs: List<Tx>, trades: List<StockTrade>,
    onEdit: () -> Unit, onClose: () -> Unit
) {
    val ctx = LocalContext.current
    val bank = current.bank
    var daily by rememberSaveable(bank) { mutableStateOf(true) }
    var ym by rememberSaveable(bank) { mutableIntStateOf(Jalali.currentYm()) }
    Dialog(onDismissRequest = onClose) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(Banks.name(bank), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onClose) { Text("بستن") }
                }
                Text("موجودی فعلی  " + Fa.toman(current.balance ?: 0L), fontWeight = FontWeight.Bold)
                TextButton(onClick = onEdit) { Text("ویرایش موجودی یا پنهان کردن حساب") }
                key(bank, txs, trades, current.balance) {
                    val state by produceState<Pair<HistoryBounds?, List<CashEvent>>?>(null) {
                        val events = withContext(Dispatchers.Default) { bankEvents(bank, txs, trades) }
                        value = syncBank(ctx, db, bank, events) to events
                    }
                    val ready = state
                    val b = ready?.first
                    if (ready == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else if (b == null) Text("هنوز مانده‌ای برای این حساب ثبت نشده است.")
                    else {
                        val thisMonth = b.today / 100
                        val month = ym.coerceIn(b.start / 100, thisMonth)
                        val year = month / 100
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                            WcModeChip("ماهانه", !daily) { daily = false }
                            WcModeChip("روزانه", daily) { daily = true }
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(enabled = if (daily) month > b.start / 100 else year > b.start / 10000,
                                onClick = { ym = if (daily) Jalali.shiftYm(month, -1) else month - 100 }) { Text("قبلی") }
                            Text((if (daily) Fa.monthName(month) + " " else "") + digitsOf(year), fontWeight = FontWeight.Bold)
                            TextButton(enabled = if (daily) month < thisMonth else year < thisMonth / 100,
                                onClick = { ym = if (daily) Jalali.shiftYm(month, 1) else month + 100 }) { Text("بعدی") }
                        }
                        if (if (daily) month != thisMonth else year != thisMonth / 100) {
                            TextButton(onClick = { ym = thisMonth }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                                Text(if (daily) "بازگشت به ماه جاری" else "بازگشت به سال جاری")
                            }
                        }
                        key(month, daily) {
                            val period by produceState<BankPeriod?>(null) {
                                value = readPeriod(db.closes(), bank, b, daily, month, ready.second)
                            }
                            period?.let { BankPeriodView(it, b) }
                        }
                        Text("شروع تاریخچه  " + bankDate(b.start), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun BankPeriodView(p: BankPeriod, bounds: HistoryBounds) {
    val d = p.chart
    var selected by remember { mutableIntStateOf(d.last) }
    WcBlock("مانده", MaterialTheme.colorScheme.primary, false, true, d.total, d, selected, { selected = it }, true)
    Text("میلیون تومان", style = MaterialTheme.typography.labelSmall)
    BankFigure(d.titles[selected], d.total.getOrNull(selected))
    if (p.firstDay < bounds.known) {
        Text("ماندهٔ مفید پیش از " + bankDate(bounds.known) + " از روی تراکنش‌ها و معاملات بازسازی شده است.",
            style = MaterialTheme.typography.bodySmall)
    }
    if (p.days.isEmpty()) return
    HorizontalDivider()
    Text(bankDate(p.firstDay) + " تا " + bankDate(p.end), style = MaterialTheme.typography.labelMedium)
    Text(digitsOf(p.days.size) + " روز با ماندهٔ مشخص", style = MaterialTheme.typography.bodySmall)
    BankFigure(if (p.opening == null) "تغییر از اولین مانده" else "تغییر دوره", p.days.last() - (p.opening ?: p.days.first()))
    BankFigure("میانگین روزانه", p.days.average().toLong())
    BankFigure("بیشترین مانده", p.days.maxOrNull())
    BankFigure("کمترین مانده", p.days.minOrNull())
    BankFigure("ورودی ثبت‌شده", p.incoming)
    BankFigure("خروجی ثبت‌شده", p.outgoing)
}

@Composable
private fun BankFigure(label: String, amount: Long?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        Text(amount?.let { Fa.toman(it) } ?: "—", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
    }
}
