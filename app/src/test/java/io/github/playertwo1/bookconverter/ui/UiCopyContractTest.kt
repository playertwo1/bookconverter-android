package io.github.playertwo1.bookconverter.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class UiCopyContractTest {

    private data class StringLiteral(
        val line: Int,
        val text: String,
    )

    private fun resolveUiRoot(): File {
        val candidates = listOf(
            File("src/main/java/io/github/playertwo1/bookconverter/ui"),
            File("app/src/main/java/io/github/playertwo1/bookconverter/ui"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("ui directory not found from working directory ${File(".").absolutePath}")
    }

    @Test
    fun noUiStringLiteralContainsSpecCodesOrPlatformJargon() {
        val uiRoot = resolveUiRoot()
        val offenders = mutableListOf<String>()

        uiRoot.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.invariantSeparatorsPath }
            .forEach { file ->
                val relPath = file.relativeTo(uiRoot).invariantSeparatorsPath
                val violations = findCopyViolations(file.readText())
                for ((line, reason, snippet) in violations) {
                    offenders += "$relPath:$line ($reason): \"$snippet\""
                }
            }

        assertTrue(
            "UI Kotlin string literals must not expose internal spec codes or Android platform jargon; found:\n${offenders.joinToString("\n")}",
            offenders.isEmpty(),
        )
    }

    @Test
    fun scannerIgnoresCommentsAndAllowsOAuthRedirectUriInstruction() {
        val sample = """
            // Export Card (D7)
            /** Levels the selected model refused before; shown as unavailable (AC06). */
            /* Nested /* SAF SHA-256 URI */ comment */
            val allowed = "Configure o URI de redirecionamento http://127.0.0.1:1455/auth/callback no Google Cloud Console."
            val clean = "Exportar tradução"
        """.trimIndent()

        assertEquals(emptyList<Triple<Int, String, String>>(), findCopyViolations(sample))
    }

    @Test
    fun scannerDetectsSpecCodesSafSha256AndExportUriErrorsInStrings() {
        val sample = """
            val a = "Aparência (D5)"
            val b = "Backup e restauração (AC16)"
            val c = "Salvar PDF editável (SAF)"
            val d = "${'$'}{count} páginas · SHA-256: ${'$'}{hash.ifBlank { "—" }}"
            val e = "Falha ao abrir URI para gravação"
        """.trimIndent()

        val violations = findCopyViolations(sample)
        assertEquals(5, violations.size)
        assertTrue(violations.any { it.second == "spec code" && it.third.contains("(D5)") })
        assertTrue(violations.any { it.second == "spec code" && it.third.contains("(AC16)") })
        assertTrue(violations.any { it.second == "SAF jargon" })
        assertTrue(violations.any { it.second == "SHA-256 jargon" })
        assertTrue(violations.any { it.second == "URI jargon" })
    }

    private fun findCopyViolations(src: String): List<Triple<Int, String, String>> {
        val violations = mutableListOf<Triple<Int, String, String>>()
        for (literal in extractKotlinStringLiterals(src)) {
            val text = literal.text
            if (SPEC_CODE_PATTERN.containsMatchIn(text)) {
                violations += Triple(literal.line, "spec code", text.trim())
            }
            if (SAF_PATTERN.containsMatchIn(text)) {
                violations += Triple(literal.line, "SAF jargon", text.trim())
            }
            if (SHA256_PATTERN.containsMatchIn(text)) {
                violations += Triple(literal.line, "SHA-256 jargon", text.trim())
            }
            if (URI_PATTERN.containsMatchIn(text) && !ALLOWED_OAUTH_REDIRECT_URI_PATTERN.containsMatchIn(text)) {
                violations += Triple(literal.line, "URI jargon", text.trim())
            }
        }
        return violations
    }

    private fun extractKotlinStringLiterals(src: String): List<StringLiteral> {
        val results = mutableListOf<StringLiteral>()
        val len = src.length
        var i = 0
        var line = 1

        fun scanExpressionInsideTemplate() {
            var braceDepth = 1
            while (i < len && braceDepth > 0) {
                val ch = src[i]
                when {
                    ch == '\n' -> {
                        line++
                        i++
                    }
                    ch == '/' && i + 1 < len && src[i + 1] == '/' -> {
                        i += 2
                        while (i < len && src[i] != '\n') i++
                    }
                    ch == '/' && i + 1 < len && src[i + 1] == '*' -> {
                        var commentDepth = 1
                        i += 2
                        while (i < len && commentDepth > 0) {
                            when {
                                src[i] == '\n' -> {
                                    line++
                                    i++
                                }
                                src[i] == '/' && i + 1 < len && src[i + 1] == '*' -> {
                                    commentDepth++
                                    i += 2
                                }
                                src[i] == '*' && i + 1 < len && src[i + 1] == '/' -> {
                                    commentDepth--
                                    i += 2
                                }
                                else -> i++
                            }
                        }
                    }
                    ch == '\'' -> {
                        i++
                        while (i < len) {
                            if (src[i] == '\\') {
                                i += 2
                            } else if (src[i] == '\'') {
                                i++
                                break
                            } else {
                                if (src[i] == '\n') line++
                                i++
                            }
                        }
                    }
                    ch == '"' -> {
                        // Consume nested string literal inside ${...} and record it too.
                        val isRaw = i + 2 < len && src[i + 1] == '"' && src[i + 2] == '"'
                        val startLine = line
                        val sb = StringBuilder()
                        if (isRaw) {
                            i += 3
                            while (i < len) {
                                if (src[i] == '"' && i + 2 < len && src[i + 1] == '"' && src[i + 2] == '"') {
                                    var quoteRun = 0
                                    while (i + quoteRun < len && src[i + quoteRun] == '"') quoteRun++
                                    repeat(quoteRun - 3) { sb.append('"') }
                                    i += quoteRun
                                    break
                                } else if (src[i] == '$' && i + 1 < len && src[i + 1] == '{') {
                                    sb.append("${'$'}{...}")
                                    i += 2
                                    scanExpressionInsideTemplate()
                                } else {
                                    if (src[i] == '\n') line++
                                    sb.append(src[i])
                                    i++
                                }
                            }
                        } else {
                            i++
                            while (i < len) {
                                val c = src[i]
                                if (c == '\\' && i + 1 < len) {
                                    sb.append(c).append(src[i + 1])
                                    i += 2
                                } else if (c == '$' && i + 1 < len && src[i + 1] == '{') {
                                    sb.append("${'$'}{...}")
                                    i += 2
                                    scanExpressionInsideTemplate()
                                } else if (c == '"') {
                                    i++
                                    break
                                } else {
                                    if (c == '\n') line++
                                    sb.append(c)
                                    i++
                                }
                            }
                        }
                        results += StringLiteral(startLine, sb.toString())
                    }
                    ch == '{' -> {
                        braceDepth++
                        i++
                    }
                    ch == '}' -> {
                        braceDepth--
                        i++
                    }
                    else -> i++
                }
            }
        }

        while (i < len) {
            val ch = src[i]
            when {
                ch == '\n' -> {
                    line++
                    i++
                }
                ch == '/' && i + 1 < len && src[i + 1] == '/' -> {
                    i += 2
                    while (i < len && src[i] != '\n') i++
                }
                ch == '/' && i + 1 < len && src[i + 1] == '*' -> {
                    var commentDepth = 1
                    i += 2
                    while (i < len && commentDepth > 0) {
                        when {
                            src[i] == '\n' -> {
                                line++
                                i++
                            }
                            src[i] == '/' && i + 1 < len && src[i + 1] == '*' -> {
                                commentDepth++
                                i += 2
                            }
                            src[i] == '*' && i + 1 < len && src[i + 1] == '/' -> {
                                commentDepth--
                                i += 2
                            }
                            else -> i++
                        }
                    }
                }
                ch == '\'' -> {
                    i++
                    while (i < len) {
                        if (src[i] == '\\') {
                            i += 2
                        } else if (src[i] == '\'') {
                            i++
                            break
                        } else {
                            if (src[i] == '\n') line++
                            i++
                        }
                    }
                }
                ch == '"' -> {
                    val isRaw = i + 2 < len && src[i + 1] == '"' && src[i + 2] == '"'
                    val startLine = line
                    val sb = StringBuilder()
                    if (isRaw) {
                        i += 3
                        while (i < len) {
                            if (src[i] == '"' && i + 2 < len && src[i + 1] == '"' && src[i + 2] == '"') {
                                var quoteRun = 0
                                while (i + quoteRun < len && src[i + quoteRun] == '"') quoteRun++
                                repeat(quoteRun - 3) { sb.append('"') }
                                i += quoteRun
                                break
                            } else if (src[i] == '$' && i + 1 < len && src[i + 1] == '{') {
                                sb.append("${'$'}{...}")
                                i += 2
                                scanExpressionInsideTemplate()
                            } else {
                                if (src[i] == '\n') line++
                                sb.append(src[i])
                                i++
                            }
                        }
                    } else {
                        i++
                        while (i < len) {
                            val c = src[i]
                            if (c == '\\' && i + 1 < len) {
                                sb.append(c).append(src[i + 1])
                                i += 2
                            } else if (c == '$' && i + 1 < len && src[i + 1] == '{') {
                                sb.append("${'$'}{...}")
                                i += 2
                                scanExpressionInsideTemplate()
                            } else if (c == '"') {
                                i++
                                break
                            } else {
                                if (c == '\n') line++
                                sb.append(c)
                                i++
                            }
                        }
                    }
                    results += StringLiteral(startLine, sb.toString())
                }
                else -> i++
            }
        }
        return results
    }

    private companion object {
        val SPEC_CODE_PATTERN = Regex("""\((?:D|AC)\d+\)""")
        val SAF_PATTERN = Regex("""\bSAF\b""")
        val SHA256_PATTERN = Regex("""\bSHA-256\b""", RegexOption.IGNORE_CASE)
        val URI_PATTERN = Regex("""\bURI\b""")
        val ALLOWED_OAUTH_REDIRECT_URI_PATTERN = Regex("""URI de redirecionamento""", RegexOption.IGNORE_CASE)
    }
}
