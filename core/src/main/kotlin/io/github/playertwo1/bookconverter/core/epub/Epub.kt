package io.github.playertwo1.bookconverter.core.epub

import io.github.playertwo1.bookconverter.core.metadata.normalizeIsbn
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.parser.ParseSettings
import org.jsoup.parser.Parser
import org.jsoup.parser.Tag
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.IdentityHashMap
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

open class EpubException(message: String) : Exception(message)
class DrmProtected(message: String) : EpubException(message)

/** One translatable unit: a leaf block element of a spine document. */
class Block(
    val spineIndex: Int,
    val index: Int,
    val html: String,
    val text: String,
    sha256: String? = null,
) {
    private val providedSha256: String? = sha256

    @Volatile
    private var cachedSha256: String? = sha256

    val sha256: String
        get() = cachedSha256 ?: Epub.sha256(text).also { cachedSha256 = it }

    val id: String get() = "$spineIndex:$index"

    operator fun component1(): Int = spineIndex
    operator fun component2(): Int = index
    operator fun component3(): String = html
    operator fun component4(): String = text
    operator fun component5(): String = sha256

    fun copy(
        spineIndex: Int = this.spineIndex,
        index: Int = this.index,
        html: String = this.html,
        text: String = this.text,
        sha256: String? = null,
    ): Block = Block(
        spineIndex = spineIndex,
        index = index,
        html = html,
        text = text,
        sha256 = sha256 ?: if (text == this.text) this.providedSha256 else null,
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Block) return false
        if (spineIndex != other.spineIndex || index != other.index || html != other.html || text != other.text) {
            return false
        }
        if (providedSha256 == null && other.providedSha256 == null) return true
        return sha256 == other.sha256
    }

    override fun hashCode(): Int {
        var result = spineIndex
        result = 31 * result + index
        result = 31 * result + html.hashCode()
        result = 31 * result + text.hashCode()
        return result
    }

    override fun toString(): String = "Block(spineIndex=$spineIndex, index=$index, html=$html, text=$text, sha256=$sha256)"
}

/** One table-of-contents link; [path] is the ZIP entry it points to, without the #fragment. */
data class TocEntry(
    val title: String,
    val path: String,
    val fragment: String? = null,
    val children: List<TocEntry> = emptyList(),
)

/** Every OPF spine reference, including non-linear and non-XHTML items. */
data class DeclaredSpineItem(
    val idref: String,
    val mediaType: String,
    val path: String,
    val linear: Boolean,
)

data class EpubRewriteResult(val bytes: ByteArray, val warnings: List<String>)
data class EpubFileRewriteResult(val warnings: List<String>)

/**
 * Reusable in-memory snapshot of an EPUB's parsed spine leaf elements and OPF/TOC metadata.
 * Allows repeated [previewFilterStats] evaluations and a final [extractBlocks] pass without
 * re-opening the ZIP archive or re-parsing XHTML documents.
 */
class EpubFilterSession internal constructor(
    private val leafBlocks: List<LeafBlock>,
    val metadataAndTocBlocks: List<Block>,
    val spine: List<String>,
    val toc: List<TocEntry>,
) {
    internal class LeafBlock(
        val spineIndex: Int,
        val blockIndex: Int,
        val element: Element,
        val text: String,
        val html: String,
    )

    fun previewFilterStats(filterRules: ContentFilterRules = ContentFilterRules.DEFAULT): ContentFilterStats {
        val evaluator = ContentFilterEvaluator.compile(filterRules)
        var retainedBlocks = 0
        var excludedBlocks = 0
        var retainedChars = 0
        var excludedChars = 0
        for (leaf in leafBlocks) {
            val charCount = leaf.html.length
            if (evaluator.shouldExclude(leaf.element, leaf.text)) {
                excludedBlocks++
                excludedChars += charCount
            } else {
                retainedBlocks++
                retainedChars += charCount
            }
        }
        return ContentFilterStats(
            totalBlocks = leafBlocks.size,
            retainedBlocks = retainedBlocks,
            excludedBlocks = excludedBlocks,
            totalChars = retainedChars + excludedChars,
            retainedChars = retainedChars,
            excludedChars = excludedChars,
        )
    }

    fun extractBlocks(filterRules: ContentFilterRules = ContentFilterRules.DEFAULT): BlockExtractionResult {
        val evaluator = ContentFilterEvaluator.compile(filterRules)
        val retained = ArrayList<Block>(leafBlocks.size)
        var excludedBlocks = 0
        var retainedChars = 0
        var excludedChars = 0
        for (leaf in leafBlocks) {
            val charCount = leaf.html.length
            if (evaluator.shouldExclude(leaf.element, leaf.text)) {
                excludedBlocks++
                excludedChars += charCount
            } else {
                retainedChars += charCount
                retained.add(
                    Block(
                        spineIndex = leaf.spineIndex,
                        index = leaf.blockIndex,
                        html = leaf.html,
                        text = leaf.text,
                    ),
                )
            }
        }
        return BlockExtractionResult(
            blocks = retained,
            stats = ContentFilterStats(
                totalBlocks = leafBlocks.size,
                retainedBlocks = retained.size,
                excludedBlocks = excludedBlocks,
                totalChars = retainedChars + excludedChars,
                retainedChars = retainedChars,
                excludedChars = excludedChars,
            ),
        )
    }
}

internal class RewritePassStats(
    val warnings: List<String>,
    val blockCountsBySpine: IntArray,
    val totalBlocks: Int,
    val replacedBlocks: Int,
    val modifiedSpineIndices: BooleanArray,
    val expectedExportedBlockCountsBySpine: IntArray = blockCountsBySpine,
    val exportedBlockCountsBySpine: IntArray = expectedExportedBlockCountsBySpine,
    val anchorsByPath: Map<String, Set<String>> = emptyMap(),
)

/** What the Verification screen shows; computed in one pass over the spine. */
data class Verification(
    /** OPF package version, e.g. "2.0" or "3.0". */
    val version: String?,
    val spineDocs: Int,
    val tocEntries: Int,
    /** TOC links whose target file is not in the ZIP. */
    val tocBroken: Int,
    val blocks: Int,
    val chars: Long,
    /** Share of the body text that falls inside blocks; low values mean text the chunker would skip. */
    val coverage: Double,
    val obfuscatedFonts: Boolean,
) {
    /** Non-fatal issues, in pt-BR. A book with no blocks never gets this far: the importer refuses it. */
    val warnings: List<String>
        get() = buildList {
            if (coverage < MIN_COVERAGE) add("Parte do texto fica fora dos blocos (cobertura de ${"%.1f".format(coverage * 100)}%)")
            if (tocEntries == 0) add("O livro não tem índice (nav ou NCX)")
            if (tocBroken > 0) add("$tocBroken link(s) do índice apontam para arquivos ausentes")
        }

    companion object {
        const val MIN_COVERAGE = 0.98
    }
}

private data class EntryZipMetadata(
    val method: Int,
    val size: Long,
    val crc: Long,
)

private interface EpubEntrySource : Closeable {
    val entryNames: List<String>
    operator fun contains(name: String): Boolean
    fun readBytesOrNull(name: String): ByteArray?
    fun readBytes(name: String): ByteArray = readBytesOrNull(name) ?: throw NoSuchElementException("Entrada ausente no EPUB: $name")
    fun openStream(name: String): InputStream
    fun entryZipMetadata(name: String): EntryZipMetadata?
    fun materializeEntries(): LinkedHashMap<String, ByteArray>
}

private class MemoryEpubArchive(
    private val map: LinkedHashMap<String, ByteArray>,
) : EpubEntrySource {
    override val entryNames: List<String> get() = map.keys.toList()
    override fun contains(name: String): Boolean = name in map
    override fun readBytesOrNull(name: String): ByteArray? = map[name]
    override fun openStream(name: String): InputStream = ByteArrayInputStream(readBytes(name))
    override fun entryZipMetadata(name: String): EntryZipMetadata? {
        if (!EpubZipCompressionPolicy.shouldStoreUncompressed(name)) return null
        val bytes = map[name] ?: return null
        val crc = CRC32().apply { update(bytes) }.value
        return EntryZipMetadata(method = ZipEntry.DEFLATED, size = bytes.size.toLong(), crc = crc)
    }

    override fun materializeEntries(): LinkedHashMap<String, ByteArray> = map
    override fun close() = Unit
}

private class ZipFileEpubArchive(
    private val zipFile: ZipFile,
    private val index: LinkedHashMap<String, ZipEntry>,
) : EpubEntrySource {
    override val entryNames: List<String> = index.keys.toList()
    override fun contains(name: String): Boolean = name in index

    override fun readBytesOrNull(name: String): ByteArray? {
        val entry = index[name] ?: return null
        val buf = ByteArrayOutputStream()
        zipFile.getInputStream(entry).use { input ->
            val chunk = ByteArray(STREAM_BUFFER_BYTES)
            var total = 0L
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                total += n
                if (total > MAX_TOTAL_BYTES_LIMIT) {
                    throw EpubException("Conteúdo descompactado grande demais (possível ZIP bomb)")
                }
                buf.write(chunk, 0, n)
            }
        }
        return buf.toByteArray()
    }

    override fun openStream(name: String): InputStream {
        val entry = index[name] ?: throw NoSuchElementException("Entrada ausente no EPUB: $name")
        return zipFile.getInputStream(entry)
    }

    override fun entryZipMetadata(name: String): EntryZipMetadata? {
        val entry = index[name] ?: return null
        if (entry.size < 0L || entry.crc < 0L) return null
        return EntryZipMetadata(method = entry.method, size = entry.size, crc = entry.crc)
    }

    override fun materializeEntries(): LinkedHashMap<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>(index.size)
        var total = 0L
        for (name in entryNames) {
            val bytes = readBytes(name)
            total += bytes.size
            if (total > MAX_TOTAL_BYTES_LIMIT) {
                throw EpubException("Conteúdo descompactado grande demais (possível ZIP bomb)")
            }
            out[name] = bytes
        }
        return out
    }

    override fun close() {
        zipFile.close()
    }

    companion object {
        const val STREAM_BUFFER_BYTES = 64 * 1024
        const val MAX_TOTAL_BYTES_LIMIT = 512L * 1024 * 1024
    }
}

private class OverlayEpubArchive(
    private val base: EpubEntrySource,
    private val overrides: LinkedHashMap<String, ByteArray>,
) : EpubEntrySource {
    override val entryNames: List<String>
        get() = buildList {
            addAll(base.entryNames)
            for (name in overrides.keys) {
                if (name !in base) add(name)
            }
        }

    override fun contains(name: String): Boolean = name in overrides || name in base
    override fun readBytesOrNull(name: String): ByteArray? = overrides[name] ?: base.readBytesOrNull(name)
    override fun openStream(name: String): InputStream = overrides[name]?.let(::ByteArrayInputStream) ?: base.openStream(name)
    override fun entryZipMetadata(name: String): EntryZipMetadata? {
        val overrideBytes = overrides[name]
        if (overrideBytes != null) {
            if (!EpubZipCompressionPolicy.shouldStoreUncompressed(name)) return null
            val crc = CRC32().apply { update(overrideBytes) }.value
            return EntryZipMetadata(method = ZipEntry.DEFLATED, size = overrideBytes.size.toLong(), crc = crc)
        }
        return base.entryZipMetadata(name)
    }
    override fun materializeEntries(): LinkedHashMap<String, ByteArray> {
        val out = base.materializeEntries()
        out.putAll(overrides)
        return out
    }

    override fun close() = Unit
}

