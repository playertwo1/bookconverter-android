package io.github.playertwo1.bookconverter.core.translate

import io.github.playertwo1.bookconverter.core.provider.ErrorKind
import io.github.playertwo1.bookconverter.core.provider.ProviderError

data class BookContextItem(
    val name: String,
    val note: String? = null,
)

data class BookContext(
    val title: String? = null,
    val author: String? = null,
    val seriesName: String? = null,
    val seriesPosition: String? = null,
    val summary: String? = null,
    val characters: List<BookContextItem> = emptyList(),
    val locations: List<BookContextItem> = emptyList(),
) {
    val isEmpty: Boolean
        get() = title.isNullOrBlank() &&
            author.isNullOrBlank() &&
            seriesName.isNullOrBlank() &&
            summary.isNullOrBlank() &&
            characters.isEmpty() &&
            locations.isEmpty()
}

object Prompt {
    val SYSTEM = """
    You are a literary translator. Translate the English passages the user sends into Brazilian Portuguese (pt-BR) for publication: natural, fluent prose that keeps the author's tone, register, rhythm and meaning, with no omissions, additions or explanations.
    Rules:
    1. The input is a sequence of segments. Each starts with a marker such as ⟦1⟧ on its own line. Reply with exactly the same markers, in the same order, each followed by the translation of that segment only. Never merge, split, drop or renumber segments.
    2. Segments contain inline HTML (for example <i>, <b>, <em>, <a href="…">, <span class="…">, <br/>). Keep every tag and attribute exactly as given, around the translated words they belong to.
    3. Keep proper names as they are unless a glossary says otherwise.
    4. Reply with the marked segments only: no preamble, notes or code fences.
    """.trimIndent()

    private val MARKER = Regex("⟦(\\d+)⟧")
    private const val MAX_BOOK_SUMMARY_CHARS = 800
    private const val MAX_BOOK_CONTEXT_ITEMS = 20
    const val MAX_CUSTOM_INSTRUCTIONS_CHARS = 1500

    fun normalizeCustomInstructions(raw: String?): String? = raw?.trim()?.take(MAX_CUSTOM_INSTRUCTIONS_CHARS)?.takeIf { it.isNotEmpty() }

    fun systemPrompt(
        glossary: List<GlossaryTerm> = emptyList(),
        styleNotes: String? = null,
        basePrompt: String = SYSTEM,
        characters: List<GlossaryTerm> = emptyList(),
        examplePairs: List<GlossaryTerm> = emptyList(),
        bookContext: BookContext? = null,
        customInstructions: String? = null,
        precedingContext: String? = null,
    ): String {
        val normalizedCustomInstructions = normalizeCustomInstructions(customInstructions)
        val normalizedPrecedingContext = normalizePrecedingContext(precedingContext)
        val hasSeriesData = glossary.isNotEmpty() || characters.isNotEmpty() || examplePairs.isNotEmpty() || !styleNotes.isNullOrBlank()
        val hasExtraContext = (bookContext != null && !bookContext.isEmpty) ||
            normalizedCustomInstructions != null ||
            normalizedPrecedingContext != null
        if (!hasSeriesData && !hasExtraContext) {
            return basePrompt
        }
        val sb = StringBuilder(basePrompt)
        if (bookContext != null && !bookContext.isEmpty) {
            appendBookContext(sb, bookContext)
        }
        appendSeriesContext(sb, glossary, characters, examplePairs, styleNotes)
        if (normalizedCustomInstructions != null) {
            sb.append("\n\nInstruções personalizadas para esta tradução:\n").append(normalizedCustomInstructions)
        }
        if (normalizedPrecedingContext != null) {
            sb.append(
                "\n\nContexto imediatamente anterior (apenas referência de continuidade — NÃO traduza, NÃO repita e NÃO numere este trecho):\n" +
                    "<contexto_anterior>\n" +
                    normalizedPrecedingContext +
                    "\n</contexto_anterior>",
            )
        }
        return sb.toString().trimEnd()
    }

