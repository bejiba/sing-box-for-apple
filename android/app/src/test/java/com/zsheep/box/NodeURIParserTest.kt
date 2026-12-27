package com.zsheep.box.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeURIParserTest {
    @Test
    fun parsesShadowsocksVlessTrojanAndHysteria2PortHop() {
        val input = """
            ss://YWVzLTI1Ni1nY206cGFzc3dvcmQ@1.2.3.4:8388#SS-Node
            trojan://secret@example.com:443?sni=example.com#Trojan-Node
            hy2://pass123@2.2.2.2:20000-25000?hop_interval=30&sni=hy.example.com&insecure=1#Hy2-Hop
        """.trimIndent()

        val result = NodeURIParser.parseMultiple(input)
        assertTrue("Unexpected errors: ${result.errors}", result.errors.isEmpty())
        assertEquals(3, result.outbounds.size)

        val ss = result.outbounds[0]
        assertEquals("shadowsocks", ss.getString("type"))
        assertEquals("SS-Node", ss.getString("tag"))
        assertEquals("aes-256-gcm", ss.getString("method"))
        assertEquals(8388, ss.getInt("server_port"))

        val trojan = result.outbounds[1]
        assertEquals("trojan", trojan.getString("type"))
        assertEquals("example.com", trojan.getJSONObject("tls").getString("server_name"))

        val hy2 = result.outbounds[2]
        assertEquals("hysteria2", hy2.getString("type"))
        assertEquals("30s", hy2.getString("hop_interval"))
        val ports = hy2.getJSONArray("server_ports")
        assertEquals("20000:25000", ports.getString(0))
        assertEquals(false, hy2.has("server_port"))
        assertTrue(hy2.getJSONObject("tls").getBoolean("insecure"))
    }

    @Test
    fun parsesHysteria2PortHopQueryAliases() {
        val input = """
            hy2://pass@a.example.com:443?mport=10000-12000,15000&hop-interval=45s#MPort
            hysteria2://pass@b.example.com:443?ports=30000-35000&hop=20#PortsAlias
            hy2://pass@c.example.com:443?server_ports=40000:45000&hopInterval=60#ServerPorts
        """.trimIndent()

        val result = NodeURIParser.parseMultiple(input)
        assertTrue("Unexpected errors: ${result.errors}", result.errors.isEmpty())
        assertEquals(3, result.outbounds.size)

        val mport = result.outbounds[0]
        assertEquals("10000:12000", mport.getJSONArray("server_ports").getString(0))
        assertEquals("15000", mport.getJSONArray("server_ports").getString(1))
        assertEquals("45s", mport.getString("hop_interval"))
        assertEquals(false, mport.has("server_port"))

        val portsAlias = result.outbounds[1]
        assertEquals("30000:35000", portsAlias.getJSONArray("server_ports").getString(0))
        assertEquals("20s", portsAlias.getString("hop_interval"))

        val serverPorts = result.outbounds[2]
        assertEquals("40000:45000", serverPorts.getJSONArray("server_ports").getString(0))
        assertEquals("60s", serverPorts.getString("hop_interval"))
    }
}
