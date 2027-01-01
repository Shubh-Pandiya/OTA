package com.example.otaapplication

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.otaapplication.data.BillScanParser
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

@RunWith(AndroidJUnit4::class)
class BillScanImageTest {
    @Test fun readsRotatedBillWithBundledOcr() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("synthetic-bill-", ".jpg", context.cacheDir)
        try {
            val page = Bitmap.createBitmap(2100, 3600, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(page)
                canvas.drawColor(Color.WHITE)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 65f }
                listOf(
                    "TAX INVOICE",
                    "Fixture Weaves",
                    "Invoice No: FX-724",
                    "Invoice Date: 14/07/2026",
                    "Cotton Fabric     10 Mtr     100.00     1,000.00",
                    "IGST 5%     50.00",
                    "Grand Total     1,050.00"
                ).forEachIndexed { i, row -> canvas.drawText(row, 90f, 125f + 105f * i, paint) }
                val rotated = Bitmap.createBitmap(page, 0, 0, page.width, page.height, Matrix().apply { postRotate(90f) }, false)
                try {
                    file.outputStream().use { assertTrue(rotated.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
                } finally {
                    rotated.recycle()
                }
            } finally {
                page.recycle()
            }
            ExifInterface(file.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_270.toString())
                saveAttributes()
            }

            val read = BillScanner.read(context, Uri.fromFile(file))
            check(read is BillScanner.Outcome.Read) { "Could not read the synthetic rotated bill: $read" }
            val result = BillScanParser.parse(read.rows, LocalDate.of(2026, 8, 1))
            assertEquals("FX-724", result.billNo)
            assertEquals(LocalDate.of(2026, 7, 14), result.date)
            assertEquals("10", result.items.single().quantity)
            assertEquals(5.0, result.gstPercent)
            assertEquals(1050.0, result.amount)
        } finally {
            file.delete()
        }
    }
}
