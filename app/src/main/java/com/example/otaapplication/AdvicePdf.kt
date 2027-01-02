package com.example.otaapplication

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.os.Environment
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.example.otaapplication.data.AdviceImageFiles
import com.example.otaapplication.data.AdviceTotals
import com.example.otaapplication.data.LineAmounts
import com.example.otaapplication.data.PaymentAdvice
import com.example.otaapplication.data.PaymentMath
import com.example.otaapplication.data.PaymentMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.NumberFormat
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Payment advice PDF, in the same style as the order form. Written to
 * Documents/OTA Orders/{year}/{Month}/Payment Advices/PA-{advice no}.pdf (replaced when regenerated).
 * Amounts are in rupees with two decimals; the amount column headers say so with "(₹)".
 */
object AdvicePdf {
    private const val PAGE_W = 595
    private const val PAGE_H = 842
    private const val LEFT = 40f
    private const val RIGHT = 555f
    private const val BOTTOM = 780f
    /** Attachment photos print at about this resolution; plenty to read a cheque or a receipt. */
    private const val PHOTO_DPI = 160
    private const val PHOTO_QUALITY = 80
    private val orange = Color.parseColor("#FF6F00")
    private val dateFormat = DateTimeFormatter.ofPattern("dd-MM-yyyy")
    private val money: NumberFormat = NumberFormat.getNumberInstance(Locale.forLanguageTag("en-IN")).apply {
        minimumFractionDigits = 2; maximumFractionDigits = 2
    }

    // Table columns: (header, left edge, right edge, right-aligned).
    private data class Col(val title: String, val x0: Float, val x1: Float, val numeric: Boolean)
    private val cols = listOf(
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
    private val olderBrown = Color.rgb(0x8A, 0x5A, 0x2B)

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

    fun fileFor(advice: PaymentAdvice): File {
        val month = advice.payDate.month.name.lowercase().replaceFirstChar { it.uppercase() }
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "OTA Orders/${advice.payDate.year}/$month/Payment Advices")
        return File(dir, AdviceNumber.fileName(advice.adviceNo))
    }

    /**
     * Writes the PDF; runs on a background thread. The advice's cheque / payment images (kept
     * on this phone only) follow as one page each after the advice page(s).
     */
    fun write(context: Context, advice: PaymentAdvice): File {
        val file = fileFor(advice).let { it.parentFile?.mkdirs(); PublicFiles.writable(it) }
        val store = AdviceImageFiles.forContext(context)
        val images = advice.images.mapNotNull { store.read(AdviceImageFiles.path(advice.id, it)) }
        FileOutputStream(file).use { it.write(pdfBytes(context, advice, images)) }
        return file
    }

    /** The advice pages followed by one page per stored image in [stored]. */
    internal fun pdfBytes(context: Context, advice: PaymentAdvice, stored: List<ByteArray>): ByteArray {
        val images = stored.map(::forPage)
        val base = render(context, advice, if (images.isEmpty()) emptyList() else null)
        val bytes = if (images.isEmpty()) base else try {
            PdfAppend.appendJpegPages(base, images.mapIndexed { i, img ->
                PdfAppend.Page(img, caption(advice, i, images.size))
            })
        } catch (e: IllegalArgumentException) {
            // Unexpected PDF structure: draw the images instead (bigger file, same pages).
            android.util.Log.w("AdvicePdf", "JPEG append failed, drawing images instead", e)
            render(context, advice, images)
        }
        return bytes
    }

    private fun caption(advice: PaymentAdvice, index: Int, count: Int) =
        "Payment Advice ${AdviceNumber.display(advice.adviceNo)} - Attachment ${index + 1} of $count (${advice.mode.label}" +
            (if (advice.reference.isNotBlank()) " ${advice.reference}" else "") + ")"

