package com.zsheep.box.service

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import io.nekohasekai.libbox.Libbox
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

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

    @Volatile
    internal var activeService: BoxVpnService? = null

    internal fun updateStatus(state: VpnConnectionState) {
        _status.value = state
    }

    internal fun setError(message: String?) {
        _lastError.value = message
    }

    fun clearError() {
        _lastError.value = null
    }

    /**
     * Checks VPN consent via VpnService.prepare(). If consent is required, returns the system
     * Intent to launch via ActivityResultLauncher; otherwise starts BoxVpnService directly and returns null.
     */
    fun start(context: Context): Intent? {
        val app = context.applicationContext
        val prepareIntent = VpnService.prepare(app)
        if (prepareIntent != null) {
            return prepareIntent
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

    fun flushDnsCache() {
        val service = activeService
        if (service != null) {
            service.flushDnsCache()
        } else {
            runCatching { Libbox.newStandaloneCommandClient()?.serviceReload() }
        }
    }

    suspend fun reloadSubnetPolicies(): String {
        val service = activeService ?: return "stopped"
        return service.reloadSubnetPolicies()
    }

    fun serviceLogFile(context: Context): File =
        File(File(context.applicationContext.filesDir, "libbox").apply { mkdirs() }, "stderr.log")

    fun readServiceError(): String? =
        runCatching { Libbox.readServiceError()?.value?.takeIf { it.isNotEmpty() } }.getOrNull()
}
