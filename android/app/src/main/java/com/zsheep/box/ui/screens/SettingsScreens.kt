package com.zsheep.box.ui.screens

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.WifiTethering
import android.net.Uri
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zsheep.box.core.ConfigEditorStore
import com.zsheep.box.data.prefs.PerAppProxyMode
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.model.ConfigJSONHelper
import com.zsheep.box.model.ExternalControllerConfig
import com.zsheep.box.model.ProxyProtocolCatalog
import com.zsheep.box.service.VpnConnectionState
import com.zsheep.box.service.VpnController
import com.zsheep.box.ui.components.CardDivider
import com.zsheep.box.ui.components.EmptyPlaceholderBox
import com.zsheep.box.ui.components.FormTextFieldRow
import com.zsheep.box.ui.components.FormValueRow
import com.zsheep.box.ui.components.GroupedCard
import com.zsheep.box.ui.components.IosSearchBar
import com.zsheep.box.ui.components.IosSegmentedControl
import com.zsheep.box.ui.components.SectionFooter
import com.zsheep.box.ui.components.SectionHeader
import com.zsheep.box.ui.components.SettingCheckRow
import com.zsheep.box.ui.components.SettingNavigationRow
import com.zsheep.box.ui.components.SettingSwitchRow
import com.zsheep.box.ui.components.SurgeTopBar
import com.zsheep.box.ui.components.l10n
import com.zsheep.box.ui.theme.SurgeTheme
import com.zsheep.box.ui.viewmodel.DashboardRuntimeHolder
import io.nekohasekai.libbox.formatBytes as libboxFormatBytes
import io.nekohasekai.libbox.version as libboxVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

@Composable
fun SettingsScreen(
    runtime: DashboardRuntimeHolder,
    onOpenProfiles: () -> Unit,
    onOpenGeneral: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenVpnSettings: () -> Unit,
    onOpenPerAppProxy: () -> Unit,
    onOpenHotspotShare: () -> Unit,
    onOpenProfileReload: () -> Unit,
    onOpenProfileOverride: () -> Unit,
    onOpenExternalController: () -> Unit,
    onOpenCoreInfo: () -> Unit,
    onOpenServiceLog: () -> Unit,
) {
    val colors = SurgeTheme.colors
    val meta by runtime.profileMeta.collectAsState()

    val barBg = if (colors.isDark) Color(0xFF161618) else Color(0xFFF9F9F9)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.groupedBackground),
    ) {
        Column(modifier = Modifier.fillMaxWidth().background(barBg)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = l10n("Settings", "设置"),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.primaryText,
                )
            }
            HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
        }
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                SectionHeader(l10n("Configuration", "配置"))
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("Profiles", "配置管理"),
                        value = meta.selectedProfile?.name,
                        icon = Icons.Default.Description,
                        iconTint = colors.accentBlue,
                        onClick = onOpenProfiles,
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("General Settings", "通用设置"),
                        icon = Icons.Default.Settings,
                        iconTint = colors.accentBlue,
                        onClick = onOpenGeneral,
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("Core Logs", "运行日志"),
                        icon = Icons.Default.Terminal,
                        iconTint = colors.accentBlue,
                        onClick = onOpenLogs,
                    )
                }
            }

            item {
                SectionHeader(l10n("Settings", "隧道与网络"))
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("VPN Tunnel", "VPN 隧道设置"),
                        icon = Icons.Default.VpnKey,
                        iconTint = colors.accentBlue,
                        onClick = onOpenVpnSettings,
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("Per-App Proxy", "分应用代理"),
                        icon = Icons.Default.Apps,
                        iconTint = colors.accentBlue,
                        onClick = onOpenPerAppProxy,
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("Hotspot Share", "热点共享"),
                        subtitle = l10n("Wi-Fi / USB tethering proxy", "Wi-Fi 热点与 USB 共享代理"),
                        icon = Icons.Default.WifiTethering,
                        iconTint = colors.accentBlue,
                        onClick = onOpenHotspotShare,
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("Profile Reload", "配置热重载"),
                        icon = Icons.Default.Refresh,
                        iconTint = colors.accentBlue,
                        onClick = onOpenProfileReload,
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("Profile Override", "路由覆写选项"),
                        icon = Icons.Default.Tune,
                        iconTint = colors.accentBlue,
                        onClick = onOpenProfileOverride,
                    )
                }
            }

            item {
                SectionHeader(l10n("Tools", "工具"))
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("External Controller", "外部控制器"),
                        icon = Icons.Default.Dns,
                        iconTint = colors.accentBlue,
                        onClick = onOpenExternalController,
                    )
                }
            }

            item {
                val context = LocalContext.current
                SectionHeader(l10n("About", "关于"))
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("Core", "内核"),
                        icon = Icons.Default.Memory,
                        iconTint = colors.accentBlue,
                        onClick = onOpenCoreInfo,
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("Documentation", "查看文档"),
                        icon = Icons.Default.MenuBook,
                        iconTint = colors.accentBlue,
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://sing-box.sagernet.org/")))
                            }
                        },
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("Community", "加入群聊"),
                        icon = Icons.Default.Forum,
                        iconTint = colors.accentBlue,
                        onClick = {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/SagerNet")))
                            }
                        },
                    )
                }
            }

            item {
                SectionHeader(l10n("Debug", "调试"))
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("Service Log", "服务日志"),
                        icon = Icons.Default.BugReport,
                        iconTint = colors.accentBlue,
                        onClick = onOpenServiceLog,
                    )
                }
                Spacer(modifier = Modifier.height(20.dp))
            }
        }
    }
}

