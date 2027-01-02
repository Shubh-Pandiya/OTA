package com.ota.desktop.pdf

import com.example.otaapplication.AdviceNumber
import com.example.otaapplication.data.AdviceTotals
import com.example.otaapplication.data.LineAmounts
import com.example.otaapplication.data.PaymentAdvice
import com.example.otaapplication.data.PaymentMath
import com.example.otaapplication.data.PaymentMode
import com.ota.desktop.AppPaths
import com.ota.desktop.Money
import com.ota.desktop.data.AdviceImages
import com.ota.desktop.pdf.PdfKit.Companion.letterhead
import java.awt.Color
import java.io.File
import java.math.BigDecimal
import java.time.format.DateTimeFormatter

/** Payment advice PDF: a port of the phone's AdvicePdf, same layout and content. */
object AdvicePdf {
    private const val LEFT = 40f
    private const val RIGHT = 555f
    private const val BOTTOM = 780f
    private val dateFormat = DateTimeFormatter.ofPattern("dd-MM-yyyy")
    private val darkGray = Color(0x44, 0x44, 0x44)

    private data class Col(val title: String, val x0: Float, val x1: Float, val numeric: Boolean)
    private val cols = listOf(
        // Same columns as the phone's advice PDF.
        Col("S.No", 40f, 62f, false),
        Col("BILL NO", 62f, 130f, false),
        Col("BILL DATE", 130f, 184f, false),
        Col("BILL AMT", 184f, 246f, true),
        Col("PAID", 246f, 308f, true),
        Col("C.D.", 308f, 356f, true),
        Col("G.R.", 356f, 400f, true),
        Col("R.D.", 400f, 444f, true),
        Col("CLAIM", 444f, 494f, true),
        Col("TOTAL", 494f, 555f, true)
    )
    private val olderCols = listOf(
        Col("BILL NO", 40f, 120f, false),
        Col("BILL DATE", 120f, 184f, false),
        Col("BILL AMT", 184f, 256f, true),
        Col("EARLIER SETTLED", 256f, 352f, true),
        Col("SETTLED NOW", 352f, 430f, true),
        Col("BALANCE LEFT", 430f, 555f, true)
    )
    private val OLDER_BROWN = Color(0x8A, 0x5A, 0x2B)

    /** Same caption as the phone's attachment pages. */
    private fun caption(advice: PaymentAdvice, index: Int, count: Int) =
        "Payment Advice ${AdviceNumber.display(advice.adviceNo)} - Attachment ${index + 1} of $count (${advice.mode.label}" +
            (if (advice.reference.isNotBlank()) " ${advice.reference}" else "") + ")"

    /** "3", or "3 + 1 older" when older bills are settled too. */
    internal fun billsCovered(current: Int, older: Int) = when {
        older == 0 -> "$current"
        current == 0 -> "$older older"
        else -> "$current + $older older"
    }

    /** What a settled-now amount is made of, e.g. "Others" or "Paid, Others". */
    internal fun settledParts(a: LineAmounts) = listOfNotNull(
        "Paid".takeIf { a.paid != 0.0 }, "C.D.".takeIf { (a.cdAmount ?: 0.0) != 0.0 }, "G.R.".takeIf { (a.goodsReturn ?: 0.0) != 0.0 },
        "R.D.".takeIf { (a.rateDiff ?: 0.0) != 0.0 }, "Claim".takeIf { (a.claim ?: 0.0) != 0.0 }, "Others".takeIf { (a.other ?: 0.0) != 0.0 }
    ).joinToString(", ")

    /** Documents\OTA Orders\{year}\{Month}\Payment Advices\PA-{advice no}.pdf; replaced when regenerated. */
    fun fileFor(advice: PaymentAdvice, root: File = AppPaths.documents): File {
        val month = advice.payDate.month.name.lowercase().replaceFirstChar { it.uppercase() }
        return File(root, "${advice.payDate.year}/$month/Payment Advices/${AdviceNumber.fileName(advice.adviceNo)}")
    }

