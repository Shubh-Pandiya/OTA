package com.example.otaapplication.data

import com.example.otaapplication.migration.MoveCrypto
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Order, bill and payment history carried from the laptop to a phone in a file, never through the
 * cloud: settled records leave the cloud, so a new, reset or long-offline phone gets them this way.
 * Rows are in the cloud's JSON shape (as a pull reads them) and the phone only adds what it lacks.
 * The file is encrypted with a one-time code shown on the laptop ([MoveCrypto]); no images or PDFs.
 */
object HistoryTransfer {
    private const val KIND = "ota-history"
    private const val VERSION = 1
    /** Parents first, so links and lines find their order, bill and advice. */
    val TABLES = listOf("orders", "bills", "order_bills", "payment_advices", "advice_lines")

    data class History(val testData: Boolean, val createdAt: Long, val tables: Map<String, List<JSONObject>>) {
        val count: Int get() = tables.values.sumOf { it.size }
    }

    fun newCode(): String = MoveCrypto.newCode()

    fun write(out: OutputStream, code: String, history: History) {
        val json = JSONObject().put("kind", KIND).put("v", VERSION).put("test", history.testData).put("created_at", history.createdAt)
            .put("tables", JSONObject().apply { TABLES.forEach { t -> put(t, JSONArray(history.tables[t].orEmpty())) } })
        GZIPOutputStream(MoveCrypto.encrypt(out, code)).bufferedWriter(Charsets.UTF_8).use { it.write(json.toString()) }
    }

    /** Throws [IOException] with a message for the user when the file or the code is wrong. */
    fun read(input: InputStream, code: String): History {
        if (MoveCrypto.normalize(code) == null) throw IOException("That is not a valid code: it has 20 letters and digits, as shown on the laptop.")
        val text = try {
            GZIPInputStream(MoveCrypto.decrypt(input, code)).bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (e: IOException) {
            throw IOException("This is not an OTA history file, or the code doesn't match it.", e)
        }
        val json = runCatching { JSONObject(text) }.getOrNull()
        if (json == null || json.optString("kind") != KIND) throw IOException("This is not an OTA history file.")
        if (json.optInt("v") > VERSION) throw IOException("This history file is from a newer laptop app. Update this phone first.")
        val tables = json.getJSONObject("tables")
        return History(
            json.optBoolean("test"), json.optLong("created_at"),
            TABLES.associateWith { t -> tables.optJSONArray(t)?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty() }
        )
    }
}
