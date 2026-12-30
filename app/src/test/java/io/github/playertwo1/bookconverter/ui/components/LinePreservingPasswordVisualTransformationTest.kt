package io.github.playertwo1.bookconverter.ui.components

import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class LinePreservingPasswordVisualTransformationTest {

    @Test
    fun masksCharactersWhilePreservingNewlinesAndCarriageReturns() {
        val transformation = LinePreservingPasswordVisualTransformation()
        val input = "line1-secret\nline2\r\nline3"
        val result = transformation.filter(AnnotatedString(input))

        assertEquals("••••••••••••\n•••••\r\n•••••", result.text.text)
        assertEquals(input.length, result.text.text.length)

        for (i in 0..input.length) {
            assertEquals(i, result.offsetMapping.originalToTransformed(i))
            assertEquals(i, result.offsetMapping.transformedToOriginal(i))
        }
    }

    @Test
    fun handlesEmptyAndTrailingNewlineInputs() {
        val transformation = LinePreservingPasswordVisualTransformation(mask = '*')

        assertEquals("", transformation.filter(AnnotatedString("")).text.text)
        assertEquals("\n\n", transformation.filter(AnnotatedString("\n\n")).text.text)
        assertEquals("***\n", transformation.filter(AnnotatedString("abc\n")).text.text)
    }

    @Test
    fun equalsAndHashCodeRespectMaskCharacter() {
        val defaultA = LinePreservingPasswordVisualTransformation()
        val defaultB = LinePreservingPasswordVisualTransformation('\u2022')
        val custom = LinePreservingPasswordVisualTransformation('*')

        assertEquals(defaultA, defaultB)
        assertEquals(defaultA.hashCode(), defaultB.hashCode())
        assertNotEquals(defaultA, custom)
    }
}
