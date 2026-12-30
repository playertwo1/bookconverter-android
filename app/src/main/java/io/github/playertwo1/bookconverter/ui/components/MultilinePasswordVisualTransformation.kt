package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

/**
 * Masks every character except line breaks (`\n` and `\r`) with [mask], preserving
 * 1:1 character offsets via [OffsetMapping.Identity] so cursor placement and selection
 * stay exact in multi-line secret inputs.
 */
internal class MultilinePasswordVisualTransformation(
    private val mask: Char = '\u2022',
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val masked = buildString(text.text.length) {
            for (ch in text.text) {
                append(if (ch == '\n' || ch == '\r') ch else mask)
            }
        }
        return TransformedText(
            text = AnnotatedString(masked),
            offsetMapping = OffsetMapping.Identity,
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is MultilinePasswordVisualTransformation) return false
        return mask == other.mask
    }

    override fun hashCode(): Int = mask.hashCode()
}
