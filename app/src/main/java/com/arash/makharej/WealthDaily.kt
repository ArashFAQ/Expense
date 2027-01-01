package com.arash.makharej

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

// ================================================================ داده

/** عدد یک روز: جمع دارایی، بانک‌ها (با کارت هدیه و کیف نقد)، سرمایه‌گذاری و سهام (همه به ریال) */
class DaySnap(val total: Long, val bank: Long, val invest: Long)

/** داده‌ی آماده‌ی نمودارها؛ هر فهرست به اندازه‌ی n است و جای بدون عدد null است */
class WealthChartData(
    val isDaily: Boolean,
    val n: Int,
    val last: Int,
    val total: List<Long?>,
    val bank: List<Long?>,
    val invest: List<Long?>,
    val xLabels: List<String?>,
    val titles: List<String>,
    val prevWord: String,
    val refIdx: Int,
    val refName: String
)

object DailyWealth {
    private fun p(ctx: Context) = ctx.getSharedPreferences("wealth_daily", Context.MODE_PRIVATE)

    /** کلید روز شمسی: ۱۴۰۵۰۹۱۴ */
    private fun dayKey(jy: Int, jm: Int, jd: Int) = jy * 10000 + jm * 100 + jd

    private fun todayKey(): Int {
        val j = Jalali.fromMillis(System.currentTimeMillis())
        return dayKey(j[0], j[1], j[2])
    }

    private fun parse(s: String?): DaySnap? {
        if (s == null) return null
        val a = s.split(",")
        if (a.size != 3) return null
        val t = a[0].toLongOrNull() ?: return null
        val b = a[1].toLongOrNull() ?: return null
        val i = a[2].toLongOrNull() ?: return null
        return DaySnap(t, b, i)
    }

    private fun get(ctx: Context, key: Int): DaySnap? = parse(p(ctx).getString("d_$key", null))

    /** آخرین روز ثبت‌شده‌ی قبل از یک روز (برای «مثل روز قبل» در شروع ماه) */
    private fun latestBefore(ctx: Context, key: Int): DaySnap? {
        var best = -1
        var bv: String? = null
        for ((k, v) in p(ctx).all) {
            if (!k.startsWith("d_")) continue
            val n = k.substring(2).toIntOrNull() ?: continue
            if (n < key && n > best) {
                best = n
                bv = v as? String
            }
        }
        return parse(bv)
    }

    /** عدد امروز را ذخیره می‌کند؛ هر بار آخرین عدد همان روز می‌ماند */
    fun save(ctx: Context, total: Long, bank: Long, invest: Long) {
        if (total <= 0L) return
        val key = todayKey()
        val pr = p(ctx)
        val old = parse(pr.getString("d_$key", null))
        // سرمایه‌گذاری هنوز نرسیده (مثل ثبت ماهانه): عدد قبلیِ امروز می‌ماند
        if (invest == 0L && old != null && old.invest > 0L) return
        val e = pr.edit().putString("d_$key", "$total,$bank,$invest")
        // روزی یک بار: عددهای روزانه‌ی خیلی قدیمی (بیشتر از دو سال) پاک می‌شوند؛ عدد ماهانه می‌ماند
        if (pr.getInt("prunedOn", 0) != key) {
            val limit = key - 20000
            for (k in pr.all.keys) {
                if (k.startsWith("d_") && (k.substring(2).toIntOrNull() ?: Int.MAX_VALUE) < limit) e.remove(k)
            }
            e.putInt("prunedOn", key)
        }
        e.apply()
    }

    /** بانک‌ها در یک لحظه‌ی گذشته، از روی مانده‌ی پیامک‌ها (کیف نقد و کارت هدیه هم حساب می‌شوند) */
    fun bankTotalAt(ctx: Context, all: List<Tx>, trades: List<StockTrade>, gifts: List<GiftCard>, cutoff: Long): Long {
        val txs = if (cutoff == Long.MAX_VALUE) all else all.filter { it.ts <= cutoff }
        val tr = if (cutoff == Long.MAX_VALUE) trades else trades.filter { it.ts <= cutoff }
        val visible = Wealth.latestBalances(ctx, txs, tr, cutoff).filter { !Wealth.hidden(ctx, it.bank) }
        val cash = if (Cash.used(ctx, txs)) Cash.balance(ctx, txs).coerceAtLeast(0) else 0L
        val gift = GiftCards.active(gifts, txs).sumOf { GiftCards.balance(it, txs) }
        return visible.sumOf { it.balance ?: 0L } + cash + gift
    }

