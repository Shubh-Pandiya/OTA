package com.example.otaapplication.data

import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Forgiving buyer/supplier name matching, used to find the bills a payment advice can pay.
 *
 * Party names are typed by hand on orders ("Shyam Garments Surat", "M/s Raymond Ltd.") and picked
 * from the catalog on advices ("Shyam Garments", "Raymond"), so an exact match misses real bills.
 *
 * The catalog has the last word: two names that are separate catalog parties ("Sajan Shree Aparels"
 * and "Sajan Shree Aparels India Pvt Ltd") never match, and a loosely typed name belongs to the most
 * specific catalog party it fits. Forgiveness for names outside the catalog stays, as long as it
 * doesn't take a name for another catalog party. Kept Android-free: the desktop app compiles this file as-is.
 */
object PartyMatch {
    enum class Level { NONE, CLOSE, EXACT }

    private val nonWord = Regex("[^\\p{L}\\p{N}]+")
    private val statementNonWord = Regex("[^\\p{L}\\p{M}\\p{N}]+")
    private val honorifics = setOf("shree", "shri", "sri", "shre", "shrii")
    private val leading = listOf(listOf("m", "s"), listOf("ms"), listOf("messrs"), listOf("messers"))
    private val trailing = setOf("pvt", "private", "ltd", "limited", "llp", "co", "company", "inc", "corp", "corporation", "and")

    /** The comparable core of a party name: first line, no punctuation, honorifics and company suffixes. */
    fun core(text: String): String = core(text, nonWord)

    private fun core(text: String, separator: Regex): String {
        var words = SearchText.firstLine(text).lowercase().replace("&", " and ")
            .split(separator).filter { it.isNotEmpty() }
            .map { if (it in honorifics) "shri" else it }
        leading.firstOrNull { prefix -> words.size > prefix.size && words.take(prefix.size) == prefix }
            ?.let { words = words.drop(it.size) }
        while (words.size > 1 && words.last() in trailing) words = words.dropLast(1)
        return words.joinToString(" ")
    }

    /**
     * By name alone. EXACT: same name ignoring case and spacing. CLOSE: same core, same core ignoring
     * spaces, or one name is the other plus extra trailing words (usually the city typed on the same line).
     */
    fun nameLevel(a: String, b: String): Level {
        val keyA = SearchText.partyKey(a)
        val keyB = SearchText.partyKey(b)
        if (keyA.isEmpty() || keyB.isEmpty()) return Level.NONE
        if (keyA == keyB) return Level.EXACT
        val coreA = core(a)
        val coreB = core(b)
        if (coreA.isEmpty() || coreB.isEmpty()) return Level.NONE
        if (coreA == coreB || coreA.replace(" ", "") == coreB.replace(" ", "")) return Level.CLOSE
        val wordsA = coreA.split(' ')
        val wordsB = coreB.split(' ')
        val (short, long) = if (wordsA.size <= wordsB.size) wordsA to wordsB else wordsB to wordsA
        return if (isPrefix(short, long)) Level.CLOSE else Level.NONE
    }

    private fun isPrefix(short: List<String>, long: List<String>) =
        long.take(short.size) == short && short.joinToString("").length >= 3

    /**
     * [a] and [b] as [type] names: [nameLevel], except that names of two different catalog parties
     * never match, and two spellings of the same catalog party are at least CLOSE.
     */
    fun level(a: String, b: String, type: PartyType): Level {
        val byName = nameLevel(a, b)
        if (byName == Level.EXACT) return byName
        val catalog = catalog(type) ?: return byName
        val ownerA = catalog.owner(a)
        val ownerB = catalog.owner(b)
        return when {
            ownerA is Owner.Party && ownerB is Owner.Party -> if (ownerA.key == ownerB.key) maxOf(byName, Level.CLOSE) else Level.NONE
            ownerA == Owner.Unknown || ownerB == Owner.Unknown -> byName
            ownerA == Owner.Ambiguous && ownerB == Owner.Ambiguous -> byName
            // A name that fits several catalog parties can't be taken for one of them.
            else -> Level.NONE
        }
    }

