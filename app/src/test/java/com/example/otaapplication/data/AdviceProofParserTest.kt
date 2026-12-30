package com.example.otaapplication.data

import com.example.otaapplication.cloud.OrderTable
import com.example.otaapplication.data.ChequeDetails.Field
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AdviceProofParserTest {
    @Test fun `reads labelled synthetic cheque without confusing drawer and payee`() {
        val scan = requireNotNull(AdviceProofParser.read(listOf(
            "Bank: Fixture Bank  Branch: Market Road", "Cheque date: 30/12/2026",
            "Pay to the order of Example Supplier", "Drawer: Example Drawer",
            "IFSC: TEST0000123", "Cheque no: 000123", "Amount: INR 1,20,050.50"
        )))
        assertEquals(PaymentMode.CHEQUE, scan.mode)
        assertEquals(AdviceProofParser.Reading("000123"), scan.reference)
        assertEquals(mapOf(
            Field.DATE to "2026-12-30", Field.BANK to "Fixture Bank", Field.BRANCH to "Market Road",
            Field.DRAWER to "Example Drawer", Field.IFSC to "TEST0000123", Field.AMOUNT to "120050.50"
        ), scan.fields.mapValues { it.value.text })
        assertTrue(scan.fields.values.none { it.lowConfidence })
    }

    @Test fun `flags inferred reads and never treats the MICR bank or account digits as the cheque number`() {
        val scan = requireNotNull(AdviceProofParser.read(listOf(
            "Fixture Bank", "Pay ____ or bearer", "3 0 1 2 2 0 2 6", "₹ 990.00",
            "000123 123456789 654321 31"
        )))
        assertEquals(AdviceProofParser.Reading("000123", lowConfidence = true), scan.reference)
        assertEquals(AdviceProofParser.Reading("2026-12-30", lowConfidence = true), scan.fields[Field.DATE])
        assertEquals(AdviceProofParser.Reading("990.00", lowConfidence = true), scan.fields[Field.AMOUNT])
        assertFalse(Field.DRAWER in scan.fields)
        assertNull(AdviceProofParser.read(listOf("Account number: 654321", "Balance: ₹ 500")))
    }

    @Test fun `maps transfers and cash to existing modes and leaves ambiguous proof for manual entry`() {
        for (rail in listOf("UPI", "NEFT", "RTGS", "IMPS")) {
            val scan = requireNotNull(AdviceProofParser.read(listOf("$rail successful", "Transaction ID: TEST001234")))
            assertEquals(PaymentMode.ONLINE, scan.mode)
            assertEquals(rail, scan.modeLabel)
            assertEquals("TEST001234", scan.reference?.text)
            assertTrue(scan.fields.isEmpty())
        }
        assertEquals(PaymentMode.CASH, AdviceProofParser.read(listOf("Paid in cash", "Receipt no: TEST41"))?.mode)
        assertNull(AdviceProofParser.read(listOf("NEFT", "Cheque no: 000123")))
    }

    @Test fun `sends only reviewed fields and tolerates an older row`() {
        val row = JSONObject("""{"id":"fixture","mode":"CHEQUE","reference":"000123","updated_at":"2026-12-30T00:00:00Z","client_updated_at":1}""")
        val old = OrderTable.ADVICES.parse(row).value
        assertNull(old.chequeDetails.toJson())
        val details = ChequeDetails().with(Field.AMOUNT, "120.5").with(Field.BANK, " Fixture Bank ")
        val payload = OrderTable.ADVICES.toJson(PendingRow("fixture", old.copy(chequeDetails = details), false, 1))
        assertEquals(setOf("bank", "amount"), payload.getJSONObject("cheque_details").keys().asSequence().toSet())
        assertEquals("120.50", payload.getJSONObject("cheque_details").getString("amount"))
        assertFalse(payload.has("images"))
        assertTrue(details.amountDiffers(120.49))
        assertFalse(details.amountDiffers(120.50))
        assertNotNull(ChequeDetails().with(Field.BANK, "é".repeat(256)).problem())
        assertNotNull(ChequeDetails().with(Field.DATE, "2026-02-29").problem())
    }
}
