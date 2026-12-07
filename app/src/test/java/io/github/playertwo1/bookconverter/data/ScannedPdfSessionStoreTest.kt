package io.github.playertwo1.bookconverter.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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
        java.io.File(dir, "deadbeef.json").writeText("{not valid json")
        val store = ScannedPdfSessionStore(dir)
        assertNull(store.load("deadbeef"))
    }
}
