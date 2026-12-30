package io.github.playertwo1.bookconverter.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class AppScaffoldDetailStackTest {

    @Test
    fun pushAndPopFollowLifoOrderAcrossBookAndSeries() {
        var stack = emptyList<DetailEntry>()
        stack = pushDetailEntry(stack, DetailEntry.Series(10L))
        stack = pushDetailEntry(stack, DetailEntry.Book(42L))
        assertEquals(listOf(DetailEntry.Series(10L), DetailEntry.Book(42L)), stack)

        stack = popDetailEntry(stack)
        assertEquals(listOf(DetailEntry.Series(10L)), stack)

        stack = popDetailEntry(stack)
        assertEquals(emptyList<DetailEntry>(), stack)

        // Popping an empty stack is a safe no-op.
        assertEquals(emptyList<DetailEntry>(), popDetailEntry(stack))
    }

    @Test
    fun pushingDuplicateTopEntryIsNoOp() {
        val initial = listOf(DetailEntry.Book(1L), DetailEntry.Series(2L))
        assertEquals(initial, pushDetailEntry(initial, DetailEntry.Series(2L)))
    }

    @Test
    fun pushingExistingAncestorCollapsesCycle() {
        val initial = listOf(
            DetailEntry.Series(1L),
            DetailEntry.Book(10L),
            DetailEntry.Series(2L),
            DetailEntry.Book(20L),
        )
        val collapsed = pushDetailEntry(initial, DetailEntry.Book(10L))
        assertEquals(listOf(DetailEntry.Series(1L), DetailEntry.Book(10L)), collapsed)
    }

    @Test
    fun stackCapsDepthByDroppingOldestEntries() {
        var stack = emptyList<DetailEntry>()
        for (i in 1L..20L) {
            stack = pushDetailEntry(stack, DetailEntry.Book(i), maxDepth = 5)
        }
        assertEquals(5, stack.size)
        assertEquals(
            listOf(16L, 17L, 18L, 19L, 20L).map(DetailEntry::Book),
            stack,
        )
    }
}