@Composable
fun VpnSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val colors = SurgeTheme.colors

    var ignoreMemoryLimit by remember { mutableStateOf(prefs.isIgnoreMemoryLimit()) }
    var bypassLan by remember { mutableStateOf(prefs.isBypassLan()) }
    var bootAutoConnect by remember { mutableStateOf(prefs.isBootAutoConnect()) }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = { SurgeTopBar(title = l10n("VPN Tunnel", "VPN 隧道设置"), onBack = onBack) },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                GroupedCard {
                    SettingSwitchRow(
                        title = l10n("Ignore Memory Limit", "忽略内核内存限制"),
                        subtitle = if (ignoreMemoryLimit) {
                            l10n(
                                "Active warning: Go soft memory limit and OOM guard are disabled. May increase RAM usage and trigger system kills.",
                                "已开启警告：当前已关闭 Go 软内存上限与 OOM 保护，可能导致内存上涨并触发系统查杀。",
                            )
                        } else {
                            l10n(
                                "Disabled by default: enforces a RAM-tiered Go soft limit (192 / 256 / 384 MiB). Enable only if heavy traffic triggers false OOM resets.",
                                "默认关闭：根据设备内存自动启用分层软限制（192 / 256 / 384 MiB）；仅在极高并发误触断网重置时开启。",
                            )
                        },
                        checked = ignoreMemoryLimit,
                        onCheckedChange = {
                            ignoreMemoryLimit = it
                            prefs.setIgnoreMemoryLimit(it)
                        },
                    )
                    CardDivider()
                    SettingSwitchRow(
                        title = l10n("Bypass LAN", "绕过局域网地址"),
                        subtitle = l10n("Exclude private & link-local CIDRs on Android 13+.", "在 Android 13+ 系统上自动排除私网及局域网段。"),
                        checked = bypassLan,
                        onCheckedChange = {
                            bypassLan = it
                            prefs.setBypassLan(it)
                        },
                    )
                    CardDivider()
                    SettingSwitchRow(
                        title = l10n("Remember Boot Preference", "开机自动连接偏好"),
                        checked = bootAutoConnect,
                        onCheckedChange = {
                            bootAutoConnect = it
                            prefs.setBootAutoConnect(it)
                        },
                    )
                }
                SectionFooter(
                    l10n(
                        "Android restricts background VPN startup on boot; enable System Always-On VPN below for automatic boot connection.",
                        "Android 10+ 限制应用在后台自启 VPN，如需开机自动连接请启用下方的系统「始终开启的 VPN」。",
                    ),
                )
            }
            item {
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("System Always-On VPN Settings", "前往系统「始终开启的 VPN」设置"),
                        icon = Icons.Default.Shield,
                        onClick = {
                            runCatching { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
                        },
                    )
                }
            }
            item {
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("Reset Defaults", "恢复默认设置"),
                        titleColor = colors.red,
                        showChevron = false,
                        onClick = {
                            prefs.resetVpnSettings()
                            ignoreMemoryLimit = prefs.isIgnoreMemoryLimit()
                            bypassLan = prefs.isBypassLan()
                            bootAutoConnect = prefs.isBootAutoConnect()
                        },
                    )
                }
            }
        }
    }
}

