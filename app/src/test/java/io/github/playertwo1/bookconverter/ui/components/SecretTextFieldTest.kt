package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test

class SecretTextFieldTest {

    @Test
    fun multilineTransformationMasksCharactersAndPreservesLf() {
        val transformation = MultilinePasswordVisualTransformation()
        val input = "sk-first\nsk-second\nsk-third"

        val transformed = transformation.filter(AnnotatedString(input))

        assertEquals("••••••••\n•••••••••\n••••••••", transformed.text.text)
        assertEquals(input.length, transformed.text.length)
        assertSame(OffsetMapping.Identity, transformed.offsetMapping)
    }

    @Test
    fun multilineTransformationPreservesCrLfAndEmptyLines() {
        val transformation = MultilinePasswordVisualTransformation()
        val input = "\nsk-1\r\n\r\nsk-22\n"

        val transformed = transformation.filter(AnnotatedString(input))

        assertEquals("\n••••\r\n\r\n•••••\n", transformed.text.text)
        assertEquals(input.length, transformed.text.length)
        assertSame(OffsetMapping.Identity, transformed.offsetMapping)
    }

    @Test
    fun multilineTransformationHandlesEmptyAndWhitespaceOnlyInputs() {
        val transformation = MultilinePasswordVisualTransformation()

        assertEquals("", transformation.filter(AnnotatedString("")).text.text)
        assertEquals("\n\r\n", transformation.filter(AnnotatedString("\n\r\n")).text.text)
        assertEquals("•••\n••", transformation.filter(AnnotatedString("   \n  ")).text.text)
    }

    @Test
    fun multilineTransformationImplementsValueEquality() {
        assertEquals(
            MultilinePasswordVisualTransformation(),
            MultilinePasswordVisualTransformation('\u2022'),
        )
        assertEquals(
            MultilinePasswordVisualTransformation().hashCode(),
            MultilinePasswordVisualTransformation('\u2022').hashCode(),
        )
        assertNotEquals(
            MultilinePasswordVisualTransformation('\u2022'),
            MultilinePasswordVisualTransformation('*'),
        )
    }
}
