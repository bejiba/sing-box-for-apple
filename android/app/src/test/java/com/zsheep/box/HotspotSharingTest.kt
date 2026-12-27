package com.zsheep.box

import com.zsheep.box.hotspot.HotspotConfigPreprocessor
import com.zsheep.box.hotspot.HotspotFirewallBuilder
import com.zsheep.box.hotspot.HotspotInterfaceInfo
import com.zsheep.box.hotspot.HotspotInterfaceMatcher
import com.zsheep.box.hotspot.HotspotShareConfig
import com.zsheep.box.hotspot.HotspotShareMode
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HotspotSharingTest {

    @Test
    fun interfaceMatcherFiltersUpstreamAndPrefersActiveAp() {
        val candidates = listOf(
            HotspotInterfaceInfo(name = "wlan0", ipv4 = "192.168.1.5", isUp = true, isWifiAp = false),
            HotspotInterfaceInfo(name = "tun0", ipv4 = "172.19.0.1", isUp = true),
            HotspotInterfaceInfo(name = "rmnet_data0", ipv4 = "10.0.0.2", isUp = true),
            HotspotInterfaceInfo(name = "ap0", ipv4 = null, isUp = false, isWifiAp = true),
            HotspotInterfaceInfo(name = "wlan1", ipv4 = "192.168.43.1", isUp = true, isWifiAp = true),
            HotspotInterfaceInfo(name = "rndis0", ipv4 = "192.168.42.129", isUp = true, isUsb = true),
        )
        val chosen = HotspotInterfaceMatcher.selectBestInterface(
            candidates = candidates,
            manualInterface = "",
            upstreamInterface = "wlan0",
        )
        assertNotNull(chosen)
        assertEquals("wlan1", chosen?.name)
    }

    @Test
    fun interfaceMatcherRejectsInvalidOrInjectedNames() {
        assertTrue(HotspotInterfaceMatcher.isValidIfaceName("wlan1"))
        assertTrue(HotspotInterfaceMatcher.isValidIfaceName("ap0"))
        assertTrue(HotspotInterfaceMatcher.isValidIfaceName("p2p-wlan0-0"))
        assertFalse(HotspotInterfaceMatcher.isValidIfaceName("wlan1; rm -rf /"))
        assertFalse(HotspotInterfaceMatcher.isValidIfaceName("bad iface"))
        assertFalse(HotspotInterfaceMatcher.isValidIfaceName("interface_name_too_long"))
        assertFalse(HotspotInterfaceMatcher.isValidIfaceName(""))

        assertTrue(HotspotInterfaceMatcher.isValidIpv4("192.168.43.1"))
        assertFalse(HotspotInterfaceMatcher.isValidIpv4("999.168.43.1"))
        assertFalse(HotspotInterfaceMatcher.isValidIpv4("192.168.43.1;id"))

        assertTrue(HotspotInterfaceMatcher.isValidPort(7892))
        assertFalse(HotspotInterfaceMatcher.isValidPort(0))
        assertFalse(HotspotInterfaceMatcher.isValidPort(65536))
    }

    @Test
    fun firewallHybridDirectRedirectsTcpDnsAndPreservesFakeIp() {
        val script = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_HYBRID_DIRECT,
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "tun42",
            redirPort = 7892,
            dnsPort = 1053,
            hijackDns = true,
            blockIpv6 = true,
            enableSysctlTuning = false,
        )

        assertTrue(script.contains("iptables-nft-restore"))
        assertTrue(script.contains("--dport 67:68 -j RETURN"))
        assertTrue(script.contains("--dport 53 -j REDIRECT --to-ports 1053"))
        assertTrue(script.contains("-p tcp -j REDIRECT --to-ports 7892"))
        assertTrue(script.contains("ip route replace default dev \$TUN table 2025"))
        assertTrue(script.contains("TUN='tun42'"))
        assertFalse(script.contains("tun0"))
        assertTrue(script.contains("TCPMSS --clamp-mss-to-pmtu"))
        assertTrue(script.contains("SB_HS_FWD6"))
        // Fake-IP 198.18.0.0/15 MUST NOT appear in RETURN or throw rules
        assertFalse(script.contains("198.18.0.0/15"))
        // Optional sysctl high-BDP tuning off by default
        assertFalse(script.contains("net.core.rmem_max"))
    }

    @Test
    fun firewallTunForwardOmitsRedirectAndCleanupReversesState() {
        val apply = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_TUN_FORWARD,
            iptablesBin = "iptables-legacy",
            ip6tablesBin = "",
            hotspotIface = "rndis0",
            tunIface = "tun9",
            redirPort = 7892,
            dnsPort = 1053,
            hijackDns = true,
            blockIpv6 = true,
            enableSysctlTuning = true,
        )
        assertFalse(apply.contains("REDIRECT"))
        assertTrue(apply.contains("net.core.rmem_max=8388608"))
        assertTrue(apply.contains("TUN='tun9'"))
        assertFalse(apply.contains("SB_HS_FWD6"))

        val cleanup = HotspotFirewallBuilder.buildCleanupScript(
            iptablesBin = "iptables-legacy",
            ip6tablesBin = "ip6tables-legacy",
            hotspotIface = "rndis0",
            tunIface = "tun9",
            sysctlSnapshot = HotspotFirewallBuilder.SysctlSnapshot(ipForward = "0", rpFilterAll = "1"),
            previousTetherOffload = "0",
        )
        assertTrue(cleanup.contains("ip route flush table 2025"))
        assertTrue(cleanup.contains("SB_HS_NAT"))
        assertTrue(cleanup.contains("SB_HS_POST"))
        assertTrue(cleanup.contains("SB_HS_FWD"))
        assertTrue(cleanup.contains("SB_HS_MANGLE"))
        assertTrue(cleanup.contains("SB_HS_FWD6"))
        assertTrue(cleanup.contains("net.ipv4.ip_forward='0'"))
        assertTrue(cleanup.contains("settings put global tether_offload_disabled 0"))
    }

    @Test
    fun preprocessorInjectsHybridInboundsIdempotentlyWithoutTouchingOutbounds() {
        val raw = """
            {
              "inbounds": [
                { "type": "tun", "tag": "tun-in", "address": ["172.19.0.1/30"] }
              ],
              "outbounds": [
                { "type": "selector", "tag": "proxy", "outbounds": ["node-a", "direct"] },
                { "type": "direct", "tag": "direct" }
              ],
              "route": {
                "rules": [
                  { "protocol": "dns", "action": "hijack-dns" }
                ]
              }
            }
        """.trimIndent()

        val cfg = HotspotShareConfig(
            enabled = true,
            mode = HotspotShareMode.ROOT_HYBRID_DIRECT,
            redirPort = 7892,
            dnsPort = 1053,
            hijackDns = true,
        )

        val first = HotspotConfigPreprocessor.prepareConfigForKernel(raw, cfg)
        val second = HotspotConfigPreprocessor.prepareConfigForKernel(first.kernelJSON, cfg)

        val root = JSONObject(second.kernelJSON)
        val inbounds = root.getJSONArray("inbounds")
        assertEquals(3, inbounds.length())
        assertEquals("tun-in", inbounds.getJSONObject(0).getString("tag"))
        assertEquals("redirect", inbounds.getJSONObject(1).getString("type"))
        assertEquals(HotspotConfigPreprocessor.TAG_REDIR, inbounds.getJSONObject(1).getString("tag"))
        assertEquals("direct", inbounds.getJSONObject(2).getString("type"))
        assertEquals(HotspotConfigPreprocessor.TAG_DNS, inbounds.getJSONObject(2).getString("tag"))

        // Verify outbounds order untouched
        val outbounds = root.getJSONArray("outbounds")
        assertEquals(2, outbounds.length())
        assertEquals("proxy", outbounds.getJSONObject(0).getString("tag"))
        assertEquals("direct", outbounds.getJSONObject(1).getString("tag"))

        // Verify no default_mark or tproxy
        assertFalse(second.kernelJSON.contains("default_mark"))
        assertFalse(second.kernelJSON.contains("\"tproxy\""))

        // Verify route rules prepended cleanly without duplicates
        val rules = root.getJSONObject("route").getJSONArray("rules")
        assertEquals(3, rules.length())
        assertEquals("hijack-dns", rules.getJSONObject(0).getString("action"))
        assertEquals(HotspotConfigPreprocessor.TAG_DNS, rules.getJSONObject(0).getJSONArray("inbound").getString(0))
        assertEquals("sniff", rules.getJSONObject(1).getString("action"))
        assertEquals(HotspotConfigPreprocessor.TAG_REDIR, rules.getJSONObject(1).getJSONArray("inbound").getString(0))
        assertEquals("dns", rules.getJSONObject(2).getString("protocol"))
    }

    @Test
    fun preprocessorLanProxyBindsHotspotIpAndOptionalAuth() {
        val raw = """{ "inbounds": [], "outbounds": [{ "type": "direct", "tag": "direct" }], "route": { "rules": [] } }"""
        val cfg = HotspotShareConfig(
            enabled = true,
            mode = HotspotShareMode.LAN_PROXY,
            lanProxyPort = 7899,
            lanProxyUsername = "u1",
            lanProxyPassword = "p1",
        )
        val res = HotspotConfigPreprocessor.prepareConfigForKernel(raw, cfg, hotspotIp = "192.168.43.1")
        val root = JSONObject(res.kernelJSON)
        val mixed = root.getJSONArray("inbounds").getJSONObject(0)
        assertEquals("mixed", mixed.getString("type"))
        assertEquals("192.168.43.1", mixed.getString("listen"))
        assertEquals(7899, mixed.getInt("listen_port"))
        assertEquals("u1", mixed.getJSONArray("users").getJSONObject(0).getString("username"))
        assertEquals("p1", mixed.getJSONArray("users").getJSONObject(0).getString("password"))
        assertTrue(res.warnings.isEmpty())

        // Disabled mode strips injected inbound cleanly
        val disabled = HotspotConfigPreprocessor.prepareConfigForKernel(
            res.kernelJSON,
            cfg.copy(enabled = false, mode = HotspotShareMode.OFF),
        )
        val disabledRoot = JSONObject(disabled.kernelJSON)
        assertEquals(0, disabledRoot.getJSONArray("inbounds").length())
        assertEquals(0, disabledRoot.getJSONObject("route").getJSONArray("rules").length())
        assertNull(disabled.listenIpUsed)
    }
}
