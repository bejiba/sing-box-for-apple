package com.zsheep.box.hotspot

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class HotspotShareMode(val value: Int) {
    OFF(0),
    ROOT_HYBRID_DIRECT(1),
    ROOT_TUN_FORWARD(2),
    LAN_PROXY(3),
    SYSTEM_COMPAT(4),
    // Keep value=5 for backward compatibility with existing SharedPreferences entries (0..4)
    ROOT_DIRECT_TPROXY(5),
    ;

    val requiresRoot: Boolean
        get() = this == ROOT_DIRECT_TPROXY || this == ROOT_HYBRID_DIRECT || this == ROOT_TUN_FORWARD

    companion object {
        fun fromValue(v: Int): HotspotShareMode =
            entries.firstOrNull { it.value == v } ?: OFF
    }
}

enum class HotspotBandHint {
    UNKNOWN,
    BAND_2_4GHZ,
    BAND_5GHZ,
    BAND_6GHZ,
    ETHERNET_USB,
}

data class HotspotShareConfig(
    val enabled: Boolean = false,
    val mode: HotspotShareMode = HotspotShareMode.ROOT_DIRECT_TPROXY,
    val manualInterface: String = "",
    val redirPort: Int = DEFAULT_REDIR_PORT,
    val tproxyPort: Int = DEFAULT_TPROXY_PORT,
    val dnsPort: Int = DEFAULT_DNS_PORT,
    val lanProxyPort: Int = DEFAULT_LAN_PROXY_PORT,
    val helperApiPort: Int = DEFAULT_HELPER_API_PORT,
    val tproxyTcpEnabled: Boolean = false,
    val lanProxyUsername: String = "",
    val lanProxyPassword: String = "",
    val hijackDns: Boolean = true,
    val blockIpv6: Boolean = true,
    val disableTetherOffload: Boolean = true,
    val enableSysctlTuning: Boolean = false,
    val keepAwake: Boolean = true,
    val systemCompatZeroRoute: Boolean = false,
) {
    companion object {
        const val DEFAULT_REDIR_PORT = 17892
        const val DEFAULT_TPROXY_PORT = 17893
        const val DEFAULT_DNS_PORT = 15353
        const val DEFAULT_LAN_PROXY_PORT = 7890
        const val DEFAULT_HELPER_API_PORT = 19090
    }
}

data class HotspotInterfaceInfo(
    val name: String,
    val ipv4: String? = null,
    val prefixLength: Int = 24,
    val isUp: Boolean = false,
    val isUsb: Boolean = false,
    val isWifiAp: Boolean = false,
)

/**
 * 4-group admission probe for Tier 1 ROOT_DIRECT_TPROXY + bonus non-blocking probes.
 *
 * Group 1 (Root & Helper ELF): hasRootUid0, hasHelperBinary
 * Group 2 (Firewall & Policy Routing): iptablesBinary, hasNatTable, hasMangleTable,
 *                                      hasXtRedirect, hasXtTProxy, hasXtMark, hasPolicyRouting
 * Group 3 (Kernel & Platform): canIpForward, canDisableRpFilter, tetherOffloadStatus
 * Group 4 (Network Topology): evaluated dynamically against active hotspot & upstream interfaces
 * Bonus (non-blocking): hasIp6Tables, hasXtOwner, hasXtConntrack, hasIp6XtOwner, hasIp6Reject
 */
data class TProxyAdmissionReport(
    val hasRootUid0: Boolean = false,
    val hasHelperBinary: Boolean = false,
    val helperBinaryDetail: String = "",
    val iptablesBinary: String = "",
    val ip6tablesBinary: String = "",
    val hasNatTable: Boolean = false,
    val hasMangleTable: Boolean = false,
    val hasXtRedirect: Boolean = false,
    val hasXtTProxy: Boolean = false,
    val hasXtMark: Boolean = false,
    val hasPolicyRouting: Boolean = false,
    val canIpForward: Boolean = false,
    val canDisableRpFilter: Boolean = false,
    val tetherOffloadStatus: String = "unknown",
    val hasIp6Tables: Boolean = false,
    val hasXtOwner: Boolean = false,
    val hasXtConntrack: Boolean = false,
    val hasIp6XtOwner: Boolean = false,
    val hasIp6Reject: Boolean = false,
    val detail: String = "",
) {
    fun needsRedirect(tproxyTcpEnabled: Boolean, hijackDns: Boolean): Boolean =
        !tproxyTcpEnabled || hijackDns

    fun canRunTProxy(
        tproxyTcpEnabled: Boolean,
        hijackDns: Boolean,
        hasHotspotIface: Boolean,
        hasUpstreamIface: Boolean,
        vpnActive: Boolean,
    ): Boolean = missingTProxyItems(
        tproxyTcpEnabled = tproxyTcpEnabled,
        hijackDns = hijackDns,
        hasHotspotIface = hasHotspotIface,
        hasUpstreamIface = hasUpstreamIface,
        vpnActive = vpnActive,
    ).isEmpty()

    fun missingTProxyItems(
        tproxyTcpEnabled: Boolean,
        hijackDns: Boolean,
        hasHotspotIface: Boolean,
        hasUpstreamIface: Boolean,
        vpnActive: Boolean,
    ): List<String> {
        val missing = ArrayList<String>()
        if (!hasRootUid0) missing.add("su (uid=0)")
        if (!hasHelperBinary) missing.add("libsingbox_root.so")
        if (iptablesBinary.isEmpty()) missing.add("iptables")
        if (!hasMangleTable) missing.add("mangle table")
        if (!hasXtTProxy) missing.add("xt_TPROXY")
        if (!hasXtMark) missing.add("xt_mark")
        if (!hasPolicyRouting) missing.add("ip rule / local route")
        if (needsRedirect(tproxyTcpEnabled, hijackDns)) {
            if (!hasNatTable) missing.add("nat table")
            if (!hasXtRedirect) missing.add("xt_REDIRECT")
        }
        if (!canIpForward) missing.add("ip_forward=1")
        if (!canDisableRpFilter) missing.add("rp_filter=0")
        if (!hasHotspotIface) missing.add("hotspot interface")
        if (vpnActive && !hasUpstreamIface) missing.add("physical upstream interface")
        return missing
    }

    fun canRunHybridDirect(): Boolean =
        hasRootUid0 && iptablesBinary.isNotEmpty() && hasNatTable && hasXtRedirect && canIpForward && canDisableRpFilter

    fun canRunTunForward(): Boolean =
        hasRootUid0 && iptablesBinary.isNotEmpty() && hasNatTable && canIpForward && canDisableRpFilter
}

data class RootCapabilities(
    val admission: TProxyAdmissionReport = TProxyAdmissionReport(),
) {
    val rootAvailable: Boolean get() = admission.hasRootUid0
    val hasHelperBinary: Boolean get() = admission.hasHelperBinary
    val iptablesBinary: String get() = admission.iptablesBinary
    val ip6tablesBinary: String get() = admission.ip6tablesBinary
    val hasNatTable: Boolean get() = admission.hasNatTable
    val hasMangleTable: Boolean get() = admission.hasMangleTable
    val hasXtRedirect: Boolean get() = admission.hasXtRedirect
    val hasXtTProxy: Boolean get() = admission.hasXtTProxy
    val hasXtMark: Boolean get() = admission.hasXtMark
    val hasPolicyRouting: Boolean get() = admission.hasPolicyRouting
    val hasIp6Tables: Boolean get() = admission.hasIp6Tables
    val detail: String get() = admission.detail
}

data class ModeDecision(
    val effectiveMode: HotspotShareMode,
    val fallbackChain: List<String> = emptyList(),
    val fallbackReason: String? = null,
    val error: String? = null,
)

object HotspotModeResolver {
    fun resolveEffectiveMode(
        requested: HotspotShareMode,
        report: TProxyAdmissionReport,
        hasHotspotIface: Boolean,
        hasUpstreamIface: Boolean,
        vpnActive: Boolean,
        hasTunIface: Boolean,
        tproxyTcpEnabled: Boolean = false,
        hijackDns: Boolean = true,
    ): ModeDecision {
        if (requested == HotspotShareMode.OFF) {
            return ModeDecision(HotspotShareMode.OFF)
        }
        if (!requested.requiresRoot) {
            return ModeDecision(requested)
        }

        if (!report.hasRootUid0) {
            return ModeDecision(
                effectiveMode = HotspotShareMode.OFF,
                fallbackChain = listOf(requested.name, "NO_ROOT"),
                fallbackReason = "Root unavailable (${report.detail.ifBlank { "uid != 0" }}). Switch to System Compat or LAN Proxy.",
                error = "Root (su uid=0) is unavailable.",
            )
        }

        if (report.iptablesBinary.isEmpty()) {
            return ModeDecision(
                effectiveMode = HotspotShareMode.OFF,
                fallbackChain = listOf(requested.name, "NO_IPTABLES"),
                fallbackReason = "iptables binary not found in root PATH. Switch to System Compat or LAN Proxy.",
                error = "iptables binary not found.",
            )
        }

        if (!hasHotspotIface) {
            return ModeDecision(
                effectiveMode = HotspotShareMode.OFF,
                fallbackChain = listOf(requested.name, "NO_HOTSPOT_IFACE"),
                error = "No hotspot/tether downstream interface detected. Turn on Wi-Fi Hotspot or USB Tethering first, or pick an interface manually.",
            )
        }

        if (!report.canIpForward || !report.canDisableRpFilter) {
            val sysctlMissing = buildList {
                if (!report.canIpForward) add("ip_forward=1")
                if (!report.canDisableRpFilter) add("rp_filter=0")
            }.joinToString(", ")
            return ModeDecision(
                effectiveMode = HotspotShareMode.OFF,
                fallbackChain = listOf(requested.name, "SYSCTL_DENIED"),
                fallbackReason = "Kernel sysctl prerequisite failed: $sysctlMissing.",
                error = "Cannot configure kernel forwarding ($sysctlMissing).",
            )
        }

        val chain = ArrayList<String>()
        val reasons = ArrayList<String>()
        var current = requested

        if (current == HotspotShareMode.ROOT_DIRECT_TPROXY) {
            val missing = report.missingTProxyItems(
                tproxyTcpEnabled = tproxyTcpEnabled,
                hijackDns = hijackDns,
                hasHotspotIface = hasHotspotIface,
                hasUpstreamIface = hasUpstreamIface,
                vpnActive = vpnActive,
            )
            if (missing.isEmpty()) {
                return ModeDecision(effectiveMode = HotspotShareMode.ROOT_DIRECT_TPROXY)
            }
            chain.add(HotspotShareMode.ROOT_DIRECT_TPROXY.name)
            reasons.add("ROOT_DIRECT_TPROXY missing: ${missing.joinToString(", ")}")
            current = HotspotShareMode.ROOT_HYBRID_DIRECT
        }

        if (current == HotspotShareMode.ROOT_HYBRID_DIRECT) {
            if (report.hasNatTable && report.hasXtRedirect) {
                chain.add(HotspotShareMode.ROOT_HYBRID_DIRECT.name)
                if (reasons.isNotEmpty()) {
                    reasons.add("Fell back to ROOT_HYBRID_DIRECT (TCP/DNS REDIRECT + UDP TUN).")
                }
                return ModeDecision(
                    effectiveMode = HotspotShareMode.ROOT_HYBRID_DIRECT,
                    fallbackChain = if (chain.size > 1) chain else emptyList(),
                    fallbackReason = reasons.takeIf { it.isNotEmpty() }?.joinToString(" "),
                )
            }
            chain.add(HotspotShareMode.ROOT_HYBRID_DIRECT.name)
            val hybridMissing = buildList {
                if (!report.hasNatTable) add("nat table")
                if (!report.hasXtRedirect) add("xt_REDIRECT")
            }.joinToString(", ")
            reasons.add("ROOT_HYBRID_DIRECT missing: $hybridMissing")
            current = HotspotShareMode.ROOT_TUN_FORWARD
        }

        if (current == HotspotShareMode.ROOT_TUN_FORWARD) {
            if (!report.hasNatTable) {
                chain.add("NO_NAT_TABLE")
                return ModeDecision(
                    effectiveMode = HotspotShareMode.OFF,
                    fallbackChain = chain,
                    fallbackReason = (reasons + "nat table unavailable; switch to LAN Proxy or System Compat.").joinToString(" "),
                    error = "iptables nat table unavailable.",
                )
            }
            if (!hasTunIface) {
                chain.add("NO_TUN_IFACE")
                return ModeDecision(
                    effectiveMode = HotspotShareMode.OFF,
                    fallbackChain = chain,
                    fallbackReason = (reasons + "VPN tun interface not found for ROOT_TUN_FORWARD.").joinToString(" "),
                    error = "VPN tun interface not found.",
                )
            }
            chain.add(HotspotShareMode.ROOT_TUN_FORWARD.name)
            if (reasons.isNotEmpty()) {
                reasons.add("Fell back to ROOT_TUN_FORWARD.")
            }
            return ModeDecision(
                effectiveMode = HotspotShareMode.ROOT_TUN_FORWARD,
                fallbackChain = if (chain.size > 1) chain else emptyList(),
                fallbackReason = reasons.takeIf { it.isNotEmpty() }?.joinToString(" "),
            )
        }

        return ModeDecision(HotspotShareMode.OFF)
    }
}

