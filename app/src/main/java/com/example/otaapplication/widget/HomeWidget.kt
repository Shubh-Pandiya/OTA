package com.example.otaapplication.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.example.otaapplication.MainActivity
import com.example.otaapplication.R
import com.example.otaapplication.data.BillQuery
import com.example.otaapplication.data.HomeStats
import com.example.otaapplication.data.LocalOrders
import com.example.otaapplication.data.OrderQuery
import com.example.otaapplication.data.PaymentRepository
import com.example.otaapplication.migration.AppMove
import com.example.otaapplication.reminders.Todo
import com.example.otaapplication.reminders.TodoLists
import com.example.otaapplication.reminders.TodoStore
import com.example.otaapplication.ui.Festival
import com.example.otaapplication.ui.Festivals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

data class WidgetTodo(val title: String, val time: String?, val overdue: Boolean)

/**
 * What the home-screen widget shows. Counts only, never amounts or party names, so nothing
 * sensitive sits on the home screen; every tap opens the app, behind app lock if it is on.
 */
data class WidgetData(
    /** Open to-dos and reminders for today, with ones left from earlier days first (marked overdue). */
    val todos: List<WidgetTodo>,
    val openTodos: Int,
    /** Orders waiting for a bill (Home's "waiting for a bill", the Orders "Pending" filter); null if unknown. */
    val notBilled: Int?,
    /** Bills with money due for over 90 days (Insights' "over 90 days"); null if unknown. */
    val overdueBills: Int?,
    /** "Holi in 2 days", or null when no festival is near. */
    val festival: String?
) {
    companion object {
        /** A festival further away than this isn't shown. */
        const val FESTIVAL_DAYS = 30L

        fun todos(all: List<Todo>, today: LocalDate, zone: ZoneId): List<WidgetTodo> =
            TodoLists.today(all, today, zone).filter { !it.done }.map { t ->
                WidgetTodo(t.title, t.minute?.let(TodoLists::timeLabel), TodoLists.carriedOver(t, today))
            }

        fun festival(all: List<Festival>, today: LocalDate): String? =
            all.firstOrNull { !it.end.isBefore(today) }
                ?.takeIf { it.daysAway(today) <= FESTIVAL_DAYS }
                ?.line(today)

        fun load(context: Context): WidgetData {
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            val todos = runCatching { todos(TodoStore.get(context).all(), today, zone) }.getOrDefault(emptyList())
            // A bridge build whose data moved to the new app has nothing current to count.
            val counts = !AppMove.isMovedOut(context)
            val notBilled = if (!counts) null else runCatching {
                LocalOrders.get(context).index.counts(OrderQuery()).pending
            }.getOrNull()
            val overdue = if (!counts) null else runCatching {
                PaymentRepository.get(context).bills(BillQuery()).count {
                    (it.bill.balance ?: 0.0) > 0.005 && HomeStats.ageIndex(it.bill.billDate, today) == HomeStats.OVER_90
                }
            }.getOrNull()
            return WidgetData(
                todos = todos.take(4),
                openTodos = todos.size,
                notBilled = notBilled,
                overdueBills = overdue,
                festival = festival(Festivals.all, Festivals.debugToday ?: today)
            )
        }
    }
}

class OtaWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        HomeWidget.scheduleMidnight(context)
        val start = HomeWidget.ticks.value
        val first = withContext(Dispatchers.IO) { WidgetData.load(context) }
        provideContent {
            // A placed widget keeps its session for a while, and updates then only recompose: reload on each refresh.
            val tick by HomeWidget.ticks.collectAsState()
            val data by produceState(first, tick) { if (tick != start) value = withContext(Dispatchers.IO) { WidgetData.load(context) } }
            if (LocalSize.current.height >= MEDIUM.height && LocalSize.current.width >= MEDIUM.width) MediumWidget(context, data)
            else SmallWidget(context, data)
        }
    }

    companion object {
        val SMALL = DpSize(150.dp, 100.dp)
        val MEDIUM = DpSize(250.dp, 180.dp)
    }
}

class OtaWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = OtaWidget()

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        HomeWidget.cancelMidnight(context)
    }
}

