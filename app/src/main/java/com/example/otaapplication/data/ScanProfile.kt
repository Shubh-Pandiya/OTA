package com.example.otaapplication.data

import org.json.JSONObject

/**
 * What bill scanning has learned about one supplier's bills from what users saved after scanning:
 * where the bill number, date and total are printed, the date order, the usual GST %, OCR misreads
 * in figures, unit and particulars spellings, the item-table columns, and how to recognise the
 * supplier (GSTIN, header words).
 *
 * Every fact is a set of votes (value → bills that showed it); the value with most votes is used.
 * That makes profiles mergeable field by field ([merge]): the larger count of each value wins, so
 * two phones that learned at the same time keep each other's lessons, and merging twice changes
 * nothing. "Reset learning" starts a new generation ([gen]); a higher generation replaces a lower
 * one. Shared between devices as compact versioned JSON ([toJson], at most [MAX_BYTES]); photos and
 * OCR text are never part of it.
 */
data class ScanProfile(
    /** Catalog supplier name (not stored in the JSON: the row is keyed by the supplier's id). */
    val supplier: String,
    val gen: Int = 0,
    val bills: Int = 0,
    val gstins: Votes = emptyMap(),
    val keywords: Votes = emptyMap(),
    /** A label ("invoice no"), or "#n" for an unlabelled number on row n. */
    val billNoLabels: Votes = emptyMap(),
    val dateLabels: Votes = emptyMap(),
    val dateOrders: Votes = emptyMap(),
    val amountLabels: Votes = emptyMap(),
    val gstPercents: Votes = emptyMap(),
    val defaultUnits: Votes = emptyMap(),
    /** "count,qty,rate". */
    val columnVotes: Votes = emptyMap(),
    /** "O0": letter O read where the digit 0 is printed. */
    val fixes: Votes = emptyMap(),
    /** "mtrz\tM": unit word as printed → unit code. */
    val unitVotes: Votes = emptyMap(),
    /** "c0tton shrtng\tCotton Shirting": particulars as read ([key]) → as saved. */
    val particularVotes: Votes = emptyMap()
) {
    enum class DateOrder { DMY, MDY }

    /** Item rows with [count] figures: the [qty]-th and [rate]-th of them (0-based). */
    data class Columns(val count: Int, val qty: Int, val rate: Int)

    val isEmpty: Boolean get() = bills == 0

    val gstin: String? get() = gstins.top()
    val billNoLabel: String? get() = billNoLabels.top()?.takeUnless { it.startsWith("#") }
    val billNoRow: Int? get() = billNoLabels.top()?.takeIf { it.startsWith("#") }?.drop(1)?.toIntOrNull()
    val dateLabel: String? get() = dateLabels.top()
    val dateOrder: DateOrder? get() = dateOrders.top()?.let { runCatching { DateOrder.valueOf(it) }.getOrNull() }
    val amountLabel: String? get() = amountLabels.top()
    val gstPercent: Double? get() = gstPercents.top()?.toDoubleOrNull()
    val defaultUnit: String? get() = defaultUnits.top()
    val columns: Columns? get() = columnVotes.top()?.split(',')?.mapNotNull(String::toIntOrNull)
        ?.takeIf { it.size == 3 }?.let { (c, q, r) -> Columns(c, q, r) }

    val charFixes: Map<Char, Char> by lazy {
        fixes.keys.filter { it.length == 2 }.groupBy { it[0] }.mapValues { (_, keys) -> keys.maxBy { fixes.getValue(it) }[1] }
    }
    val unitAliases: Map<String, String> by lazy { pairs(unitVotes) }
    val particulars: Map<String, String> by lazy { pairs(particularVotes) }

    /** Header words seen on most of this supplier's bills (all of them after the first bill). */
    val stableKeywords: List<String> get() {
        val need = maxOf(1, (bills * 0.6).toInt())
        return keywords.entries.filter { it.value >= need }.sortedByDescending { it.value }.take(12).map { it.key }
    }

    /** Field by field, the larger count of each value; a newer generation replaces an older one. */
    fun merge(other: ScanProfile): ScanProfile = when {
        other.gen > gen -> other.copy(supplier = supplier)
        other.gen < gen -> this
        else -> ScanProfile(
            supplier = supplier,
            gen = gen,
            bills = maxOf(bills, other.bills),
            gstins = gstins.join(other.gstins),
            keywords = keywords.join(other.keywords),
            billNoLabels = billNoLabels.join(other.billNoLabels),
            dateLabels = dateLabels.join(other.dateLabels),
            dateOrders = dateOrders.join(other.dateOrders),
            amountLabels = amountLabels.join(other.amountLabels),
            gstPercents = gstPercents.join(other.gstPercents),
            defaultUnits = defaultUnits.join(other.defaultUnits),
            columnVotes = columnVotes.join(other.columnVotes),
            fixes = fixes.join(other.fixes),
            unitVotes = unitVotes.join(other.unitVotes),
            particularVotes = particularVotes.join(other.particularVotes)
        ).capped()
    }

    /** Everything forgotten, as a new generation that replaces older copies on every device. */
    fun reset(): ScanProfile = ScanProfile(supplier, gen = gen + 1)

    fun toJson(): String = JSONObject().apply {
        put("v", VERSION)
        put("g", gen)
        put("n", bills)
        fields().forEach { (name, votes) -> if (votes.isNotEmpty()) put(name, JSONObject(votes)) }
    }.toString()

    private fun fields(): List<Pair<String, Votes>> = listOf(
        "gi" to gstins, "kw" to keywords, "bl" to billNoLabels, "dl" to dateLabels, "do" to dateOrders,
        "al" to amountLabels, "gst" to gstPercents, "du" to defaultUnits, "col" to columnVotes,
        "fx" to fixes, "ua" to unitVotes, "pa" to particularVotes
    )

    /**
     * Fits the profile in [maxBytes] (as the cloud measures it) and the lists in [MAX_ALIASES]
     * by dropping the least-voted particulars, unit spellings and header words first.
     */
    fun capped(maxBytes: Int = MAX_BYTES): ScanProfile {
        var p = copy(
            particularVotes = particularVotes.keepTop(MAX_ALIASES),
            unitVotes = unitVotes.keepTop(MAX_ALIASES),
            keywords = keywords.keepTop(MAX_ALIASES),
            fixes = fixes.keepTop(MAX_ALIASES)
        )
        while (cloudBytes(p.toJson()) > maxBytes) {
            p = when {
                p.particularVotes.isNotEmpty() -> p.copy(particularVotes = p.particularVotes.keepTop(p.particularVotes.size - 1))
                p.keywords.size > 12 -> p.copy(keywords = p.keywords.keepTop(12))
                p.unitVotes.isNotEmpty() -> p.copy(unitVotes = p.unitVotes.keepTop(p.unitVotes.size - 1))
                else -> break
            }
        }
        return p
    }

    companion object {
        /** Format of [toJson]: a newer phone reads older profiles; an older phone ignores newer ones. */
        const val VERSION = 1
        /** Size budget of [toJson] (the cloud's check is 4096 bytes). */
        const val MAX_CHARS = 4_000
        const val MAX_BYTES = MAX_CHARS
        const val MAX_ALIASES = 40

        fun key(text: String): String = text.lowercase().replace(Regex("""\s+"""), " ").trim()

        /**
         * Upper bound of the size Postgres gives the JSON (jsonb text adds a space after every ':'
         * and ','; non-ASCII counts in UTF-8 bytes).
         */
        fun cloudBytes(json: String): Int = json.toByteArray(Charsets.UTF_8).size + json.count { it == ':' || it == ',' }

        fun fromJson(supplier: String, json: String): ScanProfile? = runCatching {
            val o = JSONObject(json)
            if (o.optInt("v", 1) > VERSION) return null
            fun votes(name: String): Votes = o.optJSONObject(name)?.let { m ->
                m.keys().asSequence().associateWith { m.optInt(it) }.filterValues { it > 0 }
            }.orEmpty()
            ScanProfile(
                supplier = supplier,
                gen = o.optInt("g"),
                bills = o.optInt("n"),
                gstins = votes("gi"), keywords = votes("kw"), billNoLabels = votes("bl"), dateLabels = votes("dl"),
                dateOrders = votes("do"), amountLabels = votes("al"), gstPercents = votes("gst"), defaultUnits = votes("du"),
                columnVotes = votes("col"), fixes = votes("fx"), unitVotes = votes("ua"), particularVotes = votes("pa")
            )
        }.getOrNull()

        private fun pairs(votes: Votes): Map<String, String> = votes.keys.filter { '\t' in it }
            .groupBy { it.substringBefore('\t') }
            .mapValues { (_, keys) -> keys.maxBy { votes.getValue(it) }.substringAfter('\t') }
    }
}

/** Value → number of bills that showed it. */
typealias Votes = Map<String, Int>

/** The value with most votes (ties: the one learned last). */
fun Votes.top(): String? = entries.lastOrNull { it.value == values.maxOrNull() }?.key

fun Votes.vote(value: String?): Votes = if (value.isNullOrBlank()) this else this - value + (value to (this[value] ?: 0) + 1)

fun Votes.join(other: Votes): Votes = (keys + other.keys).associateWith { maxOf(this[it] ?: 0, other[it] ?: 0) }

/** The [n] most-voted values (ties by value, so every device keeps the same ones). */
fun Votes.keepTop(n: Int): Votes = if (size <= n) this else {
    val keep = entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .take(maxOf(0, n)).map { it.key }.toSet()
    filterKeys { it in keep }
}
