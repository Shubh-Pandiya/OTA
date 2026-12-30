package com.example.otaapplication.data

import org.junit.Assert.assertEquals
import org.junit.Test

class OpenRecordsTest {
    private val links = listOf(OpenRecords.Link("ob1", "o1", "b1"), OpenRecords.Link("ob2", "o2", "b1"), OpenRecords.Link("ob3", "o3", "b3"))
    private val lines = listOf(OpenRecords.Link("l1", "a1", "b1"), OpenRecords.Link("l2", "a1", "b2"), OpenRecords.Link("l3", "a3", "b3"))

    @Test
    fun aLatePaymentOnOneBillBringsBackEverythingItIsConnectedTo() {
        val keep = OpenRecords.connected(
            setOf("o1", "o2", "o3"), setOf("b1", "b2", "b3"), links, setOf("a1", "a3"), lines, seedBills = listOf("b2")
        )
        // b2 -> a1 -> b1 -> o1, o2; the other group (o3, b3, a3) stays out.
        assertEquals(setOf("o1", "o2"), keep.orders)
        assertEquals(setOf("b1", "b2"), keep.bills)
        assertEquals(setOf("a1"), keep.advices)
        assertEquals(setOf("ob1", "ob2"), keep.links)
        assertEquals(setOf("l1", "l2"), keep.lines)
    }

    @Test
    fun noSeedsKeepNothing() {
        val keep = OpenRecords.connected(setOf("o1"), setOf("b1"), links, setOf("a1"), lines)
        assertEquals(emptySet<String>(), keep.orders + keep.bills + keep.advices + keep.links + keep.lines)
    }
}
