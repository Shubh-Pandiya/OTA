package com.example.otaapplication

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.example.otaapplication.data.BillScanParser
import com.example.otaapplication.data.OrderQuery
import com.example.otaapplication.data.OrderSummary
import com.example.otaapplication.data.PartyType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext

internal class SharedDocument(val uri: Uri, val type: String, var owner: String?) {
    val pdf get() = type == "application/pdf"

    companion object {
        fun from(intent: Intent, owner: String?): SharedDocument? {
            if (intent.action != Intent.ACTION_SEND) return null
            val type = intent.type?.lowercase() ?: return null
            if (type != "application/pdf" && !type.startsWith("image/")) return null
            val uri = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                ?: intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri
            return uri?.takeIf { it.scheme == "content" }?.let { SharedDocument(it, type, owner) }
        }
    }
}

internal sealed interface SharedDocumentResult {
    data class Orders(val choices: List<OrderSummary>) : SharedDocumentResult
    data class Payments(val choices: List<Choice>, val openDirectly: Boolean, val scan: BillScan? = null) : SharedDocumentResult
    data class Unavailable(val message: String) : SharedDocumentResult

    data class Choice(val label: String, val detail: String, val page: PaymentPage)
}

internal suspend fun lookupSharedDocument(
    context: Context,
    share: SharedDocument,
    deps: PaymentDeps,
    test: Boolean
): SharedDocumentResult = withContext(Dispatchers.IO) {
    try {
        val name = if (share.pdf) context.contentResolver.query(
            share.uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
        )?.use { if (it.moveToFirst() && it.columnCount > 0) it.getString(0) else null } else null
        if (share.pdf) {
            withLocalPdf(context, share.uri) { file ->
                val text = requestPdf(context, file, 0).getString(SharedPdfService.TEXT)
                    ?: throw IOException("Could not read this PDF.")
                val rows = text.lines()
                val printed = SharedDocumentMatch.references(null, rows)
                if (printed.isNotEmpty()) return@withLocalPdf lookupReferences(printed, deps, test)
                val scan = BillScans.interpret(context, rows, deps.catalog)
                // Prefer a printed invoice number to a coincidentally matching saved PDF name.
                if (scan.result.billNo != null) return@withLocalPdf lookupBill(scan, deps)
                val named = SharedDocumentMatch.references(name, emptyList())
                if (named.isNotEmpty()) return@withLocalPdf lookupReferences(named, deps, test)
                val bitmap = requestPdf(context, file, SharedPdfService.IMAGE)
                    .getParcelable(SharedPdfService.BITMAP, Bitmap::class.java)
                val recognized = bitmap?.let { BillScanner.readBitmap(it) } as? BillScanner.Outcome.Read
                val ocrReferences = SharedDocumentMatch.references(null, recognized?.rows.orEmpty())
                if (ocrReferences.isNotEmpty()) return@withLocalPdf lookupReferences(ocrReferences, deps, test)
                val read = recognized?.let { BillScans.interpret(context, it.rows, deps.catalog) }
                if (read != null && !read.result.isEmpty) lookupBill(read, deps)
                else lookupBill(scan, deps)
            }
        } else {
            when (val read = BillScanner.read(context, share.uri)) {
                is BillScanner.Outcome.Read -> lookupBill(BillScans.interpret(context, read.rows, deps.catalog), deps)
                BillScanner.Outcome.NoText -> SharedDocumentResult.Unavailable("No bill text was found in this image.")
                BillScanner.Outcome.Failed -> SharedDocumentResult.Unavailable("OTA couldn't read this image.")
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("SharedDocument", "Could not open shared file (${e.javaClass.simpleName})")
        SharedDocumentResult.Unavailable("OTA couldn't read this file. Share an unlocked PDF or a clear bill image.")
    }
}

private fun lookupReferences(
    references: List<SharedDocumentMatch.Reference>,
    deps: PaymentDeps,
    test: Boolean
): SharedDocumentResult {
    val reference = references.singleOrNull()
        ?: return SharedDocumentResult.Unavailable("This PDF identifies more than one OTA record.")
    if (!reference.belongsTo(test)) return SharedDocumentResult.Unavailable("This PDF is from a different OTA data set.")
    return when (reference.kind) {
        SharedDocumentMatch.Kind.ORDER -> deps.orders.search(OrderQuery(text = reference.number))
            .filter { it.offerNo == reference.number }
            .takeIf { it.isNotEmpty() }?.let(SharedDocumentResult::Orders)
        SharedDocumentMatch.Kind.ADVICE -> deps.payments.search(reference.number)
            .filter { it.adviceNo == reference.number }
            .map {
                SharedDocumentResult.Choice(AdviceNumber.display(it.adviceNo), "${it.supplier} · ${it.payDate ?: ""}", PaymentPage.AdviceView(it.id))
            }
            .takeIf { it.isNotEmpty() }?.let { SharedDocumentResult.Payments(it, it.size == 1) }
    } ?: SharedDocumentResult.Unavailable("That record isn't saved on this phone.")
}

private fun lookupBill(scan: BillScan, deps: PaymentDeps): SharedDocumentResult {
    if (scan.result.isEmpty) return SharedDocumentResult.Unavailable("No order, payment advice or bill details were found.")
    val number = scan.result.billNo.orEmpty()
    val saved = if (number.isBlank()) emptyList() else deps.payments.billsWithNumber(number).map {
        SharedDocumentMatch.Bill(it.bill.id, it.bill.billNo, it.supplier, it.bill.billDate)
    }
    val suppliers = scan.supplierName?.let(::setOf)
        ?: BillScanParser.supplierCandidates(scan.rows, deps.catalog?.list(PartyType.SUPPLIER).orEmpty().map { it.name })
        .ifEmpty { BillScanParser.supplierCandidates(scan.rows, saved.map { it.supplier }.distinct()) }
    val unsure = scan.result.unsure
    val match = SharedDocumentMatch.bills(
        number, suppliers, scan.result.date?.takeUnless { BillScanParser.Field.DATE in unsure },
        !scan.supplierFromLearning && BillScanParser.Field.BILL_NO !in unsure, saved
    )
    return SharedDocumentResult.Payments(match.choices.map {
        val detail = listOfNotNull(it.supplier.takeIf(String::isNotBlank), it.date?.toString()).joinToString(" · ")
        SharedDocumentResult.Choice("Bill ${it.number}", detail, PaymentPage.BillView(it.id))
    }, match.openDirectly, scan)
}

private suspend fun <T> withLocalPdf(context: Context, uri: Uri, read: suspend (ParcelFileDescriptor) -> T): T {
    val file = File.createTempFile("incoming-", ".pdf", context.cacheDir)
    try {
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pdf ->
            file.outputStream().use { output ->
                // The renderer needs a seekable descriptor, but the file itself needn't remain named.
                if (!file.delete()) throw IOException("Could not unlink temporary PDF")
                val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Missing shared file")
                input.use { source ->
                    val buffer = ByteArray(32 * 1024)
                    var size = 0
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        size += count
                        if (size > 32 * 1024 * 1024) throw IOException("Shared file exceeds size limit")
                        output.write(buffer, 0, count)
                    }
                }
            }
            return read(pdf)
        }
    } finally {
        if (file.exists() && !file.delete()) Log.w("SharedDocument", "Could not remove temporary shared PDF")
    }
}

