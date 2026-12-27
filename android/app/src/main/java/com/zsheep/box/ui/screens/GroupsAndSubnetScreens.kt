package com.zsheep.box.ui.screens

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
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.service.OutboundGroupItemModel
import com.zsheep.box.service.OutboundGroupModel
import com.zsheep.box.service.VpnConnectionState
import com.zsheep.box.service.VpnController
import com.zsheep.box.subnet.NetworkEnvironmentMonitor
import com.zsheep.box.subnet.PhysicalNetworkType
import com.zsheep.box.subnet.SubnetConditionType
import com.zsheep.box.subnet.SubnetGroupConfig
import com.zsheep.box.subnet.SubnetPolicyStore
import com.zsheep.box.subnet.SubnetRuleItem
import com.zsheep.box.ui.components.BadgePill
import com.zsheep.box.ui.components.CardDivider
import com.zsheep.box.ui.components.EmptyPlaceholderBox
import com.zsheep.box.ui.components.GroupIconView
import com.zsheep.box.ui.components.GroupedCard
import com.zsheep.box.ui.components.LatencyText
import com.zsheep.box.ui.components.SectionHeader
import com.zsheep.box.ui.components.SettingNavigationRow
import com.zsheep.box.ui.components.SettingSwitchRow
import com.zsheep.box.ui.components.SurgeTopBar
import com.zsheep.box.ui.components.l10n
import com.zsheep.box.ui.theme.SurgeTheme
import com.zsheep.box.ui.viewmodel.DashboardRuntimeHolder
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupsScreen(
    runtime: DashboardRuntimeHolder,
    onOpenSubnetList: (Long) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val subnetStore = remember { SubnetPolicyStore.getInstance(context) }
    val colors = SurgeTheme.colors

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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.groupedBackground),
    ) {
        // Header Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = l10n("Groups", "策略组"),
                fontSize = 26.sp,
                fontWeight = FontWeight.Bold,
                color = colors.primaryText,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (pid > 0) {
                    IconButton(onClick = { onOpenSubnetList(pid) }) {
                        Icon(
                            imageVector = Icons.Default.Router,
                            contentDescription = l10n("Subnet Policies", "子网策略"),
                            tint = colors.accentBlue,
                        )
                    }
                }
                IconButton(onClick = { prefs.setGroupCardViewEnabled(!cardViewEnabled) }) {
                    Icon(
                        imageVector = if (cardViewEnabled) Icons.Default.ViewList else Icons.Default.GridView,
                        contentDescription = l10n("Switch View", "切换视图"),
                        tint = colors.accentBlue,
                    )
                }
            }
        }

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
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(currentGroups, key = { it.tag }) { group ->
                    val iconValue = meta.groupIcons[group.tag] ?: ""
                    val isSubnet = group.tag in subnetTags
                    val isExpanded = expandedMap[group.tag] ?: group.isExpand
                    if (cardViewEnabled) {
                        GroupedCard {
                            Column(modifier = Modifier.padding(14.dp)) {
                                GroupCardHeader(
                                    group = group,
                                    iconValue = iconValue,
                                    isSubnet = isSubnet,
                                    isExpanded = isExpanded,
                                    onUrlTest = { runtime.urlTest(group.tag) },
                                    onToggleExpand = {
                                        expandedMap = expandedMap + (group.tag to !isExpanded)
                                    },
                                    onOpenModal = { floatingGroupTag = group.tag },
                                )
                                if (isExpanded) {
                                    Spacer(modifier = Modifier.height(10.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        group.items.chunked(2).forEach { pair ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                pair.forEach { item ->
                                                    val selected = item.tag == group.selected
                                                    Surface(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .clip(RoundedCornerShape(10.dp))
                                                            .clickable(enabled = group.selectable) {
                                                                runtime.selectOutbound(group.tag, item.tag)
                                                            },
                                                        shape = RoundedCornerShape(10.dp),
                                                        color = colors.groupedBackground,
                                                        border = BorderStroke(
                                                            width = if (selected) 1.dp else 0.5.dp,
                                                            color = if (selected) colors.accentBlue else colors.cardBorder,
                                                        ),
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                        ) {
                                                            Column(modifier = Modifier.weight(1f)) {
                                                                Text(
                                                                    text = item.tag,
                                                                    fontSize = 13.sp,
                                                                    fontWeight = FontWeight.Medium,
                                                                    color = colors.primaryText,
                                                                    maxLines = 1,
                                                                    overflow = TextOverflow.Ellipsis,
                                                                )
                                                                Spacer(modifier = Modifier.height(2.dp))
                                                                Row(
                                                                    verticalAlignment = Alignment.CenterVertically,
                                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                                ) {
                                                                    Text(
                                                                        text = item.type.ifEmpty { "proxy" },
                                                                        fontSize = 11.sp,
                                                                        color = colors.secondaryText,
                                                                        maxLines = 1,
                                                                        overflow = TextOverflow.Ellipsis,
                                                                    )
                                                                    if (item.urlTestDelay > 0) {
                                                                        LatencyText(delayMs = item.urlTestDelay, fontSizeSp = 11)
                                                                    }
                                                                }
                                                            }
                                                            if (selected) {
                                                                Icon(
                                                                    imageVector = Icons.Default.Check,
                                                                    contentDescription = l10n("Selected", "已选中"),
                                                                    tint = colors.accentBlue,
                                                                    modifier = Modifier.size(16.dp),
                                                                )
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
                                }
                            }
                        }
                    } else {
                        GroupedCard {
                            Column {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { floatingGroupTag = group.tag }
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    GroupIconView(iconValue = iconValue, groupType = group.type, size = 32.dp)
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = group.tag,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = colors.primaryText,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (isSubnet) {
                                                Spacer(modifier = Modifier.width(6.dp))
                                                BadgePill(text = "SUBNET", backgroundColor = colors.teal.copy(alpha = 0.16f), textColor = colors.teal)
                                            }
                                        }
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = group.selected.ifEmpty { "-" },
                                            fontSize = 12.sp,
                                            color = colors.accentBlue,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                        GroupLatencyDotMatrix(items = group.items, selectedTag = group.selected)
                                    }
                                    IconButton(onClick = { runtime.urlTest(group.tag) }) {
                                        Icon(Icons.Default.Bolt, contentDescription = l10n("URL Test", "测速"), tint = colors.orange, modifier = Modifier.size(20.dp))
                                    }
                                    IconButton(onClick = {
                                        expandedMap = expandedMap + (group.tag to !isExpanded)
                                    }) {
                                        Icon(
                                            imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                            contentDescription = null,
                                            tint = colors.secondaryText,
                                        )
                                    }
                                }
                                if (isExpanded) {
                                    group.items.forEach { item ->
                                        CardDivider(startIndent = 14.dp)
                                        GroupOutboundRow(
                                            item = item,
                                            selected = item.tag == group.selected,
                                            enabled = group.selectable,
                                            onSelect = { runtime.selectOutbound(group.tag, item.tag) },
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

    if (activeFloatingGroup != null) {
        GroupFloatingCardDialog(
            group = activeFloatingGroup,
            iconValue = meta.groupIcons[activeFloatingGroup.tag] ?: "",
            isSubnet = activeFloatingGroup.tag in subnetTags,
            onDismiss = { floatingGroupTag = null },
            onUrlTest = { runtime.urlTest(activeFloatingGroup.tag) },
            onSelect = { outTag ->
                runtime.selectOutbound(activeFloatingGroup.tag, outTag)
                floatingGroupTag = null
            },
        )
    }
}

@Composable
private fun GroupCardHeader(
    group: OutboundGroupModel,
    iconValue: String,
    isSubnet: Boolean,
    isExpanded: Boolean,
    onUrlTest: () -> Unit,
    onToggleExpand: () -> Unit,
    onOpenModal: () -> Unit,
) {
    val colors = SurgeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenModal),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GroupIconView(iconValue = iconValue, groupType = group.type, size = 30.dp)
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = group.tag,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isSubnet) {
                    Spacer(modifier = Modifier.width(6.dp))
                    BadgePill(text = "SUBNET", backgroundColor = colors.teal.copy(alpha = 0.16f), textColor = colors.teal)
                }
            }
            Text(
                text = "${group.type.replaceFirstChar { it.uppercase() }} · ${group.items.size} · ${group.selected.ifEmpty { "-" }}",
                fontSize = 12.sp,
                color = colors.secondaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onUrlTest, modifier = Modifier.size(34.dp)) {
            Icon(Icons.Default.Bolt, contentDescription = l10n("URL Test", "测速"), tint = colors.accentBlue, modifier = Modifier.size(19.dp))
        }
        IconButton(onClick = onToggleExpand, modifier = Modifier.size(34.dp)) {
            Icon(
                imageVector = if (isExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = null,
                tint = colors.secondaryText,
            )
        }
    }
}

@Composable
private fun GroupOutboundRow(
    item: OutboundGroupItemModel,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
) {
    val colors = SurgeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onSelect)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.tag,
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selected) colors.accentBlue else colors.primaryText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.type.isNotEmpty()) {
                Text(text = item.type, fontSize = 11.sp, color = colors.secondaryText)
            }
        }
        LatencyText(delayMs = item.urlTestDelay)
        if (selected) {
            Spacer(modifier = Modifier.width(8.dp))
            Icon(Icons.Default.Check, contentDescription = null, tint = colors.accentBlue, modifier = Modifier.size(17.dp))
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
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items.take(24).forEach { item ->
            val dotColor = when {
                item.tag == selectedTag -> colors.accentBlue
                item.urlTestDelay in 1..299 -> colors.green
                item.urlTestDelay in 300..799 -> colors.orange
                item.urlTestDelay >= 800 -> colors.red
                else -> colors.tertiaryText.copy(alpha = 0.45f)
            }
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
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
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = colors.cardBackground,
            border = BorderStroke(0.5.dp, colors.cardBorder),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GroupIconView(iconValue = iconValue, groupType = group.type, size = 32.dp)
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = group.tag,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.primaryText,
                        )
                        Text(
                            text = if (isSubnet) "SUBNET" else group.type.uppercase(),
                            fontSize = 12.sp,
                            color = colors.secondaryText,
                        )
                    }
                    IconButton(onClick = onUrlTest) {
                        Icon(Icons.Default.Bolt, contentDescription = null, tint = colors.orange)
                    }
                }
                CardDivider(startIndent = 0.dp)
                LazyColumn(modifier = Modifier.height(340.dp)) {
                    items(group.items, key = { it.tag }) { item ->
                        GroupOutboundRow(
                            item = item,
                            selected = item.tag == group.selected,
                            enabled = group.selectable,
                            onSelect = { onSelect(item.tag) },
                        )
                        CardDivider(startIndent = 16.dp)
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) {
                        Text(l10n("Close", "关闭"), color = colors.accentBlue)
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
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { SubnetPolicyStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors

    val existing = remember(profileId, initialTag) {
        if (initialTag.isNotEmpty() && initialTag != "__new__") store.group(initialTag, profileId) else null
    }
    var tag by remember { mutableStateOf(existing?.tag ?: "") }
    var defaultOutbound by remember { mutableStateOf(existing?.defaultOutbound ?: "direct") }
    var enabled by remember { mutableStateOf(existing?.enabled ?: true) }
    var interruptConnections by remember { mutableStateOf(existing?.interruptExistConnections ?: true) }
    var rules by remember { mutableStateOf(existing?.rules ?: emptyList()) }
    var showAddRuleDialog by remember { mutableStateOf(false) }

    val monitor = remember { NetworkEnvironmentMonitor(context) }
    var envSnapshot by remember { mutableStateOf(monitor.probeCurrentSnapshot()) }
    val needsLocPerm = rules.any { rule -> rule.type.requiresLocationPermission } && !monitor.hasFineLocationPermission()

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = if (existing == null) l10n("New Subnet Group", "新建子网策略组") else existing.tag,
                onBack = onBack,
                actions = {
                    if (existing != null) {
                        IconButton(onClick = {
                            store.deleteGroup(existing.tag, profileId)
                            scope.launch { VpnController.reloadSubnetPolicies() }
                            onBack()
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = l10n("Delete", "删除"), tint = colors.red)
                        }
                    }
                    TextButton(
                        enabled = tag.isNotBlank() && defaultOutbound.isNotBlank(),
                        onClick = {
                            val cleanTag = tag.trim()
                            val config = SubnetGroupConfig(
                                tag = cleanTag,
                                rules = rules,
                                defaultOutbound = defaultOutbound.trim(),
                                interruptExistConnections = interruptConnections,
                                enabled = enabled,
                            )
                            store.upsertGroup(config, profileId, originalTag = existing?.tag)
                            scope.launch { VpnController.reloadSubnetPolicies() }
                            onBack()
                        },
                    ) {
                        Text(l10n("Save", "保存"), color = colors.accentBlue, fontWeight = FontWeight.SemiBold)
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

            item {
                GroupedCard(contentPadding = PaddingValues(14.dp)) {
                    Text(
                        text = "${l10n("Current Network", "当前网络")}: ${envSnapshot.type.raw} | SSID=${envSnapshot.ssid ?: "-"} | GW=${envSnapshot.router ?: "-"}",
                        fontSize = 12.sp,
                        color = colors.secondaryText,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    TextButton(onClick = { envSnapshot = monitor.probeCurrentSnapshot() }) {
                        Text(l10n("Refresh Probe", "刷新探测"), color = colors.accentBlue)
                    }
                }
            }

            item {
                SectionHeader(l10n("Basic", "基本设置"))
                GroupedCard(contentPadding = PaddingValues(14.dp)) {
                    OutlinedTextField(
                        value = tag,
                        onValueChange = { tag = it },
                        label = { Text(l10n("Group Tag", "策略组名称")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = defaultOutbound,
                        onValueChange = { defaultOutbound = it },
                        label = { Text(l10n("Default Outbound Tag", "默认出站节点")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            item {
                GroupedCard {
                    SettingSwitchRow(
                        title = l10n("Enabled", "启用"),
                        checked = enabled,
                        onCheckedChange = { enabled = it },
                    )
                    CardDivider()
                    SettingSwitchRow(
                        title = l10n("Interrupt Existing Connections", "切换时中断现有连接"),
                        checked = interruptConnections,
                        onCheckedChange = { interruptConnections = it },
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionHeader(l10n("Matching Rules", "匹配规则"))
                    TextButton(onClick = { showAddRuleDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(l10n("Add Rule", "添加规则"), color = colors.accentBlue)
                    }
                }
                if (rules.isEmpty()) {
                    GroupedCard(contentPadding = PaddingValues(16.dp)) {
                        Text(
                            text = l10n("No rules yet. Default outbound will be used.", "暂无规则，将使用默认出站。"),
                            fontSize = 13.sp,
                            color = colors.secondaryText,
                        )
                    }
                } else {
                    GroupedCard {
                        rules.forEachIndexed { idx, rule ->
                            if (idx > 0) CardDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BadgePill(text = rule.type.raw)
                                Spacer(modifier = Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(text = rule.pattern, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.primaryText)
                                    Text(text = "-> ${rule.outboundTag}", fontSize = 12.sp, color = colors.accentBlue)
                                }
                                IconButton(onClick = {
                                    rules = rules.toMutableList().also { it.removeAt(idx) }
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = null, tint = colors.red, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddRuleDialog) {
        AddSubnetRuleDialog(
            onDismiss = { showAddRuleDialog = false },
            onConfirm = { newRule ->
                rules = rules + newRule
                showAddRuleDialog = false
            },
        )
    }
}

@Composable
private fun AddSubnetRuleDialog(
    onDismiss: () -> Unit,
    onConfirm: (SubnetRuleItem) -> Unit,
) {
    var condType by remember { mutableStateOf(SubnetConditionType.SSID) }
    var pattern by remember { mutableStateOf("") }
    var outboundTag by remember { mutableStateOf("") }
    var showTypeMenu by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(l10n("Add Subnet Rule", "添加子网规则")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box {
                    OutlinedButton(onClick = { showTypeMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text("${l10n("Condition", "条件类型")}: ${condType.raw}")
                    }
                    DropdownMenu(expanded = showTypeMenu, onDismissRequest = { showTypeMenu = false }) {
                        SubnetConditionType.entries.forEach { t ->
                            DropdownMenuItem(
                                text = { Text("${t.raw} (${l10n(t.labelEn, t.labelZh)})") },
                                onClick = {
                                    condType = t
                                    if (t == SubnetConditionType.TYPE && pattern.isEmpty()) {
                                        pattern = PhysicalNetworkType.CELLULAR.raw
                                    }
                                    showTypeMenu = false
                                },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = pattern,
                    onValueChange = { pattern = it },
                    label = { Text(l10n("Pattern (* and ? wildcards supported)", "匹配模式（支持 * 与 ? 通配符）")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = outboundTag,
                    onValueChange = { outboundTag = it },
                    label = { Text(l10n("Target Outbound Tag", "目标出站节点")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = pattern.isNotBlank() && outboundTag.isNotBlank(),
                onClick = {
                    onConfirm(
                        SubnetRuleItem(
                            type = condType,
                            pattern = pattern.trim(),
                            outboundTag = outboundTag.trim(),
                        ),
                    )
                },
            ) {
                Text(l10n("Add", "添加"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(l10n("Cancel", "取消"))
            }
        },
    )
}
