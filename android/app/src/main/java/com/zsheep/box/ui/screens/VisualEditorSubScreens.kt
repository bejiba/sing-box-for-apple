package com.zsheep.box.ui.screens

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Rule
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zsheep.box.core.ConfigEditorStore
import com.zsheep.box.core.NodeURIParser
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.model.ConfigJSONHelper
import com.zsheep.box.model.GroupEditorMetadata
import com.zsheep.box.model.GroupOutboundFilterHelper
import com.zsheep.box.model.ProxyEditorDraft
import com.zsheep.box.model.ProxyProtocolCatalog
import com.zsheep.box.model.RouteRuleConditionCatalog
import com.zsheep.box.model.RouteRuleConditionDraft
import com.zsheep.box.model.SurgeStyleStore
import com.zsheep.box.model.VisualOutboundItem
import com.zsheep.box.model.VisualRuleSetItem
import com.zsheep.box.model.toStringList
import com.zsheep.box.service.VpnConnectionState
import com.zsheep.box.service.VpnController
import com.zsheep.box.subnet.SubnetPolicyStore
import com.zsheep.box.ui.components.CardDivider
import com.zsheep.box.ui.components.CircleMinusButton
import com.zsheep.box.ui.components.CirclePlusButton
import com.zsheep.box.ui.components.EmptyPlaceholderBox
import com.zsheep.box.ui.components.FormTextFieldRow
import com.zsheep.box.ui.components.FormValueRow
import com.zsheep.box.ui.components.GreenBadgePill
import com.zsheep.box.ui.components.GroupIconView
import com.zsheep.box.ui.components.GroupedCard
import com.zsheep.box.ui.components.IosTextArea
import com.zsheep.box.ui.components.ReorderHandle
import com.zsheep.box.ui.components.RowChevron
import com.zsheep.box.ui.components.SectionFooter
import com.zsheep.box.ui.components.SectionHeader
import com.zsheep.box.ui.components.SettingCheckRow
import com.zsheep.box.ui.components.SettingNavigationRow
import com.zsheep.box.ui.components.SettingSwitchRow
import com.zsheep.box.ui.components.SurgeTopBar
import com.zsheep.box.ui.components.l10n
import com.zsheep.box.ui.theme.SurgeTheme
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.Locale

private suspend fun persistAndMaybeReload(
    context: android.content.Context,
    store: ConfigEditorStore,
    profileId: Long,
) {
    store.save(validateKernel = true)
    if (SharedPreferencesStore.getInstance(context).getSelectedProfileId() == profileId &&
        VpnController.status.value == VpnConnectionState.STARTED
    ) {
        VpnController.reloadService()
    }
}

// =========================================================================
// 1. Proxies List + Type Picker + Full Per-Protocol Modal Editor
// =========================================================================

