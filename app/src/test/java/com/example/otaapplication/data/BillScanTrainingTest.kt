package com.example.otaapplication.data

import com.example.otaapplication.OrderItem
import com.example.otaapplication.QtyUnit
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.random.Random

class BillScanTrainingTest {
    private val today = LocalDate.of(2026, 8, 1)
    private val fields = listOf("supplier", "bill_no", "date", "profile_gstin", "qty", "unit", "rate",
        "description", "discount", "gst_pct", "total", "all_fields")

    private data class Bill(
        val supplier: String,
        val gstin: String,
        val confirmed: ScanLearning.Confirmed,
        val discount: Double,
        val printed: List<String>,
        val rows: List<String>
    )

    @Test fun evaluateSyntheticInvoices() {
        val output = System.getenv("OTA_SCAN_REPORT")?.let(::File)
        val split = System.getenv("OTA_SCAN_SPLIT") ?: "dev"
        require(split in setOf("dev", "holdout"))
        val seed = if (split == "dev") 20260811 else 20261119
        val random = Random(seed)
        val samples = if (split == "dev") 60 else 40
        val corpus = List(12) { layout -> List(samples) { index -> bill(random, seed, layout, index) } }
        val catalog = corpus.map { it.first().supplier } + "Demo Retail Buyer"
        val counts = IntArray(fields.size)
        val report = mutableListOf("split,layout,bills," + fields.joinToString(","))
        corpus.forEachIndexed { layout, bills ->
            val hits = IntArray(fields.size)
            for ((index, bill) in bills.withIndex()) {
                val expected = bill.confirmed
                val read = BillScanParser.parse(bill.rows, today)
                val profile = ScanLearning.learn(null, bill.supplier, bill.rows, read, expected)
                val supplier = BillScanParser.supplier(bill.rows, catalog)
                if (layout == 11 && index % 4 == 0) assertNull("Cropped supplier name", supplier)
                if (layout >= 10 && index % 4 == 1) assertNull("Cropped invoice total", read.amount)
                val values = listOf(
                    supplier == bill.supplier,
                    read.billNo == expected.billNo, read.date == expected.date, profile.gstin == bill.gstin,
                    read.items.map { it.quantity } == expected.items.map { it.quantity },
                    read.items.map { it.unit } == expected.items.map { it.unit },
                    read.items.map { it.rate } == expected.items.map { it.rate },
                    read.items.map { it.particulars } == expected.items.map { it.particulars },
                    read.discounts.map { it.amount.toDoubleOrNull() } ==
                        (if (bill.discount == 0.0) emptyList() else listOf(bill.discount)),
                    read.gstPercent == expected.gstPercent, read.amount == expected.amount
                )
                (values + values.all { it }).forEachIndexed { i, ok -> if (ok) hits[i]++ }
            }
            hits.forEachIndexed { i, count -> counts[i] += count }
            report += "$split,$layout,$samples," + hits.joinToString(",")
        }
        report += "$split,ALL,${corpus.size * samples}," + counts.joinToString(",")
        output?.writeText(report.joinToString("\n", postfix = "\n"))
        println(report.last())
        val floor = System.getenv("OTA_SCAN_MEASURE_ONLY") != "1"
        if (floor) {
            assertTrue("Too few complete scans: ${report.last()}", counts.last() * 100 >= corpus.size * samples * 90)
            assertTrue("A field fell below 95%: ${report.last()}", counts.dropLast(1).all { it * 100 >= corpus.size * samples * 95 })
        }
        if (split == "holdout" && output != null) {
            listOf(0, 3, 8, 10).forEach { layout ->
                output.resolveSibling("synthetic-bill-$layout.svg").writeText(artwork(corpus[layout].first(), layout))
            }
        }
    }

    @Test fun correctionsGeneralizeToLaterInvoices() {
        data class Supplier(val id: Int) {
            val name = "SIM Loom House $id"
            fun invoice(i: Int): List<String> = listOf(
                name, "Model Road, Surat", "Buyer: Demo Retail Buyer", "Our Ref  LM$id/$i  Dt 05/0${2 + i}/2026",
                "Cotn Shrtng  ${20 + i}  pcz  1OO  ${(20 + i) * 100}", "Tax 5%",
                "Net Payble  ${((20 + i) * 105).toString().replace('0', 'O')}"
            )
            fun confirmed(i: Int) = ScanLearning.Confirmed(
                "LM$id/$i", LocalDate.of(2026, 5, 2 + i), listOf(
                    OrderItem(particulars = "Cotton Shirting", quantity = (20 + i).toString(), rate = "100", unit = "P")
                ), 5.0, (20 + i) * 105.0
            )
        }
        val hits = IntArray(6)
        repeat(24) { id ->
            val supplier = Supplier(id)
            var profile: ScanProfile? = null
            for (round in hits.indices) {
                val shown = supplier.invoice(3)
                val expected = supplier.confirmed(3)
                val read = BillScanParser.parse(shown, today, profile)
                if (read.billNo == expected.billNo && read.date == expected.date && read.amount == expected.amount &&
                    read.gstPercent == expected.gstPercent &&
                    read.items.map { it.copy(serialNo = "", key = 0) } ==
                    expected.items.map { it.copy(serialNo = "", key = 0) }) hits[round]++
                val i = if (round % 2 == 0) 0 else 2
                val corrected = supplier.invoice(i)
                profile = ScanLearning.learn(profile, supplier.name, corrected, BillScanParser.parse(corrected, today, profile), supplier.confirmed(i))
            }
        }
        System.getenv("OTA_SCAN_REPORT")?.let(::File)?.resolveSibling("profile-learning.csv")
            ?.writeText("corrections,suppliers,all_fields\n" + hits.mapIndexed { i, hit -> "$i,24,$hit\n" }.joinToString(""))
        assertTrue("Correction trajectory: ${hits.toList()}",
            hits[0] == 0 && hits.asList().zipWithNext().all { (before, after) -> before <= after } && hits.drop(2).all { it == 24 })
    }

