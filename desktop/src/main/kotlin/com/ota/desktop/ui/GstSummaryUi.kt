package com.ota.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.ota.desktop.accounts.AccountsExport
import com.ota.desktop.accounts.GstGroup
import com.ota.desktop.accounts.GstPeriod
import com.ota.desktop.accounts.GstSummary
import com.ota.desktop.accounts.Paise
import com.ota.desktop.accounts.RLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * GST summary: per supplier and GST rate, the bills of a month, quarter or FY with taxable value,
 * GST and bill total, to tick off against the suppliers' GST filings. A row opens to its bills.
 */
@Composable
internal fun GstSummaryPanel(kinds: @Composable () -> Unit, onLink: (RLink) -> Unit, initial: GstPeriod = GstPeriod.default(), initialOpen: Set<Int> = emptySet()) {
    val app = LocalApp.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var period by remember { mutableStateOf(initial) }
    val summary by rememberLoad<GstSummary?>(null, period) { runCatching { app.accountReports.gstSummary(period.start, period.end) }.getOrNull() }
    val open = remember { mutableStateListOf<Int>().apply { addAll(initialOpen) } }
    fun export(ext: String) {
        val s = summary ?: return
        val file = chooseSaveFile("Export GST summary", "OTA GST summary ${period.label.substringBefore(" (")}.$ext".replace(Regex("[\\\\/:*?\"<>|]"), "-")) ?: return
        scope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    val tables = listOf(s.table(), s.billsTable())
                    when (ext) {
                        "pdf" -> AccountsExport.pdf(file, tables)
                        "csv" -> AccountsExport.csv(file, tables)
                        else -> AccountsExport.xlsx(file, tables)
                    }
                }
            }.onSuccess { toast("Saved ${it.name}"); openFile(it) }.onFailure { toast("Export failed: ${it.message}") }
        }
    }
    Panel(Modifier.fillMaxSize(), padding = PaddingValues(0.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            kinds()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChipRow { GstPeriod.Kind.entries.forEach { k -> Chip(k.label, period.kind == k) { period = period.withKind(k); open.clear() } } }
                IconButton(onClick = { period = period.previous(); open.clear() }) { Icon(Icons.Default.KeyboardArrowLeft, "Previous") }
                Text(period.label, Modifier.widthIn(min = 150.dp), style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                IconButton(onClick = { period = period.next(); open.clear() }) { Icon(Icons.Default.KeyboardArrowRight, "Next") }
                Box(Modifier.weight(1f))
                OutlinedButton(onClick = { export("xlsx") }) { IconText(Icons.Default.Share, "Excel") }
                OutlinedButton(onClick = { export("csv") }) { IconText(Icons.Default.Share, "CSV") }
                OutlinedButton(onClick = { export("pdf") }) { IconText(Icons.Default.Share, "PDF") }
            }
            summary?.let { s ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.table().subtitle, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (s.groups.isNotEmpty()) TextButton(onClick = {
                        if (open.size == s.groups.size) open.clear() else { open.clear(); open.addAll(s.groups.indices) }
                    }) { Text(if (open.size == s.groups.size) "Collapse all" else "Expand all") }
                }
            }
        }
        val s = summary
        if (s == null) { Empty("Loading…"); return@Panel }
        TableHeader(
            listOf(
                Col("Supplier / bill", 2.4f), Col("GST %", 0.6f), Col("Bills", 0.5f, TextAlign.End, 56.dp),
                Col("Taxable value (₹)", 1f, TextAlign.End, 130.dp), Col("GST (₹)", 1f, TextAlign.End, 118.dp), Col("Bill total (₹)", 1f, TextAlign.End, 130.dp)
            )
        )
        if (s.groups.isEmpty()) Empty("No bills dated in ${period.label}.")
        LazyColumn(Modifier.fillMaxSize()) {
            s.groups.forEachIndexed { i, g ->
                item(key = "g$i") {
                    val expanded = i in open
                    TableRow(expanded, { if (expanded) open.remove(i) else open.add(i) }) {
                        Row(Modifier.weight(2.4f), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (expanded) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowRight, null, Modifier.size(18.dp), tint = Brand.Muted)
                            Text(g.supplier, Modifier.padding(start = 4.dp), fontWeight = FontWeight.SemiBold, maxLines = 2, style = MaterialTheme.typography.bodyMedium)
                        }
                        Cell(GstSummary.rateText(g.rate), 0.6f, color = if (g.rate == null) Brand.Muted else Color.Unspecified)
                        amounts(g.bills.size.toString(), g.taxable.takeIf { g.rate != null }, g.gst.takeIf { g.rate != null }, g.total, bold = true)
                    }
                }
                if (i in open) items(g.bills, key = { "b$i-${it.id}" }) { b ->
                    Box(Modifier.background(Brand.SaffronTint.copy(alpha = 0.45f))) {
                        TableRow(false, { onLink(RLink.Bill(b.id)) }) {
                            Text(
                                "${b.date.dmy()}   Bill ${b.billNo}" + if (b.buyer.isNotBlank()) " · ${b.buyer}" else "",
                                Modifier.weight(2.4f).padding(start = 26.dp), maxLines = 1, style = MaterialTheme.typography.bodyMedium
                            )
                            Cell("", 0.6f)
                            amounts("", b.taxable, b.gst, b.total, bold = false)
                        }
                    }
                }
            }
            if (s.groups.isNotEmpty()) {
                val byRate = s.groups.groupBy { it.rate }.toSortedMap(nullsLast())
                if (byRate.size > 1) byRate.forEach { (rate, list) ->
                    item(key = "r$rate") { TotalRow(if (rate == null) "GST % not recorded" else "Total at ${GstSummary.rateText(rate)}", GstSummary.rateText(rate), list, rate != null) }
                }
                item(key = "total") { TotalRow("All suppliers", "", s.groups, true) }
            }
        }
    }
}

@Composable
private fun TotalRow(label: String, rate: String, groups: List<GstGroup>, known: Boolean) {
    Row(
        Modifier.fillMaxWidth().background(Color(0xFFF4EEE9)).padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically
    ) {
        Cell(label, 2.4f, bold = true)
        Cell(rate, 0.6f, bold = true)
        amounts(
            groups.sumOf { it.bills.size }.toString(),
            groups.sumOf { it.taxable }.takeIf { known }, groups.sumOf { it.gst }.takeIf { known }, groups.sumOf { it.total }, bold = true
        )
    }
    HorizontalDivider(color = Brand.Line)
}

@Composable
private fun RowScope.amounts(bills: String, taxable: Long?, gst: Long?, total: Long?, bold: Boolean) {
    fun text(p: Long?) = p?.let(Paise::format) ?: "—"
    Cell(bills, 0.5f, TextAlign.End, bold, width = 56.dp)
    Cell(text(taxable), 1f, TextAlign.End, bold, width = 130.dp)
    Cell(text(gst), 1f, TextAlign.End, bold, width = 118.dp)
    Cell(text(total), 1f, TextAlign.End, bold, width = 130.dp)
}
