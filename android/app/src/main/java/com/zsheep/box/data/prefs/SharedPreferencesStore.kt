package com.zsheep.box.data.prefs

import android.content.Context
import android.content.SharedPreferences
import com.zsheep.box.hotspot.HotspotShareConfig
import com.zsheep.box.hotspot.HotspotShareMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ConnectionStateFilter(val value: Int) {
    ALL(0),
    ACTIVE(1),
    CLOSED(2),
    ;

    companion object {
        fun fromValue(v: Int): ConnectionStateFilter = entries.firstOrNull { it.value == v } ?: ALL
    }
}

enum class ConnectionSort(val value: Int) {
    BY_DATE(0),
    BY_TRAFFIC(1),
    BY_TRAFFIC_TOTAL(2),
    ;

    companion object {
        fun fromValue(v: Int): ConnectionSort = entries.firstOrNull { it.value == v } ?: BY_DATE
    }
}

enum class PerAppProxyMode(val value: Int) {
    DISABLED(0),
    ALLOW_LIST(1),
    DISALLOW_LIST(2),
    ;

    companion object {
        fun fromValue(v: Int): PerAppProxyMode = entries.firstOrNull { it.value == v } ?: DISABLED
    }
}

class SharedPreferencesStore private constructor(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("sing_box_prefs", Context.MODE_PRIVATE)

    private val _selectedProfileId = MutableStateFlow(getSelectedProfileId())
    val selectedProfileIdFlow: StateFlow<Long> = _selectedProfileId.asStateFlow()

    private val _groupCardViewEnabled = MutableStateFlow(isGroupCardViewEnabled())
    val groupCardViewEnabledFlow: StateFlow<Boolean> = _groupCardViewEnabled.asStateFlow()

    private val _profileUpdateSignal = MutableStateFlow(0L)
    val profileUpdateSignal: StateFlow<Long> = _profileUpdateSignal.asStateFlow()

    fun notifyProfileUpdated() {
        _profileUpdateSignal.value = System.currentTimeMillis()
    }

    fun getSelectedProfileId(): Long = prefs.getLong(KEY_SELECTED_PROFILE_ID, -1L)

    fun setSelectedProfileId(id: Long) {
        prefs.edit().putLong(KEY_SELECTED_PROFILE_ID, id).apply()
        _selectedProfileId.value = id
    }

    fun isIgnoreMemoryLimit(): Boolean = prefs.getBoolean(KEY_IGNORE_MEMORY_LIMIT, false)

    fun setIgnoreMemoryLimit(value: Boolean) {
        prefs.edit().putBoolean(KEY_IGNORE_MEMORY_LIMIT, value).apply()
    }

    fun isSystemProxyEnabled(): Boolean = prefs.getBoolean(KEY_SYSTEM_PROXY_ENABLED, true)

    fun setSystemProxyEnabled(value: Boolean) {
        prefs.edit().putBoolean(KEY_SYSTEM_PROXY_ENABLED, value).apply()
    }

    fun isExcludeDefaultRoute(): Boolean = prefs.getBoolean(KEY_EXCLUDE_DEFAULT_ROUTE, false)

    fun setExcludeDefaultRoute(value: Boolean) {
        prefs.edit().putBoolean(KEY_EXCLUDE_DEFAULT_ROUTE, value).apply()
    }

    fun isAutoRouteUseSubRanges(): Boolean = prefs.getBoolean(KEY_AUTO_ROUTE_SUB_RANGES, false)

    fun setAutoRouteUseSubRanges(value: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_ROUTE_SUB_RANGES, value).apply()
    }

    fun isBypassLan(): Boolean = prefs.getBoolean(KEY_BYPASS_LAN, true)

    fun setBypassLan(value: Boolean) {
        prefs.edit().putBoolean(KEY_BYPASS_LAN, value).apply()
    }

    fun getMaxLogLines(): Int = prefs.getInt(KEY_MAX_LOG_LINES, 200).coerceIn(50, 2000)

    fun setMaxLogLines(lines: Int) {
        prefs.edit().putInt(KEY_MAX_LOG_LINES, lines.coerceIn(50, 2000)).apply()
    }

    fun getLogLevel(): String = prefs.getString(KEY_LOG_LEVEL, "error") ?: "error"

    fun setLogLevel(level: String) {
        prefs.edit().putString(KEY_LOG_LEVEL, level).apply()
    }

    fun getConnectionStateFilter(): ConnectionStateFilter =
        ConnectionStateFilter.fromValue(prefs.getInt(KEY_CONN_STATE_FILTER, 0))

    fun setConnectionStateFilter(filter: ConnectionStateFilter) {
        prefs.edit().putInt(KEY_CONN_STATE_FILTER, filter.value).apply()
    }

    fun getConnectionSort(): ConnectionSort =
        ConnectionSort.fromValue(prefs.getInt(KEY_CONN_SORT, 0))

    fun setConnectionSort(sort: ConnectionSort) {
        prefs.edit().putInt(KEY_CONN_SORT, sort.value).apply()
    }

    fun isGroupCardViewEnabled(): Boolean = prefs.getBoolean(KEY_GROUP_CARD_VIEW, false)

    fun setGroupCardViewEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GROUP_CARD_VIEW, enabled).apply()
        _groupCardViewEnabled.value = enabled
    }

    fun getPerAppProxyMode(): PerAppProxyMode =
        PerAppProxyMode.fromValue(prefs.getInt(KEY_PER_APP_MODE, PerAppProxyMode.DISABLED.value))

    fun setPerAppProxyMode(mode: PerAppProxyMode) {
        prefs.edit().putInt(KEY_PER_APP_MODE, mode.value).apply()
    }

    fun getPerAppPackages(): Set<String> =
        prefs.getStringSet(KEY_PER_APP_PACKAGES, emptySet())?.toSet() ?: emptySet()

    fun setPerAppPackages(packages: Set<String>) {
        prefs.edit().putStringSet(KEY_PER_APP_PACKAGES, packages).apply()
    }

    fun isBootAutoConnect(): Boolean = prefs.getBoolean(KEY_BOOT_AUTO_CONNECT, false)

    fun setBootAutoConnect(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_BOOT_AUTO_CONNECT, enabled).apply()
    }

    fun isHotspotShareEnabled(): Boolean = prefs.getBoolean(KEY_HS_ENABLED, false)
    fun setHotspotShareEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HS_ENABLED, enabled).apply()
    }

    fun getHotspotShareMode(): HotspotShareMode =
        HotspotShareMode.fromValue(prefs.getInt(KEY_HS_MODE, HotspotShareMode.ROOT_DIRECT_TPROXY.value))
    fun setHotspotShareMode(mode: HotspotShareMode) {
        prefs.edit().putInt(KEY_HS_MODE, mode.value).apply()
    }

    fun getHotspotManualInterface(): String = prefs.getString(KEY_HS_MANUAL_IFACE, "") ?: ""
    fun setHotspotManualInterface(iface: String) {
        prefs.edit().putString(KEY_HS_MANUAL_IFACE, iface.trim()).apply()
    }

    fun getHotspotRedirPort(): Int =
        prefs.getInt(KEY_HS_REDIR_PORT, HotspotShareConfig.DEFAULT_REDIR_PORT).coerceIn(1, 65535)
    fun setHotspotRedirPort(port: Int) {
        prefs.edit().putInt(KEY_HS_REDIR_PORT, port.coerceIn(1, 65535)).apply()
    }

    fun getHotspotTproxyPort(): Int =
        prefs.getInt(KEY_HS_TPROXY_PORT, HotspotShareConfig.DEFAULT_TPROXY_PORT).coerceIn(1, 65535)
    fun setHotspotTproxyPort(port: Int) {
        prefs.edit().putInt(KEY_HS_TPROXY_PORT, port.coerceIn(1, 65535)).apply()
    }

    fun getHotspotHelperApiPort(): Int =
        prefs.getInt(KEY_HS_HELPER_API_PORT, HotspotShareConfig.DEFAULT_HELPER_API_PORT).coerceIn(1, 65535)
    fun setHotspotHelperApiPort(port: Int) {
        prefs.edit().putInt(KEY_HS_HELPER_API_PORT, port.coerceIn(1, 65535)).apply()
    }

    fun isHotspotTproxyTcpEnabled(): Boolean = prefs.getBoolean(KEY_HS_TPROXY_TCP, false)
    fun setHotspotTproxyTcpEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HS_TPROXY_TCP, enabled).apply()
    }

    fun getHotspotDnsPort(): Int =
        prefs.getInt(KEY_HS_DNS_PORT, HotspotShareConfig.DEFAULT_DNS_PORT).coerceIn(1, 65535)
    fun setHotspotDnsPort(port: Int) {
        prefs.edit().putInt(KEY_HS_DNS_PORT, port.coerceIn(1, 65535)).apply()
    }

    fun getHotspotLanProxyPort(): Int =
        prefs.getInt(KEY_HS_LAN_PORT, HotspotShareConfig.DEFAULT_LAN_PROXY_PORT).coerceIn(1, 65535)
    fun setHotspotLanProxyPort(port: Int) {
        prefs.edit().putInt(KEY_HS_LAN_PORT, port.coerceIn(1, 65535)).apply()
    }

    fun getHotspotLanProxyUsername(): String = prefs.getString(KEY_HS_LAN_USER, "") ?: ""
    fun setHotspotLanProxyUsername(username: String) {
        prefs.edit().putString(KEY_HS_LAN_USER, username).apply()
    }

    fun getHotspotLanProxyPassword(): String = prefs.getString(KEY_HS_LAN_PASS, "") ?: ""
    fun setHotspotLanProxyPassword(password: String) {
        prefs.edit().putString(KEY_HS_LAN_PASS, password).apply()
    }

    fun isHotspotHijackDns(): Boolean = prefs.getBoolean(KEY_HS_HIJACK_DNS, true)
    fun setHotspotHijackDns(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HS_HIJACK_DNS, enabled).apply()
    }

    fun isHotspotBlockIpv6(): Boolean = prefs.getBoolean(KEY_HS_BLOCK_IPV6, true)
    fun setHotspotBlockIpv6(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HS_BLOCK_IPV6, enabled).apply()
    }

    fun isHotspotDisableTetherOffload(): Boolean = prefs.getBoolean(KEY_HS_DISABLE_OFFLOAD, true)
    fun setHotspotDisableTetherOffload(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HS_DISABLE_OFFLOAD, enabled).apply()
    }

    fun isHotspotSysctlTuning(): Boolean = prefs.getBoolean(KEY_HS_SYSCTL_TUNING, false)
    fun setHotspotSysctlTuning(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HS_SYSCTL_TUNING, enabled).apply()
    }

    fun isHotspotKeepAwake(): Boolean = prefs.getBoolean(KEY_HS_KEEP_AWAKE, true)
    fun setHotspotKeepAwake(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HS_KEEP_AWAKE, enabled).apply()
    }

    fun isHotspotSystemCompatZeroRoute(): Boolean = prefs.getBoolean(KEY_HS_SYS_COMPAT_ZERO_ROUTE, false)
    fun setHotspotSystemCompatZeroRoute(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HS_SYS_COMPAT_ZERO_ROUTE, enabled).apply()
    }

    fun getHotspotShareConfig(): HotspotShareConfig = HotspotShareConfig(
        enabled = isHotspotShareEnabled(),
        mode = getHotspotShareMode(),
        manualInterface = getHotspotManualInterface(),
        redirPort = getHotspotRedirPort(),
        tproxyPort = getHotspotTproxyPort(),
        dnsPort = getHotspotDnsPort(),
        lanProxyPort = getHotspotLanProxyPort(),
        helperApiPort = getHotspotHelperApiPort(),
        tproxyTcpEnabled = isHotspotTproxyTcpEnabled(),
        lanProxyUsername = getHotspotLanProxyUsername(),
        lanProxyPassword = getHotspotLanProxyPassword(),
        hijackDns = isHotspotHijackDns(),
        blockIpv6 = isHotspotBlockIpv6(),
        disableTetherOffload = isHotspotDisableTetherOffload(),
        enableSysctlTuning = isHotspotSysctlTuning(),
        keepAwake = isHotspotKeepAwake(),
        systemCompatZeroRoute = isHotspotSystemCompatZeroRoute(),
    )

    fun saveHotspotShareConfig(config: HotspotShareConfig) {
        prefs.edit()
            .putBoolean(KEY_HS_ENABLED, config.enabled)
            .putInt(KEY_HS_MODE, config.mode.value)
            .putString(KEY_HS_MANUAL_IFACE, config.manualInterface.trim())
            .putInt(KEY_HS_REDIR_PORT, config.redirPort.coerceIn(1, 65535))
            .putInt(KEY_HS_TPROXY_PORT, config.tproxyPort.coerceIn(1, 65535))
            .putInt(KEY_HS_DNS_PORT, config.dnsPort.coerceIn(1, 65535))
            .putInt(KEY_HS_LAN_PORT, config.lanProxyPort.coerceIn(1, 65535))
            .putInt(KEY_HS_HELPER_API_PORT, config.helperApiPort.coerceIn(1, 65535))
            .putBoolean(KEY_HS_TPROXY_TCP, config.tproxyTcpEnabled)
            .putString(KEY_HS_LAN_USER, config.lanProxyUsername)
            .putString(KEY_HS_LAN_PASS, config.lanProxyPassword)
            .putBoolean(KEY_HS_HIJACK_DNS, config.hijackDns)
            .putBoolean(KEY_HS_BLOCK_IPV6, config.blockIpv6)
            .putBoolean(KEY_HS_DISABLE_OFFLOAD, config.disableTetherOffload)
            .putBoolean(KEY_HS_SYSCTL_TUNING, config.enableSysctlTuning)
            .putBoolean(KEY_HS_KEEP_AWAKE, config.keepAwake)
            .putBoolean(KEY_HS_SYS_COMPAT_ZERO_ROUTE, config.systemCompatZeroRoute)
            .apply()
    }

    fun resetHotspotShareSettings() {
        prefs.edit()
            .remove(KEY_HS_ENABLED)
            .remove(KEY_HS_MODE)
            .remove(KEY_HS_MANUAL_IFACE)
            .remove(KEY_HS_REDIR_PORT)
            .remove(KEY_HS_TPROXY_PORT)
            .remove(KEY_HS_DNS_PORT)
            .remove(KEY_HS_LAN_PORT)
            .remove(KEY_HS_HELPER_API_PORT)
            .remove(KEY_HS_TPROXY_TCP)
            .remove(KEY_HS_LAN_USER)
            .remove(KEY_HS_LAN_PASS)
            .remove(KEY_HS_HIJACK_DNS)
            .remove(KEY_HS_BLOCK_IPV6)
            .remove(KEY_HS_DISABLE_OFFLOAD)
            .remove(KEY_HS_SYSCTL_TUNING)
            .remove(KEY_HS_KEEP_AWAKE)
            .remove(KEY_HS_SYS_COMPAT_ZERO_ROUTE)
            .apply()
    }

    fun resetGeneralSettings() {
        prefs.edit()
            .remove(KEY_LOG_LEVEL)
            .remove(KEY_MAX_LOG_LINES)
            .remove(KEY_SYSTEM_PROXY_ENABLED)
            .apply()
    }

    fun resetVpnSettings() {
        prefs.edit()
            .remove(KEY_IGNORE_MEMORY_LIMIT)
            .remove(KEY_BYPASS_LAN)
            .remove(KEY_PER_APP_MODE)
            .remove(KEY_PER_APP_PACKAGES)
            .remove(KEY_BOOT_AUTO_CONNECT)
            .apply()
    }

    fun resetProfileOverride() {
        prefs.edit()
            .remove(KEY_EXCLUDE_DEFAULT_ROUTE)
            .remove(KEY_AUTO_ROUTE_SUB_RANGES)
            .apply()
    }

    companion object {
        private const val KEY_SELECTED_PROFILE_ID = "selected_profile_id"
        private const val KEY_IGNORE_MEMORY_LIMIT = "ignore_memory_limit"
        private const val KEY_SYSTEM_PROXY_ENABLED = "system_proxy_enabled"
        private const val KEY_EXCLUDE_DEFAULT_ROUTE = "exclude_default_route"
        private const val KEY_AUTO_ROUTE_SUB_RANGES = "auto_route_use_sub_ranges_by_default"
        private const val KEY_BYPASS_LAN = "bypass_lan"
        private const val KEY_MAX_LOG_LINES = "max_log_lines"
        private const val KEY_LOG_LEVEL = "log_level"
        private const val KEY_CONN_STATE_FILTER = "connection_state_filter"
        private const val KEY_CONN_SORT = "connection_sort"
        private const val KEY_GROUP_CARD_VIEW = "group_card_view_enabled"
        private const val KEY_PER_APP_MODE = "per_app_proxy_mode"
        private const val KEY_PER_APP_PACKAGES = "per_app_proxy_packages"
        private const val KEY_BOOT_AUTO_CONNECT = "boot_auto_connect"
        private const val KEY_HS_ENABLED = "hotspot_share_enabled"
        private const val KEY_HS_MODE = "hotspot_share_mode"
        private const val KEY_HS_MANUAL_IFACE = "hotspot_share_manual_iface"
        private const val KEY_HS_REDIR_PORT = "hotspot_share_redir_port"
        private const val KEY_HS_TPROXY_PORT = "hotspot_share_tproxy_port"
        private const val KEY_HS_DNS_PORT = "hotspot_share_dns_port"
        private const val KEY_HS_LAN_PORT = "hotspot_share_lan_port"
        private const val KEY_HS_HELPER_API_PORT = "hotspot_share_helper_api_port"
        private const val KEY_HS_TPROXY_TCP = "hotspot_share_tproxy_tcp"
        private const val KEY_HS_LAN_USER = "hotspot_share_lan_user"
        private const val KEY_HS_LAN_PASS = "hotspot_share_lan_pass"
        private const val KEY_HS_HIJACK_DNS = "hotspot_share_hijack_dns"
        private const val KEY_HS_BLOCK_IPV6 = "hotspot_share_block_ipv6"
        private const val KEY_HS_DISABLE_OFFLOAD = "hotspot_share_disable_offload"
        private const val KEY_HS_SYSCTL_TUNING = "hotspot_share_sysctl_tuning"
        private const val KEY_HS_KEEP_AWAKE = "hotspot_share_keep_awake"
        private const val KEY_HS_SYS_COMPAT_ZERO_ROUTE = "hotspot_share_sys_compat_zero_route"

        @Volatile
        private var INSTANCE: SharedPreferencesStore? = null

        fun getInstance(context: Context): SharedPreferencesStore =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: SharedPreferencesStore(context.applicationContext).also { INSTANCE = it }
            }
    }
}
