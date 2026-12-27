package com.zsheep.box.data.prefs

import android.content.Context
import android.content.SharedPreferences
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

    fun isIgnoreMemoryLimit(): Boolean = prefs.getBoolean(KEY_IGNORE_MEMORY_LIMIT, true)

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

    fun getMaxLogLines(): Int = prefs.getInt(KEY_MAX_LOG_LINES, 300).coerceIn(50, 2000)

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

        @Volatile
        private var INSTANCE: SharedPreferencesStore? = null

        fun getInstance(context: Context): SharedPreferencesStore =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: SharedPreferencesStore(context.applicationContext).also { INSTANCE = it }
            }
    }
}
