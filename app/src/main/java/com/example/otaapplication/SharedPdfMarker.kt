package com.example.otaapplication

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

internal object SharedPdfMarker {
    fun draw(canvas: Canvas, font: Typeface, kind: SharedDocumentMatch.Kind, number: String) {
        val marker = SharedDocumentMatch.marker(kind, number) ?: return
        // Keep this in the white page margin and reuse an embedded font.
        canvas.drawText(marker, 8f, 15f, Paint().apply {
            color = Color.WHITE
            typeface = font
            textSize = 6f
        })
    }
}
