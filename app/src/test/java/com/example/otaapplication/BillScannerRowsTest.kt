package com.example.otaapplication

import org.junit.Assert.assertEquals
import org.junit.Test

class BillScannerRowsTest {
    @Test
    fun preservesWordSpacingButSeparatesDistantCellsEvenWithinOneOcrLine() {
        val words = listOf(
            Triple("1,200.00", 430, 485),
            Triple("Fabric", 62, 102),
            Triple("Cotton", 15, 56),
            Triple("12Pcs", 325, 360)
        )
        assertEquals("Cotton Fabric  12Pcs  1,200.00", BillScanner.spaced(words, height = 18))
    }
}
