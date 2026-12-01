package dev.tentacle

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.TimeZone

class DeviceEnvironmentTest {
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
