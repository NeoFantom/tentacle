package dev.tentacle

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class StringsTest {
    private fun strings(folder: String): Map<String, String> {
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        val nodes = factory.newDocumentBuilder().parse(File("src/main/res/$folder/strings.xml"))
            .getElementsByTagName("string")
        val result = linkedMapOf<String, String>()
        for (index in 0 until nodes.length) {
            val element = nodes.item(index) as org.w3c.dom.Element
            val key = element.getAttribute("name")
            assertFalse(element.textContent.isBlank(), "$folder/$key is empty")
            assertNull(result.put(key, element.textContent), "$folder/$key is duplicated")
        }
        return result
    }

    @Test fun `English and Simplified Chinese resources are complete`() {
        assertEquals(strings("values").keys, strings("values-zh-rCN").keys)
    }

    @Test fun `local address labels do not claim the computer shares the phone network`() {
        val english = strings("values")
        val chinese = strings("values-zh-rCN")

        assertEquals("Phone local network", english["way_lan"])
        assertEquals("手机本地网络", chinese["way_lan"])
        assertEquals("File server running", english["status_ready_title"])
        assertEquals("文件服务已运行", chinese["status_ready_title"])
        assertTrue(english.getValue("way_lan_note").contains("not checked"))
        assertTrue(english.getValue("way_lan_note").contains("same network"))
        assertTrue(chinese.getValue("way_lan_note").contains("未验证"))
        assertTrue(chinese.getValue("way_lan_note").contains("同一网络"))
    }
    @Test fun `flip headers describe service and console readiness in both languages`() {
        val english = strings("values")
        val chinese = strings("values-zh-rCN")
        // The status pill stays short enough for the left column of a 360dp-wide bar.
        for (key in listOf("pill_running", "pill_stopped", "pill_failed", "face_pill_unreachable", "face_connecting")) {
            assertTrue(english.getValue(key).length <= 13, key)
            assertTrue(chinese.getValue(key).length <= 5, key)
        }
        assertEquals("运行中", chinese["pill_running"])
        assertEquals("Connecting…", english["face_connecting"])
        assertEquals("正在连接…", chinese["face_connecting"])
        assertEquals("无法连接控制台", chinese["face_console_unreachable"])
        assertNotEquals(english["flip_to_phone"], english["flip_to_console"])
        assertNotEquals(chinese["flip_to_phone"], chinese["flip_to_console"])
    }
}
