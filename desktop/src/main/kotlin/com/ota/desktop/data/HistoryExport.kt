package com.ota.desktop.data

import com.example.otaapplication.data.HistoryTransfer
import com.ota.desktop.db.Db
import java.io.File

/**
 * "Send history to a phone": writes every order, bill, link, advice and line of the data set in use
 * to an encrypted file for a phone to import ([HistoryTransfer]). Nothing goes through the cloud.
 */
object HistoryExport {
    data class Result(val code: String, val rows: Int)

    fun write(db: Db, file: File, testData: Boolean, now: Long = System.currentTimeMillis()): Result {
        val tables = HistoryTransfer.TABLES.associateWith { name -> LocalSyncTable.of(name).historyRows(db) }
        val code = HistoryTransfer.newCode()
        val part = File(file.parentFile, "${file.name}.part")
        part.outputStream().use { HistoryTransfer.write(it, code, HistoryTransfer.History(testData, now, tables)) }
        if (file.exists()) file.delete()
        check(part.renameTo(file)) { "Could not save $file" }
        return Result(code, tables.values.sumOf { it.size })
    }
}
