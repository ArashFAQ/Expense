package com.arash.makharej

import android.content.Context
import androidx.room.*
import java.util.TreeMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Sparse end-of-day balances. The compound primary key supports range and carry queries. */
@Entity(primaryKeys = ["bank", "day"])
data class BankClose(val bank: String, val day: Int, val rial: Long)

@Dao
interface BankCloseDao {
    @Query("SELECT * FROM BankClose WHERE bank = :bank ORDER BY day")
    suspend fun all(bank: String): List<BankClose>

    @Query("SELECT * FROM BankClose WHERE bank = :bank AND day BETWEEN :start AND :end ORDER BY day")
    suspend fun range(bank: String, start: Int, end: Int): List<BankClose>

    @Query("SELECT rial FROM BankClose WHERE bank = :bank AND day < :start ORDER BY day DESC LIMIT 1")
    suspend fun prior(bank: String, start: Int): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(rows: List<BankClose>)

    @Delete
    suspend fun remove(rows: List<BankClose>)
}

internal fun bankDay(ts: Long): Int {
    val j = Jalali.fromMillis(ts)
    return j[0] * 10000 + j[1] * 100 + j[2]
}

internal data class CashEvent(val at: Long, val delta: Long, val balance: Long? = null)
internal data class BankTimeline(val changes: List<BankClose>, val firstKnown: Int)

internal fun bankEvents(bank: String, txs: List<Tx>, trades: List<StockTrade>): List<CashEvent> {
    val events = ArrayList<CashEvent>()
    val mofid = bank == Banks.MOFID
    for (t in txs) {
        val own = t.bank == bank
        if (!own && !(mofid && t.reason == 3)) continue
        val delta = when {
            mofid && t.reason == 3 -> t.amount
            mofid && t.isExpense && t.reason == 10 -> 0L
            t.isExpense -> -t.amount
            else -> t.amount
        }
        events.add(CashEvent(t.ts, delta, if (own) t.balance else null))
    }
    if (mofid) for (trade in trades) {
        if (trade.fromMofid) events.add(CashEvent(trade.ts, Stocks.mofidDelta(listOf(trade), Long.MIN_VALUE)))
    }
    return events
}

// An anchor already includes the movements at its timestamp. Reverse only the
// unanchored prefix, then apply later corrections in chronological order.
internal fun bankTimeline(bank: String, events: List<CashEvent>, now: Long): BankTimeline? {
    val sorted = events.filter { it.at <= now }.sortedBy { it.at }
    val first = sorted.firstOrNull { it.balance != null } ?: return null
    val known = bankDay(first.at)
    val byDay = TreeMap<Int, Long>()
    var amount = requireNotNull(first.balance)
    if (bank == Banks.MOFID && known > 14050801) {
        val start = JalaliCal.toMillis(1405, 8, 1, 0, 0)
        val prefix = sorted.filter { it.at >= start && it.at <= first.at }
        amount -= prefix.sumOf { it.delta }
        byDay[14050801] = amount
        for (e in prefix) {
            amount += e.delta
            byDay[bankDay(e.at)] = amount
        }
    }
    byDay[known] = amount
    var anchor = first.at
    for (e in sorted) {
        if (e.at <= anchor) continue
        if (e.balance != null) {
            anchor = e.at
            amount = e.balance
        } else amount += e.delta
        byDay[bankDay(e.at)] = amount
    }
    val rows = ArrayList<BankClose>()
    for ((day, value) in byDay) {
        if (rows.lastOrNull()?.rial != value) rows.add(BankClose(bank, day, value))
    }
    return BankTimeline(rows, known)
}

internal data class HistoryBounds(val start: Int, val known: Int, val today: Int)

internal suspend fun syncBank(ctx: Context, db: AppDb, bank: String, events: List<CashEvent>): HistoryBounds? =
    withContext(Dispatchers.Default) {
        val now = System.currentTimeMillis()
        val prefix = "bankAnchor:$bank:"
        val prefs = ctx.getSharedPreferences("app", Context.MODE_PRIVATE).all
        val anchors = prefs.mapNotNull { (k, v) ->
            if (!k.startsWith(prefix) || v !is Long) return@mapNotNull null
            val at = k.removePrefix(prefix).toLongOrNull() ?: return@mapNotNull null
            CashEvent(at, 0L, v)
        }.toMutableList()
        Wealth.manual(ctx, bank)?.let { (value, at) -> anchors.add(CashEvent(at, 0L, value)) }
        // Clearing a correction returns to the SMS ledger from that point on.
        val resetPrefix = "bankReset:$bank:"
        for (key in prefs.keys) {
            if (!key.startsWith(resetPrefix)) continue
            val at = key.removePrefix(resetPrefix).toLongOrNull() ?: continue
            val sms = events.filter { it.at <= at && it.balance != null }.maxByOrNull { it.at } ?: continue
            val balance = requireNotNull(sms.balance) + events.filter { it.at > sms.at && it.at <= at }.sumOf { it.delta }
            anchors.add(CashEvent(at, 0L, balance))
        }
        val timeline = bankTimeline(bank, events + anchors, now)
        val rows = timeline?.changes.orEmpty()
        // Reconcile on opening, including backdated edits, deletions and restored backups.
        db.withTransaction {
            val dao = db.closes()
            val old = dao.all(bank).associateBy { it.day }.toMutableMap()
            val changed = rows.filter { old.remove(it.day) != it }
            if (old.isNotEmpty()) dao.remove(old.values.toList())
            if (changed.isNotEmpty()) dao.save(changed)
        }
        timeline?.let { HistoryBounds(rows.first().day, it.firstKnown, bankDay(now)) }
    }
