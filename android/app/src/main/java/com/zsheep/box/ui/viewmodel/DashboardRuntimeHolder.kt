package com.zsheep.box.ui.viewmodel

import android.content.Context
import com.zsheep.box.data.db.ProfileEntity
import com.zsheep.box.data.db.ProfileRepository
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.hotspot.ClashApiClient
import com.zsheep.box.model.ConfigJSONHelper
import com.zsheep.box.model.MitMSettings
import com.zsheep.box.model.SurgeStyleStore
import com.zsheep.box.service.BoxCommandClient
import com.zsheep.box.service.BoxCommandType
import com.zsheep.box.service.VpnConnectionState
import com.zsheep.box.service.VpnController
import com.zsheep.box.subnet.SubnetPolicyStore
import io.nekohasekai.libbox.newStandaloneCommandClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class DashboardProfileMeta(
    val selectedProfile: ProfileEntity? = null,
    val allProfiles: List<ProfileEntity> = emptyList(),
    val routeRulesCount: Int = 0,
    val groupIcons: Map<String, String> = emptyMap(),
    val mitmSettings: MitMSettings = MitMSettings(),
    val rewriteRulesCount: Int = 0,
    val rewriteHistoryCount: Int = 0,
)

class DashboardRuntimeHolder(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = SharedPreferencesStore.getInstance(appContext)
    private val profileRepo = ProfileRepository(appContext)
    private val surgeStore = SurgeStyleStore.getInstance(appContext)
    private val subnetStore = SubnetPolicyStore.getInstance(appContext)

    @Volatile
    private var isForeground = true

    private val subscriptionLock = Any()
    private var clashModeRefCount: Int = 0
    private var groupsRefCount: Int = 0
    private var logsRefCount: Int = 0
    private var connectionsDetailRefCount: Int = 0

    private val keepAlivePredicate: () -> Boolean = {
        isForeground && VpnController.status.value == VpnConnectionState.STARTED
    }

    val statusClient = BoxCommandClient(appContext, BoxCommandType.STATUS, shouldKeepConnected = keepAlivePredicate)
    val clashModeClient = BoxCommandClient(appContext, BoxCommandType.CLASH_MODE, shouldKeepConnected = keepAlivePredicate)
    val connectionsClient = BoxCommandClient(
        appContext,
        BoxCommandType.CONNECTIONS,
        shouldKeepConnected = keepAlivePredicate,
        enableObservedDNS = true,
    )
    val groupsClient = BoxCommandClient(appContext, BoxCommandType.GROUPS, shouldKeepConnected = keepAlivePredicate)
    val logClient = BoxCommandClient(
        appContext,
        BoxCommandType.LOG,
        logMaxLines = prefs.getMaxLogLines(),
        shouldKeepConnected = keepAlivePredicate,
    )

    private val _profileMeta = MutableStateFlow(DashboardProfileMeta())
    val profileMeta: StateFlow<DashboardProfileMeta> = _profileMeta.asStateFlow()

    init {
        scope.launch {
            profileRepo.observeProfiles().collectLatest { list ->
                refreshMeta(list)
            }
        }
        scope.launch {
            prefs.selectedProfileIdFlow.collectLatest {
                refreshMeta(profileRepo.list())
            }
        }
        scope.launch {
            prefs.profileUpdateSignal.collectLatest {
                refreshMeta(profileRepo.list())
            }
        }
        scope.launch {
            VpnController.status.collectLatest { state ->
                when (state) {
                    VpnConnectionState.STARTED -> if (isForeground) connectAll(forceReconnect = true)
                    VpnConnectionState.REASSERTING, VpnConnectionState.STOPPING -> disconnectAll(clearState = false)
                    VpnConnectionState.STOPPED -> disconnectAll(clearState = true)
                    VpnConnectionState.STARTING -> Unit
                }
            }
        }
    }

    suspend fun refreshMeta(knownProfiles: List<ProfileEntity>? = null) = withContext(Dispatchers.IO) {
        val list = knownProfiles ?: profileRepo.list()
        var selectedId = prefs.getSelectedProfileId()
        var selected = list.firstOrNull { it.id == selectedId }
        if (selected == null && list.isNotEmpty()) {
            selected = list.first()
            prefs.setSelectedProfileId(selected.id)
            selectedId = selected.id
        }
        if (selected == null) {
            _profileMeta.value = DashboardProfileMeta(allProfiles = list)
            return@withContext
        }
        val raw = runCatching { selected.readContent() }.getOrDefault("{}")
        val summary = ConfigJSONHelper.summary(raw, selected.id, surgeStore, subnetStore)
        val groupMeta = surgeStore.groupMetadata(selected.id)
        val icons = groupMeta.mapValues { it.value.icon }.filterValues { it.isNotBlank() }
        val mitm = surgeStore.mitmSettings(selected.id)
        val rewriteCount = surgeStore.rewriteRules(selected.id).size
        val historyCount = surgeStore.rewriteHistory(selected.id).size
        _profileMeta.value = DashboardProfileMeta(
            selectedProfile = selected,
            allProfiles = list,
            routeRulesCount = summary.rulesCount,
            groupIcons = icons,
            mitmSettings = mitm,
            rewriteRulesCount = rewriteCount,
            rewriteHistoryCount = historyCount,
        )
    }

    fun onForegroundResume() {
        isForeground = true
        if (VpnController.status.value == VpnConnectionState.STARTED) {
            connectAll()
        }
        scope.launch { refreshMeta() }
    }

    fun onBackgroundStop() {
        isForeground = false
        // Preserve displayed values (clearState = false) while pausing background polling sockets
        disconnectAll(clearState = false)
        scope.launch { ClashApiClient.closeIdleSockets() }
    }

    fun onTrimMemory(level: Int) {
        logClient.clearLogs()
        connectionsClient.clearObservedDNSCache()
        if (!isForeground && level >= android.content.ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
            disconnectAll(clearState = true)
        }
    }

    fun retainClashMode() {
        val shouldConnect = synchronized(subscriptionLock) {
            clashModeRefCount++
            clashModeRefCount == 1 && isForeground && VpnController.status.value == VpnConnectionState.STARTED
        }
        if (shouldConnect) {
            clashModeClient.connect()
        }
    }

    fun releaseClashMode() {
        val shouldDisconnect = synchronized(subscriptionLock) {
            if (clashModeRefCount <= 0) {
                false
            } else {
                clashModeRefCount--
                clashModeRefCount == 0
            }
        }
        if (shouldDisconnect) {
            clashModeClient.disconnect(clearState = false)
        }
    }

    fun retainGroups() {
        val shouldConnect = synchronized(subscriptionLock) {
            groupsRefCount++
            groupsRefCount == 1 && isForeground && VpnController.status.value == VpnConnectionState.STARTED
        }
        if (shouldConnect) {
            groupsClient.connect()
        }
    }

    fun releaseGroups() {
        val shouldDisconnect = synchronized(subscriptionLock) {
            if (groupsRefCount <= 0) {
                false
            } else {
                groupsRefCount--
                groupsRefCount == 0
            }
        }
        if (shouldDisconnect) {
            groupsClient.disconnect(clearState = false)
        }
    }

    fun retainLogs() {
        val shouldConnect = synchronized(subscriptionLock) {
            logsRefCount++
            logsRefCount == 1 && isForeground && VpnController.status.value == VpnConnectionState.STARTED
        }
        if (shouldConnect) {
            logClient.connect()
        }
    }

    fun releaseLogs() {
        val shouldDisconnect = synchronized(subscriptionLock) {
            if (logsRefCount <= 0) {
                false
            } else {
                logsRefCount--
                logsRefCount == 0
            }
        }
        if (shouldDisconnect) {
            logClient.disconnect(clearState = false)
        }
    }

    fun retainConnectionsDetail() {
        val shouldActivate = synchronized(subscriptionLock) {
            connectionsDetailRefCount++
            connectionsDetailRefCount == 1
        }
        if (shouldActivate) {
            connectionsClient.setConnectionsDetailActive(true)
        }
    }

    fun releaseConnectionsDetail() {
        val shouldDeactivate = synchronized(subscriptionLock) {
            if (connectionsDetailRefCount <= 0) {
                false
            } else {
                connectionsDetailRefCount--
                connectionsDetailRefCount == 0
            }
        }
        if (shouldDeactivate) {
            connectionsClient.setConnectionsDetailActive(false)
        }
    }

    fun connectAll(forceReconnect: Boolean = false) {
        val connectClashMode: Boolean
        val connectGroups: Boolean
        val connectLogs: Boolean
        val detailActive: Boolean
        synchronized(subscriptionLock) {
            connectClashMode = clashModeRefCount > 0
            connectGroups = groupsRefCount > 0
            connectLogs = logsRefCount > 0
            detailActive = connectionsDetailRefCount > 0
        }
        statusClient.connect(forceReconnect = forceReconnect)
        if (connectClashMode) {
            clashModeClient.connect(forceReconnect = forceReconnect)
        }
        connectionsClient.setConnectionsDetailActive(detailActive)
        connectionsClient.connect(forceReconnect = forceReconnect)
        if (connectGroups) {
            groupsClient.connect(forceReconnect = forceReconnect)
        }
        if (connectLogs) {
            logClient.connect(forceReconnect = forceReconnect)
        }
    }

    fun disconnectAll(clearState: Boolean) {
        // Keep page ref-counts intact so returning to foreground restores active page subscriptions.
        statusClient.disconnect(clearState = clearState)
        clashModeClient.disconnect(clearState = clearState)
        connectionsClient.disconnect(clearState = clearState)
        groupsClient.disconnect(clearState = clearState)
        logClient.disconnect(clearState = clearState)
    }

    fun selectProfile(profile: ProfileEntity) {
        scope.launch {
            prefs.setSelectedProfileId(profile.id)
            refreshMeta()
            if (VpnController.status.value == VpnConnectionState.STARTED) {
                VpnController.reloadService()
            }
        }
    }

    fun setClashMode(mode: String) {
        scope.launch {
            if (ClashApiClient.isActive()) {
                val res = ClashApiClient.setClashMode(mode)
                if (res.ok) {
                    clashModeClient.updateLocalClashMode(mode)
                }
                return@launch
            }
            runCatching { newStandaloneCommandClient()?.use { it.setClashMode(mode) } }
                .onSuccess { result ->
                    if (result != null) {
                        runCatching { newStandaloneCommandClient()?.use { it.closeConnections() } }
                    }
                }
        }
    }

    fun selectOutbound(groupTag: String, outboundTag: String) {
        scope.launch {
            if (ClashApiClient.isActive()) {
                val res = ClashApiClient.selectOutbound(groupTag, outboundTag)
                if (res.ok) {
                    groupsClient.markGroupSelected(groupTag, outboundTag)
                }
                return@launch
            }
            runCatching {
                newStandaloneCommandClient()?.use { it.selectOutbound(groupTag, outboundTag) }
            }.onSuccess { result ->
                if (result != null) {
                    // Close active sockets explicitly after group switch so the new node takes effect immediately.
                    runCatching { newStandaloneCommandClient()?.use { it.closeConnections() } }
                    groupsClient.markGroupSelected(groupTag, outboundTag)
                }
            }
        }
    }

    fun urlTest(groupTag: String) {
        scope.launch {
            if (ClashApiClient.isActive()) {
                ClashApiClient.urlTestGroup(groupTag)
                return@launch
            }
            runCatching { newStandaloneCommandClient()?.use { it.urlTest(groupTag) } }
        }
    }

    fun closeConnection(connectionId: String) {
        scope.launch {
            if (ClashApiClient.isActive()) {
                ClashApiClient.closeConnection(connectionId)
                return@launch
            }
            runCatching { newStandaloneCommandClient()?.use { it.closeConnection(connectionId) } }
        }
    }

    fun closeAllConnections() {
        scope.launch {
            if (ClashApiClient.isActive()) {
                ClashApiClient.closeAllConnections()
                return@launch
            }
            runCatching { newStandaloneCommandClient()?.use { it.closeConnections() } }
        }
    }

    fun toggleMitM(enabled: Boolean) {
        scope.launch {
            val pid = _profileMeta.value.selectedProfile?.id ?: return@launch
            val current = surgeStore.mitmSettings(pid)
            surgeStore.saveMitMSettings(current.copy(enabled = enabled), pid)
            prefs.notifyProfileUpdated()
            refreshMeta()
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: DashboardRuntimeHolder? = null

        fun getInstanceIfCreated(): DashboardRuntimeHolder? = INSTANCE

        fun getInstance(context: Context): DashboardRuntimeHolder =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: DashboardRuntimeHolder(context.applicationContext).also { INSTANCE = it }
            }
    }
}
