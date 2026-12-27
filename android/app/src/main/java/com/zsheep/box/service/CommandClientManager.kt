package com.zsheep.box.service

import android.content.Context
import com.zsheep.box.data.prefs.ConnectionSort
import com.zsheep.box.data.prefs.ConnectionStateFilter
import com.zsheep.box.data.prefs.SharedPreferencesStore
import io.nekohasekai.libbox.CommandClient
import io.nekohasekai.libbox.CommandClientHandler
import io.nekohasekai.libbox.CommandClientOptions
import io.nekohasekai.libbox.Connections
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.OutboundGroupIterator
import io.nekohasekai.libbox.StatusMessage
import io.nekohasekai.libbox.StringIterator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = SharedPreferencesStore.getInstance(context)
    private val speedTracker = ProxySpeedTracker()
    private val dnsAggregator = DNSCacheAggregator(maxEntries = 500)

    private var commandClient: CommandClient? = null
    private var connectJob: Job? = null
    private var rawConnections: Connections? = null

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

    fun connect() {
        if (_isConnected.value) return
        connectJob?.cancel()
        connectJob = scope.launch {
            if (type == BoxCommandType.CONNECTIONS) {
                if (initialStateFilter == null) connectionStateFilter = prefs.getConnectionStateFilter()
                connectionSort = prefs.getConnectionSort()
            }
            val options = CommandClientOptions().apply {
                command = when (type) {
                    BoxCommandType.STATUS -> Libbox.CommandStatus
                    BoxCommandType.GROUPS -> Libbox.CommandGroup
                    BoxCommandType.LOG -> Libbox.CommandLog
                    BoxCommandType.CLASH_MODE -> Libbox.CommandClashMode
                    BoxCommandType.CONNECTIONS -> Libbox.CommandConnections
                }
                statusInterval = 2L * 1_000_000_000L
            }
            val client = Libbox.newCommandClient(HandlerImpl(), options) ?: return@launch
            for (i in 0 until 10) {
                delay(100L + i * 50L)
                try {
                    client.connect()
                    commandClient = client
                    return@launch
                } catch (_: Throwable) {
                }
            }
            runCatching { client.disconnect() }
        }
    }

    fun disconnect(clearState: Boolean = false) {
        connectJob?.cancel()
        connectJob = null
        runCatching { commandClient?.disconnect() }
        commandClient = null
        _isConnected.value = false
        if (type == BoxCommandType.STATUS) {
            if (clearState) _status.value = null
        } else if (type == BoxCommandType.CONNECTIONS) {
            if (clearState) {
                _activeConnectionCount.value = 0
                _connections.value = null
                rawConnections = null
            }
            speedTracker.reset(clearSpeed = clearState)
            if (clearState) {
                _proxyUplinkSpeed.value = 0L
                _proxyDownlinkSpeed.value = 0L
            }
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

    fun filterConnectionsNow() {
        val msg = rawConnections ?: return
        _connections.value = convertFilteredConnections(msg)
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
        while (iterator.hasNext()) {
            val conn = iterator.next() ?: continue
            if (conn.outboundType.equals("dns", ignoreCase = true)) continue
            val chainList = ArrayList<String>()
            val chainIter = conn.chain()
            while (chainIter != null && chainIter.hasNext()) {
                chainIter.next()?.let { chainList.add(it) }
            }
            list.add(
                ConnectionItemModel(
                    id = conn.id ?: "",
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
        return list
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
            if (type == BoxCommandType.LOG) {
                _logList.value = emptyList()
            } else if (type == BoxCommandType.CONNECTIONS) {
                speedTracker.reset(clearSpeed = false)
            }
            _isConnected.value = true
        }

        override fun disconnected(message: String?) {
            _isConnected.value = false
            if (type == BoxCommandType.STATUS) {
                _status.value = null
            } else if (type == BoxCommandType.CONNECTIONS) {
                _activeConnectionCount.value = 0
                speedTracker.reset(clearSpeed = true)
                _proxyUplinkSpeed.value = 0L
                _proxyDownlinkSpeed.value = 0L
            }
        }

        override fun clearLogs() {
            _logList.value = emptyList()
        }

        override fun writeLogs(messageList: StringIterator?) {
            if (messageList == null) return
            val incoming = ArrayList<String>()
            while (messageList.hasNext()) {
                messageList.next()?.let { incoming.add(it) }
            }
            if (incoming.isEmpty()) return
            val merged = (_logList.value + incoming)
            _logList.value = if (merged.size > logMaxLines) {
                merged.takeLast(logMaxLines)
            } else {
                merged
            }
        }

        override fun writeStatus(message: StatusMessage?) {
            if (message == null) {
                _status.value = null
                return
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
        }

        override fun writeGroups(groups: OutboundGroupIterator?) {
            if (groups == null) return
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
        }

        override fun initializeClashMode(modeList: StringIterator?, currentMode: String?) {
            val modes = ArrayList<String>()
            while (modeList != null && modeList.hasNext()) {
                modeList.next()?.let { modes.add(it) }
            }
            _clashModeList.value = modes
            _clashMode.value = currentMode ?: ""
        }

        override fun updateClashMode(newMode: String?) {
            if (newMode != null) _clashMode.value = newMode
        }

        override fun writeConnections(message: Connections?) {
            if (message != null) processConnections(message)
        }
    }
}
