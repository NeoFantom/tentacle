package dev.tentacle.feed

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NotificationListenerHealthTest {
    @Test
    fun `rebinds only when wanted granted and disconnected`() {
        val cases = listOf(true, false).flatMap { wanted ->
            listOf(true, false).flatMap { granted ->
                listOf(true, false).map { connected -> Triple(wanted, granted, connected) }
            }
        }
        cases.forEach { (wanted, granted, connected) ->
            assertEquals(wanted && granted && !connected,
                NotificationListenerHealth.shouldRebind(wanted, granted, connected), "$wanted $granted $connected")
        }
    }
}
