package com.example.otaapplication.data

import com.example.otaapplication.OrderItem
import java.time.LocalDate

/**
 * Learns a supplier's bill layout from what the user saved after a scan ([learn]), and recognises
 * the supplier of a new scan from what was learned ([supplier]). Pure: rows of text and values in,
 * a [ScanProfile] out. Only the profile is shared (never photos or OCR text).
 */
object ScanLearning {
    /** What the user saved for a scanned bill: the values as checked and corrected. */
    data class Confirmed(
        val billNo: String,
        val date: LocalDate?,
        val items: List<OrderItem>,
        val gstPercent: Double?,
        val amount: Double?
    )

    private val gstinRegex = Regex("""\b\d{2}[A-Z]{5}\d{4}[A-Z][A-Z\d]Z[A-Z\d]\b""")
    private val labeledGstin = Regex("""\bGSTIN(?:/UIN)?\s*[:#-]?\s*(\d(?:\s?[A-Z0-9]){14})\b""")
    private val sellerGstinPrefix = Regex("""^(?:SELLER|SUPPLIER)\s+(?=GSTIN\b)""")
    private val notKeywords = setOf(
        "tax", "invoice", "original", "duplicate", "triplicate", "recipient", "transporter", "supplier", "copy", "gstin",
        "state", "code", "phone", "mobile", "email", "mail", "road", "street", "near", "opp", "india", "bill", "memo",
        "cash", "credit", "debit", "date", "dated", "number", "pvt", "ltd", "private", "limited", "shree", "shri", "textile", "textiles"
    )

    /** The header of a bill: rows above the buyer's block (at most 8), where the supplier prints its name. */
    private fun header(rows: List<String>): List<String> = BillScanParser.supplierHeader(rows, 8)

    private fun gstins(rows: List<String>): Set<String> = buildSet {
        for (row in rows) {
            val text = row.uppercase()
            gstinRegex.findAll(text).forEach { add(it.value) }
            labeledGstin.findAll(text).mapNotNull(::readLabeledGstin).forEach { add(it) }
        }
    }

    private fun readLabeledGstin(match: MatchResult): String? =
        match.groupValues[1].filterNot(Char::isWhitespace).takeIf(gstinRegex::matches)

    private fun supplierGstins(rows: List<String>, head: List<String>): Set<String> {
        val labeled = rows.take(8).flatMap(BillScanParser::cells).mapNotNull { cell ->
            val text = cell.uppercase()
            sellerGstinPrefix.find(text)?.let { text.substring(it.range.last + 1) }
        }
        if (labeled.isEmpty()) return gstins(head)
        return labeled.mapNotNull { labeledGstin.matchAt(it, 0)?.let(::readLabeledGstin) }.toSet()
    }

    private fun words(rows: List<String>): Set<String> =
        rows.flatMap { it.lowercase().split(Regex("""[^a-z]+""")) }.filter { it.length >= 4 && it !in notKeywords }.toSet()

    /**
     * The supplier whose learned profile fits this bill: its GSTIN printed in the header, else most
     * of its header words. Only when exactly one supplier fits.
     */
    fun supplier(rows: List<String>, profiles: List<ScanProfile>): String? {
        val head = header(rows)
        val printedGstins = supplierGstins(rows, head)
        val matches = profiles.filter { it.gstin in printedGstins }.map { it.supplier }.distinct()
        if (matches.isNotEmpty()) return matches.singleOrNull()
        val seen = words(head)
        val scored = profiles.map { it to it.stableKeywords }.filter { it.second.size >= 2 }
            .map { (p, words) -> Triple(p, words.count { it in seen }, words.size) }
            .filter { (_, hits, size) -> hits >= 2 && hits >= size * 0.75 }
            .map { (p, hits, _) -> p to hits }
            .sortedByDescending { it.second }
        if (scored.isEmpty() || (scored.size > 1 && scored[1].second == scored[0].second)) return null
        return scored[0].first.supplier
    }

