package com.example.otaapplication

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import com.example.otaapplication.ui.icons.*
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.otaapplication.data.AdviceSummary
import com.example.otaapplication.data.BillListItem
import com.example.otaapplication.data.BillQuery
import com.example.otaapplication.data.OrderQuery
import com.example.otaapplication.data.OrderSummary
import com.example.otaapplication.data.Party
import com.example.otaapplication.data.CatalogRepository
import com.example.otaapplication.data.PartyBook
import com.example.otaapplication.data.PartyType
import com.example.otaapplication.data.PaymentHabits
import com.example.otaapplication.data.PaymentStatus
import com.example.otaapplication.data.SearchText
import com.example.otaapplication.ui.rememberPartyTabScroll
import com.example.otaapplication.ui.theme.BillPendingContainer
import com.example.otaapplication.ui.theme.BillReceivedContainer
import com.example.otaapplication.ui.theme.OnBillPendingContainer
import com.example.otaapplication.ui.theme.OnBillReceivedContainer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The book of one party plus what the cards need to open each record. */
private class PartyData(
    val book: PartyBook.Book,
    val orders: Map<String, OrderSummary>,
    val advices: Map<String, AdviceSummary>,
    /** Buyers only: how they usually pay, from the bills on this phone. */
    val habits: PaymentHabits.Habits? = null
)

/**
 * A buyer's or supplier's orders, bills and payment advices with what is still due. Bills and
 * advices open over this screen (Back returns here); orders open in Order history.
 */
@Composable
fun PartyDetailScreen(
    party: Party,
    deps: PaymentDeps,
    catalog: CatalogRepository,
    remoteChanges: Int,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onOpenOrder: (OrderSummary) -> Unit,
    selectedTab: PartyBook.Tab? = null,
    onTabChange: (PartyBook.Tab) -> Unit = {}
) {
    val unmatched = PartyBook.isUnmatched(party)
    var openOnly by rememberSaveable(party.id) { mutableStateOf(false) }
    var counterparty by rememberSaveable(party.id) { mutableStateOf<String?>(null) }
    var pages by remember { mutableStateOf<List<PaymentPage>>(emptyList()) }
    var version by remember { mutableIntStateOf(0) }
    val data by produceState<PartyData?>(null, party, version, remoteChanges) {
        value = withContext(Dispatchers.IO) {
            val orders = deps.orders.search(OrderQuery())
            val links = deps.orders.liveBillIdsByOrder()
            val bills = deps.payments.bills(BillQuery())
            val advices = deps.payments.search("")
            val book = PartyBook.build(
                party.type, party.name.takeUnless { unmatched },
                orders.map { PartyBook.Order(it.id, it.offerNo, it.date, SearchText.dayKey(it.date), it.buyer, it.supplier, it.billNos, links[it.id].orEmpty()) },
                bills.map { PartyBook.BillItem(it.bill) },
                advices.map { PartyBook.Advice(it.id, it.adviceNo, it.payDate, it.buyer, it.supplier, it.paid, it.billNos) },
                PartyType.entries.associateWith { type -> catalog.list(type).map { it.name } }
            )
            val habits = if (unmatched || party.type != PartyType.BUYER) null else {
                val own = book.bills.map { it.bill }
                PaymentHabits.of(own, deps.payments.settlements(own.map { it.id }))
            }
            PartyData(book, orders.associateBy { it.id }, advices.associateBy { it.id }, habits)
        }
    }
    BackHandler(enabled = pages.isEmpty()) { onBack() }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            PartyHeader(party, onBack, onEdit.takeUnless { unmatched }) {
                if (!unmatched && party.type == PartyType.BUYER) {
                    data?.book?.takeIf { it.type == party.type && it.name == party.name && !it.unmatched }
                        ?.let { StatementAction(it, counterparty, deps.payments) }
                }
            }
            AnimatedContent(
                targetState = data,
                transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(120)) },
                contentKey = { it == null },
                label = "partyBook"
            ) { loaded ->
                if (loaded == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else {
                    PartyBookList(
                        data = loaded,
                        openOnly = openOnly,
                        onOpenOnlyChange = { openOnly = it },
                        counterparty = counterparty,
                        onCounterpartyChange = { counterparty = it },
                        selectedTab = selectedTab,
                        onTabChange = onTabChange,
                        onOpenOrder = { id -> loaded.orders[id]?.let(onOpenOrder) },
                        onOpenBill = { pages = listOf(PaymentPage.BillView(it)) },
                        onOpenAdvice = { pages = listOf(PaymentPage.AdviceView(it)) }
                    )
                }
            }
        }
        PaymentPages(stack = pages, onStackChange = { pages = it }, deps = deps, version = version + remoteChanges, onChanged = { version++ })
    }
}

