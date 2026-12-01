package dev.tentacle.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CardFlipTest {
    @Test
    fun `phone flip turns right and enters from the opposite edge`() {
        val motion = cardFlipMotion(CardFlipDirection.TO_PHONE)

        assertEquals(0f, motion.outgoing.startDegrees)
        assertEquals(90f, motion.outgoing.endDegrees)
        assertEquals(-90f, motion.incoming.startDegrees)
        assertEquals(0f, motion.incoming.endDegrees)
    }

    @Test
    fun `console flip turns left and enters from the opposite edge`() {
        val motion = cardFlipMotion(CardFlipDirection.TO_CONSOLE)

        assertEquals(0f, motion.outgoing.startDegrees)
        assertEquals(-90f, motion.outgoing.endDegrees)
        assertEquals(90f, motion.incoming.startDegrees)
        assertEquals(0f, motion.incoming.endDegrees)
    }

    @Test
    fun `both phases meet edge-on and split the total duration evenly`() {
        CardFlipDirection.entries.forEach { direction ->
            val motion = cardFlipMotion(direction)

            assertEquals(90f, kotlin.math.abs(motion.outgoing.endDegrees))
            assertEquals(-motion.outgoing.endDegrees, motion.incoming.startDegrees)
            assertEquals(CARD_FLIP_PHASE_DURATION_MS, motion.outgoing.durationMs)
            assertEquals(CARD_FLIP_PHASE_DURATION_MS, motion.incoming.durationMs)
            assertEquals(CARD_FLIP_TOTAL_DURATION_MS, motion.totalDurationMs)
            assertEquals(450L, motion.totalDurationMs)
        }
    }
}