private data class EpubMetadata(
    val title: String?,
    val authors: List<String>,
    val language: String?,
    val languages: List<String>,
    val description: String?,
    val publisher: String?,
    val publishedDate: String?,
    val series: String?,
    val seriesPosition: String?,
    val hasAmbiguousSeries: Boolean,
    val isbn: String?,
    val coverEntryPath: String?,
)

class Epub private constructor(
    private val archive: EpubEntrySource,
    private val opfPath: String,
    private val metadata: EpubMetadata,
    val version: String?,
    /** Entry paths of the spine XHTML documents, in reading order. */
    val spine: List<String>,
    /** OPF spine references before filtering to readable XHTML documents. */
    val declaredSpine: List<DeclaredSpineItem>,
    val toc: List<TocEntry>,
    val tocWarnings: List<String>,
    val obfuscatedFonts: Boolean,
) : Closeable {
    val title: String? get() = metadata.title
    val authors: List<String> get() = metadata.authors
    val author: String? get() = metadata.authors.firstOrNull()
    val language: String? get() = metadata.language
    val languages: List<String> get() = metadata.languages
    val description: String? get() = metadata.description
    val publisher: String? get() = metadata.publisher
    val publishedDate: String? get() = metadata.publishedDate
    val series: String? get() = metadata.series
    val seriesPosition: String? get() = metadata.seriesPosition
    val hasAmbiguousSeries: Boolean get() = metadata.hasAmbiguousSeries
    val isbn: String? get() = metadata.isbn
    val coverEntryPath: String? get() = metadata.coverEntryPath

    /**
     * Every ZIP entry, in original order, as raw bytes.
     * For in-memory [Epub.read] instances this returns the backing map directly;
     * for file-backed [Epub.open] instances prefer [entryNames], [hasEntry], and [readEntry]
     * to avoid loading binary media onto the heap.
     */
    val entries: LinkedHashMap<String, ByteArray>
        get() = archive.materializeEntries()

    /** ZIP entry paths in original archive order, without loading binary bytes. */
    val entryNames: List<String>
        get() = archive.entryNames

    fun hasEntry(path: String): Boolean = path in archive

    fun readEntry(path: String): ByteArray? = archive.readBytesOrNull(path)

    /**
     * Reads the embedded cover image bytes if [coverEntryPath] is present and its size does not
     * exceed [maxBytes]. Returns `null` when absent, unreadable, or larger than [maxBytes].
     */
    fun readCoverBytes(maxBytes: Int = DEFAULT_MAX_COVER_BYTES): ByteArray? {
        val path = coverEntryPath ?: return null
        if (maxBytes <= 0 || path !in archive) return null
        val declaredSize = archive.entryZipMetadata(path)?.size
        if (declaredSize != null && declaredSize > maxBytes) return null
        return archive.openStream(path).use { input ->
            val buf = ByteArrayOutputStream()
            val chunk = ByteArray(minOf(STREAM_BUFFER_BYTES, maxBytes))
            var total = 0
            while (true) {
                val n = input.read(chunk)
                if (n < 0) break
                total += n
                if (total > maxBytes) return@use null
                buf.write(chunk, 0, n)
            }
            buf.toByteArray().takeIf { it.isNotEmpty() }
        }
    }

    override fun close() {
        archive.close()
    }

    /** Block IDs are stable: "spine:index" plus the text hash, derived only from the file's bytes. */
    fun blocks(filterRules: ContentFilterRules = ContentFilterRules.NONE): List<Block> = extractBlocks(filterRules).blocks

    /**
     * Extracts translatable leaf blocks filtered by [filterRules], preserving each retained
     * block's original unfiltered spine leaf index and returning exclusion statistics.
     */
    fun extractBlocks(filterRules: ContentFilterRules = ContentFilterRules.DEFAULT): BlockExtractionResult {
        val evaluator = ContentFilterEvaluator.compile(filterRules)
        val retained = ArrayList<Block>()
        var totalBlocks = 0
        var excludedBlocks = 0
        var retainedChars = 0
        var excludedChars = 0
        for (i in spine.indices) {
            val spineBlocks = blocksOf(
                spineIndex = i,
                doc = parse(spine[i]),
                evaluator = evaluator,
                onExcluded = { el, _ ->
                    totalBlocks++
                    excludedBlocks++
                    excludedChars += el.html().length
                },
            )
            for ((block, _) in spineBlocks) {
                totalBlocks++
                retainedChars += block.html.length
                retained.add(block)
            }
        }
        return BlockExtractionResult(
            blocks = retained,
            stats = ContentFilterStats(
                totalBlocks = totalBlocks,
                retainedBlocks = retained.size,
                excludedBlocks = excludedBlocks,
                totalChars = retainedChars + excludedChars,
                retainedChars = retainedChars,
                excludedChars = excludedChars,
            ),
        )
    }

    /**
     * Computes [ContentFilterStats] for [filterRules] without allocating [Block] instances or
     * retaining parsed spine documents in memory.
     */
    fun previewFilterStats(filterRules: ContentFilterRules = ContentFilterRules.DEFAULT): ContentFilterStats {
        val evaluator = ContentFilterEvaluator.compile(filterRules)
        var totalBlocks = 0
        var retainedBlocks = 0
        var excludedBlocks = 0
        var retainedChars = 0
        var excludedChars = 0
        for (i in spine.indices) {
            val body = bodyOf(parse(spine[i])) ?: continue
            forEachLeafBlock(body) { el, text ->
                totalBlocks++
                val charCount = el.html().length
                if (evaluator.shouldExclude(el, text)) {
                    excludedBlocks++
                    excludedChars += charCount
                } else {
                    retainedBlocks++
                    retainedChars += charCount
                }
            }
        }
        return ContentFilterStats(
            totalBlocks = totalBlocks,
            retainedBlocks = retainedBlocks,
            excludedBlocks = excludedBlocks,
            totalChars = retainedChars + excludedChars,
            retainedChars = retainedChars,
            excludedChars = excludedChars,
        )
    }

    /**
     * Parses every spine document once and retains the leaf elements alongside OPF/TOC metadata so
     * repeated content-filter previews and the final Apply reload can evaluate rules in memory
     * without re-opening the ZIP or re-parsing XHTML documents.
     */
    fun buildFilterSession(): EpubFilterSession {
        val leaves = ArrayList<EpubFilterSession.LeafBlock>()
        for (i in spine.indices) {
            val body = bodyOf(parse(spine[i])) ?: continue
            var blockIdx = 0
            forEachLeafBlock(body) { el, text ->
                leaves.add(
                    EpubFilterSession.LeafBlock(
                        spineIndex = i,
                        blockIndex = blockIdx++,
                        element = el,
                        text = text,
                        html = el.html(),
                    ),
                )
            }
        }
        return EpubFilterSession(
            leafBlocks = leaves,
            metadataAndTocBlocks = metadataAndTocBlocks(),
            spine = spine,
            toc = toc,
        )
    }

    /**
     * Extracts translatable OPF metadata fields (`dc:title` and `dc:description`) in document order
     * using [METADATA_SPINE_INDEX].
     */
    fun metadataBlocks(): List<Block> {
        val opfBytes = archive.readBytesOrNull(opfPath) ?: return emptyList()
        val opf = xml(opfBytes)
        return translatableMetadataElements(opf).mapIndexed { index, el ->
            val text = el.text().trim()
            Block(spineIndex = METADATA_SPINE_INDEX, index = index, html = text, text = text)
        }
    }

    /**
     * Extracts translatable TOC entry labels from the primary navigation document
     * (EPUB 3 `nav.xhtml` if present and non-empty, otherwise EPUB 2 `toc.ncx`) in pre-order DFS
     * using [TOC_SPINE_INDEX].
     */
    fun tocBlocks(): List<Block> {
        val opfBytes = archive.readBytesOrNull(opfPath) ?: return emptyList()
        val opf = xml(opfBytes)
        val opfDir = opfPath.substringBeforeLast('/', "")
        val manifest = byLocal(opf, "item").associateBy { it.attr("id") }
        val labels = extractPrimaryTocLabelElements(archive, opf, opfDir, manifest)
        return labels.mapIndexed { index, el ->
            val text = el.text().trim()
            Block(spineIndex = TOC_SPINE_INDEX, index = index, html = text, text = text)
        }
    }

    /** Extracts OPF metadata and TOC label blocks in deterministic order for chunking. */
    fun metadataAndTocBlocks(): List<Block> = metadataBlocks() + tocBlocks()

    /** Extracts non-blank plain-text leaf blocks from a single spine document without HTML serialization. */
    internal fun spineTextBlocks(spineIndex: Int): List<String> {
        val bodyEl = bodyOf(parse(spine[spineIndex])) ?: return emptyList()
        val result = ArrayList<String>()
        forEachLeafBlock(bodyEl) { _, text -> result.add(text) }
        return result
    }

    fun coverage(): Double = verify().coverage

    fun verify(): Verification {
        var body = 0L
        var inBlocks = 0L
        var count = 0
        spine.forEachIndexed { _, path ->
            val doc = parse(path)
            val bodyEl = bodyOf(doc)
            body += bodyEl?.text()?.length ?: 0
            if (bodyEl != null) {
                forEachLeafBlock(bodyEl) { _, text ->
                    count++
                    inBlocks += text.length
                }
            }
        }
        return Verification(
            version = version,
            spineDocs = spine.size,
            tocEntries = tocEntryCount(toc),
            tocBroken = tocBrokenCount(toc, archive),
            blocks = count,
            chars = inBlocks,
            coverage = if (body == 0L) 1.0 else inBlocks.toDouble() / body,
            obfuscatedFonts = obfuscatedFonts,
        )
    }

    internal fun countBlocksInSpine(spineIndex: Int): Int {
        val bodyEl = bodyOf(parse(spine[spineIndex])) ?: return 0
        return countLeafBlocksInBody(bodyEl)
    }

    internal fun countBlocksBySpine(): IntArray = IntArray(spine.size) { i -> countBlocksInSpine(i) }

    /**
     * Returns a new EPUB. [replace] gets each block and returns the new inner HTML, or null to keep it.
     * Documents with no replaced block, and every non-spine entry, keep their original bytes.
     */
    fun rewrite(replace: (Block) -> String?): ByteArray = rewriteWithReport(replace).bytes

    fun rewriteWithReport(replace: (Block) -> String?): EpubRewriteResult {
        val (overrides, warnings) = computeRewriteOverrides(replace)
        val bos = ByteArrayOutputStream()
        writeStreaming(archive, overrides, bos)
        return EpubRewriteResult(bos.toByteArray(), warnings)
    }

    /**
     * Streams a rewritten EPUB directly to [outputFile]. Only modified spine XHTML, OPF, and TOC
     * entries are buffered in memory; all unmodified binary entries are copied in fixed-size chunks.
     */
    fun rewriteToFile(outputFile: File, replace: (Block) -> String?): EpubFileRewriteResult {
        val (overrides, warnings) = computeRewriteOverrides(replace)
        FileOutputStream(outputFile).buffered().use { out ->
            writeStreaming(archive, overrides, out)
        }
        return EpubFileRewriteResult(warnings)
    }

    /**
     * Single-pass streaming rewrite that counts original blocks, applies replacements by
     * `(spineIndex, blockIndex)`, tracks which spine entries were modified, and writes the
     * resulting EPUB directly to [outputFile] while holding at most one parsed [Document] in memory.
     */
    internal fun rewriteToFileWithStats(
        outputFile: File,
        mode: EpubExportMode = EpubExportMode.MONOLINGUAL,
        bilingualStyle: BilingualStyleConfig = BilingualStyleConfig(),
        replaceByIndex: (spineIndex: Int, blockIndex: Int) -> String?,
    ): RewritePassStats {
        val overrides = LinkedHashMap<String, ByteArray>()
        val blockCountsBySpine = IntArray(spine.size)
        val expectedExportedBlockCountsBySpine = IntArray(spine.size)
        val exportedBlockCountsBySpine = IntArray(spine.size)
        val anchorsByPath = HashMap<String, Set<String>>(spine.size)
        var totalBlocks = 0
        var replacedBlocks = 0
        val isEpub2 = version?.startsWith("2") == true
        val hasOriginalColor = BilingualStyleCss.sanitizeHexColor(bilingualStyle.originalColorHex) != null

        spine.forEachIndexed { i, path ->
            val doc = parse(path)
            val bodyEl = bodyOf(doc)
            var blockIdx = 0
            var addedSiblingBlocks = 0
            var changed = false
            if (bodyEl != null) {
                val pendingReplacements = ArrayList<Pair<Element, String>>()
                forEachLeafBlock(bodyEl) { el, _ ->
                    val replacement = replaceByIndex(i, blockIdx)
                    if (!replacement.isNullOrBlank()) {
                        pendingReplacements.add(el to replacement)
                    }
                    blockIdx++
                }
                var pendingBilingualSiblings: IdentityHashMap<Node, Element>? = null
                var affectedSiblingParents: LinkedHashSet<Element>? = null
                var lastSiblingParent: Element? = null
                for ((el, replacement) in pendingReplacements) {
                    when (mode) {
                        EpubExportMode.MONOLINGUAL -> {
                            setHtmlOrPlainText(el, replacement)
                        }
                        EpubExportMode.BILINGUAL -> {
                            if (el.normalName() in INLINE_BILINGUAL_TAGS) {
                                val originalChildren = if (hasOriginalColor || bilingualStyle.placement == BilingualPlacement.ABOVE) {
                                    val nodes = ArrayList(el.childNodes())
                                    for (idx in nodes.lastIndex downTo 0) {
                                        nodes[idx].remove()
                                    }
                                    nodes
                                } else {
                                    null
                                }
                                val appendOriginal: () -> Unit = {
                                    if (originalChildren != null) {
                                        if (hasOriginalColor && originalChildren.isNotEmpty()) {
                                            val origSpan = el.appendElement("span").attr("class", BILINGUAL_ORIGINAL_CLASS)
                                            for (node in originalChildren) {
                                                origSpan.appendChild(node)
                                            }
                                        } else {
                                            for (node in originalChildren) {
                                                el.appendChild(node)
                                            }
                                        }
                                    }
                                }
                                when (bilingualStyle.placement) {
                                    BilingualPlacement.BELOW,
                                    BilingualPlacement.RIGHT,
                                    BilingualPlacement.LEFT,
                                    -> {
                                        appendOriginal()
                                        el.appendElement("br")
                                        val span = el.appendElement("span")
                                            .attr("class", BILINGUAL_CLASS)
                                        applyBilingualLang(span, isEpub2)
                                        setHtmlOrPlainText(span, replacement)
                                    }
                                    BilingualPlacement.ABOVE -> {
                                        val span = el.appendElement("span")
                                            .attr("class", BILINGUAL_CLASS)
                                        applyBilingualLang(span, isEpub2)
                                        setHtmlOrPlainText(span, replacement)
                                        el.appendElement("br")
                                        appendOriginal()
                                    }
                                }
                            } else {
                                if (hasOriginalColor) {
                                    el.addClass(BILINGUAL_ORIGINAL_CLASS)
                                }
                                val sibling = Element(PARAGRAPH_TAG, "")
                                    .attr("class", BILINGUAL_CLASS)
                                applyBilingualLang(sibling, isEpub2)
                                setHtmlOrPlainText(sibling, replacement)
                                val parent = el.parent()
                                if (parent != null) {
                                    val siblingsByOriginal = pendingBilingualSiblings
                                        ?: IdentityHashMap<Node, Element>(pendingReplacements.size).also {
                                            pendingBilingualSiblings = it
                                        }
                                    siblingsByOriginal[el] = sibling
                                    if (parent !== lastSiblingParent) {
                                        val parents = affectedSiblingParents
                                            ?: LinkedHashSet<Element>().also { affectedSiblingParents = it }
                                        parents.add(parent)
                                        lastSiblingParent = parent
                                    }
                                    addedSiblingBlocks += countLeafBlocks(sibling)
                                }
                            }
                        }
                    }
                    changed = true
                    replacedBlocks++
                }
                val siblingsByOriginal = pendingBilingualSiblings
                val affectedParents = affectedSiblingParents
                if (siblingsByOriginal != null && affectedParents != null) {
                    applyBilingualSiblings(affectedParents, siblingsByOriginal, bilingualStyle.placement)
                }
            }
            blockCountsBySpine[i] = blockIdx
            expectedExportedBlockCountsBySpine[i] = blockIdx + addedSiblingBlocks
            totalBlocks += blockIdx
            if (changed) {
                if (mode == EpubExportMode.BILINGUAL) {
                    injectBilingualStyle(doc, bilingualStyle)
                }
                exportedBlockCountsBySpine[i] = if (bodyEl != null) countLeafBlocksInBody(bodyEl) else 0
                overrides[path] = serialize(doc)
            } else {
                exportedBlockCountsBySpine[i] = blockIdx
            }
            anchorsByPath[path] = collectAnchors(doc)
        }

        val spineOverrideRefs = Array<ByteArray?>(spine.size) { i -> overrides[spine[i]] }
        val overlay = OverlayEpubArchive(archive, overrides)
        rewriteExistingTocLabels(this, overlay, archive, overrides, mode) { idx ->
            replaceByIndex(TOC_SPINE_INDEX, idx)
        }
        refreshOverriddenSpineStats(spine, overrides, spineOverrideRefs, exportedBlockCountsBySpine, anchorsByPath)

        val warnings = (tocWarnings + writeGeneratedToc(this, overlay, overrides, anchorsByPath)).distinct()
        refreshOverriddenSpineStats(spine, overrides, spineOverrideRefs, exportedBlockCountsBySpine, anchorsByPath)
        rewriteOpfMetadata(this, overlay, overrides, mode) { idx ->
            replaceByIndex(METADATA_SPINE_INDEX, idx)
        }
        val modifiedSpineIndices = BooleanArray(spine.size) { i -> spine[i] in overrides }

        FileOutputStream(outputFile).buffered().use { out ->
            writeStreaming(archive, overrides, out)
        }

        return RewritePassStats(
            warnings = warnings,
            blockCountsBySpine = blockCountsBySpine,
            totalBlocks = totalBlocks,
            replacedBlocks = replacedBlocks,
            modifiedSpineIndices = modifiedSpineIndices,
            expectedExportedBlockCountsBySpine = expectedExportedBlockCountsBySpine,
            exportedBlockCountsBySpine = exportedBlockCountsBySpine,
            anchorsByPath = anchorsByPath,
        )
    }

    private fun computeRewriteOverrides(replace: (Block) -> String?): Pair<LinkedHashMap<String, ByteArray>, List<String>> {
        val overrides = LinkedHashMap<String, ByteArray>()
        spine.forEachIndexed { i, path ->
            val doc = parse(path)
            var changed = false
            for ((block, element) in blocksOf(i, doc)) {
                replace(block)?.let {
                    element.html(it)
                    changed = true
                }
            }
            if (changed) overrides[path] = serialize(doc)
        }
        val overlay = OverlayEpubArchive(archive, overrides)
        val warnings = (tocWarnings + writeGeneratedToc(this, overlay, overrides)).distinct()
        return overrides to warnings
    }

    internal fun hasAnchor(path: String, fragment: String, anchorCache: MutableMap<String, Set<String>>): Boolean {
        if (path !in archive) return false
        return fragment in anchorsFor(path, archive, anchorCache)
    }

    // shortcut: assumes UTF-8 XHTML (EPUB allows UTF-16 too); detect the BOM/declaration if a real book needs it.
    private fun parse(path: String): Document {
        spineParseHook?.invoke(path)
        return Jsoup.parse(String(archive.readBytes(path), Charsets.UTF_8), "", Parser.xmlParser())
    }

    companion object {
        private const val MAX_ENTRIES = 10_000
        private const val MAX_TOTAL_BYTES = 512L * 1024 * 1024
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        const val DEFAULT_MAX_COVER_BYTES = 16 * 1024 * 1024
        private val NON_AUTHOR_ROLES = setOf(
            "edt", "trl", "ill", "pbl", "bkd", "cov", "com", "art", "adp", "ctb", "aui", "aft", "wpr",
        )
        private val WHITESPACE_REGEX = Regex("\\s+")

        // "div" counts only as a leaf: some books (Gutenberg boilerplate, cheap conversions) put prose in bare divs.
        private val BLOCK_TAGS = setOf("p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "li", "blockquote", "dt", "dd", "figcaption", "td", "th")
        private val INLINE_BILINGUAL_TAGS = setOf("li", "td", "th", "dt", "dd", "figcaption")
        private val PARAGRAPH_TAG = Tag.valueOf("p")
        private val TABLE_TAG = Tag.valueOf("table")
        private val TR_TAG = Tag.valueOf("tr")
        private val TD_TAG = Tag.valueOf("td")
        internal const val BILINGUAL_CLASS = "bc-bilingual-trans"
        internal const val BILINGUAL_ORIGINAL_CLASS = "bc-bilingual-orig"
        internal const val BILINGUAL_TABLE_CLASS = "bc-bilingual-table"
        internal const val BILINGUAL_COL_CLASS = "bc-bilingual-col"
        internal const val BILINGUAL_GAP_CLASS = "bc-bilingual-gap"
        internal const val BILINGUAL_LANG = "pt-BR"
        const val METADATA_SPINE_INDEX = -2
        const val TOC_SPINE_INDEX = -1
        private val FONT_OBFUSCATION = setOf("http://www.idpf.org/2008/embedding", "http://ns.adobe.com/pdf/enc#RC")
        private val XHTML_TYPES = setOf("application/xhtml+xml", "text/html")

        @Volatile
        internal var anchorParseHook: ((String) -> Unit)? = null

        @Volatile
        internal var spineParseHook: ((String) -> Unit)? = null

        @Volatile
        internal var sha256Hook: (() -> Unit)? = null

        fun read(bytes: ByteArray): Epub = read(ByteArrayInputStream(bytes))

        fun read(input: InputStream): Epub {
            val entries = readZip(input)
            return parseArchive(MemoryEpubArchive(entries))
        }

        /**
         * Opens an EPUB directly from [file] using [ZipFile] without loading binary media entries
         * onto the JVM heap. Callers must [close] the returned [Epub] (e.g. via `.use { ... }`).
         */
        fun open(file: File): Epub = openArchive(file, precomputedAnchors = emptyMap())

        /**
         * Opens a staged EPUB for post-export archive and metadata validation, reusing anchor sets
         * already collected during Pass 1 so TOC anchor repair does not re-parse spine chapters.
         */
        internal fun openForValidation(
            file: File,
            precomputedAnchors: Map<String, Set<String>>,
        ): Epub = openArchive(file, precomputedAnchors = precomputedAnchors)

        private fun openArchive(
            file: File,
            precomputedAnchors: Map<String, Set<String>>,
        ): Epub {
            val zipFile = try {
                ZipFile(file)
            } catch (e: ZipException) {
                throw EpubException("Não é um EPUB válido: ${e.message}")
            }
            var archive: ZipFileEpubArchive? = null
            try {
                archive = indexZipFile(zipFile)
                return parseArchive(archive, precomputedAnchors)
            } catch (t: Throwable) {
                try {
                    archive?.close() ?: zipFile.close()
                } catch (_: Throwable) {
                }
                throw t
            }
        }

        private fun indexZipFile(zipFile: ZipFile): ZipFileEpubArchive {
            val index = LinkedHashMap<String, ZipEntry>()
            var declaredTotal = 0L
            val enumEntries = zipFile.entries()
            while (enumEntries.hasMoreElements()) {
                val e = enumEntries.nextElement()
                if (e.isDirectory) continue
                val name = e.name
                if (name.startsWith("/") || '\\' in name || name.split('/').any { it == ".." }) {
                    throw EpubException("Caminho inseguro no ZIP: $name")
                }
                if (name !in index && index.size >= MAX_ENTRIES) {
                    throw EpubException("ZIP com entradas demais")
                }
                if (e.size > 0) {
                    declaredTotal += e.size
                    if (declaredTotal > MAX_TOTAL_BYTES) {
                        throw EpubException("Conteúdo descompactado grande demais (possível ZIP bomb)")
                    }
                }
                index[name] = e
            }
            return ZipFileEpubArchive(zipFile, index)
        }

        private inline fun <T : Any> requireEpub(value: T?, message: () -> String): T = value ?: throw EpubException(message())

        private inline fun checkEpub(condition: Boolean, message: () -> String) {
            if (!condition) throw EpubException(message())
        }

        private fun parseArchive(
            archive: EpubEntrySource,
            precomputedAnchors: Map<String, Set<String>> = emptyMap(),
        ): Epub {
            checkDrm(archive)
            val containerBytes = requireEpub(archive.readBytesOrNull("META-INF/container.xml")) {
                "Sem META-INF/container.xml: não é um EPUB"
            }
            val container = xml(containerBytes)
            val opfPath = requireEpub(byLocal(container, "rootfile").firstOrNull()?.attr("full-path")?.takeIf { it.isNotBlank() }) {
                "container.xml sem rootfile"
            }
            val opfBytes = requireEpub(archive.readBytesOrNull(opfPath)) { "OPF ausente: $opfPath" }
            val opf = xml(opfBytes)
            val opfDir = opfPath.substringBeforeLast('/', "")
            val manifest = byLocal(opf, "item").associate { it.attr("id") to it }
            val references = byLocal(opf, "itemref")
            val declaredSpine = references.map { ref ->
                val idref = ref.attr("idref")
                val item = requireEpub(manifest[idref]) { "Spine referencia item ausente no manifesto: $idref" }
                val href = requireEpub(item.attr("href").takeIf { it.isNotBlank() }) { "Item da spine sem href: $idref" }
                val path = resolve(opfDir, href)
                checkEpub(path in archive) { "Arquivo obrigatório da spine ausente: $path" }
                DeclaredSpineItem(idref, item.attr("media-type"), path, ref.attr("linear").lowercase() != "no")
            }
            val spine = declaredSpine.filter { it.mediaType in XHTML_TYPES }.map { it.path }
            checkEpub(spine.isNotEmpty()) { "Spine vazia: nenhum capítulo legível" }
            val packageElement = requireEpub(byLocal(opf, "package").firstOrNull()) { "OPF sem elemento package" }
            val tocResult = readToc(archive, opf, opfDir, manifest, spine, precomputedAnchors)
            val metadataEl = byLocal(opf, "metadata").firstOrNull()
            val metadataScope = metadataEl ?: opf
            val languages = byLocal(metadataScope, "language")
                .map { it.text().trim() }
                .filter { it.isNotEmpty() }
            val authors = extractAuthors(metadataScope)
            val seriesInfo = extractSeriesInfo(metadataScope)
            val coverEntryPath = extractCoverEntryPath(archive, metadataScope, manifest.values, opfDir)
            return Epub(
                archive = archive,
                opfPath = opfPath,
                metadata = EpubMetadata(
                    title = byLocal(metadataScope, "title").firstOrNull()?.text()?.trim()?.takeIf { it.isNotEmpty() },
                    authors = authors,
                    language = languages.firstOrNull(),
                    languages = languages,
                    description = extractCleanDescription(metadataScope),
                    publisher = byLocal(metadataScope, "publisher").firstOrNull()?.text()?.trim()?.takeIf { it.isNotEmpty() },
                    publishedDate = extractPublishedDate(metadataScope),
                    series = seriesInfo.series,
                    seriesPosition = seriesInfo.seriesPosition,
                    hasAmbiguousSeries = seriesInfo.hasAmbiguousSeries,
                    isbn = extractIsbn(opf),
                    coverEntryPath = coverEntryPath,
                ),
                version = packageElement.attr("version").takeIf { it.isNotBlank() },
                spine = spine,
                declaredSpine = declaredSpine,
                toc = tocResult.first,
                tocWarnings = tocResult.second,
                obfuscatedFonts = "META-INF/encryption.xml" in archive, // checkDrm already let only font obfuscation through
            )
        }

        private data class SeriesExtraction(
            val series: String? = null,
            val seriesPosition: String? = null,
            val hasAmbiguousSeries: Boolean = false,
        )

        private fun extractAuthors(metadata: Element): List<String> {
            val metas = byLocal(metadata, "meta")
            val refinedRoles = HashMap<String, String>()
            for (meta in metas) {
                if (meta.attr("property").trim().equals("role", ignoreCase = true)) {
                    val refId = meta.attr("refines").trim().removePrefix("#")
                    val role = meta.text().trim().lowercase()
                    if (refId.isNotEmpty() && role.isNotEmpty()) {
                        refinedRoles.putIfAbsent(refId, role)
                    }
                }
            }

            data class CreatorCandidate(val name: String, val role: String?)

            val candidates = byLocal(metadata, "creator").mapNotNull { el ->
                val name = el.text().trim()
                if (name.isEmpty()) return@mapNotNull null
                val attrRole = el.attributes().firstOrNull { attr ->
                    attr.key.substringAfter(':').equals("role", ignoreCase = true)
                }?.value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
                val id = el.attr("id").trim()
                val role = attrRole ?: id.takeIf { it.isNotEmpty() }?.let { refinedRoles[it] }
                CreatorCandidate(name = name, role = role)
            }

            val withoutExcluded = candidates.filter { it.role == null || it.role !in NON_AUTHOR_ROLES }
            val preferred = withoutExcluded.filter { it.role == null || it.role == "aut" }
            val chosen = if (preferred.isNotEmpty()) preferred else withoutExcluded
            return chosen.map { it.name }.distinct()
        }

        private fun extractPublishedDate(metadata: Element): String? {
            val dates = byLocal(metadata, "date")
                .mapNotNull { el ->
                    val text = el.text().trim()
                    if (text.isEmpty()) return@mapNotNull null
                    val event = el.attributes().firstOrNull { attr ->
                        attr.key.substringAfter(':').equals("event", ignoreCase = true)
                    }?.value?.trim()?.lowercase()
                    text to event
                }
            return dates.firstOrNull { it.second == "publication" }?.first
                ?: dates.firstOrNull()?.first
        }

        private fun extractCleanDescription(metadata: Element): String? {
            val el = byLocal(metadata, "description").firstOrNull() ?: return null
            val raw = if (el.children().isNotEmpty()) el.html() else el.text()
            if (raw.isBlank()) return null
            val doc = Jsoup.parseBodyFragment(raw)
            doc.select("script, style, iframe, object, embed, noscript").remove()
            return doc.body().text().replace(WHITESPACE_REGEX, " ").trim().takeIf { it.isNotEmpty() }
        }

        private data class Ep3Series(val name: String, val position: String?, val isExplicitSeries: Boolean)

        private fun collectRefinedMetaMap(metas: List<Element>, propertyName: String, lowercaseValue: Boolean): Map<String, String> {
            val map = HashMap<String, String>()
            for (meta in metas) {
                if (!meta.attr("property").trim().equals(propertyName, ignoreCase = true)) continue
                val ref = meta.attr("refines").trim()
                if (!ref.startsWith("#")) continue
                val targetId = ref.removePrefix("#").trim()
                val value = meta.text().trim()
                if (targetId.isNotEmpty() && value.isNotEmpty()) {
                    map.putIfAbsent(targetId, if (lowercaseValue) value.lowercase() else value)
                }
            }
            return map
        }

        private fun collectEp3SeriesPool(metas: List<Element>): List<Ep3Series> {
            val collectionTypes = collectRefinedMetaMap(metas, "collection-type", lowercaseValue = true)
            val groupPositions = collectRefinedMetaMap(metas, "group-position", lowercaseValue = false)
            val candidates = metas
                .filter { it.attr("property").trim().equals("belongs-to-collection", ignoreCase = true) }
                .mapNotNull { el ->
                    val name = el.text().trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                    val id = el.attr("id").trim()
                    val type = id.takeIf { it.isNotEmpty() }?.let { collectionTypes[it] }
                    if (type != null && type != "series") return@mapNotNull null
                    val position = id.takeIf { it.isNotEmpty() }?.let { groupPositions[it] }
                    Ep3Series(name = name, position = position, isExplicitSeries = type == "series")
                }
            val explicit = candidates.filter { it.isExplicitSeries }
            return explicit.ifEmpty { candidates }
        }

        private fun extractSeriesInfo(metadata: Element): SeriesExtraction {
            val metas = byLocal(metadata, "meta")
            val ep3Pool = collectEp3SeriesPool(metas)
            val calibreSeries = metas
                .firstOrNull { it.attr("name").trim().equals("calibre:series", ignoreCase = true) && it.attr("content").isNotBlank() }
                ?.attr("content")?.trim()
            val calibreIndex = metas
                .firstOrNull { it.attr("name").trim().equals("calibre:series_index", ignoreCase = true) && it.attr("content").isNotBlank() }
                ?.attr("content")?.trim()

            val distinctEp3Names = ep3Pool.map { normalizeSeriesKey(it.name) }.distinct()
            val singleEp3 = ep3Pool.firstOrNull()
            return when {
                distinctEp3Names.size > 1 -> SeriesExtraction(hasAmbiguousSeries = true)
                singleEp3 != null && calibreSeries != null && normalizeSeriesKey(calibreSeries) != normalizeSeriesKey(singleEp3.name) ->
                    SeriesExtraction(hasAmbiguousSeries = true)
                singleEp3 != null -> SeriesExtraction(
                    series = singleEp3.name,
                    seriesPosition = singleEp3.position ?: if (calibreSeries != null) calibreIndex else null,
                )
                calibreSeries != null -> SeriesExtraction(series = calibreSeries, seriesPosition = calibreIndex)
                else -> SeriesExtraction()
            }
        }

        private fun normalizeSeriesKey(name: String): String = name.trim().replace(WHITESPACE_REGEX, " ").lowercase()

        private fun extractCoverEntryPath(
            archive: EpubEntrySource,
            metadata: Element,
            manifestItems: Collection<Element>,
            opfDir: String,
        ): String? {
            fun resolveImageItem(item: Element?): String? {
                if (item == null) return null
                val mediaType = item.attr("media-type").trim().lowercase()
                if (!mediaType.startsWith("image/")) return null
                val href = item.attr("href").trim()
                if (href.isEmpty()) return null
                val path = resolveSafe(opfDir, href) ?: return null
                return path.takeIf { it in archive }
            }

            val epub3CoverItem = manifestItems.firstOrNull { item ->
                "cover-image" in item.attr("properties").trim().lowercase().split(WHITESPACE_REGEX)
            }
            resolveImageItem(epub3CoverItem)?.let { return it }

            val coverMetaId = byLocal(metadata, "meta")
                .firstOrNull { it.attr("name").trim().equals("cover", ignoreCase = true) }
                ?.attr("content")?.trim()?.takeIf { it.isNotEmpty() }
                ?: return null
            val epub2CoverItem = manifestItems.firstOrNull { it.attr("id").trim() == coverMetaId }
            return resolveImageItem(epub2CoverItem)
        }

        private fun resolveSafe(dir: String, href: String): String? {
            val decoded = runCatching { URLDecoder.decode(href.substringBefore('#'), "UTF-8") }.getOrNull() ?: return null
            if (decoded.isBlank() || decoded.startsWith("/") || '\\' in decoded) return null
            val parts = ArrayList<String>()
            for (p in (if (dir.isEmpty()) decoded else "$dir/$decoded").split('/')) {
                when (p) {
                    "", "." -> {}
                    ".." -> {
                        if (parts.isEmpty()) return null
                        parts.removeAt(parts.size - 1)
                    }
                    else -> parts.add(p)
                }
            }
            return parts.joinToString("/").takeIf { it.isNotEmpty() }
        }

        private fun extractIsbn(opf: Document): String? {
            val explicitIsbn13 = mutableListOf<String>()
            val implicitIsbn13 = mutableListOf<String>()
            val explicitIsbn10 = mutableListOf<String>()
            val implicitIsbn10 = mutableListOf<String>()

            for (el in byLocal(opf, "identifier")) {
                val raw = el.text().trim()
                if (raw.isEmpty()) continue

                val hasIsbnScheme = el.attributes().any { attr ->
                    attr.key.substringAfter(':').equals("scheme", ignoreCase = true) &&
                        attr.value.trim().equals("ISBN", ignoreCase = true)
                }
                val lowerRaw = raw.lowercase()
                val hasIsbnPrefix = lowerRaw.startsWith("urn:isbn:") || lowerRaw.startsWith("isbn:")
                val hasIsbnId = el.attr("id").lowercase().contains("isbn")
                val isExplicit = hasIsbnScheme || hasIsbnPrefix || hasIsbnId

                val candidateRaw = when {
                    lowerRaw.startsWith("urn:isbn:") -> raw.substring("urn:isbn:".length).trim()
                    lowerRaw.startsWith("isbn:") -> raw.substring("isbn:".length).trim()
                    else -> raw
                }

                if (!isExplicit && !IMPLICIT_ISBN_CANDIDATE_REGEX.matches(candidateRaw)) {
                    continue
                }

                val normalized = normalizeIsbn(candidateRaw) ?: continue
                if (!isExplicit && normalized.length == 13 && !normalized.startsWith("978") && !normalized.startsWith("979")) {
                    continue
                }

                when {
                    normalized.length == 13 && isExplicit -> explicitIsbn13 += normalized
                    normalized.length == 13 -> implicitIsbn13 += normalized
                    isExplicit -> explicitIsbn10 += normalized
                    else -> implicitIsbn10 += normalized
                }
            }

            return explicitIsbn13.firstOrNull()
                ?: implicitIsbn13.firstOrNull()
                ?: explicitIsbn10.firstOrNull()
                ?: implicitIsbn10.firstOrNull()
        }

        private val IMPLICIT_ISBN_CANDIDATE_REGEX = Regex("^[0-9][0-9\\s-]{8,}[0-9Xx]$")

        private fun readToc(
            entries: EpubEntrySource,
            opf: Document,
            opfDir: String,
            manifest: Map<String, Element>,
            spine: List<String>,
            precomputedAnchors: Map<String, Set<String>> = emptyMap(),
        ): Pair<List<TocEntry>, List<String>> {
            val nav = navToc(entries, opfDir, manifest.values)
            if (nav.isNotEmpty()) return repairTocAnchors(nav, entries, precomputedAnchors)
            val ncx = ncxToc(entries, opf, opfDir, manifest)
            if (ncx.isNotEmpty()) return repairTocAnchors(ncx, entries, precomputedAnchors)
            return generatedToc(entries, spine) to listOf("Índice ausente ou inutilizável; será gerado a partir da spine")
        }

        /** EPUB 3: the manifest item with properties="nav", then its <nav epub:type="toc">. */
        private fun navToc(entries: EpubEntrySource, opfDir: String, items: Collection<Element>): List<TocEntry> {
            val item = items.firstOrNull { "nav" in it.attr("properties").trim().split(Regex("\\s+")) } ?: return emptyList()
            val navPath = resolve(opfDir, item.attr("href"))
            val doc = xml(entries.readBytesOrNull(navPath) ?: return emptyList())
            val navs = byLocal(doc, "nav")
            val toc = navs.firstOrNull { "toc" in it.attr("epub:type").trim().split(Regex("\\s+")) } ?: navs.firstOrNull() ?: return emptyList()
            val list = toc.getElementsByTag("ol").firstOrNull() ?: return emptyList()
            return parseNavList(list, navPath)
        }

        private fun parseNavList(list: Element, fromPath: String): List<TocEntry> = list.children().filter { it.normalName() == "li" }.mapNotNull { li ->
            val a = li.children().firstOrNull { it.normalName() == "a" && it.hasAttr("href") }
            val nestedList = li.children().firstOrNull { it.normalName() == "ol" }
            if (a == null && nestedList == null) return@mapNotNull null
            val nested = nestedList?.let { parseNavList(it, fromPath) }.orEmpty()
            val (path, fragment) = a?.let { target(fromPath, it.attr("href")) }
                ?: ((nested.firstOrNull()?.path ?: fromPath) to null)
            val spanTitle = li.children().firstOrNull { it.normalName() == "span" }?.text()?.trim().orEmpty()
            val title = a?.text()?.trim().orEmpty().ifBlank { spanTitle }.ifBlank { nested.firstOrNull()?.title.orEmpty() }
            TocEntry(title, path, fragment, nested)
        }

        /** EPUB 2 (or EPUB 3 without nav): the NCX named by <spine toc="…">, else any NCX in the manifest. */
        private fun ncxToc(entries: EpubEntrySource, opf: Document, opfDir: String, manifest: Map<String, Element>): List<TocEntry> {
            val item = byLocal(opf, "spine").firstOrNull()?.attr("toc")?.let { manifest[it] }
                ?: manifest.values.firstOrNull { it.attr("media-type") == "application/x-dtbncx+xml" }
                ?: return emptyList()
            val ncxPath = resolve(opfDir, item.attr("href"))
            val doc = xml(entries.readBytesOrNull(ncxPath) ?: return emptyList())
            val map = byLocal(doc, "navMap").firstOrNull() ?: return emptyList()
            return byLocal(map, "navPoint").filter { it.parent()?.let { parent -> parent.tagName().substringAfter(':') } == "navMap" }
                .mapNotNull { parseNcxPoint(it, ncxPath) }
        }

        private fun parseNcxPoint(point: Element, ncxPath: String): TocEntry? {
            val src = point.children().firstOrNull { it.tagName().substringAfter(':') == "content" }?.attr("src") ?: return null
            val (path, fragment) = target(ncxPath, src)
            val children = point.children().filter { it.tagName().substringAfter(':') == "navPoint" }.mapNotNull { parseNcxPoint(it, ncxPath) }
            return TocEntry(byLocal(point, "text").firstOrNull()?.text().orEmpty(), path, fragment, children)
        }

        /** A TOC href is relative to the file that holds it; "#frag" alone points back at that file. */
        private fun target(fromPath: String, href: String): Pair<String, String?> {
            val pathPart = href.substringBefore('#')
            val fragment = href.substringAfter('#', "").takeIf { it.isNotEmpty() }?.let { URLDecoder.decode(it, "UTF-8") }
            val path = if (pathPart.isEmpty()) fromPath else resolve(fromPath.substringBeforeLast('/', ""), pathPart)
            return path to fragment
        }

        private fun collectAnchors(document: Document): Set<String> {
            var anchors: HashSet<String>? = null
            for (el in document.allElements) {
                val id = el.id()
                if (id.isNotEmpty()) {
                    (anchors ?: HashSet<String>().also { anchors = it }).add(id)
                }
                val name = el.attr("name")
                if (name.isNotEmpty()) {
                    (anchors ?: HashSet<String>().also { anchors = it }).add(name)
                }
            }
            return anchors ?: emptySet()
        }

        private fun refreshOverriddenSpineStats(
            spine: List<String>,
            overrides: Map<String, ByteArray>,
            previousRefs: Array<ByteArray?>,
            exportedBlockCountsBySpine: IntArray,
            anchorsByPath: MutableMap<String, Set<String>>,
        ) {
            for (i in spine.indices) {
                val path = spine[i]
                val currentBytes = overrides[path]
                if (currentBytes !== previousRefs[i] && currentBytes != null) {
                    val updatedDoc = xml(currentBytes)
                    val updatedBody = bodyOf(updatedDoc)
                    exportedBlockCountsBySpine[i] = if (updatedBody != null) countLeafBlocksInBody(updatedBody) else 0
                    anchorsByPath[path] = collectAnchors(updatedDoc)
                    previousRefs[i] = currentBytes
                }
            }
        }

        private fun anchorsFor(
            path: String,
            entries: EpubEntrySource,
            cache: MutableMap<String, Set<String>>,
        ): Set<String> = cache.getOrPut(path) {
            anchorParseHook?.invoke(path)
            val bytes = entries.readBytesOrNull(path) ?: return@getOrPut emptySet()
            collectAnchors(xml(bytes))
        }

        private fun repairTocAnchors(
            items: List<TocEntry>,
            entries: EpubEntrySource,
            precomputedAnchors: Map<String, Set<String>> = emptyMap(),
        ): Pair<List<TocEntry>, List<String>> {
            var repairs = 0
            val anchorCache = HashMap<String, Set<String>>(precomputedAnchors)
            fun repair(entry: TocEntry): TocEntry {
                val valid = if (entry.path !in entries) {
                    true
                } else {
                    entry.fragment?.let { fragment ->
                        fragment in anchorsFor(entry.path, entries, anchorCache)
                    } ?: true
                }
                val fixed = if (valid) {
                    entry
                } else {
                    repairs++
                    entry.copy(fragment = null)
                }
                return fixed.copy(children = fixed.children.map(::repair))
            }
            val repaired = items.map(::repair)
            val warnings = if (repairs == 0) emptyList() else listOf("$repairs link(s) do índice sem âncora foram ajustados para o início do capítulo")
            return repaired to warnings
        }

        private fun validToc(
            entry: TocEntry,
            entries: EpubEntrySource,
            anchorCache: MutableMap<String, Set<String>> = HashMap(),
        ): Boolean {
            if (entry.path !in entries) return false
            val validAnchor = entry.fragment?.let { fragment ->
                fragment in anchorsFor(entry.path, entries, anchorCache)
            } ?: true
            return validAnchor && entry.children.all { validToc(it, entries, anchorCache) }
        }

        private fun tocEntryCount(items: List<TocEntry>): Int = items.sumOf { 1 + tocEntryCount(it.children) }

        private fun countBrokenToc(items: List<TocEntry>, entries: EpubEntrySource): Int = items.sumOf { item ->
            val broken = if (item.path !in entries) 1 else 0
            broken + countBrokenToc(item.children, entries)
        }

        private fun tocBrokenCount(items: List<TocEntry>, entries: EpubEntrySource): Int = countBrokenToc(items, entries)

        private fun generatedToc(entries: EpubEntrySource, spine: List<String>): List<TocEntry> = spine.mapIndexed { index, path ->
            val doc = xml(entries.readBytes(path))
            val label = doc.allElements.firstOrNull { it.normalName() in setOf("h1", "h2", "h3", "h4", "h5", "h6") }
                ?.text()?.trim()?.takeIf { it.isNotEmpty() }
                ?: doc.title().trim().takeIf { it.isNotEmpty() }
                ?: "Capítulo ${index + 1}"
            TocEntry(label, path)
        }

        private fun writeGeneratedToc(
            book: Epub,
            entries: EpubEntrySource,
            overrides: LinkedHashMap<String, ByteArray>,
            precomputedAnchors: Map<String, Set<String>> = emptyMap(),
        ): List<String> {
            val opfPath = book.opfPath.takeIf { it in entries } ?: return emptyList()
            val opf = xml(entries.readBytes(opfPath))
            val pkg = byLocal(opf, "package").firstOrNull()
            val manifest = pkg?.let { byLocal(it, "manifest").firstOrNull() }
            val spineElement = pkg?.let { byLocal(it, "spine").firstOrNull() }
            if (pkg == null || manifest == null || spineElement == null) return emptyList()
            val opfDir = opfPath.substringBeforeLast('/', "")
            val existing = byLocal(manifest, "item")
            val isEpub3 = pkg.attr("version").startsWith("3")
            val existingNav = existing.firstOrNull { "nav" in it.attr("properties").trim().split(Regex("\\s+")) }
            val existingNcx = existing.firstOrNull { it.attr("media-type") == "application/x-dtbncx+xml" }
            val anchorCache = HashMap<String, Set<String>>(precomputedAnchors)
            val navUsable = isNavItemUsable(existingNav, entries, opfDir, anchorCache)
            val ncxUsable = isNcxItemUsable(existingNcx, entries, opf, opfDir, anchorCache)
            if (if (isEpub3) navUsable else ncxUsable) return emptyList()
            val bookTocValid = book.toc.isNotEmpty() && book.toc.all { validToc(it, entries, anchorCache) }
            val toc = when {
                isEpub3 && ncxUsable -> ncxToc(entries, opf, opfDir, existing.associateBy { it.attr("id") })
                bookTocValid -> book.toc
                else -> generatedToc(entries, book.spine)
            }
            val existingTarget = if (isEpub3) existingNav else existingNcx
            val (itemId, fileName) = allocateGeneratedTocTarget(existingTarget, isEpub3, existing, opfDir, entries)
            writeTocOverride(
                isEpub3 = isEpub3,
                existingTarget = existingTarget,
                itemId = itemId,
                fileName = fileName,
                opfDir = opfDir,
                toc = toc,
                opf = opf,
                pkg = pkg,
                manifest = manifest,
                spineElement = spineElement,
                overrides = overrides,
            )
            overrides[opfPath] = serialize(opf)
            return listOf(generatedTocWarning(isEpub3, ncxUsable, bookTocValid, book.tocWarnings))
        }

        private fun generatedTocWarning(
            isEpub3: Boolean,
            ncxUsable: Boolean,
            bookTocValid: Boolean,
            tocWarnings: List<String>,
        ): String = when {
            isEpub3 && ncxUsable -> "NAV gerado a partir do NCX existente"
            bookTocValid && tocWarnings.none { it.contains("gerado a partir da spine") } -> "Índice reparado e regravado"
            else -> "Índice gerado a partir da ordem da spine"
        }

        private fun isNavItemUsable(
            item: Element?,
            entries: EpubEntrySource,
            opfDir: String,
            anchorCache: MutableMap<String, Set<String>>,
        ): Boolean {
            if (item == null) return false
            val path = resolve(opfDir, item.attr("href"))
            if (path !in entries) return false
            val parsed = navToc(entries, opfDir, listOf(item))
            return parsed.isNotEmpty() && parsed.all { validToc(it, entries, anchorCache) }
        }

        private fun isNcxItemUsable(
            item: Element?,
            entries: EpubEntrySource,
            opf: Document,
            opfDir: String,
            anchorCache: MutableMap<String, Set<String>>,
        ): Boolean {
            if (item == null) return false
            val path = resolve(opfDir, item.attr("href"))
            if (path !in entries) return false
            val parsed = ncxToc(entries, opf, opfDir, mapOf(item.attr("id") to item))
            return parsed.isNotEmpty() && parsed.all { validToc(it, entries, anchorCache) }
        }

        @Suppress("LongParameterList")
        private fun writeTocOverride(
            isEpub3: Boolean,
            existingTarget: Element?,
            itemId: String,
            fileName: String,
            opfDir: String,
            toc: List<TocEntry>,
            opf: Document,
            pkg: Element,
            manifest: Element,
            spineElement: Element,
            overrides: LinkedHashMap<String, ByteArray>,
        ) {
            val tocPath = resolve(opfDir, fileName)
            if (isEpub3) {
                if (existingTarget == null) {
                    manifest.appendElement("item").attr("id", itemId).attr("href", fileName)
                        .attr("media-type", "application/xhtml+xml").attr("properties", "nav")
                }
                overrides[tocPath] = buildGeneratedNavBytes(toc, tocPath)
            } else {
                if (existingTarget == null) {
                    manifest.appendElement("item").attr("id", itemId).attr("href", fileName)
                        .attr("media-type", "application/x-dtbncx+xml")
                }
                if (spineElement.attr("toc").isBlank()) spineElement.attr("toc", itemId)
                overrides[tocPath] = buildGeneratedNcxBytes(toc, tocPath, opf, pkg)
            }
        }

        private fun allocateGeneratedTocTarget(
            existingTarget: Element?,
            isEpub3: Boolean,
            existing: List<Element>,
            opfDir: String,
            entries: EpubEntrySource,
        ): Pair<String, String> {
            if (existingTarget != null) {
                return existingTarget.attr("id") to existingTarget.attr("href")
            }
            var itemId = "generated-toc"
            var fileName = if (isEpub3) "nav.xhtml" else "toc.ncx"
            var suffix = 2
            while (existing.any { it.attr("id") == itemId || resolve(opfDir, it.attr("href")) == resolve(opfDir, fileName) } ||
                resolve(opfDir, fileName) in entries
            ) {
                itemId = "generated-toc-$suffix"
                val extension = if (isEpub3) "xhtml" else "ncx"
                fileName = "generated-toc-$suffix.$extension"
                suffix++
            }
            return itemId to fileName
        }

        private fun buildGeneratedNavBytes(toc: List<TocEntry>, tocPath: String): ByteArray = buildString {
            append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>Sumário</title></head><body><nav epub:type=\"toc\" id=\"toc\"><h1>Sumário</h1><ol>")
            toc.forEach { entry -> appendNavEntry(entry, tocPath.substringBeforeLast('/', ""), this) }
            append("</ol></nav></body></html>")
        }.toByteArray(Charsets.UTF_8)

        private fun buildGeneratedNcxBytes(toc: List<TocEntry>, tocPath: String, opf: Document, pkg: Element): ByteArray {
            val uniqueId = pkg.attr("unique-identifier").takeIf { it.isNotBlank() }
            val uid = byLocal(opf, "identifier").firstOrNull { it.attr("id") == uniqueId }
                ?: byLocal(opf, "identifier").firstOrNull()
            return buildString {
                append("<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\"><head>")
                uid?.text()?.trim()?.takeIf { it.isNotEmpty() }?.let { append("<meta name=\"dtb:uid\" content=\"").append(escapeXml(it)).append("\"/>") }
                append("</head><docTitle><text>Sumário</text></docTitle><navMap>")
                var order = 0
                toc.forEachIndexed { index, entry ->
                    appendNcxEntry(entry, tocPath.substringBeforeLast('/', ""), "generated-${index + 1}", { ++order }, this)
                }
                append("</navMap></ncx>")
            }.toByteArray(Charsets.UTF_8)
        }

        private fun relativePath(fromDir: String, target: String): String {
            val from = if (fromDir.isEmpty()) emptyList() else fromDir.split('/')
            val to = target.split('/')
            var common = 0
            while (common < from.size && common < to.size && from[common] == to[common]) common++
            return (List(from.size - common) { ".." } + to.drop(common)).joinToString("/")
        }

        private fun appendNavEntry(entry: TocEntry, navDir: String, builder: StringBuilder) {
            val href = relativePath(navDir, entry.path) + (entry.fragment?.let { "#${encodeFragment(it)}" } ?: "")
            builder.append("<li><a href=\"").append(escapeXml(href)).append("\">").append(escapeXml(entry.title)).append("</a>")
            if (entry.children.isNotEmpty()) {
                builder.append("<ol>")
                entry.children.forEach { child -> appendNavEntry(child, navDir, builder) }
                builder.append("</ol>")
            }
            builder.append("</li>")
        }

        private fun appendNcxEntry(entry: TocEntry, ncxDir: String, id: String, nextOrder: () -> Int, builder: StringBuilder) {
            val order = nextOrder()
            val href = relativePath(ncxDir, entry.path) + (entry.fragment?.let { "#${encodeFragment(it)}" } ?: "")
            builder.append("<navPoint id=\"").append(id).append("\" playOrder=\"").append(order)
                .append("\"><navLabel><text>").append(escapeXml(entry.title)).append("</text></navLabel><content src=\"")
                .append(escapeXml(href)).append("\"/>")
            entry.children.forEachIndexed { childIndex, child ->
                appendNcxEntry(child, ncxDir, "$id-${childIndex + 1}", nextOrder, builder)
            }
            builder.append("</navPoint>")
        }

        private fun encodeFragment(value: String): String = value.replace(" ", "%20")

        private fun escapeXml(value: String): String = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        private fun translatableMetadataElements(opf: Document): List<Element> {
            val metadata = byLocal(opf, "metadata").firstOrNull() ?: return emptyList()
            return metadata.allElements.filter { el ->
                val local = el.tagName().substringAfter(':')
                (local == "title" || local == "description") && el.text().isNotBlank()
            }
        }

        private fun navTocEntryPathAndDoc(
            entries: EpubEntrySource,
            opfDir: String,
            items: Collection<Element>,
        ): Pair<String, Document>? {
            val item = items.firstOrNull { "nav" in it.attr("properties").trim().split(Regex("\\s+")) } ?: return null
            val navPath = resolve(opfDir, item.attr("href"))
            val bytes = entries.readBytesOrNull(navPath) ?: return null
            return navPath to xml(bytes)
        }

        private fun collectNavLabelElementsFromDoc(doc: Document): List<Element> {
            val navs = byLocal(doc, "nav")
            val toc = navs.firstOrNull { "toc" in it.attr("epub:type").trim().split(Regex("\\s+")) }
                ?: navs.firstOrNull()
                ?: return emptyList()
            val list = toc.getElementsByTag("ol").firstOrNull() ?: return emptyList()
            val out = ArrayList<Element>()
            collectNavLabelElements(list, out)
            return out
        }

        private fun collectNavLabelElements(list: Element, out: MutableList<Element>) {
            for (li in list.children()) {
                if (li.normalName() != "li") continue
                val a = li.children().firstOrNull { it.normalName() == "a" && it.hasAttr("href") }
                val span = li.children().firstOrNull { it.normalName() == "span" }
                val nestedList = li.children().firstOrNull { it.normalName() == "ol" }
                if (a == null && nestedList == null) continue
                val labelEl = when {
                    a != null && a.text().isNotBlank() -> a
                    span != null && span.text().isNotBlank() -> span
                    else -> null
                }
                if (labelEl != null) {
                    out.add(labelEl)
                }
                if (nestedList != null) {
                    collectNavLabelElements(nestedList, out)
                }
            }
        }

        private fun ncxEntryPathAndDoc(
            entries: EpubEntrySource,
            opf: Document,
            opfDir: String,
            manifest: Map<String, Element>,
        ): Pair<String, Document>? {
            val item = byLocal(opf, "spine").firstOrNull()?.attr("toc")?.let { manifest[it] }
                ?: manifest.values.firstOrNull { it.attr("media-type") == "application/x-dtbncx+xml" }
                ?: return null
            val ncxPath = resolve(opfDir, item.attr("href"))
            val bytes = entries.readBytesOrNull(ncxPath) ?: return null
            return ncxPath to xml(bytes)
        }

        private fun collectNcxLabelElementsFromDoc(doc: Document): List<Element> {
            val map = byLocal(doc, "navMap").firstOrNull() ?: return emptyList()
            val out = ArrayList<Element>()
            collectNcxLabelElements(map, out)
            return out
        }

        private fun collectNcxLabelElements(parent: Element, out: MutableList<Element>) {
            for (child in parent.children()) {
                if (child.tagName().substringAfter(':') != "navPoint") continue
                val navLabel = child.children().firstOrNull { it.tagName().substringAfter(':') == "navLabel" }
                val textEl = navLabel?.children()?.firstOrNull { it.tagName().substringAfter(':') == "text" }
                if (textEl != null && textEl.text().isNotBlank()) {
                    out.add(textEl)
                }
                collectNcxLabelElements(child, out)
            }
        }

        private fun extractPrimaryTocLabelElements(
            entries: EpubEntrySource,
            opf: Document,
            opfDir: String,
            manifest: Map<String, Element>,
        ): List<Element> {
            navTocEntryPathAndDoc(entries, opfDir, manifest.values)?.let { (_, doc) ->
                val navLabels = collectNavLabelElementsFromDoc(doc)
                if (navLabels.isNotEmpty()) return navLabels
            }
            ncxEntryPathAndDoc(entries, opf, opfDir, manifest)?.let { (_, doc) ->
                val ncxLabels = collectNcxLabelElementsFromDoc(doc)
                if (ncxLabels.isNotEmpty()) return ncxLabels
            }
            return emptyList()
        }

        private fun cleanPlainText(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return ""
            return if ('<' in trimmed && '>' in trimmed) {
                Jsoup.parseBodyFragment(trimmed).text().trim().ifEmpty { trimmed }
            } else {
                trimmed
            }
        }

        private fun formatLocalizedLabel(
            original: String,
            translated: String,
            mode: EpubExportMode,
        ): String {
            val cleaned = cleanPlainText(translated)
            if (cleaned.isEmpty()) return original
            return when (mode) {
                EpubExportMode.MONOLINGUAL -> cleaned
                EpubExportMode.BILINGUAL -> {
                    val origTrimmed = original.trim()
                    if (origTrimmed.isEmpty() || cleaned.equals(origTrimmed, ignoreCase = true)) {
                        cleaned
                    } else {
                        "$origTrimmed — $cleaned"
                    }
                }
            }
        }

        private fun rewriteExistingTocLabels(
            book: Epub,
            entries: EpubEntrySource,
            originalEntries: EpubEntrySource,
            overrides: LinkedHashMap<String, ByteArray>,
            mode: EpubExportMode,
            replaceTocByIndex: (Int) -> String?,
        ) {
            val opfBytes = entries.readBytesOrNull(book.opfPath) ?: return
            val opf = xml(opfBytes)
            val opfDir = book.opfPath.substringBeforeLast('/', "")
            val manifest = byLocal(opf, "item").associateBy { it.attr("id") }

            val navEntry = navTocEntryPathAndDoc(entries, opfDir, manifest.values)
            val navLabels = navEntry?.let { collectNavLabelElementsFromDoc(it.second) }.orEmpty()

            if (navEntry != null && navLabels.isNotEmpty()) {
                val navWasInOverrides = navEntry.first in overrides
                val originalNavLabels = if (navWasInOverrides) {
                    navTocEntryPathAndDoc(originalEntries, opfDir, manifest.values)
                        ?.let { collectNavLabelElementsFromDoc(it.second) }
                        .orEmpty()
                } else {
                    emptyList()
                }
                var navChanged = false
                val translatedByOriginal = LinkedHashMap<String, String>()
                navLabels.forEachIndexed { idx, el ->
                    val replacement = replaceTocByIndex(idx)?.takeIf { it.isNotBlank() } ?: return@forEachIndexed
                    val currentText = el.text().trim()
                    val original = originalNavLabels.getOrNull(idx)?.text()?.trim()?.takeIf { it.isNotEmpty() } ?: currentText
                    val formatted = formatLocalizedLabel(original, replacement, mode)
                    if (formatted != currentText) {
                        el.text(formatted)
                        navChanged = true
                    }
                    if (mode == EpubExportMode.BILINGUAL && navWasInOverrides) {
                        val liParent = el.parent()?.takeIf { it.normalName() == "li" }
                        if (liParent != null && stripInlineBilingualSiblings(liParent)) {
                            navChanged = true
                        }
                    }
                    translatedByOriginal.putIfAbsent(original, formatted)
                }
                if (navChanged) {
                    overrides[navEntry.first] = serialize(navEntry.second)
                }
                if (navChanged || translatedByOriginal.isNotEmpty()) {
                    // If an EPUB 3 book also ships a legacy NCX alongside nav.xhtml, keep its labels in sync.
                    val ncxEntry = ncxEntryPathAndDoc(entries, opf, opfDir, manifest)
                    if (ncxEntry != null) {
                        val ncxLabels = collectNcxLabelElementsFromDoc(ncxEntry.second)
                        var ncxChanged = false
                        ncxLabels.forEachIndexed { idx, el ->
                            val original = el.text().trim()
                            val formatted = if (ncxLabels.size == navLabels.size) {
                                replaceTocByIndex(idx)?.takeIf { it.isNotBlank() }?.let {
                                    formatLocalizedLabel(original, it, mode)
                                }
                            } else {
                                translatedByOriginal[original]
                            }
                            if (formatted != null && formatted != original) {
                                el.text(formatted)
                                ncxChanged = true
                            }
                        }
                        if (ncxChanged) {
                            overrides[ncxEntry.first] = serialize(ncxEntry.second)
                        }
                    }
                }
                return
            }

            val ncxEntry = ncxEntryPathAndDoc(entries, opf, opfDir, manifest) ?: return
            val ncxLabels = collectNcxLabelElementsFromDoc(ncxEntry.second)
            if (ncxLabels.isEmpty()) return
            var ncxChanged = false
            ncxLabels.forEachIndexed { idx, el ->
                val replacement = replaceTocByIndex(idx)?.takeIf { it.isNotBlank() } ?: return@forEachIndexed
                val original = el.text().trim()
                val formatted = formatLocalizedLabel(original, replacement, mode)
                if (formatted != original) {
                    el.text(formatted)
                    ncxChanged = true
                }
            }
            if (ncxChanged) {
                overrides[ncxEntry.first] = serialize(ncxEntry.second)
            }
        }

        private fun stripInlineBilingualSiblings(li: Element): Boolean {
            var removed = false
            val bilingualSpans = li.children().filter { child ->
                child.normalName() == "span" && child.hasClass(BILINGUAL_CLASS)
            }
            for (span in bilingualSpans) {
                val prevEl = span.previousElementSibling()
                if (prevEl != null && prevEl.normalName() == "br") {
                    prevEl.remove()
                }
                span.remove()
                removed = true
            }
            return removed
        }

        private fun rewriteOpfMetadata(
            book: Epub,
            entries: EpubEntrySource,
            overrides: LinkedHashMap<String, ByteArray>,
            mode: EpubExportMode,
            replaceMetadataByIndex: (Int) -> String?,
        ) {
            val opfPath = book.opfPath.takeIf { it in entries } ?: return
            val opf = xml(entries.readBytes(opfPath))
            val pkg = byLocal(opf, "package").firstOrNull() ?: return
            val metadata = byLocal(pkg, "metadata").firstOrNull() ?: return

            var changed = false
            val metadataElements = translatableMetadataElements(opf)
            metadataElements.forEachIndexed { idx, el ->
                val replacement = replaceMetadataByIndex(idx)?.takeIf { it.isNotBlank() } ?: return@forEachIndexed
                val original = el.text().trim()
                val formatted = formatLocalizedLabel(original, replacement, mode)
                if (formatted != original) {
                    el.text(formatted)
                    changed = true
                }
            }

            val existingLanguages = byLocal(metadata, "language")
            val dcNamespaceDeclaredOnAncestor = pkg.hasAttr("xmlns:dc") || metadata.hasAttr("xmlns:dc")
            when (mode) {
                EpubExportMode.MONOLINGUAL -> {
                    if (existingLanguages.isEmpty()) {
                        val langEl = Element(Tag.valueOf("dc:language", ParseSettings.preserveCase), "").text(BILINGUAL_LANG)
                        if (!dcNamespaceDeclaredOnAncestor) {
                            langEl.attr("xmlns:dc", "http://purl.org/dc/elements/1.1/")
                        }
                        metadata.appendChild(langEl)
                        changed = true
                    } else {
                        val primary = existingLanguages.first()
                        if (primary.text().trim() != BILINGUAL_LANG) {
                            primary.text(BILINGUAL_LANG)
                            changed = true
                        }
                        if (existingLanguages.size > 1) {
                            for (extra in existingLanguages.drop(1)) {
                                extra.remove()
                            }
                            changed = true
                        }
                    }
                }
                EpubExportMode.BILINGUAL -> {
                    val alreadyHasPtBr = existingLanguages.any { it.text().trim().equals(BILINGUAL_LANG, ignoreCase = true) }
                    if (!alreadyHasPtBr) {
                        val tagName = existingLanguages.firstOrNull()?.tagName() ?: "dc:language"
                        val langEl = Element(Tag.valueOf(tagName, ParseSettings.preserveCase), "").text(BILINGUAL_LANG)
                        if (tagName.startsWith("dc:") && !dcNamespaceDeclaredOnAncestor) {
                            val ns = existingLanguages.firstOrNull()?.attr("xmlns:dc")?.takeIf { it.isNotBlank() }
                                ?: "http://purl.org/dc/elements/1.1/"
                            langEl.attr("xmlns:dc", ns)
                        }
                        metadata.appendChild(langEl)
                        changed = true
                    }
                }
            }

            if (changed) {
                overrides[opfPath] = serialize(opf)
            }
        }

        private fun readZip(input: InputStream): LinkedHashMap<String, ByteArray> {
            val entries = LinkedHashMap<String, ByteArray>()
            var total = 0L
            // shortcut: ZipInputStream rejects STORED entries with a data descriptor; switch to ZipFile on the app's private copy if a real book hits it.
            ZipInputStream(input).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.isDirectory) continue
                    val name = e.name
                    if (name.startsWith("/") || '\\' in name || name.split('/').any { it == ".." }) throw EpubException("Caminho inseguro no ZIP: $name")
                    if (entries.size >= MAX_ENTRIES) throw EpubException("ZIP com entradas demais")
                    val buf = ByteArrayOutputStream()
                    val chunk = ByteArray(STREAM_BUFFER_BYTES)
                    while (true) {
                        val n = zip.read(chunk)
                        if (n < 0) break
                        total += n
                        if (total > MAX_TOTAL_BYTES) throw EpubException("Conteúdo descompactado grande demais (possível ZIP bomb)")
                        buf.write(chunk, 0, n)
                    }
                    entries[name] = buf.toByteArray()
                }
            }
            return entries
        }

        private fun checkDrm(entries: EpubEntrySource) {
            if ("META-INF/rights.xml" in entries) throw DrmProtected("Livro protegido por DRM (Adobe ADEPT)")
            if ("META-INF/sinf.xml" in entries) throw DrmProtected("Livro protegido por DRM (Apple FairPlay)")
            val enc = entries.readBytesOrNull("META-INF/encryption.xml") ?: return
            val algorithms = byLocal(xml(enc), "EncryptionMethod").map { it.attr("Algorithm") }
            if (algorithms.any { it !in FONT_OBFUSCATION }) throw DrmProtected("Livro com conteúdo criptografado (DRM)")
        }

        private fun xml(bytes: ByteArray) = Jsoup.parse(String(bytes, Charsets.UTF_8), "", Parser.xmlParser())

        // OPF/container tags may carry a namespace prefix (opf:item, dc:title), so match on the local name.
        private fun byLocal(doc: Element, local: String) = doc.allElements.filter { it.tagName().substringAfter(':') == local }

        private fun bodyOf(doc: Document): Element? = firstElementByLocalName(doc, "body")

        private fun headOf(doc: Document): Element? = firstElementByLocalName(doc, "head")

        private fun firstElementByLocalName(doc: Document, localName: String): Element? {
            val stack = ArrayDeque<Element>()
            stack.addLast(doc)
            while (stack.isNotEmpty()) {
                val el = stack.removeLast()
                if (el.normalName().substringAfter(':') == localName) return el
                for (i in el.childNodeSize() - 1 downTo 0) {
                    val child = el.childNode(i)
                    if (child is Element) stack.addLast(child)
                }
            }
            return null
        }

        private fun applyBilingualSiblings(
            affectedParents: LinkedHashSet<Element>,
            siblingsByOriginal: IdentityHashMap<Node, Element>,
            placement: BilingualPlacement,
        ) {
            for (parent in affectedParents) {
                val originalChildren = ArrayList(parent.childNodes())
                for (idx in originalChildren.lastIndex downTo 0) {
                    originalChildren[idx].remove()
                }
                for (child in originalChildren) {
                    val sibling = if (child is Element) siblingsByOriginal[child] else null
                    if (sibling == null) {
                        parent.appendChild(child)
                        continue
                    }
                    when (placement) {
                        BilingualPlacement.ABOVE -> {
                            parent.appendChild(sibling)
                            parent.appendChild(child)
                        }
                        BilingualPlacement.BELOW -> {
                            parent.appendChild(child)
                            parent.appendChild(sibling)
                        }
                        BilingualPlacement.RIGHT,
                        BilingualPlacement.LEFT,
                        -> {
                            parent.appendChild(createSideBySideTable(child as Element, sibling, placement))
                        }
                    }
                }
            }
        }

        private fun createSideBySideTable(
            original: Element,
            translated: Element,
            placement: BilingualPlacement,
        ): Element {
            val table = Element(TABLE_TAG, "").attr("class", BILINGUAL_TABLE_CLASS)
            val row = Element(TR_TAG, "")
            val leftCell = Element(TD_TAG, "").attr("class", BILINGUAL_COL_CLASS)
            val gapCell = Element(TD_TAG, "").attr("class", BILINGUAL_GAP_CLASS)
            val rightCell = Element(TD_TAG, "").attr("class", BILINGUAL_COL_CLASS)
            if (placement == BilingualPlacement.LEFT) {
                leftCell.appendChild(translated)
                rightCell.appendChild(original)
            } else {
                leftCell.appendChild(original)
                rightCell.appendChild(translated)
            }
            row.appendChild(leftCell)
            row.appendChild(gapCell)
            row.appendChild(rightCell)
            table.appendChild(row)
            return table
        }

        private fun applyBilingualLang(el: Element, isEpub2: Boolean) {
            if (isEpub2) {
                el.attr("xml:lang", BILINGUAL_LANG)
            } else {
                el.attr("lang", BILINGUAL_LANG)
            }
        }

        private fun injectBilingualStyle(doc: Document, style: BilingualStyleConfig) {
            val head = headOf(doc) ?: firstElementByLocalName(doc, "html")?.prependElement("head") ?: return
            val alreadyInjected = head.children().any { child ->
                child.normalName().substringAfter(':') == "style" &&
                    (child.text().contains(BILINGUAL_CLASS) || child.data().contains(BILINGUAL_CLASS))
            }
            if (!alreadyInjected) {
                head.appendElement("style")
                    .attr("type", "text/css")
                    .text(BilingualStyleCss.buildCss(style))
            }
        }

        private fun resolve(dir: String, href: String): String {
            val path = URLDecoder.decode(href.substringBefore('#'), "UTF-8")
            val parts = ArrayList<String>()
            for (p in (if (dir.isEmpty()) path else "$dir/$path").split('/')) {
                when (p) {
                    "", "." -> {}
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts.add(p)
                }
            }
            return parts.joinToString("/")
        }

        private fun setHtmlOrPlainText(el: Element, html: String) {
            var hasMarkup = false
            for (i in 0 until html.length) {
                val ch = html[i]
                if (ch == '<' || ch == '&' || ch == '\r') {
                    hasMarkup = true
                    break
                }
            }
            if (hasMarkup) {
                el.html(html)
            } else {
                el.text(html)
            }
        }

        private fun countLeafBlocksInBody(body: Element): Int {
            var count = 0
            forEachLeafBlock(body) { _, _ -> count++ }
            return count
        }

        private fun countLeafBlocks(root: Element): Int {
            if (root.normalName() in BLOCK_TAGS && !containsDescendantBlockTag(root)) {
                return if (hasNonBlankText(root)) 1 else 0
            }
            var count = 0
            forEachLeafBlock(root) { _, _ -> count++ }
            return count
        }

        private fun containsDescendantBlockTag(el: Element, depthRemaining: Int = 64): Boolean {
            if (depthRemaining <= 0) return true
            val count = el.childNodeSize()
            for (i in 0 until count) {
                val node = el.childNode(i)
                if (node is Element) {
                    if (node.normalName() in BLOCK_TAGS || containsDescendantBlockTag(node, depthRemaining - 1)) {
                        return true
                    }
                }
            }
            return false
        }

        private fun hasNonBlankText(el: Element, depthRemaining: Int = 64): Boolean {
            if (depthRemaining <= 0) return el.text().isNotBlank()
            val count = el.childNodeSize()
            for (i in 0 until count) {
                when (val node = el.childNode(i)) {
                    is TextNode -> {
                        val raw = node.wholeText
                        for (j in 0 until raw.length) {
                            if (!raw[j].isWhitespace()) return true
                        }
                    }
                    is Element -> {
                        if (hasNonBlankText(node, depthRemaining - 1)) return true
                    }
                }
            }
            return false
        }

        /**
         * Single-pass iterative post-order DFS over [body] collecting leaf [BLOCK_TAGS] elements
         * in exact document order while calling `el.text()` once per candidate leaf block.
         */
        private fun forEachLeafBlock(body: Element, onLeaf: (Element, String) -> Unit) {
            val nodeStack = ArrayList<Element>(64)
            var childIdxStack = IntArray(64)
            var hasBlockDescStack = BooleanArray(64)

            nodeStack.add(body)
            childIdxStack[0] = 0
            hasBlockDescStack[0] = false
            var depth = 0

            while (depth >= 0) {
                val el = nodeStack[depth]
                var childIdx = childIdxStack[depth]
                val nodeCount = el.childNodeSize()
                var pushedChild = false
                while (childIdx < nodeCount) {
                    val node = el.childNode(childIdx++)
                    if (node is Element) {
                        childIdxStack[depth] = childIdx
                        val nextDepth = depth + 1
                        if (nextDepth == childIdxStack.size) {
                            childIdxStack = childIdxStack.copyOf(childIdxStack.size * 2)
                            hasBlockDescStack = hasBlockDescStack.copyOf(hasBlockDescStack.size * 2)
                        }
                        if (nextDepth < nodeStack.size) {
                            nodeStack[nextDepth] = node
                        } else {
                            nodeStack.add(node)
                        }
                        childIdxStack[nextDepth] = 0
                        hasBlockDescStack[nextDepth] = false
                        depth = nextDepth
                        pushedChild = true
                        break
                    }
                }
                if (pushedChild) continue

                val hasBlockDesc = hasBlockDescStack[depth]
                val isBlockTag = el.normalName() in BLOCK_TAGS
                if (isBlockTag && !hasBlockDesc) {
                    val text = el.text()
                    if (text.isNotBlank()) {
                        onLeaf(el, text)
                    }
                }
                val containsBlock = isBlockTag || hasBlockDesc
                depth--
                if (depth >= 0 && containsBlock) {
                    hasBlockDescStack[depth] = true
                }
            }
        }

        private fun blocksOf(
            spineIndex: Int,
            doc: Document,
            evaluator: ContentFilterEvaluator? = null,
            onExcluded: ((Element, String) -> Unit)? = null,
        ): List<Pair<Block, Element>> {
            val body = bodyOf(doc) ?: return emptyList()
            val result = ArrayList<Pair<Block, Element>>()
            var index = 0
            forEachLeafBlock(body) { el, text ->
                val blockIdx = index++
                if (evaluator != null && evaluator.shouldExclude(el, text)) {
                    onExcluded?.invoke(el, text)
                } else {
                    result.add(Block(spineIndex, blockIdx, el.html(), text) to el)
                }
            }
            return result
        }

        private fun serialize(doc: Document): ByteArray {
            doc.outputSettings().prettyPrint(false).syntax(Document.OutputSettings.Syntax.xml).charset(Charsets.UTF_8)
            return doc.outerHtml().toByteArray(Charsets.UTF_8)
        }

        private fun writeStreaming(
            archive: EpubEntrySource,
            overrides: Map<String, ByteArray>,
            output: OutputStream,
        ) {
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            var totalWritten = 0L
            ZipOutputStream(output).use { zip ->
                // OCF: "mimetype" must be the first entry and stored uncompressed.
                val mimetypeData = overrides["mimetype"] ?: archive.readBytesOrNull("mimetype")
                mimetypeData?.let { data ->
                    totalWritten += data.size
                    if (totalWritten > MAX_TOTAL_BYTES) {
                        throw EpubException("Conteúdo descompactado grande demais (possível ZIP bomb)")
                    }
                    val e = ZipEntry("mimetype").apply {
                        method = ZipEntry.STORED
                        size = data.size.toLong()
                        compressedSize = data.size.toLong()
                        crc = CRC32().apply { update(data) }.value
                    }
                    zip.putNextEntry(e)
                    zip.write(data)
                    zip.closeEntry()
                }

                val written = HashSet<String>()
                written.add("mimetype")

                for (name in archive.entryNames) {
                    if (!written.add(name)) continue
                    val overrideBytes = overrides[name]
                    if (overrideBytes != null) {
                        zip.putNextEntry(ZipEntry(name))
                        totalWritten += overrideBytes.size
                        if (totalWritten > MAX_TOTAL_BYTES) {
                            throw EpubException("Conteúdo descompactado grande demais (possível ZIP bomb)")
                        }
                        zip.write(overrideBytes)
                    } else {
                        val entry = buildUnmodifiedZipEntry(name, archive.entryZipMetadata(name))
                        zip.putNextEntry(entry)
                        archive.openStream(name).use { input ->
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                totalWritten += n
                                if (totalWritten > MAX_TOTAL_BYTES) {
                                    throw EpubException("Conteúdo descompactado grande demais (possível ZIP bomb)")
                                }
                                zip.write(buffer, 0, n)
                            }
                        }
                    }
                    zip.closeEntry()
                }

                for ((name, data) in overrides) {
                    if (!written.add(name)) continue
                    totalWritten += data.size
                    if (totalWritten > MAX_TOTAL_BYTES) {
                        throw EpubException("Conteúdo descompactado grande demais (possível ZIP bomb)")
                    }
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(data)
                    zip.closeEntry()
                }
            }
        }

        private fun buildUnmodifiedZipEntry(name: String, metadata: EntryZipMetadata?): ZipEntry {
            if (metadata == null || metadata.size < 0L || metadata.crc < 0L) return ZipEntry(name)
            val shouldStore = EpubZipCompressionPolicy.shouldStoreUncompressed(name) || metadata.method == ZipEntry.STORED
            return if (shouldStore) {
                ZipEntry(name).apply {
                    method = ZipEntry.STORED
                    size = metadata.size
                    compressedSize = metadata.size
                    crc = metadata.crc
                }
            } else {
                ZipEntry(name)
            }
        }

        fun sha256(text: String): String {
            sha256Hook?.invoke()
            return MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        }
    }
}
