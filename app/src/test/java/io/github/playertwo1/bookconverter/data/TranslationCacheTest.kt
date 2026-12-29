package io.github.playertwo1.bookconverter.data

import io.github.playertwo1.bookconverter.core.epub.Block
import io.github.playertwo1.bookconverter.core.provider.DriveFolder
import io.github.playertwo1.bookconverter.core.provider.GoogleDriveTokens
import io.github.playertwo1.bookconverter.core.provider.PendingGoogleSignIn
import io.github.playertwo1.bookconverter.core.provider.Provider
import io.github.playertwo1.bookconverter.core.translate.BookContext
import io.github.playertwo1.bookconverter.core.translate.Chunk
import io.github.playertwo1.bookconverter.core.translate.PreviewResult
import io.github.playertwo1.bookconverter.core.translate.Prompt
import io.github.playertwo1.bookconverter.core.update.UpdateCheckResult
import io.github.playertwo1.bookconverter.ui.settings.BackupGateway
import io.github.playertwo1.bookconverter.ui.settings.DriveOAuthGateway
import io.github.playertwo1.bookconverter.ui.settings.DriveSettingsGateway
import io.github.playertwo1.bookconverter.ui.settings.HardcoverTokenGateway
import io.github.playertwo1.bookconverter.ui.settings.SettingsController
import io.github.playertwo1.bookconverter.ui.settings.TranslationCacheGateway
import io.github.playertwo1.bookconverter.ui.settings.UpdateGateway
import io.github.playertwo1.bookconverter.ui.translate.NewTranslationState
import io.github.playertwo1.bookconverter.ui.translate.PreviewState
import io.github.playertwo1.bookconverter.ui.translate.buildTranslationChunkEntities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket

class TranslationCacheTest {

    @Test
    fun cacheKeyChangesWhenAnyTranslationSettingChanges() {
        val baseContext = TranslationCacheContext(
            bookId = 1L,
            provider = Provider.OPENAI.name,
            modelId = "gpt-4o",
            glossarySnapshot = """[{"source":"Spice","target":"Especiaria"}]""",
            styleNotesSnapshot = "Tom solene",
            customInstructionsSnapshot = "Manter nomes próprios",
            bookContext = BookContext(title = "Dune", author = "Frank Herbert"),
        )
        val source = "⟦1⟧\nThe spice must flow."

        val baseKey = baseContext.buildKeyParts(source).cacheKey
        assertEquals(baseKey, baseContext.buildKeyParts(source).cacheKey)
        assertNotEquals(baseKey, baseContext.buildKeyParts("⟦1⟧\nDifferent text.").cacheKey)
        assertNotEquals(baseKey, baseContext.copy(provider = Provider.ANTHROPIC.name).buildKeyParts(source).cacheKey)
        assertNotEquals(baseKey, baseContext.copy(modelId = "gpt-4.1").buildKeyParts(source).cacheKey)
        assertNotEquals(baseKey, baseContext.copy(glossarySnapshot = "[]").buildKeyParts(source).cacheKey)
        assertNotEquals(baseKey, baseContext.copy(styleNotesSnapshot = "Tom leve").buildKeyParts(source).cacheKey)
        assertNotEquals(baseKey, baseContext.copy(customInstructionsSnapshot = null).buildKeyParts(source).cacheKey)
        assertNotEquals(
            baseKey,
            baseContext.copy(bookContext = BookContext(title = "Other", author = "Other")).buildKeyParts(source).cacheKey,
        )
    }

    @Test
    fun buildTranslationChunkEntitiesPrefillsCachedChunksAsCompleted() {
        val chunk0 = Chunk(
            blocks = listOf(Block(spineIndex = 0, index = 0, html = "Hello", text = "Hello")),
        )
        val chunk1 = Chunk(
            blocks = listOf(Block(spineIndex = 0, index = 1, html = "World", text = "World")),
        )
        val encoded0 = Prompt.encode(chunk0)
        val entities = buildTranslationChunkEntities(
            chunks = listOf(chunk0, chunk1),
            now = 1234L,
            cachedTranslationsBySource = mapOf(encoded0 to "⟦1⟧\nOlá"),
        )

        assertEquals(2, entities.size)
        assertEquals(ChunkStatus.COMPLETED, entities[0].status)
        assertEquals("⟦1⟧\nOlá", entities[0].translatedText)
        assertEquals(0L, entities[0].inputTokens)
        assertEquals(0L, entities[0].outputTokens)

        assertEquals(ChunkStatus.PENDING, entities[1].status)
        assertNull(entities[1].translatedText)
    }

