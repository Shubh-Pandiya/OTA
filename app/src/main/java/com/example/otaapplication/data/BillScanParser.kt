package com.example.otaapplication.data

import com.example.otaapplication.OrderItem
import com.example.otaapplication.QtyUnit
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale
import kotlin.math.abs

/**
 * Reads a supplier's bill from the text of a photo (rows of text, left to right, columns separated
 * by two or more spaces): bill number, date, item lines (particulars, qty + unit, rate), discounts,
 * GST % and the bill amount. Best effort on Indian GST invoices: anything it isn't sure of is left
 * null for the user to fill in. Pure text in, values out; nothing is kept.
 */
object BillScanParser {
    /** Fields the scan fills in, for highlighting what was not read or needs a second look. */
    enum class Field { BILL_NO, DATE, SUPPLIER, ITEMS, GST, AMOUNT }

    data class Result(
        val billNo: String? = null,
        val date: LocalDate? = null,
        val items: List<OrderItem> = emptyList(),
        val discounts: List<DiscountDraft> = emptyList(),
        val gstPercent: Double? = null,
        val amount: Double? = null,
        /** Read, but from a weak clue (e.g. an unlabelled date): worth a second look. */
        val unsure: Set<Field> = emptySet(),
        /** Per item: the unit word as printed, and the particulars as read (before learned spellings). */
        val rawUnits: List<String?> = emptyList(),
        val rawParticulars: List<String> = emptyList(),
        /** Bills of this supplier the reading learned from (0 = no profile used). */
        val learnedFrom: Int = 0
    ) {
        val isEmpty: Boolean get() = billNo == null && date == null && items.isEmpty() && discounts.isEmpty() && gstPercent == null && amount == null
    }

    private val billNoLabel = Regex("""(?i)\b(?:invoice|inv|bill|memo)\.?\s*(?:(?:number|num|no)\b|#)\.?""")
    private val billNoValue = Regex("""(?i)^[A-Z0-9][A-Z0-9/_\-]{0,24}(?=\s|[.,;:)]|$)""")
    private val numericDate = Regex("""(?<![\d/\-])(\d{1,2})\s*([/.\-])\s*(\d{1,2})\s*\2\s*(\d{4}|\d{2})\b""")
    private val isoDate = Regex("""\b\d{4}-\d{2}-\d{2}\b""")
    private val textDate = Regex("""(?i)\b(\d{1,2})(?:st|nd|rd|th)?[\s\-/.,]*(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*[\s\-/.,']*(\d{4}|\d{2})\b""")
    private val dateLabels = listOf(
        Regex("""(?i)\b(?:invoice\s+date|inv\.?\s+date|bill\s+date|date\s+of\s+issue)\b"""),
        Regex("""(?i)\b(?:dated|date|dt)\b""")
    )
    private val otherDate = Regex("""(?i)\b(?:due|lr|l/r|challan|dispatch|despatch|delivery|order|e-way\s+bill)\s+(?:date|dt|dated)\b""")
    private val gstRegex = Regex("""(?i)\b(c|s|i|ut)?\s?gst\b[^%\d\n]{0,14}(\d{1,2}(?:\.\d{1,2})?)\s*%""")
    private val percentRegex = Regex("""(\d{1,2}(?:\.\d{1,2})?)\s*%""")
    private val discountRegex = Regex("""(?i)\b(discount|disc\b|disc\.|c\.\s?d\b|cash\s+disc|less\s*:?\s*t\.\s*d\b)""")
    private val cashDiscountRegex = Regex("""(?i)\b(cash|c\.\s?d\b|cd\b)""")
    private val numberToken = Regex("""^[₹]?(\d{1,3}(?:,\d{2,3})+|\d+)(\.\d+)?$""")
    private val nonItemRow = Regex(
        """(?i)\b(total|sub\s*total|cgst|sgst|igst|utgst|gst|tax|taxable|discount|disc|round|rupees|words|bank|ifsc|a/c|account|balance|freight|packing|cartage|insurance|grand|gstin|pan|phone|mobile|invoice|dated|date|terms|transport|lr\s+no)\b"""
    )
    private val gstRates = setOf(0.0, 3.0, 5.0, 12.0, 18.0, 28.0, 40.0)

