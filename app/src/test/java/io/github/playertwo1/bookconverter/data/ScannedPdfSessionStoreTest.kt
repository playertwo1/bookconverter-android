package io.github.playertwo1.bookconverter.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ScannedPdfSessionStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun saveLoadAndDeletePreservesApprovedPagesForResume() {
        val store = ScannedPdfSessionStore(tempFolder.newFolder("sessions"))
        val session = ScannedPdfSession(
            docHash = "a1b2c3d4e5f6",
            displayName = "livro.pdf",
            title = "livro",
            pageCount = 3,
            selectedPages = listOf(1, 2, 3),
            previewCompleted = true,
            selectedModel = "gpt-5",
            pages = listOf(
                SavedScannedPage(1, "p1", ScannedPageStatus.APPROVED, "A reunião começa às 9h."),
                SavedScannedPage(2, "p2", ScannedPageStatus.PENDING),
                SavedScannedPage(3, "p3", ScannedPageStatus.FAILED, error = "Timeout"),
            ),
        )

        store.save(session)
        val loaded = store.load("a1b2c3d4e5f6")
        assertEquals(session, loaded)

        store.delete("a1b2c3d4e5f6")
        assertNull(store.load("a1b2c3d4e5f6"))
    }

    @Test
    fun corruptSessionFileReturnsNullSafely() {
        val dir = tempFolder.newFolder("corrupt-sessions")
        File(dir, "deadbeef.json").writeText("{not valid json")
        val store = ScannedPdfSessionStore(dir)
        assertNull(store.load("deadbeef"))
    }

    @Test
    fun concurrentSavesAndLoadsAlwaysProduceValidSessionWithoutMissingFiles() {
        val dir = tempFolder.newFolder("concurrent-save-load")
        val store = ScannedPdfSessionStore(dir)
        val docHash = "0123456789abcdef"

        fun makeSession(rev: Int) = ScannedPdfSession(
            docHash = docHash,
            displayName = "scan.pdf",
            title = "Título rev $rev",
            pageCount = 2,
            selectedPages = listOf(1, 2),
            previewCompleted = rev % 2 == 0,
            selectedModel = "gpt-5",
            pages = listOf(
                SavedScannedPage(1, "p1", ScannedPageStatus.TRANSCRIBED, "Texto da página 1 rev $rev"),
                SavedScannedPage(2, "p2", ScannedPageStatus.APPROVED, "Texto da página 2 rev $rev"),
            ),
        )

        store.save(makeSession(0))

        val threadCount = 8
        val iterations = 40
        val executor = Executors.newFixedThreadPool(threadCount)
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(threadCount)
        val failure = AtomicReference<Throwable?>(null)

        try {
            for (t in 0 until threadCount) {
                executor.submit {
                    try {
                        startGate.await(5, TimeUnit.SECONDS)
                        for (i in 1..iterations) {
                            if (t % 2 == 0) {
                                store.save(makeSession(t * 1000 + i))
                            } else {
                                val loaded = store.load(docHash)
                                assertNotNull("Session disappeared during concurrent save/load", loaded)
                                assertEquals(docHash, loaded!!.docHash)
                                assertEquals(2, loaded.pages.size)
                            }
                        }
                    } catch (e: Throwable) {
                        failure.compareAndSet(null, e)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue("Stress test timed out", doneLatch.await(30, TimeUnit.SECONDS))
            failure.get()?.let { throw AssertionError("Concurrent save/load failed", it) }

            val finalLoaded = store.load(docHash)
            assertNotNull(finalLoaded)
            assertEquals(docHash, finalLoaded!!.docHash)
            val leftoverTmp = dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
            assertTrue("Leftover temp files found: $leftoverTmp", leftoverTmp.isEmpty())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun concurrentSaveLoadAndDeleteNeverCorruptsOrThrows() {
        val dir = tempFolder.newFolder("concurrent-save-load-delete")
        val store = ScannedPdfSessionStore(dir)
        val docHash = "fedcba9876543210"

        val threadCount = 6
        val iterations = 50
        val executor = Executors.newFixedThreadPool(threadCount)
        val startGate = CountDownLatch(1)
        val doneLatch = CountDownLatch(threadCount)
        val failure = AtomicReference<Throwable?>(null)

        try {
            for (t in 0 until threadCount) {
                executor.submit {
                    try {
                        startGate.await(5, TimeUnit.SECONDS)
                        for (i in 1..iterations) {
                            when (t % 3) {
                                0 -> store.save(
                                    ScannedPdfSession(
                                        docHash = docHash,
                                        displayName = "doc.pdf",
                                        title = "Doc $t-$i",
                                        pageCount = 1,
                                        selectedPages = listOf(1),
                                        pages = listOf(SavedScannedPage(1, "p1", ScannedPageStatus.TRANSCRIBED, "Conteúdo $i")),
                                    ),
                                )
                                1 -> {
                                    val loaded = store.load(docHash)
                                    if (loaded != null) {
                                        assertEquals(docHash, loaded.docHash)
                                        assertEquals(1, loaded.pages.size)
                                    }
                                }
                                2 -> store.delete(docHash)
                            }
                        }
                    } catch (e: Throwable) {
                        failure.compareAndSet(null, e)
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue("Stress test timed out", doneLatch.await(30, TimeUnit.SECONDS))
            failure.get()?.let { throw AssertionError("Concurrent save/load/delete failed", it) }

            val finalSession = ScannedPdfSession(
                docHash = docHash,
                displayName = "doc.pdf",
                title = "Final",
                pageCount = 1,
                selectedPages = listOf(1),
                pages = listOf(SavedScannedPage(1, "p1", ScannedPageStatus.APPROVED, "Final text")),
            )
            store.save(finalSession)
            assertEquals(finalSession, store.load(docHash))

            val leftoverTmp = dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }
            assertTrue("Leftover temp files found: $leftoverTmp", leftoverTmp.isEmpty())
        } finally {
            executor.shutdownNow()
        }
    }
}
