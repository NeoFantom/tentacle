package dev.tentacle.console

/** A fresh native intent has no restored face; an explicit test request may open setup. */
internal fun consoleStartsInFront(
    configured: Boolean,
    launcher: Boolean,
    restoredConsole: Boolean? = null,
    requestedConsole: Boolean? = null,
    pendingNotes: Boolean = false,
): Boolean = !pendingNotes && (requestedConsole ?: restoredConsole ?: (configured && launcher))
