package com.example.otaapplication.data

import com.example.otaapplication.data.PartyMatch.Level
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.LocalDate

class PartyMatchTest {
    private val sajan = "Sajan Shree Aparels"
    private val sajanIndia = "Sajan Shree Aparels India Pvt Ltd"

    @After
    fun noCatalog() = PartyMatch.useCatalog(null)

    @Test
    fun sameNameIgnoringCaseAndSpacingIsExact() {
        assertEquals(Level.EXACT, PartyMatch.nameLevel("Raymond  Ltd", "raymond ltd"))
        assertEquals(Level.EXACT, PartyMatch.nameLevel("Ram Textiles\nIndore", "ram textiles"))
    }

    @Test
    fun cityTypedAfterTheNameIsClose() {
        assertEquals(Level.CLOSE, PartyMatch.nameLevel("Shyam Garments Surat", "Shyam Garments"))
        assertEquals(Level.CLOSE, PartyMatch.nameLevel("Arvind", "Arvind Ahmedabad"))
        assertEquals(Level.CLOSE, PartyMatch.nameLevel("Raymond Ltd", "Raymond Mumbai"))
        assertEquals(Level.CLOSE, PartyMatch.nameLevel("Shyam Garments, Surat", "Shyam Garments"))
    }

    @Test
    fun punctuationHonorificsAndCompanySuffixesAreIgnored() {
        assertEquals(Level.CLOSE, PartyMatch.nameLevel("M/s. Raymond Ltd.", "Raymond"))
        assertEquals(Level.CLOSE, PartyMatch.nameLevel("Shree Ram Textiles Pvt Ltd", "Shri Ram Textiles"))
        assertEquals(Level.CLOSE, PartyMatch.nameLevel("Vimal & Co", "Vimal"))
        assertEquals(Level.CLOSE, PartyMatch.nameLevel("Vimal and Sons", "Vimal & Sons"))
        assertEquals(Level.CLOSE, PartyMatch.nameLevel("SiyaRam Silk", "Siya Ram Silk"))
    }

    @Test
    fun differentPartiesDoNotMatch() {
        assertEquals(Level.NONE, PartyMatch.nameLevel("Raymond", "Arvind"))
        assertEquals(Level.NONE, PartyMatch.nameLevel("Shyam Garments", "Shyam Textiles"))
        assertEquals(Level.NONE, PartyMatch.nameLevel("", "Raymond"))
        assertEquals(Level.NONE, PartyMatch.nameLevel("Ra", "Ra Textiles"))
    }

    @Test
    fun pairMatchesAsWellAsItsWeakerSide() {
        assertEquals(Level.CLOSE, PartyMatch.pairLevel("Shyam Garments", "Arvind", "Shyam Garments", "Arvind Ahmedabad"))
        assertEquals(Level.EXACT, PartyMatch.pairLevel("Shyam Garments", "arvind", "shyam garments", "Arvind"))
        assertEquals(Level.NONE, PartyMatch.pairLevel("Shyam Garments", "Raymond", "Shyam Garments Surat", "Arvind Ahmedabad"))
    }

    @Test
    fun catalogPartiesSharingWordsNeverMatch() {
        // By name alone the shorter name looks like the longer one with its words cut off.
        assertEquals(Level.CLOSE, PartyMatch.nameLevel(sajan, sajanIndia))
        PartyMatch.useCatalog { if (it == PartyType.BUYER) listOf(sajan, sajanIndia, "Ram Textiles") else listOf("Raymond") }
        val buyer = PartyType.BUYER

        assertEquals(Level.NONE, PartyMatch.level(sajan, sajanIndia, buyer))
        assertEquals(Level.EXACT, PartyMatch.level(sajan, "sajan  shree aparels", buyer))
        // Loosely typed names belong to the most specific catalog party they fit.
        assertEquals(Level.CLOSE, PartyMatch.level("Sajan Shree Aparels India Pvt Ltd Surat", sajanIndia, buyer))
        assertEquals(Level.NONE, PartyMatch.level("Sajan Shree Aparels India Pvt Ltd Surat", sajan, buyer))
        assertEquals(Level.CLOSE, PartyMatch.level("Sajan Shree Aparels India Private Limited", sajanIndia, buyer))
        assertEquals(Level.CLOSE, PartyMatch.level("M/s Sajan Shri Aparels, Surat", sajan, buyer))
        assertEquals(Level.NONE, PartyMatch.level("M/s Sajan Shri Aparels, Surat", sajanIndia, buyer))
        // Two spellings of one catalog party match each other.
        assertEquals(Level.CLOSE, PartyMatch.level("Sajan Shri Aparels Surat", "Sajan Shree Aparels, Mumbai", buyer))
        // A name that fits both is taken for neither.
        assertEquals(Level.NONE, PartyMatch.level("Sajan Shree", sajan, buyer))
        assertEquals(Level.NONE, PartyMatch.level("Sajan Shree", sajanIndia, buyer))
        // Names outside the catalog keep the forgiving match.
        assertEquals(Level.CLOSE, PartyMatch.level("Shyam Garments Surat", "Shyam Garments", buyer))
        assertEquals(Level.CLOSE, PartyMatch.level("Ram Textiles Indore", "Ram Textiles", buyer))

        assertEquals(Level.NONE, PartyMatch.pairLevel(sajan, "Raymond", sajanIndia, "Raymond"))
        assertEquals(Level.CLOSE, PartyMatch.pairLevel(sajanIndia, "Raymond", "Sajan Shree Aparels India, Surat", "Raymond Mumbai"))
        assertEquals(true, PartyMatch.separateParties(sajan, "Sajan Shree Aparels India Pvt Ltd Surat", buyer))
    }

    @Test
    fun catalogSuppliersSharingWordsGetSeparateBills() {
        PartyMatch.useCatalog { if (it == PartyType.SUPPLIER) listOf(sajan, sajanIndia, "Sajan Shri Aparels Pvt Ltd") else emptyList() }
        val may = LocalDate.of(2026, 5, 4)
        val short = BillIdentity.Candidate("a", sajan, may, deleted = false)
        val india = BillIdentity.Candidate("b", "$sajanIndia\nSurat", may, deleted = false)
        assertEquals("b", BillIdentity.pick(listOf(short, india), "Sajan Shree Aparels India Pvt Ltd Surat", may)?.id)
        assertEquals("a", BillIdentity.pick(listOf(short, india), sajan, may)?.id)
        assertEquals(null, BillIdentity.pick(listOf(india), sajan, may))

        assertNotEquals(SyncIds.bill("123", sajan, may), SyncIds.bill("123", sajanIndia, may))
        assertEquals(SyncIds.bill("123", sajanIndia, may), SyncIds.bill("123", "Sajan Shree Aparels India, Surat", may))
        // Catalog parties with the same core name still get their own ids.
        assertNotEquals(SyncIds.bill("123", sajan, may), SyncIds.bill("123", "Sajan Shri Aparels Pvt Ltd", may))
    }
}
