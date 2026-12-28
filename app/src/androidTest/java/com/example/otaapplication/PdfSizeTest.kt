package com.example.otaapplication

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.otaapplication.data.LocalOrders
import com.example.otaapplication.data.OrderHistoryStore
import com.example.otaapplication.data.OrderRepository
import com.example.otaapplication.data.OtaDatabase
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class PdfSizeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun orderTextUsesASubsetFontNotType3Outlines() {
        val db = OtaDatabase(context, name = null)
        val pdf = File(context.cacheDir, "size-order.pdf")
        OrderFiles(context, LocalOrders(OrderHistoryStore(File(context.cacheDir, "pdf-size")), OrderRepository(db))).writePdf(
            OrderFormData(date = "08-11-2026", offerNo = "26270001", buyer = "Shree Ganesh Garments\nIndore", supplier = "Raymond Ltd\nThane",
                items = listOf(OrderItem("1", "Cotton shirting", "250", "145", "M"), OrderItem("2", "Suiting", "10", "3200", "T")), remarks = "Packing in bales."),
            pdf
        )
        db.close()
        val text = String(pdf.readBytes(), Charsets.ISO_8859_1)
        assertTrue("/FontFile2" in text)
        assertFalse("Latin text written as Type 3 glyphs", "/Type3" in text)
        assertTrue("order PDF is ${pdf.length()} bytes", pdf.length() < 70_000)
    }

    private fun jpeg(w: Int, h: Int): ByteArray {
        val rnd = Random(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val px = IntArray(w * h) { Color.rgb(150 + rnd.nextInt(60), 120 + rnd.nextInt(60), 90 + rnd.nextInt(60)) }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 82, it); bmp.recycle() }.toByteArray()
    }

    @Test
    fun photosPrintAtAbout160Dpi() {
        // A landscape cheque fills the 515 pt page width: 1600 px is 224 dpi, so it is scaled down.
        val wide = jpeg(1600, 1200)
        val page = AdvicePdf.forPage(wide)
        val (w, h) = PdfAppend.jpegInfo(page)
        assertEquals(1144, w); assertEquals(858, h)
        assertTrue(page.size < wide.size)
        // A portrait receipt at 1200 px across the same width is already about 168 dpi: kept as is.
        val tall = jpeg(1200, 1600)
        assertArrayEquals(tall, AdvicePdf.forPage(tall))
    }
}
