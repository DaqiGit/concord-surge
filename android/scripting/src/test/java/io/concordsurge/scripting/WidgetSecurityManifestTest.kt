package io.concordsurge.scripting

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class WidgetSecurityManifestTest {

    @Test
    fun internalWidgetActionsLiveInNonExportedReceiverAndProviderOnlyReceivesAppWidgetActions() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("scripting/src/main/AndroidManifest.xml"),
            File("android/scripting/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.isFile }
        assertNotNull("Could not locate scripting AndroidManifest.xml", manifestFile)

        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile!!)
        val receivers = doc.getElementsByTagName("receiver")

        var providerElem: Element? = null
        var actionReceiverElem: Element? = null
        for (i in 0 until receivers.length) {
            val el = receivers.item(i) as Element
            when (el.getAttribute("android:name")) {
                ".widget.ScriptWidgetProvider" -> providerElem = el
                ".widget.ScriptWidgetActionReceiver" -> actionReceiverElem = el
            }
        }

        assertNotNull("ScriptWidgetProvider must be declared", providerElem)
        assertNotNull("ScriptWidgetActionReceiver must be declared", actionReceiverElem)

        assertEquals("true", providerElem!!.getAttribute("android:exported"))
        assertEquals("false", actionReceiverElem!!.getAttribute("android:exported"))

        fun actionsOf(el: Element): Set<String> {
            val nodes = el.getElementsByTagName("action")
            return (0 until nodes.length)
                .map { (nodes.item(it) as Element).getAttribute("android:name") }
                .toSet()
        }

        val providerActions = actionsOf(providerElem)
        assertTrue("Provider must handle APPWIDGET_UPDATE", "android.appwidget.action.APPWIDGET_UPDATE" in providerActions)
        assertFalse(
            "Exported provider must NOT declare internal ACTION_REFRESH_WIDGET",
            "io.concordsurge.scripting.ACTION_REFRESH_WIDGET" in providerActions,
        )
        assertFalse(
            "Exported provider must NOT declare internal ACTION_PIN_CONFIRMED",
            "io.concordsurge.scripting.ACTION_PIN_CONFIRMED" in providerActions,
        )

        val internalActions = actionsOf(actionReceiverElem)
        assertTrue(
            "Internal receiver must handle MY_PACKAGE_REPLACED so upgraded widgets rebind click PendingIntents",
            "android.intent.action.MY_PACKAGE_REPLACED" in internalActions,
        )
    }
}
