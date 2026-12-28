package com.example.otaapplication.ui

import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * The small touch a festival adds to Home: one prop for the cat (drawn in FestiveProps.kt), a whisper of
 * background [tint] (towards [tintTop] higher up) and a dark [ink] for the greeting. Each festival has its own.
 */
enum class FestiveMotif(val tint: Long, val ink: Long, val tintTop: Long = tint) {
    GARLAND(0xFFFFEEE6, 0xFFAD3A22),
    GITA(0xFFEEF1FB, 0xFF2F4A9A),
    COW(0xFFF5F1E8, 0xFF6B5A3A),
    SANTA_HAT(0xFFFDEBEA, 0xFFB3261E),
    PARTY_POPPER(0xFFF4EDFF, 0xFF603292),
    REWRI(0xFFFFF5EF, 0xFF925125),
    KITE(0xFFE8F3FD, 0xFF1C5A94),
    VEL(0xFFFFF0E0, 0xFFB23C17),
    CHAKRA_BADGE(0xFFF1F6FF, 0xFF17438C),
    VEENA(0xFFFFF8D9, 0xFF7A5C00),
    TRISHUL(0xFFEEF0F7, 0xFF3A4A7A),
    CRESCENT(0xFFE9F6EE, 0xFF1B6B3A),
    BONFIRE(0xFFFFEFE2, 0xFFB33A00),
    COLOURS(0xFFFCEDF6, 0xFFA8125A, tintTop = 0xFFFFF7DC),
    LILY(0xFFF1F5F8, 0xFF4A5864),
    EASTER_EGG(0xFFF6F0FC, 0xFF774880),
    GUDI(0xFFF0F7E6, 0xFF4E7A1E),
    WHEAT(0xFFFFF6DC, 0xFF8A6400),
    BOW(0xFFFFF3E3, 0xFF9A4A00),
    AHIMSA(0xFFF6F6EE, 0xFF6A5B2E),
    GADA(0xFFFFECE3, 0xFFB0351B),
    PHETA(0xFFFFF4ED, 0xFF9A3D12),
    GOLD_COIN(0xFFFFF7DA, 0xFF8F6A00),
    LANTERN(0xFFEAF5F2, 0xFF1D6658),
    LOTUS(0xFFFCEFF3, 0xFFA23B62),
    TAZIA(0xFFEEF3EE, 0xFF2F5A3A),
    CHARIOT_WHEEL(0xFFFFF3E0, 0xFFA8321C),
    PADUKA(0xFFF7F3EC, 0xFF6E5530),
    SWING(0xFFE6F4EA, 0xFF1F6E43),
    SNAKE(0xFFEEF6E8, 0xFF3D6B2A),
    KALASH(0xFFFDF0EE, 0xFFA0402E),
    FLAG(0xFFE9F6E9, 0xFF0D3B8E, tintTop = 0xFFFFF0E1),
    RAKHI(0xFFFDEEF3, 0xFFAD1457),
    FEATHER(0xFFE8F5F3, 0xFF00695C),
    BANGLES(0xFFF1F8E6, 0xFF55801E),
    MODAK(0xFFFFF2DE, 0xFF964800),
    SLATE(0xFFEFF7F6, 0xFF315D56),
    POOKALAM(0xFFFFF7E0, 0xFF8A5A00),
    DHOL(0xFFFFEDE0, 0xFFA0441A),
    GEAR(0xFFEEF2F6, 0xFF37506A),
    DURGA_EYE(0xFFFFEDEA, 0xFFB02A1A),
    DANDIYA(0xFFFDF0F8, 0xFF9C2A7A),
    GLASSES(0xFFF5F2EA, 0xFF5A4A32),
    KASH(0xFFEEF3FA, 0xFF3A5A8A),
    CONCH(0xFFFFF2EC, 0xFFA0301E),
    DHUNUCHI(0xFFFFF0E4, 0xFF8A3A1A),
    FIRE_ARROW(0xFFFFEFE0, 0xFFB04000),
    SIEVE_MOON(0xFFF0EFF8, 0xFF4A3F8A),
    COIN_POT(0xFFFFF6DA, 0xFF8F6200),
    SPARKLER(0xFFFFF3E6, 0xFFA84300, tintTop = 0xFFFFF9E8),
    DIYA(0xFFFFF0D9, 0xFF964800),
    HILL(0xFFEDF6E6, 0xFF3F6E1F),
    TILAK(0xFFFFF0EC, 0xFFB0322A),
    SOOP_SUN(0xFFFFF3DC, 0xFFA35A00, tintTop = 0xFFFFEFE0),
    KHANDA(0xFFFFF4E2, 0xFF1E3F8A)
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
        f("2026-12-20", "Gita Jayanti", FestiveMotif.GITA, "Happy Gita Jayanti & Vaikuntha Ekadashi"),
        f("2026-12-23", "Datta Jayanti", FestiveMotif.COW),
        f("2026-12-25", "Christmas", FestiveMotif.SANTA_HAT, "Merry Christmas"),
        f("2027-01-01", "New Year's Day", FestiveMotif.PARTY_POPPER, "Happy New Year"),
        f("2027-01-13", "Lohri", FestiveMotif.REWRI),
        f("2027-01-15", "Makar Sankranti", FestiveMotif.KITE, "Happy Makar Sankranti & Pongal"),
        f("2027-01-22", "Thai Poosam", FestiveMotif.VEL),
        f("2027-01-26", "Republic Day", FestiveMotif.CHAKRA_BADGE),
        f("2027-02-11", "Vasant Panchami", FestiveMotif.VEENA),
        f("2027-03-06", "Maha Shivaratri", FestiveMotif.TRISHUL),
        f("2027-03-10", "Eid", FestiveMotif.CRESCENT, "Eid Mubarak"),
        f("2027-03-21", "Holika Dahan", FestiveMotif.BONFIRE),
        f("2027-03-22", "Holi", FestiveMotif.COLOURS),
        f("2027-03-26", "Good Friday", FestiveMotif.LILY, "Good Friday"),
        f("2027-03-28", "Easter", FestiveMotif.EASTER_EGG),
        f("2027-04-07", "Ugadi", FestiveMotif.GUDI, "Happy Ugadi & Gudi Padwa"),
        f("2027-04-14", "Baisakhi & Ambedkar Jayanti", FestiveMotif.WHEAT, "Happy Baisakhi, Vishu & Puthandu · Ambedkar Jayanti"),
        f("2027-04-15", "Ram Navami", FestiveMotif.BOW),
        f("2027-04-19", "Mahavir Jayanti", FestiveMotif.AHIMSA),
        f("2027-04-20", "Hanuman Jayanti", FestiveMotif.GADA),
        f("2027-05-01", "Maharashtra Day / Labour Day", FestiveMotif.PHETA, "Happy Maharashtra Day & Labour Day"),
        f("2027-05-09", "Akshaya Tritiya", FestiveMotif.GOLD_COIN),
        f("2027-05-17", "Bakrid", FestiveMotif.LANTERN, "Eid Mubarak"),
        f("2027-05-20", "Buddha Purnima", FestiveMotif.LOTUS),
        f("2027-06-15", "2027-06-16", "Muharram", FestiveMotif.TAZIA, "Muharram"),
        f("2027-07-05", "Rath Yatra", FestiveMotif.CHARIOT_WHEEL),
        f("2027-07-18", "Guru Purnima", FestiveMotif.PADUKA),
        f("2027-08-04", "Hariyali Teej", FestiveMotif.SWING),
        f("2027-08-06", "Nag Panchami", FestiveMotif.SNAKE),
        f("2027-08-13", "Varalakshmi Vrat", FestiveMotif.KALASH),
        f("2027-08-15", "Independence Day", FestiveMotif.FLAG),
        f("2027-08-17", "Raksha Bandhan", FestiveMotif.RAKHI),
        f("2027-08-24", "2027-08-25", "Janmashtami", FestiveMotif.FEATHER),
        f("2027-09-03", "Hartalika Teej", FestiveMotif.BANGLES),
        f("2027-09-04", "Ganesh Chaturthi", FestiveMotif.MODAK, "Ganpati Bappa Morya"),
        f("2027-09-05", "Teachers' Day", FestiveMotif.SLATE),
        f("2027-09-12", "Onam", FestiveMotif.POOKALAM),
        f("2027-09-14", "Anant Chaturdashi", FestiveMotif.DHOL, "Ganpati Bappa Morya"),
        f("2027-09-17", "Vishwakarma Puja", FestiveMotif.GEAR),
        f("2027-09-29", "Mahalaya", FestiveMotif.DURGA_EYE, "Mahalaya"),
        f("2027-09-30", "Navratri", FestiveMotif.DANDIYA),
        f("2027-10-02", "Gandhi Jayanti", FestiveMotif.GLASSES, "Gandhi Jayanti"),
        f("2027-10-05", "Durga Puja", FestiveMotif.KASH, "Shubho Durga Puja"),
        f("2027-10-07", "Durga Ashtami", FestiveMotif.CONCH),
        f("2027-10-08", "Maha Navami", FestiveMotif.DHUNUCHI),
        f("2027-10-09", "Dussehra", FestiveMotif.FIRE_ARROW),
        f("2027-10-18", "Karwa Chauth", FestiveMotif.SIEVE_MOON),
        f("2027-10-27", "Dhanteras", FestiveMotif.COIN_POT),
        f("2027-10-28", "Choti Diwali", FestiveMotif.SPARKLER),
        f("2027-10-29", "Diwali", FestiveMotif.DIYA),
        f("2027-10-30", "Govardhan Puja", FestiveMotif.HILL),
        f("2027-10-31", "Bhai Dooj", FestiveMotif.TILAK),
        f("2027-11-04", "Chhath Puja", FestiveMotif.SOOP_SUN),
        f("2027-11-14", "Guru Nanak Jayanti & Children's Day", FestiveMotif.KHANDA, "Happy Gurpurab & Children's Day"),
        f("2027-12-25", "Christmas", FestiveMotif.SANTA_HAT, "Merry Christmas"),
        f("2028-01-01", "New Year's Day", FestiveMotif.PARTY_POPPER, "Happy New Year")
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
