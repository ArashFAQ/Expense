package com.arash.makharej

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * یک واریز که برگشت خرید یا بازپرداخت دنگِ چند خرج است.
 *
 * واریز اصلی دست‌نخورده می‌ماند و با reason = 21 از جمع‌ها بیرون می‌رود. برای هر خرج یک ردیف فرعی
 * (dedupKey = split-<واریز>-<شماره>) ساخته می‌شود که به همان خرج وصل است؛ اگر از واریز چیزی بماند،
 * ردیف split-<واریز>-r یک واریز عادی است. موجودی بانک تغییر نمی‌کند (از مانده‌ی پیامک می‌آید).
 * با «حذف تقسیم» همه‌ی ردیف‌های فرعی پاک می‌شوند و واریز اصلی دوباره «در انتظار تأیید» است.
 */
object SplitLink {
    class Part(val expense: Tx, val rial: Long)

    fun isChild(t: Tx) = t.dedupKey?.startsWith("split-") == true

    /** شناسه‌ی واریز اصلی برای یک ردیف فرعی، وگرنه null */
    fun parentIdOf(t: Tx): Long? =
        if (isChild(t)) t.dedupKey?.removePrefix("split-")?.substringBefore('-')?.toLongOrNull() else null

    suspend fun apply(ctx: Context, deposit: Tx, parts: List<Part>, dang: Boolean) = withContext(Dispatchers.IO) {
        val dao = AppDb.get(ctx).tx()
        val sum = parts.sumOf { it.rial }
        if (deposit.isExpense || parts.isEmpty() || parts.any { it.rial <= 0 } || sum > deposit.amount) return@withContext
        dao.deleteByKeyPrefix("split-${deposit.id}-")
        val label = Fa.toman(deposit.amount)
        parts.forEachIndexed { i, p ->
            dao.insert(
                deposit.copy(
                    id = 0, amount = p.rial, balance = null, bank = Banks.MANUAL, raw = "",
                    note = (if (dang) "بازپرداخت دنگ" else "برگشت خرید") + " · بخشی از واریز " + label,
                    categoryId = null, reason = if (dang) 4 else 17, excluded = true, refundOf = p.expense.id,
                    shared = false, person = null, special = false, spread = 0, planId = null,
                    dedupKey = "split-${deposit.id}-$i"
                )
            )
            if (dang) dao.setShared(p.expense.id, true) // بازپرداخت آمد → خرج دنگی است
        }
        val rest = deposit.amount - sum
        if (rest > 0) {
            dao.insert(
                deposit.copy(
                    id = 0, amount = rest, balance = null, bank = Banks.MANUAL, raw = "",
                    note = "باقی‌مانده‌ی واریز " + label,
                    categoryId = null, reason = 0, excluded = false, refundOf = null,
                    shared = false, person = null, special = false, spread = 0, planId = null,
                    dedupKey = "split-${deposit.id}-r"
                )
            )
        }
        dao.setSplitParent(deposit.id)
        Notifier.cancel(ctx, deposit.id)
    }

    /** تقسیم را کامل برمی‌دارد: ردیف‌های فرعی پاک می‌شوند و واریز اصلی به حالت «در انتظار تأیید» برمی‌گردد */
    suspend fun undo(ctx: Context, parentId: Long) = withContext(Dispatchers.IO) {
        val dao = AppDb.get(ctx).tx()
        val kids = dao.byKeyPrefix("split-$parentId-")
        val kidIds = kids.map { it.id }.toSet()
        kids.filter { it.reason == 4 && it.refundOf != null }.forEach { k ->
            val exp = k.refundOf ?: return@forEach
            // آخرین بازپرداخت دنگ برداشته شد → خرج دیگر دنگی نیست
            if (dao.refundsOf(exp).none { it.id !in kidIds }) dao.setShared(exp, false)
        }
        dao.deleteByKeyPrefix("split-$parentId-")
        val p = dao.get(parentId)
        if (p != null && p.reason == 21) dao.clearRefund(parentId)
    }
}

/** مبلغ هر خرج را مشخص می‌کنی؛ مبلغ پیش‌فرض به ترتیب انتخاب پر می‌شود */
@Composable
fun SplitAllocDialog(deposit: Tx, chosen: List<Tx>, dang: Boolean, onDone: () -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val texts = remember {
        val l = mutableStateListOf<String>()
        var left = deposit.amount
        chosen.forEach { e ->
            val cap = (e.amount - e.refunded).coerceAtLeast(0L)
            val give = minOf(left, cap)
            left -= give
            l.add(if (give > 0) Money.tomanOf(give).toString() else "")
        }
        l
    }
    val rials = texts.map { (Fa.toEn(it).filter { c -> c.isDigit() }.toLongOrNull() ?: 0L) * 10 }
    val rest = deposit.amount - rials.sum()
    val ok = rials.all { it > 0 } && rest >= 0

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Fa.toman(deposit.amount) + (if (dang) " بازپرداخت " else " برگشت ") + Fa.toFa(chosen.size.toString()) + " خرج") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "سهم هر خرج را مشخص کن. مبلغ‌ها به ترتیب انتخاب پر شده‌اند و هر کدام را می‌توانی عوض کنی.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                chosen.forEachIndexed { i, e ->
                    Spacer(Modifier.height(10.dp))
                    Text(
                        (if (e.note.isNotBlank()) e.note + " · " else "") + Fa.dayTitle(e.jDate) + " · " + Fa.toman(e.amount),
                        fontWeight = FontWeight.SemiBold
                    )
                    OutlinedTextField(
                        value = texts[i],
                        onValueChange = { v -> texts[i] = Fa.toEn(v).filter { c -> c.isDigit() }.take(13) },
                        label = { Text("مبلغ") }, suffix = { Text("تومان") }, singleLine = true,
                        isError = rials[i] <= 0,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp)
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    when {
                        rest < 0 -> "مجموع مبلغ‌ها " + Fa.toman(-rest) + " از واریز بیشتر است"
                        rest == 0L -> "کل واریز تقسیم شد"
                        else -> "باقی‌مانده " + Fa.toman(rest) + " به‌عنوان واریز عادی (درآمد) ثبت می‌شود"
                    },
                    fontWeight = FontWeight.Bold,
                    color = if (rest < 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                )
            }
        },
        confirmButton = {
            Button(enabled = ok, onClick = {
                scope.launch {
                    SplitLink.apply(ctx, deposit, chosen.indices.map { SplitLink.Part(chosen[it], rials[it]) }, dang)
                    onDone()
                }
            }) { Text("تأیید") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("بازگشت") } }
    )
}
