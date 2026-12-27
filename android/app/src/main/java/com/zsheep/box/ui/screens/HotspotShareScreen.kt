package com.zsheep.box.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SettingsEthernet
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.hotspot.HotspotBandHint
import com.zsheep.box.hotspot.HotspotInterfaceMatcher
import com.zsheep.box.hotspot.HotspotShareConfig
import com.zsheep.box.hotspot.HotspotShareMode
import com.zsheep.box.service.VpnConnectionState
import com.zsheep.box.service.VpnController
import com.zsheep.box.ui.components.BadgePill
import com.zsheep.box.ui.components.CardDivider
import com.zsheep.box.ui.components.GroupedCard
import com.zsheep.box.ui.components.SectionFooter
import com.zsheep.box.ui.components.SectionHeader
import com.zsheep.box.ui.components.SettingCheckRow
import com.zsheep.box.ui.components.SettingNavigationRow
import com.zsheep.box.ui.components.SettingSwitchRow
import com.zsheep.box.ui.components.SurgeTopBar
import com.zsheep.box.ui.components.l10n
import com.zsheep.box.ui.theme.SurgeTheme
import kotlinx.coroutines.launch

@Composable
fun HotspotShareScreen(
    onBack: () -> Unit,
    onOpenVpnSettings: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val colors = SurgeTheme.colors
    val scope = rememberCoroutineScope()

    val vpnStatus by VpnController.status.collectAsState()
    val runtimeState by VpnController.hotspotState.collectAsState()

    var enabled by remember { mutableStateOf(prefs.isHotspotShareEnabled()) }
    var mode by remember {
        mutableStateOf(
            prefs.getHotspotShareMode().let { if (it == HotspotShareMode.OFF) HotspotShareMode.ROOT_HYBRID_DIRECT else it },
        )
    }
    var manualInterface by remember { mutableStateOf(prefs.getHotspotManualInterface()) }
    var redirPortText by remember { mutableStateOf(prefs.getHotspotRedirPort().toString()) }
    var dnsPortText by remember { mutableStateOf(prefs.getHotspotDnsPort().toString()) }
    var lanPortText by remember { mutableStateOf(prefs.getHotspotLanProxyPort().toString()) }
    var lanUsername by remember { mutableStateOf(prefs.getHotspotLanProxyUsername()) }
    var lanPassword by remember { mutableStateOf(prefs.getHotspotLanProxyPassword()) }
    var hijackDns by remember { mutableStateOf(prefs.isHotspotHijackDns()) }
    var blockIpv6 by remember { mutableStateOf(prefs.isHotspotBlockIpv6()) }
    var disableOffload by remember { mutableStateOf(prefs.isHotspotDisableTetherOffload()) }
    var enableSysctl by remember { mutableStateOf(prefs.isHotspotSysctlTuning()) }
    var keepAwake by remember { mutableStateOf(prefs.isHotspotKeepAwake()) }
    var sysCompatZeroRoute by remember { mutableStateOf(prefs.isHotspotSystemCompatZeroRoute()) }
    var ignoreMemoryLimit by remember { mutableStateOf(prefs.isIgnoreMemoryLimit()) }

    var isWorking by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    fun buildConfig(): HotspotShareConfig {
        val redirPort = redirPortText.toIntOrNull()?.takeIf { HotspotInterfaceMatcher.isValidPort(it) }
            ?: HotspotShareConfig.DEFAULT_REDIR_PORT
        val dnsPort = dnsPortText.toIntOrNull()?.takeIf { HotspotInterfaceMatcher.isValidPort(it) }
            ?: HotspotShareConfig.DEFAULT_DNS_PORT
        val lanPort = lanPortText.toIntOrNull()?.takeIf { HotspotInterfaceMatcher.isValidPort(it) }
            ?: HotspotShareConfig.DEFAULT_LAN_PROXY_PORT
        return HotspotShareConfig(
            enabled = enabled,
            mode = if (enabled) mode else HotspotShareMode.OFF,
            manualInterface = manualInterface.trim(),
            redirPort = redirPort,
            dnsPort = dnsPort,
            lanProxyPort = lanPort,
            lanProxyUsername = lanUsername.trim(),
            lanProxyPassword = lanPassword,
            hijackDns = hijackDns,
            blockIpv6 = blockIpv6,
            disableTetherOffload = disableOffload,
            enableSysctlTuning = enableSysctl,
            keepAwake = keepAwake,
            systemCompatZeroRoute = sysCompatZeroRoute,
        )
    }

    fun persistConfig() {
        val cfg = buildConfig()
        prefs.saveHotspotShareConfig(
            cfg.copy(mode = mode),
        )
    }

    fun copyToClipboard(label: String, value: String) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        cm.setPrimaryClip(ClipData.newPlainText(label, value))
        statusMessage = l10n("Copied: $value", "已复制：$value")
    }

    LaunchedEffect(Unit) {
        ignoreMemoryLimit = prefs.isIgnoreMemoryLimit()
        VpnController.refreshHotspotState(context, probeRoot = true)
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Hotspot Share", "热点共享"),
                onBack = onBack,
                actions = {
                    IconButton(
                        enabled = !isWorking,
                        onClick = {
                            scope.launch {
                                isWorking = true
                                VpnController.refreshHotspotState(context, probeRoot = true)
                                isWorking = false
                                statusMessage = l10n("Status refreshed.", "状态已刷新。")
                            }
                        },
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = l10n("Refresh", "刷新"),
                            tint = colors.accentBlue,
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Runtime Status Summary Card
            item {
                GroupedCard(contentPadding = PaddingValues(16.dp)) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.WifiTethering,
                                    contentDescription = null,
                                    tint = if (runtimeState.isActive) colors.green else colors.accentBlue,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = hotspotModeTitle(runtimeState.effectiveMode),
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primaryText,
                                )
                            }
                            BadgePill(
                                text = when {
                                    runtimeState.isActive -> l10n("ACTIVE", "运行中")
                                    enabled -> l10n("READY", "待应用")
                                    else -> l10n("OFF", "已关闭")
                                },
                                backgroundColor = (if (runtimeState.isActive) colors.green else colors.secondaryText)
                                    .copy(alpha = 0.14f),
                                textColor = if (runtimeState.isActive) colors.green else colors.secondaryText,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CapabilityChip(
                                modifier = Modifier.weight(1f),
                                label = "Root",
                                value = when (runtimeState.rootAvailable) {
                                    true -> l10n("OK", "可用")
                                    false -> l10n("No", "不可用")
                                    null -> "--"
                                },
                                ok = runtimeState.rootAvailable == true,
                            )
                            CapabilityChip(
                                modifier = Modifier.weight(1f),
                                label = "xt_REDIRECT",
                                value = when (runtimeState.hasXtRedirect) {
                                    true -> l10n("Yes", "支持")
                                    false -> l10n("No", "不支持")
                                    null -> "--"
                                },
                                ok = runtimeState.hasXtRedirect == true,
                            )
                            CapabilityChip(
                                modifier = Modifier.weight(1f),
                                label = l10n("Clients", "设备数"),
                                value = runtimeState.connectedClients.toString(),
                                ok = runtimeState.connectedClients > 0,
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            StatusKvRow(
                                label = l10n("Hotspot Interface", "热点网卡"),
                                value = buildString {
                                    append(runtimeState.activeInterface.ifEmpty { l10n("Not detected", "未检测到") })
                                    if (runtimeState.activeInterfaceIp.isNotEmpty()) {
                                        append(" (${runtimeState.activeInterfaceIp})")
                                    }
                                },
                            )
                            StatusKvRow(
                                label = l10n("VPN Tunnel", "VPN 隧道网卡"),
                                value = runtimeState.vpnTunInterface.ifEmpty { "--" },
                            )
                            StatusKvRow(
                                label = l10n("Band / Link", "频段 / 链路"),
                                value = when (runtimeState.bandHint) {
                                    HotspotBandHint.BAND_2_4GHZ -> "2.4 GHz"
                                    HotspotBandHint.BAND_5GHZ -> "5 GHz"
                                    HotspotBandHint.BAND_6GHZ -> "6 GHz"
                                    HotspotBandHint.ETHERNET_USB -> l10n("USB / Ethernet", "USB / 有线共享")
                                    HotspotBandHint.UNKNOWN -> "--"
                                },
                            )
                            if (runtimeState.iptablesBinary.isNotEmpty()) {
                                StatusKvRow(
                                    label = "iptables",
                                    value = runtimeState.iptablesBinary,
                                )
                            }
                        }

                        if (runtimeState.bandHint == HotspotBandHint.BAND_2_4GHZ) {
                            WarningBanner(
                                text = l10n(
                                    "2.4 GHz hotspot detected. Switch system hotspot to 5 GHz (or use USB tethering) for full throughput.",
                                    "当前热点为 2.4 GHz，无线速率将受限。建议切换系统热点至 5 GHz 或改用 USB 共享网络以获得满速。",
                                ),
                                color = colors.orange,
                            )
                        }

                        runtimeState.fallbackReason?.let { reason ->
                            WarningBanner(text = reason, color = colors.orange)
                        }
                        runtimeState.lastError?.let { err ->
                            WarningBanner(text = err, color = colors.red)
                        }
                        statusMessage?.let { msg ->
                            Text(
                                text = msg,
                                fontSize = 12.sp,
                                color = colors.accentBlue,
                            )
                        }
                    }
                }
            }

            if (!ignoreMemoryLimit) {
                item {
                    GroupedCard(contentPadding = PaddingValues(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Memory,
                                contentDescription = null,
                                tint = colors.orange,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = l10n("Memory Limit Enabled", "已开启内核内存限制"),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primaryText,
                                )
                                Text(
                                    text = l10n(
                                        "Enable 'Ignore Memory Limit' in VPN Settings for higher hotspot throughput.",
                                        "建议在「VPN 隧道设置」中开启「忽略内核内存限制」，避免高并发热点共享被 GC 限速。",
                                    ),
                                    fontSize = 12.sp,
                                    color = colors.secondaryText,
                                )
                            }
                            TextButton(onClick = onOpenVpnSettings) {
                                Text(l10n("Open", "前往"), color = colors.accentBlue)
                            }
                        }
                    }
                }
            }

            // Master Switch & Mode Selector
            item {
                SectionHeader(l10n("Sharing Mode", "共享模式"))
                GroupedCard {
                    SettingSwitchRow(
                        title = l10n("Enable Hotspot Sharing", "开启热点 / USB 共享"),
                        subtitle = l10n(
                            "Share this VPN proxy with devices connected via Wi-Fi hotspot or USB tethering.",
                            "让连接本机热点或 USB 共享网络的其他设备无感访问代理。",
                        ),
                        icon = Icons.Default.WifiTethering,
                        iconTint = colors.green,
                        checked = enabled,
                        onCheckedChange = {
                            enabled = it
                            persistConfig()
                        },
                    )
                    CardDivider()
                    SettingCheckRow(
                        title = l10n("Root Direct TCP + TUN UDP (Recommended)", "Root 混合直连（推荐）"),
                        subtitle = l10n(
                            "TCP & DNS bypass tun* via iptables REDIRECT; UDP routes via policy table 2025 to tun*.",
                            "TCP/DNS 经 iptables REDIRECT 直达内核绕过 tun*；非 53 UDP 经策略路由转发 tun*。",
                        ),
                        checked = mode == HotspotShareMode.ROOT_HYBRID_DIRECT,
                        onClick = {
                            mode = HotspotShareMode.ROOT_HYBRID_DIRECT
                            persistConfig()
                        },
                    )
                    CardDivider()
                    SettingCheckRow(
                        title = l10n("Root TUN Forward", "Root TUN 转发（兼容兜底）"),
                        subtitle = l10n(
                            "Routes all hotspot IPv4 traffic to the VPN tun interface. Works without xt_REDIRECT.",
                            "将热点 IPv4 流量统一转发至动态 VPN tun 网卡，兼容裁剪了 REDIRECT 模块的内核。",
                        ),
                        checked = mode == HotspotShareMode.ROOT_TUN_FORWARD,
                        onClick = {
                            mode = HotspotShareMode.ROOT_TUN_FORWARD
                            persistConfig()
                        },
                    )
                    CardDivider()
                    SettingCheckRow(
                        title = l10n("LAN Proxy (No Root)", "局域网代理（免 Root 通用）"),
                        subtitle = l10n(
                            "Exposes a mixed HTTP/SOCKS5 proxy bound to the hotspot interface IP.",
                            "在热点网卡 IP 上监听 mixed（HTTP/SOCKS5）代理，任何系统均可用。",
                        ),
                        checked = mode == HotspotShareMode.LAN_PROXY,
                        onClick = {
                            mode = HotspotShareMode.LAN_PROXY
                            persistConfig()
                        },
                    )
                    CardDivider()
                    SettingCheckRow(
                        title = l10n("System Compat (No Root, Android 14-16)", "系统热点兼容（免 Root）"),
                        subtitle = l10n(
                            "For OEM ROMs with built-in 'Allow clients to use VPN'. Optionally injects 0.0.0.0/32 route.",
                            "适配自带「允许已连接设备使用 VPN」的类原生 ROM，可选补充 0.0.0.0/32 路由。",
                        ),
                        checked = mode == HotspotShareMode.SYSTEM_COMPAT,
                        onClick = {
                            mode = HotspotShareMode.SYSTEM_COMPAT
                            persistConfig()
                        },
                    )
                }
            }

            // LAN Proxy endpoint & optional auth
            if (mode == HotspotShareMode.LAN_PROXY) {
                item {
                    SectionHeader(l10n("LAN Proxy Access", "局域网代理地址"))
                    val displayIp = runtimeState.activeInterfaceIp.ifEmpty { "192.168.43.1" }
                    val port = lanPortText.toIntOrNull()?.takeIf { HotspotInterfaceMatcher.isValidPort(it) }
                        ?: HotspotShareConfig.DEFAULT_LAN_PROXY_PORT
                    val httpUrl = "http://$displayIp:$port"
                    val socksUrl = "socks5://$displayIp:$port"
                    GroupedCard(contentPadding = PaddingValues(16.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("HTTP / HTTPS", fontSize = 11.sp, color = colors.secondaryText)
                                    Text(
                                        text = httpUrl,
                                        fontSize = 14.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primaryText,
                                    )
                                }
                                IconButton(onClick = { copyToClipboard("HTTP Proxy", httpUrl) }) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, tint = colors.accentBlue, modifier = Modifier.size(18.dp))
                                }
                            }
                            CardDivider(startIndent = 0.dp)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("SOCKS5", fontSize = 11.sp, color = colors.secondaryText)
                                    Text(
                                        text = socksUrl,
                                        fontSize = 14.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primaryText,
                                    )
                                }
                                IconButton(onClick = { copyToClipboard("SOCKS5 Proxy", socksUrl) }) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = null, tint = colors.accentBlue, modifier = Modifier.size(18.dp))
                                }
                            }
                            OutlinedTextField(
                                value = lanPortText,
                                onValueChange = {
                                    lanPortText = it.filter { ch -> ch.isDigit() }
                                    persistConfig()
                                },
                                label = { Text(l10n("Listen Port", "监听端口")) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OutlinedTextField(
                                    value = lanUsername,
                                    onValueChange = {
                                        lanUsername = it
                                        persistConfig()
                                    },
                                    label = { Text(l10n("Username (opt)", "用户名（可选）")) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = lanPassword,
                                    onValueChange = {
                                        lanPassword = it
                                        persistConfig()
                                    },
                                    label = { Text(l10n("Password (opt)", "密码（可选）")) },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                    SectionFooter(
                        l10n(
                            "Leave username & password empty for open access on the hotspot network. Reload VPN after changing hotspot IP or port.",
                            "用户名和密码同时留空时免认证；若热点刚开启或切换了 IP/端口，请点击下方「应用并重载 VPN」。",
                        ),
                    )
                }
            }

            // Interface Selection
            if (mode.requiresRoot || mode == HotspotShareMode.LAN_PROXY) {
                item {
                    SectionHeader(l10n("Downstream Interface", "下游网卡"))
                    GroupedCard(contentPadding = PaddingValues(16.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = manualInterface,
                                onValueChange = {
                                    manualInterface = it
                                    persistConfig()
                                },
                                label = { Text(l10n("Auto-detect when empty (e.g. wlan1, ap0, rndis0)", "留空自动检测（如 wlan1 / ap0 / rndis0）")) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (runtimeState.detectedInterfaces.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    InterfaceChip(
                                        label = l10n("Auto", "自动"),
                                        selected = manualInterface.isBlank(),
                                        onClick = {
                                            manualInterface = ""
                                            persistConfig()
                                        },
                                    )
                                    runtimeState.detectedInterfaces.forEach { info ->
                                        val label = buildString {
                                            append(info.name)
                                            if (!info.ipv4.isNullOrEmpty()) append(" · ${info.ipv4}")
                                        }
                                        InterfaceChip(
                                            label = label,
                                            selected = manualInterface == info.name,
                                            onClick = {
                                                manualInterface = info.name
                                                persistConfig()
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Root Tuning & Ports
            if (mode.requiresRoot) {
                item {
                    SectionHeader(l10n("Root Performance & Safety", "性能与安全选项"))
                    GroupedCard {
                        SettingSwitchRow(
                            title = l10n("Hijack DNS (port 53)", "劫持热点 DNS（53 端口）"),
                            subtitle = l10n(
                                "Redirect client DNS to sing-box DNS module (supports Fake-IP).",
                                "将热点客户端 DNS 重定向到内核 DNS 模块（完整支持 Fake-IP）。",
                            ),
                            icon = Icons.Default.Dns,
                            iconTint = colors.accentBlue,
                            checked = hijackDns,
                            enabled = mode == HotspotShareMode.ROOT_HYBRID_DIRECT,
                            onCheckedChange = {
                                hijackDns = it
                                persistConfig()
                            },
                        )
                        CardDivider()
                        SettingSwitchRow(
                            title = l10n("Block Forwarded IPv6", "阻断热点 IPv6 转发"),
                            subtitle = l10n(
                                "Prevents clients from leaking traffic over IPv6 outside the IPv4 proxy path.",
                                "防止下游设备绕过 IPv4 代理通过 IPv6 泄漏直连流量。",
                            ),
                            icon = Icons.Default.Security,
                            iconTint = colors.indigo,
                            checked = blockIpv6,
                            onCheckedChange = {
                                blockIpv6 = it
                                persistConfig()
                            },
                        )
                        CardDivider()
                        SettingSwitchRow(
                            title = l10n("Disable Tether Hardware Offload", "关闭硬件 Tethering Offload"),
                            subtitle = l10n(
                                "Prevents packets from bypassing iptables on Snapdragon/MediaTek chips (restored on stop).",
                                "避免数据包绕过 iptables 直通基带导致断流或无法分流（停止时自动恢复）。",
                            ),
                            icon = Icons.Default.Router,
                            iconTint = colors.orange,
                            checked = disableOffload,
                            onCheckedChange = {
                                disableOffload = it
                                persistConfig()
                            },
                        )
                        CardDivider()
                        SettingSwitchRow(
                            title = l10n("Keep CPU & Wi-Fi Awake", "保持 CPU 与低延迟 Wi-Fi 锁"),
                            subtitle = l10n(
                                "Acquires PARTIAL_WAKE_LOCK & WIFI_MODE_FULL_LOW_LATENCY during sharing.",
                                "共享期间防止熄屏降频或 Wi-Fi 休眠引发延迟抖动。",
                            ),
                            icon = Icons.Default.BatteryChargingFull,
                            iconTint = colors.green,
                            checked = keepAwake,
                            onCheckedChange = {
                                keepAwake = it
                                persistConfig()
                            },
                        )
                        CardDivider()
                        SettingSwitchRow(
                            title = l10n("Optional High-BDP sysctl Tuning", "可选高带宽 sysctl 调优"),
                            subtitle = l10n(
                                "Raises rmem/wmem/backlog to 8MB (backed up & restored on stop).",
                                "按需将 rmem/wmem/backlog 调至 8MB，默认关闭；停止时自动还原原值。",
                            ),
                            icon = Icons.Default.Speed,
                            iconTint = colors.teal,
                            checked = enableSysctl,
                            onCheckedChange = {
                                enableSysctl = it
                                persistConfig()
                            },
                        )
                    }
                }

                if (mode == HotspotShareMode.ROOT_HYBRID_DIRECT) {
                    item {
                        SectionHeader(l10n("Internal Ports", "内核重定向端口"))
                        GroupedCard(contentPadding = PaddingValues(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedTextField(
                                    value = redirPortText,
                                    onValueChange = {
                                        redirPortText = it.filter { ch -> ch.isDigit() }
                                        persistConfig()
                                    },
                                    label = { Text("Redirect TCP") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                                OutlinedTextField(
                                    value = dnsPortText,
                                    onValueChange = {
                                        dnsPortText = it.filter { ch -> ch.isDigit() }
                                        persistConfig()
                                    },
                                    label = { Text("DNS Direct") },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }

            if (mode == HotspotShareMode.SYSTEM_COMPAT) {
                item {
                    SectionHeader(l10n("System Compatibility", "系统兼容选项"))
                    GroupedCard {
                        SettingSwitchRow(
                            title = l10n("Add 0.0.0.0/32 Host Route", "补充 0.0.0.0/32 路由"),
                            subtitle = l10n(
                                "Fixes upstream=null on Android 14-16 when split /1 routes are used.",
                                "解决部分 Android 14–16 系统在拆分路由下判定上游 VPN 为空导致断网的问题。",
                            ),
                            icon = Icons.Default.Tune,
                            iconTint = colors.purple,
                            checked = sysCompatZeroRoute,
                            onCheckedChange = {
                                sysCompatZeroRoute = it
                                persistConfig()
                            },
                        )
                    }
                }
            }

            // System Hotspot Shortcut
            item {
                SectionHeader(l10n("System Shortcut", "系统设置"))
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("Open Hotspot & Tethering Settings", "打开系统热点与网络共享"),
                        icon = Icons.Default.Wifi,
                        iconTint = colors.accentBlue,
                        onClick = {
                            val opened = runCatching {
                                val intent = Intent().apply {
                                    component = ComponentName(
                                        "com.android.settings",
                                        "com.android.settings.TetherSettings",
                                    )
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                }
                                context.startActivity(intent)
                                true
                            }.getOrDefault(false)
                            if (!opened) {
                                runCatching {
                                    context.startActivity(
                                        Intent(Settings.ACTION_WIRELESS_SETTINGS).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        },
                                    )
                                }
                            }
                        },
                    )
                }
            }

            // Action Buttons
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        enabled = !isWorking,
                        onClick = {
                            persistConfig()
                            scope.launch {
                                isWorking = true
                                if (vpnStatus == VpnConnectionState.STARTED) {
                                    VpnController.reloadService()
                                    statusMessage = l10n(
                                        "Configuration saved and VPN reloaded.",
                                        "已保存配置并重载 VPN 服务。",
                                    )
                                } else {
                                    VpnController.refreshHotspotState(context, probeRoot = true)
                                    statusMessage = l10n(
                                        "Saved. Start VPN to activate hotspot sharing.",
                                        "已保存，启动 VPN 后将自动应用热点共享。",
                                    )
                                }
                                isWorking = false
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.accentBlue),
                    ) {
                        if (isWorking) {
                            CircularProgressIndicator(
                                color = Color.White,
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                        Text(
                            text = if (vpnStatus == VpnConnectionState.STARTED) {
                                l10n("Apply & Reload VPN", "应用并重载 VPN")
                            } else {
                                l10n("Save Settings", "保存设置")
                            },
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    OutlinedButton(
                        enabled = !isWorking,
                        onClick = {
                            scope.launch {
                                isWorking = true
                                val res = VpnController.cleanupHotspotRules(context)
                                statusMessage = res
                                isWorking = false
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.DeleteSweep,
                            contentDescription = null,
                            tint = colors.red,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = l10n("Clean Residual Rules Now", "立即清理残留规则"),
                            color = colors.red,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }
}

fun hotspotModeTitle(mode: HotspotShareMode): String = when (mode) {
    HotspotShareMode.OFF -> l10n("Inactive", "未开启")
    HotspotShareMode.ROOT_HYBRID_DIRECT -> l10n("Root Direct Hybrid", "Root 混合直连")
    HotspotShareMode.ROOT_TUN_FORWARD -> l10n("Root TUN Forward", "Root TUN 转发")
    HotspotShareMode.LAN_PROXY -> l10n("LAN Proxy", "局域网代理")
    HotspotShareMode.SYSTEM_COMPAT -> l10n("System Compat", "系统兼容")
}

@Composable
private fun CapabilityChip(
    modifier: Modifier = Modifier,
    label: String,
    value: String,
    ok: Boolean,
) {
    val colors = SurgeTheme.colors
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = colors.groupedBackground,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(text = label, fontSize = 11.sp, color = colors.secondaryText, maxLines = 1)
            Text(
                text = value,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (ok) colors.green else colors.primaryText,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun StatusKvRow(label: String, value: String) {
    val colors = SurgeTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, fontSize = 12.sp, color = colors.secondaryText)
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = value,
            fontSize = 12.sp,
            fontFamily = FontFamily.Monospace,
            color = colors.primaryText,
            maxLines = 1,
        )
    }
}

@Composable
private fun WarningBanner(text: String, color: Color) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Icons.Default.Warning,
            contentDescription = null,
            tint = color,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(16.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(text = text, fontSize = 12.sp, lineHeight = 16.sp, color = color)
    }
}

@Composable
private fun InterfaceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = SurgeTheme.colors
    Surface(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(999.dp),
        color = if (selected) colors.accentBlue else colors.tertiaryBackground.copy(alpha = 0.7f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.SettingsEthernet,
                contentDescription = null,
                tint = if (selected) Color.White else colors.secondaryText,
                modifier = Modifier.size(14.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (selected) Color.White else colors.primaryText,
                maxLines = 1,
            )
        }
    }
}
