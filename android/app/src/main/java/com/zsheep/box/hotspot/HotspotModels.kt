package com.zsheep.box.hotspot

import org.json.JSONArray
import org.json.JSONObject

enum class HotspotShareMode(val value: Int) {
    OFF(0),
    ROOT_HYBRID_DIRECT(1),
    ROOT_TUN_FORWARD(2),
    LAN_PROXY(3),
    SYSTEM_COMPAT(4),
    ;

    val requiresRoot: Boolean
        get() = this == ROOT_HYBRID_DIRECT || this == ROOT_TUN_FORWARD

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
    val mode: HotspotShareMode = HotspotShareMode.ROOT_HYBRID_DIRECT,
    val manualInterface: String = "",
    val redirPort: Int = DEFAULT_REDIR_PORT,
    val dnsPort: Int = DEFAULT_DNS_PORT,
    val lanProxyPort: Int = DEFAULT_LAN_PROXY_PORT,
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
        const val DEFAULT_REDIR_PORT = 7892
        const val DEFAULT_DNS_PORT = 1053
        const val DEFAULT_LAN_PROXY_PORT = 7890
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

data class RootCapabilities(
    val rootAvailable: Boolean = false,
    val iptablesBinary: String = "",
    val ip6tablesBinary: String = "",
    val hasXtRedirect: Boolean = false,
    val hasIp6Tables: Boolean = false,
    val detail: String = "",
)

data class HotspotRuntimeState(
    val enabled: Boolean = false,
    val configuredMode: HotspotShareMode = HotspotShareMode.OFF,
    val effectiveMode: HotspotShareMode = HotspotShareMode.OFF,
    val isActive: Boolean = false,
    val rootAvailable: Boolean? = null,
    val hasXtRedirect: Boolean? = null,
    val hasIp6Tables: Boolean? = null,
    val iptablesBinary: String = "",
    val activeInterface: String = "",
    val activeInterfaceIp: String = "",
    val vpnTunInterface: String = "",
    val detectedInterfaces: List<HotspotInterfaceInfo> = emptyList(),
    val connectedClients: Int = 0,
    val bandHint: HotspotBandHint = HotspotBandHint.UNKNOWN,
    val fallbackReason: String? = null,
    val lastError: String? = null,
    val lanProxyEndpoint: String? = null,
    val cleanupScriptReady: Boolean = false,
)

object HotspotInterfaceMatcher {
    private val ifaceNameRegex = Regex("^[a-zA-Z0-9._-]{1,15}$")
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

    fun isValidIpv4(ip: String): Boolean {
        val m = ipv4Regex.matchEntire(ip) ?: return false
        for (i in 1..4) {
            val octet = m.groupValues[i].toIntOrNull() ?: return false
            if (octet < 0 || octet > 255) return false
        }
        return true
    }

    fun isValidPort(port: Int): Boolean = port in 1..65535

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

object HotspotFirewallBuilder {
    const val ROUTE_TABLE_ID = 2025
    const val IP_RULE_PRIORITY = 9000

    const val CHAIN_NAT_PRE = "SB_HS_NAT"
    const val CHAIN_NAT_POST = "SB_HS_POST"
    const val CHAIN_FILTER_INPUT = "SB_HS_INPUT"
    const val CHAIN_FILTER_FWD = "SB_HS_FWD"
    const val CHAIN_MANGLE_FWD = "SB_HS_MANGLE"
    const val CHAIN_FILTER6_FWD = "SB_HS_FWD6"

