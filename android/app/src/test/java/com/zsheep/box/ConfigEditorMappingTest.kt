package com.zsheep.box

import com.zsheep.box.model.ConfigJSONHelper
import com.zsheep.box.model.GroupEditorMetadata
import com.zsheep.box.model.GroupOutboundFilterHelper
import com.zsheep.box.model.ProxyEditorDraft
import com.zsheep.box.model.RouteRuleConditionDraft
import com.zsheep.box.model.VisualRuleSetItem
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigEditorMappingTest {

    @Test
    fun proxyBuildPreservesUnknownFieldsAndClearsSwitchedProtocolKeys() {
        val base = JSONObject(
            """
            {
              "tag": "hk-01",
              "type": "shadowsocks",
              "server": "1.1.1.1",
              "server_port": 8388,
              "method": "aes-256-gcm",
              "password": "secret",
              "custom_extension": "keep-me",
              "multiplex": { "enabled": true }
            }
            """.trimIndent(),
        )
        val draft = ConfigJSONHelper.extractProxyDraft(base).copy(
            type = "vless",
            server = "2.2.2.2",
            serverPort = 443,
            uuid = "11111111-2222-3333-4444-555555555555",
            flow = "xtls-rprx-vision",
            tlsEnabled = true,
            tlsServerName = "example.com",
            utlsEnabled = true,
            utlsFingerprint = "chrome",
            realityEnabled = true,
            realityPublicKey = "pub",
            realityShortId = "abcd",
            transportType = "ws",
            transportPath = "/ws",
            transportHost = "cdn.example.com",
        )
        val built = ConfigJSONHelper.buildProxyObject(base, draft)
        assertEquals("vless", built.getString("type"))
        assertEquals("2.2.2.2", built.getString("server"))
        assertEquals(443, built.getInt("server_port"))
        assertFalse(built.has("method"))
        assertFalse(built.has("password"))
        assertEquals("keep-me", built.getString("custom_extension"))
        assertTrue(built.getJSONObject("multiplex").getBoolean("enabled"))
        assertEquals("xtls-rprx-vision", built.getString("flow"))
        assertTrue(built.getJSONObject("tls").getBoolean("enabled"))
        assertEquals("pub", built.getJSONObject("tls").getJSONObject("reality").getString("public_key"))
        assertEquals("ws", built.getJSONObject("transport").getString("type"))
        assertEquals("cdn.example.com", built.getJSONObject("transport").getJSONObject("headers").getString("Host"))
    }

    @Test
    fun ruleBuildPreservesUnknownFieldsAndRemovesExplicitlyDeletedKeys() {
        val base = JSONObject(
            """
            {
              "rule_set": ["geosite-youtube"],
              "domain_suffix": ["old.example"],
              "port_range": ["1000:2000"],
              "outbound": "YouTube"
            }
            """.trimIndent(),
        )
        val built = ConfigJSONHelper.buildRuleObject(
            base = base,
            conditions = listOf(
                RouteRuleConditionDraft(key = "rule_set", values = listOf("geosite-youtube", "geosite-google")),
                RouteRuleConditionDraft(key = "ip_is_private", boolValue = true),
            ),
            outboundTag = "Google",
            removedKeys = setOf("domain_suffix"),
        )
        assertEquals(2, built.getJSONArray("rule_set").length())
        assertTrue(built.getBoolean("ip_is_private"))
        assertFalse(built.has("domain_suffix"))
        assertEquals("1000:2000", built.getJSONArray("port_range").getString(0))
        assertEquals("Google", built.getString("outbound"))
    }

    @Test
    fun groupMetadataHydratesFromJsonWhenLocalMetaIsMissing() {
        val groupObj = JSONObject(
            """
            {
              "type": "selector",
              "tag": "Proxy",
              "outbounds": ["Auto", "HK-01", "SG-01", "direct"]
            }
            """.trimIndent(),
        )
        val hydrated = ConfigJSONHelper.hydrateGroupMetadata(
            groupObj = groupObj,
            existingMeta = null,
            allGroupTags = setOf("Auto", "direct", "block"),
            allProxyTags = setOf("HK-01", "SG-01", "JP-01"),
        )
        assertEquals(listOf("Auto", "direct"), hydrated.selectedGroupTags)
        assertEquals(listOf("HK-01", "SG-01"), hydrated.selectedProxyTags)
        val resolved = GroupOutboundFilterHelper.resolveOutbounds(
            metadata = GroupEditorMetadata(
                useAllProxies = true,
                includeRegex = "HK|JP",
                excludeRegex = "JP",
                selectedGroupTags = listOf("Auto"),
            ),
            allProxyTags = listOf("HK-01", "SG-01", "JP-01"),
            currentGroupTag = "Proxy",
        )
        assertEquals(listOf("Auto", "HK-01"), resolved)
    }

    @Test
    fun ruleSetUpsertCleansOppositeTypeFields() {
        val initial = """
            {
              "route": {
                "rule_set": [
                  {
                    "tag": "geoip-cn",
                    "type": "remote",
                    "format": "binary",
                    "url": "https://example.com/cn.srs",
                    "download_detour": "direct",
                    "update_interval": "1d"
                  }
                ]
              }
            }
        """.trimIndent()
        val updatedRaw = ConfigJSONHelper.upsertRuleSet(
            item = VisualRuleSetItem(
                tag = "geoip-cn",
                type = "local",
                format = "source",
                pathOrURL = "/data/cn.json",
                rawObject = JSONObject().put("tag", "geoip-cn"),
            ),
            originalTag = "geoip-cn",
            rawJSON = initial,
        )
        val rs = ConfigJSONHelper.ruleSets(updatedRaw).first()
        assertEquals("local", rs.type)
        assertEquals("source", rs.format)
        assertEquals("/data/cn.json", rs.pathOrURL)
        assertFalse(rs.rawObject.has("url"))
        assertFalse(rs.rawObject.has("download_detour"))
        assertFalse(rs.rawObject.has("update_interval"))
    }

    @Test
    fun hysteria2PortHoppingNormalizesAndOmitsSingleServerPort() {
        val built = ConfigJSONHelper.buildProxyObject(
            base = null,
            draft = ProxyEditorDraft(
                tag = "hy2-hop",
                type = "hysteria2",
                server = "hy.example.com",
                serverPort = 8443,
                password = "secret",
                serverPorts = "20000-50000; 60000",
                hopInterval = "30",
                tlsEnabled = true,
            ),
        )
        assertFalse(built.has("server_port"))
        val ports = built.getJSONArray("server_ports")
        assertEquals(2, ports.length())
        assertEquals("20000:50000", ports.getString(0))
        assertEquals("60000", ports.getString(1))
        assertEquals("30s", built.getString("hop_interval"))

        val singlePort = ConfigJSONHelper.buildProxyObject(
            base = built,
            draft = ConfigJSONHelper.extractProxyDraft(built).copy(
                serverPort = 8443,
                serverPorts = "",
                hopInterval = "30",
            ),
        )
        assertEquals(8443, singlePort.getInt("server_port"))
        assertFalse(singlePort.has("server_ports"))
        assertFalse(singlePort.has("hop_interval"))
    }
}
