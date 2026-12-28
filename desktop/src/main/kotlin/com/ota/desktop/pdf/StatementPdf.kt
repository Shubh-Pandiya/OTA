package com.ota.desktop.pdf

import com.example.otaapplication.StatementLayout
import com.example.otaapplication.data.BuyerStatement
import com.ota.desktop.AppPaths
import com.ota.desktop.pdf.PdfKit.Companion.letterhead
import java.io.File

object StatementPdf {
    fun write(statement: BuyerStatement, file: File = File(AppPaths.documents, "Statements/${statement.fileName}")): File =
        PdfKit.create { pdf ->
            StatementLayout.draw(statement, object : StatementLayout.Page {
                override fun start() {
                    pdf.newPage()
                    pdf.letterhead("BUYER STATEMENT")
                }

                override fun finish() = Unit

                override fun box(left: Float, top: Float, right: Float, bottom: Float) =
                    pdf.strokeRect(left, top, right, bottom)

                override fun wrap(value: String, width: Float, size: Float): List<String> =
                    pdf.block(value, width, size).lines

                override fun text(value: String, x: Float, baseline: Float, size: Float, bold: Boolean, right: Boolean) =
                    pdf.text(value, x, baseline, size, bold, align = if (right) PdfKit.Align.RIGHT else PdfKit.Align.LEFT)
            })
            pdf.save(file)
            file
        }
}
