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

    private val billNoRegex = Regex(
        """(?i)\b(?:tax\s+)?(?:invoice|inv|bill|memo)\s*\.?\s*(?:number|num|no|#)\s*\.?\s*[:\-.]?\s*([A-Z0-9][A-Z0-9/\-]{0,24})"""
    )
    private val numericDate = Regex("""\b(\d{1,2})\s*[/.\-]\s*(\d{1,2})\s*[/.\-]\s*(\d{4}|\d{2})\b""")
    private val textDate = Regex("""(?i)\b(\d{1,2})(?:st|nd|rd|th)?[\s\-/.,]*(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*[\s\-/.,']*(\d{4}|\d{2})\b""")
    private val dateLabels = listOf(
        Regex("""(?i)\b(?:invoice\s+date|inv\.?\s+date|bill\s+date|dated)\b"""),
        Regex("""(?i)(?<!due\s)(?<!lr\s)(?<!challan\s)\b(?:date|dt)\b""")
    )
    private val gstRegex = Regex("""(?i)\b(c|s|i|ut)?\s?gst\b[^%\d\n]{0,14}(\d{1,2}(?:\.\d{1,2})?)\s*%""")
    private val percentRegex = Regex("""(\d{1,2}(?:\.\d{1,2})?)\s*%""")
    private val discountRegex = Regex("""(?i)\b(discount|disc\b|disc\.|c\.\s?d\b|cash\s+disc)""")
    private val cashDiscountRegex = Regex("""(?i)\b(cash|c\.\s?d\b|cd\b)""")
    private val numberToken = Regex("""^[₹]?(\d{1,3}(?:,\d{2,3})+|\d+)(\.\d+)?$""")
    private val nonItemRow = Regex(
        """(?i)\b(total|sub\s*total|cgst|sgst|igst|utgst|gst|tax|taxable|discount|disc|round|rupees|words|bank|ifsc|a/c|account|balance|freight|packing|cartage|insurance|grand|gstin|pan|phone|mobile|invoice|dated|date|terms)\b"""
    )
    private val gstRates = setOf(0.0, 3.0, 5.0, 12.0, 18.0, 28.0)

    private val amountLabels = listOf(
        Regex("""(?i)\bgrand\s+total\b"""),
        Regex("""(?i)\b(invoice|bill)\s+(total|amount|value)\b|\btotal\s+(invoice|bill)\s+(amount|value)\b"""),
        Regex("""(?i)\bnet\s+(amount|payable|total|value)\b|\bamount\s+payable\b|\btotal\s+amount\b"""),
        Regex("""(?i)\btotal\b""")
    )
    private val notAmountTotal = Regex("""(?i)\b(sub\s*total|taxable|total\s+(qty|quantity|pcs|mtrs?|meters?|tax|gst)|before\s+tax)\b""")

    fun parse(rows: List<String>, today: LocalDate = LocalDate.now(), profile: ScanProfile? = null): Result {
        val clean = rows.map { it.replace('\t', ' ').trim() }.filter { it.isNotEmpty() }
            .map { fixNumbers(it, profile?.charFixes.orEmpty()) }
        val read = items(clean, profile)
        val items = read.map { it.item }
        val linesTotal = PaymentMath.linesTotal(items)
        val unsure = mutableSetOf<Field>()
        val date = date(clean, today, profile) { unsure += Field.DATE }
        val amount = amount(clean, linesTotal, profile) { unsure += Field.AMOUNT }
        return Result(
            billNo = billNo(clean, profile),
            date = date,
            items = items,
            discounts = discounts(clean, linesTotal),
            gstPercent = gst(clean) ?: profile?.gstPercent,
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
        val cell = row.substring(0, start).trimEnd().split(Regex("""\s{2,}""")).last()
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

    fun billNo(rows: List<String>, profile: ScanProfile? = null): String? {
        val fixes = profile?.charFixes.orEmpty()
        fun candidate(text: String): String? = text.split(Regex("""\s+""")).asSequence()
            .map { it.trim(':', '.', '-', '#', ',', ';', '(', ')').trimEnd('/') }
            .map { fixBillNo(it, fixes) }
            .firstOrNull { it.length >= 2 && it.any(Char::isDigit) && !looksLikeDate(it) }
        profile?.billNoLabel?.let { label ->
            val regex = labelRegex(label)
            rows.firstNotNullOfOrNull { row -> regex.find(row)?.let { candidate(row.substring(it.range.last + 1).take(40)) } }?.let { return it }
        }
        rows.firstNotNullOfOrNull { row ->
            billNoRegex.findAll(row).map { fixBillNo(it.groupValues[1].trimEnd('-', '/', '.'), fixes) }
                .firstOrNull { no -> no.any(Char::isDigit) && !looksLikeDate(no) }
        }?.let { return it }
        return profile?.billNoRow?.let { rows.getOrNull(it) }?.let(::candidate)
    }

    private fun looksLikeDate(text: String) = numericDate.matches(text)

    fun date(rows: List<String>, today: LocalDate, profile: ScanProfile? = null, onUnsure: () -> Unit = {}): LocalDate? {
        val order = profile?.dateOrder ?: ScanProfile.DateOrder.DMY
        fun datesIn(row: String): List<LocalDate> =
            (numericDate.findAll(row).mapNotNull { numeric(it, order) } + textDate.findAll(row).mapNotNull { textual(it) })
                .filter { !it.isBefore(LocalDate.of(2000, 1, 1)) && !it.isAfter(today.plusDays(31)) }
                .toList()
        // A labelled date (on the row or just under the label) wins over any other date on the page.
        val labels = listOfNotNull(profile?.dateLabel?.let(::labelRegex)) + dateLabels
        for (label in labels) rows.forEachIndexed { i, row ->
            val at = label.find(row) ?: return@forEachIndexed
            (datesIn(row.substring(at.range.first)) + rows.getOrNull(i + 1)?.let { datesIn(it) }.orEmpty()).firstOrNull()?.let { return it }
        }
        return rows.firstNotNullOfOrNull { datesIn(it).firstOrNull() }?.also { onUnsure() }
    }

    internal fun numeric(m: MatchResult, order: ScanProfile.DateOrder): LocalDate? {
        val (a, b, y) = m.destructured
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

    /** GST %: IGST, else CGST + SGST (or twice one of them), else a plain "GST 5%". Only standard rates. */
    fun gst(rows: List<String>): Double? {
        var igst: Double? = null
        var cgst: Double? = null
        var sgst: Double? = null
        var plain: Double? = null
        for (row in rows) for (m in gstRegex.findAll(row)) {
            val rate = m.groupValues[2].toDoubleOrNull() ?: continue
            when (m.groupValues[1].lowercase()) {
                "i" -> igst = igst ?: rate
                "c" -> cgst = cgst ?: rate
                "s", "ut" -> sgst = sgst ?: rate
                else -> plain = plain ?: rate
            }
        }
        val total = igst ?: when {
            cgst != null && sgst != null -> cgst + sgst
            cgst != null -> cgst * 2
            sgst != null -> sgst * 2
            else -> plain
        }
        return total?.let { PaymentMath.round2(it) }?.takeIf { it in gstRates }
    }

    /** The bill's total: a learned label first, else the strongest "total" label wins, and its largest figure. */
    fun amount(rows: List<String>, linesTotal: Double?, profile: ScanProfile? = null, onUnsure: () -> Unit = {}): Double? {
        val labels = listOfNotNull(profile?.amountLabel?.let(::labelRegex)) + amountLabels
        labels.forEachIndexed { i, label ->
            val found = rows.filter { label.containsMatchIn(it) && !notAmountTotal.containsMatchIn(it) }
                .mapNotNull { row -> numbers(row).filterNot { it.percent }.maxOfOrNull { it.value } }
                .filter { it >= 1.0 && (linesTotal == null || it >= linesTotal * 0.5) }
            if (found.isNotEmpty()) {
                if (i == labels.lastIndex) onUnsure()
                return found.max()
            }
        }
        return null
    }

    fun discounts(rows: List<String>, linesTotal: Double?): List<DiscountDraft> = rows
        .filter { discountRegex.containsMatchIn(it) && !Regex("""(?i)\btotal\b""").containsMatchIn(it) }
        .mapNotNull { row ->
            val percent = percentRegex.find(row)?.groupValues?.get(1)?.toDoubleOrNull()?.takeIf { it > 0 && it < 50 }
            val amount = numbers(row).filterNot { it.percent }.lastOrNull()?.value
                ?.takeIf { it > 0 && (linesTotal == null || it < linesTotal) && it != percent }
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

    private class Num(val value: Double, val index: Int, val percent: Boolean, val integerLike: Boolean, val digits: Int)

    private fun numbers(row: String): List<Num> {
        val tokens = tokens(row)
        return tokens.mapIndexedNotNull { i, raw -> number(raw, i, tokens.getOrNull(i + 1)) }
    }

    internal fun tokens(row: String): List<String> =
        row.split(Regex("""\s+""")).map { it.trim(',', ':', ';', '|', '(', ')', '[', ']') }.filter { it.isNotEmpty() }

    private fun number(raw: String, index: Int, next: String?): Num? {
        val percent = raw.endsWith("%") || next == "%"
        val text = raw.removeSuffix("%").removePrefix("Rs.").removePrefix("Rs").removePrefix("₹").removeSuffix("/-")
        val m = numberToken.matchEntire(text) ?: return null
        val value = text.replace(",", "").toDoubleOrNull() ?: return null
        return Num(value, index, percent, m.groupValues[2].isEmpty() && !text.contains(','), text.count(Char::isDigit))
    }

    /** "120.5mtr" or "120.5 mtrs": the unit word printed on or right after the quantity, as printed. */
    private fun unitWordAt(tokens: List<String>, index: Int): String? {
        Regex("""^[\d.,]+([A-Za-z]+)\.?$""").matchEntire(tokens[index])?.groupValues?.get(1)?.let { return it }
        return tokens.getOrNull(index + 1)?.trimEnd('.')?.takeIf { Regex("""^[A-Za-z]{1,7}$""").matches(it) }
    }

    private fun unitOf(word: String?, profile: ScanProfile?): QtyUnit? = word?.let {
        profile?.unitAliases?.get(it.lowercase())?.let(QtyUnit::ofCode) ?: QtyUnit.ofAlias(it)
    }

    internal class ItemRead(val item: OrderItem, val rawUnit: String?, val rawParticulars: String)

    fun items(rows: List<String>): List<OrderItem> = items(rows, null).map { it.item }

    internal fun items(rows: List<String>, profile: ScanProfile?): List<ItemRead> = rows.mapNotNull { item(it, profile) }
        .mapIndexed { i, read -> ItemRead(read.item.copy(serialNo = (i + 1).toString()), read.rawUnit, read.rawParticulars) }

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
        if (nonItemRow.containsMatchIn(row)) return null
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
                if (best == null && abs(qty.value * rate.value - amount.value) <= maxOf(1.0, amount.value * 0.01)) best = qty to rate
            }
            if (best != null) break
        }
        if (best == null) profile?.columns?.takeIf { it.count == nums.size }?.let { c -> best = nums[c.qty] to nums[c.rate] }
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
            ?: tokens.drop(first).firstNotNullOfOrNull { QtyUnit.ofAlias(it.trimEnd('.')) }
            ?: profile?.defaultUnit?.let(QtyUnit::ofCode)
        val particulars = profile?.particulars?.get(ScanProfile.key(raw)) ?: raw
        return ItemRead(
            OrderItem(
                particulars = particulars,
                quantity = PaymentMath.plain(qty.value),
                rate = PaymentMath.plain(rate.value),
                unit = (unit ?: QtyUnit.DEFAULT).code
            ),
            rawUnit = unitWord,
            rawParticulars = raw
        )
    }

    // ------------------------------------------------------------------ supplier

    /**
     * The one catalog party named near the top of the bill (or after "For"), when exactly one fits:
     * the text must be that party's name (ignoring M/s, Shri, Pvt Ltd and the like), or its name
     * followed by more words such as a city. Two candidates, or none, suggest nothing.
     */
    fun supplier(rows: List<String>, catalogNames: Collection<String>): String? {
        val catalog = catalogNames.map { it to PartyMatch.core(it) }.filter { it.second.replace(" ", "").length >= 4 }
        if (catalog.isEmpty()) return null
        val texts = (rows.take(12) + rows.filter { Regex("""(?i)^\s*for\b""").containsMatchIn(it) })
            .flatMap { row -> listOf(row) + row.split(Regex("""\s{2,}""")) }
            .map { it.replace(Regex("""(?i)^\s*(for|from|supplier|sold\s+by|seller)\s*[:\-]?\s*"""), "").trim() }
            .filter { it.count(Char::isLetter) >= 3 }
            .distinct()
        val found = LinkedHashSet<String>()
        for (text in texts) {
            val core = PartyMatch.core(text)
            if (core.isEmpty()) continue
            val tight = core.replace(" ", "")
            val fits = catalog.filter { (_, c) -> core == c || tight == c.replace(" ", "") || core.startsWith("$c ") }
            // The most specific catalog party wins ("Sajan Shree Aparels India" over "Sajan Shree Aparels").
            fits.maxByOrNull { it.second.length }?.let { found += SearchText.partyKey(it.first) + "\u0000" + it.first }
        }
        return found.singleOrNull()?.substringAfter('\u0000')
    }
}