    private val amountLabels = listOf(
        Regex("""(?i)\bgrand\s+total\b"""),
        Regex("""(?i)\b(invoice|bill)\s+(total|amount|value)\b|\btotal\s+(invoice|bill)\s+(amount|value)\b"""),
        Regex("""(?i)\bnet\s+(amount|payable|total|value)\b|\bamount\s+payable\b|\btotal\s+amount\b"""),
        Regex("""(?i)\btotal\b""")
    )
    private val notAmountTotal = Regex("""(?i)\b(sub\s*total|taxable|total\s+(qty|quantity|pcs|mtrs?|meters?|tax|gst|disc(?:ount)?|items?)|before\s+tax)\b""")
    private val columnBreak = Regex("""\s{2,}""")
    internal fun cells(row: String) = row.trim().split(columnBreak)

    fun parse(rows: List<String>, today: LocalDate = LocalDate.now(), profile: ScanProfile? = null): Result {
        val clean = rows.map { it.replace("\t", "  ").replace('\u00a0', ' ').trim() }.filter { it.isNotEmpty() }
            .map { fixNumbers(it, profile?.charFixes.orEmpty()) }
        val read = items(clean, profile)
        val items = read.map { it.item }
        val linesTotal = PaymentMath.linesTotal(items)
        val unsure = mutableSetOf<Field>()
        val date = date(clean, today, profile) { unsure += Field.DATE }
        val amount = amount(clean, linesTotal, profile) { unsure += Field.AMOUNT }
        val gst = gstReading(clean)
        val gstPercent = gst.rate ?: profile?.gstPercent?.takeUnless { gst.hasEvidence }?.also { unsure += Field.GST }
        return Result(
            billNo = billNo(clean, profile),
            date = date,
            items = items,
            discounts = discounts(clean, linesTotal).ifEmpty {
                read.mapNotNull { it.discount }.sum().takeIf { it > 0 }?.let {
                    listOf(DiscountDraft(kind = DiscountKind.OTHER, amount = PaymentMath.plain(PaymentMath.round2(it)), remark = "Item discounts"))
                }.orEmpty()
            },
            gstPercent = gstPercent,
            amount = amount,
            unsure = unsure,
            rawUnits = read.map { it.rawUnit },
            rawParticulars = read.map { it.rawParticulars },
            learnedFrom = profile?.bills ?: 0
        )
    }

    /** A label learned as words ("our ref") found again with any spacing or punctuation between them. */
    internal fun labelRegex(label: String): Regex =
        Regex("""(?i)(?<![a-z])""" + label.split(' ').joinToString("""[\s.:#\-/]*""") { Regex.escape(it) } + """(?![a-z])""")

    /**
     * The label printed just before [start] in [row]: the last one to three words of that cell,
     * letters only, lower case ("Invoice No. :" → "invoice no"). Null when nothing is printed there.
     */
    internal fun labelBefore(row: String, start: Int): String? {
        val cell = cells(row.substring(0, start)).last()
        val words = cell.lowercase().split(Regex("""[^a-z]+""")).filter { it.isNotEmpty() }
        return words.takeLast(3).joinToString(" ").ifBlank { null }
    }

    // ------------------------------------------------------------------ misread figures

    /** Letters OCR commonly reads in place of a digit. */
    internal val confusables: Map<Char, Set<Char>> = mapOf(
        '0' to setOf('O', 'o', 'D', 'Q'), '1' to setOf('l', 'I', 'i', '|', '!'), '2' to setOf('Z', 'z'),
        '4' to setOf('A'), '5' to setOf('S', 's'), '6' to setOf('G', 'b'), '7' to setOf('T'), '8' to setOf('B'), '9' to setOf('g', 'q')
    )

