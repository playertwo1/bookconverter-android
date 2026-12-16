package io.github.playertwo1.bookconverter.ui.theme

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AccentTextContractTest {

    private fun resolveUiRoot(): File {
        val candidates = listOf(
            File("src/main/java/io/github/playertwo1/bookconverter/ui"),
            File("app/src/main/java/io/github/playertwo1/bookconverter/ui"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("ui directory not found from working directory ${File(".").absolutePath}")
    }

    @Test
    fun themeDefinesAccentTextTokenAndAdaptiveControlsDefaultsUseIt() {
        val uiRoot = resolveUiRoot()
        val themeSrc = File(uiRoot, "theme/Theme.kt").readText()
        assertTrue(
            "Theme.kt must define val accentText: Color in BookconverterColors",
            themeSrc.contains("val accentText: Color"),
        )

        val controlsSrc = File(uiRoot, "components/AdaptiveControls.kt").readText()
        assertTrue(
            "AdaptiveFilterPill must default selectedContentColor to BookconverterTheme.colors.accentText",
            controlsSrc.contains("selectedContentColor: Color = BookconverterTheme.colors.accentText"),
        )
    }

    @Test
    fun noUiFileUsesAccentForForegroundTextOrOutlinedButtonContentColor() {
        val uiRoot = resolveUiRoot()
        val offenders = mutableListOf<String>()

        val outlinedContentColorPattern = Regex(
            """outlinedButtonColors\s*\([^)]*contentColor\s*=\s*[^,)]*\.accent\b""",
            setOf(RegexOption.DOT_MATCHES_ALL),
        )
        val textButtonContentColorPattern = Regex(
            """textButtonColors\s*\([^)]*contentColor\s*=\s*[^,)]*\.accent\b""",
            setOf(RegexOption.DOT_MATCHES_ALL),
        )
        val foregroundColorParamPattern = Regex(
            """\b(?:selectedContentColor|selectedTextColor|contentColor)\s*=\s*[^,\n)]*\.accent\b""",
        )
        val softBadgeForegroundPattern = Regex(
            """Triple\s*\([^)]*\.accentSoft\s*,\s*[^,)]*\.accent\b""",
            setOf(RegexOption.DOT_MATCHES_ALL),
        )
        val textCallStartPattern = Regex("""\bText\s*\(""")
        val accentColorArgPattern = Regex("""\bcolor\s*=\s*[^,\n)]*\.accent\b""")

        uiRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                val relPath = file.relativeTo(uiRoot).invariantSeparatorsPath
                val src = file.readText()

                if (outlinedContentColorPattern.containsMatchIn(src)) {
                    offenders += "$relPath (outlinedButtonColors contentColor uses .accent)"
                }
                if (textButtonContentColorPattern.containsMatchIn(src)) {
                    offenders += "$relPath (textButtonColors contentColor uses .accent)"
                }
                if (foregroundColorParamPattern.containsMatchIn(src)) {
                    offenders += "$relPath (contentColor/selectedTextColor/selectedContentColor uses .accent)"
                }
                if (softBadgeForegroundPattern.containsMatchIn(src)) {
                    offenders += "$relPath (accentSoft badge foreground uses .accent)"
                }

                for (match in textCallStartPattern.findAll(src)) {
                    val openParenIdx = match.range.last
                    val closeParenIdx = findMatchingParen(src, openParenIdx) ?: continue
                    val args = src.substring(openParenIdx + 1, closeParenIdx)
                    if (accentColorArgPattern.containsMatchIn(args)) {
                        val line = src.substring(0, match.range.first).count { it == '\n' } + 1
                        offenders += "$relPath:$line (Text color uses .accent)"
                    }
                }
            }

        assertTrue(
            "UI files must use BookconverterTheme.colors.accentText instead of .accent for foreground text and outlined button labels; found: $offenders",
            offenders.isEmpty(),
        )
    }

    private fun findMatchingParen(src: String, openIdx: Int): Int? {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in openIdx until src.length) {
            val ch = src[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return null
    }
}