private data class InstalledAppEntry(
    val packageName: String,
    val label: String,
    val isSystem: Boolean,
)

@Composable
fun PerAppProxyScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val colors = SurgeTheme.colors

    var mode by remember { mutableStateOf(prefs.getPerAppProxyMode()) }
    var selectedPackages by remember { mutableStateOf(prefs.getPerAppPackages()) }
    var search by remember { mutableStateOf("") }
    var showSystemApps by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<InstalledAppEntry>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val installed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledApplications(0)
            }
            installed
                .filter { it.packageName != context.packageName }
                .map { info ->
                    InstalledAppEntry(
                        packageName = info.packageName,
                        label = pm.getApplicationLabel(info).toString(),
                        isSystem = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                    )
                }
                .sortedBy { it.label.lowercase() }
        }
        isLoading = false
    }

    val filteredApps = remember(apps, search, showSystemApps, selectedPackages) {
        val q = search.trim().lowercase()
        apps.filter { entry ->
            if (!showSystemApps && entry.isSystem && entry.packageName !in selectedPackages) return@filter false
            if (q.isEmpty()) true
            else entry.label.lowercase().contains(q) || entry.packageName.lowercase().contains(q)
        }
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Per-App Proxy", "分应用代理"),
                onBack = onBack,
            )
        },
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            IosSegmentedControl(
                options = PerAppProxyMode.entries.map { m ->
                    when (m) {
                        PerAppProxyMode.DISABLED -> l10n("All", "全部代理")
                        PerAppProxyMode.ALLOW_LIST -> l10n("Allow", "仅代理选中")
                        PerAppProxyMode.DISALLOW_LIST -> l10n("Bypass", "绕过选中")
                    }
                },
                selectedIndex = PerAppProxyMode.entries.indexOf(mode).coerceAtLeast(0),
                onSelect = { idx ->
                    val next = PerAppProxyMode.entries[idx]
                    mode = next
                    prefs.setPerAppProxyMode(next)
                },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )

            if (mode == PerAppProxyMode.DISABLED) {
                EmptyPlaceholderBox(
                    icon = Icons.Default.Apps,
                    title = l10n("All Apps Proxied", "当前代理全部应用"),
                    subtitle = l10n(
                        "Switch to Allow List or Bypass List above to filter specific installed apps.",
                        "上方切换「仅代理选中」或「绕过选中」，即可对单个应用精细控制。",
                    ),
                )
            } else {
                GroupedCard(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                ) {
                    SettingSwitchRow(
                        title = l10n("Show System Apps", "显示系统应用"),
                        checked = showSystemApps,
                        onCheckedChange = { showSystemApps = it },
                    )
                }
                IosSearchBar(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = l10n("Search app name or package...", "搜索应用名或包名..."),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                if (isLoading) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = colors.accentBlue)
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                    ) {
                        itemsIndexed(filteredApps, key = { _, app -> app.packageName }) { idx, app ->
                            val checked = app.packageName in selectedPackages
                            val shape = when {
                                filteredApps.size == 1 -> RoundedCornerShape(12.dp)
                                idx == 0 -> RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
                                idx == filteredApps.lastIndex -> RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp)
                                else -> RoundedCornerShape(0.dp)
                            }
                            Surface(
                                shape = shape,
                                color = colors.cardBackground,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                val next = if (checked) selectedPackages - app.packageName else selectedPackages + app.packageName
                                                selectedPackages = next
                                                prefs.setPerAppPackages(next)
                                            }
                                            .padding(horizontal = 16.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = app.label,
                                                fontSize = 15.sp,
                                                color = colors.primaryText,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = app.packageName,
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = colors.tertiaryText,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (checked) {
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = colors.accentBlue,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                    if (idx < filteredApps.lastIndex) CardDivider()
                                }
                            }
                        }
                        item { Spacer(modifier = Modifier.height(16.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
fun GeneralSettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors
    var systemProxy by remember { mutableStateOf(prefs.isSystemProxyEnabled()) }
    var maxLinesStr by remember { mutableStateOf(prefs.getMaxLogLines().toString()) }
    var selectedProfileId by remember { mutableStateOf(prefs.getSelectedProfileId()) }
    var logLevel by remember { mutableStateOf("error") }
    var showLogLevelPicker by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        selectedProfileId = prefs.getSelectedProfileId()
        if (selectedProfileId > 0) {
            withContext(Dispatchers.IO) {
                runCatching {
                    val store = ConfigEditorStore(context, selectedProfileId)
                    store.load()
                    store.logLevel
                }.getOrNull()
            }?.let { logLevel = it }
        }
    }

    fun logLevelLabel(level: String): String = when (level.lowercase()) {
        "trace" -> l10n("Trace", "追踪")
        "debug" -> l10n("Debug", "调试")
        "info" -> l10n("Info", "信息")
        "warn" -> l10n("Warn", "警告")
        "error" -> l10n("Error", "错误")
        "fatal" -> l10n("Fatal", "严重")
        "panic" -> l10n("Panic", "崩溃")
        else -> level
    }

    if (showLogLevelPicker) {
        BackHandler { showLogLevelPicker = false }
        Scaffold(
            containerColor = colors.groupedBackground,
            topBar = {
                SurgeTopBar(
                    title = l10n("Log Level", "日志级别"),
                    backLabel = l10n("General", "通用设置"),
                    onBack = { showLogLevelPicker = false },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
            ) {
                item {
                    GroupedCard {
                        ProxyProtocolCatalog.logLevels.forEachIndexed { idx, level ->
                            SettingCheckRow(
                                title = logLevelLabel(level),
                                subtitle = level,
                                checked = logLevel.equals(level, ignoreCase = true),
                                onClick = {
                                    logLevel = level
                                    showLogLevelPicker = false
                                    val pid = selectedProfileId
                                    if (pid > 0) {
                                        scope.launch {
                                            runCatching {
                                                val store = ConfigEditorStore(context, pid)
                                                store.load()
                                                store.logLevel = level
                                                store.save(validateKernel = true)
                                                if (VpnController.status.value == VpnConnectionState.STARTED) {
                                                    VpnController.reloadService()
                                                }
                                            }
                                        }
                                    }
                                },
                            )
                            if (idx < ProxyProtocolCatalog.logLevels.lastIndex) CardDivider()
                        }
                    }
                }
            }
        }
        return
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("General Settings", "通用设置"),
                backLabel = l10n("Settings", "设置"),
                onBack = onBack,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                GroupedCard {
                    FormValueRow(
                        label = l10n("Log Level", "日志级别"),
                        value = logLevelLabel(logLevel),
                        onClick = { showLogLevelPicker = true },
                    )
                }
                SectionFooter(
                    l10n(
                        "Synced directly to log.level in the active configuration JSON.",
                        "此选项直接读写当前选中配置文件中的 log.level 字段。",
                    ),
                )
            }
            item {
                GroupedCard {
                    SettingSwitchRow(
                        title = l10n("Enable HTTP System Proxy", "启用系统 HTTP 代理 (ProxyInfo)"),
                        checked = systemProxy,
                        onCheckedChange = {
                            systemProxy = it
                            prefs.setSystemProxyEnabled(it)
                        },
                    )
                    CardDivider()
                    FormTextFieldRow(
                        label = l10n("Max Log Lines", "最大日志行数"),
                        value = maxLinesStr,
                        onValueChange = { raw ->
                            val filtered = raw.filter(Char::isDigit)
                            maxLinesStr = filtered
                            filtered.toIntOrNull()?.let { prefs.setMaxLogLines(it) }
                        },
                        placeholder = "50 - 2000",
                        keyboardType = KeyboardType.Number,
                        monospace = true,
                    )
                }
            }
            item {
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("Reset Defaults", "恢复默认设置"),
                        titleColor = colors.red,
                        showChevron = false,
                        onClick = {
                            prefs.resetGeneralSettings()
                            systemProxy = prefs.isSystemProxyEnabled()
                            maxLinesStr = prefs.getMaxLogLines().toString()
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun LogsScreen(
    runtime: DashboardRuntimeHolder,
    onBack: () -> Unit,
) {
    val colors = SurgeTheme.colors
    DisposableEffect(runtime) {
        runtime.retainLogs()
        onDispose { runtime.releaseLogs() }
    }
    val logs by runtime.logClient.logList.collectAsState()

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Core Logs", "运行日志"),
                onBack = onBack,
                actions = {
                    IconButton(onClick = {
                        VpnController.resetLogs()
                        runtime.logClient.clearLogs()
                    }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = colors.red)
                    }
                },
            )
        },
    ) { padding ->
        if (logs.isEmpty()) {
            EmptyPlaceholderBox(
                icon = Icons.Default.Terminal,
                title = l10n("No Logs", "暂无日志"),
                modifier = Modifier.padding(padding),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(logs) { line ->
                    Text(
                        text = line,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 16.sp,
                        color = colors.primaryText,
                    )
                }
            }
        }
    }
}

@Composable
fun ServiceLogScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }

    LaunchedEffect(Unit) {
        lines = withContext(Dispatchers.IO) {
            val file = VpnController.serviceLogFile(context)
            readFileTailLines(file, maxBytes = 128 * 1024)
        }
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Service Error Log", "服务异常日志"),
                onBack = onBack,
                actions = {
                    IconButton(onClick = {
                        lines = emptyList()
                        scope.launch(Dispatchers.IO) {
                            runCatching { VpnController.serviceLogFile(context).writeText("") }
                        }
                    }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = colors.red)
                    }
                },
            )
        },
    ) { padding ->
        if (lines.isEmpty()) {
            EmptyPlaceholderBox(
                icon = Icons.Default.BugReport,
                title = l10n("Empty stderr.log", "stderr.log 为空"),
                modifier = Modifier.padding(padding),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(14.dp),
            ) {
                itemsIndexed(lines) { _, line ->
                    Text(
                        text = line,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = colors.primaryText,
                    )
                }
            }
        }
    }
}