    /** Swaps learned misreads in any word that then reads as a figure ("1O,5OO.OO" → "10,500.00"). */
    internal fun fixNumbers(row: String, fixes: Map<Char, Char>): String {
        if (fixes.isEmpty()) return row
        return Regex("""\S+""").replace(row) { m ->
            val word = m.value
            if (word.none(Char::isDigit) || word.none { it in fixes }) return@replace word
            val fixed = word.map { fixes[it] ?: it }.joinToString("")
            val core = fixed.trim(',', ':', ';', '|', '(', ')').removePrefix("₹").removePrefix("Rs.").removeSuffix("/-").removeSuffix("%")
            if (numberToken.matches(core)) fixed else word
        }
    }

    /** In a bill number, a learned misread next to a digit is that digit ("SG/2O5" → "SG/205"). */
    internal fun fixBillNo(text: String, fixes: Map<Char, Char>): String {
        if (fixes.isEmpty()) return text
        val chars = text.toCharArray()
        for (i in chars.indices) {
            val digit = fixes[chars[i]] ?: continue
            if (chars.getOrNull(i - 1)?.isDigit() == true || chars.getOrNull(i + 1)?.isDigit() == true) chars[i] = digit
        }
        return String(chars)
    }

    // ------------------------------------------------------------------ fields

    /** A label's value may follow it inline, in the next column, or directly below it. */
    private fun labeledValues(rows: List<String>, label: Regex, reject: Regex? = null): Sequence<String> = sequence {
        for ((i, row) in rows.withIndex()) {
            val columns = cells(row)
            for ((j, column) in columns.withIndex()) {
                val match = label.findAll(column).firstOrNull { match ->
                    reject == null || reject.findAll(column).none { match.range.first in it.range }
                } ?: continue
                val inline = column.substring(match.range.last + 1).trimStart(' ', ':', '#', '.')
                if (inline.isNotEmpty()) yield(inline)
                else {
                    columns.getOrNull(j + 1)?.let { yield(it) }
                    rows.getOrNull(i + 1)?.let(::cells)?.getOrNull(j)?.let { yield(it) }
                }
            }
        }
    }

    fun billNo(rows: List<String>, profile: ScanProfile? = null): String? {
        val fixes = profile?.charFixes.orEmpty()
        fun candidate(text: String): String? {
            val value = text.trimStart(' ', ':', '.', '-', '#', '(')
            if (dateAtStart(value)) return null
            return billNoValue.find(value)?.value?.trimEnd('-', '/')
                ?.let { fixBillNo(it, fixes) }?.takeIf { it.any(Char::isDigit) }
        }
        for (label in listOfNotNull(profile?.billNoLabel?.let(::labelRegex), billNoLabel)) {
            labeledValues(rows, label).firstNotNullOfOrNull(::candidate)?.let { return it }
        }
        return profile?.billNoRow?.let { rows.getOrNull(it) }?.let(::candidate)
    }

    private fun dateAtStart(text: String): Boolean {
        if (isoDate.find(text)?.range?.first == 0 || textDate.find(text)?.range?.first == 0) return true
        val match = numericDate.find(text)?.takeIf { it.range.first == 0 } ?: return false
        return ScanProfile.DateOrder.entries.any { numeric(match, it) != null }
    }

