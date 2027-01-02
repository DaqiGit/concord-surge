package io.concordsurge.ui.proxies

import io.concordsurge.shared.model.NodeReferences
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeFormTest {

    private fun form() = NodeForm(mutableMapOf(), mutableMapOf(), mutableMapOf())
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test
    fun protocolsWithoutAFormAreNotTakenForSnell() {
        for (type in listOf("ssh", "mieru", "masque", "", null)) assertNull(type, ProxyProtocol.fromWire(type))
        assertEquals(ProxyProtocol.ANYTLS, ProxyProtocol.fromWire("anytls"))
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

    @Test
    fun snellReuseAndTfoLoadAndSaveLosslessly() {
        val form = form()
        form.load(
            json("""{"name":"hk","type":"snell","server":"hk.example.com","port":443,"psk":"secret","version":5,"udp":true,"reuse":true,"tfo":true}"""),
        )
        assertEquals(true, form.bools["reuse"])
        assertEquals(true, form.bools["tfo"])
        // Untouched save produces empty patch & removedKeys
        val (untouchedPatch, untouchedRemoved) = form.patch(isEditing = true, protocol = ProxyProtocol.SNELL)
        assertEquals(json("""{}"""), untouchedPatch)
        assertTrue(untouchedRemoved.isEmpty())

        // Toggling reuse off writes reuse: false
        form.setBool("reuse", false)
        val (offPatch, offRemoved) = form.patch(isEditing = true, protocol = ProxyProtocol.SNELL)
        assertEquals(json("""{"reuse":false}"""), offPatch)
        assertTrue(offRemoved.isEmpty())
    }

    @Test
    fun newSnellNodeOmitsReuseByDefaultAndWritesWhenToggled() {
        val form = form()
        form.startNew(ProxyProtocol.SNELL)
        form.setField("name", "snell-new")
        form.setField("server", "s.example.com")
        form.setField("psk", "psk")
        val (defaultPatch, _) = form.patch(isEditing = false, protocol = ProxyProtocol.SNELL)
        assertNull(defaultPatch["reuse"])

        form.setBool("reuse", true)
        val (enabledPatch, _) = form.patch(isEditing = false, protocol = ProxyProtocol.SNELL)
        assertEquals(json("""{"type":"snell","name":"snell-new","server":"s.example.com","port":443,"psk":"psk","version":5,"udp":true,"reuse":true}"""), enabledPatch)

        form.setBool("reuse", false)
        val (disabledPatch, _) = form.patch(isEditing = false, protocol = ProxyProtocol.SNELL)
        assertEquals("false", disabledPatch["reuse"]?.toString())
    }

    @Test
    fun snellVersionDowngradeClearsReuseWithoutPollutingUntouchedNodes() {
        // Node WITH reuse: true -> downgrade to v1/v3 puts "reuse" in removedKeys
        for (targetVer in listOf("1", "3")) {
            val form = form()
            form.load(json("""{"name":"s","type":"snell","server":"h","port":443,"psk":"p","version":5,"reuse":true}"""))
            form.setField("version", targetVer)
            form.clearKey("reuse")
            val (patch, removed) = form.patch(isEditing = true, protocol = ProxyProtocol.SNELL)
            assertEquals(targetVer, patch["version"]?.toString())
            assertNull(patch["reuse"])
            assertEquals(listOf("reuse"), removed)
        }

        // Node WITHOUT reuse in original YAML -> downgrade to v1/v3 must NOT pollute removedKeys
        val clean = form()
        clean.load(json("""{"name":"s","type":"snell","server":"h","port":443,"psk":"p","version":5}"""))
        clean.setField("version", "3")
        clean.clearKey("reuse")
        val (cleanPatch, cleanRemoved) = clean.patch(isEditing = true, protocol = ProxyProtocol.SNELL)
        assertEquals(json("""{"version":3}"""), cleanPatch)
        assertTrue(cleanRemoved.isEmpty())
    }

    @Test
    fun crossProtocolSwitchStripsSnellReuseAndRestoresWhenSwitchingBack() {
        val form = form()
        form.load(json("""{"name":"s","type":"snell","server":"h","port":443,"psk":"p","version":5,"udp":true,"reuse":true}"""))
        form.switchProtocol(ProxyProtocol.SNELL, ProxyProtocol.VLESS)
        assertNull(form.bools["reuse"])

        form.switchProtocol(ProxyProtocol.VLESS, ProxyProtocol.SNELL)
        assertEquals(true, form.bools["reuse"])
        val (patch, removed) = form.patch(isEditing = true, protocol = ProxyProtocol.SNELL)
        assertEquals(json("""{}"""), patch)
        assertNull(patch["type"])
        assertNull(patch["reuse"])
        assertTrue(removed.isEmpty())
    }

    @Test
    fun anyTlsShadowTlsAndVlessXhttpFieldsPatchAndLoadCleanly() {
        // AnyTLS new node with session pool params
        val anyTls = form()
        anyTls.startNew(ProxyProtocol.ANYTLS)
        anyTls.setField("name", "any-1")
        anyTls.setField("server", "a.example.com")
        anyTls.setField("password", "secret")
        anyTls.setField("sni", "cdn.example.com")
        anyTls.setBool("disable-reuse", true)
        anyTls.setField("min-idle-session", "2")
        anyTls.setField("idle-session-check-interval", "20")
        anyTls.setField("idle-session-timeout", "45")
        anyTls.setField("client-metadata", "meta-tag")
        val (anyPatch, _) = anyTls.patch(isEditing = false, protocol = ProxyProtocol.ANYTLS)
        assertEquals(
            json(
                """{"type":"anytls","name":"any-1","server":"a.example.com","port":443,"password":"secret","sni":"cdn.example.com","min-idle-session":2,"idle-session-check-interval":20,"idle-session-timeout":45,"client-metadata":"meta-tag","udp":true,"disable-reuse":true}""",
            ),
            anyPatch,
        )

        // Snell shadow-tls obfs-opts password & version (Int)
        val snellSt = form()
        snellSt.load(
            json("""{"name":"s","type":"snell","server":"h","port":443,"psk":"p","version":4,"obfs-opts":{"mode":"shadow-tls","host":"decoy.com","password":"st-pw","version":3}}"""),
        )
        assertEquals("st-pw", snellSt.fields["obfs-opts.password"])
        assertEquals("3", snellSt.fields["obfs-opts.version"])
        snellSt.setField("obfs-opts.password", "st-pw-2")
        snellSt.setField("obfs-opts.version", "2")
        val (stPatch, _) = snellSt.patch(isEditing = true, protocol = ProxyProtocol.SNELL)
        assertEquals(json("""{"obfs-opts":{"password":"st-pw-2","version":2}}"""), stPatch)

        // SS shadow-tls plugin-opts password & version (Int)
        val ssSt = form()
        ssSt.load(
            json("""{"name":"ss","type":"ss","server":"h","port":8388,"cipher":"aes-128-gcm","password":"p","plugin":"shadow-tls","plugin-opts":{"host":"decoy.com","password":"spw","version":3}}"""),
        )
        assertEquals("spw", ssSt.fields["plugin-opts.password"])
        assertEquals("3", ssSt.fields["plugin-opts.version"])

        // VLESS xhttp-opts host / path / mode
        val xhttp = form()
        xhttp.load(
            json("""{"name":"v","type":"vless","server":"h","port":443,"uuid":"u","network":"xhttp","xhttp-opts":{"host":"x.example.com","path":"/x","mode":"packet-up"}}"""),
        )
        assertEquals("x.example.com", xhttp.fields["xhttp-opts.host"])
        assertEquals("/x", xhttp.fields["xhttp-opts.path"])
        assertEquals("packet-up", xhttp.fields["xhttp-opts.mode"])
        xhttp.setField("xhttp-opts.mode", "stream-one")
        val (xhttpPatch, _) = xhttp.patch(isEditing = true, protocol = ProxyProtocol.VLESS)
        assertEquals(json("""{"xhttp-opts":{"mode":"stream-one"}}"""), xhttpPatch)
    }

    @Test
    fun snellVersionMatrixAndTfoProtocolMatrixMatchKernelRules() {
        // Snell reuse support matrix
        assertFalse(isSnellReuseSupported("1"))
        assertTrue(isSnellReuseSupported("2"))
        assertFalse(isSnellReuseSupported("3"))
        assertTrue(isSnellReuseSupported("4"))
        assertTrue(isSnellReuseSupported("5"))
        assertTrue(isSnellReuseSupported("6"))
        assertTrue(isSnellReuseSupported(""))
        assertTrue(isSnellReuseSupported(null))

        // Snell UDP support matrix
        assertFalse(isSnellUdpSupported("1"))
        assertFalse(isSnellUdpSupported("2"))
        assertTrue(isSnellUdpSupported("3"))
        assertTrue(isSnellUdpSupported("4"))
        assertTrue(isSnellUdpSupported("5"))
        assertTrue(isSnellUdpSupported("6"))

        // TFO visibility matrix: hidden for pure UDP/QUIC protocols, shown for TCP protocols
        val udpOnly = setOf(ProxyProtocol.HYSTERIA2, ProxyProtocol.TUIC, ProxyProtocol.WIREGUARD)
        for (proto in ProxyProtocol.entries) {
            assertEquals(proto.name, proto !in udpOnly, supportsTfo(proto))
        }

        // TFO subtitle reflects dialer-proxy
        assertTrue(tfoSubtitle("Front-Group").contains("直连"))
        assertFalse(tfoSubtitle("").contains("跳板"))
    }
}
