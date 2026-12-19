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
            setOf(
                ".MainActivity",
                ".widget.WidgetConfigActivity",
                ".widget.TrackkyWidgetReceiver",
                ".tile.TrackkyTile0",
                ".tile.TrackkyTile1",
                ".tile.TrackkyTile2",
            ),
            exported,
        )
    }

    @Test
    fun tileServices_requireSystemBindPermissionAndOnlyTheTileAction() {
        val doc =
            DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(
                File("src/main/AndroidManifest.xml"),
            )
        val ns = "http://schemas.android.com/apk/res/android"
        val services = doc.getElementsByTagName("service")
        assertEquals(3, services.length)
        for (i in 0 until services.length) {
            val e = services.item(i) as Element
            assertEquals("android.permission.BIND_QUICK_SETTINGS_TILE", e.getAttributeNS(ns, "permission"))
            val actions = e.getElementsByTagName("action")
            assertEquals(1, actions.length)
            assertEquals(
                "android.service.quicksettings.action.QS_TILE",
                (actions.item(0) as Element).getAttributeNS(ns, "name"),
            )
        }
    }

    @Test
    fun diagnosticsFileProvider_isNotExported_andOnlyCoversCacheDiag() {
        val ns = "http://schemas.android.com/apk/res/android"
        val builder = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
        val providers = builder.parse(File("src/main/AndroidManifest.xml")).getElementsByTagName("provider")
        assertEquals(1, providers.length)
        val p = providers.item(0) as Element
        assertEquals("androidx.core.content.FileProvider", p.getAttributeNS(ns, "name"))
        assertEquals("false", p.getAttributeNS(ns, "exported"))
        assertEquals("true", p.getAttributeNS(ns, "grantUriPermissions"))

        val paths = builder.parse(File("src/main/res/xml/diagnostics_file_paths.xml")).documentElement
        val children = (0 until paths.childNodes.length).map { paths.childNodes.item(it) }.filterIsInstance<Element>()
        assertEquals(1, children.size)
        assertEquals("cache-path", children[0].tagName)
        assertEquals("diag/", children[0].getAttribute("path"))
    }
}