    /**
     * The profile after one more bill of [supplier]: what was read ([scan], from [rows]) compared
     * with what the user saved ([confirmed]).
     */
    fun learn(profile: ScanProfile?, supplier: String, rows: List<String>, scan: BillScanParser.Result, confirmed: Confirmed): ScanProfile {
        val clean = rows.map { it.replace("\t", "  ").replace('\u00a0', ' ').trim() }.filter { it.isNotEmpty() }
        val p = profile ?: ScanProfile(supplier)
        val seen = misreads(clean, confirmed)
        val fixes = p.charFixes + seen
        val fixed = clean.map { BillScanParser.fixNumbers(it, fixes) }
        val head = header(clean)
        val billNo = billNoAt(fixed, confirmed.billNo, fixes)
        val date = confirmed.date?.let { dateAt(fixed, it) }
        val lines = items(scan, confirmed.items)
        return p.copy(
            supplier = supplier,
            bills = p.bills + 1,
            gstins = p.gstins.vote(supplierGstins(clean, head).singleOrNull()),
            keywords = words(head).take(12).fold(p.keywords) { v, w -> v.vote(w) },
            billNoLabels = p.billNoLabels.vote(billNo),
            dateLabels = p.dateLabels.vote(date?.first),
            dateOrders = p.dateOrders.vote(date?.second?.name),
            amountLabels = p.amountLabels.vote(confirmed.amount?.let { amountLabelAt(fixed, it) }),
            gstPercents = p.gstPercents.vote(confirmed.gstPercent?.let(PaymentMath::plain)),
            defaultUnits = p.defaultUnits.vote(lines.defaultUnit),
            columnVotes = p.columnVotes.vote(columns(fixed, confirmed.items)?.let { "${it.count},${it.qty},${it.rate}" }),
            fixes = seen.entries.fold(p.fixes) { v, (from, to) -> v.vote("$from$to") },
            unitVotes = lines.units.entries.fold(p.unitVotes) { v, (word, unit) -> v.vote("$word\t$unit") },
            particularVotes = lines.particulars.entries.fold(p.particularVotes) { v, (raw, saved) -> v.vote("$raw\t$saved") }
        ).capped()
    }

    // ------------------------------------------------------------------ misreads

    /** Letter → digit swaps that turn a printed word into one of the confirmed figures or the bill number. */
    internal fun misreads(rows: List<String>, confirmed: Confirmed): Map<Char, Char> {
        val targets = buildSet {
            if (confirmed.billNo.isNotBlank()) add(confirmed.billNo.trim())
            confirmed.amount?.let { addAll(figures(it)) }
            confirmed.items.forEach { item ->
                PaymentMath.parse(item.quantity)?.let { addAll(figures(it)) }
                PaymentMath.parse(item.rate)?.let { addAll(figures(it)) }
            }
        }
        val found = mutableMapOf<Char, Char>()
        for (row in rows) for (word in BillScanParser.tokens(row)) {
            if (word.none(Char::isDigit) && word.length < 3) continue
            val bare = word.removePrefix("₹").removeSuffix("/-").replace(",", "")
            for (target in targets) swaps(bare, target)?.let { found += it }
        }
        return found
    }

    private fun figures(value: Double): List<String> =
        listOf(PaymentMath.plain(value), String.format(java.util.Locale.ROOT, "%.2f", value)).distinct()

    /** The letter → digit swaps that make [read] equal [target], or null when it doesn't fit. */
    private fun swaps(read: String, target: String): Map<Char, Char>? {
        if (read.length != target.length || read.equals(target, ignoreCase = true)) return null
        val swaps = mutableMapOf<Char, Char>()
        for (i in read.indices) {
            val r = read[i]
            val t = target[i]
            if (r.equals(t, ignoreCase = true)) continue
            if (!t.isDigit() || r !in BillScanParser.confusables[t].orEmpty()) return null
            swaps[r] = t
        }
        return swaps
    }

    // ------------------------------------------------------------------ where things are printed

    /** The label (or, unlabelled, "#row") where the confirmed bill number is printed. */
    private fun billNoAt(rows: List<String>, billNo: String, fixes: Map<Char, Char>): String? {
        val target = billNo.trim()
        if (target.isEmpty()) return null
        rows.forEachIndexed { i, row ->
            var at = row.indexOf(target, ignoreCase = true)
            if (at < 0) at = BillScanParser.fixBillNo(row, fixes).indexOf(target, ignoreCase = true)
            if (at < 0) return@forEachIndexed
            val label = BillScanParser.labelBefore(row, at)
            return label ?: "#$i"
        }
        return null
    }

