package com.ota.desktop

import com.example.otaapplication.OrderFormData
import com.example.otaapplication.OrderItem
import com.example.otaapplication.data.AdviceLine
import com.example.otaapplication.data.BalanceSide
import com.example.otaapplication.data.Bill
import com.example.otaapplication.data.BuyerStatement
import com.example.otaapplication.data.ChequeDetails
import com.example.otaapplication.data.LineAmounts
import com.example.otaapplication.data.PaymentAdvice
import com.example.otaapplication.data.PaymentMode
import com.ota.desktop.pdf.AdvicePdf
import com.ota.desktop.pdf.OrderPdf
import com.ota.desktop.pdf.StatementPdf
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import java.io.File
import java.time.LocalDate
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PdfTest {
    private val out = File("build/pdf-samples").apply { mkdirs() }

    private fun render(pdf: File) = Loader.loadPDF(pdf).use { doc ->
        val r = PDFRenderer(doc)
        repeat(doc.numberOfPages) { i -> ImageIO.write(r.renderImageWithDPI(i, 110f), "png", File(out, "${pdf.nameWithoutExtension}-p${i + 1}.png")) }
        PDFTextStripper().getText(doc) to doc.numberOfPages
    }

    @Test
    fun orderPdfIsSmallAndComplete() {
        val data = OrderFormData(
            date = "08-11-2026", offerNo = "420261108001",
            buyer = "Shree Ganesh Garments\n12, Rajwada, Indore\nGSTIN 23ABCDE1234F1Z5",
            supplier = "Raymond Ltd\nThane, Maharashtra",
            items = listOf(
                OrderItem("1", "Cotton shirting 58\" white, design 4012", "250", "₹ 145", "M"),
                OrderItem("2", "Poly-viscose suiting, navy", "10", "3200", "T"),
                OrderItem("3", "Linen blend", "100 kg", "90", "")
            ),
            remarks = "Deliver before Diwali. Packing in bales.",
            deliveryReady = "15 days", transportTo = "Indore", cashPayment = "30 days", lessDisc = "2%", side = "Right"
        )
        val file = OrderPdf.write(data, File(out, "order-sample.pdf"))
        val (text, pages) = render(file)
        assertEquals(1, pages)
        assertTrue(file.length() < 45_000, "order PDF is ${file.length()} bytes")
        // Plain rates print as rupees with two decimals under a "RATES (₹)" header.
        listOf("ORDER FORM", "Offer No: 420261108001", "250 Mtr", "10 Than", "100 kg", "Shree Ganesh Garments", "Agent's Signature", "RATES (₹)",
            "145.00", "3,200.00", "90.00", "SINCE 1991")
            .forEach { assertTrue(it in text, "missing '$it'") }
        assertEquals("Order_420261108001.pdf", OrderPdf.fileFor(data).name)
    }

    @Test
    fun longOrderBreaksPages() {
        val items = (1..60).map { OrderItem("$it", "Item $it particulars that are long enough to wrap onto a second line in the cell", "${it * 10}", "100", "P") }
        val (_, pages) = render(OrderPdf.write(OrderFormData(offerNo = "4202611080099", items = items), File(out, "order-long.pdf")))
        assertTrue(pages >= 3)
    }

    @Test
    fun advicePdf() {
        val advice = PaymentAdvice(
            id = "a", adviceNo = "26270001", payDate = LocalDate.of(2026, 11, 8),
            buyer = "Shree Ganesh Garments", supplier = "Raymond Ltd", mode = PaymentMode.CHEQUE, reference = "004512",
            balanceAmount = 12500.0, balanceSide = BalanceSide.DR, remarks = "Balance next month.",
            lines = listOf(
                AdviceLine("l1", Bill("b1", "INV-2041", LocalDate.of(2026, 10, 2), 125000.0, lrNo = "LR 7781"), LineAmounts(100000.0, 2.0, 2500.0, 1000.0, null)),
                AdviceLine("l2", Bill("b2", "INV-2077", LocalDate.of(2026, 10, 20), 48000.0), LineAmounts(40000.0, null, null, null, 500.0))
            ),
            chequeDetails = ChequeDetails().with(ChequeDetails.Field.BANK, "Fixture Bank")
                .with(ChequeDetails.Field.DATE, "2026-11-08").with(ChequeDetails.Field.AMOUNT, "140000")
        )
        val file = AdvicePdf.write(advice, File(out, "advice-sample.pdf"))
        val (text, pages) = render(file)
        assertEquals(1, pages)
        assertTrue(file.length() < 200_000, "advice PDF is ${file.length()} bytes")
        listOf("PAYMENT ADVICE", "Advice No: PA-26270001", "(₹)", "INV-2041", "LR: LR 7781", "(2%)", "1,00,000.00", "₹ 12,500.00 Dr",
            "Cheque number: 004512", "Bank: Fixture Bank", "Cheque date: 2026-11-08", "Cheque amount (₹): 140000.00")
            .forEach { assertTrue(it in text, "missing '$it'") }
        assertEquals("PA-26270001.pdf", AdvicePdf.fileFor(advice).name)
        assertEquals("PA420261108001.pdf", AdvicePdf.fileFor(advice.copy(adviceNo = "PA420261108001")).name)
    }

    @Test
    fun advicePdfShowsClaimOthersAndOlderBillsInTemplateB() {
        val advice = PaymentAdvice(
            id = "a42", adviceNo = "26270042", payDate = LocalDate.of(2027, 1, 2),
            buyer = "Shree Ganesh Garments Private Limited\n12, Rajwada, Indore (M.P.)", supplier = "Raymond Ltd", mode = PaymentMode.ONLINE,
            reference = "UTR 402711893021", balanceAmount = 0.0, balanceSide = BalanceSide.DR, remarks = "",
            lines = listOf(
                AdviceLine("l1", Bill("b310", "INV-310", LocalDate.of(2026, 12, 12), 52500.0), LineAmounts(51450.0, 2.0, 1050.0)),
                AdviceLine("l2", Bill("b322", "INV-322", LocalDate.of(2026, 12, 18), 31200.0),
                    LineAmounts(29376.0, 2.0, 624.0, claim = 1200.0, claimNote = "3 pieces torn")),
                AdviceLine("l3", Bill("b101", "INV-101", LocalDate.of(2026, 10, 5), 40000.0),
                    LineAmounts(other = 123.0, otherNote = "Older bill settlement"), earlier = 39877.0)
            )
        )
        val file = AdvicePdf.write(advice, File(out, "advice-template-b.pdf"))
        val (raw, pages) = render(file)
        val text = raw.replace(Regex("\\s+"), " ")
        assertEquals(1, pages)
        assertTrue(file.length() < 60_000, "advice PDF is ${file.length()} bytes")
        listOf("OLDER BILLS SETTLED ON THIS ADVICE", "EARLIER SETTLED", "SETTLED NOW", "BALANCE LEFT", "39,877.00", "(Others)", "0.00 (Paid)",
            "Claim / defect ₹ 1,200.00", "(Bill INV-322: 3 pieces torn)", "Others ₹ 123.00", "(Older bill settlement - Bill INV-101)",
            "Total adjusted ₹ 83,823.00", "Bills covered: 2 + 1 older")
            .forEach { assertTrue(it in text, "missing '$it'") }
        // The claim reason is in the summary box now, not a "Claim / defect" heading under the table.
        assertTrue("Claim / defect Bill INV-322" !in text)
    }

    @Test
    fun adviceImagesAreShrunkAndAppendedAsPages() {
        // A large phone-camera-sized picture is stored as a small JPEG at most MAX_EDGE on its long edge.
        val photo = java.awt.image.BufferedImage(4000, 3000, java.awt.image.BufferedImage.TYPE_INT_RGB).apply {
            createGraphics().apply { color = java.awt.Color(40, 90, 160); fillRect(0, 0, 4000, 3000); color = java.awt.Color.WHITE; fillRect(400, 400, 3000, 1200); dispose() }
        }
        val picked = File(out, "cheque.png").also { ImageIO.write(photo, "png", it) }
        val stored = com.ota.desktop.data.AdviceImages.normalize(picked.readBytes())!!
        val read = ImageIO.read(stored.inputStream())
        assertEquals(1600 to 1200, read.width to read.height)
        assertEquals(null, com.ota.desktop.data.AdviceImages.normalize("not an image".toByteArray()))

        val advice = PaymentAdvice(
            id = "a7", adviceNo = "26270007", payDate = LocalDate.of(2027, 1, 2), buyer = "Ram Traders", supplier = "Shiv Mills",
            mode = PaymentMode.CHEQUE, reference = "004512", balanceAmount = null, balanceSide = null, remarks = "",
            lines = listOf(AdviceLine("l1", Bill("b1", "INV-1", LocalDate.of(2026, 12, 1), 1000.0), LineAmounts(paid = 1000.0)))
        )
        val file = AdvicePdf.write(advice, File(out, "advice-with-image.pdf"), images = listOf(stored, stored))
        val (text, pages) = render(file)
        assertEquals(3, pages)
        assertTrue("Attachment 2 of 2 (Cheque 004512)" in text.replace(Regex("\\s+"), " "), text)
        assertTrue(file.length() < 400_000, "advice PDF is ${file.length()} bytes")
        Loader.loadPDF(file).use { doc ->
            val resources = doc.getPage(1).resources
            assertEquals(1, resources.xObjectNames.count { resources.getXObject(it) is PDImageXObject })
        }
    }

    @Test
    fun statementPdfIsSmallAndShowsOpenBalances() {
        val date = LocalDate.of(2026, 12, 29)
        val rows = listOf(14L, 33L, 54L, 72L, 95L, 116L).mapIndexed { index, days ->
            BuyerStatement.Row(Bill("b$index", "INV-20${40 + index}", date.minusDays(days), 3200.0, settled = 1025.0),
                if (index % 2 == 0) "Raymond Limited Suiting and Shirting Fabrics Wholesale Depot" else "Arvind Textiles",
                1000.0, days)
        }
        val statement = BuyerStatement("Shree Ganesh Garments and Textile Manufacturing Private Limited", date, null, rows)
        val file = StatementPdf.write(statement, File(out, statement.fileName))
        val (text, pages) = render(file)
        assertEquals(1, pages)
        assertTrue(file.length() < 60_000, "statement PDF is ${file.length()} bytes")
        Loader.loadPDF(file).use { doc ->
            val resources = doc.getPage(0).resources
            assertTrue(resources.xObjectNames.none { resources.getXObject(it) is PDImageXObject })
        }
        listOf("BUYER STATEMENT", "Supplier: All suppliers", "Statement date: 29-12-2026", "INV-2040", "Wholesale Depot",
            "Amount (₹)", "Paid (₹)", "Balance (₹)", "2,175.00", "90+ days", "Total due", "13,050.00")
            .forEach { assertTrue(it in text, "missing '$it'") }
        val longer = statement.copy(rows = List(48) { rows[it % rows.size] })
        val (multiText, morePages) = render(StatementPdf.write(longer, File(out, "statement-multipage.pdf")))
        assertTrue(morePages > 1)
        assertTrue(Regex("Bill date").findAll(multiText).count() > 1)
        assertTrue("Total due" in multiText)
    }

    private val longBuyer = "Shree Shubh Laxmi Ganesh Garments and Textile Manufacturing Private Limited\n" +
        "12-A, Second Floor, Rajwada Main Road, Near Krishnapura Chhatri, Indore 452002, Madhya Pradesh\nGSTIN 23ABCDE1234F1Z5"
    private val longSupplier = "Raymond Limited (Textile Division) Suiting and Shirting Fabrics Wholesale Depot\n" +
        "Plot 156/H No. 2, Village Zadgaon, Ratnagiri Industrial Area, Thane, Maharashtra 400606"

    @Test
    fun longPartyNamesGrowTheBoxes() {
        val order = OrderFormData(
            date = "08-11-2026", offerNo = "26270001", buyer = longBuyer, supplier = longSupplier,
            items = listOf(OrderItem("1", "Cotton shirting", "250", "145", "M")), remarks = "Long names check."
        )
        val orderText = render(OrderPdf.write(order, File(out, "order-long-names.pdf"))).first.replace(Regex("\\s+"), " ")
        listOf("Madhya Pradesh", "GSTIN 23ABCDE1234F1Z5", "Thane, Maharashtra 400606", "PARTICULARS").forEach { assertTrue(it in orderText, "missing '$it'") }
        val advice = PaymentAdvice(
            id = "a", adviceNo = "26270002", payDate = LocalDate.of(2026, 11, 8), buyer = longBuyer, supplier = longSupplier,
            mode = PaymentMode.CHEQUE, reference = "004512", balanceAmount = null, balanceSide = null, remarks = "",
            lines = listOf(AdviceLine("l1", Bill("b1", "INV-2041", LocalDate.of(2026, 10, 2), 1000.0), LineAmounts(1000.0, null, null, null, null)))
        )
        val adviceText = render(AdvicePdf.write(advice, File(out, "advice-long-names.pdf"))).first.replace(Regex("\\s+"), " ")
        listOf("Madhya Pradesh", "GSTIN 23ABCDE1234F1Z5", "Thane, Maharashtra 400606", "PAYMENT MODE").forEach { assertTrue(it in adviceText, "missing '$it'") }
    }
}
