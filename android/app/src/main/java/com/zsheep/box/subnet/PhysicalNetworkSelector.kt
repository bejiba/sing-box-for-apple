package com.zsheep.box.subnet

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.TelephonyNetworkSpecifier
import android.os.Build
import android.telephony.SubscriptionManager
import java.net.Inet4Address

/**
 * Shared authoritative physical upstream network selector used by
 * NetworkEnvironmentMonitor, BoxVpnService, and RootHotspotManager so all
 * three agree on which interface/SIM carries traffic after dual-SIM switches.
 */
object PhysicalNetworkSelector {
    data class SelectionResult(
        val network: Network?,
        val isAuthoritative: Boolean,
        val interfaceName: String? = null,
    )

    data class SubIdSnapshot(
        val activeApiSubId: Int?,
        val defaultSubId: Int?,
    ) {
        val preferredSubId: Int?
            get() = activeApiSubId ?: defaultSubId
    }

    fun resolveSubIds(): SubIdSnapshot {
        val defaultSubId = runCatching { SubscriptionManager.getDefaultDataSubscriptionId() }
            .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
            .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
        val activeApiSubId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { SubscriptionManager.getActiveDataSubscriptionId() }
                .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
                .takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
        } else {
            null
        }
        return SubIdSnapshot(
            activeApiSubId = activeApiSubId,
            defaultSubId = defaultSubId,
        )
    }

    fun extractCellularSubId(caps: NetworkCapabilities?): Int? {
        if (caps == null || !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        return (caps.networkSpecifier as? TelephonyNetworkSpecifier)?.subscriptionId
            ?.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
    }

    fun isUsablePhysicalNetwork(cm: ConnectivityManager, net: Network?): Boolean {
        if (net == null) return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun matchesPreferredCellularSubId(
        caps: NetworkCapabilities?,
        preferredSubId: Int?,
    ): Boolean {
        if (caps == null) return false
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return true
        if (preferredSubId == null) return true
        val specSubId = extractCellularSubId(caps) ?: return true
        return specSubId == preferredSubId
    }

    private fun transportRank(caps: NetworkCapabilities): Int = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 0
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 1
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 2
        else -> 3
    }

    /**
     * Picks the best physical non-VPN network.
     *
     * Priority:
     * 1. System activeNetwork (if usable, not excluded, and matches preferred data SIM when cellular).
     * 2. bestUnderlyingNetwork from registerBestMatchingNetworkCallback (same check).
     * 3. Highest-ranked entry in allNetworks sorted by:
     *    transport (Ethernet > Wi-Fi > Cellular) -> VALIDATED -> SIM match (activeApiSubId > defaultSubId).
     */
    fun selectAuthoritativeNetwork(
        cm: ConnectivityManager,
        bestUnderlyingNetwork: Network? = null,
        excluding: Network? = null,
        preferredSubIdOverride: Int? = null,
    ): SelectionResult {
        val subIds = resolveSubIds()
        val preferredSubId = preferredSubIdOverride
            ?.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
            ?: subIds.preferredSubId

        val active = cm.activeNetwork
        if (active != null && active != excluding && isUsablePhysicalNetwork(cm, active)) {
            val activeCaps = cm.getNetworkCapabilities(active)
            val activeValidated = activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            if (activeValidated && matchesPreferredCellularSubId(activeCaps, preferredSubId)) {
                return SelectionResult(
                    network = active,
                    isAuthoritative = true,
                    interfaceName = cm.getLinkProperties(active)?.interfaceName?.takeIf { it.isNotEmpty() },
                )
            }
        }

        if (bestUnderlyingNetwork != null && bestUnderlyingNetwork != excluding &&
            isUsablePhysicalNetwork(cm, bestUnderlyingNetwork)
        ) {
            val bestCaps = cm.getNetworkCapabilities(bestUnderlyingNetwork)
            val bestValidated = bestCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            if (bestValidated && matchesPreferredCellularSubId(bestCaps, preferredSubId)) {
                return SelectionResult(
                    network = bestUnderlyingNetwork,
                    isAuthoritative = true,
                    interfaceName = cm.getLinkProperties(bestUnderlyingNetwork)?.interfaceName?.takeIf { it.isNotEmpty() },
                )
            }
        }

        @Suppress("DEPRECATION")
        val networks = cm.allNetworks
        var best: Network? = null
        var bestTransportRank = Int.MAX_VALUE
        var bestValidatedRank = Int.MAX_VALUE
        var bestSimRank = Int.MAX_VALUE

        for (net in networks) {
            if (net == excluding) continue
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            val tRank = transportRank(caps)
            val vRank = if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 0 else 1
            val sRank = if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            ) {
                val specSubId = extractCellularSubId(caps)
                when {
                    specSubId != null && preferredSubId != null && specSubId == preferredSubId -> 0
                    specSubId != null && subIds.defaultSubId != null && specSubId == subIds.defaultSubId -> 1
                    else -> 2
                }
            } else {
                0
            }

            val isBetter = tRank < bestTransportRank ||
                (tRank == bestTransportRank && (
                    vRank < bestValidatedRank ||
                        (vRank == bestValidatedRank && sRank < bestSimRank)
                    ))
            if (isBetter) {
                bestTransportRank = tRank
                bestValidatedRank = vRank
                bestSimRank = sRank
                best = net
            }
        }

        if (best != null) {
            val isExactMatch = bestValidatedRank == 0 && bestSimRank == 0
            return SelectionResult(
                network = best,
                isAuthoritative = isExactMatch,
                interfaceName = cm.getLinkProperties(best)?.interfaceName?.takeIf { it.isNotEmpty() },
            )
        }

        // Last resort during handoff: preserve active or bestUnderlying if still usable
        val fallback = when {
            active != null && active != excluding && isUsablePhysicalNetwork(cm, active) -> active
            bestUnderlyingNetwork != null && bestUnderlyingNetwork != excluding &&
                isUsablePhysicalNetwork(cm, bestUnderlyingNetwork) -> bestUnderlyingNetwork
            else -> null
        }
        return SelectionResult(
            network = fallback,
            isAuthoritative = false,
            interfaceName = fallback?.let { cm.getLinkProperties(it)?.interfaceName?.takeIf { n -> n.isNotEmpty() } },
        )
    }

    fun findAuthoritativeInterfaceName(
        cm: ConnectivityManager,
        bestUnderlyingNetwork: Network? = null,
        excluding: Network? = null,
    ): String? = selectAuthoritativeNetwork(cm, bestUnderlyingNetwork, excluding).interfaceName

    fun findAuthoritativeDnsServer(
        cm: ConnectivityManager,
        preferredIface: String? = null,
        bestUnderlyingNetwork: Network? = null,
        fallback: String = "223.5.5.5",
    ): String {
        val cleanPreferred = preferredIface?.trim()?.takeIf { it.isNotEmpty() }
        val auth = selectAuthoritativeNetwork(cm, bestUnderlyingNetwork)

        // 1. Prefer DNS from the requested interface (if valid and non-VPN)
        if (cleanPreferred != null) {
            @Suppress("DEPRECATION")
            for (net in cm.allNetworks) {
                if (!isUsablePhysicalNetwork(cm, net)) continue
                val props = cm.getLinkProperties(net) ?: continue
                if (props.interfaceName != cleanPreferred) continue
                val dns = extractFirstUsableIpv4Dns(props.dnsServers)
                if (dns != null) return dns
            }
        }

        // 2. Prefer DNS from the authoritative physical network
        auth.network?.let { net ->
            cm.getLinkProperties(net)?.let { props ->
                extractFirstUsableIpv4Dns(props.dnsServers)?.let { return it }
            }
        }

        // 3. Fallback: scan remaining non-VPN networks ordered by validated status
        var unvalidatedCandidate: String? = null
        @Suppress("DEPRECATION")
        for (net in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            val props = cm.getLinkProperties(net) ?: continue
            val dns = extractFirstUsableIpv4Dns(props.dnsServers) ?: continue
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                return dns
            }
            if (unvalidatedCandidate == null) {
                unvalidatedCandidate = dns
            }
        }
        return unvalidatedCandidate ?: fallback
    }

    private fun extractFirstUsableIpv4Dns(servers: List<java.net.InetAddress>): String? =
        servers.firstOrNull { addr ->
            addr is Inet4Address && !addr.isLoopbackAddress && !addr.isAnyLocalAddress
        }?.hostAddress
}
