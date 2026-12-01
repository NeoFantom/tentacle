package dev.tentacle.core

enum class CardFlipDirection {
    TO_PHONE,
    TO_CONSOLE,
}

data class CardFlipPhase(
    val startDegrees: Float,
    val endDegrees: Float,
    val durationMs: Long,
)

data class CardFlipMotion(
    val outgoing: CardFlipPhase,
    val incoming: CardFlipPhase,
) {
    val totalDurationMs: Long get() = outgoing.durationMs + incoming.durationMs
}

/** Returns the two rotations on either side of the face swap at the card's edge. */
fun cardFlipMotion(direction: CardFlipDirection): CardFlipMotion {
    val outgoingEdge = if (direction == CardFlipDirection.TO_PHONE) 90f else -90f
    return CardFlipMotion(
        outgoing = CardFlipPhase(0f, outgoingEdge, CARD_FLIP_PHASE_DURATION_MS),
        incoming = CardFlipPhase(-outgoingEdge, 0f, CARD_FLIP_PHASE_DURATION_MS),
    )
}

const val CARD_FLIP_PHASE_DURATION_MS = 225L
const val CARD_FLIP_TOTAL_DURATION_MS = CARD_FLIP_PHASE_DURATION_MS * 2
