package com.zsheep.box.ui.screens

import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.zsheep.box.core.ConfigEditorStore
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.model.SurgeStyleStore
import com.zsheep.box.service.OutboundGroupItemModel
import com.zsheep.box.service.OutboundGroupModel
import com.zsheep.box.service.VpnConnectionState
import com.zsheep.box.service.VpnController
import com.zsheep.box.subnet.NetworkEnvironmentMonitor
import com.zsheep.box.subnet.PhysicalNetworkType
import com.zsheep.box.subnet.SimSlot
import com.zsheep.box.subnet.SubnetConditionType
import com.zsheep.box.subnet.SubnetGroupConfig
import com.zsheep.box.subnet.SubnetMatcher
import com.zsheep.box.subnet.SubnetPolicyStore
import com.zsheep.box.subnet.SubnetRuleItem
import com.zsheep.box.ui.components.BadgePill
import com.zsheep.box.ui.components.CardDivider
import com.zsheep.box.ui.components.CircleMinusButton
import com.zsheep.box.ui.components.EmptyPlaceholderBox
import com.zsheep.box.ui.components.FormTextFieldRow
import com.zsheep.box.ui.components.FormValueRow
import com.zsheep.box.ui.components.GroupIconView
import com.zsheep.box.ui.components.GroupedCard
import com.zsheep.box.ui.components.IosSegmentedControl
import com.zsheep.box.ui.components.LatencyText
import com.zsheep.box.ui.components.SectionFooter
import com.zsheep.box.ui.components.SectionHeader
import com.zsheep.box.ui.components.SettingCheckRow
import com.zsheep.box.ui.components.SettingNavigationRow
import com.zsheep.box.ui.components.SettingSwitchRow
import com.zsheep.box.ui.components.SurgeTopBar
import com.zsheep.box.ui.components.l10n
import com.zsheep.box.ui.theme.SurgeTheme
import com.zsheep.box.ui.viewmodel.DashboardRuntimeHolder
import kotlinx.coroutines.launch
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupsScreen(
    runtime: DashboardRuntimeHolder,
) {
    val context = LocalContext.current
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val subnetStore = remember { SubnetPolicyStore.getInstance(context) }
    val colors = SurgeTheme.colors

    DisposableEffect(runtime) {
        runtime.retainGroups()
        onDispose { runtime.releaseGroups() }
    }

    val vpnStatus by VpnController.status.collectAsState()
    val groups by runtime.groupsClient.groups.collectAsState()
    val meta by runtime.profileMeta.collectAsState()
    val cardViewEnabled by prefs.groupCardViewEnabledFlow.collectAsState()
    var expandedMap by remember { mutableStateOf(mapOf<String, Boolean>()) }
    var floatingGroupTag by remember { mutableStateOf<String?>(null) }

    val pid = meta.selectedProfile?.id ?: -1L
    val subnetTags = remember(pid, meta) {
        if (pid > 0) subnetStore.enabledGroupTags(pid) else emptySet()
    }

    val currentGroups = groups.orEmpty()
    val activeFloatingGroup = currentGroups.firstOrNull { it.tag == floatingGroupTag }

    val navBarBg = if (colors.isDark) Color(0xFF161618) else Color(0xFFF9F9F9)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.groupedBackground),
    ) {
        // iOS Navigation Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(navBarBg)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = l10n("Groups", "策略组"),
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = colors.primaryText,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = if (cardViewEnabled) Icons.Default.ViewList else Icons.Default.GridView,
                    contentDescription = l10n("Switch View", "切换视图"),
                    tint = colors.accentBlue,
                    modifier = Modifier
                        .size(22.dp)
                        .clickable {
                            prefs.setGroupCardViewEnabled(!cardViewEnabled)
                            floatingGroupTag = null
                        },
                )
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = colors.separator)

        if (vpnStatus != VpnConnectionState.STARTED && currentGroups.isEmpty()) {
            EmptyPlaceholderBox(
                icon = Icons.Default.Hub,
                title = l10n("Service Not Started", "VPN 服务未启动"),
                subtitle = l10n("Start VPN on Dashboard to view and switch outbound groups.", "在仪表台启动 VPN 后即可查看和切换策略组。"),
            )
        } else if (currentGroups.isEmpty()) {
            EmptyPlaceholderBox(
                icon = Icons.Default.Hub,
                title = l10n("No Outbound Groups", "暂无策略组"),
                subtitle = l10n("Your active profile does not define selector or urltest groups.", "当前配置未定义 selector 或 urltest 策略组。"),
            )
        } else if (cardViewEnabled) {
            // 2-Column Compact Grid matching GroupsView.tsx
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(
                    items = currentGroups.chunked(2),
                    key = { pair -> pair.joinToString("|") { it.tag } },
                ) { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        pair.forEach { group ->
                            val iconValue = meta.groupIcons[group.tag] ?: ""
                            val isSubnet = group.tag in subnetTags
                            val selectedItem = group.items.firstOrNull { it.tag == group.selected }
                            Surface(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable { floatingGroupTag = group.tag },
                                shape = RoundedCornerShape(14.dp),
                                color = colors.cardBackground,
                                border = BorderStroke(0.5.dp, colors.cardBorder),
                            ) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.Top,
                                    ) {
                                        GroupIconView(iconValue = iconValue, groupType = group.type, size = 28.dp)
                                        Box(
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .background(colors.accentBlue.copy(alpha = 0.12f))
                                                .clickable { runtime.urlTest(group.tag) },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Bolt,
                                                contentDescription = l10n("URL Test", "测速"),
                                                tint = colors.accentBlue,
                                                modifier = Modifier.size(15.dp),
                                            )
                                        }
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = group.tag,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.primaryText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            Text(
                                                text = group.type.replaceFirstChar { it.uppercase() },
                                                fontSize = 11.sp,
                                                color = colors.tertiaryText,
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(colors.tertiaryText.copy(alpha = 0.15f))
                                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                            ) {
                                                Text(
                                                    text = group.items.size.toString(),
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = colors.tertiaryText,
                                                )
                                            }
                                            if (isSubnet) {
                                                BadgePill(
                                                    text = "Subnet",
                                                    backgroundColor = colors.accentBlue.copy(alpha = 0.15f),
                                                    textColor = colors.accentBlue,
                                                )
                                            }
                                        }
                                    }
                                    HorizontalDivider(thickness = 0.5.dp, color = colors.cardBorder)
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = group.selected.ifEmpty { "-" },
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.primaryText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        if (selectedItem != null && selectedItem.urlTestDelay > 0) {
                                            Spacer(modifier = Modifier.width(4.dp))
                                            LatencyText(delayMs = selectedItem.urlTestDelay, fontSizeSp = 11)
                                        }
                                    }
                                }
                            }
                        }
                        if (pair.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        } else {
            // Unboxed List View with 2-col expanded cards & 22dp latency dot matrix
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                items(currentGroups, key = { it.tag }) { group ->
                    val iconValue = meta.groupIcons[group.tag] ?: ""
                    val isExpanded = expandedMap[group.tag] ?: group.isExpand
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (iconValue.isNotEmpty()) {
                                GroupIconView(iconValue = iconValue, groupType = group.type, size = 24.dp)
                            }
                            Text(
                                text = group.tag,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.primaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Text(
                                text = group.type,
                                fontSize = 13.sp,
                                color = colors.tertiaryText,
                            )
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(colors.tertiaryText.copy(alpha = 0.22f))
                                    .clickable { expandedMap = expandedMap + (group.tag to !isExpanded) }
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = group.items.size.toString(),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFamily = FontFamily.Monospace,
                                    color = colors.primaryText,
                                )
                            }
                            Icon(
                                imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = colors.accentBlue,
                                modifier = Modifier
                                    .size(20.dp)
                                    .clickable { expandedMap = expandedMap + (group.tag to !isExpanded) },
                            )
                            Icon(
                                imageVector = Icons.Default.Bolt,
                                contentDescription = l10n("URL Test", "测速"),
                                tint = colors.accentBlue,
                                modifier = Modifier
                                    .size(19.dp)
                                    .clickable { runtime.urlTest(group.tag) },
                            )
                        }
                        if (isExpanded) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                group.items.chunked(2).forEach { pair ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        pair.forEach { item ->
                                            GroupGridNodeCard(
                                                item = item,
                                                selected = item.tag == group.selected,
                                                enabled = group.selectable,
                                                modifier = Modifier.weight(1f),
                                                onSelect = { runtime.selectOutbound(group.tag, item.tag) },
                                            )
                                        }
                                        if (pair.size == 1) {
                                            Spacer(modifier = Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        } else {
                            Box(modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
                                GroupLatencyDotMatrix(items = group.items, selectedTag = group.selected)
                            }
                        }
                    }
                }
            }
        }
    }

    if (activeFloatingGroup != null) {
        GroupFloatingCardDialog(
            group = activeFloatingGroup,
            iconValue = meta.groupIcons[activeFloatingGroup.tag] ?: "",
            isSubnet = activeFloatingGroup.tag in subnetTags,
            onDismiss = { floatingGroupTag = null },
            onUrlTest = { runtime.urlTest(activeFloatingGroup.tag) },
            onSelect = { outTag ->
                runtime.selectOutbound(activeFloatingGroup.tag, outTag)
            },
        )
    }
}

