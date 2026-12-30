package io.github.playertwo1.bookconverter.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BookDeleteDialogCopyTest {

    private fun resolveSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/java/$relativePath"),
            File("app/src/main/java/$relativePath"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("$relativePath not found from working directory ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun copyShowsBookTitleSizeAndZeroTranslationImpact() {
        val copy = buildBookDeleteDialogCopy(
            BookDeleteImpact(
                bookId = 1L,
                bookTitle = "Dom Casmurro",
                sizeBytes = 2_000_000L,
                totalTranslations = 0,
                activeOrQueuedTranslations = 0,
                belongsToSeries = false,
            ),
        )

        assertEquals("Excluir livro?", copy.title)
        assertTrue(copy.primaryMessage.contains("Dom Casmurro"))
        assertTrue(copy.primaryMessage.contains("2,0 MB"))
        assertTrue(copy.translationImpact.contains("Nenhuma tradução"))
        assertNull(copy.activeTranslationWarning)
        assertNull(copy.seriesReassurance)
        assertEquals("Excluir livro", copy.confirmLabel)
        assertEquals("Cancelar", copy.dismissLabel)
    }

    @Test
    fun copyShowsSingleAndMultipleTranslationImpactsWithActiveWarningAndSeriesReassurance() {
        val single = buildBookDeleteDialogCopy(
            BookDeleteImpact(
                bookId = 2L,
                bookTitle = "Duna",
                sizeBytes = 512L * 1024L,
                totalTranslations = 1,
                activeOrQueuedTranslations = 1,
                belongsToSeries = true,
            ),
        )

        assertTrue(single.translationImpact.contains("1 tradução"))
        assertNotNull(single.activeTranslationWarning)
        assertTrue(single.activeTranslationWarning!!.contains("1 tradução em andamento ou na fila"))
        assertNotNull(single.seriesReassurance)
        assertTrue(single.seriesReassurance!!.contains("glossário"))
        assertTrue(single.seriesReassurance!!.contains("notas de estilo"))

        val multiple = buildBookDeleteDialogCopy(
            BookDeleteImpact(
                bookId = 3L,
                bookTitle = "Messias de Duna",
                sizeBytes = 1024L * 1024L,
                totalTranslations = 3,
                activeOrQueuedTranslations = 2,
                belongsToSeries = true,
            ),
        )

        assertTrue(multiple.translationImpact.contains("3 traduções"))
        assertNotNull(multiple.activeTranslationWarning)
        assertTrue(multiple.activeTranslationWarning!!.contains("2 traduções em andamento ou na fila"))
    }

    @Test
    fun formatBookDeletedMessageIncludesSizeWhenPositive() {
        val withSize = formatBookDeletedMessage("Duna", 1024L * 1024L)
        assertTrue(withSize.contains("Duna"))
        assertTrue(withSize.contains("excluído"))
        assertTrue(withSize.contains("liberados"))

        val withoutSize = formatBookDeletedMessage("Duna", 0L)
        assertTrue(withoutSize.contains("Duna"))
        assertFalse(withoutSize.contains("liberados"))
    }

    @Test
    fun libraryAndVerificationScreensGuardDeletionWithDialogAndNavigationReset() {
        val librarySrc = resolveSource("io/github/playertwo1/bookconverter/ui/library/LibraryScreen.kt")
        assertTrue("LibraryScreen must persist pendingDeleteBookId via rememberSaveable", librarySrc.contains("var pendingDeleteBookId by rememberSaveable"))
        assertTrue("LibraryScreen must use DeleteBookConfirmDialog", librarySrc.contains("DeleteBookConfirmDialog("))
        assertTrue("LibraryScreen delete button must expose accessibility contentDescription", librarySrc.contains("contentDescription = \"Excluir livro \${book.title}\""))

        val verifySrc = resolveSource("io/github/playertwo1/bookconverter/ui/verify/VerificationScreen.kt")
        assertTrue("VerificationScreen must include Zona de Perigo section", verifySrc.contains("text = \"Zona de Perigo\""))
        assertTrue("VerificationScreen must persist showDeleteBookDialog via rememberSaveable", verifySrc.contains("var showDeleteBookDialog by rememberSaveable"))
        assertTrue("VerificationScreen must use DeleteBookConfirmDialog", verifySrc.contains("DeleteBookConfirmDialog("))

        val scaffoldSrc = resolveSource("io/github/playertwo1/bookconverter/ui/AppScaffold.kt")
        assertTrue(
            "AppScaffold must wire onBookDeleted and remove deleted book from detailStack",
            scaffoldSrc.contains("onBookDeleted = { message ->") &&
                scaffoldSrc.contains("detailStack = detailStack.filterNot"),
        )
    }
}
