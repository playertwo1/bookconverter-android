package io.github.playertwo1.bookconverter.core.epub

/** Removes code points that are illegal in XML 1.0 documents. */
fun sanitizeXml10(value: String): String = buildString {
    value.codePoints().forEach { codePoint ->
        if (isValidXml10CodePoint(codePoint)) {
            appendCodePoint(codePoint)
        }
    }
}

/** Escapes the five predefined XML entities (`&`, `<`, `>`, `"`, and `'`). */
fun escapeXml(value: String): String = buildString(value.length) {
    for (ch in value) {
        when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            else -> append(ch)
        }
    }
}

private fun isValidXml10CodePoint(codePoint: Int): Boolean = when (codePoint) {
    0x9,
    0xA,
    0xD,
    in 0x20..0xD7FF,
    in 0xE000..0xFFFD,
    in 0x10000..0x10FFFF,
    -> true
    else -> false
}