@Composable
private fun GroupGridNodeCard(
    item: OutboundGroupItemModel,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onSelect: () -> Unit,
) {
    val colors = SurgeTheme.colors
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onSelect),
        shape = RoundedCornerShape(10.dp),
        color = colors.cardBackground,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = item.tag,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = item.type.ifEmpty { "proxy" },
                    fontSize = 12.sp,
                    color = colors.tertiaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (selected) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = l10n("Selected", "已选中"),
                        tint = colors.accentBlue,
                        modifier = Modifier.size(16.dp),
                    )
                } else {
                    Spacer(modifier = Modifier.height(16.dp))
                }
                if (item.urlTestDelay > 0) {
                    LatencyText(delayMs = item.urlTestDelay, fontSizeSp = 12)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GroupLatencyDotMatrix(
    items: List<OutboundGroupItemModel>,
    selectedTag: String,
) {
    val colors = SurgeTheme.colors
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items.forEach { item ->
            val dotColor = when {
                item.urlTestDelay == 0 -> colors.tertiaryText
                item.urlTestDelay < 150 -> colors.green
                item.urlTestDelay < 500 -> colors.orange
                else -> colors.red
            }
            Box(
                modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(dotColor),
                contentAlignment = Alignment.Center,
            ) {
                if (item.tag == selectedTag) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(Color.White),
                    )
                }
            }
        }
    }
}