data class HotspotRuntimeState(
    val enabled: Boolean = false,
    val configuredMode: HotspotShareMode = HotspotShareMode.OFF,
    val effectiveMode: HotspotShareMode = HotspotShareMode.OFF,
    val isActive: Boolean = false,
    val rootAvailable: Boolean? = null,
    val helperBinaryAvailable: Boolean? = null,
    val hasXtRedirect: Boolean? = null,
    val hasXtTProxy: Boolean? = null,
    val hasXtMark: Boolean? = null,
    val hasPolicyRouting: Boolean? = null,
    val hasIp6Tables: Boolean? = null,
    val iptablesBinary: String = "",
    val activeInterface: String = "",
    val activeInterfaceIp: String = "",
    val upstreamInterface: String = "",
    val vpnTunInterface: String = "",
    val helperPid: Int? = null,
    val helperRunning: Boolean = false,
    val helperApiPort: Int = HotspotShareConfig.DEFAULT_HELPER_API_PORT,
    val helperApiAddress: String = "",
    val helperApiUsesRandomSecret: Boolean = false,
    val detectedInterfaces: List<HotspotInterfaceInfo> = emptyList(),
    val connectedClients: Int = 0,
    val bandHint: HotspotBandHint = HotspotBandHint.UNKNOWN,
    val admission: TProxyAdmissionReport? = null,
    val fallbackChain: List<String> = emptyList(),
    val fallbackReason: String? = null,
    val lastError: String? = null,
    val lanProxyEndpoint: String? = null,
    val cleanupScriptReady: Boolean = false,
)

object HotspotInterfaceMatcher {
    private val ifaceNameRegex = Regex("^[a-zA-Z0-9._-]{1,15}$")
    private val safePathRegex = Regex("^/[a-zA-Z0-9._/\\-~=+@,]+$")
    private val ipv4Regex = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")

    private val excludedPrefixes = listOf(
        "lo",
        "tun",
        "tap",
        "dummy",
        "rmnet",
        "ccmni",
        "v4-",
        "sit",
        "ip6tnl",
        "ip_vti",
        "ip6_vti",
        "erspan",
        "gre",
        "ifb",
    )

    private val wifiApExact = setOf("wlan1", "wlan2", "wlan3", "ap0", "ap1", "softap0")
    private val wifiApPrefixes = listOf("ap", "swlan", "softap", "p2p-")
    private val usbPrefixes = listOf("rndis", "ncm", "usb", "bnep", "eth")

    fun isValidIfaceName(name: String): Boolean = ifaceNameRegex.matches(name)

    fun isSafeAbsolutePath(path: String): Boolean =
        safePathRegex.matches(path) && !path.contains("..")

    fun isValidIpv4(ip: String): Boolean {
        val m = ipv4Regex.matchEntire(ip) ?: return false
        for (i in 1..4) {
            val octet = m.groupValues[i].toIntOrNull() ?: return false
            if (octet < 0 || octet > 255) return false
        }
        return true
    }

    fun isValidPort(port: Int): Boolean = port in 1..65535

    fun isValidIpv4Cidr(cidr: String): Boolean {
        val parts = cidr.split('/')
        if (parts.size != 2) return false
        val prefix = parts[1].toIntOrNull() ?: return false
        return prefix in 1..32 && isValidIpv4(parts[0])
    }

    fun toNetworkCidr(ipv4: String, prefixLength: Int): String? {
        if (prefixLength !in 1..30) return null
        val m = ipv4Regex.matchEntire(ipv4) ?: return null
        val octets = (1..4).map { m.groupValues[it].toIntOrNull() ?: return null }
        if (octets.any { it !in 0..255 }) return null
        val ipInt = (octets[0] shl 24) or (octets[1] shl 16) or (octets[2] shl 8) or octets[3]
        val mask = -1 shl (32 - prefixLength)
        val net = ipInt and mask
        return "${(net ushr 24) and 0xFF}.${(net ushr 16) and 0xFF}.${(net ushr 8) and 0xFF}.${net and 0xFF}/$prefixLength"
    }

    fun isExcludedInterface(name: String, upstreamInterface: String? = null): Boolean {
        val lower = name.lowercase()
        if (lower.isEmpty()) return true
        if (!upstreamInterface.isNullOrEmpty() && lower == upstreamInterface.lowercase()) return true
        if (lower == "wlan0") return true
        return excludedPrefixes.any { lower.startsWith(it) }
    }

    fun isWifiApInterface(name: String): Boolean {
        val lower = name.lowercase()
        if (lower in wifiApExact) return true
        return wifiApPrefixes.any { lower.startsWith(it) }
    }

    fun isUsbTetherInterface(name: String): Boolean {
        val lower = name.lowercase()
        return usbPrefixes.any { lower.startsWith(it) }
    }

    fun isCandidateDownstream(name: String, upstreamInterface: String? = null): Boolean {
        if (!isValidIfaceName(name)) return false
        if (isExcludedInterface(name, upstreamInterface)) return false
        return isWifiApInterface(name) || isUsbTetherInterface(name)
    }

    fun selectBestInterface(
        candidates: List<HotspotInterfaceInfo>,
        manualInterface: String = "",
        upstreamInterface: String? = null,
    ): HotspotInterfaceInfo? {
        val manual = manualInterface.trim()
        if (manual.isNotEmpty() && isValidIfaceName(manual) && !isExcludedInterface(manual, upstreamInterface)) {
            val matched = candidates.firstOrNull { it.name == manual }
            if (matched != null) return matched
            return HotspotInterfaceInfo(
                name = manual,
                isUp = false,
                isUsb = isUsbTetherInterface(manual),
                isWifiAp = isWifiApInterface(manual),
            )
        }

        val filtered = candidates.filter {
            isCandidateDownstream(it.name, upstreamInterface)
        }
        if (filtered.isEmpty()) return null

        return filtered.sortedWith(
            compareByDescending<HotspotInterfaceInfo> { it.isUp && !it.ipv4.isNullOrEmpty() }
                .thenByDescending { !it.ipv4.isNullOrEmpty() }
                .thenByDescending { it.isUp }
                .thenByDescending { it.isWifiAp }
                .thenByDescending { it.isUsb }
                .thenBy { it.name },
        ).firstOrNull()
    }
}

enum class LocalPerAppMode {
    DISABLED,
    ALLOW_LIST,
    DISALLOW_LIST,
}

object HotspotFirewallBuilder {
    const val ROUTE_TABLE_ID = 2025
    const val IP_RULE_PRIORITY = 9000
    const val ROUTE_RETURN_TABLE_ID = 2026
    const val IP_RULE_RETURN_PRIORITY = 8950

    /**
     * Strictly disjoint dual-mark scheme (bitwise AND == 0, full 32-bit exact match):
     * - MARK_TPROXY (0x1000 / 4096): marks diverted hotspot/local packets to route into local lo table 2025.
     * - MARK_BYPASS (0x2026 / 8230): marks Root sing-box outbound packets to prevent loops and bypass VPN tun.
     *
     * NEVER set both marks to the same value or use bit-overlapping masks (e.g. 0x1/0x1 with 0x2025).
     */
    const val MARK_TPROXY = 0x1000
    const val MARK_TPROXY_HEX = "0x1000"
    const val MARK_BYPASS = 0x2026
    const val MARK_BYPASS_HEX = "0x2026"
    const val MARK_MASK_FULL = "0xffffffff"

    const val CHAIN_NAT_PRE = "SB_HS_NAT"
    const val CHAIN_NAT_POST = "SB_HS_POST"
    const val CHAIN_MANGLE_TPROXY = "SB_HS_TPROXY"
    const val CHAIN_MANGLE_FWD = "SB_HS_MANGLE"
    const val CHAIN_FILTER_INPUT = "SB_HS_INPUT"
    const val CHAIN_FILTER_FWD = "SB_HS_FWD"
    const val CHAIN_FILTER6_FWD = "SB_HS_FWD6"

    // Scheme 2: local device transparent proxy chains (used only in ROOT_DIRECT_TPROXY single-core)
    const val CHAIN_OUT_NAT = "SB_HS_OUT_NAT"
    const val CHAIN_OUT_NAT_APP = "SB_HS_OUT_NAT_APP"
    const val CHAIN_OUT_MANGLE = "SB_HS_OUT_MANGLE"
    const val CHAIN_OUT_MANGLE_APP = "SB_HS_OUT_MANGLE_APP"
    const val CHAIN_MANGLE_LO = "SB_HS_LO_TPROXY"
    const val CHAIN_OUT6_FILTER = "SB_HS_OUT6_FILTER"
    const val CHAIN_OUT6_APP = "SB_HS_OUT6_APP"

    /**
     * Private/link-local/multicast/broadcast CIDRs returned before REDIRECT / TPROXY.
     * IMPORTANT: 198.18.0.0/15 (Fake-IP) MUST NEVER be included here.
     */
    val PRIVATE_RETURN_CIDRS = listOf(
        "192.168.0.0/16",
        "10.0.0.0/8",
        "172.16.0.0/12",
        "224.0.0.0/4",
        "127.0.0.0/8",
        "169.254.0.0/16",
        "0.0.0.0/8",
        "240.0.0.0/4",
        "255.255.255.255/32",
    )

    /**
     * Route throw prefixes in table 2025 for TUN-forwarding modes so LAN/multicast fall through.
     * IMPORTANT: 198.18.0.0/15 (Fake-IP) MUST NEVER be thrown so it routes into the VPN tun interface.
     */
    val TABLE_THROW_CIDRS = listOf(
        "0.0.0.0/8",
        "10.0.0.0/8",
        "127.0.0.0/8",
        "169.254.0.0/16",
        "172.16.0.0/12",
        "192.168.0.0/16",
        "224.0.0.0/4",
        "240.0.0.0/4",
        "255.255.255.255/32",
    )

    data class SysctlSnapshot(
        val ipForward: String? = null,
        val rpFilterAll: String? = null,
        val rpFilterDefault: String? = null,
        val rpFilterHotspot: String? = null,
        val rpFilterTun: String? = null,
        val rmemMax: String? = null,
        val wmemMax: String? = null,
        val rmemDefault: String? = null,
        val wmemDefault: String? = null,
        val udpRmemMin: String? = null,
        val udpWmemMin: String? = null,
        val tcpRmem: String? = null,
        val tcpWmem: String? = null,
        val tcpMtuProbing: String? = null,
        val tcpSlowStartAfterIdle: String? = null,
        val tcpFastopen: String? = null,
        val somaxconn: String? = null,
        val tcpMaxSynBacklog: String? = null,
        val nfConntrackMax: String? = null,
        val defaultQdisc: String? = null,
        val tcpCongestionControl: String? = null,
        val netdevMaxBacklog: String? = null,
    )

