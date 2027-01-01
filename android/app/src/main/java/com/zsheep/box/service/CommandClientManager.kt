package com.zsheep.box.service

import android.content.Context
import android.os.SystemClock
import com.zsheep.box.data.prefs.ConnectionSort
import com.zsheep.box.data.prefs.ConnectionStateFilter
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.hotspot.ClashApiClient
import com.zsheep.box.hotspot.ClashConnectionsSnapshot
import io.nekohasekai.libbox.CommandClashMode
import io.nekohasekai.libbox.CommandClient
import io.nekohasekai.libbox.CommandClientHandler
import io.nekohasekai.libbox.CommandClientOptions
import io.nekohasekai.libbox.CommandConnections
import io.nekohasekai.libbox.CommandGroup
import io.nekohasekai.libbox.CommandLog
import io.nekohasekai.libbox.CommandStatus
import io.nekohasekai.libbox.ConnectionEvents
import io.nekohasekai.libbox.ConnectionSortByDate
import io.nekohasekai.libbox.ConnectionStateAll
import io.nekohasekai.libbox.Connections
import io.nekohasekai.libbox.LogEntry
import io.nekohasekai.libbox.OutboundGroup
import io.nekohasekai.libbox.OutboundGroupItem
import io.nekohasekai.libbox.StatusMessage
import io.nekohasekai.libbox.newCommandClient
import io.nekohasekai.libbox.newConnections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class StatusSnapshot(
    val memoryBytes: Long = 0L,
    val goroutines: Int = 0,
    val connectionsIn: Int = 0,
    val connectionsOut: Int = 0,
    val trafficAvailable: Boolean = false,
    val uplink: Long = 0L,
    val downlink: Long = 0L,
    val uplinkTotal: Long = 0L,
    val downlinkTotal: Long = 0L,
)

data class ConnectionItemModel(
    val id: String,
    val inbound: String,
    val inboundType: String,
    val ipVersion: Int,
    val network: String,
    val source: String,
    val destination: String,
    val domain: String,
    val displayDestination: String,
    val protocol: String,
    val user: String,
    val fromOutbound: String,
    val createdAtMs: Long,
    val closedAtMs: Long?,
    val uploadSpeed: Long,
    val downloadSpeed: Long,
    val uploadTotal: Long,
    val downloadTotal: Long,
    val rule: String,
    val outbound: String,
    val outboundType: String,
    val chain: List<String>,
) {
    fun matchesSearch(query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return true
        return domain.lowercase().contains(q) ||
            destination.lowercase().contains(q) ||
            source.lowercase().contains(q) ||
            outbound.lowercase().contains(q) ||
            rule.lowercase().contains(q) ||
            network.lowercase().contains(q) ||
            protocol.lowercase().contains(q)
    }
}

data class OutboundGroupItemModel(
    val tag: String,
    val type: String,
    val urlTestTimeMs: Long,
    val urlTestDelay: Int,
)

data class OutboundGroupModel(
    val tag: String,
    val type: String,
    val selected: String,
    val selectable: Boolean,
    val isExpand: Boolean,
    val items: List<OutboundGroupItemModel>,
)

enum class BoxCommandType {
    STATUS,
    GROUPS,
    LOG,
    CLASH_MODE,
    CONNECTIONS,
}