@Composable
private fun GroupFloatingCardDialog(
    group: OutboundGroupModel,
    iconValue: String,
    isSubnet: Boolean,
    onDismiss: () -> Unit,
    onUrlTest: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val colors = SurgeTheme.colors
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp),
            shape = RoundedCornerShape(20.dp),
            color = colors.groupedBackground,
            border = BorderStroke(0.5.dp, colors.cardBorder),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (iconValue.isNotEmpty()) {
                        GroupIconView(iconValue = iconValue, groupType = group.type, size = 28.dp)
                        Spacer(modifier = Modifier.width(10.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = group.tag,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.primaryText,
                        )
                        Text(
                            text = "${if (isSubnet) "Subnet" else group.type} · ${group.items.size}",
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = colors.tertiaryText,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(colors.accentBlue.copy(alpha = 0.15f))
                            .clickable(onClick = onUrlTest),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Bolt,
                            contentDescription = l10n("URL Test", "测速"),
                            tint = colors.accentBlue,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(10.dp))
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = l10n("Close", "关闭"),
                        tint = colors.tertiaryText,
                        modifier = Modifier
                            .size(22.dp)
                            .clickable(onClick = onDismiss),
                    )
                }
                HorizontalDivider(thickness = 0.5.dp, color = colors.separator)
                LazyColumn(
                    modifier = Modifier.height(380.dp),
                    contentPadding = PaddingValues(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(group.items.chunked(2)) { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            pair.forEach { item ->
                                GroupGridNodeCard(
                                    item = item,
                                    selected = item.tag == group.selected,
                                    enabled = group.selectable,
                                    modifier = Modifier.weight(1f),
                                    onSelect = { onSelect(item.tag) },
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SubnetGroupListScreen(
    profileId: Long,
    onBack: () -> Unit,
    onOpenEditor: (String) -> Unit,
) {
    val context = LocalContext.current
    val store = remember { SubnetPolicyStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors
    var groups by remember { mutableStateOf(store.groups(profileId)) }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Subnet Policy Groups", "子网策略组"),
                onBack = onBack,
                actions = {
                    IconButton(onClick = { onOpenEditor("") }) {
                        Icon(Icons.Default.Add, contentDescription = l10n("Add", "新增"), tint = colors.accentBlue)
                    }
                },
            )
        },
    ) { padding ->
        if (groups.isEmpty()) {
            EmptyPlaceholderBox(
                icon = Icons.Default.Router,
                title = l10n("No Subnet Policy Groups", "暂无子网策略组"),
                subtitle = l10n(
                    "Automatically switch outbound nodes based on Wi-Fi SSID, BSSID, gateway IP, or network type.",
                    "根据 Wi-Fi SSID、BSSID、网关 IP 或网络类型自动切换策略组出站。",
                ),
                modifier = Modifier.padding(padding),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(groups, key = { it.tag }) { group ->
                    GroupedCard {
                        SettingNavigationRow(
                            title = group.tag,
                            subtitle = "${group.rules.size} ${l10n("rules", "条规则")} · Default: ${group.defaultOutbound.ifEmpty { "-" }}",
                            value = if (group.enabled) l10n("On", "开启") else l10n("Off", "关闭"),
                            icon = Icons.Default.Router,
                            iconTint = if (group.enabled) colors.teal else colors.tertiaryText,
                            onClick = { onOpenEditor(group.tag) },
                        )
                    }
                }
                item {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                VpnController.reloadSubnetPolicies()
                                groups = store.groups(profileId)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(l10n("Apply Subnet Rules Now", "立即重评估并应用子网规则"), color = colors.accentBlue)
                    }
                }
            }
        }
    }
}

@Composable
fun SubnetGroupEditorScreen(
    profileId: Long,
    initialTag: String,
    onRequestLocationPermission: () -> Unit,
    onRequestPhoneStatePermission: () -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { SubnetPolicyStore.getInstance(context) }
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val configStore = remember(profileId) {
        ConfigEditorStore(context, profileId).also { runCatching { it.loadBlocking() } }
    }
    val surgeStore = remember { SurgeStyleStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors
    val isZh = remember { Locale.getDefault().language.lowercase().startsWith("zh") }

    val existing = remember(profileId, initialTag) {
        if (initialTag.isNotEmpty() && initialTag != "__new__") store.group(initialTag, profileId) else null
    }
    var configLoadedTick by remember(profileId) { mutableStateOf(if (configStore.isLoaded) 1 else 0) }
    var didInitialNormalize by remember(profileId, initialTag) { mutableStateOf(configStore.isLoaded) }
    LaunchedEffect(profileId) {
        if (!configStore.isLoaded) {
            runCatching {
                configStore.load()
                configLoadedTick++
            }
        }
    }

    var tag: String by remember(profileId, initialTag) {
        mutableStateOf(existing?.tag ?: if (initialTag != "__new__") initialTag else "")
    }
    var defaultOutbound: String by remember(profileId, initialTag) {
        val initialDefault = existing?.defaultOutbound?.ifEmpty { null }?.let {
            if (configStore.isLoaded) configStore.displayPolicyName(it) else it
        } ?: "DIRECT"
        mutableStateOf(initialDefault)
    }
    var enabled: Boolean by remember(profileId, initialTag) { mutableStateOf(existing?.enabled ?: true) }
    var interruptConnections: Boolean by remember(profileId, initialTag) {
        mutableStateOf(existing?.interruptExistConnections ?: true)
    }
    var rules: List<SubnetRuleItem> by remember(profileId, initialTag) {
        val initialRules: List<SubnetRuleItem> = existing?.rules?.map { rule ->
            rule.copy(
                outboundTag = if (configStore.isLoaded) {
                    configStore.displayPolicyName(rule.outboundTag)
                } else {
                    rule.outboundTag
                },
            )
        } ?: emptyList()
        mutableStateOf(initialRules)
    }
    var editRulesMode by remember { mutableStateOf(false) }

    // Inline add-rule builder state (matching iOS screenshot)
    var newCondType by remember { mutableStateOf(SubnetConditionType.TYPE) }
    var newPattern by remember { mutableStateOf(PhysicalNetworkType.CELLULAR.raw) }
    var newRuleOutbound by remember { mutableStateOf("DIRECT") }
    var ruleBuilderDirty by remember { mutableStateOf(false) }

    // Nested picker / existing-rule edit overlays
    var showDefaultOutboundPicker by remember { mutableStateOf(false) }
    var showCondTypePicker by remember { mutableStateOf(false) }
    var showRuleTargetOutboundPicker by remember { mutableStateOf(false) }
    var editingRuleIndex by remember { mutableStateOf<Int?>(null) }
    var quickRuleOutboundIndex by remember { mutableStateOf<Int?>(null) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val lifecycleOwner = LocalLifecycleOwner.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val monitor = remember { NetworkEnvironmentMonitor(context) }
    var envSnapshot by remember { mutableStateOf(monitor.probeCurrentSnapshot()) }
    var permissionRefreshTick by remember { mutableStateOf(0) }

    DisposableEffect(monitor, lifecycleOwner) {
        monitor.start { snap ->
            mainHandler.post {
                envSnapshot = snap
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                permissionRefreshTick++
                envSnapshot = monitor.probeCurrentSnapshot()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            monitor.stop()
        }
    }

    val hasLocPerm = remember(permissionRefreshTick) { monitor.hasFineLocationPermission() }
    val hasPhonePerm = remember(permissionRefreshTick) { monitor.hasPhoneStatePermission() }
    val needsLocPerm = (rules.any { it.type.requiresLocationPermission } || newCondType.requiresLocationPermission) &&
        !hasLocPerm
    val needsPhonePerm = (rules.any { it.type.requiresPhoneStatePermission } || newCondType.requiresPhoneStatePermission) &&
        !hasPhonePerm

    // Normalize display names if async load fallback happened
    val groupIcons = remember(profileId, configLoadedTick) {
        surgeStore.groupMetadata(profileId).mapValues { it.value.icon }
    }
    val selfTag = tag.trim().ifEmpty { existing?.tag.orEmpty() }
    val policyGroupOptions = remember(configLoadedTick, selfTag) {
        val jsonGroupTags = if (configStore.isLoaded) {
            configStore.groupOutbounds.mapNotNull { it.optString("tag").takeIf(String::isNotEmpty) }
        } else {
            emptyList()
        }
        val otherSubnetTags = store.groups(profileId).map { it.tag }
        (jsonGroupTags + otherSubnetTags).distinct().filter { it != selfTag }
    }
    val proxyNodeOptions = remember(configLoadedTick, selfTag) {
        if (configStore.isLoaded) {
            configStore.proxyOutbounds.mapNotNull { it.optString("tag").takeIf(String::isNotEmpty) }
                .filter { it != selfTag }
        } else {
            emptyList()
        }
    }

    LaunchedEffect(configLoadedTick) {
        if (!didInitialNormalize && configStore.isLoaded && existing != null) {
            didInitialNormalize = true
            defaultOutbound = configStore.displayPolicyName(existing.defaultOutbound.ifEmpty { "DIRECT" })
            rules = existing.rules.map { it.copy(outboundTag = configStore.displayPolicyName(it.outboundTag)) }
        }
    }

    fun formatConditionLabel(t: SubnetConditionType): String = if (isZh) t.labelZh else t.labelEn

    val previewRules = remember(rules, ruleBuilderDirty, newCondType, newPattern, newRuleOutbound) {
        if (ruleBuilderDirty && newPattern.isNotBlank() && newRuleOutbound.isNotBlank()) {
            rules + SubnetRuleItem(
                type = newCondType,
                pattern = newPattern.trim(),
                outboundTag = newRuleOutbound.trim(),
            )
        } else {
            rules
        }
    }

    val previewConfig = remember(tag, previewRules, defaultOutbound, interruptConnections, enabled) {
        SubnetGroupConfig(
            tag = tag.trim().ifEmpty { "Preview" },
            rules = previewRules,
            defaultOutbound = defaultOutbound.trim(),
            interruptExistConnections = interruptConnections,
            enabled = enabled,
        )
    }
    val matchResult = remember(previewConfig, envSnapshot) {
        SubnetMatcher.evaluate(previewConfig, envSnapshot)
    }

    editingRuleIndex?.let { rIdx ->
        val targetRule = rules.getOrNull(rIdx)
        if (targetRule == null) {
            editingRuleIndex = null
        } else {
            SubnetRuleEditModal(
                ruleIndex = rIdx,
                initialRule = targetRule,
                backLabel = tag.ifBlank { l10n("Subnet Group", "子网策略组") },
                policyGroups = policyGroupOptions,
                proxyNodes = proxyNodeOptions,
                groupIcons = groupIcons,
                onDismiss = { editingRuleIndex = null },
                onDelete = {
                    rules = rules.filterIndexed { i, _ -> i != rIdx }
                    editingRuleIndex = null
                },
                onSave = { updatedRule ->
                    rules = rules.mapIndexed { i, item -> if (i == rIdx) updatedRule else item }
                    editingRuleIndex = null
                },
            )
            return
        }
    }

    quickRuleOutboundIndex?.let { rIdx ->
        val targetRule = rules.getOrNull(rIdx)
        if (targetRule == null) {
            quickRuleOutboundIndex = null
        } else {
            BackHandler { quickRuleOutboundIndex = null }
            SubnetOutboundPickerScreen(
                title = l10n("Target Outbound", "目标出站"),
                backLabel = tag.ifBlank { l10n("Subnet Group", "子网策略组") },
                selectedOutbound = targetRule.outboundTag,
                policyGroups = policyGroupOptions,
                proxyNodes = proxyNodeOptions,
                groupIcons = groupIcons,
                onBack = { quickRuleOutboundIndex = null },
                onSelect = { chosen ->
                    rules = rules.mapIndexed { i, item -> if (i == rIdx) item.copy(outboundTag = chosen) else item }
                    quickRuleOutboundIndex = null
                },
            )
            return
        }
    }

    if (showDefaultOutboundPicker) {
        BackHandler { showDefaultOutboundPicker = false }
        SubnetOutboundPickerScreen(
            title = l10n("Default Outbound", "默认出站"),
            backLabel = tag.ifBlank { l10n("Subnet Group", "子网策略组") },
            selectedOutbound = defaultOutbound,
            policyGroups = policyGroupOptions,
            proxyNodes = proxyNodeOptions,
            groupIcons = groupIcons,
            onBack = { showDefaultOutboundPicker = false },
            onSelect = {
                defaultOutbound = it
                showDefaultOutboundPicker = false
            },
        )
        return
    }

    if (showRuleTargetOutboundPicker) {
        BackHandler { showRuleTargetOutboundPicker = false }
        SubnetOutboundPickerScreen(
            title = l10n("Target Outbound", "目标出站"),
            backLabel = tag.ifBlank { l10n("Subnet Group", "子网策略组") },
            selectedOutbound = newRuleOutbound,
            policyGroups = policyGroupOptions,
            proxyNodes = proxyNodeOptions,
            groupIcons = groupIcons,
            onBack = { showRuleTargetOutboundPicker = false },
            onSelect = {
                newRuleOutbound = it
                ruleBuilderDirty = true
                showRuleTargetOutboundPicker = false
            },
        )
        return
    }

    if (showCondTypePicker) {
        BackHandler { showCondTypePicker = false }
        Scaffold(
            containerColor = colors.groupedBackground,
            topBar = {
                SurgeTopBar(
                    title = l10n("Condition Type", "条件类型"),
                    backLabel = tag.ifBlank { l10n("Subnet Group", "子网策略组") },
                    onBack = { showCondTypePicker = false },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
            ) {
                item {
                    GroupedCard {
                        SubnetConditionType.entries.forEachIndexed { idx, t ->
                            SettingCheckRow(
                                title = formatConditionLabel(t),
                                subtitle = t.raw,
                                checked = newCondType == t,
                                onClick = {
                                    newCondType = t
                                    newPattern = when (t) {
                                        SubnetConditionType.TYPE -> PhysicalNetworkType.CELLULAR.raw
                                        SubnetConditionType.SIM -> SimSlot.SIM1.raw
                                        else -> ""
                                    }
                                    ruleBuilderDirty = true
                                    showCondTypePicker = false
                                },
                            )
                            if (idx < SubnetConditionType.entries.lastIndex) CardDivider()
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
                title = if (existing == null) l10n("New Subnet Group", "新建子网策略组") else existing.tag,
                onBack = onBack,
                actions = {
                    if (rules.isNotEmpty()) {
                        TextButton(onClick = { editRulesMode = !editRulesMode }) {
                            Text(
                                text = if (editRulesMode) l10n("Done", "完成") else l10n("Edit", "编辑"),
                                color = colors.accentBlue,
                                fontSize = 15.sp,
                            )
                        }
                    }
                    TextButton(
                        enabled = tag.isNotBlank() && defaultOutbound.isNotBlank(),
                        onClick = {
                            val cleanTag = tag.trim()
                            val hasConflict = configStore.isLoaded &&
                                configStore.groupOutbounds.any { it.optString("tag") == cleanTag } &&
                                cleanTag != existing?.tag
                            if (hasConflict) {
                                errorMsg = if (isZh) "策略组名称 \"$cleanTag\" 已存在。" else "Group \"$cleanTag\" already exists."
                                return@TextButton
                            }
                            val committedRules = if (ruleBuilderDirty && newPattern.isNotBlank() && newRuleOutbound.isNotBlank()) {
                                rules + SubnetRuleItem(
                                    type = newCondType,
                                    pattern = newPattern.trim(),
                                    outboundTag = newRuleOutbound.trim(),
                                )
                            } else {
                                rules
                            }
                            scope.launch {
                                runCatching {
                                    val resolvedDefault = if (configStore.isLoaded) {
                                        configStore.resolveOutboundTag(defaultOutbound.trim())
                                    } else {
                                        when (defaultOutbound.trim().uppercase()) {
                                            "DIRECT" -> "direct"
                                            "REJECT" -> "block"
                                            else -> defaultOutbound.trim()
                                        }
                                    }
                                    val resolvedRules = committedRules.map { rule ->
                                        val out = if (configStore.isLoaded) {
                                            configStore.resolveOutboundTag(rule.outboundTag.trim())
                                        } else {
                                            when (rule.outboundTag.trim().uppercase()) {
                                                "DIRECT" -> "direct"
                                                "REJECT" -> "block"
                                                else -> rule.outboundTag.trim()
                                            }
                                        }
                                        rule.copy(outboundTag = out)
                                    }
                                    if (configStore.isLoaded && configStore.isDirty) {
                                        configStore.save(validateKernel = false)
                                    }
                                    val config = SubnetGroupConfig(
                                        tag = cleanTag,
                                        rules = resolvedRules,
                                        defaultOutbound = resolvedDefault,
                                        interruptExistConnections = interruptConnections,
                                        enabled = enabled,
                                    )
                                    store.upsertGroup(config, profileId, originalTag = existing?.tag)
                                    prefs.notifyProfileUpdated()
                                    VpnController.reloadSubnetPolicies()
                                }.onSuccess {
                                    onBack()
                                }.onFailure { err ->
                                    errorMsg = err.message ?: if (isZh) "保存失败。" else "Save failed."
                                }
                            }
                        },
                    ) {
                        Text(l10n("Save", "保存"), color = colors.accentBlue, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!errorMsg.isNullOrEmpty()) {
                item {
                    Text(text = errorMsg!!, fontSize = 12.sp, color = colors.red, modifier = Modifier.padding(horizontal = 4.dp))
                }
            }

            if (needsLocPerm) {
                item {
                    GroupedCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onRequestLocationPermission() }
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.WarningAmber, contentDescription = null, tint = colors.orange)
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = l10n("Location Permission Required for SSID/BSSID", "匹配 SSID / BSSID 需要定位权限"),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primaryText,
                                )
                                Text(
                                    text = l10n("Tap to grant Fine Location permission on Android.", "点击授权精准位置权限以读取 Wi-Fi SSID/BSSID。"),
                                    fontSize = 12.sp,
                                    color = colors.secondaryText,
                                )
                            }
                        }
                    }
                }
            }

            if (needsPhonePerm) {
                item {
                    GroupedCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onRequestPhoneStatePermission() }
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.WarningAmber, contentDescription = null, tint = colors.orange)
                            Spacer(modifier = Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = l10n("Phone Permission Required for SIM Slot", "匹配 SIM 卡槽需要电话状态权限"),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.primaryText,
                                )
                                Text(
                                    text = l10n("Tap to grant Phone State permission to detect SIM1 / SIM2 switches.", "点击授权电话状态权限以识别 SIM1 / SIM2 切换。"),
                                    fontSize = 12.sp,
                                    color = colors.secondaryText,
                                )
                            }
                        }
                    }
                }
            }

            // Basic Info & Switches
            item {
                SectionHeader(l10n("Basic", "基本设置"))
                GroupedCard {
                    FormTextFieldRow(
                        label = l10n("Group Tag", "策略组名称"),
                        value = tag,
                        onValueChange = { tag = it; errorMsg = null },
                        placeholder = l10n("Required", "必填"),
                    )
                    CardDivider()
                    SettingSwitchRow(
                        title = l10n("Enabled", "启用"),
                        checked = enabled,
                        onCheckedChange = { enabled = it },
                    )
                    CardDivider()
                    SettingSwitchRow(
                        title = l10n("Interrupt Existing Connections", "中断现有连接"),
                        checked = interruptConnections,
                        onCheckedChange = { interruptConnections = it },
                    )
                }
            }

            // Live Network Diagnosis (matching iOS screenshot)
            item {
                SectionHeader(l10n("Live Network Diagnostics", "实时网络诊断"))
                GroupedCard {
                    DiagnosticInfoRow(label = l10n("Network Type", "网络类型"), value = envSnapshot.type.raw)
                    CardDivider()
                    val simDiagValue = when {
                        !envSnapshot.activeDataSimSlot.isNullOrEmpty() -> {
                            val carrierSuffix = envSnapshot.activeDataSimCarrier?.takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()
                            val standbySuffix = if (envSnapshot.type == PhysicalNetworkType.WIFI) {
                                if (isZh) " (Wi-Fi 中)" else " (on Wi-Fi)"
                            } else {
                                ""
                            }
                            "${envSnapshot.activeDataSimSlot}$carrierSuffix$standbySuffix"
                        }
                        !hasPhonePerm -> envSnapshot.activeDataSimCarrier?.let { "$it (${l10n("tap to grant slot perm", "点击授权识别卡槽")})" }
                            ?: l10n("Permission needed (tap)", "需授权读取 (点击授权)")
                        !envSnapshot.activeDataSimCarrier.isNullOrEmpty() -> envSnapshot.activeDataSimCarrier!!
                        else -> "-"
                    }
                    DiagnosticInfoRow(
                        label = l10n("Data SIM", "数据 SIM"),
                        value = simDiagValue,
                        onClick = if (!hasPhonePerm && envSnapshot.activeDataSimSlot.isNullOrEmpty()) {
                            { onRequestPhoneStatePermission() }
                        } else {
                            null
                        },
                    )
                    CardDivider()
                    DiagnosticInfoRow(label = "SSID", value = envSnapshot.ssid?.ifEmpty { "-" } ?: "-")
                    CardDivider()
                    DiagnosticInfoRow(label = "BSSID", value = envSnapshot.normalizedBssid ?: envSnapshot.bssid?.ifEmpty { "-" } ?: "-")
                    CardDivider()
                    DiagnosticInfoRow(label = l10n("Gateway", "网关"), value = envSnapshot.router?.ifEmpty { "-" } ?: "-")
                    CardDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = l10n("Matched Outbound", "当前命中出站"),
                            fontSize = 15.sp,
                            color = colors.secondaryText,
                        )
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = matchResult.selectedOutbound.ifEmpty { "-" },
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accentBlue,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val matchedIdx = matchResult.matchedRuleIndex
                            Text(
                                text = if (matchedIdx == null) {
                                    l10n("Fallback to default outbound", "回落默认出站")
                                } else {
                                    val r = matchResult.matchedRule
                                    if (isZh) {
                                        "命中规则 #${matchedIdx + 1}: ${r?.type?.labelZh.orEmpty()} = ${r?.pattern.orEmpty()}"
                                    } else {
                                        "Rule #${matchedIdx + 1}: ${r?.type?.raw.orEmpty()} = ${r?.pattern.orEmpty()}"
                                    }
                                },
                                fontSize = 11.5.sp,
                                color = colors.tertiaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    CardDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { envSnapshot = monitor.probeCurrentSnapshot() }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            tint = colors.accentBlue,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = l10n("Refresh Network Preview", "刷新网络预览"),
                            fontSize = 15.sp,
                            color = colors.accentBlue,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }

            // Matching Rules (existing editable + inline add card matching screenshot)
            item {
                SectionHeader(l10n("Matching Rules (top-to-bottom first match)", "匹配规则（自上而下首条命中生效）"))
                if (rules.isNotEmpty()) {
                    GroupedCard {
                        rules.forEachIndexed { idx, rule ->
                            if (idx > 0) CardDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !editRulesMode) { editingRuleIndex = idx }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (editRulesMode) {
                                    CircleMinusButton(
                                        onClick = { rules = rules.filterIndexed { i, _ -> i != idx } },
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                }
                                BadgePill(text = rule.type.raw)
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(text = rule.pattern, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.primaryText)
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .clickable(enabled = !editRulesMode) { quickRuleOutboundIndex = idx }
                                            .padding(vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = "-> ${configStore.displayPolicyName(rule.outboundTag)}",
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.accentBlue,
                                        )
                                    }
                                }
                                if (editRulesMode) {
                                    IconButton(
                                        enabled = idx > 0,
                                        onClick = {
                                            val list = rules.toMutableList()
                                            val moved = list.removeAt(idx)
                                            list.add(idx - 1, moved)
                                            rules = list
                                        },
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.ArrowUpward, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        enabled = idx < rules.lastIndex,
                                        onClick = {
                                            val list = rules.toMutableList()
                                            val moved = list.removeAt(idx)
                                            list.add(idx + 1, moved)
                                            rules = list
                                        },
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.ArrowDownward, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                } else {
                                    IconButton(onClick = {
                                        rules = rules.filterIndexed { i, _ -> i != idx }
                                    }) {
                                        Icon(Icons.Default.Delete, contentDescription = null, tint = colors.red, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }
                GroupedCard {
                    FormValueRow(
                        label = l10n("Condition Type", "条件类型"),
                        value = formatConditionLabel(newCondType),
                        onClick = { showCondTypePicker = true },
                    )
                    CardDivider()
                    if (newCondType == SubnetConditionType.TYPE) {
                        val types = PhysicalNetworkType.selectableCases
                        val selectedIdx = types.indexOfFirst { it.raw.equals(newPattern, ignoreCase = true) }.coerceAtLeast(0)
                        Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            IosSegmentedControl(
                                options = types.map { it.raw },
                                selectedIndex = selectedIdx,
                                onSelect = { idx ->
                                    newPattern = types[idx].raw
                                    ruleBuilderDirty = true
                                },
                            )
                        }
                    } else if (newCondType == SubnetConditionType.SIM) {
                        val slots = SimSlot.selectableCases
                        val normalized = SubnetMatcher.normalizeSimSlot(newPattern)
                        val selectedIdx = slots.indexOfFirst { it.raw == normalized }.coerceAtLeast(0)
                        Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            IosSegmentedControl(
                                options = slots.map { it.raw },
                                selectedIndex = selectedIdx,
                                onSelect = { idx ->
                                    newPattern = slots[idx].raw
                                    ruleBuilderDirty = true
                                },
                            )
                        }
                    } else {
                        val placeholder = when (newCondType) {
                            SubnetConditionType.SSID -> "HomeWiFi-*"
                            SubnetConditionType.BSSID -> "aa:bb:cc:dd:ee:*"
                            SubnetConditionType.ROUTER -> "192.168.1.1"
                            else -> ""
                        }
                        FormTextFieldRow(
                            label = l10n("Pattern", "匹配值"),
                            value = newPattern,
                            onValueChange = {
                                newPattern = it
                                ruleBuilderDirty = it.isNotBlank()
                            },
                            placeholder = placeholder,
                            monospace = newCondType == SubnetConditionType.BSSID || newCondType == SubnetConditionType.ROUTER,
                        )
                    }
                    CardDivider()
                    FormValueRow(
                        label = l10n("Target Outbound", "目标出站"),
                        value = newRuleOutbound,
                        leadingContent = groupIcons[newRuleOutbound]?.takeIf { it.isNotEmpty() }?.let { iconVal ->
                            { GroupIconView(iconValue = iconVal, groupType = "selector", size = 18.dp) }
                        },
                        onClick = { showRuleTargetOutboundPicker = true },
                    )
                    CardDivider()
                    val canAdd = newPattern.isNotBlank() && newRuleOutbound.isNotBlank()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = canAdd) {
                                rules = rules + SubnetRuleItem(
                                    type = newCondType,
                                    pattern = newPattern.trim(),
                                    outboundTag = newRuleOutbound.trim(),
                                )
                                ruleBuilderDirty = false
                                if (newCondType != SubnetConditionType.TYPE && newCondType != SubnetConditionType.SIM) {
                                    newPattern = ""
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.AddCircleOutline,
                            contentDescription = null,
                            tint = if (canAdd) colors.accentBlue else colors.tertiaryText,
                            modifier = Modifier.size(19.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = l10n("Add Rule", "添加规则"),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (canAdd) colors.accentBlue else colors.tertiaryText,
                        )
                    }
                }
            }

            // Fallback Policy (matching screenshot)
            item {
                SectionHeader(l10n("Fallback Policy", "兜底策略"))
                GroupedCard {
                    FormValueRow(
                        label = l10n("Default Outbound", "默认出站"),
                        value = defaultOutbound,
                        leadingContent = groupIcons[defaultOutbound]?.takeIf { it.isNotEmpty() }?.let { iconVal ->
                            { GroupIconView(iconValue = iconVal, groupType = "selector", size = 18.dp) }
                        },
                        onClick = { showDefaultOutboundPicker = true },
                    )
                }
                SectionFooter(
                    l10n(
                        "Reordering conditions or switching to preloaded outbounds hot-reloads immediately without restarting VPN.",
                        "修改条件顺序或切换到已预装出站时将立即热重载生效，无需重启 VPN。",
                    ),
                )
            }

            if (existing != null) {
                item {
                    GroupedCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    store.deleteGroup(existing.tag, profileId)
                                    prefs.notifyProfileUpdated()
                                    scope.launch { VpnController.reloadSubnetPolicies() }
                                    onBack()
                                }
                                .padding(horizontal = 16.dp, vertical = 13.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = l10n("Delete Subnet Group", "删除子网策略组"),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.red,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticInfoRow(
    label: String,
    value: String,
    onClick: (() -> Unit)? = null,
) {
    val colors = SurgeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            color = colors.secondaryText,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            fontSize = 15.sp,
            fontFamily = FontFamily.Monospace,
            color = if (onClick != null) colors.orange else colors.primaryText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SubnetRuleEditModal(
    ruleIndex: Int,
    initialRule: SubnetRuleItem,
    backLabel: String,
    policyGroups: List<String>,
    proxyNodes: List<String>,
    groupIcons: Map<String, String>,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
    onSave: (SubnetRuleItem) -> Unit,
) {
    val colors = SurgeTheme.colors
    val isZh = remember { Locale.getDefault().language.lowercase().startsWith("zh") }
    var condType by remember(initialRule) { mutableStateOf(initialRule.type) }
    var pattern by remember(initialRule) { mutableStateOf(initialRule.pattern) }
    var outboundTag by remember(initialRule) { mutableStateOf(initialRule.outboundTag.ifEmpty { "DIRECT" }) }
    var showCondPicker by remember { mutableStateOf(false) }
    var showOutboundPicker by remember { mutableStateOf(false) }

    fun formatConditionLabel(t: SubnetConditionType): String = if (isZh) t.labelZh else t.labelEn

    BackHandler(enabled = true) { onDismiss() }

    if (showCondPicker) {
        BackHandler { showCondPicker = false }
        Scaffold(
            containerColor = colors.groupedBackground,
            topBar = {
                SurgeTopBar(
                    title = l10n("Condition Type", "条件类型"),
                    backLabel = l10n("Edit Rule", "编辑规则"),
                    onBack = { showCondPicker = false },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
            ) {
                item {
                    GroupedCard {
                        SubnetConditionType.entries.forEachIndexed { idx, t ->
                            SettingCheckRow(
                                title = formatConditionLabel(t),
                                subtitle = t.raw,
                                checked = condType == t,
                                onClick = {
                                    condType = t
                                    when (t) {
                                        SubnetConditionType.TYPE -> {
                                            if (PhysicalNetworkType.selectableCases.none { it.raw.equals(pattern, ignoreCase = true) }) {
                                                pattern = PhysicalNetworkType.CELLULAR.raw
                                            }
                                        }
                                        SubnetConditionType.SIM -> {
                                            if (SubnetMatcher.normalizeSimSlot(pattern) == null) {
                                                pattern = SimSlot.SIM1.raw
                                            }
                                        }
                                        else -> {
                                            if (PhysicalNetworkType.selectableCases.any { it.raw.equals(pattern, ignoreCase = true) } ||
                                                SubnetMatcher.normalizeSimSlot(pattern) != null
                                            ) {
                                                pattern = ""
                                            }
                                        }
                                    }
                                    showCondPicker = false
                                },
                            )
                            if (idx < SubnetConditionType.entries.lastIndex) CardDivider()
                        }
                    }
                }
            }
        }
        return
    }

    if (showOutboundPicker) {
        BackHandler { showOutboundPicker = false }
        SubnetOutboundPickerScreen(
            title = l10n("Target Outbound", "目标出站"),
            backLabel = l10n("Edit Rule", "编辑规则"),
            selectedOutbound = outboundTag,
            policyGroups = policyGroups,
            proxyNodes = proxyNodes,
            groupIcons = groupIcons,
            onBack = { showOutboundPicker = false },
            onSelect = {
                outboundTag = it
                showOutboundPicker = false
            },
        )
        return
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Edit Rule #${ruleIndex + 1}", "编辑规则 #${ruleIndex + 1}"),
                backLabel = backLabel,
                onBack = onDismiss,
                actions = {
                    val canSave = pattern.isNotBlank() && outboundTag.isNotBlank()
                    TextButton(
                        enabled = canSave,
                        onClick = {
                            onSave(
                                initialRule.copy(
                                    type = condType,
                                    pattern = pattern.trim(),
                                    outboundTag = outboundTag.trim(),
                                ),
                            )
                        },
                    ) {
                        Text(
                            text = l10n("Done", "确定"),
                            color = if (canSave) colors.accentBlue else colors.tertiaryText,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                        )
                    }
                },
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
                        label = l10n("Condition Type", "条件类型"),
                        value = formatConditionLabel(condType),
                        onClick = { showCondPicker = true },
                    )
                    CardDivider()
                    if (condType == SubnetConditionType.TYPE) {
                        val types = PhysicalNetworkType.selectableCases
                        val selectedIdx = types.indexOfFirst { it.raw.equals(pattern, ignoreCase = true) }.coerceAtLeast(0)
                        Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            IosSegmentedControl(
                                options = types.map { it.raw },
                                selectedIndex = selectedIdx,
                                onSelect = { idx -> pattern = types[idx].raw },
                            )
                        }
                    } else if (condType == SubnetConditionType.SIM) {
                        val slots = SimSlot.selectableCases
                        val normalized = SubnetMatcher.normalizeSimSlot(pattern)
                        val selectedIdx = slots.indexOfFirst { it.raw == normalized }.coerceAtLeast(0)
                        Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            IosSegmentedControl(
                                options = slots.map { it.raw },
                                selectedIndex = selectedIdx,
                                onSelect = { idx -> pattern = slots[idx].raw },
                            )
                        }
                    } else {
                        val placeholder = when (condType) {
                            SubnetConditionType.SSID -> "HomeWiFi-*"
                            SubnetConditionType.BSSID -> "aa:bb:cc:dd:ee:*"
                            SubnetConditionType.ROUTER -> "192.168.1.1"
                            else -> ""
                        }
                        FormTextFieldRow(
                            label = l10n("Pattern", "匹配值"),
                            value = pattern,
                            onValueChange = { pattern = it },
                            placeholder = placeholder,
                            monospace = condType == SubnetConditionType.BSSID || condType == SubnetConditionType.ROUTER,
                        )
                    }
                    CardDivider()
                    FormValueRow(
                        label = l10n("Target Outbound", "目标出站"),
                        value = outboundTag,
                        leadingContent = groupIcons[outboundTag]?.takeIf { it.isNotEmpty() }?.let { iconVal ->
                            { GroupIconView(iconValue = iconVal, groupType = "selector", size = 18.dp) }
                        },
                        onClick = { showOutboundPicker = true },
                    )
                }
            }
            item {
                GroupedCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onDelete)
                            .padding(horizontal = 16.dp, vertical = 13.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = l10n("Delete Rule", "删除规则"),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.red,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SubnetOutboundPickerScreen(
    title: String,
    backLabel: String,
    selectedOutbound: String,
    policyGroups: List<String>,
    proxyNodes: List<String>,
    groupIcons: Map<String, String>,
    onBack: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val colors = SurgeTheme.colors
    BackHandler(enabled = true) { onBack() }
    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = title,
                backLabel = backLabel,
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
                SectionHeader(l10n("Built-in", "内置出站"))
                GroupedCard {
                    listOf("DIRECT", "REJECT").forEachIndexed { idx, item ->
                        SettingCheckRow(
                            title = item,
                            checked = selectedOutbound.equals(item, ignoreCase = true),
                            onClick = { onSelect(item) },
                        )
                        if (idx == 0) CardDivider()
                    }
                }
            }
            if (policyGroups.isNotEmpty()) {
                item {
                    SectionHeader(l10n("Policy Groups", "策略组"))
                    GroupedCard {
                        policyGroups.forEachIndexed { idx, tag ->
                            val iconVal = groupIcons[tag].orEmpty()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelect(tag) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (iconVal.isNotEmpty()) {
                                    GroupIconView(iconValue = iconVal, groupType = "selector", size = 22.dp)
                                    Spacer(modifier = Modifier.width(10.dp))
                                }
                                Text(tag, fontSize = 15.sp, color = colors.primaryText, modifier = Modifier.weight(1f))
                                if (selectedOutbound == tag) {
                                    Icon(Icons.Default.Check, contentDescription = null, tint = colors.accentBlue, modifier = Modifier.size(18.dp))
                                }
                            }
                            if (idx < policyGroups.lastIndex) CardDivider()
                        }
                    }
                }
            }
            if (proxyNodes.isNotEmpty()) {
                item {
                    SectionHeader(l10n("Proxy Nodes", "代理节点"))
                    GroupedCard {
                        proxyNodes.forEachIndexed { idx, nodeTag ->
                            SettingCheckRow(
                                title = nodeTag,
                                checked = selectedOutbound == nodeTag,
                                onClick = { onSelect(nodeTag) },
                            )
                            if (idx < proxyNodes.lastIndex) CardDivider()
                        }
                    }
                }
            }
        }
    }
}
