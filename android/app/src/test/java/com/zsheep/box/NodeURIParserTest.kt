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
        assertTrue(hy2.getJSONObject("tls").getBoolean("insecure"))
    }
}
