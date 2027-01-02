package com.example.otaapplication

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.util.Log
import java.io.IOException
import kotlin.math.roundToInt

/** Parse a sender's PDF without access to OTA's files, database or network. */
class SharedPdfService : Service() {
    private val worker = HandlerThread("Read shared PDF")

    override fun onCreate() {
        super.onCreate()
        worker.start()
    }

    override fun onBind(intent: Intent) = Messenger(Handler(worker.looper) { message ->
        val reply = Message.obtain()
        val input = message.data.getParcelable(FILE, ParcelFileDescriptor::class.java)
        if (input != null) {
            try {
                input.use {
                    // PdfRenderer owns its descriptor. Keep the receiver's copy managed by use().
                    val rendererInput = it.dup()
                    val renderer = try {
                        PdfRenderer(rendererInput)
                    } catch (e: IOException) {
                        rendererInput.close()
                        throw e
                    } catch (e: RuntimeException) {
                        rendererInput.close()
                        throw e
                    }
                    renderer.use { pdf ->
                        if (pdf.pageCount > 0) pdf.openPage(0).use { page ->
                            reply.data = Bundle().apply {
                                if (message.what == IMAGE) putParcelable(BITMAP, render(page))
                                else putString(TEXT, text(page))
                            }
                        }
                    }
                }
            } catch (e: IOException) {
                Log.w(TAG, "Could not read shared PDF (${e.javaClass.simpleName})")
            } catch (e: RuntimeException) {
                Log.w(TAG, "Could not read shared PDF (${e.javaClass.simpleName})")
            }
        }
        try {
            message.replyTo.send(reply)
        } catch (_: RemoteException) {
            Log.w(TAG, "Shared PDF receiver disconnected")
        }
        true
    }).binder

    override fun onDestroy() {
        worker.quitSafely()
        super.onDestroy()
    }

    private fun text(page: PdfRenderer.Page) = buildString {
        for (block in page.textContents) {
            val remaining = 40_000 - length
            if (remaining <= 1) break
            append(block.text.take(remaining - 1)).append('\n')
        }
    }

    private fun render(page: PdfRenderer.Page): Bitmap {
        val scale = 2400f / maxOf(page.width, page.height)
        val bitmap = Bitmap.createBitmap(
            (page.width * scale).roundToInt().coerceAtLeast(1),
            (page.height * scale).roundToInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        return try {
            bitmap.eraseColor(Color.WHITE)
            page.render(bitmap, null, Matrix().apply { setScale(scale, scale) }, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bitmap.asShared()
        } finally {
            bitmap.recycle()
        }
    }

    companion object {
        internal const val FILE = "file"
        internal const val TEXT = "text"
        internal const val BITMAP = "bitmap"
        internal const val IMAGE = 1
        private const val TAG = "SharedPdf"
    }
}
