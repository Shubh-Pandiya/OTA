package com.example.otaapplication.data

import android.database.Cursor
import com.example.otaapplication.data.BillSql.doubleOrNull
import com.example.otaapplication.data.BillSql.stringOrNull
import net.zetetic.database.sqlcipher.SQLiteDatabase

internal class PhoneSearch(private val helper: OtaDatabase, private val orders: LocalOrders) {
    fun load(): GlobalSearchIndex {
        val db = helper.readableDatabase
        val sql = SearchSql({ "$it.is_deleted = 0" }, "balance_amount")
        val orderRows = db.rows("""select id, uuid, offer_no, order_date, buyer, supplier, particulars
            from orders where is_deleted = 0 order by day_key desc, seq desc""") { c ->
            List(7) { c.stringOrNull(it).orEmpty() }
        }
        val orderData = orders.contentOf(orderRows.map { it[1] }.filter(String::isNotBlank))
        val docs = orderRows.map { row ->
            SearchRecords.order(row[0], row[2], row[3], row[4], row[5], row[6], orderData[row[1]])
        }
        val parties = db.rows(sql.parties) { c ->
            c.getString(0) to SearchParties(c.getString(1), c.getString(2))
        }.groupBy({ it.first }, { it.second })
        val bills = db.rows(sql.bills) { c ->
            val id = c.getString(0)
            val buyer = c.getString(3)
            val supplier = c.getString(4)
            SearchRecords.bill(id, c.getString(1), c.stringOrNull(2).orEmpty(), buyer, supplier,
                c.getString(5), c.getString(6), c.stringOrNull(7).orEmpty(), BillSql.itemsFromText(c.stringOrNull(8)),
                c.doubleOrNull(9), c.doubleOrNull(10), parties[id].orEmpty())
        }.associateBy { it.hit.id }
        val lines = db.rows(sql.lines) { c ->
            c.getString(0) to SearchAdviceLine(c.getString(1), LineAmounts(
                paid = c.getDouble(2), cdAmount = c.doubleOrNull(3), goodsReturn = c.doubleOrNull(4),
                rateDiff = c.doubleOrNull(5), claim = c.doubleOrNull(6), claimNote = c.getString(7),
                other = c.doubleOrNull(8), otherNote = c.getString(9)
            ))
        }.groupBy({ it.first }, { it.second })
        val advices = db.rows(sql.advices) { c ->
            val id = c.getString(0)
            SearchRecords.advice(id, c.getString(1), c.stringOrNull(2).orEmpty(), c.getString(3), c.getString(4),
                c.getString(5), c.getString(6), c.getString(7), c.doubleOrNull(8), lines[id].orEmpty(), bills)
        }
        return GlobalSearchIndex(docs + bills.values + advices)
    }

    private fun <T> SQLiteDatabase.rows(sql: String, map: (Cursor) -> T): List<T> =
        rawQuery(sql, null).use { c -> buildList { while (c.moveToNext()) add(map(c)) } }
}