    private fun bill(random: Random, seed: Int, layout: Int, index: Int): Bill {
        val supplier = "Demo ${if (seed == 20260811) "Warp" else "Weft"} Loom ${('A' + layout)}"
        val gstin = "24DEMO${'A' + layout}${if (seed == 20260811) 1191 else 2282}G1Z8"
        val number = "${'A' + layout}W/${random.nextInt(1000, 9999)}-${index + 1}"
        val date = LocalDate.of(2026, random.nextInt(4, 7), random.nextInt(1, 29))
        val rate = listOf(5, 12, 18).random(random).toDouble()
        val printed = mutableListOf<String>()
        val dateText = date.format(DateTimeFormatter.ofPattern(listOf("dd/MM/yyyy", "dd-MMM-yy", "yyyy-MM-dd")[index % 3], Locale.ENGLISH))
        val altRef = layout in setOf(1, 7, 9)
        val altDate = layout in setOf(2, 7, 9)
        val forwarded = layout in setOf(6, 8)
        val gstinText = if (layout in setOf(6, 8, 11)) gstin.chunked(5).joinToString(" ") else gstin
        val grossPrice = layout == 4
        val boldTotal = layout in setOf(2, 8, 9)
        val wrap = layout in setOf(3, 7, 11)
        val alternateColumns = layout in setOf(5, 7, 11)
        val inlineTaxes = layout !in setOf(4, 9)
        fun money(value: Double) = String.format(Locale.US, "%,.2f", value)
        fun row(vararg columns: String) { printed += columns.joinToString("  ") }
        row("TAX INVOICE - DEMONSTRATION ONLY")
        if (layout % 3 == 1) row("Original for Recipient")
        if (forwarded) {
            row("Bill To: Demo Retail Buyer", "Supplier: $supplier")
            row("GSTIN: 27DEMOX5522R1Z3", "Seller GSTIN: $gstinText")
        } else {
            row(if (layout % 3 == 0) "M/S. $supplier" else supplier)
            row("Ring Road, Surat", "GSTIN: $gstinText")
        }
        row("L/R Date: 14/03/26", "Transport: Sample Roadways")
        val dateLabel = if (altDate) "Invoice Dt." else "Invoice Date"
        val reference = if (altRef) "Tax Invoice #:" else "Invoice No.:"
        if (layout % 3 == 2) {
            row(reference, "$dateLabel:")
            row(number, dateText)
        } else row("$reference $number", "$dateLabel: $dateText")
        if (!forwarded) row("Bill To: Demo Retail Buyer", "GSTIN: 27DEMOX5522R1Z3")
        if (alternateColumns) row("Sl", "HSN", "Material", "UQC", "Qty.", "Basic Rate", "Line Amount")
        else row("Sl", "Description of Goods", "HSN", "Quantity", "UOM", "Rate", if (grossPrice) "Disc %" else "Lot", "Amount")
        val fabric = listOf("Cotton Shirting", "Viscose Twill", "Linen Blend", "Jacquard Weave", "Poplin Fabric")
        var gross = 0.0
        var lineDiscount = 0.0
        val items = List(random.nextInt(1, 5)) { i ->
            val material = fabric.shuffled(random)[i] + " ${('A' + i)}"
            val unit = QtyUnit.entries.random(random)
            val quantity = random.nextInt(2, 95) + if (unit == QtyUnit.MTR && index % 2 == 0) 0.5 else 0.0
            val price = random.nextInt(45, 310) * 2.0
            val value = quantity * price
            val deduction = if (grossPrice) PaymentMath.round2(value / 10) else 0.0
            val printedQty = PaymentMath.plain(quantity)
            val description = if (wrap) "$material / Shade ${i + 1} Indigo" else material
            gross += value
            lineDiscount += deduction
            if (alternateColumns) row("${i + 1}", "5208", material, unit.label, printedQty, money(price), money(value))
            else row("${i + 1}", material, "5208", printedQty, unit.label, money(price), if (grossPrice) "10" else "A", money(value - deduction))
            if (wrap) row("/ Shade ${i + 1} Indigo")
            OrderItem(particulars = description, quantity = printedQty, rate = PaymentMath.plain(price), unit = unit.code)
        }
        row("Subtotal", money(gross))
        val discount = when {
            grossPrice -> PaymentMath.round2(lineDiscount)
            index % 3 == 0 -> PaymentMath.round2(gross * 0.02)
            else -> 0.0
        }
        if (discount > 0 && !grossPrice) {
            if (layout in setOf(1, 5, 9)) row("Less: T.D.", "2 %", "(${money(discount)})")
            else row("Trade Discount", "2%", money(discount))
        }
        val taxable = PaymentMath.round2(gross - discount)
        val splitTax = (index + layout) % 2 == 0
        val componentRate = if (splitTax) rate / 2 else rate
        val tax = PaymentMath.round2(taxable * componentRate / 100)
        if (splitTax) {
            val pct = PaymentMath.plain(componentRate)
            if (inlineTaxes) {
                row("CGST @ $pct%", money(tax))
                row("SGST @ $pct%", money(tax))
            } else {
                row("Taxable Value", "C GST %", "C GST Amt", "S GST %", "S GST Amt")
                row(money(taxable), pct, money(tax), pct, money(tax))
            }
        } else if (inlineTaxes) row("IGST @ ${PaymentMath.plain(rate)}%", money(tax))
        else {
            row("Taxable Value", "I GST %", "I GST Amt")
            row(money(taxable), PaymentMath.plain(rate), money(tax))
        }
        val total = PaymentMath.round2(taxable + tax * if (splitTax) 2 else 1)
        val final = if (index % 4 == 0) kotlin.math.round(total) else total
        if (total != final) row("Round off", money(final - total))
        if (boldTotal) row("Invoice Value (Incl. GST)", "INR ${money(final)}")
        else row("Grand Total", "₹ ${money(final)}")
        row("Subject to Surat Jurisdiction", "Authorised Signatory")

        val observed = printed.toMutableList()
        if (layout == 10 || layout == 11) {
            // Approximate row segmentation and visibility failures, without giving the parser the truth.
            if (index % 4 == 0) observed.removeAt(1)
            if (index % 4 == 1) observed.removeAt(observed.lastIndex - 1)
            if (index % 4 == 2) {
                val item = observed.indexOfFirst { it.startsWith("1  ") }
                val match = Regex("""\d+\.\d{2}(?=\s|$)""").find(observed[item])!!
                observed[item] = observed[item].replaceRange(match.range, match.value.replace('.', ','))
            }
            if (index % 4 == 3) observed.add(1, "RECEIVED   /  quality checked")
        }
        return Bill(supplier, gstin, ScanLearning.Confirmed(number, date, items, rate, final), discount, printed, observed)
    }