@Composable
private fun PartyHeader(party: Party, onBack: () -> Unit, onEdit: (() -> Unit)?, actions: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to ${party.type.pluralLabel.lowercase()}") }
        Box(
            modifier = Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) { Icon(party.type.icon(), contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(22.dp)) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(party.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val place = listOf(party.city, party.phone).filter { it.isNotBlank() }.joinToString(" · ")
            Text(
                if (place.isBlank()) party.type.label else "${party.type.label} · $place",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        actions()
        if (onEdit != null) {
            IconButton(onClick = onEdit) { Icon(Icons.Default.Edit, contentDescription = "Edit ${party.type.label.lowercase()}") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PartyBookList(
    data: PartyData,
    openOnly: Boolean,
    onOpenOnlyChange: (Boolean) -> Unit,
    counterparty: String?,
    onCounterpartyChange: (String?) -> Unit,
    selectedTab: PartyBook.Tab?,
    onTabChange: (PartyBook.Tab) -> Unit,
    onOpenOrder: (String) -> Unit,
    onOpenBill: (String) -> Unit,
    onOpenAdvice: (String) -> Unit
) {
    val whole = data.book
    val focus = remember(whole, counterparty) { whole.view(openOnly = false, counterparty = counterparty) }
    val tabs = PartyBook.Tab.entries
    var activeTab by rememberSaveable { mutableStateOf(selectedTab ?: whole.defaultTab) }
    val tabsIndex = 1
    val bottomPadding = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 24.dp
    val scroll = rememberPartyTabScroll(activeTab, bottomPadding)
    val extraBottom = with(LocalDensity.current) { scroll.extraBottom.toDp() }
    val shown = remember(focus, activeTab, openOnly) { focus.forTab(activeTab, openOnly) }
    LaunchedEffect(activeTab) { onTabChange(activeTab) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = scroll.list,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = bottomPadding + extraBottom),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "summary") {
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (whole.unmatched) Text("No unique catalog match. Open a record to review the name entered.")
                SummaryCard(focus)
                data.habits?.let { HabitsCard(it) }
                PartyFilters(whole, openOnly, onOpenOnlyChange, counterparty, onCounterpartyChange)
            }
        }
        stickyHeader(key = "tabs") {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
                tabs.forEachIndexed { index, tab ->
                    val count = remember(focus, tab, openOnly) { focus.count(tab, openOnly) }
                    SegmentedButton(
                        selected = activeTab == tab,
                        onClick = {
                            if (activeTab != tab) {
                                scroll.onTabClick(tab, tabsIndex)
                                activeTab = tab
                            }
                        },
                        shape = SegmentedButtonDefaults.itemShape(index, tabs.size),
                        icon = {}
                    ) {
                        Text("${tab.label} $count", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        partyRecords(activeTab, data, shown, openOnly, onOpenOrder, onOpenBill, onOpenAdvice)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PartyFilters(
    whole: PartyBook.Book,
    openOnly: Boolean,
    onOpenOnlyChange: (Boolean) -> Unit,
    counterparty: String?,
    onCounterpartyChange: (String?) -> Unit
) {
    val otherLabel = if (whole.type == PartyType.BUYER) "suppliers" else "buyers"
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(true to "Open only", false to "All").forEachIndexed { i, (value, label) ->
                SegmentedButton(
                    selected = openOnly == value,
                    onClick = { onOpenOnlyChange(value) },
                    shape = SegmentedButtonDefaults.itemShape(i, 2)
                ) { Text(label) }
            }
        }
        if (whole.counterparties.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item(key = "all") {
                    FilterChip(selected = counterparty == null, onClick = { onCounterpartyChange(null) }, label = { Text("All $otherLabel") })
                }
                items(whole.counterparties, key = { it.key }) { c ->
                    FilterChip(
                        selected = counterparty == c.key,
                        onClick = { onCounterpartyChange(if (counterparty == c.key) null else c.key) },
                        label = {
                            Text(
                                if (c.outstanding > 0) "${c.name} · ${rupees(c.outstanding)}" else c.name,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 240.dp)
                            )
                        }
                    )
                }
            }
        }
    }
}

private fun LazyListScope.partyRecords(
    tab: PartyBook.Tab,
    data: PartyData,
    shown: PartyBook.Book,
    openOnly: Boolean,
    onOpenOrder: (String) -> Unit,
    onOpenBill: (String) -> Unit,
    onOpenAdvice: (String) -> Unit
) {
    if (shown.count(tab, false) == 0) item(key = "empty") {
        Text(tab.emptyMessage(openOnly), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
    }
    items(shown.bills, key = { "b" + it.bill.id }) { entry ->
        val item = BillListItem(entry.bill, entry.item.buyer, entry.item.supplier)
        BillCard(item, onClick = { onOpenBill(entry.bill.id) }, modifier = Modifier.animateItem())
    }
    items(shown.orders, key = { "o" + it.order.id }) { entry ->
        val partyLabel = shown.partyLabel(entry.order.buyer, entry.order.supplier, entry.other)
        OrderRow(entry, partyLabel, onClick = { onOpenOrder(entry.order.id) }, modifier = Modifier.animateItem())
    }
    items(shown.advices, key = { "a" + it.advice.id }) { entry ->
        data.advices[entry.advice.id]?.let { AdviceCard(it, onClick = { onOpenAdvice(entry.advice.id) }, modifier = Modifier.animateItem()) }
    }
    item(key = "note") {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
            Text(
                "Open items are always here. Older settled records are on the desktop.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SummaryCard(book: PartyBook.Book) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.18f))
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Column {
                Text("Total outstanding", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(rupees(book.outstanding), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                if (book.noAmountBills > 0) {
                    Text(
                        "${book.noAmountBills} bill${if (book.noAmountBills == 1) "" else "s"} without an amount not counted",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Stat("Open bills", book.openBills.toString(), Modifier.weight(1f))
                Stat("Partly paid", book.partlyPaidBills.toString(), Modifier.weight(1f))
                Stat("Not billed", book.unbilledOrders.toString(), Modifier.weight(1f))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Stat("Billed", rupees(book.billed), Modifier.weight(1f))
                Stat("Advised paid", rupees(book.received), Modifier.weight(1f))
            }
        }
    }
}

/** Typical days to pay and the oldest open bill, with a gentle flag for slow payers. */
@Composable
private fun HabitsCard(habits: PaymentHabits.Habits) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Schedule, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Payment habits", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                if (habits.slow) {
                    Pill("Slow payer", Icons.Default.Timelapse, BillPendingContainer, OnBillPendingContainer)
                }
            }
            if (habits.isEmpty) {
                Text("No settled or open bills with an amount yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HabitStat(
                        "Usually pays in",
                        habits.medianDays?.let(PaymentHabits::days) ?: "—",
                        if (habits.basedOn == 0) "No bill settled in the last 12 months"
                        else "Median of ${habits.basedOn} bill${if (habits.basedOn == 1) "" else "s"}, last 12 months",
                        (habits.medianDays ?: 0) > PaymentHabits.SLOW_MEDIAN_DAYS,
                        Modifier.weight(1f)
                    )
                    HabitStat(
                        "Oldest open bill",
                        habits.oldestOpenDays?.let(PaymentHabits::days) ?: "None",
                        habits.oldestOpenBillNo?.let { "Bill $it" } ?: "All bills paid",
                        (habits.oldestOpenDays ?: 0) > PaymentHabits.SLOW_OPEN_DAYS,
                        Modifier.weight(1f)
                    )
                }
            }
            Text(
                "Days from bill date to full payment, based on records on this phone.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun HabitStat(label: String, value: String, note: String, warn: Boolean, modifier: Modifier) {
    Column(
        modifier.clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerLowest).padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        Text(
            value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1,
            color = if (warn) OnBillPendingContainer else MaterialTheme.colorScheme.onSurface
        )
        Text(note, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Stat(label: String, value: String, modifier: Modifier) {
    Column(
        modifier.clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surfaceContainerLowest).padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
private fun OrderRow(entry: PartyBook.OrderEntry, partyLabel: String, onClick: () -> Unit, modifier: Modifier) {
    val order = entry.order
    Surface(
        modifier = modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).clickable(onClick = onClick),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Order ${OrderNumber.display(order.orderNo)}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                OrderStatePill(entry.state)
            }
            Text(partyLabel.ifEmpty { "—" }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val bills = if (order.billNos.isEmpty()) "" else "Bill " + order.billNos.joinToString(", ")
            val due = entry.bills.mapNotNull { it.balance }.filter { it > 0 }.sum()
            Text(
                listOf(order.date, bills, if (due > 0) "Due ${rupees(due)}" else "").filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun OrderStatePill(state: PartyBook.OrderState) {
    when (state) {
        PartyBook.OrderState.BILL_DUE -> PaymentStatusPill(PaymentStatus.UNPAID, label = state.label)
        PartyBook.OrderState.PARTLY_PAID -> PaymentStatusPill(PaymentStatus.PARTLY_PAID)
        PartyBook.OrderState.PAID -> PaymentStatusPill(PaymentStatus.PAID)
        PartyBook.OrderState.UNBILLED -> Pill(state.label, Icons.Default.Description, MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
        PartyBook.OrderState.BILLED -> Pill(state.label, Icons.Default.Done, BillReceivedContainer.copy(alpha = 0.6f), OnBillReceivedContainer)
    }
}

@Composable
private fun Pill(text: String, icon: ImageVector, bg: Color, fg: Color) {
    Row(
        modifier = Modifier.clip(CircleShape).background(bg).padding(start = 6.dp, end = 8.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(14.dp), tint = fg)
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = fg)
    }
}