private fun readFileTailLines(file: File, maxBytes: Int): List<String> {
    if (!file.exists()) return emptyList()
    val len = file.length()
    if (len <= 0L) return emptyList()
    val truncated = len > maxBytes
    val start = if (truncated) len - maxBytes else 0L
    val toRead = (len - start).toInt().coerceIn(0, maxBytes)
    if (toRead <= 0) return emptyList()
    val bytes = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val buf = ByteArray(toRead)
            raf.readFully(buf)
            buf
        }
    }.getOrNull() ?: return emptyList()
    var offset = 0
    if (truncated) {
        while (offset < 3 && offset < bytes.size && (bytes[offset].toInt() and 0xC0) == 0x80) {
            offset++
        }
    }
    val text = String(bytes, offset, bytes.size - offset, Charsets.UTF_8)
    if (text.isBlank()) return emptyList()
    val bodyLines = text.lines()
    return if (truncated) {
        listOf("... (truncated to last ${maxBytes / 1024} KB)") + bodyLines
    } else {
        bodyLines
    }
}

@Composable
fun ProfileReloadScreen(onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors
    val status by VpnController.status.collectAsState()
    var message by remember { mutableStateOf<String?>(null) }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = { SurgeTopBar(title = l10n("Profile Reload", "配置热重载"), onBack = onBack) },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val isRunning = status == VpnConnectionState.STARTED
            GroupedCard {
                SettingNavigationRow(
                    title = l10n("Reload Running Service", "热重载当前运行配置"),
                    icon = Icons.Default.Refresh,
                    iconTint = if (isRunning) colors.accentBlue else colors.tertiaryText,
                    titleColor = if (isRunning) colors.accentBlue else colors.tertiaryText,
                    showChevron = false,
                    onClick = {
                        if (!isRunning) {
                            message = l10n("VPN service is not running.", "当前 VPN 服务未运行。")
                            return@SettingNavigationRow
                        }
                        scope.launch {
                            VpnController.reloadService()
                            message = l10n("Reload signal dispatched to running VPN service.", "已向运行中的 VPN 服务发送热重载指令。")
                        }
                    },
                )
            }
            SectionFooter(
                l10n(
                    "Applies updated config changes without restarting the tunnel.",
                    "在不中断 VPN 隧道的前提下重新加载最新配置。",
                ),
            )
            if (message != null) {
                Text(
                    text = message!!,
                    fontSize = 13.sp,
                    color = if (isRunning) colors.green else colors.secondaryText,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
        }
    }
}

