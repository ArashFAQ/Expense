package com.arash.makharej

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private class NoteGroup(val name: String, val list: List<Tx>) {
    val sum = list.sumOf { it.eff }
}

/**
 * ریز یک دسته در صفحه‌ی خانه: زیرگروه‌ها (بر اساس توضیح تراکنش) با جمع و تعداد.
 * با لمس هر زیرگروه، همه‌ی تراکنش‌هایش زیرش باز می‌شود و با لمس هر تراکنش صفحه‌ی ویرایش باز می‌شود.
 */
@Composable
fun NoteGroups(items: List<Tx>, onEdit: (Tx) -> Unit) {
    var opened by remember { mutableStateOf(setOf<String>()) }
    val noNote = "بدون توضیح"
    val groups = items.groupBy { it.note.trim() }
        .map { (note, l) -> NoteGroup(note.ifEmpty { noNote }, l) }
        .sortedWith(compareBy<NoteGroup> { it.name == noNote }.thenByDescending { it.sum })
    val sub = MaterialTheme.colorScheme.onSurfaceVariant

    groups.forEach { g ->
        val open = g.name in opened
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { opened = if (open) opened - g.name else opened + g.name }
                .padding(start = 54.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(g.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    Fa.toFa(g.list.size.toString()) + " بار",
                    style = MaterialTheme.typography.labelSmall,
                    color = sub
                )
            }
            Text(Fa.toman(g.sum), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(4.dp))
            Icon(
                if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                contentDescription = null, tint = sub, modifier = Modifier.size(18.dp)
            )
        }
        if (open) {
            Column(
                Modifier.fillMaxWidth()
                    .padding(start = 54.dp, end = 4.dp, bottom = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f))
            ) {
                g.list.sortedByDescending { it.ts }.forEach { t ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onEdit(t) }.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(Fa.dayTitle(t.jDate) + "  ·  " + Fa.toFa(t.time), style = MaterialTheme.typography.bodySmall)
                            Text(
                                if (t.cash) "کیف نقد" else Banks.name(t.bank),
                                style = MaterialTheme.typography.labelSmall, color = sub
                            )
                        }
                        Text(Fa.toman(t.eff), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.width(8.dp))
                        Icon(Icons.Filled.Edit, contentDescription = "ویرایش", tint = sub, modifier = Modifier.size(14.dp))
                    }
                }
            }
        }
    }
}
