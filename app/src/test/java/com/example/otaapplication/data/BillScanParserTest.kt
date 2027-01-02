package com.example.otaapplication.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class BillScanParserTest {
    private val today = LocalDate.of(2026, 7, 1)

    // Rows as the scanner builds them: one per printed line, columns two spaces apart.
    private val intraState = listOf(
        "TAX INVOICE",
        "M/S SHYAM GARMENTS PVT. LTD.  ORIGINAL FOR RECIPIENT",
        "12, Cloth Market, Surat  GSTIN: 24ABCDE1234F1Z5",
        "Invoice No. : SG/245/26-27  Dated : 14-06-2026",
        "Bill To: Ram Textiles, Indore  LR Date: 18/06/2026",
        "Sr  Description of Goods  HSN  Qty  Unit  Rate  Amount",
        "1  Cotton Shirting White  5208  120.50  Mtr  95.00  11,447.50",
        "2  Poly Viscose Suiting  5515  2 Than  80 Mtrs  210.00  16,800.00",
        "Total Qty 200.50  28,247.50",
        "Less: Cash Discount 2%  564.95",
        "Taxable Value  27,682.55",
        "CGST @ 2.5%  692.06",
        "SGST @ 2.5%  692.06",
        "Round off  -0.67",
        "Grand Total  ₹ 29,066.00",
        "Rupees Twenty Nine Thousand Sixty Six Only",
        "For SHYAM GARMENTS"
    )

    @Test
    fun readsAnIntraStateGstInvoice() {
        val r = BillScanParser.parse(intraState, today)
        assertEquals("SG/245/26-27", r.billNo)
        assertEquals(LocalDate.of(2026, 6, 14), r.date)
        assertEquals(5.0, r.gstPercent)
        assertEquals(29066.0, r.amount)
        assertEquals(2, r.items.size)
        with(r.items[0]) {
            assertEquals("Cotton Shirting White", particulars)
            assertEquals("120.5", quantity)
            assertEquals("95", rate)
            assertEquals("M", unit)
            assertEquals("1", serialNo)
        }
        with(r.items[1]) {
            assertEquals("Poly Viscose Suiting", particulars)
            assertEquals("80", quantity)
            assertEquals("210", rate)
            assertEquals("M", unit)
        }
        assertEquals(1, r.discounts.size)
        assertEquals(DiscountKind.CASH, r.discounts[0].kind)
        assertEquals("2", r.discounts[0].percent)
        assertEquals("564.95", r.discounts[0].amount)
    }

    @Test
    fun readsIgstAndTextDatesAndLeavesTheRestBlank() {
        val r = BillScanParser.parse(
            listOf(
                "Raymond Ltd Mumbai",
                "Bill No 7781  Date: 3 Jun 2026",
                "Worsted Suiting  10 Pcs  1,250  12,500.00",
                "IGST 5%  625.00",
                "Invoice Total  13,125"
            ), today
        )
        assertEquals("7781", r.billNo)
        assertEquals(LocalDate.of(2026, 6, 3), r.date)
        assertEquals(5.0, r.gstPercent)
        assertEquals(13125.0, r.amount)
        assertEquals("P", r.items.single().unit)
        assertTrue(r.discounts.isEmpty())

        val blank = BillScanParser.parse(listOf("Thank you for your business"), today)
        assertTrue(blank.isEmpty)
        assertNull(BillScanParser.gst(listOf("GST 7%")))
    }

    @Test
    fun suggestsASupplierOnlyOnAClearSingleMatch() {
        val catalog = listOf("Shyam Garments", "Ram Textiles", "Shree Ram Textiles", "Sajan Shree Aparels", "Sajan Shree Aparels India Pvt Ltd")
        assertEquals("Shyam Garments", BillScanParser.supplier(intraState, catalog))
        // "Shree Ram Textiles" is its own party, never "Ram Textiles".
        assertEquals("Shree Ram Textiles", BillScanParser.supplier(listOf("SHREE RAM TEXTILES SURAT", "Invoice No 5"), catalog))
        assertEquals("Sajan Shree Aparels India Pvt Ltd", BillScanParser.supplier(listOf("Sajan Shree Aparels India", "Invoice"), catalog))
        // Two different parties on the page: no guess.
        assertNull(BillScanParser.supplier(listOf("Shyam Garments", "Ram Textiles Indore"), catalog))
        assertNull(BillScanParser.supplier(listOf("Unknown Mills"), catalog))
    }

    @Test
    fun refusesUnlabeledLookalikesAndDoesNotTreatBuyerAsSupplier() {
        val catalog = listOf("Fixture Weaves Ltd", "Fixture Weaves Pvt Ltd")
        assertNull(BillScanParser.supplier(listOf("Fixture Weaves Surat"), catalog))
        assertNull(BillScanParser.supplier(listOf("TAX INVOICE", "Billed To:", "Fixture Weaves Ltd"), catalog))
        assertEquals("Fixture Weaves Ltd", BillScanParser.supplier(listOf("Fixture Weaves Ltd", "For Fixture Weaves"), catalog))
    }

    @Test
    fun doesNotUseDispatchDatesOrASingleLearnedRateOnMixedInvoices() {
        val profile = ScanProfile("fixture", bills = 1, gstPercents = mapOf("5" to 1))
        val result = BillScanParser.parse(listOf(
            "Invoice No: 1/26-27",
            "LR Date: 20/06/2026",
            "Due Date: 30/06/2026",
            "Taxable Value  IGST %  IGST Amount",
            "1,000.00  5.00  50.00",
            "500.00  18.00  90.00"
        ), today, profile)
        assertEquals("1/26-27", result.billNo)
        assertNull(result.date)
        assertNull(result.gstPercent)
    }

    @Test
    fun doesNotTreatTotalDiscountAsInvoiceAmount() {
        val result = BillScanParser.parse(listOf("Total Discount: 280"), today)
        assertEquals("280", result.discounts.single().amount)
        assertNull(result.amount)
    }

    @Test
    fun onlyRecoversACommaDecimalRateWhenThePrintedLineBalances() {
        val header = "Material  UQC  Qty.  Basic Rate  Line Amount"
        val items = BillScanParser.items(listOf(
            header,
            "Cotton  Than  7  125,50  878.50",
            "Linen  Pcs  23  212,50  5311.25",
            "Poplin  Set  8  1,250  10000.00"
        ))
        assertEquals(listOf("125.5", "1250"), items.map { it.rate })
    }

    @Test
    fun doesNotAppendAContinuationAfterTheItemTableEnds() {
        val items = BillScanParser.items(listOf(
            "Material  UQC  Qty  Basic Rate  Line Amount",
            "Cotton  Than  7  125.00  875.00",
            "/ Shade Indigo",
            "Subtotal  875.00",
            "/ Authorised Signatory"
        ))
        assertEquals("Cotton / Shade Indigo", items.single().particulars)
    }
}