    fun date(rows: List<String>, today: LocalDate, profile: ScanProfile? = null, onUnsure: () -> Unit = {}): LocalDate? {
        val order = profile?.dateOrder ?: ScanProfile.DateOrder.DMY
        fun datesIn(cell: String, atStart: Boolean = false): Sequence<LocalDate> {
            fun matches(regex: Regex) = regex.findAll(cell).filter { !atStart || it.range.first == 0 }
            return (matches(isoDate).mapNotNull { runCatching { LocalDate.parse(it.value) }.getOrNull() } +
                matches(numericDate).mapNotNull { numeric(it, order) } +
                matches(textDate).mapNotNull { textual(it) })
                .filter { !it.isBefore(LocalDate.of(2000, 1, 1)) && !it.isAfter(today.plusDays(31)) }
        }
        for (label in listOfNotNull(profile?.dateLabel?.let(::labelRegex)) + dateLabels) {
            labeledValues(rows, label, otherDate)
                .firstNotNullOfOrNull { datesIn(it, atStart = true).firstOrNull() }?.let { return it }
        }
        return rows.asSequence().flatMap(::cells).filterNot { otherDate.containsMatchIn(it) }
            .firstNotNullOfOrNull { datesIn(it).firstOrNull() }?.also { onUnsure() }
    }

    internal fun numeric(m: MatchResult, order: ScanProfile.DateOrder): LocalDate? {
        val (a, _, b, y) = m.destructured
        val year = y.toInt().let { if (y.length == 2) 2000 + it else it }
        val (d, mo) = if (order == ScanProfile.DateOrder.MDY) b to a else a to b
        return runCatching { LocalDate.of(year, mo.toInt(), d.toInt()) }.getOrNull()
    }

    internal fun numericDates(row: String) = numericDate.findAll(row)

    internal fun textDates(row: String) = textDate.findAll(row)

    private val monthFormat: DateTimeFormatter = DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("MMM").toFormatter(Locale.ENGLISH)

    internal fun textual(m: MatchResult): LocalDate? {
        val (d, mon, y) = m.destructured
        val month = runCatching { monthFormat.parse(mon.take(3)).get(java.time.temporal.ChronoField.MONTH_OF_YEAR) }.getOrNull() ?: return null
        val year = y.toInt().let { if (y.length == 2) 2000 + it else it }
        return runCatching { LocalDate.of(year, month, d.toInt()) }.getOrNull()
    }

    fun gst(rows: List<String>): Double? = gstReading(rows).rate

    private data class GstReading(val rate: Double?, val hasEvidence: Boolean)
    private val taxColumn = Regex("""(?i)^((?:ut|i|c|s)?\s*gst)\s*(?:rate(?:\s*\(%\))?|\(?%\)?)$""")

    private fun gstReading(rows: List<String>): GstReading {
        val rates = mutableMapOf<String, MutableSet<Double>>()
        fun add(kind: String, rate: Double) {
            val key = if (kind == "utgst") "sgst" else kind
            rates.getOrPut(key) { mutableSetOf() }.add(rate)
        }
        var columns: List<MatchResult?> = emptyList()
        for (row in rows) {
            val cells = cells(row)
            val header = cells.map(taxColumn::matchEntire)
            if (header.any { it != null }) {
                columns = header
                continue
            }
            if (cells.size == columns.size && cells.all { numbers(it).size == 1 }) {
                columns.forEachIndexed { i, match ->
                    if (match != null) add(match.groupValues[1].filterNot(Char::isWhitespace).lowercase(), numbers(cells[i]).single().value)
                }
            } else columns = emptyList()
            for (m in gstRegex.findAll(row)) {
                add(m.groupValues[1].lowercase() + "gst", m.groupValues[2].toDouble())
            }
        }
        if (rates.isEmpty()) return GstReading(null, false)
        if (rates.values.any { it.size > 1 }) return GstReading(null, true)
        val igst = rates["igst"]?.single()
        val cgst = rates["cgst"]?.single()
        val sgst = rates["sgst"]?.single()
        val plain = rates["gst"]?.single()
        val total = when {
            igst != null -> igst.takeIf { cgst == null && sgst == null }
            cgst != null && sgst != null -> (cgst + sgst).takeIf { cgst == sgst }
            cgst != null -> cgst * 2
            sgst != null -> sgst * 2
            else -> plain
        }
        return GstReading(total?.let(PaymentMath::round2)?.takeIf { it in gstRates && (plain == null || it == plain) }, true)
    }

