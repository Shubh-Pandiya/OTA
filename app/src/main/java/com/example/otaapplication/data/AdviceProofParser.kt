package com.example.otaapplication.data

import com.example.otaapplication.data.ChequeDetails.Field
import java.util.Locale

internal object AdviceProofParser {
    data class Reading(val text: String, val lowConfidence: Boolean = false)

    data class Scan(
        val mode: PaymentMode,
        val modeLabel: String,
        val reference: Reading? = null,
        val fields: Map<Field, Reading> = emptyMap()
    )

    private val chequeNo = Regex("""\bche(?:que|ck)\s*(?:no\.?|number|#)\s*[:#-]?\s*([0-9]{6})\b""", RegexOption.IGNORE_CASE)
    private val chequeForm = Regex("""\b(?:pay\s+to(?:\s+the\s+order\s+of)?|a\s*/\s*c\s+payee|bearer)\b""", RegexOption.IGNORE_CASE)
    private val chequeWord = Regex("""\bche(?:que|ck)\b""", RegexOption.IGNORE_CASE)
    private val micr = Regex("""(?:[⑆⑈⑉'":]\s*)?([0-9]{6})[⑆⑈⑉'":\s]+[0-9]{9}(?:[⑆⑈⑉'":\s]+[0-9]{6})?(?:[⑆⑈⑉'":\s]+[0-9]{2})?[⑆⑈⑉'":\s]*""")
    private val online = Regex("""\b(?:UPI|NEFT|RTGS|IMPS|bank transfer|online payment)\b""", RegexOption.IGNORE_CASE)
    private val cash = Regex("""\b(?:cash\s+(?:paid|payment|receipt)|paid\s+(?:in|by)\s+cash)\b""", RegexOption.IGNORE_CASE)
    private val txn = Regex("""\b(?:UTR|(?:UPI\s+)?(?:transaction|txn|reference|ref)\s*(?:id|no\.?|number|#)|RRN)\s*[:#-]?\s*([a-z0-9][a-z0-9-]{5,39})\b""", RegexOption.IGNORE_CASE)
    private val receipt = Regex("""\breceipt\s*(?:no\.?|number|#)\s*[:#-]?\s*([a-z0-9][a-z0-9-]{2,39})\b""", RegexOption.IGNORE_CASE)
    private val ifsc = Regex("""\b[A-Z]{4}0[A-Z0-9]{6}\b""")
    private val date = Regex("""\b(?:\d{4}[-/.][0-9]{1,2}[-/.][0-9]{1,2}|\d{1,2}[-/.\s]\d{1,2}[-/.\s]\d{4})\b""")
    private val spacedDate = Regex("""(?<!\d)\d\s+\d\s+\d\s+\d\s+\d\s+\d\s+\d\s+\d(?!\d)""")
    private val money = Regex("""(?:₹|Rs\.?\s*|INR\s*)\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)(?![0-9.,])""", RegexOption.IGNORE_CASE)
    private val amount = Regex("""\b(?:cheque\s+)?amount\s*[:=]\s*(?:₹|Rs\.?|INR)?\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)(?![0-9.,])""", RegexOption.IGNORE_CASE)
    private val bank = Regex("""[a-z][a-z .&'-]{1,70}\bbank\b(?:\s+of\s+[a-z .&'-]{2,45}|\s+(?:ltd\.?|limited))?""", RegexOption.IGNORE_CASE)

