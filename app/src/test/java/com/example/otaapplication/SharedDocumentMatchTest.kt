package com.example.otaapplication

import com.example.otaapplication.SharedDocumentMatch.Bill
import com.example.otaapplication.SharedDocumentMatch.Kind
import com.example.otaapplication.SharedDocumentMatch.Reference
import com.example.otaapplication.data.PartyMatch
import com.example.otaapplication.data.PartyType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SharedDocumentMatchTest {
    @After
    fun clearCatalog() = PartyMatch.useCatalog(null)

    @Test
    fun embeddedOrPrintedIdentityBeatsAnUnrelatedFilename() {
        assertEquals(
            listOf(Reference(Kind.ADVICE, "26270003")),
            SharedDocumentMatch.references("Order_26270001.pdf", listOf("OTA-RECORD:ADVICE:26270003", "Advice No: PA-26270003"))
        )
        assertEquals(
            listOf(Reference(Kind.ORDER, "120261107001")),
            SharedDocumentMatch.references("renamed.pdf", listOf("ORDER FORM", "Offer No:", "120261107001"))
        )
        assertEquals(
            listOf(Reference(Kind.ADVICE, "PA120261107001")),
            SharedDocumentMatch.references("renamed.pdf", listOf("PAYMENT ADVICE", "Advice No: PA120261107001"))
        )
        assertTrue(SharedDocumentMatch.references("invoice.pdf", listOf("TAX INVOICE", "Order No: 26270001")).isEmpty())
    }

    @Test
    fun legacyFilenamesAndTestNumbersKeepTheirDataSet() {
        val production = SharedDocumentMatch.references("Order_120261107001.pdf", emptyList()).single()
        val test = SharedDocumentMatch.references("PA-T26270005.pdf", emptyList()).single()
        assertEquals(Reference(Kind.ORDER, "120261107001"), production)
        assertEquals(Reference(Kind.ADVICE, "T26270005"), test)
        assertFalse(production.belongsTo(true))
        assertFalse(test.belongsTo(false))
        assertTrue(test.belongsTo(true))
        assertTrue(production.belongsTo(false))
    }

    private val march = LocalDate.of(2027, 3, 31)
    private val april = march.plusDays(1)
    private val saved = listOf(
        Bill("previous", "ab/1", "Maple Textiles", march),
        Bill("current", "AB/1", "Maple Textiles", april),
        Bill("other", "AB/1", "Juniper Weaves", april),
        Bill("other-number", "AB/10", "Maple Textiles", april)
    )

    @Test
    fun billNumberIsScopedToSupplierAndAprilFinancialYear() {
        val result = SharedDocumentMatch.bills(" ab/1 ", setOf("Maple Textiles"), april, true, saved)
        assertEquals(listOf("current"), result.choices.map { it.id })
        assertTrue(result.openDirectly)
        val previous = SharedDocumentMatch.bills("ab/1", setOf("Maple Textiles"), march, true, saved)
        assertEquals(listOf("previous"), previous.choices.map { it.id })
    }

    @Test
    fun incompleteOrAmbiguousReadingRequiresAChoice() {
        assertEquals(
            listOf("current", "other"),
            SharedDocumentMatch.bills("ab/1", emptySet(), april, true, saved).choices.map { it.id }
        )
        assertFalse(SharedDocumentMatch.bills("ab/1", setOf("Maple Textiles"), null, true, saved).openDirectly)
        assertFalse(SharedDocumentMatch.bills("ab/1", setOf("Maple Textiles"), april, false, saved).openDirectly)
        assertFalse(SharedDocumentMatch.bills("ab/1", setOf("Maple Textiles", "Juniper Weaves"), april, true, saved).openDirectly)
        assertTrue(SharedDocumentMatch.bills("ab/1", setOf("Acacia Mills"), april, true, saved).choices.isEmpty())
    }

    @Test
    fun aLookalikeCatalogSupplierCannotClaimAnotherSuppliersBill() {
        val original = "Maple Textiles"
        val separate = "Maple Textiles India Pvt Ltd"
        PartyMatch.useCatalog { if (it == PartyType.SUPPLIER) listOf(original, separate) else emptyList() }
        assertTrue(SharedDocumentMatch.bills("ab/1", setOf(separate), april, true, saved).choices.isEmpty())
    }
}
