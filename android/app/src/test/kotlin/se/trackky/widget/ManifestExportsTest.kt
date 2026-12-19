package se.trackky.widget

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Guards the exported components of the source manifest: nothing beyond what the system needs. */
class ManifestExportsTest {
    @Test
    fun exportedComponents_areLauncherWidgetReceiverAndConfigureOnly() {
        val file = File("src/main/AndroidManifest.xml")
        val doc =
            DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(
                file,
            )
        val ns = "http://schemas.android.com/apk/res/android"
        val exported = mutableSetOf<String>()
        for (tag in listOf("activity", "service", "receiver", "provider", "activity-alias")) {
            val nodes = doc.getElementsByTagName(tag)
            for (i in 0 until nodes.length) {
                val e = nodes.item(i) as Element
                if (e.getAttributeNS(ns, "exported") == "true") exported += e.getAttributeNS(ns, "name")
            }
        }
        assertEquals(
            setOf(".MainActivity", ".widget.WidgetConfigActivity", ".widget.TrackkyWidgetReceiver"),
            exported,
        )
    }
}
