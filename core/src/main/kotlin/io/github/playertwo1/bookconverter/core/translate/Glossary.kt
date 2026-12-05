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
  fun formatDesktopTxt(terms: List<GlossaryTerm>): String {
    return terms.joinToString("\n") { term ->
      val line = "${term.source} → ${term.target}"
      val note = term.notes?.let(::oneLineNote)?.takeIf { it.isNotEmpty() }
      if (note == null) line else "$line # $note"
    }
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
  fun serializeSnapshot(terms: List<GlossaryTerm>): String {
    return terms.joinToString("\n") { "${it.source} → ${it.target}" }
  }

  fun parseSnapshot(snapshot: String?): List<GlossaryTerm> =
    if (snapshot.isNullOrBlank()) emptyList() else parseLines(snapshot, inlineNotes = false).terms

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
  private fun oneLineNote(note: String): String =
    note.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ').trim()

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