    /** The advice pages, plus [drawnImages] drawn as pages (null = none, appended later). */
    private fun render(context: Context, advice: PaymentAdvice, drawnImages: List<ByteArray>?): ByteArray {
        val doc = PdfDocument()
        val fontRegular = PdfFonts.regular(context)
        val fontBold = PdfFonts.bold(context)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = fontRegular }
        var pageNo = 1
        var page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNo).create())
        var canvas = page.canvas

        PdfMarks.drawLetterhead(context, canvas, "PAYMENT ADVICE", fontRegular, fontBold)

        paint.typeface = fontBold; paint.textAlign = Paint.Align.LEFT; paint.textSize = 11f
        canvas.drawText("Advice No: ${AdviceNumber.display(advice.adviceNo)}", LEFT, 135f, paint)
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText("Date: ${advice.payDate.format(dateFormat)}", RIGHT, 135f, paint)
        SharedPdfMarker.draw(canvas, fontRegular, SharedDocumentMatch.Kind.ADVICE, advice.adviceNo)

        // ---- Paid by / Paid to: long names wrap in full; both boxes grow to the taller one and everything below moves down.
        val partyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = fontRegular; textSize = 11f; typeface = fontRegular }
        val buyerLayout = layout(advice.buyer, 245, partyPaint)
        val supplierLayout = layout(advice.supplier, 245, partyPaint)
        val boxBottom = maxOf(195f, 166f + maxOf(buyerLayout.height, supplierLayout.height) + 5f)
        val shift = boxBottom - 195f
        paint.textAlign = Paint.Align.LEFT; paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f
        canvas.drawRect(LEFT, 145f, 297.5f, boxBottom, paint); canvas.drawRect(297.5f, 145f, RIGHT, boxBottom, paint)
        paint.style = Paint.Style.FILL; paint.textSize = 10f
        canvas.drawText("PAID BY (BUYER):", 45f, 160f, paint); canvas.drawText("PAID TO (SUPPLIER):", 302.5f, 160f, paint)
        drawLayout(canvas, buyerLayout, 45f, 166f)
        drawLayout(canvas, supplierLayout, 302.5f, 166f)

        // ---- Mode / reference
        paint.typeface = fontBold; paint.textSize = 10f
        canvas.drawText("PAYMENT MODE:", LEFT, 214f + shift, paint)
        paint.typeface = fontRegular
        val modeText = buildString {
            append(advice.mode.label)
            if (advice.reference.isNotBlank()) append("   ${advice.mode.referenceLabel.substringBefore(" (")}: ${advice.reference}")
        }
        canvas.drawText(modeText, LEFT + 88f, 214f + shift, paint)

        // ---- Bills table
        val cheque = advice.chequeDetails.displayFields().takeIf { advice.mode == PaymentMode.CHEQUE && it.isNotEmpty() }
            ?.let { fields ->
                layout(fields.joinToString("\n") { (label, value) -> "$label: $value" }, (RIGHT - LEFT).toInt(),
                    TextPaint(partyPaint).apply { textSize = 9f })
            }
        cheque?.let { drawLayout(canvas, it, LEFT, 221f + shift) }
        val tableTop = 226f + shift + (cheque?.height ?: 0)
        var y = tableTop
        fun header(columns: List<Col>, color: Int) {
            paint.style = Paint.Style.FILL; paint.color = color
            canvas.drawRect(LEFT, y, RIGHT, y + 22f, paint)
            paint.color = Color.WHITE; paint.typeface = fontBold; paint.textSize = 8.5f
            columns.forEach { c ->
                if (c.numeric) {
                    // Rupee columns: the title, with "(₹)" under it.
                    paint.textAlign = Paint.Align.RIGHT
                    canvas.drawText(c.title, c.x1 - 4f, y + 10f, paint)
                    canvas.drawText("(₹)", c.x1 - 4f, y + 19.5f, paint)
                }
                else { paint.textAlign = Paint.Align.LEFT; canvas.drawText(c.title, c.x0 + 4f, y + 15f, paint) }
            }
            paint.textAlign = Paint.Align.LEFT; paint.color = Color.BLACK
            y += 22f
        }
        var columns = cols
        var headerColor = orange
        var gridTop = y
        fun grid(bottom: Float) {
            paint.style = Paint.Style.STROKE; paint.color = Color.BLACK; paint.strokeWidth = 1f
            canvas.drawRect(LEFT, gridTop, RIGHT, bottom, paint)
            columns.drop(1).forEach { canvas.drawLine(it.x0, gridTop, it.x0, bottom, paint) }
            paint.style = Paint.Style.FILL
        }
        fun startPage() {
            doc.finishPage(page)
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNo).create())
            canvas = page.canvas
        }
        fun newPage() {
            grid(y)
            startPage()
            y = 50f; gridTop = y
            header(columns, headerColor)
        }
        fun num(col: Col, value: Double?, rowY: Float, bold: Boolean = false) {
            if (value == null) return
            paint.typeface = if (bold) fontBold else fontRegular; paint.textSize = 9f; paint.color = Color.BLACK
            paint.textAlign = Paint.Align.RIGHT
            canvas.drawText(money.format(value), col.x1 - 4f, rowY + 14f, paint)
            paint.textAlign = Paint.Align.LEFT; paint.typeface = fontRegular
        }
        fun small(text: String, x: Float, baseline: Float, size: Float = 7.5f) {
            paint.typeface = fontRegular; paint.textSize = size; paint.color = Color.DKGRAY; paint.textAlign = Paint.Align.RIGHT
            canvas.drawText(text, x, baseline, paint)
            paint.textSize = 9f; paint.color = Color.BLACK; paint.textAlign = Paint.Align.LEFT
        }
        fun rowLine() { paint.style = Paint.Style.STROKE; canvas.drawLine(LEFT, y, RIGHT, y, paint); paint.style = Paint.Style.FILL }
        val cellPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = fontRegular; textSize = 9f }
        val smallPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = fontRegular; textSize = 7.5f; color = Color.DKGRAY }

        // This advice's own bills; bills short-paid earlier and settled now follow in their own table.
        val (older, current) = advice.lines.partition { it.olderBill }
        if (current.isNotEmpty()) {
            header(cols, orange)
            gridTop = tableTop
            val billW = (cols[1].x1 - cols[1].x0 - 8).toInt()
            current.forEachIndexed { i, line ->
                val bill = line.bill
                val a = line.amounts
                val billNoLayout = layout(bill.billNo, billW, cellPaint)
                val lrLayout = bill.lrNo.takeIf { it.isNotBlank() }?.let { layout("LR: $it", billW, smallPaint) }
                val cdNote = a.cdPercent?.let { "(${trimPercent(it)}%)" }
                // TOTAL includes Others, which has no column; say so under it.
                val othersNote = a.other?.takeIf { it != 0.0 }?.let { "incl. Others" }
                val rowH = maxOf(20f, billNoLayout.height + (lrLayout?.height ?: 0) + 8f, if (cdNote != null || othersNote != null) 26f else 0f)
                if (y + rowH > BOTTOM) newPage()
                paint.style = Paint.Style.FILL; paint.color = Color.BLACK; paint.typeface = fontRegular; paint.textSize = 9f
                paint.textAlign = Paint.Align.LEFT
                canvas.drawText("${i + 1}", cols[0].x0 + 4f, y + 14f, paint)
                drawLayout(canvas, billNoLayout, cols[1].x0 + 4f, y + 5f)
                lrLayout?.let { drawLayout(canvas, it, cols[1].x0 + 4f, y + 5f + billNoLayout.height) }
                canvas.drawText(bill.billDate?.format(dateFormat).orEmpty(), cols[2].x0 + 4f, y + 14f, paint)
                num(cols[3], bill.amount, y); num(cols[4], a.paid, y); num(cols[5], a.cdAmount, y); num(cols[6], a.goodsReturn, y)
                num(cols[7], a.rateDiff, y); num(cols[8], a.claim, y); num(cols[9], a.settled, y)
                if (cdNote != null) small(cdNote, cols[5].x1 - 4f, y + 23f)
                if (othersNote != null) small(othersNote, cols[9].x1 - 4f, y + 23f)
                y += rowH
                rowLine()
            }
            val ct = AdviceTotals.of(current.map { it.amounts })
            if (y + 22f > BOTTOM) newPage()
            paint.style = Paint.Style.FILL; paint.color = Color.argb(28, 255, 111, 0)
            canvas.drawRect(LEFT, y, RIGHT, y + 22f, paint)
            paint.color = Color.BLACK; paint.typeface = fontBold; paint.textSize = 9f; paint.textAlign = Paint.Align.LEFT
            canvas.drawText("TOTAL", cols[1].x0 + 4f, y + 15f, paint)
            paint.textAlign = Paint.Align.RIGHT
            listOf(4 to ct.paid, 5 to ct.cashDiscount, 6 to ct.goodsReturn, 7 to ct.rateDiff, 8 to ct.claim, 9 to ct.settled).forEach { (col, v) ->
                canvas.drawText(money.format(v), cols[col].x1 - 4f, y + 15f, paint)
            }
            paint.textAlign = Paint.Align.LEFT
            y += 22f
            grid(y)
        }

        // ---- Older bills settled on this advice: what was settled before, now, and what is left.
        if (older.isNotEmpty()) {
            if (y + 14f + 22f + 30f + 22f > BOTTOM) { startPage(); y = 50f } else if (current.isNotEmpty()) y += 14f
            paint.style = Paint.Style.FILL; paint.color = Color.BLACK; paint.typeface = fontBold; paint.textSize = 9.5f; paint.textAlign = Paint.Align.LEFT
            canvas.drawText("OLDER BILLS SETTLED ON THIS ADVICE", LEFT, y + 8f, paint)
            y += 14f
            columns = olderCols; headerColor = olderBrown
            gridTop = y
            header(columns, headerColor)
            val billW = (olderCols[0].x1 - olderCols[0].x0 - 8).toInt()
            older.forEach { line ->
                val bill = line.bill
                val a = line.amounts
                val billNoLayout = layout(bill.billNo, billW, cellPaint)
                val lrLayout = bill.lrNo.takeIf { it.isNotBlank() }?.let { layout("LR: $it", billW, smallPaint) }
                val rowH = maxOf(30f, billNoLayout.height + (lrLayout?.height ?: 0) + 8f)
                if (y + rowH > BOTTOM) newPage()
                paint.style = Paint.Style.FILL; paint.color = Color.BLACK; paint.typeface = fontRegular; paint.textSize = 9f
                paint.textAlign = Paint.Align.LEFT
                drawLayout(canvas, billNoLayout, olderCols[0].x0 + 4f, y + 5f)
                lrLayout?.let { drawLayout(canvas, it, olderCols[0].x0 + 4f, y + 5f + billNoLayout.height) }
                canvas.drawText(bill.billDate?.format(dateFormat).orEmpty(), olderCols[1].x0 + 4f, y + 14f, paint)
                num(olderCols[2], bill.amount, y); num(olderCols[3], line.earlier, y); num(olderCols[4], a.settled, y, bold = true)
                small("(${settledParts(a)})", olderCols[4].x1 - 4f, y + 24f, 7f)
                val left = bill.amount?.let { PaymentMath.round2(it - line.earlier - a.settled) }
                paint.textAlign = Paint.Align.RIGHT
                canvas.drawText(left?.let { money.format(it) + if (kotlin.math.abs(it) < 0.005) "  (Paid)" else "" } ?: "—", olderCols[5].x1 - 4f, y + 14f, paint)
                paint.textAlign = Paint.Align.LEFT
                y += rowH
                rowLine()
            }
            grid(y)
        }

        // ---- Summary box, bottom right: every adjustment, with the claim reasons and Others remarks inside.
        val t = advice.totals
        val boxLeft = 320f
        val notePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = fontRegular; textSize = 8f; color = Color.DKGRAY }
        val noteW = (RIGHT - boxLeft - 22f).toInt()
        fun notes(lines: List<String>) = lines.takeIf { it.isNotEmpty() }?.let { layout(it.joinToString("\n"), noteW, notePaint) }
        val claimNotes = notes(advice.lines.filter { it.amounts.claim != null && it.amounts.claim != 0.0 }.map { l ->
            "(Bill ${l.bill.billNo}" + l.amounts.claimNote.trim().let { if (it.isEmpty()) ")" else ": $it)" }
        })
        val otherNotes = notes(advice.lines.filter { it.amounts.other != null && it.amounts.other != 0.0 }.map { l ->
            "(" + l.amounts.otherNote.trim().let { if (it.isEmpty()) "" else "$it - " } + "Bill ${l.bill.billNo})"
        })
        data class Entry(val label: String, val value: Double, val bold: Boolean = false, val note: StaticLayout? = null)
        val entries = listOfNotNull(
            Entry("Amount paid", t.paid, bold = true),
            Entry("Cash discount", t.cashDiscount),
            Entry("Goods return", t.goodsReturn),
            Entry("Rate difference", t.rateDiff),
            Entry("Claim / defect", t.claim, note = claimNotes).takeIf { t.claim != 0.0 },
            Entry("Others", t.other, note = otherNotes).takeIf { t.other != 0.0 }
        )
        val boxH = 30f + (entries.size + 1) * 16f + entries.sumOf { (it.note?.let { n -> n.height + 2 } ?: 0) }
        val remarksLayout = advice.remarks.takeIf { it.isNotBlank() }?.let {
            layout(it, (RIGHT - LEFT).toInt(), TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = fontRegular; textSize = 10f })
        }
        val summaryH = boxH + 20f + (remarksLayout?.let { it.height + 30f } ?: 0f) + 130f
        if (y + summaryH > BOTTOM) { startPage(); y = 60f } else y += 24f
        paint.style = Paint.Style.STROKE; paint.color = Color.BLACK; canvas.drawRect(boxLeft, y, RIGHT, y + boxH, paint); paint.style = Paint.Style.FILL
        var sy = y + 16f
        fun summary(label: String, value: String, bold: Boolean = false) {
            paint.typeface = if (bold) fontBold else fontRegular; paint.textSize = 10f; paint.color = Color.BLACK
            paint.textAlign = Paint.Align.LEFT; canvas.drawText(label, boxLeft + 8f, sy, paint)
            paint.textAlign = Paint.Align.RIGHT; canvas.drawText(value, RIGHT - 8f, sy, paint)
            sy += 16f
        }
        entries.forEach { e ->
            summary(e.label, "₹ ${money.format(e.value)}", e.bold)
            e.note?.let { drawLayout(canvas, it, boxLeft + 14f, sy - 13f); sy += it.height + 2f }
        }
        paint.style = Paint.Style.STROKE; canvas.drawLine(boxLeft, sy - 11f, RIGHT, sy - 11f, paint); paint.style = Paint.Style.FILL
        sy += 2f
        summary("Total adjusted", "₹ ${money.format(t.settled)}", bold = true)
        val balance = advice.balanceAmount?.let { "₹ ${money.format(it)} ${advice.balanceSide?.label.orEmpty()}".trim() } ?: "—"
        summary("Balance (Dr/Cr)", balance, bold = true)

        // Left of the summary box: count of bills.
        paint.textAlign = Paint.Align.LEFT; paint.typeface = fontBold; paint.textSize = 10f
        canvas.drawText("Bills covered: ${billsCovered(current.size, older.size)}", LEFT, y + 16f, paint)
        y = sy + 10f
        remarksLayout?.let {
            paint.typeface = fontBold; paint.textSize = 11f; paint.textAlign = Paint.Align.LEFT
            canvas.drawText("REMARKS:", LEFT, y + 10f, paint)
            drawLayout(canvas, it, LEFT, y + 16f)
            y += it.height + 30f
        }

        // ---- Signature
        val sigY = y + 110f
        paint.typeface = fontBold; paint.textSize = 10f; paint.textAlign = Paint.Align.LEFT
        paint.style = Paint.Style.STROKE; canvas.drawLine(415f, sigY, RIGHT, sigY, paint); paint.style = Paint.Style.FILL
        canvas.drawText("Agent's Signature", 445f, sigY + 15f, paint)
        PdfMarks.drawStamp(context, canvas, RectF(410f, sigY - 105f, 510f, sigY - 5f))

        doc.finishPage(page)
        drawnImages?.forEachIndexed { i, image ->
            pageNo++
            val imagePage = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNo).create())
            drawImagePage(context, imagePage.canvas, image, caption(advice, i, drawnImages.size))
            doc.finishPage(imagePage)
        }
        try {
            return ByteArrayOutputStream().also { doc.writeTo(it) }.toByteArray()
        } finally {
            doc.close()
        }
    }

    private fun drawImagePage(context: Context, canvas: android.graphics.Canvas, image: ByteArray, caption: String) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11f; color = Color.BLACK; typeface = PdfFonts.regular(context) }
        canvas.drawText(caption, LEFT, 51f, paint)
        val bitmap = AdviceImageImport.thumbnail(image, AdviceImageImport.MAX_EDGE) ?: return
        try {
            val boxW = RIGHT - LEFT
            val boxH = PAGE_H - 80f - 40f
            val scale = minOf(boxW / bitmap.width, boxH / bitmap.height)
            val w = bitmap.width * scale
            val h = bitmap.height * scale
            val left = LEFT + (boxW - w) / 2
            canvas.drawBitmap(bitmap, null, RectF(left, 70f, left + w, 70f + h), Paint(Paint.FILTER_BITMAP_FLAG))
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * The JPEG for an attachment page: the stored photo scaled down to about [PHOTO_DPI] at the
     * size it prints on the page, or the stored bytes when they are already about that small.
     * The stored photo itself is never changed.
     */
    internal fun forPage(jpeg: ByteArray): ByteArray {
        val (w, h) = runCatching { PdfAppend.jpegInfo(jpeg) }.getOrNull() ?: return jpeg
        val k = PdfAppend.fitScale(w, h) / 72f * PHOTO_DPI
        if (k > 0.85f) return jpeg
        val tw = maxOf(1, (w * k).roundToInt())
        val th = maxOf(1, (h * k).roundToInt())
        val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply {
            inSampleSize = Integer.highestOneBit(maxOf(1, minOf(w / tw, h / th)))
        }) ?: return jpeg
        val scaled = Bitmap.createScaledBitmap(decoded, tw, th, true)
        if (scaled !== decoded) decoded.recycle()
        return try {
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, PHOTO_QUALITY, out)
            out.toByteArray().takeIf { it.size < jpeg.size } ?: jpeg
        } finally {
            scaled.recycle()
        }
    }

    /** Opens the share sheet for a written PDF (WhatsApp, email, …). */
    fun share(context: Context, file: File, adviceNo: String) =
        PdfShare.share(context, file, "Payment Advice ${AdviceNumber.display(adviceNo)}", "Share payment advice")

    private fun trimPercent(value: Double): String =
        java.math.BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

    private fun layout(text: String, width: Int, paint: TextPaint, maxLines: Int = Int.MAX_VALUE): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(false)
            .setMaxLines(maxLines)
            .setEllipsize(if (maxLines == Int.MAX_VALUE) null else android.text.TextUtils.TruncateAt.END)
            .build()

    private fun drawLayout(canvas: android.graphics.Canvas, layout: StaticLayout, x: Float, y: Float) {
        canvas.save(); canvas.translate(x, y); layout.draw(canvas); canvas.restore()
    }
}