@Composable
fun ProfileOverrideScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val colors = SurgeTheme.colors

    var excludeDefault by remember { mutableStateOf(prefs.isExcludeDefaultRoute()) }
    var useSubRanges by remember { mutableStateOf(prefs.isAutoRouteUseSubRanges()) }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = { SurgeTopBar(title = l10n("Profile Override", "路由覆写选项"), onBack = onBack) },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GroupedCard {
                SettingSwitchRow(
                    title = l10n("Exclude Default Route", "排除默认全局路由 (0.0.0.0/0)"),
                    checked = excludeDefault,
                    onCheckedChange = {
                        excludeDefault = it
                        prefs.setExcludeDefaultRoute(it)
                    },
                )
                CardDivider()
                SettingSwitchRow(
                    title = l10n("Auto Route Sub-Ranges", "使用二分半路由 (0/1 + 128/1)"),
                    checked = useSubRanges,
                    onCheckedChange = {
                        useSubRanges = it
                        prefs.setAutoRouteUseSubRanges(it)
                    },
                )
            }
            GroupedCard {
                SettingNavigationRow(
                    title = l10n("Reset Defaults", "恢复默认设置"),
                    titleColor = colors.red,
                    showChevron = false,
                    onClick = {
                        prefs.resetProfileOverride()
                        excludeDefault = prefs.isExcludeDefaultRoute()
                        useSubRanges = prefs.isAutoRouteUseSubRanges()
                    },
                )
            }
        }
    }
}

