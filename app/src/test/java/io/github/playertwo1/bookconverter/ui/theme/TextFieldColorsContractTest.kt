package io.github.playertwo1.bookconverter.ui.theme

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TextFieldColorsContractTest {

    private fun resolveUiRoot(): File {
        val candidates = listOf(
            File("src/main/java/io/github/playertwo1/bookconverter/ui"),
            File("app/src/main/java/io/github/playertwo1/bookconverter/ui"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("ui directory not found from working directory ${File(".").absolutePath}")
    }

    @Test
    fun componentsDefinesSharedBookconverterTextFieldColors() {
        val componentsFile = File(resolveUiRoot(), "theme/Components.kt")
        val src = componentsFile.readText()

        assertTrue(
            "Components.kt must define bookconverterTextFieldColors",
            src.contains("fun bookconverterTextFieldColors("),
        )
        assertTrue(
            "bookconverterTextFieldColors must default containerColor to Color.Transparent",
            src.contains("containerColor: Color = Color.Transparent"),
        )
        assertTrue(
            "bookconverterTextFieldColors must default placeholderColor to textSecondary",
            src.contains("placeholderColor: Color = BookconverterTheme.colors.textSecondary"),
        )
        assertTrue(
            "bookconverterTextFieldColors must default labelColor to textSecondary",
            src.contains("labelColor: Color = BookconverterTheme.colors.textSecondary"),
        )
        assertTrue(
            "bookconverterTextFieldColors must default cursorColor to accent",
            src.contains("cursorColor: Color = BookconverterTheme.colors.accent"),
        )
        assertTrue(
            "bookconverterTextFieldColors must delegate to OutlinedTextFieldDefaults.colors",
            src.contains("OutlinedTextFieldDefaults.colors("),
        )
    }

    @Test
    fun noScreenCallsOutlinedTextFieldDefaultsColorsDirectly() {
        val uiRoot = resolveUiRoot()
        val offenders = uiRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filterNot { it.relativeTo(uiRoot).invariantSeparatorsPath == "theme/Components.kt" }
            .filter { it.readText().contains("OutlinedTextFieldDefaults.colors") }
            .map { it.relativeTo(uiRoot).invariantSeparatorsPath }
            .toList()

        assertTrue(
            "Screens must use bookconverterTextFieldColors instead of OutlinedTextFieldDefaults.colors directly; found in: $offenders",
            offenders.isEmpty(),
        )
    }
}
