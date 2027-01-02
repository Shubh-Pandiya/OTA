package com.ota.desktop.data

import com.example.otaapplication.data.SyncIds
import com.ota.desktop.AppPaths
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Cheque / payment images attached to advices on this laptop, printed as extra pages of the advice
 * PDF. Like the phone's, they never sync: the files live under the app's data folder (real and test
 * data apart) and only their ids, in page order, are kept in payment_advices.images.
 */
object AdviceImages {
    /** Stored images are at most this many pixels on the long edge, like the phone's. */
    const val MAX_EDGE = 1600
    private const val QUALITY = 0.8f

    private val root: File get() = File(AppPaths.home, "advice-images/" + if (SyncIds.testMode) "test" else "real")

    fun dir(adviceId: String) = File(root, adviceId)
    fun file(adviceId: String, imageId: String) = File(dir(adviceId), "$imageId.jpg")

    /** Ids stored in payment_advices.images. */
    fun split(text: String?): List<String> = text?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    /** Bytes of the advice's images that are still on this laptop, in page order. */
    fun read(adviceId: String, ids: List<String>): List<ByteArray> = ids.mapNotNull { id -> file(adviceId, id).takeIf { it.isFile }?.readBytes() }

    /**
     * Copies a picked picture into the store as a JPEG no larger than [MAX_EDGE] (camera EXIF
     * rotation applied) and returns its new id. Fails for files that aren't readable images.
     */
    fun import(adviceId: String, source: File): String {
        val bytes = source.readBytes()
        val jpeg = normalize(bytes) ?: throw IllegalArgumentException("${source.name} is not a JPEG or PNG image")
        val id = UUID.randomUUID().toString()
        val target = file(adviceId, id)
        target.parentFile.mkdirs()
        target.writeBytes(jpeg)
        return id
    }

    /** Keeps only [keep] in the advice's folder; drops the folder when nothing is left. */
    fun retain(adviceId: String, keep: Collection<String>) {
        val dir = dir(adviceId)
        dir.listFiles()?.filter { it.nameWithoutExtension !in keep }?.forEach { it.delete() }
        if (dir.list()?.isEmpty() == true) dir.delete()
    }

    /** A folder for the images of an advice not saved yet; [adopt] moves them once it has an id. */
    fun newDraftKey() = "$DRAFT${UUID.randomUUID()}"

    /** Moves images picked for a new advice ([draftKey]) to the saved advice's folder. */
    fun adopt(draftKey: String, adviceId: String) {
        if (draftKey == adviceId) return
        val from = dir(draftKey)
        from.listFiles()?.forEach { f -> File(dir(adviceId).apply { mkdirs() }, f.name).let { f.renameTo(it) || run { f.copyTo(it, true); f.delete() } } }
        from.deleteRecursively()
    }

    /** Copies the advice's images into a new draft folder (for a copy of the advice); returns its key and the new ids. */
    fun copyToDraft(adviceId: String, ids: List<String>): Pair<String, List<String>> {
        val key = newDraftKey()
        val copied = ids.mapNotNull { id ->
            val from = file(adviceId, id).takeIf { it.isFile } ?: return@mapNotNull null
            UUID.randomUUID().toString().also { from.copyTo(file(key, it).apply { parentFile.mkdirs() }) }
        }
        return key to copied
    }

    /**
     * Removes the folders of advices no longer on this laptop (deleted here or elsewhere, or reset).
     * Folders of advices still being written are kept for a day.
     */
    fun prune(liveAdviceIds: Set<String>) {
        val dayAgo = System.currentTimeMillis() - 86_400_000L
        root.listFiles()?.filter { it.isDirectory && it.name !in liveAdviceIds && !(it.name.startsWith(DRAFT) && it.lastModified() > dayAgo) }
            ?.forEach { it.deleteRecursively() }
    }

    private const val DRAFT = "new-"

    internal fun normalize(bytes: ByteArray): ByteArray? {
        val decoded = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull() ?: return null
        val rotated = rotate(decoded, exifOrientation(bytes))
        val scale = minOf(1.0, MAX_EDGE.toDouble() / max(rotated.width, rotated.height))
        val w = maxOf(1, (rotated.width * scale).roundToInt())
        val h = maxOf(1, (rotated.height * scale).roundToInt())
        val rgb = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        rgb.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            color = java.awt.Color.WHITE; fillRect(0, 0, w, h)
            drawImage(rotated, 0, 0, w, h, null)
            dispose()
        }
        val out = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        try {
            ImageIO.createImageOutputStream(out).use { ios ->
                writer.output = ios
                val param = writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = QUALITY }
                writer.write(null, IIOImage(rgb, null, null), param)
            }
        } finally {
            writer.dispose()
        }
        // An already small JPEG the right way up is kept as it was.
        val original = bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()
        return if (original && scale == 1.0 && exifOrientation(bytes) == 1 && bytes.size <= out.size()) bytes else out.toByteArray()
    }

    private fun rotate(img: BufferedImage, orientation: Int): BufferedImage {
        val quarter = when (orientation) { 6 -> 1; 3 -> 2; 8 -> 3; else -> 0 }
        if (quarter == 0) return img
        val w = if (quarter % 2 == 1) img.height else img.width
        val h = if (quarter % 2 == 1) img.width else img.height
        val out = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.transform(AffineTransform().apply {
            when (quarter) {
                1 -> { translate(w.toDouble(), 0.0); rotate(Math.PI / 2) }
                2 -> { translate(w.toDouble(), h.toDouble()); rotate(Math.PI) }
                else -> { translate(0.0, h.toDouble()); rotate(-Math.PI / 2) }
            }
        })
        g.drawImage(img, 0, 0, null)
        g.dispose()
        return out
    }

    /** The EXIF orientation of a JPEG (1 = upright; also for anything unreadable). */
    internal fun exifOrientation(b: ByteArray): Int {
        fun u16(i: Int, le: Boolean) = if (le) (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) else ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
        fun u32(i: Int, le: Boolean) = if (le) u16(i, true) or (u16(i + 2, true) shl 16) else (u16(i, false) shl 16) or u16(i + 2, false)
        return runCatching {
            if (b.size < 4 || b[0] != 0xFF.toByte() || b[1] != 0xD8.toByte()) return 1
            var p = 2
            while (p + 4 < b.size && b[p] == 0xFF.toByte()) {
                val marker = b[p + 1].toInt() and 0xFF
                val len = u16(p + 2, false)
                if (marker == 0xE1 && String(b, p + 4, 4, Charsets.US_ASCII) == "Exif") {
                    val t = p + 10
                    val le = b[t] == 'I'.code.toByte()
                    val ifd = t + u32(t + 4, le)
                    val n = u16(ifd, le)
                    for (i in 0 until n) {
                        val e = ifd + 2 + i * 12
                        if (u16(e, le) == 0x0112) return u16(e + 8, le).takeIf { it in 1..8 } ?: 1
                    }
                    return 1
                }
                if (marker == 0xDA) break
                p += 2 + len
            }
            1
        }.getOrDefault(1)
    }
}
