package io.github.playertwo1.bookconverter.data

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.playertwo1.bookconverter.core.metadata.FieldProvenance
import io.github.playertwo1.bookconverter.core.metadata.MetadataField
import io.github.playertwo1.bookconverter.core.metadata.parseFieldProvenance
import io.github.playertwo1.bookconverter.core.metadata.parseMetadataSources
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.math.max

data class ProcessedCoverBytes(
    val bytes: ByteArray,
    val extension: String,
)

fun interface CoverImageProcessor {
    fun process(rawBytes: ByteArray, extension: String, maxPixels: Long, maxDimensionPx: Int): ProcessedCoverBytes?
}

object AndroidCoverImageProcessor : CoverImageProcessor {
    override fun process(
        rawBytes: ByteArray,
        extension: String,
        maxPixels: Long,
        maxDimensionPx: Int,
    ): ProcessedCoverBytes? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null
        if (width.toLong() * height.toLong() > maxPixels) return null

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(width, height, maxDimensionPx)
        }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: return null
        val scaled = try {
            scaleDownIfNeeded(decoded, maxDimensionPx)
        } finally {
            // Recycle intermediate bitmap only if scaleDownIfNeeded produced a new instance
        }
        if (scaled !== decoded) {
            decoded.recycle()
        }
        return try {
            val out = ByteArrayOutputStream()
            val (format, outExt) = if (extension.equals("png", ignoreCase = true) && scaled.hasAlpha()) {
                Bitmap.CompressFormat.PNG to "png"
            } else {
                Bitmap.CompressFormat.JPEG to "jpg"
            }
            val ok = scaled.compress(format, JPEG_QUALITY, out)
            if (!ok) null else ProcessedCoverBytes(bytes = out.toByteArray(), extension = outExt)
        } finally {
            scaled.recycle()
        }
    }

    internal fun calculateInSampleSize(width: Int, height: Int, maxDim: Int): Int {
        var inSampleSize = 1
        val longest = max(width, height)
        while ((longest / inSampleSize) > maxDim * 2) {
            inSampleSize *= 2
        }
        return inSampleSize
    }

    internal fun scaleDownIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = max(w, h)
        if (longest <= maxDim || w <= 0 || h <= 0) return bitmap
        val ratio = maxDim.toFloat() / longest.toFloat()
        val targetW = (w * ratio).toInt().coerceAtLeast(1)
        val targetH = (h * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    private const val JPEG_QUALITY = 88
}

object BookCoverManager {
    const val COVER_SOURCE_LOCAL = "LOCAL_EMBEDDED"
    const val COVER_SOURCE_OPEN_LIBRARY = "OPEN_LIBRARY"
    const val MAX_PIXEL_COUNT = 16_000_000L
    const val MAX_THUMBNAIL_PX = 512
    private const val MAX_DECODABLE_PIXELS = 100_000_000L
    const val SUMMARY_UNAVAILABLE_LABEL = "Resumo indisponível"
    private const val MAX_MEMORY_CACHE_BYTES = 32 * 1024 * 1024

    private val memoryCache: LruCache<String, ImageBitmap> by lazy {
        object : LruCache<String, ImageBitmap>(MAX_MEMORY_CACHE_BYTES) {
            override fun sizeOf(key: String, value: ImageBitmap): Int = value.asAndroidBitmap().allocationByteCount
        }
    }

    fun isLocalEmbeddedCover(book: Book): Boolean = book.coverSource == COVER_SOURCE_LOCAL && !book.coverPath.isNullOrBlank()

    suspend fun loadCoverBitmap(coverPath: String?): ImageBitmap? {
        val path = coverPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        memoryCache.get(path)?.let { return it }
        val decoded = withContext(Dispatchers.IO) {
            val file = File(path)
            if (!file.isFile) return@withContext null
            runCatching { decodeThumbnail(path)?.asImageBitmap() }.getOrNull()
        } ?: return null
        memoryCache.put(path, decoded)
        return decoded
    }

