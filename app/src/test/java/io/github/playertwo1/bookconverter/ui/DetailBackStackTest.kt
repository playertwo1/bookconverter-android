package io.github.playertwo1.bookconverter.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DetailBackStackTest {

    private class CountingViewModel : ViewModel() {
        var clearedCount = 0
            private set

        override fun onCleared() {
            clearedCount++
        }
    }

    private fun ViewModelStoreOwner.countingVm(key: String): CountingViewModel = ViewModelProvider(
        this,
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = CountingViewModel() as T
        },
    )[key, CountingViewModel::class.java]

    @Test
    fun pushAndPopUnwindsMultiHopHistoryInReverseOrder() {
        var stack: List<DetailDestination> = emptyList()

        stack = pushDetailDestination(stack, DetailDestination.Book(1L))
        stack = pushDetailDestination(stack, DetailDestination.Series(10L))
        stack = pushDetailDestination(stack, DetailDestination.Book(2L))

        assertEquals(
            listOf(
                DetailDestination.Book(1L),
                DetailDestination.Series(10L),
                DetailDestination.Book(2L),
            ),
            stack,
        )

        stack = popDetailDestination(stack)
        assertEquals(listOf(DetailDestination.Book(1L), DetailDestination.Series(10L)), stack)

        stack = popDetailDestination(stack)
        assertEquals(listOf(DetailDestination.Book(1L)), stack)

        stack = popDetailDestination(stack)
        assertTrue(stack.isEmpty())

        // Popping an empty stack is a safe no-op.
        assertTrue(popDetailDestination(stack).isEmpty())
    }

    @Test
    fun pushPreventsDuplicateConsecutiveEntries() {
        val initial = listOf(DetailDestination.Book(7L))
        assertEquals(initial, pushDetailDestination(initial, DetailDestination.Book(7L)))

        val withSeries = pushDetailDestination(initial, DetailDestination.Series(3L))
        assertEquals(withSeries, pushDetailDestination(withSeries, DetailDestination.Series(3L)))
    }

    @Test
    fun pushCollapsesRepeatedBookSeriesCycles() {
        var stack: List<DetailDestination> = emptyList()
        repeat(10) {
            stack = pushDetailDestination(stack, DetailDestination.Book(1L))
            stack = pushDetailDestination(stack, DetailDestination.Series(10L))
        }

        assertEquals(
            listOf(DetailDestination.Book(1L), DetailDestination.Series(10L)),
            stack,
        )

        stack = pushDetailDestination(stack, DetailDestination.Book(1L))
        assertEquals(
            listOf(DetailDestination.Series(10L), DetailDestination.Book(1L)),
            stack,
        )
    }

    @Test
    fun pushCapsStackDepthToMaxDepth() {
        var stack: List<DetailDestination> = emptyList()
        for (id in 1L..30L) {
            stack = pushDetailDestination(stack, DetailDestination.Book(id), maxDepth = 5)
        }

        assertEquals(
            listOf(
                DetailDestination.Book(26L),
                DetailDestination.Book(27L),
                DetailDestination.Book(28L),
                DetailDestination.Book(29L),
                DetailDestination.Book(30L),
            ),
            stack,
        )
    }

    @Test
    fun encodeAndDecodeRoundTripPreservesOrderAndIgnoresMalformedEntries() {
        val original = listOf(
            DetailDestination.Series(4L),
            DetailDestination.Book(12L),
            DetailDestination.Series(9L),
            DetailDestination.Book(15L),
        )
        val encoded = encodeDetailBackStack(original)
        assertEquals(listOf("series:4", "book:12", "series:9", "book:15"), encoded)
        assertEquals(original, decodeDetailBackStack(encoded))

        val withGarbage = listOf("book:1", "invalid", "unknown:2", "series:notanumber", "series:5")
        assertEquals(
            listOf(DetailDestination.Book(1L), DetailDestination.Series(5L)),
            decodeDetailBackStack(withGarbage),
        )
    }

    @Test
    fun activeDetailStoreKeysKeepsStackedBookStoresAliveAndClearsOnPop() {
        val registry = ScreenStoreRegistry()
        val book1Key = ScreenStoreKeys.verify(1L)
        val book2Key = ScreenStoreKeys.verify(2L)

        var stack = listOf<DetailDestination>(DetailDestination.Book(1L))
        val vm1 = registry.ownerFor(book1Key).countingVm(book1Key)
        registry.syncActiveKeys(
            activeDetailStoreKeys(
                detailBackStack = stack,
                transitionCurrent = stack.lastOrNull(),
                transitionTarget = stack.lastOrNull(),
                translateBookId = null,
                translateBookIds = emptyList(),
                reviewJobId = null,
            ),
        )
        assertEquals(0, vm1.clearedCount)

        // Forward navigate Book(1) -> Series(10) -> Book(2): Book(1)'s ViewModel survives.
        stack = pushDetailDestination(stack, DetailDestination.Series(10L))
        stack = pushDetailDestination(stack, DetailDestination.Book(2L))
        val vm2 = registry.ownerFor(book2Key).countingVm(book2Key)
        registry.syncActiveKeys(
            activeDetailStoreKeys(
                detailBackStack = stack,
                transitionCurrent = stack.lastOrNull(),
                transitionTarget = stack.lastOrNull(),
                translateBookId = null,
                translateBookIds = emptyList(),
                reviewJobId = null,
            ),
        )
        assertEquals(0, vm1.clearedCount)
        assertEquals(0, vm2.clearedCount)
        assertSame(vm1, registry.ownerFor(book1Key).countingVm(book1Key))

        // Pop Book(2): vm2 clears, vm1 stays alive.
        stack = popDetailDestination(stack)
        registry.syncActiveKeys(
            activeDetailStoreKeys(
                detailBackStack = stack,
                transitionCurrent = stack.lastOrNull(),
                transitionTarget = stack.lastOrNull(),
                translateBookId = null,
                translateBookIds = emptyList(),
                reviewJobId = null,
            ),
        )
        assertEquals(1, vm2.clearedCount)
        assertEquals(0, vm1.clearedCount)
        assertEquals(setOf(book1Key), registry.activeKeys)

        // Pop Series(10) and Book(1): vm1 clears.
        stack = popDetailDestination(popDetailDestination(stack))
        registry.syncActiveKeys(
            activeDetailStoreKeys(
                detailBackStack = stack,
                transitionCurrent = null,
                transitionTarget = null,
                translateBookId = null,
                translateBookIds = emptyList(),
                reviewJobId = null,
            ),
        )
        assertEquals(1, vm1.clearedCount)
        assertTrue(registry.activeKeys.isEmpty())
    }
}
