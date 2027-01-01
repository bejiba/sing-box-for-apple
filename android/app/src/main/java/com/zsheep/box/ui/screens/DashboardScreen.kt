package com.zsheep.box.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Rule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.SentimentSatisfied
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zsheep.box.R
import com.zsheep.box.model.ConfigJSONHelper
import com.zsheep.box.service.ProxySpeedTracker
import com.zsheep.box.service.VpnConnectionState
import com.zsheep.box.hotspot.HotspotBandHint
import com.zsheep.box.service.VpnController
import com.zsheep.box.ui.components.CardActionPillButton
import com.zsheep.box.ui.components.CardDivider
import com.zsheep.box.ui.components.GroupedCard
import com.zsheep.box.ui.components.IosSwitch
import com.zsheep.box.ui.components.SectionHeader
import com.zsheep.box.ui.components.SettingNavigationRow
import com.zsheep.box.ui.components.l10n
import com.zsheep.box.ui.theme.SurgeTheme
import com.zsheep.box.ui.viewmodel.DashboardRuntimeHolder
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    runtime: DashboardRuntimeHolder,
    onToggleVpn: () -> Unit,
    onOpenConnections: () -> Unit,
    onOpenDnsCache: () -> Unit,
    onOpenProfiles: () -> Unit,
    onOpenNewProfile: () -> Unit,
    onOpenEditContent: (Long) -> Unit,
    onOpenVisualEditor: (Long) -> Unit,
    onOpenRules: (Long) -> Unit,
    onOpenMitMCert: (Long) -> Unit,
    onOpenMitMHostnames: (Long) -> Unit,
    onOpenRewriteRules: (Long) -> Unit,
    onOpenRewriteHistory: (Long) -> Unit,
    onOpenHotspotShare: () -> Unit,
) {
    val colors = SurgeTheme.colors
    val vpnStatus by VpnController.status.collectAsState()
    val lastError by VpnController.lastError.collectAsState()
    val meta by runtime.profileMeta.collectAsState()

    DisposableEffect(runtime) {
        runtime.retainClashMode()
        onDispose { runtime.releaseClashMode() }
    }

    val statusSnap by runtime.statusClient.status.collectAsState()
    val clashModes by runtime.clashModeClient.clashModeList.collectAsState()
    val currentClashMode by runtime.clashModeClient.clashMode.collectAsState()
    val activeConnections by runtime.connectionsClient.activeConnectionCount.collectAsState()
    val proxyUpSpeed by runtime.connectionsClient.proxyUplinkSpeed.collectAsState()
    val proxyDownSpeed by runtime.connectionsClient.proxyDownlinkSpeed.collectAsState()
    val dnsDomainCount by runtime.connectionsClient.observedDnsCount.collectAsState()
    val hotspotState by VpnController.hotspotState.collectAsState()

    var showProfileSheet by remember { mutableStateOf(false) }

    val selectedProfile = meta.selectedProfile
    val isConnected = vpnStatus == VpnConnectionState.STARTED
    val isBusy = vpnStatus == VpnConnectionState.STARTING ||
        vpnStatus == VpnConnectionState.STOPPING ||
        vpnStatus == VpnConnectionState.REASSERTING

    if (!lastError.isNullOrEmpty()) {
        AlertDialog(
            onDismissRequest = { VpnController.clearError() },
            title = { Text(l10n("Service Error", "服务错误")) },
            text = { Text(lastError ?: "") },
            confirmButton = {
                TextButton(onClick = { VpnController.clearError() }) {
                    Text(l10n("OK", "确定"))
                }
            },
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.groupedBackground),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Header: Profile dropdown + Start/Stop pill button
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { showProfileSheet = true }
                        .padding(vertical = 4.dp, horizontal = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = selectedProfile?.name ?: l10n("No Profile", "未选择配置"),
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Normal,
                        color = colors.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .background(
                                if (colors.isDark) Color.White.copy(alpha = 0.12f)
                                else Color.Black.copy(alpha = 0.06f)
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.ExpandMore,
                            contentDescription = l10n("Switch Profile", "切换配置"),
                            tint = colors.primaryText,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                Spacer(modifier = Modifier.width(12.dp))

                val buttonBg = if (vpnStatus.isConnectedOrBusy) colors.green else colors.accentBlue
                Button(
                    onClick = onToggleVpn,
                    enabled = selectedProfile != null && !isBusy,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = buttonBg,
                        contentColor = Color.White,
                        disabledContainerColor = buttonBg.copy(alpha = 0.55f),
                        disabledContentColor = Color.White.copy(alpha = 0.8f),
                    ),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                    modifier = Modifier.height(36.dp),
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = Color.White,
                            strokeWidth = 2.dp,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                    }
                    Text(
                        text = if (vpnStatus.isConnectedOrBusy) {
                            stringResource(R.string.stop)
                        } else {
                            stringResource(R.string.start)
                        },
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // Empty profile onboarding prompt when no profile exists
        if (meta.allProfiles.isEmpty()) {
            item {
                GroupedCard {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = l10n("No Configuration Profile", "暂无配置文件"),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primaryText,
                        )
                        Text(
                            text = l10n(
                                "Create a local config, import JSON/share links, or download from a remote URL.",
                                "创建一个本地配置、导入 JSON / 节点分享链接，或从远程订阅地址下载。",
                            ),
                            fontSize = 13.sp,
                            color = colors.secondaryText,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = onOpenNewProfile,
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accentBlue),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(l10n("New Profile", "新建配置"))
                            }
                            TextButton(onClick = onOpenProfiles) {
                                Text(l10n("Manage", "管理配置"), color = colors.accentBlue)
                            }
                        }
                    }
                }
            }
        }

        // 3-Mode Selector Cards (Rule / Direct / Global)
        item {
            val modes = remember(clashModes) {
                val base = listOf("Rule", "Direct", "Global")
                if (clashModes.isEmpty()) base else base
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                modes.forEach { modeKey ->
                    val label = when (modeKey.lowercase()) {
                        "rule" -> stringResource(R.string.mode_rule)
                        "direct" -> stringResource(R.string.mode_direct)
                        "global" -> stringResource(R.string.mode_global)
                        else -> modeKey
                    }
                    val icon = when (modeKey.lowercase()) {
                        "rule" -> Icons.AutoMirrored.Filled.AltRoute
                        "direct" -> Icons.Default.SwapHoriz
                        else -> Icons.Default.Public
                    }
                    val activeMode = currentClashMode.equals(modeKey, ignoreCase = true) ||
                        (!isConnected && modeKey.equals("Rule", ignoreCase = true) && currentClashMode.isBlank())
                    val matchedServerMode = clashModes.firstOrNull { it.equals(modeKey, ignoreCase = true) } ?: modeKey.lowercase()
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .alpha(if (isConnected || activeMode) 1f else 0.78f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = isConnected) {
                                runtime.setClashMode(matchedServerMode)
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = if (activeMode) colors.accentBlue else colors.cardBackground,
                        border = BorderStroke(0.5.dp, if (activeMode) Color.Transparent else colors.cardBorder),
                    ) {
                        Column(
                            modifier = Modifier
                                .height(78.dp)
                                .padding(horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterVertically),
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (activeMode) Color.White else colors.primaryText,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = label,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (activeMode) Color.White else colors.primaryText,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        // 3-Column Metrics Strip: Status (Memory/Goroutine), Traffic (Uplink/Downlink speed), Traffic Total (Uplink/Downlink)
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricThreeCard(
                    modifier = Modifier.weight(1f),
                    title = stringResource(R.string.card_status),
                    topLabel = stringResource(R.string.label_memory),
                    topValue = statusSnap?.let { ProxySpeedTracker.formatMemoryBytes(it.memoryBytes) } ?: "0 B",
                    bottomLabel = stringResource(R.string.label_goroutine),
                    bottomValue = statusSnap?.goroutines?.toString() ?: "0",
                )
                MetricThreeCard(
                    modifier = Modifier.weight(1f),
                    title = stringResource(R.string.card_traffic),
                    topLabel = stringResource(R.string.label_uplink),
                    topValue = if (isConnected || statusSnap != null) {
                        ProxySpeedTracker.formatSpeed(proxyUpSpeed)
                    } else "0 B/s",
                    bottomLabel = stringResource(R.string.label_downlink),
                    bottomValue = if (isConnected || statusSnap != null) {
                        ProxySpeedTracker.formatSpeed(proxyDownSpeed)
                    } else "0 B/s",
                )
                MetricThreeCard(
                    modifier = Modifier.weight(1f),
                    title = stringResource(R.string.card_traffic_total),
                    topLabel = stringResource(R.string.label_uplink),
                    topValue = statusSnap?.takeIf { it.trafficAvailable }?.let {
                        ProxySpeedTracker.formatBytes(it.uplinkTotal)
                    } ?: "0 B",
                    bottomLabel = stringResource(R.string.label_downlink),
                    bottomValue = statusSnap?.takeIf { it.trafficAvailable }?.let {
                        ProxySpeedTracker.formatBytes(it.downlinkTotal)
                    } ?: "0 B",
                )
            }
        }

        // Quick Stats Card: Active Connections | Route Rules | DNS Cache
        item {
            GroupedCard(cornerRadius = 14.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    QuickStatColumn(
                        modifier = Modifier
                            .weight(1f)
                            .clickable(onClick = onOpenConnections),
                        icon = Icons.Default.SyncAlt,
                        iconTint = colors.accentBlue,
                        value = if (isConnected || statusSnap != null) activeConnections.toString() else "0",
                        label = stringResource(R.string.stat_active_connections),
                    )
                    VerticalMetricDivider()
                    QuickStatColumn(
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                selectedProfile?.let { onOpenRules(it.id) }
                            },
                        icon = Icons.Default.Rule,
                        iconTint = colors.accentBlue,
                        value = meta.routeRulesCount.toString(),
                        label = stringResource(R.string.stat_route_rules),
                    )
                    VerticalMetricDivider()
                    QuickStatColumn(
                        modifier = Modifier
                            .weight(1f)
                            .clickable(onClick = onOpenDnsCache),
                        icon = Icons.Default.Dns,
                        iconTint = colors.accentBlue,
                        value = if (isConnected || statusSnap != null) dnsDomainCount.toString() else "0",
                        label = stringResource(R.string.stat_dns_cache),
                    )
                }
            }
        }

        // Hotspot Share Status Card (Android)
        item {
            GroupedCard(cornerRadius = 14.dp, contentPadding = PaddingValues(14.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenHotspotShare),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(
                                (if (hotspotState.isActive) colors.green else colors.accentBlue)
                                    .copy(alpha = 0.14f),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.WifiTethering,
                            contentDescription = null,
                            tint = if (hotspotState.isActive) colors.green else colors.accentBlue,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = l10n("Hotspot Share", "热点共享"),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.primaryText,
                        )
                        val detail = buildString {
                            if (hotspotState.isActive) {
                                append(hotspotModeTitle(hotspotState.effectiveMode))
                                if (hotspotState.activeInterface.isNotEmpty()) {
                                    append(" · ${hotspotState.activeInterface}")
                                }
                                if (hotspotState.connectedClients > 0) {
                                    append(" · ${hotspotState.connectedClients} ")
                                    append(l10n("client(s)", "设备"))
                                }
                                if (hotspotState.bandHint == HotspotBandHint.BAND_2_4GHZ) {
                                    append(" · 2.4GHz")
                                }
                            } else if (!hotspotState.lastError.isNullOrEmpty()) {
                                append(l10n("Attention needed", "需要检查状态"))
                            } else {
                                append(l10n("Tap to configure Wi-Fi / USB sharing", "点击配置 Wi-Fi 热点或 USB 共享"))
                            }
                        }
                        Text(
                            text = detail,
                            fontSize = 12.sp,
                            color = when {
                                hotspotState.isActive -> colors.green
                                !hotspotState.lastError.isNullOrEmpty() -> colors.orange
                                else -> colors.secondaryText
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    CardActionPillButton(
                        text = if (hotspotState.isActive) l10n("Manage", "管理") else l10n("Setup", "配置"),
                        onClick = onOpenHotspotShare,
                    )
                }
            }
        }

        // MitM Card (iOS aligned: header toggle + centered description + bottom-right gray pill buttons)
        item {
            val pid = selectedProfile?.id ?: -1L
            GroupedCard(cornerRadius = 14.dp, contentPadding = PaddingValues(16.dp)) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Security,
                            contentDescription = null,
                            tint = colors.accentBlue,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.mitm_title),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.primaryText,
                            modifier = Modifier.weight(1f),
                        )
                        IosSwitch(
                            checked = meta.mitmSettings.enabled,
                            enabled = pid > 0,
                            onCheckedChange = { runtime.toggleMitM(it) },
                        )
                    }
                    Text(
                        text = stringResource(R.string.mitm_desc),
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                        color = colors.primaryText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        CardActionPillButton(
                            text = stringResource(R.string.ca_certificate),
                            onClick = { if (pid > 0) onOpenMitMCert(pid) },
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        CardActionPillButton(
                            text = stringResource(R.string.hostnames),
                            onClick = { if (pid > 0) onOpenMitMHostnames(pid) },
                        )
                    }
                }
            }
        }

        // Rewrite Card (iOS aligned: header + centered description + bottom-right gray pill button)
        item {
            val pid = selectedProfile?.id ?: -1L
            GroupedCard(cornerRadius = 14.dp, contentPadding = PaddingValues(16.dp)) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = pid > 0) { onOpenRewriteRules(pid) },
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = null,
                            tint = colors.accentBlue,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = stringResource(R.string.rewrite_title),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.primaryText,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Text(
                        text = stringResource(R.string.rewrite_desc),
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                        color = colors.primaryText,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        CardActionPillButton(
                            text = stringResource(R.string.rewrite_records),
                            onClick = { if (pid > 0) onOpenRewriteHistory(pid) },
                        )
                    }
                }
            }
        }
    }

    if (showProfileSheet) {
        val isZh = remember { Locale.getDefault().language.lowercase().startsWith("zh") }
        val pid = selectedProfile?.id ?: -1L
        ModalBottomSheet(
            onDismissRequest = { showProfileSheet = false },
            containerColor = colors.groupedBackground,
            dragHandle = null,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (colors.isDark) Color(0xFF2C2C2E) else Color.White)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = l10n("Close", "关闭"),
                        fontSize = 15.sp,
                        color = colors.accentBlue,
                        modifier = Modifier.clickable { showProfileSheet = false },
                    )
                    Text(
                        text = l10n("Profiles", "配置文件"),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primaryText,
                    )
                    Text(
                        text = l10n("Manage", "管理"),
                        fontSize = 15.sp,
                        color = colors.accentBlue,
                        modifier = Modifier.clickable {
                            showProfileSheet = false
                            onOpenProfiles()
                        },
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        SectionHeader(l10n("Profiles", "配置"))
                        GroupedCard {
                            if (meta.allProfiles.isEmpty()) {
                                Text(
                                    text = l10n("No profiles yet.", "暂无配置。"),
                                    fontSize = 14.sp,
                                    color = colors.tertiaryText,
                                    modifier = Modifier.padding(16.dp),
                                )
                            } else {
                                meta.allProfiles.forEachIndexed { idx, profile ->
                                    val isSelected = profile.id == selectedProfile?.id
                                    val relative = ConfigJSONHelper.formatRelativeTime(profile.lastUpdated, isZh = isZh)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                runtime.selectProfile(profile)
                                                showProfileSheet = false
                                            }
                                            .padding(horizontal = 16.dp, vertical = 11.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = profile.name,
                                                fontSize = 15.sp,
                                                color = colors.primaryText,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = "${l10n("Last edited", "最后编辑")}: $relative",
                                                fontSize = 12.sp,
                                                color = colors.tertiaryText,
                                            )
                                        }
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = colors.accentBlue,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                    if (idx < meta.allProfiles.lastIndex) CardDivider()
                                }
                            }
                        }
                    }

                    item {
                        SectionHeader(l10n("Edit", "编辑"))
                        GroupedCard {
                            SettingNavigationRow(
                                title = l10n("Edit Content", "编辑内容"),
                                icon = Icons.Default.Edit,
                                iconTint = colors.accentBlue,
                                showChevron = false,
                                onClick = {
                                    showProfileSheet = false
                                    if (pid > 0) onOpenEditContent(pid)
                                },
                            )
                            CardDivider()
                            SettingNavigationRow(
                                title = l10n("Visual Editor", "可视化编辑"),
                                icon = Icons.Default.SentimentSatisfied,
                                iconTint = colors.accentBlue,
                                showChevron = false,
                                onClick = {
                                    showProfileSheet = false
                                    if (pid > 0) onOpenVisualEditor(pid)
                                },
                            )
                        }
                    }

                    item {
                        SectionHeader(l10n("Create", "创建"))
                        GroupedCard {
                            SettingNavigationRow(
                                title = l10n("New Profile", "新建配置"),
                                icon = Icons.Default.AddBox,
                                iconTint = colors.accentBlue,
                                showChevron = false,
                                onClick = {
                                    showProfileSheet = false
                                    onOpenNewProfile()
                                },
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun MetricThreeCard(
    modifier: Modifier,
    title: String,
    topLabel: String,
    topValue: String,
    bottomLabel: String,
    bottomValue: String,
) {
    val colors = SurgeTheme.colors
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = colors.cardBackground,
        border = BorderStroke(0.5.dp, colors.cardBorder),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = topLabel,
                        fontSize = 10.5.sp,
                        color = colors.secondaryText,
                        maxLines = 1,
                    )
                    Text(
                        text = topValue,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace,
                        color = colors.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = bottomLabel,
                        fontSize = 10.5.sp,
                        color = colors.secondaryText,
                        maxLines = 1,
                    )
                    Text(
                        text = bottomValue,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace,
                        color = colors.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickStatColumn(
    modifier: Modifier,
    icon: ImageVector,
    iconTint: Color,
    value: String,
    label: String,
) {
    val colors = SurgeTheme.colors
    Column(
        modifier = modifier.padding(horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = value,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                fontFamily = FontFamily.Monospace,
                color = colors.primaryText,
                maxLines = 1,
            )
        }
        Text(
            text = label,
            fontSize = 13.sp,
            color = colors.primaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun VerticalMetricDivider() {
    Box(
        modifier = Modifier
            .width(0.5.dp)
            .height(42.dp)
            .background(SurgeTheme.colors.separator),
    )
}
