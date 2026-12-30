package com.zsheep.box.service

import android.content.Context
import com.zsheep.box.data.prefs.ConnectionSort
import com.zsheep.box.data.prefs.ConnectionStateFilter
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.hotspot.ClashApiClient
import io.nekohasekai.libbox.CommandClient
import io.nekohasekai.libbox.CommandClientHandler
import io.nekohasekai.libbox.CommandClientOptions
import io.nekohasekai.libbox.ConnectionEvents
import io.nekohasekai.libbox.Connections
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LogIterator
import io.nekohasekai.libbox.OutboundGroupItemIterator
import io.nekohasekai.libbox.OutboundGroupIterator
import io.nekohasekai.libbox.StatusMessage
import io.nekohasekai.libbox.StringIterator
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
    private var rawClashConnections: List<ConnectionItemModel>? = null
    private var prevStatusTsMs: Long = 0L
    private var prevStatusUpTotal: Long = 0L
    private var prevStatusDownTotal: Long = 0L
    private var prevClashConnTsMs: Long = 0L
    private val prevClashConnTotals = HashMap<String, Pair<Long, Long>>()
    private var lastLogSignature: Pair<Long, Long> = -1L to -1L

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
        if (!forceReconnect && _isConnected.value && commandClient != null) return
        manualDisconnect = false
        reconnectJob?.cancel()
        reconnectJob = null
        if (forceReconnect) {
            runCatching { commandClient?.disconnect() }
            commandClient = null
            _isConnected.value = false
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
            val options = CommandClientOptions().apply {
                addCommand(
                    when (type) {
                        BoxCommandType.STATUS -> Libbox.CommandStatus
                        BoxCommandType.GROUPS -> Libbox.CommandGroup
                        BoxCommandType.LOG -> Libbox.CommandLog
                        BoxCommandType.CLASH_MODE -> Libbox.CommandClashMode
                        BoxCommandType.CONNECTIONS -> Libbox.CommandConnections
                    },
                )
                statusInterval = 2L * 1_000_000_000L
            }
            val client = Libbox.newCommandClient(HandlerImpl(), options) ?: return@launch
            for (i in 0 until 16) {
                if (!currentCoroutineContext().isActive || manualDisconnect) {
                    runCatching { client.disconnect() }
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
            runCatching { client.disconnect() }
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
        runCatching { commandClient?.disconnect() }
        commandClient = null
        _isConnected.value = false
        if (type == BoxCommandType.STATUS) {
            if (clearState) {
                _status.value = null
                prevStatusTsMs = 0L
                prevStatusUpTotal = 0L
                prevStatusDownTotal = 0L
            }
        } else if (type == BoxCommandType.CONNECTIONS) {
            if (clearState) {
                _activeConnectionCount.value = 0
                _connections.value = null
                synchronized(connectionsLock) {
                    rawConnections = null
                    rawClashConnections = null
                }
                prevClashConnTsMs = 0L
                prevClashConnTotals.clear()
            }
            speedTracker.reset(clearSpeed = clearState)
            if (clearState) {
                _proxyUplinkSpeed.value = 0L
                _proxyDownlinkSpeed.value = 0L
            }
        } else if (type == BoxCommandType.LOG && clearState) {
            lastLogSignature = -1L to -1L
        }
    }

    fun clearLogs() {
        _logList.value = emptyList()
    }

    fun clearObservedDNSCache() {
        dnsAggregator.clear()
        _dnsCacheRecords.value = emptyList()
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
            val msg = rawConnections ?: return
            _connections.value = convertFilteredConnections(msg)
        }
    }

    private suspend fun runSingleCorePollingLoop() {
        if (type == BoxCommandType.CONNECTIONS) {
            speedTracker.reset(clearSpeed = false)
        } else if (type == BoxCommandType.LOG) {
            lastLogSignature = -1L to -1L
        }
        _isConnected.value = true
        val pollIntervalMs = when (type) {
            BoxCommandType.STATUS, BoxCommandType.CONNECTIONS, BoxCommandType.LOG -> 1_500L
            BoxCommandType.GROUPS, BoxCommandType.CLASH_MODE -> 2_000L
        }
        while (currentCoroutineContext().isActive && (ClashApiClient.isActive() || VpnController.isRootSingleCoreActive())) {
            when (type) {
                BoxCommandType.STATUS -> pollClashStatus()
                BoxCommandType.GROUPS -> pollClashGroups()
                BoxCommandType.CLASH_MODE -> pollClashMode()
                BoxCommandType.CONNECTIONS -> pollClashConnections()
                BoxCommandType.LOG -> pollSingleCoreLogs()
            }
            delay(pollIntervalMs)
        }
        _isConnected.value = false
    }

    private suspend fun pollClashStatus() {
        val snap = ClashApiClient.getConnections() ?: return
        val now = System.currentTimeMillis()
        val upRate: Long
        val downRate: Long
        if (prevStatusTsMs > 0L && now > prevStatusTsMs) {
            val dtSec = (now - prevStatusTsMs) / 1000.0
            upRate = ((snap.uploadTotal - prevStatusUpTotal).coerceAtLeast(0L) / dtSec).toLong()
            downRate = ((snap.downloadTotal - prevStatusDownTotal).coerceAtLeast(0L) / dtSec).toLong()
        } else {
            upRate = 0L
            downRate = 0L
        }
        prevStatusTsMs = now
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

    private suspend fun pollClashGroups() {
        val fetched = ClashApiClient.getGroups() ?: return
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
        _groups.value = merged
    }

    private suspend fun pollClashMode() {
        val snap = ClashApiClient.getConfigSnapshot() ?: return
        if (snap.modes.isNotEmpty()) {
            _clashModeList.value = snap.modes
        }
        if (snap.currentMode.isNotEmpty()) {
            _clashMode.value = snap.currentMode
        }
    }

    private suspend fun pollClashConnections() {
        val snap = ClashApiClient.getConnections() ?: return
        val now = System.currentTimeMillis()
        val dtSec = if (prevClashConnTsMs > 0L && now > prevClashConnTsMs) {
            (now - prevClashConnTsMs) / 1000.0
        } else {
            0.0
        }
        val nextTotals = HashMap<String, Pair<Long, Long>>(snap.connections.size)
        val enriched = ArrayList<ConnectionItemModel>(snap.connections.size)
        val samples = ArrayList<ProxyConnectionSample>()
        val dnsItems = ArrayList<ObservedDnsInput>()
        var activeNonDns = 0

        for (conn in snap.connections) {
            val prev = prevClashConnTotals[conn.id]
            val upSpeed = if (dtSec > 0.0 && prev != null) {
                ((conn.uploadTotal - prev.first).coerceAtLeast(0L) / dtSec).toLong()
            } else {
                0L
            }
            val downSpeed = if (dtSec > 0.0 && prev != null) {
                ((conn.downloadTotal - prev.second).coerceAtLeast(0L) / dtSec).toLong()
            } else {
                0L
            }
            nextTotals[conn.id] = conn.uploadTotal to conn.downloadTotal
            val updated = conn.copy(uploadSpeed = upSpeed, downloadSpeed = downSpeed)
            enriched.add(updated)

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
            val domain = updated.domain.trim()
            if (domain.isNotEmpty()) {
                dnsItems.add(
                    ObservedDnsInput(
                        domain = domain,
                        target = ProxySpeedTracker.extractTargetAddress(updated.destination),
                        outbound = updated.outbound.ifEmpty { updated.outboundType },
                        rule = updated.rule,
                        timestampMs = if (updated.createdAtMs > 0L) updated.createdAtMs else now,
                    ),
                )
            }
        }

        prevClashConnTsMs = now
        prevClashConnTotals.clear()
        prevClashConnTotals.putAll(nextTotals)

        val speeds = speedTracker.update(samples)
        _activeConnectionCount.value = activeNonDns
        _proxyUplinkSpeed.value = speeds.uplinkSpeed
        _proxyDownlinkSpeed.value = speeds.downlinkSpeed
        if (dnsItems.isNotEmpty()) {
            _dnsCacheRecords.value = dnsAggregator.merge(dnsItems)
        }
        synchronized(connectionsLock) {
            rawClashConnections = enriched
            _connections.value = filterClashConnections(enriched)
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
        val comparator = when (connectionSort) {
            ConnectionSort.BY_DATE -> compareByDescending<ConnectionItemModel> { it.createdAtMs }
                .thenBy { it.id }
            ConnectionSort.BY_TRAFFIC -> compareByDescending<ConnectionItemModel> { it.uploadSpeed + it.downloadSpeed }
                .thenByDescending { it.createdAtMs }
                .thenBy { it.id }
            ConnectionSort.BY_TRAFFIC_TOTAL -> compareByDescending<ConnectionItemModel> { it.uploadTotal + it.downloadTotal }
                .thenByDescending { it.createdAtMs }
                .thenBy { it.id }
        }
        return base.sortedWith(comparator)
    }

    private fun pollSingleCoreLogs() {
        val file = VpnController.serviceLogFile(context)
        if (!file.exists() || !file.isFile) return
        val len = file.length()
        val mtime = file.lastModified()
        val sig = len to mtime
        if (sig == lastLogSignature) return
        lastLogSignature = sig
        val tail = runCatching {
            val maxBytes = 128L * 1024L
            val start = (len - maxBytes).coerceAtLeast(0L)
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                val buf = ByteArray((len - start).toInt())
                raf.readFully(buf)
                String(buf, Charsets.UTF_8)
            }
        }.getOrNull() ?: return
        val lines = tail
            .replace(ANSI_ESCAPE_REGEX, "")
            .lineSequence()
            .filter { it.isNotEmpty() }
            .toList()
        _logList.value = if (lines.size > logMaxLines) lines.takeLast(logMaxLines) else lines
    }

    companion object {
        private val ANSI_ESCAPE_REGEX = Regex("\u001B\\[[;\\d]*[A-Za-z]")
    }

    private fun convertFilteredConnections(message: Connections): List<ConnectionItemModel> {
        message.filterState(connectionStateFilter.value)
        when (connectionSort) {
            ConnectionSort.BY_DATE -> message.sortByDate()
            ConnectionSort.BY_TRAFFIC -> message.sortByTraffic()
            ConnectionSort.BY_TRAFFIC_TOTAL -> message.sortByTrafficTotal()
        }
        val iterator = message.iterator() ?: return emptyList()
        val list = ArrayList<ConnectionItemModel>()
        val seenIds = HashSet<String>()
        while (iterator.hasNext()) {
            val conn = iterator.next() ?: continue
            if (conn.outboundType.equals("dns", ignoreCase = true)) continue
            val rawId = conn.id?.trim().orEmpty()
            val stableId = rawId.ifEmpty {
                "conn:${conn.network.orEmpty()}:${conn.source.orEmpty()}:${conn.destination.orEmpty()}:${conn.createdAt}"
            }
            if (!seenIds.add(stableId)) continue
            val chainList = ArrayList<String>()
            val chainIter = conn.chain()
            while (chainIter != null && chainIter.hasNext()) {
                chainIter.next()?.let { chainList.add(it) }
            }
            list.add(
                ConnectionItemModel(
                    id = stableId,
                    inbound = conn.inbound ?: "",
                    inboundType = conn.inboundType ?: "",
                    ipVersion = conn.ipVersion,
                    network = conn.network ?: "",
                    source = conn.source ?: "",
                    destination = conn.destination ?: "",
                    domain = conn.domain ?: "",
                    displayDestination = conn.displayDestination() ?: conn.destination ?: "",
                    protocol = conn.protocol ?: "",
                    user = conn.user ?: "",
                    fromOutbound = conn.fromOutbound ?: "",
                    createdAtMs = conn.createdAt,
                    closedAtMs = if (conn.closedAt > 0L) conn.closedAt else null,
                    uploadSpeed = conn.uplink,
                    downloadSpeed = conn.downlink,
                    uploadTotal = conn.uplinkTotal,
                    downloadTotal = conn.downlinkTotal,
                    rule = conn.rule ?: "",
                    outbound = conn.outbound ?: "",
                    outboundType = conn.outboundType ?: "",
                    chain = chainList,
                ),
            )
        }
        val comparator = when (connectionSort) {
            ConnectionSort.BY_DATE -> compareByDescending<ConnectionItemModel> { it.createdAtMs }
                .thenBy { it.id }
            ConnectionSort.BY_TRAFFIC -> compareByDescending<ConnectionItemModel> { it.uploadSpeed + it.downloadSpeed }
                .thenByDescending { it.createdAtMs }
                .thenBy { it.id }
            ConnectionSort.BY_TRAFFIC_TOTAL -> compareByDescending<ConnectionItemModel> { it.uploadTotal + it.downloadTotal }
                .thenByDescending { it.createdAtMs }
                .thenBy { it.id }
        }
        return list.sortedWith(comparator)
    }

    private fun processConnections(message: Connections) {
        message.filterState(ConnectionStateFilter.ALL.value)
        val iter = message.iterator()
        var activeNonDns = 0
        val samples = ArrayList<ProxyConnectionSample>()
        val dnsItems = ArrayList<ObservedDnsInput>()

        while (iter != null && iter.hasNext()) {
            val conn = iter.next() ?: continue
            val outType = (conn.outboundType ?: "").trim().lowercase()
            val outName = (conn.outbound ?: "").trim().lowercase()
            if (conn.closedAt == 0L) {
                if (outType != "dns") activeNonDns++
                if (ProxySpeedTracker.isProxyOutbound(outType, outName)) {
                    samples.add(
                        ProxyConnectionSample(
                            id = conn.id ?: "",
                            uplinkTotal = maxOf(0L, conn.uplinkTotal),
                            downlinkTotal = maxOf(0L, conn.downlinkTotal),
                            createdAtMs = conn.createdAt,
                        ),
                    )
                }
            }
            val domain = (conn.domain ?: "").trim()
            if (domain.isNotEmpty()) {
                dnsItems.add(
                    ObservedDnsInput(
                        domain = domain,
                        target = ProxySpeedTracker.extractTargetAddress(conn.destination ?: ""),
                        outbound = conn.outbound?.ifEmpty { conn.outboundType } ?: "",
                        rule = conn.rule ?: "",
                        timestampMs = if (conn.createdAt > 0L) conn.createdAt else System.currentTimeMillis(),
                    ),
                )
            }
        }

        val speeds = speedTracker.update(samples)
        _activeConnectionCount.value = activeNonDns
        _proxyUplinkSpeed.value = speeds.uplinkSpeed
        _proxyDownlinkSpeed.value = speeds.downlinkSpeed
        if (dnsItems.isNotEmpty()) {
            _dnsCacheRecords.value = dnsAggregator.merge(dnsItems)
        }
        rawConnections = message
        _connections.value = convertFilteredConnections(message)
    }

    private inner class HandlerImpl : CommandClientHandler {
        override fun connected() {
            runCatching {
                if (type == BoxCommandType.LOG) {
                    _logList.value = emptyList()
                } else if (type == BoxCommandType.CONNECTIONS) {
                    synchronized(connectionsLock) {
                        rawConnections = Libbox.newConnections()
                    }
                    speedTracker.reset(clearSpeed = false)
                }
                _isConnected.value = true
            }.onFailure { t ->
                android.util.Log.w("BoxCommandClient", "connected($type) error: ${t.message}", t)
            }
        }

        override fun disconnected(message: String?) {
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
            _logList.value = emptyList()
        }

        override fun writeLogs(messageList: LogIterator?) {
            if (messageList == null) return
            runCatching {
                val incoming = ArrayList<String>()
                while (messageList.hasNext()) {
                    val entry = messageList.next() ?: continue
                    entry.message?.takeIf { it.isNotEmpty() }?.let { incoming.add(it) }
                }
                if (incoming.isEmpty()) return@runCatching
                val merged = (_logList.value + incoming)
                _logList.value = if (merged.size > logMaxLines) {
                    merged.takeLast(logMaxLines)
                } else {
                    merged
                }
            }.onFailure { t ->
                android.util.Log.w("BoxCommandClient", "writeLogs error: ${t.message}", t)
            }
        }

        override fun writeStatus(message: StatusMessage?) {
            runCatching {
                if (message == null) {
                    _status.value = null
                    return@runCatching
                }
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

        override fun writeGroups(groups: OutboundGroupIterator?) {
            if (groups == null) return
            runCatching {
                val next = ArrayList<OutboundGroupModel>()
                while (groups.hasNext()) {
                    val g = groups.next() ?: continue
                    val items = ArrayList<OutboundGroupItemModel>()
                    val itemIter = g.items
                    while (itemIter != null && itemIter.hasNext()) {
                        val item = itemIter.next() ?: continue
                        items.add(
                            OutboundGroupItemModel(
                                tag = item.tag ?: "",
                                type = item.type ?: "",
                                urlTestTimeMs = item.urlTestTime * 1000L,
                                urlTestDelay = item.urlTestDelay,
                            ),
                        )
                    }
                    val rawTag = g.tag ?: ""
                    val rawSelected = g.selected ?: ""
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
                            type = g.type ?: "",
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

        override fun writeOutbounds(message: OutboundGroupItemIterator?) = Unit

        override fun initializeClashMode(modeList: StringIterator?, currentMode: String?) {
            runCatching {
                val modes = ArrayList<String>()
                while (modeList != null && modeList.hasNext()) {
                    modeList.next()?.let { modes.add(it) }
                }
                _clashModeList.value = modes
                _clashMode.value = currentMode ?: ""
            }.onFailure { t ->
                android.util.Log.w("BoxCommandClient", "initializeClashMode error: ${t.message}", t)
            }
        }

        override fun updateClashMode(newMode: String?) {
            if (newMode != null) _clashMode.value = newMode
        }

        override fun writeConnectionEvents(events: ConnectionEvents?) {
            if (events == null) return
            runCatching {
                synchronized(connectionsLock) {
                    val container = rawConnections ?: Libbox.newConnections().also { rawConnections = it }
                    container.applyEvents(events)
                    processConnections(container)
                }
            }.onFailure { t ->
                android.util.Log.w("BoxCommandClient", "writeConnectionEvents error: ${t.message}", t)
            }
        }
    }
}
