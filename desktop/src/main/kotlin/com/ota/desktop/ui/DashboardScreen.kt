package com.ota.desktop.ui

import com.ota.desktop.Money
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.otaapplication.AdviceNumber
import com.example.otaapplication.data.PartyType
import com.example.otaapplication.data.PaymentStatus
import com.ota.desktop.dash.Analytics
import com.ota.desktop.dash.DashFilter
import com.ota.desktop.dash.Dashboard
import com.ota.desktop.dash.Home
import com.example.otaapplication.OrderNumber
import com.example.otaapplication.Units
import com.example.otaapplication.data.SearchText
import com.ota.desktop.export.XlsxExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.Month

enum class Range(val label: String) {
    D30("30 days"), D90("90 days"), M6("6 months"), M12("12 months"), FY("This FY"), ALL("All time"), CUSTOM("Custom");

    fun bounds(today: LocalDate = LocalDate.now()): Pair<LocalDate?, LocalDate?> = when (this) {
        D30 -> today.minusDays(29) to today
        D90 -> today.minusDays(89) to today
        M6 -> today.minusMonths(6).plusDays(1) to today
        M12 -> today.minusMonths(12).plusDays(1) to today
        // Indian financial year: 1 April to 31 March.
        FY -> LocalDate.of(if (today.monthValue >= 4) today.year else today.year - 1, Month.APRIL, 1) to today
        ALL, CUSTOM -> null to null
    }
}

