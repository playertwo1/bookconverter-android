package io.github.playertwo1.bookconverter.core.translate

data class GlossaryTerm(
    val source: String,
    val target: String,
    val notes: String? = null,
)

data class GlossaryParseResult(
    val terms: List<GlossaryTerm>,
    val conflicts: List<String>,
    val skippedLines: Int,
)

object Glossary {

    /**
     * Parses desktop glossary txt.
     * Empty lines and full-line comments (`# ...`) are ignored.
     * The first `#` on the line is the note and is removed before the first `→` or `->`.
     * The same source (case-insensitive) with a different clean target is a conflict; the first target is kept.
     * A different note with the same clean target is not a conflict.
     */
    fun parseDesktopTxt(content: String): GlossaryParseResult = parseLines(content, inlineNotes = true)

    /**
     * Public desktop text (`source → target`, plus ` # note` when the term has one).
     * A note's line breaks become spaces, so each entry stays on one line.
     * A `#` inside the source or target is written as-is. The app and the desktop both treat any `#` as a note,
     * so [literalHashExportWarning] names those terms instead of escaping them.
     * Job snapshots use [serializeSnapshot] and do not carry notes.
     */
    fun formatDesktopTxt(terms: List<GlossaryTerm>): String = terms.joinToString("\n") { term ->
        val line = "${term.source} → ${term.target}"
        val note = term.notes?.let(::oneLineNote)?.takeIf { it.isNotEmpty() }
        if (note == null) line else "$line # $note"
    }

    /**
     * Terms whose source or target contains `#` may not survive reimport in the app or the desktop.
     * Null when every term is safe to round-trip. Does not change [terms].
     */
    fun literalHashExportWarning(terms: List<GlossaryTerm>): String? {
        val hashed = terms.filter { '#' in it.source || '#' in it.target }
        if (hashed.isEmpty()) return null
        val names = hashed.joinToString(", ") { "\"${it.source}\"" }
        return "Estes termos contêm #: $names. Pode não sobreviver à reimportação deste TXT no app ou no desktop."
    }

    /** Job snapshot: `source → target` only. A `#` inside a saved value stays part of that value. */
    fun serializeSnapshot(terms: List<GlossaryTerm>): String = terms.joinToString("\n") { "${it.source} → ${it.target}" }

    fun parseSnapshot(snapshot: String?): List<GlossaryTerm> = if (snapshot.isNullOrBlank()) emptyList() else parseLines(snapshot, inlineNotes = false).terms

    private fun parseLines(content: String, inlineNotes: Boolean): GlossaryParseResult {
        val termsMap = LinkedHashMap<String, GlossaryTerm>()
        val conflicts = mutableListOf<String>()
        var skipped = 0

        content.lineSequence().forEach { rawLine ->
            val trimmed = rawLine.trim()
            // Only imported TXT has comment lines; a saved job may contain literal # terms.
            if (trimmed.isEmpty() || (inlineNotes && trimmed.startsWith("#"))) {
                return@forEach
            }

            val body: String
            val notes: String?
            if (inlineNotes) {
                val hash = trimmed.indexOf('#')
                if (hash >= 0) {
                    body = trimmed.substring(0, hash).trim()
                    notes = trimmed.substring(hash + 1).trim().ifEmpty { null }
                } else {
                    body = trimmed
                    notes = null
                }
            } else {
                body = trimmed
                notes = null
            }

            val delimiter = if (inlineNotes) firstDelimiter(body) else snapshotDelimiter(body)
            if (delimiter == null) {
                skipped++
                return@forEach
            }

            val (arrowIndex, arrowLen) = delimiter
            val source = body.substring(0, arrowIndex).trim()
            val target = body.substring(arrowIndex + arrowLen).trim()

            if (source.isEmpty() || target.isEmpty()) {
                skipped++
                return@forEach
            }

            val key = source.lowercase()
            val existing = termsMap[key]
            if (existing != null) {
                if (existing.target != target) {
                    conflicts.add("Conflito para '$source': mantendo '${existing.target}', ignorando '$target'")
                }
            } else {
                termsMap[key] = GlossaryTerm(source = source, target = target, notes = notes)
            }
        }

        return GlossaryParseResult(
            terms = termsMap.values.toList(),
            conflicts = conflicts,
            skippedLines = skipped,
        )
    }

    /** A note stays on the glossary line: each CR, LF or CRLF becomes one space. */
    private fun oneLineNote(note: String): String = note.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ').trim()

    /** First `→` or `->` in the line, after the note has already been removed. */
    private fun firstDelimiter(line: String): Pair<Int, Int>? {
        val unicode = line.indexOf("→")
        val ascii = line.indexOf("->")
        return when {
            unicode < 0 && ascii < 0 -> null
            unicode < 0 -> ascii to 2
            ascii < 0 -> unicode to 1
            ascii < unicode -> ascii to 2
            else -> unicode to 1
        }
    }

