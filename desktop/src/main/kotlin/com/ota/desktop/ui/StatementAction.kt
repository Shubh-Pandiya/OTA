package com.ota.desktop.ui

import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.example.otaapplication.data.BuyerStatement
import com.example.otaapplication.data.PartyBook
import com.ota.desktop.data.PaymentStore
import com.ota.desktop.pdf.StatementPdf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.sql.SQLException
import java.time.LocalDate

@Composable
internal fun StatementAction(book: PartyBook.Book, supplier: String?, payments: PaymentStore) {
    val scope = rememberCoroutineScope()
    val toast = LocalToast.current
    var exporting by remember(book.name) { mutableStateOf(false) }
    OutlinedButton(enabled = !exporting, onClick = {
        exporting = true
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val statement = BuyerStatement.from(book, supplier, LocalDate.now()) { id ->
                        payments.advicesForBill(id).sumOf { it.amounts.paid }
                    }
                    StatementPdf.write(statement)
                }
                toast("Saved ${file.name}")
                openFile(file)
            } catch (e: IOException) {
                toast("Statement PDF failed: ${e.message}")
            } catch (e: SQLException) {
                toast("Statement PDF failed: ${e.message}")
            } finally {
                exporting = false
            }
        }
    }) { Text("Statement") }
}