    @Test
    fun newTranslationStateSubtractsCachedChunksFromPreviewEstimate() {
        val chunk0 = Chunk(blocks = listOf(Block(0, 0, "Alpha text one", "Alpha text one")))
        val chunk1 = Chunk(blocks = listOf(Block(0, 1, "Beta text two", "Beta text two")))
        val chunks = listOf(chunk0, chunk1)
        val sampleResult = PreviewResult(
            sample = chunk0,
            translated = listOf("Alfa texto um"),
            model = "gpt-4o",
            effortApplied = "medium",
            effortRejected = false,
            inputTokens = 100L,
            outputTokens = 120L,
        )
        val basePreview = PreviewState.Done(result = sampleResult, estimate = null)

        val withoutCache = NewTranslationState(
            provider = Provider.OPENAI,
            model = "gpt-4o",
            chunks = chunks,
            preview = basePreview,
            useTranslationCache = false,
            cachedQueuedChunkIndices = emptySet(),
        ).withRecalculatedPreview()

        val withHalfCached = NewTranslationState(
            provider = Provider.OPENAI,
            model = "gpt-4o",
            chunks = chunks,
            preview = basePreview,
            useTranslationCache = true,
            cachedQueuedChunkIndices = setOf(0),
        ).withRecalculatedPreview()

        val withAllCached = NewTranslationState(
            provider = Provider.OPENAI,
            model = "gpt-4o",
            chunks = chunks,
            preview = basePreview,
            useTranslationCache = true,
            cachedQueuedChunkIndices = setOf(0, 1),
        ).withRecalculatedPreview()

        val fullEstimate = (withoutCache.preview as PreviewState.Done).estimate
        val halfEstimate = (withHalfCached.preview as PreviewState.Done).estimate
        val zeroEstimate = (withAllCached.preview as PreviewState.Done).estimate

        assertNotNull(fullEstimate)
        assertNotNull(halfEstimate)
        assertTrue(fullEstimate!!.high.total > halfEstimate!!.high.total)
        assertEquals(1, withHalfCached.cachedChunkCount)
        assertEquals(2, withAllCached.cachedChunkCount)
        assertNull(zeroEstimate)

        // Pre-encoded lists yield identical counts and uncached chunks
        val withPreEncoded = NewTranslationState(
            provider = Provider.OPENAI,
            model = "gpt-4o",
            chunks = chunks,
            encodedChunks = chunks.map(Prompt::encode),
            preview = basePreview,
            useTranslationCache = true,
            cachedQueuedChunkIndices = setOf(0),
        )
        assertEquals(1, withPreEncoded.cachedChunkCount)
        assertEquals(listOf(chunk1), withPreEncoded.uncachedQueuedChunks)

        // Budget or batch mode edits do not change CacheLookupSignature
        val baseSig = io.github.playertwo1.bookconverter.ui.translate.cacheLookupSignatureFrom(withPreEncoded)
        val budgetSig = io.github.playertwo1.bookconverter.ui.translate.cacheLookupSignatureFrom(
            withPreEncoded.copy(budget = "50000", useBatchMode = true),
        )
        assertEquals(baseSig, budgetSig)

        // Only customInstructions changes trigger debounce detection
        val instrSig = io.github.playertwo1.bookconverter.ui.translate.cacheLookupSignatureFrom(
            withPreEncoded.copy(customInstructions = "Tom formal"),
        )
        assertTrue(io.github.playertwo1.bookconverter.ui.translate.isOnlyCustomInstructionsChanged(baseSig, instrSig))
        val cacheOffSig = io.github.playertwo1.bookconverter.ui.translate.cacheLookupSignatureFrom(
            withPreEncoded.copy(useTranslationCache = false),
        )
        assertEquals(false, io.github.playertwo1.bookconverter.ui.translate.isOnlyCustomInstructionsChanged(baseSig, cacheOffSig))
    }

    @Test
    fun indexKeyedCacheHandlesDuplicateSourceTextAndPreservesRollingContextFromCachedPredecessors() {
        val chunk0 = Chunk(blocks = listOf(Block(0, 0, "<p>Repeated refrain.</p>", "Repeated refrain.")))
        val chunk1 = Chunk(blocks = listOf(Block(0, 1, "<p>Middle narrative paragraph with context.</p>", "Middle narrative paragraph with context.")))
        val chunk2 = Chunk(blocks = listOf(Block(0, 2, "<p>Repeated refrain.</p>", "Repeated refrain.")))
        val chunks = listOf(chunk0, chunk1, chunk2)

        val state = NewTranslationState(
            provider = Provider.OPENAI,
            model = "gpt-4o",
            chunks = chunks,
            useTranslationCache = true,
            useSlidingWindowContext = true,
            slidingWindowParagraphLimit = 2,
            // Only index 0 is cached; index 2 has identical source text but different preceding context
            cachedQueuedChunkIndices = setOf(0),
        )

        assertEquals(1, state.cachedChunkCount)
        assertEquals(listOf(chunk1, chunk2), state.uncachedQueuedChunks)
        // Chunk 1's preceding context comes from cached chunk 0; computing over full queuedChunks preserves it
        val avgContextChars = state.averagePrecedingContextCharsForUncached()
        assertTrue("Expected positive preceding context chars from cached predecessor, got $avgContextChars", avgContextChars > 0)
    }

