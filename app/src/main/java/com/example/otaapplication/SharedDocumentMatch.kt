package com.example.otaapplication

import com.example.otaapplication.data.BillIdentity
import com.example.otaapplication.data.PartyMatch
import com.example.otaapplication.data.PartyType
import com.example.otaapplication.data.SearchText
import java.time.LocalDate

internal object SharedDocumentMatch {
    enum class Kind { ORDER, ADVICE }
    data class Reference(val kind: Kind, val number: String) {
        fun belongsTo(test: Boolean): Boolean = OrderNumber.isTestFy(number) == test
    }

    private val marker = Regex("""\bOTA-RECORD:(ORDER|ADVICE):([A-Z0-9-]{1,40})\b""")
    private val orderTitle = Regex("""\bORDER\s+FORM\b""", RegexOption.IGNORE_CASE)
    private val adviceTitle = Regex("""\bPAYMENT\s+ADVICE\b""", RegexOption.IGNORE_CASE)
    private val orderLabel = Regex("""\b(?:Offer|Order)\s+No\.?\s*:?\s*(T?[0-9]{8,40})\b""", RegexOption.IGNORE_CASE)
    private val adviceLabel = Regex("""\bAdvice\s+No\.?\s*:?\s*(PA-?T?[0-9]{8,40}|T?[0-9]{8})\b""", RegexOption.IGNORE_CASE)

    fun marker(kind: Kind, number: String): String? =
        reference(kind, number)?.let { "OTA-RECORD:${it.kind}:${it.number}" }

    fun references(fileName: String?, rows: List<String>): List<Reference> {
        val text = rows.joinToString("\n")
        val marked = marker.findAll(text).mapNotNull {
            reference(Kind.valueOf(it.groupValues[1]), it.groupValues[2])
        }.distinct().toList()
        if (marked.isNotEmpty()) return marked
        val printed = buildList {
            if (orderTitle.containsMatchIn(text)) orderLabel.findAll(text).mapNotNullTo(this) { reference(Kind.ORDER, it.groupValues[1]) }
            if (adviceTitle.containsMatchIn(text)) adviceLabel.findAll(text).mapNotNullTo(this) { reference(Kind.ADVICE, it.groupValues[1]) }
        }.distinct()
        if (printed.isNotEmpty()) return printed
        val name = fileName?.uppercase()?.takeIf { it.endsWith(".PDF") }?.dropLast(4) ?: return emptyList()
        return listOfNotNull(when {
            name.startsWith("ORDER_") -> reference(Kind.ORDER, name.removePrefix("ORDER_"))
            name.startsWith("PA") -> reference(Kind.ADVICE, name)
            else -> null
        })
    }

    private fun reference(kind: Kind, raw: String): Reference? {
        val value = raw.trim().uppercase().takeIf { it.length <= 40 } ?: return null
        val number = when (kind) {
            Kind.ORDER -> value.takeIf { OrderNumber.isFy(it) || OrderNumber.prefixOf(it) != null }
            Kind.ADVICE -> value.removePrefix("PA-").takeIf(AdviceNumber::isFy)
                ?: value.takeIf { AdviceNumber.prefixOf(it) != null }
        }
        return number?.let { Reference(kind, it) }
    }

    data class Bill(val id: String, val number: String, val supplier: String, val date: LocalDate?)
    data class Bills(val choices: List<Bill>, val openDirectly: Boolean)

    fun bills(
        number: String,
        suppliers: Set<String>,
        date: LocalDate?,
        confident: Boolean,
        saved: List<Bill>
    ): Bills {
        val sameNumber = saved.filter { SearchText.billKey(it.number) == SearchText.billKey(number) }
        val ranked = sameNumber.mapNotNull { bill ->
            if (date != null && bill.date != null && BillIdentity.fy(date) != BillIdentity.fy(bill.date)) return@mapNotNull null
            val level = suppliers.maxOfOrNull { PartyMatch.level(it, bill.supplier, PartyType.SUPPLIER) }
            if (level == PartyMatch.Level.NONE && bill.supplier.isNotBlank()) return@mapNotNull null
            bill to level
        }
        // An exact catalog name wins over loose spellings; keep unknowns if there is no exact match.
        val chosen = ranked.filter { it.second == PartyMatch.Level.EXACT }.ifEmpty { ranked }.map { it.first }
        val only = chosen.singleOrNull()
        val supplier = suppliers.singleOrNull()
        return Bills(chosen, confident && only?.date != null && date != null &&
            supplier != null && only.supplier.isNotBlank() &&
            BillIdentity.supplierKey(supplier) == BillIdentity.supplierKey(only.supplier))
    }
}