    /**
     * Private/link-local/multicast/broadcast CIDRs returned before REDIRECT.
     * IMPORTANT: 198.18.0.0/15 (Fake-IP) MUST NEVER be included here.
     */
    val PRIVATE_RETURN_CIDRS = listOf(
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

    /**
     * Route throw prefixes in table 2025 so local/LAN/multicast fall through to normal routing.
     * IMPORTANT: 198.18.0.0/15 (Fake-IP) MUST NEVER be thrown so it routes into the VPN tun interface.
     */
    val TABLE_THROW_CIDRS = listOf(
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
        val rpFilterHotspot: String? = null,
        val rpFilterTun: String? = null,
        val rmemMax: String? = null,
        val wmemMax: String? = null,
        val tcpRmem: String? = null,
        val tcpWmem: String? = null,
        val netdevMaxBacklog: String? = null,
    )

    data class FirewallPlan(
        val effectiveMode: HotspotShareMode,
        val iptablesBinary: String,
        val ip6tablesBinary: String,
        val hotspotIface: String,
        val tunIface: String,
        val applyScript: String,
        val cleanupScript: String,
        val fallbackReason: String? = null,
    )

    fun buildApplyScript(
        mode: HotspotShareMode,
        iptablesBin: String,
        ip6tablesBin: String,
        hotspotIface: String,
        tunIface: String,
        redirPort: Int,
        dnsPort: Int,
        hijackDns: Boolean,
        blockIpv6: Boolean,
        enableSysctlTuning: Boolean,
    ): String {
        require(mode.requiresRoot) { "Firewall script only applies to root modes." }
        require(HotspotInterfaceMatcher.isValidIfaceName(hotspotIface)) { "Invalid hotspot interface: $hotspotIface" }
        require(tunIface.isEmpty() || HotspotInterfaceMatcher.isValidIfaceName(tunIface)) { "Invalid tun interface: $tunIface" }
        require(HotspotInterfaceMatcher.isValidPort(redirPort)) { "Invalid redirPort: $redirPort" }
        require(HotspotInterfaceMatcher.isValidPort(dnsPort)) { "Invalid dnsPort: $dnsPort" }

        val ipt = iptablesBin.ifEmpty { "iptables" }
        val iptRestore = deriveRestoreBinary(ipt)
        val ip6t = ip6tablesBin.ifEmpty { "ip6tables" }
        val ip6tRestore = deriveRestoreBinary(ip6t)
        val hasTun = tunIface.isNotEmpty()

        val sb = StringBuilder()
        sb.appendLine("#!/system/bin/sh")
        sb.appendLine("IPT='$ipt'")
        sb.appendLine("IPT_RESTORE='$iptRestore'")
        sb.appendLine("IFACE='$hotspotIface'")
        if (hasTun) {
            sb.appendLine("TUN='$tunIface'")
        }
        sb.appendLine()

        // Ensure custom chains exist before atomic restore
        sb.appendLine("\$IPT -t nat -N $CHAIN_NAT_PRE 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -N $CHAIN_NAT_POST 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -N $CHAIN_FILTER_INPUT 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -N $CHAIN_FILTER_FWD 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -N $CHAIN_MANGLE_FWD 2>/dev/null || true")
        sb.appendLine()

        // Build atomic iptables-restore --noflush payload for custom chains only
        val restore = StringBuilder()
        restore.appendLine("*nat")
        restore.appendLine(":$CHAIN_NAT_PRE - [0:0]")
        restore.appendLine(":$CHAIN_NAT_POST - [0:0]")
        restore.appendLine("-F $CHAIN_NAT_PRE")
        restore.appendLine("-F $CHAIN_NAT_POST")

        if (mode == HotspotShareMode.ROOT_HYBRID_DIRECT) {
            // Always bypass DHCP before anything else
            restore.appendLine("-A $CHAIN_NAT_PRE -i $hotspotIface -p udp --dport 67:68 -j RETURN")
            // DNS hijack to sing-box direct inbound (must run before private CIDR returns)
            if (hijackDns) {
                restore.appendLine("-A $CHAIN_NAT_PRE -i $hotspotIface -p udp --dport 53 -j REDIRECT --to-ports $dnsPort")
                restore.appendLine("-A $CHAIN_NAT_PRE -i $hotspotIface -p tcp --dport 53 -j REDIRECT --to-ports $dnsPort")
            }
            // Return local/private/multicast/broadcast CIDRs (198.18.0.0/15 Fake-IP is intentionally NOT listed)
            for (cidr in PRIVATE_RETURN_CIDRS) {
                restore.appendLine("-A $CHAIN_NAT_PRE -i $hotspotIface -d $cidr -j RETURN")
            }
            // Redirect all remaining TCP straight to sing-box redirect inbound (bypasses tun*)
            restore.appendLine("-A $CHAIN_NAT_PRE -i $hotspotIface -p tcp -j REDIRECT --to-ports $redirPort")
        }

        if (hasTun) {
            restore.appendLine("-A $CHAIN_NAT_POST -o $tunIface -j MASQUERADE")
        }
        restore.appendLine("COMMIT")

        restore.appendLine("*filter")
        restore.appendLine(":$CHAIN_FILTER_INPUT - [0:0]")
        restore.appendLine(":$CHAIN_FILTER_FWD - [0:0]")
        restore.appendLine("-F $CHAIN_FILTER_INPUT")
        restore.appendLine("-F $CHAIN_FILTER_FWD")

        if (mode == HotspotShareMode.ROOT_HYBRID_DIRECT) {
            // Allow redirected TCP & DNS packets into local sing-box sockets on OEM firewalls
            restore.appendLine("-A $CHAIN_FILTER_INPUT -i $hotspotIface -p tcp --dport $redirPort -j ACCEPT")
            if (hijackDns) {
                restore.appendLine("-A $CHAIN_FILTER_INPUT -i $hotspotIface -p udp --dport $dnsPort -j ACCEPT")
                restore.appendLine("-A $CHAIN_FILTER_INPUT -i $hotspotIface -p tcp --dport $dnsPort -j ACCEPT")
            }
        }
        if (hasTun) {
            restore.appendLine("-A $CHAIN_FILTER_FWD -i $hotspotIface -o $tunIface -j ACCEPT")
            restore.appendLine("-A $CHAIN_FILTER_FWD -i $tunIface -o $hotspotIface -m state --state RELATED,ESTABLISHED -j ACCEPT")
        }
        restore.appendLine("COMMIT")

        restore.appendLine("*mangle")
        restore.appendLine(":$CHAIN_MANGLE_FWD - [0:0]")
        restore.appendLine("-F $CHAIN_MANGLE_FWD")
        if (hasTun) {
            restore.appendLine("-A $CHAIN_MANGLE_FWD -i $hotspotIface -o $tunIface -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu")
            restore.appendLine("-A $CHAIN_MANGLE_FWD -i $tunIface -o $hotspotIface -p tcp --tcp-flags SYN,RST SYN -j TCPMSS --clamp-mss-to-pmtu")
        }
        restore.appendLine("COMMIT")

        sb.appendLine("\$IPT_RESTORE --noflush << 'SB_HS_EOF'")
        sb.append(restore.toString())
        sb.appendLine("SB_HS_EOF")
        sb.appendLine("if [ $? -ne 0 ]; then")
        sb.appendLine("  echo 'SB_HS_ERR: iptables-restore failed' >&2")
        sb.appendLine("  exit 2")
        sb.appendLine("fi")
        sb.appendLine()

        // Idempotent single jump hook at top of built-in chains
        sb.appendLine("\$IPT -t nat -D PREROUTING -i \$IFACE -j $CHAIN_NAT_PRE 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -I PREROUTING 1 -i \$IFACE -j $CHAIN_NAT_PRE")
        if (hasTun) {
            sb.appendLine("\$IPT -t nat -D POSTROUTING -o \$TUN -j $CHAIN_NAT_POST 2>/dev/null || true")
            sb.appendLine("\$IPT -t nat -I POSTROUTING 1 -o \$TUN -j $CHAIN_NAT_POST")
        }
        sb.appendLine("\$IPT -t filter -D INPUT -i \$IFACE -j $CHAIN_FILTER_INPUT 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -I INPUT 1 -i \$IFACE -j $CHAIN_FILTER_INPUT")
        sb.appendLine("\$IPT -t filter -D FORWARD -j $CHAIN_FILTER_FWD 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -I FORWARD 1 -j $CHAIN_FILTER_FWD")
        sb.appendLine("\$IPT -t mangle -D FORWARD -j $CHAIN_MANGLE_FWD 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -I FORWARD 1 -j $CHAIN_MANGLE_FWD")
        sb.appendLine()

        // Policy routing table for hotspot UDP (in HYBRID) or all IPv4 (in TUN_FORWARD)
        if (hasTun) {
            sb.appendLine("ip rule del iif \$IFACE lookup $ROUTE_TABLE_ID priority $IP_RULE_PRIORITY 2>/dev/null || true")
            sb.appendLine("ip route flush table $ROUTE_TABLE_ID 2>/dev/null || true")
            for (cidr in TABLE_THROW_CIDRS) {
                sb.appendLine("ip route replace throw $cidr table $ROUTE_TABLE_ID 2>/dev/null || true")
            }
            sb.appendLine("ip route replace default dev \$TUN table $ROUTE_TABLE_ID")
            sb.appendLine("ip rule add iif \$IFACE lookup $ROUTE_TABLE_ID priority $IP_RULE_PRIORITY")
            sb.appendLine()
        }

        // Optional IPv6 forward leak protection
        if (blockIpv6 && ip6tablesBin.isNotEmpty()) {
            sb.appendLine("IP6T='$ip6t'")
            sb.appendLine("IP6T_RESTORE='$ip6tRestore'")
            sb.appendLine("\$IP6T -t filter -N $CHAIN_FILTER6_FWD 2>/dev/null || true")
            sb.appendLine("\$IP6T_RESTORE --noflush << 'SB_HS6_EOF'")
            sb.appendLine("*filter")
            sb.appendLine(":$CHAIN_FILTER6_FWD - [0:0]")
            sb.appendLine("-F $CHAIN_FILTER6_FWD")
            sb.appendLine("-A $CHAIN_FILTER6_FWD -i $hotspotIface -j DROP")
            sb.appendLine("COMMIT")
            sb.appendLine("SB_HS6_EOF")
            sb.appendLine("\$IP6T -t filter -D FORWARD -i \$IFACE -j $CHAIN_FILTER6_FWD 2>/dev/null || true")
            sb.appendLine("\$IP6T -t filter -I FORWARD 1 -i \$IFACE -j $CHAIN_FILTER6_FWD")
            sb.appendLine()
        }

        // Forwarding + rp_filter
        sb.appendLine("sysctl -w net.ipv4.ip_forward=1 >/dev/null 2>&1 || true")
        sb.appendLine("sysctl -w net.ipv4.conf.all.rp_filter=0 >/dev/null 2>&1 || true")
        sb.appendLine("sysctl -w net.ipv4.conf.\$IFACE.rp_filter=0 >/dev/null 2>&1 || true")
        if (hasTun) {
            sb.appendLine("sysctl -w net.ipv4.conf.\$TUN.rp_filter=0 >/dev/null 2>&1 || true")
        }

        if (enableSysctlTuning) {
            sb.appendLine("sysctl -w net.core.rmem_max=8388608 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.core.wmem_max=8388608 >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.ipv4.tcp_rmem='4096 262144 8388608' >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.ipv4.tcp_wmem='4096 262144 8388608' >/dev/null 2>&1 || true")
            sb.appendLine("sysctl -w net.core.netdev_max_backlog=8192 >/dev/null 2>&1 || true")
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
    ): String {
        val ipt = iptablesBin.ifEmpty { "iptables" }
        val ip6t = ip6tablesBin.ifEmpty { "ip6tables" }
        val safeIface = if (HotspotInterfaceMatcher.isValidIfaceName(hotspotIface)) hotspotIface else ""
        val safeTun = if (HotspotInterfaceMatcher.isValidIfaceName(tunIface)) tunIface else ""

        val sb = StringBuilder()
        sb.appendLine("#!/system/bin/sh")
        sb.appendLine("IPT='$ipt'")
        if (safeIface.isNotEmpty()) {
            sb.appendLine("ip rule del iif '$safeIface' lookup $ROUTE_TABLE_ID priority $IP_RULE_PRIORITY 2>/dev/null || true")
            sb.appendLine("\$IPT -t nat -D PREROUTING -i '$safeIface' -j $CHAIN_NAT_PRE 2>/dev/null || true")
            sb.appendLine("\$IPT -t filter -D INPUT -i '$safeIface' -j $CHAIN_FILTER_INPUT 2>/dev/null || true")
        }
        // Also sweep any leftover priority-9000 table-2025 rule regardless of iface name
        sb.appendLine("while ip rule show | grep -q 'lookup $ROUTE_TABLE_ID'; do")
        sb.appendLine("  ip rule del lookup $ROUTE_TABLE_ID priority $IP_RULE_PRIORITY 2>/dev/null || ip rule del lookup $ROUTE_TABLE_ID 2>/dev/null || break")
        sb.appendLine("done")
        sb.appendLine("ip route flush table $ROUTE_TABLE_ID 2>/dev/null || true")

        if (safeTun.isNotEmpty()) {
            sb.appendLine("\$IPT -t nat -D POSTROUTING -o '$safeTun' -j $CHAIN_NAT_POST 2>/dev/null || true")
        }

        // Sweep any stale jump references targeting our chains in PREROUTING/POSTROUTING/INPUT/FORWARD
        sb.appendLine("\$IPT -t filter -D FORWARD -j $CHAIN_FILTER_FWD 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -D FORWARD -j $CHAIN_MANGLE_FWD 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -S PREROUTING 2>/dev/null | grep ' -j $CHAIN_NAT_PRE' | sed 's/^-A /-D /' | while read -r rule; do \$IPT -t nat \$rule 2>/dev/null || true; done")
        sb.appendLine("\$IPT -t nat -S POSTROUTING 2>/dev/null | grep ' -j $CHAIN_NAT_POST' | sed 's/^-A /-D /' | while read -r rule; do \$IPT -t nat \$rule 2>/dev/null || true; done")
        sb.appendLine("\$IPT -t filter -S INPUT 2>/dev/null | grep ' -j $CHAIN_FILTER_INPUT' | sed 's/^-A /-D /' | while read -r rule; do \$IPT -t filter \$rule 2>/dev/null || true; done")

        sb.appendLine("\$IPT -t nat -F $CHAIN_NAT_PRE 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -X $CHAIN_NAT_PRE 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -F $CHAIN_NAT_POST 2>/dev/null || true")
        sb.appendLine("\$IPT -t nat -X $CHAIN_NAT_POST 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -F $CHAIN_FILTER_INPUT 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -X $CHAIN_FILTER_INPUT 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -F $CHAIN_FILTER_FWD 2>/dev/null || true")
        sb.appendLine("\$IPT -t filter -X $CHAIN_FILTER_FWD 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -F $CHAIN_MANGLE_FWD 2>/dev/null || true")
        sb.appendLine("\$IPT -t mangle -X $CHAIN_MANGLE_FWD 2>/dev/null || true")

        if (ip6tablesBin.isNotEmpty()) {
            sb.appendLine("IP6T='$ip6t'")
            if (safeIface.isNotEmpty()) {
                sb.appendLine("\$IP6T -t filter -D FORWARD -i '$safeIface' -j $CHAIN_FILTER6_FWD 2>/dev/null || true")
            }
            sb.appendLine("\$IP6T -t filter -S FORWARD 2>/dev/null | grep ' -j $CHAIN_FILTER6_FWD' | sed 's/^-A /-D /' | while read -r rule; do \$IP6T -t filter \$rule 2>/dev/null || true; done")
            sb.appendLine("\$IP6T -t filter -F $CHAIN_FILTER6_FWD 2>/dev/null || true")
            sb.appendLine("\$IP6T -t filter -X $CHAIN_FILTER6_FWD 2>/dev/null || true")
        }

        if (sysctlSnapshot != null) {
            sysctlSnapshot.ipForward?.let { sb.appendLine("sysctl -w net.ipv4.ip_forward='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.rpFilterAll?.let { sb.appendLine("sysctl -w net.ipv4.conf.all.rp_filter='$it' >/dev/null 2>&1 || true") }
            if (safeIface.isNotEmpty()) {
                sysctlSnapshot.rpFilterHotspot?.let { sb.appendLine("sysctl -w net.ipv4.conf.$safeIface.rp_filter='$it' >/dev/null 2>&1 || true") }
            }
            if (safeTun.isNotEmpty()) {
                sysctlSnapshot.rpFilterTun?.let { sb.appendLine("sysctl -w net.ipv4.conf.$safeTun.rp_filter='$it' >/dev/null 2>&1 || true") }
            }
            sysctlSnapshot.rmemMax?.let { sb.appendLine("sysctl -w net.core.rmem_max='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.wmemMax?.let { sb.appendLine("sysctl -w net.core.wmem_max='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.tcpRmem?.let { sb.appendLine("sysctl -w net.ipv4.tcp_rmem='$it' >/dev/null 2>&1 || true") }
            sysctlSnapshot.tcpWmem?.let { sb.appendLine("sysctl -w net.ipv4.tcp_wmem='$it' >/dev/null 2>&1 || true") }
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
    const val TAG_DNS = "__hotspot_dns_in"
    const val TAG_MIXED = "__hotspot_mixed_in"

    private val ALL_HOTSPOT_TAGS = setOf(TAG_REDIR, TAG_DNS, TAG_MIXED)

    data class InjectionResult(
        val kernelJSON: String,
        val injectedInboundTags: List<String>,
        val warnings: List<String>,
        val listenIpUsed: String? = null,
    )

    /**
     * Injects hotspot share inbounds & route rules for sing-box v1.11.0.
     * - NEVER modifies `outbounds` array or its order (preserves outbounds[0] default behavior).
     * - NEVER sets `route.default_mark` or uses `type: "tproxy"` inside libbox.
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

        // 1. Strip any previously injected hotspot inbounds (idempotency)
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

        // 2. Strip any previously injected hotspot route rules (idempotency)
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

        if (config.enabled) {
            when (config.mode) {
                HotspotShareMode.ROOT_HYBRID_DIRECT -> {
                    val redirPort = if (HotspotInterfaceMatcher.isValidPort(config.redirPort)) {
                        config.redirPort
                    } else {
                        warnings.add("Invalid redir port ${config.redirPort}, using ${HotspotShareConfig.DEFAULT_REDIR_PORT}.")
                        HotspotShareConfig.DEFAULT_REDIR_PORT
                    }
                    val dnsPort = if (HotspotInterfaceMatcher.isValidPort(config.dnsPort)) {
                        config.dnsPort
                    } else {
                        warnings.add("Invalid DNS port ${config.dnsPort}, using ${HotspotShareConfig.DEFAULT_DNS_PORT}.")
                        HotspotShareConfig.DEFAULT_DNS_PORT
                    }

                    // Bind to 0.0.0.0 because iptables REDIRECT rewrites dst IP to the hotspot interface IP
                    cleanedInbounds.put(
                        JSONObject().apply {
                            put("type", "redirect")
                            put("tag", TAG_REDIR)
                            put("listen", "0.0.0.0")
                            put("listen_port", redirPort)
                        },
                    )
                    injectedTags.add(TAG_REDIR)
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

                    // Sniff TCP on redirect inbound so domain routing works even without Fake-IP
                    prependedRules.add(
                        JSONObject().apply {
                            put("inbound", JSONArray().put(TAG_REDIR))
                            put("action", "sniff")
                        },
                    )
                }

                HotspotShareMode.LAN_PROXY -> {
                    val port = if (HotspotInterfaceMatcher.isValidPort(config.lanProxyPort)) {
                        config.lanProxyPort
                    } else {
                        warnings.add("Invalid LAN proxy port ${config.lanProxyPort}, using ${HotspotShareConfig.DEFAULT_LAN_PROXY_PORT}.")
                        HotspotShareConfig.DEFAULT_LAN_PROXY_PORT
                    }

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

        if (routeObj != null || prependedRules.isNotEmpty()) {
            val finalRoute = routeObj ?: JSONObject().also { root.put("route", it) }
            val mergedRules = JSONArray()
            for (r in prependedRules) mergedRules.put(r)
            for (i in 0 until cleanedRules.length()) {
                mergedRules.put(cleanedRules.opt(i))
            }
            finalRoute.put("rules", mergedRules)
        }

        val serialized = root.toString(2).replace("\\/", "/")
        return InjectionResult(
            kernelJSON = serialized,
            injectedInboundTags = injectedTags,
            warnings = warnings,
            listenIpUsed = listenIpUsed,
        )
    }

    private fun isInjectedHotspotRule(rule: JSONObject): Boolean {
        val inboundArr = rule.optJSONArray("inbound") ?: return false
        if (inboundArr.length() != 1) return false
        val tag = inboundArr.optString(0, "")
        if (tag !in ALL_HOTSPOT_TAGS) return false
        val action = rule.optString("action", "")
        return action == "hijack-dns" || action == "sniff"
    }
}
