package com.example.otaapplication.widget

import com.example.otaapplication.reminders.Todo
import com.example.otaapplication.data.isOverdueBill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class WidgetDataTest {
    private val today = LocalDate.of(2026, 3, 2)

    @Test
    fun todosAreOpenOnesUpToTodayWithEarlierDaysMarkedOverdue() {
        val all = listOf(
            Todo(id = 12, title = "Call mill", day = today.toEpochDay(), minute = 9 * 60 + 30),
            Todo(id = 41, title = "Check ₹12,500 and 10 USD", day = today.minusDays(3).toEpochDay()),
            Todo(title = "Tomorrow", day = today.plusDays(1).toEpochDay()),
            Todo(title = "Ticked", day = today.toEpochDay(), done = true, doneAt = today.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        )
        assertEquals(
            listOf(WidgetTodo(41, "Check [amount] and [amount]", null, overdue = true), WidgetTodo(12, "Call mill", "9:30 am", overdue = false)),
            widgetTodos(all, today, ZoneOffset.UTC)
        )
    }

    @Test
    fun allOpenRowsAreRetainedForScrolling() {
        val all = (1L..8).map { Todo(id = it, title = "Check delivery", day = today.toEpochDay(), createdAt = it) }
        assertEquals((1L..8).toList(), widgetTodos(all.reversed(), today, ZoneOffset.UTC).map { it.id })
    }

    @Test
    fun compactCountsPreferAnActionableTileAndDistinguishUnknownFromZero() {
        assertEquals(listOf(WorkCount.OVERDUE to 2), widgetCounts(3, 2, compact = true))
        assertEquals(listOf(WorkCount.NOT_BILLED to 3), widgetCounts(3, 0, compact = true))
        assertEquals(listOf(WorkCount.NOT_BILLED to 0), widgetCounts(0, null, compact = false))
        assertEquals(listOf(WorkCount.OVERDUE to 0, WorkCount.NOT_BILLED to 3), widgetCounts(3, 0, compact = false))
    }

    @Test
    fun overdueMatchesTheBillListCutoff() {
        assertTrue(isOverdueBill(1.0, today.minusDays(91), today))
        assertFalse(isOverdueBill(1.0, today.minusDays(90), today))
        assertFalse(isOverdueBill(1.0, null, today))
        assertFalse(isOverdueBill(0.005, today.minusDays(91), today))
        assertFalse(isOverdueBill(null, today.minusDays(91), today))
    }

    @Test
    fun todoShortcutsKeepDatasetAndActionDistinct() {
        val edit = TodoWidgetLink(TodoWidgetAction.EDIT, testMode = false, id = 19)
        val done = TodoWidgetLink(TodoWidgetAction.DONE, testMode = true, id = 19)
        assertEquals(edit, TodoWidgetLink.parse(edit.route()))
        assertEquals(done, TodoWidgetLink.parse(done.route()))
        assertNull(TodoWidgetLink.parse("todo/DONE/test/0"))
        assertNull(TodoWidgetLink.parse("todo/EDIT/other/19"))
    }
}
