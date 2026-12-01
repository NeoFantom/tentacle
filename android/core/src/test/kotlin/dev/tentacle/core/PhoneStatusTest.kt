package dev.tentacle.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PhoneStatusTest {
    @Test
    fun `serializes complete status with stable field order`() {
        val status = PhoneStatus(
            device = "Example Phone",
            app = "1.2.3",
            lang = "zh",
            running = true,
            paths = listOf("lan", "tailnet", "tunnel"),
            alerts = 2,
            update = "1.3.0",
        )

        assertEquals(
            "{\"v\":1,\"device\":\"Example Phone\",\"app\":\"1.2.3\",\"lang\":\"zh\",\"running\":true," +
                "\"paths\":[\"lan\",\"tailnet\",\"tunnel\"],\"alerts\":2,\"update\":\"1.3.0\"," +
                "\"attention\":[{\"kind\":\"alerts\",\"count\":2},{\"kind\":\"update\",\"version\":\"1.3.0\"}]}",
            status.toJson(),
        )
    }

    @Test
    fun `attention is ordered by urgency and stopped hides offline`() {
        val stopped = status(running = false, paths = emptyList(), alerts = 3, update = "2.0", connectionError = true)
        assertEquals(
            listOf(
                mapOf("kind" to "alerts", "count" to 3L),
                mapOf("kind" to "stopped"),
                mapOf("kind" to "update", "version" to "2.0"),
            ),
            stopped.attention(),
        )
    }

    @Test
    fun `offline covers no live path and enabled connection errors`() {
        assertEquals(listOf(mapOf("kind" to "offline")), status(paths = emptyList()).attention())
        assertEquals(listOf(mapOf("kind" to "offline")),
            status(paths = listOf("lan"), connectionError = true).attention())
        assertEquals(emptyList<Any>(), status(paths = listOf("lan"), alerts = 0, update = null).attention())
    }

    private fun status(
        running: Boolean = true,
        paths: List<String> = listOf("lan"),
        alerts: Int = 0,
        update: String? = null,
        connectionError: Boolean = false,
    ) = PhoneStatus("Phone", "1.0", "en", running, paths, alerts, update, connectionError)

    @Suppress("UNCHECKED_CAST")
    private fun PhoneStatus.attention(): List<Map<String, Any?>> =
        (Json.parse(toJson()) as Map<String, Any?>)["attention"] as List<Map<String, Any?>>
}
