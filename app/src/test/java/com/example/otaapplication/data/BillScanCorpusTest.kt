package com.example.otaapplication.data

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.time.LocalDate

@RunWith(Parameterized::class)
class BillScanCorpusTest(caseName: String) {
    private val fixture = fixtures.getValue(caseName)
    private val result = BillScanParser.parse(fixture.rows, LocalDate.of(2026, 8, 1))

    @Test fun number() = assertEquals(fixture.number, result.billNo)
    @Test fun date() = assertEquals(LocalDate.of(2026, 7, fixture.day), result.date)
    @Test fun supplier() = assertEquals(fixture.supplier, BillScanParser.supplier(fixture.rows, fixture.catalog))
    @Test fun items() = assertEquals(fixture.items, result.items.map { listOf(it.particulars, it.quantity, it.unit, it.rate) })
    @Test fun gst() = assertEquals(fixture.gst, result.gstPercent)
    @Test fun total() = assertEquals(fixture.amount, result.amount)
    @Test fun discount() = assertEquals(fixture.discount, result.discounts.map { it.percent to it.amount })

    private data class Fixture(
        val rows: List<String>, val number: String, val day: Int, val supplier: String,
        val catalog: List<String>, val items: List<List<String>>, val gst: Double?, val amount: Double,
        val discount: List<Pair<String, String>> = emptyList()
    )

    companion object {
        // Synthetic OCR rows based on public GST goods layouts (tallysolutions.com/gst/gst-invoice/),
        // with invented names, GSTIN placeholders, textile units, and dispatch fields.
        private val fixtures = mapOf(
            "interstate-columnar" to Fixture(
                listOf(
                    "TAX INVOICE",
                    "Seller: Fixture Jacquard Works  Bill To: Fixture Twill Studio",
                    "GSTIN: 24XXXXX0000X1Z0",
                    "Invoice #  JQ_107/26-27  Invoice Date: 2026-07-08",
                    "Transport: Fixture Freight  LR No: 8041  LR Date: 09/07/2026",
                    "Sr  Description  HSN/SAC  Quantity  UOM  Rate  Taxable Value",
                    "1  Jacquard Fabric  5801  15  MTR  240.00  3,600.00",
                    "Trade Disc.: ₹180.00",
                    "Taxable Value  3,420.00",
                    "IGST @ 5%  171.00",
                    "Total Invoice Value  ₹3,591.00"
                ), "JQ_107/26-27", 8, "Fixture Jacquard Works",
                listOf("Fixture Jacquard Works", "Fixture Twill Studio"),
                listOf(listOf("Jacquard Fabric", "15", "M", "240")), 5.0, 3591.0,
                listOf("" to "180")
            ),
            "intrastate-discounted" to Fixture(
                listOf(
                    "TAX INVOICE",
                    "Fixture Muslin House Pvt Ltd",
                    "GSTIN: 24XXXXX0000X1Z0",
                    "Invoice No.  Date of Issue",
                    "MH/7  13-Jul-2026",
                    "Consignee: Fixture Twill Studio",
                    "Sr  Particulars  HSN  Qty  Unit  Rate  Disc %  Taxable Value",
                    "1  Soft Muslin  5208  4  Than  700.00  10%  2,520.00",
                    "CGST Rate 2.5%  63.00  SGST Rate 2.5%  63.00",
                    "Net Payable",
                    "₹ 2,646.00"
                ), "MH/7", 13, "Fixture Muslin House Pvt Ltd",
                listOf("Fixture Muslin House Ltd", "Fixture Muslin House Pvt Ltd", "Fixture Twill Studio"),
                listOf(listOf("Soft Muslin", "4", "T", "700")), 5.0, 2646.0,
                listOf("" to "280")
            ),
            "dispatch-and-tax-summary" to Fixture(
                listOf(
                    "Fixture Twill Studio",
                    "GSTIN: 27XXXXX0000X1Z0",
                    "LR No: LR-891  LR Date: 12/07/2026",
                    "Inv. No: TS/301  Inv. Date: 11/07/2026",
                    "Buyer: Fixture Jacquard Works",
                    "Description of Goods  HSN  Qty  Rate  Amount",
                    "Twill Sample Pack  5209  12Pcs  100.00  1,200.00",
                    "Taxable Value  IGST %  IGST Amount",
                    "1,200.00  5.00  60.00",
                    "Grand Total  12 Pcs  1,260.00"
                ), "TS/301", 11, "Fixture Twill Studio",
                listOf("Fixture Twill Studio", "Fixture Jacquard Works"),
                listOf(listOf("Twill Sample Pack", "12", "P", "100")), 5.0, 1260.0
            )
        )

        @JvmStatic @Parameterized.Parameters(name = "{0}")
        fun cases() = fixtures.keys.toList()
    }
}