    private fun appendBookContext(sb: StringBuilder, bookContext: BookContext) {
        sb.append("\n\nContexto do livro:\n")
        bookContext.title?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sb.append("- Título: $it\n")
        }
        bookContext.author?.trim()?.takeIf { it.isNotEmpty() }?.let {
            sb.append("- Autor: $it\n")
        }
        bookContext.seriesName?.trim()?.takeIf { it.isNotEmpty() }?.let { series ->
            val pos = bookContext.seriesPosition?.trim()?.takeIf { it.isNotEmpty() }
            val seriesLine = if (pos != null) "$series (Volume $pos)" else series
            sb.append("- Série: $seriesLine\n")
        }
        bookContext.summary?.trim()?.takeIf { it.isNotEmpty() }?.let { rawSummary ->
            val trimmedSummary = if (rawSummary.length > MAX_BOOK_SUMMARY_CHARS) {
                rawSummary.take(MAX_BOOK_SUMMARY_CHARS - 3).trimEnd() + "..."
            } else {
                rawSummary
            }
            sb.append("- Sinopse: $trimmedSummary\n")
        }
        appendNamedContextItems(sb, "- Personagens conhecidos:\n", bookContext.characters)
        appendNamedContextItems(sb, "- Locais conhecidos:\n", bookContext.locations)
    }

    private fun appendNamedContextItems(
        sb: StringBuilder,
        header: String,
        items: List<BookContextItem>,
    ) {
        val validItems = items.filter { it.name.isNotBlank() }.take(MAX_BOOK_CONTEXT_ITEMS)
        if (validItems.isEmpty()) return
        sb.append(header)
        for (item in validItems) {
            val note = item.note?.trim()?.takeIf { it.isNotEmpty() }
            val suffix = if (note != null) " ($note)" else ""
            sb.append("  • ${item.name.trim()}$suffix\n")
        }
    }

    private fun appendSeriesContext(
        sb: StringBuilder,
        glossary: List<GlossaryTerm>,
        characters: List<GlossaryTerm>,
        examplePairs: List<GlossaryTerm>,
        styleNotes: String?,
    ) {
        if (glossary.isNotEmpty()) {
            sb.append("\n\nGlossário obrigatório (use exatamente estas traduções):\n")
            for (term in glossary) {
                sb.append("- ${term.source} → ${term.target}\n")
            }
        }
        if (characters.isNotEmpty()) {
            sb.append("\n\nPersonagens da série:\n")
            for (char in characters) {
                val noteSuffix = if (!char.notes.isNullOrBlank()) " (${char.notes.trim()})" else ""
                sb.append("- ${char.source} → ${char.target}$noteSuffix\n")
            }
        }
        if (examplePairs.isNotEmpty()) {
            sb.append("\n\nExemplos de estilo EN↔PT:\n")
            for (pair in examplePairs) {
                sb.append("- \"${pair.source}\" → \"${pair.target}\"\n")
            }
        }
        if (!styleNotes.isNullOrBlank()) {
            sb.append("\n\nNotas de estilo da série:\n").append(styleNotes.trim())
        }
    }

    fun encode(chunk: Chunk): String = chunk.blocks.mapIndexed { i, b -> "⟦${i + 1}⟧\n${b.html}" }.joinToString("\n\n")

    /**
     * Splits the reply back into one inner-HTML string per block. Text before the first marker
     * (a stray "Here is the translation:") is ignored; anything else off is [ErrorKind.BAD_OUTPUT].
     */
    fun decode(reply: String, expected: Int): List<String> {
        val marks = MARKER.findAll(reply).toList()
        val numbers = marks.map { it.groupValues[1].toInt() }
        if (numbers != (1..expected).toList()) {
            throw ProviderError(200, "A IA devolveu ${marks.size} segmento(s) numerados ${numbers.take(8)}; eram $expected", ErrorKind.BAD_OUTPUT)
        }
        return marks.mapIndexed { i, m ->
            val end = if (i + 1 < marks.size) marks[i + 1].range.first else reply.length
            reply.substring(m.range.last + 1, end).trim().removeSuffix("```").trim()
        }
    }
}