    /**
     * Builds an atomic apply script for ROOT_DIRECT_TPROXY, ROOT_HYBRID_DIRECT, or ROOT_TUN_FORWARD.
     * Note: Physical upstream interface is intentionally NOT hardcoded in iptables rules.
     */
    fun buildApplyScript(
        mode: HotspotShareMode,
        iptablesBin: String,
        ip6tablesBin: String,
        hotspotIface: String,
        tunIface: String,
        hotspotSubnet: String = "",
        redirPort: Int,
        tproxyPort: Int = HotspotShareConfig.DEFAULT_TPROXY_PORT,
        dnsPort: Int,
        tproxyTcpEnabled: Boolean = false,
        hijackDns: Boolean,
        blockIpv6: Boolean,
        enableSysctlTuning: Boolean,
        enableLocalOutputProxy: Boolean = false,
        hasXtOwner: Boolean = false,
        hasXtConntrack: Boolean = false,
        hasIp6XtOwner: Boolean = false,
        hasIp6Reject: Boolean = false,
        selfUid: Int = -1,
        perAppMode: LocalPerAppMode = LocalPerAppMode.DISABLED,
        perAppUids: List<Int> = emptyList(),
    ): String {
        require(mode.requiresRoot) { "Firewall script only applies to root modes." }
        require(HotspotInterfaceMatcher.isValidIfaceName(hotspotIface)) { "Invalid hotspot interface: $hotspotIface" }
        require(tunIface.isEmpty() || HotspotInterfaceMatcher.isValidIfaceName(tunIface)) { "Invalid tun interface: $tunIface" }
        val cleanSubnet = hotspotSubnet.trim()
        require(cleanSubnet.isEmpty() || HotspotInterfaceMatcher.isValidIpv4Cidr(cleanSubnet)) {
            "Invalid hotspot subnet: $cleanSubnet"
        }
        require(HotspotInterfaceMatcher.isValidPort(redirPort)) { "Invalid redirPort: $redirPort" }
        require(HotspotInterfaceMatcher.isValidPort(tproxyPort)) { "Invalid tproxyPort: $tproxyPort" }
        require(HotspotInterfaceMatcher.isValidPort(dnsPort)) { "Invalid dnsPort: $dnsPort" }

        val ipt = iptablesBin.ifEmpty { "iptables" }
        val iptRestore = deriveRestoreBinary(ipt)
        val ip6t = ip6tablesBin.ifEmpty { "ip6tables" }
        val ip6tRestore = deriveRestoreBinary(ip6t)
        val isTier1 = mode == HotspotShareMode.ROOT_DIRECT_TPROXY
        val useNatTable = when (mode) {
            HotspotShareMode.ROOT_DIRECT_TPROXY -> !tproxyTcpEnabled || hijackDns
            else -> true
        }
        val hasTunForForward = !isTier1 && tunIface.isNotEmpty()
        val useLocalProxy = isTier1 && enableLocalOutputProxy
        val useLocalNat = useLocalProxy && useNatTable
        val useLocalMangle = useLocalProxy
        val validSelfUid = selfUid.takeIf { it >= 0 }
        val validAppUids = perAppUids.filter { it >= 0 && it != validSelfUid }.distinct()
        val useLocalNatAllowChain = useLocalNat && hasXtOwner && perAppMode == LocalPerAppMode.ALLOW_LIST
        val useLocalMangleAllowChain = useLocalMangle && hasXtOwner && perAppMode == LocalPerAppMode.ALLOW_LIST
        val useLocalOut6 = useLocalProxy && blockIpv6 && ip6tablesBin.isNotEmpty()
        val useLocalOut6AllowChain = useLocalOut6 && hasIp6XtOwner && perAppMode == LocalPerAppMode.ALLOW_LIST

        val sb = StringBuilder()
        sb.appendLine("#!/system/bin/sh")
        sb.appendLine("IPT='$ipt'")
        sb.appendLine("IPT_RESTORE='$iptRestore'")
        sb.appendLine("IFACE='$hotspotIface'")
        if (hasTunForForward) {
            sb.appendLine("TUN='$tunIface'")
        }
        sb.appendLine()

        // Ensure custom chains exist before atomic iptables-restore --noflush
        if (useNatTable) {
            sb.appendLine("\$IPT -t nat -N $CHAIN_NAT_PRE 2>/dev/null || true")
            if (useLocalNat) {
                sb.appendLine("\$IPT -t nat -N $CHAIN_OUT_NAT 2>/dev/null || true")
                if (useLocalNatAllowChain) {
                    sb.appendLine("\$IPT -t nat -N $CHAIN_OUT_NAT_APP 2>/dev/null || true")
                }
            }
            if (hasTunForForward) {
                sb.appendLine("\$IPT -t nat -N $CHAIN_NAT_POST 2>/dev/null || true")
            }
        }
        sb.appendLine("\$IPT -t filter -N $CHAIN_FILTER_INPUT 2>/dev/null || true")
        if (hasTunForForward) {
            sb.appendLine("\$IPT -t filter -N $CHAIN_FILTER_FWD 2>/dev/null || true")
        }
        if (isTier1) {
            sb.appendLine("\$IPT -t mangle -N $CHAIN_MANGLE_TPROXY 2>/dev/null || true")
            if (useLocalMangle) {
                sb.appendLine("\$IPT -t mangle -N $CHAIN_OUT_MANGLE 2>/dev/null || true")
                if (useLocalMangleAllowChain) {
                    sb.appendLine("\$IPT -t mangle -N $CHAIN_OUT_MANGLE_APP 2>/dev/null || true")
                }
                sb.appendLine("\$IPT -t mangle -N $CHAIN_MANGLE_LO 2>/dev/null || true")
            }
        }
        if (hasTunForForward) {
            sb.appendLine("\$IPT -t mangle -N $CHAIN_MANGLE_FWD 2>/dev/null || true")
        }
        sb.appendLine()

        // Atomic iptables-restore --noflush payload scoped strictly to our custom chains
        val restore = StringBuilder()
        if (useNatTable) {
            restore.appendLine("*nat")
            restore.appendLine(":$CHAIN_NAT_PRE - [0:0]")
            restore.appendLine("-F $CHAIN_NAT_PRE")
            if (useLocalNat) {
                restore.appendLine(":$CHAIN_OUT_NAT - [0:0]")
                restore.appendLine("-F $CHAIN_OUT_NAT")
                if (useLocalNatAllowChain) {
                    restore.appendLine(":$CHAIN_OUT_NAT_APP - [0:0]")
                    restore.appendLine("-F $CHAIN_OUT_NAT_APP")
                }
            }
            if (hasTunForForward) {
                restore.appendLine(":$CHAIN_NAT_POST - [0:0]")
                restore.appendLine("-F $CHAIN_NAT_POST")
            }

            if (mode == HotspotShareMode.ROOT_HYBRID_DIRECT || mode == HotspotShareMode.ROOT_DIRECT_TPROXY) {
                // Always bypass DHCP before anything else
                restore.appendLine("-A $CHAIN_NAT_PRE -i $hotspotIface -p udp --dport 67:68 -j RETURN")
                // DNS hijack to sing-box direct inbound (must run before private CIDR returns)
                if (hijackDns) {
                    restore.appendLine("-A $CHAIN_NAT_PRE -i $hotspotIface -p udp --dport 53 -j REDIRECT --to-ports $dnsPort")
                    restore.appendLine("-A $CHAIN_NAT_PRE -i $hotspotIface -p tcp --dport 53 -j REDIRECT --to-ports $dnsPort")
                }
                // Fast-path: in ROOT_HYBRID_DIRECT, non-DNS UDP/ICMP/etc. go via TUN, never REDIRECT.
                // Skip all private CIDR checks for non-TCP flows.
                if (mode == HotspotShareMode.ROOT_HYBRID_DIRECT) {
                    restore.appendLine("-A $CHAIN_NAT_PRE -i $hotspotIface ! -p tcp -j RETURN")
                }
                // Return local/private/multicast/broadcast CIDRs (198.18.0.0/15 Fake-IP is intentionally NOT listed)
                for (cidr in PRIVATE_RETURN_CIDRS) {
                    restore.appendLine("-A $CHAIN_NAT_PRE -i $hotspotIface -d $cidr -j RETURN")
                }
                if (mode == HotspotShareMode.ROOT_HYBRID_DIRECT || (isTier1 && !tproxyTcpEnabled)) {
                    restore.appendLine("-A $CHAIN_NAT_PRE -i $hotspotIface -p tcp -j REDIRECT --to-ports $redirPort")
                }
            }

            if (useLocalNat) {
                // 1. Anti-loop: never redirect Root sing-box outbound sockets
                restore.appendLine("-A $CHAIN_OUT_NAT -m mark --mark $MARK_BYPASS_HEX/$MARK_MASK_FULL -j RETURN")
                // 2. Always bypass loopback (Clash API 127.0.0.1:19090, local IPC)
                restore.appendLine("-A $CHAIN_OUT_NAT -o lo -j RETURN")
                // 3. Always bypass DHCP
                restore.appendLine("-A $CHAIN_OUT_NAT -p udp --dport 67:68 -j RETURN")
                // 4. Local UDP DNS is hijacked via mangle MARK -> lo TPROXY (not nat OUTPUT REDIRECT):
                //    REDIRECT rewrites dst to 127.0.0.1:15353 while sing-box's unbound direct UDP socket
                //    replies with the cellular/Wi-Fi IP, causing conntrack to drop/skip un-NAT for netd.
                if (hijackDns) {
                    restore.appendLine("-A $CHAIN_OUT_NAT -p udp --dport 53 -j RETURN")
                }
                // 5. Bypass self app UID before TCP DNS/traffic hijack so app never gets Fake-IP
                if (hasXtOwner && validSelfUid != null) {
                    restore.appendLine("-A $CHAIN_OUT_NAT -m owner --uid-owner $validSelfUid -j RETURN")
                }
                val natTargetChain = if (useLocalNatAllowChain) {
                    for (uid in validAppUids) {
                        restore.appendLine("-A $CHAIN_OUT_NAT -m owner --uid-owner $uid -j $CHAIN_OUT_NAT_APP")
                    }
                    CHAIN_OUT_NAT_APP
                } else {
                    if (hasXtOwner && perAppMode == LocalPerAppMode.DISALLOW_LIST) {
                        for (uid in validAppUids) {
                            restore.appendLine("-A $CHAIN_OUT_NAT -m owner --uid-owner $uid -j RETURN")
                        }
                    }
                    CHAIN_OUT_NAT
                }
                // TCP DNS hijack must run BEFORE private CIDR returns (198.18.0.0/15 is NOT returned)
                if (hijackDns) {
                    restore.appendLine("-A $natTargetChain -p tcp --dport 53 -j REDIRECT --to-ports $dnsPort")
                }
                for (cidr in PRIVATE_RETURN_CIDRS) {
                    restore.appendLine("-A $natTargetChain -d $cidr -j RETURN")
                }
                if (!tproxyTcpEnabled) {
                    restore.appendLine("-A $natTargetChain -p tcp -j REDIRECT --to-ports $redirPort")
                }
            }

            if (hasTunForForward) {
                restore.appendLine("-A $CHAIN_NAT_POST -o $tunIface -j MASQUERADE")
            }
            restore.appendLine("COMMIT")
        }

        restore.appendLine("*filter")
        restore.appendLine(":$CHAIN_FILTER_INPUT - [0:0]")
        restore.appendLine("-F $CHAIN_FILTER_INPUT")
        if (hasTunForForward) {
            restore.appendLine(":$CHAIN_FILTER_FWD - [0:0]")
            restore.appendLine("-F $CHAIN_FILTER_FWD")
        }

        if (isTier1) {
            // Permit redirected/tproxied packets arriving at local Root sing-box sockets on OEM firewalls.
            // Note: TPROXY does NOT rewrite the destination port, so match by TPROXY mark instead of --dport.
            restore.appendLine("-A $CHAIN_FILTER_INPUT -i $hotspotIface -m mark --mark $MARK_TPROXY_HEX/$MARK_MASK_FULL -p udp -j ACCEPT")
            if (tproxyTcpEnabled) {
                restore.appendLine("-A $CHAIN_FILTER_INPUT -i $hotspotIface -m mark --mark $MARK_TPROXY_HEX/$MARK_MASK_FULL -p tcp -j ACCEPT")
            } else {
                restore.appendLine("-A $CHAIN_FILTER_INPUT -i $hotspotIface -p tcp --dport $redirPort -j ACCEPT")
            }
            if (hijackDns) {
                restore.appendLine("-A $CHAIN_FILTER_INPUT -i $hotspotIface -p udp --dport $dnsPort -j ACCEPT")
                restore.appendLine("-A $CHAIN_FILTER_INPUT -i $hotspotIface -p tcp --dport $dnsPort -j ACCEPT")
            }
            if (useLocalProxy) {
                restore.appendLine("-A $CHAIN_FILTER_INPUT -i lo -m mark --mark $MARK_TPROXY_HEX/$MARK_MASK_FULL -p udp -j ACCEPT")
                if (tproxyTcpEnabled) {
                    restore.appendLine("-A $CHAIN_FILTER_INPUT -i lo -m mark --mark $MARK_TPROXY_HEX/$MARK_MASK_FULL -p tcp -j ACCEPT")
                } else {
                    restore.appendLine("-A $CHAIN_FILTER_INPUT -i lo -p tcp --dport $redirPort -j ACCEPT")
                }
                if (hijackDns) {
                    restore.appendLine("-A $CHAIN_FILTER_INPUT -i lo -p udp --dport $dnsPort -j ACCEPT")
                    restore.appendLine("-A $CHAIN_FILTER_INPUT -i lo -p tcp --dport $dnsPort -j ACCEPT")
                }
            }
        } else if (mode == HotspotShareMode.ROOT_HYBRID_DIRECT) {
            restore.appendLine("-A $CHAIN_FILTER_INPUT -i $hotspotIface -p tcp --dport $redirPort -j ACCEPT")
            if (hijackDns) {
                restore.appendLine("-A $CHAIN_FILTER_INPUT -i $hotspotIface -p udp --dport $dnsPort -j ACCEPT")
                restore.appendLine("-A $CHAIN_FILTER_INPUT -i $hotspotIface -p tcp --dport $dnsPort -j ACCEPT")
            }
            // Guard 0.0.0.0-bound DNS/redirect ports against direct access from upstream Wi-Fi/cellular.
            // iptables forbids multiple -i flags in a single rule, so return early for lo and hotspotIface first.
            restore.appendLine("-A $CHAIN_FILTER_INPUT -i lo -j RETURN")
            restore.appendLine("-A $CHAIN_FILTER_INPUT -i $hotspotIface -j RETURN")
            if (hijackDns) {
                restore.appendLine("-A $CHAIN_FILTER_INPUT -p udp --dport $dnsPort -j DROP")
                restore.appendLine("-A $CHAIN_FILTER_INPUT -p tcp --dport $dnsPort -j DROP")
            }
            restore.appendLine("-A $CHAIN_FILTER_INPUT -p tcp --dport $redirPort -j DROP")
        }

        if (hasTunForForward) {
            val estRule = if (hasXtConntrack) {
                "-m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT"
            } else {
                "-m state --state RELATED,ESTABLISHED -j ACCEPT"
            }
            restore.appendLine("-A $CHAIN_FILTER_FWD -i $tunIface -o $hotspotIface $estRule")
            restore.appendLine("-A $CHAIN_FILTER_FWD -i $hotspotIface -o $tunIface -j ACCEPT")
        }
        restore.appendLine("COMMIT")

        if (isTier1 || hasTunForForward) {
            restore.appendLine("*mangle")
            if (isTier1) {
                restore.appendLine(":$CHAIN_MANGLE_TPROXY - [0:0]")
                restore.appendLine("-F $CHAIN_MANGLE_TPROXY")
                // 1. Anti-loop: never re-intercept packets carrying Root sing-box outbound bypass mark
                restore.appendLine("-A $CHAIN_MANGLE_TPROXY -m mark --mark $MARK_BYPASS_HEX/$MARK_MASK_FULL -j RETURN")
                // 2. Fast-path: when TCP is handled by nat REDIRECT, skip all CIDR/TPROXY checks for TCP
                if (!tproxyTcpEnabled) {
                    restore.appendLine("-A $CHAIN_MANGLE_TPROXY -i $hotspotIface -p tcp -j RETURN")
                }
                // 3. Always bypass DHCP
                restore.appendLine("-A $CHAIN_MANGLE_TPROXY -i $hotspotIface -p udp --dport 67:68 -j RETURN")
                // 4. When DNS is hijacked via nat REDIRECT, skip TPROXY for port 53
                if (hijackDns) {
                    restore.appendLine("-A $CHAIN_MANGLE_TPROXY -i $hotspotIface -p udp --dport 53 -j RETURN")
                    if (tproxyTcpEnabled) {
                        restore.appendLine("-A $CHAIN_MANGLE_TPROXY -i $hotspotIface -p tcp --dport 53 -j RETURN")
                    }
                }
                // 5. Bypass private/local/multicast/broadcast (198.18.0.0/15 Fake-IP is NOT returned)
                for (cidr in PRIVATE_RETURN_CIDRS) {
                    restore.appendLine("-A $CHAIN_MANGLE_TPROXY -i $hotspotIface -d $cidr -j RETURN")
                }
                // 6. Divert UDP (and TCP if tproxyTcpEnabled) to local Root sing-box TPROXY socket
                restore.appendLine("-A $CHAIN_MANGLE_TPROXY -i $hotspotIface -p udp -j TPROXY --on-port $tproxyPort --on-ip 0.0.0.0 --tproxy-mark $MARK_TPROXY_HEX/$MARK_MASK_FULL")
                if (tproxyTcpEnabled) {
                    restore.appendLine("-A $CHAIN_MANGLE_TPROXY -i $hotspotIface -p tcp -j TPROXY --on-port $tproxyPort --on-ip 0.0.0.0 --tproxy-mark $MARK_TPROXY_HEX/$MARK_MASK_FULL")
                }

                if (useLocalMangle) {
                    // Netfilter forbids -j TPROXY in OUTPUT: mark packets here to trigger reroute into
                    // table 2025 (local 0.0.0.0/0 dev lo), then TPROXY on PREROUTING -i lo.
                    restore.appendLine(":$CHAIN_OUT_MANGLE - [0:0]")
                    restore.appendLine("-F $CHAIN_OUT_MANGLE")
                    if (useLocalMangleAllowChain) {
                        restore.appendLine(":$CHAIN_OUT_MANGLE_APP - [0:0]")
                        restore.appendLine("-F $CHAIN_OUT_MANGLE_APP")
                    }
                    restore.appendLine("-A $CHAIN_OUT_MANGLE -m mark --mark $MARK_BYPASS_HEX/$MARK_MASK_FULL -j RETURN")
                    restore.appendLine("-A $CHAIN_OUT_MANGLE -o lo -j RETURN")
                    if (!tproxyTcpEnabled) {
                        restore.appendLine("-A $CHAIN_OUT_MANGLE -p tcp -j RETURN")
                    }
                    restore.appendLine("-A $CHAIN_OUT_MANGLE -p udp --dport 67:68 -j RETURN")
                    if (hijackDns) {
                        // Never loop DNS replies written back via transparent socket even on public local IPs
                        restore.appendLine("-A $CHAIN_OUT_MANGLE -p udp --sport 53 -j RETURN")
                        if (tproxyTcpEnabled) {
                            restore.appendLine("-A $CHAIN_OUT_MANGLE -p tcp --dport 53 -j RETURN")
                        }
                    }
                    if (hasXtOwner && validSelfUid != null) {
                        restore.appendLine("-A $CHAIN_OUT_MANGLE -m owner --uid-owner $validSelfUid -j RETURN")
                    }
                    val mangleTargetChain = if (useLocalMangleAllowChain) {
                        for (uid in validAppUids) {
                            restore.appendLine("-A $CHAIN_OUT_MANGLE -m owner --uid-owner $uid -j $CHAIN_OUT_MANGLE_APP")
                        }
                        CHAIN_OUT_MANGLE_APP
                    } else {
                        if (hasXtOwner && perAppMode == LocalPerAppMode.DISALLOW_LIST) {
                            for (uid in validAppUids) {
                                restore.appendLine("-A $CHAIN_OUT_MANGLE -m owner --uid-owner $uid -j RETURN")
                            }
                        }
                        CHAIN_OUT_MANGLE
                    }
                    // Hijack local UDP DNS via TPROXY BEFORE private CIDR returns (carrier/LAN DNS is often 10.x / 192.168.x).
                    // ACCEPT right after MARK so OEM mangle OUTPUT chains (e.g. qos_reset_OUTPUT) cannot wipe 0x1000.
                    if (hijackDns) {
                        restore.appendLine("-A $mangleTargetChain -p udp --dport 53 -j MARK --set-mark $MARK_TPROXY_HEX/$MARK_MASK_FULL")
                        restore.appendLine("-A $mangleTargetChain -p udp --dport 53 -j ACCEPT")
                    }
                    for (cidr in PRIVATE_RETURN_CIDRS) {
                        restore.appendLine("-A $mangleTargetChain -d $cidr -j RETURN")
                    }
                    restore.appendLine("-A $mangleTargetChain -p udp -j MARK --set-mark $MARK_TPROXY_HEX/$MARK_MASK_FULL")
                    restore.appendLine("-A $mangleTargetChain -p udp -j ACCEPT")
                    if (tproxyTcpEnabled) {
                        restore.appendLine("-A $mangleTargetChain -p tcp -j MARK --set-mark $MARK_TPROXY_HEX/$MARK_MASK_FULL")
                        restore.appendLine("-A $mangleTargetChain -p tcp -j ACCEPT")
                    }

                    restore.appendLine(":$CHAIN_MANGLE_LO - [0:0]")
                    restore.appendLine("-F $CHAIN_MANGLE_LO")
                    restore.appendLine("-A $CHAIN_MANGLE_LO -p udp -j TPROXY --on-port $tproxyPort --on-ip 0.0.0.0 --tproxy-mark $MARK_TPROXY_HEX/$MARK_MASK_FULL")
                    if (tproxyTcpEnabled) {
                        restore.appendLine("-A $CHAIN_MANGLE_LO -p tcp -j TPROXY --on-port $tproxyPort --on-ip 0.0.0.0 --tproxy-mark $MARK_TPROXY_HEX/$MARK_MASK_FULL")
                    }
                }
            }
            if (hasTunForForward) {
                restore.appendLine(":$CHAIN_MANGLE_FWD - [0:0]")
                restore.appendLine("-F $CHAIN_MANGLE_FWD")
                restore.appendLine("-A $CHAIN_MANGLE_FWD -i $hotspotIface -o $tunIface -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu")
                restore.appendLine("-A $CHAIN_MANGLE_FWD -i $tunIface -o $hotspotIface -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu")
            }
            restore.appendLine("COMMIT")
        }

        sb.appendLine("\$IPT_RESTORE --noflush << 'SB_HS_EOF'")
        sb.append(restore.toString())
        sb.appendLine("SB_HS_EOF")
        sb.appendLine("if [ $? -ne 0 ]; then")
        sb.appendLine("  echo 'SB_HS_ERR: iptables-restore failed' >&2")
        sb.appendLine("  exit 2")
        sb.appendLine("fi")
        sb.appendLine()

        // Idempotent single jump hook at top of built-in chains
        if (useNatTable) {
            sb.appendLine("\$IPT -t nat -D PREROUTING -i \$IFACE -j $CHAIN_NAT_PRE 2>/dev/null || true")
            sb.appendLine("\$IPT -t nat -I PREROUTING 1 -i \$IFACE -j $CHAIN_NAT_PRE")
            if (useLocalNat) {
                sb.appendLine("\$IPT -t nat -D OUTPUT -j $CHAIN_OUT_NAT 2>/dev/null || true")
                sb.appendLine("\$IPT -t nat -I OUTPUT 1 -j $CHAIN_OUT_NAT")
            }
            if (hasTunForForward) {
                sb.appendLine("\$IPT -t nat -D POSTROUTING -o \$TUN -j $CHAIN_NAT_POST 2>/dev/null || true")
                sb.appendLine("\$IPT -t nat -I POSTROUTING 1 -o \$TUN -j $CHAIN_NAT_POST")
            }
        }
        sb.appendLine("\$IPT -t filter -D INPUT -i \$IFACE -j $CHAIN_FILTER_INPUT 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -I INPUT 1 -i \$IFACE -j $CHAIN_FILTER_INPUT")
        if (mode == HotspotShareMode.ROOT_HYBRID_DIRECT) {
            sb.appendLine("\$IPT -t filter -D INPUT -p tcp --dport $redirPort -j $CHAIN_FILTER_INPUT 2>/dev/null || true")
            sb.appendLine("\$IPT -t filter -I INPUT 2 -p tcp --dport $redirPort -j $CHAIN_FILTER_INPUT")
            if (hijackDns) {
                sb.appendLine("\$IPT -t filter -D INPUT -p udp --dport $dnsPort -j $CHAIN_FILTER_INPUT 2>/dev/null || true")
                sb.appendLine("\$IPT -t filter -I INPUT 3 -p udp --dport $dnsPort -j $CHAIN_FILTER_INPUT")
                sb.appendLine("\$IPT -t filter -D INPUT -p tcp --dport $dnsPort -j $CHAIN_FILTER_INPUT 2>/dev/null || true")
                sb.appendLine("\$IPT -t filter -I INPUT 4 -p tcp --dport $dnsPort -j $CHAIN_FILTER_INPUT")
            }
        }
        if (useLocalProxy) {
            sb.appendLine("\$IPT -t filter -D INPUT -i lo -j $CHAIN_FILTER_INPUT 2>/dev/null || true")
            sb.appendLine("\$IPT -t filter -I INPUT 1 -i lo -j $CHAIN_FILTER_INPUT")
        }
        if (isTier1) {
            sb.appendLine("\$IPT -t mangle -D PREROUTING -i \$IFACE -j $CHAIN_MANGLE_TPROXY 2>/dev/null || true")
            sb.appendLine("\$IPT -t mangle -I PREROUTING 1 -i \$IFACE -j $CHAIN_MANGLE_TPROXY")
            if (useLocalMangle) {
                sb.appendLine("\$IPT -t mangle -D OUTPUT -j $CHAIN_OUT_MANGLE 2>/dev/null || true")
                sb.appendLine("\$IPT -t mangle -I OUTPUT 1 -j $CHAIN_OUT_MANGLE")
                sb.appendLine("\$IPT -t mangle -D PREROUTING -i lo -m mark --mark $MARK_TPROXY_HEX/$MARK_MASK_FULL -j $CHAIN_MANGLE_LO 2>/dev/null || true")
                sb.appendLine("\$IPT -t mangle -I PREROUTING 1 -i lo -m mark --mark $MARK_TPROXY_HEX/$MARK_MASK_FULL -j $CHAIN_MANGLE_LO")
            }
        }
        if (hasTunForForward) {
            sb.appendLine("\$IPT -t filter -D FORWARD -j $CHAIN_FILTER_FWD 2>/dev/null || true")
            sb.appendLine("\$IPT -t filter -I FORWARD 1 -j $CHAIN_FILTER_FWD")
            sb.appendLine("\$IPT -t mangle -D FORWARD -j $CHAIN_MANGLE_FWD 2>/dev/null || true")
            sb.appendLine("\$IPT -t mangle -I FORWARD 1 -j $CHAIN_MANGLE_FWD")
        }
        sb.appendLine()

        // Return-path bypass rule (priority 8950 < Android VPN 10000+): ensure reply packets
        // from Root helper (e.g. TPROXYWriteBack) or TUN forward destined to hotspot clients
        // always leave via $hotspotIface instead of getting sucked into VPN tun*.
        sb.appendLine("HS_SUBNET='$cleanSubnet'")
        sb.appendLine("if [ -z \"\$HS_SUBNET\" ]; then")
        sb.appendLine("  HS_SUBNET=\"\$(ip -4 route show table all dev \"\$IFACE\" scope link 2>/dev/null | while read -r net _rest; do case \"\$net\" in */*) echo \"\$net\"; break ;; esac; done || true)\"")
        sb.appendLine("fi")
        sb.appendLine("while ip rule show | grep -q 'lookup $ROUTE_RETURN_TABLE_ID'; do")
        sb.appendLine("  ip rule del lookup $ROUTE_RETURN_TABLE_ID priority $IP_RULE_RETURN_PRIORITY 2>/dev/null || ip rule del lookup $ROUTE_RETURN_TABLE_ID 2>/dev/null || break")
        sb.appendLine("done")
        sb.appendLine("ip route flush table $ROUTE_RETURN_TABLE_ID 2>/dev/null || true")
        sb.appendLine("if [ -n \"\$HS_SUBNET\" ]; then")
        sb.appendLine("  ip route replace \"\$HS_SUBNET\" dev \"\$IFACE\" scope link table $ROUTE_RETURN_TABLE_ID 2>/dev/null || true")
        sb.appendLine("  ip rule add to \"\$HS_SUBNET\" lookup $ROUTE_RETURN_TABLE_ID priority $IP_RULE_RETURN_PRIORITY 2>/dev/null || true")
        sb.appendLine("fi")
        sb.appendLine()

        // Policy routing table 2025
        if (isTier1) {
            sb.appendLine("ip rule del fwmark $MARK_TPROXY_HEX/$MARK_MASK_FULL lookup $ROUTE_TABLE_ID priority $IP_RULE_PRIORITY 2>/dev/null || true")
            sb.appendLine("ip rule del iif \$IFACE lookup $ROUTE_TABLE_ID priority $IP_RULE_PRIORITY 2>/dev/null || true")
            sb.appendLine("ip route flush table $ROUTE_TABLE_ID 2>/dev/null || true")
            sb.appendLine("ip route replace local 0.0.0.0/0 dev lo table $ROUTE_TABLE_ID")
            sb.appendLine("ip rule add fwmark $MARK_TPROXY_HEX/$MARK_MASK_FULL lookup $ROUTE_TABLE_ID priority $IP_RULE_PRIORITY")
            sb.appendLine()
        } else if (hasTunForForward) {
            sb.appendLine("ip rule del fwmark $MARK_TPROXY_HEX/$MARK_MASK_FULL lookup $ROUTE_TABLE_ID priority $IP_RULE_PRIORITY 2>/dev/null || true")
            sb.appendLine("ip rule del iif \$IFACE lookup $ROUTE_TABLE_ID priority $IP_RULE_PRIORITY 2>/dev/null || true")
            sb.appendLine("if ! ip -batch - << SB_HS_RT_EOF 2>/dev/null; then")
            sb.appendLine("route flush table $ROUTE_TABLE_ID")
            for (cidr in TABLE_THROW_CIDRS) {
                sb.appendLine("route replace throw $cidr table $ROUTE_TABLE_ID")
            }
            sb.appendLine("route replace default dev \$TUN table $ROUTE_TABLE_ID")
            sb.appendLine("SB_HS_RT_EOF")
            sb.appendLine("  ip route flush table $ROUTE_TABLE_ID 2>/dev/null || true")
            for (cidr in TABLE_THROW_CIDRS) {
                sb.appendLine("  ip route replace throw $cidr table $ROUTE_TABLE_ID")
            }
            sb.appendLine("  ip route replace default dev \$TUN table $ROUTE_TABLE_ID")
            sb.appendLine("fi")
            sb.appendLine("ip rule add iif \$IFACE lookup $ROUTE_TABLE_ID priority $IP_RULE_PRIORITY")
            sb.appendLine()
        }

        // Optional IPv6 forward (+ local OUTPUT in Scheme 2) leak protection
        if (blockIpv6 && ip6tablesBin.isNotEmpty()) {
            sb.appendLine("IP6T='$ip6t'")
            sb.appendLine("IP6T_RESTORE='$ip6tRestore'")
            sb.appendLine("\$IP6T -t filter -N $CHAIN_FILTER6_FWD 2>/dev/null || true")
            if (useLocalOut6) {
                sb.appendLine("\$IP6T -t filter -N $CHAIN_OUT6_FILTER 2>/dev/null || true")
                if (useLocalOut6AllowChain) {
                    sb.appendLine("\$IP6T -t filter -N $CHAIN_OUT6_APP 2>/dev/null || true")
                }
            }
            sb.appendLine("\$IP6T_RESTORE --noflush << 'SB_HS6_EOF'")
            sb.appendLine("*filter")
            sb.appendLine(":$CHAIN_FILTER6_FWD - [0:0]")
            sb.appendLine("-F $CHAIN_FILTER6_FWD")
            val fwd6Target = if (hasIp6Reject) "REJECT" else "DROP"
            sb.appendLine("-A $CHAIN_FILTER6_FWD -i $hotspotIface -j $fwd6Target")
            if (useLocalOut6) {
                val rejectTarget = if (hasIp6Reject) "REJECT" else "DROP"
                sb.appendLine(":$CHAIN_OUT6_FILTER - [0:0]")
                sb.appendLine("-F $CHAIN_OUT6_FILTER")
                if (useLocalOut6AllowChain) {
                    sb.appendLine(":$CHAIN_OUT6_APP - [0:0]")
                    sb.appendLine("-F $CHAIN_OUT6_APP")
                }
                sb.appendLine("-A $CHAIN_OUT6_FILTER -o lo -j RETURN")
                sb.appendLine("-A $CHAIN_OUT6_FILTER -m mark --mark $MARK_BYPASS_HEX/$MARK_MASK_FULL -j RETURN")
                if (hasIp6XtOwner && validSelfUid != null) {
                    sb.appendLine("-A $CHAIN_OUT6_FILTER -m owner --uid-owner $validSelfUid -j RETURN")
                }
                val out6TargetChain = if (useLocalOut6AllowChain) {
                    for (uid in validAppUids) {
                        sb.appendLine("-A $CHAIN_OUT6_FILTER -m owner --uid-owner $uid -j $CHAIN_OUT6_APP")
                    }
                    CHAIN_OUT6_APP
                } else {
                    if (hasIp6XtOwner && perAppMode == LocalPerAppMode.DISALLOW_LIST) {
                        for (uid in validAppUids) {
                            sb.appendLine("-A $CHAIN_OUT6_FILTER -m owner --uid-owner $uid -j RETURN")
                        }
                    }
                    CHAIN_OUT6_FILTER
                }
                sb.appendLine("-A $out6TargetChain -d fe80::/10 -j RETURN")
                sb.appendLine("-A $out6TargetChain -d ff00::/8 -j RETURN")
                sb.appendLine("-A $out6TargetChain -d fc00::/7 -j RETURN")
                sb.appendLine("-A $out6TargetChain -j $rejectTarget")
            }
            sb.appendLine("COMMIT")
            sb.appendLine("SB_HS6_EOF")
            sb.appendLine("\$IP6T -t filter -D FORWARD -i \$IFACE -j $CHAIN_FILTER6_FWD 2>/dev/null || true")
            sb.appendLine("\$IP6T -t filter -I FORWARD 1 -i \$IFACE -j $CHAIN_FILTER6_FWD")
            if (useLocalOut6) {
                sb.appendLine("\$IP6T -t filter -D OUTPUT -j $CHAIN_OUT6_FILTER 2>/dev/null || true")
                sb.appendLine("\$IP6T -t filter -I OUTPUT 1 -j $CHAIN_OUT6_FILTER")
            }
            sb.appendLine()
        }

        // Forwarding + rp_filter
        sb.appendLine("sysctl -w net.ipv4.ip_forward=1 >/dev/null 2>&1 || true")
        sb.appendLine("sysctl -w net.ipv4.conf.all.rp_filter=0 >/dev/null 2>&1 || true")
        sb.appendLine("sysctl -w net.ipv4.conf.default.rp_filter=0 >/dev/null 2>&1 || true")
        sb.appendLine("sysctl -w net.ipv4.conf.\$IFACE.rp_filter=0 >/dev/null 2>&1 || true")
        if (useLocalProxy) {
            sb.appendLine("sysctl -w net.ipv4.conf.lo.rp_filter=0 >/dev/null 2>&1 || true")
        }
        if (hasTunForForward) {
            sb.appendLine("sysctl -w net.ipv4.conf.\$TUN.rp_filter=0 >/dev/null 2>&1 || true")
        }

        if (enableSysctlTuning) {
            sb.appendLine("sysctl -w net.core.rmem_max=8388608 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.core.wmem_max=8388608 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.core.rmem_default=524288 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.core.wmem_default=524288 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.ipv4.udp_rmem_min=16384 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.ipv4.udp_wmem_min=16384 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.ipv4.tcp_rmem='4096 262144 8388608' >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.ipv4.tcp_wmem='4096 262144 8388608' >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.ipv4.tcp_mtu_probing=1 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.ipv4.tcp_slow_start_after_idle=0 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.ipv4.tcp_fastopen=3 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.core.somaxconn=4096 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.ipv4.tcp_max_syn_backlog=4096 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.netfilter.nf_conntrack_max=65536 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.core.netdev_max_backlog=8192 >/dev/null 2>&1 || true")
            sb.appendLine("if grep -qw bbr /proc/sys/net/ipv4/tcp_available_congestion_control 2>/dev/null; then")
            sb.appendLine("  sysctl -w net.core.default_qdisc=fq >/dev/null 2>&1 || true")
            sb.appendLine("  sysctl -w net.ipv4.tcp_congestion_control=bbr >/dev/null 2>&1 || true")
            sb.appendLine("fi")
        }

        sb.appendLine("echo 'SB_HS_OK'")
        return sb.toString()
    }