/** Wakes the widget just after midnight (and after a clock, time zone or reboot change) so it shows the new day. */
class WidgetClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val done = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try { HomeWidget.update(context.applicationContext) } finally { done.finish() }
        }
    }
}

/** Light theme only, like the app. */
private object WidgetColors {
    val surface = ColorProvider(Color(0xFFFFFFFF))
    val accent = ColorProvider(Color(0xFFFF6F00))
    val text = ColorProvider(Color(0xFF221A15))
    val muted = ColorProvider(Color(0xFF52443B))
    val chip = ColorProvider(Color(0xFFFFEFD2))
    val onChip = ColorProvider(Color(0xFF6B4300))
    val late = ColorProvider(Color(0xFFBA1A1A))
    val lateChip = ColorProvider(Color(0xFFFFE2DD))
}

private fun open(context: Context, target: String): Action =
    actionStartActivity(Intent(context, MainActivity::class.java).apply {
        // A distinct data URI per target keeps each shortcut's PendingIntent separate.
        data = Uri.parse("ota-widget://$target")
        putExtra(HomeWidget.EXTRA_OPEN, target)
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
    })

private fun plural(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"

// Glance rows and columns take at most 10 children, so the parts below are grouped.
@Composable
private fun Frame(context: Context, content: @Composable androidx.glance.layout.ColumnScope.() -> Unit) {
    Column(
        modifier = GlanceModifier.fillMaxSize().cornerRadius(20.dp).background(WidgetColors.surface)
            .padding(horizontal = 14.dp, vertical = 12.dp)
            .clickable(open(context, HomeWidget.OPEN_HOME))
    ) { content() }
}

// Approximate heights (dp) for fitting to-do rows into the space the launcher gives.
private const val ROW_DP = 22f
private const val MORE_DP = 15f
private const val SMALL_FIXED_DP = 66f
private const val MEDIUM_FIXED_DP = 138f
private const val SMALL_ACTIONS_DP = 40f
private const val SMALL_ACTIONS_MIN_DP = 170f

/** How many to-do rows fit in [height], leaving room for the "+N more" line when some don't fit. */
internal fun todoRows(heightDp: Float, fixedDp: Float, open: Int): Int {
    val space = heightDp - fixedDp
    val fit = (space / ROW_DP).toInt().coerceIn(1, 4)
    return if (open > fit) ((space - MORE_DP) / ROW_DP).toInt().coerceIn(1, 4) else fit
}

@Composable
private fun SmallWidget(context: Context, data: WidgetData) = Frame(context) {
    val height = LocalSize.current.height.value
    // A 2x2 cell is taller than the minimum: use the room for icon-only quick actions.
    val actions = height >= SMALL_ACTIONS_MIN_DP
    Header(data, festival = null)
    Spacer(GlanceModifier.height(6.dp))
    Todos(data, rows = todoRows(height, SMALL_FIXED_DP + if (actions) SMALL_ACTIONS_DP else 0f, data.openTodos), modifier = GlanceModifier.defaultWeight())
    CountsLine(context, data)
    if (actions) {
        Spacer(GlanceModifier.height(8.dp))
        QuickActions(context, labels = false)
    }
}

@Composable
private fun MediumWidget(context: Context, data: WidgetData) = Frame(context) {
    Header(data, festival = data.festival)
    Spacer(GlanceModifier.height(6.dp))
    Todos(data, rows = todoRows(LocalSize.current.height.value, MEDIUM_FIXED_DP, data.openTodos), modifier = GlanceModifier.defaultWeight())
    Spacer(GlanceModifier.height(4.dp))
    CountChips(context, data)
    Spacer(GlanceModifier.height(6.dp))
    QuickActions(context)
}

@Composable
private fun Header(data: WidgetData, festival: String?) {
    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Today", style = TextStyle(color = WidgetColors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold))
        if (data.openTodos > 0) {
            Spacer(GlanceModifier.width(6.dp))
            Text(
                "${data.openTodos}",
                style = TextStyle(color = WidgetColors.onChip, fontSize = 11.sp, fontWeight = FontWeight.Bold),
                modifier = GlanceModifier.cornerRadius(8.dp).background(WidgetColors.chip).padding(horizontal = 6.dp, vertical = 1.dp)
            )
        }
        Spacer(GlanceModifier.defaultWeight())
        if (festival != null) {
            Text(festival, style = TextStyle(color = WidgetColors.accent, fontSize = 12.sp, fontWeight = FontWeight.Medium), maxLines = 1)
        } else {
            Text("OTA", style = TextStyle(color = WidgetColors.accent, fontSize = 12.sp, fontWeight = FontWeight.Bold))
        }
    }
}