    /** هر بار که اپ باز می‌شود: عدد امروز از روی داده‌های ذخیره‌شده (بدون گرفتن قیمت تازه) */
    suspend fun snapshotNow(ctx: Context, db: AppDb) = withContext(Dispatchers.Default) {
        val txs = db.tx().list()
        val assets = db.asset().list()
        val stocks = db.stock().list()
        val trades = db.stock().tradeList()
        val gifts = db.giftCard().list()
        val holdings = stocks.map { s -> Holding(s, trades.filter { it.stockId == s.id }) }
        val bank = bankTotalAt(ctx, txs, trades, gifts, Long.MAX_VALUE)
        val inv = assets.sumOf { Wealth.assetValue(ctx, it) } + Stocks.total(ctx, holdings)
        val total = bank + inv + Loans.total(txs) - Loans.total(txs, debt = true)
        save(ctx, total, bank, inv)
    }

    private fun fa(n: Int) = Fa.toFa(n.toString())

    /** نمودار روزانه‌ی ماه انتخابی، با عدد زنده فقط برای امروز */
    fun dailyData(
        ctx: Context, txs: List<Tx>, trades: List<StockTrade>, gifts: List<GiftCard>,
        liveTotal: Long, liveBank: Long, liveInv: Long, ym: Int = Jalali.currentYm()
    ): WealthChartData {
        val now = Jalali.fromMillis(System.currentTimeMillis())
        val jy = ym / 100
        val jm = ym % 100
        val days = JalaliCal.monthLength(jy, jm)
        val current = jy == now[0] && jm == now[1]
        val lastDay = if (current) now[2] else days
        val before = latestBefore(ctx, dayKey(jy, jm, 1))
        var lastInv: Long? = before?.invest
        var other = if (before != null) before.total - before.bank - before.invest else 0L
        val total = ArrayList<Long?>()
        val bank = ArrayList<Long?>()
        val inv = ArrayList<Long?>()
        for (d in 1..days) {
            if (d > lastDay) {
                total.add(null); bank.add(null); inv.add(null)
                continue
            }
            val st: DaySnap? = if (current && d == lastDay) DaySnap(liveTotal, liveBank, liveInv) else get(ctx, dayKey(jy, jm, d))
            if (st != null) {
                lastInv = st.invest
                other = st.total - st.bank - st.invest
                total.add(st.total); bank.add(st.bank); inv.add(st.invest)
            } else {
                // اپ آن روز باز نشده: بانک از روی پیامک‌ها، سرمایه‌گذاری مثل روز قبل
                val cut = JalaliCal.toMillis(jy, jm, d, 23, 59) + 59_999L
                val b = bankTotalAt(ctx, txs, trades, gifts, cut)
                val iv = lastInv
                bank.add(b)
                inv.add(iv)
                total.add(if (iv != null) b + iv + other else null)
            }
        }
        val mName = Fa.monthName(jy * 100 + jm)
        val shown = (listOf(1, 5, 10, 15, 20, 25, 30).filter { it <= days && abs(it - lastDay) > 2 } + lastDay).toSet()
        val xl = (1..days).map { d -> if (d in shown) fa(d) else null }
        val titles = (1..days).map { d -> fa(d) + " " + mName + " " + fa(jy) }
        val first = total.indexOfFirst { it != null }.coerceAtLeast(0)
        val refName = if (first == 0) "اول $mName" else fa(first + 1) + " " + mName
        return WealthChartData(true, days, lastDay - 1, total, bank, inv, xl, titles, "روز قبل", first, refName)
    }

