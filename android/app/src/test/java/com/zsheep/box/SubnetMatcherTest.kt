package com.zsheep.box.subnet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubnetMatcherTest {
    @Test
    fun evaluatesSsidBssidRouterAndTypeInPriorityOrder() {
        val group = SubnetGroupConfig(
            tag = "AutoNet",
            rules = listOf(
                SubnetRuleItem(type = SubnetConditionType.SSID, pattern = "Corp-*", outboundTag = "CorpProxy"),
                SubnetRuleItem(type = SubnetConditionType.BSSID, pattern = "AA:BB:CC:1:2:0F", outboundTag = "LabDirect"),
                SubnetRuleItem(type = SubnetConditionType.ROUTER, pattern = "192.168.50.*", outboundTag = "HomeDirect"),
                SubnetRuleItem(type = SubnetConditionType.TYPE, pattern = "CELLULAR", outboundTag = "MobileProxy"),
            ),
            defaultOutbound = "FallbackProxy",
        )

        val corpWifi = NetworkEnvironmentSnapshot(
            type = PhysicalNetworkType.WIFI,
            ssid = "Corp-5G",
            bssid = "00:11:22:33:44:55",
            router = "10.0.0.1",
        )
        assertEquals("CorpProxy", SubnetMatcher.evaluate(group, corpWifi).selectedOutbound)

        val labWifi = NetworkEnvironmentSnapshot(
            type = PhysicalNetworkType.WIFI,
            ssid = "Other",
            bssid = "aa-bb-cc-01-02-f",
            router = "10.0.0.1",
        )
        assertEquals("LabDirect", SubnetMatcher.evaluate(group, labWifi).selectedOutbound)

        val homeWifi = NetworkEnvironmentSnapshot(
            type = PhysicalNetworkType.WIFI,
            ssid = "Home",
            router = "192.168.50.1",
        )
        assertEquals("HomeDirect", SubnetMatcher.evaluate(group, homeWifi).selectedOutbound)

        val cellular = NetworkEnvironmentSnapshot(type = PhysicalNetworkType.CELLULAR)
        assertEquals("MobileProxy", SubnetMatcher.evaluate(group, cellular).selectedOutbound)

        val unknown = NetworkEnvironmentSnapshot(type = PhysicalNetworkType.UNKNOWN)
        val fallbackRes = SubnetMatcher.evaluate(group, unknown)
        assertEquals("FallbackProxy", fallbackRes.selectedOutbound)
        assertNull(fallbackRes.matchedRuleIndex)
    }

    @Test
    fun supportsNetworkTypeAliases() {
        val group = SubnetGroupConfig(
            tag = "TypeNet",
            rules = listOf(
                SubnetRuleItem(type = SubnetConditionType.TYPE, pattern = "ETHERNET", outboundTag = "WiredDirect"),
                SubnetRuleItem(type = SubnetConditionType.TYPE, pattern = "5G", outboundTag = "CellProxy"),
            ),
            defaultOutbound = "Default",
        )
        assertEquals(
            "WiredDirect",
            SubnetMatcher.evaluate(group, NetworkEnvironmentSnapshot(type = PhysicalNetworkType.WIRED)).selectedOutbound,
        )
        assertEquals(
            "CellProxy",
            SubnetMatcher.evaluate(group, NetworkEnvironmentSnapshot(type = PhysicalNetworkType.CELLULAR)).selectedOutbound,
        )
    }

    @Test
    fun switchesBetweenSim1AndSim2OnCellularAndIgnoresOnWifi() {
        val group = SubnetGroupConfig(
            tag = "DualSim",
            rules = listOf(
                SubnetRuleItem(type = SubnetConditionType.TYPE, pattern = "WIFI", outboundTag = "HomeWifiProxy"),
                SubnetRuleItem(type = SubnetConditionType.SIM, pattern = "SIM1", outboundTag = "Sim1Proxy"),
                SubnetRuleItem(type = SubnetConditionType.SIM, pattern = "sim 2", outboundTag = "Sim2Proxy"),
            ),
            defaultOutbound = "FallbackProxy",
        )

        val sim1Cellular = NetworkEnvironmentSnapshot(
            type = PhysicalNetworkType.CELLULAR,
            activeDataSimSlot = "SIM1",
            activeDataSimCarrier = "China Mobile",
            activeDataSubscriptionId = 1,
        )
        val sim2Cellular = NetworkEnvironmentSnapshot(
            type = PhysicalNetworkType.CELLULAR,
            activeDataSimSlot = "SIM2",
            activeDataSimCarrier = "China Unicom",
            activeDataSubscriptionId = 2,
        )
        val wifiWhileSim1Active = NetworkEnvironmentSnapshot(
            type = PhysicalNetworkType.WIFI,
            ssid = "Office",
            activeDataSimSlot = "SIM1",
            activeDataSubscriptionId = 1,
        )

        assertEquals("Sim1Proxy", SubnetMatcher.evaluate(group, sim1Cellular).selectedOutbound)
        assertEquals("Sim2Proxy", SubnetMatcher.evaluate(group, sim2Cellular).selectedOutbound)
        assertEquals("HomeWifiProxy", SubnetMatcher.evaluate(group, wifiWhileSim1Active).selectedOutbound)
        assertEquals(false, sim1Cellular.environmentKey == sim2Cellular.environmentKey)

        // Without explicit WIFI rule, SIM rule must not falsely match while connected to Wi-Fi
        val simOnlyGroup = SubnetGroupConfig(
            tag = "SimOnly",
            rules = listOf(SubnetRuleItem(type = SubnetConditionType.SIM, pattern = "1", outboundTag = "Sim1Proxy")),
            defaultOutbound = "FallbackProxy",
        )
        assertEquals("FallbackProxy", SubnetMatcher.evaluate(simOnlyGroup, wifiWhileSim1Active).selectedOutbound)
        assertEquals("Sim1Proxy", SubnetMatcher.evaluate(simOnlyGroup, sim1Cellular).selectedOutbound)
    }
}
