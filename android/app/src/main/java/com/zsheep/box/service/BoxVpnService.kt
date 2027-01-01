package com.zsheep.box.service

import android.app.Notification
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.ProxyInfo
import android.net.VpnService
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.Settings
import android.service.quicksettings.TileService
import android.system.ErrnoException
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.zsheep.box.BoxApplication
import com.zsheep.box.BuildConfig
import com.zsheep.box.MainActivity
import com.zsheep.box.R
import com.zsheep.box.data.db.ProfileRepository
import com.zsheep.box.data.prefs.PerAppProxyMode
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.hotspot.ClashApiClient
import com.zsheep.box.hotspot.HotspotConfigPreprocessor
import com.zsheep.box.hotspot.HotspotInterfaceMatcher
import com.zsheep.box.hotspot.HotspotRuntimeState
import com.zsheep.box.hotspot.HotspotShareMode
import com.zsheep.box.hotspot.RootHotspotManager
import com.zsheep.box.subnet.PhysicalNetworkSelector
import com.zsheep.box.subnet.SubnetConfigPreprocessor
import com.zsheep.box.subnet.SubnetPolicyCoordinator
import com.zsheep.box.subnet.SubnetPolicyStore
import io.nekohasekai.libbox.AutoRedirectHandlerRef
import io.nekohasekai.libbox.AutoRedirectSession
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.InterfaceTypeCellular
import io.nekohasekai.libbox.InterfaceTypeEthernet
import io.nekohasekai.libbox.InterfaceTypeOther
import io.nekohasekai.libbox.InterfaceTypeWIFI
import io.nekohasekai.libbox.InterfaceUpdateListenerRef
import io.nekohasekai.libbox.LocalDNSExchangeResult
import io.nekohasekai.libbox.LocalDNSLookupResult
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListenerRef
import io.nekohasekai.libbox.NetworkInterface
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import io.nekohasekai.libbox.newCommandServer
import io.nekohasekai.libbox.newStandaloneCommandClient
import io.nekohasekai.libbox.reloadSetupOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.math.BigInteger
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.UnknownHostException
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class BoxVpnService : VpnService(), PlatformInterface, CommandServerHandler {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lifecycleMutex = Mutex()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val simCallbackExecutor = Executors.newSingleThreadExecutor()
    private val monitorGeneration = AtomicLong(0L)

    private lateinit var prefs: SharedPreferencesStore
    private lateinit var profileRepo: ProfileRepository
    private lateinit var subnetStore: SubnetPolicyStore
    private lateinit var connectivityManager: ConnectivityManager
    private var subscriptionManager: SubscriptionManager? = null
    private var telephonyManager: TelephonyManager? = null

    private var commandServer: CommandServer? = null
    @Volatile
    private var serviceStarted: Boolean = false
    private var tunPfd: ParcelFileDescriptor? = null
    private var subnetCoordinator: SubnetPolicyCoordinator? = null
    private lateinit var hotspotManager: RootHotspotManager

    private var defaultNetworkCallback: ConnectivityManager.NetworkCallback? = null
    private var subscriptionsChangedListener: SubscriptionManager.OnSubscriptionsChangedListener? = null
    private var telephonyCallback: Any? = null
    private var dataSubReceiver: BroadcastReceiver? = null
    private var defaultDataObserver: ContentObserver? = null
    private var upstreamDebounceJob: Job? = null
    @Volatile
    private var bestUnderlyingNetwork: Network? = null
    @Volatile
    private var pendingUnderlyingNetwork: Network? = null
    @Volatile
    private var latestWifiInfo: WifiInfo? = null
    @Volatile
    private var latestActiveDataSubId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID
    private val localDnsExecutor = Dispatchers.IO.asExecutor()
    private val localDnsTransportImpl = AndroidLocalDNSTransport()
    private val uidPackageCache = object : LinkedHashMap<Int, List<String>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, List<String>>?): Boolean = size > 128
    }

    @Volatile
    private var interfaceListener: InterfaceUpdateListenerRef? = null
    @Volatile
    private var hasReportedDefaultInterface: Boolean = false
    private var currentActiveProfileId: Long = -1L
    @Volatile
    private var currentBaseKernelJSON: String? = null
    @Volatile
    private var lastUpstreamIface: String? = null
    @Volatile
    private var lastAppliedUnderlyingKey: String? = null
    @Volatile
    private var lastReportedInterfaceKey: String? = null
    @Volatile
    private var singleCoreModeActive: Boolean = false
    @Volatile
    private var singleCoreErrorMessage: String? = null

    override fun onCreate() {
        super.onCreate()
        BoxApplication.initLibbox(this)
        prefs = SharedPreferencesStore.getInstance(this)
        profileRepo = ProfileRepository(this)
        subnetStore = SubnetPolicyStore.getInstance(this)
        hotspotManager = RootHotspotManager(this)
        connectivityManager = getSystemService(ConnectivityManager::class.java)
        subscriptionManager = getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
        telephonyManager = getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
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
        runCatching { simCallbackExecutor.shutdownNow() }
        serviceScope.cancel()
        VpnController.updateStatus(VpnConnectionState.STOPPED)
        requestTileUpdate()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if ((level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL && level < ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            latestWifiInfo = null
            synchronized(uidPackageCache) { uidPackageCache.clear() }
        }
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

    fun isSingleCoreActive(): Boolean = singleCoreModeActive

    fun singleCoreLogFile(): File = hotspotManager.helperLogFile()

    fun readSingleCoreError(): String? = singleCoreErrorMessage ?: hotspotManager.lastStartError()

    fun readSingleCoreRandomApiSecret(): String? =
        if (singleCoreModeActive && ::hotspotManager.isInitialized) hotspotManager.currentRandomApiSecret() else null

    fun resetLog() {
        if (singleCoreModeActive) {
            hotspotManager.truncateHelperLog()
        } else {
            runCatching { newStandaloneCommandClient()?.use { it.clearLogs() } }
        }
    }

    fun flushDnsCache() {
        if (singleCoreModeActive) {
            serviceScope.launch { ClashApiClient.flushDnsCache() }
            return
        }
        if (!serviceStarted) return
        runCatching { commandServer?.writeMessage(LOG_LEVEL_INFO, "(dns) flushing DNS cache (reloading service)") }
        serviceScope.launch { reloadService() }
    }

    suspend fun reloadSubnetPolicies(): String {
        val coord = subnetCoordinator ?: return "inactive"
        return coord.reloadAndApply()
    }

    suspend fun refreshHotspotState(probeRoot: Boolean = true): HotspotRuntimeState {
        val state = hotspotManager.refreshState(
            vpnActive = serviceStarted || singleCoreModeActive,
            probeRoot = probeRoot,
        )
        VpnController.updateHotspotState(state)
        return state
    }

    suspend fun cleanupHotspotRules(): String {
        val msg = hotspotManager.forceCleanupResiduals { line ->
            runCatching { commandServer?.writeMessage(LOG_LEVEL_INFO, line) }
        }
        VpnController.updateHotspotState(hotspotManager.state.value)
        return msg
    }

    private suspend fun startTunnelInternal() {
        lifecycleMutex.withLock {
            if (serviceStarted || singleCoreModeActive) {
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
        singleCoreErrorMessage = null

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

        currentBaseKernelJSON = prepResult.kernelJSON
        val hotspotConfig = prefs.getHotspotShareConfig()

        // ROOT_DIRECT_TPROXY runs strictly as a single root sing-box process (device tun + hotspot TPROXY/REDIRECT/DNS).
        // Do NOT initialize libbox CommandServer or Android VpnService in this mode.
        if (hotspotConfig.enabled && hotspotConfig.mode == HotspotShareMode.ROOT_DIRECT_TPROXY) {
            singleCoreModeActive = true
            lastUpstreamIface = hotspotManager.findUpstreamInterface(bestUnderlyingNetwork)
            try {
                val hsState = hotspotManager.startSingleCore(
                    baseKernelJSON = prepResult.kernelJSON,
                    bestUnderlyingNetwork = bestUnderlyingNetwork,
                    logger = { msg -> android.util.Log.i("BoxVpnService", msg) },
                )
                lastUpstreamIface = hsState.upstreamInterface.takeIf { it.isNotEmpty() }
                VpnController.updateHotspotState(hsState)

                startPhysicalNetworkMonitor()

                subnetCoordinator = SubnetPolicyCoordinator(
                    context = applicationContext,
                    profileId = profile.id,
                    debounceMs = 400L,
                    logger = { msg -> android.util.Log.i("BoxVpnService", msg) },
                ).also { it.start() }
            } catch (t: Throwable) {
                singleCoreModeActive = false
                singleCoreErrorMessage = t.message ?: t.javaClass.simpleName
                throw t
            }
            return
        }

        // Standard libbox path for OFF, ROOT_HYBRID_DIRECT, ROOT_TUN_FORWARD, LAN_PROXY, SYSTEM_COMPAT
        VpnController.clearServiceError(this)
        rotateStderrLogIfNeeded()
        val ignoreMemoryLimit = prefs.isIgnoreMemoryLimit()
        val baseDir = File(filesDir, "libbox").apply { mkdirs() }
        val workingDir = File(filesDir, "working").apply { mkdirs() }
        val tempDir = File(cacheDir, "tmp").apply { mkdirs() }
        runCatching {
            reloadSetupOptions(
                SetupOptions(
                    basePath = baseDir.absolutePath,
                    workingPath = workingDir.absolutePath,
                    tempPath = tempDir.absolutePath,
                    fixAndroidStack = true,
                    commandServerListenPort = 0,
                    commandServerSecret = "",
                    logMaxLines = prefs.getMaxLogLines().coerceIn(1, 2000).toLong(),
                    debug = BuildConfig.DEBUG,
                    crashReportSource = "SFA",
                    appVersion = BuildConfig.VERSION_CODE.toString(),
                    appMarketingVersion = BuildConfig.VERSION_NAME,
                    oomKillerEnabled = !ignoreMemoryLimit,
                    oomKillerDisabled = ignoreMemoryLimit,
                    oomMemoryLimit = if (ignoreMemoryLimit) 0L else BoxApplication.recommendedMemoryLimitBytes(this),
                    powerReportEnabled = false,
                    platformMetadata = JSONObject().apply {
                        put("os", "Android " + Build.VERSION.RELEASE)
                        put("sdk", Build.VERSION.SDK_INT)
                        put("manufacturer", Build.MANUFACTURER)
                        put("model", Build.MODEL)
                    }.toString(),
                ),
            )
        }

        val server = newCommandServer(this, this)
            ?: throw IllegalStateException("Failed to initialize libbox command server.")
        commandServer = server
        server.start()

        for (warning in prepResult.warnings) {
            server.writeMessage(LOG_LEVEL_WARN, "(subnet) $warning")
        }
        if (prepResult.injectedTags.isNotEmpty()) {
            server.writeMessage(LOG_LEVEL_INFO, "(subnet) active group(s): ${prepResult.injectedTags.joinToString(", ")}")
        }

        lastUpstreamIface = hotspotManager.findUpstreamInterface(bestUnderlyingNetwork)

        val hsDecision = hotspotManager.resolveEffectiveModeForStart(
            config = hotspotConfig,
            vpnActive = true,
        )
        if (!hsDecision.fallbackReason.isNullOrBlank()) {
            server.writeMessage(LOG_LEVEL_WARN, "(hotspot) ${hsDecision.fallbackReason}")
        }
        val effectiveHotspotConfig = hotspotConfig.copy(mode = hsDecision.effectiveMode)
        val hotspotIp = if (effectiveHotspotConfig.enabled && effectiveHotspotConfig.mode == HotspotShareMode.LAN_PROXY) {
            hotspotManager.selectActiveHotspotInterface(effectiveHotspotConfig)?.ipv4
        } else {
            null
        }
        val hsPrep = HotspotConfigPreprocessor.prepareConfigForKernel(
            rawJSON = prepResult.kernelJSON,
            config = effectiveHotspotConfig,
            hotspotIp = hotspotIp,
        )
        for (warning in hsPrep.warnings) {
            server.writeMessage(LOG_LEVEL_WARN, "(hotspot) $warning")
        }
        if (hsPrep.injectedInboundTags.isNotEmpty()) {
            server.writeMessage(LOG_LEVEL_INFO, "(hotspot) injected inbound(s): ${hsPrep.injectedInboundTags.joinToString(", ")}")
        }

        server.startOrReloadService(hsPrep.kernelJSON, OverrideOptions(false, emptyList(), emptyList()))
        serviceStarted = true

        subnetCoordinator = SubnetPolicyCoordinator(
            context = applicationContext,
            profileId = profile.id,
            debounceMs = 400L,
            logger = { msg -> runCatching { commandServer?.writeMessage(LOG_LEVEL_INFO, msg) } },
        ).also { it.start() }

        val hsState = hotspotManager.applyAfterTunnelStarted(
            baseKernelJSON = prepResult.kernelJSON,
            preResolvedDecision = hsDecision,
            logger = { msg -> runCatching { commandServer?.writeMessage(LOG_LEVEL_INFO, msg) } },
        )
        VpnController.updateHotspotState(hsState)
    }

    private suspend fun stopCoreLocked() {
        currentBaseKernelJSON = null
        lastUpstreamIface = null
        singleCoreModeActive = false
        unregisterDefaultInterfaceCallback()
        if (::hotspotManager.isInitialized) {
            hotspotManager.stopAndCleanup { msg ->
                runCatching { commandServer?.writeMessage(LOG_LEVEL_INFO, msg) }
            }
            VpnController.updateHotspotState(hotspotManager.state.value)
        }
        ClashApiClient.clearActiveEndpoint()
        subnetCoordinator?.stop()
        subnetCoordinator = null
        if (serviceStarted) {
            runCatching { commandServer?.closeService() }
            serviceStarted = false
        }
        runCatching { tunPfd?.close() }
        tunPfd = null
        runCatching { commandServer?.use { it.goClose() } }
        commandServer = null
        synchronized(uidPackageCache) { uidPackageCache.clear() }
    }

    private fun cleanupSynchronously() {
        currentBaseKernelJSON = null
        lastUpstreamIface = null
        singleCoreModeActive = false
        unregisterDefaultInterfaceCallback()
        ClashApiClient.clearActiveEndpoint()
        runCatching {
            if (::hotspotManager.isInitialized) {
                hotspotManager.cleanupSynchronously()
                VpnController.updateHotspotState(hotspotManager.state.value)
            }
        }
        runCatching { subnetCoordinator?.stop() }
        subnetCoordinator = null
        if (serviceStarted) {
            runCatching { commandServer?.closeService() }
            serviceStarted = false
        }
        runCatching { tunPfd?.close() }
        tunPfd = null
        runCatching { commandServer?.use { it.goClose() } }
        commandServer = null
        synchronized(uidPackageCache) { uidPackageCache.clear() }
    }

    private fun rotateStderrLogIfNeeded() {
        val logFile = VpnController.serviceLogFile(this)
        if (!logFile.exists()) return
        val len = logFile.length()
        if (len <= 512L * 1024L) return
        val rawTail = runCatching {
            val maxTail = 64L * 1024L
            val start = (len - maxTail).coerceAtLeast(0L)
            RandomAccessFile(logFile, "r").use { raf ->
                raf.seek(start)
                val buf = ByteArray((len - start).toInt())
                raf.readFully(buf)
                buf
            }
        }.getOrNull() ?: return
        var offset = 0
        while (offset < rawTail.size && (rawTail[offset].toInt() and 0xC0) == 0x80) {
            offset++
        }
        runCatching {
            RandomAccessFile(logFile, "rw").use { raf ->
                raf.setLength(0L)
                if (offset < rawTail.size) {
                    raf.write(rawTail, offset, rawTail.size - offset)
                }
            }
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

    override fun localDNSTransport(): LocalDNSTransport = localDnsTransportImpl

    private inner class AndroidLocalDNSTransport : LocalDNSTransport {
        override fun raw(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        override suspend fun lookup(network: String, domain: String): LocalDNSLookupResult {
            val physicalNet = PhysicalNetworkSelector.selectAuthoritativeNetwork(
                cm = connectivityManager,
                bestUnderlyingNetwork = bestUnderlyingNetwork,
                preferredSubIdOverride = latestActiveDataSubId,
            ).network ?: throw UnknownHostException("no available physical network")

            val addresses = try {
                physicalNet.getAllByName(domain)
            } catch (e: UnknownHostException) {
                // DNS RCODE 3 = NXDOMAIN
                return LocalDNSLookupResult(addresses = emptyList(), rcode = 3, errno = 0)
            }

            val netLower = network.lowercase()
            val filtered = addresses.mapNotNull { addr ->
                val matches = when (netLower) {
                    "ip4" -> addr is Inet4Address
                    "ip6" -> addr is Inet6Address
                    else -> true
                }
                if (matches) addr.hostAddress?.substringBefore('%') else null
            }
            return LocalDNSLookupResult(addresses = filtered, rcode = 0, errno = 0)
        }

        override suspend fun exchange(message: ByteArray): LocalDNSExchangeResult {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                throw UnsupportedOperationException("raw DNS exchange requires Android 10+")
            }
            val physicalNet = PhysicalNetworkSelector.selectAuthoritativeNetwork(
                cm = connectivityManager,
                bestUnderlyingNetwork = bestUnderlyingNetwork,
                preferredSubIdOverride = latestActiveDataSubId,
            ).network ?: throw UnknownHostException("no available physical network")

            return withTimeoutOrNull(5_000L) {
                suspendCancellableCoroutine { continuation ->
                    val signal = CancellationSignal()
                    continuation.invokeOnCancellation { signal.cancel() }

                    try {
                        DnsResolver.getInstance().rawQuery(
                            physicalNet,
                            message,
                            DnsResolver.FLAG_NO_CACHE_LOOKUP,
                            localDnsExecutor,
                            signal,
                            object : DnsResolver.Callback<ByteArray> {
                                override fun onAnswer(answer: ByteArray, rcode: Int) {
                                    if (!continuation.isActive) return
                                    if (rcode == 0) {
                                        continuation.resume(
                                            LocalDNSExchangeResult(
                                                message = answer,
                                                rcode = 0,
                                                errno = 0,
                                            ),
                                        )
                                    } else {
                                        continuation.resume(
                                            LocalDNSExchangeResult(
                                                message = answer,
                                                rcode = rcode,
                                                errno = 0,
                                            ),
                                        )
                                    }
                                }

                                override fun onError(error: DnsResolver.DnsException) {
                                    if (!continuation.isActive) return
                                    when (val cause = error.cause) {
                                        is ErrnoException -> {
                                            continuation.resume(
                                                LocalDNSExchangeResult(
                                                    message = EMPTY_BYTES,
                                                    rcode = 0,
                                                    errno = cause.errno,
                                                ),
                                            )
                                        }
                                        else -> {
                                            // Non-errno DnsException (e.g. ERROR_PARSE / ERROR_SYSTEM):
                                            // signal SERVFAIL (2) cleanly rather than leaking raw Android exception.
                                            continuation.resume(
                                                LocalDNSExchangeResult(
                                                    message = EMPTY_BYTES,
                                                    rcode = 2,
                                                    errno = 0,
                                                ),
                                            )
                                        }
                                    }
                                }
                            },
                        )
                    } catch (t: Throwable) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(t)
                        }
                    }
                }
            } ?: throw UnknownHostException("local DNS query timed out")
        }
    }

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
            .setMetered(false)
        if (options.mtu > 0) {
            builder.setMtu(options.mtu)
        }

        val tunV4Prefixes = ArrayList<Pair<String, Int>>()
        val tunV6Prefixes = ArrayList<Pair<String, Int>>()
        val dnsServerIps = ArrayList<String>()

        for (prefix in options.inet4Address) {
            tunV4Prefixes.add(prefix.address to prefix.prefix)
            builder.addAddress(prefix.address, prefix.prefix)
        }
        for (prefix in options.inet6Address) {
            tunV6Prefixes.add(prefix.address to prefix.prefix)
            builder.addAddress(prefix.address, prefix.prefix)
        }

        if (options.autoRoute) {
            runCatching {
                for (rawServer in options.dnsServerAddress) {
                    val server = rawServer.trim()
                    if (server.isNotEmpty()) {
                        dnsServerIps.add(server)
                        builder.addDnsServer(server)
                    }
                }
            }

            val excludeDefault = prefs.isExcludeDefaultRoute()
            val useSubRanges = prefs.isAutoRouteUseSubRanges()
            val hsConfig = prefs.getHotspotShareConfig()
            val needsSysCompatZeroRoute = hsConfig.enabled &&
                hsConfig.mode == HotspotShareMode.SYSTEM_COMPAT &&
                hsConfig.systemCompatZeroRoute &&
                !excludeDefault
            val explicitV4Routes = options.inet4RouteAddress.map { it.address to it.prefix }
            val explicitV6Routes = options.inet6RouteAddress.map { it.address to it.prefix }
            val rangeV4Routes = options.inet4RouteRange.map { it.address to it.prefix }
            val rangeV6Routes = options.inet6RouteRange.map { it.address to it.prefix }

            // Resolve IPv4 and IPv6 routes independently so specifying explicit routes for one
            // address family never drops the other family's routes.
            val activeV4Routes = if (explicitV4Routes.isNotEmpty()) explicitV4Routes else rangeV4Routes
            if (activeV4Routes.isNotEmpty()) {
                var addedSubV4 = false
                for ((addr, prefixLen) in activeV4Routes) {
                    if (prefixLen == 0) {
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
                    builder.addRoute(addr, prefixLen)
                }
            } else if (!excludeDefault && (tunV4Prefixes.isNotEmpty() || tunV6Prefixes.isEmpty())) {
                if (useSubRanges) {
                    builder.addRoute("0.0.0.0", 1)
                    builder.addRoute("128.0.0.0", 1)
                } else {
                    builder.addRoute("0.0.0.0", 0)
                }
            }

            val activeV6Routes = if (explicitV6Routes.isNotEmpty()) explicitV6Routes else rangeV6Routes
            if (activeV6Routes.isNotEmpty()) {
                var addedSubV6 = false
                for ((addr, prefixLen) in activeV6Routes) {
                    if (prefixLen == 0) {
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
                    builder.addRoute(addr, prefixLen)
                }
            } else if (!excludeDefault && (tunV6Prefixes.isNotEmpty() || tunV4Prefixes.isEmpty())) {
                if (useSubRanges) {
                    builder.addRoute("::", 1)
                    builder.addRoute("8000::", 1)
                } else {
                    builder.addRoute("::", 0)
                }
            }

            if (needsSysCompatZeroRoute) {
                // Android 14-16 OEM tethering checks LinkProperties for a 0.0.0.0/32 route match
                // when split /1 routes are used; add 0.0.0.0/32 so upstream resolves to this VPN tunnel.
                runCatching { builder.addRoute("0.0.0.0", 32) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                for (prefix in options.inet4RouteExcludeAddress) {
                    runCatching {
                        builder.excludeRoute(
                            android.net.IpPrefix(
                                InetAddress.getByName(prefix.address),
                                prefix.prefix,
                            ),
                        )
                    }
                }
                for (prefix in options.inet6RouteExcludeAddress) {
                    runCatching {
                        builder.excludeRoute(
                            android.net.IpPrefix(
                                InetAddress.getByName(prefix.address),
                                prefix.prefix,
                            ),
                        )
                    }
                }
                if (prefs.isBypassLan()) {
                    // Protect the TUN subnets and hijacked DNS IPs (e.g. 172.19.0.1/30 & 172.19.0.2
                    // sit inside 172.16.0.0/12) so Android 13+ excludeRoute never bypasses TUN DNS.
                    val protectedV4 = ArrayList<Pair<String, Int>>(tunV4Prefixes)
                    val protectedV6 = ArrayList<Pair<String, Int>>(tunV6Prefixes)
                    for (dnsIp in dnsServerIps) {
                        runCatching { InetAddress.getByName(dnsIp) }.getOrNull()?.let { addr ->
                            when (addr) {
                                is Inet4Address -> protectedV4.add(dnsIp to 32)
                                is Inet6Address -> protectedV6.add(dnsIp to 128)
                            }
                        }
                    }
                    val lanExcludes = buildSafeLanExcludePrefixes(protectedV4, protectedV6)
                    for ((cidr, prefixLen) in lanExcludes) {
                        runCatching {
                            builder.excludeRoute(
                                android.net.IpPrefix(InetAddress.getByName(cidr), prefixLen),
                            )
                        }
                    }
                } else if (hsConfig.enabled && hsConfig.mode.requiresRoot) {
                    hotspotManager.selectActiveHotspotInterface(hsConfig)?.let { hsIf ->
                        val ip = hsIf.ipv4
                        if (!ip.isNullOrEmpty()) {
                            HotspotInterfaceMatcher.toNetworkCidr(ip, hsIf.prefixLength)?.let { cidr ->
                                val slashIdx = cidr.indexOf('/')
                                val netIp = cidr.substring(0, slashIdx)
                                val netLen = cidr.substring(slashIdx + 1).toInt()
                                runCatching {
                                    builder.excludeRoute(
                                        android.net.IpPrefix(java.net.InetAddress.getByName(netIp), netLen),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            applyPerAppProxyRules(builder, options)
        }

        if (options.httpProxyEnabled && prefs.isSystemProxyEnabled()) {
            val host = options.httpProxyServer.ifEmpty { "127.0.0.1" }
            val port = options.httpProxyServerPort
            if (port > 0) {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(host, port, options.httpProxyBypassDomain))
            }
        }

        val pfd = builder.establish() ?: throw IllegalStateException("VpnService.Builder.establish() failed")
        tunPfd = pfd
        lastAppliedUnderlyingKey = null
        val initialUnderlying = pendingUnderlyingNetwork ?: bestUnderlyingNetwork ?: PhysicalNetworkSelector.selectAuthoritativeNetwork(
            cm = connectivityManager,
            bestUnderlyingNetwork = bestUnderlyingNetwork,
            preferredSubIdOverride = latestActiveDataSubId,
        ).network
        applyUnderlyingNetworks(initialUnderlying, isOnline = initialUnderlying != null)
        return pfd.fd
    }

    private fun applyPerAppProxyRules(builder: Builder, options: TunOptions) {
        // Keep this app's UID inside the VPN UID range. Outbound sockets from sing-box
        // are protected via autoDetectInterfaceControl() -> protect(fd), and local DNS
        // binds explicitly to the physical network. Excluding packageName breaks
        // sing-tun's "system" stack on Android because replies from its unprotected
        // 172.19.0.1 TCP listener get steered off tun0 by netd UID policy routing.
        val profileIncludes = LinkedHashSet<String>()
        for (pkg in options.includePackage) {
            if (pkg != packageName) {
                profileIncludes.add(pkg)
            }
        }
        if (profileIncludes.isNotEmpty()) {
            runCatching { builder.addAllowedApplication(packageName) }
            profileIncludes.forEach { pkg ->
                runCatching { builder.addAllowedApplication(pkg) }
            }
            return
        }

        var hasProfileExclude = false
        for (pkg in options.excludePackage) {
            if (pkg != packageName) {
                runCatching { builder.addDisallowedApplication(pkg) }
                hasProfileExclude = true
            }
        }

        when (prefs.getPerAppProxyMode()) {
            PerAppProxyMode.ALLOW_LIST -> {
                if (hasProfileExclude) return
                val allowed = prefs.getPerAppPackages().filter { it != packageName }
                if (allowed.isNotEmpty()) {
                    runCatching { builder.addAllowedApplication(packageName) }
                    allowed.forEach { pkg -> runCatching { builder.addAllowedApplication(pkg) } }
                }
            }
            PerAppProxyMode.DISALLOW_LIST -> {
                prefs.getPerAppPackages().forEach { pkg ->
                    if (pkg != packageName) runCatching { builder.addDisallowedApplication(pkg) }
                }
            }
            PerAppProxyMode.DISABLED -> {
                // No UID exclusion: include all apps (including this app's own UID).
            }
        }
    }

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int,
    ): ConnectionOwner {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return ConnectionOwner(
                userId = -1,
                userName = "",
                processPath = "",
                processPaths = emptyList(),
                androidPackageNames = emptyList(),
            )
        }
        val uid = runCatching {
            val src = InetSocketAddress(sourceAddress, sourcePort)
            val dst = InetSocketAddress(destinationAddress, destinationPort)
            connectivityManager.getConnectionOwnerUid(ipProtocol, src, dst)
        }.getOrDefault(Process.INVALID_UID)
        if (uid != Process.INVALID_UID) {
            val cached = synchronized(uidPackageCache) { uidPackageCache[uid] }
            val pkgs = cached ?: runCatching { packageManager.getPackagesForUid(uid)?.toList().orEmpty() }
                .getOrDefault(emptyList())
                .also { resolved ->
                    if (resolved.isNotEmpty()) {
                        synchronized(uidPackageCache) { uidPackageCache[uid] = resolved }
                    }
                }
            val firstPkg = pkgs.firstOrNull().orEmpty()
            return ConnectionOwner(
                userId = uid,
                userName = firstPkg,
                processPath = firstPkg,
                processPaths = emptyList(),
                androidPackageNames = pkgs,
            )
        }
        return ConnectionOwner(
            userId = -1,
            userName = "",
            processPath = "",
            processPaths = emptyList(),
            androidPackageNames = emptyList(),
        )
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListenerRef?) {
        interfaceListener = listener
        hasReportedDefaultInterface = false
        lastReportedInterfaceKey = null
        val initialNetwork = PhysicalNetworkSelector.selectAuthoritativeNetwork(
            cm = connectivityManager,
            bestUnderlyingNetwork = bestUnderlyingNetwork,
            preferredSubIdOverride = latestActiveDataSubId,
        ).network
        if (initialNetwork != null && notifyInterfaceUpdate(initialNetwork)) {
            hasReportedDefaultInterface = true
        }
        startPhysicalNetworkMonitor()
        if (!hasReportedDefaultInterface) {
            scheduleUpstreamReconcile(immediate = true)
        }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListenerRef?) {
        unregisterDefaultInterfaceCallback()
        interfaceListener = null
    }

    private fun startPhysicalNetworkMonitor() {
        unregisterDefaultInterfaceCallback()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (PhysicalNetworkSelector.isUsablePhysicalNetwork(connectivityManager, network)) {
                    bestUnderlyingNetwork = network
                }
                scheduleUpstreamReconcile()
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (!networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                    networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                ) {
                    bestUnderlyingNetwork = network
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        (networkCapabilities.transportInfo as? WifiInfo)?.let { latestWifiInfo = it }
                    }
                }
                scheduleUpstreamReconcile()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                if (PhysicalNetworkSelector.isUsablePhysicalNetwork(connectivityManager, network)) {
                    bestUnderlyingNetwork = network
                }
                scheduleUpstreamReconcile()
            }

            override fun onLost(network: Network) {
                if (bestUnderlyingNetwork == network) {
                    bestUnderlyingNetwork = null
                }
                scheduleUpstreamReconcile(excluding = network)
            }
        }
        defaultNetworkCallback = cb
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                connectivityManager.registerBestMatchingNetworkCallback(req, cb, mainHandler)
            } else {
                connectivityManager.registerNetworkCallback(req, cb, mainHandler)
            }
        }

        val gen = monitorGeneration.incrementAndGet()
        mainHandler.post {
            if (monitorGeneration.get() != gen) return@post
            subscriptionsChangedListener?.let { old ->
                runCatching { subscriptionManager?.removeOnSubscriptionsChangedListener(old) }
                subscriptionsChangedListener = null
            }
            runCatching {
                val subListener = object : SubscriptionManager.OnSubscriptionsChangedListener() {
                    override fun onSubscriptionsChanged() {
                        scheduleUpstreamReconcile()
                    }
                }
                subscriptionsChangedListener = subListener
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    subscriptionManager?.addOnSubscriptionsChangedListener(simCallbackExecutor, subListener)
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
                    scheduleUpstreamReconcile()
                }
            }
            telephonyCallback = tCb
            runCatching {
                telephonyManager?.registerTelephonyCallback(simCallbackExecutor, tCb)
            }
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                scheduleUpstreamReconcile()
            }
        }
        dataSubReceiver = receiver
        runCatching {
            val filter = IntentFilter().apply {
                addAction("android.intent.action.ACTION_DEFAULT_DATA_SUBSCRIPTION_CHANGED")
                addAction(SubscriptionManager.ACTION_DEFAULT_SUBSCRIPTION_CHANGED)
                addAction("android.telephony.action.DEFAULT_DATA_SUBSCRIPTION_CHANGED")
            }
            ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        }

        val obs = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean) {
                scheduleUpstreamReconcile()
            }
        }
        defaultDataObserver = obs
        runCatching {
            Settings.Global.getUriFor("multi_sim_data_call")?.let { contentResolver.registerContentObserver(it, false, obs) }
            Settings.Global.getUriFor("multi_sim_data_call_subscription")?.let { contentResolver.registerContentObserver(it, false, obs) }
        }
    }

    private fun scheduleUpstreamReconcile(excluding: Network? = null, immediate: Boolean = false) {
        val runImmediate = immediate || !hasReportedDefaultInterface
        upstreamDebounceJob?.cancel()
        upstreamDebounceJob = serviceScope.launch {
            if (!runImmediate) delay(350L)
            val selection = PhysicalNetworkSelector.selectAuthoritativeNetwork(
                cm = connectivityManager,
                bestUnderlyingNetwork = bestUnderlyingNetwork,
                excluding = excluding,
                preferredSubIdOverride = latestActiveDataSubId,
            )
            val network = selection.network
            if (network != null) {
                if (notifyInterfaceUpdate(network)) {
                    hasReportedDefaultInterface = true
                }
            } else {
                val wasOnlineOrReported = hasReportedDefaultInterface || lastReportedInterfaceKey != null
                hasReportedDefaultInterface = false
                lastUpstreamIface = null
                lastReportedInterfaceKey = null
                applyUnderlyingNetworks(null, isOnline = false)
                if (wasOnlineOrReported) {
                    interfaceListener?.updateDefaultInterface("", -1, false, false)
                }
            }
        }
    }

    private fun unregisterDefaultInterfaceCallback() {
        monitorGeneration.incrementAndGet()
        hasReportedDefaultInterface = false
        lastAppliedUnderlyingKey = null
        lastReportedInterfaceKey = null
        upstreamDebounceJob?.cancel()
        upstreamDebounceJob = null
        defaultNetworkCallback?.let { cb ->
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
        defaultNetworkCallback = null
        bestUnderlyingNetwork = null
        pendingUnderlyingNetwork = null
        latestWifiInfo = null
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
            runCatching { unregisterReceiver(receiver) }
        }
        dataSubReceiver = null
        defaultDataObserver?.let { obs ->
            runCatching { contentResolver.unregisterContentObserver(obs) }
        }
        defaultDataObserver = null
    }

    private fun resolveInterfaceIndex(ifaceName: String, sysIf: java.net.NetworkInterface?): Int {
        val realIdx = sysIf?.index ?: 0
        return if (realIdx > 0) realIdx else 0
    }

    private fun applyUnderlyingNetworks(network: Network?, isOnline: Boolean) {
        pendingUnderlyingNetwork = network
        if (tunPfd == null || singleCoreModeActive) return
        if (network == null) {
            val targetKey = if (isOnline) "null:online" else "empty:offline"
            if (lastAppliedUnderlyingKey == targetKey) return
            lastAppliedUnderlyingKey = targetKey
            runCatching {
                setUnderlyingNetworks(if (isOnline) null else emptyArray())
            }
            return
        }
        val caps = connectivityManager.getNetworkCapabilities(network)
        val isUsable = caps != null &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val targetKey = if (isUsable) "net:${network.networkHandle}" else "null:unusable"
        if (lastAppliedUnderlyingKey == targetKey) return
        lastAppliedUnderlyingKey = targetKey
        // Pin any usable physical network directly so captive/unvalidated networks or dual-SIM
        // overrides still keep explicit underlying routing instead of falling back to null.
        runCatching {
            setUnderlyingNetworks(if (isUsable) arrayOf(network) else null)
        }
    }

    private fun buildInterfaceFlags(sysIf: java.net.NetworkInterface?): Int {
        var flags = IFF_UP or IFF_RUNNING
        if (sysIf != null) {
            if (runCatching { sysIf.supportsMulticast() }.getOrDefault(false)) {
                flags = flags or IFF_MULTICAST
            }
            val isP2p = runCatching { sysIf.isPointToPoint }.getOrDefault(false)
            flags = flags or if (isP2p) IFF_POINTOPOINT else IFF_BROADCAST
        } else {
            flags = flags or IFF_MULTICAST or IFF_BROADCAST
        }
        return flags
    }

    private fun notifyInterfaceUpdate(network: Network, knownProps: LinkProperties? = null): Boolean {
        val caps = connectivityManager.getNetworkCapabilities(network) ?: return false
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        ) return false
        val props = knownProps ?: connectivityManager.getLinkProperties(network) ?: return false
        val ifaceName = props.interfaceName?.takeIf { it.isNotEmpty() } ?: return false
        val prevUpstream = lastUpstreamIface
        val upstreamChanged = !prevUpstream.isNullOrEmpty() && prevUpstream != ifaceName

        val listener = interfaceListener
        if (listener != null && !singleCoreModeActive) {
            applyUnderlyingNetworks(network, isOnline = true)
            val sysIf = runCatching { java.net.NetworkInterface.getByName(ifaceName) }.getOrNull()
            val index = resolveInterfaceIndex(ifaceName, sysIf)
            val isExpensive = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            val isConstrained = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            } else false
            val ifaceKey = "$ifaceName|$index|$isExpensive|$isConstrained"
            if (!hasReportedDefaultInterface || lastReportedInterfaceKey != ifaceKey) {
                lastReportedInterfaceKey = ifaceKey
                listener.updateDefaultInterface(ifaceName, index, isExpensive, isConstrained)
                hasReportedDefaultInterface = true
            }
            if (upstreamChanged) {
                lastUpstreamIface = ifaceName
                runCatching {
                    commandServer?.writeMessage(LOG_LEVEL_INFO, "(network) upstream changed: $prevUpstream -> $ifaceName; closing stale connections")
                }
                if (serviceStarted) {
                    runCatching { newStandaloneCommandClient()?.use { it.closeConnections() } }
                }
            } else if (prevUpstream.isNullOrEmpty()) {
                lastUpstreamIface = ifaceName
            }
            return true
        }

        // Single-core ROOT_DIRECT_TPROXY upstream switch handling
        val baseJson = currentBaseKernelJSON
        if (singleCoreModeActive && baseJson != null && ifaceName != lastUpstreamIface && ::hotspotManager.isInitialized) {
            lastUpstreamIface = ifaceName
            serviceScope.launch {
                hotspotManager.onUpstreamNetworkChanged(
                    newUpstreamIface = ifaceName,
                    baseKernelJSON = baseJson,
                    bestUnderlyingNetwork = network,
                    logger = { msg -> android.util.Log.i("BoxVpnService", msg) },
                )
            }
        } else if (prevUpstream.isNullOrEmpty()) {
            lastUpstreamIface = ifaceName
        }
        return false
    }

    override fun getInterfaces(): List<NetworkInterface> {
        val list = ArrayList<NetworkInterface>()
        val seenNames = HashSet<String>()

        @Suppress("DEPRECATION")
        val networks = connectivityManager.allNetworks
        for (net in networks) {
            val caps = connectivityManager.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            val props = connectivityManager.getLinkProperties(net) ?: continue
            val ifaceName = props.interfaceName?.takeIf { it.isNotEmpty() } ?: continue
            if (ifaceName.startsWith("tun") || ifaceName.startsWith("dummy")) continue
            if (!seenNames.add(ifaceName)) continue

            val sysIf = runCatching { java.net.NetworkInterface.getByName(ifaceName) }.getOrNull()
            val addrs = props.linkAddresses.mapNotNull { la ->
                val rawIp = la.address?.hostAddress?.substringBefore('%') ?: return@mapNotNull null
                "$rawIp/${la.prefixLength}"
            }.ifEmpty {
                sysIf?.let {
                    Collections.list(it.inetAddresses).mapNotNull { addr ->
                        when (addr) {
                            is Inet4Address -> "${addr.hostAddress}/32"
                            is Inet6Address -> "${addr.hostAddress?.substringBefore('%')}/128"
                            else -> null
                        }
                    }
                }.orEmpty()
            }
            if (addrs.isEmpty()) continue

            val dnsList = props.dnsServers.mapNotNull { it.hostAddress?.substringBefore('%') }
            val netType = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> InterfaceTypeWIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> InterfaceTypeCellular
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> InterfaceTypeEthernet
                else -> InterfaceTypeOther
            }
            val resolvedMtu = props.mtu.takeIf { it > 0 }
                ?: runCatching { sysIf?.mtu ?: 0 }.getOrDefault(0).takeIf { it > 0 }
                ?: 1500

            list.add(
                NetworkInterface(
                    index = resolveInterfaceIndex(ifaceName, sysIf),
                    mtu = resolvedMtu,
                    name = ifaceName,
                    addresses = addrs,
                    flags = buildInterfaceFlags(sysIf),
                    type = netType,
                    dnsServer = dnsList,
                    dnsSearchDomain = emptyList(),
                    gateway = emptyList(),
                    metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
                ),
            )
        }

        if (list.isEmpty()) {
            val sysIfaces = runCatching { Collections.list(java.net.NetworkInterface.getNetworkInterfaces()) }
                .getOrDefault(emptyList())
            for (iface in sysIfaces) {
                if (!iface.isUp || iface.isLoopback) continue
                val n = iface.name
                if (isExcludedVirtualInterface(n)) continue
                if (!seenNames.add(n)) continue
                val addrs = Collections.list(iface.inetAddresses).mapNotNull { addr ->
                    when (addr) {
                        is Inet4Address -> "${addr.hostAddress}/32"
                        is Inet6Address -> "${addr.hostAddress?.substringBefore('%')}/128"
                        else -> null
                    }
                }
                if (addrs.isEmpty()) continue
                val netType = when {
                    n.startsWith("wlan") -> InterfaceTypeWIFI
                    n.startsWith("rmnet") || n.startsWith("ccmni") -> InterfaceTypeCellular
                    n.startsWith("eth") -> InterfaceTypeEthernet
                    else -> InterfaceTypeOther
                }
                list.add(
                    NetworkInterface(
                        index = resolveInterfaceIndex(n, iface),
                        mtu = iface.mtu.takeIf { it > 0 } ?: 1500,
                        name = n,
                        addresses = addrs,
                        flags = buildInterfaceFlags(iface),
                        type = netType,
                        dnsServer = emptyList(),
                        dnsSearchDomain = emptyList(),
                        gateway = emptyList(),
                        metered = false,
                    ),
                )
            }
        }
        return list
    }

    private fun isExcludedVirtualInterface(name: String): Boolean =
        name.startsWith("tun") ||
            name.startsWith("utun") ||
            name.startsWith("dummy") ||
            name.startsWith("lo") ||
            name.startsWith("ipsec") ||
            name.startsWith("ppp") ||
            name.startsWith("sit") ||
            name.startsWith("gre") ||
            name.startsWith("v4-") ||
            name.startsWith("clat") ||
            name.startsWith("p2p") ||
            name.startsWith("r_rmnet") ||
            name.startsWith("rmnet_ipa") ||
            name.startsWith("epdg") ||
            name.startsWith("ims")

    override fun underNetworkExtension(): Boolean = false

    override fun underAppStore(): Boolean = false

    override fun includeAllNetworks(): Boolean = false

    override fun clearDNSCache() = Unit

    @Suppress("DEPRECATION")
    override fun readWIFIState(): WIFIState {
        val info: WifiInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val activeWifiInfo = runCatching {
                val active = connectivityManager.activeNetwork
                active?.let { connectivityManager.getNetworkCapabilities(it)?.transportInfo as? WifiInfo }
            }.getOrNull()
            activeWifiInfo ?: latestWifiInfo ?: applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo
        } else {
            applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo
        }
        if (info == null) return WIFIState("", "")
        val ssid = info.ssid?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() && !it.equals("<unknown ssid>", true) }
            ?: return WIFIState("", "")
        val bssid = info.bssid ?: ""
        return WIFIState(ssid, bssid)
    }

    override fun sendNotification(notification: io.nekohasekai.libbox.Notification) {
        val title = notification.title.ifEmpty { getString(R.string.app_name) }
        val body = notification.body
        commandServer?.writeMessage(LOG_LEVEL_INFO, "(notification) $title: $body")
    }

    override fun cancelNotification(identifier: String, typeID: Int) = Unit

    override fun startNeighborMonitor(listener: NeighborUpdateListenerRef?) = Unit

    override fun closeNeighborMonitor(listener: NeighborUpdateListenerRef?) = Unit

    override fun registerMyInterface(name: String) = Unit

    override fun usePlatformShell(): Boolean = false

    override fun checkPlatformShell() {
        throw UnsupportedOperationException("not supported")
    }

    override fun openShellSession(
        user: PlatformUser,
        command: String,
        environ: List<String>,
        term: String,
        rows: Int,
        cols: Int,
    ): ShellSession {
        throw UnsupportedOperationException("not supported")
    }

    override fun lookupUser(username: String): PlatformUser {
        throw UnsupportedOperationException("not supported")
    }

    override fun lookupSFTPServer(): String {
        throw UnsupportedOperationException("not supported")
    }

    override fun readSystemSSHHostKey(): String {
        throw UnsupportedOperationException("not supported")
    }

    override fun deviceHostname(): String = ""

    override fun usePlatformBridge(): Boolean = false

    override fun createBridge(options: BridgeOptions): BridgeSession {
        throw UnsupportedOperationException("not supported")
    }

    override fun usePlatformAutoRedirect(): Boolean = false

    override fun createAutoRedirect(options: ByteArray, handler: AutoRedirectHandlerRef?): AutoRedirectSession {
        throw UnsupportedOperationException("not supported")
    }

    // --- CommandServerHandler ---

    override fun serviceStop() {
        requestStop()
    }

    override fun serviceReload() {
        serviceScope.launch { reloadService() }
    }

    override fun getSystemProxyStatus(): SystemProxyStatus =
        SystemProxyStatus(
            available = true,
            enabled = prefs.isSystemProxyEnabled(),
        )

    override fun setSystemProxyEnabled(enabled: Boolean) {
        prefs.setSystemProxyEnabled(enabled)
    }

    override fun triggerNativeCrash() {
        throw RuntimeException("native crash triggered by command server")
    }

    override fun writeDebugMessage(message: String) {
        if (message.isNotEmpty()) {
            runCatching { commandServer?.writeMessage(LOG_LEVEL_DEBUG, message) }
        }
    }

    override fun connectSSHAgent(): Int {
        throw UnsupportedOperationException("not supported")
    }

    private fun writeServiceError(message: String) {
        runCatching { commandServer?.setError(message) }
        VpnController.writeServiceError(this, message)
    }

    companion object {
        const val ACTION_START = "com.zsheep.box.action.START"
        const val ACTION_STOP = "com.zsheep.box.action.STOP"
        const val ACTION_RELOAD = "com.zsheep.box.action.RELOAD"
        const val ACTION_FLUSH_DNS = "com.zsheep.box.action.FLUSH_DNS"
        private const val NOTIFICATION_ID = 1001
        private const val LOG_LEVEL_WARN = 3
        private const val LOG_LEVEL_INFO = 4
        private const val LOG_LEVEL_DEBUG = 5
        // Linux <net/if.h> interface flags (not exposed in public Android SDK OsConstants)
        private const val IFF_UP = 0x1
        private const val IFF_BROADCAST = 0x2
        private const val IFF_POINTOPOINT = 0x10
        private const val IFF_RUNNING = 0x40
        private const val IFF_MULTICAST = 0x1000

        private val EMPTY_BYTES = ByteArray(0)
        private val LAN_CIDRS = listOf(
            "10.0.0.0" to 8,
            "172.16.0.0" to 12,
            "192.168.0.0" to 16,
            "169.254.0.0" to 16,
            "100.64.0.0" to 10,
            "fc00::" to 7,
            "fe80::" to 10,
        )

        private data class CidrRange(
            val base: BigInteger,
            val prefixLen: Int,
            val bits: Int,
        ) {
            val end: BigInteger
                get() = base.add(BigInteger.ONE.shiftLeft(bits - prefixLen)).subtract(BigInteger.ONE)

            fun overlaps(other: CidrRange): Boolean =
                bits == other.bits && base <= other.end && other.base <= end

            fun subtract(cut: CidrRange): List<CidrRange> {
                if (!overlaps(cut)) return listOf(this)
                if (cut.base <= base && cut.end >= end) return emptyList()
                val out = ArrayList<CidrRange>()
                val stack = ArrayDeque<CidrRange>()
                stack.addLast(this)
                while (stack.isNotEmpty()) {
                    val cur = stack.removeLast()
                    if (!cur.overlaps(cut)) {
                        out.add(cur)
                        continue
                    }
                    if (cut.base <= cur.base && cut.end >= cur.end) {
                        continue
                    }
                    val nextLen = cur.prefixLen + 1
                    val halfSize = BigInteger.ONE.shiftLeft(cur.bits - nextLen)
                    val left = CidrRange(cur.base, nextLen, cur.bits)
                    val right = CidrRange(cur.base.add(halfSize), nextLen, cur.bits)
                    stack.addLast(right)
                    stack.addLast(left)
                }
                return out
            }

            fun toAddressPair(): Pair<String, Int>? {
                val byteLen = bits / 8
                val raw = base.toByteArray()
                val padded = ByteArray(byteLen)
                val copyLen = minOf(raw.size, byteLen)
                System.arraycopy(raw, raw.size - copyLen, padded, byteLen - copyLen, copyLen)
                val host = runCatching { InetAddress.getByAddress(padded).hostAddress }.getOrNull() ?: return null
                return host to prefixLen
            }
        }

        private fun parseCidrRange(addrStr: String, prefixLen: Int): CidrRange? {
            val addr = runCatching { InetAddress.getByName(addrStr) }.getOrNull() ?: return null
            val bytes = addr.address
            val bits = bytes.size * 8
            val clamped = prefixLen.coerceIn(0, bits)
            val raw = BigInteger(1, bytes)
            val shift = bits - clamped
            val base = raw.shiftRight(shift).shiftLeft(shift)
            return CidrRange(base = base, prefixLen = clamped, bits = bits)
        }

        private fun buildSafeLanExcludePrefixes(
            protectedV4: List<Pair<String, Int>>,
            protectedV6: List<Pair<String, Int>>,
        ): List<Pair<String, Int>> {
            val cutsV4 = protectedV4.mapNotNull { (ip, len) -> parseCidrRange(ip, len)?.takeIf { it.bits == 32 } }
            val cutsV6 = protectedV6.mapNotNull { (ip, len) -> parseCidrRange(ip, len)?.takeIf { it.bits == 128 } }
            val result = ArrayList<Pair<String, Int>>()
            for ((cidr, prefixLen) in LAN_CIDRS) {
                val initial = parseCidrRange(cidr, prefixLen) ?: continue
                val cuts = if (initial.bits == 32) cutsV4 else cutsV6
                var parts = listOf(initial)
                for (cut in cuts) {
                    if (parts.isEmpty()) break
                    val next = ArrayList<CidrRange>()
                    for (part in parts) {
                        next.addAll(part.subtract(cut))
                    }
                    parts = next
                }
                for (part in parts) {
                    part.toAddressPair()?.let { result.add(it) }
                }
            }
            return result
        }
    }
}
