package com.example.otaapplication

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

/**
 * Reads a bill photo with ML Kit's bundled Latin model, entirely on the phone.
 * The text comes back as printed rows, left to right,
 * for [com.example.otaapplication.data.BillScanParser].
 */
object BillScanner {
    sealed interface Outcome {
        data class Read(val rows: List<String>) : Outcome
        data object NoText : Outcome
        data object Failed : Outcome
    }

    suspend fun read(context: Context, photo: Uri): Outcome = withContext(Dispatchers.IO) {
        try {
            val source = if (photo.scheme == "file") ImageDecoder.createSource(File(requireNotNull(photo.path)))
                else ImageDecoder.createSource(context.contentResolver, photo)
            // ImageDecoder applies EXIF orientation, including mirrored photos.
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val (width, height) = info.size.let { it.width to it.height }
                val longest = maxOf(width, height)
                if (longest > 3200) {
                    val scale = 3200.0 / longest
                    decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1), (height * scale).roundToInt().coerceAtLeast(1))
                }
            }
            readBitmap(bitmap)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Don't log a URI, OCR output, or an exception message that can contain either.
            Log.e("BillScanner", "Photo recognition failed (${e.javaClass.simpleName})")
            Outcome.Failed
        }
    }

    internal suspend fun readBitmap(bitmap: Bitmap): Outcome {
        val text = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).use { recognizer ->
            suspendCancellableCoroutine { cont ->
                recognizer.process(InputImage.fromBitmap(bitmap, 0))
                    .addOnSuccessListener { cont.resume(it) }
                    .addOnFailureListener { cont.resumeWithException(it) }
                    .addOnCanceledListener { cont.resumeWithException(IllegalStateException("Text recognition was cancelled")) }
            }
        }
        val lines = rows(text)
        return if (lines.isEmpty()) Outcome.NoText else Outcome.Read(lines)
    }

    private class Piece(val text: String, val left: Int, val centreY: Float, val height: Int)

    /**
     * Rows of the page: ML Kit's lines grouped by height on the page (a bill's columns come back as
     * separate lines), each row's pieces left to right with two spaces between them, as the parser
     * expects between columns.
     */
    internal fun rows(text: Text): List<String> {
        val pieces = text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
            val box = line.boundingBox ?: return@mapNotNull null
            val words = line.elements.mapNotNull { word -> word.boundingBox?.let { Triple(word.text, it.left, it.right) } }
            val row = if (words.size == line.elements.size && words.isNotEmpty()) spaced(words, box.height()) else line.text
            Piece(row.trim(), box.left, box.exactCenterY(), box.height()).takeIf { it.text.isNotEmpty() }
        }
        return group(pieces.map { Triple(it.text, it.left, it.centreY to it.height) })
    }

    internal fun spaced(words: List<Triple<String, Int, Int>>, height: Int): String = buildString {
        var previousRight: Int? = null
        for ((word, left, right) in words.sortedBy { it.second }) {
            previousRight?.let { append(if (left - it > height * 0.65f) "  " else " ") }
            append(word)
            previousRight = right
        }
    }

    /** [pieces] as (text, left, (centre y, height)). */
    internal fun group(pieces: List<Triple<String, Int, Pair<Float, Int>>>): List<String> {
        if (pieces.isEmpty()) return emptyList()
        val heights = pieces.map { it.third.second }.sorted()
        val tolerance = heights[heights.size / 2] * 0.6f
        val rows = mutableListOf<MutableList<Triple<String, Int, Pair<Float, Int>>>>()
        for (piece in pieces.sortedBy { it.third.first }) {
            val row = rows.lastOrNull()
            val rowY = row?.let { r -> r.sumOf { it.third.first.toDouble() } / r.size }
            if (row != null && rowY != null && piece.third.first - rowY <= tolerance) row += piece else rows += mutableListOf(piece)
        }
        return rows.map { r -> r.sortedBy { it.second }.joinToString("  ") { it.first } }
    }
}