    fun read(rows: List<String>): Scan? {
        val lines = rows.map(String::trim).filter(String::isNotEmpty)
        val text = lines.joinToString("\n")
        val printedNumber = capture(chequeNo, text)
        val micrNumber = lines.takeLast(4).mapNotNull { micr.matchEntire(it)?.groupValues?.get(1) }.distinct().singleOrNull()
        val hasCheque = printedNumber != null || (chequeWord.containsMatchIn(text) && chequeForm.containsMatchIn(text)) ||
            (micrNumber != null && chequeForm.containsMatchIn(text))
        val onlineLabel = online.find(text)?.value
        val hasCash = cash.containsMatchIn(text)
        if (listOf(hasCheque, onlineLabel != null, hasCash).count { it } != 1) return null

        if (onlineLabel != null) {
            val label = when (onlineLabel.uppercase(Locale.ROOT)) {
                "UPI", "NEFT", "RTGS", "IMPS" -> onlineLabel.uppercase(Locale.ROOT)
                else -> "Online transfer"
            }
            return Scan(PaymentMode.ONLINE, label, capture(txn, text)?.let(::Reading))
        }
        if (hasCash) return Scan(PaymentMode.CASH, "Cash", capture(receipt, text)?.let(::Reading))

        val dateLabel = Regex("""\b(?:cheque\s+)?date\s*[:=-]?\s*""", RegexOption.IGNORE_CASE)
        val labelledDates = lines.mapNotNull { line -> dateLabel.find(line)?.let { line.substring(it.range.last + 1) } }
        val dateRead = dates(labelledDates)?.let(::Reading)
            ?: dates(lines)?.let { Reading(it, lowConfidence = true) }
        val bankRead = labelled(lines, "bank(?: name)?")?.let(::Reading)
            ?: lines.take(5).flatMap { it.split(Regex("""\s{2,}""")) }.mapNotNull { bank.matchEntire(it.trim())?.value }
                .distinct().singleOrNull()?.let { Reading(it, lowConfidence = true) }
        val chequeAmount = capture(amount, text)?.let { Reading(it.replace(",", "")) }
            ?: capture(money, text)?.let { Reading(it.replace(",", ""), lowConfidence = true) }
        val fields = buildMap {
            dateRead?.let { put(Field.DATE, it) }
            bankRead?.let { put(Field.BANK, it) }
            labelled(lines, "branch(?: name)?")?.let { put(Field.BRANCH, Reading(it)) }
            ifsc.findAll(text.uppercase(Locale.ROOT)).map { it.value }.distinct().toList().singleOrNull()
                ?.let { put(Field.IFSC, Reading(it, lowConfidence = !Regex("""\bIFSC\b""", RegexOption.IGNORE_CASE).containsMatchIn(text))) }
            chequeAmount?.takeIf { ChequeDetails().with(Field.AMOUNT, it.text).problem() == null }?.let { put(Field.AMOUNT, it) }
            labelled(lines, "drawer(?: name)?|(?:account|a/c)\\s+(?:holder(?: name)?|name)")?.let { put(Field.DRAWER, Reading(it)) }
        }
        val reference = printedNumber?.let(::Reading)
            ?: micrNumber?.let { Reading(it, lowConfidence = true) }
        return Scan(PaymentMode.CHEQUE, "Cheque", reference, fields)
    }

    private fun capture(pattern: Regex, text: String): String? =
        pattern.findAll(text).map { it.groupValues[1] }.distinct().toList().singleOrNull()

    private fun labelled(rows: List<String>, label: String): String? {
        val pattern = Regex("""\b(?:$label)\s*[:=]\s*(.+)""", RegexOption.IGNORE_CASE)
        return rows.mapNotNull { row ->
            pattern.find(row)?.groupValues?.get(1)?.split(Regex("""\s{2,}"""), limit = 2)?.first()?.trim()
                ?.takeIf { it.length in 2..80 && it.any(Char::isLetter) }
        }.distinct().singleOrNull()
    }

    private fun dates(lines: List<String>): String? {
        fun normalized(parts: List<String>): String? {
            val (year, month, day) = if (parts.first().length == 4) parts else listOf(parts[2], parts[1], parts[0])
            return "$year-${month.padStart(2, '0')}-${day.padStart(2, '0')}".takeIf(ChequeDetails::validDate)
        }
        return lines.flatMap { line ->
            date.findAll(line).mapNotNull { normalized(it.value.split(Regex("""[-/.\s]"""))) }.toList() +
                spacedDate.findAll(line).mapNotNull {
                    val digits = it.value.filter(Char::isDigit)
                    normalized(listOf(digits.take(2), digits.substring(2, 4), digits.takeLast(4)))
                }.toList()
        }.distinct().singleOrNull()
    }
}
