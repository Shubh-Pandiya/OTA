package com.example.otaapplication

/**
 * "What's new" notes, bundled with each app (phone: assets/whats_new.txt, desktop: the
 * whats_new.txt resource) so they show offline. Shared by both apps.
 *
 * File format, newest first or in any order:
 * ```
 * 2.0.14
 * - Scan a paper bill to fill in a new bill.
 * - ...
 * ```
 * Lines starting with `#` and blank lines are ignored. Every release must add its version here;
 * a unit test fails the build when the current version has no notes.
 */
object WhatsNew {
    data class Release(val version: String, val notes: List<String>)

    /** At most this many bullets when several versions are combined; the oldest go first. */
    const val MAX_NOTES = 8

    fun parse(text: String): List<Release> {
        val out = mutableListOf<Release>()
        var version: String? = null
        var notes = mutableListOf<String>()
        fun flush() { version?.let { if (notes.isNotEmpty()) out += Release(it, notes) } }
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() || line.startsWith("#") -> Unit
                line.startsWith("-") -> if (version != null) notes += line.removePrefix("-").trim()
                else -> { flush(); version = line; notes = mutableListOf() }
            }
        }
        flush()
        return out.sortedWith { a, b -> compare(b.version, a.version) }
    }

    /** Numeric, part by part: 2.0.10 is newer than 2.0.9. */
    fun compare(a: String, b: String): Int {
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val c = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }

    private fun parts(v: String): List<Int> = v.trim().split('.', '-', '+').map { p -> p.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }

    fun has(all: List<Release>, version: String): Boolean = all.any { compare(it.version, version) == 0 }

    /**
     * The notes to show after an update from [lastSeen] to [current]: every release newer than
     * [lastSeen] up to [current], newest first, kept to [MAX_NOTES] bullets in total.
     */
    fun since(all: List<Release>, lastSeen: String?, current: String, maxNotes: Int = MAX_NOTES): List<Release> {
        var left = maxNotes
        return all
            .filter { compare(it.version, current) <= 0 && (lastSeen == null || compare(it.version, lastSeen) > 0) }
            .sortedWith { a, b -> compare(b.version, a.version) }
            .mapNotNull { r ->
                val keep = r.notes.take(left)
                left -= keep.size
                if (keep.isEmpty()) null else r.copy(notes = keep)
            }
    }

    /**
     * What to do on launch. [lastSeen] is the version whose notes were last shown (null if never);
     * [upgraded] is false on a fresh install, which records the version without showing anything.
     */
    sealed interface Decision {
        data object Nothing : Decision
        /** First launch of a fresh install: remember [current], show nothing. */
        data object Remember : Decision
        data class Show(val releases: List<Release>) : Decision
    }

    fun decide(all: List<Release>, lastSeen: String?, current: String, upgraded: Boolean): Decision = when {
        lastSeen != null && compare(lastSeen, current) >= 0 -> Decision.Nothing
        lastSeen == null && !upgraded -> Decision.Remember
        // Updated from a version older than these notes: just this version's.
        else -> (if (lastSeen == null) since(all.filter { compare(it.version, current) == 0 }, null, current) else since(all, lastSeen, current))
            .let { if (it.isEmpty()) Decision.Remember else Decision.Show(it) }
    }
}
