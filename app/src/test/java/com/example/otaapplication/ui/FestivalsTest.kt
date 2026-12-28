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
    fun newYearThemeStartsInDecemberAndGreetsOnJanuaryFirst() {
        for (year in listOf(2027, 2028)) {
            val day = LocalDate.of(year, 1, 1)
            assertNull(Festivals.on(day.minusDays(3)))
            for ((date, line) in listOf(
                day.minusDays(2) to "New Year's Day in 2 days",
                day.minusDays(1) to "New Year's Day tomorrow",
                day to "Happy New Year"
            )) {
                val festival = Festivals.on(date)
                assertEquals(day, festival?.start)
                assertEquals(FestiveMotif.PARTY_POPPER, festival?.motif)
                assertEquals(line, festival?.line(date))
            }
            assertNull(Festivals.on(day.plusDays(1)))
        }
    }

    @Test
    fun additionalFestivalsUseTheirOwnDatesAndRespectOverlaps() {
        assertEquals("Lohri", on("2027-01-11"))
        assertEquals("Lohri", on("2027-01-13"))
        assertEquals("Makar Sankranti", on("2027-01-14"))
        assertEquals("Republic Day", on("2027-01-24"))
        assertEquals("Republic Day", on("2027-01-26"))
        assertEquals("Good Friday", on("2027-03-26"))
        assertEquals("Easter", on("2027-03-28"))
        assertEquals("Maharashtra Day / Labour Day", on("2027-05-01"))
        assertEquals("Ganesh Chaturthi", on("2027-09-04"))
        assertEquals("Teachers' Day", on("2027-09-05"))
    }

    @Test
    fun sharedDaysHaveOneEntryThatNamesBothFestivals() {
        val sharedDays = mapOf(
            "2027-04-14" to "Baisakhi & Ambedkar Jayanti",
            "2027-11-14" to "Guru Nanak Jayanti & Children's Day"
        )
        for ((date, label) in sharedDays) {
            val festival = Festivals.all.single { it.start == LocalDate.parse(date) }
            assertEquals(label, festival.name)
            assertTrue(festival.greeting.contains(label.substringAfter(" & ")))
        }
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
        val motifsByFestival = Festivals.all.groupBy({ it.name }, { it.motif }).mapValues { it.value.toSet() }
        assertTrue(motifsByFestival.values.all { it.size == 1 })
        val motifs = motifsByFestival.values.flatten()
        assertEquals(motifs.size, motifs.toSet().size)
        assertEquals(FestiveMotif.entries.toSet(), motifs.toSet())
    }
}
