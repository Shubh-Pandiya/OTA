package com.example.otaapplication.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ColumnScope
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.example.otaapplication.MainActivity
import com.example.otaapplication.R
import com.example.otaapplication.data.BillQuery
import com.example.otaapplication.data.DataSet
import com.example.otaapplication.data.LocalOrders
import com.example.otaapplication.data.OrderQuery
import com.example.otaapplication.data.PaymentRepository
import com.example.otaapplication.data.isOverdueBill
import com.example.otaapplication.migration.AppMove
import com.example.otaapplication.reminders.Reminders
import com.example.otaapplication.reminders.Todo
import com.example.otaapplication.reminders.TodoLists
import com.example.otaapplication.reminders.TodoStore
import com.example.otaapplication.security.AppLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

internal data class WidgetTodo(val id: Long, val title: String, val time: String?, val overdue: Boolean)

internal fun widgetTodos(all: List<Todo>, today: LocalDate, zone: ZoneId): List<WidgetTodo> =
    TodoLists.today(all, today, zone).filterNot(Todo::done).map {
        WidgetTodo(it.id, moneyInTitle.replace(it.title, "[amount]"), it.minute?.let(TodoLists::timeLabel), TodoLists.carriedOver(it, today))
    }

private val moneyInTitle = Regex(
    """(?i)(?:[₹$€£]|\b(?:INR|USD|EUR|GBP|Rs\.?))\s*[\d,.]+|[\d,.]+\s*(?:[₹$€£]|\b(?:INR|USD|EUR|GBP|rupees?|Rs\.?))"""
)

internal enum class WorkCount(val label: String, val route: String) {
    OVERDUE("Overdue bills", HomeWidget.OPEN_OVERDUE),
    NOT_BILLED("Not billed", HomeWidget.OPEN_NOT_BILLED)
}

internal fun widgetCounts(notBilled: Int?, overdue: Int?, compact: Boolean): List<Pair<WorkCount, Int>> =
    listOfNotNull(
        overdue?.let { WorkCount.OVERDUE to it },
        notBilled?.let { WorkCount.NOT_BILLED to it }
    ).let { counts ->
        if (compact) listOfNotNull(counts.firstOrNull { it.second > 0 } ?: counts.firstOrNull()) else counts
    }

class OtaWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        HomeWidget.scheduleMidnight(context)
        val testMode = DataSet.isTest(context)
        val start = HomeWidget.ticks.value
        val first = withContext(Dispatchers.IO) { loadTodos(context) }
        provideContent {
            val tick by HomeWidget.ticks.collectAsState()
            val items by produceState(first, tick) {
                if (tick != start) value = withContext(Dispatchers.IO) { loadTodos(context) }
            }
            TodoWidgetContent(context, items, testMode)
        }
    }
}

class QuickActionsWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        provideContent { QuickActionsContent(context) }
    }
}

class CountsWidget : GlanceAppWidget() {
    override val sizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        HomeWidget.scheduleMidnight(context)
        val start = HomeWidget.ticks.value
        val first = withContext(Dispatchers.IO) { loadCounts(context) }
        provideContent {
            val tick by HomeWidget.ticks.collectAsState()
            val data by produceState(first, tick) {
                if (tick != start) value = withContext(Dispatchers.IO) { loadCounts(context) }
            }
            CountsContent(context, data)
        }
    }
}

class OtaWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = OtaWidget()
}

class QuickActionsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = QuickActionsWidget()
}

class CountsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = CountsWidget()
}

class WidgetClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val done = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try { HomeWidget.update(context.applicationContext) } finally { done.finish() }
        }
    }
}

private fun loadTodos(context: Context): List<WidgetTodo>? = widgetRead("to-dos") {
    val zone = ZoneId.systemDefault()
    if (AppMove.isMovedOut(context)) null
    else widgetTodos(TodoStore.get(context).all(), LocalDate.now(zone), zone)
}

private data class Counts(val notBilled: Int?, val overdue: Int?)

