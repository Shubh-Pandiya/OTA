package com.ota.desktop.data

import com.example.otaapplication.data.OpenRecords
import com.ota.desktop.db.Db
import com.ota.desktop.db.dbl
import com.ota.desktop.db.query

/**
 * The laptop's data set run through [OpenRecords] (what the cloud keeps however old it is). Used to
 * upload open items that earlier date-based purges removed and by the sync health check.
 */
object OpenItems {
    /** [OpenRecords.keep] over the laptop's data set in use (numbered rows only; unnumbered ones upload by themselves). */
    fun keep(db: Db): OpenRecords.Keep = db.read { c ->
        val orders = c.query("select id from orders where not deleted and order_no <> ''") { it.getString(1) }.toHashSet()
        val bills = c.query("select id, amount from bills where not deleted") { it.getString(1) to it.dbl("amount") }.toMap()
        val settled = c.query(
            "select l.bill_id, sum(l.paid + coalesce(l.cd_amount, 0) + coalesce(l.goods_return, 0) + coalesce(l.rate_diff, 0) + coalesce(l.claim, 0)) " +
                "from advice_lines l join payment_advices a on a.id = l.advice_id where not l.deleted and not a.deleted group by l.bill_id"
        ) { it.getString(1) to it.getDouble(2) }.toMap()
        val links = c.query("select id, order_id, bill_id from order_bills where not deleted") { OpenRecords.Link(it.getString(1), it.getString(2), it.getString(3)) }
        val advices = c.query("select id from payment_advices where not deleted and advice_no <> ''") { it.getString(1) }.toHashSet()
        val lines = c.query("select id, advice_id, bill_id from advice_lines where not deleted") { OpenRecords.Link(it.getString(1), it.getString(2), it.getString(3)) }
        OpenRecords.keep(orders, bills, settled, links, advices, lines)
    }
}
