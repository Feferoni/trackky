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
                ".ui.setup.SetupLinkActivity",
                ".widget.WidgetConfigActivity",
                ".widget.TrackerWidgetReceiver",
                ".lockscreen.LockScreenBootReceiver",
                ".tile.TrackkyTile0",
                ".tile.TrackkyTile1",
                ".tile.TrackkyTile2",
            ),
            exported,
        )
    }

    @Test
    fun manifest_declaresTheLocalNetworkPermission() {
        val doc =
            DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(
                File("src/main/AndroidManifest.xml"),
            )
        val ns = "http://schemas.android.com/apk/res/android"
        val nodes = doc.getElementsByTagName("uses-permission")
        val names = (0 until nodes.length).map { (nodes.item(it) as Element).getAttributeNS(ns, "name") }
        assertEquals(true, "android.permission.ACCESS_LOCAL_NETWORK" in names)
    }

    @Test
    fun manifest_declaresExactlyTheExpectedPermissions() {
        val doc =
            DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(
                File("src/main/AndroidManifest.xml"),
            )
        val ns = "http://schemas.android.com/apk/res/android"
        val nodes = doc.getElementsByTagName("uses-permission")
        val names = (0 until nodes.length).map { (nodes.item(it) as Element).getAttributeNS(ns, "name") }.toSet()
        assertEquals(
            setOf(
                "android.permission.INTERNET",
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.CAMERA",
                "android.permission.ACCESS_LOCAL_NETWORK",
                "android.permission.FOREGROUND_SERVICE",
                "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
                "android.permission.POST_NOTIFICATIONS",
                "android.permission.RECEIVE_BOOT_COMPLETED",
            ),
            names,
        )
    }

    @Test
    fun tileServices_requireSystemBindPermissionAndOnlyTheTileAction() {
        val doc =
            DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(
                File("src/main/AndroidManifest.xml"),
            )
        val ns = "http://schemas.android.com/apk/res/android"
        val all = doc.getElementsByTagName("service")
        val declared = (0 until all.length).map { all.item(it) as Element }
        // WorkManager's foreground service is only declared to add its foreground type; it is not exported.
        val (work, services) =
            declared.partition {
                it.getAttributeNS(ns, "name") ==
                    "androidx.work.impl.foreground.SystemForegroundService"
            }
        assertEquals(1, work.size)
        assertEquals("", work.single().getAttributeNS(ns, "exported"))
        assertEquals(3, services.size)
        for (e in services) {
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

    @Test
    fun setupLinkActivity_hasOnlyTheTrackkySetupViewFilter() {
        val doc =
            DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(
                File("src/main/AndroidManifest.xml"),
            )
        val ns = "http://schemas.android.com/apk/res/android"
        val activities = doc.getElementsByTagName("activity")
        val setup =
            (0 until activities.length)
                .map { activities.item(it) as Element }
                .single { it.getAttributeNS(ns, "name") == ".ui.setup.SetupLinkActivity" }
        val filters = setup.getElementsByTagName("intent-filter")
        assertEquals(1, filters.length)
        val filter = filters.item(0) as Element

        fun names(tag: String) =
            (0 until filter.getElementsByTagName(tag).length)
                .map { (filter.getElementsByTagName(tag).item(it) as Element).getAttributeNS(ns, "name") }
        assertEquals(listOf("android.intent.action.VIEW"), names("action"))
        assertEquals(listOf("android.intent.category.DEFAULT"), names("category"))
        val data = filter.getElementsByTagName("data")
        assertEquals(1, data.length)
        assertEquals("trackky", (data.item(0) as Element).getAttributeNS(ns, "scheme"))
        assertEquals("setup", (data.item(0) as Element).getAttributeNS(ns, "host"))
    }

    @Test
    fun lockScreenReceivers_tapIsNotExported_bootHandlesOnlyBootAndUpdate() {
        val ns = "http://schemas.android.com/apk/res/android"
        val doc =
            DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(
                File("src/main/AndroidManifest.xml"),
            )
        val receivers = doc.getElementsByTagName("receiver")
        val byName =
            (0 until receivers.length)
                .map {
                    receivers.item(it) as Element
                }.associateBy { it.getAttributeNS(ns, "name") }
        assertEquals("false", byName.getValue(".lockscreen.LockScreenTapReceiver").getAttributeNS(ns, "exported"))
        assertEquals(
            0,
            byName.getValue(".lockscreen.LockScreenTapReceiver").getElementsByTagName("intent-filter").length,
        )
        val boot = byName.getValue(".lockscreen.LockScreenBootReceiver")
        val actions = boot.getElementsByTagName("action")
        assertEquals(
            setOf("android.intent.action.BOOT_COMPLETED", "android.intent.action.MY_PACKAGE_REPLACED"),
            (0 until actions.length).map { (actions.item(it) as Element).getAttributeNS(ns, "name") }.toSet(),
        )
    }
}