    /** The bill's total: a learned label first, else the strongest "total" label wins, and its largest figure. */
    fun amount(rows: List<String>, linesTotal: Double?, profile: ScanProfile? = null, onUnsure: () -> Unit = {}): Double? {
        val labels = listOfNotNull(profile?.amountLabel?.let(::labelRegex)) + amountLabels
        labels.forEachIndexed { i, label ->
            val found = rows.mapIndexedNotNull { index, row ->
                if (notAmountTotal.containsMatchIn(row)) return@mapIndexedNotNull null
                val match = label.find(row) ?: return@mapIndexedNotNull null
                val inline = row.substring(match.range.last + 1).trimStart(' ', ':', '=', '-')
                val values = numbers(inline).filterNot { it.percent }
                values.maxOfOrNull { it.value } ?: if (inline.isEmpty()) {
                    rows.getOrNull(index + 1)?.let(::money)
                } else null
            }
                .filter { it >= 1.0 && (linesTotal == null || it >= linesTotal * 0.5) }
            if (found.isNotEmpty()) {
                if (i == labels.lastIndex) onUnsure()
                return found.max()
            }
        }
        return null
    }

    fun discounts(rows: List<String>, linesTotal: Double?): List<DiscountDraft> =
        rows.mapNotNull { row ->
            val label = discountRegex.find(row) ?: return@mapNotNull null
            val suffix = row.substring(label.range.last + 1).trimStart(' ', ':', '.', '-')
            val percent = percentRegex.find(suffix)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it > 0 && it < 100 }
            val amount = numbers(suffix).lastOrNull { !it.percent }?.value
                ?.takeIf { it > 0 && (linesTotal == null || it < linesTotal) }
            if (percent == null && amount == null) return@mapNotNull null
            val cash = cashDiscountRegex.containsMatchIn(row)
            val remark = row.substringBefore(':').replace(Regex("""[\d.,%@₹]+"""), " ").replace(Regex("""\s+"""), " ").trim().take(30)
            DiscountDraft(
                kind = if (cash) DiscountKind.CASH else DiscountKind.OTHER,
                percent = PaymentMath.plain(percent),
                amount = PaymentMath.plain(amount ?: linesTotal?.let { t -> percent?.let { PaymentMath.round2(t * it / 100) } }),
                remark = if (cash) "" else remark
            )
        }
        .distinctBy { it.percent to it.amount }

    // ------------------------------------------------------------------ item lines

    private class Num(val value: Double, val index: Int, val percent: Boolean)

    private fun numbers(row: String): List<Num> {
        val tokens = tokens(row)
        return tokens.mapIndexedNotNull { i, raw -> number(raw, i, tokens.getOrNull(i + 1)) }
    }

    internal fun tokens(row: String): List<String> =
        row.split(Regex("""\s+""")).map { it.trim(',', ':', ';', '|', '(', ')', '[', ']') }.filter { it.isNotEmpty() }

    private fun number(raw: String, index: Int, next: String?): Num? {
        val percent = raw.endsWith("%") || next == "%"
        val text = raw.removeSuffix("%").removePrefix("Rs.").removePrefix("Rs").removePrefix("₹").removeSuffix("/-")
        if (!numberToken.matches(text)) return null
        val value = text.replace(",", "").toDoubleOrNull() ?: return null
        return Num(value, index, percent)
    }

    private fun money(cell: String): Double? =
        number(cell.replace(Regex("""(?i)^(?:inr|rs\.?|₹)\s*"""), ""), 0, null)?.takeUnless { it.percent }?.value

    /** "120.5mtr" or "120.5 mtrs": the unit word printed on or right after the quantity, as printed. */
    private fun unitWordAt(tokens: List<String>, index: Int): String? {
        Regex("""^[\d.,]+([A-Za-z]+)\.?$""").matchEntire(tokens[index])?.groupValues?.get(1)?.let { return it }
        return tokens.getOrNull(index + 1)?.trimEnd('.')?.takeIf { Regex("""^[A-Za-z]{1,7}$""").matches(it) }
    }

    private fun unitOf(word: String?, profile: ScanProfile?): QtyUnit? = word?.let {
        profile?.unitAliases?.get(it.lowercase())?.let(QtyUnit::ofCode) ?: QtyUnit.ofAlias(it) ?: when (it.lowercase()) {
            "nos", "nos.", "numbers", "num" -> QtyUnit.PCS
            else -> null
        }
    }

    internal data class ItemRead(val item: OrderItem, val rawUnit: String?, val rawParticulars: String, val discount: Double? = null)

    fun items(rows: List<String>): List<OrderItem> = items(rows, null).map { it.item }

    private val continuation = Regex("""^/\s+\p{L}""")
    private val commaDecimalRate = Regex("""^\d{1,3},\d{2}$""")

    internal fun items(rows: List<String>, profile: ScanProfile?): List<ItemRead> {
        var table: ItemTable? = null
        var followsItem = false
        val read = mutableListOf<ItemRead>()
        for (row in rows) {
            val cells = cells(row)
            val header = itemTable(cells)
            if (header != null) {
                table = header
                followsItem = false
                continue
            }
            if (nonItemRow.containsMatchIn(row)) {
                table = null
                followsItem = false
                continue
            }
            if (table != null && followsItem && cells.size == 1 && continuation.containsMatchIn(cells.single())) {
                val previous = read.last()
                val raw = "${previous.rawParticulars} ${cells.single()}"
                val particulars = profile?.particulars?.get(ScanProfile.key(raw)) ?: raw
                read[read.lastIndex] = previous.copy(item = previous.item.copy(particulars = particulars), rawParticulars = raw)
                continue
            }
            val line = table?.read(cells, profile) ?: item(row, profile)
            followsItem = line != null && table != null
            if (line == null) continue
            read += line.copy(item = line.item.copy(serialNo = (read.size + 1).toString()))
        }
        return read
    }

    private class ItemTable(
        val size: Int, val description: Int, val qty: Int, val unit: Int,
        val rate: Int, val amount: Int, val discount: Int, val discountPercent: Boolean
    ) {
        fun read(cells: List<String>, profile: ScanProfile?): ItemRead? {
            if (cells.size != size) return null
            val qtyTokens = tokens(cells[qty])
            val quantity = itemNums(qtyTokens).singleOrNull()?.value?.takeIf { it > 0 } ?: return null
            val printedRate = cells[rate]
            val value = money(cells[amount]) ?: return null
            val particulars = cells[description].takeIf { it.count(Char::isLetter) >= 3 } ?: return null
            val unitWord = cells.getOrNull(unit)?.trimEnd('.') ?: unitWordAt(qtyTokens, 0)
            val discountText = cells.getOrNull(discount)?.takeUnless { it == "-" || it == "—" }
            val isPercent = discountPercent || discountText?.endsWith('%') == true
            val printedDiscount = when {
                discountText == null -> 0.0
                isPercent -> discountText.removeSuffix("%").trim().toDoubleOrNull()?.takeIf { it in 0.0..100.0 } ?: return null
                else -> money(discountText) ?: return null
            }
            fun readPrice(price: Double?, exact: Boolean): ItemRead? {
                if (price == null || price <= 0) return null
                val gross = quantity * price
                val deduction = if (isPercent) gross * printedDiscount / 100 else printedDiscount
                val net = gross - deduction
                val fits = if (exact) abs(PaymentMath.round2(net) - value) < 0.005 else amountFits(net, value)
                if (deduction > gross || !fits) return null
                return itemRead(particulars, quantity, price, unitWord, unitOf(unitWord, profile), profile, deduction.takeIf { it > 0 })
            }
            return readPrice(money(printedRate), exact = false)
                ?: printedRate.takeIf(commaDecimalRate::matches)?.replace(',', '.')?.toDoubleOrNull()
                    ?.let { readPrice(it, exact = true) }
        }
    }

    private fun itemTable(cells: List<String>): ItemTable? {
        fun column(pattern: String) = cells.indexOfFirst { Regex(pattern, RegexOption.IGNORE_CASE).matches(it.trimEnd('.')) }
        val description = column("""description(?:\s+of\s+(?:goods|items))?|particulars|item(?:\s+name)?|product|material""")
        val qty = column("""qty|quantity""")
        val rate = column("""(?:basic\s+)?rate(?:\s+per\s+unit)?|unit\s+(?:price|rate)|price""")
        val amount = column("""(?:(?:net|line)\s+)?amount|taxable\s+(?:value|amount)|value""")
        if (minOf(description, qty, rate, amount) < 0) return null
        val unit = column("""uom|uqc|unit|units|per""")
        val discount = column("""disc(?:ount)?\.?(?:\s*(?:amt|amount|\(?%\)?))?""")
        return ItemTable(cells.size, description, qty, unit, rate, amount, discount, cells.getOrNull(discount)?.contains('%') == true)
    }

    private fun amountFits(expected: Double, printed: Double): Boolean =
        abs(expected - printed) <= maxOf(1.0, printed * 0.01)

    /** The figures of a would-be item row, with units glued on ("120.5mtr") counting as figures. */
    internal fun itemFigures(row: String): List<Double> = itemNums(tokens(row)).map { it.value }

    private fun itemNums(tokens: List<String>): List<Num> = tokens.mapIndexedNotNull { i, t ->
        number(t, i, tokens.getOrNull(i + 1))
            ?: Regex("""^([\d.,]+)[A-Za-z]+\.?$""").matchEntire(t)?.groupValues?.get(1)?.let { number(it, i, null) }
    }.filterNot { it.percent }

    /**
     * An item line has text and three figures where qty × rate = amount (within 1%). The pair
     * closest before the amount wins, so a pieces/than count before the metres is skipped. Failing
     * that, a row laid out like the supplier's learned item columns is read by position.
     */
    private fun item(row: String, profile: ScanProfile?): ItemRead? {
        val tokens = tokens(row)
        val nums = itemNums(tokens)
        if (nums.size < 2) return null
        var best: Pair<Num, Num>? = null
        if (nums.size >= 3) for (a in nums.indices.reversed()) {
            val amount = nums[a]
            if (amount.value < 1.0) continue
            for (r in a - 1 downTo 1) for (q in r - 1 downTo 0) {
                val qty = nums[q]
                val rate = nums[r]
                if (qty.value <= 0 || rate.value <= 0) continue
                if (best == null && amountFits(qty.value * rate.value, amount.value)) best = qty to rate
            }
            if (best != null) break
        }
        if (best == null) profile?.columns?.takeIf { it.count == nums.size && it.qty >= 0 && it.rate in it.qty + 1 until nums.size }
            ?.let { c -> best = nums[c.qty] to nums[c.rate] }
        val (qty, rate) = best ?: return null
        if (qty.value <= 0 || rate.value <= 0) return null
        val first = qty.index
        val learnedUnits = profile?.unitAliases?.keys.orEmpty()
        // Particulars: the words before the figures, without a leading serial number or HSN code.
        val words = tokens.take(first).dropWhile { numberToken.matches(it.trimEnd('.')) }
            .filterNot { t -> Regex("""^\d{4,8}$""").matches(t) }
            .filterNot { t -> t.trimEnd('.').let { QtyUnit.ofAlias(it) != null || it.lowercase() in learnedUnits } }
            .dropLastWhile { numberToken.matches(it) }
        val raw = words.joinToString(" ").trim()
        if (raw.count(Char::isLetter) < 3) return null
        val unitWord = unitWordAt(tokens, qty.index)
        val unit = unitOf(unitWord, profile)
            ?: tokens.subList(first, rate.index).firstNotNullOfOrNull { unitOf(it.trimEnd('.'), profile) }
        return itemRead(raw, qty.value, rate.value, unitWord, unit, profile)
    }

    private fun itemRead(
        raw: String, qty: Double, rate: Double, unitWord: String?, unit: QtyUnit?, profile: ScanProfile?, discount: Double? = null
    ): ItemRead {
        val particulars = profile?.particulars?.get(ScanProfile.key(raw)) ?: raw
        return ItemRead(
            OrderItem(
                particulars = particulars,
                quantity = PaymentMath.plain(qty),
                rate = PaymentMath.plain(rate),
                unit = (unit ?: profile?.defaultUnit?.let(QtyUnit::ofCode) ?: QtyUnit.DEFAULT).code
            ),
            rawUnit = unitWord,
            rawParticulars = raw,
            discount = discount
        )
    }

    // ------------------------------------------------------------------ supplier

    private val buyerLabel = Regex("""(?i)^\s*(?:bill(?:ed)?\s+to|buyer|consignee|ship(?:ped)?\s+to|sold\s+to|recipient|party(?:\s+(?:details|name))?(?=\s*:|$))\b""")
    private val signatureLabel = Regex("""(?i)^\s*for\b""")
    private val sellerLabel = Regex("""(?i)^\s*(?:for|from|supplier|sold\s+by|seller)\b\s*[:\-]?\s*""")
    private val businessPrefix = Regex("""(?i)^m\s*/\s*s\.?\s+""")

    internal fun supplierHeader(rows: List<String>, maxRows: Int): List<String> = buildList {
        for (row in rows.take(maxRows)) {
            val columns = cells(row)
            addAll(columns.takeWhile { !buyerLabel.containsMatchIn(it) }.filterNot { signatureLabel.containsMatchIn(it) })
            if (columns.any { buyerLabel.containsMatchIn(it) }) break
        }
    }

    /** A single catalog match from the supplier header or signature; ambiguity is not a suggestion. */
    fun supplier(rows: List<String>, catalogNames: Collection<String>): String? =
        supplierCandidates(rows, catalogNames).singleOrNull()

    internal fun supplierCandidates(rows: List<String>, catalogNames: Collection<String>): Set<String> {
        val catalog = catalogNames.map { it to PartyMatch.core(it) }.filter { it.second.replace(" ", "").length >= 4 }
        if (catalog.isEmpty()) return emptySet()
        val labeled = rows.flatMap(::cells).filter { sellerLabel.containsMatchIn(it) }
        fun find(candidates: List<String>): Set<String> = buildSet {
            for (candidate in candidates.distinct()) {
                val text = candidate.replace(sellerLabel, "").trim()
                fun exact(value: String) = catalog.filter { (name, _) -> SearchText.partyKey(name) == SearchText.partyKey(value) }
                val exact = exact(text).ifEmpty { exact(text.replace(businessPrefix, "")) }
                if (exact.isNotEmpty()) {
                    addAll(exact.map { it.first })
                    continue
                }
                val core = PartyMatch.core(text)
                val tight = core.replace(" ", "")
                val fits = catalog.filter { (_, c) -> tight == c.replace(" ", "") || core.startsWith("$c ") }
                val longest = fits.maxOfOrNull { it.second.replace(" ", "").length } ?: continue
                addAll(fits.filter { it.second.replace(" ", "").length == longest }.map { it.first })
            }
        }
        // A signature can omit the company suffix. The full header name distinguishes those entries.
        return find(supplierHeader(rows, 12)).ifEmpty { find(labeled) }
    }
}