class BoxCommandClient(
    private val context: Context,
    private val type: BoxCommandType,
    private val logMaxLines: Int = 300,
    private val initialStateFilter: ConnectionStateFilter? = null,
    private val shouldKeepConnected: (() -> Boolean)? = null,
    private val enableObservedDNS: Boolean = false,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = SharedPreferencesStore.getInstance(context)
    private val speedTracker = ProxySpeedTracker()
    private val dnsAggregator = DNSCacheAggregator(maxEntries = 500)

    @Volatile
    private var commandClient: CommandClient? = null
    private var connectJob: Job? = null
    private var reconnectJob: Job? = null
    @Volatile
    private var manualDisconnect: Boolean = false
    private val connectionsLock = Any()
    private var rawConnections: Connections? = null
    private var rawCoreConnections: List<ConnectionItemModel>? = null
    private var rawClashConnections: List<ConnectionItemModel>? = null
    private val connectionsDetailActive = AtomicBoolean(false)
    private var prevStatusTsMs: Long = 0L
    private var prevStatusUpTotal: Long = 0L
    private var prevStatusDownTotal: Long = 0L
    private var prevClashConnTsMs: Long = 0L
    private var clashTotalsCurrent = HashMap<String, Pair<Long, Long>>()
    private var clashTotalsScratch = HashMap<String, Pair<Long, Long>>()

    private val logLock = Any()
    private val logBuffer = ArrayDeque<String>(logMaxLines.coerceAtLeast(1))
    private var logGeneration: Long = 0L
    private var lastLogEmitMs: Long = 0L
    private var logFlushJob: Job? = null
    private var lastLogReadOffset: Long = 0L
    private var partialLogLine: String = ""

    @Volatile
    private var dnsCacheDetailActive: Boolean = false
    private var lastDnsEmitMs: Long = 0L

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _status = MutableStateFlow<StatusSnapshot?>(null)
    val status: StateFlow<StatusSnapshot?> = _status.asStateFlow()

    private val _groups = MutableStateFlow<List<OutboundGroupModel>?>(null)
    val groups: StateFlow<List<OutboundGroupModel>?> = _groups.asStateFlow()
    private val recentSelections = ConcurrentHashMap<String, Pair<String, Long>>()

    private val _logList = MutableStateFlow<List<String>>(emptyList())
    val logList: StateFlow<List<String>> = _logList.asStateFlow()

    private val _clashModeList = MutableStateFlow<List<String>>(emptyList())
    val clashModeList: StateFlow<List<String>> = _clashModeList.asStateFlow()

    private val _clashMode = MutableStateFlow("")
    val clashMode: StateFlow<String> = _clashMode.asStateFlow()

    private val _connections = MutableStateFlow<List<ConnectionItemModel>?>(null)
    val connections: StateFlow<List<ConnectionItemModel>?> = _connections.asStateFlow()

    private val _activeConnectionCount = MutableStateFlow(0)
    val activeConnectionCount: StateFlow<Int> = _activeConnectionCount.asStateFlow()

    private val _proxyUplinkSpeed = MutableStateFlow(0L)
    val proxyUplinkSpeed: StateFlow<Long> = _proxyUplinkSpeed.asStateFlow()

    private val _proxyDownlinkSpeed = MutableStateFlow(0L)
    val proxyDownlinkSpeed: StateFlow<Long> = _proxyDownlinkSpeed.asStateFlow()

    private val _dnsCacheRecords = MutableStateFlow<List<DNSCacheRecord>>(emptyList())
    val dnsCacheRecords: StateFlow<List<DNSCacheRecord>> = _dnsCacheRecords.asStateFlow()

    private val _observedDnsCount = MutableStateFlow(0)
    val observedDnsCount: StateFlow<Int> = _observedDnsCount.asStateFlow()

    var connectionStateFilter: ConnectionStateFilter = initialStateFilter ?: prefs.getConnectionStateFilter()
        set(value) {
            field = value
            if (initialStateFilter == null) prefs.setConnectionStateFilter(value)
            filterConnectionsNow()
        }

    var connectionSort: ConnectionSort = prefs.getConnectionSort()
        set(value) {
            field = value
            prefs.setConnectionSort(value)
            filterConnectionsNow()
        }

    fun connect(forceReconnect: Boolean = false) {
        if (!forceReconnect && _isConnected.value && (commandClient != null || connectJob?.isActive == true)) return
        manualDisconnect = false
        reconnectJob?.cancel()
        reconnectJob = null
        if (forceReconnect) {
            val prevClient = commandClient
            commandClient = null
            _isConnected.value = false
            if (prevClient != null) {
                scope.launch {
                    prevClient.use { runCatching { it.disconnect() } }
                }
            }
        }
        connectJob?.cancel()
        connectJob = scope.launch {
            if (type == BoxCommandType.CONNECTIONS) {
                if (initialStateFilter == null) connectionStateFilter = prefs.getConnectionStateFilter()
                connectionSort = prefs.getConnectionSort()
            }
            if (ClashApiClient.isActive() || VpnController.isRootSingleCoreActive()) {
                runSingleCorePollingLoop()
                return@launch
            }
            val options = CommandClientOptions(
                commands = listOf(
                    when (type) {
                        BoxCommandType.STATUS -> CommandStatus
                        BoxCommandType.GROUPS -> CommandGroup
                        BoxCommandType.LOG -> CommandLog
                        BoxCommandType.CLASH_MODE -> CommandClashMode
                        BoxCommandType.CONNECTIONS -> CommandConnections
                    },
                ),
                statusInterval = 2L * 1_000_000_000L,
            )
            val client = newCommandClient(HandlerImpl(), options) ?: return@launch
            for (i in 0 until 16) {
                if (!currentCoroutineContext().isActive || manualDisconnect) {
                    client.use { runCatching { it.disconnect() } }
                    return@launch
                }
                delay((100L + i * 50L).coerceAtMost(500L))
                try {
                    client.connect()
                    commandClient = client
                    return@launch
                } catch (t: Throwable) {
                    if (i == 15) {
                        android.util.Log.w("BoxCommandClient", "connect($type) failed after retries: ${t.message}")
                    }
                }
            }
            client.use { runCatching { it.disconnect() } }
            scheduleReconnectIfNeeded()
        }
    }

    private fun scheduleReconnectIfNeeded() {
        if (manualDisconnect) return
        if (shouldKeepConnected?.invoke() != true) return
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            delay(600L)
            if (!manualDisconnect && shouldKeepConnected?.invoke() == true && !_isConnected.value) {
                connect(forceReconnect = true)
            }
        }
    }

    fun disconnect(clearState: Boolean = false) {
        manualDisconnect = true
        reconnectJob?.cancel()
        reconnectJob = null
        connectJob?.cancel()
        connectJob = null
        val prevClient = commandClient
        commandClient = null
        if (prevClient != null) {
            scope.launch {
                prevClient.use { runCatching { it.disconnect() } }
            }
        }
        _isConnected.value = false
        if (type == BoxCommandType.STATUS) {
            ClashConnectionsHub.unsubscribe(this)
            if (clearState) {
                _status.value = null
                resetStatusBaseline()
            }
        } else if (type == BoxCommandType.CONNECTIONS) {
            ClashConnectionsHub.unsubscribe(this)
            if (clearState) {
                _activeConnectionCount.value = 0
                _connections.value = null
                synchronized(connectionsLock) {
                    runCatching { rawConnections?.close() }
                    rawConnections = null
                    rawCoreConnections = null
                    rawClashConnections = null
                    resetClashConnectionBaselineLocked()
                }
            }
            speedTracker.reset(clearSpeed = clearState)
            if (clearState) {
                _proxyUplinkSpeed.value = 0L
                _proxyDownlinkSpeed.value = 0L
            }
        } else if (type == BoxCommandType.LOG && clearState) {
            clearLogBuffer()
        }
    }

    private fun resetStatusBaseline() {
        prevStatusTsMs = 0L
        prevStatusUpTotal = 0L
        prevStatusDownTotal = 0L
    }

    private fun resetClashConnectionBaselineLocked() {
        prevClashConnTsMs = 0L
        clashTotalsCurrent.clear()
        clashTotalsScratch.clear()
    }

    private fun clearLogBuffer() {
        synchronized(logLock) {
            logGeneration++
            logFlushJob?.cancel()
            logFlushJob = null
            logBuffer.clear()
            lastLogEmitMs = 0L
            lastLogReadOffset = 0L
            partialLogLine = ""
        }
        _logList.value = emptyList()
    }

    fun clearLogs() {
        clearLogBuffer()
    }

    fun setConnectionsDetailActive(active: Boolean) {
        val prev = connectionsDetailActive.getAndSet(active)
        if (prev == active) return
        if (active) {
            synchronized(connectionsLock) {
                val clashList = rawClashConnections
                if (clashList != null) {
                    _connections.value = filterClashConnections(clashList)
                    return
                }
                val coreList = rawCoreConnections
                if (coreList != null) {
                    _connections.value = filterCoreConnections(coreList)
                    return
                }
                val raw = rawConnections ?: return
                val built = runCatching { buildCoreConnectionModels(raw) }.getOrNull() ?: return
                rawCoreConnections = built
                _connections.value = filterCoreConnections(built)
            }
        } else {
            synchronized(connectionsLock) {
                resetClashConnectionBaselineLocked()
            }
        }
    }

    fun setDnsCacheDetailActive(active: Boolean) {
        dnsCacheDetailActive = active
        if (active && enableObservedDNS) {
            lastDnsEmitMs = SystemClock.elapsedRealtime()
            _dnsCacheRecords.value = dnsAggregator.snapshot()
        } else if (!active) {
            lastDnsEmitMs = 0L
            _dnsCacheRecords.value = emptyList()
        }
    }

    fun clearObservedDNSCache() {
        dnsAggregator.clear()
        lastDnsEmitMs = 0L
        _observedDnsCount.value = 0
        _dnsCacheRecords.value = emptyList()
    }

    private fun recordObservedDns(dnsItems: List<ObservedDnsInput>) {
        if (!enableObservedDNS || dnsItems.isEmpty()) return
        val domainCount = dnsAggregator.mergeItems(dnsItems)
        _observedDnsCount.value = domainCount
        if (dnsCacheDetailActive) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastDnsEmitMs >= 1_500L || _dnsCacheRecords.value.isEmpty()) {
                lastDnsEmitMs = now
                _dnsCacheRecords.value = dnsAggregator.snapshot()
            }
        }
    }

    fun markGroupSelected(groupTag: String, outboundTag: String) {
        recentSelections[groupTag] = outboundTag to (System.currentTimeMillis() + 3_000L)
        val current = _groups.value ?: return
        _groups.value = current.map { group ->
            if (group.tag == groupTag) group.copy(selected = outboundTag) else group
        }
    }

    fun updateLocalClashMode(mode: String) {
        _clashMode.value = mode
    }

    fun filterConnectionsNow() {
        synchronized(connectionsLock) {
            val clashList = rawClashConnections
            if (clashList != null) {
                _connections.value = filterClashConnections(clashList)
                return
            }
            val coreList = rawCoreConnections ?: return
            _connections.value = filterCoreConnections(coreList)
        }
    }

    private suspend fun runSingleCorePollingLoop() {
        if (type == BoxCommandType.STATUS || type == BoxCommandType.CONNECTIONS) {
            if (type == BoxCommandType.STATUS) {
                resetStatusBaseline()
            } else {
                speedTracker.reset(clearSpeed = false)
                synchronized(connectionsLock) { resetClashConnectionBaselineLocked() }
            }
            _isConnected.value = true
            val hubEnded = CompletableDeferred<Unit>()
            ClashConnectionsHub.subscribe(
                owner = this,
                onSnapshot = { snap, elapsedMs ->
                    if (type == BoxCommandType.STATUS) {
                        handleClashStatusSnapshot(snap, elapsedMs)
                    } else {
                        handleClashConnectionsSnapshot(snap, elapsedMs)
                    }
                },
                onInactive = {
                    if (type == BoxCommandType.STATUS) {
                        resetStatusBaseline()
                    } else {
                        synchronized(connectionsLock) { resetClashConnectionBaselineLocked() }
                    }
                    hubEnded.complete(Unit)
                },
            )
            try {
                hubEnded.await()
            } finally {
                ClashConnectionsHub.unsubscribe(this)
                _isConnected.value = false
            }
            return
        }

        if (type == BoxCommandType.LOG) {
            clearLogBuffer()
        }
        _isConnected.value = true
        val basePollIntervalMs = when (type) {
            BoxCommandType.LOG -> 1_500L
            BoxCommandType.GROUPS -> 3_000L
            BoxCommandType.CLASH_MODE -> 5_000L
            BoxCommandType.STATUS, BoxCommandType.CONNECTIONS -> ClashConnectionsHub.BASE_POLL_INTERVAL_MS
        }
        val maxBackoffMs = 30_000L
        var currentDelayMs = basePollIntervalMs
        while (currentCoroutineContext().isActive && (ClashApiClient.isActive() || VpnController.isRootSingleCoreActive())) {
            val ok = when (type) {
                BoxCommandType.GROUPS -> pollClashGroups()
                BoxCommandType.CLASH_MODE -> pollClashMode()
                BoxCommandType.LOG -> {
                    pollSingleCoreLogs()
                    true
                }
                BoxCommandType.STATUS, BoxCommandType.CONNECTIONS -> true
            }
            currentDelayMs = if (ok) {
                basePollIntervalMs
            } else {
                (currentDelayMs * 2L).coerceAtMost(maxBackoffMs)
            }
            delay(currentDelayMs)
        }
        _isConnected.value = false
    }

    private fun handleClashStatusSnapshot(snap: ClashConnectionsSnapshot, elapsedMs: Long) {
        val upRate = ClashConnectionsHub.computeRatePerSec(
            prevTotal = prevStatusUpTotal,
            currentTotal = snap.uploadTotal,
            prevElapsedMs = prevStatusTsMs,
            currentElapsedMs = elapsedMs,
        )
        val downRate = ClashConnectionsHub.computeRatePerSec(
            prevTotal = prevStatusDownTotal,
            currentTotal = snap.downloadTotal,
            prevElapsedMs = prevStatusTsMs,
            currentElapsedMs = elapsedMs,
        )
        prevStatusTsMs = elapsedMs
        prevStatusUpTotal = snap.uploadTotal
        prevStatusDownTotal = snap.downloadTotal
        val count = snap.connections.count { !it.outboundType.equals("dns", ignoreCase = true) }
        _status.value = StatusSnapshot(
            memoryBytes = snap.memoryBytes,
            goroutines = 0,
            connectionsIn = count,
            connectionsOut = count,
            trafficAvailable = true,
            uplink = upRate,
            downlink = downRate,
            uplinkTotal = snap.uploadTotal,
            downlinkTotal = snap.downloadTotal,
        )
    }

    private suspend fun pollClashGroups(): Boolean {
        val fetched = ClashApiClient.getGroups() ?: return false
        val now = System.currentTimeMillis()
        val merged = fetched.map { group ->
            val pending = recentSelections[group.tag]
            val effectiveSelected = if (pending != null) {
                val (pendingTag, expireAt) = pending
                if (group.selected == pendingTag || now >= expireAt) {
                    recentSelections.remove(group.tag)
                    group.selected
                } else {
                    pendingTag
                }
            } else {
                group.selected
            }
            if (effectiveSelected != group.selected) group.copy(selected = effectiveSelected) else group
        }
        if (_groups.value != merged) {
            _groups.value = merged
        }
        return true
    }

    private suspend fun pollClashMode(): Boolean {
        val snap = ClashApiClient.getConfigSnapshot() ?: return false
        if (snap.modes.isNotEmpty()) {
            _clashModeList.value = snap.modes
        }
        if (snap.currentMode.isNotEmpty()) {
            _clashMode.value = snap.currentMode
        }
        return true
    }

    private fun handleClashConnectionsSnapshot(snap: ClashConnectionsSnapshot, elapsedMs: Long) {
        val buildDetail = ClashConnectionsHub.shouldBuildConnectionDetail(connectionsDetailActive.get())
        val samples = ArrayList<ProxyConnectionSample>()
        val dnsItems = if (enableObservedDNS) ArrayList<ObservedDnsInput>() else null
        val wallNowMs = if (dnsItems != null) System.currentTimeMillis() else 0L
        val enriched = if (buildDetail) ArrayList<ConnectionItemModel>(snap.connections.size) else null
        var activeNonDns = 0

        if (buildDetail) {
            synchronized(connectionsLock) {
                val prevTs = prevClashConnTsMs
                clashTotalsScratch.clear()
                for (conn in snap.connections) {
                    val prev = clashTotalsCurrent[conn.id]
                    val upSpeed = if (prev != null) {
                        ClashConnectionsHub.computeRatePerSec(prev.first, conn.uploadTotal, prevTs, elapsedMs)
                    } else {
                        0L
                    }
                    val downSpeed = if (prev != null) {
                        ClashConnectionsHub.computeRatePerSec(prev.second, conn.downloadTotal, prevTs, elapsedMs)
                    } else {
                        0L
                    }
                    clashTotalsScratch[conn.id] = conn.uploadTotal to conn.downloadTotal
                    val updated = conn.copy(uploadSpeed = upSpeed, downloadSpeed = downSpeed)
                    enriched!!.add(updated)

                    val outType = updated.outboundType.trim().lowercase()
                    val outName = updated.outbound.trim().lowercase()
                    if (outType != "dns") activeNonDns++
                    if (ProxySpeedTracker.isProxyOutbound(outType, outName)) {
                        samples.add(
                            ProxyConnectionSample(
                                id = updated.id,
                                uplinkTotal = maxOf(0L, updated.uploadTotal),
                                downlinkTotal = maxOf(0L, updated.downloadTotal),
                                createdAtMs = updated.createdAtMs,
                            ),
                        )
                    }
                    if (dnsItems != null) {
                        val domain = updated.domain.trim()
                        if (domain.isNotEmpty()) {
                            dnsItems.add(
                                ObservedDnsInput(
                                    domain = domain,
                                    target = ProxySpeedTracker.extractTargetAddress(updated.destination),
                                    outbound = updated.outbound.ifEmpty { updated.outboundType },
                                    rule = updated.rule,
                                    timestampMs = if (updated.createdAtMs > 0L) updated.createdAtMs else wallNowMs,
                                ),
                            )
                        }
                    }
                }
                prevClashConnTsMs = elapsedMs
                val prevTotals = clashTotalsCurrent
                clashTotalsCurrent = clashTotalsScratch
                clashTotalsScratch = prevTotals
                clashTotalsScratch.clear()

                rawClashConnections = enriched
                _connections.value = filterClashConnections(enriched!!)
            }
        } else {
            for (conn in snap.connections) {
                val outType = conn.outboundType.trim().lowercase()
                val outName = conn.outbound.trim().lowercase()
                if (outType != "dns") activeNonDns++
                if (ProxySpeedTracker.isProxyOutbound(outType, outName)) {
                    samples.add(
                        ProxyConnectionSample(
                            id = conn.id,
                            uplinkTotal = maxOf(0L, conn.uploadTotal),
                            downlinkTotal = maxOf(0L, conn.downloadTotal),
                            createdAtMs = conn.createdAtMs,
                        ),
                    )
                }
                if (dnsItems != null) {
                    val domain = conn.domain.trim()
                    if (domain.isNotEmpty()) {
                        dnsItems.add(
                            ObservedDnsInput(
                                domain = domain,
                                target = ProxySpeedTracker.extractTargetAddress(conn.destination),
                                outbound = conn.outbound.ifEmpty { conn.outboundType },
                                rule = conn.rule,
                                timestampMs = if (conn.createdAtMs > 0L) conn.createdAtMs else wallNowMs,
                            ),
                        )
                    }
                }
            }
            synchronized(connectionsLock) {
                rawClashConnections = snap.connections
            }
        }

        val speeds = speedTracker.update(samples)
        _activeConnectionCount.value = activeNonDns
        _proxyUplinkSpeed.value = speeds.uplinkSpeed
        _proxyDownlinkSpeed.value = speeds.downlinkSpeed
        if (dnsItems != null && dnsItems.isNotEmpty()) {
            recordObservedDns(dnsItems)
        }
    }

    private fun filterClashConnections(list: List<ConnectionItemModel>): List<ConnectionItemModel> {
        if (connectionStateFilter == ConnectionStateFilter.CLOSED) {
            return emptyList()
        }
        val seenIds = HashSet<String>(list.size)
        val base = ArrayList<ConnectionItemModel>(list.size)
        for (item in list) {
            if (item.outboundType.equals("dns", ignoreCase = true)) continue
            val stableId = item.id.ifBlank {
                "clash:${item.network}:${item.source}:${item.destination}:${item.createdAtMs}"
            }
            if (!seenIds.add(stableId)) continue
            base.add(if (stableId == item.id) item else item.copy(id = stableId))
        }
        return base.sortedWith(connectionComparator())
    }

    private fun filterCoreConnections(list: List<ConnectionItemModel>): List<ConnectionItemModel> {
        val base = when (connectionStateFilter) {
            ConnectionStateFilter.ALL -> list
            ConnectionStateFilter.ACTIVE -> list.filter { it.closedAtMs == null }
            ConnectionStateFilter.CLOSED -> list.filter { it.closedAtMs != null }
        }
        return base.sortedWith(connectionComparator())
    }

    private fun connectionComparator(): Comparator<ConnectionItemModel> = when (connectionSort) {
        ConnectionSort.BY_DATE -> compareByDescending<ConnectionItemModel> { it.createdAtMs }
            .thenBy { it.id }
        ConnectionSort.BY_TRAFFIC -> compareByDescending<ConnectionItemModel> { it.uploadSpeed + it.downloadSpeed }
            .thenByDescending { it.createdAtMs }
            .thenBy { it.id }
        ConnectionSort.BY_TRAFFIC_TOTAL -> compareByDescending<ConnectionItemModel> { it.uploadTotal + it.downloadTotal }
            .thenByDescending { it.createdAtMs }
            .thenBy { it.id }
    }

    private fun stripAnsiFast(text: String): String =
        if (text.indexOf('\u001B') >= 0) ANSI_ESCAPE_REGEX.replace(text, "") else text

    private fun pollSingleCoreLogs() {
        val file = VpnController.serviceLogFile(context)
        if (!file.exists() || !file.isFile) return

        val snapshotOffset: Long
        val snapshotPartial: String
        val snapshotGen: Long
        synchronized(logLock) {
            snapshotOffset = lastLogReadOffset
            snapshotPartial = partialLogLine
            snapshotGen = logGeneration
        }

        // Perform all file IO, UTF-8 alignment, line splitting, and ANSI stripping outside logLock.
        val len = file.length()
        if (len == snapshotOffset) return

        var effectiveOffset = snapshotOffset
        var effectivePartial = snapshotPartial
        var truncated = false
        var jumpedToTail = false
        if (len < effectiveOffset) {
            effectiveOffset = 0L
            effectivePartial = ""
            truncated = true
        }
        if (effectiveOffset == 0L && len > 128L * 1024L) {
            effectiveOffset = len - 128L * 1024L
            jumpedToTail = true
        }

        val toRead = (len - effectiveOffset).coerceAtMost(128L * 1024L).toInt()
        if (toRead <= 0) {
            if (truncated) {
                synchronized(logLock) {
                    if (logGeneration != snapshotGen) return
                    lastLogReadOffset = effectiveOffset
                    partialLogLine = ""
                    logBuffer.clear()
                    _logList.value = emptyList()
                }
            }
            return
        }

        val bytes = runCatching {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(effectiveOffset)
                val buf = ByteArray(toRead)
                raf.readFully(buf)
                buf
            }
        }.getOrNull() ?: return

        val newOffset = effectiveOffset + toRead
        var byteOffset = 0
        if (jumpedToTail) {
            while (byteOffset < bytes.size && (bytes[byteOffset].toInt() and 0xC0) == 0x80) {
                byteOffset++
            }
        }
        val chunk = String(bytes, byteOffset, bytes.size - byteOffset, Charsets.UTF_8)
        val combined = if (effectivePartial.isEmpty()) chunk else effectivePartial + chunk
        val endsWithNewline = combined.endsWith('\n')
        val splitLines = combined.split('\n')
        val nextPartial = if (endsWithNewline) "" else splitLines.lastOrNull().orEmpty()
        val completeCount = if (endsWithNewline) splitLines.size else (splitLines.size - 1).coerceAtLeast(0)
        val cleanedLines = ArrayList<String>(completeCount)
        for (i in 0 until completeCount) {
            val cleaned = stripAnsiFast(splitLines[i].trimEnd('\r'))
            if (cleaned.isNotEmpty()) {
                cleanedLines.add(cleaned)
            }
        }

        synchronized(logLock) {
            if (logGeneration != snapshotGen) return
            lastLogReadOffset = newOffset
            partialLogLine = nextPartial
            var changed = truncated
            if (truncated) {
                logBuffer.clear()
            }
            val maxCapacity = logMaxLines.coerceAtLeast(1)
            for (cleaned in cleanedLines) {
                if (logBuffer.size >= maxCapacity) {
                    logBuffer.removeFirst()
                }
                logBuffer.addLast(cleaned)
                changed = true
            }
            if (changed) {
                _logList.value = logBuffer.toList()
            }
        }
    }

    companion object {
        private val ANSI_ESCAPE_REGEX = Regex("\u001B\\[[;\\d]*[A-Za-z]")
        private const val LOG_EMIT_THROTTLE_MS = 150L
    }

    private fun buildCoreConnectionModels(message: Connections): List<ConnectionItemModel> {
        val page = message.query(ConnectionStateAll.toInt(), ConnectionSortByDate.toInt(), "", 0)
        val allModels = ArrayList<ConnectionItemModel>(page.items.size)
        val seenIds = HashSet<String>(page.items.size)
        for (conn in page.items) {
            val outType = conn.outboundType.trim().lowercase()
            if (outType == "dns") continue
            val rawId = conn.id.trim()
            val stableId = rawId.ifEmpty {
                "conn:${conn.network}:${conn.source}:${conn.destination}:${conn.createdAt}"
            }
            if (!seenIds.add(stableId)) continue
            allModels.add(
                ConnectionItemModel(
                    id = stableId,
                    inbound = conn.inbound,
                    inboundType = conn.inboundType,
                    ipVersion = conn.ipVersion,
                    network = conn.network,
                    source = conn.source,
                    destination = conn.destination,
                    domain = conn.domain,
                    displayDestination = conn.displayDestination.ifEmpty { conn.destination },
                    protocol = conn.protocol,
                    user = conn.user,
                    fromOutbound = conn.fromOutbound,
                    createdAtMs = conn.createdAt,
                    closedAtMs = if (conn.closedAt > 0L) conn.closedAt else null,
                    uploadSpeed = conn.uplink,
                    downloadSpeed = conn.downlink,
                    uploadTotal = conn.uplinkTotal,
                    downloadTotal = conn.downlinkTotal,
                    rule = conn.rule,
                    outbound = conn.outbound,
                    outboundType = conn.outboundType,
                    chain = conn.chain,
                ),
            )
        }
        return allModels
    }

    private fun processConnections(message: Connections) {
        val buildDetail = ClashConnectionsHub.shouldBuildConnectionDetail(connectionsDetailActive.get())
        val page = message.query(ConnectionStateAll.toInt(), ConnectionSortByDate.toInt(), "", 0)
        var activeNonDns = 0
        val samples = ArrayList<ProxyConnectionSample>()
        val dnsItems = if (enableObservedDNS) ArrayList<ObservedDnsInput>() else null
        val allModels = if (buildDetail) ArrayList<ConnectionItemModel>(page.items.size) else null
        val seenIds = if (buildDetail) HashSet<String>(page.items.size) else null
        val nowMs = System.currentTimeMillis()

        for (conn in page.items) {
            val outType = conn.outboundType.trim().lowercase()
            val outName = conn.outbound.trim().lowercase()
            if (conn.closedAt == 0L) {
                if (outType != "dns") activeNonDns++
                if (ProxySpeedTracker.isProxyOutbound(outType, outName)) {
                    samples.add(
                        ProxyConnectionSample(
                            id = conn.id,
                            uplinkTotal = maxOf(0L, conn.uplinkTotal),
                            downlinkTotal = maxOf(0L, conn.downlinkTotal),
                            createdAtMs = conn.createdAt,
                        ),
                    )
                }
            }
            if (dnsItems != null) {
                val domain = conn.domain.trim()
                if (domain.isNotEmpty()) {
                    dnsItems.add(
                        ObservedDnsInput(
                            domain = domain,
                            target = ProxySpeedTracker.extractTargetAddress(conn.destination),
                            outbound = conn.outbound.ifEmpty { conn.outboundType },
                            rule = conn.rule,
                            timestampMs = if (conn.createdAt > 0L) conn.createdAt else nowMs,
                        ),
                    )
                }
            }
            if (!buildDetail || outType == "dns") continue
            val rawId = conn.id.trim()
            val stableId = rawId.ifEmpty {
                "conn:${conn.network}:${conn.source}:${conn.destination}:${conn.createdAt}"
            }
            if (!seenIds!!.add(stableId)) continue
            allModels!!.add(
                ConnectionItemModel(
                    id = stableId,
                    inbound = conn.inbound,
                    inboundType = conn.inboundType,
                    ipVersion = conn.ipVersion,
                    network = conn.network,
                    source = conn.source,
                    destination = conn.destination,
                    domain = conn.domain,
                    displayDestination = conn.displayDestination.ifEmpty { conn.destination },
                    protocol = conn.protocol,
                    user = conn.user,
                    fromOutbound = conn.fromOutbound,
                    createdAtMs = conn.createdAt,
                    closedAtMs = if (conn.closedAt > 0L) conn.closedAt else null,
                    uploadSpeed = conn.uplink,
                    downloadSpeed = conn.downlink,
                    uploadTotal = conn.uplinkTotal,
                    downloadTotal = conn.downlinkTotal,
                    rule = conn.rule,
                    outbound = conn.outbound,
                    outboundType = conn.outboundType,
                    chain = conn.chain,
                ),
            )
        }

        val speeds = speedTracker.update(samples)
        _activeConnectionCount.value = activeNonDns
        _proxyUplinkSpeed.value = speeds.uplinkSpeed
        _proxyDownlinkSpeed.value = speeds.downlinkSpeed
        if (dnsItems != null && dnsItems.isNotEmpty()) {
            recordObservedDns(dnsItems)
        }
        rawConnections = message
        if (buildDetail) {
            rawCoreConnections = allModels
            _connections.value = filterCoreConnections(allModels!!)
        } else {
            rawCoreConnections = null
        }
    }

    private inner class HandlerImpl : CommandClientHandler {
        override fun connected() {
            runCatching {
                if (type == BoxCommandType.LOG) {
                    clearLogBuffer()
                } else if (type == BoxCommandType.CONNECTIONS) {
                    synchronized(connectionsLock) {
                        runCatching { rawConnections?.close() }
                        rawConnections = newConnections()
                        rawCoreConnections = null
                    }
                    speedTracker.reset(clearSpeed = false)
                }
                _isConnected.value = true
            }.onFailure { t ->
                android.util.Log.w("BoxCommandClient", "connected($type) error: ${t.message}", t)
            }
        }

        override fun disconnected(message: String) {
            runCatching {
                commandClient = null
                _isConnected.value = false
                if (type == BoxCommandType.STATUS) {
                    _status.value = null
                } else if (type == BoxCommandType.CONNECTIONS) {
                    _activeConnectionCount.value = 0
                    speedTracker.reset(clearSpeed = true)
                    _proxyUplinkSpeed.value = 0L
                    _proxyDownlinkSpeed.value = 0L
                }
                scheduleReconnectIfNeeded()
            }.onFailure { t ->
                android.util.Log.w("BoxCommandClient", "disconnected($type) error: ${t.message}", t)
            }
        }

        override fun setDefaultLogLevel(level: Int) = Unit

        override fun clearLogs() {
            clearLogBuffer()
        }

        override fun writeLogs(messageList: List<LogEntry>) {
            runCatching {
                val maxCapacity = logMaxLines.coerceAtLeast(1)
                synchronized(logLock) {
                    var added = false
                    for (entry in messageList) {
                        val raw = entry.message
                        if (raw.isEmpty()) continue
                        val clean = stripAnsiFast(raw)
                        if (clean.isEmpty()) continue
                        if (logBuffer.size >= maxCapacity) {
                            logBuffer.removeFirst()
                        }
                        logBuffer.addLast(clean)
                        added = true
                    }
                    if (!added) return@runCatching
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastLogEmitMs >= LOG_EMIT_THROTTLE_MS) {
                        lastLogEmitMs = now
                        logFlushJob?.cancel()
                        logFlushJob = null
                        _logList.value = logBuffer.toList()
                    } else if (logFlushJob?.isActive != true) {
                        val expectedGen = logGeneration
                        logFlushJob = scope.launch {
                            delay(LOG_EMIT_THROTTLE_MS)
                            synchronized(logLock) {
                                if (logGeneration != expectedGen) return@synchronized
                                lastLogEmitMs = SystemClock.elapsedRealtime()
                                _logList.value = logBuffer.toList()
                            }
                        }
                    }
                }
            }.onFailure { t ->
                android.util.Log.w("BoxCommandClient", "writeLogs error: ${t.message}", t)
            }
        }

        override fun writeStatus(message: StatusMessage) {
            runCatching {
                _status.value = StatusSnapshot(
                    memoryBytes = message.memory,
                    goroutines = message.goroutines,
                    connectionsIn = message.connectionsIn,
                    connectionsOut = message.connectionsOut,
                    trafficAvailable = message.trafficAvailable,
                    uplink = message.uplink,
                    downlink = message.downlink,
                    uplinkTotal = message.uplinkTotal,
                    downlinkTotal = message.downlinkTotal,
                )
            }.onFailure { t ->
                android.util.Log.w("BoxCommandClient", "writeStatus error: ${t.message}", t)
            }
        }

        override fun writeGroups(groups: List<OutboundGroup>) {
            runCatching {
                val next = ArrayList<OutboundGroupModel>(groups.size)
                for (g in groups) {
                    val items = g.items.map { item ->
                        OutboundGroupItemModel(
                            tag = item.tag,
                            type = item.type,
                            urlTestTimeMs = item.urlTestTime * 1000L,
                            urlTestDelay = item.urlTestDelay,
                        )
                    }
                    val rawTag = g.tag
                    val rawSelected = g.selected
                    val pending = recentSelections[rawTag]
                    val effectiveSelected = if (pending != null) {
                        val (pendingTag, expireAt) = pending
                        if (rawSelected == pendingTag || System.currentTimeMillis() >= expireAt) {
                            recentSelections.remove(rawTag)
                            rawSelected
                        } else {
                            pendingTag
                        }
                    } else {
                        rawSelected
                    }
                    next.add(
                        OutboundGroupModel(
                            tag = rawTag,
                            type = g.type,
                            selected = effectiveSelected,
                            selectable = g.selectable,
                            isExpand = g.isExpand,
                            items = items,
                        ),
                    )
                }
                _groups.value = next
            }.onFailure { t ->
                android.util.Log.w("BoxCommandClient", "writeGroups error: ${t.message}", t)
            }
        }

        override fun writeOutbounds(message: List<OutboundGroupItem>) = Unit

        override fun initializeClashMode(modeList: List<String>, currentMode: String) {
            runCatching {
                _clashModeList.value = modeList
                _clashMode.value = currentMode
            }.onFailure { t ->
                android.util.Log.w("BoxCommandClient", "initializeClashMode error: ${t.message}", t)
            }
        }

        override fun updateClashMode(newMode: String) {
            _clashMode.value = newMode
        }

        override fun writeConnectionEvents(events: ConnectionEvents?) {
            events?.use { pending ->
                runCatching {
                    synchronized(connectionsLock) {
                        val container = rawConnections ?: newConnections()?.also { rawConnections = it } ?: return@runCatching
                        container.applyEvents(pending)
                        processConnections(container)
                    }
                }.onFailure { t ->
                    android.util.Log.w("BoxCommandClient", "writeConnectionEvents error: ${t.message}", t)
                }
            }
        }
    }
}