    /** A buyer/supplier pair matches as well as its weaker side. */
    fun pairLevel(buyerA: String, supplierA: String, buyerB: String, supplierB: String): Level =
        minOf(level(buyerA, buyerB, PartyType.BUYER), level(supplierA, supplierB, PartyType.SUPPLIER))

    fun matches(a: String, b: String, type: PartyType): Boolean = level(a, b, type) != Level.NONE

    /** [a] and [b] are names of two different catalog parties. */
    fun separateParties(a: String, b: String, type: PartyType): Boolean {
        val catalog = catalog(type) ?: return false
        val ownerA = catalog.owner(a)
        val ownerB = catalog.owner(b)
        return ownerA is Owner.Party && ownerB is Owner.Party && ownerA.key != ownerB.key
    }

    /**
     * A key for [name] that is the same for every spelling of one party and differs between
     * catalog parties: the catalog party's core without spaces (plus its exact name when two catalog
     * parties share that core), else the name's own core without spaces.
     */
    fun identityKey(name: String, type: PartyType): String {
        val owner = catalog(type)?.owner(name)
        return if (owner is Owner.Party) owner.identity else core(name).replace(" ", "")
    }

    // ------------------------------------------------------------------ catalog

    /** Whose name a typed name is: a catalog party, several of them, or none. */
    sealed interface Owner {
        /** [key]: the catalog name's partyKey. */
        data class Party(val key: String, val identity: String) : Owner
        data object Ambiguous : Owner
        data object Unknown : Owner
    }

    /** The buyers' or suppliers' catalog names, indexed for [owner]. */
    class Catalog private constructor(names: Collection<String>, private val coreOf: (String) -> String) {
        constructor(names: Collection<String>) : this(names, PartyMatch::core)

        private class Entry(val key: String, val core: String) {
            val tight: String = core.replace(" ", "")
        }

        private val byKey: Map<String, Entry>
        private val byCore: Map<String, List<Entry>>
        private val byTight: Map<String, List<Entry>>
        /** Catalog parties by each shorter run of their leading core words ("sajan shri aparels" for "... india"). */
        private val byLeadingWords: Map<String, List<Entry>>
        private val owners = ConcurrentHashMap<String, Owner>()
        private val statementOwners = HashMap<String, Owner>()
        private val statementNames = names.filter { SearchText.partyKey(it).isNotEmpty() }
        private val statementCatalog by lazy {
            Catalog(statementNames.map(::statementText)) { core(it, statementNonWord) }
        }
        private val statementExactKeys by lazy { statementNames.groupingBy(SearchText::partyKey).eachCount() }
        private val statementKeys by lazy { statementNames.groupBy { SearchText.partyKey(statementText(it)) } }

        init {
            val entries = names.map { Entry(SearchText.partyKey(it), coreOf(it)) }
                .filter { it.key.isNotEmpty() && it.core.isNotEmpty() }
                .distinctBy { it.key }
            byKey = entries.associateBy { it.key }
            byCore = entries.groupBy { it.core }
            byTight = entries.groupBy { it.tight }
            val leadingWords = HashMap<String, MutableList<Entry>>()
            for (e in entries) {
                val words = e.core.split(' ')
                for (n in 1 until words.size) {
                    val head = words.take(n)
                    if (head.joinToString("").length >= 3) leadingWords.getOrPut(head.joinToString(" ")) { ArrayList() } += e
                }
            }
            byLeadingWords = leadingWords
        }

        fun owner(name: String): Owner = SearchText.partyKey(name).let { key ->
            if (key.isEmpty()) Owner.Unknown else owners.getOrPut(key) { resolve(name, key) }
        }

