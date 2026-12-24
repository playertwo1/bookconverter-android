package io.github.playertwo1.bookconverter.core.translate

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.epub.Epub
import io.github.playertwo1.bookconverter.core.provider.ProviderClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

enum class MemoryCategory { TERM, CHARACTER, PAIR }

data class MemoryProposal(
    val category: MemoryCategory,
    val source: String,
    val target: String,
    val notes: String? = null,
    val excerpt: String,
    val sourceBookTitle: String,
    val conflictWarning: String? = null,
)

enum class ExtractionStatus {
    /** At least one chunk analysed with proposals and none failed. */
    SUCCESS,

    /** Every chunk analysed successfully, but no terms were found. */
    EMPTY,

    /** Some chunks failed or returned invalid output; valid proposals are kept. */
    PARTIAL,

    /** No chunk produced a valid analysis. */
    FAILED,

    /** The EPUB could not be read. */
    UNREADABLE,

    /** The EPUB was read but has no text to analyse. */
    NO_TEXT,
}

data class ExtractionResult(
    val proposals: List<MemoryProposal>,
    val inputTokens: Long,
    val outputTokens: Long,
    /** Chunks attempted so far (successful or not). */
    val chunksScanned: Int,
    val chunksTotal: Int = chunksScanned,
    val chunksSucceeded: Int = 0,
    val chunksFailed: Int = 0,
    val status: ExtractionStatus = ExtractionStatus.SUCCESS,
)

object SeriesMemoryExtractor {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    val SYSTEM_PROMPT = """
    You are an expert literary translator and editor extracting series memory for a book series.
    Analyze the provided text excerpt from the book and extract key terms, character names, and style/dialogue examples that should remain consistent across the series.

    Categories:
    1. "TERM": Fictional or world-building terms, special places, organizations, spells, weapons, titles, or concepts.
    2. "CHARACTER": Character names, honorifics, titles, or nicknames.
    3. "PAIR": Distinctive expressions, catchphrases, recurring idioms, or stylistic dialogue pairs.

    For each item, specify:
    - "category": "TERM", "CHARACTER", or "PAIR"
    - "source": Original term, name, or expression as written in the text.
    - "target": Brazilian Portuguese (pt-BR) translation, transliteration, or maintained proper name.
    - "notes": Brief context, explanation, role, or gender (optional).
    - "excerpt": Short exact sentence or phrase from the text where the term appears.

    Return ONLY a valid JSON array of objects with keys "category", "source", "target", "notes", and "excerpt".
    If no relevant items are found, return an empty array [].
    Do NOT include markdown formatting or commentary outside the JSON array.
    """.trimIndent()

    const val DEFAULT_MAX_CONCURRENCY = 4

    private data class SampleOutcome(
        val inputTokens: Long = 0L,
        val outputTokens: Long = 0L,
        val proposals: List<MemoryProposal>? = null,
    )

