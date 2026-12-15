package com.example.otaapplication.ui

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** The small touch a festival adds to Home: what the cat wears or carries, and the background tint. */
enum class FestiveMotif {
    /** Rose-and-jasmine garland round the neck: the everyday puja look. */
    GARLAND,
    /** A yellow flower behind the ear. */
    FLOWER,
    /** A white flower behind the ear, for quieter days. */
    LILY,
    KITE,
    SANTA_HAT,
    DIYA,
    /** Gulal splashes on the fur. */
    COLOURS,
    CRESCENT,
    FLAG,
    RAKHI,
    /** Peacock feather, for Krishna's days. */
    FEATHER,
    MODAK
}

/**
 * One festival (or one day with several names) from [start] to [end], both inclusive.
 * [greeting] is shown on the day itself; quiet days just use their [name].
 */
data class Festival(
    val start: LocalDate,
    val end: LocalDate,
    val name: String,
    val motif: FestiveMotif,
    val greeting: String = "Happy $name"
) {
    /** Home shows the theme from two days before [start] until [end] is over. */
    fun shows(today: LocalDate) = !today.isBefore(start.minusDays(LEAD_DAYS)) && !today.isAfter(end)

    /** 0 while the festival is on, otherwise days until it starts. */
    fun daysAway(today: LocalDate) = if (today.isBefore(start)) ChronoUnit.DAYS.between(today, start) else 0L

    /** "Happy Holi" on the day, "Holi tomorrow" / "Holi in 2 days" before it. */
    fun line(today: LocalDate) = when (daysAway(today)) {
        0L -> greeting
        1L -> "$name tomorrow"
        else -> "$name in ${daysAway(today)} days"
    }

    companion object {
        const val LEAD_DAYS = 2L
    }
}

object Festivals {
    private fun d(s: String) = LocalDate.parse(s)
    private fun f(date: String, name: String, motif: FestiveMotif, greeting: String = "Happy $name") =
        Festival(d(date), d(date), name, motif, greeting)
    private fun f(start: String, end: String, name: String, motif: FestiveMotif, greeting: String = "Happy $name") =
        Festival(d(start), d(end), name, motif, greeting)

    val all: List<Festival> = listOf(
        f("2026-12-16", "Dhanu Sankranti", FestiveMotif.GARLAND),
        f("2026-12-20", "Gita Jayanti", FestiveMotif.FEATHER, "Happy Gita Jayanti & Vaikuntha Ekadashi"),
        f("2026-12-23", "Datta Jayanti", FestiveMotif.GARLAND),
        f("2026-12-25", "Christmas", FestiveMotif.SANTA_HAT, "Merry Christmas"),
        f("2027-01-15", "Makar Sankranti", FestiveMotif.KITE, "Happy Makar Sankranti & Pongal"),
        f("2027-01-22", "Thai Poosam", FestiveMotif.GARLAND),
        f("2027-02-11", "Vasant Panchami", FestiveMotif.FLOWER),
        f("2027-03-06", "Maha Shivaratri", FestiveMotif.DIYA),
        f("2027-03-10", "Eid", FestiveMotif.CRESCENT, "Eid Mubarak"),
        f("2027-03-21", "Holika Dahan", FestiveMotif.COLOURS),
        f("2027-03-22", "Holi", FestiveMotif.COLOURS),
        f("2027-03-26", "Good Friday", FestiveMotif.LILY, "Good Friday"),
        f("2027-04-07", "Ugadi", FestiveMotif.GARLAND, "Happy Ugadi & Gudi Padwa"),
        f("2027-04-14", "Baisakhi", FestiveMotif.FLOWER, "Happy Baisakhi, Vishu & Puthandu"),
        f("2027-04-15", "Ram Navami", FestiveMotif.GARLAND),
        f("2027-04-19", "Mahavir Jayanti", FestiveMotif.LILY),
        f("2027-04-20", "Hanuman Jayanti", FestiveMotif.GARLAND),
        f("2027-05-09", "Akshaya Tritiya", FestiveMotif.DIYA),
        f("2027-05-17", "Bakrid", FestiveMotif.CRESCENT, "Eid Mubarak"),
        f("2027-05-20", "Buddha Purnima", FestiveMotif.LILY),
        f("2027-06-15", "2027-06-16", "Muharram", FestiveMotif.CRESCENT, "Muharram"),
        f("2027-07-05", "Rath Yatra", FestiveMotif.GARLAND),
        f("2027-07-18", "Guru Purnima", FestiveMotif.FLOWER),
        f("2027-08-04", "Hariyali Teej", FestiveMotif.FLOWER),
        f("2027-08-06", "Nag Panchami", FestiveMotif.FLOWER),
        f("2027-08-13", "Varalakshmi Vrat", FestiveMotif.GARLAND),
        f("2027-08-15", "Independence Day", FestiveMotif.FLAG),
        f("2027-08-17", "Raksha Bandhan", FestiveMotif.RAKHI),
        f("2027-08-24", "2027-08-25", "Janmashtami", FestiveMotif.FEATHER),
        f("2027-09-03", "Hartalika Teej", FestiveMotif.FLOWER),
        f("2027-09-04", "Ganesh Chaturthi", FestiveMotif.MODAK, "Ganpati Bappa Morya"),
        f("2027-09-12", "Onam", FestiveMotif.FLOWER),
        f("2027-09-14", "Anant Chaturdashi", FestiveMotif.MODAK, "Ganpati Bappa Morya"),
        f("2027-09-17", "Vishwakarma Puja", FestiveMotif.GARLAND),
        f("2027-09-29", "Mahalaya", FestiveMotif.DIYA, "Mahalaya"),
        f("2027-09-30", "Navratri", FestiveMotif.GARLAND),
        f("2027-10-02", "Gandhi Jayanti", FestiveMotif.FLAG, "Gandhi Jayanti"),
        f("2027-10-05", "Durga Puja", FestiveMotif.GARLAND, "Shubho Durga Puja"),
        f("2027-10-07", "Durga Ashtami", FestiveMotif.GARLAND),
        f("2027-10-08", "Maha Navami", FestiveMotif.GARLAND),
        f("2027-10-09", "Dussehra", FestiveMotif.GARLAND),
        f("2027-10-18", "Karwa Chauth", FestiveMotif.DIYA),
        f("2027-10-27", "Dhanteras", FestiveMotif.DIYA),
        f("2027-10-28", "Choti Diwali", FestiveMotif.DIYA),
        f("2027-10-29", "Diwali", FestiveMotif.DIYA),
        f("2027-10-30", "Govardhan Puja", FestiveMotif.DIYA),
        f("2027-10-31", "Bhai Dooj", FestiveMotif.DIYA),
        f("2027-11-04", "Chhath Puja", FestiveMotif.DIYA),
        f("2027-11-14", "Guru Nanak Jayanti", FestiveMotif.DIYA, "Happy Gurpurab"),
        f("2027-12-25", "Christmas", FestiveMotif.SANTA_HAT, "Merry Christmas")
    )

    /**
     * The festival Home shows on [today], or null. When windows overlap, the one on today wins,
     * otherwise the one that comes soonest.
     */
    fun on(today: LocalDate, festivals: List<Festival> = all): Festival? =
        festivals.filter { it.shows(today) }.minByOrNull { it.daysAway(today) }

    /** Debug builds only: pretend today is this date (set from an intent extra for screenshots). */
    @Volatile var debugToday: LocalDate? = null
}
