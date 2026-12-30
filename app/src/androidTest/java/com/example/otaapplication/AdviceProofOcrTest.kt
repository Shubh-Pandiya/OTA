package com.example.otaapplication

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.otaapplication.data.AdviceProofParser
import com.example.otaapplication.data.ChequeDetails.Field
import com.example.otaapplication.data.PaymentMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class AdviceProofOcrTest {
    @Test fun readsSyntheticChequeWithOnDeviceOcr() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File.createTempFile("synthetic-cheque-", ".png", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(1200, 480, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.drawColor(Color.WHITE)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 48f }
                listOf("Bank: Fixture Bank", "Cheque No: 000123", "Date: 30/12/2026",
                    "Pay to Example Supplier", "Amount: INR 1200.50", "Drawer: Example Drawer").forEachIndexed { index, text ->
                    canvas.drawText(text, 45f, 65f + 70f * index, paint)
                }
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            val read = BillScanner.read(context, Uri.fromFile(file))
            assumeTrue("Requires the ML Kit Latin model on the test device", read != BillScanner.Outcome.ModelUnavailable)
            check(read is BillScanner.Outcome.Read) { "Could not read the generated cheque image" }
            val scan = requireNotNull(AdviceProofParser.read(read.rows))
            assertEquals(PaymentMode.CHEQUE, scan.mode)
            assertEquals("000123", scan.reference?.text)
            assertEquals("2026-12-30", scan.fields[Field.DATE]?.text)
            assertEquals("1200.50", scan.fields[Field.AMOUNT]?.text)
        } finally {
            file.delete()
        }
    }
}
