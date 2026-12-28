package com.example.otaapplication

import com.example.otaapplication.data.BuyerStatement
import java.text.NumberFormat
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Common statement pagination and table geometry; both writers keep text and marks as vectors. */
object StatementLayout {
    private const val LEFT = 40f
    private const val RIGHT = 555f
    private const val BOTTOM = 775f
    private const val SIZE = 9f
    private const val LINE = 12f
    private const val PAD = 5f
    private const val PAGE_TOP = 131f
    private const val TABLE_HEADER = 22f
    private val edges = listOf(LEFT, 106f, 166f, 319f, 381f, 443f, 507f, RIGHT)
    private val headers = listOf("Bill no", "Bill date", "Supplier", "Amount (₹)", "Paid (₹)", "Balance (₹)", "Days out")
    private val dateFormat = DateTimeFormatter.ofPattern("dd-MM-uuuu", Locale.ROOT)

    interface Page {
        fun start()
        fun finish()
        fun box(left: Float, top: Float, right: Float, bottom: Float)
        fun wrap(value: String, width: Float, size: Float): List<String>
        fun text(value: String, x: Float, baseline: Float, size: Float, bold: Boolean = false, right: Boolean = false)
    }

    fun draw(statement: BuyerStatement, page: Page, phoneRecords: Boolean = false) = with(page) {
        val money = NumberFormat.getNumberInstance(Locale.forLanguageTag("en-IN")).apply {
            minimumFractionDigits = 2
            maximumFractionDigits = 2
        }
        fun amount(value: Double?) = value?.let(money::format) ?: "—"
        var y = 0f
        var pageNumber = 0
        fun startPage() {
            start()
            pageNumber++
            y = PAGE_TOP
        }
        fun endPage() {
            if (phoneRecords) text("Based on records on this phone", LEFT, 800f, SIZE)
            text("Page $pageNumber", RIGHT, 800f, SIZE, right = true)
            finish()
        }
        fun nextPage() {
            endPage()
            startPage()
        }

        fun boxed(lines: List<String>, left: Float = LEFT, right: Float = RIGHT) {
            for (chunk in lines.chunked(40)) {
                val height = LINE * chunk.size + 2 * PAD
                if (y + height > BOTTOM) nextPage()
                box(left, y, right, y + height)
                chunk.forEachIndexed { index, line -> text(line, left + PAD, y + PAD + SIZE + index * LINE, SIZE) }
                y += height
            }
        }

        fun tableHeader() {
            headers.forEachIndexed { index, label ->
                box(edges[index], y, edges[index + 1], y + TABLE_HEADER)
                text(label, edges[index] + PAD, y + 14f, SIZE, bold = true)
            }
            y += TABLE_HEADER
        }

        startPage()
        text("Statement date: ${statement.date.format(dateFormat)}", RIGHT, y, SIZE, right = true)
        y += 9f
        boxed(wrap("Buyer: ${statement.buyer}", RIGHT - LEFT - 2 * PAD, SIZE) +
            wrap("Supplier: ${statement.supplier ?: "All suppliers"}", RIGHT - LEFT - 2 * PAD, SIZE))
        y += 12f
        if (y + TABLE_HEADER + LINE + 2 * PAD > BOTTOM) nextPage()
        tableHeader()

        if (statement.rows.isEmpty()) boxed(listOf("No open bills."))
        for (row in statement.rows) {
            val values = listOf(row.bill.billNo, row.bill.billDate?.format(dateFormat) ?: "—",
                row.supplier.ifBlank { "—" }, amount(row.bill.amount), amount(row.paid), amount(row.due),
                row.days?.toString() ?: "—")
            val columns = values.mapIndexed { index, value -> wrap(value, edges[index + 1] - edges[index] - 2 * PAD, SIZE) }
            val lineCount = columns.maxOf { it.size }.coerceAtLeast(1)
            var startLine = 0
            while (startLine < lineCount) {
                val remaining = lineCount - startLine
                val available = ((BOTTOM - y - 2 * PAD) / LINE).toInt()
                val fullPage = ((BOTTOM - PAGE_TOP - TABLE_HEADER - 2 * PAD) / LINE).toInt()
                if (available < minOf(remaining, fullPage)) {
                    nextPage()
                    tableHeader()
                }
                val count = minOf(remaining, ((BOTTOM - y - 2 * PAD) / LINE).toInt())
                val height = count * LINE + 2 * PAD
                columns.forEachIndexed { index, lines ->
                    val numeric = index >= 3
                    box(edges[index], y, edges[index + 1], y + height)
                    for (line in 0 until count) {
                        lines.getOrNull(startLine + line)?.let {
                            text(it, if (numeric) edges[index + 1] - PAD else edges[index] + PAD,
                                y + PAD + SIZE + line * LINE, SIZE, right = numeric)
                        }
                    }
                }
                y += height
                startLine += count
            }
        }

        val ageing = BuyerStatement.Age.entries.filter { it != BuyerStatement.Age.UNDATED || it in statement.ageing }
        if (y + 42f + 20f * (ageing.size + 1) + 32f > BOTTOM) nextPage()
        y += 22f
        text("Ageing summary", LEFT, y, 11f, bold = true)
        text("Balance (₹)", RIGHT - PAD, y, SIZE, bold = true, right = true)
        y += 7f
        fun totalRow(label: String, value: Double, bold: Boolean = false) {
            box(LEFT, y, RIGHT, y + 20f)
            text(label, LEFT + PAD, y + 13f, SIZE, bold)
            text(amount(value), RIGHT - PAD, y + 13f, SIZE, bold, right = true)
            y += 20f
        }
        ageing.forEach { age -> totalRow(age.label, statement.ageing[age] ?: 0.0) }
        totalRow("Total due", statement.totalDue, bold = true)
        text("Paid shows payments received; balances also account for other adjustments.", LEFT, y + 13f, 8f)
        if (statement.rows.any { it.due == null }) {
            text("Bills with unknown amounts are not included in the total due.", LEFT, y + 25f, 8f)
        }
        endPage()
    }
}
