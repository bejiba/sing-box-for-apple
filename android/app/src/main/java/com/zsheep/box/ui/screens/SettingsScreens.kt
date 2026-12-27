package com.zsheep.box.ui.screens

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VpnKey
import android.net.Uri
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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
import com.zsheep.box.ui.components.FormValueRow
import com.zsheep.box.ui.components.GroupedCard
import com.zsheep.box.ui.components.SectionFooter
import com.zsheep.box.ui.components.SectionHeader
import com.zsheep.box.ui.components.SettingCheckRow
import com.zsheep.box.ui.components.SettingNavigationRow
import com.zsheep.box.ui.components.SettingSwitchRow
import com.zsheep.box.ui.components.SurgeTopBar
import com.zsheep.box.ui.components.l10n
import com.zsheep.box.ui.theme.SurgeTheme
import com.zsheep.box.ui.viewmodel.DashboardRuntimeHolder
import io.nekohasekai.libbox.Libbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SettingsScreen(
    runtime: DashboardRuntimeHolder,
    onOpenProfiles: () -> Unit,
    onOpenGeneral: () -> Unit,
    onOpenLogs: () -> Unit,
    onOpenVpnSettings: () -> Unit,
    onOpenPerAppProxy: () -> Unit,
    onOpenProfileReload: () -> Unit,
    onOpenProfileOverride: () -> Unit,
    onOpenExternalController: () -> Unit,
    onOpenCoreInfo: () -> Unit,
    onOpenServiceLog: () -> Unit,
) {
    val colors = SurgeTheme.colors
    val meta by runtime.profileMeta.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.groupedBackground),
    ) {
        Text(
            text = l10n("Settings", "设置"),
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = colors.primaryText,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
        LazyColumn(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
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
                    CardDivider()
                    SettingNavigationRow(
                        title = l10n("General Settings", "通用设置"),
                        icon = Icons.Default.Settings,
                        iconTint = colors.secondaryText,
                        onClick = onOpenGeneral,
                    )
                    CardDivider()
                    SettingNavigationRow(
                        title = l10n("Core Logs", "运行日志"),
                        icon = Icons.Default.Terminal,
                        iconTint = colors.green,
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
                        iconTint = colors.indigo,
                        onClick = onOpenVpnSettings,
                    )
                    CardDivider()
                    SettingNavigationRow(
                        title = l10n("Per-App Proxy", "分应用代理"),
                        icon = Icons.Default.Apps,
                        iconTint = colors.orange,
                        onClick = onOpenPerAppProxy,
                    )
                    CardDivider()
                    SettingNavigationRow(
                        title = l10n("Profile Reload", "配置热重载"),
                        icon = Icons.Default.Refresh,
                        iconTint = colors.teal,
                        onClick = onOpenProfileReload,
                    )
                    CardDivider()
                    SettingNavigationRow(
                        title = l10n("Profile Override", "路由覆写选项"),
                        icon = Icons.Default.Tune,
                        iconTint = colors.purple,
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
                        iconTint = colors.orange,
                        onClick = onOpenCoreInfo,
                    )
                    CardDivider()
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
                    CardDivider()
                    SettingNavigationRow(
                        title = l10n("Community", "加入群聊"),
                        icon = Icons.Default.Forum,
                        iconTint = colors.teal,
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
                        iconTint = colors.red,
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
                        subtitle = l10n("Android VPN services run in full app RAM; disable limit for faster throughput.", "Android VPN 拥有完整内存空间，建议开启以获得更高吞吐量。"),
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
                TextButton(
                    onClick = {
                        prefs.resetVpnSettings()
                        ignoreMemoryLimit = prefs.isIgnoreMemoryLimit()
                        bypassLan = prefs.isBypassLan()
                        bootAutoConnect = prefs.isBootAutoConnect()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(l10n("Reset Defaults", "恢复默认设置"), color = colors.red)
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
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                PerAppProxyMode.entries.forEachIndexed { idx, m ->
                    val label = when (m) {
                        PerAppProxyMode.DISABLED -> l10n("Disabled", "全部代理")
                        PerAppProxyMode.ALLOW_LIST -> l10n("Allow List", "仅代理选中")
                        PerAppProxyMode.DISALLOW_LIST -> l10n("Bypass List", "绕过选中")
                    }
                    SegmentedButton(
                        selected = mode == m,
                        onClick = {
                            mode = m
                            prefs.setPerAppProxyMode(m)
                        },
                        shape = SegmentedButtonDefaults.itemShape(idx, PerAppProxyMode.entries.size),
                    ) {
                        Text(label, fontSize = 11.sp, maxLines = 1)
                    }
                }
            }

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
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text(l10n("Search app name or package...", "搜索应用名或包名..."), fontSize = 13.sp) },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                )
                if (isLoading) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(filteredApps, key = { it.packageName }) { app ->
                            val checked = app.packageName in selectedPackages
                            GroupedCard {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            val next = if (checked) selectedPackages - app.packageName else selectedPackages + app.packageName
                                            selectedPackages = next
                                            prefs.setPerAppPackages(next)
                                        }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(app.label, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.primaryText)
                                        Text(app.packageName, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = colors.secondaryText)
                                    }
                                    Checkbox(
                                        checked = checked,
                                        onCheckedChange = { isChecked ->
                                            val next = if (isChecked) selectedPackages + app.packageName else selectedPackages - app.packageName
                                            selectedPackages = next
                                            prefs.setPerAppPackages(next)
                                        },
                                    )
                                }
                            }
                        }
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
                    Column(modifier = Modifier.padding(14.dp)) {
                        OutlinedTextField(
                            value = maxLinesStr,
                            onValueChange = { raw ->
                                val filtered = raw.filter(Char::isDigit)
                                maxLinesStr = filtered
                                filtered.toIntOrNull()?.let { prefs.setMaxLogLines(it) }
                            },
                            label = { Text(l10n("Max Log Lines (50 - 2000)", "最大日志保留行数 (50 - 2000)")) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
            item {
                TextButton(
                    onClick = {
                        prefs.resetGeneralSettings()
                        systemProxy = prefs.isSystemProxyEnabled()
                        maxLinesStr = prefs.getMaxLogLines().toString()
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(l10n("Reset Defaults", "恢复默认设置"), color = colors.red)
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
    val colors = SurgeTheme.colors
    var content by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        content = withContext(Dispatchers.IO) {
            val file = VpnController.serviceLogFile(context)
            if (file.exists()) file.readText(Charsets.UTF_8) else ""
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
                        runCatching { VpnController.serviceLogFile(context).writeText("") }
                        content = ""
                    }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = colors.red)
                    }
                },
            )
        },
    ) { padding ->
        if (content.isBlank()) {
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
                item {
                    Text(
                        text = content,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = colors.primaryText,
                    )
                }
            }
        }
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
            Button(
                enabled = status == VpnConnectionState.STARTED,
                onClick = {
                    scope.launch {
                        VpnController.reloadService()
                        message = l10n("Reload signal dispatched to running VPN service.", "已向运行中的 VPN 服务发送热重载指令。")
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentBlue),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(l10n("Reload Running Service", "热重载当前运行配置"))
            }
            if (message != null) {
                Text(message!!, fontSize = 13.sp, color = colors.green)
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
            TextButton(
                onClick = {
                    prefs.resetProfileOverride()
                    excludeDefault = prefs.isExcludeDefaultRoute()
                    useSubRanges = prefs.isAutoRouteUseSubRanges()
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(l10n("Reset Defaults", "恢复默认设置"), color = colors.red)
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
            GroupedCard(contentPadding = PaddingValues(14.dp)) {
                SettingSwitchRow(
                    title = l10n("Enable Clash API Controller", "启用 Clash API 外部控制器"),
                    checked = config.enabled,
                    onCheckedChange = { config = config.copy(enabled = it) },
                )
                if (config.enabled) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = config.address,
                        onValueChange = { config = config.copy(address = it) },
                        label = { Text(l10n("Listen Address", "监听地址")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = config.secret,
                        onValueChange = { config = config.copy(secret = it) },
                        label = { Text("Secret") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = config.externalUI,
                        onValueChange = { config = config.copy(externalUI = it) },
                        label = { Text("External UI") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Button(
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
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentBlue),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(l10n("Save", "保存配置"))
            }
            if (savedFeedback != null) Text(savedFeedback!!, fontSize = 13.sp, color = colors.accentBlue)
        }
    }
}

@Composable
fun CoreScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors
    val version = remember { runCatching { Libbox.version() }.getOrDefault("1.11.0") }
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
            runCatching { Libbox.formatBytes(totalBytes) }.getOrDefault("$totalBytes B")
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
            GroupedCard(contentPadding = PaddingValues(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Info, contentDescription = null, tint = colors.accentBlue)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text("sing-box Core", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = colors.primaryText)
                        Text("libbox $version (Android 10+)", fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = colors.secondaryText)
                        Text(
                            "${l10n("Working Data", "运行目录占用")}: $workingSize",
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = colors.secondaryText,
                        )
                    }
                }
            }
            OutlinedButton(
                enabled = !isResetting,
                onClick = {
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
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(l10n("Reset Core Working State", "重置内核运行状态"), color = colors.accentBlue)
            }
            if (resetFeedback != null) {
                Text(resetFeedback!!, fontSize = 13.sp, color = colors.accentBlue)
            }
        }
    }
}

private fun directoryByteSize(dir: File): Long {
    if (!dir.exists()) return 0L
    if (dir.isFile) return dir.length()
    return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}
