package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

/**
 * Masks every character except line breaks (`\n`, `\r`) with [mask], preserving
 * multi-line structure and 1:1 cursor offsets via [OffsetMapping.Identity].
 */
class LinePreservingPasswordVisualTransformation(
    val mask: Char = '\u2022',
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val raw = text.text
        val masked = buildString(raw.length) {
            for (ch in raw) {
                append(if (ch == '\n' || ch == '\r') ch else mask)
            }
        }
        return TransformedText(AnnotatedString(masked), OffsetMapping.Identity)
    }

    override fun equals(other: Any?): Boolean = this === other ||
        (other is LinePreservingPasswordVisualTransformation && mask == other.mask)

    override fun hashCode(): Int = mask.hashCode()
}