    /** Snapshots already on disk prefer `→` anywhere in the line, then `->`. Do not strip `#`. */
    private fun snapshotDelimiter(line: String): Pair<Int, Int>? {
        val unicode = line.indexOf("→")
        if (unicode >= 0) return unicode to 1
        val ascii = line.indexOf("->")
        if (ascii >= 0) return ascii to 2
        return null
    }

    /**
     * Matches Kotlin's [Char.equals] with `ignoreCase = true` across all UTF-16 code units while
     * preserving 1:1 character offsets in the source text.
     */
    private fun foldChar(c: Char): Char = c.uppercaseChar().lowercaseChar()

    /**
     * Immutable, thread-safe Aho-Corasick index over a defensive snapshot of [GlossaryTerm]s for
     * single-pass `O(L + M)` matching across repeated chunks.
     */
    class Index internal constructor(terms: List<GlossaryTerm>) {
        private val terms: List<GlossaryTerm> = terms.toList()
        private val indexedTermCount: Int
        private val edgeStart: IntArray
        private val edgeEnd: IntArray
        private val edgeChars: CharArray
        private val edgeTargets: IntArray
        private val rootAscii: IntArray
        private val fail: IntArray
        private val dictLink: IntArray
        private val outputStart: IntArray
        private val outputEnd: IntArray
        private val outputTermIndices: IntArray
        private val nodeLength: IntArray

        init {
            if (this.terms.isEmpty()) {
                indexedTermCount = 0
                edgeStart = IntArray(0)
                edgeEnd = IntArray(0)
                edgeChars = CharArray(0)
                edgeTargets = IntArray(0)
                rootAscii = IntArray(0)
                fail = IntArray(0)
                dictLink = IntArray(0)
                outputStart = IntArray(0)
                outputEnd = IntArray(0)
                outputTermIndices = IntArray(0)
                nodeLength = IntArray(0)
            } else {
                val tempEdges = ArrayList<HashMap<Char, Int>>()
                val tempOutputs = ArrayList<ArrayList<Int>?>()
                val tempDepths = ArrayList<Int>()
                tempEdges.add(HashMap())
                tempOutputs.add(null)
                tempDepths.add(0)

                var count = 0
                for (termIdx in this.terms.indices) {
                    val source = this.terms[termIdx].source.trim()
                    if (source.isEmpty()) continue
                    count++
                    var node = 0
                    for (j in 0 until source.length) {
                        val ch = foldChar(source[j])
                        val edges = tempEdges[node]
                        val existing = edges[ch]
                        if (existing != null) {
                            node = existing
                        } else {
                            val newNode = tempEdges.size
                            edges[ch] = newNode
                            tempEdges.add(HashMap(2))
                            tempOutputs.add(null)
                            tempDepths.add(j + 1)
                            node = newNode
                        }
                    }
                    var outList = tempOutputs[node]
                    if (outList == null) {
                        outList = ArrayList(1)
                        tempOutputs[node] = outList
                    }
                    outList.add(termIdx)
                }

                indexedTermCount = count
                if (count == 0) {
                    edgeStart = IntArray(0)
                    edgeEnd = IntArray(0)
                    edgeChars = CharArray(0)
                    edgeTargets = IntArray(0)
                    rootAscii = IntArray(0)
                    fail = IntArray(0)
                    dictLink = IntArray(0)
                    outputStart = IntArray(0)
                    outputEnd = IntArray(0)
                    outputTermIndices = IntArray(0)
                    nodeLength = IntArray(0)
                } else {
                    val nodeCount = tempEdges.size
                    var totalEdges = 0
                    for (u in 0 until nodeCount) {
                        totalEdges += tempEdges[u].size
                    }

                    val eStart = IntArray(nodeCount)
                    val eEnd = IntArray(nodeCount)
                    val eChars = CharArray(totalEdges)
                    val eTargets = IntArray(totalEdges)
                    val rAscii = IntArray(128)
                    var edgePos = 0
                    for (u in 0 until nodeCount) {
                        eStart[u] = edgePos
                        val edges = tempEdges[u]
                        if (edges.isNotEmpty()) {
                            val sorted = edges.entries.sortedBy { it.key }
                            for (entry in sorted) {
                                val ch = entry.key
                                val target = entry.value
                                eChars[edgePos] = ch
                                eTargets[edgePos] = target
                                if (u == 0 && ch.code < 128) {
                                    rAscii[ch.code] = target
                                }
                                edgePos++
                            }
                        }
                        eEnd[u] = edgePos
                    }

                    val oStart = IntArray(nodeCount)
                    val oEnd = IntArray(nodeCount)
                    val oTerms = IntArray(count)
                    val nLen = IntArray(nodeCount) { tempDepths[it] }
                    var outPos = 0
                    for (u in 0 until nodeCount) {
                        oStart[u] = outPos
                        val list = tempOutputs[u]
                        if (list != null) {
                            for (k in 0 until list.size) {
                                oTerms[outPos++] = list[k]
                            }
                        }
                        oEnd[u] = outPos
                    }

                    edgeStart = eStart
                    edgeEnd = eEnd
                    edgeChars = eChars
                    edgeTargets = eTargets
                    rootAscii = rAscii
                    outputStart = oStart
                    outputEnd = oEnd
                    outputTermIndices = oTerms
                    nodeLength = nLen

                    val fLinks = IntArray(nodeCount)
                    val dLinks = IntArray(nodeCount) { -1 }
                    val queue = IntArray(nodeCount)
                    var head = 0
                    var tail = 0
                    for (e in eStart[0] until eEnd[0]) {
                        val child = eTargets[e]
                        fLinks[child] = 0
                        queue[tail++] = child
                    }

                    while (head < tail) {
                        val u = queue[head++]
                        for (e in eStart[u] until eEnd[u]) {
                            val ch = eChars[e]
                            val v = eTargets[e]
                            var f = fLinks[u]
                            var fc = findChild(f, ch)
                            while (f != 0 && fc == -1) {
                                f = fLinks[f]
                                fc = findChild(f, ch)
                            }
                            val failTarget = if (fc != -1) fc else 0
                            fLinks[v] = failTarget
                            dLinks[v] = if (oStart[failTarget] < oEnd[failTarget]) failTarget else dLinks[failTarget]
                            queue[tail++] = v
                        }
                    }

                    fail = fLinks
                    dictLink = dLinks
                }
            }
        }