    suspend fun extractFromEpub(
        epubFile: File,
        sourceBookTitle: String,
        client: ProviderClient,
        model: String,
        effort: String? = null,
        existingTerms: List<GlossaryTerm> = emptyList(),
        maxSamples: Int = 4,
        maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): ExtractionResult = withContext(Dispatchers.IO) {
        val samples = try {
            Epub.open(epubFile).use { epub ->
                sampleEpub(epub, maxSamples = maxSamples, maxCharsPerSample = MAX_CHARS_PER_SAMPLE)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return@withContext ExtractionResult(emptyList(), 0L, 0L, 0, status = ExtractionStatus.UNREADABLE)
        }

        if (samples.isEmpty()) {
            return@withContext ExtractionResult(emptyList(), 0L, 0L, 0, status = ExtractionStatus.NO_TEXT)
        }

        val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
        val progressMutex = Mutex()
        var chunksScanned = 0

        val outcomes = coroutineScope {
            samples.map { sampleText ->
                async {
                    semaphore.withPermit {
                        ensureActive()
                        val userPrompt = """
              Livro: "$sourceBookTitle"

              Trecho do livro para análise:
              $sampleText

              Retorne o array JSON com os termos extraídos.
                        """.trimIndent()

                        val translation = try {
                            client.translate(
                                model = model,
                                system = SYSTEM_PROMPT,
                                text = userPrompt,
                                effort = effort,
                            )
                        } catch (e: CancellationException) {
                            this@coroutineScope.cancel(e)
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        ensureActive()

                        val outcome = if (translation == null) {
                            SampleOutcome()
                        } else {
                            val parsed = parseProposalsOrNull(translation.text, sourceBookTitle, sampleText)
                            SampleOutcome(
                                inputTokens = translation.inputTokens ?: 0L,
                                outputTokens = translation.outputTokens ?: 0L,
                                proposals = parsed,
                            )
                        }

                        progressMutex.withLock {
                            ensureActive()
                            chunksScanned++
                            onProgress(chunksScanned, samples.size)
                        }

                        outcome
                    }
                }
            }.awaitAll()
        }

        var totalInputTokens = 0L
        var totalOutputTokens = 0L
        var succeeded = 0
        var failed = 0
        val rawProposals = mutableListOf<MemoryProposal>()

        for (outcome in outcomes) {
            totalInputTokens += outcome.inputTokens
            totalOutputTokens += outcome.outputTokens
            if (outcome.proposals == null) {
                failed++
            } else {
                succeeded++
                rawProposals.addAll(outcome.proposals)
            }
        }

        val finalized = applyConflictWarnings(rawProposals, existingTerms)
        val status = when {
            succeeded == 0 -> ExtractionStatus.FAILED
            failed > 0 -> ExtractionStatus.PARTIAL
            finalized.isEmpty() -> ExtractionStatus.EMPTY
            else -> ExtractionStatus.SUCCESS
        }
        ExtractionResult(
            proposals = finalized,
            inputTokens = totalInputTokens,
            outputTokens = totalOutputTokens,
            chunksScanned = chunksScanned,
            chunksTotal = samples.size,
            chunksSucceeded = succeeded,
            chunksFailed = failed,
            status = status,
        )
    }

    const val MAX_CHARS_PER_SAMPLE = 3000

    /** Each returned sample is at most [maxCharsPerSample] chars, separators included. */
    internal fun sampleBlocks(
        blocks: List<Block>,
        maxSamples: Int = 4,
        maxCharsPerSample: Int = MAX_CHARS_PER_SAMPLE,
    ): List<String> = sampleTexts(
        texts = blocks.map { it.text },
        maxSamples = maxSamples,
        maxCharsPerSample = maxCharsPerSample,
    )

    internal fun sampleTexts(
        texts: List<String>,
        maxSamples: Int = 4,
        maxCharsPerSample: Int = MAX_CHARS_PER_SAMPLE,
    ): List<String> {
        if (texts.isEmpty() || maxSamples <= 0 || maxCharsPerSample <= 0) return emptyList()

        val totalChars = texts.sumOf { it.length }
        if (totalChars <= maxCharsPerSample) {
            val joined = texts.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(SEPARATOR)
            if (joined.length <= maxCharsPerSample) {
                return if (joined.isNotEmpty()) listOf(joined) else emptyList()
            }
        }

        val sampleCount = minOf(maxSamples, texts.size)
        val step = texts.size.toDouble() / sampleCount
        val samples = mutableListOf<String>()

        for (i in 0 until sampleCount) {
            val startIndex = (i * step).toInt()
            val endIndex = if (i + 1 < sampleCount) ((i + 1) * step).toInt() else texts.size
            val sample = buildSample(texts, startIndex, endIndex, maxCharsPerSample)
            if (sample.isNotEmpty()) {
                samples.add(sample)
            }
        }
        return samples
    }

    internal fun sampleEpub(
        epub: Epub,
        maxSamples: Int = 4,
        maxCharsPerSample: Int = MAX_CHARS_PER_SAMPLE,
    ): List<String> {
        if (maxSamples <= 0 || maxCharsPerSample <= 0 || epub.spine.isEmpty()) return emptyList()

        if (epub.spine.size <= maxSamples) {
            val texts = ArrayList<String>()
            for (spineIndex in epub.spine.indices) {
                texts.addAll(epub.spineTextBlocks(spineIndex))
            }
            return sampleTexts(texts, maxSamples = maxSamples, maxCharsPerSample = maxCharsPerSample)
        }

        val step = epub.spine.size.toDouble() / maxSamples
        val samples = mutableListOf<String>()

        for (i in 0 until maxSamples) {
            val startIndex = (i * step).toInt()
            val endIndex = if (i + 1 < maxSamples) ((i + 1) * step).toInt() else epub.spine.size
            for (spineIndex in startIndex until endIndex) {
                val texts = epub.spineTextBlocks(spineIndex)
                val sample = buildSample(texts, maxCharsPerSample = maxCharsPerSample)
                if (sample.isNotEmpty()) {
                    samples.add(sample)
                    break
                }
            }
        }
        return samples
    }

    private fun buildSample(
        texts: List<String>,
        startIndex: Int = 0,
        endIndex: Int = texts.size,
        maxCharsPerSample: Int = MAX_CHARS_PER_SAMPLE,
    ): String {
        if (maxCharsPerSample <= 0) return ""
        val sb = StringBuilder()
        for (idx in startIndex until endIndex) {
            val text = texts[idx].trim()
            if (text.isEmpty()) continue
            if (sb.isEmpty()) {
                sb.append(text.take(maxCharsPerSample))
                if (text.length >= maxCharsPerSample) break
            } else {
                if (sb.length + SEPARATOR.length + text.length > maxCharsPerSample) break
                sb.append(SEPARATOR).append(text)
            }
        }
        return sb.toString().trim()
    }

    private const val SEPARATOR = "\n\n"

    internal fun extractJson(raw: String): String {
        var text = raw.trim()
        if (text.contains("```")) {
            val fenceContent = text.substringAfter("```")
                .let { if (it.startsWith("json", ignoreCase = true)) it.substring(4) else it }
                .substringBefore("```")
                .trim()
            if (fenceContent.isNotEmpty()) {
                text = fenceContent
            }
        }

        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start != -1 && end != -1 && end > start) {
            return text.substring(start, end + 1).trim()
        }

        val braceStart = text.indexOf('{')
        val braceEnd = text.lastIndexOf('}')
        if (braceStart != -1 && braceEnd != -1 && braceEnd > braceStart) {
            return text.substring(braceStart, braceEnd + 1).trim()
        }
        return text
    }

    /** Null means the response is not a valid analysis; an empty list is a valid "nothing found". */
    internal fun parseProposalsOrNull(
        rawJson: String,
        sourceBookTitle: String,
        sampleText: String,
    ): List<MemoryProposal>? {
        if (rawJson.isBlank()) return null
        val cleaned = extractJson(rawJson)

        val element = try {
            json.parseToJsonElement(cleaned)
        } catch (_: Exception) {
            val lastStart = cleaned.lastIndexOf('[')
            val lastEnd = cleaned.lastIndexOf(']')
            if (lastStart != -1 && lastEnd > lastStart) {
                try {
                    json.parseToJsonElement(cleaned.substring(lastStart, lastEnd + 1))
                } catch (_: Exception) {
                    return null
                }
            } else {
                return null
            }
        }

        val array = when (element) {
            is JsonArray -> element
            is JsonObject -> element.values.firstOrNull { it is JsonArray } as? JsonArray
            else -> null
        } ?: return null

        val proposals = mutableListOf<MemoryProposal>()
        for (item in array) {
            val obj = item as? JsonObject ?: continue
            val catStr = obj["category"]?.jsonPrimitive?.contentOrNull?.trim()?.uppercase() ?: continue
            val category = try {
                MemoryCategory.valueOf(catStr)
            } catch (_: Exception) {
                continue
            }

            val source = obj["source"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val target = obj["target"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            if (source.isEmpty() || target.isEmpty()) continue

            val notes = obj["notes"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            val rawExcerpt = obj["excerpt"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
            val excerpt = if (rawExcerpt.isNotEmpty()) rawExcerpt else findExcerpt(sampleText, source)

            proposals.add(
                MemoryProposal(
                    category = category,
                    source = source,
                    target = target,
                    notes = notes,
                    excerpt = excerpt,
                    sourceBookTitle = sourceBookTitle,
                    conflictWarning = null,
                ),
            )
        }
        return proposals
    }

    internal fun findExcerpt(sampleText: String, source: String): String {
        if (sampleText.isBlank()) return source
        val idx = sampleText.indexOf(source, ignoreCase = true)
        if (idx == -1) return sampleText.take(150).trim()
        val start = maxOf(0, idx - 60)
        val end = minOf(sampleText.length, idx + source.length + 60)
        val snippet = sampleText.substring(start, end).replace('\n', ' ').trim()
        val prefix = if (start > 0) "…" else ""
        val suffix = if (end < sampleText.length) "…" else ""
        return "$prefix$snippet$suffix"
    }

    internal fun applyConflictWarnings(
        rawProposals: List<MemoryProposal>,
        existingTerms: List<GlossaryTerm>,
    ): List<MemoryProposal> {
        val result = mutableListOf<MemoryProposal>()
        val extractionTargets = mutableMapOf<String, String>() // lowercase source -> first seen target

        for (proposal in rawProposals) {
            val lowerSource = proposal.source.trim().lowercase()
            val existingMatch = existingTerms.firstOrNull { it.source.trim().equals(proposal.source.trim(), ignoreCase = true) }

            val warning = when {
                existingMatch != null -> {
                    if (!existingMatch.target.trim().equals(proposal.target.trim(), ignoreCase = true)) {
                        "Conflito: já traduzido como '${existingMatch.target.trim()}'"
                    } else {
                        null
                    }
                }
                extractionTargets.containsKey(lowerSource) && !extractionTargets[lowerSource]!!.equals(proposal.target.trim(), ignoreCase = true) -> {
                    "Conflito: já traduzido como '${extractionTargets[lowerSource]}'"
                }
                else -> null
            }

            if (!extractionTargets.containsKey(lowerSource)) {
                extractionTargets[lowerSource] = proposal.target.trim()
            }

            result.add(proposal.copy(conflictWarning = warning))
        }
        return result
    }
}