/** Insights: every number and chart (moved off Home), with filters, plus the oldest dues and latest records. */
@Composable
fun DashboardScreen() {
    val app = LocalApp.current
    val toast = LocalToast.current
    val nav = LocalNav.current
    val scope = rememberCoroutineScope()
    var range by rememberSaveable { mutableStateOf(Range.M6) }
    var fromText by rememberSaveable { mutableStateOf("") }
    var toText by rememberSaveable { mutableStateOf("") }
    var buyer by rememberSaveable { mutableStateOf("") }
    var supplier by rememberSaveable { mutableStateOf("") }
    var staff by rememberSaveable { mutableStateOf<Int?>(null) }

    val (from, to) = if (range == Range.CUSTOM) parseDay(fromText) to parseDay(toText) else range.bounds()
    val filter = DashFilter(from, to, buyer.trim(), supplier.trim(), staff)
    var loading by remember { mutableStateOf(true) }
    val dash by rememberLoad<Dashboard?>(null, filter) {
        loading = true
        app.analytics.dashboard(filter).also { loading = false }
    }
    val staffCodes by rememberLoad(emptyList<Int>()) {
        app.analytics.staffCodes()
    }
    val status by app.engine.status.collectAsState()
    val home by rememberLoad<Home?>(null) { app.analytics.home() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        PageHeader("Insights", dash?.let { Dashboard.filterLabel(it.filter) } ?: "Loading…") {
            OutlinedButton(onClick = { nav.go(Section.ORDERS, Target.NewOrder) }) { IconText(Icons.Default.Add, "New order") }
            Spacer(Modifier.width(8.dp))
            Button(onClick = {
                val d = dash ?: return@Button
                val file = chooseSaveFile("Export insights", "OTA insights ${LocalDate.now()}.xlsx") ?: return@Button
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { XlsxExport.write(file, d.tables()) } }
                        .onSuccess { toast("Insights exported to ${it.name}"); openFile(it) }
                        .onFailure { toast("Export failed: ${it.message}") }
                }
            }) { IconText(Icons.Default.Share, "Export insights") }
        }

        // Filters
        Panel(Modifier.fillMaxWidth()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Range.entries.forEach { r ->
                    FilterChip(
                        selected = range == r, onClick = { range = r }, label = { Text(r.label) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Brand.Saffron, selectedLabelColor = androidx.compose.ui.graphics.Color.White)
                    )
                }
                Spacer(Modifier.weight(1f))
                if (buyer.isNotEmpty() || supplier.isNotEmpty() || staff != null || range != Range.M6) {
                    TextButton(onClick = { range = Range.M6; buyer = ""; supplier = ""; staff = null }) { Text("Reset filters") }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
                if (range == Range.CUSTOM) {
                    DateField(fromText, { fromText = it }, "From", Modifier.width(150.dp), optional = true)
                    DateField(toText, { toText = it }, "To", Modifier.width(150.dp), optional = true)
                }
                PartyField(PartyType.BUYER, buyer, { buyer = it }, "Buyer", Modifier.weight(1f))
                PartyField(PartyType.SUPPLIER, supplier, { supplier = it }, "Supplier", Modifier.weight(1f))
                Select("Staff", listOf<Int?>(null) + staffCodes, staff, { staff = it }, Modifier.width(150.dp).padding(top = 8.dp), text = { it?.let { c -> "Staff $c" } ?: "All staff" })
            }
        }
        Box(Modifier.fillMaxWidth().height(3.dp)) {
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), trackColor = Brand.SaffronSoft)
        }
        Spacer(Modifier.height(10.dp))

        val d = dash ?: return@Column
        val gap = Arrangement.spacedBy(14.dp)
        Row(horizontalArrangement = gap) {
            Kpi("Orders", "${d.orderCount}", "${d.itemCount} items · ${d.pendingBills} without bill", Brand.Saffron, Modifier.weight(1f))
            Kpi("Billed", moneyFull(d.billed), "${d.billCount} bills", Brand.Blue, Modifier.weight(1f))
            Kpi("Outstanding", moneyFull(d.outstanding), "${d.status.firstOrNull { it.status == PaymentStatus.UNPAID }?.count ?: 0} unpaid · ${d.status.firstOrNull { it.status == PaymentStatus.PARTLY_PAID }?.count ?: 0} part paid", Brand.Red, Modifier.weight(1f))
            Kpi("Paid", moneyFull(d.paid), "${d.adviceCount} payment advices", Brand.Green, Modifier.weight(1f))
            Kpi("Adjustments", moneyFull(d.cashDiscount + d.goodsReturn + d.rateDiff + d.claim + d.other), "CD + G.R. + R.D. + claims + others", Brand.Amber, Modifier.weight(1f))
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = gap) {
            Panel(Modifier.weight(1f), title = "Orders over time", actions = { Pill("by ${d.period.lowercase()}", Brand.Muted) }) {
                BarChart(d.ordersOverTime, Modifier.height(220.dp), tipFormat = { "${it.toInt()} orders" })
            }
            Panel(Modifier.weight(1f), title = "Payments over time", actions = { Pill("by ${d.period.lowercase()}", Brand.Muted) }) {
                LineChart(d.paymentsOverTime, Modifier.height(220.dp), color = Brand.Green, tipFormat = ::moneyFull)
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = gap) {
            Panel(Modifier.weight(1f), title = "Top buyers", actions = { Legend(Brand.Saffron) }) {
                HBars(d.topBuyers.map { HBar(it.name, it.billed, it.outstanding, Brand.Saffron, "") }, Modifier.height(IntrinsicSize.Min))
            }
            Panel(Modifier.weight(1f), title = "Top suppliers", actions = { Legend(Brand.Blue) }) {
                HBars(d.topSuppliers.map { HBar(it.name, it.billed, it.outstanding, Brand.Blue, "") })
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = gap, modifier = Modifier.height(IntrinsicSize.Min)) {
            Panel(Modifier.weight(1.1f).fillMaxHeight(), title = "Outstanding by age") {
                val colors = listOf(Brand.Green, Brand.Amber, androidx.compose.ui.graphics.Color(0xFFEF6C00), Brand.Red, Brand.Muted)
                HBars(d.ageing.mapIndexed { i, b -> HBar("${b.label} · ${b.count}", b.amount, null, colors[i.coerceAtMost(colors.lastIndex)]) })
            }
            Panel(Modifier.weight(1.2f).fillMaxHeight(), title = "Bills: paid vs unpaid") {
                Donut(
                    d.status.map { Slice(it.status.label, it.count.toDouble(), Brand.status(it.status), "${it.count} bills · ${shortMoney(it.billed)}" + if (it.balance > 0) " · due ${shortMoney(it.balance)}" else "") },
                    "${d.billCount}", "bills"
                )
            }
            Panel(Modifier.weight(1f).fillMaxHeight(), title = "CD, goods return, rate diff., claims, others") {
                val colors = listOf(Brand.Amber, Brand.Blue, androidx.compose.ui.graphics.Color(0xFF8E24AA), Brand.Red)
                HBars(d.adjustments.mapIndexed { i, p -> HBar(p.label, p.value, null, colors[i % colors.size]) })
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = gap, modifier = Modifier.height(IntrinsicSize.Min)) {
            Panel(Modifier.weight(1f).fillMaxHeight(), title = "Quantity per unit") {
                // Units can't share one scale (metres vs thans), so this is a table, not bars.
                TableHeader(listOf(Col("Unit", 1f), Col("Quantity", 1.4f, TextAlign.End)))
                if (d.qtyByUnit.isEmpty()) Empty("No quantities")
                d.qtyByUnit.forEachIndexed { i, p ->
                    TableRow(false, {}) {
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(8.dp).background(Brand.Series[i % Brand.Series.size], CircleShape))
                            Spacer(Modifier.width(8.dp))
                            Text(p.label, fontWeight = FontWeight.SemiBold)
                        }
                        Cell(Money.format(p.value).removeSuffix(".00"), 1.4f, TextAlign.End)
                    }
                }
            }
            Panel(Modifier.weight(1.3f).fillMaxHeight(), title = "Staff activity") {
                val cols = listOf(Col("Staff", 1f), Col("Orders", 1f, TextAlign.End), Col("Advices", 1f, TextAlign.End), Col("Paid", 1.6f, TextAlign.End))
                TableHeader(cols)
                if (d.staff.isEmpty()) Empty("No activity")
                d.staff.forEach { s ->
                    TableRow(false, {}) {
                        Cell("Staff ${s.code}", 1f, bold = true)
                        Cell("${s.orders}", 1f, TextAlign.End)
                        Cell("${s.advices}", 1f, TextAlign.End)
                        Cell(moneyFull(s.paid), 1.6f, TextAlign.End)
                    }
                }
            }
            Panel(Modifier.weight(1f).fillMaxHeight(), title = "Cloud storage") {
                val u = status.usage
                if (u == null) Empty("Not known yet. It's read on the next sync.")
                else {
                    Gauge(u.percent, u.warnPercent, "${"%.1f".format(u.usedMb)} of ${u.limitMb} MB", Modifier.fillMaxWidth().height(130.dp))
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Open bills stay in the cloud; settled ones leave 7 days after settling and live on this laptop.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        home?.let { h ->
            Spacer(Modifier.height(14.dp))
            Latest(h)
        }
        Spacer(Modifier.height(24.dp))
    }
}

/** Not filtered: the oldest dues and the newest orders and advices, each a click away. */
@Composable
private fun Latest(h: Home) {
    val nav = LocalNav.current
    val gap = Arrangement.spacedBy(14.dp)
    Panel(Modifier.fillMaxWidth(), title = "Oldest dues", actions = { TextButton(onClick = { nav.go(Section.BILLS) }) { Text("All bills") } }) {
        TableHeader(listOf(Col("Bill", 1f), Col("Date", 0.8f), Col("Parties", 2f), Col("Balance", 1f, TextAlign.End)))
        if (h.oldestDue.isEmpty()) Empty("No bills due")
        h.oldestDue.forEach { (b, buyer, supplier) ->
            TableRow(false, { nav.go(Section.BILLS, Target.Bill(b.id)) }) {
                Cell(b.billNo, 1f, bold = true)
                Cell(b.billDate.dmy().ifEmpty { "—" }, 0.8f)
                Cell2(SearchText.firstLine(buyer), SearchText.firstLine(supplier), 2f)
                Cell(rupees(b.balance), 1f, TextAlign.End, color = Brand.Red)
            }
        }
    }
    Spacer(Modifier.height(14.dp))
    Row(horizontalArrangement = gap, modifier = Modifier.height(IntrinsicSize.Min)) {
        Panel(Modifier.weight(1f).fillMaxHeight(), title = "Recent orders", actions = { TextButton(onClick = { nav.go(Section.ORDERS) }) { Text("All orders") } }) {
            TableHeader(listOf(Col("Order no", 1f), Col("Date", 0.8f), Col("Buyer / supplier", 2f), Col("Quantity", 1.1f, TextAlign.End)))
            if (h.recentOrders.isEmpty()) Empty("No orders yet")
            h.recentOrders.forEach { o ->
                TableRow(false, { nav.go(Section.ORDERS, Target.Order(o.id)) }) {
                    Cell(OrderNumber.display(o.orderNo), 1f, bold = true, color = if (OrderNumber.isPending(o.orderNo)) Brand.Amber else androidx.compose.ui.graphics.Color.Unspecified)
                    Cell(o.day.dmy().ifEmpty { o.data.date }, 0.8f)
                    Cell2(SearchText.firstLine(o.data.buyer), SearchText.firstLine(o.data.supplier), 2f)
                    Cell(Units.totals(o.data.items.map(Units::splitLegacy)).orEmpty(), 1.1f, TextAlign.End)
                }
            }
        }
        Panel(Modifier.weight(1f).fillMaxHeight(), title = "Recent payment advices", actions = { TextButton(onClick = { nav.go(Section.ADVICES) }) { Text("All advices") } }) {
            TableHeader(listOf(Col("Advice", 1f), Col("Date", 0.8f), Col("Buyer / supplier", 2f), Col("Paid", 1f, TextAlign.End)))
            if (h.recentAdvices.isEmpty()) Empty("No payment advices yet")
            h.recentAdvices.forEach { a ->
                TableRow(false, { nav.go(Section.ADVICES, Target.Advice(a.id)) }) {
                    Cell(AdviceNumber.display(a.adviceNo), 1f, bold = true)
                    Cell(a.payDate.dmy(), 0.8f)
                    Cell2(SearchText.firstLine(a.buyer), SearchText.firstLine(a.supplier), 2f)
                    Cell(moneyFull(a.paid), 1f, TextAlign.End, color = Brand.Green)
                }
            }
        }
    }
}

@Composable
private fun Legend(billed: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Dot(billed); Text("Billed", style = MaterialTheme.typography.labelSmall)
        Dot(Brand.Red.copy(alpha = 0.75f)); Text("Outstanding", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Normal)
    }
}
