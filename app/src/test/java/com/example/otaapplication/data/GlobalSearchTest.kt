package com.example.otaapplication.data

import com.example.otaapplication.OrderFormData
import com.example.otaapplication.OrderItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalSearchTest {
    @Test
    fun findsGroupedRecordsByTheirOwnFieldsAndAdviceLines() {
        val order = SearchRecords.order("o", "26270021", "18-12-2026", "Demo Traders", "Demo Mill", "",
            OrderFormData(transportTo = "Road Carrier", items = listOf(OrderItem("1", "Cotton\nDesign 901", "20 M", "62.50"))))
        val bill = SearchRecords.bill("b", "B/212", "2026-12-19", "", "Demo Mill", "LR-0154", "Road Carrier", "",
            listOf(OrderItem("1", "Cotton shirting", "20", "65")), 1300.0, null,
            listOf(SearchParties("Demo Traders", "Older Mill")))
        val advice = SearchRecords.advice("a", "26270048", "2026-12-20", "Demo Traders", "Demo Mill", "NEFT-00432",
            "ONLINE", "", null, listOf(SearchAdviceLine("b", LineAmounts(paid = 1010.50, claim = 20.25,
                claimNote = "Creased fabric"))), mapOf("b" to bill))
        val index = GlobalSearchIndex(listOf(order, bill, advice))

        fun ids(query: String) = index.find(query).values.flatten().map { it.id }
        assertEquals(listOf("o", "b", "a"), ids("traders cotto"))
        assertEquals(listOf("o"), ids("26270021"))
        assertEquals(listOf("b", "a"), ids("Carrier 0154"))
        assertEquals(listOf("b", "a"), ids("B/212"))
        assertEquals(listOf("a"), ids("pa-26270048"))
        assertEquals(listOf("a"), ids("00432 creased"))
        assertEquals(listOf("o"), ids("₹1,250.00"))
        assertEquals(listOf("a"), ids("1010.50"))
        assertEquals(listOf("a"), ids("20.25"))
        assertTrue(ids("1,010.51").isEmpty())
        assertTrue(ids("Older Mill").isEmpty())
    }

    @Test
    fun rareSubstringFindsRecordsBeyondTheDisplayCap() {
        val index = GlobalSearchIndex(List(25_000) { i ->
            SearchRecords.order("$i", "ORDER-$i", "18-12-2026", "Demo Traders", "Demo Mill",
                if (i == 24_999) "One-off herringbone" else "Cotton shirting", null)
        })
        assertEquals("24999", index.find("erringbo").getValue(SearchKind.ORDER).single().id)
        assertEquals(51, index.find("demo traders").getValue(SearchKind.ORDER).size)
        assertTrue(index.find("wool nothing").isEmpty())
    }
}