@Composable
private fun Todos(data: WidgetData, rows: Int, modifier: GlanceModifier) {
    Column(modifier = modifier.fillMaxWidth()) {
        if (data.todos.isEmpty()) {
            Text("Nothing due today", style = TextStyle(color = WidgetColors.muted, fontSize = 13.sp))
        }
        data.todos.take(rows).forEach { TodoRow(it) }
        val more = data.openTodos - minOf(rows, data.todos.size)
        if (more > 0) Text("+$more more", style = TextStyle(color = WidgetColors.muted, fontSize = 11.sp))
    }
}

@Composable
private fun TodoRow(todo: WidgetTodo) {
    Row(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(GlanceModifier.size(6.dp).cornerRadius(3.dp).background(if (todo.overdue) WidgetColors.late else WidgetColors.accent)) {}
        Spacer(GlanceModifier.width(8.dp))
        Text(todo.title, style = TextStyle(color = WidgetColors.text, fontSize = 13.sp), maxLines = 1, modifier = GlanceModifier.defaultWeight())
        if (todo.overdue) {
            Spacer(GlanceModifier.width(6.dp))
            Text(
                "Overdue",
                style = TextStyle(color = WidgetColors.late, fontSize = 10.sp, fontWeight = FontWeight.Medium),
                modifier = GlanceModifier.cornerRadius(6.dp).background(WidgetColors.lateChip).padding(horizontal = 5.dp, vertical = 1.dp)
            )
        } else if (todo.time != null) {
            Spacer(GlanceModifier.width(6.dp))
            Text(todo.time, style = TextStyle(color = WidgetColors.muted, fontSize = 11.sp), maxLines = 1)
        }
    }
}

/** Small size: both counts on one line, each opening its own list. */
@Composable
private fun CountsLine(context: Context, data: WidgetData) {
    if (data.notBilled == null && data.overdueBills == null) return
    val style = TextStyle(color = WidgetColors.onChip, fontSize = 11.sp, fontWeight = FontWeight.Medium)
    Row(modifier = GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        data.notBilled?.let {
            Text("$it not billed", style = style, maxLines = 1, modifier = GlanceModifier.clickable(open(context, HomeWidget.OPEN_NOT_BILLED)))
        }
        if (data.notBilled != null && data.overdueBills != null) Text("  ·  ", style = TextStyle(color = WidgetColors.muted, fontSize = 11.sp))
        data.overdueBills?.let {
            Text("$it overdue", style = style.copy(color = if (it > 0) WidgetColors.late else WidgetColors.onChip), maxLines = 1,
                modifier = GlanceModifier.clickable(open(context, HomeWidget.OPEN_OVERDUE)))
        }
    }
}

@Composable
private fun CountChips(context: Context, data: WidgetData) {
    if (data.notBilled == null && data.overdueBills == null) return
    Row(modifier = GlanceModifier.fillMaxWidth()) {
        data.notBilled?.let {
            CountChip(plural(it, "order not billed", "orders not billed"), late = false, action = open(context, HomeWidget.OPEN_NOT_BILLED),
                modifier = GlanceModifier.defaultWeight())
        }
        if (data.notBilled != null && data.overdueBills != null) Spacer(GlanceModifier.width(6.dp))
        data.overdueBills?.let {
            CountChip(plural(it, "bill overdue", "bills overdue"), late = it > 0, action = open(context, HomeWidget.OPEN_OVERDUE),
                modifier = GlanceModifier.defaultWeight())
        }
    }
}

