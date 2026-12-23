package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.translate.BookContext
import io.github.playertwo1.bookconverter.core.translate.Glossary
import io.github.playertwo1.bookconverter.core.translate.GlossaryTerm
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.translate.TranslationPromptAssembler
import io.github.playertwo1.bookconverter.core.translate.TranslationPromptContext

data class LoadedTranslationJobContext(
    val job: TranslationJob,
    val book: Book?,
    val series: Series?,
    val bookContext: BookContext?,
    val glossary: List<GlossaryTerm>,
    val characters: List<GlossaryTerm>,
    val examplePairs: List<GlossaryTerm>,
) {
    val styleNotes: String? get() = job.styleNotesSnapshot
    val customInstructions: String? get() = job.customInstructionsSnapshot

    fun toPromptContext(basePrompt: String = Prompt.SYSTEM): TranslationPromptContext =
        TranslationPromptContext(
            glossary = glossary,
            characters = characters,
            examplePairs = examplePairs,
            styleNotes = styleNotes,
            bookContext = bookContext,
            customInstructions = customInstructions,
            basePrompt = basePrompt,
        )

    fun createPromptAssembler(basePrompt: String = Prompt.SYSTEM): TranslationPromptAssembler =
        TranslationPromptAssembler(toPromptContext(basePrompt))

    fun toCacheContext(
        provider: String = job.provider,
        modelId: String = job.modelId,
    ): TranslationCacheContext = TranslationCacheContext.fromJob(
        job = job,
        bookContext = bookContext,
        provider = provider,
        modelId = modelId,
    )
}

/**
 * Shared loader for full translation job context (`Book`, `Series`, `BookContext`, parsed glossary
 * snapshot, and approved series memory split into `CHARACTER` and `PAIR`).
 */
object TranslationJobContextLoader {

    suspend fun load(
        job: TranslationJob,
        db: AppDatabase,
        preloadedBook: Book? = null,
    ): LoadedTranslationJobContext = load(
        job = job,
        bookDao = db.books(),
        seriesDao = db.series(),
        preloadedBook = preloadedBook,
    )

    suspend fun load(
        job: TranslationJob,
        bookDao: BookDao,
        seriesDao: SeriesDao,
        preloadedBook: Book? = null,
    ): LoadedTranslationJobContext = load(
        job = job,
        loadBook = { bookId -> preloadedBook?.takeIf { it.id == bookId } ?: bookDao.byId(bookId) },
        loadSeries = { seriesId -> seriesDao.byId(seriesId) },
        loadApprovedMemory = { seriesId -> seriesDao.approvedMemoryForSeries(seriesId) },
    )

    internal suspend fun load(
        job: TranslationJob,
        loadBook: suspend (Long) -> Book?,
        loadSeries: suspend (Long) -> Series?,
        loadApprovedMemory: suspend (Long) -> List<SeriesMemoryEntry>,
    ): LoadedTranslationJobContext {
        val book = loadBook(job.bookId)
        val series = job.seriesId?.let { loadSeries(it) }
        val bookContext = BookContextBuilder.build(book, series)
        val glossary = Glossary.parseSnapshot(job.glossarySnapshot)
        val approvedMemory = job.seriesId?.let { loadApprovedMemory(it) }.orEmpty()
        val characters = approvedMemory
            .filter { it.category == MemoryCategory.CHARACTER }
            .map { GlossaryTerm(it.sourceTerm, it.targetTerm, it.notes) }
        val examplePairs = approvedMemory
            .filter { it.category == MemoryCategory.PAIR }
            .map { GlossaryTerm(it.sourceTerm, it.targetTerm, it.notes) }
        return LoadedTranslationJobContext(
            job = job,
            book = book,
            series = series,
            bookContext = bookContext,
            glossary = glossary,
            characters = characters,
            examplePairs = examplePairs,
        )
    }
}
