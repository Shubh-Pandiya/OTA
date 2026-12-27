package com.example.otaapplication

import android.content.Context
import android.net.Uri
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Reads a bill photo on the phone with ML Kit (Google Play services' text model, downloaded once
 * by Play services; nothing is sent anywhere). The text comes back as printed rows, left to right,
 * for [com.example.otaapplication.data.BillScanParser].
 */
object BillScanner {
    sealed interface Outcome {
        data class Read(val rows: List<String>) : Outcome
        /** The text model is not on the phone yet (Play services is fetching it) or Play services is missing. */
        data object ModelUnavailable : Outcome
        data object Failed : Outcome
    }

    suspend fun read(context: Context, photo: Uri): Outcome {
        val image = runCatching { InputImage.fromFilePath(context, photo) }.getOrElse { return Outcome.Failed }
        val recognizer = runCatching { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
            .getOrElse { return Outcome.ModelUnavailable }
        return try {
            val text = suspendCancellableCoroutine { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { cont.resume(it) }
                    .addOnFailureListener { cont.resumeWithException(it) }
            }
            Outcome.Read(rows(text))
        } catch (e: MlKitException) {
            if (e.errorCode == MlKitException.UNAVAILABLE) Outcome.ModelUnavailable else Outcome.Failed
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Outcome.Failed
        } finally {
            recognizer.close()
        }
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
            Piece(line.text.trim(), box.left, box.exactCenterY(), box.height()).takeIf { it.text.isNotEmpty() }
        }
        return group(pieces.map { Triple(it.text, it.left, it.centreY to it.height) })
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