private fun loadCounts(context: Context): Counts {
    if (AppMove.isMovedOut(context)) return Counts(null, null)
    val today = LocalDate.now()
    return Counts(
        widgetRead("orders") { LocalOrders.get(context).index.counts(OrderQuery()).pending },
        widgetRead("bills") {
            PaymentRepository.get(context).bills(BillQuery()).count { isOverdueBill(it.bill.balance, it.bill.billDate, today) }
        }
    )
}

private inline fun <T> widgetRead(label: String, read: () -> T): T? = try {
    read()
} catch (error: RuntimeException) {
    if (error is CancellationException) throw error
    Log.e("OTAWidget", "Could not load $label", error)
    null
}

private object WidgetColors {
    val surface = ColorProvider(Color(0xFFFFFBFF))
    val tile = ColorProvider(Color(0xFFF2EDF5))
    val ink = ColorProvider(Color(0xFF211A22))
    val muted = ColorProvider(Color(0xFF554B58))
    val accent = ColorProvider(Color(0xFF634981))
    val overdue = ColorProvider(Color(0xFFA32724))
}

private val titleStyle = TextStyle(color = WidgetColors.ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
private val bodyStyle = TextStyle(color = WidgetColors.ink, fontSize = 13.sp)
private val mutedStyle = bodyStyle.copy(color = WidgetColors.muted)

private fun open(context: Context, target: String, confirmCompletion: Boolean = false): Action =
    actionStartActivity(Intent(context, MainActivity::class.java).apply {
        data = Uri.Builder().scheme("ota-widget").authority("open").appendPath(target).build()
        putExtra(HomeWidget.EXTRA_OPEN, target)
        if (confirmCompletion) putExtra(HomeWidget.EXTRA_COMPLETION, HomeWidget.completionToken(context))
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
    })

internal enum class TodoWidgetAction { EDIT, DONE }

internal data class TodoWidgetLink(val action: TodoWidgetAction, val testMode: Boolean, val id: Long) {
    fun route() = "todo/${action.name}/${if (testMode) "test" else "local"}/$id"

    companion object {
        fun parse(route: String): TodoWidgetLink? {
            val parts = route.split('/')
            if (parts.size != 4 || parts[0] != "todo") return null
            val action = TodoWidgetAction.entries.firstOrNull { it.name == parts[1] } ?: return null
            val test = when (parts[2]) {
                "test" -> true
                "local" -> false
                else -> return null
            }
            val id = parts[3].toLongOrNull() ?: return null
            if (id < 0 || (id == 0L && action == TodoWidgetAction.DONE)) return null
            return TodoWidgetLink(action, test, id)
        }
    }
}

private val todoRoute = ActionParameters.Key<String>("todo_route")

class CompleteWidgetTodo : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val link = parameters[todoRoute]?.let(TodoWidgetLink::parse) ?: return
        // A retained widget may still have the previous account's row IDs or lock setting.
        if (link.action != TodoWidgetAction.DONE || link.testMode != DataSet.isTest(context) ||
            AppLock.get(context).enabled || AppMove.isMovedOut(context)
        ) {
            HomeWidget.update(context)
            return
        }
        withContext(Dispatchers.IO) { Reminders.setDone(context, link.id, true) }
    }
}

@Composable
private fun Frame(horizontalPadding: Dp = 10.dp, verticalPadding: Dp = 6.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        GlanceModifier.fillMaxSize().appWidgetBackground().background(WidgetColors.surface)
            .cornerRadius(android.R.dimen.system_app_widget_background_radius).padding(horizontal = horizontalPadding, vertical = verticalPadding),
        content = content
    )
}