@Composable
fun ExternalControllerScreen(
    runtime: DashboardRuntimeHolder,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val meta by runtime.profileMeta.collectAsState()
    val profile = meta.selectedProfile
    val colors = SurgeTheme.colors
    val scope = rememberCoroutineScope()

    var config by remember(profile?.id) {
        mutableStateOf(
            profile?.let { ConfigJSONHelper.externalController(it.readContent()) } ?: ExternalControllerConfig(),
        )
    }
    var savedFeedback by remember { mutableStateOf<String?>(null) }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = { SurgeTopBar(title = l10n("External Controller", "外部控制器"), onBack = onBack) },
    ) { padding ->
        if (profile == null) {
            EmptyPlaceholderBox(icon = Icons.Default.Dns, title = l10n("No Profile Selected", "未选择配置"), modifier = Modifier.padding(padding))
            return@Scaffold
        }
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GroupedCard {
                SettingSwitchRow(
                    title = l10n("Enable Clash API Controller", "启用 Clash API 外部控制器"),
                    checked = config.enabled,
                    onCheckedChange = { config = config.copy(enabled = it) },
                )
                if (config.enabled) {
                    CardDivider()
                    FormTextFieldRow(
                        label = l10n("Listen Address", "监听地址"),
                        value = config.address,
                        onValueChange = { config = config.copy(address = it) },
                        placeholder = "127.0.0.1:9090",
                        monospace = true,
                    )
                    CardDivider()
                    FormTextFieldRow(
                        label = "Secret",
                        value = config.secret,
                        onValueChange = { config = config.copy(secret = it) },
                        placeholder = l10n("Optional", "可选"),
                        monospace = true,
                    )
                    CardDivider()
                    FormTextFieldRow(
                        label = "External UI",
                        value = config.externalUI,
                        onValueChange = { config = config.copy(externalUI = it) },
                        placeholder = l10n("Optional", "可选"),
                        monospace = true,
                    )
                }
            }
            GroupedCard {
                SettingNavigationRow(
                    title = l10n("Save", "保存配置"),
                    titleColor = colors.accentBlue,
                    showChevron = false,
                    onClick = {
                        scope.launch {
                            runCatching {
                                val store = ConfigEditorStore(context, profile.id)
                                store.load()
                                val updated = ConfigJSONHelper.saveExternalController(config, store.formattedJSON())
                                store.replaceRoot(updated)
                                store.save(validateKernel = true)
                                if (VpnController.status.value == VpnConnectionState.STARTED) VpnController.reloadService()
                            }.onSuccess {
                                savedFeedback = l10n("Saved.", "已保存。")
                            }.onFailure {
                                savedFeedback = it.message
                            }
                        }
                    },
                )
            }
            val helperApiPort = remember { SharedPreferencesStore.getInstance(context).getHotspotHelperApiPort() }
            Text(
                text = l10n(
                    "In ROOT_DIRECT_TPROXY mode, leaving Listen Address unset falls back to 127.0.0.1:$helperApiPort with a temporary random Secret.",
                    "ROOT_DIRECT_TPROXY 模式下若未配置监听地址，将自动回退到 127.0.0.1:$helperApiPort 并使用临时随机 Secret。",
                ),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = colors.secondaryText,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            if (savedFeedback != null) {
                Text(savedFeedback!!, fontSize = 13.sp, color = colors.accentBlue, modifier = Modifier.padding(horizontal = 4.dp))
            }
        }
    }
}

