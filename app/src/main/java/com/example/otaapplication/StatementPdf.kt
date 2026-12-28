package com.example.otaapplication

import android.content.Context
import android.database.sqlite.SQLiteException
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import android.widget.Toast
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.example.otaapplication.data.BuyerStatement
import com.example.otaapplication.data.PartyBook
import com.example.otaapplication.data.PaymentRepository
import com.example.otaapplication.data.SyncIds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.LocalDate

internal object StatementPdf {
    fun write(context: Context, statement: BuyerStatement): File {
        val base = File(context.cacheDir, if (SyncIds.testMode) "shared/test" else "shared/statements").apply { mkdirs() }
        val folder = Files.createTempDirectory(base.toPath(), "statement-").toFile()
        val file = File(folder, statement.fileName)
        val document = PdfDocument()
        try {
            val regular = PdfFonts.regular(context)
            val boldFace = PdfFonts.bold(context)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val stroke = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 0.75f }
            val wrapping = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = regular }
            var active: PdfDocument.Page? = null
            var pageNumber = 0
            try {
                StatementLayout.draw(statement, object : StatementLayout.Page {
                    override fun start() {
                        val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, ++pageNumber).create())
                        active = page
                        PdfMarks.drawLetterhead(context, page.canvas, "BUYER STATEMENT", regular, boldFace)
                    }

                    override fun finish() {
                        document.finishPage(requireNotNull(active))
                        active = null
                    }

                    override fun box(left: Float, top: Float, right: Float, bottom: Float) {
                        requireNotNull(active).canvas.drawRect(left, top, right, bottom, stroke)
                    }

                    override fun wrap(value: String, width: Float, size: Float): List<String> {
                        wrapping.textSize = size
                        val layout = StaticLayout.Builder.obtain(value, 0, value.length, wrapping, width.toInt()).build()
                        return List(layout.lineCount) { value.substring(layout.getLineStart(it), layout.getLineEnd(it)).trimEnd() }
                    }

                    override fun text(value: String, x: Float, baseline: Float, size: Float, bold: Boolean, right: Boolean) {
                        paint.typeface = if (bold) boldFace else regular
                        paint.textSize = size
                        paint.textAlign = if (right) Paint.Align.RIGHT else Paint.Align.LEFT
                        requireNotNull(active).canvas.drawText(value, x, baseline, paint)
                    }
                }, phoneRecords = true)
            } finally {
                active?.let(document::finishPage)
            }
            file.outputStream().use(document::writeTo)
        } finally {
            document.close()
        }
        return file
    }
}

@Composable
internal fun StatementAction(book: PartyBook.Book, supplier: String?, payments: PaymentRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exporting by remember(book.name) { mutableStateOf(false) }
    fun reportFailure(e: Exception) {
        Log.e("StatementPdf", "Could not create statement PDF", e)
        Toast.makeText(context, "Could not create statement PDF", Toast.LENGTH_SHORT).show()
    }
    TextButton(enabled = !exporting, onClick = {
        exporting = true
        scope.launch {
            try {
                val file = withContext(Dispatchers.IO) {
                    val statement = BuyerStatement.from(book, supplier, LocalDate.now()) { id ->
                        payments.advicesForBill(id).sumOf { it.amounts.paid }
                    }
                    StatementPdf.write(context, statement)
                }
                PdfShare.share(context, file, "Statement for ${book.name}", "Share buyer statement")
            } catch (e: IOException) {
                reportFailure(e)
            } catch (e: SQLiteException) {
                reportFailure(e)
            } finally {
                exporting = false
            }
        }
    }) { Text("Statement") }
}
