package dev.tentacle

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class NotificationIconTest {
    private fun drawable(name: String) = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
        setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    }.newDocumentBuilder().parse(File("src/main/res/drawable/$name.xml"))

    @Test fun `notifications and launcher reference the flip ball mark`() {
        for (name in listOf("ic_server", "ic_launcher")) {
            val items = drawable(name).getElementsByTagName("item")
            assertTrue((0 until items.length).any {
                (items.item(it) as Element).getAttributeNS(ANDROID_NAMESPACE, "drawable") ==
                    "@drawable/ic_flip_phone_ghost"
            }, "$name must share the flip ball mark")
        }
        // A launcher background would become a solid disc under notification alpha masking.
        val notification = drawable("ic_server")
        assertEquals(1, notification.getElementsByTagName("item").length)
        assertEquals(0, notification.getElementsByTagName("shape").length)
    }

    @Test fun `notification mark is white with transparent cell details`() {
        val paths = drawable("ic_flip_phone_ghost").getElementsByTagName("path")
        var hasCutouts = false
        for (index in 0 until paths.length) {
            val path = paths.item(index) as Element
            for (attribute in listOf("fillColor", "strokeColor")) {
                val color = path.getAttributeNS(ANDROID_NAMESPACE, attribute)
                assertTrue(color in setOf("", "#FFFFFFFF", "@android:color/transparent"),
                    "Notification details must use alpha rather than background-colored paint")
            }
            if (path.getAttributeNS(ANDROID_NAMESPACE, "fillType") == "evenOdd") {
                hasCutouts = path.getAttributeNS(ANDROID_NAMESPACE, "pathData").count { it == 'M' } > 1
            }
        }
        assertTrue(hasCutouts, "Cell details must survive Android's monochrome notification tint")
    }

    private companion object {
        const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"
    }
}