@Composable
fun CoreScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors
    val version = remember { runCatching { libboxVersion() }.getOrDefault("1.15.0-beta.7") }
    var workingSize by remember { mutableStateOf("...") }
    var refreshKey by remember { mutableStateOf(0) }
    var resetFeedback by remember { mutableStateOf<String?>(null) }
    var isResetting by remember { mutableStateOf(false) }

    LaunchedEffect(refreshKey) {
        workingSize = withContext(Dispatchers.IO) {
            val app = context.applicationContext
            val workingDir = File(app.filesDir, "working")
            val tempDir = File(app.cacheDir, "tmp")
            val totalBytes = directoryByteSize(workingDir) + directoryByteSize(tempDir)
            runCatching { libboxFormatBytes(totalBytes) }.getOrDefault("$totalBytes B")
        }
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = { SurgeTopBar(title = l10n("Core", "内核信息"), onBack = onBack) },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            GroupedCard {
                FormValueRow(
                    label = l10n("Version", "内核版本"),
                    value = "libbox $version",
                    showChevron = false,
                    onClick = {},
                )
                CardDivider()
                FormValueRow(
                    label = l10n("Platform", "运行平台"),
                    value = "Android 10+",
                    showChevron = false,
                    onClick = {},
                )
                CardDivider()
                FormValueRow(
                    label = l10n("Working Data", "运行目录占用"),
                    value = workingSize,
                    showChevron = false,
                    onClick = {},
                )
            }
            GroupedCard {
                SettingNavigationRow(
                    title = if (isResetting) l10n("Resetting...", "正在重置...") else l10n("Reset Core Working State", "重置内核运行状态"),
                    titleColor = if (isResetting) colors.tertiaryText else colors.accentBlue,
                    showChevron = false,
                    onClick = {
                        if (isResetting) return@SettingNavigationRow
                        isResetting = true
                        scope.launch {
                            val wasRunning = VpnController.status.value == VpnConnectionState.STARTED
                            val ok = withContext(Dispatchers.IO) {
                                runCatching {
                                    val app = context.applicationContext
                                    File(app.filesDir, "working").apply {
                                        deleteRecursively()
                                        mkdirs()
                                    }
                                    File(app.cacheDir, "tmp").apply {
                                        deleteRecursively()
                                        mkdirs()
                                    }
                                }.isSuccess
                            }
                            if (ok && wasRunning) {
                                VpnController.reloadService()
                            }
                            refreshKey++
                            resetFeedback = if (ok) {
                                l10n("Core working state cleared.", "已重置内核运行目录状态。")
                            } else {
                                l10n("Failed to clear working state.", "重置运行目录状态失败。")
                            }
                            isResetting = false
                        }
                    },
                )
            }
            if (resetFeedback != null) {
                Text(resetFeedback!!, fontSize = 13.sp, color = colors.accentBlue, modifier = Modifier.padding(horizontal = 4.dp))
            }
        }
    }
}

private fun directoryByteSize(dir: File): Long {
    if (!dir.exists()) return 0L
    if (dir.isFile) return dir.length()
    return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}
