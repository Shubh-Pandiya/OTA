package com.example.otaapplication.data

import com.example.otaapplication.OrderItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ScanLearningTest {
    private val today = LocalDate.of(2026, 7, 1)

    // A supplier whose bills the built-in rules can't read: odd labels, month-first dates, "Tax 5%",
    // a unit spelling of its own, and a printer whose zeros come out as letter O.
    private val first = listOf(
        "KAMDHENU WEAVERS",
        "Ring Road Surat  GSTIN 24KAMDH1234K1Z9",
        "Buyer: Ram Textiles Indore",
        "Our Ref  KW88  Dt 04/06/2026",
        "Cotn Shrtng  96  pcz  100  9600",
        "Tax 5%",
        "Net Payble  1O,O8O"
    )
    private val saved = ScanLearning.Confirmed(
        billNo = "KW88",
        date = LocalDate.of(2026, 4, 6),
        items = listOf(OrderItem(particulars = "Cotton Shirting", quantity = "96", rate = "100", unit = "P")),
        gstPercent = 5.0,
        amount = 10080.0
    )
    private val next = listOf(
        "KAMDHENU WEAVERS",
        "Ring Road Surat  GSTIN 24KAMDH1234K1Z9",
        "Buyer: Shyam Garments",
        "Our Ref  KW91  Dt 05/03/2026",
        "Cotn Shrtng  40  pcz  2O0  8000",
        "Tax 5%",
        "Net Payble  8,4OO"
    )

    private fun learned(): ScanProfile =
        ScanLearning.learn(null, "Kamdhenu Weavers", first, BillScanParser.parse(first, today), saved)

    @Test
    fun correctionsChangeTheNextScanOfThatSupplier() {
        val before = BillScanParser.parse(next, today)
        assertNull(before.billNo)
        assertEquals(LocalDate.of(2026, 3, 5), before.date)
        assertNull(before.amount)
        assertNull(before.gstPercent)
        // "2O0" isn't a figure, so the item line can't be read at all.
        assertTrue(before.items.isEmpty())

        val profile = learned()
        assertEquals(1, profile.bills)
        val after = BillScanParser.parse(next, today, profile)
        assertEquals("KW91", after.billNo)
        assertEquals(LocalDate.of(2026, 5, 3), after.date)
        assertEquals(8400.0, after.amount)
        assertEquals(5.0, after.gstPercent)
        assertEquals(1, after.learnedFrom)
        with(after.items.single()) {
            assertEquals("Cotton Shirting", particulars)
            assertEquals("40", quantity)
            assertEquals("200", rate)
            assertEquals("P", unit)
        }
        // Rows laid out like this supplier's item lines are read by position even when the sum is off.
        val byColumns = BillScanParser.parse(listOf("Cotn Shrtng  50  pcz  100  5250"), today, profile).items.single()
        assertEquals("50", byColumns.quantity)
        assertEquals("100", byColumns.rate)
    }

    @Test
    fun recognisesTheSupplierByGstinOrHeaderWords() {
        val profile = learned()
        val other = ScanProfile("Shyam Garments", bills = 1, gstins = mapOf("24ABCDE1234F1Z5" to 1))
        assertEquals("Kamdhenu Weavers", ScanLearning.supplier(next, listOf(profile, other)))
        assertEquals("Kamdhenu Weavers", ScanLearning.supplier(listOf("Kamdhenu Weavers", "Ring Road, Surat", "Buyer: X"), listOf(profile, other)))
        assertNull(ScanLearning.supplier(listOf("Unknown Mills", "Buyer: X"), listOf(profile, other)))
    }

    @Test
    fun readsExplicitSellerGstinWithoutLearningTheBuyersGstin() {
        val buyer = "27ABCDE1234F1Z5"
        val rows = listOf("Buyer: Demo Garments  Supplier: Kamdhenu Weavers",
            "GSTIN: $buyer  Seller GSTIN: 24KAM DH123 4K1Z9")
        val result = ScanLearning.learn(null, "Kamdhenu Weavers", rows, BillScanParser.parse(rows, today), saved)
        assertEquals("24KAMDH1234K1Z9", result.gstin)
        val buyerProfile = ScanProfile("Demo Garments", bills = 1, gstins = mapOf(buyer to 1))
        assertEquals("Kamdhenu Weavers", ScanLearning.supplier(rows, listOf(buyerProfile, result)))
        assertNull(ScanLearning.supplier(rows, listOf(buyerProfile)))
        assertNull(ScanLearning.supplier(listOf("Seller GSTIN: unreadable Buyer GSTIN: $buyer"), listOf(buyerProfile)))
    }

    @Test
    fun mergeKeepsBothPhonesLessonsAndConverges() {
        val base = learned()
        val phoneA = base.copy(bills = 2, unitVotes = base.unitVotes.vote("thn\tT"))
        val phoneB = base.copy(bills = 3, particularVotes = base.particularVotes.vote("pv sutng\tPoly Viscose Suiting"), gstPercents = base.gstPercents.vote("12").vote("12"))
        val ab = phoneA.merge(phoneB)
        assertEquals(ab, phoneB.merge(phoneA))
        assertEquals(ab, ab.merge(phoneB).merge(phoneA))
        assertEquals(3, ab.bills)
        assertEquals("T", ab.unitAliases["thn"])
        assertEquals("P", ab.unitAliases["pcz"])
        assertEquals("Poly Viscose Suiting", ab.particulars["pv sutng"])
        assertEquals(12.0, ab.gstPercent)

        // Reset is a new generation: it wins over older learning everywhere, then learning starts again.
        val reset = ab.reset()
        assertTrue(phoneA.merge(reset).isEmpty)
        assertEquals(reset, reset.merge(phoneB))
        assertEquals(ab.gen + 1, reset.merge(phoneA).gen)
    }

    @Test
    fun profileStaysWithinTheCloudSizeLimit() {
        var p = learned()
        repeat(150) { i ->
            p = p.copy(particularVotes = p.particularVotes.vote("raw shirting nº$i ${"x".repeat(20)}\tFancy Shirting Design $i ★"))
            p = p.copy(unitVotes = p.unitVotes.vote("u$i\tM"), keywords = p.keywords.vote("word$i"))
        }
        val capped = p.capped()
        assertTrue(ScanProfile.cloudBytes(capped.toJson()) <= ScanProfile.MAX_CHARS)
        assertTrue(capped.particularVotes.size <= ScanProfile.MAX_ALIASES)
        assertTrue(capped.unitVotes.size <= ScanProfile.MAX_ALIASES)
        // What was learned from real bills survives the trimming.
        assertEquals("Cotton Shirting", capped.particulars["cotn shrtng"])
        assertEquals(capped, ScanProfile.fromJson("Kamdhenu Weavers", capped.toJson()))
        assertNull(ScanProfile.fromJson("X", """{"v":${ScanProfile.VERSION + 1}}"""))
        println("Profile after one bill: ${learned().toJson().toByteArray().size} bytes; capped worst case: ${capped.toJson().toByteArray().size} bytes")
    }
}
