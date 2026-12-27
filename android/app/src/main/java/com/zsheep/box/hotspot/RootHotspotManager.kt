package com.zsheep.box.hotspot

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.PowerManager
import com.zsheep.box.data.prefs.SharedPreferencesStore
import io.nekohasekai.libbox.CommandClientHandler
import io.nekohasekai.libbox.CommandClientOptions
import io.nekohasekai.libbox.Connections
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.OutboundGroupIterator
import io.nekohasekai.libbox.StatusMessage
import io.nekohasekai.libbox.StringIterator
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URLEncoder
import java.util.UUID

class RootHotspotManager(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = SharedPreferencesStore.getInstance(appContext)
    private val connectivityManager = appContext.getSystemService(ConnectivityManager::class.java)
    private val powerManager = appContext.getSystemService(PowerManager::class.java)
    private val wifiManager = appContext.applicationContext.getSystemService(WifiManager::class.java)
    private val shell = RootShellExecutor()
    private val opMutex = Mutex()

    private val _state = MutableStateFlow(
        HotspotRuntimeState(
            enabled = prefs.isHotspotShareEnabled(),
            configuredMode = prefs.getHotspotShareMode(),
            effectiveMode = if (prefs.isHotspotShareEnabled()) prefs.getHotspotShareMode() else HotspotShareMode.OFF,
            helperApiPort = prefs.getHotspotHelperApiPort(),
            cleanupScriptReady = cleanupScriptFile().exists(),
        ),
    )
    val state: StateFlow<HotspotRuntimeState> = _state.asStateFlow()

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private var lastAppliedIface: String = ""
    private var lastAppliedTun: String = ""
    private var lastAppliedUpstream: String = ""
    private var lastAppliedIptBin: String = ""
    private var lastAppliedIp6tBin: String = ""
    private var lastSysctlSnapshot: HotspotFirewallBuilder.SysctlSnapshot? = null
    private var lastTetherOffloadBackup: String? = null
    private var lastHelperPid: Int? = null
    @Volatile
    private var lastApiPort: Int = 0
    @Volatile
    private var lastApiSecret: String = ""
    @Volatile
    private var lastHelperStartError: String? = null
    @Volatile
    private var lastLogger: ((String) -> Unit)? = null

    private data class ClashApiResult(
        val ok: Boolean,
        val statusCode: Int,
        val detail: String = "",
    )

    fun cleanupScriptFile(): File = File(appContext.filesDir, "hotspot_cleanup.sh")
    private fun applyScriptFile(): File = File(appContext.filesDir, "hotspot_apply.sh")
    private fun helperDir(): File = File(appContext.filesDir, "hotspot_helper").apply { mkdirs() }
    private fun libboxWorkingDir(): File = File(appContext.filesDir, "working").apply { mkdirs() }
    private fun helperConfigFile(): File = File(helperDir(), "hotspot_root_config.json")
    private fun helperPidFile(): File = File(appContext.filesDir, "hotspot_root.pid")
    private fun helperLogFile(): File = File(appContext.filesDir, "hotspot_root.log")
    private fun helperCacheDbFile(): File = File(helperDir(), "hotspot_cache.db")
    fun helperBinaryFile(): File = File(appContext.applicationInfo.nativeLibraryDir, "libsingbox_root.so")

    fun currentConfig(): HotspotShareConfig = prefs.getHotspotShareConfig()

    fun discoverDownstreamInterfaces(upstreamInterface: String? = findUpstreamInterface()): List<HotspotInterfaceInfo> {
        val result = ArrayList<HotspotInterfaceInfo>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement() ?: continue
                val name = iface.name ?: continue
                if (!HotspotInterfaceMatcher.isCandidateDownstream(name, upstreamInterface)) continue
                var ipv4: String? = null
                var prefix = 24
                for (addr in iface.interfaceAddresses) {
                    val inet = addr.address
                    if (inet is Inet4Address && !inet.isLoopbackAddress) {
                        ipv4 = inet.hostAddress
                        prefix = addr.networkPrefixLength.toInt().coerceIn(0, 32)
                        break
                    }
                }
                result.add(
                    HotspotInterfaceInfo(
                        name = name,
                        ipv4 = ipv4,
                        prefixLength = prefix,
                        isUp = runCatching { iface.isUp }.getOrDefault(false),
                        isUsb = HotspotInterfaceMatcher.isUsbTetherInterface(name),
                        isWifiAp = HotspotInterfaceMatcher.isWifiApInterface(name),
                    ),
                )
            }
        }
        return result.sortedBy { it.name }
    }

    fun selectActiveHotspotInterface(config: HotspotShareConfig = currentConfig()): HotspotInterfaceInfo? {
        val upstream = findUpstreamInterface()
        val candidates = discoverDownstreamInterfaces(upstream)
        return HotspotInterfaceMatcher.selectBestInterface(
            candidates = candidates,
            manualInterface = config.manualInterface,
            upstreamInterface = upstream,
        )
    }

    fun findUpstreamInterface(): String? = runCatching {
        connectivityManager.allNetworks.firstNotNullOfOrNull { network ->
            val caps = connectivityManager.getNetworkCapabilities(network) ?: return@firstNotNullOfOrNull null
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@firstNotNullOfOrNull null
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return@firstNotNullOfOrNull null
            connectivityManager.getLinkProperties(network)?.interfaceName
        }
    }.getOrNull()

    fun findUpstreamDnsServer(preferredIface: String? = null): String {
        val candidates = ArrayList<Pair<String?, Inet4Address>>()
        runCatching {
            @Suppress("DEPRECATION")
            val networks = connectivityManager.allNetworks
            for (network in networks) {
                val caps = connectivityManager.getNetworkCapabilities(network) ?: continue
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
                if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
                val props = connectivityManager.getLinkProperties(network) ?: continue
                val iface = props.interfaceName
                for (addr in props.dnsServers) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isAnyLocalAddress) {
                        candidates.add(iface to addr)
                    }
                }
            }
        }
        val preferred = preferredIface?.takeIf { it.isNotEmpty() }
            ?.let { target -> candidates.firstOrNull { it.first == target }?.second?.hostAddress }
        return preferred
            ?: candidates.firstOrNull()?.second?.hostAddress
            ?: "223.5.5.5"
    }

    fun discoverVpnTunInterface(): String? = runCatching {
        val fromCm = connectivityManager.allNetworks.firstNotNullOfOrNull { network ->
            val caps = connectivityManager.getNetworkCapabilities(network) ?: return@firstNotNullOfOrNull null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@firstNotNullOfOrNull null
            val name = connectivityManager.getLinkProperties(network)?.interfaceName
            name?.takeIf { it.startsWith("tun") && HotspotInterfaceMatcher.isValidIfaceName(it) }
        }
        if (fromCm != null) return@runCatching fromCm

        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching null
        val tuns = ArrayList<String>()
        while (ifaces.hasMoreElements()) {
            val iface = ifaces.nextElement() ?: continue
            val name = iface.name ?: continue
            if (name.startsWith("tun") && HotspotInterfaceMatcher.isValidIfaceName(name) && runCatching { iface.isUp }.getOrDefault(false)) {
                tuns.add(name)
            }
        }
        tuns.sorted().lastOrNull()
    }.getOrNull()

    /**
     * Resolves the effective hotspot mode BEFORE Libbox.newService() so we never bind
     * redir/dns ports inside both libbox and the standalone Root helper simultaneously.
     */
    suspend fun resolveEffectiveModeForStart(
        config: HotspotShareConfig,
        vpnActive: Boolean = true,
    ): ModeDecision = opMutex.withLock {
        if (!config.enabled || config.mode == HotspotShareMode.OFF) {
            return@withLock ModeDecision(HotspotShareMode.OFF)
        }
        if (!config.mode.requiresRoot) {
            return@withLock ModeDecision(config.mode)
        }
        val upstream = findUpstreamInterface()
        val detected = discoverDownstreamInterfaces(upstream)
        val chosen = HotspotInterfaceMatcher.selectBestInterface(detected, config.manualInterface, upstream)
        val caps = shell.probeCapabilities(
            forceRefresh = true,
            helperBinaryPath = helperBinaryFile().absolutePath,
            hotspotIface = chosen?.name.orEmpty(),
            tproxyPort = config.tproxyPort,
            redirPort = config.redirPort,
        )
        // Note: tun interface isn't created yet during pre-start, so assume true for VPN mode
        HotspotModeResolver.resolveEffectiveMode(
            requested = config.mode,
            report = caps.admission,
            hasHotspotIface = chosen != null && HotspotInterfaceMatcher.isValidIfaceName(chosen.name),
            hasUpstreamIface = !upstream.isNullOrEmpty() && HotspotInterfaceMatcher.isValidIfaceName(upstream),
            vpnActive = vpnActive,
            hasTunIface = true,
            tproxyTcpEnabled = config.tproxyTcpEnabled,
            hijackDns = config.hijackDns,
        )
    }

    suspend fun refreshState(
        vpnActive: Boolean,
        probeRoot: Boolean = true,
    ): HotspotRuntimeState = opMutex.withLock {
        val config = currentConfig()
        val upstream = findUpstreamInterface()
        val detected = discoverDownstreamInterfaces(upstream)
        val chosen = HotspotInterfaceMatcher.selectBestInterface(detected, config.manualInterface, upstream)
        val tunName = if (vpnActive) discoverVpnTunInterface().orEmpty() else ""

        val caps = if (probeRoot || config.mode.requiresRoot) {
            shell.probeCapabilities(
                forceRefresh = probeRoot,
                helperBinaryPath = helperBinaryFile().absolutePath,
                hotspotIface = chosen?.name.orEmpty(),
                tproxyPort = config.tproxyPort,
                redirPort = config.redirPort,
            )
        } else {
            null
        }

        val current = _state.value
        val ifaceName = chosen?.name.orEmpty()
        val ifaceIp = chosen?.ipv4.orEmpty()
        val clients = if (ifaceName.isNotEmpty()) {
            countConnectedClients(ifaceName, useRoot = caps?.rootAvailable == true)
        } else {
            0
        }
        val band = if (ifaceName.isNotEmpty()) {
            if (HotspotInterfaceMatcher.isUsbTetherInterface(ifaceName)) {
                HotspotBandHint.ETHERNET_USB
            } else if (caps?.rootAvailable == true) {
                detectBandHintViaRoot(ifaceName)
            } else {
                HotspotBandHint.UNKNOWN
            }
        } else {
            HotspotBandHint.UNKNOWN
        }

        val helperAlive = lastHelperPid?.let { isPidAlive(it) } ?: false
        val lanEndpoint = if (config.enabled && config.mode == HotspotShareMode.LAN_PROXY) {
            val ip = ifaceIp.ifEmpty { "0.0.0.0" }
            "$ip:${config.lanProxyPort}"
        } else {
            null
        }

        val adm = caps?.admission ?: current.admission
        val updated = current.copy(
            enabled = config.enabled,
            configuredMode = config.mode,
            effectiveMode = when {
                !config.enabled || config.mode == HotspotShareMode.OFF -> HotspotShareMode.OFF
                current.isActive -> current.effectiveMode
                else -> config.mode
            },
            rootAvailable = adm?.hasRootUid0 ?: current.rootAvailable,
            helperBinaryAvailable = adm?.hasHelperBinary ?: current.helperBinaryAvailable,
            hasXtRedirect = adm?.hasXtRedirect ?: current.hasXtRedirect,
            hasXtTProxy = adm?.hasXtTProxy ?: current.hasXtTProxy,
            hasXtMark = adm?.hasXtMark ?: current.hasXtMark,
            hasPolicyRouting = adm?.hasPolicyRouting ?: current.hasPolicyRouting,
            hasIp6Tables = adm?.hasIp6Tables ?: current.hasIp6Tables,
            iptablesBinary = adm?.iptablesBinary ?: current.iptablesBinary,
            activeInterface = ifaceName.ifEmpty { current.activeInterface },
            activeInterfaceIp = ifaceIp,
            upstreamInterface = upstream.orEmpty(),
            vpnTunInterface = tunName,
            helperPid = if (helperAlive) lastHelperPid else null,
            helperRunning = helperAlive,
            helperApiPort = config.helperApiPort,
            detectedInterfaces = detected,
            connectedClients = clients,
            bandHint = band,
            admission = adm,
            lanProxyEndpoint = lanEndpoint,
            cleanupScriptReady = cleanupScriptFile().exists(),
        )
        _state.value = updated
        updated
    }

    /**
     * Activates hotspot sharing after libbox service.start() has succeeded.
     * Never throws to tear down the main VPN tunnel; failures are surfaced in [state].
     */
    suspend fun applyAfterTunnelStarted(
        baseKernelJSON: String,
        preResolvedDecision: ModeDecision? = null,
        logger: (String) -> Unit = {},
    ): HotspotRuntimeState = opMutex.withLock {
        lastLogger = logger
        val config = currentConfig()
        val upstream = findUpstreamInterface()
        val detected = discoverDownstreamInterfaces(upstream)
        val chosen = HotspotInterfaceMatcher.selectBestInterface(detected, config.manualInterface, upstream)
        val tunName = discoverVpnTunInterface().orEmpty()

        // Always clean up any previous helper / stale rules before re-applying
        if (cleanupScriptFile().exists() || helperPidFile().exists()) {
            runCleanupFileLocked(logger)
        }

        if (!config.enabled || config.mode == HotspotShareMode.OFF) {
            releaseLocks()
            val s = HotspotRuntimeState(
                enabled = false,
                configuredMode = config.mode,
                effectiveMode = HotspotShareMode.OFF,
                isActive = false,
                detectedInterfaces = detected,
                activeInterface = chosen?.name.orEmpty(),
                activeInterfaceIp = chosen?.ipv4.orEmpty(),
                upstreamInterface = upstream.orEmpty(),
                vpnTunInterface = tunName,
                helperApiPort = config.helperApiPort,
                cleanupScriptReady = cleanupScriptFile().exists(),
            )
            _state.value = s
            return@withLock s
        }

        if (config.mode == HotspotShareMode.LAN_PROXY) {
            if (config.keepAwake) acquireLocks() else releaseLocks()
            val ip = chosen?.ipv4.orEmpty().ifEmpty { "0.0.0.0" }
            val s = HotspotRuntimeState(
                enabled = true,
                configuredMode = config.mode,
                effectiveMode = HotspotShareMode.LAN_PROXY,
                isActive = true,
                activeInterface = chosen?.name.orEmpty(),
                activeInterfaceIp = chosen?.ipv4.orEmpty(),
                upstreamInterface = upstream.orEmpty(),
                vpnTunInterface = tunName,
                detectedInterfaces = detected,
                connectedClients = if (chosen != null) countConnectedClients(chosen.name) else 0,
                bandHint = if (chosen != null && HotspotInterfaceMatcher.isUsbTetherInterface(chosen.name)) {
                    HotspotBandHint.ETHERNET_USB
                } else {
                    HotspotBandHint.UNKNOWN
                },
                lanProxyEndpoint = "$ip:${config.lanProxyPort}",
                cleanupScriptReady = cleanupScriptFile().exists(),
            )
            logger("(hotspot) LAN_PROXY listening on $ip:${config.lanProxyPort}")
            _state.value = s
            return@withLock s
        }

        if (config.mode == HotspotShareMode.SYSTEM_COMPAT) {
            if (config.keepAwake) acquireLocks() else releaseLocks()
            val s = HotspotRuntimeState(
                enabled = true,
                configuredMode = config.mode,
                effectiveMode = HotspotShareMode.SYSTEM_COMPAT,
                isActive = true,
                activeInterface = chosen?.name.orEmpty(),
                activeInterfaceIp = chosen?.ipv4.orEmpty(),
                upstreamInterface = upstream.orEmpty(),
                vpnTunInterface = tunName,
                detectedInterfaces = detected,
                cleanupScriptReady = cleanupScriptFile().exists(),
            )
            logger("(hotspot) SYSTEM_COMPAT active (zeroRoute=${config.systemCompatZeroRoute})")
            _state.value = s
            return@withLock s
        }

        // Root modes: probe full 4-group admission checklist
        val caps = shell.probeCapabilities(
            forceRefresh = true,
            helperBinaryPath = helperBinaryFile().absolutePath,
            hotspotIface = chosen?.name.orEmpty(),
            tproxyPort = config.tproxyPort,
            redirPort = config.redirPort,
        )
        val adm = caps.admission
        val decision = preResolvedDecision?.let { pre ->
            // Re-validate tun existence for ROOT_TUN_FORWARD and helper/upstream conditions
            HotspotModeResolver.resolveEffectiveMode(
                requested = config.mode,
                report = adm,
                hasHotspotIface = chosen != null && HotspotInterfaceMatcher.isValidIfaceName(chosen.name),
                hasUpstreamIface = !upstream.isNullOrEmpty() && HotspotInterfaceMatcher.isValidIfaceName(upstream),
                vpnActive = true,
                hasTunIface = tunName.isNotEmpty(),
                tproxyTcpEnabled = config.tproxyTcpEnabled,
                hijackDns = config.hijackDns,
            ).let { fresh ->
                if (fresh.fallbackReason == null && pre.fallbackReason != null) pre else fresh
            }
        } ?: HotspotModeResolver.resolveEffectiveMode(
            requested = config.mode,
            report = adm,
            hasHotspotIface = chosen != null && HotspotInterfaceMatcher.isValidIfaceName(chosen.name),
            hasUpstreamIface = !upstream.isNullOrEmpty() && HotspotInterfaceMatcher.isValidIfaceName(upstream),
            vpnActive = true,
            hasTunIface = tunName.isNotEmpty(),
            tproxyTcpEnabled = config.tproxyTcpEnabled,
            hijackDns = config.hijackDns,
        )

        if (decision.effectiveMode == HotspotShareMode.OFF || chosen == null) {
            releaseLocks()
            val msg = decision.error ?: decision.fallbackReason ?: "Hotspot share could not start."
            logger("(hotspot) $msg")
            val s = HotspotRuntimeState(
                enabled = true,
                configuredMode = config.mode,
                effectiveMode = HotspotShareMode.OFF,
                isActive = false,
                rootAvailable = adm.hasRootUid0,
                helperBinaryAvailable = adm.hasHelperBinary,
                hasXtRedirect = adm.hasXtRedirect,
                hasXtTProxy = adm.hasXtTProxy,
                hasXtMark = adm.hasXtMark,
                hasPolicyRouting = adm.hasPolicyRouting,
                hasIp6Tables = adm.hasIp6Tables,
                iptablesBinary = adm.iptablesBinary,
                activeInterface = chosen?.name.orEmpty(),
                activeInterfaceIp = chosen?.ipv4.orEmpty(),
                upstreamInterface = upstream.orEmpty(),
                vpnTunInterface = tunName,
                helperApiPort = config.helperApiPort,
                detectedInterfaces = detected,
                admission = adm,
                fallbackChain = decision.fallbackChain,
                fallbackReason = decision.fallbackReason,
                lastError = decision.error,
                cleanupScriptReady = cleanupScriptFile().exists(),
            )
            _state.value = s
            return@withLock s
        }

        // Log fallback notice if downgraded
        decision.fallbackReason?.let { logger("(hotspot) $it") }

        var effectiveMode = decision.effectiveMode
        var fallbackChain = decision.fallbackChain
        var fallbackReason = decision.fallbackReason

        // Snapshot sysctl + tether_offload_disabled BEFORE making changes
        val snapshot = captureSysctlSnapshot(chosen.name, tunName, config.enableSysctlTuning)
        val prevOffload = if (config.disableTetherOffload) {
            captureAndDisableTetherOffload(logger)
        } else {
            null
        }

        lastAppliedIface = chosen.name
        lastAppliedTun = tunName
        lastAppliedUpstream = upstream.orEmpty()
        lastAppliedIptBin = adm.iptablesBinary
        lastAppliedIp6tBin = adm.ip6tablesBinary
        lastSysctlSnapshot = snapshot
        lastTetherOffloadBackup = prevOffload

        // Persist cleanup script (including PID kill) BEFORE starting helper or applying rules
        val cleanupScript = HotspotFirewallBuilder.buildCleanupScript(
            iptablesBin = adm.iptablesBinary,
            ip6tablesBin = adm.ip6tablesBinary,
            hotspotIface = chosen.name,
            tunIface = tunName,
            sysctlSnapshot = snapshot,
            previousTetherOffload = prevOffload,
            pidFilePath = helperPidFile().absolutePath,
        )
        writeScriptFile(cleanupScriptFile(), cleanupScript)

        // Tier 1: Launch standalone Root sing-box ELF helper FIRST and confirm readiness
        var helperPid: Int? = null
        if (effectiveMode == HotspotShareMode.ROOT_DIRECT_TPROXY) {
            val startedPid = startHelperProcessLocked(
                baseKernelJSON = baseKernelJSON,
                config = config,
                upstreamInterface = upstream,
                logger = logger,
            )
            if (startedPid != null) {
                helperPid = startedPid
                lastHelperPid = startedPid
            } else {
                // Helper failed to launch at runtime -> clean up and fall back to Tier 2 (no main VPN reload needed)
                // or Tier 1.5 if pre-resolved decision already prepared libbox ports.
                logger("(hotspot) Root helper failed to start; cleaning up and falling back.")
                runCleanupFileLocked(logger)
                val helperErr = lastHelperStartError?.takeIf { it.isNotBlank() } ?: readHelperLogTail()
                val errSuffix = if (helperErr.isNotBlank()) " ($helperErr)" else ""
                val libboxHasHybridPorts = preResolvedDecision?.effectiveMode == HotspotShareMode.ROOT_HYBRID_DIRECT
                if (libboxHasHybridPorts && adm.hasNatTable && adm.hasXtRedirect) {
                    effectiveMode = HotspotShareMode.ROOT_HYBRID_DIRECT
                    fallbackChain = fallbackChain + listOf(HotspotShareMode.ROOT_DIRECT_TPROXY.name, HotspotShareMode.ROOT_HYBRID_DIRECT.name)
                    fallbackReason = "Root helper failed to start$errSuffix; fell back to ROOT_HYBRID_DIRECT."
                } else if (adm.hasNatTable && tunName.isNotEmpty()) {
                    effectiveMode = HotspotShareMode.ROOT_TUN_FORWARD
                    fallbackChain = fallbackChain + listOf(HotspotShareMode.ROOT_DIRECT_TPROXY.name, HotspotShareMode.ROOT_TUN_FORWARD.name)
                    fallbackReason = "Root helper failed to start$errSuffix; fell back to ROOT_TUN_FORWARD."
                } else {
                    releaseLocks()
                    val errState = HotspotRuntimeState(
                        enabled = true,
                        configuredMode = config.mode,
                        effectiveMode = HotspotShareMode.OFF,
                        isActive = false,
                        rootAvailable = adm.hasRootUid0,
                        helperBinaryAvailable = adm.hasHelperBinary,
                        hasXtRedirect = adm.hasXtRedirect,
                        hasXtTProxy = adm.hasXtTProxy,
                        hasXtMark = adm.hasXtMark,
                        hasPolicyRouting = adm.hasPolicyRouting,
                        hasIp6Tables = adm.hasIp6Tables,
                        iptablesBinary = adm.iptablesBinary,
                        activeInterface = chosen.name,
                        activeInterfaceIp = chosen.ipv4.orEmpty(),
                        upstreamInterface = upstream.orEmpty(),
                        vpnTunInterface = tunName,
                        helperApiPort = config.helperApiPort,
                        detectedInterfaces = detected,
                        admission = adm,
                        fallbackChain = fallbackChain + "HELPER_START_FAILED",
                        fallbackReason = "Root helper failed to start. Check hotspot_root.log.",
                        lastError = helperErr,
                        cleanupScriptReady = cleanupScriptFile().exists(),
                    )
                    _state.value = errState
                    return@withLock errState
                }
                // Re-write cleanup script for fallback mode
                writeScriptFile(
                    cleanupScriptFile(),
                    HotspotFirewallBuilder.buildCleanupScript(
                        iptablesBin = adm.iptablesBinary,
                        ip6tablesBin = adm.ip6tablesBinary,
                        hotspotIface = chosen.name,
                        tunIface = tunName,
                        sysctlSnapshot = snapshot,
                        previousTetherOffload = prevOffload,
                        pidFilePath = helperPidFile().absolutePath,
                    ),
                )
            }
        }

        val hotspotSubnet = chosen.ipv4
            ?.let { HotspotInterfaceMatcher.toNetworkCidr(it, chosen.prefixLength) }
            .orEmpty()
        val applyScript = HotspotFirewallBuilder.buildApplyScript(
            mode = effectiveMode,
            iptablesBin = adm.iptablesBinary,
            ip6tablesBin = adm.ip6tablesBinary,
            hotspotIface = chosen.name,
            tunIface = tunName,
            hotspotSubnet = hotspotSubnet,
            redirPort = config.redirPort,
            tproxyPort = config.tproxyPort,
            dnsPort = config.dnsPort,
            tproxyTcpEnabled = config.tproxyTcpEnabled,
            hijackDns = config.hijackDns,
            blockIpv6 = config.blockIpv6 && adm.hasIp6Tables,
            enableSysctlTuning = config.enableSysctlTuning,
        )
        val applyFile = applyScriptFile()
        writeScriptFile(applyFile, applyScript)

        val res = shell.exec("sh '${applyFile.absolutePath}'", 12_000L)
        if (!res.isSuccess || !res.stdout.contains("SB_HS_OK")) {
            val err = res.stderr.ifBlank { res.stdout.ifBlank { "apply script failed (exit=${res.exitCode})" } }
            logger("(hotspot) apply failed: $err")
            runCleanupFileLocked(logger)
            releaseLocks()
            val s = HotspotRuntimeState(
                enabled = true,
                configuredMode = config.mode,
                effectiveMode = HotspotShareMode.OFF,
                isActive = false,
                rootAvailable = adm.hasRootUid0,
                helperBinaryAvailable = adm.hasHelperBinary,
                hasXtRedirect = adm.hasXtRedirect,
                hasXtTProxy = adm.hasXtTProxy,
                hasXtMark = adm.hasXtMark,
                hasPolicyRouting = adm.hasPolicyRouting,
                hasIp6Tables = adm.hasIp6Tables,
                iptablesBinary = adm.iptablesBinary,
                detectedInterfaces = detected,
                activeInterface = chosen.name,
                activeInterfaceIp = chosen.ipv4.orEmpty(),
                upstreamInterface = upstream.orEmpty(),
                vpnTunInterface = tunName,
                helperApiPort = config.helperApiPort,
                admission = adm,
                fallbackChain = fallbackChain,
                fallbackReason = fallbackReason,
                lastError = err,
                cleanupScriptReady = cleanupScriptFile().exists(),
            )
            _state.value = s
            return@withLock s
        }

        if (config.keepAwake) acquireLocks() else releaseLocks()
        val band = if (HotspotInterfaceMatcher.isUsbTetherInterface(chosen.name)) {
            HotspotBandHint.ETHERNET_USB
        } else {
            detectBandHintViaRoot(chosen.name)
        }
        val clients = countConnectedClients(chosen.name, useRoot = true)
        logger(
            "(hotspot) active mode=$effectiveMode iface=${chosen.name} upstream=${upstream.orEmpty().ifEmpty { "-" }} " +
                "tun=${tunName.ifEmpty { "-" }} helperPid=${helperPid ?: "-"} clients=$clients",
        )

        val s = HotspotRuntimeState(
            enabled = true,
            configuredMode = config.mode,
            effectiveMode = effectiveMode,
            isActive = true,
            rootAvailable = adm.hasRootUid0,
            helperBinaryAvailable = adm.hasHelperBinary,
            hasXtRedirect = adm.hasXtRedirect,
            hasXtTProxy = adm.hasXtTProxy,
            hasXtMark = adm.hasXtMark,
            hasPolicyRouting = adm.hasPolicyRouting,
            hasIp6Tables = adm.hasIp6Tables,
            iptablesBinary = adm.iptablesBinary,
            activeInterface = chosen.name,
            activeInterfaceIp = chosen.ipv4.orEmpty(),
            upstreamInterface = upstream.orEmpty(),
            vpnTunInterface = tunName,
            helperPid = helperPid,
            helperRunning = helperPid != null,
            helperApiPort = config.helperApiPort,
            detectedInterfaces = detected,
            connectedClients = clients,
            bandHint = band,
            admission = adm,
            fallbackChain = fallbackChain,
            fallbackReason = fallbackReason,
            lastError = if (helperPid == null && config.mode == HotspotShareMode.ROOT_DIRECT_TPROXY) lastHelperStartError else null,
            cleanupScriptReady = cleanupScriptFile().exists(),
        )
        _state.value = s
        s
    }

    /**
     * When the phone switches physical upstream (e.g. Wi-Fi <-> Cellular) while Tier 1
     * ROOT_DIRECT_TPROXY is running, gracefully restart the Root helper with the new
     * `route.default_interface` so outbound packets never loop into VpnService tun*.
     */
    suspend fun onUpstreamNetworkChanged(
        newUpstreamIface: String?,
        baseKernelJSON: String,
        logger: (String) -> Unit = {},
    ) = opMutex.withLock {
        lastLogger = logger
        val current = _state.value
        if (!current.isActive || current.effectiveMode != HotspotShareMode.ROOT_DIRECT_TPROXY) return@withLock
        val validNew = newUpstreamIface?.trim()?.takeIf { HotspotInterfaceMatcher.isValidIfaceName(it) } ?: return@withLock
        if (validNew == lastAppliedUpstream) return@withLock

        logger("(hotspot) upstream changed: ${lastAppliedUpstream.ifEmpty { "-" }} -> $validNew; restarting root helper")
        val config = currentConfig()
        stopHelperProcessLocked()
        val newPid = startHelperProcessLocked(
            baseKernelJSON = baseKernelJSON,
            config = config,
            upstreamInterface = validNew,
            logger = logger,
        )
        if (newPid != null) {
            lastAppliedUpstream = validNew
            lastHelperPid = newPid
            _state.value = current.copy(
                upstreamInterface = validNew,
                helperPid = newPid,
                helperRunning = true,
                lastError = null,
            )
        } else {
            _state.value = current.copy(
                upstreamInterface = validNew,
                helperPid = null,
                helperRunning = false,
                lastError = "Failed to restart root helper for upstream $validNew.",
            )
        }
    }

    suspend fun stopAndCleanup(logger: (String) -> Unit = {}) = opMutex.withLock {
        lastLogger = null
        stopHelperProcessLocked()
        runCleanupFileLocked(logger)
        releaseLocks()
        val config = currentConfig()
        _state.value = _state.value.copy(
            enabled = config.enabled,
            configuredMode = config.mode,
            effectiveMode = HotspotShareMode.OFF,
            isActive = false,
            helperPid = null,
            helperRunning = false,
            lastError = null,
            cleanupScriptReady = cleanupScriptFile().exists(),
        )
    }

    /**
     * Synchronous best-effort cleanup for Service.onDestroy() so helper/iptables/ip rule never linger.
     */
    fun cleanupSynchronously() {
        releaseLocks()
        val file = cleanupScriptFile()
        if (file.exists()) {
            runCatching {
                val proc = ProcessBuilder("su", "-c", "sh '${file.absolutePath}'")
                    .redirectErrorStream(true)
                    .start()
                proc.waitFor()
                file.delete()
            }
        }
        val pidFile = helperPidFile()
        if (pidFile.exists()) {
            val pid = runCatching { pidFile.readText().trim().toIntOrNull() }.getOrNull()
            if (pid != null && pid > 1) {
                runCatching {
                    ProcessBuilder("su", "-c", "kill -KILL $pid 2>/dev/null || true")
                        .redirectErrorStream(true)
                        .start()
                        .waitFor()
                }
            }
            runCatching { pidFile.delete() }
        }
        lastLogger = null
        lastHelperPid = null
        lastApiPort = 0
        lastApiSecret = ""
        shell.close()
    }

    suspend fun forceCleanupResiduals(logger: (String) -> Unit = {}): String = opMutex.withLock {
        val caps = shell.probeCapabilities(
            forceRefresh = true,
            helperBinaryPath = helperBinaryFile().absolutePath,
            hotspotIface = lastAppliedIface,
        )
        if (!caps.rootAvailable) {
            releaseLocks()
            return@withLock "Root unavailable; nothing to clean."
        }
        val file = cleanupScriptFile()
        val msg = if (file.exists()) {
            runCleanupFileLocked(logger)
            "Cleanup script executed (helper stopped & rules cleared)."
        } else {
            val generic = HotspotFirewallBuilder.buildCleanupScript(
                iptablesBin = caps.iptablesBinary,
                ip6tablesBin = caps.ip6tablesBinary,
                hotspotIface = lastAppliedIface,
                tunIface = lastAppliedTun,
                sysctlSnapshot = lastSysctlSnapshot,
                previousTetherOffload = lastTetherOffloadBackup,
                pidFilePath = helperPidFile().absolutePath,
            )
            writeScriptFile(file, generic)
            val res = shell.exec("sh '${file.absolutePath}'", 10_000L)
            file.delete()
            if (res.isSuccess) "Residual helper & hotspot rules swept." else "Cleanup finished with exit=${res.exitCode}: ${res.stderr}"
        }
        releaseLocks()
        _state.value = _state.value.copy(
            isActive = false,
            effectiveMode = HotspotShareMode.OFF,
            helperPid = null,
            helperRunning = false,
            lastError = null,
            cleanupScriptReady = cleanupScriptFile().exists(),
        )
        msg
    }

    private suspend fun startHelperProcessLocked(
        baseKernelJSON: String,
        config: HotspotShareConfig,
        upstreamInterface: String?,
        logger: (String) -> Unit,
    ): Int? {
        lastHelperStartError = null
        val bin = helperBinaryFile()
        if (!HotspotInterfaceMatcher.isSafeAbsolutePath(bin.absolutePath) || !bin.exists()) {
            val msg = "helper binary missing at ${bin.absolutePath}"
            lastHelperStartError = msg
            logger("(hotspot) $msg")
            return null
        }

        helperDir()
        val workDir = libboxWorkingDir()
        val cfgFile = helperConfigFile()
        val pidFile = helperPidFile()
        val logFile = helperLogFile()
        val cacheDb = helperCacheDbFile()

        rotateHelperLogIfNeeded(logFile)

        val (initialClashMode, selectedOutbounds) = snapshotLibboxRoutingState()
        val upstreamDns = findUpstreamDnsServer(upstreamInterface)
        val apiSecret = UUID.randomUUID().toString().replace("-", "")
        val prep = HotspotConfigPreprocessor.prepareConfigForRootHelper(
            rawJSON = baseKernelJSON,
            config = config,
            upstreamInterface = upstreamInterface,
            cacheDbPath = cacheDb.absolutePath,
            apiPort = config.helperApiPort,
            apiSecret = apiSecret,
            workingDirPath = workDir.absolutePath,
            localDnsFallback = upstreamDns,
            initialClashMode = initialClashMode,
            selectedOutbounds = selectedOutbounds,
        )
        for (w in prep.warnings) logger("(hotspot-helper) $w")
        cfgFile.writeText(prep.kernelJSON, Charsets.UTF_8)
        cfgFile.setReadable(true, true)

        val safeBin = bin.absolutePath
        val safeCfg = cfgFile.absolutePath
        val safeWork = workDir.absolutePath
        val safeCache = cacheDb.absolutePath
        val safeLog = logFile.absolutePath
        val safePid = pidFile.absolutePath
        if (listOf(safeBin, safeCfg, safeWork, safeCache, safeLog, safePid).any { !HotspotInterfaceMatcher.isSafeAbsolutePath(it) }) {
            val msg = "unsafe helper path detected"
            lastHelperStartError = msg
            logger("(hotspot) $msg")
            return null
        }

        // Terminate any orphaned helper process, and remove root-owned stale hotspot_cache.db
        // so the helper always starts cleanly with the inherited selector & clash_mode state.
        val launchCmd = buildString {
            append("if command -v pkill >/dev/null 2>&1; then pkill -KILL -f '/[l]ibsingbox_root\\.so' 2>/dev/null || true; fi; ")
            append("rm -f '$safePid' '$safeCache' '${safeCache}-journal' '${safeCache}.lock'; : > '$safeLog'; chmod 0644 '$safeLog' 2>/dev/null || true; ")
            append("if command -v nohup >/dev/null 2>&1; then ")
            append("nohup '$safeBin' run -c '$safeCfg' -D '$safeWork' >> '$safeLog' 2>&1 < /dev/null & ")
            append("else ")
            append("'$safeBin' run -c '$safeCfg' -D '$safeWork' >> '$safeLog' 2>&1 < /dev/null & ")
            append("fi; ")
            append("HPID=\$!; echo \$HPID > '$safePid'; echo \$HPID")
        }
        val res = shell.exec(launchCmd, 5_000L)
        val pid = res.stdout.trim().lines().lastOrNull()?.trim()?.toIntOrNull()
        if (pid == null || pid <= 1) {
            val detail = res.stderr.ifBlank { res.stdout }.ifBlank { "exit=${res.exitCode}" }.take(240)
            lastHelperStartError = "launch failed: $detail"
            logger("(hotspot) failed to launch root helper: $detail")
            return null
        }

        // Poll up to 5 seconds using authenticated GET /version so we never mistake an orphaned helper for our fresh instance.
        val apiPort = if (HotspotInterfaceMatcher.isValidPort(config.helperApiPort)) {
            config.helperApiPort
        } else {
            HotspotShareConfig.DEFAULT_HELPER_API_PORT
        }
        var ready = false
        for (attempt in 0 until 25) {
            delay(200L)
            if (!isPidAlive(pid)) {
                val tail = readHelperLogTailViaRoot()
                lastHelperStartError = "exited: $tail"
                logger("(hotspot) root helper (pid=$pid) exited prematurely: $tail")
                return null
            }
            if (sendClashApiRequest(apiPort, apiSecret, "GET", "/version").ok) {
                ready = true
                break
            }
        }
        if (!ready) {
            val tail = readHelperLogTailViaRoot()
            lastHelperStartError = "timeout waiting 127.0.0.1:$apiPort: $tail"
            logger("(hotspot) root helper (pid=$pid) did not respond on 127.0.0.1:$apiPort within 5s: $tail")
            stopHelperProcessLocked()
            return null
        }
        lastApiPort = apiPort
        lastApiSecret = apiSecret
        val (latestMode, latestSelections) = snapshotLibboxRoutingState()
        val effectiveMode = latestMode ?: initialClashMode
        val effectiveSelections = LinkedHashMap<String, String>(selectedOutbounds).apply {
            putAll(latestSelections)
        }
        syncRuntimeStateToHelper(apiPort, apiSecret, effectiveMode, effectiveSelections, logger)
        logger("(hotspot) root helper started pid=$pid api=127.0.0.1:$apiPort")
        return pid
    }

    suspend fun syncClashMode(mode: String) {
        val port = lastApiPort
        if (port <= 0) return
        val trimmed = mode.trim()
        if (trimmed.isEmpty()) return
        val secret = lastApiSecret
        withContext(Dispatchers.IO) {
            val res = sendClashApiRequest(
                port = port,
                secret = secret,
                method = "PATCH",
                path = "/configs",
                jsonBody = JSONObject().put("mode", trimmed).toString(),
            )
            if (res.ok) {
                val closeRes = sendClashApiRequest(port = port, secret = secret, method = "DELETE", path = "/connections")
                lastLogger?.invoke(
                    "(hotspot) helper mode -> '$trimmed' (HTTP ${res.statusCode}, close=${closeRes.statusCode})",
                )
            } else {
                lastLogger?.invoke(
                    "(hotspot) helper mode -> '$trimmed' failed: HTTP ${res.statusCode} ${res.detail}".trim(),
                )
            }
        }
    }

    suspend fun syncSelectOutbound(groupTag: String, outboundTag: String) {
        val port = lastApiPort
        if (port <= 0) return
        if (groupTag.isBlank() || outboundTag.isBlank()) return
        val secret = lastApiSecret
        withContext(Dispatchers.IO) {
            val encodedGroup = URLEncoder.encode(groupTag, "UTF-8").replace("+", "%20")
            val res = sendClashApiRequest(
                port = port,
                secret = secret,
                method = "PUT",
                path = "/proxies/$encodedGroup",
                jsonBody = JSONObject().put("name", outboundTag).toString(),
            )
            if (res.ok) {
                // Close active keep-alive TCP & UDP sockets in helper so switched node applies immediately.
                val closeRes = sendClashApiRequest(port = port, secret = secret, method = "DELETE", path = "/connections")
                lastLogger?.invoke(
                    "(hotspot) helper selector '$groupTag' -> '$outboundTag' (HTTP ${res.statusCode}, close=${closeRes.statusCode})",
                )
            } else {
                lastLogger?.invoke(
                    "(hotspot) helper selector '$groupTag' -> '$outboundTag' failed: HTTP ${res.statusCode} ${res.detail}".trim(),
                )
            }
        }
    }

    suspend fun closeHelperConnections() {
        val port = lastApiPort
        if (port <= 0) return
        val secret = lastApiSecret
        withContext(Dispatchers.IO) {
            val res = sendClashApiRequest(port = port, secret = secret, method = "DELETE", path = "/connections")
            if (res.ok) {
                lastLogger?.invoke("(hotspot) helper connections closed (HTTP ${res.statusCode})")
            } else {
                lastLogger?.invoke("(hotspot) helper close connections failed: HTTP ${res.statusCode} ${res.detail}".trim())
            }
        }
    }

    private suspend fun syncRuntimeStateToHelper(
        port: Int,
        secret: String,
        clashMode: String?,
        selections: Map<String, String>,
        logger: (String) -> Unit = {},
    ) = withContext(Dispatchers.IO) {
        if (!clashMode.isNullOrBlank()) {
            val res = sendClashApiRequest(
                port = port,
                secret = secret,
                method = "PATCH",
                path = "/configs",
                jsonBody = JSONObject().put("mode", clashMode).toString(),
            )
            if (!res.ok) {
                logger("(hotspot) helper initial mode '$clashMode' sync failed: HTTP ${res.statusCode} ${res.detail}".trim())
            }
        }
        var syncedCount = 0
        for ((groupTag, outboundTag) in selections) {
            if (groupTag.isBlank() || outboundTag.isBlank()) continue
            val encodedGroup = URLEncoder.encode(groupTag, "UTF-8").replace("+", "%20")
            val res = sendClashApiRequest(
                port = port,
                secret = secret,
                method = "PUT",
                path = "/proxies/$encodedGroup",
                jsonBody = JSONObject().put("name", outboundTag).toString(),
            )
            if (res.ok) {
                syncedCount++
            } else {
                logger("(hotspot) helper initial selector '$groupTag' -> '$outboundTag' failed: HTTP ${res.statusCode} ${res.detail}".trim())
            }
        }
        if (syncedCount > 0 || !clashMode.isNullOrBlank()) {
            logger("(hotspot) helper inherited mode=${clashMode ?: "-"} selectors=$syncedCount")
        }
    }

    private fun sendClashApiRequest(
        port: Int,
        secret: String,
        method: String,
        path: String,
        jsonBody: String? = null,
    ): ClashApiResult = runCatching {
        if (!HotspotInterfaceMatcher.isValidPort(port)) {
            return@runCatching ClashApiResult(false, -1, "invalid port $port")
        }
        val bodyBytes = jsonBody?.toByteArray(Charsets.UTF_8)
        Socket().use { sock ->
            sock.soTimeout = 1500
            sock.connect(InetSocketAddress("127.0.0.1", port), 800)
            val header = buildString {
                append("$method $path HTTP/1.1\r\n")
                append("Host: 127.0.0.1:$port\r\n")
                if (secret.isNotEmpty()) {
                    append("Authorization: Bearer $secret\r\n")
                }
                if (bodyBytes != null) {
                    append("Content-Type: application/json\r\n")
                    append("Content-Length: ${bodyBytes.size}\r\n")
                }
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.UTF_8)
            val out = sock.getOutputStream()
            out.write(header)
            if (bodyBytes != null) {
                out.write(bodyBytes)
            }
            out.flush()
            val reader = sock.getInputStream().bufferedReader(Charsets.UTF_8)
            val statusLine = reader.readLine() ?: return@runCatching ClashApiResult(false, -1, "empty HTTP response")
            val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            if (code in 200..299) {
                return@runCatching ClashApiResult(true, code)
            }
            while (true) {
                val h = reader.readLine() ?: break
                if (h.isEmpty()) break
            }
            val snippet = buildString {
                var lines = 0
                while (lines < 3 && length < 200) {
                    val line = reader.readLine() ?: break
                    if (isNotEmpty()) append(' ')
                    append(line.trim())
                    lines++
                }
            }.take(200)
            ClashApiResult(false, code, snippet)
        }
    }.getOrElse { err ->
        ClashApiResult(false, -1, err.message ?: err.javaClass.simpleName)
    }

    private suspend fun snapshotLibboxRoutingState(): Pair<String?, Map<String, String>> = withContext(Dispatchers.IO) {
        coroutineScope {
            val modeDeferred = async {
                withTimeoutOrNull(1500L) { fetchLibboxClashMode() }
            }
            val groupsDeferred = async {
                withTimeoutOrNull(1500L) { fetchLibboxSelectedOutbounds() } ?: emptyMap()
            }
            modeDeferred.await() to groupsDeferred.await()
        }
    }

    private suspend fun fetchLibboxClashMode(): String? {
        val result = CompletableDeferred<String?>()
        val handler = object : CommandClientHandler {
            override fun connected() = Unit
            override fun disconnected(message: String?) { result.complete(null) }
            override fun clearLogs() = Unit
            override fun writeLogs(messageList: StringIterator?) = Unit
            override fun writeStatus(message: StatusMessage?) = Unit
            override fun writeGroups(groups: OutboundGroupIterator?) = Unit
            override fun initializeClashMode(modeList: StringIterator?, currentMode: String?) {
                result.complete(currentMode?.takeIf { it.isNotBlank() })
            }
            override fun updateClashMode(newMode: String?) = Unit
            override fun writeConnections(message: Connections?) = Unit
        }
        val options = CommandClientOptions().apply {
            command = Libbox.CommandClashMode
            statusInterval = 1_000_000_000L
        }
        val client = Libbox.newCommandClient(handler, options) ?: return null
        return try {
            client.connect()
            result.await()
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { client.disconnect() }
        }
    }

    private suspend fun fetchLibboxSelectedOutbounds(): Map<String, String> {
        val result = CompletableDeferred<Map<String, String>>()
        val handler = object : CommandClientHandler {
            override fun connected() = Unit
            override fun disconnected(message: String?) { result.complete(emptyMap()) }
            override fun clearLogs() = Unit
            override fun writeLogs(messageList: StringIterator?) = Unit
            override fun writeStatus(message: StatusMessage?) = Unit
            override fun writeGroups(groups: OutboundGroupIterator?) {
                if (groups == null) {
                    result.complete(emptyMap())
                    return
                }
                val map = LinkedHashMap<String, String>()
                while (groups.hasNext()) {
                    val g = groups.next() ?: continue
                    val tag = g.tag ?: continue
                    val selected = g.selected ?: continue
                    if (g.selectable && tag.isNotEmpty() && selected.isNotEmpty()) {
                        map[tag] = selected
                    }
                }
                result.complete(map)
            }
            override fun initializeClashMode(modeList: StringIterator?, currentMode: String?) = Unit
            override fun updateClashMode(newMode: String?) = Unit
            override fun writeConnections(message: Connections?) = Unit
        }
        val options = CommandClientOptions().apply {
            command = Libbox.CommandGroup
            statusInterval = 1_000_000_000L
        }
        val client = Libbox.newCommandClient(handler, options) ?: return emptyMap()
        return try {
            client.connect()
            result.await()
        } catch (_: Throwable) {
            emptyMap()
        } finally {
            runCatching { client.disconnect() }
        }
    }

    private suspend fun stopHelperProcessLocked() {
        val pidFile = helperPidFile()
        val safePid = pidFile.absolutePath
        if (HotspotInterfaceMatcher.isSafeAbsolutePath(safePid) && pidFile.exists()) {
            val stopCmd = """
                if [ -f '$safePid' ]; then
                  HPID=${'$'}(cat '$safePid' 2>/dev/null | tr -cd '0-9')
                  if [ -n "${'$'}HPID" ] && kill -0 "${'$'}HPID" 2>/dev/null; then
                    kill -TERM "${'$'}HPID" 2>/dev/null || true
                    i=0
                    while kill -0 "${'$'}HPID" 2>/dev/null && [ ${'$'}i -lt 10 ]; do
                      sleep 0.1
                      i=${'$'}((i+1))
                    done
                    if kill -0 "${'$'}HPID" 2>/dev/null; then
                      kill -KILL "${'$'}HPID" 2>/dev/null || true
                    fi
                  fi
                  rm -f '$safePid'
                fi
            """.trimIndent()
            shell.exec(stopCmd, 5_000L)
        }
        lastHelperPid = null
        lastApiPort = 0
        lastApiSecret = ""
    }

    private suspend fun isPidAlive(pid: Int): Boolean {
        if (pid <= 1) return false
        val res = shell.exec("kill -0 $pid 2>/dev/null", 2_000L)
        return res.isSuccess
    }

    private fun rotateHelperLogIfNeeded(logFile: File) {
        if (logFile.exists() && logFile.length() > 512L * 1024L) {
            val tail = runCatching {
                val all = logFile.readText(Charsets.UTF_8)
                if (all.length > 64_000) all.takeLast(64_000) else all
            }.getOrDefault("")
            runCatching { logFile.writeText(tail, Charsets.UTF_8) }
        }
    }

    private fun cleanHelperLog(raw: String): String {
        val stripped = raw.replace(Regex("\u001B\\[[0-9;]*[A-Za-z]"), "").trim()
        return if (stripped.length > 600) stripped.takeLast(600) else stripped
    }

    private suspend fun readHelperLogTailViaRoot(): String {
        val f = helperLogFile()
        val safeLog = f.absolutePath
        if (HotspotInterfaceMatcher.isSafeAbsolutePath(safeLog)) {
            val res = shell.exec("tail -n 20 '$safeLog' 2>/dev/null || cat '$safeLog' 2>/dev/null || true", 3_000L)
            val txt = cleanHelperLog(res.stdout)
            if (txt.isNotEmpty()) return txt
        }
        return readHelperLogTail()
    }

    private fun readHelperLogTail(): String = runCatching {
        val f = helperLogFile()
        if (!f.exists()) return@runCatching "no helper log"
        cleanHelperLog(f.readText(Charsets.UTF_8)).ifEmpty { "helper log empty" }
    }.getOrDefault("unable to read helper log")

    private suspend fun runCleanupFileLocked(logger: (String) -> Unit) {
        val file = cleanupScriptFile()
        if (file.exists()) {
            val res = shell.exec("sh '${file.absolutePath}'", 10_000L)
            if (!res.isSuccess) {
                logger("(hotspot) cleanup warning: exit=${res.exitCode} ${res.stderr}")
            }
            runCatching { file.delete() }
        }
        stopHelperProcessLocked()
        lastAppliedIface = ""
        lastAppliedTun = ""
        lastAppliedUpstream = ""
        lastAppliedIptBin = ""
        lastAppliedIp6tBin = ""
        lastSysctlSnapshot = null
        lastTetherOffloadBackup = null
        lastHelperPid = null
        lastApiPort = 0
        lastApiSecret = ""
    }

    private suspend fun captureSysctlSnapshot(
        hotspotIface: String,
        tunIface: String,
        includeHighBdp: Boolean,
    ): HotspotFirewallBuilder.SysctlSnapshot {
        val cmd = buildString {
            appendLine("echo \"ip_forward=\$(sysctl -n net.ipv4.ip_forward 2>/dev/null || true)\"")
            appendLine("echo \"rp_all=\$(sysctl -n net.ipv4.conf.all.rp_filter 2>/dev/null || true)\"")
            appendLine("echo \"rp_hs=\$(sysctl -n net.ipv4.conf.$hotspotIface.rp_filter 2>/dev/null || true)\"")
            if (tunIface.isNotEmpty() && HotspotInterfaceMatcher.isValidIfaceName(tunIface)) {
                appendLine("echo \"rp_tun=\$(sysctl -n net.ipv4.conf.$tunIface.rp_filter 2>/dev/null || true)\"")
            }
            if (includeHighBdp) {
                appendLine("echo \"rmem=\$(sysctl -n net.core.rmem_max 2>/dev/null || true)\"")
                appendLine("echo \"wmem=\$(sysctl -n net.core.wmem_max 2>/dev/null || true)\"")
                appendLine("echo \"tcp_rmem=\$(sysctl -n net.ipv4.tcp_rmem 2>/dev/null || true)\"")
                appendLine("echo \"tcp_wmem=\$(sysctl -n net.ipv4.tcp_wmem 2>/dev/null || true)\"")
                appendLine("echo \"backlog=\$(sysctl -n net.core.netdev_max_backlog 2>/dev/null || true)\"")
            }
        }
        val res = shell.exec(cmd, 5_000L)
        val kv = HashMap<String, String>()
        res.stdout.lineSequence().forEach { line ->
            val idx = line.indexOf('=')
            if (idx > 0) {
                val k = line.substring(0, idx).trim()
                val v = line.substring(idx + 1).trim()
                if (v.isNotEmpty()) kv[k] = v
            }
        }
        return HotspotFirewallBuilder.SysctlSnapshot(
            ipForward = kv["ip_forward"],
            rpFilterAll = kv["rp_all"],
            rpFilterHotspot = kv["rp_hs"],
            rpFilterTun = kv["rp_tun"],
            rmemMax = kv["rmem"],
            wmemMax = kv["wmem"],
            tcpRmem = kv["tcp_rmem"],
            tcpWmem = kv["tcp_wmem"],
            netdevMaxBacklog = kv["backlog"],
        )
    }

    private suspend fun captureAndDisableTetherOffload(logger: (String) -> Unit): String? {
        val getRes = shell.exec("settings get global tether_offload_disabled 2>/dev/null || true", 5_000L)
        val prev = getRes.stdout.trim().ifEmpty { "null" }
        val setRes = shell.exec("settings put global tether_offload_disabled 1", 5_000L)
        if (!setRes.isSuccess) {
            logger("(hotspot) unable to disable tether_offload_disabled: ${setRes.stderr}")
            return null
        }
        return prev
    }

    private suspend fun detectBandHintViaRoot(ifaceName: String): HotspotBandHint {
        if (!HotspotInterfaceMatcher.isValidIfaceName(ifaceName)) return HotspotBandHint.UNKNOWN
        val res = shell.exec("iw dev '$ifaceName' info 2>/dev/null | grep -i 'channel ' | head -n 1 || true", 4_000L)
        val line = res.stdout.trim()
        if (line.isEmpty()) return HotspotBandHint.UNKNOWN
        val freqMatch = Regex("\\((\\d{4})\\s*MHz\\)").find(line)
        val freq = freqMatch?.groupValues?.get(1)?.toIntOrNull() ?: return HotspotBandHint.UNKNOWN
        return when {
            freq in 2400..2500 -> HotspotBandHint.BAND_2_4GHZ
            freq in 5000..5900 -> HotspotBandHint.BAND_5GHZ
            freq >= 5925 -> HotspotBandHint.BAND_6GHZ
            else -> HotspotBandHint.UNKNOWN
        }
    }

    private suspend fun countConnectedClients(ifaceName: String, useRoot: Boolean = false): Int {
        if (!HotspotInterfaceMatcher.isValidIfaceName(ifaceName)) return 0
        if (useRoot) {
            val res = shell.exec(
                "ip neigh show dev '$ifaceName' 2>/dev/null | grep -cE 'REACHABLE|STALE|DELAY|PROBE' || true",
                3_000L,
            )
            val parsed = res.stdout.trim().toIntOrNull()
            if (parsed != null) return parsed
        }
        return countConnectedClientsFromProc(ifaceName)
    }

    private fun countConnectedClientsFromProc(ifaceName: String): Int = runCatching {
        val arp = File("/proc/net/arp")
        if (!arp.canRead()) return@runCatching 0
        var count = 0
        arp.readLines().drop(1).forEach { line ->
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size >= 6) {
                val flags = parts[2]
                val dev = parts[5]
                if (dev == ifaceName && flags != "0x0") {
                    count++
                }
            }
        }
        count
    }.getOrDefault(0)

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        runCatching {
            if (wakeLock == null) {
                wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "singbox:hotspot_share")
                    ?.apply { setReferenceCounted(false) }
            }
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire()
            }
        }
        runCatching {
            if (wifiLock == null) {
                @Suppress("DEPRECATION")
                wifiLock = wifiManager?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "singbox:hotspot_wifi")
                    ?.apply { setReferenceCounted(false) }
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        runCatching {
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
    }

    private fun writeScriptFile(file: File, content: String) {
        file.parentFile?.mkdirs()
        file.writeText(content, Charsets.UTF_8)
        file.setReadable(true, true)
        file.setExecutable(true, true)
    }
}