@Composable
fun VisualProxiesScreen(
    profileId: Long,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(profileId) {
        ConfigEditorStore(context, profileId).also { runCatching { it.loadBlocking() } }
    }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors

    var refreshTick by remember(profileId) { mutableStateOf(0) }
    var editMode by remember { mutableStateOf(false) }
    var editingProxy by remember { mutableStateOf<Pair<Boolean, VisualOutboundItem?>?>(null) } // isNew, item
    var showUriImportDialog by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(profileId) {
        if (!store.isLoaded) {
            runCatching {
                store.load()
                refreshTick++
            }.onFailure { feedback = it.message }
        }
    }

    val rawJSON = remember(refreshTick, profileId) { store.formattedJSON() }
    val proxies = remember(rawJSON, refreshTick, profileId) { ConfigJSONHelper.proxies(rawJSON) }
    val allOutboundTags = remember(rawJSON, refreshTick, profileId) { store.allOutboundTags }

    editingProxy?.let { (isNew, target) ->
        BackHandler { editingProxy = null }
        ProxyEditorModal(
            initialObject = if (isNew) null else target?.rawObject,
            originalTag = if (isNew) null else target?.tag,
            allOutboundTags = allOutboundTags.filter { it != target?.tag },
            onDismiss = { editingProxy = null },
            onSave = { built, origTag ->
                scope.launch {
                    runCatching {
                        store.upsertOutbound(built, originalTag = origTag)
                        persistAndMaybeReload(context, store, profileId)
                        refreshTick++
                        editingProxy = null
                        feedback = null
                    }.onFailure { feedback = it.message }
                }
            },
        )
        return
    }

    if (showUriImportDialog) {
        BackHandler { showUriImportDialog = false }
        var uriInput by remember { mutableStateOf("") }
        var parseErr by remember { mutableStateOf<String?>(null) }
        var isImporting by remember { mutableStateOf(false) }
        Scaffold(
            containerColor = colors.groupedBackground,
            topBar = {
                SurgeTopBar(
                    title = l10n("Batch Import Nodes", "批量导入节点"),
                    leftText = l10n("Cancel", "取消"),
                    onLeftClick = { showUriImportDialog = false },
                    actions = {
                        val canImport = uriInput.isNotBlank() && !isImporting
                        TextButton(
                            enabled = canImport,
                            onClick = {
                                val res = NodeURIParser.parseMultiple(uriInput)
                                if (res.outbounds.isEmpty()) {
                                    parseErr = res.errors.firstOrNull() ?: l10n("No valid share link found.", "未识别到有效的节点分享链接。")
                                } else {
                                    isImporting = true
                                    parseErr = null
                                    scope.launch {
                                        runCatching {
                                            store.appendProxies(res.outbounds)
                                            persistAndMaybeReload(context, store, profileId)
                                            refreshTick++
                                            feedback = null
                                            isImporting = false
                                            showUriImportDialog = false
                                        }.onFailure {
                                            isImporting = false
                                            parseErr = it.message
                                        }
                                    }
                                }
                            },
                        ) {
                            Text(
                                text = if (isImporting) l10n("Importing...", "导入中...") else l10n("Import", "导入"),
                                color = if (canImport) colors.accentBlue else colors.tertiaryText,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 15.sp,
                            )
                        }
                    },
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SectionHeader(l10n("Share Links", "节点分享链接"))
                GroupedCard(contentPadding = PaddingValues(12.dp)) {
                    Text(
                        text = "ss:// · vmess:// · vless:// · trojan:// · hysteria:// · hy2:// · anytls:// · tuic:// · socks:// · http(s):// · ssh:// · naive+https/quic:// · wg:// · wireguard:// · .conf",
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = colors.tertiaryText,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                    IosTextArea(
                        value = uriInput,
                        onValueChange = { uriInput = it; parseErr = null },
                        placeholder = l10n("Paste one node URI per line...", "每行粘贴一条节点分享链接..."),
                        minHeight = 200.dp,
                        monospace = true,
                    )
                }
                if (!parseErr.isNullOrEmpty()) {
                    GroupedCard(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(text = parseErr!!, color = colors.red, fontSize = 12.5.sp)
                    }
                }
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("Insert Sample Links (incl. hy2 port-hop)", "填入示例链接（含 hy2 端口跳跃）"),
                        titleColor = colors.accentBlue,
                        showChevron = false,
                        onClick = {
                            uriInput = listOf(
                                "hy2://example-pass@jp.example.com:443?sni=jp.example.com&mport=20000-40000&hop-interval=30s#JP-HY2-Hop",
                                "vless://11111111-1111-1111-1111-111111111111@sg.example.com:443?encryption=none&security=tls&sni=sg.example.com#SG-VLESS",
                            ).joinToString("\n")
                            parseErr = null
                        },
                    )
                }
                SectionFooter(
                    l10n(
                        "Supports Hysteria2/Hysteria port hopping parameters (mport / ports / hop-interval). Duplicate tags are auto-renamed.",
                        "自动识别 Hysteria2 / Hysteria 端口跳跃参数（mport / ports / hop-interval），重复节点名会自动去重。",
                    ),
                )
            }
        }
        return
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Proxies", "代理"),
                backLabel = l10n("Visual Editor", "可视化编辑"),
                onBack = onBack,
                actions = {
                    if (proxies.isNotEmpty()) {
                        TextButton(onClick = { editMode = !editMode }) {
                            Text(
                                text = if (editMode) l10n("Done", "完成") else l10n("Edit", "编辑"),
                                color = colors.accentBlue,
                                fontSize = 15.sp,
                            )
                        }
                    }
                    IconButton(onClick = { showUriImportDialog = true }) {
                        Icon(Icons.Default.Link, contentDescription = l10n("Batch Import Share Links", "批量导入"), tint = colors.accentBlue)
                    }
                    IconButton(onClick = { editingProxy = true to null }) {
                        Icon(Icons.Default.Add, contentDescription = l10n("Add Proxy", "添加代理"), tint = colors.accentBlue)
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
            if (!feedback.isNullOrEmpty()) {
                item {
                    Text(text = feedback!!, fontSize = 12.sp, color = colors.red, modifier = Modifier.padding(horizontal = 4.dp))
                }
            }
            if (proxies.isEmpty()) {
                item {
                    EmptyPlaceholderBox(
                        icon = Icons.Default.Dns,
                        title = l10n("No Proxies", "暂无代理节点"),
                        subtitle = l10n("Tap + to add a node or the link icon to batch import share links.", "点击右上角 + 手动添加，或点击链接图标批量导入节点。"),
                    )
                }
            } else {
                item {
                    GroupedCard {
                        proxies.forEachIndexed { idx, proxy ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !editMode) { editingProxy = false to proxy }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (editMode) {
                                    CircleMinusButton(
                                        onClick = {
                                            scope.launch {
                                                runCatching {
                                                    store.removeOutboundAndCleanReferences(proxy.tag)
                                                    persistAndMaybeReload(context, store, profileId)
                                                    refreshTick++
                                                }.onFailure { feedback = it.message }
                                            }
                                        },
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = proxy.tag,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.primaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        GreenBadgePill(text = proxy.type.lowercase())
                                        val portDisplay = proxy.rawObject.optJSONArray("server_ports")?.let { arr ->
                                            (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }.joinToString(",")
                                        }?.takeIf(String::isNotEmpty) ?: proxy.serverPort.toString()
                                        Text(
                                            text = "${proxy.server}:$portDisplay",
                                            fontSize = 12.sp,
                                            color = colors.secondaryText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (editMode) {
                                    IconButton(
                                        enabled = idx > 0,
                                        onClick = {
                                            val list = store.proxyOutbounds.toMutableList()
                                            val item = list.removeAt(idx)
                                            list.add(idx - 1, item)
                                            store.replaceProxyOutbounds(list)
                                            scope.launch {
                                                runCatching {
                                                    persistAndMaybeReload(context, store, profileId)
                                                    refreshTick++
                                                }.onFailure { feedback = it.message }
                                            }
                                        },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(Icons.Default.ArrowUpward, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        enabled = idx < proxies.lastIndex,
                                        onClick = {
                                            val list = store.proxyOutbounds.toMutableList()
                                            val item = list.removeAt(idx)
                                            list.add(idx + 1, item)
                                            store.replaceProxyOutbounds(list)
                                            scope.launch {
                                                runCatching {
                                                    persistAndMaybeReload(context, store, profileId)
                                                    refreshTick++
                                                }.onFailure { feedback = it.message }
                                            }
                                        },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(Icons.Default.ArrowDownward, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                    Spacer(modifier = Modifier.width(2.dp))
                                    ReorderHandle()
                                } else {
                                    RowChevron()
                                }
                            }
                            if (idx < proxies.lastIndex) CardDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProxyEditorModal(
    initialObject: JSONObject?,
    originalTag: String?,
    allOutboundTags: List<String>,
    onDismiss: () -> Unit,
    onSave: (JSONObject, String?) -> Unit,
) {
    val colors = SurgeTheme.colors
    var rawBaseObject by remember(initialObject) { mutableStateOf(initialObject) }
    var draft by remember(initialObject) { mutableStateOf(ConfigJSONHelper.extractProxyDraft(initialObject)) }
    var portText by remember(initialObject) { mutableStateOf(draft.serverPort.toString()) }
    var alterIdText by remember(initialObject) { mutableStateOf(draft.alterId.toString()) }
    var showTypePicker by remember { mutableStateOf(false) }
    var showMethodPicker by remember { mutableStateOf(false) }
    var showSecurityPicker by remember { mutableStateOf(false) }
    var showFlowPicker by remember { mutableStateOf(false) }
    var showTransportPicker by remember { mutableStateOf(false) }
    var showFingerprintPicker by remember { mutableStateOf(false) }
    var showDetourPicker by remember { mutableStateOf(false) }
    var showAdvancedTls by remember { mutableStateOf(draft.tlsEnabled || draft.transportType.isNotEmpty()) }
    var showRawJson by remember(initialObject) { mutableStateOf(false) }
    var rawJsonText by remember(initialObject) {
        mutableStateOf(
            ConfigJSONHelper.serializeRoot(
                initialObject ?: ConfigJSONHelper.buildProxyObject(null, ConfigJSONHelper.extractProxyDraft(null)),
            ),
        )
    }
    var rawJsonError by remember(initialObject) { mutableStateOf<String?>(null) }
    var rawJsonStatus by remember(initialObject) { mutableStateOf<String?>(null) }
    var validationError by remember { mutableStateOf<String?>(null) }

    BackHandler(enabled = true) { onDismiss() }

    if (showTypePicker) {
        SingleChoiceListScreen(
            title = l10n("Proxy Type", "类型"),
            backLabel = l10n("Proxy", "代理"),
            options = ProxyProtocolCatalog.supportedTypes,
            selected = draft.type,
            onBack = { showTypePicker = false },
            onSelect = {
                draft = draft.copy(type = it)
                showTypePicker = false
            },
        )
        return
    }
    if (showMethodPicker) {
        SingleChoiceListScreen(
            title = l10n("Method", "方法"),
            backLabel = l10n("Proxy", "代理"),
            options = ProxyProtocolCatalog.ssMethods,
            selected = draft.method,
            onBack = { showMethodPicker = false },
            onSelect = { draft = draft.copy(method = it); showMethodPicker = false },
        )
        return
    }
    if (showSecurityPicker) {
        SingleChoiceListScreen(
            title = l10n("Security", "加密方式"),
            backLabel = l10n("Proxy", "代理"),
            options = ProxyProtocolCatalog.vmessSecurities,
            selected = draft.security,
            onBack = { showSecurityPicker = false },
            onSelect = { draft = draft.copy(security = it); showSecurityPicker = false },
        )
        return
    }
    if (showFlowPicker) {
        SingleChoiceListScreen(
            title = "Flow",
            backLabel = l10n("Proxy", "代理"),
            options = ProxyProtocolCatalog.vlessFlows.map { it.ifEmpty { "(none)" } },
            selected = draft.flow.ifEmpty { "(none)" },
            onBack = { showFlowPicker = false },
            onSelect = { draft = draft.copy(flow = if (it == "(none)") "" else it); showFlowPicker = false },
        )
        return
    }
    if (showTransportPicker) {
        SingleChoiceListScreen(
            title = l10n("Transport", "传输层"),
            backLabel = l10n("Proxy", "代理"),
            options = ProxyProtocolCatalog.transportTypes.map { it.ifEmpty { "(none)" } },
            selected = draft.transportType.ifEmpty { "(none)" },
            onBack = { showTransportPicker = false },
            onSelect = { draft = draft.copy(transportType = if (it == "(none)") "" else it); showTransportPicker = false },
        )
        return
    }
    if (showFingerprintPicker) {
        SingleChoiceListScreen(
            title = "uTLS Fingerprint",
            backLabel = l10n("Proxy", "代理"),
            options = ProxyProtocolCatalog.utlsFingerprints,
            selected = draft.utlsFingerprint,
            onBack = { showFingerprintPicker = false },
            onSelect = { draft = draft.copy(utlsFingerprint = it); showFingerprintPicker = false },
        )
        return
    }
    if (showDetourPicker) {
        SingleChoiceListScreen(
            title = l10n("Detour", "前置代理 (detour)"),
            backLabel = l10n("Proxy", "代理"),
            options = listOf("(none)") + allOutboundTags,
            selected = draft.detour.ifEmpty { "(none)" },
            onBack = { showDetourPicker = false },
            onSelect = { draft = draft.copy(detour = if (it == "(none)") "" else it); showDetourPicker = false },
        )
        return
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Proxy", "代理"),
                leftText = l10n("Close", "关闭"),
                onLeftClick = onDismiss,
                actions = {
                    TextButton(onClick = {
                        val port = portText.toIntOrNull() ?: 443
                        if (draft.tag.isBlank()) {
                            validationError = l10n("Tag is required.", "名称不能为空。")
                            return@TextButton
                        }
                        if (draft.type != "wireguard" && draft.server.isBlank()) {
                            validationError = l10n("Server address is required.", "服务器地址不能为空。")
                            return@TextButton
                        }
                        val updated = draft.copy(
                            serverPort = port,
                            alterId = alterIdText.toIntOrNull() ?: 0,
                        )
                        val built = ConfigJSONHelper.buildProxyObject(rawBaseObject, updated)
                        onSave(built, originalTag)
                    }) {
                        Text(l10n("Save", "存储"), color = colors.accentBlue, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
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
            if (!validationError.isNullOrEmpty()) {
                item {
                    Text(validationError!!, color = colors.red, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 4.dp))
                }
            }
            item {
                GroupedCard {
                    FormTextFieldRow(
                        label = l10n("Name", "名称"),
                        value = draft.tag,
                        onValueChange = { draft = draft.copy(tag = it) },
                        placeholder = l10n("Required", "必填"),
                    )
                    CardDivider()
                    FormValueRow(
                        label = l10n("Type", "类型"),
                        value = draft.type,
                        onClick = { showTypePicker = true },
                    )
                }
            }
            item {
                SectionHeader(l10n("Server Info", "服务器信息"))
                GroupedCard {
                    if (draft.type != "wireguard") {
                        FormTextFieldRow(
                            label = l10n("Address", "地址"),
                            value = draft.server,
                            onValueChange = { draft = draft.copy(server = it) },
                            placeholder = l10n("Required", "必填"),
                            monospace = true,
                        )
                        CardDivider()
                        FormTextFieldRow(
                            label = l10n("Port", "端口"),
                            value = portText,
                            onValueChange = { portText = it.filter(Char::isDigit) },
                            placeholder = "443",
                            keyboardType = KeyboardType.Number,
                            monospace = true,
                        )
                    }
                    when (draft.type) {
                        "shadowsocks" -> {
                            CardDivider()
                            FormValueRow(
                                label = l10n("Method", "方法"),
                                value = draft.method,
                                onClick = { showMethodPicker = true },
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Password", "密码"),
                                value = draft.password,
                                onValueChange = { draft = draft.copy(password = it) },
                                placeholder = l10n("Required", "必填"),
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Plugin", "插件 (plugin)"),
                                value = draft.plugin,
                                onValueChange = { draft = draft.copy(plugin = it) },
                                placeholder = l10n("Optional", "可选"),
                            )
                            if (draft.plugin.isNotBlank()) {
                                CardDivider()
                                FormTextFieldRow(
                                    label = l10n("Plugin Opts", "插件参数"),
                                    value = draft.pluginOpts,
                                    onValueChange = { draft = draft.copy(pluginOpts = it) },
                                )
                            }
                            CardDivider()
                            SettingSwitchRow(
                                title = "UDP over TCP",
                                checked = draft.udpOverTcp,
                                onCheckedChange = { draft = draft.copy(udpOverTcp = it) },
                            )
                        }
                        "vmess" -> {
                            CardDivider()
                            FormTextFieldRow(
                                label = "UUID",
                                value = draft.uuid,
                                onValueChange = { draft = draft.copy(uuid = it) },
                                placeholder = l10n("Required", "必填"),
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Alter ID",
                                value = alterIdText,
                                onValueChange = { alterIdText = it.filter(Char::isDigit) },
                                placeholder = "0",
                                keyboardType = KeyboardType.Number,
                            )
                            CardDivider()
                            FormValueRow(
                                label = l10n("Security", "加密"),
                                value = draft.security,
                                onClick = { showSecurityPicker = true },
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Packet Encoding",
                                value = draft.packetEncoding,
                                onValueChange = { draft = draft.copy(packetEncoding = it) },
                                placeholder = "xudp",
                            )
                            CardDivider()
                            SettingSwitchRow(
                                title = "Global Padding",
                                checked = draft.globalPadding,
                                onCheckedChange = { draft = draft.copy(globalPadding = it) },
                            )
                        }
                        "vless" -> {
                            CardDivider()
                            FormTextFieldRow(
                                label = "UUID",
                                value = draft.uuid,
                                onValueChange = { draft = draft.copy(uuid = it) },
                                placeholder = l10n("Required", "必填"),
                                monospace = true,
                            )
                            CardDivider()
                            FormValueRow(
                                label = "Flow",
                                value = draft.flow.ifEmpty { "(none)" },
                                onClick = { showFlowPicker = true },
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Packet Encoding",
                                value = draft.packetEncoding,
                                onValueChange = { draft = draft.copy(packetEncoding = it) },
                                placeholder = "xudp",
                            )
                        }
                        "trojan" -> {
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Password", "密码"),
                                value = draft.password,
                                onValueChange = { draft = draft.copy(password = it) },
                                placeholder = l10n("Required", "必填"),
                                monospace = true,
                            )
                        }
                        "hysteria" -> {
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Auth Str", "认证密钥 (auth_str)"),
                                value = draft.authStr,
                                onValueChange = { draft = draft.copy(authStr = it) },
                                placeholder = l10n("Required", "必填"),
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Up Mbps", "上行带宽 (Mbps)"),
                                value = draft.upMbps,
                                onValueChange = { draft = draft.copy(upMbps = it.filter(Char::isDigit)) },
                                keyboardType = KeyboardType.Number,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Down Mbps", "下行带宽 (Mbps)"),
                                value = draft.downMbps,
                                onValueChange = { draft = draft.copy(downMbps = it.filter(Char::isDigit)) },
                                keyboardType = KeyboardType.Number,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Obfs", "混淆密钥"),
                                value = draft.obfsPassword,
                                onValueChange = { draft = draft.copy(obfsPassword = it) },
                                placeholder = l10n("Optional", "可选"),
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Port Hopping", "端口跳跃 (server_ports)"),
                                value = draft.serverPorts,
                                onValueChange = { draft = draft.copy(serverPorts = it) },
                                placeholder = "20000:50000",
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Hop Interval", "跳跃间隔 (hop_interval)"),
                                value = draft.hopInterval,
                                onValueChange = { draft = draft.copy(hopInterval = it) },
                                placeholder = "30s",
                                monospace = true,
                            )
                        }
                        "hysteria2" -> {
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Password", "密码"),
                                value = draft.password,
                                onValueChange = { draft = draft.copy(password = it) },
                                placeholder = l10n("Required", "必填"),
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Up Mbps", "上行带宽 (Mbps)"),
                                value = draft.upMbps,
                                onValueChange = { draft = draft.copy(upMbps = it.filter(Char::isDigit)) },
                                keyboardType = KeyboardType.Number,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Down Mbps", "下行带宽 (Mbps)"),
                                value = draft.downMbps,
                                onValueChange = { draft = draft.copy(downMbps = it.filter(Char::isDigit)) },
                                keyboardType = KeyboardType.Number,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Obfs Password", "混淆密码 (salamander)"),
                                value = draft.obfsPassword,
                                onValueChange = { draft = draft.copy(obfsPassword = it) },
                                placeholder = l10n("Optional", "可选"),
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Port Hopping", "端口跳跃 (server_ports)"),
                                value = draft.serverPorts,
                                onValueChange = { draft = draft.copy(serverPorts = it) },
                                placeholder = "20000:50000",
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Hop Interval", "跳跃间隔 (hop_interval)"),
                                value = draft.hopInterval,
                                onValueChange = { draft = draft.copy(hopInterval = it) },
                                placeholder = "30s",
                                monospace = true,
                            )
                        }
                        "anytls" -> {
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Password", "密码"),
                                value = draft.password,
                                onValueChange = { draft = draft.copy(password = it) },
                                placeholder = l10n("Required", "必填"),
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Idle Check",
                                value = draft.anytlsIdleCheckInterval,
                                onValueChange = { draft = draft.copy(anytlsIdleCheckInterval = it) },
                                placeholder = "30s",
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Idle Timeout",
                                value = draft.anytlsIdleTimeout,
                                onValueChange = { draft = draft.copy(anytlsIdleTimeout = it) },
                                placeholder = "30s",
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Min Idle Session",
                                value = draft.anytlsMinIdleSession,
                                onValueChange = { draft = draft.copy(anytlsMinIdleSession = it.filter(Char::isDigit)) },
                                placeholder = "0",
                                keyboardType = KeyboardType.Number,
                            )
                        }
                        "tuic" -> {
                            CardDivider()
                            FormTextFieldRow(
                                label = "UUID",
                                value = draft.uuid,
                                onValueChange = { draft = draft.copy(uuid = it) },
                                placeholder = l10n("Required", "必填"),
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Password", "密码"),
                                value = draft.password,
                                onValueChange = { draft = draft.copy(password = it) },
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Congestion Control",
                                value = draft.tuicCongestionControl,
                                onValueChange = { draft = draft.copy(tuicCongestionControl = it) },
                                placeholder = "bbr / cubic / new_reno",
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "UDP Relay Mode",
                                value = draft.tuicUdpRelayMode,
                                onValueChange = { draft = draft.copy(tuicUdpRelayMode = it) },
                                placeholder = "native / quic",
                            )
                            CardDivider()
                            SettingSwitchRow(
                                title = "UDP over Stream",
                                checked = draft.tuicUdpOverStream,
                                onCheckedChange = { draft = draft.copy(tuicUdpOverStream = it) },
                            )
                            CardDivider()
                            SettingSwitchRow(
                                title = "Zero RTT Handshake",
                                checked = draft.tuicZeroRtt,
                                onCheckedChange = { draft = draft.copy(tuicZeroRtt = it) },
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Heartbeat",
                                value = draft.tuicHeartbeat,
                                onValueChange = { draft = draft.copy(tuicHeartbeat = it) },
                                placeholder = "10s",
                            )
                        }
                        "socks" -> {
                            CardDivider()
                            FormTextFieldRow(
                                label = "Version",
                                value = draft.socksVersion,
                                onValueChange = { draft = draft.copy(socksVersion = it) },
                                placeholder = "5 / 4a / 4",
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Username", "用户名"),
                                value = draft.username,
                                onValueChange = { draft = draft.copy(username = it) },
                                placeholder = l10n("Optional", "可选"),
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Password", "密码"),
                                value = draft.password,
                                onValueChange = { draft = draft.copy(password = it) },
                                placeholder = l10n("Optional", "可选"),
                                monospace = true,
                            )
                            CardDivider()
                            SettingSwitchRow(
                                title = "UDP over TCP",
                                checked = draft.udpOverTcp,
                                onCheckedChange = { draft = draft.copy(udpOverTcp = it) },
                            )
                        }
                        "http" -> {
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Username", "用户名"),
                                value = draft.username,
                                onValueChange = { draft = draft.copy(username = it) },
                                placeholder = l10n("Optional", "可选"),
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Password", "密码"),
                                value = draft.password,
                                onValueChange = { draft = draft.copy(password = it) },
                                placeholder = l10n("Optional", "可选"),
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Path",
                                value = draft.httpPath,
                                onValueChange = { draft = draft.copy(httpPath = it) },
                                placeholder = "/",
                                monospace = true,
                            )
                        }
                        "ssh" -> {
                            CardDivider()
                            FormTextFieldRow(
                                label = "User",
                                value = draft.sshUser,
                                onValueChange = { draft = draft.copy(sshUser = it) },
                                placeholder = "root",
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Password", "密码"),
                                value = draft.password,
                                onValueChange = { draft = draft.copy(password = it) },
                                placeholder = l10n("Optional", "可选"),
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Private Key",
                                value = draft.sshPrivateKey,
                                onValueChange = { draft = draft.copy(sshPrivateKey = it) },
                                placeholder = l10n("Optional", "可选"),
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Passphrase",
                                value = draft.sshPrivateKeyPassphrase,
                                onValueChange = { draft = draft.copy(sshPrivateKeyPassphrase = it) },
                                placeholder = l10n("Optional", "可选"),
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Host Key",
                                value = draft.sshHostKey,
                                onValueChange = { draft = draft.copy(sshHostKey = it) },
                                placeholder = "comma-separated",
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Client Version",
                                value = draft.sshClientVersion,
                                onValueChange = { draft = draft.copy(sshClientVersion = it) },
                                placeholder = "SSH-2.0-...",
                            )
                        }
                        "shadowtls" -> {
                            CardDivider()
                            FormTextFieldRow(
                                label = "Version",
                                value = draft.shadowTlsVersion,
                                onValueChange = { draft = draft.copy(shadowTlsVersion = it.filter(Char::isDigit)) },
                                placeholder = "3",
                                keyboardType = KeyboardType.Number,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Password", "密码"),
                                value = draft.password,
                                onValueChange = { draft = draft.copy(password = it) },
                                monospace = true,
                            )
                        }
                        "naive" -> {
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Username", "用户名"),
                                value = draft.username,
                                onValueChange = { draft = draft.copy(username = it) },
                                placeholder = l10n("Optional", "可选"),
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = l10n("Password", "密码"),
                                value = draft.password,
                                onValueChange = { draft = draft.copy(password = it) },
                                placeholder = l10n("Optional", "可选"),
                                monospace = true,
                            )
                            CardDivider()
                            SettingSwitchRow(
                                title = "QUIC",
                                checked = draft.naiveQuic,
                                onCheckedChange = { draft = draft.copy(naiveQuic = it) },
                            )
                            if (draft.naiveQuic) {
                                CardDivider()
                                FormTextFieldRow(
                                    label = "QUIC Congestion",
                                    value = draft.naiveQuicCongestionControl,
                                    onValueChange = { draft = draft.copy(naiveQuicCongestionControl = it) },
                                    placeholder = "bbr / bbr2 / cubic / reno",
                                )
                            }
                            CardDivider()
                            FormTextFieldRow(
                                label = "Concurrency",
                                value = draft.naiveInsecureConcurrency,
                                onValueChange = { draft = draft.copy(naiveInsecureConcurrency = it.filter(Char::isDigit)) },
                                placeholder = "0",
                                keyboardType = KeyboardType.Number,
                            )
                            CardDivider()
                            SettingSwitchRow(
                                title = "UDP over TCP",
                                checked = draft.udpOverTcp,
                                onCheckedChange = { draft = draft.copy(udpOverTcp = it) },
                            )
                        }
                        "wireguard" -> {
                            FormTextFieldRow(
                                label = "Local Address",
                                value = draft.wgAddress,
                                onValueChange = { draft = draft.copy(wgAddress = it) },
                                placeholder = "172.16.0.2/32",
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Private Key",
                                value = draft.wgPrivateKey,
                                onValueChange = { draft = draft.copy(wgPrivateKey = it) },
                                placeholder = l10n("Required", "必填"),
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "MTU",
                                value = draft.wgMtu,
                                onValueChange = { draft = draft.copy(wgMtu = it.filter(Char::isDigit)) },
                                placeholder = "1408",
                                keyboardType = KeyboardType.Number,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Listen Port",
                                value = draft.wgListenPort,
                                onValueChange = { draft = draft.copy(wgListenPort = it.filter(Char::isDigit)) },
                                placeholder = l10n("Optional", "可选"),
                                keyboardType = KeyboardType.Number,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Peer Address",
                                value = draft.wgPeerAddress,
                                onValueChange = { draft = draft.copy(wgPeerAddress = it) },
                                placeholder = "example.com",
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Peer Port",
                                value = draft.wgPeerPort,
                                onValueChange = { draft = draft.copy(wgPeerPort = it.filter(Char::isDigit)) },
                                placeholder = "51820",
                                keyboardType = KeyboardType.Number,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Peer Public Key",
                                value = draft.wgPeerPublicKey,
                                onValueChange = { draft = draft.copy(wgPeerPublicKey = it) },
                                placeholder = l10n("Required", "必填"),
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Pre-Shared Key",
                                value = draft.wgPeerPresharedKey,
                                onValueChange = { draft = draft.copy(wgPeerPresharedKey = it) },
                                placeholder = l10n("Optional", "可选"),
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Allowed IPs",
                                value = draft.wgPeerAllowedIps,
                                onValueChange = { draft = draft.copy(wgPeerAllowedIps = it) },
                                placeholder = "0.0.0.0/0,::/0",
                                monospace = true,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Keepalive (s)",
                                value = draft.wgPeerKeepalive,
                                onValueChange = { draft = draft.copy(wgPeerKeepalive = it.filter(Char::isDigit)) },
                                placeholder = l10n("Optional", "可选"),
                                keyboardType = KeyboardType.Number,
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "Reserved",
                                value = draft.wgPeerReserved,
                                onValueChange = { draft = draft.copy(wgPeerReserved = it) },
                                placeholder = "0,0,0",
                                monospace = true,
                            )
                        }
                    }
                    CardDivider()
                    FormValueRow(
                        label = l10n("Detour", "前置代理 (detour)"),
                        value = draft.detour.ifEmpty { l10n("None", "无") },
                        onClick = { showDetourPicker = true },
                    )
                }
                if (draft.type == "hysteria" || draft.type == "hysteria2") {
                    SectionFooter(
                        l10n(
                            "Setting server_ports (e.g. 20000:50000, '-' converts to ':') automatically omits server_port on save to avoid sing-box conflict.",
                            "填写端口跳跃（如 20000:50000，支持用 - 分隔并自动转为 :）后，保存时将自动省略单端口 server_port 以避免 sing-box 冲突。",
                        ),
                    )
                } else if (draft.type == "wireguard") {
                    SectionFooter(
                        l10n(
                            "Stored under top-level endpoints for sing-box v1.15. Additional peers in JSON are preserved losslessly.",
                            "WireGuard 将保存在顶层 endpoints 数组中以适配 sing-box v1.15，多余 peer 字段会无损保留。",
                        ),
                    )
                }
            }

            if (draft.type !in setOf("shadowsocks", "socks", "ssh", "wireguard")) {
                item {
                    SectionHeader(l10n("Advanced / TLS & Transport", "高级选项 / TLS 与传输层"))
                    GroupedCard {
                        SettingSwitchRow(
                            title = l10n("Enable TLS", "启用 TLS"),
                            checked = draft.tlsEnabled,
                            onCheckedChange = { draft = draft.copy(tlsEnabled = it); if (it) showAdvancedTls = true },
                        )
                        if (draft.tlsEnabled || showAdvancedTls) {
                            CardDivider()
                            FormTextFieldRow(
                                label = "SNI (server_name)",
                                value = draft.tlsServerName,
                                onValueChange = { draft = draft.copy(tlsServerName = it) },
                                placeholder = draft.server,
                                monospace = true,
                            )
                            CardDivider()
                            SettingSwitchRow(
                                title = l10n("Allow Insecure", "跳过证书验证 (insecure)"),
                                checked = draft.tlsInsecure,
                                onCheckedChange = { draft = draft.copy(tlsInsecure = it) },
                            )
                            CardDivider()
                            FormTextFieldRow(
                                label = "ALPN",
                                value = draft.tlsAlpn,
                                onValueChange = { draft = draft.copy(tlsAlpn = it) },
                                placeholder = "h2,http/1.1",
                            )
                            CardDivider()
                            SettingSwitchRow(
                                title = "uTLS",
                                checked = draft.utlsEnabled,
                                onCheckedChange = { draft = draft.copy(utlsEnabled = it) },
                            )
                            if (draft.utlsEnabled) {
                                CardDivider()
                                FormValueRow(
                                    label = "Fingerprint",
                                    value = draft.utlsFingerprint,
                                    onClick = { showFingerprintPicker = true },
                                )
                            }
                            if (draft.type in setOf("vless", "trojan")) {
                                CardDivider()
                                SettingSwitchRow(
                                    title = "Reality",
                                    checked = draft.realityEnabled,
                                    onCheckedChange = { draft = draft.copy(realityEnabled = it) },
                                )
                                if (draft.realityEnabled) {
                                    CardDivider()
                                    FormTextFieldRow(
                                        label = "Public Key",
                                        value = draft.realityPublicKey,
                                        onValueChange = { draft = draft.copy(realityPublicKey = it) },
                                        monospace = true,
                                    )
                                    CardDivider()
                                    FormTextFieldRow(
                                        label = "Short ID",
                                        value = draft.realityShortId,
                                        onValueChange = { draft = draft.copy(realityShortId = it) },
                                        monospace = true,
                                    )
                                }
                            }
                            CardDivider()
                            SettingSwitchRow(
                                title = "ECH",
                                checked = draft.echEnabled,
                                onCheckedChange = { draft = draft.copy(echEnabled = it) },
                            )
                            if (draft.echEnabled) {
                                CardDivider()
                                FormTextFieldRow(
                                    label = "ECH Query SNI",
                                    value = draft.echQueryServerName,
                                    onValueChange = { draft = draft.copy(echQueryServerName = it) },
                                    placeholder = "query_server_name",
                                    monospace = true,
                                )
                                CardDivider()
                                FormTextFieldRow(
                                    label = "ECH Config",
                                    value = draft.echConfig,
                                    onValueChange = { draft = draft.copy(echConfig = it) },
                                    placeholder = "Base64 / PEM (optional)",
                                    monospace = true,
                                )
                            }
                        }
                        if (draft.type in setOf("vmess", "vless", "trojan")) {
                            CardDivider()
                            FormValueRow(
                                label = l10n("Transport", "传输层 (transport)"),
                                value = draft.transportType.ifEmpty { l10n("None", "无") },
                                onClick = { showTransportPicker = true },
                            )
                            if (draft.transportType == "ws" || draft.transportType == "http" || draft.transportType == "httpupgrade") {
                                CardDivider()
                                FormTextFieldRow(
                                    label = "Path",
                                    value = draft.transportPath,
                                    onValueChange = { draft = draft.copy(transportPath = it) },
                                    placeholder = "/",
                                    monospace = true,
                                )
                                CardDivider()
                                FormTextFieldRow(
                                    label = "Host",
                                    value = draft.transportHost,
                                    onValueChange = { draft = draft.copy(transportHost = it) },
                                    monospace = true,
                                )
                            } else if (draft.transportType == "grpc") {
                                CardDivider()
                                FormTextFieldRow(
                                    label = "Service Name",
                                    value = draft.transportServiceName,
                                    onValueChange = { draft = draft.copy(transportServiceName = it) },
                                    monospace = true,
                                )
                            }
                        }
                    }
                    SectionFooter(
                        l10n(
                            "Unknown sibling fields (such as multiplex or custom keys) are preserved losslessly on save.",
                            "保存时采用增量合并，原有未展示字段（如 multiplex 或自定义扩展键）将无损保留。",
                        ),
                    )
                }
            }

            item {
                GroupedCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showRawJson = !showRawJson }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "Raw Json",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.primaryText,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = if (showRawJson) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (showRawJson) l10n("Collapse Raw Json", "收起 Raw Json") else l10n("Expand Raw Json", "展开 Raw Json"),
                            tint = colors.secondaryText,
                        )
                    }
                    if (showRawJson) {
                        CardDivider()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            IosTextArea(
                                value = rawJsonText,
                                onValueChange = {
                                    rawJsonText = it
                                    rawJsonError = null
                                    rawJsonStatus = null
                                },
                                minHeight = 168.dp,
                                monospace = true,
                            )
                            if (!rawJsonError.isNullOrEmpty()) {
                                Text(
                                    text = rawJsonError!!,
                                    fontSize = 12.sp,
                                    color = colors.red,
                                )
                            } else if (!rawJsonStatus.isNullOrEmpty()) {
                                Text(
                                    text = rawJsonStatus!!,
                                    fontSize = 12.sp,
                                    color = colors.green,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = colors.accentBlue,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            val trimmed = rawJsonText.trim()
                                            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
                                                rawJsonError = l10n("Raw Json must be a JSON object.", "Raw Json 必须是 JSON 对象（以 { } 包裹）。")
                                                rawJsonStatus = null
                                            } else {
                                                val parsed = ConfigJSONHelper.parseRoot(trimmed)
                                                if (parsed == null) {
                                                    rawJsonError = l10n("Invalid JSON syntax.", "JSON 格式无效，请检查语法。")
                                                    rawJsonStatus = null
                                                } else {
                                                    val nextDraft = ConfigJSONHelper.extractProxyDraft(parsed)
                                                    rawBaseObject = parsed
                                                    draft = nextDraft
                                                    portText = nextDraft.serverPort.toString()
                                                    alterIdText = nextDraft.alterId.toString()
                                                    showAdvancedTls = nextDraft.tlsEnabled || nextDraft.transportType.isNotEmpty()
                                                    rawJsonText = ConfigJSONHelper.serializeRoot(parsed)
                                                    rawJsonError = null
                                                    validationError = null
                                                    rawJsonStatus = l10n("Applied to form.", "已应用到表单。")
                                                }
                                            }
                                        },
                                ) {
                                    Text(
                                        text = l10n("Apply to Form", "应用到表单"),
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = Color.White,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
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

// =========================================================================
// 2. Policy Groups List + Edit/Reorder + Full Group Editor Modal
// =========================================================================

@Composable
fun VisualGroupsScreen(
    profileId: Long,
    onBack: () -> Unit,
    onOpenSubnetEditor: (Long, String) -> Unit,
) {
    val context = LocalContext.current
    val store = remember(profileId) {
        ConfigEditorStore(context, profileId).also { runCatching { it.loadBlocking() } }
    }
    val surgeStore = remember { SurgeStyleStore.getInstance(context) }
    val subnetStore = remember { SubnetPolicyStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors
    val lifecycleOwner = LocalLifecycleOwner.current

    var refreshTick by remember(profileId) { mutableStateOf(0) }
    var hasLeftScreen by remember { mutableStateOf(false) }
    var editMode by remember { mutableStateOf(false) }
    var editingGroupTag by remember { mutableStateOf<Pair<Boolean, String?>?>(null) } // isNew, tag
    var feedback by remember { mutableStateOf<String?>(null) }

    DisposableEffect(lifecycleOwner, profileId) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                hasLeftScreen = true
            } else if (event == Lifecycle.Event.ON_RESUME && hasLeftScreen) {
                hasLeftScreen = false
                runCatching { store.loadBlocking() }.onFailure { feedback = it.message }
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(profileId) {
        if (!store.isLoaded) {
            runCatching {
                store.load()
                refreshTick++
            }.onFailure { feedback = it.message }
        }
    }

    val rawJSON = remember(refreshTick, profileId) { store.formattedJSON() }
    val groups = remember(rawJSON, refreshTick, profileId) { ConfigJSONHelper.groups(rawJSON, profileId, subnetStore) }
    val jsonGroups = remember(rawJSON, refreshTick, profileId) { store.groupOutbounds }
    val subnetGroupTags = remember(refreshTick, profileId) { subnetStore.groups(profileId).map { it.tag } }
    val allProxyTags = remember(rawJSON, refreshTick, profileId) {
        store.proxyOutbounds.mapNotNull { it.optString("tag").takeIf(String::isNotEmpty) }.distinct()
    }
    val builtinTags = remember(rawJSON, refreshTick, profileId) { store.builtinOutboundTags }
    val selectableBuiltinTags = remember(builtinTags) { builtinTags.ifEmpty { listOf("direct", "block") } }
    val fallbackDirectTag = remember(rawJSON, refreshTick, profileId) { store.defaultDirectTag }
    val allGroupTags = remember(rawJSON, refreshTick, profileId) {
        (jsonGroups.mapNotNull { it.optString("tag").takeIf(String::isNotEmpty) } + subnetGroupTags).distinct()
    }
    val groupMetaMap = remember(refreshTick, profileId) { surgeStore.groupMetadata(profileId) }

    editingGroupTag?.let { (isNew, targetTag) ->
        BackHandler { editingGroupTag = null }
        val existingObj = if (isNew) null else jsonGroups.firstOrNull { it.optString("tag") == targetTag }
        val existingMeta = if (isNew || targetTag == null) null else groupMetaMap[targetTag]
        val hydrated = ConfigJSONHelper.hydrateGroupMetadata(
            groupObj = existingObj,
            existingMeta = existingMeta,
            allGroupTags = (allGroupTags + selectableBuiltinTags).toSet(),
            allProxyTags = allProxyTags.toSet(),
        )
        PolicyGroupEditorModal(
            initialObject = existingObj,
            originalTag = if (isNew) null else targetTag,
            initialMetadata = hydrated,
            availableGroupTags = (allGroupTags.filter { it != targetTag } + selectableBuiltinTags).distinct(),
            availableProxyTags = allProxyTags,
            fallbackDirectTag = fallbackDirectTag,
            onDismiss = { editingGroupTag = null },
            onSwitchToSubnet = if (isNew) {
                { typedTag ->
                    editingGroupTag = null
                    val routeTag = typedTag.trim().ifEmpty { "__new__" }
                    onOpenSubnetEditor(profileId, routeTag)
                }
            } else {
                null
            },
            onSave = { builtObj, meta, origTag ->
                scope.launch {
                    runCatching {
                        val newTag = builtObj.getString("tag")
                        val resolvedOutboundsArr = builtObj.optJSONArray("outbounds")?.toStringList().orEmpty()
                        resolvedOutboundsArr.forEach { store.ensureDirectOutboundIfNeeded(it) }
                        store.upsertOutbound(builtObj, originalTag = origTag)
                        surgeStore.saveGroupMetadata(meta, newTag, origTag, profileId)
                        persistAndMaybeReload(context, store, profileId)
                        refreshTick++
                        editingGroupTag = null
                        feedback = null
                    }.onFailure { feedback = it.message }
                }
            },
        )
        return
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Policy Groups", "策略组"),
                backLabel = l10n("Visual Editor", "可视化编辑"),
                onBack = onBack,
                actions = {
                    if (groups.isNotEmpty()) {
                        TextButton(onClick = { editMode = !editMode }) {
                            Text(
                                text = if (editMode) l10n("Done", "完成") else l10n("Edit", "编辑"),
                                color = colors.accentBlue,
                                fontSize = 15.sp,
                            )
                        }
                    }
                    IconButton(onClick = { editingGroupTag = true to null }) {
                        Icon(Icons.Default.Add, contentDescription = l10n("Add Group", "添加策略组"), tint = colors.accentBlue)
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
            if (!feedback.isNullOrEmpty()) {
                item { Text(feedback!!, color = colors.red, fontSize = 12.sp) }
            }
            if (groups.isEmpty()) {
                item {
                    EmptyPlaceholderBox(
                        icon = Icons.Default.Hub,
                        title = l10n("No Policy Groups", "暂无策略组"),
                        subtitle = l10n("Tap + to create a selector, urltest, or subnet group.", "点击右上角 + 新建手动选择、自动测速或子网策略组。"),
                    )
                }
            } else {
                item {
                    GroupedCard {
                        groups.forEachIndexed { idx, group ->
                            val metaIcon = groupMetaMap[group.tag]?.icon.orEmpty()
                            val jsonIdx = jsonGroups.indexOfFirst { it.optString("tag") == group.tag }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !editMode) {
                                        if (group.isSubnetGroup) {
                                            onOpenSubnetEditor(profileId, group.tag)
                                        } else {
                                            editingGroupTag = false to group.tag
                                        }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (editMode) {
                                    CircleMinusButton(
                                        onClick = {
                                            scope.launch {
                                                runCatching {
                                                    if (group.isSubnetGroup) {
                                                        subnetStore.deleteGroup(group.tag, profileId)
                                                        if (SharedPreferencesStore.getInstance(context).getSelectedProfileId() == profileId &&
                                                            VpnController.status.value == VpnConnectionState.STARTED
                                                        ) {
                                                            VpnController.reloadSubnetPolicies()
                                                        }
                                                    } else {
                                                        store.removeOutboundAndCleanReferences(group.tag)
                                                        surgeStore.deleteGroupMetadata(group.tag, profileId)
                                                        persistAndMaybeReload(context, store, profileId)
                                                    }
                                                    refreshTick++
                                                }.onFailure { feedback = it.message }
                                            }
                                        },
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                }
                                GroupIconView(iconValue = metaIcon, groupType = group.type, size = 28.dp)
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = group.tag,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.primaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    GreenBadgePill(text = group.type.lowercase())
                                }
                                if (editMode && !group.isSubnetGroup && jsonIdx >= 0) {
                                    IconButton(
                                        enabled = jsonIdx > 0,
                                        onClick = {
                                            store.moveGroupOutbound(jsonIdx, jsonIdx - 1)
                                            scope.launch {
                                                runCatching {
                                                    persistAndMaybeReload(context, store, profileId)
                                                    refreshTick++
                                                }.onFailure { feedback = it.message }
                                            }
                                        },
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.ArrowUpward, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        enabled = jsonIdx < jsonGroups.lastIndex,
                                        onClick = {
                                            store.moveGroupOutbound(jsonIdx, jsonIdx + 1)
                                            scope.launch {
                                                runCatching {
                                                    persistAndMaybeReload(context, store, profileId)
                                                    refreshTick++
                                                }.onFailure { feedback = it.message }
                                            }
                                        },
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.ArrowDownward, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                    Spacer(modifier = Modifier.width(2.dp))
                                    ReorderHandle()
                                } else if (!editMode) {
                                    RowChevron()
                                }
                            }
                            if (idx < groups.lastIndex) CardDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PolicyGroupEditorModal(
    initialObject: JSONObject?,
    originalTag: String?,
    initialMetadata: GroupEditorMetadata,
    availableGroupTags: List<String>,
    availableProxyTags: List<String>,
    fallbackDirectTag: String = "direct",
    onDismiss: () -> Unit,
    onSwitchToSubnet: ((String) -> Unit)? = null,
    onSave: (JSONObject, GroupEditorMetadata, String?) -> Unit,
) {
    val colors = SurgeTheme.colors
    val isZh = remember { Locale.getDefault().language.lowercase().startsWith("zh") }
    var tag by remember(initialObject) { mutableStateOf(initialObject?.optString("tag", "") ?: "") }
    var groupType by remember(initialObject) { mutableStateOf(initialObject?.optString("type", "selector")?.lowercase() ?: "selector") }
    var meta by remember(initialMetadata) { mutableStateOf(initialMetadata) }
    var defaultOutbound by remember(initialObject) { mutableStateOf(initialObject?.optString("default", "") ?: "") }
    var url by remember(initialObject) { mutableStateOf(initialObject?.optString("url", "") ?: "") }
    var interval by remember(initialObject) { mutableStateOf(initialObject?.optString("interval", "") ?: "") }
    var toleranceText by remember(initialObject) { mutableStateOf((initialObject?.optInt("tolerance", 50) ?: 50).toString()) }
    var idleTimeout by remember(initialObject) { mutableStateOf(initialObject?.optString("idle_timeout", "") ?: "") }
    var interruptConnections by remember(initialObject) {
        mutableStateOf(initialObject?.optBoolean("interrupt_exist_connections", false) ?: false)
    }

    var showTypePicker by remember { mutableStateOf(false) }
    var showGroupPicker by remember { mutableStateOf(false) }
    var showProxyPicker by remember { mutableStateOf(false) }
    var showDefaultPicker by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val candidateDefaultOutbounds = remember(meta, availableProxyTags, tag) {
        GroupOutboundFilterHelper.resolveOutbounds(
            metadata = meta,
            allProxyTags = availableProxyTags,
            currentGroupTag = tag.trim(),
        )
    }

    LaunchedEffect(candidateDefaultOutbounds) {
        if (candidateDefaultOutbounds.isNotEmpty() && defaultOutbound !in candidateDefaultOutbounds) {
            defaultOutbound = candidateDefaultOutbounds.first()
        } else if (candidateDefaultOutbounds.isEmpty() && defaultOutbound.isNotEmpty()) {
            defaultOutbound = ""
        }
    }

    BackHandler(enabled = true) { onDismiss() }

    if (showTypePicker) {
        val typeOptions = if (onSwitchToSubnet != null) listOf("selector", "urltest", "subnet") else listOf("selector", "urltest")
        SingleChoiceListScreen(
            title = l10n("Group Type", "策略组类型"),
            backLabel = l10n("Group", "策略组"),
            options = typeOptions,
            labelTransform = {
                when (it) {
                    "selector" -> if (isZh) "手动选择 (selector)" else "Manual Select (selector)"
                    "urltest" -> if (isZh) "自动测速 (urltest)" else "Auto Test (urltest)"
                    else -> if (isZh) "子网策略组 (subnet)" else "Subnet Policy (subnet)"
                }
            },
            selected = groupType,
            onBack = { showTypePicker = false },
            onSelect = { chosen ->
                showTypePicker = false
                if (chosen == "subnet" && onSwitchToSubnet != null) {
                    onSwitchToSubnet(tag)
                } else {
                    groupType = chosen
                }
            },
        )
        return
    }
    if (showGroupPicker) {
        MultiChoiceListScreen(
            title = l10n("Policy Groups", "代理策略组"),
            backLabel = l10n("Group", "策略组"),
            options = availableGroupTags,
            selected = meta.selectedGroupTags,
            onBack = { showGroupPicker = false },
            onChange = { meta = meta.copy(selectedGroupTags = it) },
        )
        return
    }
    if (showProxyPicker) {
        MultiChoiceListScreen(
            title = l10n("Proxies", "代理源"),
            backLabel = l10n("Group", "策略组"),
            options = availableProxyTags,
            selected = meta.selectedProxyTags,
            onBack = { showProxyPicker = false },
            onChange = { meta = meta.copy(selectedProxyTags = it) },
        )
        return
    }
    if (showDefaultPicker) {
        SingleChoiceListScreen(
            title = l10n("Default Outbound", "默认出站"),
            backLabel = l10n("Group", "策略组"),
            options = candidateDefaultOutbounds.ifEmpty { listOf(fallbackDirectTag) },
            selected = defaultOutbound.ifEmpty { candidateDefaultOutbounds.firstOrNull() ?: fallbackDirectTag },
            onBack = { showDefaultPicker = false },
            onSelect = { defaultOutbound = it; showDefaultPicker = false },
        )
        return
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Policy Group", "策略组"),
                leftText = l10n("Close", "关闭"),
                onLeftClick = onDismiss,
                actions = {
                    TextButton(onClick = {
                        val cleanTag = tag.trim()
                        if (cleanTag.isEmpty()) {
                            errorMsg = l10n("Group name cannot be empty.", "策略组名称不能为空。")
                            return@TextButton
                        }
                        runCatching {
                            GroupOutboundFilterHelper.validateRegex(meta.includeRegex)
                            GroupOutboundFilterHelper.validateRegex(meta.excludeRegex)
                        }.onFailure {
                            errorMsg = l10n("Invalid regex: ", "正则表达式无效: ") + (it.message ?: "")
                            return@TextButton
                        }
                        val resolvedOutbounds = GroupOutboundFilterHelper.resolveOutbounds(
                            metadata = meta,
                            allProxyTags = availableProxyTags,
                            currentGroupTag = cleanTag,
                        ).ifEmpty { listOf(fallbackDirectTag) }
                        val built = ConfigJSONHelper.buildGroupObject(
                            base = initialObject,
                            tag = cleanTag,
                            type = groupType,
                            outbounds = resolvedOutbounds,
                            defaultOutbound = defaultOutbound,
                            url = url,
                            interval = interval,
                            tolerance = toleranceText.toIntOrNull() ?: 50,
                            idleTimeout = idleTimeout,
                            interruptExistConnections = interruptConnections,
                        )
                        onSave(built, meta.copy(tolerance = toleranceText.toIntOrNull() ?: 50), originalTag)
                    }) {
                        Text(l10n("Save", "存储"), color = colors.accentBlue, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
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
            if (!errorMsg.isNullOrEmpty()) {
                item { Text(errorMsg!!, color = colors.red, fontSize = 12.sp) }
            }
            item {
                GroupedCard {
                    FormTextFieldRow(
                        label = l10n("Name", "名称"),
                        value = tag,
                        onValueChange = { tag = it },
                        placeholder = l10n("Required", "必填"),
                    )
                    CardDivider()
                    FormTextFieldRow(
                        label = l10n("Icon", "图标"),
                        value = meta.icon,
                        onValueChange = { meta = meta.copy(icon = it) },
                        placeholder = "Emoji / URL",
                    )
                    CardDivider()
                    FormValueRow(
                        label = l10n("Type", "类型"),
                        value = if (groupType == "selector") l10n("Manual Select", "手动选择") else l10n("Auto Test", "自动测速"),
                        onClick = { showTypePicker = true },
                    )
                }
            }
            item {
                SectionHeader(l10n("Filter", "过滤信息"))
                GroupedCard {
                    FormTextFieldRow(
                        label = l10n("Include", "包括"),
                        value = meta.includeRegex,
                        onValueChange = { meta = meta.copy(includeRegex = it) },
                        placeholder = l10n("Regex", "正则表达式"),
                        monospace = true,
                    )
                    CardDivider()
                    FormTextFieldRow(
                        label = l10n("Exclude", "排除"),
                        value = meta.excludeRegex,
                        onValueChange = { meta = meta.copy(excludeRegex = it) },
                        placeholder = l10n("Regex", "正则表达式"),
                        monospace = true,
                    )
                }
                SectionFooter(
                    l10n(
                        "Filters use regular expressions.\nExample:\nSingapore|SG\nExpire|Website",
                        "过滤信息为正则表达式\n例如：\n新加坡|狮城\n到期|官网",
                    ),
                )
            }
            item {
                GroupedCard {
                    SettingSwitchRow(
                        title = l10n("Use All Proxies", "使用所有代理源"),
                        checked = meta.useAllProxies,
                        onCheckedChange = { meta = meta.copy(useAllProxies = it) },
                    )
                    CardDivider()
                    FormValueRow(
                        label = l10n("Policy Groups", "代理策略组"),
                        value = meta.selectedGroupTags.size.toString(),
                        onClick = { showGroupPicker = true },
                    )
                    CardDivider()
                    FormValueRow(
                        label = l10n("Proxies", "代理源"),
                        value = if (meta.useAllProxies) l10n("All", "全部") else meta.selectedProxyTags.size.toString(),
                        onClick = { showProxyPicker = true },
                    )
                }
            }
            item {
                SectionHeader(l10n("Group Options", "策略参数"))
                GroupedCard {
                    if (groupType == "urltest") {
                        FormTextFieldRow(
                            label = "URL",
                            value = url,
                            onValueChange = { url = it },
                            placeholder = "https://www.gstatic.com/generate_204",
                            monospace = true,
                        )
                        CardDivider()
                        FormTextFieldRow(
                            label = l10n("Interval", "测速间隔"),
                            value = interval,
                            onValueChange = { interval = it },
                            placeholder = "3m",
                        )
                        CardDivider()
                        FormTextFieldRow(
                            label = l10n("Tolerance (ms)", "容差 (ms)"),
                            value = toleranceText,
                            onValueChange = { toleranceText = it.filter(Char::isDigit) },
                            placeholder = "50",
                            keyboardType = KeyboardType.Number,
                        )
                        CardDivider()
                        FormTextFieldRow(
                            label = l10n("Idle Timeout", "空闲超时"),
                            value = idleTimeout,
                            onValueChange = { idleTimeout = it },
                            placeholder = "30m",
                        )
                        CardDivider()
                    } else {
                        val effectiveDefault = defaultOutbound.ifEmpty { candidateDefaultOutbounds.firstOrNull().orEmpty() }
                        FormValueRow(
                            label = l10n("Default Outbound", "默认出站"),
                            value = effectiveDefault.ifEmpty { l10n("None", "未选择") },
                            onClick = { showDefaultPicker = true },
                        )
                        CardDivider()
                    }
                    SettingSwitchRow(
                        title = l10n("Interrupt Exist Connections", "切换时中断已有连接"),
                        checked = interruptConnections,
                        onCheckedChange = { interruptConnections = it },
                    )
                }
            }
        }
    }
}

// =========================================================================
// 3. Route Rules List + Reorder + Multi-Condition Modal + Dual RuleSet Picker + Policy Picker
// =========================================================================

@Composable
fun VisualRulesScreen(
    profileId: Long,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(profileId) {
        ConfigEditorStore(context, profileId).also { runCatching { it.loadBlocking() } }
    }
    val surgeStore = remember { SurgeStyleStore.getInstance(context) }
    val subnetStore = remember { SubnetPolicyStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors

    var refreshTick by remember(profileId) { mutableStateOf(0) }
    var editMode by remember { mutableStateOf(false) }
    var editingRuleIdx by remember { mutableStateOf<Int?>(null) } // -1 for new
    var showFinalPicker by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(profileId) {
        if (!store.isLoaded) {
            runCatching {
                store.load()
                refreshTick++
            }.onFailure { feedback = it.message }
        }
    }

    val rawJSON = remember(refreshTick, profileId) { store.formattedJSON() }
    val rules = remember(rawJSON, refreshTick, profileId) { ConfigJSONHelper.routeRules(rawJSON) }
    val rawRules = remember(rawJSON, refreshTick, profileId) { store.routeRules }
    val availableRuleSets = remember(rawJSON, refreshTick, profileId) { ConfigJSONHelper.ruleSets(rawJSON).map { it.tag } }
    val availableGroups = remember(rawJSON, refreshTick, profileId) {
        ConfigJSONHelper.groups(rawJSON, profileId, subnetStore).map { it.tag }
    }
    val groupMetaMap = remember(refreshTick, profileId) { surgeStore.groupMetadata(profileId) }
    val routeFinal = remember(rawJSON, refreshTick, profileId) { store.routeFinal }

    if (showFinalPicker) {
        BackHandler { showFinalPicker = false }
        PolicyOutboundPickerScreen(
            title = "FINAL",
            backLabel = l10n("Rules", "规则"),
            selectedOutbound = store.displayPolicyName(routeFinal),
            groupTags = availableGroups,
            groupIcons = groupMetaMap.mapValues { it.value.icon },
            onBack = { showFinalPicker = false },
            onSelect = { choice ->
                val resolved = store.resolveOutboundTag(choice)
                store.routeFinal = resolved
                scope.launch {
                    runCatching {
                        persistAndMaybeReload(context, store, profileId)
                        refreshTick++
                        showFinalPicker = false
                    }.onFailure { feedback = it.message }
                }
            },
        )
        return
    }

    editingRuleIdx?.let { idx ->
        BackHandler { editingRuleIdx = null }
        val isNew = idx < 0
        val baseObj = if (isNew) JSONObject() else rawRules.getOrNull(idx) ?: JSONObject()
        val initialOut = if (isNew) "DIRECT" else store.displayPolicyName(
            baseObj.optString("outbound", "").ifEmpty { baseObj.optString("action", "") },
        )
        RouteRuleEditorModal(
            baseObject = baseObj,
            initialOutboundDisplay = initialOut,
            availableRuleSets = availableRuleSets,
            groupTags = availableGroups,
            groupIcons = groupMetaMap.mapValues { it.value.icon },
            onDismiss = { editingRuleIdx = null },
            onSave = { conditions, outboundChoice, removedKeys ->
                val resolvedOut = store.resolveOutboundTag(outboundChoice)
                val built = ConfigJSONHelper.buildRuleObject(
                    base = baseObj,
                    conditions = conditions,
                    outboundTag = resolvedOut,
                    removedKeys = removedKeys,
                )
                val next = store.routeRules.toMutableList()
                if (isNew) next.add(0, built) else if (idx in next.indices) next[idx] = built
                store.routeRules = next
                scope.launch {
                    runCatching {
                        persistAndMaybeReload(context, store, profileId)
                        refreshTick++
                        editingRuleIdx = null
                        feedback = null
                    }.onFailure { feedback = it.message }
                }
            },
        )
        return
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Rules", "规则"),
                backLabel = l10n("Visual Editor", "可视化编辑"),
                onBack = onBack,
                actions = {
                    if (rules.isNotEmpty()) {
                        TextButton(onClick = { editMode = !editMode }) {
                            Text(
                                text = if (editMode) l10n("Done", "完成") else l10n("Edit", "编辑"),
                                color = colors.accentBlue,
                                fontSize = 15.sp,
                            )
                        }
                    }
                    IconButton(onClick = { editingRuleIdx = -1 }) {
                        Icon(Icons.Default.Add, contentDescription = l10n("Add Rule", "添加规则"), tint = colors.accentBlue)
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
            if (!feedback.isNullOrEmpty()) {
                item { Text(feedback!!, color = colors.red, fontSize = 12.sp) }
            }
            item {
                GroupedCard {
                    rules.forEachIndexed { idx, rule ->
                        val displayOut = store.displayPolicyName(rule.outbound)
                        val iconVal = groupMetaMap[displayOut]?.icon.orEmpty()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !editMode) { editingRuleIdx = idx }
                                .padding(horizontal = 16.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (editMode) {
                                CircleMinusButton(
                                    onClick = {
                                        store.removeRouteRuleAt(idx)
                                        scope.launch {
                                            runCatching {
                                                persistAndMaybeReload(context, store, profileId)
                                                refreshTick++
                                            }.onFailure { feedback = it.message }
                                        }
                                    },
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = rule.summaryTitle,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.primaryText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                GreenBadgePill(text = rule.badgeText)
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            if (iconVal.isNotEmpty()) {
                                GroupIconView(iconValue = iconVal, groupType = "selector", size = 20.dp)
                                Spacer(modifier = Modifier.width(4.dp))
                            }
                            Text(
                                text = displayOut,
                                fontSize = 14.sp,
                                color = colors.secondaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (editMode) {
                                IconButton(
                                    enabled = idx > 0,
                                    onClick = {
                                        store.moveRouteRule(idx, idx - 1)
                                        scope.launch {
                                            runCatching {
                                                persistAndMaybeReload(context, store, profileId)
                                                refreshTick++
                                            }.onFailure { feedback = it.message }
                                        }
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(Icons.Default.ArrowUpward, contentDescription = null, modifier = Modifier.size(15.dp))
                                }
                                IconButton(
                                    enabled = idx < rules.lastIndex,
                                    onClick = {
                                        store.moveRouteRule(idx, idx + 1)
                                        scope.launch {
                                            runCatching {
                                                persistAndMaybeReload(context, store, profileId)
                                                refreshTick++
                                            }.onFailure { feedback = it.message }
                                        }
                                    },
                                    modifier = Modifier.size(28.dp),
                                ) {
                                    Icon(Icons.Default.ArrowDownward, contentDescription = null, modifier = Modifier.size(15.dp))
                                }
                                ReorderHandle()
                            } else {
                                Spacer(modifier = Modifier.width(4.dp))
                                RowChevron()
                            }
                        }
                        CardDivider()
                    }
                    // Pinned bottom FINAL row matching iOS screenshot
                    val finalDisplay = store.displayPolicyName(routeFinal.ifEmpty { "DIRECT" })
                    val finalIcon = groupMetaMap[finalDisplay]?.icon.orEmpty()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showFinalPicker = true }
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GreenBadgePill(text = "FINAL")
                        Spacer(modifier = Modifier.weight(1f))
                        if (finalIcon.isNotEmpty()) {
                            GroupIconView(iconValue = finalIcon, groupType = "selector", size = 20.dp)
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text(
                            text = finalDisplay,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.secondaryText,
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        RowChevron()
                    }
                }
            }
        }
    }
}

@Composable
private fun RouteRuleEditorModal(
    baseObject: JSONObject,
    initialOutboundDisplay: String,
    availableRuleSets: List<String>,
    groupTags: List<String>,
    groupIcons: Map<String, String>,
    onDismiss: () -> Unit,
    onSave: (List<RouteRuleConditionDraft>, String, Set<String>) -> Unit,
) {
    val colors = SurgeTheme.colors
    val initialConditions = remember(baseObject) {
        ConfigJSONHelper.extractRuleConditions(baseObject).ifEmpty {
            listOf(RouteRuleConditionDraft(key = "rule_set", values = emptyList()))
        }
    }
    var conditions by remember(baseObject) { mutableStateOf(initialConditions) }
    var removedKeys by remember(baseObject) { mutableStateOf(setOf<String>()) }
    var outboundChoice by remember(baseObject) { mutableStateOf(initialOutboundDisplay.ifEmpty { "DIRECT" }) }

    var activeKeyPickerIdx by remember { mutableStateOf<Int?>(null) }
    var activeValuesEditorIdx by remember { mutableStateOf<Int?>(null) }
    var showPolicyPicker by remember { mutableStateOf(false) }

    BackHandler(enabled = true) { onDismiss() }

    activeKeyPickerIdx?.let { idx ->
        val cond = conditions[idx]
        SingleChoiceListScreen(
            title = l10n("Rule Type", "规则类型"),
            backLabel = l10n("Edit Rule", "编辑规则"),
            options = RouteRuleConditionCatalog.supportedKeys,
            selected = cond.key,
            onBack = { activeKeyPickerIdx = null },
            onSelect = { newKey ->
                if (newKey != cond.key) {
                    removedKeys = removedKeys + cond.key
                }
                val updated = conditions.toMutableList()
                updated[idx] = cond.copy(key = newKey, values = emptyList(), boolValue = true)
                conditions = updated
                activeKeyPickerIdx = null
            },
        )
        return
    }

    activeValuesEditorIdx?.let { idx ->
        val cond = conditions[idx]
        if (cond.key == "rule_set") {
            RuleSetDualPickerScreen(
                included = cond.values,
                availableAll = availableRuleSets,
                onBack = { activeValuesEditorIdx = null },
                onChange = { next ->
                    val updated = conditions.toMutableList()
                    updated[idx] = cond.copy(values = next)
                    conditions = updated
                },
            )
        } else {
            ConditionValuesEditorScreen(
                conditionKey = cond.key,
                values = cond.values,
                onBack = { activeValuesEditorIdx = null },
                onChange = { next ->
                    val updated = conditions.toMutableList()
                    updated[idx] = cond.copy(values = next)
                    conditions = updated
                },
            )
        }
        return
    }

    if (showPolicyPicker) {
        PolicyOutboundPickerScreen(
            title = l10n("Policy", "策略"),
            backLabel = l10n("Edit Rule", "编辑规则"),
            selectedOutbound = outboundChoice,
            groupTags = groupTags,
            groupIcons = groupIcons,
            onBack = { showPolicyPicker = false },
            onSelect = { outboundChoice = it; showPolicyPicker = false },
        )
        return
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Edit Rule", "编辑规则"),
                leftText = l10n("Close", "关闭"),
                onLeftClick = onDismiss,
                actions = {
                    TextButton(onClick = {
                        val originalExtracted = ConfigJSONHelper.extractRuleConditions(baseObject).map { it.key }.toSet()
                        val remaining = conditions.map { it.key }.toSet()
                        val allRemoved = removedKeys + (originalExtracted - remaining)
                        onSave(conditions, outboundChoice, allRemoved)
                    }) {
                        Text(l10n("Save", "存储"), color = colors.accentBlue, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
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
            itemsIndexed(conditions, key = { _, c -> c.id }) { idx, cond ->
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${l10n("Type", "类型")} ${idx + 1}",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.secondaryText,
                        )
                        if (conditions.size > 1) {
                            CircleMinusButton(
                                onClick = {
                                    removedKeys = removedKeys + cond.key
                                    conditions = conditions.filterIndexed { i, _ -> i != idx }
                                },
                            )
                        }
                    }
                    GroupedCard {
                        FormValueRow(
                            label = l10n("Type", "类型"),
                            value = cond.key,
                            onClick = { activeKeyPickerIdx = idx },
                        )
                        CardDivider()
                        if (cond.key in RouteRuleConditionCatalog.booleanKeys) {
                            SettingSwitchRow(
                                title = l10n("Rule Value", "规则内容"),
                                checked = cond.boolValue,
                                onCheckedChange = { b ->
                                    val updated = conditions.toMutableList()
                                    updated[idx] = cond.copy(boolValue = b, values = listOf(b.toString()))
                                    conditions = updated
                                },
                            )
                        } else {
                            FormValueRow(
                                label = l10n("Rule Content", "规则内容"),
                                value = cond.values.size.toString(),
                                onClick = { activeValuesEditorIdx = idx },
                            )
                        }
                    }
                }
            }
            item {
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("Add Rule Type", "添加规则类型"),
                        titleColor = colors.accentBlue,
                        onClick = {
                            val unused = RouteRuleConditionCatalog.supportedKeys.firstOrNull { k -> conditions.none { it.key == k } } ?: "domain_suffix"
                            conditions = conditions + RouteRuleConditionDraft(key = unused, values = emptyList())
                        },
                    )
                }
            }
            item {
                SectionHeader(l10n("Rule Policy", "规则策略"))
                GroupedCard {
                    FormValueRow(
                        label = l10n("Policy", "策略"),
                        value = outboundChoice,
                        leadingContent = groupIcons[outboundChoice]?.takeIf { it.isNotEmpty() }?.let { iconVal ->
                            { GroupIconView(iconValue = iconVal, groupType = "selector", size = 20.dp) }
                        },
                        onClick = { showPolicyPicker = true },
                    )
                }
            }
        }
    }
}

@Composable
private fun RuleSetDualPickerScreen(
    included: List<String>,
    availableAll: List<String>,
    onBack: () -> Unit,
    onChange: (List<String>) -> Unit,
) {
    val colors = SurgeTheme.colors
    val available = availableAll.filter { it !in included }

    BackHandler(enabled = true) { onBack() }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Rule Content", "规则内容"),
                backLabel = l10n("Edit Rule", "编辑规则"),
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
                SectionHeader(l10n("Included Rule Sets", "包括的规则集"))
                GroupedCard {
                    if (included.isEmpty()) {
                        Text(
                            text = l10n("None selected", "暂未选择规则集"),
                            fontSize = 14.sp,
                            color = colors.tertiaryText,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        included.forEachIndexed { idx, tag ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircleMinusButton(onClick = { onChange(included.filterNot { it == tag }) })
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(tag, fontSize = 15.sp, color = colors.primaryText, modifier = Modifier.weight(1f))
                                if (idx > 0) {
                                    IconButton(
                                        onClick = {
                                            val list = included.toMutableList()
                                            val item = list.removeAt(idx)
                                            list.add(idx - 1, item)
                                            onChange(list)
                                        },
                                        modifier = Modifier.size(28.dp),
                                    ) {
                                        Icon(Icons.Default.ArrowUpward, contentDescription = null, modifier = Modifier.size(15.dp))
                                    }
                                }
                                ReorderHandle()
                            }
                            if (idx < included.lastIndex) CardDivider()
                        }
                    }
                }
            }
            item {
                SectionHeader(l10n("Available Rule Sets", "可用的规则集"))
                GroupedCard {
                    if (available.isEmpty()) {
                        Text(
                            text = l10n("All rule sets included", "全部规则集已添加"),
                            fontSize = 14.sp,
                            color = colors.tertiaryText,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        available.forEachIndexed { idx, tag ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onChange(included + tag) }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CirclePlusButton(onClick = { onChange(included + tag) })
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(tag, fontSize = 15.sp, color = colors.primaryText, modifier = Modifier.weight(1f))
                                ReorderHandle()
                            }
                            if (idx < available.lastIndex) CardDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConditionValuesEditorScreen(
    conditionKey: String,
    values: List<String>,
    onBack: () -> Unit,
    onChange: (List<String>) -> Unit,
) {
    val colors = SurgeTheme.colors
    var input by remember { mutableStateOf("") }

    fun commitPendingAndBack() {
        val trimmed = input.trim()
        if (trimmed.isNotEmpty() && trimmed !in values) {
            onChange(values + trimmed)
            input = ""
        }
        onBack()
    }

    BackHandler(enabled = true) { commitPendingAndBack() }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = conditionKey,
                backLabel = l10n("Edit Rule", "编辑规则"),
                onBack = { commitPendingAndBack() },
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
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            if (input.isEmpty()) {
                                Text(
                                    text = l10n("Add value", "添加匹配值"),
                                    fontSize = 15.sp,
                                    color = colors.tertiaryText,
                                )
                            }
                            BasicTextField(
                                value = input,
                                onValueChange = { input = it },
                                singleLine = true,
                                textStyle = TextStyle(
                                    fontSize = 15.sp,
                                    color = colors.primaryText,
                                ),
                                cursorBrush = SolidColor(colors.accentBlue),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        val canAdd = input.isNotBlank()
                        Text(
                            text = l10n("Add", "添加"),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (canAdd) colors.accentBlue else colors.tertiaryText,
                            modifier = Modifier.clickable(enabled = canAdd) {
                                val trimmed = input.trim()
                                if (trimmed.isNotEmpty() && trimmed !in values) {
                                    onChange(values + trimmed)
                                    input = ""
                                }
                            },
                        )
                    }
                }
            }
            item {
                GroupedCard {
                    if (values.isEmpty()) {
                        Text(l10n("No values", "暂无内容"), fontSize = 14.sp, color = colors.tertiaryText, modifier = Modifier.padding(16.dp))
                    } else {
                        values.forEachIndexed { idx, v ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircleMinusButton(onClick = { onChange(values.filterIndexed { i, _ -> i != idx }) })
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(v, fontSize = 15.sp, color = colors.primaryText, modifier = Modifier.weight(1f))
                            }
                            if (idx < values.lastIndex) CardDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PolicyOutboundPickerScreen(
    title: String,
    backLabel: String,
    selectedOutbound: String,
    groupTags: List<String>,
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
                SectionHeader(l10n("Built-in", "内置"))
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
            item {
                SectionHeader(l10n("Policy Groups", "代理策略组"))
                GroupedCard {
                    groupTags.forEachIndexed { idx, tag ->
                        val iconVal = groupIcons[tag].orEmpty()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(tag) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (iconVal.isNotEmpty()) {
                                GroupIconView(iconValue = iconVal, groupType = "selector", size = 24.dp)
                                Spacer(modifier = Modifier.width(10.dp))
                            }
                            Text(tag, fontSize = 15.sp, color = colors.primaryText, modifier = Modifier.weight(1f))
                            if (selectedOutbound == tag) {
                                Icon(Icons.Default.Check, contentDescription = null, tint = colors.accentBlue, modifier = Modifier.size(18.dp))
                            }
                        }
                        if (idx < groupTags.lastIndex) CardDivider()
                    }
                }
            }
        }
    }
}

// =========================================================================
// 4. Rule Sets List + Editor Modal
// =========================================================================

@Composable
fun VisualRuleSetsScreen(
    profileId: Long,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(profileId) {
        ConfigEditorStore(context, profileId).also { runCatching { it.loadBlocking() } }
    }
    val surgeStore = remember { SurgeStyleStore.getInstance(context) }
    val subnetStore = remember { SubnetPolicyStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors

    var refreshTick by remember(profileId) { mutableStateOf(0) }
    var editMode by remember { mutableStateOf(false) }
    var editingItem by remember { mutableStateOf<Pair<Boolean, VisualRuleSetItem?>?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(profileId) {
        if (!store.isLoaded) {
            runCatching {
                store.load()
                refreshTick++
            }.onFailure { feedback = it.message }
        }
    }

    val rawJSON = remember(refreshTick, profileId) { store.formattedJSON() }
    val ruleSets = remember(rawJSON, refreshTick, profileId) { ConfigJSONHelper.ruleSets(rawJSON) }
    val groupTags = remember(rawJSON, refreshTick, profileId) { ConfigJSONHelper.groups(rawJSON, profileId, subnetStore).map { it.tag } }
    val groupIcons = remember(refreshTick, profileId) { surgeStore.groupMetadata(profileId).mapValues { it.value.icon } }

    editingItem?.let { (isNew, target) ->
        BackHandler { editingItem = null }
        RuleSetEditorModal(
            initialItem = if (isNew) null else target,
            groupTags = groupTags,
            groupIcons = groupIcons,
            onDismiss = { editingItem = null },
            onSave = { item, origTag ->
                scope.launch {
                    runCatching {
                        store.upsertRuleSet(item, origTag)
                        persistAndMaybeReload(context, store, profileId)
                        refreshTick++
                        editingItem = null
                        feedback = null
                    }.onFailure { feedback = it.message }
                }
            },
        )
        return
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Rule Sets", "规则源"),
                backLabel = l10n("Visual Editor", "可视化编辑"),
                onBack = onBack,
                actions = {
                    if (ruleSets.isNotEmpty()) {
                        TextButton(onClick = { editMode = !editMode }) {
                            Text(
                                text = if (editMode) l10n("Done", "完成") else l10n("Edit", "编辑"),
                                color = colors.accentBlue,
                                fontSize = 15.sp,
                            )
                        }
                    }
                    IconButton(onClick = { editingItem = true to null }) {
                        Icon(Icons.Default.Add, contentDescription = l10n("Add Rule Set", "添加规则源"), tint = colors.accentBlue)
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
            if (!feedback.isNullOrEmpty()) {
                item { Text(feedback!!, color = colors.red, fontSize = 12.sp) }
            }
            if (ruleSets.isEmpty()) {
                item {
                    EmptyPlaceholderBox(
                        icon = Icons.Default.Link,
                        title = l10n("No Rule Sets", "暂无规则源"),
                        subtitle = l10n("Tap + to add a remote or local rule set.", "点击右上角 + 添加远程或本地规则源。"),
                    )
                }
            } else {
                item {
                    GroupedCard {
                        ruleSets.forEachIndexed { idx, rs ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !editMode) { editingItem = false to rs }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (editMode) {
                                    CircleMinusButton(
                                        onClick = {
                                            store.removeRuleSet(rs.tag)
                                            scope.launch {
                                                runCatching {
                                                    persistAndMaybeReload(context, store, profileId)
                                                    refreshTick++
                                                }.onFailure { feedback = it.message }
                                            }
                                        },
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = rs.tag,
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.primaryText,
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    GreenBadgePill(text = rs.type.uppercase())
                                }
                                if (editMode) {
                                    ReorderHandle()
                                } else {
                                    RowChevron()
                                }
                            }
                            if (idx < ruleSets.lastIndex) CardDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RuleSetEditorModal(
    initialItem: VisualRuleSetItem?,
    groupTags: List<String>,
    groupIcons: Map<String, String>,
    onDismiss: () -> Unit,
    onSave: (VisualRuleSetItem, String?) -> Unit,
) {
    val colors = SurgeTheme.colors
    var tag by remember(initialItem) { mutableStateOf(initialItem?.tag ?: "") }
    var type by remember(initialItem) { mutableStateOf(initialItem?.type ?: "remote") }
    var format by remember(initialItem) { mutableStateOf(initialItem?.format ?: "binary") }
    var pathOrUrl by remember(initialItem) { mutableStateOf(initialItem?.pathOrURL ?: "") }
    var downloadDetour by remember(initialItem) { mutableStateOf(initialItem?.downloadDetour ?: "") }
    var updateInterval by remember(initialItem) { mutableStateOf(initialItem?.updateInterval.orEmpty().ifEmpty { "1d" }) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var showTypePicker by remember { mutableStateOf(false) }
    var showFormatPicker by remember { mutableStateOf(false) }
    var showDetourPicker by remember { mutableStateOf(false) }
    val isZh = remember { Locale.getDefault().language.lowercase().startsWith("zh") }

    BackHandler(enabled = true) { onDismiss() }

    if (showTypePicker) {
        SingleChoiceListScreen(
            title = l10n("Type", "类型"),
            backLabel = l10n("Rule Set", "规则源"),
            options = listOf("remote", "local"),
            labelTransform = { if (it == "remote") (if (isZh) "远程 (remote)" else "Remote") else (if (isZh) "本地 (local)" else "Local") },
            selected = type,
            onBack = { showTypePicker = false },
            onSelect = { type = it; showTypePicker = false },
        )
        return
    }
    if (showFormatPicker) {
        SingleChoiceListScreen(
            title = l10n("Format", "格式"),
            backLabel = l10n("Rule Set", "规则源"),
            options = listOf("source", "binary"),
            labelTransform = { if (it == "source") (if (isZh) "源文件 (source)" else "Source File (source)") else (if (isZh) "二进制 (binary)" else "Binary (binary)") },
            selected = format,
            onBack = { showFormatPicker = false },
            onSelect = { format = it; showFormatPicker = false },
        )
        return
    }
    if (showDetourPicker) {
        PolicyOutboundPickerScreen(
            title = l10n("Download Detour", "下载策略"),
            backLabel = l10n("Rule Set", "规则源"),
            selectedOutbound = when (downloadDetour.trim().lowercase()) {
                "", "direct" -> "DIRECT"
                "block", "reject" -> "REJECT"
                else -> downloadDetour
            },
            groupTags = groupTags,
            groupIcons = groupIcons,
            onBack = { showDetourPicker = false },
            onSelect = {
                downloadDetour = when (it.trim().uppercase()) {
                    "DIRECT" -> "direct"
                    "REJECT" -> "block"
                    else -> it
                }
                showDetourPicker = false
            },
        )
        return
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Rule Set", "规则源"),
                leftText = l10n("Close", "关闭"),
                onLeftClick = onDismiss,
                actions = {
                    TextButton(onClick = {
                        if (tag.isBlank() || pathOrUrl.isBlank()) {
                            errorMsg = l10n("Name and URL/path are required.", "名称和 URL / 路径不能为空。")
                            return@TextButton
                        }
                        onSave(
                            VisualRuleSetItem(
                                tag = tag.trim(),
                                type = type,
                                format = format,
                                pathOrURL = pathOrUrl.trim(),
                                downloadDetour = if (type == "remote") downloadDetour.trim() else "",
                                updateInterval = if (type == "remote") updateInterval.trim() else "",
                                rawObject = initialItem?.rawObject ?: JSONObject(),
                            ),
                            initialItem?.tag,
                        )
                    }) {
                        Text(l10n("Save", "存储"), color = colors.accentBlue, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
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
            if (!errorMsg.isNullOrEmpty()) {
                item { Text(errorMsg!!, color = colors.red, fontSize = 12.sp) }
            }
            item {
                GroupedCard {
                    FormTextFieldRow(
                        label = l10n("Name", "名称"),
                        value = tag,
                        onValueChange = { tag = it },
                        placeholder = l10n("Required", "必填"),
                    )
                    CardDivider()
                    FormValueRow(
                        label = l10n("Type", "类型"),
                        value = if (type == "remote") l10n("Remote", "远程") else l10n("Local", "本地"),
                        onClick = { showTypePicker = true },
                    )
                    CardDivider()
                    FormValueRow(
                        label = l10n("Format", "格式"),
                        value = if (format == "source") l10n("Source File", "源文件") else l10n("Binary", "二进制"),
                        onClick = { showFormatPicker = true },
                    )
                }
            }
            item {
                GroupedCard {
                    FormTextFieldRow(
                        label = if (type == "remote") "URL" else l10n("Path", "路径"),
                        value = pathOrUrl,
                        onValueChange = { pathOrUrl = it },
                        placeholder = if (type == "remote") "https://..." else "/path/to/rule.srs",
                        monospace = true,
                    )
                    if (type == "remote") {
                        CardDivider()
                        FormValueRow(
                            label = l10n("Download Detour", "下载策略"),
                            value = downloadDetour.ifEmpty { l10n("Default", "默认") },
                            onClick = { showDetourPicker = true },
                        )
                        CardDivider()
                        FormTextFieldRow(
                            label = l10n("Update Interval", "更新间隔"),
                            value = updateInterval,
                            onValueChange = { updateInterval = it },
                            placeholder = "1d",
                        )
                    }
                }
                SectionFooter(
                    l10n(
                        "Remote rule sets are cached and updated automatically according to update_interval.",
                        "远程规则源将在启动时按更新间隔自动拉取并缓存；切换为本地后将自动清理 URL/下载策略/更新间隔字段。",
                    ),
                )
            }
        }
    }
}

// =========================================================================
// Shared Picker Helpers
// =========================================================================

@Composable
private fun SingleChoiceListScreen(
    title: String,
    backLabel: String,
    options: List<String>,
    selected: String,
    labelTransform: (String) -> String = { it },
    onBack: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val colors = SurgeTheme.colors
    BackHandler(enabled = true) { onBack() }
    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(title = title, backLabel = backLabel, onBack = onBack)
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
        ) {
            item {
                GroupedCard {
                    options.forEachIndexed { idx, opt ->
                        SettingCheckRow(
                            title = labelTransform(opt),
                            checked = opt == selected,
                            onClick = { onSelect(opt) },
                        )
                        if (idx < options.lastIndex) CardDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun MultiChoiceListScreen(
    title: String,
    backLabel: String,
    options: List<String>,
    selected: List<String>,
    onBack: () -> Unit,
    onChange: (List<String>) -> Unit,
) {
    val colors = SurgeTheme.colors
    BackHandler(enabled = true) { onBack() }
    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(title = title, backLabel = backLabel, onBack = onBack)
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
        ) {
            item {
                GroupedCard {
                    if (options.isEmpty()) {
                        Text(l10n("No options available", "暂无可选项"), fontSize = 14.sp, color = colors.tertiaryText, modifier = Modifier.padding(16.dp))
                    } else {
                        options.forEachIndexed { idx, opt ->
                            val isChecked = opt in selected
                            SettingCheckRow(
                                title = opt,
                                checked = isChecked,
                                onClick = {
                                    onChange(if (isChecked) selected - opt else selected + opt)
                                },
                            )
                            if (idx < options.lastIndex) CardDivider()
                        }
                    }
                }
            }
        }
    }
}