    /** نمودار ماهانه: عدد هر ماه (ماه جاری از عدد زنده) */
    fun monthlyData(
        ctx: Context, txs: List<Tx>, trades: List<StockTrade>, gifts: List<GiftCard>,
        liveTotal: Long, liveBank: Long, liveInv: Long
    ): WealthChartData {
        val curYm = Jalali.currentYm()
        val items = Wealth.snapshots(ctx).filter { it.first != curYm }.takeLast(11) + listOf(curYm to liveTotal)
        val total = ArrayList<Long?>()
        val bank = ArrayList<Long?>()
        val inv = ArrayList<Long?>()
        for ((ym, t) in items) {
            total.add(t)
            if (ym == curYm) {
                bank.add(liveBank); inv.add(liveInv)
            } else {
                val parts = Wealth.snapshotParts(ctx, ym)
                if (parts != null) {
                    bank.add(parts.first); inv.add(parts.second)
                } else {
                    val y = ym / 100
                    val m = ym % 100
                    val cut = JalaliCal.toMillis(y, m, JalaliCal.monthLength(y, m), 23, 59) + 59_999L
                    bank.add(bankTotalAt(ctx, txs, trades, gifts, cut))
                    inv.add(null)
                }
            }
        }
        val n = items.size
        val refIdx = if (n >= 2) n - 2 else 0
        return WealthChartData(
            false, n, n - 1, total, bank, inv,
            items.map { Fa.monthName(it.first) },
            items.map { Fa.monthName(it.first) + " " + fa(it.first / 100) },
            "ماه قبل", refIdx, Fa.monthName(items[refIdx].first)
        )
    }
}

// ================================================================ نمودارها

private val WcBankColor = Color(0xFF00897B)
private val WcInvestColor = Color(0xFFF47230)

/** سه نمودار زیر هم (مجموع، بانک‌ها، سرمایه‌گذاری)، هر کدام با محور خودش؛ پیش‌فرض روزانه */
@Composable
fun WealthCharts(
    txs: List<Tx>, trades: List<StockTrade>, gifts: List<GiftCard>,
    total: Long, bank: Long, invest: Long, tick: Int
) {
    val ctx = LocalContext.current
    var daily by rememberSaveable { mutableStateOf(true) }
    val currentYm = Jalali.currentYm()
    var offset by rememberSaveable { mutableIntStateOf(0) }
    val index = currentYm / 100 * 12 + currentYm % 100 - 1 - offset
    val ym = index / 12 * 100 + index % 12 + 1
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            Row(
                Modifier.clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)).padding(3.dp)
            ) {
                WcModeChip("ماهانه", !daily) { daily = false }
                WcModeChip("روزانه", daily) { daily = true }
            }
        }
        if (daily) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                androidx.compose.material3.TextButton(enabled = offset < 24, onClick = { offset++ }) { Text("ماه قبل") }
                Text(Fa.monthName(ym) + " " + Fa.toFa((ym / 100).toString()), fontWeight = FontWeight.Bold)
                androidx.compose.material3.TextButton(enabled = offset > 0, onClick = { offset-- }) { Text("ماه بعد") }
            }
            if (offset > 0) {
                androidx.compose.material3.TextButton(onClick = { offset = 0 }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                    Text("بازگشت به ماه جاری")
                }
            }
        }
        androidx.compose.runtime.key(daily, ym, currentYm) {
            val data by produceState<WealthChartData?>(null, txs, trades, gifts, total, bank, invest, tick) {
                value = withContext(Dispatchers.Default) {
                    if (daily) DailyWealth.dailyData(ctx, txs, trades, gifts, total, bank, invest, ym)
                    else DailyWealth.monthlyData(ctx, txs, trades, gifts, total, bank, invest)
                }
            }
            data?.let { WcBody(it, daily && ym != currentYm) }
        }
    }
}