@Composable
private fun CountChip(label: String, late: Boolean, action: Action, modifier: GlanceModifier) {
    Text(
        label,
        style = TextStyle(color = if (late) WidgetColors.late else WidgetColors.onChip, fontSize = 12.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
        maxLines = 1,
        modifier = modifier.cornerRadius(10.dp).background(if (late) WidgetColors.lateChip else WidgetColors.chip)
            .padding(horizontal = 8.dp, vertical = 5.dp).clickable(action)
    )
}

@Composable
private fun QuickActions(context: Context, labels: Boolean = true) {
    Row(modifier = GlanceModifier.fillMaxWidth()) {
        QuickAction(context, R.drawable.ic_w_order, "New order", HomeWidget.OPEN_NEW_ORDER, labels)
        QuickAction(context, R.drawable.ic_w_bill, "Add bill", HomeWidget.OPEN_ADD_BILL, labels)
        QuickAction(context, R.drawable.ic_w_scan, "Scan bill", HomeWidget.OPEN_SCAN_BILL, labels)
        QuickAction(context, R.drawable.ic_w_advice, "Advice", HomeWidget.OPEN_NEW_ADVICE, labels)
    }
}

@Composable
private fun androidx.glance.layout.RowScope.QuickAction(context: Context, icon: Int, label: String, target: String, showLabel: Boolean) {
    Column(
        modifier = GlanceModifier.defaultWeight().cornerRadius(12.dp).clickable(open(context, target)),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = GlanceModifier.size(32.dp).cornerRadius(16.dp).background(WidgetColors.chip),
            contentAlignment = Alignment.Center
        ) {
            Image(ImageProvider(icon), contentDescription = label, modifier = GlanceModifier.size(20.dp), colorFilter = ColorFilter.tint(WidgetColors.accent))
        }
        if (showLabel) {
            Spacer(GlanceModifier.height(2.dp))
            Text(label, style = TextStyle(color = WidgetColors.muted, fontSize = 10.sp, textAlign = TextAlign.Center), maxLines = 1)
        }
    }
}

/**
 * Keeps the widget current without polling: refreshed shortly after to-dos, orders or bills change
 * (bursts coalesce into one update), after each sync, and just after midnight by an alarm.
 * Does nothing while no widget is placed.
 */
object HomeWidget {
    const val EXTRA_OPEN = "com.ota.business.widget.OPEN"
    const val OPEN_HOME = "home"
    const val OPEN_NEW_ORDER = "new_order"
    const val OPEN_ADD_BILL = "add_bill"
    const val OPEN_SCAN_BILL = "scan_bill"
    const val OPEN_NEW_ADVICE = "new_advice"
    const val OPEN_NOT_BILLED = "orders_not_billed"
    const val OPEN_OVERDUE = "bills_overdue"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pending: Job? = null
    private val _ticks = MutableStateFlow(0)
    internal val ticks: StateFlow<Int> = _ticks.asStateFlow()

    fun refresh(context: Context) {
        val app = context.applicationContext
        synchronized(this) {
            pending?.cancel()
            pending = scope.launch {
                delay(800)
                runCatching { update(app) }
            }
        }
    }

    /** Redraws every placed widget now; with none placed, just stops the midnight alarm. */
    suspend fun update(context: Context) {
        if (GlanceAppWidgetManager(context).getGlanceIds(OtaWidget::class.java).isEmpty()) {
            cancelMidnight(context)
            return
        }
        _ticks.update { it + 1 }
        OtaWidget().updateAll(context)
        scheduleMidnight(context)
    }

    private fun clockIntent(context: Context) = PendingIntent.getBroadcast(
        context, 0, Intent(context, WidgetClockReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** One inexact alarm a minute after the next midnight (no exact-alarm permission needed). */
    fun scheduleMidnight(context: Context) {
        val zone = ZoneId.systemDefault()
        val at = LocalDate.now(zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() + 60_000
        context.getSystemService(AlarmManager::class.java)?.set(AlarmManager.RTC, at, clockIntent(context))
    }

    fun cancelMidnight(context: Context) {
        context.getSystemService(AlarmManager::class.java)?.cancel(clockIntent(context))
    }
}