@Composable
private fun TodoWidgetContent(context: Context, items: List<WidgetTodo>?, test: Boolean) = Frame(verticalPadding = 4.dp) {
    val compact = LocalSize.current.width < 220.dp
    Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(if (compact) "To-dos" else "To-dos & reminders", style = titleStyle, maxLines = 1, modifier = GlanceModifier.defaultWeight())
        Box(
            GlanceModifier.size(40.dp).clickable(open(context, TodoWidgetLink(TodoWidgetAction.EDIT, test, 0).route())),
            contentAlignment = Alignment.Center
        ) {
            Image(ImageProvider(R.drawable.ic_w_add), "Add a to-do", GlanceModifier.size(20.dp), colorFilter = ColorFilter.tint(WidgetColors.accent))
        }
    }
    if (items.isNullOrEmpty()) {
        Text(if (items == null) "To-dos unavailable" else "All clear for today", style = mutedStyle, modifier = GlanceModifier.padding(top = 4.dp))
    } else {
        val lockEnabled = AppLock.get(context).enabled
        val listSize = if (LocalSize.current.height < 120.dp) GlanceModifier.height(46.dp) else GlanceModifier.defaultWeight()
        LazyColumn(listSize.fillMaxWidth()) {
            items(items, itemId = WidgetTodo::id) { todo ->
                val edit = TodoWidgetLink(TodoWidgetAction.EDIT, test, todo.id).route()
                val done = TodoWidgetLink(TodoWidgetAction.DONE, test, todo.id).route()
                val complete = if (lockEnabled) open(context, done, confirmCompletion = true)
                else actionRunCallback<CompleteWidgetTodo>(actionParametersOf(todoRoute to done))
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(GlanceModifier.size(44.dp).clickable(complete), contentAlignment = Alignment.Center) {
                        Image(
                            ImageProvider(R.drawable.ic_w_checkbox), "Mark ${todo.title} done",
                            GlanceModifier.size(20.dp), colorFilter = ColorFilter.tint(WidgetColors.accent)
                        )
                    }
                    Column(
                        GlanceModifier.defaultWeight().padding(vertical = 5.dp).clickable(open(context, edit)),
                    ) {
                        Text(todo.title, style = bodyStyle, maxLines = if (compact) 1 else 2)
                        if (todo.overdue) Text("Overdue", style = mutedStyle.copy(color = WidgetColors.overdue))
                        else todo.time?.let { Text(it, style = mutedStyle, maxLines = 1) }
                    }
                }
            }
        }
    }
}

private data class Shortcut(val icon: Int, val label: String, val route: String, val shortLabel: String = label)

private val shortcuts = listOf(
    Shortcut(R.drawable.ic_w_order, "New order", HomeWidget.OPEN_NEW_ORDER, "Order"),
    Shortcut(R.drawable.ic_w_bill, "Add bill", HomeWidget.OPEN_ADD_BILL),
    Shortcut(R.drawable.ic_w_scan, "Scan bill", HomeWidget.OPEN_SCAN_BILL),
    Shortcut(R.drawable.ic_w_advice, "New advice", HomeWidget.OPEN_NEW_ADVICE, "Advice")
)

@Composable
private fun QuickActionsContent(context: Context) = Frame(horizontalPadding = 5.dp) {
    val size = LocalSize.current
    val wide = size.width >= 285.dp || size.height < 90.dp
    val rows = shortcuts.chunked(if (wide) 4 else 2)
    rows.forEachIndexed { index, row ->
        if (index > 0) Spacer(GlanceModifier.height(4.dp))
        Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
            row.forEachIndexed { col, shortcut ->
                if (col > 0) Spacer(GlanceModifier.width(4.dp))
                Column(
                    GlanceModifier.defaultWeight().fillMaxHeight().cornerRadius(12.dp).background(WidgetColors.tile)
                        .clickable(open(context, shortcut.route)).semantics { contentDescription = shortcut.label },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(ImageProvider(shortcut.icon), null, GlanceModifier.size(if (size.height < 60.dp) 16.dp else 19.dp),
                        colorFilter = ColorFilter.tint(WidgetColors.accent))
                    Spacer(GlanceModifier.height(2.dp))
                    Text(if (size.width < 155.dp) shortcut.shortLabel else shortcut.label,
                        style = bodyStyle.copy(textAlign = TextAlign.Center), maxLines = 2)
                }
            }
        }
    }
}

