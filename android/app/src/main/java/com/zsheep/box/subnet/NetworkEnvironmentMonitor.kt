package com.zsheep.box.subnet

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TelephonyNetworkSpecifier
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

class NetworkEnvironmentMonitor(
    private val context: Context,
    private val debounceMs: Long = 400L,
) {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifiManager =
        appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val subscriptionManager =
        appContext.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
    private val telephonyManager =
        appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val callbackExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val startGeneration = AtomicLong(0L)

    private var callback: ConnectivityManager.NetworkCallback? = null
    private var bestCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile
    private var bestUnderlyingNetwork: Network? = null
    @Volatile
    private var latestActiveDataSubId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID
    @Volatile
    private var subscriptionsChangedListener: SubscriptionManager.OnSubscriptionsChangedListener? = null
    private var telephonyCallback: Any? = null
    private var dataSubReceiver: BroadcastReceiver? = null
    private var defaultDataObserver: ContentObserver? = null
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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val bestCb = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                override fun onAvailable(network: Network) {
                    bestUnderlyingNetwork = network
                    scheduleProbe()
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    bestUnderlyingNetwork = network
                    (caps.transportInfo as? WifiInfo)?.let { latestWifiInfo = it }
                    scheduleProbe()
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    bestUnderlyingNetwork = network
                    scheduleProbe()
                }

                override fun onLost(network: Network) {
                    if (bestUnderlyingNetwork == network) {
                        bestUnderlyingNetwork = null
                    }
                    scheduleProbe()
                }
            }
            bestCallback = bestCb
            runCatching {
                connectivityManager.registerBestMatchingNetworkCallback(request, bestCb, mainHandler)
            }
        }

        val gen = startGeneration.incrementAndGet()
        mainHandler.post {
            if (startGeneration.get() != gen) return@post
            subscriptionsChangedListener?.let { old ->
                runCatching { subscriptionManager?.removeOnSubscriptionsChangedListener(old) }
                subscriptionsChangedListener = null
            }
            runCatching {
                val subListener = object : SubscriptionManager.OnSubscriptionsChangedListener() {
                    override fun onSubscriptionsChanged() {
                        scheduleProbe()
                    }
                }
                subscriptionsChangedListener = subListener
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    subscriptionManager?.addOnSubscriptionsChangedListener(callbackExecutor, subListener)
                } else {
                    @Suppress("DEPRECATION")
                    subscriptionManager?.addOnSubscriptionsChangedListener(subListener)
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val tCb = object : TelephonyCallback(), TelephonyCallback.ActiveDataSubscriptionIdListener {
                override fun onActiveDataSubscriptionIdChanged(subId: Int) {
                    latestActiveDataSubId = subId
                    scheduleProbe()
                }
            }
            telephonyCallback = tCb
            runCatching {
                telephonyManager?.registerTelephonyCallback(callbackExecutor, tCb)
            }
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                scheduleProbe()
            }
        }
        dataSubReceiver = receiver
        runCatching {
            val filter = IntentFilter().apply {
                addAction("android.intent.action.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED")
                addAction(SubscriptionManager.ACTION_DEFAULT_SUBSCRIPTION_CHANGED)
                addAction("android.telephony.action.DEFAULT_DATA_SUBSCRIPTION_CHANGED")
            }
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        }

        val obs = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                scheduleProbe()
            }
        }
        defaultDataObserver = obs
        runCatching {
            val cr = appContext.contentResolver
            Settings.Global.getUriFor("multi_sim_data_call")?.let { cr.registerContentObserver(it, false, obs) }
            Settings.Global.getUriFor("multi_sim_data_call_subscription")?.let { cr.registerContentObserver(it, false, obs) }
        }
    }

    fun stop() {
        startGeneration.incrementAndGet()
        debounceJob?.cancel()
        debounceJob = null
        callback?.let { runCatching { connectivityManager.unregisterNetworkCallback(it) } }
        callback = null
        bestCallback?.let { runCatching { connectivityManager.unregisterNetworkCallback(it) } }
        bestCallback = null
        bestUnderlyingNetwork = null
        latestActiveDataSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID
        mainHandler.post {
            subscriptionsChangedListener?.let { subListener ->
                runCatching { subscriptionManager?.removeOnSubscriptionsChangedListener(subListener) }
                subscriptionsChangedListener = null
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (telephonyCallback as? TelephonyCallback)?.let { cb ->
                runCatching { telephonyManager?.unregisterTelephonyCallback(cb) }
            }
        }
        telephonyCallback = null
        dataSubReceiver?.let { receiver ->
            runCatching { appContext.unregisterReceiver(receiver) }
        }
        dataSubReceiver = null
        defaultDataObserver?.let { obs ->
            runCatching { appContext.contentResolver.unregisterContentObserver(obs) }
        }
        defaultDataObserver = null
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
        val (activeNetwork, isAuthoritativeNetwork) = findUnderlyingPhysicalNetwork()
        val caps = activeNetwork?.let { connectivityManager.getNetworkCapabilities(it) }
        val linkProps = activeNetwork?.let { connectivityManager.getLinkProperties(it) }

        val netType = when {
            caps == null -> PhysicalNetworkType.UNKNOWN
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> PhysicalNetworkType.WIRED
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> PhysicalNetworkType.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> PhysicalNetworkType.CELLULAR
            else -> PhysicalNetworkType.UNKNOWN
        }

        val simProbe = probeActiveDataSim(caps, netType, isAuthoritativeNetwork)
        val router = extractGateway(linkProps)
        val ifName = linkProps?.interfaceName

        var ssid: String? = null
        var bssid: String? = null
        if (netType == PhysicalNetworkType.WIFI && hasFineLocationPermission()) {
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
            activeDataSimSlot = simProbe.slotLabel,
            activeDataSimCarrier = simProbe.carrierName,
            activeDataSubscriptionId = simProbe.subId,
        )
    }

    private data class SimProbeResult(
        val subId: Int = -1,
        val slotLabel: String? = null,
        val carrierName: String? = null,
    )

    @SuppressLint("MissingPermission")
    private fun probeActiveDataSim(
        caps: NetworkCapabilities?,
        netType: PhysicalNetworkType,
        isAuthoritativeNetwork: Boolean,
    ): SimProbeResult {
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
        val callbackSubId = latestActiveDataSubId.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
        val specifierSubId = if (netType == PhysicalNetworkType.CELLULAR && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            (caps?.networkSpecifier as? TelephonyNetworkSpecifier)?.subscriptionId
                ?.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
        } else {
            null
        }
        val isValidated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true

        val candidateSubId: Int? = if (netType != PhysicalNetworkType.CELLULAR) {
            // While on Wi-Fi/Wired, getActiveDataSubscriptionId() may linger on the old cellular SIM;
            // getDefaultDataSubscriptionId() reflects user SIM switches immediately.
            defaultSubId ?: activeApiSubId ?: callbackSubId
        } else if (isAuthoritativeNetwork && isValidated && specifierSubId != null &&
            (activeApiSubId == null || activeApiSubId == specifierSubId)
        ) {
            specifierSubId
        } else {
            activeApiSubId ?: callbackSubId ?: defaultSubId ?: specifierSubId
        }
        val subId: Int = candidateSubId ?: return SimProbeResult()

        var slotLabel: String? = null
        var carrierName: String? = null
        if (hasPhoneStatePermission()) {
            val info = runCatching { subscriptionManager?.getActiveSubscriptionInfo(subId) }.getOrNull()
            val slotIdx = info?.simSlotIndex?.takeIf { it >= 0 }
                ?: runCatching { SubscriptionManager.getSlotIndex(subId) }.getOrDefault(-1)
            if (slotIdx >= 0) {
                slotLabel = "SIM${slotIdx + 1}"
            }
            if (info != null) {
                carrierName = info.carrierName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                    ?: info.displayName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            }
        } else {
            val slotIdx = runCatching { SubscriptionManager.getSlotIndex(subId) }.getOrDefault(-1)
            if (slotIdx >= 0) {
                slotLabel = "SIM${slotIdx + 1}"
            }
        }
        if (carrierName.isNullOrEmpty()) {
            carrierName = runCatching {
                telephonyManager?.createForSubscriptionId(subId)?.simOperatorName?.trim()
            }.getOrNull()?.takeIf { it.isNotEmpty() }
        }
        return SimProbeResult(
            subId = subId,
            slotLabel = slotLabel,
            carrierName = carrierName,
        )
    }

    private fun isUsablePhysicalNetwork(net: Network?): Boolean {
        if (net == null) return false
        val caps = connectivityManager.getNetworkCapabilities(net) ?: return false
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun findUnderlyingPhysicalNetwork(): Pair<Network?, Boolean> {
        val active = connectivityManager.activeNetwork
        if (isUsablePhysicalNetwork(active)) {
            return active to true
        }
        val bestMatching = bestUnderlyingNetwork
        if (isUsablePhysicalNetwork(bestMatching)) {
            return bestMatching to true
        }

        val defaultSubId = runCatching { SubscriptionManager.getDefaultDataSubscriptionId() }
            .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        val activeApiSubId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { SubscriptionManager.getActiveDataSubscriptionId() }
                .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        } else {
            SubscriptionManager.INVALID_SUBSCRIPTION_ID
        }
        val preferredSubId = activeApiSubId.takeIf { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID }
            ?: defaultSubId

        @Suppress("DEPRECATION")
        val networks = connectivityManager.allNetworks
        var best: Network? = null
        var bestTransportRank = Int.MAX_VALUE
        var bestValidatedRank = Int.MAX_VALUE
        var bestSimRank = Int.MAX_VALUE

        for (net in networks) {
            val caps = connectivityManager.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            val transportRank = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 0
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 1
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 2
                else -> 3
            }
            val validatedRank = if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 0 else 1
            val simRank = if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
            ) {
                val specSubId = (caps.networkSpecifier as? TelephonyNetworkSpecifier)?.subscriptionId
                    ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
                when {
                    specSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && specSubId == preferredSubId -> 0
                    specSubId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && specSubId == defaultSubId -> 1
                    else -> 2
                }
            } else {
                0
            }

            val isBetter = transportRank < bestTransportRank ||
                (transportRank == bestTransportRank && (
                    validatedRank < bestValidatedRank ||
                        (validatedRank == bestValidatedRank && simRank < bestSimRank)
                    ))
            if (isBetter) {
                bestTransportRank = transportRank
                bestValidatedRank = validatedRank
                bestSimRank = simRank
                best = net
            }
        }
        return best to false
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

    fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasPhoneStatePermission(): Boolean =
        ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
}
