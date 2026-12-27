package com.zsheep.box.hotspot

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.PowerManager
import com.zsheep.box.data.prefs.SharedPreferencesStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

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
            cleanupScriptReady = cleanupScriptFile().exists(),
        ),
    )
    val state: StateFlow<HotspotRuntimeState> = _state.asStateFlow()

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private var lastAppliedIface: String = ""
    private var lastAppliedTun: String = ""
    private var lastAppliedIptBin: String = ""
    private var lastAppliedIp6tBin: String = ""
    private var lastSysctlSnapshot: HotspotFirewallBuilder.SysctlSnapshot? = null
    private var lastTetherOffloadBackup: String? = null

    fun cleanupScriptFile(): File = File(appContext.filesDir, "hotspot_cleanup.sh")
    private fun applyScriptFile(): File = File(appContext.filesDir, "hotspot_apply.sh")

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

    fun discoverVpnTunInterface(): String? = runCatching {
        // 1. Prefer ConnectivityManager VPN network LinkProperties
        val fromCm = connectivityManager.allNetworks.firstNotNullOfOrNull { network ->
            val caps = connectivityManager.getNetworkCapabilities(network) ?: return@firstNotNullOfOrNull null
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@firstNotNullOfOrNull null
            val name = connectivityManager.getLinkProperties(network)?.interfaceName
            name?.takeIf { it.startsWith("tun") && HotspotInterfaceMatcher.isValidIfaceName(it) }
        }
        if (fromCm != null) return@runCatching fromCm

        // 2. Fallback to active tun* interface from NetworkInterface list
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
            shell.probeCapabilities(forceRefresh = probeRoot)
        } else {
            null
        }

        val current = _state.value
        val ifaceName = chosen?.name.orEmpty()
        val ifaceIp = chosen?.ipv4.orEmpty()
        val clients = if (ifaceName.isNotEmpty()) countConnectedClients(ifaceName, useRoot = caps?.rootAvailable == true) else 0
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

        val lanEndpoint = if (config.enabled && config.mode == HotspotShareMode.LAN_PROXY) {
            val ip = ifaceIp.ifEmpty { "0.0.0.0" }
            "$ip:${config.lanProxyPort}"
        } else {
            null
        }

        val updated = current.copy(
            enabled = config.enabled,
            configuredMode = config.mode,
            effectiveMode = when {
                !config.enabled || config.mode == HotspotShareMode.OFF -> HotspotShareMode.OFF
                current.isActive -> current.effectiveMode
                else -> config.mode
            },
            rootAvailable = caps?.rootAvailable ?: current.rootAvailable,
            hasXtRedirect = caps?.hasXtRedirect ?: current.hasXtRedirect,
            hasIp6Tables = caps?.hasIp6Tables ?: current.hasIp6Tables,
            iptablesBinary = caps?.iptablesBinary ?: current.iptablesBinary,
            activeInterface = ifaceName.ifEmpty { current.activeInterface },
            activeInterfaceIp = ifaceIp,
            vpnTunInterface = tunName,
            detectedInterfaces = detected,
            connectedClients = clients,
            bandHint = band,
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
        logger: (String) -> Unit = {},
    ): HotspotRuntimeState = opMutex.withLock {
        val config = currentConfig()
        val upstream = findUpstreamInterface()
        val detected = discoverDownstreamInterfaces(upstream)
        val chosen = HotspotInterfaceMatcher.selectBestInterface(detected, config.manualInterface, upstream)
        val tunName = discoverVpnTunInterface().orEmpty()

        // Always clean up any stale previous rules first (only if cleanup script exists)
        if (cleanupScriptFile().exists()) {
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
                vpnTunInterface = tunName,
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
                vpnTunInterface = tunName,
                detectedInterfaces = detected,
                cleanupScriptReady = cleanupScriptFile().exists(),
            )
            logger("(hotspot) SYSTEM_COMPAT active (zeroRoute=${config.systemCompatZeroRoute})")
            _state.value = s
            return@withLock s
        }

        // Root modes: ROOT_HYBRID_DIRECT or ROOT_TUN_FORWARD
        val caps = shell.probeCapabilities(forceRefresh = true)
        if (!caps.rootAvailable) {
            val reason = "Root unavailable: ${caps.detail}"
            logger("(hotspot) $reason")
            releaseLocks()
            val s = HotspotRuntimeState(
                enabled = true,
                configuredMode = config.mode,
                effectiveMode = HotspotShareMode.OFF,
                isActive = false,
                rootAvailable = false,
                hasXtRedirect = false,
                hasIp6Tables = false,
                detectedInterfaces = detected,
                activeInterface = chosen?.name.orEmpty(),
                activeInterfaceIp = chosen?.ipv4.orEmpty(),
                vpnTunInterface = tunName,
                fallbackReason = reason,
                lastError = reason,
                cleanupScriptReady = cleanupScriptFile().exists(),
            )
            _state.value = s
            return@withLock s
        }

        if (caps.iptablesBinary.isEmpty()) {
            val reason = "iptables binary not found in root PATH."
            logger("(hotspot) $reason")
            releaseLocks()
            val s = _state.value.copy(
                enabled = true,
                configuredMode = config.mode,
                effectiveMode = HotspotShareMode.OFF,
                isActive = false,
                rootAvailable = true,
                hasXtRedirect = caps.hasXtRedirect,
                hasIp6Tables = caps.hasIp6Tables,
                detectedInterfaces = detected,
                lastError = reason,
                fallbackReason = reason,
            )
            _state.value = s
            return@withLock s
        }

        if (chosen == null || !HotspotInterfaceMatcher.isValidIfaceName(chosen.name)) {
            val reason = "No hotspot/tether downstream interface detected. Turn on Wi-Fi Hotspot or USB Tethering first, or pick an interface manually."
            logger("(hotspot) $reason")
            val s = HotspotRuntimeState(
                enabled = true,
                configuredMode = config.mode,
                effectiveMode = HotspotShareMode.OFF,
                isActive = false,
                rootAvailable = true,
                hasXtRedirect = caps.hasXtRedirect,
                hasIp6Tables = caps.hasIp6Tables,
                iptablesBinary = caps.iptablesBinary,
                detectedInterfaces = detected,
                vpnTunInterface = tunName,
                lastError = reason,
                cleanupScriptReady = cleanupScriptFile().exists(),
            )
            _state.value = s
            return@withLock s
        }

        var effectiveMode = config.mode
        var fallbackReason: String? = null
        if (effectiveMode == HotspotShareMode.ROOT_HYBRID_DIRECT && !caps.hasXtRedirect) {
            effectiveMode = HotspotShareMode.ROOT_TUN_FORWARD
            fallbackReason = "Kernel lacks xt_REDIRECT; automatically fell back to ROOT_TUN_FORWARD."
            logger("(hotspot) $fallbackReason")
        }

        if (effectiveMode == HotspotShareMode.ROOT_TUN_FORWARD && tunName.isEmpty()) {
            val reason = "VPN tun interface not found for ROOT_TUN_FORWARD."
            logger("(hotspot) $reason")
            val s = HotspotRuntimeState(
                enabled = true,
                configuredMode = config.mode,
                effectiveMode = HotspotShareMode.OFF,
                isActive = false,
                rootAvailable = true,
                hasXtRedirect = caps.hasXtRedirect,
                hasIp6Tables = caps.hasIp6Tables,
                iptablesBinary = caps.iptablesBinary,
                detectedInterfaces = detected,
                activeInterface = chosen.name,
                activeInterfaceIp = chosen.ipv4.orEmpty(),
                lastError = reason,
            )
            _state.value = s
            return@withLock s
        }

        if (tunName.isEmpty() && effectiveMode == HotspotShareMode.ROOT_HYBRID_DIRECT) {
            fallbackReason = listOfNotNull(
                fallbackReason,
                "VPN tun interface not yet detected; TCP & DNS direct redirect is active, UDP forwarding pending.",
            ).joinToString(" ")
        }

        // Snapshot sysctl + tether_offload_disabled BEFORE modifying anything
        val snapshot = captureSysctlSnapshot(chosen.name, tunName, config.enableSysctlTuning)
        val prevOffload = if (config.disableTetherOffload) {
            captureAndDisableTetherOffload(logger)
        } else {
            null
        }

        lastAppliedIface = chosen.name
        lastAppliedTun = tunName
        lastAppliedIptBin = caps.iptablesBinary
        lastAppliedIp6tBin = caps.ip6tablesBinary
        lastSysctlSnapshot = snapshot
        lastTetherOffloadBackup = prevOffload

        // Persist cleanup script BEFORE applying rules so even a crash can be reversed cleanly
        val cleanupScript = HotspotFirewallBuilder.buildCleanupScript(
            iptablesBin = caps.iptablesBinary,
            ip6tablesBin = caps.ip6tablesBinary,
            hotspotIface = chosen.name,
            tunIface = tunName,
            sysctlSnapshot = snapshot,
            previousTetherOffload = prevOffload,
        )
        writeScriptFile(cleanupScriptFile(), cleanupScript)

        val applyScript = HotspotFirewallBuilder.buildApplyScript(
            mode = effectiveMode,
            iptablesBin = caps.iptablesBinary,
            ip6tablesBin = caps.ip6tablesBinary,
            hotspotIface = chosen.name,
            tunIface = tunName,
            redirPort = config.redirPort,
            dnsPort = config.dnsPort,
            hijackDns = config.hijackDns,
            blockIpv6 = config.blockIpv6 && caps.hasIp6Tables,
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
                rootAvailable = true,
                hasXtRedirect = caps.hasXtRedirect,
                hasIp6Tables = caps.hasIp6Tables,
                iptablesBinary = caps.iptablesBinary,
                detectedInterfaces = detected,
                activeInterface = chosen.name,
                activeInterfaceIp = chosen.ipv4.orEmpty(),
                vpnTunInterface = tunName,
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
        logger("(hotspot) active mode=$effectiveMode iface=${chosen.name} tun=${tunName.ifEmpty { "-" }} clients=$clients")

        val s = HotspotRuntimeState(
            enabled = true,
            configuredMode = config.mode,
            effectiveMode = effectiveMode,
            isActive = true,
            rootAvailable = true,
            hasXtRedirect = caps.hasXtRedirect,
            hasIp6Tables = caps.hasIp6Tables,
            iptablesBinary = caps.iptablesBinary,
            activeInterface = chosen.name,
            activeInterfaceIp = chosen.ipv4.orEmpty(),
            vpnTunInterface = tunName,
            detectedInterfaces = detected,
            connectedClients = clients,
            bandHint = band,
            fallbackReason = fallbackReason,
            lastError = null,
            cleanupScriptReady = cleanupScriptFile().exists(),
        )
        _state.value = s
        s
    }

    suspend fun stopAndCleanup(logger: (String) -> Unit = {}) = opMutex.withLock {
        runCleanupFileLocked(logger)
        releaseLocks()
        val config = currentConfig()
        _state.value = _state.value.copy(
            enabled = config.enabled,
            configuredMode = config.mode,
            effectiveMode = HotspotShareMode.OFF,
            isActive = false,
            lastError = null,
            cleanupScriptReady = cleanupScriptFile().exists(),
        )
    }

    /**
     * Synchronous best-effort cleanup for Service.onDestroy() so iptables/ip rule never linger.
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
        shell.close()
    }

    suspend fun forceCleanupResiduals(logger: (String) -> Unit = {}): String = opMutex.withLock {
        val caps = shell.probeCapabilities(forceRefresh = true)
        if (!caps.rootAvailable) {
            releaseLocks()
            return@withLock "Root unavailable; nothing to clean."
        }
        val file = cleanupScriptFile()
        val msg = if (file.exists()) {
            runCleanupFileLocked(logger)
            "Cleanup script executed."
        } else {
            val generic = HotspotFirewallBuilder.buildCleanupScript(
                iptablesBin = caps.iptablesBinary,
                ip6tablesBin = caps.ip6tablesBinary,
                hotspotIface = lastAppliedIface,
                tunIface = lastAppliedTun,
                sysctlSnapshot = lastSysctlSnapshot,
                previousTetherOffload = lastTetherOffloadBackup,
            )
            writeScriptFile(file, generic)
            val res = shell.exec("sh '${file.absolutePath}'", 10_000L)
            file.delete()
            if (res.isSuccess) "Residual hotspot rules swept." else "Cleanup finished with exit=${res.exitCode}: ${res.stderr}"
        }
        releaseLocks()
        _state.value = _state.value.copy(
            isActive = false,
            effectiveMode = HotspotShareMode.OFF,
            lastError = null,
            cleanupScriptReady = cleanupScriptFile().exists(),
        )
        msg
    }

    private suspend fun runCleanupFileLocked(logger: (String) -> Unit) {
        val file = cleanupScriptFile()
        if (file.exists()) {
            val res = shell.exec("sh '${file.absolutePath}'", 10_000L)
            if (!res.isSuccess) {
                logger("(hotspot) cleanup warning: exit=${res.exitCode} ${res.stderr}")
            }
            runCatching { file.delete() }
        }
        lastAppliedIface = ""
        lastAppliedTun = ""
        lastAppliedIptBin = ""
        lastAppliedIp6tBin = ""
        lastSysctlSnapshot = null
        lastTetherOffloadBackup = null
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