    /** The label by the confirmed date, and whether its figures were day-first or month-first. */
    private fun dateAt(rows: List<String>, date: LocalDate): Pair<String?, ScanProfile.DateOrder?>? {
        for (row in rows) {
            for (m in BillScanParser.numericDates(row)) {
                val order = ScanProfile.DateOrder.entries.firstOrNull { BillScanParser.numeric(m, it) == date } ?: continue
                // "05/05/2026" says nothing about the order.
                val telling = BillScanParser.numeric(m, ScanProfile.DateOrder.DMY) != BillScanParser.numeric(m, ScanProfile.DateOrder.MDY)
                return BillScanParser.labelBefore(row, m.range.first) to order.takeIf { telling }
            }
            for (m in BillScanParser.textDates(row)) {
                if (BillScanParser.textual(m) == date) return BillScanParser.labelBefore(row, m.range.first) to null
            }
        }
        return null
    }

    /** The label of the row printing the confirmed total (the last such row: totals sit at the foot). */
    private fun amountLabelAt(rows: List<String>, amount: Double): String? = rows.lastOrNull { row ->
        BillScanParser.tokens(row).any { PaymentMath.parse(it.removePrefix("₹").replace(",", "")) == PaymentMath.round2(amount) }
    }?.let { row ->
        val token = BillScanParser.tokens(row).first { PaymentMath.parse(it.removePrefix("₹").replace(",", "")) == PaymentMath.round2(amount) }
        BillScanParser.labelBefore(row, row.indexOf(token))?.takeIf { label -> label.split(' ').any { it.length >= 3 } }
    }

    /** Which of an item row's figures held the confirmed qty and rate. */
    private fun columns(rows: List<String>, items: List<OrderItem>): ScanProfile.Columns? {
        for (item in items) {
            val qty = PaymentMath.parse(item.quantity) ?: continue
            val rate = PaymentMath.parse(item.rate) ?: continue
            for (row in rows) {
                val figures = BillScanParser.itemFigures(row)
                val q = figures.indexOf(qty)
                if (q < 0) continue
                val r = figures.withIndex().firstOrNull { it.index > q && it.value == rate }?.index ?: continue
                return ScanProfile.Columns(figures.size, q, r)
            }
        }
        return null
    }

    // ------------------------------------------------------------------ item names and units

    /**
     * Spellings learned from the item lines: particulars as read → as saved, unit word as printed →
     * unit saved, and the unit to assume when none is printed. Lines are paired by qty and rate,
     * else by position when the count didn't change.
     */
    private class Lines(val particulars: Map<String, String>, val units: Map<String, String>, val defaultUnit: String?)

    private fun items(scan: BillScanParser.Result, saved: List<OrderItem>): Lines {
        val aliases = mutableMapOf<String, String>()
        val units = mutableMapOf<String, String>()
        var defaultUnit: String? = null
        val used = mutableSetOf<Int>()
        scan.items.forEachIndexed { i, read ->
            val match = saved.indices.firstOrNull { j ->
                j !in used && PaymentMath.parse(saved[j].quantity) == PaymentMath.parse(read.quantity) &&
                    PaymentMath.parse(saved[j].rate) == PaymentMath.parse(read.rate)
            } ?: i.takeIf { scan.items.size == saved.size && it !in used } ?: return@forEachIndexed
            used += match
            val final = saved[match]
            val raw = scan.rawParticulars.getOrNull(i).orEmpty()
            if (raw.isNotBlank() && final.particulars.isNotBlank() && final.particulars.trim() != raw) {
                aliases[ScanProfile.key(raw)] = final.particulars.trim()
            }
            if (final.unit.isNotBlank() && final.unit != read.unit) {
                val word = scan.rawUnits.getOrNull(i)
                if (word != null) units[word.lowercase()] = final.unit else defaultUnit = final.unit
            }
        }
        return Lines(aliases, units, defaultUnit)
    }
}
