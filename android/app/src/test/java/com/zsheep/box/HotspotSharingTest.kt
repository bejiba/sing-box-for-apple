package com.zsheep.box

import com.zsheep.box.hotspot.ClashApiClient
import com.zsheep.box.hotspot.HotspotConfigPreprocessor
import com.zsheep.box.hotspot.HotspotFirewallBuilder
import com.zsheep.box.hotspot.HotspotInterfaceInfo
import com.zsheep.box.hotspot.HotspotInterfaceMatcher
import com.zsheep.box.hotspot.HotspotModeResolver
import com.zsheep.box.hotspot.HotspotShareConfig
import com.zsheep.box.hotspot.HotspotShareMode
import com.zsheep.box.hotspot.LocalPerAppMode
import com.zsheep.box.hotspot.TProxyAdmissionReport
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HotspotSharingTest {

    @Test
    fun enumValuesRemainBackwardCompatibleAndDefaultsUseHighPorts() {
        assertEquals(HotspotShareMode.OFF, HotspotShareMode.fromValue(0))
        assertEquals(HotspotShareMode.ROOT_HYBRID_DIRECT, HotspotShareMode.fromValue(1))
        assertEquals(HotspotShareMode.ROOT_TUN_FORWARD, HotspotShareMode.fromValue(2))
        assertEquals(HotspotShareMode.LAN_PROXY, HotspotShareMode.fromValue(3))
        assertEquals(HotspotShareMode.SYSTEM_COMPAT, HotspotShareMode.fromValue(4))
        assertEquals(HotspotShareMode.ROOT_DIRECT_TPROXY, HotspotShareMode.fromValue(5))

        assertEquals(17892, HotspotShareConfig.DEFAULT_REDIR_PORT)
        assertEquals(17893, HotspotShareConfig.DEFAULT_TPROXY_PORT)
        assertEquals(15353, HotspotShareConfig.DEFAULT_DNS_PORT)
        assertEquals(19090, HotspotShareConfig.DEFAULT_HELPER_API_PORT)
    }

    @Test
    fun dualMarksAreStrictlyDisjointWithFullMask() {
        assertTrue(HotspotFirewallBuilder.MARK_TPROXY != 0)
        assertTrue(HotspotFirewallBuilder.MARK_BYPASS != 0)
        assertEquals(0, HotspotFirewallBuilder.MARK_TPROXY and HotspotFirewallBuilder.MARK_BYPASS)
        assertEquals("0x1000", HotspotFirewallBuilder.MARK_TPROXY_HEX)
        assertEquals("0x2026", HotspotFirewallBuilder.MARK_BYPASS_HEX)
        assertEquals("0xffffffff", HotspotFirewallBuilder.MARK_MASK_FULL)
    }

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
    fun interfaceMatcherRejectsInvalidOrInjectedNamesAndPaths() {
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

        assertTrue(HotspotInterfaceMatcher.isValidPort(17892))
        assertFalse(HotspotInterfaceMatcher.isValidPort(0))
        assertFalse(HotspotInterfaceMatcher.isValidPort(65536))

        assertTrue(HotspotInterfaceMatcher.isSafeAbsolutePath("/data/user/0/com.zsheep.box/files/hotspot_root.pid"))
        assertTrue(HotspotInterfaceMatcher.isSafeAbsolutePath("/data/app/~~AbCd1234==/com.zsheep.box-XyZ987==/lib/arm64/libsingbox_root.so"))
        assertTrue(HotspotInterfaceMatcher.isSafeAbsolutePath("/data/app/~~a+b_c-d==/com.zsheep.box-1234==/lib/arm64/libsingbox_root.so"))
        assertFalse(HotspotInterfaceMatcher.isSafeAbsolutePath("relative/path.pid"))
        assertFalse(HotspotInterfaceMatcher.isSafeAbsolutePath("/tmp/a;rm -rf /"))
        assertFalse(HotspotInterfaceMatcher.isSafeAbsolutePath("/data/app/~~a'b/libsingbox_root.so"))
        assertFalse(HotspotInterfaceMatcher.isSafeAbsolutePath("/data/app/~~a$(id)/libsingbox_root.so"))
        assertFalse(HotspotInterfaceMatcher.isSafeAbsolutePath("/data/app/../etc/passwd"))

        assertEquals("192.168.43.0/24", HotspotInterfaceMatcher.toNetworkCidr("192.168.43.1", 24))
        assertEquals("192.168.42.0/24", HotspotInterfaceMatcher.toNetworkCidr("192.168.42.129", 24))
        assertEquals("10.10.0.0/16", HotspotInterfaceMatcher.toNetworkCidr("10.10.5.9", 16))
        assertNull(HotspotInterfaceMatcher.toNetworkCidr("192.168.43.1", 0))
        assertNull(HotspotInterfaceMatcher.toNetworkCidr("192.168.43.1", 32))
        assertTrue(HotspotInterfaceMatcher.isValidIpv4Cidr("192.168.43.0/24"))
        assertFalse(HotspotInterfaceMatcher.isValidIpv4Cidr("192.168.43.0/33"))
        assertFalse(HotspotInterfaceMatcher.isValidIpv4Cidr("192.168.43.0/24;id"))
    }

    @Test
    fun firewallHybridDirectRedirectsTcpDnsAndPreservesFakeIp() {
        val script = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_HYBRID_DIRECT,
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "tun42",
            redirPort = 17892,
            dnsPort = 15353,
            hijackDns = true,
            blockIpv6 = true,
            enableSysctlTuning = false,
        )

        assertTrue(script.contains("iptables-nft-restore"))
        assertTrue(script.contains("--dport 67:68 -j RETURN"))
        assertTrue(script.contains("--dport 53 -j REDIRECT --to-ports 15353"))
        assertTrue(script.contains("-p tcp -j REDIRECT --to-ports 17892"))
        assertTrue(script.contains("ip route replace default dev \$TUN table 2025"))
        assertTrue(script.contains("TUN='tun42'"))
        assertFalse(script.contains("tun0"))
        assertTrue(script.contains("TCPMSS --clamp-mss-to-pmtu"))
        assertTrue(script.contains("SB_HS_FWD6"))
        assertFalse(script.contains("198.18.0.0/15"))
        assertFalse(script.contains("net.core.rmem_max"))
    }

    @Test
    fun firewallDirectTProxyUsesDisjointMarksPolicyRoutingAndNoHardcodedUpstream() {
        val scriptDefault = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_DIRECT_TPROXY,
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "",
            hotspotSubnet = "192.168.43.0/24",
            redirPort = 17892,
            tproxyPort = 17893,
            dnsPort = 15353,
            tproxyTcpEnabled = false,
            hijackDns = true,
            blockIpv6 = true,
            enableSysctlTuning = false,
        )

        assertTrue(scriptDefault.contains("SB_HS_TPROXY"))
        assertTrue(scriptDefault.contains("-A SB_HS_TPROXY -m mark --mark 0x2026/0xffffffff -j RETURN"))
        assertTrue(scriptDefault.contains("--dport 67:68 -j RETURN"))
        assertTrue(scriptDefault.contains("-i wlan2 -p udp -j TPROXY --on-port 17893 --on-ip 0.0.0.0 --tproxy-mark 0x1000/0xffffffff"))
        assertFalse(scriptDefault.contains("-i wlan2 -p tcp -j TPROXY"))
        assertTrue(scriptDefault.contains("-p tcp -j REDIRECT --to-ports 17892"))
        assertTrue(scriptDefault.contains("--dport 53 -j REDIRECT --to-ports 15353"))
        assertTrue(scriptDefault.contains("ip route replace local 0.0.0.0/0 dev lo table 2025"))
        assertTrue(scriptDefault.contains("HS_SUBNET='192.168.43.0/24'"))
        assertTrue(scriptDefault.contains("ip route replace \"\$HS_SUBNET\" dev \"\$IFACE\" scope link table 2026"))
        assertTrue(scriptDefault.contains("ip rule add to \"\$HS_SUBNET\" lookup 2026 priority 8950"))
        assertTrue(scriptDefault.contains("ip rule add fwmark 0x1000/0xffffffff lookup 2025 priority 9000"))
        assertFalse(scriptDefault.contains("198.18.0.0/15"))
        assertFalse(scriptDefault.contains("rmnet_data"))
        assertFalse(scriptDefault.contains("wlan0"))

        val scriptFullTproxy = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_DIRECT_TPROXY,
            iptablesBin = "iptables-nft",
            ip6tablesBin = "",
            hotspotIface = "wlan2",
            tunIface = "",
            redirPort = 17892,
            tproxyPort = 17893,
            dnsPort = 15353,
            tproxyTcpEnabled = true,
            hijackDns = false,
            blockIpv6 = false,
            enableSysctlTuning = false,
        )
        assertTrue(scriptFullTproxy.contains("-i wlan2 -p udp -j TPROXY --on-port 17893 --on-ip 0.0.0.0 --tproxy-mark 0x1000/0xffffffff"))
        assertTrue(scriptFullTproxy.contains("-i wlan2 -p tcp -j TPROXY --on-port 17893 --on-ip 0.0.0.0 --tproxy-mark 0x1000/0xffffffff"))
        assertFalse(scriptFullTproxy.contains("REDIRECT --to-ports 17892"))
        assertFalse(scriptFullTproxy.contains("REDIRECT --to-ports 15353"))
    }

    @Test
    fun firewallTunForwardOmitsRedirectAndCleanupReversesStateAndKillsHelper() {
        val apply = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_TUN_FORWARD,
            iptablesBin = "iptables-legacy",
            ip6tablesBin = "",
            hotspotIface = "rndis0",
            tunIface = "tun9",
            redirPort = 17892,
            dnsPort = 15353,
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
            pidFilePath = "/data/user/0/com.zsheep.box/files/hotspot_root.pid",
        )
        assertTrue(cleanup.contains("hotspot_root.pid"))
        assertTrue(cleanup.contains("ip rule del fwmark 0x1000/0xffffffff lookup 2025 priority 9000"))
        assertTrue(cleanup.contains("ip route flush table 2025"))
        assertTrue(cleanup.contains("lookup 2026"))
        assertTrue(cleanup.contains("ip route flush table 2026"))
        assertTrue(cleanup.contains("SB_HS_TPROXY"))
        assertTrue(cleanup.contains("SB_HS_NAT"))
        assertTrue(cleanup.contains("SB_HS_POST"))
        assertTrue(cleanup.contains("SB_HS_FWD"))
        assertTrue(cleanup.contains("SB_HS_MANGLE"))
        assertTrue(cleanup.contains("SB_HS_FWD6"))
        assertTrue(cleanup.contains("net.ipv4.ip_forward='0'"))
        assertTrue(cleanup.contains("settings put global tether_offload_disabled 0"))
    }

    @Test
    fun preprocessorInjectsHybridInboundsIdempotentlyAndSkipsTier1InProcess() {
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

        // Tier 1 mode must NOT inject redirect/tproxy/dns/default_mark into in-process libbox
        val tproxyCfg = HotspotShareConfig(
            enabled = true,
            mode = HotspotShareMode.ROOT_DIRECT_TPROXY,
            redirPort = 17892,
            tproxyPort = 17893,
            dnsPort = 15353,
            hijackDns = true,
        )
        val tier1InProc = HotspotConfigPreprocessor.prepareConfigForKernel(raw, tproxyCfg)
        assertTrue(tier1InProc.injectedInboundTags.isEmpty())
        assertFalse(tier1InProc.kernelJSON.contains("default_mark"))
        assertFalse(tier1InProc.kernelJSON.contains("\"tproxy\""))
        assertFalse(tier1InProc.kernelJSON.contains("17892"))
        assertFalse(tier1InProc.kernelJSON.contains("15353"))

        // Tier 1.5 injects redirect + direct idempotently without default_mark or tproxy
        val cfg = tproxyCfg.copy(mode = HotspotShareMode.ROOT_HYBRID_DIRECT)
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

        val outbounds = root.getJSONArray("outbounds")
        assertEquals(2, outbounds.length())
        assertEquals("proxy", outbounds.getJSONObject(0).getString("tag"))
        assertEquals("direct", outbounds.getJSONObject(1).getString("tag"))

        assertFalse(second.kernelJSON.contains("default_mark"))
        assertFalse(second.kernelJSON.contains("\"tproxy\""))

        val rules = root.getJSONObject("route").getJSONArray("rules")
        assertEquals(3, rules.length())
        assertEquals("hijack-dns", rules.getJSONObject(0).getString("action"))
        assertEquals(HotspotConfigPreprocessor.TAG_DNS, rules.getJSONObject(0).getJSONArray("inbound").getString(0))
        assertEquals("sniff", rules.getJSONObject(1).getString("action"))
        assertEquals(HotspotConfigPreprocessor.TAG_REDIR, rules.getJSONObject(1).getJSONArray("inbound").getString(0))
        assertEquals("dns", rules.getJSONObject(2).getString("protocol"))
    }

    @Test
    fun preprocessorRootHelperIsolatesCacheSetsMarksAndPreservesOutbounds() {
        val raw = """
            {
              "inbounds": [
                { "type": "tun", "tag": "tun-in", "address": ["172.19.0.1/30"] },
                { "type": "mixed", "tag": "local-mixed", "listen": "127.0.0.1", "listen_port": 7890 },
                { "type": "socks", "tag": "local-socks", "listen": "127.0.0.1", "listen_port": 1080 },
                { "type": "http", "tag": "local-http", "listen": "127.0.0.1", "listen_port": 8080 },
                { "type": "redirect", "tag": "redirect-in", "listen": "0.0.0.0", "listen_port": 7891 },
                { "type": "tproxy", "tag": "tproxy-in", "listen": "0.0.0.0", "listen_port": 7894 },
                { "type": "direct", "tag": "dns-in", "listen": "0.0.0.0", "listen_port": 5353 },
                { "type": "redirect", "tag": "__hotspot_redir_in", "listen": "0.0.0.0", "listen_port": 9999 }
              ],
              "outbounds": [
                { "type": "selector", "tag": "proxy", "outbounds": ["node-a", "direct"] },
                { "type": "direct", "tag": "direct" }
              ],
              "log": {
                "disabled": true,
                "output": "/data/user/0/com.zsheep.box/files/box.log"
              },
              "route": {
                "default_network_strategy": "prefer_wifi",
                "rules": [
                  { "protocol": "dns", "action": "hijack-dns" }
                ]
              },
              "experimental": {
                "cache_file": {
                  "enabled": true,
                  "path": "/data/user/0/com.zsheep.box/files/cache.db"
                }
              }
            }
        """.trimIndent()

        val cfg = HotspotShareConfig(
            enabled = true,
            mode = HotspotShareMode.ROOT_DIRECT_TPROXY,
            redirPort = 17892,
            tproxyPort = 17893,
            dnsPort = 15353,
            helperApiPort = 19090,
            tproxyTcpEnabled = false,
            hijackDns = true,
        )
        val res = HotspotConfigPreprocessor.prepareConfigForRootHelper(
            rawJSON = raw,
            config = cfg,
            upstreamInterface = "rmnet_data0",
            cacheDbPath = "/data/user/0/com.zsheep.box/files/hotspot_helper/hotspot_cache.db",
            apiPort = 19090,
            apiSecret = "secret123",
        )
        val root = JSONObject(res.kernelJSON)
        val inbounds = root.getJSONArray("inbounds")
        assertEquals(3, inbounds.length())
        assertEquals(HotspotConfigPreprocessor.TAG_TPROXY, inbounds.getJSONObject(0).getString("tag"))
        assertEquals("tproxy", inbounds.getJSONObject(0).getString("type"))
        assertEquals(17893, inbounds.getJSONObject(0).getInt("listen_port"))
        assertEquals(HotspotConfigPreprocessor.TAG_REDIR, inbounds.getJSONObject(1).getString("tag"))
        assertEquals("redirect", inbounds.getJSONObject(1).getString("type"))
        assertEquals(17892, inbounds.getJSONObject(1).getInt("listen_port"))
        assertEquals(HotspotConfigPreprocessor.TAG_DNS, inbounds.getJSONObject(2).getString("tag"))
        assertEquals("direct", inbounds.getJSONObject(2).getString("type"))
        assertEquals(15353, inbounds.getJSONObject(2).getInt("listen_port"))

        // Outbounds untouched
        val outbounds = root.getJSONArray("outbounds")
        assertEquals(2, outbounds.length())
        assertEquals("proxy", outbounds.getJSONObject(0).getString("tag"))
        assertEquals("direct", outbounds.getJSONObject(1).getString("tag"))

        // Route marks & upstream binding
        val route = root.getJSONObject("route")
        assertEquals("0x2026", route.getString("default_mark"))
        assertTrue(route.getBoolean("override_android_vpn"))
        assertTrue(route.getBoolean("auto_detect_interface"))
        assertEquals("rmnet_data0", route.getString("default_interface"))
        assertFalse(route.has("default_network_strategy"))
        assertFalse(root.getJSONObject("log").has("output"))
        assertFalse(root.getJSONObject("log").getBoolean("disabled"))

        // Cache isolation + Clash API on loopback
        val exp = root.getJSONObject("experimental")
        assertEquals(
            "/data/user/0/com.zsheep.box/files/hotspot_helper/hotspot_cache.db",
            exp.getJSONObject("cache_file").getString("path"),
        )
        val clashApi = exp.getJSONObject("clash_api")
        assertEquals("127.0.0.1:19090", clashApi.getString("external_controller"))
        assertEquals("secret123", clashApi.getString("secret"))

        // Full TPROXY without DNS hijack omits redirect inbound
        val fullRes = HotspotConfigPreprocessor.prepareConfigForRootHelper(
            rawJSON = raw,
            config = cfg.copy(tproxyTcpEnabled = true, hijackDns = false),
            upstreamInterface = "wlan0",
        )
        val fullInbounds = JSONObject(fullRes.kernelJSON).getJSONArray("inbounds")
        assertEquals(1, fullInbounds.length())
        assertEquals("tproxy", fullInbounds.getJSONObject(0).getString("type"))
    }

    @Test
    fun modeResolverCoversFullFallbackChain() {
        val fullAdm = TProxyAdmissionReport(
            hasRootUid0 = true,
            hasHelperBinary = true,
            iptablesBinary = "iptables-nft",
            ip6tablesBinary = "ip6tables-nft",
            hasNatTable = true,
            hasMangleTable = true,
            hasXtRedirect = true,
            hasXtTProxy = true,
            hasXtMark = true,
            hasPolicyRouting = true,
            canIpForward = true,
            canDisableRpFilter = true,
            tetherOffloadStatus = "1",
            hasIp6Tables = true,
        )

        // All 4 groups pass -> Tier 1
        val ok = HotspotModeResolver.resolveEffectiveMode(
            requested = HotspotShareMode.ROOT_DIRECT_TPROXY,
            report = fullAdm,
            hasHotspotIface = true,
            hasUpstreamIface = true,
            vpnActive = true,
            hasTunIface = true,
        )
        assertEquals(HotspotShareMode.ROOT_DIRECT_TPROXY, ok.effectiveMode)
        assertTrue(ok.fallbackChain.isEmpty())

        // Missing helper binary -> falls back to Tier 1.5
        val noHelper = HotspotModeResolver.resolveEffectiveMode(
            requested = HotspotShareMode.ROOT_DIRECT_TPROXY,
            report = fullAdm.copy(hasHelperBinary = false),
            hasHotspotIface = true,
            hasUpstreamIface = true,
            vpnActive = true,
            hasTunIface = true,
        )
        assertEquals(HotspotShareMode.ROOT_HYBRID_DIRECT, noHelper.effectiveMode)
        assertEquals(listOf("ROOT_DIRECT_TPROXY", "ROOT_HYBRID_DIRECT"), noHelper.fallbackChain)

        // Missing xt_TPROXY -> Tier 1.5
        val noTproxy = HotspotModeResolver.resolveEffectiveMode(
            requested = HotspotShareMode.ROOT_DIRECT_TPROXY,
            report = fullAdm.copy(hasXtTProxy = false),
            hasHotspotIface = true,
            hasUpstreamIface = true,
            vpnActive = true,
            hasTunIface = true,
        )
        assertEquals(HotspotShareMode.ROOT_HYBRID_DIRECT, noTproxy.effectiveMode)

        // Missing ip rule -> Tier 1.5
        val noRule = HotspotModeResolver.resolveEffectiveMode(
            requested = HotspotShareMode.ROOT_DIRECT_TPROXY,
            report = fullAdm.copy(hasPolicyRouting = false),
            hasHotspotIface = true,
            hasUpstreamIface = true,
            vpnActive = true,
            hasTunIface = true,
        )
        assertEquals(HotspotShareMode.ROOT_HYBRID_DIRECT, noRule.effectiveMode)

        // Full TPROXY + no DNS hijack does NOT need xt_REDIRECT or nat table
        val fullTproxyNoRedirect = HotspotModeResolver.resolveEffectiveMode(
            requested = HotspotShareMode.ROOT_DIRECT_TPROXY,
            report = fullAdm.copy(hasNatTable = false, hasXtRedirect = false),
            hasHotspotIface = true,
            hasUpstreamIface = true,
            vpnActive = true,
            hasTunIface = true,
            tproxyTcpEnabled = true,
            hijackDns = false,
        )
        assertEquals(HotspotShareMode.ROOT_DIRECT_TPROXY, fullTproxyNoRedirect.effectiveMode)

        // Missing xt_REDIRECT in default mode -> Tier 1 -> Tier 1.5 -> Tier 2
        val noRedirect = HotspotModeResolver.resolveEffectiveMode(
            requested = HotspotShareMode.ROOT_DIRECT_TPROXY,
            report = fullAdm.copy(hasXtRedirect = false),
            hasHotspotIface = true,
            hasUpstreamIface = true,
            vpnActive = true,
            hasTunIface = true,
        )
        assertEquals(HotspotShareMode.ROOT_TUN_FORWARD, noRedirect.effectiveMode)
        assertEquals(
            listOf("ROOT_DIRECT_TPROXY", "ROOT_HYBRID_DIRECT", "ROOT_TUN_FORWARD"),
            noRedirect.fallbackChain,
        )

        // VPN active with no upstream interface -> cannot bind root helper, falls back to Tier 1.5
        val noUpstream = HotspotModeResolver.resolveEffectiveMode(
            requested = HotspotShareMode.ROOT_DIRECT_TPROXY,
            report = fullAdm,
            hasHotspotIface = true,
            hasUpstreamIface = false,
            vpnActive = true,
            hasTunIface = true,
        )
        assertEquals(HotspotShareMode.ROOT_HYBRID_DIRECT, noUpstream.effectiveMode)

        // Missing su -> OFF with NO_ROOT
        val noRoot = HotspotModeResolver.resolveEffectiveMode(
            requested = HotspotShareMode.ROOT_DIRECT_TPROXY,
            report = fullAdm.copy(hasRootUid0 = false),
            hasHotspotIface = true,
            hasUpstreamIface = true,
            vpnActive = true,
            hasTunIface = true,
        )
        assertEquals(HotspotShareMode.OFF, noRoot.effectiveMode)
        assertTrue(noRoot.fallbackChain.contains("NO_ROOT"))
        assertNotNull(noRoot.error)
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

        val disabled = HotspotConfigPreprocessor.prepareConfigForKernel(
            res.kernelJSON,
            cfg.copy(enabled = false, mode = HotspotShareMode.OFF),
        )
        val disabledRoot = JSONObject(disabled.kernelJSON)
        assertEquals(0, disabledRoot.getJSONArray("inbounds").length())
        assertEquals(0, disabledRoot.getJSONObject("route").getJSONArray("rules").length())
        assertNull(disabled.listenIpUsed)
    }

    @Test
    fun preprocessorExpandsInboundFiltersInRouteDnsAndLogicalRules() {
        val raw = """
            {
              "inbounds": [
                { "type": "tun", "tag": "tun-in" },
                { "type": "direct", "tag": "dns-in", "listen": "127.0.0.1", "listen_port": 5353 }
              ],
              "dns": {
                "rules": [
                  { "inbound": "tun-in", "geosite": "cn", "server": "dns_cn" }
                ]
              },
              "route": {
                "rules": [
                  { "inbound": "dns-in", "action": "hijack-dns" },
                  { "inbound": "tun-in", "protocol": "dns", "action": "hijack-dns" },
                  { "inbound": "tun-in", "rule_set": "geosite-cn", "outbound": "direct" },
                  { "inbound": ["tun-in", "mixed-in"], "domain_suffix": ".google.com", "outbound": "proxy" },
                  {
                    "type": "logical",
                    "mode": "and",
                    "rules": [
                      { "inbound": "tun-in" },
                      { "ip_is_private": true }
                    ],
                    "outbound": "direct"
                  }
                ]
              }
            }
        """.trimIndent()

        val cfg = HotspotShareConfig(enabled = true, mode = HotspotShareMode.ROOT_DIRECT_TPROXY)
        val helperRes = HotspotConfigPreprocessor.prepareConfigForRootHelper(raw, cfg)
        val helperRoot = JSONObject(helperRes.kernelJSON)
        val helperRules = helperRoot.getJSONObject("route").getJSONArray("rules")

        // Index 0 = injected hijack-dns, 1 = injected sniff, 2..6 = user rules
        val bareHijack = helperRules.getJSONObject(2)
        assertEquals("dns-in", bareHijack.getString("inbound"))

        val protoDnsHijack = helperRules.getJSONObject(3).getJSONArray("inbound")
        val protoInbounds = (0 until protoDnsHijack.length()).map { protoDnsHijack.getString(it) }
        assertTrue(protoInbounds.containsAll(listOf("tun-in", HotspotConfigPreprocessor.TAG_TPROXY, HotspotConfigPreprocessor.TAG_REDIR)))

        val cnInbounds = (0 until helperRules.getJSONObject(4).getJSONArray("inbound").length())
            .map { helperRules.getJSONObject(4).getJSONArray("inbound").getString(it) }
        assertTrue(cnInbounds.containsAll(listOf("tun-in", HotspotConfigPreprocessor.TAG_TPROXY, HotspotConfigPreprocessor.TAG_REDIR)))

        val arrInbounds = (0 until helperRules.getJSONObject(5).getJSONArray("inbound").length())
            .map { helperRules.getJSONObject(5).getJSONArray("inbound").getString(it) }
        assertTrue(arrInbounds.containsAll(listOf("tun-in", "mixed-in", HotspotConfigPreprocessor.TAG_TPROXY)))

        val logicalInner = helperRules.getJSONObject(6).getJSONArray("rules").getJSONObject(0).getJSONArray("inbound")
        val logicalInbounds = (0 until logicalInner.length()).map { logicalInner.getString(it) }
        assertTrue(logicalInbounds.contains(HotspotConfigPreprocessor.TAG_TPROXY))

        val dnsRuleInbounds = helperRoot.getJSONObject("dns").getJSONArray("rules").getJSONObject(0).getJSONArray("inbound")
        val dnsInbounds = (0 until dnsRuleInbounds.length()).map { dnsRuleInbounds.getString(it) }
        assertTrue(dnsInbounds.containsAll(listOf("tun-in", HotspotConfigPreprocessor.TAG_DNS, HotspotConfigPreprocessor.TAG_TPROXY)))

        // Kernel mode (ROOT_HYBRID_DIRECT) also expands inbound filters and strips them cleanly when OFF
        val hybridRes = HotspotConfigPreprocessor.prepareConfigForKernel(
            raw,
            HotspotShareConfig(enabled = true, mode = HotspotShareMode.ROOT_HYBRID_DIRECT),
        )
        val hybridRules = JSONObject(hybridRes.kernelJSON).getJSONObject("route").getJSONArray("rules")
        assertEquals("dns-in", hybridRules.getJSONObject(2).getString("inbound"))
        val hybridCnInbounds = (0 until hybridRules.getJSONObject(4).getJSONArray("inbound").length())
            .map { hybridRules.getJSONObject(4).getJSONArray("inbound").getString(it) }
        assertTrue(hybridCnInbounds.containsAll(listOf("tun-in", HotspotConfigPreprocessor.TAG_REDIR)))

        val offRes = HotspotConfigPreprocessor.prepareConfigForKernel(
            hybridRes.kernelJSON,
            HotspotShareConfig(enabled = false, mode = HotspotShareMode.OFF),
        )
        val offRules = JSONObject(offRes.kernelJSON).getJSONObject("route").getJSONArray("rules")
        val offCnInbounds = (0 until offRules.getJSONObject(2).getJSONArray("inbound").length())
            .map { offRules.getJSONObject(2).getJSONArray("inbound").getString(it) }
        assertEquals(listOf("tun-in"), offCnInbounds)
    }

    @Test
    fun preprocessorRootHelperResolvesWorkingPathsFixesLocalDnsAndSeedsRuntimeState() {
        val raw = """
            {
              "dns": {
                "servers": [
                  { "tag": "dns_local", "address": "local", "detour": "direct" },
                  { "tag": "dns_proxy", "address": "https://1.1.1.1/dns-query", "address_resolver": "dns_local" }
                ],
                "rules": []
              },
              "outbounds": [
                { "type": "selector", "tag": "Proxy", "outbounds": ["NodeA", "NodeB", "direct"], "default": "direct" },
                { "type": "direct", "tag": "direct" }
              ],
              "route": {
                "geoip": { "path": "geoip.db" },
                "geosite": { "path": "/already/abs/geosite.db" },
                "rule_set": [
                  { "tag": "geosite-cn", "type": "local", "format": "binary", "path": "rules/geosite-cn.srs" },
                  { "tag": "abs-set", "type": "local", "format": "binary", "path": "/data/abs.srs" }
                ],
                "rules": []
              },
              "experimental": {
                "clash_api": {
                  "default_mode": "Rule",
                  "mode_list": ["Rule", "Global", "Direct"],
                  "store_mode": true,
                  "cache_file": "legacy.db"
                }
              }
            }
        """.trimIndent()

        val cfg = HotspotShareConfig(enabled = true, mode = HotspotShareMode.ROOT_DIRECT_TPROXY)
        val res = HotspotConfigPreprocessor.prepareConfigForRootHelper(
            rawJSON = raw,
            config = cfg,
            upstreamInterface = "rmnet_data0",
            cacheDbPath = "/data/user/0/com.zsheep.box/files/hotspot_helper/hotspot_cache.db",
            apiPort = 19090,
            apiSecret = "sec",
            workingDirPath = "/data/user/0/com.zsheep.box/files/working",
            localDnsFallback = "114.114.114.114",
            initialClashMode = "Global",
            selectedOutbounds = mapOf("Proxy" to "NodeB", "Unknown" to "X"),
        )
        val root = JSONObject(res.kernelJSON)

        val dns = root.getJSONObject("dns")
        assertTrue(dns.getBoolean("reverse_mapping"))
        assertEquals("114.114.114.114", dns.getJSONArray("servers").getJSONObject(0).getString("address"))
        assertEquals("https://1.1.1.1/dns-query", dns.getJSONArray("servers").getJSONObject(1).getString("address"))

        val proxySel = root.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("NodeB", proxySel.getString("default"))

        val route = root.getJSONObject("route")
        assertEquals("/data/user/0/com.zsheep.box/files/working/geoip.db", route.getJSONObject("geoip").getString("path"))
        assertEquals("/already/abs/geosite.db", route.getJSONObject("geosite").getString("path"))
        val ruleSets = route.getJSONArray("rule_set")
        assertEquals("/data/user/0/com.zsheep.box/files/working/rules/geosite-cn.srs", ruleSets.getJSONObject(0).getString("path"))
        assertEquals("/data/abs.srs", ruleSets.getJSONObject(1).getString("path"))

        val clashApi = root.getJSONObject("experimental").getJSONObject("clash_api")
        assertEquals("Global", clashApi.getString("default_mode"))
        assertEquals(3, clashApi.getJSONArray("mode_list").length())
        assertFalse(clashApi.has("store_mode"))
        assertFalse(clashApi.has("cache_file"))
        assertEquals("127.0.0.1:19090", clashApi.getString("external_controller"))
        assertEquals("sec", clashApi.getString("secret"))
    }

    @Test
    fun firewallDirectTProxyLocalOutputChainsOrderingAndNoOutputTproxy() {
        val script = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_DIRECT_TPROXY,
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "",
            hotspotSubnet = "192.168.43.0/24",
            redirPort = 17892,
            tproxyPort = 17893,
            dnsPort = 15353,
            tproxyTcpEnabled = false,
            hijackDns = true,
            blockIpv6 = true,
            enableSysctlTuning = false,
            enableLocalOutputProxy = true,
            hasXtOwner = true,
            hasIp6XtOwner = true,
            hasIp6Reject = true,
            selfUid = 10424,
        )

        // Chains & hooks exist
        assertTrue(script.contains("-A SB_HS_OUT_NAT -m mark --mark 0x2026/0xffffffff -j RETURN"))
        assertTrue(script.contains("-A SB_HS_OUT_NAT -o lo -j RETURN"))
        assertTrue(script.contains("-A SB_HS_OUT_NAT -m owner --uid-owner 10424 -j RETURN"))
        assertTrue(script.contains("-I OUTPUT 1 -j SB_HS_OUT_NAT"))
        assertTrue(script.contains("-I OUTPUT 1 -j SB_HS_OUT_MANGLE"))
        assertTrue(script.contains("-I PREROUTING 1 -i lo -m mark --mark 0x1000/0xffffffff -j SB_HS_LO_TPROXY"))
        assertTrue(script.contains("-I INPUT 1 -i lo -j SB_HS_INPUT"))
        assertTrue(script.contains("sysctl -w net.ipv4.conf.lo.rp_filter=0"))

        // Strict ordering in SB_HS_OUT_NAT: 0x2026 & -o lo & udp 53 RETURN & selfUid -> TCP DNS 53 -> PRIVATE_RETURN_CIDRS -> REDIRECT TCP
        val idxBypass = script.indexOf("-A SB_HS_OUT_NAT -m mark --mark 0x2026/0xffffffff -j RETURN")
        val idxLo = script.indexOf("-A SB_HS_OUT_NAT -o lo -j RETURN")
        val idxUdpDnsSkip = script.indexOf("-A SB_HS_OUT_NAT -p udp --dport 53 -j RETURN")
        val idxSelf = script.indexOf("-A SB_HS_OUT_NAT -m owner --uid-owner 10424 -j RETURN")
        val idxTcpDns = script.indexOf("-A SB_HS_OUT_NAT -p tcp --dport 53 -j REDIRECT --to-ports 15353")
        val idxPriv = script.indexOf("-A SB_HS_OUT_NAT -d 10.0.0.0/8 -j RETURN")
        val idxTcp = script.indexOf("-A SB_HS_OUT_NAT -p tcp -j REDIRECT --to-ports 17892")
        assertTrue(idxBypass in 0 until idxLo)
        assertTrue(idxLo < idxUdpDnsSkip)
        assertTrue(idxUdpDnsSkip < idxSelf)
        assertTrue(idxSelf < idxTcpDns)
        assertTrue(idxTcpDns < idxPriv)
        assertTrue(idxPriv < idxTcp)
        assertFalse(script.contains("-A SB_HS_OUT_NAT -p udp --dport 53 -j REDIRECT"))
        assertFalse(script.contains("198.18.0.0/15"))

        // SB_HS_INPUT matches TPROXY packets by mark (TPROXY does not rewrite dport to 17893)
        assertTrue(script.contains("-A SB_HS_INPUT -i wlan2 -m mark --mark 0x1000/0xffffffff -p udp -j ACCEPT"))
        assertTrue(script.contains("-A SB_HS_INPUT -i lo -m mark --mark 0x1000/0xffffffff -p udp -j ACCEPT"))
        assertFalse(script.contains("--dport 17893"))

        // No -j TPROXY inside SB_HS_OUT_MANGLE; UDP 53 marked + ACCEPTed BEFORE PRIVATE_RETURN_CIDRS, sport 53 returned
        assertFalse(script.contains("-A SB_HS_OUT_MANGLE -p udp -j TPROXY"))
        assertTrue(script.contains("-A SB_HS_OUT_MANGLE -p udp --sport 53 -j RETURN"))
        val idxMangleDnsMark = script.indexOf("-A SB_HS_OUT_MANGLE -p udp --dport 53 -j MARK --set-mark 0x1000/0xffffffff")
        val idxMangleDnsAccept = script.indexOf("-A SB_HS_OUT_MANGLE -p udp --dport 53 -j ACCEPT")
        val idxManglePriv = script.indexOf("-A SB_HS_OUT_MANGLE -d 10.0.0.0/8 -j RETURN")
        assertTrue(idxMangleDnsMark in 0 until idxMangleDnsAccept)
        assertTrue(idxMangleDnsAccept < idxManglePriv)
        assertTrue(script.contains("-A SB_HS_OUT_MANGLE -p udp -j MARK --set-mark 0x1000/0xffffffff"))
        assertTrue(script.contains("-A SB_HS_OUT_MANGLE -p udp -j ACCEPT"))
        assertFalse(script.contains("-A SB_HS_OUT_MANGLE -p tcp -j MARK"))
        assertTrue(script.contains("-A SB_HS_LO_TPROXY -p udp -j TPROXY --on-port 17893 --on-ip 0.0.0.0 --tproxy-mark 0x1000/0xffffffff"))
        assertFalse(script.contains("-A SB_HS_LO_TPROXY -p tcp -j TPROXY"))

        // Full TPROXY mode marks TCP in OUTPUT mangle and TPROXYs TCP in SB_HS_LO_TPROXY
        val fullTproxy = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_DIRECT_TPROXY,
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "",
            redirPort = 17892,
            tproxyPort = 17893,
            dnsPort = 15353,
            tproxyTcpEnabled = true,
            hijackDns = false,
            blockIpv6 = true,
            enableSysctlTuning = false,
            enableLocalOutputProxy = true,
        )
        assertFalse(fullTproxy.contains("SB_HS_OUT_NAT"))
        assertTrue(fullTproxy.contains("-A SB_HS_OUT_MANGLE -p tcp -j MARK --set-mark 0x1000/0xffffffff"))
        assertTrue(fullTproxy.contains("-A SB_HS_LO_TPROXY -p tcp -j TPROXY --on-port 17893 --on-ip 0.0.0.0 --tproxy-mark 0x1000/0xffffffff"))
    }

    @Test
    fun firewallDirectTProxyLocalOutputIpv6RejectAndDropFallback() {
        val withReject = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_DIRECT_TPROXY,
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "",
            redirPort = 17892,
            tproxyPort = 17893,
            dnsPort = 15353,
            hijackDns = true,
            blockIpv6 = true,
            enableSysctlTuning = false,
            enableLocalOutputProxy = true,
            hasIp6XtOwner = true,
            hasIp6Reject = true,
            selfUid = 10424,
        )
        assertTrue(withReject.contains("-A SB_HS_OUT6_FILTER -o lo -j RETURN"))
        assertTrue(withReject.contains("-A SB_HS_OUT6_FILTER -m mark --mark 0x2026/0xffffffff -j RETURN"))
        assertTrue(withReject.contains("-A SB_HS_OUT6_FILTER -m owner --uid-owner 10424 -j RETURN"))
        assertTrue(withReject.contains("-A SB_HS_OUT6_FILTER -d fe80::/10 -j RETURN"))
        assertTrue(withReject.contains("-A SB_HS_OUT6_FILTER -d ff00::/8 -j RETURN"))
        assertTrue(withReject.contains("-A SB_HS_OUT6_FILTER -d fc00::/7 -j RETURN"))
        assertTrue(withReject.contains("-A SB_HS_OUT6_FILTER -j REJECT"))
        assertTrue(withReject.contains("-I OUTPUT 1 -j SB_HS_OUT6_FILTER"))

        val withDropFallback = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_DIRECT_TPROXY,
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "",
            redirPort = 17892,
            tproxyPort = 17893,
            dnsPort = 15353,
            hijackDns = true,
            blockIpv6 = true,
            enableSysctlTuning = false,
            enableLocalOutputProxy = true,
            hasIp6XtOwner = false,
            hasIp6Reject = false,
            selfUid = 10424,
        )
        assertFalse(withDropFallback.contains("-A SB_HS_OUT6_FILTER -m owner"))
        assertFalse(withDropFallback.contains("-A SB_HS_OUT6_FILTER -j REJECT"))
        assertTrue(withDropFallback.contains("-A SB_HS_OUT6_FILTER -j DROP"))
    }

    @Test
    fun firewallDirectTProxyLocalOutputPerAppAndCleanupRemoveAllNewChains() {
        val allowScript = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_DIRECT_TPROXY,
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "",
            redirPort = 17892,
            tproxyPort = 17893,
            dnsPort = 15353,
            hijackDns = true,
            blockIpv6 = true,
            enableSysctlTuning = false,
            enableLocalOutputProxy = true,
            hasXtOwner = true,
            hasIp6XtOwner = true,
            hasIp6Reject = true,
            selfUid = 10424,
            perAppMode = LocalPerAppMode.ALLOW_LIST,
            perAppUids = listOf(10200, -1, 10201, 10424),
        )
        assertTrue(allowScript.contains("-A SB_HS_OUT_NAT -m owner --uid-owner 10200 -j SB_HS_OUT_NAT_APP"))
        assertTrue(allowScript.contains("-A SB_HS_OUT_NAT -m owner --uid-owner 10201 -j SB_HS_OUT_NAT_APP"))
        assertTrue(allowScript.contains("-A SB_HS_OUT_MANGLE -m owner --uid-owner 10200 -j SB_HS_OUT_MANGLE_APP"))
        assertTrue(allowScript.contains("-A SB_HS_OUT6_FILTER -m owner --uid-owner 10200 -j SB_HS_OUT6_APP"))
        assertTrue(allowScript.contains("-A SB_HS_OUT_NAT_APP -p tcp --dport 53 -j REDIRECT --to-ports 15353"))
        assertTrue(allowScript.contains("-A SB_HS_OUT_MANGLE_APP -p udp --dport 53 -j MARK --set-mark 0x1000/0xffffffff"))
        assertTrue(allowScript.contains("-A SB_HS_OUT_MANGLE_APP -p udp -j MARK --set-mark 0x1000/0xffffffff"))
        assertTrue(allowScript.contains("-A SB_HS_OUT6_APP -j REJECT"))
        assertFalse(allowScript.contains("--uid-owner -1"))

        val disallowScript = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_DIRECT_TPROXY,
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "",
            redirPort = 17892,
            tproxyPort = 17893,
            dnsPort = 15353,
            hijackDns = true,
            blockIpv6 = true,
            enableSysctlTuning = false,
            enableLocalOutputProxy = true,
            hasXtOwner = true,
            hasIp6XtOwner = true,
            hasIp6Reject = true,
            selfUid = 10424,
            perAppMode = LocalPerAppMode.DISALLOW_LIST,
            perAppUids = listOf(10300),
        )
        assertTrue(disallowScript.contains("-A SB_HS_OUT_NAT -m owner --uid-owner 10300 -j RETURN"))
        assertTrue(disallowScript.contains("-A SB_HS_OUT_MANGLE -m owner --uid-owner 10300 -j RETURN"))
        assertTrue(disallowScript.contains("-A SB_HS_OUT6_FILTER -m owner --uid-owner 10300 -j RETURN"))
        assertFalse(disallowScript.contains("SB_HS_OUT_NAT_APP"))

        val noOwnerScript = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_DIRECT_TPROXY,
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "",
            redirPort = 17892,
            tproxyPort = 17893,
            dnsPort = 15353,
            hijackDns = true,
            blockIpv6 = true,
            enableSysctlTuning = false,
            enableLocalOutputProxy = true,
            hasXtOwner = false,
            hasIp6XtOwner = false,
            selfUid = 10424,
            perAppMode = LocalPerAppMode.ALLOW_LIST,
            perAppUids = listOf(10200),
        )
        assertFalse(noOwnerScript.contains("-m owner"))
        assertFalse(noOwnerScript.contains("SB_HS_OUT_NAT_APP"))

        val cleanup = HotspotFirewallBuilder.buildCleanupScript(
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "",
        )
        for (chain in listOf(
            "SB_HS_OUT_NAT",
            "SB_HS_OUT_NAT_APP",
            "SB_HS_OUT_MANGLE",
            "SB_HS_OUT_MANGLE_APP",
            "SB_HS_LO_TPROXY",
            "SB_HS_OUT6_FILTER",
            "SB_HS_OUT6_APP",
        )) {
            assertTrue("Missing flush for $chain", cleanup.contains("-F $chain"))
            assertTrue("Missing delete for $chain", cleanup.contains("-X $chain"))
        }
        assertTrue(cleanup.contains("-D OUTPUT -j SB_HS_OUT_NAT"))
        assertTrue(cleanup.contains("-D OUTPUT -j SB_HS_OUT_MANGLE"))
        assertTrue(cleanup.contains("-D PREROUTING -i lo -m mark --mark 0x1000/0xffffffff -j SB_HS_LO_TPROXY"))
        assertTrue(cleanup.contains("-D INPUT -i lo -j SB_HS_INPUT"))
        assertTrue(cleanup.contains("-D OUTPUT -j SB_HS_OUT6_FILTER"))
    }

    @Test
    fun firewallHybridDirectOptimizationsFastPathGuardRejectAndSysctl() {
        val script = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_HYBRID_DIRECT,
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "tun42",
            redirPort = 17892,
            dnsPort = 15353,
            hijackDns = true,
            blockIpv6 = true,
            enableSysctlTuning = true,
            hasXtConntrack = true,
            hasIp6Reject = true,
        )

        val idxDnsUdp = script.indexOf("-A SB_HS_NAT -i wlan2 -p udp --dport 53 -j REDIRECT --to-ports 15353")
        val idxDnsTcp = script.indexOf("-A SB_HS_NAT -i wlan2 -p tcp --dport 53 -j REDIRECT --to-ports 15353")
        val idxNonTcp = script.indexOf("-A SB_HS_NAT -i wlan2 ! -p tcp -j RETURN")
        val idx192 = script.indexOf("-A SB_HS_NAT -i wlan2 -d 192.168.0.0/16 -j RETURN")
        val idx10 = script.indexOf("-A SB_HS_NAT -i wlan2 -d 10.0.0.0/8 -j RETURN")
        val idx172 = script.indexOf("-A SB_HS_NAT -i wlan2 -d 172.16.0.0/12 -j RETURN")
        val idx224 = script.indexOf("-A SB_HS_NAT -i wlan2 -d 224.0.0.0/4 -j RETURN")
        val idxPriv = script.indexOf("-A SB_HS_NAT -i wlan2 -d 0.0.0.0/8 -j RETURN")
        assertTrue(idxDnsUdp >= 0 && idxDnsTcp > idxDnsUdp && idxNonTcp > idxDnsTcp)
        assertTrue(idx192 > idxNonTcp && idx10 > idx192 && idx172 > idx10 && idx224 > idx172 && idxPriv > idx224)

        assertTrue(script.contains("if ! ip -batch - << SB_HS_RT_EOF 2>/dev/null; then"))
        assertTrue(script.contains("route replace throw 0.0.0.0/8 table 2025"))
        assertTrue(script.contains("route replace throw 240.0.0.0/4 table 2025"))
        assertTrue(script.contains("  ip route replace throw 0.0.0.0/8 table 2025"))
        assertTrue(script.contains("  ip route replace default dev \$TUN table 2025"))
        assertFalse(script.contains("throw 198.18.0.0/15"))

        val idxEst = script.indexOf("-A SB_HS_FWD -i tun42 -o wlan2 -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT")
        val idxNew = script.indexOf("-A SB_HS_FWD -i wlan2 -o tun42 -j ACCEPT")
        assertTrue(idxEst >= 0 && idxNew > idxEst)
        assertTrue(script.contains("-A SB_HS_POST -o tun42 -j MASQUERADE"))

        val idxRetLo = script.indexOf("-A SB_HS_INPUT -i lo -j RETURN")
        val idxRetHs = script.indexOf("-A SB_HS_INPUT -i wlan2 -j RETURN")
        val idxDropDnsUdp = script.indexOf("-A SB_HS_INPUT -p udp --dport 15353 -j DROP")
        val idxDropDnsTcp = script.indexOf("-A SB_HS_INPUT -p tcp --dport 15353 -j DROP")
        val idxDropRedir = script.indexOf("-A SB_HS_INPUT -p tcp --dport 17892 -j DROP")
        assertTrue(idxRetLo >= 0 && idxRetHs > idxRetLo && idxDropDnsUdp > idxRetHs && idxDropDnsTcp > idxDropDnsUdp && idxDropRedir > idxDropDnsTcp)
        assertFalse(script.contains("! -i wlan2 ! -i lo"))
        assertTrue(script.contains("-I INPUT 2 -p tcp --dport 17892 -j SB_HS_INPUT"))
        assertTrue(script.contains("-I INPUT 3 -p udp --dport 15353 -j SB_HS_INPUT"))
        assertTrue(script.contains("-I INPUT 4 -p tcp --dport 15353 -j SB_HS_INPUT"))

        assertTrue(script.contains("-A SB_HS_FWD6 -i wlan2 -j REJECT"))
        assertTrue(script.contains("net.ipv4.conf.default.rp_filter=0"))
        assertTrue(script.contains("net.core.rmem_default=524288"))
        assertTrue(script.contains("net.core.wmem_default=524288"))
        assertTrue(script.contains("net.ipv4.udp_rmem_min=16384"))
        assertTrue(script.contains("net.ipv4.udp_wmem_min=16384"))
        assertTrue(script.contains("net.ipv4.tcp_mtu_probing=1"))
        assertTrue(script.contains("net.ipv4.tcp_slow_start_after_idle=0"))
        assertTrue(script.contains("net.ipv4.tcp_fastopen=3"))
        assertTrue(script.contains("net.core.somaxconn=4096"))
        assertTrue(script.contains("net.ipv4.tcp_max_syn_backlog=4096"))
        assertTrue(script.contains("net.netfilter.nf_conntrack_max=65536"))
        assertTrue(script.contains("grep -qw bbr /proc/sys/net/ipv4/tcp_available_congestion_control"))
        assertTrue(script.contains("net.core.default_qdisc=fq"))
        assertTrue(script.contains("net.ipv4.tcp_congestion_control=bbr"))

        val dropFallback = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_HYBRID_DIRECT,
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "tun42",
            redirPort = 17892,
            dnsPort = 15353,
            hijackDns = true,
            blockIpv6 = true,
            enableSysctlTuning = false,
            hasXtConntrack = false,
            hasIp6Reject = false,
        )
        assertTrue(dropFallback.contains("-A SB_HS_FWD -i tun42 -o wlan2 -m state --state RELATED,ESTABLISHED -j ACCEPT"))
        assertTrue(dropFallback.contains("-A SB_HS_FWD6 -i wlan2 -j DROP"))

        val cleanup = HotspotFirewallBuilder.buildCleanupScript(
            iptablesBin = "iptables-nft",
            ip6tablesBin = "ip6tables-nft",
            hotspotIface = "wlan2",
            tunIface = "tun42",
            sysctlSnapshot = HotspotFirewallBuilder.SysctlSnapshot(
                rpFilterDefault = "1",
                rmemDefault = "212992",
                wmemDefault = "212992",
                udpRmemMin = "4096",
                udpWmemMin = "4096",
                tcpMtuProbing = "0",
                tcpSlowStartAfterIdle = "1",
                tcpFastopen = "1",
                somaxconn = "128",
                tcpMaxSynBacklog = "512",
                nfConntrackMax = "32768",
                defaultQdisc = "pfifo_fast",
                tcpCongestionControl = "cubic",
            ),
        )
        assertTrue(cleanup.contains("\$IPT -t filter -S FORWARD 2>/dev/null | grep ' -j SB_HS_FWD'"))
        assertTrue(cleanup.contains("\$IPT -t mangle -S FORWARD 2>/dev/null | grep ' -j SB_HS_MANGLE'"))
        assertTrue(cleanup.contains("net.ipv4.conf.default.rp_filter='1'"))
        assertTrue(cleanup.contains("net.core.rmem_default='212992'"))
        assertTrue(cleanup.contains("net.core.wmem_default='212992'"))
        assertTrue(cleanup.contains("net.ipv4.udp_rmem_min='4096'"))
        assertTrue(cleanup.contains("net.ipv4.udp_wmem_min='4096'"))
        assertTrue(cleanup.contains("net.ipv4.tcp_mtu_probing='0'"))
        assertTrue(cleanup.contains("net.ipv4.tcp_slow_start_after_idle='1'"))
        assertTrue(cleanup.contains("net.ipv4.tcp_fastopen='1'"))
        assertTrue(cleanup.contains("net.core.somaxconn='128'"))
        assertTrue(cleanup.contains("net.ipv4.tcp_max_syn_backlog='512'"))
        assertTrue(cleanup.contains("net.netfilter.nf_conntrack_max='32768'"))
        assertTrue(cleanup.contains("net.core.default_qdisc='pfifo_fast'"))
        assertTrue(cleanup.contains("net.ipv4.tcp_congestion_control='cubic'"))
    }

    @Test
    fun preprocessorHybridReverseMappingTagIsolationAndTunWarnings() {
        val raw = """
            {
              "dns": {
                "servers": [
                  { "tag": "dns_local", "address": "local" }
                ],
                "rules": [
                  { "inbound": "tun-in", "server": "dns_local" }
                ]
              },
              "inbounds": [
                { "type": "tun", "tag": "tun-in", "address": ["172.19.0.1/30"], "mtu": 9000, "stack": "gvisor" }
              ],
              "route": {
                "rules": [
                  { "inbound": "tun-in", "outbound": "direct" }
                ]
              }
            }
        """.trimIndent()

        val res = HotspotConfigPreprocessor.prepareConfigForKernel(
            rawJSON = raw,
            config = HotspotShareConfig(enabled = true, mode = HotspotShareMode.ROOT_HYBRID_DIRECT, hijackDns = true),
        )
        val root = JSONObject(res.kernelJSON)
        assertTrue(root.getJSONObject("dns").getBoolean("reverse_mapping"))
        assertEquals("local", root.getJSONObject("dns").getJSONArray("servers").getJSONObject(0).getString("address"))

        val routeRules = root.getJSONObject("route").getJSONArray("rules")
        assertEquals("hijack-dns", routeRules.getJSONObject(0).getString("action"))
        assertEquals("sniff", routeRules.getJSONObject(1).getString("action"))
        val expandedRouteInbounds = routeRules.getJSONObject(2).getJSONArray("inbound").let { arr ->
            (0 until arr.length()).map { arr.getString(it) }
        }
        assertTrue(expandedRouteInbounds.contains(HotspotConfigPreprocessor.TAG_REDIR))
        assertFalse(expandedRouteInbounds.contains(HotspotConfigPreprocessor.TAG_DNS))

        val expandedDnsInbounds = root.getJSONObject("dns").getJSONArray("rules").getJSONObject(0).getJSONArray("inbound").let { arr ->
            (0 until arr.length()).map { arr.getString(it) }
        }
        assertTrue(expandedDnsInbounds.containsAll(listOf("tun-in", HotspotConfigPreprocessor.TAG_REDIR, HotspotConfigPreprocessor.TAG_DNS)))

        val tunObj = root.getJSONArray("inbounds").getJSONObject(0)
        assertEquals(9000, tunObj.getInt("mtu"))
        assertEquals("gvisor", tunObj.getString("stack"))
        assertTrue(res.warnings.any { it.contains("mtu=9000") })
        assertTrue(res.warnings.any { it.contains("stack=gvisor") })
    }

    @Test
    fun prepareConfigForRootHelperFallbackWhenClashApiUnset() {
        val raw = """{ "inbounds": [], "outbounds": [{"type": "direct", "tag": "direct"}], "route": { "rules": [] } }"""
        val cfg = HotspotShareConfig(enabled = true, mode = HotspotShareMode.ROOT_DIRECT_TPROXY, helperApiPort = 19090)
        val res = HotspotConfigPreprocessor.prepareConfigForRootHelper(
            rawJSON = raw,
            config = cfg,
            apiPort = 19090,
            apiSecret = "rand-secret-123",
        )
        val clashApi = JSONObject(res.kernelJSON).getJSONObject("experimental").getJSONObject("clash_api")
        assertEquals("127.0.0.1:19090", clashApi.getString("external_controller"))
        assertEquals("rand-secret-123", clashApi.getString("secret"))
        val resolved = res.clashApiResolution!!
        assertFalse(resolved.usesCustomConfig)
        assertTrue(resolved.usesRandomSecret)
        assertEquals("127.0.0.1", resolved.controlHost)
        assertEquals(19090, resolved.controlPort)
    }

    @Test
    fun prepareConfigForRootHelperPreservesLoopbackWithCustomSecretAndFields() {
        val raw = """
            {
              "inbounds": [],
              "outbounds": [{"type": "direct", "tag": "direct"}],
              "route": { "rules": [] },
              "experimental": {
                "clash_api": {
                  "external_controller": "127.0.0.1:9090",
                  "secret": "my-secret",
                  "external_ui": "ui",
                  "external_ui_download_url": "https://example.com/ui.zip",
                  "external_ui_download_detour": "direct",
                  "access_control_allow_origin": ["*"],
                  "access_control_allow_private_network": true,
                  "default_mode": "Rule",
                  "store_mode": true,
                  "cache_file": "old.db"
                }
              }
            }
        """.trimIndent()
        val cfg = HotspotShareConfig(enabled = true, mode = HotspotShareMode.ROOT_DIRECT_TPROXY, helperApiPort = 19090)
        val res = HotspotConfigPreprocessor.prepareConfigForRootHelper(
            rawJSON = raw,
            config = cfg,
            apiPort = 19090,
            apiSecret = "should-not-override",
        )
        val clashApi = JSONObject(res.kernelJSON).getJSONObject("experimental").getJSONObject("clash_api")
        assertEquals("127.0.0.1:9090", clashApi.getString("external_controller"))
        assertEquals("my-secret", clashApi.getString("secret"))
        assertEquals("ui", clashApi.getString("external_ui"))
        assertEquals("https://example.com/ui.zip", clashApi.getString("external_ui_download_url"))
        assertEquals("direct", clashApi.getString("external_ui_download_detour"))
        assertTrue(clashApi.getBoolean("access_control_allow_private_network"))
        assertEquals("Rule", clashApi.getString("default_mode"))
        assertFalse(clashApi.has("store_mode"))
        assertFalse(clashApi.has("cache_file"))
        val resolved = res.clashApiResolution!!
        assertTrue(resolved.usesCustomConfig)
        assertFalse(resolved.usesRandomSecret)
        assertEquals("127.0.0.1", resolved.controlHost)
        assertEquals(9090, resolved.controlPort)
        assertTrue(res.warnings.isEmpty())
    }

    @Test
    fun prepareConfigForRootHelperAllowsLoopbackWithoutSecret() {
        val raw = """
            {
              "inbounds": [],
              "outbounds": [{"type": "direct", "tag": "direct"}],
              "route": { "rules": [] },
              "experimental": {
                "clash_api": { "external_controller": "127.0.0.1:9090" }
              }
            }
        """.trimIndent()
        val cfg = HotspotShareConfig(enabled = true, mode = HotspotShareMode.ROOT_DIRECT_TPROXY, helperApiPort = 19090)
        val res = HotspotConfigPreprocessor.prepareConfigForRootHelper(
            rawJSON = raw,
            config = cfg,
            apiPort = 19090,
            apiSecret = "should-not-inject",
        )
        val clashApi = JSONObject(res.kernelJSON).getJSONObject("experimental").getJSONObject("clash_api")
        assertEquals("127.0.0.1:9090", clashApi.getString("external_controller"))
        assertFalse(clashApi.has("secret"))
        val resolved = res.clashApiResolution!!
        assertTrue(resolved.usesCustomConfig)
        assertFalse(resolved.usesRandomSecret)
        assertTrue(resolved.warnings.isEmpty())
    }

    @Test
    fun prepareConfigForRootHelperMapsWildcardAndWarnsWhenSecretEmpty() {
        val rawWithSecret = """
            {
              "inbounds": [],
              "outbounds": [{"type": "direct", "tag": "direct"}],
              "route": { "rules": [] },
              "experimental": {
                "clash_api": { "external_controller": "0.0.0.0:9090", "secret": "lan-sec" }
              }
            }
        """.trimIndent()
        val cfg = HotspotShareConfig(enabled = true, mode = HotspotShareMode.ROOT_DIRECT_TPROXY, helperApiPort = 19090)
        val resWithSecret = HotspotConfigPreprocessor.prepareConfigForRootHelper(rawWithSecret, cfg, apiSecret = "rand")
        val clashWithSecret = JSONObject(resWithSecret.kernelJSON).getJSONObject("experimental").getJSONObject("clash_api")
        assertEquals("0.0.0.0:9090", clashWithSecret.getString("external_controller"))
        assertEquals("lan-sec", clashWithSecret.getString("secret"))
        assertEquals("127.0.0.1", resWithSecret.clashApiResolution!!.controlHost)
        assertEquals(9090, resWithSecret.clashApiResolution!!.controlPort)
        assertTrue(resWithSecret.warnings.isEmpty())

        val rawNoSecret = """
            {
              "inbounds": [],
              "outbounds": [{"type": "direct", "tag": "direct"}],
              "route": { "rules": [] },
              "experimental": {
                "clash_api": { "external_controller": "0.0.0.0:9090" }
              }
            }
        """.trimIndent()
        val resNoSecret = HotspotConfigPreprocessor.prepareConfigForRootHelper(rawNoSecret, cfg, apiSecret = "rand")
        val clashNoSecret = JSONObject(resNoSecret.kernelJSON).getJSONObject("experimental").getJSONObject("clash_api")
        assertEquals("0.0.0.0:9090", clashNoSecret.getString("external_controller"))
        assertFalse(clashNoSecret.has("secret"))
        assertEquals("127.0.0.1", resNoSecret.clashApiResolution!!.controlHost)
        assertTrue(resNoSecret.warnings.any { it.contains("non-loopback") && it.contains("secret") })
    }

    @Test
    fun parseExternalControllerSupportsIpv6WildcardLoopbackAndRejectsInvalid() {
        val v6Wild = HotspotConfigPreprocessor.resolveClashApiConfig(
            """{ "experimental": { "clash_api": { "external_controller": "[::]:9090", "secret": "s" } } }""",
        )
        assertEquals("[::]:9090", v6Wild.externalController)
        assertEquals("::1", v6Wild.controlHost)
        assertEquals(9090, v6Wild.controlPort)
        assertTrue(v6Wild.usesCustomConfig)

        val v6Loop = HotspotConfigPreprocessor.resolveClashApiConfig(
            """{ "experimental": { "clash_api": { "external_controller": "[::1]:9090" } } }""",
        )
        assertEquals("[::1]:9090", v6Loop.externalController)
        assertEquals("::1", v6Loop.controlHost)
        assertEquals(9090, v6Loop.controlPort)
        assertTrue(v6Loop.warnings.isEmpty())

        val colonOnly = HotspotConfigPreprocessor.resolveClashApiConfig(
            """{ "experimental": { "clash_api": { "external_controller": ":9091" } } }""",
        )
        assertEquals(":9091", colonOnly.externalController)
        assertEquals("127.0.0.1", colonOnly.controlHost)
        assertEquals(9091, colonOnly.controlPort)
        assertTrue(colonOnly.warnings.any { it.contains("non-loopback") })

        val badPort = HotspotConfigPreprocessor.resolveClashApiConfig(
            rawJSON = """{ "experimental": { "clash_api": { "external_controller": "bad:port" } } }""",
            fallbackApiPort = 19090,
            fallbackSecret = "fb",
        )
        assertEquals("127.0.0.1:19090", badPort.externalController)
        assertEquals("fb", badPort.secret)
        assertFalse(badPort.usesCustomConfig)
        assertTrue(badPort.usesRandomSecret)
        assertTrue(badPort.warnings.any { it.contains("Invalid") })

        val outOfRange = HotspotConfigPreprocessor.resolveClashApiConfig(
            rawJSON = """{ "experimental": { "clash_api": { "external_controller": "127.0.0.1:99999" } } }""",
            fallbackApiPort = 19090,
            fallbackSecret = "fb2",
        )
        assertEquals("127.0.0.1:19090", outOfRange.externalController)
        assertEquals("fb2", outOfRange.secret)
        assertTrue(outOfRange.warnings.any { it.contains("Invalid") })

        assertEquals("[::1]:9090", ClashApiClient.formatHostHeader("::1", 9090))
        assertEquals("[::1]:9090", ClashApiClient.formatHostHeader("[::1]", 9090))
        assertEquals("127.0.0.1:9090", ClashApiClient.formatHostHeader("127.0.0.1", 9090))
    }
}
