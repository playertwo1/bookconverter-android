package io.github.playertwo1.bookconverter.ui.series

import org.junit.Assert.assertEquals
import org.junit.Test

class BookMetadataLookupDismissRoutingTest {

    @Test
    fun dismissDuringReviewStepClearsCandidateWithoutCancelingOrDismissing() {
        var clearCount = 0
        var cancelCount = 0
        var dismissCount = 0

        handleBookMetadataLookupDismiss(
            hasPickedCandidate = true,
            onClearPickedCandidate = { clearCount++ },
            onCancelSearch = { cancelCount++ },
            onDismiss = { dismissCount++ },
        )

        assertEquals(1, clearCount)
        assertEquals(0, cancelCount)
        assertEquals(0, dismissCount)
    }

    @Test
    fun dismissDuringSearchStepCancelsSearchAndDismissesDialog() {
        var clearCount = 0
        var cancelCount = 0
        var dismissCount = 0

        handleBookMetadataLookupDismiss(
            hasPickedCandidate = false,
            onClearPickedCandidate = { clearCount++ },
            onCancelSearch = { cancelCount++ },
            onDismiss = { dismissCount++ },
        )

        assertEquals(0, clearCount)
        assertEquals(1, cancelCount)
        assertEquals(1, dismissCount)
    }
}