        /** Statement-only spelling tolerance; does not change payment matching or bill identity. */
        fun statementOwner(text: String): Owner = statementOwners.getOrPut(text) {
            val lines = text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
            val first = lines.firstOrNull() ?: return@getOrPut Owner.Unknown
            fun original(entry: Owner): Owner {
                if (entry !is Owner.Party) return entry
                val key = statementKeys.getValue(entry.key).singleOrNull()?.let(SearchText::partyKey)
                    ?: return Owner.Ambiguous
                return Owner.Party(key, entry.identity)
            }
            val firstKey = SearchText.partyKey(first)
            if (statementExactKeys[firstKey] == 1) return@getOrPut Owner.Party(firstKey, firstKey)
            if (statementExactKeys[firstKey] != null) return@getOrPut Owner.Ambiguous
            val normalized = statementText(first)
            val normalizedKey = SearchText.partyKey(normalized)
            val normalizedCore = statementCatalog.coreOf(normalized)
            statementCatalog.byKey[normalizedKey]?.let { return@getOrPut original(statementCatalog.party(it)) }
            statementCatalog.exactCore(normalizedCore)?.let { return@getOrPut original(it) }

            val words = normalizedCore.split(' ')
            val spelling = statementCatalog.byKey.values.filter { entry ->
                val expected = entry.core.split(' ')
                words.size == expected.size && words.zip(expected).filter { (a, b) -> a != b }
                    .singleOrNull()?.let { (a, b) -> oneEdit(a, b) } == true
            }
            original(statementCatalog.one(spelling) ?: Owner.Unknown).takeUnless { it == Owner.Unknown }?.let {
                return@getOrPut it
            }
            val byName = original(statementCatalog.owner(normalized))
            if (byName != Owner.Unknown) return@getOrPut byName

            // Some imported records put a heading on line one. Only accept an exact catalog name below it.
            original(statementCatalog.one(lines.drop(1).mapNotNull {
                statementCatalog.byKey[SearchText.partyKey(statementText(it))]
            }) ?: Owner.Unknown)
        }

        private fun resolve(name: String, key: String): Owner {
            byKey[key]?.let { return party(it) }
            val core = coreOf(name)
            if (core.isEmpty()) return Owner.Unknown
            exactCore(core)?.let { return it }
            // The name is a catalog party plus more words (a city): the longest such party wins.
            val words = core.split(' ')
            for (n in words.size - 1 downTo 1) {
                val head = words.take(n)
                if (head.joinToString("").length < 3) break
                one(byCore[head.joinToString(" ")].orEmpty())?.let { return it }
            }

            // The name is the start of catalog parties' names: only one may fit.
            one(byLeadingWords[core].orEmpty())?.let { return it }
            return Owner.Unknown
        }

        private fun exactCore(core: String): Owner? =
            one(byCore[core].orEmpty() + byTight[core.replace(" ", "")].orEmpty())

        private fun one(found: List<Entry>): Owner? {
            val list = found.distinct()
            return when (list.size) {
                0 -> null
                1 -> party(list[0])
                else -> Owner.Ambiguous
            }
        }

        private fun party(e: Entry): Owner.Party =
            Owner.Party(e.key, if (byTight.getValue(e.tight).size > 1) "${e.tight}~${e.key}" else e.tight)
    }

    private fun statementText(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFC).replace('\u00a0', ' ')
            .replace('\u202f', ' ').replace("\u200b", "").replace("\ufeff", "")

    private fun oneEdit(a: String, b: String): Boolean {
        if (minOf(a.length, b.length) < 4 || kotlin.math.abs(a.length - b.length) > 1) return false
        if (a.length == b.length) return a.indices.count { a[it] != b[it] } == 1
        val (short, long) = if (a.length < b.length) a to b else b to a
        val at = short.indices.firstOrNull { short[it] != long[it] } ?: short.length
        return short.substring(at) == long.substring(at + 1)
    }

    @Volatile private var loader: ((PartyType) -> Collection<String>)? = null
    private val generation = AtomicInteger()
    private val catalogs = ConcurrentHashMap<PartyType, Catalog>()

    /**
     * Where catalog names come from: the open data set's live buyers or suppliers. Set by the local
     * database; null matches by name alone.
     */
    fun useCatalog(load: ((PartyType) -> Collection<String>)?) {
        loader = load
        catalogChanged()
    }

    /** Buyers or suppliers were added, renamed or removed (or the data set changed): reload on next use. */
    fun catalogChanged() {
        generation.incrementAndGet()
        catalogs.clear()
    }

    private fun catalog(type: PartyType): Catalog? {
        catalogs[type]?.let { return it }
        val load = loader ?: return null
        val before = generation.get()
        val loaded = Catalog(runCatching { load(type) }.getOrElse { return null })
        if (generation.get() == before) catalogs.putIfAbsent(type, loaded)
        return loaded
    }
}
