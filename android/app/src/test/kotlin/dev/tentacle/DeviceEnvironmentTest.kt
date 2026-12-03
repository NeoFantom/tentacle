package dev.tentacle

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.TimeZone

class DeviceEnvironmentTest {
    @Test fun `vendor device name takes precedence over the global model label`() {
        assertEquals("我的手机", DeviceEnvironment.ownerName(
            systemName = { "  我的手机  " },
            globalName = { "Example Phone 2" },
        ))
    }

    @Test fun `global device name is used when vendor setting is missing or blank`() {
        for (vendor in listOf(null, "", "  ")) {
            assertEquals("My phone", DeviceEnvironment.ownerName({ vendor }, { " My phone " }))
        }
    }

    @Test fun `unreadable settings do not prevent a name fallback`() {
        assertEquals("My phone", DeviceEnvironment.ownerName(
            { throw SecurityException("Setting unavailable") }, { "My phone" },
        ))
        assertNull(DeviceEnvironment.ownerName({ null }, { "  " }))
        assertNull(DeviceEnvironment.ownerName(
            { throw SecurityException("Setting unavailable") },
            { throw SecurityException("Setting unavailable") },
        ))
    }

    @Test fun `device name is read again after a system rename`() {
        var current = "My phone"
        val read = { current }
        assertEquals("My phone", DeviceEnvironment.ownerName(read, { null }))
        current = "我的手机"
        assertEquals("我的手机", DeviceEnvironment.ownerName(read, { null }))
    }

    @Test
    fun `timezone id follows the system default`() {
        val original = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Asia/Shanghai"))
            assertEquals("Asia/Shanghai", DeviceEnvironment.timezoneId)
        } finally {
            TimeZone.setDefault(original)
        }
    }

    @Test fun `device name does not repeat manufacturer already in model`() {
        assertEquals("Example Phone 2", DeviceEnvironment.deviceName("Example", "Example Phone 2"))
        assertEquals("Example Phone 2", DeviceEnvironment.deviceName("example", "Example Phone 2"))
        assertEquals("Example Phone 2", DeviceEnvironment.deviceName("Example", "Phone 2"))
    }
}