    @Test
    fun settingsControllerManagesTranslationCacheToggleAndClearActions() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val countFlow = MutableStateFlow(12)
            val booksFlow = MutableStateFlow(
                listOf(
                    CachedBookSummary(bookId = 1L, bookTitle = "Dune", entryCount = 7),
                    CachedBookSummary(bookId = 2L, bookTitle = "Foundation", entryCount = 5),
                ),
            )
            val clearedBookIds = mutableListOf<Long>()
            var clearedAllCount = 0
            val fakeCache = object : TranslationCacheGateway {
                override var useCacheByDefault: Boolean = true
                override fun observeEntryCount(): Flow<Int> = countFlow
                override fun observeCachedBooks(): Flow<List<CachedBookSummary>> = booksFlow
                override suspend fun clearAll() {
                    clearedAllCount++
                    countFlow.value = 0
                    booksFlow.value = emptyList()
                }
                override suspend fun clearForBook(bookId: Long) {
                    clearedBookIds.add(bookId)
                    booksFlow.value = booksFlow.value.filterNot { it.bookId == bookId }
                    countFlow.value = booksFlow.value.sumOf { it.entryCount }
                }
            }

            val controller = SettingsController(
                scope = scope,
                appVersion = "1.0.0",
                driveStore = StubDriveStore,
                hardcoverStore = StubHardcoverStore,
                driveOAuth = StubDriveOAuth,
                backupGateway = StubBackupGateway,
                updateGateway = StubUpdateGateway,
                openExternalBrowser = {},
                translationCache = fakeCache,
                ioDispatcher = Dispatchers.Unconfined,
                mainDispatcher = Dispatchers.Unconfined,
            )
            delay(10)

            assertEquals(true, controller.uiState.value.useTranslationCacheByDefault)
            assertEquals(12, controller.uiState.value.cachedEntriesCount)
            assertEquals(2, controller.uiState.value.cachedBooks.size)

            controller.setUseTranslationCacheByDefault(false)
            assertEquals(false, fakeCache.useCacheByDefault)
            assertEquals(false, controller.uiState.value.useTranslationCacheByDefault)

            controller.clearTranslationCacheForBook(1L, "Dune")
            delay(10)
            assertEquals(listOf(1L), clearedBookIds)
            assertEquals(5, controller.uiState.value.cachedEntriesCount)
            assertEquals(1, controller.uiState.value.cachedBooks.size)
            assertTrue(controller.uiState.value.cacheStatusMessage?.contains("Dune") == true)

            controller.clearAllTranslationCache()
            delay(10)
            assertEquals(1, clearedAllCount)
            assertEquals(0, controller.uiState.value.cachedEntriesCount)
            assertTrue(controller.uiState.value.cachedBooks.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    private object StubDriveStore : DriveSettingsGateway {
        override val isConnected: Boolean = false
        override val accountEmail: String? = null
        override val selectedFolderName: String = "Meu Drive (raiz)"
        override var autoUploadOnComplete: Boolean = false
        override var clientId: String = ""
        override val hasClientSecret: Boolean = false
        override fun readClientSecret(): String = ""
        override fun writeClientSecret(secret: String) = Unit
        override fun saveTokens(tokens: GoogleDriveTokens) = Unit
        override fun setFolder(id: String, name: String) = Unit
        override fun clearAuth() = Unit
        override suspend fun listFolders(parentId: String): List<DriveFolder> = emptyList()
        override suspend fun createFolder(name: String, parentId: String): DriveFolder = error("unused")
    }

    private object StubHardcoverStore : HardcoverTokenGateway {
        override fun hasToken(): Boolean = false
        override fun setToken(token: String?) = Unit
    }

    private object StubDriveOAuth : DriveOAuthGateway {
        override fun listen(): ServerSocket = error("unused")
        override fun start(port: Int, clientId: String, clientSecret: String?): PendingGoogleSignIn = error("unused")
        override fun openBrowser(url: String) = Unit
        override fun awaitCallback(server: ServerSocket): Map<String, String> = error("unused")
        override suspend fun awaitForeground() = Unit
        override fun finish(pending: PendingGoogleSignIn, callback: Map<String, String>): GoogleDriveTokens = error("unused")
    }

    private object StubBackupGateway : BackupGateway {
        override suspend fun exportBackup(uriString: String): BackupSummary = error("unused")
        override suspend fun restoreBackup(uriString: String): RestoreResult = error("unused")
    }

    private object StubUpdateGateway : UpdateGateway {
        override fun checkForUpdate(currentVersion: String): UpdateCheckResult = error("unused")
    }
}