private suspend fun requestPdf(context: Context, pdf: ParcelFileDescriptor, request: Int): Bundle {
    Os.lseek(pdf.fileDescriptor, 0, OsConstants.SEEK_SET)
    val reply = CompletableDeferred<Bundle>()
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            try {
                val message = Message.obtain(null, request).apply {
                    data.putParcelable(SharedPdfService.FILE, pdf)
                    replyTo = Messenger(Handler(Looper.getMainLooper()) { incoming ->
                        reply.complete(incoming.data)
                        true
                    })
                }
                Messenger(service).send(message)
            } catch (e: RemoteException) {
                reply.completeExceptionally(e)
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            reply.completeExceptionally(IOException("Shared PDF reader disconnected"))
        }

        override fun onBindingDied(name: ComponentName) = onServiceDisconnected(name)
        override fun onNullBinding(name: ComponentName) = onServiceDisconnected(name)
    }
    val bound = context.bindService(Intent(context, SharedPdfService::class.java), connection, Context.BIND_AUTO_CREATE)
    try {
        if (!bound) throw IOException("Shared PDF reader is unavailable")
        return withTimeoutOrNull(15_000) { reply.await() } ?: throw IOException("Shared PDF reader timed out")
    } finally {
        if (bound) context.unbindService(connection)
    }
}