        private fun findChild(state: Int, ch: Char): Int {
            val start = edgeStart[state]
            val end = edgeEnd[state]
            if (end - start <= 8) {
                for (idx in start until end) {
                    val c = edgeChars[idx]
                    if (c == ch) return edgeTargets[idx]
                    if (c > ch) return -1
                }
                return -1
            }
            var lo = start
            var hi = end - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val c = edgeChars[mid]
                when {
                    c < ch -> lo = mid + 1
                    c > ch -> hi = mid - 1
                    else -> return edgeTargets[mid]
                }
            }
            return -1
        }

        /**
         * Scans [text] in a single pass and returns all matched [GlossaryTerm]s deduplicated and in
         * the exact input order of the indexed list, respecting non-letter/non-digit word boundaries.
         */
        fun matchTerms(text: String): List<GlossaryTerm> {
            if (indexedTermCount == 0 || text.isEmpty()) return emptyList()

            val matched = BooleanArray(terms.size)
            var matchCount = 0
            var state = 0
            val textLen = text.length

            for (i in 0 until textLen) {
                val ch = foldChar(text[i])
                state = if (state == 0) {
                    if (ch.code < 128) {
                        rootAscii[ch.code]
                    } else {
                        val next = findChild(0, ch)
                        if (next != -1) next else 0
                    }
                } else {
                    var next = findChild(state, ch)
                    while (next == -1 && state != 0) {
                        state = fail[state]
                        next = if (state == 0 && ch.code < 128) rootAscii[ch.code] else findChild(state, ch)
                    }
                    if (next != -1) next else 0
                }

                var outState = if (outputStart[state] < outputEnd[state]) state else dictLink[state]
                while (outState != -1) {
                    val endIdx = i + 1
                    val startIdx = endIdx - nodeLength[outState]
                    if ((startIdx == 0 || !text[startIdx - 1].isLetterOrDigit()) &&
                        (endIdx == textLen || !text[endIdx].isLetterOrDigit())
                    ) {
                        val oStart = outputStart[outState]
                        val oEnd = outputEnd[outState]
                        for (k in oStart until oEnd) {
                            val termIdx = outputTermIndices[k]
                            if (!matched[termIdx]) {
                                matched[termIdx] = true
                                matchCount++
                            }
                        }
                    }
                    outState = dictLink[outState]
                }

                if (matchCount == indexedTermCount) break
            }

            if (matchCount == 0) return emptyList()
            val result = ArrayList<GlossaryTerm>(matchCount)
            for (idx in terms.indices) {
                if (matched[idx]) {
                    result.add(terms[idx])
                }
            }
            return result
        }
    }

    /**
     * Builds an immutable [Index] over a defensive copy of [terms] for repeated multi-chunk matching.
     */
    fun buildIndex(terms: List<GlossaryTerm>): Index = Index(terms)

    /**
     * Matches terms that appear in [text], respecting word boundaries (non-letter/non-digit)
     * to avoid false positives (e.g. "cat" inside "category"), supporting compound terms and Unicode.
     */
    fun matchTerms(text: String, glossary: List<GlossaryTerm>): List<GlossaryTerm> {
        if (glossary.isEmpty() || text.isEmpty()) return emptyList()
        return glossary.filter { term ->
            val source = term.source.trim()
            if (source.isEmpty()) return@filter false

            var startIndex = 0
            while (startIndex < text.length) {
                val idx = text.indexOf(source, startIndex, ignoreCase = true)
                if (idx == -1) return@filter false

                val beforeOk = idx == 0 || !text[idx - 1].isLetterOrDigit()
                val endIdx = idx + source.length
                val afterOk = endIdx == text.length || !text[endIdx].isLetterOrDigit()

                if (beforeOk && afterOk) {
                    return@filter true
                }
                startIndex = idx + 1
            }
            false
        }
    }
}
