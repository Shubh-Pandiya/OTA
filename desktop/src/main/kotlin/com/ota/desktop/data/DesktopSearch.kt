package com.ota.desktop.data

import com.example.otaapplication.OrderFormData
import com.example.otaapplication.data.GlobalSearchIndex
import com.example.otaapplication.data.LineAmounts
import com.example.otaapplication.data.SearchAdviceLine
import com.example.otaapplication.data.SearchParties
import com.example.otaapplication.data.SearchRecords
import com.example.otaapplication.data.SearchSql
import com.ota.desktop.db.Db
import com.ota.desktop.db.dbl
import com.ota.desktop.db.id
import com.ota.desktop.db.query
import com.ota.desktop.db.str

internal class DesktopSearch(private val db: Db) {
    fun load(expectedSchema: String): GlobalSearchIndex {
        val documents = db.read { c ->
            check(c.schema == expectedSchema) { "The active search dataset changed" }
            val sql = SearchSql({ "not $it.deleted" }, "balance")
            val orders = c.query("""select id, order_no, order_date, buyer, supplier, items, remarks, transport_to
                from orders where not deleted order by order_day desc nulls last, created_at desc, id""") { r ->
                SearchRecords.order(r.id(), r.str("order_no"), r.str("order_date"), r.str("buyer"), r.str("supplier"),
                    "", OrderFormData(date = r.str("order_date"), items = LocalSyncTable.readItems(r),
                        remarks = r.str("remarks"), transportTo = r.str("transport_to")))
            }
            val parties = c.query(sql.parties) { r ->
                r.id("bill_id") to SearchParties(r.str("buyer"), r.str("supplier"))
            }.groupBy({ it.first }, { it.second })
            val bills = c.query(sql.bills) { r ->
                val id = r.id()
                val buyer = r.str("buyer")
                val supplier = r.str("supplier")
                SearchRecords.bill(id, r.str("bill_no"), r.str("bill_date"), buyer, supplier,
                    r.str("lr_no"), r.str("transport"), r.str("local_remark"), LocalSyncTable.readItems(r),
                    r.dbl("amount"), r.dbl("cd_amount"), parties[id].orEmpty())
            }.associateBy { it.hit.id }
            val lines = c.query(sql.lines) { r ->
                r.id("advice_id") to SearchAdviceLine(r.id("bill_id"), LineAmounts(
                    paid = r.getDouble("paid"), cdAmount = r.dbl("cd_amount"), goodsReturn = r.dbl("goods_return"),
                    rateDiff = r.dbl("rate_diff"), claim = r.dbl("claim"), claimNote = r.str("claim_note"),
                    other = r.dbl("other"), otherNote = r.str("other_note")
                ))
            }.groupBy({ it.first }, { it.second })
            val advices = c.query(sql.advices) { r ->
                val id = r.id()
                SearchRecords.advice(id, r.str("advice_no"), r.str("pay_date"), r.str("buyer"), r.str("supplier"),
                    r.str("reference"), r.str("mode"), r.str("remarks"), r.dbl("balance"), lines[id].orEmpty(), bills)
            }
            orders + bills.values + advices
        }
        return GlobalSearchIndex(documents)
    }
}
