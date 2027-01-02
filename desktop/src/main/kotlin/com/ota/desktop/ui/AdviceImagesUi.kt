package com.ota.desktop.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import com.ota.desktop.data.AdviceImages
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Cheque / payment images of an advice: thumbnails in page order, opened in the system viewer on
 * click. With [editable], images can be added from files (JPEG or PNG) and removed; [folderKey] is
 * where new ones are stored (the advice id, or a draft key for a new advice).
 */
@Composable
fun AdviceImagesStrip(folderKey: String, images: SnapshotStateList<String>, editable: Boolean) {
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    Column {
        if (images.isNotEmpty()) ChipRow(spacing = 8.dp) {
            images.toList().forEachIndexed { i, id ->
                val file = AdviceImages.file(folderKey, id)
                Box {
                    Thumbnail(file, "Image ${i + 1}")
                    if (editable) IconButton(onClick = { images.remove(id) }, modifier = Modifier.align(Alignment.TopEnd).size(28.dp)) {
                        Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f)) {
                            Icon(Icons.Default.Close, "Remove image ${i + 1}", Modifier.padding(2.dp).size(16.dp))
                        }
                    }
                }
            }
        }
        if (editable) {
            if (images.isNotEmpty()) Spacer(Modifier.height(8.dp))
            OutlinedButton(enabled = !adding, onClick = {
                val picked = chooseImageFiles("Add cheque / payment images")
                if (picked.isEmpty()) return@OutlinedButton
                adding = true
                scope.launch {
                    val failed = ArrayList<String>()
                    val added = withContext(Dispatchers.IO) {
                        picked.mapNotNull { f -> runCatching { AdviceImages.import(folderKey, f) }.onFailure { failed += f.name }.getOrNull() }
                    }
                    images.addAll(added)
                    adding = false
                    if (failed.isNotEmpty()) toast("Couldn't read ${failed.joinToString(", ")}: pick JPEG or PNG pictures.")
                }
            }) {
                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                Text(if (adding) "  Adding…" else "  Add images…")
            }
            Text(
                "Printed as extra pages of the advice PDF. Kept on this laptop only; never synced.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

@Composable
private fun Thumbnail(file: File, label: String) {
    var bitmap by remember(file) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(file) { bitmap = withContext(Dispatchers.IO) { thumbnail(file, 240) } }
    Surface(
        Modifier.size(96.dp).clickable { runCatching { java.awt.Desktop.getDesktop().open(file) } },
        RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant, border = BorderStroke(1.dp, Brand.Line)
    ) {
        bitmap?.let { Image(it, label, contentScale = ContentScale.Crop) }
            ?: Box(contentAlignment = Alignment.Center) { Text(if (file.isFile) "…" else "Missing", style = MaterialTheme.typography.labelSmall) }
    }
}

/** A small preview, so a strip of thumbnails never holds full-size photos in memory. */
private fun thumbnail(file: File, edge: Int): ImageBitmap? = runCatching {
    val img = ImageIO.read(file) ?: return null
    val k = minOf(1.0, edge.toDouble() / maxOf(img.width, img.height))
    val w = maxOf(1, (img.width * k).toInt()); val h = maxOf(1, (img.height * k).toInt())
    BufferedImage(w, h, BufferedImage.TYPE_INT_RGB).also { out ->
        out.createGraphics().apply {
            setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(img, 0, 0, w, h, null); dispose()
        }
    }.toComposeImageBitmap()
}.getOrNull()

/** Native "Open" dialog for one or more pictures; empty when cancelled. */
fun chooseImageFiles(title: String): List<File> {
    val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
    dialog.isMultipleMode = true
    dialog.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in setOf("jpg", "jpeg", "png") }
    dialog.isVisible = true
    return dialog.files?.toList().orEmpty()
}
