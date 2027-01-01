package com.zsheep.box.hotspot

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.os.Process
import com.zsheep.box.BoxApplication
import com.zsheep.box.data.prefs.PerAppProxyMode
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.subnet.PhysicalNetworkSelector
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.NetworkInterface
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
    private var singleCoreActive: Boolean = false
    @Volatile
    private var lastApiPort: Int = 0
    @Volatile
    private var lastApiHost: String = "127.0.0.1"
    @Volatile
    private var lastApiAddress: String = ""
    @Volatile
    private var lastApiSecret: String = ""
    @Volatile
    private var lastApiUsesRandomSecret: Boolean = false
    @Volatile
    private var lastHelperStartError: String? = null
    @Volatile
    private var lastLogger: ((String) -> Unit)? = null

    fun cleanupScriptFile(): File = File(appContext.filesDir, "hotspot_cleanup.sh")
    private fun applyScriptFile(): File = File(appContext.filesDir, "hotspot_apply.sh")
    private fun helperDir(): File = File(appContext.filesDir, "hotspot_helper").apply { mkdirs() }
    private fun libboxWorkingDir(): File = File(appContext.filesDir, "working").apply { mkdirs() }
    private fun helperConfigFile(): File = File(helperDir(), "hotspot_root_config.json")
    private fun helperPidFile(): File = File(appContext.filesDir, "hotspot_root.pid")
    fun helperLogFile(): File = File(appContext.filesDir, "hotspot_root.log")
    private fun helperCacheDbFile(): File = File(helperDir(), "hotspot_cache.db")
    fun helperBinaryFile(): File = File(appContext.applicationInfo.nativeLibraryDir, "libsingbox_root.so")

    fun isSingleCoreActive(): Boolean = singleCoreActive

    fun currentRandomApiSecret(): String? =
        if (lastApiUsesRandomSecret) lastApiSecret.takeIf { it.isNotEmpty() } else null

    fun lastStartError(): String? = lastHelperStartError?.takeIf { it.isNotBlank() }

    fun truncateHelperLog() {
        runCatching {
            val f = helperLogFile()
            if (f.exists()) f.writeText("", Charsets.UTF_8)
        }
    }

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

    fun findUpstreamInterface(bestUnderlyingNetwork: Network? = null): String? = runCatching {
        PhysicalNetworkSelector.findAuthoritativeInterfaceName(
            cm = connectivityManager,
            bestUnderlyingNetwork = bestUnderlyingNetwork,
        )
    }.getOrNull()

    fun findUpstreamDnsServer(
        preferredIface: String? = null,
        bestUnderlyingNetwork: Network? = null,
    ): String = runCatching {
        PhysicalNetworkSelector.findAuthoritativeDnsServer(
            cm = connectivityManager,
            preferredIface = preferredIface,
            bestUnderlyingNetwork = bestUnderlyingNetwork,
            fallback = "223.5.5.5",
        )
    }.getOrDefault("223.5.5.5")

    fun discoverVpnTunInterface(): String? = runCatching {
        val fromCm = connectivityManager.allNetworks.firstNotNullOfOrNull { network ->
            val caps = connectivityManager.getNetworkCapabilities(network) ?: return@firstNotNullOfOrNull null
            if (!caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) return@firstNotNullOfOrNull null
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

    private suspend fun waitForVpnTunInterface(timeoutMs: Long = 2_000L): String {
        discoverVpnTunInterface()?.let { return it }
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            delay(100L)
            discoverVpnTunInterface()?.let { return it }
        }
        return ""
    }

    /**
     * Resolves the effective hotspot mode BEFORE commandServer.startOrReloadService() so we never bind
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
            helperApiPort = if (helperAlive && lastApiPort > 0) lastApiPort else config.helperApiPort,
            helperApiAddress = if (helperAlive) lastApiAddress else "",
            helperApiUsesRandomSecret = helperAlive && lastApiUsesRandomSecret,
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
        val tunName = if (config.mode == HotspotShareMode.ROOT_HYBRID_DIRECT || config.mode == HotspotShareMode.ROOT_TUN_FORWARD) {
            waitForVpnTunInterface()
        } else {
            discoverVpnTunInterface().orEmpty()
        }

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

        // Root modes: reuse probe just performed by resolveEffectiveModeForStart() when available
        // to avoid a duplicate 1-3s su probe on every connect.
        val caps = shell.probeCapabilities(
            forceRefresh = preResolvedDecision == null,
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

        // Single-core ROOT_DIRECT_TPROXY is started via startSingleCore() instead of applyAfterTunnelStarted().
        if (effectiveMode == HotspotShareMode.ROOT_DIRECT_TPROXY) {
            releaseLocks()
            val msg = "ROOT_DIRECT_TPROXY must run in single-core mode."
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
                activeInterface = chosen.name,
                activeInterfaceIp = chosen.ipv4.orEmpty(),
                upstreamInterface = upstream.orEmpty(),
                vpnTunInterface = tunName,
                helperApiPort = config.helperApiPort,
                detectedInterfaces = detected,
                admission = adm,
                fallbackChain = fallbackChain,
                fallbackReason = fallbackReason,
                lastError = msg,
                cleanupScriptReady = cleanupScriptFile().exists(),
            )
            _state.value = s
            return@withLock s
        }

        if (effectiveMode == HotspotShareMode.ROOT_HYBRID_DIRECT && tunName.isEmpty()) {
            logger("(hotspot) warning: VPN tun interface not ready; UDP forwarding skipped (TCP/DNS REDIRECT still active)")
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
            hasXtConntrack = adm.hasXtConntrack,
            hasIp6Reject = adm.hasIp6Reject,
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
                "tun=${tunName.ifEmpty { "-" }} clients=$clients",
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
            helperApiPort = config.helperApiPort,
            detectedInterfaces = detected,
            connectedClients = clients,
            bandHint = band,
            admission = adm,
            fallbackChain = fallbackChain,
            fallbackReason = fallbackReason,
            cleanupScriptReady = cleanupScriptFile().exists(),
        )
        _state.value = s
        s
    }

    /**
     * Starts ROOT_DIRECT_TPROXY in strict single-core mode (Scheme 2): one libsingbox_root.so
     * process handles both local device traffic (via iptables OUTPUT REDIRECT/MARK -> lo TPROXY)
     * and hotspot traffic (via PREROUTING REDIRECT/TPROXY/DNS), with no `tun` interface.
     * No libbox service or Android VpnService tunnel is started.
     * Throws IllegalStateException with details if prerequisites or startup fail.
     */
    suspend fun startSingleCore(
        baseKernelJSON: String,
        bestUnderlyingNetwork: Network? = null,
        logger: (String) -> Unit = {},
    ): HotspotRuntimeState = opMutex.withLock {
        lastLogger = logger
        val config = currentConfig()
        val upstream = findUpstreamInterface(bestUnderlyingNetwork)
        val detected = discoverDownstreamInterfaces(upstream)
        val chosen = HotspotInterfaceMatcher.selectBestInterface(detected, config.manualInterface, upstream)

        if (cleanupScriptFile().exists() || helperPidFile().exists()) {
            runCleanupFileLocked(logger)
        }

        val caps = shell.probeCapabilities(
            forceRefresh = true,
            helperBinaryPath = helperBinaryFile().absolutePath,
            hotspotIface = chosen?.name.orEmpty(),
            tproxyPort = config.tproxyPort,
            redirPort = config.redirPort,
        )
        val adm = caps.admission
        val missing = adm.missingTProxyItems(
            tproxyTcpEnabled = config.tproxyTcpEnabled,
            hijackDns = config.hijackDns,
            hasHotspotIface = chosen != null && HotspotInterfaceMatcher.isValidIfaceName(chosen.name),
            hasUpstreamIface = !upstream.isNullOrEmpty() && HotspotInterfaceMatcher.isValidIfaceName(upstream),
            vpnActive = true,
        )

        if (missing.isNotEmpty() || chosen == null) {
            releaseLocks()
            val errMsg = "ROOT_DIRECT_TPROXY single-core missing: ${missing.joinToString(", ")}"
            logger("(single-core) $errMsg")
            lastHelperStartError = errMsg
            _state.value = HotspotRuntimeState(
                enabled = true,
                configuredMode = HotspotShareMode.ROOT_DIRECT_TPROXY,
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
                helperApiPort = config.helperApiPort,
                detectedInterfaces = detected,
                admission = adm,
                fallbackChain = listOf("ROOT_DIRECT_TPROXY", "SINGLE_CORE_MISSING_PREREQ"),
                lastError = errMsg,
                cleanupScriptReady = cleanupScriptFile().exists(),
            )
            throw IllegalStateException(errMsg)
        }

        val hotspotSubnet = chosen.ipv4
            ?.let { HotspotInterfaceMatcher.toNetworkCidr(it, chosen.prefixLength) }
            .orEmpty()
        val snapshot = captureSysctlSnapshot(chosen.name, "", config.enableSysctlTuning)
        val prevOffload = if (config.disableTetherOffload) {
            captureAndDisableTetherOffload(logger)
        } else {
            null
        }

        lastAppliedIface = chosen.name
        lastAppliedTun = ""
        lastAppliedUpstream = upstream.orEmpty()
        lastAppliedIptBin = adm.iptablesBinary
        lastAppliedIp6tBin = adm.ip6tablesBinary
        lastSysctlSnapshot = snapshot
        lastTetherOffloadBackup = prevOffload

        val cleanupScript = HotspotFirewallBuilder.buildCleanupScript(
            iptablesBin = adm.iptablesBinary,
            ip6tablesBin = adm.ip6tablesBinary,
            hotspotIface = chosen.name,
            tunIface = "",
            sysctlSnapshot = snapshot,
            previousTetherOffload = prevOffload,
            pidFilePath = helperPidFile().absolutePath,
        )
        writeScriptFile(cleanupScriptFile(), cleanupScript)

        val startedPid = startSingleCoreProcessLocked(
            baseKernelJSON = baseKernelJSON,
            config = config,
            upstreamInterface = upstream,
            bestUnderlyingNetwork = bestUnderlyingNetwork,
            logger = logger,
        )
        if (startedPid == null) {
            val helperErr = lastHelperStartError?.takeIf { it.isNotBlank() } ?: readHelperLogTail()
            runCleanupFileLocked(logger)
            releaseLocks()
            _state.value = HotspotRuntimeState(
                enabled = true,
                configuredMode = HotspotShareMode.ROOT_DIRECT_TPROXY,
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
                helperApiPort = config.helperApiPort,
                detectedInterfaces = detected,
                admission = adm,
                fallbackChain = listOf("ROOT_DIRECT_TPROXY", "SINGLE_CORE_START_FAILED"),
                lastError = helperErr,
                cleanupScriptReady = cleanupScriptFile().exists(),
            )
            throw IllegalStateException("Root single-core failed to start: $helperErr")
        }

        val selfUid = Process.myUid()
        val (perAppMode, perAppUids) = resolveLocalPerAppFilter(selfUid)
        if (perAppMode != LocalPerAppMode.DISABLED && !adm.hasXtOwner) {
            logger("(single-core) warning: xt_owner unavailable; per-app proxy filter ($perAppMode) will be skipped")
        }
        if (config.blockIpv6 && adm.hasIp6Tables && !adm.hasIp6Reject) {
            logger("(single-core) info: ip6tables REJECT unavailable; falling back to DROP for local IPv6 block")
        }

        val applyScript = HotspotFirewallBuilder.buildApplyScript(
            mode = HotspotShareMode.ROOT_DIRECT_TPROXY,
            iptablesBin = adm.iptablesBinary,
            ip6tablesBin = adm.ip6tablesBinary,
            hotspotIface = chosen.name,
            tunIface = "",
            hotspotSubnet = hotspotSubnet,
            redirPort = config.redirPort,
            tproxyPort = config.tproxyPort,
            dnsPort = config.dnsPort,
            tproxyTcpEnabled = config.tproxyTcpEnabled,
            hijackDns = config.hijackDns,
            blockIpv6 = config.blockIpv6 && adm.hasIp6Tables,
            enableSysctlTuning = config.enableSysctlTuning,
            enableLocalOutputProxy = true,
            hasXtOwner = adm.hasXtOwner,
            hasIp6XtOwner = adm.hasIp6XtOwner,
            hasIp6Reject = adm.hasIp6Reject,
            selfUid = selfUid,
            perAppMode = perAppMode,
            perAppUids = perAppUids,
        )
        val applyFile = applyScriptFile()
        writeScriptFile(applyFile, applyScript)

        val res = shell.exec("sh '${applyFile.absolutePath}'", 12_000L)
        if (!res.isSuccess || !res.stdout.contains("SB_HS_OK")) {
            val err = res.stderr.ifBlank { res.stdout.ifBlank { "apply script failed (exit=${res.exitCode})" } }
            logger("(single-core) apply failed: $err")
            runCleanupFileLocked(logger)
            releaseLocks()
            _state.value = HotspotRuntimeState(
                enabled = true,
                configuredMode = HotspotShareMode.ROOT_DIRECT_TPROXY,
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
                helperApiPort = config.helperApiPort,
                admission = adm,
                lastError = err,
                cleanupScriptReady = cleanupScriptFile().exists(),
            )
            throw IllegalStateException(err)
        }

        lastHelperPid = startedPid
        singleCoreActive = true
        if (config.keepAwake) acquireLocks() else releaseLocks()
        val band = if (HotspotInterfaceMatcher.isUsbTetherInterface(chosen.name)) {
            HotspotBandHint.ETHERNET_USB
        } else {
            detectBandHintViaRoot(chosen.name)
        }
        val clients = countConnectedClients(chosen.name, useRoot = true)
        logger(
            "(single-core) active mode=ROOT_DIRECT_TPROXY iface=${chosen.name} " +
                "upstream=${upstream.orEmpty().ifEmpty { "-" }} pid=$startedPid " +
                "api=${lastApiAddress.ifEmpty { "127.0.0.1:$lastApiPort" }} " +
                "hasSecret=${lastApiSecret.isNotEmpty()} clients=$clients",
        )

        val s = HotspotRuntimeState(
            enabled = true,
            configuredMode = HotspotShareMode.ROOT_DIRECT_TPROXY,
            effectiveMode = HotspotShareMode.ROOT_DIRECT_TPROXY,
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
            vpnTunInterface = "",
            helperPid = startedPid,
            helperRunning = true,
            helperApiPort = lastApiPort,
            helperApiAddress = lastApiAddress,
            helperApiUsesRandomSecret = lastApiUsesRandomSecret,
            detectedInterfaces = detected,
            connectedClients = clients,
            bandHint = band,
            admission = adm,
            cleanupScriptReady = cleanupScriptFile().exists(),
        )
        _state.value = s
        s
    }

    /**
     * When the phone switches physical upstream (Wi-Fi <-> Cellular or SIM1 <-> SIM2) while
     * single-core ROOT_DIRECT_TPROXY is running, restart libsingbox_root.so with the new
     * `route.default_interface` and DNS while preserving `hotspot_cache.db`, then close stale connections.
     */
    suspend fun onUpstreamNetworkChanged(
        newUpstreamIface: String?,
        baseKernelJSON: String,
        bestUnderlyingNetwork: Network? = null,
        logger: (String) -> Unit = {},
    ) = opMutex.withLock {
        lastLogger = logger
        val current = _state.value
        if (!current.isActive || current.effectiveMode != HotspotShareMode.ROOT_DIRECT_TPROXY || !singleCoreActive) {
            return@withLock
        }
        val validNew = newUpstreamIface?.trim()?.takeIf { HotspotInterfaceMatcher.isValidIfaceName(it) } ?: return@withLock
        if (validNew == lastAppliedUpstream) return@withLock

        val config = currentConfig()
        val newDns = findUpstreamDnsServer(preferredIface = validNew, bestUnderlyingNetwork = bestUnderlyingNetwork)
        logger("(single-core) upstream changed: ${lastAppliedUpstream.ifEmpty { "-" }} -> $validNew (dns=$newDns); reloading")

        // Close stale sockets before tearing down so peers disconnect cleanly.
        runCatching { ClashApiClient.closeAllConnections() }
        stopHelperProcessLocked()
        val newPid = startSingleCoreProcessLocked(
            baseKernelJSON = baseKernelJSON,
            config = config,
            upstreamInterface = validNew,
            bestUnderlyingNetwork = bestUnderlyingNetwork,
            logger = logger,
        )
        if (newPid != null) {
            lastAppliedUpstream = validNew
            lastHelperPid = newPid
            singleCoreActive = true
            runCatching { ClashApiClient.closeAllConnections() }
            _state.value = current.copy(
                upstreamInterface = validNew,
                helperPid = newPid,
                helperRunning = true,
                helperApiPort = lastApiPort,
                helperApiAddress = lastApiAddress,
                helperApiUsesRandomSecret = lastApiUsesRandomSecret,
                lastError = null,
            )
        } else {
            singleCoreActive = false
            _state.value = current.copy(
                upstreamInterface = validNew,
                helperPid = null,
                helperRunning = false,
                helperApiAddress = "",
                helperApiUsesRandomSecret = false,
                lastError = lastHelperStartError ?: "Failed to restart single-core for upstream $validNew.",
            )
        }
    }

    suspend fun stopAndCleanup(logger: (String) -> Unit = {}) = opMutex.withLock {
        lastLogger = null
        singleCoreActive = false
        ClashApiClient.clearActiveEndpoint()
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
            helperApiAddress = "",
            helperApiUsesRandomSecret = false,
            lastError = null,
            cleanupScriptReady = cleanupScriptFile().exists(),
        )
    }

    /**
     * Synchronous best-effort cleanup for Service.onDestroy() so process/iptables/ip rule never linger.
     */
    fun cleanupSynchronously() {
        singleCoreActive = false
        ClashApiClient.clearActiveEndpoint()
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
        lastApiHost = "127.0.0.1"
        lastApiAddress = ""
        lastApiSecret = ""
        lastApiUsesRandomSecret = false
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
        singleCoreActive = false
        ClashApiClient.clearActiveEndpoint()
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

    private fun resolveLocalPerAppFilter(selfUid: Int): Pair<LocalPerAppMode, List<Int>> {
        val mode = when (prefs.getPerAppProxyMode()) {
            PerAppProxyMode.ALLOW_LIST -> LocalPerAppMode.ALLOW_LIST
            PerAppProxyMode.DISALLOW_LIST -> LocalPerAppMode.DISALLOW_LIST
            PerAppProxyMode.DISABLED -> LocalPerAppMode.DISABLED
        }
        if (mode == LocalPerAppMode.DISABLED) {
            return mode to emptyList()
        }
        val pm = appContext.packageManager
        val uids = prefs.getPerAppPackages()
            .mapNotNull { pkg ->
                if (pkg == appContext.packageName) return@mapNotNull null
                runCatching { pm.getApplicationInfo(pkg, 0).uid }.getOrNull()
            }
            .filter { it >= 0 && it != selfUid }
            .distinct()
            .sorted()
        return mode to uids
    }

    private suspend fun startSingleCoreProcessLocked(
        baseKernelJSON: String,
        config: HotspotShareConfig,
        upstreamInterface: String?,
        bestUnderlyingNetwork: Network?,
        logger: (String) -> Unit,
    ): Int? {
        lastHelperStartError = null
        val bin = helperBinaryFile()
        if (!HotspotInterfaceMatcher.isSafeAbsolutePath(bin.absolutePath) || !bin.exists()) {
            val msg = "single-core binary missing at ${bin.absolutePath}"
            lastHelperStartError = msg
            logger("(single-core) $msg")
            return null
        }

        helperDir()
        val workDir = libboxWorkingDir()
        val cfgFile = helperConfigFile()
        val pidFile = helperPidFile()
        val logFile = helperLogFile()
        val cacheDb = helperCacheDbFile()

        rotateHelperLogIfNeeded(logFile)

        val upstreamDns = findUpstreamDnsServer(
            preferredIface = upstreamInterface,
            bestUnderlyingNetwork = bestUnderlyingNetwork,
        )
        val preResolvedApi = HotspotConfigPreprocessor.resolveClashApiConfig(
            rawJSON = baseKernelJSON,
            fallbackApiPort = config.helperApiPort,
        )
        val fallbackSecret = if (preResolvedApi.usesCustomConfig) {
            ""
        } else {
            UUID.randomUUID().toString().replace("-", "")
        }
        val prep = HotspotConfigPreprocessor.prepareConfigForRootHelper(
            rawJSON = baseKernelJSON,
            config = config,
            upstreamInterface = upstreamInterface,
            cacheDbPath = cacheDb.absolutePath,
            apiPort = config.helperApiPort,
            apiSecret = fallbackSecret,
            workingDirPath = workDir.absolutePath,
            localDnsFallback = upstreamDns,
            includeDeviceTun = false,
            enableCacheFile = true,
        )
        for (w in prep.warnings) logger("(single-core) $w")
        cfgFile.writeText(prep.kernelJSON, Charsets.UTF_8)
        cfgFile.setReadable(true, true)

        val safeBin = bin.absolutePath
        val safeCfg = cfgFile.absolutePath
        val safeWork = workDir.absolutePath
        val safeCache = cacheDb.absolutePath
        val safeLog = logFile.absolutePath
        val safePid = pidFile.absolutePath
        if (listOf(safeBin, safeCfg, safeWork, safeCache, safeLog, safePid).any { !HotspotInterfaceMatcher.isSafeAbsolutePath(it) }) {
            val msg = "unsafe single-core path detected"
            lastHelperStartError = msg
            logger("(single-core) $msg")
            return null
        }

        // Preserve hotspot_cache.db across restarts/dual-SIM reloads so selected outbounds & clash_mode persist.
        // Only remove stale PID/lock files and zero-byte corrupt cache DBs.
        val limitMiB = (BoxApplication.recommendedMemoryLimitBytes(appContext) / (1024L * 1024L)).coerceAtLeast(128L)
        val goEnvPrefix = if (prefs.isIgnoreMemoryLimit()) {
            "GOGC=75"
        } else {
            "GOGC=60 GOMEMLIMIT=${limitMiB}MiB"
        }
        val launchCmd = buildString {
            append("if command -v pkill >/dev/null 2>&1; then pkill -KILL -f '/[l]ibsingbox_root\\.so' 2>/dev/null || true; fi; ")
            append("rm -f '$safePid' '${safeCache}.lock'; ")
            append("if [ -f '$safeCache' ] && [ ! -s '$safeCache' ]; then rm -f '$safeCache' '${safeCache}-journal'; fi; ")
            append(": > '$safeLog'; chmod 0644 '$safeLog' 2>/dev/null || true; ")
            append("if command -v nohup >/dev/null 2>&1; then ")
            append("$goEnvPrefix nohup '$safeBin' run -c '$safeCfg' -D '$safeWork' >> '$safeLog' 2>&1 < /dev/null & ")
            append("else ")
            append("$goEnvPrefix '$safeBin' run -c '$safeCfg' -D '$safeWork' >> '$safeLog' 2>&1 < /dev/null & ")
            append("fi; ")
            append("HPID=\$!; echo \$HPID > '$safePid'; echo \$HPID")
        }
        val res = shell.exec(launchCmd, 5_000L)
        val pid = res.stdout.trim().lines().lastOrNull()?.trim()?.toIntOrNull()
        if (pid == null || pid <= 1) {
            val detail = res.stderr.ifBlank { res.stdout }.ifBlank { "exit=${res.exitCode}" }.take(240)
            lastHelperStartError = "launch failed: $detail"
            logger("(single-core) failed to launch: $detail")
            return null
        }

        val resolvedApi = prep.clashApiResolution ?: HotspotConfigPreprocessor.resolveClashApiConfig(
            rawJSON = baseKernelJSON,
            fallbackApiPort = config.helperApiPort,
            fallbackSecret = fallbackSecret,
        )
        val probeHost = resolvedApi.controlHost
        val probePort = resolvedApi.controlPort
        val probeDisplay = ClashApiClient.formatHostHeader(probeHost, probePort)
        var ready = false
        for (attempt in 0 until 25) {
            delay(200L)
            if (!isPidAlive(pid)) {
                val tail = readHelperLogTailViaRoot()
                lastHelperStartError = "exited: $tail"
                logger("(single-core) pid=$pid exited prematurely: $tail")
                return null
            }
            if (ClashApiClient.request(
                    port = probePort,
                    secret = resolvedApi.secret,
                    method = "GET",
                    path = "/version",
                    readBody = false,
                    timeoutMs = 1000,
                    host = probeHost,
                ).ok
            ) {
                ready = true
                break
            }
        }
        if (!ready) {
            val tail = readHelperLogTailViaRoot()
            lastHelperStartError = "timeout waiting $probeDisplay: $tail"
            logger("(single-core) pid=$pid did not respond on $probeDisplay within 5s: $tail")
            stopHelperProcessLocked()
            return null
        }
        lastApiPort = probePort
        lastApiHost = probeHost
        lastApiAddress = resolvedApi.externalController
        lastApiSecret = resolvedApi.secret
        lastApiUsesRandomSecret = resolvedApi.usesRandomSecret
        ClashApiClient.setActiveEndpoint(probePort, resolvedApi.secret, probeHost)
        logger(
            "(single-core) started pid=$pid api=${resolvedApi.externalController} " +
                "hasSecret=${resolvedApi.secret.isNotEmpty()} customApi=${resolvedApi.usesCustomConfig} " +
                "upstream=${upstreamInterface ?: "-"} dns=$upstreamDns",
        )
        return pid
    }

    private suspend fun stopHelperProcessLocked() {
        ClashApiClient.clearActiveEndpoint()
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
        lastApiHost = "127.0.0.1"
        lastApiAddress = ""
        lastApiSecret = ""
        lastApiUsesRandomSecret = false
    }

    private suspend fun isPidAlive(pid: Int): Boolean {
        if (pid <= 1) return false
        val res = shell.exec("kill -0 $pid 2>/dev/null", 2_000L)
        return res.isSuccess
    }

    private fun rotateHelperLogIfNeeded(logFile: File) {
        if (!logFile.exists()) return
        val len = logFile.length()
        if (len <= 512L * 1024L) return
        val tailBytes = 64_000
        val bytes = runCatching {
            RandomAccessFile(logFile, "r").use { raf ->
                val start = (len - tailBytes).coerceAtLeast(0L)
                val toRead = (len - start).toInt().coerceIn(0, tailBytes)
                val buf = ByteArray(toRead)
                raf.seek(start)
                raf.readFully(buf)
                buf
            }
        }.getOrNull() ?: return
        runCatching { logFile.writeBytes(bytes) }
    }

    private val ansiEscapeRegex = Regex("\u001B\\[[0-9;]*[A-Za-z]")

    private fun cleanHelperLog(raw: String): String {
        val stripped = raw.replace(ansiEscapeRegex, "").trim()
        return if (stripped.length > 600) stripped.takeLast(600) else stripped
    }

    private suspend fun readHelperLogTailViaRoot(): String {
        val f = helperLogFile()
        val safeLog = f.absolutePath
        if (HotspotInterfaceMatcher.isSafeAbsolutePath(safeLog)) {
            val res = shell.exec("tail -n 20 '$safeLog' 2>/dev/null || tail -c 16384 '$safeLog' 2>/dev/null || true", 3_000L)
            val txt = cleanHelperLog(res.stdout)
            if (txt.isNotEmpty()) return txt
        }
        return readHelperLogTail()
    }

    private fun readHelperLogTail(): String = runCatching {
        val f = helperLogFile()
        if (!f.exists()) return@runCatching "no helper log"
        val len = f.length()
        if (len <= 0L) return@runCatching "helper log empty"
        val maxBytes = 16 * 1024
        val truncated = len > maxBytes
        val start = if (truncated) len - maxBytes else 0L
        val toRead = (len - start).toInt().coerceIn(0, maxBytes)
        val bytes = RandomAccessFile(f, "r").use { raf ->
            raf.seek(start)
            val buf = ByteArray(toRead)
            raf.readFully(buf)
            buf
        }
        var offset = 0
        if (truncated) {
            while (offset < 3 && offset < bytes.size && (bytes[offset].toInt() and 0xC0) == 0x80) {
                offset++
            }
        }
        val raw = String(bytes, offset, bytes.size - offset, Charsets.UTF_8)
        cleanHelperLog(raw).ifEmpty { "helper log empty" }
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
        lastApiHost = "127.0.0.1"
        lastApiAddress = ""
        lastApiSecret = ""
        lastApiUsesRandomSecret = false
    }

    private suspend fun captureSysctlSnapshot(
        hotspotIface: String,
        tunIface: String,
        includeHighBdp: Boolean,
    ): HotspotFirewallBuilder.SysctlSnapshot {
        val cmd = buildString {
            appendLine("echo \"ip_forward=\$(sysctl -n net.ipv4.ip_forward 2>/dev/null || true)\"")
            appendLine("echo \"rp_all=\$(sysctl -n net.ipv4.conf.all.rp_filter 2>/dev/null || true)\"")
            appendLine("echo \"rp_def=\$(sysctl -n net.ipv4.conf.default.rp_filter 2>/dev/null || true)\"")
            appendLine("echo \"rp_hs=\$(sysctl -n net.ipv4.conf.$hotspotIface.rp_filter 2>/dev/null || true)\"")
            if (tunIface.isNotEmpty() && HotspotInterfaceMatcher.isValidIfaceName(tunIface)) {
                appendLine("echo \"rp_tun=\$(sysctl -n net.ipv4.conf.$tunIface.rp_filter 2>/dev/null || true)\"")
            }
            if (includeHighBdp) {
                appendLine("echo \"rmem=\$(sysctl -n net.core.rmem_max 2>/dev/null || true)\"")
                appendLine("echo \"wmem=\$(sysctl -n net.core.wmem_max 2>/dev/null || true)\"")
                appendLine("echo \"rmem_def=\$(sysctl -n net.core.rmem_default 2>/dev/null || true)\"")
                appendLine("echo \"wmem_def=\$(sysctl -n net.core.wmem_default 2>/dev/null || true)\"")
                appendLine("echo \"udp_rmin=\$(sysctl -n net.ipv4.udp_rmem_min 2>/dev/null || true)\"")
                appendLine("echo \"udp_wmin=\$(sysctl -n net.ipv4.udp_wmem_min 2>/dev/null || true)\"")
                appendLine("echo \"tcp_rmem=\$(sysctl -n net.ipv4.tcp_rmem 2>/dev/null || true)\"")
                appendLine("echo \"tcp_wmem=\$(sysctl -n net.ipv4.tcp_wmem 2>/dev/null || true)\"")
                appendLine("echo \"mtu_probe=\$(sysctl -n net.ipv4.tcp_mtu_probing 2>/dev/null || true)\"")
                appendLine("echo \"slow_start=\$(sysctl -n net.ipv4.tcp_slow_start_after_idle 2>/dev/null || true)\"")
                appendLine("echo \"tfo=\$(sysctl -n net.ipv4.tcp_fastopen 2>/dev/null || true)\"")
                appendLine("echo \"somaxconn=\$(sysctl -n net.core.somaxconn 2>/dev/null || true)\"")
                appendLine("echo \"syn_backlog=\$(sysctl -n net.ipv4.tcp_max_syn_backlog 2>/dev/null || true)\"")
                appendLine("echo \"ct_max=\$(sysctl -n net.netfilter.nf_conntrack_max 2>/dev/null || true)\"")
                appendLine("echo \"qdisc=\$(sysctl -n net.core.default_qdisc 2>/dev/null || true)\"")
                appendLine("echo \"cc=\$(sysctl -n net.ipv4.tcp_congestion_control 2>/dev/null || true)\"")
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
            rpFilterDefault = kv["rp_def"],
            rpFilterHotspot = kv["rp_hs"],
            rpFilterTun = kv["rp_tun"],
            rmemMax = kv["rmem"],
            wmemMax = kv["wmem"],
            rmemDefault = kv["rmem_def"],
            wmemDefault = kv["wmem_def"],
            udpRmemMin = kv["udp_rmin"],
            udpWmemMin = kv["udp_wmin"],
            tcpRmem = kv["tcp_rmem"],
            tcpWmem = kv["tcp_wmem"],
            tcpMtuProbing = kv["mtu_probe"],
            tcpSlowStartAfterIdle = kv["slow_start"],
            tcpFastopen = kv["tfo"],
            somaxconn = kv["somaxconn"],
            tcpMaxSynBacklog = kv["syn_backlog"],
            nfConntrackMax = kv["ct_max"],
            defaultQdisc = kv["qdisc"],
            tcpCongestionControl = kv["cc"],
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
