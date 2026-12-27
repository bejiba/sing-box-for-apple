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
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Rule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zsheep.box.R
import com.zsheep.box.data.db.ProfileType
import com.zsheep.box.service.ProxySpeedTracker
import com.zsheep.box.service.VpnConnectionState
import com.zsheep.box.service.VpnController
import com.zsheep.box.ui.components.CardDivider
import com.zsheep.box.ui.components.GroupedCard
import com.zsheep.box.ui.components.SettingNavigationRow
import com.zsheep.box.ui.components.l10n
import com.zsheep.box.ui.theme.SurgeTheme
import com.zsheep.box.ui.viewmodel.DashboardRuntimeHolder

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    runtime: DashboardRuntimeHolder,
    onToggleVpn: () -> Unit,
    onOpenConnections: () -> Unit,
    onOpenDnsCache: () -> Unit,
    onOpenProfiles: () -> Unit,
    onOpenNewProfile: () -> Unit,
    onOpenVisualEditor: (Long) -> Unit,
    onOpenMitMCert: (Long) -> Unit,
    onOpenMitMHostnames: (Long) -> Unit,
    onOpenRewriteRules: (Long) -> Unit,
    onOpenRewriteHistory: (Long) -> Unit,
) {
    val colors = SurgeTheme.colors
    val vpnStatus by VpnController.status.collectAsState()
    val lastError by VpnController.lastError.collectAsState()
    val meta by runtime.profileMeta.collectAsState()

    val statusSnap by runtime.statusClient.status.collectAsState()
    val clashModes by runtime.clashModeClient.clashModeList.collectAsState()
    val currentClashMode by runtime.clashModeClient.clashMode.collectAsState()
    val activeConnections by runtime.connectionsClient.activeConnectionCount.collectAsState()
    val proxyUpSpeed by runtime.connectionsClient.proxyUplinkSpeed.collectAsState()
    val proxyDownSpeed by runtime.connectionsClient.proxyDownlinkSpeed.collectAsState()
    val dnsRecords by runtime.connectionsClient.dnsCacheRecords.collectAsState()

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
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.primaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Icon(
                        imageVector = Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = colors.secondaryText,
                        modifier = Modifier.size(22.dp),
                    )
                }

                Spacer(modifier = Modifier.width(12.dp))

                val buttonBg = if (vpnStatus.isConnectedOrBusy) colors.red else colors.accentBlue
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
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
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
                        fontSize = 14.sp,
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
                    val activeMode = isConnected && currentClashMode.equals(modeKey, ignoreCase = true)
                    val matchedServerMode = clashModes.firstOrNull { it.equals(modeKey, ignoreCase = true) } ?: modeKey.lowercase()
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = isConnected) {
                                runtime.setClashMode(matchedServerMode)
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = if (activeMode) colors.accentBlue else colors.cardBackground,
                        border = BorderStroke(0.5.dp, if (activeMode) colors.accentBlue else colors.cardBorder),
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = when {
                                    activeMode -> Color.White
                                    isConnected -> colors.accentBlue
                                    else -> colors.tertiaryText
                                },
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = when {
                                    activeMode -> Color.White
                                    isConnected -> colors.primaryText
                                    else -> colors.tertiaryText
                                },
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
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                MetricThreeCard(
                    modifier = Modifier.weight(1f),
                    title = stringResource(R.string.card_status),
                    topLabel = stringResource(R.string.label_memory),
                    topValue = statusSnap?.let { ProxySpeedTracker.formatMemoryBytes(it.memoryBytes) } ?: "--",
                    bottomLabel = stringResource(R.string.label_goroutine),
                    bottomValue = statusSnap?.goroutines?.toString() ?: "--",
                )
                MetricThreeCard(
                    modifier = Modifier.weight(1f),
                    title = stringResource(R.string.card_traffic),
                    topLabel = stringResource(R.string.label_uplink),
                    topValue = if (isConnected || statusSnap != null) {
                        ProxySpeedTracker.formatSpeed(proxyUpSpeed)
                    } else "--",
                    bottomLabel = stringResource(R.string.label_downlink),
                    bottomValue = if (isConnected || statusSnap != null) {
                        ProxySpeedTracker.formatSpeed(proxyDownSpeed)
                    } else "--",
                )
                MetricThreeCard(
                    modifier = Modifier.weight(1f),
                    title = stringResource(R.string.card_traffic_total),
                    topLabel = stringResource(R.string.label_uplink),
                    topValue = statusSnap?.takeIf { it.trafficAvailable }?.let {
                        ProxySpeedTracker.formatBytes(it.uplinkTotal)
                    } ?: "--",
                    bottomLabel = stringResource(R.string.label_downlink),
                    bottomValue = statusSnap?.takeIf { it.trafficAvailable }?.let {
                        ProxySpeedTracker.formatBytes(it.downlinkTotal)
                    } ?: "--",
                )
            }
        }

        // Quick Stats Card: Active Connections | Route Rules | DNS Cache
        item {
            GroupedCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 14.dp),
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
                                selectedProfile?.let { onOpenVisualEditor(it.id) }
                            },
                        icon = Icons.Default.Rule,
                        iconTint = colors.orange,
                        value = meta.routeRulesCount.toString(),
                        label = stringResource(R.string.stat_route_rules),
                    )
                    VerticalMetricDivider()
                    QuickStatColumn(
                        modifier = Modifier
                            .weight(1f)
                            .clickable(onClick = onOpenDnsCache),
                        icon = Icons.Default.Dns,
                        iconTint = colors.green,
                        value = dnsRecords.size.toString(),
                        label = stringResource(R.string.stat_dns_cache),
                    )
                }
            }
        }

        // MitM Card
        item {
            val pid = selectedProfile?.id ?: -1L
            GroupedCard {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.indigo.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Security,
                                contentDescription = null,
                                tint = colors.indigo,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.mitm_title),
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primaryText,
                            )
                            Text(
                                text = stringResource(R.string.mitm_desc),
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = colors.secondaryText,
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = meta.mitmSettings.enabled,
                            enabled = pid > 0,
                            onCheckedChange = { runtime.toggleMitM(it) },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = Color.White,
                                checkedTrackColor = colors.green,
                                uncheckedThumbColor = Color.White,
                                uncheckedTrackColor = colors.tertiaryBackground,
                                uncheckedBorderColor = Color.Transparent,
                            ),
                        )
                    }
                    CardDivider(startIndent = 16.dp)
                    SettingNavigationRow(
                        title = stringResource(R.string.ca_certificate),
                        value = if (meta.mitmSettings.hasCertificate) {
                            l10n("Configured", "已配置")
                        } else {
                            l10n("None", "未配置")
                        },
                        onClick = { if (pid > 0) onOpenMitMCert(pid) },
                    )
                    CardDivider(startIndent = 16.dp)
                    SettingNavigationRow(
                        title = stringResource(R.string.hostnames),
                        value = meta.mitmSettings.hostnames.size.toString(),
                        onClick = { if (pid > 0) onOpenMitMHostnames(pid) },
                    )
                }
            }
        }

        // Rewrite Card
        item {
            val pid = selectedProfile?.id ?: -1L
            GroupedCard {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = pid > 0) { onOpenRewriteRules(pid) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.purple.copy(alpha = 0.14f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = null,
                                tint = colors.purple,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = stringResource(R.string.rewrite_title),
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primaryText,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "${meta.rewriteRulesCount}",
                                    fontSize = 13.sp,
                                    color = colors.secondaryText,
                                )
                            }
                            Text(
                                text = stringResource(R.string.rewrite_desc),
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = colors.secondaryText,
                            )
                        }
                    }
                    CardDivider(startIndent = 16.dp)
                    SettingNavigationRow(
                        title = stringResource(R.string.rewrite_records),
                        value = meta.rewriteHistoryCount.toString(),
                        onClick = { if (pid > 0) onOpenRewriteHistory(pid) },
                    )
                }
            }
        }
    }

    if (showProfileSheet) {
        ModalBottomSheet(
            onDismissRequest = { showProfileSheet = false },
            containerColor = colors.cardBackground,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = l10n("Select Profile", "选择配置"),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = colors.primaryText,
                    )
                    Row {
                        TextButton(onClick = {
                            showProfileSheet = false
                            onOpenNewProfile()
                        }) {
                            Text(l10n("Add", "添加"), color = colors.accentBlue)
                        }
                        TextButton(onClick = {
                            showProfileSheet = false
                            onOpenProfiles()
                        }) {
                            Text(l10n("Manage", "管理"), color = colors.accentBlue)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                LazyColumn(modifier = Modifier.fillMaxWidth()) {
                    items(meta.allProfiles, key = { it.id }) { profile ->
                        val isSelected = profile.id == selectedProfile?.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    runtime.selectProfile(profile)
                                    showProfileSheet = false
                                }
                                .padding(horizontal = 10.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = if (isSelected) colors.accentBlue else colors.secondaryText,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = profile.name,
                                    fontSize = 15.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = colors.primaryText,
                                )
                                Text(
                                    text = if (profile.profileType == ProfileType.REMOTE) {
                                        l10n("Remote", "远程订阅")
                                    } else {
                                        l10n("Local", "本地配置")
                                    },
                                    fontSize = 12.sp,
                                    color = colors.secondaryText,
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
                        HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
                    }
                }
                Spacer(modifier = Modifier.height(20.dp))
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
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = title,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = topLabel,
                    fontSize = 10.sp,
                    color = colors.tertiaryText,
                    maxLines = 1,
                )
                Text(
                    text = topValue,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = bottomLabel,
                    fontSize = 10.sp,
                    color = colors.tertiaryText,
                    maxLines = 1,
                )
                Text(
                    text = bottomValue,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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
        modifier = modifier.padding(horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .background(iconTint.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(15.dp),
            )
        }
        Text(
            text = value,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            color = colors.primaryText,
        )
        Text(
            text = label,
            fontSize = 11.sp,
            color = colors.secondaryText,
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
            .height(44.dp)
            .background(SurgeTheme.colors.separator),
    )
}