@Composable
private fun CountsContent(context: Context, data: Counts) = Frame {
    val size = LocalSize.current
    if (size.height >= 76.dp) {
        Text("At a glance", style = titleStyle, modifier = GlanceModifier.padding(start = 4.dp, top = 2.dp, bottom = 5.dp))
    }
    val counts = widgetCounts(data.notBilled, data.overdue, compact = size.width < 235.dp && size.height < 155.dp)
    if (counts.isEmpty()) {
        Text("Counts unavailable", style = mutedStyle, modifier = GlanceModifier.padding(start = 4.dp))
    } else if (size.width < 235.dp) {
        counts.forEachIndexed { index, (type, count) ->
            if (index > 0) Spacer(GlanceModifier.height(4.dp))
            CountTile(context, type, count, GlanceModifier.fillMaxWidth().defaultWeight())
        }
    } else {
        Row(GlanceModifier.fillMaxWidth().defaultWeight()) {
            counts.forEachIndexed { index, (type, count) ->
                if (index > 0) Spacer(GlanceModifier.width(4.dp))
                CountTile(context, type, count, GlanceModifier.defaultWeight().fillMaxHeight())
            }
        }
    }
}

@Composable
private fun CountTile(context: Context, type: WorkCount, count: Int, modifier: GlanceModifier) {
    Row(
        modifier.cornerRadius(12.dp).background(WidgetColors.tile).clickable(open(context, type.route))
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            count.toString(),
            style = TextStyle(color = if (type == WorkCount.OVERDUE && count > 0) WidgetColors.overdue else WidgetColors.accent,
                fontSize = 20.sp, fontWeight = FontWeight.Bold)
        )
        Spacer(GlanceModifier.width(8.dp))
        Text(type.label, style = bodyStyle, maxLines = 2, modifier = GlanceModifier.defaultWeight())
    }
}

object HomeWidget {
    const val EXTRA_OPEN = "com.ota.business.widget.OPEN"
    internal const val EXTRA_COMPLETION = "com.ota.business.widget.COMPLETE"
    const val OPEN_NEW_ORDER = "new_order"
    const val OPEN_ADD_BILL = "add_bill"
    const val OPEN_SCAN_BILL = "scan_bill"
    const val OPEN_NEW_ADVICE = "new_advice"
    const val OPEN_NOT_BILLED = "orders_not_billed"
    const val OPEN_OVERDUE = "bills_overdue"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var pending: Job? = null
    internal val ticks = MutableStateFlow(0)

    // MainActivity is exported; only a shortcut created by this installation may request a write.
    @Synchronized
    internal fun completionToken(context: Context): String {
        val prefs = context.getSharedPreferences("widget_actions", Context.MODE_PRIVATE)
        return prefs.getString("completion_token", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("completion_token", it).apply()
        }
    }

    fun refresh(context: Context) {
        val app = context.applicationContext
        synchronized(this) {
            pending?.cancel()
            pending = scope.launch {
                delay(800)
                update(app)
            }
        }
    }

    suspend fun update(context: Context) {
        try {
            val widgets = GlanceAppWidgetManager(context)
            val hasTodos = widgets.getGlanceIds(OtaWidget::class.java).isNotEmpty()
            val hasCounts = widgets.getGlanceIds(CountsWidget::class.java).isNotEmpty()
            if (!hasTodos && !hasCounts) return
            scheduleMidnight(context)
            ticks.update { it + 1 }
            if (hasTodos) OtaWidget().updateAll(context)
            if (hasCounts) CountsWidget().updateAll(context)
        } catch (error: RuntimeException) {
            if (error is CancellationException) throw error
            Log.e("OTAWidget", "Could not refresh widgets", error)
        }
    }

    fun scheduleMidnight(context: Context) {
        val alarm = PendingIntent.getBroadcast(
            context, 0, Intent(context, WidgetClockReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val zone = ZoneId.systemDefault()
        val at = LocalDate.now(zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        context.getSystemService(AlarmManager::class.java)?.set(AlarmManager.RTC, at, alarm)
    }
}