    fun buildCleanupScript(
        iptablesBin: String,
        ip6tablesBin: String,
        hotspotIface: String,
        tunIface: String,
        sysctlSnapshot: SysctlSnapshot? = null,
        previousTetherOffload: String? = null,
        pidFilePath: String = "",
    ): String {
        val ipt = iptablesBin.ifEmpty { "iptables" }
        val ip6t = ip6tablesBin.ifEmpty { "ip6tables" }
        val safeIface = if (HotspotInterfaceMatcher.isValidIfaceName(hotspotIface)) hotspotIface else ""
        val safeTun = if (HotspotInterfaceMatcher.isValidIfaceName(tunIface)) tunIface else ""
        val safePidFile = if (pidFilePath.isNotEmpty() && HotspotInterfaceMatcher.isSafeAbsolutePath(pidFilePath)) pidFilePath else ""

        val sb = StringBuilder()
        sb.appendLine("#!/system/bin/sh")

        // 1. Stop Root sing-box helper process cleanly if PID file exists
        if (safePidFile.isNotEmpty()) {
            sb.appendLine("PID_FILE='$safePidFile'")
            sb.appendLine("if [ -f \"\$PID_FILE\" ]; then")
            sb.appendLine("  HPID=\$(cat \"\$PID_FILE\" 2>/dev/null | tr -cd '0-9')")
            sb.appendLine("  if [ -n \"\$HPID\" ] && kill -0 \"\$HPID\" 2>/dev/null; then")
            sb.appendLine("    kill -TERM \"\$HPID\" 2>/dev/null || true")
            sb.appendLine("    i=0")
            sb.appendLine("    while kill -0 \"\$HPID\" 2>/dev/null && [ \$i -lt 10 ]; do")
            sb.appendLine("      sleep 0.1")
            sb.appendLine("      i=\$((i+1))")
            sb.appendLine("    done")
            sb.appendLine("    if kill -0 \"\$HPID\" 2>/dev/null; then")
            sb.appendLine("      kill -KILL \"\$HPID\" 2>/dev/null || true")
            sb.appendLine("    fi")
            sb.appendLine("  fi")
            sb.appendLine("  rm -f \"\$PID_FILE\"")
            sb.appendLine("fi")
            sb.appendLine()
        }

        sb.appendLine("IPT='$ipt'")
        if (safeIface.isNotEmpty()) {
            sb.appendLine("ip rule del iif '$safeIface' lookup $ROUTE_TABLE_ID priority $IP_RULE_PRIORITY 2>/dev/null || true")
            sb.appendLine("\$IPT -t nat -D PREROUTING -i '$safeIface' -j $CHAIN_NAT_PRE 2>/dev/null || true")
            sb.appendLine("\$IPT -t mangle -D PREROUTING -i '$safeIface' -j $CHAIN_MANGLE_TPROXY 2>/dev/null || true")
            sb.appendLine("\$IPT -t filter -D INPUT -i '$safeIface' -j $CHAIN_FILTER_INPUT 2>/dev/null || true")
        }
        sb.appendLine("ip rule del fwmark $MARK_TPROXY_HEX/$MARK_MASK_FULL lookup $ROUTE_TABLE_ID priority $IP_RULE_PRIORITY 2>/dev/null || true")

        // Sweep any leftover table-2025 policy rules regardless of interface name
        sb.appendLine("while ip rule show | grep -q 'lookup $ROUTE_TABLE_ID'; do")
        sb.appendLine("  ip rule del lookup $ROUTE_TABLE_ID priority $IP_RULE_PRIORITY 2>/dev/null || ip rule del lookup $ROUTE_TABLE_ID 2>/dev/null || break")
        sb.appendLine("done")
        sb.appendLine("ip route flush table $ROUTE_TABLE_ID 2>/dev/null || true")
        sb.appendLine("while ip rule show | grep -q 'lookup $ROUTE_RETURN_TABLE_ID'; do")
        sb.appendLine("  ip rule del lookup $ROUTE_RETURN_TABLE_ID priority $IP_RULE_RETURN_PRIORITY 2>/dev/null || ip rule del lookup $ROUTE_RETURN_TABLE_ID 2>/dev/null || break")
        sb.appendLine("done")
        sb.appendLine("ip route flush table $ROUTE_RETURN_TABLE_ID 2>/dev/null || true")

        if (safeTun.isNotEmpty()) {
            sb.appendLine("\$IPT -t nat -D POSTROUTING -o '$safeTun' -j $CHAIN_NAT_POST 2>/dev/null || true")
        }

        // Sweep any stale jump references targeting our custom chains (including Scheme 2 local OUTPUT chains)
        sb.appendLine("\$IPT -t nat -D OUTPUT -j $CHAIN_OUT_NAT 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -D OUTPUT -j $CHAIN_OUT_MANGLE 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -D PREROUTING -i lo -m mark --mark $MARK_TPROXY_HEX/$MARK_MASK_FULL -j $CHAIN_MANGLE_LO 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -D INPUT -i lo -j $CHAIN_FILTER_INPUT 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -D FORWARD -j $CHAIN_FILTER_FWD 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -D FORWARD -j $CHAIN_MANGLE_FWD 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -S PREROUTING 2>/dev/null | grep ' -j $CHAIN_NAT_PRE' | sed 's/^-A /-D /' | while read -r rule; do \$IPT -t nat \$rule 2>/dev/null || true; done")
        sb.appendLine("\$IPT -t nat -S OUTPUT 2>/dev/null | grep ' -j $CHAIN_OUT_NAT' | sed 's/^-A /-D /' | while read -r rule; do \$IPT -t nat \$rule 2>/dev/null || true; done")
        sb.appendLine("\$IPT -t nat -S POSTROUTING 2>/dev/null | grep ' -j $CHAIN_NAT_POST' | sed 's/^-A /-D /' | while read -r rule; do \$IPT -t nat \$rule 2>/dev/null || true; done")
        sb.appendLine("\$IPT -t mangle -S PREROUTING 2>/dev/null | grep ' -j $CHAIN_MANGLE_TPROXY' | sed 's/^-A /-D /' | while read -r rule; do \$IPT -t mangle \$rule 2>/dev/null || true; done")
        sb.appendLine("\$IPT -t mangle -S PREROUTING 2>/dev/null | grep ' -j $CHAIN_MANGLE_LO' | sed 's/^-A /-D /' | while read -r rule; do \$IPT -t mangle \$rule 2>/dev/null || true; done")
        sb.appendLine("\$IPT -t mangle -S OUTPUT 2>/dev/null | grep ' -j $CHAIN_OUT_MANGLE' | sed 's/^-A /-D /' | while read -r rule; do \$IPT -t mangle \$rule 2>/dev/null || true; done")
        sb.appendLine("\$IPT -t filter -S INPUT 2>/dev/null | grep ' -j $CHAIN_FILTER_INPUT' | sed 's/^-A /-D /' | while read -r rule; do \$IPT -t filter \$rule 2>/dev/null || true; done")
        sb.appendLine("\$IPT -t filter -S FORWARD 2>/dev/null | grep ' -j $CHAIN_FILTER_FWD' | sed 's/^-A /-D /' | while read -r rule; do \$IPT -t filter \$rule 2>/dev/null || true; done")
        sb.appendLine("\$IPT -t mangle -S FORWARD 2>/dev/null | grep ' -j $CHAIN_MANGLE_FWD' | sed 's/^-A /-D /' | while read -r rule; do \$IPT -t mangle \$rule 2>/dev/null || true; done")

        sb.appendLine("\$IPT -t nat -F $CHAIN_NAT_PRE 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -X $CHAIN_NAT_PRE 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -F $CHAIN_OUT_NAT 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -X $CHAIN_OUT_NAT 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -F $CHAIN_OUT_NAT_APP 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -X $CHAIN_OUT_NAT_APP 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -F $CHAIN_NAT_POST 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -X $CHAIN_NAT_POST 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -F $CHAIN_MANGLE_TPROXY 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -X $CHAIN_MANGLE_TPROXY 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -F $CHAIN_OUT_MANGLE 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -X $CHAIN_OUT_MANGLE 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -F $CHAIN_OUT_MANGLE_APP 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -X $CHAIN_OUT_MANGLE_APP 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -F $CHAIN_MANGLE_LO 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -X $CHAIN_MANGLE_LO 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -F $CHAIN_MANGLE_FWD 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -X $CHAIN_MANGLE_FWD 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -F $CHAIN_FILTER_INPUT 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -X $CHAIN_FILTER_INPUT 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -F $CHAIN_FILTER_FWD 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -X $CHAIN_FILTER_FWD 2>/dev/null || true")

        if (ip6tablesBin.isNotEmpty()) {
            sb.appendLine("IP6T='$ip6t'")
            if (safeIface.isNotEmpty()) {
                sb.appendLine("\$IP6T -t filter -D FORWARD -i '$safeIface' -j $CHAIN_FILTER6_FWD 2>/dev/null || true")
            }
            sb.appendLine("\$IP6T -t filter -D OUTPUT -j $CHAIN_OUT6_FILTER 2>/dev/null || true")
            sb.appendLine("\$IP6T -t filter -S FORWARD 2>/dev/null | grep ' -j $CHAIN_FILTER6_FWD' | sed 's/^-A /-D /' | while read -r rule; do \$IP6T -t filter \$rule 2>/dev/null || true; done")
            sb.appendLine("\$IP6T -t filter -S OUTPUT 2>/dev/null | grep ' -j $CHAIN_OUT6_FILTER' | sed 's/^-A /-D /' | while read -r rule; do \$IP6T -t filter \$rule 2>/dev/null || true; done")
            sb.appendLine("\$IP6T -t filter -F $CHAIN_FILTER6_FWD 2>/dev/null || true")
            sb.appendLine("\$IP6T -t filter -X $CHAIN_FILTER6_FWD 2>/dev/null || true")
            sb.appendLine("\$IP6T -t filter -F $CHAIN_OUT6_FILTER 2>/dev/null || true")
            sb.appendLine("\$IP6T -t filter -X $CHAIN_OUT6_FILTER 2>/dev/null || true")
            sb.appendLine("\$IP6T -t filter -F $CHAIN_OUT6_APP 2>/dev/null || true")
            sb.appendLine("\$IP6T -t filter -X $CHAIN_OUT6_APP 2>/dev/null || true")
        }

        if (sysctlSnapshot != null) {
            sysctlSnapshot.ipForward?.let { sb.appendLine("sysctl -w net.ipv4.ip_forward='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.rpFilterAll?.let { sb.appendLine("sysctl -w net.ipv4.conf.all.rp_filter='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.rpFilterDefault?.let { sb.appendLine("sysctl -w net.ipv4.conf.default.rp_filter='$it' >/dev/null 2>&1 || true") }
            if (safeIface.isNotEmpty()) {
                sysctlSnapshot.rpFilterHotspot?.let { sb.appendLine("sysctl -w net.ipv4.conf.$safeIface.rp_filter='$it' >/dev/null 2>&1 || true") }
            }
            if (safeTun.isNotEmpty()) {
                sysctlSnapshot.rpFilterTun?.let { sb.appendLine("sysctl -w net.ipv4.conf.$safeTun.rp_filter='$it' >/dev/null 2>&1 || true") }
            }
            sysctlSnapshot.rmemMax?.let { sb.appendLine("sysctl -w net.core.rmem_max='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.wmemMax?.let { sb.appendLine("sysctl -w net.core.wmem_max='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.rmemDefault?.let { sb.appendLine("sysctl -w net.core.rmem_default='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.wmemDefault?.let { sb.appendLine("sysctl -w net.core.wmem_default='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.udpRmemMin?.let { sb.appendLine("sysctl -w net.ipv4.udp_rmem_min='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.udpWmemMin?.let { sb.appendLine("sysctl -w net.ipv4.udp_wmem_min='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.tcpRmem?.let { sb.appendLine("sysctl -w net.ipv4.tcp_rmem='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.tcpWmem?.let { sb.appendLine("sysctl -w net.ipv4.tcp_wmem='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.tcpMtuProbing?.let { sb.appendLine("sysctl -w net.ipv4.tcp_mtu_probing='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.tcpSlowStartAfterIdle?.let { sb.appendLine("sysctl -w net.ipv4.tcp_slow_start_after_idle='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.tcpFastopen?.let { sb.appendLine("sysctl -w net.ipv4.tcp_fastopen='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.somaxconn?.let { sb.appendLine("sysctl -w net.core.somaxconn='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.tcpMaxSynBacklog?.let { sb.appendLine("sysctl -w net.ipv4.tcp_max_syn_backlog='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.nfConntrackMax?.let { sb.appendLine("sysctl -w net.netfilter.nf_conntrack_max='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.defaultQdisc?.let { sb.appendLine("sysctl -w net.core.default_qdisc='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.tcpCongestionControl?.let { sb.appendLine("sysctl -w net.ipv4.tcp_congestion_control='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.netdevMaxBacklog?.let { sb.appendLine("sysctl -w net.core.netdev_max_backlog='$it' >/dev/null 2>&1 || true") }
        }

        if (previousTetherOffload != null) {
            if (previousTetherOffload == "null" || previousTetherOffload.isEmpty()) {
                sb.appendLine("settings delete global tether_offload_disabled >/dev/null 2>&1 || true")
            } else if (previousTetherOffload.all { it.isDigit() }) {
                sb.appendLine("settings put global tether_offload_disabled $previousTetherOffload >/dev/null 2>&1 || true")
            }
        }

        sb.appendLine("echo 'SB_HS_CLEAN_OK'")
        return sb.toString()
    }

    internal fun deriveRestoreBinary(iptablesBin: String): String = when {
        iptablesBin.endsWith("iptables-nft") -> iptablesBin.removeSuffix("iptables-nft") + "iptables-nft-restore"
        iptablesBin.endsWith("iptables-legacy") -> iptablesBin.removeSuffix("iptables-legacy") + "iptables-legacy-restore"
        iptablesBin.endsWith("ip6tables-nft") -> iptablesBin.removeSuffix("ip6tables-nft") + "ip6tables-nft-restore"
        iptablesBin.endsWith("ip6tables-legacy") -> iptablesBin.removeSuffix("ip6tables-legacy") + "ip6tables-legacy-restore"
        iptablesBin.endsWith("ip6tables") -> iptablesBin.removeSuffix("ip6tables") + "ip6tables-restore"
        iptablesBin.endsWith("iptables") -> iptablesBin.removeSuffix("iptables") + "iptables-restore"
        else -> "${iptablesBin}-restore"
    }
}

object HotspotConfigPreprocessor {
    const val TAG_REDIR = "__hotspot_redir_in"
    const val TAG_TPROXY = "__hotspot_tproxy_in"
    const val TAG_DNS = "__hotspot_dns_in"
    const val TAG_MIXED = "__hotspot_mixed_in"

    private val ALL_HOTSPOT_TAGS = setOf(TAG_REDIR, TAG_TPROXY, TAG_DNS, TAG_MIXED)

    data class ClashApiResolution(
        val externalController: String,
        val secret: String,
        val controlHost: String,
        val controlPort: Int,
        val usesCustomConfig: Boolean,
        val usesRandomSecret: Boolean,
        val warnings: List<String> = emptyList(),
    )

    data class InjectionResult(
        val kernelJSON: String,
        val injectedInboundTags: List<String>,
        val warnings: List<String>,
        val listenIpUsed: String? = null,
        val clashApiResolution: ClashApiResolution? = null,
    )

    fun parseExternalController(raw: String): Pair<String, Int>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.any { it.isWhitespace() || it == '/' || it == '?' || it == '#' }) return null
        if (trimmed.startsWith('[')) {
            val closeIdx = trimmed.indexOf("]:")
            if (closeIdx <= 1) return null
            val host = trimmed.substring(1, closeIdx)
            val portStr = trimmed.substring(closeIdx + 2)
            if (host.isEmpty() || host.contains('[') || host.contains(']') || !host.contains(':')) return null
            val port = portStr.toIntOrNull() ?: return null
            if (!HotspotInterfaceMatcher.isValidPort(port)) return null
            return host to port
        }
        val colonIdx = trimmed.indexOf(':')
        if (colonIdx < 0 || colonIdx != trimmed.lastIndexOf(':')) return null
        val host = trimmed.substring(0, colonIdx)
        val portStr = trimmed.substring(colonIdx + 1)
        val port = portStr.toIntOrNull() ?: return null
        if (!HotspotInterfaceMatcher.isValidPort(port)) return null
        return host to port
    }

    fun isLoopbackHost(host: String): Boolean {
        val h = host.trim().lowercase()
        if (h == "localhost" || h == "::1" || h == "0:0:0:0:0:0:0:1") return true
        if (!HotspotInterfaceMatcher.isValidIpv4(h)) return false
        return h.startsWith("127.")
    }

    fun resolveControlHost(listenHost: String): String {
        val h = listenHost.trim()
        return when {
            h.isEmpty() || h == "0.0.0.0" || h == "*" -> "127.0.0.1"
            h == "::" || h.equals("0:0:0:0:0:0:0:0", ignoreCase = true) -> "::1"
            else -> h
        }
    }

    fun resolveClashApiConfig(
        rawJSON: String,
        fallbackApiPort: Int = HotspotShareConfig.DEFAULT_HELPER_API_PORT,
        fallbackSecret: String = "",
    ): ClashApiResolution {
        val warnings = ArrayList<String>()
        val safeFallbackPort = sanitizePort(
            fallbackApiPort,
            HotspotShareConfig.DEFAULT_HELPER_API_PORT,
            "helper API",
            warnings,
        )
        val clashApi = runCatching {
            JSONObject(rawJSON).optJSONObject("experimental")?.optJSONObject("clash_api")
        }.getOrNull()
        return resolveClashApiObject(clashApi, safeFallbackPort, fallbackSecret, warnings)
    }

    private fun resolveClashApiObject(
        clashApi: JSONObject?,
        safeFallbackPort: Int,
        fallbackSecret: String,
        warnings: MutableList<String>,
    ): ClashApiResolution {
        val fallbackAddr = "127.0.0.1:$safeFallbackPort"
        val rawAddr = clashApi?.optString("external_controller", "")?.trim().orEmpty()
        val userSecret = clashApi?.optString("secret", "")?.trim().orEmpty()
        if (rawAddr.isEmpty()) {
            return ClashApiResolution(
                externalController = fallbackAddr,
                secret = fallbackSecret,
                controlHost = "127.0.0.1",
                controlPort = safeFallbackPort,
                usesCustomConfig = false,
                usesRandomSecret = fallbackSecret.isNotEmpty(),
                warnings = warnings.toList(),
            )
        }
        val parsed = parseExternalController(rawAddr)
        if (parsed == null) {
            val warn = "Invalid experimental.clash_api.external_controller '$rawAddr'; falling back to $fallbackAddr."
            warnings.add(warn)
            return ClashApiResolution(
                externalController = fallbackAddr,
                secret = fallbackSecret,
                controlHost = "127.0.0.1",
                controlPort = safeFallbackPort,
                usesCustomConfig = false,
                usesRandomSecret = fallbackSecret.isNotEmpty(),
                warnings = listOf(warn),
            )
        }
        val (listenHost, listenPort) = parsed
        val controlHost = resolveControlHost(listenHost)
        val localWarnings = ArrayList<String>()
        if (userSecret.isEmpty() && !isLoopbackHost(listenHost)) {
            val warn = "WARNING: experimental.clash_api.external_controller '$rawAddr' exposes Clash API on a non-loopback address without a secret; please configure a non-empty secret."
            warnings.add(warn)
            localWarnings.add(warn)
        }
        return ClashApiResolution(
            externalController = rawAddr,
            secret = userSecret,
            controlHost = controlHost,
            controlPort = listenPort,
            usesCustomConfig = true,
            usesRandomSecret = false,
            warnings = localWarnings,
        )
    }

    /**
     * Injects hotspot share inbounds & route rules for in-process libbox (sing-box core).
     * - NEVER modifies `outbounds` array or its order (preserves outbounds[0] default behavior).
     * - NEVER sets `route.default_mark` or uses `type: "tproxy"` inside unprivileged libbox.
     * - Idempotent: strips any previously injected `__hotspot_*` inbounds and rules first.
     */
    fun prepareConfigForKernel(
        rawJSON: String,
        config: HotspotShareConfig,
        hotspotIp: String? = null,
    ): InjectionResult {
        val root = runCatching { JSONObject(rawJSON) }.getOrNull()
            ?: return InjectionResult(rawJSON, emptyList(), listOf("Failed to parse JSON config."))

        val warnings = ArrayList<String>()
        val injectedTags = ArrayList<String>()

        val existingInbounds = root.optJSONArray("inbounds")
        val cleanedInbounds = JSONArray()
        if (existingInbounds != null) {
            for (i in 0 until existingInbounds.length()) {
                val obj = existingInbounds.optJSONObject(i)
                if (obj == null) {
                    cleanedInbounds.put(existingInbounds.opt(i))
                    continue
                }
                if (obj.optString("tag", "") in ALL_HOTSPOT_TAGS) continue
                cleanedInbounds.put(obj)
            }
        }

        val routeObj = root.optJSONObject("route")
        val cleanedRules = JSONArray()
        if (routeObj != null) {
            val existingRules = routeObj.optJSONArray("rules")
            if (existingRules != null) {
                for (i in 0 until existingRules.length()) {
                    val rule = existingRules.optJSONObject(i)
                    if (rule == null) {
                        cleanedRules.put(existingRules.opt(i))
                        continue
                    }
                    if (isInjectedHotspotRule(rule)) continue
                    cleanedRules.put(rule)
                }
            }
        }

        var listenIpUsed: String? = null
        val prependedRules = ArrayList<JSONObject>()
        val trafficTags = ArrayList<String>()

        if (config.enabled) {
            when (config.mode) {
                HotspotShareMode.ROOT_HYBRID_DIRECT -> {
                    val redirPort = sanitizePort(config.redirPort, HotspotShareConfig.DEFAULT_REDIR_PORT, "redir", warnings)
                    val dnsPort = sanitizePort(config.dnsPort, HotspotShareConfig.DEFAULT_DNS_PORT, "DNS", warnings)

                    // Warn (do not mutate user config) on suboptimal TUN settings for forwarded UDP/QUIC.
                    for (i in 0 until cleanedInbounds.length()) {
                        val obj = cleanedInbounds.optJSONObject(i) ?: continue
                        if (obj.optString("type", "") != "tun") continue
                        val mtu = obj.optInt("mtu", 0)
                        if (mtu > 1500) {
                            warnings.add("TUN mtu=$mtu exceeds 1500; 1400-1500 is recommended in ROOT_HYBRID_DIRECT to avoid Wi-Fi/5G UDP fragmentation.")
                        }
                        val tunStack = obj.optString("stack", "").trim().lowercase()
                        if (tunStack == "gvisor" || tunStack == "mixed") {
                            warnings.add("TUN stack=$tunStack is unavailable without with_gvisor; sing-box falls back to the built-in go stack (stack option is deprecated in v1.15).")
                        }
                    }

                    cleanedInbounds.put(
                        JSONObject().apply {
                            put("type", "redirect")
                            put("tag", TAG_REDIR)
                            put("listen", "0.0.0.0")
                            put("listen_port", redirPort)
                        },
                    )
                    injectedTags.add(TAG_REDIR)
                    trafficTags.add(TAG_REDIR)
                    listenIpUsed = "0.0.0.0"

                    if (config.hijackDns) {
                        cleanedInbounds.put(
                            JSONObject().apply {
                                put("type", "direct")
                                put("tag", TAG_DNS)
                                put("listen", "0.0.0.0")
                                put("listen_port", dnsPort)
                            },
                        )
                        injectedTags.add(TAG_DNS)
                        prependedRules.add(
                            JSONObject().apply {
                                put("inbound", JSONArray().put(TAG_DNS))
                                put("action", "hijack-dns")
                            },
                        )
                    }

                    prependedRules.add(
                        JSONObject().apply {
                            put("inbound", JSONArray().put(TAG_REDIR))
                            put("action", "sniff")
                        },
                    )

                    // Enable reverse_mapping so non-Fake-IP / cached / non-SNI connections still match domain rules.
                    root.optJSONObject("dns")?.let { dnsObj ->
                        if (!dnsObj.has("reverse_mapping")) {
                            dnsObj.put("reverse_mapping", true)
                        }
                    }
                }

                // In ROOT_DIRECT_TPROXY the standalone Root helper owns redir/tproxy/dns ports;
                // never inject them into in-process libbox to avoid port collisions.
                HotspotShareMode.ROOT_DIRECT_TPROXY -> Unit

                HotspotShareMode.LAN_PROXY -> {
                    val port = sanitizePort(config.lanProxyPort, HotspotShareConfig.DEFAULT_LAN_PROXY_PORT, "LAN proxy", warnings)
                    val validIp = hotspotIp?.trim()?.takeIf { HotspotInterfaceMatcher.isValidIpv4(it) }
                    val listenAddr = validIp ?: "0.0.0.0"
                    if (validIp == null) {
                        warnings.add("Hotspot IP not detected yet; LAN proxy temporarily binds to 0.0.0.0:$port.")
                    }
                    listenIpUsed = listenAddr

                    val mixed = JSONObject().apply {
                        put("type", "mixed")
                        put("tag", TAG_MIXED)
                        put("listen", listenAddr)
                        put("listen_port", port)
                    }
                    val user = config.lanProxyUsername.trim()
                    val pass = config.lanProxyPassword
                    if (user.isNotEmpty() && pass.isNotEmpty()) {
                        mixed.put(
                            "users",
                            JSONArray().put(
                                JSONObject().apply {
                                    put("username", user)
                                    put("password", pass)
                                },
                            ),
                        )
                    } else if (user.isNotEmpty() || pass.isNotEmpty()) {
                        warnings.add("LAN proxy auth skipped: both username and password must be set.")
                    }
                    cleanedInbounds.put(mixed)
                    injectedTags.add(TAG_MIXED)
                    trafficTags.add(TAG_MIXED)

                    prependedRules.add(
                        JSONObject().apply {
                            put("inbound", JSONArray().put(TAG_MIXED))
                            put("action", "sniff")
                        },
                    )
                }

                HotspotShareMode.OFF,
                HotspotShareMode.ROOT_TUN_FORWARD,
                HotspotShareMode.SYSTEM_COMPAT,
                -> Unit
            }
        }

        root.put("inbounds", cleanedInbounds)

        // Expand only traffic inbounds (never TAG_DNS) into general route.rules;
        // expand all injected tags (including TAG_DNS) into dns.rules.
        normalizeAndExpandInboundInRules(
            rules = cleanedRules,
            targetInboundTags = trafficTags,
            skipBareHijackDns = true,
        )
        root.optJSONObject("dns")?.optJSONArray("rules")?.let { dnsRules ->
            normalizeAndExpandInboundInRules(
                rules = dnsRules,
                targetInboundTags = injectedTags,
                skipBareHijackDns = false,
            )
        }

        if (routeObj != null || prependedRules.isNotEmpty()) {
            val finalRoute = routeObj ?: JSONObject().also { root.put("route", it) }
            val mergedRules = JSONArray()
            for (r in prependedRules) mergedRules.put(r)
            for (i in 0 until cleanedRules.length()) {
                mergedRules.put(cleanedRules.opt(i))
            }
            finalRoute.put("rules", mergedRules)
        }

        return InjectionResult(
            kernelJSON = root.toString(2).replace("\\/", "/"),
            injectedInboundTags = injectedTags,
            warnings = warnings,
            listenIpUsed = listenIpUsed,
        )
    }

    /**
     * Generates the isolated configuration for the standalone Root sing-box ELF helper
     * (libsingbox_root.so) used in Tier 1 ROOT_DIRECT_TPROXY.
     *
     * Guarantees:
     * - Strips all `tun` inbounds and prior `__hotspot_*` inbounds/rules.
     * - Never touches `outbounds` order.
     * - Uses `route.default_mark = "0x2026"` (strictly disjoint from TPROXY mark 0x1000).
     * - Enables `route.override_android_vpn = true` + `auto_detect_interface = true`
     *   (+ `default_interface` when a physical upstream interface is supplied).
     * - Rewrites `experimental.cache_file.path` to an isolated DB (`hotspot_cache.db`) so
     *   two sing-box processes never collide on the same bbolt lock.
     * - Preserves user-configured `experimental.clash_api.external_controller` and `secret`
     *   in single-core mode; falls back to `127.0.0.1:<apiPort>` with `apiSecret` when unset or invalid.
     */
    fun prepareConfigForRootHelper(
        rawJSON: String,
        config: HotspotShareConfig,
        upstreamInterface: String? = null,
        cacheDbPath: String = "hotspot_cache.db",
        apiPort: Int = config.helperApiPort,
        apiSecret: String = "",
        workingDirPath: String? = null,
        localDnsFallback: String? = null,
        initialClashMode: String? = null,
        selectedOutbounds: Map<String, String> = emptyMap(),
        includeDeviceTun: Boolean = false,
        deviceTunExcludeCidrs: List<String> = emptyList(),
        deviceTunExcludePackages: List<String> = emptyList(),
        deviceTunIncludePackages: List<String> = emptyList(),
        enableCacheFile: Boolean = includeDeviceTun,
    ): InjectionResult {
        val root = runCatching { JSONObject(rawJSON) }.getOrNull()
            ?: return InjectionResult(rawJSON, emptyList(), listOf("Failed to parse JSON config."))

        val warnings = ArrayList<String>()
        val injectedTags = ArrayList<String>()
        val redirPort = sanitizePort(config.redirPort, HotspotShareConfig.DEFAULT_REDIR_PORT, "redir", warnings)
        val tproxyPort = sanitizePort(config.tproxyPort, HotspotShareConfig.DEFAULT_TPROXY_PORT, "tproxy", warnings)
        val dnsPort = sanitizePort(config.dnsPort, HotspotShareConfig.DEFAULT_DNS_PORT, "DNS", warnings)
        val safeApiPort = sanitizePort(apiPort, HotspotShareConfig.DEFAULT_HELPER_API_PORT, "helper API", warnings)

        val newInbounds = JSONArray()
        val sniffTags = ArrayList<String>()
        val prependedRules = ArrayList<JSONObject>()

        // In single-core ROOT_DIRECT_TPROXY mode, preserve or inject the device `tun` inbound
        // so one libsingbox_root.so process handles both phone and hotspot traffic.
        var deviceTunTag: String? = null
        if (includeDeviceTun) {
            val existingInbounds = root.optJSONArray("inbounds")
            var existingTun: JSONObject? = null
            if (existingInbounds != null) {
                for (i in 0 until existingInbounds.length()) {
                    val ib = existingInbounds.optJSONObject(i) ?: continue
                    if (ib.optString("type", "").equals("tun", ignoreCase = true)) {
                        existingTun = JSONObject(ib.toString())
                        break
                    }
                }
            }
            val tunObj = existingTun ?: JSONObject().apply {
                put("type", "tun")
                put("tag", "tun-in")
                put("address", JSONArray().put("172.19.0.1/30"))
                put("auto_route", true)
                put("strict_route", false)
                put("stack", "system")
                put("mtu", 9000)
            }
            val tunTag = tunObj.optString("tag", "").trim().ifEmpty { "tun-in" }
            tunObj.put("tag", tunTag)
            tunObj.put("type", "tun")
            if (!tunObj.has("interface_name") || tunObj.optString("interface_name", "").isBlank()) {
                tunObj.put("interface_name", "sb-tun0")
            }
            if (!tunObj.has("auto_route")) {
                tunObj.put("auto_route", true)
            }
            if (!tunObj.has("strict_route")) {
                tunObj.put("strict_route", false)
            }
            val currentStack = tunObj.optString("stack", "").trim()
            if (currentStack.isEmpty()) {
                tunObj.put("stack", "system")
            } else if (currentStack.equals("gvisor", ignoreCase = true) || currentStack.equals("mixed", ignoreCase = true)) {
                warnings.add("TUN stack=${currentStack.lowercase()} is unavailable without with_gvisor; sing-box falls back to the built-in go stack (stack option is deprecated in v1.15).")
            }
            if (!tunObj.has("address") && !tunObj.has("inet4_address")) {
                tunObj.put("address", JSONArray().put("172.19.0.1/30"))
            }
            if (deviceTunExcludeCidrs.isNotEmpty()) {
                val mergedExcl = ArrayList<String>()
                tunObj.optJSONArray("route_exclude_address")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val v = arr.optString(i, "").trim()
                        if (v.isNotEmpty() && v !in mergedExcl) mergedExcl.add(v)
                    }
                }
                for (cidr in deviceTunExcludeCidrs) {
                    val v = cidr.trim()
                    if (v.isNotEmpty() && v !in mergedExcl) mergedExcl.add(v)
                }
                if (mergedExcl.isNotEmpty()) {
                    tunObj.put("route_exclude_address", JSONArray(mergedExcl))
                }
            }
            if (deviceTunIncludePackages.isNotEmpty()) {
                val mergedInc = ArrayList<String>()
                tunObj.optJSONArray("include_package")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val p = arr.optString(i, "").trim()
                        if (p.isNotEmpty() && p !in mergedInc) mergedInc.add(p)
                    }
                }
                for (pkg in deviceTunIncludePackages) {
                    val p = pkg.trim()
                    if (p.isNotEmpty() && p !in mergedInc) mergedInc.add(p)
                }
                if (mergedInc.isNotEmpty()) {
                    tunObj.put("include_package", JSONArray(mergedInc))
                }
            }
            if (deviceTunExcludePackages.isNotEmpty()) {
                val mergedExc = ArrayList<String>()
                tunObj.optJSONArray("exclude_package")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val p = arr.optString(i, "").trim()
                        if (p.isNotEmpty() && p !in mergedExc) mergedExc.add(p)
                    }
                }
                for (pkg in deviceTunExcludePackages) {
                    val p = pkg.trim()
                    if (p.isNotEmpty() && p !in mergedExc) mergedExc.add(p)
                }
                if (mergedExc.isNotEmpty()) {
                    tunObj.put("exclude_package", JSONArray(mergedExc))
                }
            }
            newInbounds.put(tunObj)
            deviceTunTag = tunTag
            sniffTags.add(tunTag)
        }

        val tproxyNetworks = JSONArray().apply {
            if (config.tproxyTcpEnabled) put("tcp")
            put("udp")
        }
        newInbounds.put(
            JSONObject().apply {
                put("type", "tproxy")
                put("tag", TAG_TPROXY)
                put("listen", "0.0.0.0")
                put("listen_port", tproxyPort)
                put("network", tproxyNetworks)
                put("udp_timeout", "5m")
            },
        )
        injectedTags.add(TAG_TPROXY)
        sniffTags.add(TAG_TPROXY)

        if (!config.tproxyTcpEnabled) {
            newInbounds.put(
                JSONObject().apply {
                    put("type", "redirect")
                    put("tag", TAG_REDIR)
                    put("listen", "0.0.0.0")
                    put("listen_port", redirPort)
                },
            )
            injectedTags.add(TAG_REDIR)
            sniffTags.add(TAG_REDIR)
        }

        if (config.hijackDns) {
            newInbounds.put(
                JSONObject().apply {
                    put("type", "direct")
                    put("tag", TAG_DNS)
                    put("listen", "0.0.0.0")
                    put("listen_port", dnsPort)
                },
            )
            injectedTags.add(TAG_DNS)
            prependedRules.add(
                JSONObject().apply {
                    put("inbound", JSONArray().put(TAG_DNS))
                    put("action", "hijack-dns")
                },
            )
        }

        prependedRules.add(
            JSONObject().apply {
                val arr = JSONArray()
                for (t in sniffTags) arr.put(t)
                put("inbound", arr)
                put("action", "sniff")
            },
        )
        if (deviceTunTag != null) {
            val existingRulesArr = root.optJSONObject("route")?.optJSONArray("rules")
            var hasTunDnsHijack = false
            if (existingRulesArr != null) {
                for (i in 0 until existingRulesArr.length()) {
                    val r = existingRulesArr.optJSONObject(i) ?: continue
                    if (r.optString("action", "") != "hijack-dns") continue
                    val proto = r.opt("protocol")
                    val isDnsProto = proto == "dns" || (proto is JSONArray && (0 until proto.length()).any { proto.optString(it) == "dns" })
                    val inb = r.opt("inbound")
                    val matchesTun = inb == deviceTunTag || (inb is JSONArray && (0 until inb.length()).any { inb.optString(it) == deviceTunTag })
                    if (isDnsProto && matchesTun) {
                        hasTunDnsHijack = true
                        break
                    }
                }
            }
            if (!hasTunDnsHijack) {
                prependedRules.add(
                    JSONObject().apply {
                        put("inbound", JSONArray().put(deviceTunTag))
                        put("protocol", "dns")
                        put("action", "hijack-dns")
                    },
                )
            }
        }

        root.put("inbounds", newInbounds)

        // Route options: anti-loop bypass mark + physical upstream interface binding
        val routeObj = root.optJSONObject("route") ?: JSONObject().also { root.put("route", it) }
        val cleanedRules = JSONArray()
        val existingRules = routeObj.optJSONArray("rules")
        if (existingRules != null) {
            for (i in 0 until existingRules.length()) {
                val rule = existingRules.optJSONObject(i)
                if (rule == null) {
                    cleanedRules.put(existingRules.opt(i))
                    continue
                }
                if (isInjectedHotspotRule(rule)) continue
                cleanedRules.put(rule)
            }
        }
        normalizeAndExpandInboundInRules(
            rules = cleanedRules,
            targetInboundTags = injectedTags,
            skipBareHijackDns = true,
        )

        val mergedRules = JSONArray()
        for (r in prependedRules) mergedRules.put(r)
        for (i in 0 until cleanedRules.length()) mergedRules.put(cleanedRules.opt(i))
        routeObj.put("rules", mergedRules)

        resolveRelativeResourcePaths(routeObj, workingDirPath)

        routeObj.put("default_mark", HotspotFirewallBuilder.MARK_BYPASS_HEX)
        routeObj.put("override_android_vpn", true)
        routeObj.put("auto_detect_interface", true)
        val validUpstream = upstreamInterface?.trim()?.takeIf { HotspotInterfaceMatcher.isValidIfaceName(it) }
        if (validUpstream != null) {
            routeObj.put("default_interface", validUpstream)
            // sing-box core rejects `default_network_strategy` combined with `default_interface`
            routeObj.remove("default_network_strategy")
            routeObj.remove("default_network_type")
            routeObj.remove("default_fallback_network_type")
            routeObj.remove("default_fallback_delay")
        } else {
            routeObj.remove("default_interface")
        }

        // DNS: keep reverse_mapping enabled for domain matching on non-SNI connections,
        // replace Android-broken "local" resolver (requires /etc/resolv.conf in standalone ELF),
        // and expand "inbound" filters in dns.rules to include hotspot inbounds.
        root.optJSONObject("dns")?.let { dnsObj ->
            if (!dnsObj.has("reverse_mapping")) {
                dnsObj.put("reverse_mapping", true)
            }
            val fallbackDns = localDnsFallback?.trim()?.takeIf { it.isNotEmpty() }
            if (fallbackDns != null) {
                val servers = dnsObj.optJSONArray("servers")
                if (servers != null) {
                    for (i in 0 until servers.length()) {
                        val srv = servers.optJSONObject(i) ?: continue
                        if (srv.optString("address", "").trim().equals("local", ignoreCase = true)) {
                            srv.put("address", fallbackDns)
                        } else if (srv.optString("type", "").trim().equals("local", ignoreCase = true)) {
                            srv.put("type", "udp")
                            srv.put("server", fallbackDns)
                            srv.remove("prefer_go")
                            srv.remove("neighbor_domain")
                        }
                    }
                }
            }
            normalizeAndExpandInboundInRules(
                rules = dnsObj.optJSONArray("rules"),
                targetInboundTags = injectedTags,
                skipBareHijackDns = false,
            )
        }

        // Apply active selector defaults without altering `outbounds` array order.
        if (selectedOutbounds.isNotEmpty()) {
            val outboundsArr = root.optJSONArray("outbounds")
            if (outboundsArr != null) {
                for (i in 0 until outboundsArr.length()) {
                    val ob = outboundsArr.optJSONObject(i) ?: continue
                    if (!ob.optString("type", "").equals("selector", ignoreCase = true)) continue
                    val groupTag = ob.optString("tag", "")
                    val wanted = selectedOutbounds[groupTag]?.takeIf { it.isNotEmpty() } ?: continue
                    val choices = ob.optJSONArray("outbounds") ?: continue
                    var hasChoice = false
                    for (j in 0 until choices.length()) {
                        if (choices.optString(j, "") == wanted) {
                            hasChoice = true
                            break
                        }
                    }
                    if (hasChoice) {
                        ob.put("default", wanted)
                    }
                }
            }
        }

        // Ensure standalone helper writes startup/runtime errors to stderr (captured in hotspot_root.log)
        root.optJSONObject("log")?.let { logObj ->
            logObj.remove("output")
            if (logObj.optBoolean("disabled", false)) {
                logObj.put("disabled", false)
            }
        }

        // Experimental: isolate bbolt cache.db + bind clash_api strictly to loopback
        // while preserving profile clash_api settings (e.g. default_mode, mode_list).
        val expObj = root.optJSONObject("experimental") ?: JSONObject().also { root.put("experimental", it) }
        val cacheFile = expObj.optJSONObject("cache_file")
        if (cacheFile != null) {
            cacheFile.put("path", cacheDbPath)
            if (enableCacheFile && !cacheFile.has("enabled")) {
                cacheFile.put("enabled", true)
            }
        } else if (enableCacheFile) {
            expObj.put(
                "cache_file",
                JSONObject().apply {
                    put("enabled", true)
                    put("path", cacheDbPath)
                },
            )
        }
        val clashApi = expObj.optJSONObject("clash_api") ?: JSONObject().also { expObj.put("clash_api", it) }
        clashApi.remove("cache_file")
        clashApi.remove("cache_id")
        clashApi.remove("store_mode")
        clashApi.remove("store_selected")
        clashApi.remove("store_fakeip")
        val resolvedClashApi = resolveClashApiObject(clashApi, safeApiPort, apiSecret, warnings)
        clashApi.put("external_controller", resolvedClashApi.externalController)
        if (resolvedClashApi.secret.isNotEmpty()) {
            clashApi.put("secret", resolvedClashApi.secret)
        } else {
            clashApi.remove("secret")
        }
        val modeOverride = initialClashMode?.trim()?.takeIf { it.isNotEmpty() }
        if (modeOverride != null) {
            clashApi.put("default_mode", modeOverride)
        }

        return InjectionResult(
            kernelJSON = root.toString(2).replace("\\/", "/"),
            injectedInboundTags = injectedTags,
            warnings = warnings,
            listenIpUsed = "0.0.0.0",
            clashApiResolution = resolvedClashApi,
        )
    }

    private fun normalizeAndExpandInboundInRules(
        rules: JSONArray?,
        targetInboundTags: List<String>,
        skipBareHijackDns: Boolean,
    ) {
        if (rules == null) return
        for (i in 0 until rules.length()) {
            val rule = rules.optJSONObject(i) ?: continue
            if (rule.has("rules")) {
                normalizeAndExpandInboundInRules(
                    rules = rule.optJSONArray("rules"),
                    targetInboundTags = targetInboundTags,
                    skipBareHijackDns = skipBareHijackDns,
                )
            }
            val shouldExpand = targetInboundTags.isNotEmpty() && !(skipBareHijackDns && isBareHijackDnsRule(rule))
            when (val inboundVal = rule.opt("inbound")) {
                is String -> {
                    val tag = inboundVal.trim()
                    if (tag.isNotEmpty() && tag !in ALL_HOTSPOT_TAGS && shouldExpand) {
                        val expanded = JSONArray().apply {
                            put(tag)
                            for (t in targetInboundTags) {
                                if (t != tag) put(t)
                            }
                        }
                        rule.put("inbound", expanded)
                    }
                }
                is JSONArray -> {
                    val baseTags = ArrayList<String>()
                    for (j in 0 until inboundVal.length()) {
                        val t = inboundVal.optString(j, "").trim()
                        if (t.isNotEmpty() && t !in ALL_HOTSPOT_TAGS && t !in baseTags) {
                            baseTags.add(t)
                        }
                    }
                    if (baseTags.isNotEmpty()) {
                        val updated = JSONArray().apply {
                            for (t in baseTags) put(t)
                            if (shouldExpand) {
                                for (t in targetInboundTags) {
                                    if (t !in baseTags) put(t)
                                }
                            }
                        }
                        rule.put("inbound", updated)
                    }
                }
            }
        }
    }

    private fun isBareHijackDnsRule(rule: JSONObject): Boolean {
        if (rule.optString("action", "") != "hijack-dns") return false
        return !rule.has("protocol") && !rule.has("port") && !rule.has("port_range")
    }

    private fun resolveRelativeResourcePaths(routeObj: JSONObject, workingDirPath: String?) {
        val baseDir = workingDirPath?.trim()?.takeIf { it.isNotEmpty() } ?: return
        routeObj.optJSONArray("rule_set")?.let { ruleSets ->
            for (i in 0 until ruleSets.length()) {
                val rs = ruleSets.optJSONObject(i) ?: continue
                val rawPath = rs.optString("path", "").trim()
                if (rawPath.isNotEmpty() && !rawPath.startsWith("/")) {
                    rs.put("path", File(baseDir, rawPath).path)
                }
            }
        }
        routeObj.optJSONObject("geoip")?.let { geoip ->
            val rawPath = geoip.optString("path", "").trim()
            if (rawPath.isNotEmpty() && !rawPath.startsWith("/")) {
                geoip.put("path", File(baseDir, rawPath).path)
            }
        }
        routeObj.optJSONObject("geosite")?.let { geosite ->
            val rawPath = geosite.optString("path", "").trim()
            if (rawPath.isNotEmpty() && !rawPath.startsWith("/")) {
                geosite.put("path", File(baseDir, rawPath).path)
            }
        }
    }

    private fun sanitizePort(port: Int, fallback: Int, label: String, warnings: MutableList<String>): Int =
        if (HotspotInterfaceMatcher.isValidPort(port)) {
            port
        } else {
            warnings.add("Invalid $label port $port, using $fallback.")
            fallback
        }

    private fun isInjectedHotspotRule(rule: JSONObject): Boolean {
        val inboundArr = rule.optJSONArray("inbound") ?: return false
        if (inboundArr.length() == 0) return false
        for (i in 0 until inboundArr.length()) {
            if (inboundArr.optString(i, "") !in ALL_HOTSPOT_TAGS) return false
        }
        val action = rule.optString("action", "")
        return action == "hijack-dns" || action == "sniff"
    }
}