    /** Embedded covers are stored as they came in the book, often 1600x2560 or more. */
    internal fun decodeThumbnail(path: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0 || width.toLong() * height > MAX_DECODABLE_PIXELS) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = AndroidCoverImageProcessor.calculateInSampleSize(width, height, MAX_THUMBNAIL_PX)
        }
        val decoded = BitmapFactory.decodeFile(path, options) ?: return null
        val scaled = AndroidCoverImageProcessor.scaleDownIfNeeded(decoded, MAX_THUMBNAIL_PX)
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    fun invalidateCache(coverPath: String?) {
        val path = coverPath?.trim()?.takeIf { it.isNotEmpty() } ?: return
        runCatching { memoryCache.remove(path) }
    }

    fun saveRemoteCover(
        rawBytes: ByteArray,
        extension: String,
        bookSha256: String,
        coversDir: File,
        oldCoverPath: String? = null,
        oldCoverSource: String? = null,
        processor: CoverImageProcessor = AndroidCoverImageProcessor,
    ): String? {
        if (oldCoverSource == COVER_SOURCE_LOCAL && !oldCoverPath.isNullOrBlank() && File(oldCoverPath).isFile) {
            return oldCoverPath
        }
        val processed = processor.process(rawBytes, extension, MAX_PIXEL_COUNT, MAX_THUMBNAIL_PX) ?: return null
        if (!coversDir.exists() && !coversDir.mkdirs()) return null

        val cleanSha = bookSha256.filter { it.isLetterOrDigit() }.ifEmpty { "book" }
        val ext = processed.extension.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }.ifEmpty { "jpg" }
        val target = File(coversDir, "${cleanSha}_remote_${System.nanoTime()}.$ext")
        val tmp = File.createTempFile("cover-", ".tmp", coversDir)
        return try {
            tmp.writeBytes(processed.bytes)
            moveAtomic(tmp, target)
            if (oldCoverPath != null && oldCoverSource != COVER_SOURCE_LOCAL && oldCoverPath != target.absolutePath) {
                deleteStrictlyInsideDir(oldCoverPath, coversDir)
                invalidateCache(oldCoverPath)
            }
            target.absolutePath
        } catch (_: Exception) {
            tmp.delete()
            null
        }
    }

    fun invalidateRemoteCover(coverPath: String?, coverSource: String?, coversDir: File): Boolean {
        if (coverPath.isNullOrBlank() || coverSource == COVER_SOURCE_LOCAL) return false
        invalidateCache(coverPath)
        return deleteStrictlyInsideDir(coverPath, coversDir)
    }

    fun pruneOrphanCovers(coversDir: File, activeCoverPaths: Set<String>, modifiedBefore: Long = Long.MAX_VALUE): Int {
        if (!coversDir.isDirectory) return 0
        val canonicalRoot = resolveRealPath(coversDir) ?: return 0
        val activeCanonical = activeCoverPaths
            .mapNotNull { raw -> raw.trim().takeIf { it.isNotEmpty() }?.let { resolveRealPath(File(it)) } }
            .toSet()

        val children = coversDir.listFiles() ?: return 0
        var removed = 0
        for (child in children) {
            if (child.lastModified() < modifiedBefore && isSafeOrphanFile(child, canonicalRoot, activeCanonical) && child.delete()) {
                invalidateCache(child.absolutePath)
                removed++
            }
        }
        return removed
    }

    private fun isSafeOrphanFile(child: File, canonicalRoot: Path, activeCanonical: Set<Path>): Boolean {
        val childPath = child.toPath()
        if (Files.isSymbolicLink(childPath)) {
            val resolved = runCatching { childPath.toRealPath() }.getOrNull()
            if (resolved == null || !resolved.startsWith(canonicalRoot) || resolved == canonicalRoot) {
                return false
            }
        }
        if (!child.isFile) return false
        val realChild = resolveRealPath(child) ?: return false
        return realChild.startsWith(canonicalRoot) && realChild != canonicalRoot && realChild !in activeCanonical
    }

    fun resolveSummaryText(book: Book): String = book.summary?.trim()?.takeIf { it.isNotEmpty() } ?: SUMMARY_UNAVAILABLE_LABEL

    fun resolveSummarySourceLabel(book: Book): String? {
        if (book.summary.isNullOrBlank()) return null
        return resolveFieldSourceLabel(book, MetadataField.SUMMARY) ?: "Arquivo local"
    }

    fun resolveCoverSourceLabel(book: Book): String? = when (book.coverSource) {
        COVER_SOURCE_LOCAL -> "Arquivo local"
        COVER_SOURCE_OPEN_LIBRARY -> "Open Library"
        else -> null
    }

    fun resolveFieldSourceLabel(book: Book, field: MetadataField): String? {
        val provenance = parseFieldProvenance(book.fieldSourcesJson)[field]
        if (provenance != null) {
            return when (provenance.provenance) {
                FieldProvenance.MANUAL_PROTECTED -> "Editado manualmente"
                FieldProvenance.LOCAL_RELIABLE -> "Arquivo local"
                FieldProvenance.EXTERNAL_CONFIRMED -> provenance.source?.displayName
                FieldProvenance.PROVISIONAL -> null
            }
        }
        return parseMetadataSources(book.metadataSourcesJson)[field]?.displayName
    }

    fun resolveMetadataSourceLabels(book: Book): List<String> {
        val labels = linkedSetOf<String>()
        if (book.coverSource == COVER_SOURCE_LOCAL || !book.titleIsProvisional) {
            labels += "Arquivo local"
        }
        val provenance = parseFieldProvenance(book.fieldSourcesJson)
        provenance.values.forEach { entry ->
            when (entry.provenance) {
                FieldProvenance.MANUAL_PROTECTED -> labels += "Editado manualmente"
                FieldProvenance.LOCAL_RELIABLE -> labels += "Arquivo local"
                FieldProvenance.EXTERNAL_CONFIRMED -> entry.source?.displayName?.let { labels += it }
                FieldProvenance.PROVISIONAL -> Unit
            }
        }
        parseMetadataSources(book.metadataSourcesJson).values.forEach { source ->
            labels += source.displayName
        }
        resolveCoverSourceLabel(book)?.let { labels += it }
        return labels.toList()
    }

    private fun moveAtomic(tmp: File, target: File) {
        try {
            Files.move(
                tmp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: Exception) {
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun deleteStrictlyInsideDir(filePath: String, rootDir: File): Boolean {
        val canonicalRoot = resolveRealPath(rootDir) ?: return false
        val target = File(filePath)
        val rawPath = target.toPath()
        val realTarget = when {
            Files.isSymbolicLink(rawPath) -> runCatching { rawPath.toRealPath() }.getOrNull()
            Files.exists(rawPath, LinkOption.NOFOLLOW_LINKS) -> runCatching { rawPath.toRealPath() }.getOrNull()
            else -> target.canonicalFile.toPath()
        } ?: return false
        val isInside = realTarget.startsWith(canonicalRoot) && realTarget != canonicalRoot
        return isInside && (!target.exists() || target.delete())
    }

    private fun resolveRealPath(file: File): Path? = runCatching {
        val p = file.canonicalFile.toPath()
        if (Files.exists(p)) p.toRealPath() else p
    }.getOrNull()
}
