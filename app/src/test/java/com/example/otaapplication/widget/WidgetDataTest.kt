package com.example.otaapplication.widget

import com.example.otaapplication.reminders.Todo
import com.example.otaapplication.ui.FestiveMotif
import com.example.otaapplication.ui.Festival
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class WidgetDataTest {
    private val today = LocalDate.of(2026, 3, 2)

    @Test
    fun todosAreOpenOnesUpToTodayWithEarlierDaysMarkedOverdue() {
        val all = listOf(
            Todo(title = "Call mill", day = today.toEpochDay(), minute = 9 * 60 + 30),
            Todo(title = "Left from Friday", day = today.minusDays(3).toEpochDay()),
            Todo(title = "Tomorrow", day = today.plusDays(1).toEpochDay()),
            Todo(title = "Ticked", day = today.toEpochDay(), done = true, doneAt = today.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli())
        )
        assertEquals(
            listOf(WidgetTodo("Left from Friday", null, overdue = true), WidgetTodo("Call mill", "9:30 am", overdue = false)),
            WidgetData.todos(all, today, ZoneOffset.UTC)
        )
    }

    @Test
    fun festivalShowsTheNextOneWithinThirtyDays() {
        val holi = Festival(today.plusDays(2), today.plusDays(2), "Holi", FestiveMotif.GARLAND)
        val past = Festival(today.minusDays(5), today.minusDays(4), "Past", FestiveMotif.GARLAND)
        assertEquals("Holi in 2 days", WidgetData.festival(listOf(past, holi), today))
        assertEquals("Happy Holi", WidgetData.festival(listOf(holi), today.plusDays(2)))
        assertNull(WidgetData.festival(listOf(holi), today.minusDays(29)))
    }

    @Test
    fun todoRowsFitTheHeightAndLeaveRoomForMore() {
        assertEquals(3, todoRows(210f, 138f, open = 3))
        assertEquals(2, todoRows(210f, 138f, open = 5))
        assertEquals(1, todoRows(150f, 138f, open = 0))
    }
}