    /**
     * Writes the advice page(s), then one page per attached cheque / payment image ([images]: the
     * JPEGs kept on this laptop, by default read from [AdviceImages]).
     */
    fun write(
        advice: PaymentAdvice, file: File = fileFor(advice),
        images: List<ByteArray> = AdviceImages.read(advice.id, advice.images)
    ): File = PdfKit.create { pdf ->
        pdf.newPage()
        pdf.letterhead("PAYMENT ADVICE")
        pdf.text("Advice No: ${AdviceNumber.display(advice.adviceNo)}", LEFT, 135f, 11f, bold = true)
        pdf.text("Date: ${advice.payDate.format(dateFormat)}", RIGHT, 135f, 11f, bold = true, align = PdfKit.Align.RIGHT)

        // Long names wrap in full; both boxes grow to the taller one and everything below moves down.
        val buyer = pdf.block(advice.buyer, 245f, 11f)
        val supplier = pdf.block(advice.supplier, 245f, 11f)
        val boxBottom = maxOf(195f, 166f + maxOf(buyer.height, supplier.height) + 5f)
        pdf.strokeRect(LEFT, 145f, 297.5f, boxBottom, 1f); pdf.strokeRect(297.5f, 145f, RIGHT, boxBottom, 1f)
        pdf.text("PAID BY (BUYER):", 45f, 160f, 10f, bold = true)
        pdf.text("PAID TO (SUPPLIER):", 302.5f, 160f, 10f, bold = true)
        buyer.draw(45f, 166f)
        supplier.draw(302.5f, 166f)
        val shift = boxBottom - 195f

        pdf.text("PAYMENT MODE:", LEFT, 214f + shift, 10f, bold = true)
        val modeText = buildString {
            append(advice.mode.label)
            if (advice.reference.isNotBlank()) append("   ${advice.mode.referenceLabel.substringBefore(" (")}: ${advice.reference}")
        }
        pdf.text(modeText, LEFT + 88f, 214f + shift, 10f)

        val cheque = advice.chequeDetails.displayFields().takeIf { advice.mode == PaymentMode.CHEQUE && it.isNotEmpty() }
            ?.let { fields -> pdf.block(fields.joinToString("\n") { (label, value) -> "$label: $value" }, RIGHT - LEFT, 9f) }
        cheque?.draw(LEFT, 221f + shift)
        val tableTop = 226f + shift + (cheque?.height ?: 0f)
        var y = tableTop
        fun header(columns: List<Col>, color: Color) {
            pdf.fillRect(LEFT, y, RIGHT, y + 22f, color)
            columns.forEach { c ->
                if (c.numeric) {
                    // Rupee columns: the title, with "(₹)" under it.
                    pdf.text(c.title, c.x1 - 4f, y + 10f, 8.5f, bold = true, color = Color.WHITE, align = PdfKit.Align.RIGHT)
                    pdf.text("(₹)", c.x1 - 4f, y + 19.5f, 8.5f, bold = true, color = Color.WHITE, align = PdfKit.Align.RIGHT)
                }
                else pdf.text(c.title, c.x0 + 4f, y + 15f, 8.5f, bold = true, color = Color.WHITE)
            }
            y += 22f
        }
        var columns = cols
        var headerColor = PdfKit.ORANGE
        var gridTop = y
        fun grid(bottom: Float) {
            pdf.strokeRect(LEFT, gridTop, RIGHT, bottom, 1f)
            columns.drop(1).forEach { pdf.line(it.x0, gridTop, it.x0, bottom, 1f) }
        }
        fun newPage() {
            grid(y)
            pdf.newPage()
            y = 50f; gridTop = y
            header(columns, headerColor)
        }
        fun num(col: Col, value: Double?, rowY: Float, bold: Boolean = false) {
            if (value != null) pdf.text(Money.format(value), col.x1 - 4f, rowY + 14f, 9f, bold, align = PdfKit.Align.RIGHT)
        }

        // This advice's own bills; bills short-paid earlier and settled now follow in their own table.
        val (older, current) = advice.lines.partition { it.olderBill }
        if (current.isNotEmpty()) {
            header(cols, PdfKit.ORANGE)
            gridTop = tableTop
            val billW = cols[1].x1 - cols[1].x0 - 8
            current.forEachIndexed { i, line ->
                val bill = line.bill
                val a = line.amounts
                val billNo = pdf.block(bill.billNo, billW, 9f)
                val lr = bill.lrNo.takeIf { it.isNotBlank() }?.let { pdf.block("LR: $it", billW, 7.5f, color = darkGray) }
                val cdNote = a.cdPercent?.let { "(${BigDecimal.valueOf(it).stripTrailingZeros().toPlainString()}%)" }
                // TOTAL includes Others, which has no column; say so under it.
                val othersNote = a.other?.takeIf { it != 0.0 }?.let { "incl. Others" }
                val rowH = maxOf(20f, billNo.height + (lr?.height ?: 0f) + 8f, if (cdNote != null || othersNote != null) 26f else 0f)
                if (y + rowH > BOTTOM) newPage()
                pdf.text("${i + 1}", cols[0].x0 + 4f, y + 14f, 9f)
                billNo.draw(cols[1].x0 + 4f, y + 5f)
                lr?.draw(cols[1].x0 + 4f, y + 5f + billNo.height)
                pdf.text(bill.billDate?.format(dateFormat).orEmpty(), cols[2].x0 + 4f, y + 14f, 9f)
                num(cols[3], bill.amount, y); num(cols[4], a.paid, y); num(cols[5], a.cdAmount, y); num(cols[6], a.goodsReturn, y)
                num(cols[7], a.rateDiff, y); num(cols[8], a.claim, y); num(cols[9], a.settled, y)
                if (cdNote != null) pdf.text(cdNote, cols[5].x1 - 4f, y + 23f, 7.5f, color = darkGray, align = PdfKit.Align.RIGHT)
                if (othersNote != null) pdf.text(othersNote, cols[9].x1 - 4f, y + 23f, 7.5f, color = darkGray, align = PdfKit.Align.RIGHT)
                y += rowH
                pdf.line(LEFT, y, RIGHT, y, 1f)
            }
            val ct = AdviceTotals.of(current.map { it.amounts })
            if (y + 22f > BOTTOM) newPage()
            pdf.fillRect(LEFT, y, RIGHT, y + 22f, Color(255, 111, 0, 28))
            pdf.text("TOTAL", cols[1].x0 + 4f, y + 15f, 9f, bold = true)
            listOf(4 to ct.paid, 5 to ct.cashDiscount, 6 to ct.goodsReturn, 7 to ct.rateDiff, 8 to ct.claim, 9 to ct.settled).forEach { (col, v) ->
                pdf.text(Money.format(v), cols[col].x1 - 4f, y + 15f, 9f, bold = true, align = PdfKit.Align.RIGHT)
            }
            y += 22f
            grid(y)
        }

        // Older bills settled on this advice: what was settled before, now, and what is left.
        if (older.isNotEmpty()) {
            if (y + 14f + 22f + 30f + 22f > BOTTOM) { pdf.newPage(); y = 50f } else if (current.isNotEmpty()) y += 14f
            pdf.text("OLDER BILLS SETTLED ON THIS ADVICE", LEFT, y + 8f, 9.5f, bold = true)
            y += 14f
            columns = olderCols; headerColor = OLDER_BROWN
            gridTop = y
            header(columns, headerColor)
            val billW = olderCols[0].x1 - olderCols[0].x0 - 8
            older.forEach { line ->
                val bill = line.bill
                val a = line.amounts
                val billNo = pdf.block(bill.billNo, billW, 9f)
                val lr = bill.lrNo.takeIf { it.isNotBlank() }?.let { pdf.block("LR: $it", billW, 7.5f, color = darkGray) }
                val rowH = maxOf(30f, billNo.height + (lr?.height ?: 0f) + 8f)
                if (y + rowH > BOTTOM) newPage()
                billNo.draw(olderCols[0].x0 + 4f, y + 5f)
                lr?.draw(olderCols[0].x0 + 4f, y + 5f + billNo.height)
                pdf.text(bill.billDate?.format(dateFormat).orEmpty(), olderCols[1].x0 + 4f, y + 14f, 9f)
                num(olderCols[2], bill.amount, y); num(olderCols[3], line.earlier, y); num(olderCols[4], a.settled, y, bold = true)
                pdf.text("(${settledParts(a)})", olderCols[4].x1 - 4f, y + 24f, 7f, color = darkGray, align = PdfKit.Align.RIGHT)
                val left = bill.amount?.let { PaymentMath.round2(it - line.earlier - a.settled) }
                pdf.text(
                    left?.let { Money.format(it) + if (kotlin.math.abs(it) < 0.005) "  (Paid)" else "" } ?: "—",
                    olderCols[5].x1 - 4f, y + 14f, 9f, align = PdfKit.Align.RIGHT
                )
                y += rowH
                pdf.line(LEFT, y, RIGHT, y, 1f)
            }
            grid(y)
        }

        // Summary box, bottom right: every adjustment, with the claim reasons and Others remarks inside.
        val t = advice.totals
        val boxLeft = 320f
        val noteW = RIGHT - boxLeft - 22f
        fun notes(lines: List<String>) = lines.takeIf { it.isNotEmpty() }?.let { pdf.block(it.joinToString("\n"), noteW, 8f, color = darkGray) }
        val claimNotes = notes(advice.lines.filter { it.amounts.claim != null && it.amounts.claim != 0.0 }.map { l ->
            "(Bill ${l.bill.billNo}" + l.amounts.claimNote.trim().let { if (it.isEmpty()) ")" else ": $it)" }
        })
        val otherNotes = notes(advice.lines.filter { it.amounts.other != null && it.amounts.other != 0.0 }.map { l ->
            "(" + l.amounts.otherNote.trim().let { if (it.isEmpty()) "" else "$it - " } + "Bill ${l.bill.billNo})"
        })
        data class Entry(val label: String, val value: Double, val bold: Boolean = false, val note: PdfKit.Block? = null)
        val entries = listOfNotNull(
            Entry("Amount paid", t.paid, bold = true),
            Entry("Cash discount", t.cashDiscount),
            Entry("Goods return", t.goodsReturn),
            Entry("Rate difference", t.rateDiff),
            Entry("Claim / defect", t.claim, note = claimNotes).takeIf { t.claim != 0.0 },
            Entry("Others", t.other, note = otherNotes).takeIf { t.other != 0.0 }
        )
        val boxH = 30f + (entries.size + 2) * 16f - 16f + entries.sumOf { (it.note?.height?.plus(2f) ?: 0f).toDouble() }.toFloat()
        val remarks = advice.remarks.takeIf { it.isNotBlank() }?.let { pdf.block(it, RIGHT - LEFT, 10f) }
        val summaryH = boxH + 20f + (remarks?.let { it.height + 30f } ?: 0f) + 130f
        if (y + summaryH > BOTTOM) { pdf.newPage(); y = 60f } else y += 24f
        pdf.strokeRect(boxLeft, y, RIGHT, y + boxH, 1f)
        var sy = y + 16f
        fun summary(label: String, value: String, bold: Boolean = false) {
            pdf.text(label, boxLeft + 8f, sy, 10f, bold)
            pdf.text(value, RIGHT - 8f, sy, 10f, bold, align = PdfKit.Align.RIGHT)
            sy += 16f
        }
        entries.forEach { e ->
            summary(e.label, "₹ ${Money.format(e.value)}", e.bold)
            e.note?.let { it.draw(boxLeft + 14f, sy - 13f); sy += it.height + 2f }
        }
        pdf.line(boxLeft, sy - 11f, RIGHT, sy - 11f, 1f)
        sy += 2f
        summary("Total adjusted", "₹ ${Money.format(t.settled)}", bold = true)
        val balance = advice.balanceAmount?.let { "₹ ${Money.format(it)} ${advice.balanceSide?.label.orEmpty()}".trim() } ?: "—"
        summary("Balance (Dr/Cr)", balance, bold = true)
        pdf.text("Bills covered: ${billsCovered(current.size, older.size)}", LEFT, y + 16f, 10f, bold = true)
        y = sy + 10f
        remarks?.let {
            pdf.text("REMARKS:", LEFT, y + 10f, 11f, bold = true)
            it.draw(LEFT, y + 16f)
            y += it.height + 30f
        }

        val sigY = y + 110f
        pdf.line(415f, sigY, RIGHT, sigY, 1f)
        pdf.text("Agent's Signature", 445f, sigY + 15f, 10f, bold = true)
        pdf.mark(Marks.stamp, 410f, sigY - 105f, 100f, Color.BLACK)
        images.forEachIndexed { i, jpeg -> runCatching { pdf.imagePage(jpeg, caption(advice, i, images.size)) } }
        pdf.save(file)
        file
    }
}
