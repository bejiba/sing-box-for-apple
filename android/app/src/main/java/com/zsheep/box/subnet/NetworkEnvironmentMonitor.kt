package com.zsheep.box.subnet

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.Inet4Address

class NetworkEnvironmentMonitor(
    private val context: Context,
    private val debounceMs: Long = 400L,
) {
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager =
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var callback: ConnectivityManager.NetworkCallback? = null
    private var debounceJob: Job? = null
    private var latestWifiInfo: WifiInfo? = null
    private var listener: ((NetworkEnvironmentSnapshot) -> Unit)? = null

    fun start(onUpdate: (NetworkEnvironmentSnapshot) -> Unit) {
        stop()
        listener = onUpdate

        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val cb = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    (caps.transportInfo as? WifiInfo)?.let { latestWifiInfo = it }
                    scheduleProbe()
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    scheduleProbe()
                }

                override fun onAvailable(network: Network) = scheduleProbe()
                override fun onLost(network: Network) = scheduleProbe()
            }
        } else {
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = scheduleProbe()
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = scheduleProbe()
                override fun onAvailable(network: Network) = scheduleProbe()
                override fun onLost(network: Network) = scheduleProbe()
            }
        }

        callback = cb
        runCatching {
            connectivityManager.registerNetworkCallback(request, cb)
        }
    }

    fun stop() {
        debounceJob?.cancel()
        debounceJob = null
        callback?.let { runCatching { connectivityManager.unregisterNetworkCallback(it) } }
        callback = null
        listener = null
    }

    private fun scheduleProbe() {
        debounceJob?.cancel()
        debounceJob = scope.launch {
            delay(debounceMs)
            val snap = probeCurrentSnapshot()
            listener?.invoke(snap)
        }
    }

    @SuppressLint("MissingPermission")
    fun probeCurrentSnapshot(): NetworkEnvironmentSnapshot {
        val activeNetwork = findUnderlyingPhysicalNetwork()
            ?: return NetworkEnvironmentSnapshot(type = PhysicalNetworkType.UNKNOWN)
        val caps = connectivityManager.getNetworkCapabilities(activeNetwork)
        val linkProps = connectivityManager.getLinkProperties(activeNetwork)

        val netType = when {
            caps == null -> PhysicalNetworkType.UNKNOWN
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> PhysicalNetworkType.WIRED
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> PhysicalNetworkType.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> PhysicalNetworkType.CELLULAR
            else -> PhysicalNetworkType.UNKNOWN
        }

        val router = extractGateway(linkProps)
        val ifName = linkProps?.interfaceName

        var ssid: String? = null
        var bssid: String? = null
        if (netType == PhysicalNetworkType.WIFI && hasLocationPermission()) {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                (caps?.transportInfo as? WifiInfo) ?: latestWifiInfo ?: @Suppress("DEPRECATION") wifiManager?.connectionInfo
            } else {
                @Suppress("DEPRECATION") wifiManager?.connectionInfo
            }
            if (info != null) {
                ssid = cleanSsid(info.ssid)
                bssid = info.bssid?.takeIf {
                    it.isNotEmpty() && !it.equals("02:00:00:00:00:00", ignoreCase = true)
                }?.let { SubnetMatcher.normalizeBSSID(it) }
            }
        }

        return NetworkEnvironmentSnapshot(
            type = netType,
            ssid = ssid,
            bssid = bssid,
            router = router,
            interfaceName = ifName,
        )
    }

    private fun findUnderlyingPhysicalNetwork(): Network? {
        val networks = @Suppress("DEPRECATION") connectivityManager.allNetworks
        var best: Network? = null
        var bestPriority = Int.MAX_VALUE
        for (net in networks) {
            val caps = connectivityManager.getNetworkCapabilities(net) ?: continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            val priority = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 0
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 1
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 2
                else -> 3
            }
            if (priority < bestPriority) {
                bestPriority = priority
                best = net
            }
        }
        return best ?: connectivityManager.activeNetwork?.takeIf {
            connectivityManager.getNetworkCapabilities(it)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true
        }
    }

    private fun extractGateway(linkProps: LinkProperties?): String? {
        if (linkProps == null) return null
        val routes = linkProps.routes
        val ipv4Gateway = routes.firstOrNull {
            it.isDefaultRoute && it.hasGateway() && it.gateway is Inet4Address
        }?.gateway?.hostAddress
        if (!ipv4Gateway.isNullOrEmpty()) return ipv4Gateway
        return routes.firstOrNull { it.isDefaultRoute && it.hasGateway() }?.gateway?.hostAddress
    }

    private fun cleanSsid(raw: String?): String? {
        val trimmed = raw?.trim()?.removePrefix("\"")?.removeSuffix("\"") ?: return null
        if (trimmed.isEmpty() || trimmed.equals("<unknown ssid>", ignoreCase = true)) return null
        return trimmed
    }

    private fun hasLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
}
