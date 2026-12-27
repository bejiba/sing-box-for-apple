package com.zsheep.box.ui.screens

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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SyncAlt
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zsheep.box.data.prefs.ConnectionSort
import com.zsheep.box.data.prefs.ConnectionStateFilter
import com.zsheep.box.service.ProxySpeedTracker
import com.zsheep.box.service.VpnController
import com.zsheep.box.ui.components.BadgePill
import com.zsheep.box.ui.components.CardDivider
import com.zsheep.box.ui.components.EmptyPlaceholderBox
import com.zsheep.box.ui.components.GroupedCard
import com.zsheep.box.ui.components.SectionHeader
import com.zsheep.box.ui.components.SurgeTopBar
import com.zsheep.box.ui.components.l10n
import com.zsheep.box.ui.theme.SurgeTheme
import com.zsheep.box.ui.viewmodel.DashboardRuntimeHolder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ConnectionListScreen(
    runtime: DashboardRuntimeHolder,
    onBack: () -> Unit,
    onOpenConnectionDetails: (String) -> Unit,
) {
    val colors = SurgeTheme.colors
    val connections by runtime.connectionsClient.connections.collectAsState()
    var filterState by remember { mutableStateOf(runtime.connectionsClient.connectionStateFilter) }
    var sortState by remember { mutableStateOf(runtime.connectionsClient.connectionSort) }
    var searchText by remember { mutableStateOf("") }
    var showSortMenu by remember { mutableStateOf(false) }

    val filtered = remember(connections, searchText) {
        (connections ?: emptyList()).filter { it.matchesSearch(searchText) }
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Connections", "活跃连接"),
                onBack = onBack,
                actions = {
                    Box {
                        IconButton(onClick = { showSortMenu = true }) {
                            Icon(Icons.Default.FilterList, contentDescription = l10n("Sort", "排序"), tint = colors.accentBlue)
                        }
                        DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                            ConnectionSort.entries.forEach { sortOpt ->
                                val label = when (sortOpt) {
                                    ConnectionSort.BY_DATE -> l10n("By Date", "按时间")
                                    ConnectionSort.BY_TRAFFIC -> l10n("By Speed", "按速率")
                                    ConnectionSort.BY_TRAFFIC_TOTAL -> l10n("By Total Traffic", "按总流量")
                                }
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        sortState = sortOpt
                                        runtime.connectionsClient.connectionSort = sortOpt
                                        showSortMenu = false
                                    },
                                )
                            }
                        }
                    }
                    IconButton(onClick = { runtime.closeAllConnections() }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = l10n("Close All", "全部关闭"), tint = colors.red)
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            ) {
                ConnectionStateFilter.entries.forEachIndexed { idx, state ->
                    val label = when (state) {
                        ConnectionStateFilter.ALL -> l10n("All", "全部")
                        ConnectionStateFilter.ACTIVE -> l10n("Active", "活跃")
                        ConnectionStateFilter.CLOSED -> l10n("Closed", "已关闭")
                    }
                    SegmentedButton(
                        selected = filterState == state,
                        onClick = {
                            filterState = state
                            runtime.connectionsClient.connectionStateFilter = state
                        },
                        shape = SegmentedButtonDefaults.itemShape(idx, ConnectionStateFilter.entries.size),
                    ) {
                        Text(label, fontSize = 12.sp)
                    }
                }
            }

            OutlinedTextField(
                value = searchText,
                onValueChange = { searchText = it },
                placeholder = { Text(l10n("Search domain, IP, outbound, rule...", "搜索域名、IP、出站、规则..."), fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (searchText.isNotEmpty()) {
                        IconButton(onClick = { searchText = "" }) {
                            Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
            )

            if (filtered.isEmpty()) {
                EmptyPlaceholderBox(
                    icon = Icons.Default.SyncAlt,
                    title = l10n("No Connections", "暂无连接记录"),
                    subtitle = l10n("Active and recent connections will appear here.", "活跃与近期连接将显示在这里。"),
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(filtered, key = { it.id }) { conn ->
                        GroupedCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onOpenConnectionDetails(conn.id) }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = conn.displayDestination.ifEmpty { conn.destination },
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    BadgePill(
                                        text = if (conn.closedAtMs == null) conn.outbound.ifEmpty { conn.outboundType } else l10n("Closed", "已关闭"),
                                        backgroundColor = if (conn.closedAtMs == null) colors.accentBlue.copy(alpha = 0.14f) else colors.tertiaryBackground,
                                        textColor = if (conn.closedAtMs == null) colors.accentBlue else colors.secondaryText,
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "${conn.network.uppercase()} · ${conn.inbound} · ${conn.rule.ifEmpty { "-" }}",
                                        fontSize = 12.sp,
                                        color = colors.secondaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "↑${ProxySpeedTracker.formatBytes(conn.uploadTotal)}  ↓${ProxySpeedTracker.formatBytes(conn.downloadTotal)}",
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = colors.secondaryText,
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
fun ConnectionDetailsScreen(
    connectionId: String,
    runtime: DashboardRuntimeHolder,
    onBack: () -> Unit,
) {
    val colors = SurgeTheme.colors
    val connections by runtime.connectionsClient.connections.collectAsState()
    val conn = connections?.firstOrNull { it.id == connectionId }
    val formatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()) }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Connection Details", "连接详情"),
                onBack = onBack,
                actions = {
                    if (conn != null && conn.closedAtMs == null) {
                        TextButton(onClick = {
                            runtime.closeConnection(conn.id)
                            onBack()
                        }) {
                            Text(l10n("Close", "断开"), color = colors.red)
                        }
                    }
                },
            )
        },
    ) { padding ->
        if (conn == null) {
            EmptyPlaceholderBox(
                icon = Icons.Default.SyncAlt,
                title = l10n("Connection Closed or Unavailable", "连接已关闭或不可用"),
                modifier = Modifier.padding(padding),
            )
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionHeader(l10n("Metadata", "元数据"))
                GroupedCard {
                    DetailRow("ID", conn.id)
                    CardDivider()
                    DetailRow(l10n("State", "状态"), if (conn.closedAtMs == null) l10n("Active", "活跃") else l10n("Closed", "已关闭"))
                    CardDivider()
                    DetailRow(l10n("Network", "网络"), "${conn.network.uppercase()} (IPv${conn.ipVersion})")
                    CardDivider()
                    DetailRow(l10n("Inbound", "入站"), "${conn.inbound} (${conn.inboundType})")
                    CardDivider()
                    DetailRow(l10n("Source", "源地址"), conn.source)
                    CardDivider()
                    DetailRow(l10n("Destination", "目标地址"), conn.destination)
                    if (conn.domain.isNotEmpty()) {
                        CardDivider()
                        DetailRow(l10n("Domain", "域名"), conn.domain)
                    }
                    if (conn.protocol.isNotEmpty()) {
                        CardDivider()
                        DetailRow(l10n("Protocol", "协议"), conn.protocol)
                    }
                }
            }
            item {
                SectionHeader(l10n("Routing & Traffic", "路由与流量"))
                GroupedCard {
                    DetailRow(l10n("Rule", "命中规则"), conn.rule.ifEmpty { "-" })
                    CardDivider()
                    DetailRow(l10n("Outbound", "出站"), "${conn.outbound} (${conn.outboundType})")
                    CardDivider()
                    DetailRow(l10n("Chain", "节点链"), conn.chain.joinToString(" -> ").ifEmpty { "-" })
                    CardDivider()
                    DetailRow(l10n("Upload", "上传"), "${ProxySpeedTracker.formatBytes(conn.uploadTotal)} (${ProxySpeedTracker.formatSpeed(conn.uploadSpeed)})")
                    CardDivider()
                    DetailRow(l10n("Download", "下载"), "${ProxySpeedTracker.formatBytes(conn.downloadTotal)} (${ProxySpeedTracker.formatSpeed(conn.downloadSpeed)})")
                    CardDivider()
                    DetailRow(l10n("Created", "建立时间"), if (conn.createdAtMs > 0L) formatter.format(Date(conn.createdAtMs)) else "-")
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    val colors = SurgeTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, fontSize = 14.sp, color = colors.secondaryText)
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = value,
            fontSize = 14.sp,
            fontFamily = FontFamily.Monospace,
            color = colors.primaryText,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun DnsCacheScreen(
    runtime: DashboardRuntimeHolder,
    onBack: () -> Unit,
) {
    val colors = SurgeTheme.colors
    val records by runtime.connectionsClient.dnsCacheRecords.collectAsState()
    var search by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }

    val filtered = remember(records, search) {
        val q = search.trim().lowercase()
        if (q.isEmpty()) records else records.filter {
            it.domain.lowercase().contains(q) ||
                it.targets.any { t -> t.lowercase().contains(q) } ||
                it.outbound.lowercase().contains(q)
        }
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("DNS Cache", "DNS 缓存"),
                onBack = onBack,
                actions = {
                    TextButton(onClick = {
                        VpnController.flushDnsCache()
                        runtime.connectionsClient.clearObservedDNSCache()
                    }) {
                        Text(l10n("Flush", "清空缓存"), color = colors.red)
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text(l10n("Search domain or IP...", "搜索域名或 IP..."), fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (filtered.isEmpty()) {
                EmptyPlaceholderBox(
                    icon = Icons.Default.Dns,
                    title = l10n("No DNS Cache Records", "暂无 DNS 缓存记录"),
                    subtitle = l10n("Observed DNS domain resolutions will be listed here.", "活跃连接观测到的域名解析记录将显示在这里。"),
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(filtered, key = { it.domain }) { rec ->
                        GroupedCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        clipboard.setText(
                                            AnnotatedString("${rec.domain} -> ${rec.targets.joinToString(", ")}"),
                                        )
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = rec.domain,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.primaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    BadgePill(text = "${rec.queryCount}x")
                                }
                                if (rec.targets.isNotEmpty()) {
                                    Text(
                                        text = rec.targets.joinToString(", "),
                                        fontSize = 13.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = colors.accentBlue,
                                    )
                                }
                                Text(
                                    text = "${rec.outbound.ifEmpty { "-" }} · ${rec.rule.ifEmpty { "-" }} · ${timeFormatter.format(Date(rec.lastSeenMs))}",
                                    fontSize = 11.sp,
                                    color = colors.secondaryText,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
