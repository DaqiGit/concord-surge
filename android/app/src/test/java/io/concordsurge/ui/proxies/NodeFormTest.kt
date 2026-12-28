package io.concordsurge.ui.proxies

import io.concordsurge.shared.model.NodeReferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeFormTest {

    private fun form() = NodeForm(mutableMapOf(), mutableMapOf(), mutableMapOf())
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun protocolsWithoutAFormAreNotTakenForSnell() {
        for (type in listOf("anytls", "ssh", "mieru", "masque", "", null)) assertNull(type, ProxyProtocol.fromWire(type))
        assertEquals(ProxyProtocol.SS, ProxyProtocol.fromWire("Shadowsocks"))
        assertEquals(ProxyProtocol.VLESS, ProxyProtocol.fromWire(" VLESS "))
    }

    @Test
    fun aNewVlessNodeIsSavedWithTheTlsItShows() {
        val form = form()
        form.startNew(ProxyProtocol.SNELL)
        form.setField("name", "n")
        form.setField("psk", "secret")
        form.switchProtocol(ProxyProtocol.SNELL, ProxyProtocol.VLESS)
        val (patch, removed) = form.patch(isEditing = false, protocol = ProxyProtocol.VLESS)
        assertEquals(json("""{"type":"vless","name":"n","port":443,"network":"tcp","tls":true,"udp":true}"""), patch)
        assertTrue(removed.isEmpty())
    }

    @Test
    fun defaultPortFollowsTheProtocolButACustomOneStays() {
        val form = form()
        form.startNew(ProxyProtocol.SNELL)
        form.switchProtocol(ProxyProtocol.SNELL, ProxyProtocol.SS)
        assertEquals("8388", form.fields["port"])
        form.setField("port", "9999")
        form.switchProtocol(ProxyProtocol.SS, ProxyProtocol.SOCKS5)
        assertEquals("9999", form.fields["port"])
    }

    @Test
    fun switchingAnExistingNodeWritesDefaultsAndMovesTheServerName() {
        val form = form()
        form.load(json("""{"name":"t","type":"trojan","server":"s","port":1,"password":"p","sni":"x.com"}"""))
        form.switchProtocol(ProxyProtocol.TROJAN, ProxyProtocol.VLESS)
        val (patch, _) = form.patch(isEditing = true, protocol = ProxyProtocol.VLESS)
        assertEquals(json("""{"servername":"x.com","type":"vless","tls":true,"udp":true,"network":"tcp"}"""), patch)
    }

    @Test
    fun switchingBackRestoresTheStoredValuesAndConvertsNothing() {
        val form = form()
        form.load(json("""{"name":"s","type":"snell","server":"s","port":1,"psk":"k","version":4,"obfs-opts":{"mode":"tls"}}"""))
        form.setField("server", "edited")
        form.switchProtocol(ProxyProtocol.SNELL, ProxyProtocol.VLESS)
        assertNull(form.fields["version"])
        form.switchProtocol(ProxyProtocol.VLESS, ProxyProtocol.SNELL)
        assertEquals("4", form.fields["version"])
        assertEquals("k", form.fields["psk"])
        assertEquals("tls", form.fields["obfs-opts.mode"])
        val (patch, removed) = form.patch(isEditing = true, protocol = ProxyProtocol.SNELL)
        assertEquals("edited", patch["server"]?.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        assertNull(patch["type"])
        assertTrue(removed.isEmpty())
    }

    @Test
    fun onlyTouchedFieldsOfAnExistingNodeAreWritten() {
        val form = form()
        form.load(json("""{"name":"v","type":"vless","server":"s","port":1,"uuid":"u","flow":"f","ws-opts":{"headers":{"Host":"h"}}}"""))
        assertEquals("h", form.fields["ws-opts.headers.Host"])
        form.setField("flow", "")
        form.setField("ws-opts.headers.Host", "h2")
        val (patch, removed) = form.patch(isEditing = true, protocol = ProxyProtocol.VLESS)
        assertEquals(json("""{"ws-opts":{"headers":{"Host":"h2"}}}"""), patch)
        assertEquals(listOf("flow"), removed)
    }

    @Test
    fun deletionTextNamesWhatChanges() {
        assertEquals("确定删除节点「n」？", describeDeletion("n", NodeReferences()))
        val text = describeDeletion(
            "n",
            NodeReferences(groups = listOf("G"), rules = List(7) { "DOMAIN,$it,n" }, dialers = listOf("d"), ruleFallback = "G"),
        )
        assertTrue(text, text.contains("改为指向「G」") && text.contains("等 7 项") && text.contains("· d"))
    }
}
