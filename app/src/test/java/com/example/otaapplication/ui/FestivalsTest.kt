package com.example.otaapplication.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class FestivalsTest {
    private fun on(date: String) = Festivals.on(LocalDate.parse(date))?.name

    @Test
    fun showsFromTwoDaysBeforeUntilTheDayEnds() {
        assertNull(on("2027-02-08"))
        assertEquals("Vasant Panchami", on("2027-02-09"))
        assertEquals("Vasant Panchami", on("2027-02-11"))
        assertNull(on("2027-02-12"))
    }

    @Test
    fun twoDayFestivalsLastBothDays() {
        assertNull(on("2027-06-12"))
        assertEquals("Muharram", on("2027-06-13"))
        assertEquals("Muharram", on("2027-06-16"))
        assertNull(on("2027-06-17"))
        assertEquals("Janmashtami", on("2027-08-25"))
        assertNull(on("2027-08-26"))
    }

    @Test
    fun overlapsShowTodaysFestivalOtherwiseTheNextOne() {
        assertEquals("Holika Dahan", on("2027-03-20"))
        assertEquals("Holika Dahan", on("2027-03-21"))
        assertEquals("Holi", on("2027-03-22"))
        assertEquals("Independence Day", on("2027-08-15"))
        assertEquals("Raksha Bandhan", on("2027-08-16"))
        listOf("Dhanteras", "Choti Diwali", "Diwali", "Govardhan Puja", "Bhai Dooj").forEachIndexed { i, name ->
            assertEquals(name, on("2027-10-${27 + i}"))
        }
        assertEquals("Datta Jayanti", on("2026-12-23"))
        assertEquals("Christmas", on("2026-12-24"))
    }

    @Test
    fun lineCountsDownThenGreets() {
        val christmas = Festivals.all.first { it.name == "Christmas" }
        assertEquals("Christmas in 2 days", christmas.line(LocalDate.parse("2026-12-23")))
        assertEquals("Christmas tomorrow", christmas.line(LocalDate.parse("2026-12-24")))
        assertEquals("Merry Christmas", christmas.line(LocalDate.parse("2026-12-25")))
    }

    @Test
    fun nothingAfterTheLastDateAndTheListIsInOrder() {
        assertEquals("Christmas", on("2027-12-25"))
        assertNull(on("2027-12-26"))
        assertNull(on("2028-03-01"))
        assertTrue(Festivals.all.zipWithNext().all { (a, b) -> a.start < b.start })
        assertTrue(Festivals.all.all { !it.end.isBefore(it.start) })
    }

    @Test
    fun everyFestivalHasItsOwnProp() {
        val shared = Festivals.all.groupBy { it.motif }.filterValues { list -> list.map { it.name }.distinct().size > 1 }
        assertEquals(emptyMap<FestiveMotif, List<Festival>>(), shared)
        assertEquals(FestiveMotif.entries.toSet(), Festivals.all.map { it.motif }.toSet())
    }
}
