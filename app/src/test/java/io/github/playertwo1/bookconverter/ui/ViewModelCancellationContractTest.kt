package io.github.playertwo1.bookconverter.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ViewModelCancellationContractTest {

    private enum class TokenKind {
        IDENT,
        LBRACE,
        RBRACE,
        LPAREN,
        RPAREN,
        COLON,
        OTHER,
    }

    private data class Token(
        val kind: TokenKind,
        val text: String,
        val line: Int,
    )

    private data class Violation(
        val line: Int,
        val caughtType: String,
    )

    private data class CatchClause(
        val line: Int,
        val caughtType: String?,
        val bodyTokens: List<Token>,
        val nextIndex: Int,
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
    fun allViewModelCoroutinesHandleCancellationExceptionBeforeCatchingException() {
        val uiRoot = resolveUiRoot()
        val offenders = mutableListOf<String>()

        uiRoot.walkTopDown()
            .filter { it.isFile && it.name.endsWith("ViewModel.kt") }
            .sortedBy { it.invariantSeparatorsPath }
            .forEach { file ->
                val relPath = file.relativeTo(uiRoot).invariantSeparatorsPath
                val violations = findCancellationViolations(file.readText())
                for (violation in violations) {
                    offenders += "$relPath:${violation.line} catches ${violation.caughtType} in a coroutine without handling CancellationException"
                }
            }

        assertTrue(
            "ViewModel coroutines must not catch Exception/Throwable without rethrowing CancellationException (use runSuspendCatching or catch CancellationException first); found:\n${offenders.joinToString("\n")}",
            offenders.isEmpty(),
        )
    }

    @Test
    fun scannerDetectsCoroutineCatchExceptionWithoutCancellationHandling() {
        val sample = """
            class SampleViewModel {
                fun save() {
                    viewModelScope.launch {
                        try {
                            dao.save()
                        } catch (e: Exception) {
                            _error.value = e.message
                        }
                    }
                }

                suspend fun load(): Boolean = withContext(Dispatchers.IO) {
                    try {
                        fetch()
                        true
                    } catch (e: ProviderError) {
                        false
                    } catch (e: Exception) {
                        false
                    }
                }
            }
        """.trimIndent()

        val violations = findCancellationViolations(sample)
        assertEquals(2, violations.size)
        assertEquals(6, violations[0].line)
        assertEquals("Exception", violations[0].caughtType)
        assertEquals(18, violations[1].line)
        assertEquals("Exception", violations[1].caughtType)
    }

    @Test
    fun scannerAllowsRunSuspendCatchingExplicitCancellationHandlingAndNonCoroutineCatch() {
        val sample = """
            class CleanViewModel {
                fun saveWithHelper() {
                    viewModelScope.launch {
                        runSuspendCatching {
                            dao.save()
                        }.onFailure { e ->
                            _error.value = e.message
                        }
                    }
                }

                fun saveWithExplicitCancellation() {
                    viewModelScope.launch {
                        try {
                            dao.save()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            _error.value = e.message
                        }
                    }
                }

                fun saveWithInlineCheck() {
                    viewModelScope.launch {
                        try {
                            dao.save()
                        } catch (e: Exception) {
                            if (e is CancellationException) throw e
                            _error.value = e.message
                        }
                    }
                }

                fun openExternalBrowser(url: String) {
                    try {
                        open(url)
                    } catch (_: Exception) {
                        // Non-coroutine synchronous code
                    }
                }

                // Comment with try { } catch (e: Exception) { }
                val literal = "viewModelScope.launch { try { a() } catch (e: Exception) { } }"
            }
        """.trimIndent()

        assertEquals(emptyList<Violation>(), findCancellationViolations(sample))
    }

    private fun findCancellationViolations(src: String): List<Violation> {
        val tokens = tokenizeKotlin(src)
        val violations = mutableListOf<Violation>()
        val scopeStack = ArrayDeque<Boolean>() // true = coroutine/suspend scope
        var pendingSuspendFun = false
        var suspendFunParenDepth = 0

        var i = 0
        while (i < tokens.size) {
            val token = tokens[i]
            when (token.kind) {
                TokenKind.IDENT -> {
                    if (token.text == "suspend" && i + 1 < tokens.size && tokens[i + 1].text == "fun") {
                        pendingSuspendFun = true
                        suspendFunParenDepth = 0
                    } else if (token.text == "try" && i + 1 < tokens.size && tokens[i + 1].kind == TokenKind.LBRACE) {
                        if (scopeStack.any { it }) {
                            val tryBodyEnd = findMatchingBrace(tokens, i + 1)
                            if (tryBodyEnd != -1) {
                                val catches = parseCatchClauses(tokens, tryBodyEnd + 1)
                                val hasExplicitCancellationCatch = catches.any { it.caughtType == "CancellationException" }
                                if (!hasExplicitCancellationCatch) {
                                    for (clause in catches) {
                                        if (clause.caughtType in BROAD_EXCEPTION_TYPES &&
                                            clause.bodyTokens.none { it.kind == TokenKind.IDENT && it.text == "CancellationException" }
                                        ) {
                                            violations += Violation(clause.line, clause.caughtType!!)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                TokenKind.LPAREN -> {
                    if (pendingSuspendFun) suspendFunParenDepth++
                }
                TokenKind.RPAREN -> {
                    if (pendingSuspendFun && suspendFunParenDepth > 0) suspendFunParenDepth--
                }
                TokenKind.LBRACE -> {
                    val isCoroutineBrace = when {
                        pendingSuspendFun && suspendFunParenDepth == 0 -> {
                            pendingSuspendFun = false
                            true
                        }
                        isPrecededByCoroutineBuilder(tokens, i) -> true
                        else -> false
                    }
                    scopeStack.addLast(isCoroutineBrace)
                }
                TokenKind.RBRACE -> {
                    if (scopeStack.isNotEmpty()) {
                        scopeStack.removeLast()
                    }
                }
                TokenKind.OTHER -> {
                    if (pendingSuspendFun && suspendFunParenDepth == 0 && token.text == "=") {
                        pendingSuspendFun = false
                    }
                }
                TokenKind.COLON -> Unit
            }
            i++
        }
        return violations
    }

    private fun isPrecededByCoroutineBuilder(tokens: List<Token>, lbraceIndex: Int): Boolean {
        var idx = lbraceIndex - 1
        if (idx < 0) return false
        if (tokens[idx].kind == TokenKind.RPAREN) {
            var depth = 1
            idx--
            while (idx >= 0 && depth > 0) {
                when (tokens[idx].kind) {
                    TokenKind.RPAREN -> depth++
                    TokenKind.LPAREN -> depth--
                    else -> Unit
                }
                idx--
            }
            if (depth != 0 || idx < 0) return false
        }
        val candidate = tokens[idx]
        if (candidate.kind != TokenKind.IDENT || candidate.text !in COROUTINE_BUILDERS) {
            return false
        }
        val prev = tokens.getOrNull(idx - 1)
        return prev?.text !in DECLARATION_KEYWORDS
    }

    private fun findMatchingBrace(tokens: List<Token>, openBraceIndex: Int): Int {
        var depth = 0
        for (idx in openBraceIndex until tokens.size) {
            when (tokens[idx].kind) {
                TokenKind.LBRACE -> depth++
                TokenKind.RBRACE -> {
                    depth--
                    if (depth == 0) return idx
                }
                else -> Unit
            }
        }
        return -1
    }

    private fun parseCatchClauses(tokens: List<Token>, startIndex: Int): List<CatchClause> {
        val clauses = mutableListOf<CatchClause>()
        var idx = startIndex
        while (idx < tokens.size && tokens[idx].kind == TokenKind.IDENT && tokens[idx].text == "catch") {
            val catchLine = tokens[idx].line
            val lparen = idx + 1
            if (lparen >= tokens.size || tokens[lparen].kind != TokenKind.LPAREN) break

            var depth = 1
            var cursor = lparen + 1
            val paramTokens = mutableListOf<Token>()
            while (cursor < tokens.size && depth > 0) {
                when (tokens[cursor].kind) {
                    TokenKind.LPAREN -> depth++
                    TokenKind.RPAREN -> depth--
                    else -> Unit
                }
                if (depth > 0) paramTokens += tokens[cursor]
                cursor++
            }
            if (depth != 0 || cursor >= tokens.size || tokens[cursor].kind != TokenKind.LBRACE) break

            val bodyEnd = findMatchingBrace(tokens, cursor)
            if (bodyEnd == -1) break

            val colonIdx = paramTokens.indexOfFirst { it.kind == TokenKind.COLON }
            val caughtType = if (colonIdx != -1) {
                paramTokens.drop(colonIdx + 1)
                    .filter { it.kind == TokenKind.IDENT }
                    .lastOrNull()
                    ?.text
            } else {
                null
            }

            clauses += CatchClause(
                line = catchLine,
                caughtType = caughtType,
                bodyTokens = tokens.subList(cursor + 1, bodyEnd),
                nextIndex = bodyEnd + 1,
            )
            idx = bodyEnd + 1
        }
        return clauses
    }

    private fun tokenizeKotlin(src: String): List<Token> {
        val tokens = mutableListOf<Token>()
        val len = src.length
        var i = 0
        var line = 1

        while (i < len) {
            val ch = src[i]
            when {
                ch == '\n' -> {
                    line++
                    i++
                }
                ch.isWhitespace() -> i++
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
                    if (isRaw) {
                        i += 3
                        while (i < len) {
                            if (src[i] == '"' && i + 2 < len && src[i + 1] == '"' && src[i + 2] == '"') {
                                while (i < len && src[i] == '"') i++
                                break
                            }
                            if (src[i] == '\n') line++
                            i++
                        }
                    } else {
                        i++
                        while (i < len) {
                            if (src[i] == '\\') {
                                i += 2
                            } else if (src[i] == '"') {
                                i++
                                break
                            } else {
                                if (src[i] == '\n') line++
                                i++
                            }
                        }
                    }
                }
                ch == '{' -> {
                    tokens += Token(TokenKind.LBRACE, "{", line)
                    i++
                }
                ch == '}' -> {
                    tokens += Token(TokenKind.RBRACE, "}", line)
                    i++
                }
                ch == '(' -> {
                    tokens += Token(TokenKind.LPAREN, "(", line)
                    i++
                }
                ch == ')' -> {
                    tokens += Token(TokenKind.RPAREN, ")", line)
                    i++
                }
                ch == ':' -> {
                    tokens += Token(TokenKind.COLON, ":", line)
                    i++
                }
                ch.isLetter() || ch == '_' -> {
                    val start = i
                    while (i < len && (src[i].isLetterOrDigit() || src[i] == '_')) i++
                    tokens += Token(TokenKind.IDENT, src.substring(start, i), line)
                }
                else -> {
                    tokens += Token(TokenKind.OTHER, ch.toString(), line)
                    i++
                }
            }
        }
        return tokens
    }

    private companion object {
        val COROUTINE_BUILDERS = setOf(
            "launch",
            "async",
            "withContext",
            "coroutineScope",
            "supervisorScope",
            "flow",
        )
        val DECLARATION_KEYWORDS = setOf("fun", "val", "var", "class", "interface", "object")
        val BROAD_EXCEPTION_TYPES = setOf("Exception", "Throwable")
    }
}
