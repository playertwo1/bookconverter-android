package io.github.playertwo1.bookconverter.core.translate

/**
 * Complete prompt context shared across full translations, batch jobs, previews, and review retranslations.
 */
data class TranslationPromptContext(
    val glossary: List<GlossaryTerm> = emptyList(),
    val characters: List<GlossaryTerm> = emptyList(),
    val examplePairs: List<GlossaryTerm> = emptyList(),
    val styleNotes: String? = null,
    val bookContext: BookContext? = null,
    val customInstructions: String? = null,
    val basePrompt: String = Prompt.SYSTEM,
)

/**
 * Shared prompt assembly helper that prebuilds and reuses immutable matching/ranking indexes for
 * glossary terms, series characters, and [SeriesRag] example pairs across repeated chunks or blocks.
 */
class TranslationPromptAssembler internal constructor(
    val context: TranslationPromptContext,
    private val examplePairTopK: Int,
    private val buildGlossaryIndex: (List<GlossaryTerm>) -> Glossary.Index,
    private val buildCharacterIndex: (List<GlossaryTerm>) -> Glossary.Index,
    private val buildExamplePairIndex: (List<GlossaryTerm>) -> SeriesRag.Index,
) {
    constructor(
        context: TranslationPromptContext,
        examplePairTopK: Int = DEFAULT_EXAMPLE_PAIR_TOP_K,
    ) : this(
        context = context,
        examplePairTopK = examplePairTopK,
        buildGlossaryIndex = Glossary::buildIndex,
        buildCharacterIndex = Glossary::buildIndex,
        buildExamplePairIndex = SeriesRag::buildIndex,
    )

    constructor(
        glossary: List<GlossaryTerm> = emptyList(),
        characters: List<GlossaryTerm> = emptyList(),
        examplePairs: List<GlossaryTerm> = emptyList(),
        styleNotes: String? = null,
        bookContext: BookContext? = null,
        customInstructions: String? = null,
        basePrompt: String = Prompt.SYSTEM,
        examplePairTopK: Int = DEFAULT_EXAMPLE_PAIR_TOP_K,
    ) : this(
        context = TranslationPromptContext(
            glossary = glossary,
            characters = characters,
            examplePairs = examplePairs,
            styleNotes = styleNotes,
            bookContext = bookContext,
            customInstructions = customInstructions,
            basePrompt = basePrompt,
        ),
        examplePairTopK = examplePairTopK,
    )

    @Volatile
    var glossaryIndexBuilds: Int = 0
        private set

    @Volatile
    var characterIndexBuilds: Int = 0
        private set

    @Volatile
    var examplePairIndexBuilds: Int = 0
        private set

    internal val glossaryIndex: Glossary.Index? by lazy {
        if (context.glossary.isNotEmpty()) {
            glossaryIndexBuilds++
            buildGlossaryIndex(context.glossary)
        } else {
            null
        }
    }

    internal val characterIndex: Glossary.Index? by lazy {
        if (context.characters.isNotEmpty()) {
            characterIndexBuilds++
            buildCharacterIndex(context.characters)
        } else {
            null
        }
    }

    internal val examplePairIndex: SeriesRag.Index? by lazy {
        if (context.examplePairs.isNotEmpty()) {
            examplePairIndexBuilds++
            buildExamplePairIndex(context.examplePairs)
        } else {
            null
        }
    }

    /**
     * Builds the system prompt for [sourceText] using the shared [Prompt.systemPrompt] contract.
     *
     * When [filterTermsToSource] is true (default), glossary terms and series characters are matched
     * against [sourceText] via prebuilt [Glossary.Index] instances. When false (used by [preview]),
     * all provided glossary terms and characters are forwarded while [examplePairs] are still ranked
     * via the prebuilt [SeriesRag.Index].
     */
    fun systemPromptFor(
        sourceText: String,
        filterTermsToSource: Boolean = true,
        precedingContext: String? = null,
    ): String {
        val selectedGlossary = if (filterTermsToSource) {
            glossaryIndex?.matchTerms(sourceText).orEmpty()
        } else {
            context.glossary
        }
        val selectedCharacters = if (filterTermsToSource) {
            characterIndex?.matchTerms(sourceText).orEmpty()
        } else {
            context.characters
        }
        val rankedPairs = examplePairIndex?.rankRelevantPairs(sourceText, topK = examplePairTopK).orEmpty()
        return Prompt.systemPrompt(
            glossary = selectedGlossary,
            styleNotes = context.styleNotes,
            basePrompt = context.basePrompt,
            characters = selectedCharacters,
            examplePairs = rankedPairs,
            bookContext = context.bookContext,
            customInstructions = context.customInstructions,
            precedingContext = precedingContext,
        )
    }

    companion object {
        const val DEFAULT_EXAMPLE_PAIR_TOP_K = 5
    }
}