    private fun artwork(bill: Bill, layout: Int): String {
        fun xml(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val lowLight = layout == 8
        val rotation = mapOf(0 to 0, 3 to -2, 8 to 2, 10 to 4).getValue(layout)
        return buildString {
            appendLine("""<svg xmlns="http://www.w3.org/2000/svg" width="960" height="780" viewBox="0 0 960 780">""")
            appendLine("""<defs><linearGradient id="shade"><stop stop-color="#fdf9ec"/><stop offset="1" stop-color="${if (lowLight) "#a6a298" else "#e2dfd7"}"/></linearGradient></defs>""")
            appendLine("""<rect width="960" height="780" fill="#343b42"/><g transform="rotate($rotation 480 390)">""")
            appendLine("""<rect x="30" y="25" width="900" height="735" fill="url(#shade)"/>""")
            bill.printed.forEachIndexed { i, row ->
                val heading = i == 0 || row.contains("Grand Total") || row.contains("Invoice Value")
                val font = if (layout == 3) "monospace" else if (lowLight) "serif" else "sans-serif"
                val y = 74 + i * 23
                appendLine("""<text x="64" y="$y" xml:space="preserve" font-family="$font" font-size="${if (i == 0) 25 else 16}" font-weight="${if (heading) "bold" else "normal"}" fill="#22252a">${xml(row.replace("  ", "     "))}</text>""")
                if (row.startsWith("Sl  ") || row.startsWith("Subtotal")) appendLine("""<path d="M64 ${y + 6} H895" stroke="#6e7379"/>""")
            }
            if (layout != 0) appendLine("""<text x="700" y="630" transform="rotate(-15 700 630)" fill="#872d2d" opacity=".42" font-size="30" font-family="serif">SAMPLE</text>""")
            appendLine("""</g></svg>""")
        }
    }
}
