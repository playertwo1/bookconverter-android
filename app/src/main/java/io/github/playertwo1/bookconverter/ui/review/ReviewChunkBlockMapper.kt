package io.github.playertwo1.bookconverter.ui.review

import io.github.playertwo1.bookconverter.core.epub.EpubExporter
import io.github.playertwo1.bookconverter.data.ChunkStatus
import io.github.playertwo1.bookconverter.data.TranslationChunk

internal data class ReviewBlocksSnapshot(
    val blocks: List<ReviewBlockItem>,
    val totalBlocksCount: Int,
    val translatedBlocksCount: Int,
)

internal class ReviewChunkBlockMapper(
    private val decodeBlocks: (text: String?, blockCount: Int) -> List<String>? = EpubExporter::decodeChunkBlocks,
) {
    private data class SourceCacheKey(
        val sourceText: String,
        val blockCount: Int,
    )

    private data class TranslatedCacheKey(
        val translatedText: String?,
        val blockCount: Int,
    )

    private data class SliceCacheKey(
        val chunkIndex: Int,
        val spineIndex: Int,
        val status: String,
        val errorMessage: String?,
        val blockCount: Int,
        val sourceText: String,
        val translatedText: String?,
        val startGlobalIndex: Int,
    )

    private class CachedChunkEntry(
        val sourceKey: SourceCacheKey,
        val sourceBlocks: List<String>?,
        val translatedKey: TranslatedCacheKey,
        val translatedBlocks: List<String>?,
        val sliceKey: SliceCacheKey,
        val items: List<ReviewBlockItem>,
        val translatedCount: Int,
    )

    private var cache: Map<Long, CachedChunkEntry> = emptyMap()

    fun map(
        chunks: List<TranslationChunk>,
        checkActive: () -> Unit = {},
    ): ReviewBlocksSnapshot {
        if (chunks.isEmpty()) {
            cache = emptyMap()
            return ReviewBlocksSnapshot(
                blocks = emptyList(),
                totalBlocksCount = 0,
                translatedBlocksCount = 0,
            )
        }

        val estimatedCapacity = chunks.sumOf { maxOf(1, it.blockCount) }
        val blockItems = ArrayList<ReviewBlockItem>(estimatedCapacity)
        val nextCache = HashMap<Long, CachedChunkEntry>(chunks.size)
        var globalIdx = 1
        var translatedCount = 0

        for (chunk in chunks) {
            checkActive()

            val startGlobalIndex = globalIdx
            val sliceKey = SliceCacheKey(
                chunkIndex = chunk.chunkIndex,
                spineIndex = chunk.spineIndex,
                status = chunk.status,
                errorMessage = chunk.errorMessage,
                blockCount = chunk.blockCount,
                sourceText = chunk.sourceText,
                translatedText = chunk.translatedText,
                startGlobalIndex = startGlobalIndex,
            )

            val previous = cache[chunk.id]
            val entry = if (previous != null && previous.sliceKey == sliceKey) {
                previous
            } else {
                val sourceKey = SourceCacheKey(chunk.sourceText, chunk.blockCount)
                val sourceBlocks = if (previous != null && previous.sourceKey == sourceKey) {
                    previous.sourceBlocks
                } else {
                    decodeBlocks(chunk.sourceText, chunk.blockCount)
                }

                val translatedKey = TranslatedCacheKey(chunk.translatedText, chunk.blockCount)
                val translatedBlocks = if (previous != null && previous.translatedKey == translatedKey) {
                    previous.translatedBlocks
                } else {
                    decodeBlocks(chunk.translatedText, chunk.blockCount)
                }

                val count = maxOf(1, chunk.blockCount)
                val items = ArrayList<ReviewBlockItem>(count)
                var chunkTranslatedCount = 0

                for (blockIndex in 0 until count) {
                    val original = sourceBlocks?.getOrNull(blockIndex) ?: chunk.sourceText
                    val translated = translatedBlocks?.getOrNull(blockIndex)
                    val isBlockTranslated = !translated.isNullOrBlank()
                    if (isBlockTranslated) {
                        chunkTranslatedCount++
                    }

                    val blockStatus = if (isBlockTranslated) {
                        ChunkStatus.COMPLETED
                    } else {
                        chunk.status
                    }

                    items.add(
                        ReviewBlockItem(
                            chunkId = chunk.id,
                            chunkIndex = chunk.chunkIndex,
                            spineIndex = chunk.spineIndex,
                            blockInChunkIndex = blockIndex,
                            globalIndex = startGlobalIndex + blockIndex,
                            originalText = original,
                            translatedText = translated,
                            status = blockStatus,
                            errorMessage = if (isBlockTranslated) null else chunk.errorMessage,
                        ),
                    )
                }

                CachedChunkEntry(
                    sourceKey = sourceKey,
                    sourceBlocks = sourceBlocks,
                    translatedKey = translatedKey,
                    translatedBlocks = translatedBlocks,
                    sliceKey = sliceKey,
                    items = items,
                    translatedCount = chunkTranslatedCount,
                )
            }

            nextCache[chunk.id] = entry
            blockItems.addAll(entry.items)
            globalIdx += entry.items.size
            translatedCount += entry.translatedCount
        }

        cache = nextCache

        return ReviewBlocksSnapshot(
            blocks = blockItems,
            totalBlocksCount = blockItems.size,
            translatedBlocksCount = translatedCount,
        )
    }
}
