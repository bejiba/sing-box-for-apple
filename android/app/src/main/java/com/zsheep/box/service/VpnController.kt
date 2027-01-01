package com.zsheep.box.service

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.hotspot.HotspotRuntimeState
import com.zsheep.box.hotspot.HotspotShareMode
import com.zsheep.box.hotspot.RootHotspotManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.RandomAccessFile

enum class VpnConnectionState {
    STOPPED,
    STARTING,
    STARTED,
    STOPPING,
    REASSERTING,
    ;

    val isActive: Boolean
        get() = this == STARTED || this == REASSERTING

    val isConnectedOrBusy: Boolean
        get() = this != STOPPED
}

object VpnController {
    private val _status = MutableStateFlow(VpnConnectionState.STOPPED)
    val status: StateFlow<VpnConnectionState> = _status.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _hotspotState = MutableStateFlow(HotspotRuntimeState())
    val hotspotState: StateFlow<HotspotRuntimeState> = _hotspotState.asStateFlow()

    @Volatile
    internal var activeService: BoxVpnService? = null

    internal fun updateStatus(state: VpnConnectionState) {
        _status.value = state
    }

    internal fun setError(message: String?) {
        _lastError.value = message
    }

    internal fun updateHotspotState(state: HotspotRuntimeState) {
        _hotspotState.value = state
    }

    fun clearError() {
        _lastError.value = null
    }

    fun isRootSingleCoreMode(context: Context): Boolean {
        val prefs = SharedPreferencesStore.getInstance(context.applicationContext)
        return prefs.isHotspotShareEnabled() && prefs.getHotspotShareMode() == HotspotShareMode.ROOT_DIRECT_TPROXY
    }

    fun isRootSingleCoreActive(): Boolean = activeService?.isSingleCoreActive() == true

    fun readSingleCoreRandomApiSecret(): String? = activeService?.readSingleCoreRandomApiSecret()

    /**
     * Checks VPN consent via VpnService.prepare() for standard libbox / non-single-core modes.
     * Single-core ROOT_DIRECT_TPROXY bypasses Android VpnService entirely.
     */
    fun start(context: Context): Intent? {
        val app = context.applicationContext
        if (!isRootSingleCoreMode(app)) {
            val prepareIntent = VpnService.prepare(app)
            if (prepareIntent != null) {
                return prepareIntent
            }
        }
        startPrepared(app)
        return null
    }

    fun startPrepared(context: Context) {
        val app = context.applicationContext
        _lastError.value = null
        updateStatus(VpnConnectionState.STARTING)
        val intent = Intent(app, BoxVpnService::class.java).apply {
            action = BoxVpnService.ACTION_START
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            app.startForegroundService(intent)
        } else {
            app.startService(intent)
        }
    }

    fun stop(context: Context) {
        val app = context.applicationContext
        val service = activeService
        if (service != null) {
            service.requestStop()
            return
        }
        updateStatus(VpnConnectionState.STOPPED)
        app.stopService(Intent(app, BoxVpnService::class.java))
    }

    fun toggle(context: Context): Intent? {
        return if (_status.value.isConnectedOrBusy) {
            stop(context)
            null
        } else {
            start(context)
        }
    }

    suspend fun reloadService() {
        val service = activeService ?: return
        service.reloadService()
    }

    fun resetLogs() {
        activeService?.resetLog()
    }

    fun flushDnsCache() {
        activeService?.flushDnsCache()
    }

    suspend fun reloadSubnetPolicies(): String {
        val service = activeService ?: return "stopped"
        return service.reloadSubnetPolicies()
    }

    suspend fun refreshHotspotState(context: Context, probeRoot: Boolean = true): HotspotRuntimeState {
        val service = activeService
        if (service != null) {
            return service.refreshHotspotState(probeRoot = probeRoot)
        }
        val mgr = RootHotspotManager(context.applicationContext)
        val state = mgr.refreshState(vpnActive = false, probeRoot = probeRoot)
        updateHotspotState(state)
        return state
    }

    suspend fun cleanupHotspotRules(context: Context): String {
        val service = activeService
        if (service != null) {
            return service.cleanupHotspotRules()
        }
        val mgr = RootHotspotManager(context.applicationContext)
        val msg = mgr.forceCleanupResiduals()
        updateHotspotState(mgr.state.value)
        return msg
    }

    fun serviceErrorFile(context: Context): File =
        File(File(context.applicationContext.filesDir, "libbox").apply { mkdirs() }, "service_error.txt")

    fun writeServiceError(context: Context, message: String) {
        _lastError.value = message
        runCatching { serviceErrorFile(context).writeText(message, Charsets.UTF_8) }
    }

    fun clearServiceError(context: Context) {
        _lastError.value = null
        runCatching { serviceErrorFile(context).delete() }
    }

    fun serviceLogFile(context: Context): File {
        val app = context.applicationContext
        val svc = activeService
        if (svc?.isSingleCoreActive() == true) {
            return svc.singleCoreLogFile()
        }
        val crashLog = File(File(app.filesDir, "working").apply { mkdirs() }, "CrashReport-SFA.log")
        if (crashLog.exists()) return crashLog
        return File(File(app.filesDir, "libbox").apply { mkdirs() }, "stderr.log")
    }

    fun readServiceError(context: Context? = null): String? {
        val svc = activeService
        if (svc?.isSingleCoreActive() == true) {
            return svc.readSingleCoreError()
        }
        _lastError.value?.takeIf { it.isNotEmpty() }?.let { return it }
        val ctx = context?.applicationContext ?: svc?.applicationContext ?: return null
        return runCatching {
            val f = serviceErrorFile(ctx)
            if (!f.exists()) return@runCatching null
            val len = f.length()
            if (len <= 0L) return@runCatching null
            val maxBytes = 64 * 1024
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
            String(bytes, offset, bytes.size - offset, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }
}
