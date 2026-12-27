package com.zsheep.box.service

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.ProxyInfo
import android.net.VpnService
import android.net.wifi.WifiManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import com.zsheep.box.BoxApplication
import com.zsheep.box.MainActivity
import com.zsheep.box.R
import com.zsheep.box.data.db.ProfileRepository
import com.zsheep.box.data.prefs.PerAppProxyMode
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.subnet.SubnetConfigPreprocessor
import com.zsheep.box.subnet.SubnetPolicyCoordinator
import com.zsheep.box.subnet.SubnetPolicyStore
import io.nekohasekai.libbox.BoxService
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.Collections

class BoxVpnService : VpnService(), PlatformInterface, CommandServerHandler {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()

    private lateinit var prefs: SharedPreferencesStore
    private lateinit var profileRepo: ProfileRepository
    private lateinit var subnetStore: SubnetPolicyStore
    private lateinit var connectivityManager: ConnectivityManager

    private var commandServer: CommandServer? = null
    private var boxService: BoxService? = null
    private var tunPfd: ParcelFileDescriptor? = null
    private var subnetCoordinator: SubnetPolicyCoordinator? = null

    private var defaultNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var interfaceListener: InterfaceUpdateListener? = null
    private var currentActiveProfileId: Long = -1L

    override fun onCreate() {
        super.onCreate()
        BoxApplication.initLibbox(this)
        prefs = SharedPreferencesStore.getInstance(this)
        profileRepo = ProfileRepository(this)
        subnetStore = SubnetPolicyStore.getInstance(this)
        connectivityManager = getSystemService(ConnectivityManager::class.java)
        VpnController.activeService = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                requestStop()
                return START_NOT_STICKY
            }
            ACTION_RELOAD -> {
                serviceScope.launch { reloadService() }
                return START_STICKY
            }
            ACTION_FLUSH_DNS -> {
                flushDnsCache()
                return START_STICKY
            }
            ACTION_START, null -> {
                promoteToForeground()
                serviceScope.launch { startTunnelInternal() }
                return START_STICKY
            }
        }
        return START_STICKY
    }

    override fun onRevoke() {
        requestStop()
        super.onRevoke()
    }

    override fun onDestroy() {
        VpnController.activeService = null
        cleanupSynchronously()
        serviceScope.cancel()
        VpnController.updateStatus(VpnConnectionState.STOPPED)
        requestTileUpdate()
        super.onDestroy()
    }

    fun requestStop() {
        VpnController.updateStatus(VpnConnectionState.STOPPING)
        requestTileUpdate()
        serviceScope.launch {
            lifecycleMutex.withLock {
                stopCoreLocked()
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    suspend fun reloadService() {
        lifecycleMutex.withLock {
            if (VpnController.status.value != VpnConnectionState.STARTED) return
            VpnController.updateStatus(VpnConnectionState.REASSERTING)
            requestTileUpdate()
            try {
                startCoreLocked()
                VpnController.updateStatus(VpnConnectionState.STARTED)
                VpnController.setError(null)
            } catch (t: Throwable) {
                writeServiceError("reload failed: ${t.message}")
                VpnController.setError(t.message ?: "Reload failed")
                stopCoreLocked()
                VpnController.updateStatus(VpnConnectionState.STOPPED)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } finally {
                requestTileUpdate()
            }
        }
    }

    fun resetLog() {
        runCatching { commandServer?.resetLog() }
    }

    fun flushDnsCache() {
        if (boxService == null) return
        runCatching { commandServer?.writeMessage("(dns) flushing DNS cache (reloading service)") }
        serviceScope.launch { reloadService() }
    }

    suspend fun reloadSubnetPolicies(): String {
        val coord = subnetCoordinator ?: return "inactive"
        return coord.reloadAndApply()
    }

    private suspend fun startTunnelInternal() {
        lifecycleMutex.withLock {
            if (boxService != null) {
                VpnController.updateStatus(VpnConnectionState.STARTED)
                requestTileUpdate()
                return
            }
            VpnController.updateStatus(VpnConnectionState.STARTING)
            requestTileUpdate()
            try {
                startCoreLocked()
                VpnController.updateStatus(VpnConnectionState.STARTED)
                VpnController.setError(null)
            } catch (t: Throwable) {
                val msg = t.message ?: t.javaClass.simpleName
                writeServiceError("start failed: $msg")
                VpnController.setError(msg)
                stopCoreLocked()
                VpnController.updateStatus(VpnConnectionState.STOPPED)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            } finally {
                requestTileUpdate()
            }
        }
    }

    private suspend fun startCoreLocked() {
        stopCoreLocked()

        Libbox.clearServiceError()
        rotateStderrLogIfNeeded()
        val stderrFile = VpnController.serviceLogFile(this)
        Libbox.redirectStderr(stderrFile.absolutePath)
        Libbox.setMemoryLimit(!prefs.isIgnoreMemoryLimit())

        val selectedId = prefs.getSelectedProfileId()
        val allProfiles = profileRepo.list()
        val profile = allProfiles.firstOrNull { it.id == selectedId }
            ?: allProfiles.firstOrNull()?.also { prefs.setSelectedProfileId(it.id) }
            ?: throw IllegalStateException("No configuration profile selected.")

        currentActiveProfileId = profile.id
        val rawConfig = profile.readContent()
        val prepResult = SubnetConfigPreprocessor.prepareConfigForKernel(
            rawJSON = rawConfig,
            profileId = profile.id,
            store = subnetStore,
        )

        val server = Libbox.newCommandServer(this, prefs.getMaxLogLines())
            ?: throw IllegalStateException("Failed to initialize libbox command server.")
        commandServer = server
        server.start()

        for (warning in prepResult.warnings) {
            server.writeMessage("(subnet) $warning")
        }
        if (prepResult.injectedTags.isNotEmpty()) {
            server.writeMessage("(subnet) active group(s): ${prepResult.injectedTags.joinToString(", ")}")
        }

        val service = Libbox.newService(prepResult.kernelJSON, this)
            ?: throw IllegalStateException("Failed to create sing-box service.")
        boxService = service
        service.start()
        server.setService(service)

        subnetCoordinator = SubnetPolicyCoordinator(
            context = applicationContext,
            profileId = profile.id,
            debounceMs = 400L,
            logger = { msg -> runCatching { commandServer?.writeMessage(msg) } },
        ).also { it.start() }
    }

    private fun stopCoreLocked() {
        subnetCoordinator?.stop()
        subnetCoordinator = null
        runCatching { commandServer?.setService(null) }
        runCatching { boxService?.close() }
        boxService = null
        runCatching { tunPfd?.close() }
        tunPfd = null
        runCatching { commandServer?.close() }
        commandServer = null
        unregisterDefaultInterfaceCallback()
    }

    private fun cleanupSynchronously() {
        runCatching { subnetCoordinator?.stop() }
        subnetCoordinator = null
        runCatching { commandServer?.setService(null) }
        runCatching { boxService?.close() }
        boxService = null
        runCatching { tunPfd?.close() }
        tunPfd = null
        runCatching { commandServer?.close() }
        commandServer = null
        unregisterDefaultInterfaceCallback()
    }

    private fun rotateStderrLogIfNeeded() {
        val logFile = VpnController.serviceLogFile(this)
        if (logFile.exists() && logFile.length() > 512L * 1024L) {
            val tail = runCatching {
                val all = logFile.readText(Charsets.UTF_8)
                if (all.length > 64_000) all.takeLast(64_000) else all
            }.getOrDefault("")
            runCatching { logFile.writeText(tail, Charsets.UTF_8) }
        }
    }

    private fun promoteToForeground() {
        val notification = buildVpnNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildVpnNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            100,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            101,
            Intent(this, BoxVpnService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, BoxApplication.VPN_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_key)
            .setContentTitle(getString(R.string.vpn_notification_title))
            .setContentText(getString(R.string.vpn_notification_text))
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, getString(R.string.stop), stopIntent)
            .build()
    }

    private fun requestTileUpdate() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            runCatching {
                TileService.requestListeningState(
                    this,
                    ComponentName(this, BoxTileService::class.java),
                )
            }
        }
    }

    // --- PlatformInterface ---

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

    override fun autoDetectInterfaceControl(fd: Int) {
        if (!protect(fd)) {
            throw IllegalStateException("VpnService.protect($fd) returned false")
        }
    }

    override fun openTun(options: TunOptions): Int {
        if (prepare(this) != null) {
            throw IllegalStateException("VPN permission revoked")
        }
        val builder = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(options.mtu)
            .setMetered(false)

        val v4Addrs = options.inet4Address
        while (v4Addrs != null && v4Addrs.hasNext()) {
            val prefix = v4Addrs.next() ?: continue
            builder.addAddress(prefix.address(), prefix.prefix())
        }
        val v6Addrs = options.inet6Address
        while (v6Addrs != null && v6Addrs.hasNext()) {
            val prefix = v6Addrs.next() ?: continue
            builder.addAddress(prefix.address(), prefix.prefix())
        }

        if (options.autoRoute) {
            runCatching { options.dnsServerAddress?.value }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?.let { builder.addDnsServer(it) }

            val excludeDefault = prefs.isExcludeDefaultRoute()
            val useSubRanges = prefs.isAutoRouteUseSubRanges()
            val v4Routes = options.inet4RouteAddress
            val v6Routes = options.inet6RouteAddress
            val hasExplicitV4 = v4Routes != null && v4Routes.hasNext()
            val hasExplicitV6 = v6Routes != null && v6Routes.hasNext()

            if (hasExplicitV4 || hasExplicitV6) {
                var addedSubV4 = false
                var addedSubV6 = false
                while (v4Routes != null && v4Routes.hasNext()) {
                    val prefix = v4Routes.next() ?: continue
                    if (prefix.prefix() == 0) {
                        if (excludeDefault) continue
                        if (useSubRanges) {
                            if (!addedSubV4) {
                                builder.addRoute("0.0.0.0", 1)
                                builder.addRoute("128.0.0.0", 1)
                                addedSubV4 = true
                            }
                            continue
                        }
                    }
                    builder.addRoute(prefix.address(), prefix.prefix())
                }
                while (v6Routes != null && v6Routes.hasNext()) {
                    val prefix = v6Routes.next() ?: continue
                    if (prefix.prefix() == 0) {
                        if (excludeDefault) continue
                        if (useSubRanges) {
                            if (!addedSubV6) {
                                builder.addRoute("::", 1)
                                builder.addRoute("8000::", 1)
                                addedSubV6 = true
                            }
                            continue
                        }
                    }
                    builder.addRoute(prefix.address(), prefix.prefix())
                }
            } else {
                val range4 = options.inet4RouteRange
                val range6 = options.inet6RouteRange
                var hasAnyRange = false
                var addedSubV4 = false
                var addedSubV6 = false
                while (range4 != null && range4.hasNext()) {
                    hasAnyRange = true
                    val prefix = range4.next() ?: continue
                    if (prefix.prefix() == 0) {
                        if (excludeDefault) continue
                        if (useSubRanges) {
                            if (!addedSubV4) {
                                builder.addRoute("0.0.0.0", 1)
                                builder.addRoute("128.0.0.0", 1)
                                addedSubV4 = true
                            }
                            continue
                        }
                    }
                    builder.addRoute(prefix.address(), prefix.prefix())
                }
                while (range6 != null && range6.hasNext()) {
                    hasAnyRange = true
                    val prefix = range6.next() ?: continue
                    if (prefix.prefix() == 0) {
                        if (excludeDefault) continue
                        if (useSubRanges) {
                            if (!addedSubV6) {
                                builder.addRoute("::", 1)
                                builder.addRoute("8000::", 1)
                                addedSubV6 = true
                            }
                            continue
                        }
                    }
                    builder.addRoute(prefix.address(), prefix.prefix())
                }
                if (!hasAnyRange && !excludeDefault) {
                    if (useSubRanges) {
                        addSubRangeRoutes(builder)
                    } else {
                        builder.addRoute("0.0.0.0", 0)
                        builder.addRoute("::", 0)
                    }
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val excl4 = options.inet4RouteExcludeAddress
                while (excl4 != null && excl4.hasNext()) {
                    val prefix = excl4.next() ?: continue
                    runCatching {
                        builder.excludeRoute(
                            android.net.IpPrefix(
                                java.net.InetAddress.getByName(prefix.address()),
                                prefix.prefix(),
                            ),
                        )
                    }
                }
                val excl6 = options.inet6RouteExcludeAddress
                while (excl6 != null && excl6.hasNext()) {
                    val prefix = excl6.next() ?: continue
                    runCatching {
                        builder.excludeRoute(
                            android.net.IpPrefix(
                                java.net.InetAddress.getByName(prefix.address()),
                                prefix.prefix(),
                            ),
                        )
                    }
                }
                if (prefs.isBypassLan()) {
                    for ((cidr, prefixLen) in LAN_CIDRS) {
                        runCatching {
                            builder.excludeRoute(
                                android.net.IpPrefix(java.net.InetAddress.getByName(cidr), prefixLen),
                            )
                        }
                    }
                }
            }

            applyPerAppProxyRules(builder, options)
        } else {
            runCatching { builder.addDisallowedApplication(packageName) }
        }

        if (options.isHTTPProxyEnabled && prefs.isSystemProxyEnabled()) {
            val host = options.httpProxyServer ?: "127.0.0.1"
            val port = options.httpProxyServerPort
            if (port > 0) {
                val bypassList = ArrayList<String>()
                val bypassIter = options.httpProxyBypassDomain
                while (bypassIter != null && bypassIter.hasNext()) {
                    bypassIter.next()?.let { bypassList.add(it) }
                }
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(host, port, bypassList))
            }
        }

        val pfd = builder.establish() ?: throw IllegalStateException("VpnService.Builder.establish() failed")
        tunPfd = pfd
        return pfd.fd
    }

    private fun applyPerAppProxyRules(builder: Builder, options: TunOptions) {
        val includeIter = options.includePackage
        var hasProfileInclude = false
        while (includeIter != null && includeIter.hasNext()) {
            val pkg = includeIter.next() ?: continue
            runCatching { builder.addAllowedApplication(pkg) }
            hasProfileInclude = true
        }
        val excludeIter = options.excludePackage
        var hasProfileExclude = false
        while (excludeIter != null && excludeIter.hasNext()) {
            val pkg = excludeIter.next() ?: continue
            if (pkg != packageName) {
                runCatching { builder.addDisallowedApplication(pkg) }
            }
            hasProfileExclude = true
        }
        if (hasProfileInclude) return

        when (prefs.getPerAppProxyMode()) {
            PerAppProxyMode.ALLOW_LIST -> {
                val allowed = prefs.getPerAppPackages().filter { it != packageName }
                if (allowed.isNotEmpty()) {
                    allowed.forEach { pkg -> runCatching { builder.addAllowedApplication(pkg) } }
                } else {
                    runCatching { builder.addDisallowedApplication(packageName) }
                }
            }
            PerAppProxyMode.DISALLOW_LIST -> {
                runCatching { builder.addDisallowedApplication(packageName) }
                prefs.getPerAppPackages().forEach { pkg ->
                    if (pkg != packageName) runCatching { builder.addDisallowedApplication(pkg) }
                }
            }
            PerAppProxyMode.DISABLED -> {
                if (!hasProfileExclude) {
                    runCatching { builder.addDisallowedApplication(packageName) }
                } else {
                    runCatching { builder.addDisallowedApplication(packageName) }
                }
            }
        }
    }

    private fun addSubRangeRoutes(builder: Builder) {
        // Split default IPv4 route into two /1 halves to bypass certain OEM 0.0.0.0/0 VPN quirks
        builder.addRoute("0.0.0.0", 1)
        builder.addRoute("128.0.0.0", 1)
        builder.addRoute("::", 1)
        builder.addRoute("8000::", 1)
    }

    override fun useProcFS(): Boolean = false

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int,
    ): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return Process.INVALID_UID
        return runCatching {
            val src = InetSocketAddress(sourceAddress, sourcePort)
            val dst = InetSocketAddress(destinationAddress, destinationPort)
            connectivityManager.getConnectionOwnerUid(ipProtocol, src, dst)
        }.getOrDefault(Process.INVALID_UID)
    }

    override fun packageNameByUid(uid: Int): String =
        packageManager.getPackagesForUid(uid)?.firstOrNull() ?: ""

    override fun uidByPackageName(packageName: String): Int =
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0)).uid
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(packageName, 0).uid
            }
        }.getOrDefault(Process.INVALID_UID)

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        interfaceListener = listener
        unregisterDefaultInterfaceCallback()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                notifyInterfaceUpdate(network)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                notifyInterfaceUpdate(network, linkProperties)
            }

            override fun onLost(network: Network) {
                listener.updateDefaultInterface("", -1, false, false)
            }
        }
        defaultNetworkCallback = cb
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                connectivityManager.registerBestMatchingNetworkCallback(
                    android.net.NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        .build(),
                    cb,
                    android.os.Handler(mainLooper),
                )
            } else {
                connectivityManager.registerDefaultNetworkCallback(cb)
            }
        }
        connectivityManager.activeNetwork?.let { notifyInterfaceUpdate(it) }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        unregisterDefaultInterfaceCallback()
        interfaceListener = null
    }

    private fun unregisterDefaultInterfaceCallback() {
        defaultNetworkCallback?.let { cb ->
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
        defaultNetworkCallback = null
    }

    private fun notifyInterfaceUpdate(network: Network, knownProps: LinkProperties? = null) {
        val listener = interfaceListener ?: return
        val caps = connectivityManager.getNetworkCapabilities(network) ?: return
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
        val props = knownProps ?: connectivityManager.getLinkProperties(network) ?: return
        val ifaceName = props.interfaceName ?: return
        val sysIf = runCatching { java.net.NetworkInterface.getByName(ifaceName) }.getOrNull()
        val index = sysIf?.index ?: -1
        val isExpensive = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        val isConstrained = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
        } else false
        listener.updateDefaultInterface(ifaceName, index, isExpensive, isConstrained)
    }

    override fun getInterfaces(): NetworkInterfaceIterator {
        val list = ArrayList<NetworkInterface>()
        val activeNetwork = connectivityManager.activeNetwork
        val activeCaps = activeNetwork?.let { connectivityManager.getNetworkCapabilities(it) }
        val activeProps = activeNetwork?.let { connectivityManager.getLinkProperties(it) }

        val sysIfaces = runCatching { Collections.list(java.net.NetworkInterface.getNetworkInterfaces()) }
            .getOrDefault(emptyList())
        for (iface in sysIfaces) {
            if (!iface.isUp || iface.isLoopback) continue
            if (iface.name.startsWith("tun")) continue
            val addrs = Collections.list(iface.inetAddresses).mapNotNull { addr ->
                when (addr) {
                    is Inet4Address -> "${addr.hostAddress}/32"
                    is Inet6Address -> "${addr.hostAddress?.substringBefore('%')}/128"
                    else -> null
                }
            }
            if (addrs.isEmpty()) continue
            val isDefault = activeProps?.interfaceName == iface.name
            val dnsList = if (isDefault) {
                activeProps?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty()
            } else emptyList()
            val netType = when {
                isDefault && activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true -> Libbox.InterfaceTypeWIFI
                isDefault && activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true -> Libbox.InterfaceTypeCellular
                isDefault && activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true -> Libbox.InterfaceTypeEthernet
                iface.name.startsWith("wlan") -> Libbox.InterfaceTypeWIFI
                iface.name.startsWith("rmnet") || iface.name.startsWith("ccmni") -> Libbox.InterfaceTypeCellular
                iface.name.startsWith("eth") -> Libbox.InterfaceTypeEthernet
                else -> Libbox.InterfaceTypeOther
            }
            list.add(
                NetworkInterface().apply {
                    index = iface.index
                    mtu = iface.mtu
                    name = iface.name
                    addresses = StringListIterator(addrs)
                    type = netType
                    dnsServer = StringListIterator(dnsList)
                    metered = isDefault && activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
                },
            )
        }
        return InterfaceListIterator(list)
    }

    override fun underNetworkExtension(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun clearDNSCache() = Unit

    @Suppress("DEPRECATION")
    override fun readWIFIState(): WIFIState? {
        val wm = applicationContext.getSystemService(WifiManager::class.java) ?: return null
        val info = wm.connectionInfo ?: return null
        val ssid = info.ssid?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() && !it.equals("<unknown ssid>", true) }
            ?: return null
        val bssid = info.bssid ?: ""
        return WIFIState(ssid, bssid)
    }

    override fun sendNotification(notification: io.nekohasekai.libbox.Notification) {
        val title = notification.title ?: getString(R.string.app_name)
        val body = notification.body ?: ""
        commandServer?.writeMessage("(notification) $title: $body")
    }

    override fun writeLog(message: String?) {
        if (!message.isNullOrEmpty()) {
            runCatching { commandServer?.writeMessage(message) }
        }
    }

    // --- CommandServerHandler ---

    override fun serviceReload() {
        serviceScope.launch { reloadService() }
    }

    override fun postServiceClose() {
        requestStop()
    }

    override fun getSystemProxyStatus(): SystemProxyStatus =
        SystemProxyStatus().apply {
            available = true
            enabled = prefs.isSystemProxyEnabled()
        }

    override fun setSystemProxyEnabled(isEnabled: Boolean) {
        prefs.setSystemProxyEnabled(isEnabled)
    }

    private fun writeServiceError(message: String) {
        runCatching { Libbox.writeServiceError(message) }
    }

    private class StringListIterator(private val items: List<String>) : StringIterator {
        private var idx = 0
        override fun hasNext(): Boolean = idx < items.size
        override fun next(): String = if (idx < items.size) items[idx++] else ""
        override fun len(): Int = (items.size - idx).coerceAtLeast(0)
    }

    private class InterfaceListIterator(private val items: List<NetworkInterface>) : NetworkInterfaceIterator {
        private var idx = 0
        override fun hasNext(): Boolean = idx < items.size
        override fun next(): NetworkInterface = items[idx++]
    }

    companion object {
        const val ACTION_START = "com.zsheep.box.action.START"
        const val ACTION_STOP = "com.zsheep.box.action.STOP"
        const val ACTION_RELOAD = "com.zsheep.box.action.RELOAD"
        const val ACTION_FLUSH_DNS = "com.zsheep.box.action.FLUSH_DNS"
        private const val NOTIFICATION_ID = 1001

        private val LAN_CIDRS = listOf(
            "10.0.0.0" to 8,
            "172.16.0.0" to 12,
            "192.168.0.0" to 16,
            "169.254.0.0" to 16,
            "100.64.0.0" to 10,
            "fc00::" to 7,
            "fe80::" to 10,
        )
    }
}