@Composable
internal fun WcModeChip(text: String, on: Boolean, onClick: () -> Unit) {
    Text(
        text,
        Modifier.clip(RoundedCornerShape(15.dp))
            .background(if (on) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 18.dp, vertical = 6.dp),
        style = MaterialTheme.typography.labelLarge,
        fontWeight = if (on) FontWeight.Bold else FontWeight.Normal,
        color = if (on) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun WcBody(d: WealthChartData, historical: Boolean) {
    var sel by remember(d.isDaily, d.n) { mutableIntStateOf(d.last) }
    val s = sel.coerceIn(0, d.last)
    val label = MaterialTheme.colorScheme.onSurfaceVariant
    val accent = MaterialTheme.colorScheme.primary

    // تغییر نسبت به ابتدای بازه (ماهانه: ماه قبل)
    val cur = d.total.getOrNull(d.last)
    val ref = d.total.getOrNull(d.refIdx)
    if (cur != null && ref != null && d.refIdx < d.last && ref != 0L) {
        val dd = cur - ref
        val pct = dd * 1000 / ref
        Spacer(Modifier.height(8.dp))
        Text(
            (if (dd >= 0) "+" else "−") + millionsText(abs(dd)) + "  (" +
                Fa.toFa((abs(pct) / 10.0).toString()).replace('.', '٫') + "٪" +
                (if (dd >= 0) "+" else "−") + ")  نسبت به " + d.refName,
            Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
            color = if (dd >= 0) IncomeColor else ExpenseColor
        )
    }

    WcBlock("مجموع دارایی", accent, dashed = false, thick = true, values = d.total, d = d, sel = s, onSel = { sel = it }, showX = false)
    WcBlock("بانک‌ها", WcBankColor, dashed = false, thick = false, values = d.bank, d = d, sel = s, onSel = { sel = it }, showX = false)
    WcBlock("سرمایه‌گذاری و سهام", WcInvestColor, dashed = true, thick = false, values = d.invest, d = d, sel = s, onSel = { sel = it }, showX = true)

    Text("میلیون تومان", Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelSmall, color = label, textAlign = TextAlign.End)

    // ریز روز یا ماه انتخاب‌شده
    val tv = d.total.getOrNull(s)
    val bv = d.bank.getOrNull(s)
    val iv = d.invest.getOrNull(s)
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)).padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        Row {
            Text(d.titles[s], Modifier.weight(1f), fontWeight = FontWeight.Bold)
            Text(if (tv != null) Fa.toman(tv) else "—", fontWeight = FontWeight.Bold)
        }
        Row(Modifier.padding(top = 4.dp)) {
            Text("بانک‌ها", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            Text(if (bv != null) millionsText(bv) else "—", style = MaterialTheme.typography.bodySmall)
        }
        Row(Modifier.padding(top = 2.dp)) {
            Text("سرمایه‌گذاری و سهام", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            Text(if (iv != null) millionsText(iv) else "—", style = MaterialTheme.typography.bodySmall)
        }
        Text(
            if (!historical && s == d.last) {
                if (d.isDaily) "عدد امروز با هر بار باز شدن اپ و این صفحه به‌روز می‌شود" else "عدد ماه جاری با هر بار باز شدن این صفحه به‌روز می‌شود"
            } else {
                "آخرین عددی که در این " + (if (d.isDaily) "روز" else "ماه") + " دیده شد · روی نمودار بزن یا بکش"
            },
            style = MaterialTheme.typography.labelSmall, color = label, modifier = Modifier.padding(top = 4.dp)
        )
        if (d.isDaily && d.invest.indexOfFirst { it != null } > 0) {
            Text(
                "مجموع و سرمایه‌گذاری از اولین روزی ثبت می‌شوند که این نسخه باز شده؛ بانک‌ها از روی پیامک‌ها بازسازی شده‌اند",
                style = MaterialTheme.typography.labelSmall, color = label, modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}

@Composable
internal fun WcBlock(
    name: String, color: Color, dashed: Boolean, thick: Boolean,
    values: List<Long?>, d: WealthChartData, sel: Int, onSel: (Int) -> Unit, showX: Boolean
) {
    val label = MaterialTheme.colorScheme.onSurfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurface
    val surface = MaterialTheme.colorScheme.surface
    val accent = MaterialTheme.colorScheme.primary
    val tm = rememberTextMeasurer()
    val small = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp)
    val n = d.n
    val last = d.last

    val v = values.getOrNull(sel)
    val prev = if (sel > 0) values.getOrNull(sel - 1) else null
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(18.dp).height(if (thick) 3.dp else 2.dp).background(color))
        Spacer(Modifier.width(6.dp))
        Text(name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
        Text(if (v != null) millionsText(v) else "—", fontWeight = FontWeight.Bold)
    }
    val dd = if (v != null && prev != null) v - prev else null
    Text(
        when {
            v == null -> "برای این " + (if (d.isDaily) "روز" else "ماه") + " عددی ثبت نشده"
            dd == null -> "ابتدای نمودار"
            dd == 0L -> "بدون تغییر نسبت به " + d.prevWord
            else -> (if (dd > 0) "+" else "−") + millionsText(abs(dd)) + " نسبت به " + d.prevWord
        },
        style = MaterialTheme.typography.labelSmall,
        color = when {
            dd == null || dd == 0L -> label
            dd > 0 -> IncomeColor
            else -> ExpenseColor
        }
    )

    val nums = values.filterNotNull()
    if (nums.isEmpty()) {
        Spacer(Modifier.height(8.dp))
        return
    }
    // محورِ مخصوص همین خط: از عددی گرد کمی پایین‌تر از کمترین، تا تغییرهای کوچک دیده شوند
    val minV = nums.minOrNull() ?: 0L
    val maxV = nums.maxOrNull() ?: 0L
    val span = (maxV - minV).coerceAtLeast(maxV / 10).coerceAtLeast(10_000_000L)
    val cands = listOf(1L, 2L, 5L, 10L, 20L, 25L, 50L, 100L, 200L, 250L, 500L, 1000L, 2000L, 5000L, 10000L).map { it * 10_000_000L }
    val step = cands.firstOrNull { it * 3 >= span * 1.2 } ?: cands.last()
    val lo = if (minV < 0L) Math.floorDiv(minV - span / 5, step) * step else ((minV - span / 5) / step).coerceAtLeast(0) * step
    var hi = ((maxV + span / 5 + step - 1) / step) * step
    if (hi <= lo) hi = lo + step
    val hiF = hi

    val h = if (showX) (if (d.isDaily) 140.dp else 172.dp) else 100.dp
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Canvas(
            Modifier.fillMaxWidth().height(h)
                .pointerInput(n, last) {
                    detectTapGestures { p ->
                        val left = 34.dp.toPx()
                        val right = size.width - 16.dp.toPx()
                        val sx = if (n > 1) (right - left) / (n - 1) else 0f
                        onSel(if (n > 1) ((p.x - left) / sx).roundToInt().coerceIn(0, last) else 0)
                    }
                }
                .pointerInput(n, last) {
                    detectHorizontalDragGestures(onHorizontalDrag = { change, _ ->
                        val left = 34.dp.toPx()
                        val right = size.width - 16.dp.toPx()
                        val sx = if (n > 1) (right - left) / (n - 1) else 0f
                        onSel(if (n > 1) ((change.position.x - left) / sx).roundToInt().coerceIn(0, last) else 0)
                        change.consume()
                    })
                }
        ) {
            val left = 34.dp.toPx()
            val right = size.width - 16.dp.toPx()
            val top = 22.dp.toPx()
            val bPad = if (showX) (if (d.isDaily) 22.dp else 52.dp) else 8.dp
            val bottom = size.height - bPad.toPx()
            fun y(x: Long) = bottom - ((x - lo).toFloat() / (hiF - lo).toFloat()) * (bottom - top)
            val stepX = if (n > 1) (right - left) / (n - 1) else 0f
            fun px(i: Int) = if (n > 1) left + i * stepX else (left + right) / 2f

            var g = lo
            while (g <= hiF) {
                val gy = y(g)
                drawLine(grid, Offset(left, gy), Offset(right, gy), strokeWidth = 1f)
                val t = tm.measure(mil(g), small.copy(color = label))
                drawText(t, topLeft = Offset(left - t.size.width - 4.dp.toPx(), gy - t.size.height / 2f))
                g += step
            }

            // سطح زیر خط فقط برای مجموع
            val firstNN = values.indexOfFirst { it != null }
            val lastNN = values.indexOfLast { it != null }
            if (thick && firstNN >= 0 && lastNN > firstNN) {
                val area = Path()
                area.moveTo(px(firstNN), bottom)
                for (i in firstNN..lastNN) {
                    val x = values[i]
                    if (x != null) area.lineTo(px(i), y(x))
                }
                area.lineTo(px(lastNN), bottom)
                area.close()
                drawPath(area, color.copy(alpha = 0.10f))
            }

            // خط (جای بدون عدد خالی می‌ماند)
            val path = Path()
            var open = false
            values.forEachIndexed { i, x ->
                if (x == null) {
                    open = false
                } else {
                    val o = Offset(px(i), y(x))
                    if (!open) { path.moveTo(o.x, o.y); open = true } else path.lineTo(o.x, o.y)
                }
            }
            drawPath(
                path, color,
                style = Stroke(
                    width = (if (thick) 3.dp else 2.dp).toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round,
                    pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(18f, 12f)) else null
                )
            )

            // خط عمودیِ روز یا ماه انتخاب‌شده
            val selV = values.getOrNull(sel)
            if (selV != null) {
                drawLine(
                    label.copy(alpha = 0.5f), Offset(px(sel), top), Offset(px(sel), bottom),
                    strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
                )
            }

            // نقطه‌های ابتدا و انتها و انتخاب کاربر
            for (i in listOf(firstNN, lastNN, sel).distinct()) {
                val x = values.getOrNull(i) ?: continue
                val o = Offset(px(i), y(x))
                if (i == sel) {
                    drawCircle(color, 3.dp.toPx(), o)
                } else {
                    drawCircle(surface, 2.dp.toPx(), o)
                    drawCircle(color, 2.dp.toPx(), o, style = Stroke(1.dp.toPx()))
                }
            }
            // اولویت با عدد انتخابی است. برچسب‌های نزدیک را حذف کن.
            val occupied = mutableListOf<ClosedFloatingPointRange<Float>>()
            val pad = 3.dp.toPx()
            for (i in listOf(sel, firstNN, lastNN).distinct()) {
                val x = values.getOrNull(i) ?: continue
                val t = tm.measure(mil(x), small.copy(color = ink, fontWeight = FontWeight.Bold))
                val w = t.size.width + 2 * pad
                val h = t.size.height + 2 * pad
                if (w > size.width - left) continue
                val start = (px(i) - w / 2).coerceIn(left, size.width - w)
                val end = start + w
                if (occupied.any { start < it.endInclusive + pad && end + pad > it.start }) continue
                occupied.add(start..end)
                val above = y(x) - h - 5.dp.toPx()
                val ty = if (above >= 0f) above else y(x) + 5.dp.toPx()
                drawRoundRect(surface, Offset(start, ty), androidx.compose.ui.geometry.Size(w, h),
                    androidx.compose.ui.geometry.CornerRadius(pad, pad))
                drawText(t, topLeft = Offset(start + pad, ty + pad))
            }

            // برچسب محور افقی (فقط زیر نمودار آخر)
            if (showX) {
                for (i in 0 until n) {
                    val lb = d.xLabels.getOrNull(i) ?: continue
                    val on = i == sel
                    val t = tm.measure(
                        lb, small.copy(color = if (on) accent else label, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal)
                    )
                    if (d.isDaily) {
                        drawText(t, topLeft = Offset((px(i) - t.size.width / 2f).coerceIn(0f, size.width - t.size.width), bottom + 6.dp.toPx()))
                    } else {
                        val pv = Offset(px(i), bottom + 8.dp.toPx())
                        rotate(degrees = -45f, pivot = pv) {
                            drawText(t, topLeft = Offset(pv.x - t.size.width, pv.y))
                        }
                    }
                }
            }
        }
    }
}
