package com.example.otaapplication

import android.content.Context
import android.graphics.Typeface

/**
 * Static Roboto for PDF text (the same files the desktop PDFs use). The system Roboto is a variable
 * font, which PdfDocument can only write as Type 3 glyph outlines (about 55 KB per file); a static
 * TrueType font is embedded as a small subset instead. Characters Roboto lacks fall back to the
 * system fonts as before.
 */
object PdfFonts {
    @Volatile private var regular: Typeface? = null
    @Volatile private var bold: Typeface? = null

    fun regular(context: Context): Typeface =
        regular ?: load(context, "fonts/Roboto-Regular.ttf", Typeface.DEFAULT).also { regular = it }

    fun bold(context: Context): Typeface =
        bold ?: load(context, "fonts/Roboto-Bold.ttf", Typeface.DEFAULT_BOLD).also { bold = it }

    private fun load(context: Context, asset: String, fallback: Typeface): Typeface =
        runCatching { Typeface.createFromAsset(context.assets, asset) }.getOrElse {
            android.util.Log.w("PdfFonts", "Using the system font for PDFs", it)
            fallback
        }
}
