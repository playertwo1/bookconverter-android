package io.github.playertwo1.bookconverter.data

import android.content.SharedPreferences
import io.github.playertwo1.bookconverter.core.metadata.AggregatedBookCandidate
import io.github.playertwo1.bookconverter.core.metadata.AggregatedSearchResponse
import io.github.playertwo1.bookconverter.core.metadata.EnrichmentStatus
import io.github.playertwo1.bookconverter.core.metadata.FieldOption
import io.github.playertwo1.bookconverter.core.metadata.FieldProposal
import io.github.playertwo1.bookconverter.core.metadata.FieldProvenance
import io.github.playertwo1.bookconverter.core.metadata.MetadataField
import io.github.playertwo1.bookconverter.core.metadata.MetadataSource
import io.github.playertwo1.bookconverter.core.metadata.PendingMetadataReview
import io.github.playertwo1.bookconverter.core.metadata.PendingReviewDiff
import io.github.playertwo1.bookconverter.core.metadata.SourceSearchResult
import io.github.playertwo1.bookconverter.core.metadata.parseFieldProvenance
import io.github.playertwo1.bookconverter.core.metadata.parseMetadataSources
import io.github.playertwo1.bookconverter.core.metadata.parsePendingReview
import io.github.playertwo1.bookconverter.core.metadata.serializePendingReview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class MetadataEnrichmentCoordinatorTest {

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()
        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = key in data
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clear = false
            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {}
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals += key }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clear) data.clear()
                removals.forEach { data.remove(it) }
                data.putAll(pending)
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    private class FakeBookDao : BookDao {
        val rows = linkedMapOf<Long, Book>()
        override fun all(): Flow<List<Book>> = flowOf(rows.values.toList())
        override suspend fun byId(id: Long): Book? = rows[id]
        override fun observeById(id: Long): Flow<Book?> = flowOf(rows[id])
        override suspend fun bySha(sha256: String): Book? = rows.values.firstOrNull { it.sha256 == sha256 }
        override suspend fun insert(book: Book): Long {
            rows[book.id] = book
            return book.id
        }
        override suspend fun updateBook(book: Book): Int {
            if (book.id !in rows) return 0
            rows[book.id] = book
            return 1
        }
        override suspend fun setSeries(bookId: Long, seriesId: Long?) = Unit
        override fun observeBySeries(seriesId: Long): Flow<List<Book>> = flowOf(emptyList())
        override suspend fun booksInSeries(seriesId: Long): List<Book> = emptyList()
        override suspend fun deleteById(bookId: Long): Int = if (rows.remove(bookId) != null) 1 else 0
    }

    private fun sampleBook(
        id: Long = 1L,
        title: String = "Duna",
        author: String? = "Frank Herbert",
        isbn: String? = "9780441172719",
    ) = Book(
        id = id,
        title = title,
        author = author,
        language = "en",
        format = "EPUB",
        sha256 = "sha-$id",
        privatePath = "/tmp/$id.epub",
        sourceName = "duna.epub",
        sizeBytes = 1024L,
        importedAt = 1000L,
        isbn = isbn,
    )

    private fun confirmedResponse(summary: String = "Sinopse confirmada") = AggregatedSearchResponse(
        candidates = listOf(
            AggregatedBookCandidate(
                id = "cand-1",
                sources = setOf(MetadataSource.OPEN_LIBRARY),
                fields = mapOf(
                    MetadataField.TITLE to FieldProposal(MetadataField.TITLE, "Duna", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Duna", MetadataSource.OPEN_LIBRARY))),
                    MetadataField.AUTHOR to FieldProposal(MetadataField.AUTHOR, "Frank Herbert", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Frank Herbert", MetadataSource.OPEN_LIBRARY))),
                    MetadataField.ISBN to FieldProposal(MetadataField.ISBN, "9780441172719", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("9780441172719", MetadataSource.OPEN_LIBRARY))),
                    MetadataField.SUMMARY to FieldProposal(MetadataField.SUMMARY, summary, MetadataSource.OPEN_LIBRARY, listOf(FieldOption(summary, MetadataSource.OPEN_LIBRARY))),
                ),
            ),
        ),
        sourceResults = listOf(SourceSearchResult.Success(MetadataSource.OPEN_LIBRARY, emptyList())),
    )

    @Test
    fun `zero automatic calls occur before ONLINE_AUTO consent`() = runBlocking {
        val dao = FakeBookDao().apply { rows[1L] = sampleBook(1L) }
        val settings = MetadataEnrichmentSettings(InMemorySharedPreferences())
        val calls = AtomicInteger(0)
        val coordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = null,
            settings = settings,
            searchFn = {
                calls.incrementAndGet()
                confirmedResponse()
            },
        )

        // UNDECIDED -> skipped, 0 calls
        val undecidedResult = coordinator.enrichBook(1L)
        assertTrue(undecidedResult is EnrichmentOutcome.Skipped)
        assertEquals(0, calls.get())

        // LOCAL_ONLY -> skipped, 0 calls
        settings.setMode(MetadataEnrichmentMode.LOCAL_ONLY)
        val localResult = coordinator.enrichBook(1L)
        assertTrue(localResult is EnrichmentOutcome.Skipped)
        assertEquals(0, calls.get())
    }

    @Test
    fun `deduplicates simultaneous and repeated queries with normalized cache`() = runBlocking {
        val dao = FakeBookDao().apply {
            rows[1L] = sampleBook(1L)
            rows[2L] = sampleBook(2L, title = "  Duna ", author = "frank   herbert", isbn = "978-0-441-17271-9")
        }
        val settings = MetadataEnrichmentSettings(InMemorySharedPreferences()).apply {
            setMode(MetadataEnrichmentMode.ONLINE_AUTO)
        }
        val calls = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val coordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = null,
            settings = settings,
            searchFn = {
                calls.incrementAndGet()
                gate.await()
                confirmedResponse()
            },
        )

        val d1 = async { coordinator.enrichBook(1L) }
        val d2 = async { coordinator.enrichBook(2L) }
        gate.complete(Unit)
        val results = awaitAll(d1, d2)

        assertTrue(results.all { it is EnrichmentOutcome.Applied })
        assertEquals(1, calls.get())
    }

    @Test
    fun `cancelling one book does not cancel another waiting for the same search`() = runBlocking {
        val dao = FakeBookDao().apply {
            rows[1L] = sampleBook(1L)
            rows[2L] = sampleBook(2L)
        }
        val settings = MetadataEnrichmentSettings(InMemorySharedPreferences()).apply {
            setMode(MetadataEnrichmentMode.ONLINE_AUTO)
        }
        val calls = AtomicInteger(0)
        val coordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = null,
            settings = settings,
            searchFn = {
                if (calls.incrementAndGet() == 1) awaitCancellation()
                confirmedResponse()
            },
        )

        val owner = async { coordinator.enrichBook(1L) }
        while (calls.get() == 0) yield()
        val waiter = async { coordinator.enrichBook(2L) }
        yield()
        owner.cancelAndJoin()

        assertTrue(waiter.await() is EnrichmentOutcome.Applied)
        assertEquals(2, calls.get())
    }

    @Test
    fun `offline marks WAITING_NETWORK while empty response marks NOT_FOUND`() = runBlocking {
        val dao = FakeBookDao().apply {
            rows[1L] = sampleBook(1L)
            rows[2L] = sampleBook(2L, isbn = null)
        }
        val settings = MetadataEnrichmentSettings(InMemorySharedPreferences()).apply {
            setMode(MetadataEnrichmentMode.ONLINE_AUTO)
        }

        val offlineCoordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = null,
            settings = settings,
            searchFn = { AggregatedSearchResponse(emptyList(), emptyList()) },
            isNetworkAvailable = { false },
        )
        val offlineRes = offlineCoordinator.enrichBook(1L)
        assertTrue(offlineRes is EnrichmentOutcome.WaitingNetwork)
        assertEquals(EnrichmentStatus.WAITING_NETWORK.storageValue, dao.rows[1L]?.enrichmentStatus)

        val emptyCoordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = null,
            settings = settings,
            searchFn = {
                AggregatedSearchResponse(
                    candidates = emptyList(),
                    sourceResults = listOf(SourceSearchResult.Success(MetadataSource.OPEN_LIBRARY, emptyList())),
                )
            },
            isNetworkAvailable = { true },
        )
        val emptyRes = emptyCoordinator.enrichBook(2L)
        assertTrue(emptyRes is EnrichmentOutcome.NotFound)
        assertEquals(EnrichmentStatus.NOT_FOUND.storageValue, dao.rows[2L]?.enrichmentStatus)
    }

    @Test
    fun `stops after 3 transient retries and marks FAILED`() = runBlocking {
        val dao = FakeBookDao().apply { rows[1L] = sampleBook(1L) }
        val settings = MetadataEnrichmentSettings(InMemorySharedPreferences()).apply {
            setMode(MetadataEnrichmentMode.ONLINE_AUTO)
        }
        val calls = AtomicInteger(0)
        val coordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = null,
            settings = settings,
            searchFn = {
                calls.incrementAndGet()
                AggregatedSearchResponse(
                    candidates = emptyList(),
                    sourceResults = listOf(SourceSearchResult.Failed(MetadataSource.OPEN_LIBRARY, "Tempo esgotado (503).")),
                )
            },
            sleepFn = {},
        )

        val res = coordinator.enrichBook(1L)
        assertTrue(res is EnrichmentOutcome.Failed)
        assertEquals(3, calls.get())
        assertEquals(EnrichmentStatus.FAILED.storageValue, dao.rows[1L]?.enrichmentStatus)
    }

    @Test
    fun `manual edit during search discards stale response without overwriting`() = runBlocking {
        val dao = FakeBookDao().apply { rows[1L] = sampleBook(1L) }
        val settings = MetadataEnrichmentSettings(InMemorySharedPreferences()).apply {
            setMode(MetadataEnrichmentMode.ONLINE_AUTO)
        }
        val coordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = null,
            settings = settings,
            searchFn = {
                // Simulate user editing the book manually while network call is in flight
                dao.rows[1L] = dao.rows[1L]!!.copy(
                    summary = "Minha sinopse manual",
                    metadataRevision = 2,
                )
                confirmedResponse("Sinopse externa obsoleta")
            },
        )

        val res = coordinator.enrichBook(1L, expectedRevision = 1)
        assertTrue(res is EnrichmentOutcome.Skipped)
        assertEquals("Minha sinopse manual", dao.rows[1L]?.summary)
    }

    @Test
    fun `deletion during search discards response and never recreates book`() = runBlocking {
        val dao = FakeBookDao().apply { rows[1L] = sampleBook(1L) }
        val settings = MetadataEnrichmentSettings(InMemorySharedPreferences()).apply {
            setMode(MetadataEnrichmentMode.ONLINE_AUTO)
        }
        val coordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = null,
            settings = settings,
            searchFn = {
                dao.rows.remove(1L)
                confirmedResponse()
            },
        )

        val res = coordinator.enrichBook(1L)
        assertTrue(res is EnrichmentOutcome.Skipped)
        assertNull(dao.rows[1L])
    }

    @Test
    fun `dismissed review is not repeated for the same metadataRevision`() = runBlocking {
        val dao = FakeBookDao().apply {
            rows[1L] = sampleBook(1L, isbn = "9780140449136")
        }
        val settings = MetadataEnrichmentSettings(InMemorySharedPreferences()).apply {
            setMode(MetadataEnrichmentMode.ONLINE_AUTO)
        }
        val calls = AtomicInteger(0)
        val coordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = null,
            settings = settings,
            searchFn = {
                calls.incrementAndGet()
                confirmedResponse() // Divergent ISBN -> NeedsReview
            },
        )

        val first = coordinator.enrichBook(1L)
        assertTrue(first is EnrichmentOutcome.NeedsReview)
        assertEquals(1, calls.get())

        val dismissed = coordinator.dismissPendingReview(1L)
        assertTrue(parsePendingReview(dismissed?.pendingReviewJson)?.dismissed == true)

        // Subsequent automatic run at the same revision must skip without hitting network
        val second = coordinator.enrichBook(1L)
        assertTrue(second is EnrichmentOutcome.Skipped)
        assertEquals(1, calls.get())
    }

    private class FakeSeriesDao : SeriesDao {
        val rows = linkedMapOf<Long, Series>()
        private var nextId = 1L

        override fun observeAllSummaries(): Flow<List<SeriesSummary>> = flowOf(emptyList())
        override fun observeAll(): Flow<List<Series>> = flowOf(rows.values.toList())
        override fun observeById(seriesId: Long): Flow<Series?> = flowOf(rows[seriesId])
        override suspend fun byId(seriesId: Long): Series? = rows[seriesId]
        override suspend fun findByNameIgnoreCase(name: String): Series? = rows.values.firstOrNull { it.name.trim().equals(name.trim(), ignoreCase = true) }
        override suspend fun findAllByNameIgnoreCase(name: String): List<Series> = rows.values.filter { it.name.trim().equals(name.trim(), ignoreCase = true) }
        override suspend fun insertSeries(series: Series): Long {
            val id = if (series.id == 0L) nextId++ else series.id
            rows[id] = series.copy(id = id)
            return id
        }
        override suspend fun updateSeries(series: Series) {
            rows[series.id] = series
        }
        override suspend fun bumpGlossaryVersion(seriesId: Long, updatedAt: Long) = Unit
        override suspend fun unlinkBooksFromSeries(seriesId: Long) = Unit
        override suspend fun deleteSeriesById(seriesId: Long) {
            rows.remove(seriesId)
        }
        override fun observeGlossary(seriesId: Long): Flow<List<GlossaryEntry>> = flowOf(emptyList())
        override suspend fun glossaryForSeries(seriesId: Long): List<GlossaryEntry> = emptyList()
        override suspend fun upsertGlossaryEntry(entry: GlossaryEntry): Long = 1L
        override suspend fun deleteGlossaryEntryById(entryId: Long) = Unit
        override suspend fun upsertGlossaryEntries(entries: List<GlossaryEntry>): List<Long> = emptyList()
        override fun observeMemoryEntries(seriesId: Long): Flow<List<SeriesMemoryEntry>> = flowOf(emptyList())
        override suspend fun approvedMemoryForSeries(seriesId: Long): List<SeriesMemoryEntry> = emptyList()
        override suspend fun memoryEntryById(entryId: Long): SeriesMemoryEntry? = null
        override suspend fun insertMemoryEntries(entries: List<SeriesMemoryEntry>) = Unit
        override suspend fun updateMemoryStatus(entryId: Long, status: String, targetTerm: String, updatedAt: Long) = Unit
        override suspend fun deleteMemoryEntry(entryId: Long) = Unit
    }

    @Test
    fun `reconcilePendingBooks ignores LOCAL_ONLY books and schedules only QUEUED or WAITING_NETWORK`() = runBlocking {
        val dao = FakeBookDao().apply {
            rows[1L] = sampleBook(1L).copy(enrichmentStatus = EnrichmentStatus.LOCAL_ONLY.storageValue)
            rows[2L] = sampleBook(2L).copy(enrichmentStatus = EnrichmentStatus.QUEUED.storageValue)
            rows[3L] = sampleBook(3L).copy(enrichmentStatus = EnrichmentStatus.WAITING_NETWORK.storageValue)
            rows[4L] = sampleBook(4L).copy(enrichmentStatus = EnrichmentStatus.ENRICHED.storageValue)
        }
        val settings = MetadataEnrichmentSettings(InMemorySharedPreferences()).apply {
            setMode(MetadataEnrichmentMode.ONLINE_AUTO)
        }
        val scheduled = mutableListOf<Long>()

        MetadataEnrichmentCoordinator.reconcilePendingBooks(dao, settings) { bookId, _ ->
            scheduled += bookId
        }

        assertEquals(listOf(2L, 3L), scheduled)
    }

    @Test
    fun `cancelBook cancels in-flight enrichment job`() = runBlocking {
        val dao = FakeBookDao().apply { rows[1L] = sampleBook(1L) }
        val settings = MetadataEnrichmentSettings(InMemorySharedPreferences()).apply {
            setMode(MetadataEnrichmentMode.ONLINE_AUTO)
        }
        val started = CompletableDeferred<Unit>()
        val neverFinishes = CompletableDeferred<AggregatedSearchResponse>()
        var cancelled = false
        val coordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = null,
            settings = settings,
            searchFn = {
                started.complete(Unit)
                neverFinishes.await()
            },
        )

        val job = launch {
            try {
                coordinator.enrichBook(1L)
            } catch (ce: CancellationException) {
                cancelled = true
                throw ce
            }
        }
        started.await()
        coordinator.cancelBook(1L)
        job.join()

        assertTrue(job.isCancelled)
        assertTrue(cancelled)
    }

    @Test
    fun `concurrent deletion or revision change during enrichment with new series does not create orphan series`() = runBlocking {
        val dao = FakeBookDao().apply { rows[1L] = sampleBook(1L) }
        val seriesDao = FakeSeriesDao()
        val settings = MetadataEnrichmentSettings(InMemorySharedPreferences()).apply {
            setMode(MetadataEnrichmentMode.ONLINE_AUTO)
        }
        val responseWithSeries = AggregatedSearchResponse(
            candidates = listOf(
                AggregatedBookCandidate(
                    id = "cand-series",
                    sources = setOf(MetadataSource.OPEN_LIBRARY),
                    fields = mapOf(
                        MetadataField.TITLE to FieldProposal(MetadataField.TITLE, "Duna", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Duna", MetadataSource.OPEN_LIBRARY))),
                        MetadataField.AUTHOR to FieldProposal(MetadataField.AUTHOR, "Frank Herbert", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Frank Herbert", MetadataSource.OPEN_LIBRARY))),
                        MetadataField.ISBN to FieldProposal(MetadataField.ISBN, "9780441172719", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("9780441172719", MetadataSource.OPEN_LIBRARY))),
                        MetadataField.SERIES_NAME to FieldProposal(MetadataField.SERIES_NAME, "Crônicas de Duna", MetadataSource.OPEN_LIBRARY, listOf(FieldOption("Crônicas de Duna", MetadataSource.OPEN_LIBRARY))),
                    ),
                ),
            ),
            sourceResults = listOf(SourceSearchResult.Success(MetadataSource.OPEN_LIBRARY, emptyList())),
        )

        val coordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = seriesDao,
            settings = settings,
            searchFn = {
                dao.rows.remove(1L)
                responseWithSeries
            },
        )

        val outcome = coordinator.enrichBook(1L)
        assertTrue(outcome is EnrichmentOutcome.Skipped)
        assertTrue(seriesDao.rows.isEmpty())
    }

    @Test
    fun `manual edit via applyMetadataToBook bumps revision, marks MANUAL_PROTECTED, and clears NEEDS_REVIEW`() = runBlocking {
        val initial = sampleBook(1L).copy(
            summary = "Sinopse antiga",
            enrichmentStatus = EnrichmentStatus.NEEDS_REVIEW.storageValue,
            pendingReviewJson = "{\"revision\":1,\"reason\":\"Divergência\",\"sources\":[],\"diffs\":[]}",
            metadataRevision = 1,
        )
        val selection = BookMetadataReviewSelection(
            values = mapOf(
                MetadataField.TITLE to "Duna (Edição Revisada)",
                MetadataField.SUMMARY to "",
            ),
            sources = emptyMap(),
            appliedFields = setOf(MetadataField.TITLE, MetadataField.SUMMARY),
        )

        val edited = applyMetadataToBook(initial, selection, markManualEdit = true)

        assertEquals(2, edited.metadataRevision)
        assertEquals(EnrichmentStatus.ENRICHED.storageValue, edited.enrichmentStatus)
        assertNull(edited.pendingReviewJson)
        assertNull(edited.summary)
        val provenance = parseFieldProvenance(edited.fieldSourcesJson)
        assertEquals(FieldProvenance.MANUAL_PROTECTED, provenance[MetadataField.TITLE]?.provenance)
        assertEquals(FieldProvenance.MANUAL_PROTECTED, provenance[MetadataField.SUMMARY]?.provenance)
        assertFalse(edited.titleIsProvisional)
    }

    @Test
    fun `applyPendingReview applies selected fields, records provenance, resolves series, and sets ENRICHED`() = runBlocking {
        val review = PendingMetadataReview(
            revision = 1,
            reason = "ISBN divergente nas fontes.",
            sources = listOf(MetadataSource.OPEN_LIBRARY, MetadataSource.WIKIDATA),
            diffs = listOf(
                PendingReviewDiff(MetadataField.PUBLISHER, null, "Arqueiro", MetadataSource.OPEN_LIBRARY),
                PendingReviewDiff(MetadataField.ISBN, null, "978-85-99296-49-3", MetadataSource.OPEN_LIBRARY),
                PendingReviewDiff(MetadataField.SUMMARY, null, "A história de Kvothe.", MetadataSource.WIKIDATA),
                PendingReviewDiff(MetadataField.SERIES_NAME, null, "A Crônica do Matador do Rei", MetadataSource.WIKIDATA),
                PendingReviewDiff(MetadataField.SERIES_POSITION, null, "#1", MetadataSource.WIKIDATA),
            ),
        )
        val initial = sampleBook(1L, title = "O Nome do Vento", author = "Patrick Rothfuss", isbn = null).copy(
            enrichmentStatus = EnrichmentStatus.NEEDS_REVIEW.storageValue,
            pendingReviewJson = serializePendingReview(review),
            metadataRevision = 1,
        )
        val dao = FakeBookDao().apply { rows[1L] = initial }
        val seriesDao = FakeSeriesDao()
        val settings = MetadataEnrichmentSettings(InMemorySharedPreferences())
        val coordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = seriesDao,
            settings = settings,
            searchFn = { confirmedResponse() },
        )

        val updated = coordinator.applyPendingReview(
            bookId = 1L,
            selectedFields = setOf(
                MetadataField.PUBLISHER,
                MetadataField.ISBN,
                MetadataField.SERIES_NAME,
                MetadataField.SERIES_POSITION,
            ),
        )

        assertEquals("Arqueiro", updated?.publisher)
        assertEquals("9788599296493", updated?.isbn)
        assertNull(updated?.summary)
        assertEquals("1", updated?.seriesPosition)
        assertTrue(updated?.seriesId != null)
        assertEquals(1, seriesDao.rows.size)
        assertEquals("A Crônica do Matador do Rei", seriesDao.rows.values.single().name)
        assertEquals(EnrichmentStatus.ENRICHED.storageValue, updated?.enrichmentStatus)
        assertNull(updated?.pendingReviewJson)
        assertEquals(2, updated?.metadataRevision)

        val provenance = parseFieldProvenance(updated?.fieldSourcesJson)
        assertEquals(FieldProvenance.MANUAL_PROTECTED, provenance[MetadataField.PUBLISHER]?.provenance)
        assertEquals(MetadataSource.OPEN_LIBRARY, provenance[MetadataField.PUBLISHER]?.source)
        assertEquals(FieldProvenance.MANUAL_PROTECTED, provenance[MetadataField.SERIES_NAME]?.provenance)
        assertEquals(MetadataSource.WIKIDATA, provenance[MetadataField.SERIES_NAME]?.source)
        assertNull(provenance[MetadataField.SUMMARY])

        val sources = parseMetadataSources(updated?.metadataSourcesJson)
        assertEquals(MetadataSource.OPEN_LIBRARY, sources[MetadataField.ISBN])
        assertEquals(MetadataSource.WIKIDATA, sources[MetadataField.SERIES_POSITION])
    }

    @Test
    fun `applyPendingReview rejects empty selection, stale revision, and dismissed review`() = runBlocking {
        val staleReview = PendingMetadataReview(
            revision = 1,
            reason = "Divergência",
            sources = listOf(MetadataSource.OPEN_LIBRARY),
            diffs = listOf(PendingReviewDiff(MetadataField.PUBLISHER, null, "Arqueiro", MetadataSource.OPEN_LIBRARY)),
        )
        val dismissedReview = staleReview.copy(revision = 2, dismissed = true)
        val dao = FakeBookDao().apply {
            rows[1L] = sampleBook(1L).copy(
                metadataRevision = 2,
                enrichmentStatus = EnrichmentStatus.NEEDS_REVIEW.storageValue,
                pendingReviewJson = serializePendingReview(staleReview),
            )
            rows[2L] = sampleBook(2L).copy(
                metadataRevision = 2,
                enrichmentStatus = EnrichmentStatus.NEEDS_REVIEW.storageValue,
                pendingReviewJson = serializePendingReview(dismissedReview),
            )
        }
        val coordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = null,
            settings = MetadataEnrichmentSettings(InMemorySharedPreferences()),
            searchFn = { confirmedResponse() },
        )

        assertNull(coordinator.applyPendingReview(1L, emptySet()))
        assertNull(coordinator.applyPendingReview(1L, setOf(MetadataField.PUBLISHER)))
        assertNull(coordinator.applyPendingReview(2L, setOf(MetadataField.PUBLISHER)))
    }

    @Test
    fun `dismissPendingReview clears FAILED and WAITING_NETWORK books to LOCAL_ONLY`() = runBlocking {
        val dao = FakeBookDao().apply {
            rows[1L] = sampleBook(1L).copy(enrichmentStatus = EnrichmentStatus.FAILED.storageValue)
            rows[2L] = sampleBook(2L).copy(enrichmentStatus = EnrichmentStatus.WAITING_NETWORK.storageValue)
        }
        val coordinator = MetadataEnrichmentCoordinator(
            bookDao = dao,
            seriesDao = null,
            settings = MetadataEnrichmentSettings(InMemorySharedPreferences()),
            searchFn = { confirmedResponse() },
        )

        val dismissedFailed = coordinator.dismissPendingReview(1L)
        val dismissedWaiting = coordinator.dismissPendingReview(2L)

        assertEquals(EnrichmentStatus.LOCAL_ONLY.storageValue, dismissedFailed?.enrichmentStatus)
        assertNull(dismissedFailed?.pendingReviewJson)
        assertEquals(EnrichmentStatus.LOCAL_ONLY.storageValue, dismissedWaiting?.enrichmentStatus)
        assertNull(dismissedWaiting?.pendingReviewJson)
    }
}
