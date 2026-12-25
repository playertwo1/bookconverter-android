package io.github.playertwo1.bookconverter.core.epub

import java.util.Locale

internal object EpubZipCompressionPolicy {
    private val PRECOMPRESSED_EXTENSIONS = setOf(
        "jpg",
        "jpeg",
        "png",
        "gif",
        "webp",
        "avif",
        "woff",
        "woff2",
        "mp3",
        "m4a",
        "aac",
        "ogg",
        "opus",
        "mp4",
        "webm",
        "flac",
    )

    fun shouldStoreUncompressed(path: String): Boolean {
        val fileName = path.substringAfterLast('/').substringAfterLast('\\')
        val dotIndex = fileName.lastIndexOf('.')
        if (dotIndex <= 0 || dotIndex == fileName.lastIndex) return false
        val extension = fileName.substring(dotIndex + 1).lowercase(Locale.ROOT)
        return extension in PRECOMPRESSED_EXTENSIONS
    }
}
