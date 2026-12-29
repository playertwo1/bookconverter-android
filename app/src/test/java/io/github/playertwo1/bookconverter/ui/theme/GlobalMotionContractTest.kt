package io.github.playertwo1.bookconverter.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalMotionContractTest {

    @Test
    fun motionDurationsStayWithinD14Ranges() {
        val motion = BookconverterMotion()
        assertTrue(
            "fastFeedbackMs (${motion.fastFeedbackMs}) must be in 100..150 ms",
            motion.fastFeedbackMs in 100..150,
        )
        assertTrue(
            "stateChangeMs (${motion.stateChangeMs}) must be in 120..180 ms",
            motion.stateChangeMs in 120..180,
        )
        assertTrue(
            "expansionMs (${motion.expansionMs}) must be in 180..240 ms",
            motion.expansionMs in 180..240,
        )
        assertTrue(
            "navigationMs (${motion.navigationMs}) must be in 200..300 ms",
            motion.navigationMs in 200..300,
        )
    }

    @Test
    fun reducedMotionForcesAllDurationsToZero() {
        val motion = BookconverterMotion()
        val durations = listOf(
            motion.fastFeedbackMs,
            motion.stateChangeMs,
            motion.expansionMs,
            motion.navigationMs,
        )
        durations.forEach { duration ->
            assertEquals(0, motion.durationOrZero(duration, reducedMotion = true))
            assertEquals(duration, motion.durationOrZero(duration, reducedMotion = false))
        }
    }
}
