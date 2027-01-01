package com.arash.makharej

import org.junit.Assert.*
import org.junit.Test

class BankHistoryTest {
    private fun at(d: Int, hour: Int = 12) = JalaliCal.toMillis(1405, 8, d, hour, 0)
    private fun cash(d: Int, delta: Long, balance: Long? = null) = CashEvent(at(d), delta, balance)

    @Test fun sparseClosesRespectCorrectionsAndFutureCutoff() {
        val events = listOf(cash(1, 20), cash(2, 5, 100), cash(3, -10), CashEvent(at(3, 15), 10),
            cash(4, 0, 80), cash(5, 4), cash(6, 100))
        val rows = bankTimeline(Banks.BLU, events.reversed(), at(5))!!.changes
        assertEquals(listOf(14050802, 14050804, 14050805), rows.map { it.day })
        assertEquals(listOf(100L, 80L, 84L), rows.map { it.rial })
        assertNull(bankTimeline(Banks.BLU, listOf(cash(1, 10)), at(5)))
    }

    @Test fun mofidReversesOnlyBeforeFirstAnchor() {
        val events = listOf(cash(2, 40), cash(3, 5), cash(4, -20), cash(5, -10, 100),
            cash(6, 2), cash(7, 0, 99), cash(8, -4))
        val timeline = bankTimeline(Banks.MOFID, events, at(9))!!
        assertEquals(14050801, timeline.changes.first().day)
        assertEquals(14050805, timeline.firstKnown)
        assertEquals(listOf(85L, 125L, 130L, 110L, 100L, 102L, 99L, 95L), timeline.changes.map { it.rial })
    }

    @Test fun mofidIncludesOnlyLinkedTradesAndSkipsReturnedRequests() {
        val deposit = Tx(isExpense = true, amount = 40, balance = null, jDate = "", time = "",
            ym = 140508, ts = at(2), bank = Banks.BLU, reason = 3)
        val returned = deposit.copy(bank = Banks.MOFID, reason = 10)
        val buy = StockTrade(stockId = 1, kind = 0, qty = 1, total = 15, ts = at(3), jDate = "", fromMofid = true)
        val trades = listOf(buy, buy.copy(fromMofid = false), buy.copy(kind = 1, total = 5), buy.copy(kind = 3, total = 2))
        val events = bankEvents(Banks.MOFID, listOf(deposit, returned), trades)
        assertEquals(32L, events.sumOf { it.delta })
        assertEquals(-40L, bankEvents(Banks.BLU, listOf(deposit), trades).single().delta)
    }
}
