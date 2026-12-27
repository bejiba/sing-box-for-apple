package com.zsheep.box.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Rule
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zsheep.box.core.ConfigEditorStore
import com.zsheep.box.core.NodeURIParser
import com.zsheep.box.data.db.ProfileEntity
import com.zsheep.box.data.db.ProfileRepository
import com.zsheep.box.data.db.ProfileType
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.model.ConfigJSONHelper
import com.zsheep.box.model.GroupEditorMetadata
import com.zsheep.box.model.GroupOutboundFilterHelper
import com.zsheep.box.model.RouteRuleConditionCatalog
import com.zsheep.box.model.RouteRuleConditionDraft
import com.zsheep.box.model.SurgeStyleStore
import com.zsheep.box.model.VisualRuleSetItem
import com.zsheep.box.service.VpnConnectionState
import com.zsheep.box.service.VpnController
import com.zsheep.box.subnet.SubnetConfigPreprocessor
import com.zsheep.box.subnet.SubnetPolicyStore
import com.zsheep.box.ui.components.BadgePill
import com.zsheep.box.ui.components.CardDivider
import com.zsheep.box.ui.components.EmptyPlaceholderBox
import com.zsheep.box.ui.components.GroupedCard
import com.zsheep.box.ui.components.SectionHeader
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
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val DEFAULT_MINIMAL_CONFIG = """
{
  "log": {
    "level": "error"
  },
  "dns": {
    "servers": [
      { "tag": "remote", "address": "https://dns.google/dns-query" },
      { "tag": "local", "address": "223.5.5.5", "detour": "direct" }
    ]
  },
  "inbounds": [
    {
      "type": "tun",
      "tag": "tun-in",
      "interface_name": "tun0",
      "address": ["172.19.0.1/30"],
      "auto_route": true,
      "strict_route": true
    }
  ],
  "outbounds": [
    { "type": "selector", "tag": "proxy", "outbounds": ["direct"] },
    { "type": "direct", "tag": "direct" },
    { "type": "block", "tag": "block" }
  ],
  "route": {
    "auto_detect_interface": true,
    "final": "proxy"
  }
}
""".trimIndent()

@Composable
fun ProfilesScreen(
    runtime: DashboardRuntimeHolder,
    onBack: () -> Unit,
    onOpenNewProfile: () -> Unit,
    onOpenEditProfile: (Long) -> Unit,
) {
    val context = LocalContext.current
    val repo = remember { ProfileRepository(context) }
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val subnetStore = remember { SubnetPolicyStore.getInstance(context) }
    val surgeStore = remember { SurgeStyleStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors

    val profiles by repo.observeProfiles().collectAsState(initial = emptyList())
    val selectedId by prefs.selectedProfileIdFlow.collectAsState()
    var editOrderMode by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Profiles", "配置管理"),
                onBack = onBack,
                actions = {
                    if (profiles.size > 1) {
                        TextButton(onClick = { editOrderMode = !editOrderMode }) {
                            Text(
                                text = if (editOrderMode) l10n("Done", "完成") else l10n("Reorder", "排序"),
                                color = colors.accentBlue,
                            )
                        }
                    }
                    IconButton(onClick = onOpenNewProfile) {
                        Icon(Icons.Default.Add, contentDescription = l10n("Add", "添加"), tint = colors.accentBlue)
                    }
                },
            )
        },
    ) { padding ->
        if (profiles.isEmpty()) {
            EmptyPlaceholderBox(
                icon = Icons.Default.Description,
                title = l10n("No Profiles", "暂无配置文件"),
                subtitle = l10n("Tap + to create, import JSON, or subscribe to a remote URL.", "点击右上角 + 创建配置、导入 JSON 或添加远程订阅。"),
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
                itemsIndexed(profiles, key = { _, p -> p.id }) { idx, profile ->
                    val isSelected = profile.id == selectedId
                    GroupedCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (!editOrderMode) runtime.selectProfile(profile)
                                }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (editOrderMode) {
                                IconButton(
                                    enabled = idx > 0,
                                    onClick = {
                                        val mutable = profiles.toMutableList()
                                        val item = mutable.removeAt(idx)
                                        mutable.add(idx - 1, item)
                                        scope.launch { repo.updateOrder(mutable) }
                                    },
                                ) {
                                    Icon(Icons.Default.ArrowUpward, contentDescription = null)
                                }
                                IconButton(
                                    enabled = idx < profiles.lastIndex,
                                    onClick = {
                                        val mutable = profiles.toMutableList()
                                        val item = mutable.removeAt(idx)
                                        mutable.add(idx + 1, item)
                                        scope.launch { repo.updateOrder(mutable) }
                                    },
                                ) {
                                    Icon(Icons.Default.ArrowDownward, contentDescription = null)
                                }
                            } else if (isSelected) {
                                Icon(Icons.Default.Check, contentDescription = null, tint = colors.accentBlue, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(10.dp))
                            } else {
                                Spacer(modifier = Modifier.width(28.dp))
                            }

                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = profile.name,
                                        fontSize = 15.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = colors.primaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    BadgePill(
                                        text = if (profile.profileType == ProfileType.REMOTE) "REMOTE" else "LOCAL",
                                        backgroundColor = colors.tertiaryBackground,
                                        textColor = colors.secondaryText,
                                    )
                                }
                                val updated = profile.lastUpdated?.let {
                                    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(it))
                                } ?: "-"
                                Text(
                                    text = "${l10n("Updated", "更新")}: $updated",
                                    fontSize = 12.sp,
                                    color = colors.secondaryText,
                                )
                            }

                            IconButton(onClick = { onOpenEditProfile(profile.id) }) {
                                Icon(Icons.Default.Edit, contentDescription = null, tint = colors.accentBlue, modifier = Modifier.size(19.dp))
                            }
                            IconButton(onClick = {
                                scope.launch {
                                    subnetStore.deleteData(profile.id)
                                    surgeStore.deleteData(profile.id)
                                    repo.delete(profile)
                                    if (selectedId == profile.id) {
                                        val next = repo.list().firstOrNull()
                                        prefs.setSelectedProfileId(next?.id ?: -1L)
                                    }
                                }
                            }) {
                                Icon(Icons.Default.Delete, contentDescription = null, tint = colors.red, modifier = Modifier.size(19.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NewProfileScreen(
    runtime: DashboardRuntimeHolder,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val repo = remember { ProfileRepository(context) }
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val subnetStore = remember { SubnetPolicyStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors

    var sourceMode by remember { mutableStateOf(0) } // 0: Create New, 1: Import File/JSON, 2: Remote URL, 3: Node URI
    var name by remember { mutableStateOf("") }
    var remoteUrl by remember { mutableStateOf("") }
    var autoUpdate by remember { mutableStateOf(true) }
    var intervalStr by remember { mutableStateOf("60") }
    var rawJsonText by remember { mutableStateOf(DEFAULT_MINIMAL_CONFIG) }
    var nodeUriText by remember { mutableStateOf("") }
    var isWorking by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.onSuccess { text ->
                    if (!text.isNullOrBlank()) {
                        rawJsonText = text
                        if (name.isBlank()) name = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "Imported"
                    }
                }.onFailure { errorMsg = it.message }
            }
        }
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("New Profile", "新建配置"),
                onBack = onBack,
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
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val labels = listOf(
                    l10n("Blank", "空白"),
                    l10n("JSON", "JSON"),
                    l10n("URL", "订阅"),
                    l10n("Nodes", "节点链接"),
                )
                labels.forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = sourceMode == idx,
                        onClick = { sourceMode = idx },
                        shape = SegmentedButtonDefaults.itemShape(idx, labels.size),
                    ) {
                        Text(label, fontSize = 11.sp, maxLines = 1)
                    }
                }
            }

            GroupedCard(contentPadding = PaddingValues(14.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(l10n("Profile Name", "配置名称")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(modifier = Modifier.height(10.dp))

                when (sourceMode) {
                    1 -> {
                        OutlinedButton(
                            onClick = { filePicker.launch(arrayOf("application/json", "text/*")) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.FileOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(l10n("Pick JSON File", "选择本地 JSON 文件"))
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = rawJsonText,
                            onValueChange = { rawJsonText = it },
                            label = { Text("JSON") },
                            minLines = 6,
                            maxLines = 12,
                            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    2 -> {
                        OutlinedTextField(
                            value = remoteUrl,
                            onValueChange = { remoteUrl = it },
                            label = { Text(l10n("Subscription / Config URL", "远程订阅 / 配置 URL")) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        SettingSwitchRow(
                            title = l10n("Auto Update", "自动更新"),
                            checked = autoUpdate,
                            onCheckedChange = { autoUpdate = it },
                        )
                        if (autoUpdate) {
                            OutlinedTextField(
                                value = intervalStr,
                                onValueChange = { intervalStr = it.filter(Char::isDigit) },
                                label = { Text(l10n("Interval (minutes)", "更新间隔（分钟）")) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                    3 -> {
                        OutlinedTextField(
                            value = nodeUriText,
                            onValueChange = { nodeUriText = it },
                            label = { Text("ss:// / vmess:// / vless:// / trojan:// / hy2://") },
                            minLines = 5,
                            maxLines = 10,
                            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            if (!errorMsg.isNullOrEmpty()) {
                Text(text = errorMsg!!, color = colors.red, fontSize = 13.sp)
            }

            Button(
                enabled = !isWorking,
                onClick = {
                    isWorking = true
                    errorMsg = null
                    scope.launch {
                        runCatching {
                            val nextId = repo.nextId()
                            val cleanName = name.trim().ifEmpty { "Profile $nextId" }
                            val rawContent: String = when (sourceMode) {
                                0 -> DEFAULT_MINIMAL_CONFIG
                                1 -> rawJsonText
                                2 -> {
                                    val url = remoteUrl.trim()
                                    require(url.isNotEmpty()) { "URL cannot be empty." }
                                    repo.fetchRemoteConfig(url)
                                }
                                else -> {
                                    val parsed = NodeURIParser.parseMultiple(nodeUriText)
                                    if (parsed.outbounds.isEmpty()) {
                                        throw IllegalArgumentException(parsed.errors.firstOrNull() ?: "No valid proxy URI found.")
                                    }
                                    val root = JSONObject(DEFAULT_MINIMAL_CONFIG)
                                    val tags = parsed.outbounds.map { it.getString("tag") }
                                    val selector = JSONObject().apply {
                                        put("type", "selector")
                                        put("tag", "proxy")
                                        put("outbounds", JSONArray(tags + "direct"))
                                    }
                                    val combined = ArrayList<JSONObject>()
                                    combined.add(selector)
                                    combined.addAll(parsed.outbounds)
                                    combined.add(JSONObject().apply { put("type", "direct"); put("tag", "direct") })
                                    combined.add(JSONObject().apply { put("type", "block"); put("tag", "block") })
                                    root.put("outbounds", JSONArray(combined))
                                    ConfigJSONHelper.serializeRoot(root)
                                }
                            }
                            val extracted = withContext(Dispatchers.IO) {
                                val res = SubnetConfigPreprocessor.extractAndNormalize(
                                    rawJSON = rawContent,
                                    profileId = nextId,
                                    store = subnetStore,
                                    persist = false,
                                )
                                val kernelJSON = SubnetConfigPreprocessor.prepareConfigForKernel(
                                    rawJSON = res.sanitizedJSON,
                                    profileId = nextId,
                                    store = subnetStore,
                                ).kernelJSON
                                Libbox.checkConfig(kernelJSON)
                                res
                            }
                            val file = repo.configFileFor(nextId)
                            withContext(Dispatchers.IO) {
                                file.parentFile?.mkdirs()
                                file.writeText(extracted.sanitizedJSON, Charsets.UTF_8)
                            }
                            val entity = ProfileEntity(
                                name = cleanName,
                                type = if (sourceMode == 2) ProfileType.REMOTE.value else ProfileType.LOCAL.value,
                                path = file.absolutePath,
                                remoteURL = if (sourceMode == 2) remoteUrl.trim() else null,
                                autoUpdate = autoUpdate,
                                autoUpdateInterval = (intervalStr.toIntOrNull() ?: 60).coerceAtLeast(15),
                                lastUpdated = System.currentTimeMillis(),
                            )
                            val saved = repo.create(entity)
                            if (extracted.extractedGroups.isNotEmpty()) {
                                subnetStore.saveGroups(extracted.extractedGroups, saved.id)
                            }
                            prefs.setSelectedProfileId(saved.id)
                            prefs.notifyProfileUpdated()
                            runtime.refreshMeta()
                        }.onSuccess {
                            isWorking = false
                            onBack()
                        }.onFailure { err ->
                            isWorking = false
                            errorMsg = err.message ?: "Failed to create profile."
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentBlue),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                if (isWorking) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), color = colors.cardBackground, strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(l10n("Create & Validate", "创建并校验"))
            }
        }
    }
}

@Composable
fun EditProfileScreen(
    profileId: Long,
    onBack: () -> Unit,
    onOpenContent: (Long) -> Unit,
    onOpenVisualEditor: (Long) -> Unit,
) {
    val context = LocalContext.current
    val repo = remember { ProfileRepository(context) }
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val subnetStore = remember { SubnetPolicyStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors

    var profile by remember { mutableStateOf<ProfileEntity?>(null) }
    var name by remember { mutableStateOf("") }
    var remoteUrl by remember { mutableStateOf("") }
    var autoUpdate by remember { mutableStateOf(true) }
    var intervalStr by remember { mutableStateOf("60") }
    var statusMsg by remember { mutableStateOf<String?>(null) }
    var isUpdating by remember { mutableStateOf(false) }

    LaunchedEffect(profileId) {
        val loaded = repo.get(profileId)
        profile = loaded
        if (loaded != null) {
            name = loaded.name
            remoteUrl = loaded.remoteURL ?: ""
            autoUpdate = loaded.autoUpdate
            intervalStr = loaded.autoUpdateInterval.toString()
        }
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = profile?.name ?: l10n("Edit Profile", "编辑配置"),
                onBack = onBack,
                actions = {
                    TextButton(onClick = {
                        val current = profile ?: return@TextButton
                        scope.launch {
                            repo.update(
                                current.copy(
                                    name = name.trim().ifEmpty { current.name },
                                    remoteURL = if (current.profileType == ProfileType.REMOTE) remoteUrl.trim() else null,
                                    autoUpdate = autoUpdate,
                                    autoUpdateInterval = (intervalStr.toIntOrNull() ?: 60).coerceAtLeast(15),
                                ),
                            )
                            prefs.notifyProfileUpdated()
                            onBack()
                        }
                    }) {
                        Text(l10n("Save", "保存"), color = colors.accentBlue, fontWeight = FontWeight.SemiBold)
                    }
                },
            )
        },
    ) { padding ->
        val p = profile
        if (p == null) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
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
                SectionHeader(l10n("General", "基本属性"))
                GroupedCard(contentPadding = PaddingValues(14.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(l10n("Name", "名称")) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (p.profileType == ProfileType.REMOTE) {
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = remoteUrl,
                            onValueChange = { remoteUrl = it },
                            label = { Text("URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            if (p.profileType == ProfileType.REMOTE) {
                item {
                    GroupedCard {
                        SettingSwitchRow(
                            title = l10n("Auto Update", "自动更新"),
                            checked = autoUpdate,
                            onCheckedChange = { autoUpdate = it },
                        )
                        if (autoUpdate) {
                            CardDivider()
                            Column(modifier = Modifier.padding(14.dp)) {
                                OutlinedTextField(
                                    value = intervalStr,
                                    onValueChange = { intervalStr = it.filter(Char::isDigit) },
                                    label = { Text(l10n("Interval (minutes)", "更新间隔（分钟）")) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        CardDivider()
                        SettingNavigationRow(
                            title = if (isUpdating) l10n("Updating...", "正在更新...") else l10n("Update Remote Profile Now", "立即更新远程订阅"),
                            icon = Icons.Default.Refresh,
                            onClick = {
                                if (isUpdating) return@SettingNavigationRow
                                isUpdating = true
                                statusMsg = null
                                scope.launch {
                                    runCatching {
                                        val downloaded = repo.fetchRemoteConfig(remoteUrl.trim())
                                        val extracted = withContext(Dispatchers.IO) {
                                            val ex = SubnetConfigPreprocessor.extractAndNormalize(downloaded, p.id, subnetStore, persist = false)
                                            val kj = SubnetConfigPreprocessor.prepareConfigForKernel(ex.sanitizedJSON, p.id, subnetStore).kernelJSON
                                            Libbox.checkConfig(kj)
                                            if (ex.extractedGroups.isNotEmpty()) subnetStore.saveGroups(ex.extractedGroups, p.id)
                                            p.writeContent(ex.sanitizedJSON)
                                            ex
                                        }
                                        repo.update(p.copy(lastUpdated = System.currentTimeMillis()))
                                        prefs.notifyProfileUpdated()
                                        if (prefs.getSelectedProfileId() == p.id && VpnController.status.value == VpnConnectionState.STARTED) {
                                            VpnController.reloadService()
                                        }
                                        extracted
                                    }.onSuccess {
                                        statusMsg = l10n("Updated successfully.", "订阅更新成功。")
                                        isUpdating = false
                                    }.onFailure { err ->
                                        statusMsg = err.message ?: "Update failed"
                                        isUpdating = false
                                    }
                                }
                            },
                        )
                    }
                    if (!statusMsg.isNullOrEmpty()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(text = statusMsg!!, fontSize = 12.sp, color = colors.secondaryText, modifier = Modifier.padding(horizontal = 4.dp))
                    }
                }
            }

            item {
                SectionHeader(l10n("Editors", "配置编辑"))
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("Visual Config Editor", "可视化配置编辑器"),
                        subtitle = l10n("Proxies, Groups, Rules, Rule Sets, Rewrite", "节点、策略组、规则、规则集与重写"),
                        icon = Icons.Default.Tune,
                        onClick = { onOpenVisualEditor(p.id) },
                    )
                    CardDivider()
                    SettingNavigationRow(
                        title = l10n("Edit JSON Content", "编辑原始 JSON 内容"),
                        subtitle = l10n("Direct monospace JSON editing & validation", "原始 JSON 文本编辑与内核校验"),
                        icon = Icons.Default.Code,
                        onClick = { onOpenContent(p.id) },
                    )
                }
            }
        }
    }
}

@Composable
fun EditProfileContentScreen(
    profileId: Long,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember(profileId) { ConfigEditorStore(context, profileId) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors

    var text by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(profileId) {
        runCatching {
            store.load()
            text = store.formattedJSON()
            loaded = true
        }.onFailure { feedback = it.message }
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Edit Content", "编辑内容"),
                onBack = onBack,
                actions = {
                    TextButton(onClick = {
                        runCatching {
                            val parsed = ConfigEditorStore.parse(text)
                            text = ConfigEditorStore.serialize(parsed)
                            feedback = l10n("Formatted.", "已格式化。")
                        }.onFailure { feedback = it.message }
                    }) {
                        Text(l10n("Format", "格式化"), color = colors.accentBlue)
                    }
                    TextButton(onClick = {
                        scope.launch {
                            runCatching {
                                store.replaceRoot(text)
                                store.save(validateKernel = true)
                                if (SharedPreferencesStore.getInstance(context).getSelectedProfileId() == profileId &&
                                    VpnController.status.value == VpnConnectionState.STARTED
                                ) {
                                    VpnController.reloadService()
                                }
                            }.onSuccess {
                                onBack()
                            }.onFailure {
                                feedback = it.message ?: "Validation failed"
                            }
                        }
                    }) {
                        Text(l10n("Save", "保存"), color = colors.accentBlue, fontWeight = FontWeight.SemiBold)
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
            if (!feedback.isNullOrEmpty()) {
                Text(
                    text = feedback!!,
                    fontSize = 12.sp,
                    color = colors.red,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
            if (!loaded) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    textStyle = TextStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = colors.primaryText,
                    ),
                    cursorBrush = SolidColor(colors.accentBlue),
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.cardBackground)
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState())
                        .padding(14.dp),
                )
            }
        }
    }
}

@Composable
fun VisualConfigEditorScreen(
    profileId: Long,
    onBack: () -> Unit,
    onOpenHostnames: (Long) -> Unit,
    onOpenRewriteRules: (Long) -> Unit,
    onOpenModules: (Long) -> Unit,
    onOpenSubnetList: (Long) -> Unit,
) {
    val context = LocalContext.current
    val store = remember(profileId) { ConfigEditorStore(context, profileId) }
    val surgeStore = remember { SurgeStyleStore.getInstance(context) }
    val subnetStore = remember { SubnetPolicyStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors

    var sectionTab by remember { mutableStateOf(0) } // 0: Overview, 1: Proxies, 2: Groups, 3: Rules, 4: RuleSets
    var refreshTick by remember { mutableStateOf(0) }
    var feedback by remember { mutableStateOf<String?>(null) }

    var showUriImportDialog by remember { mutableStateOf(false) }
    var showAddGroupDialog by remember { mutableStateOf(false) }
    var showAddRuleDialog by remember { mutableStateOf(false) }
    var showAddRuleSetDialog by remember { mutableStateOf(false) }

    LaunchedEffect(profileId) {
        runCatching {
            store.load()
            refreshTick++
        }.onFailure { feedback = it.message }
    }

    val rawJSON = remember(refreshTick) { store.formattedJSON() }
    val summary = remember(rawJSON, refreshTick) {
        ConfigJSONHelper.summary(rawJSON, profileId, surgeStore, subnetStore)
    }
    val proxies = remember(rawJSON, refreshTick) { ConfigJSONHelper.proxies(rawJSON) }
    val groups = remember(rawJSON, refreshTick) { ConfigJSONHelper.groups(rawJSON, profileId, subnetStore) }
    val rules = remember(rawJSON, refreshTick) { ConfigJSONHelper.routeRules(rawJSON) }
    val ruleSets = remember(rawJSON, refreshTick) { ConfigJSONHelper.ruleSets(rawJSON) }
    val routeFinal = remember(rawJSON, refreshTick) { store.displayPolicyName(store.routeFinal.ifEmpty { "-" }) }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Visual Editor", "可视化配置"),
                onBack = onBack,
                actions = {
                    if (store.isDirty) {
                        TextButton(onClick = {
                            scope.launch {
                                runCatching {
                                    store.save(validateKernel = true)
                                    if (SharedPreferencesStore.getInstance(context).getSelectedProfileId() == profileId &&
                                        VpnController.status.value == VpnConnectionState.STARTED
                                    ) {
                                        VpnController.reloadService()
                                    }
                                    refreshTick++
                                    feedback = l10n("Saved & Validated", "已校验并保存")
                                }.onFailure { feedback = it.message }
                            }
                        }) {
                            Text(l10n("Save", "保存"), color = colors.accentBlue, fontWeight = FontWeight.SemiBold)
                        }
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
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                val tabs = listOf(
                    l10n("Overview", "概览"),
                    l10n("Proxies", "节点"),
                    l10n("Groups", "策略组"),
                    l10n("Rules", "规则"),
                    l10n("RuleSets", "规则集"),
                )
                tabs.forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = sectionTab == idx,
                        onClick = { sectionTab = idx },
                        shape = SegmentedButtonDefaults.itemShape(idx, tabs.size),
                    ) {
                        Text(label, fontSize = 11.sp, maxLines = 1)
                    }
                }
            }

            if (!feedback.isNullOrEmpty()) {
                Text(
                    text = feedback!!,
                    fontSize = 12.sp,
                    color = colors.accentBlue,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (sectionTab) {
                    0 -> {
                        item {
                            SectionHeader(l10n("Core Sections", "核心段落"))
                            GroupedCard {
                                SettingNavigationRow(
                                    title = l10n("Proxy Nodes", "代理节点"),
                                    value = summary.proxiesCount.toString(),
                                    icon = Icons.Default.Dns,
                                    onClick = { sectionTab = 1 },
                                )
                                CardDivider()
                                SettingNavigationRow(
                                    title = l10n("Policy Groups", "策略组"),
                                    value = summary.groupsCount.toString(),
                                    icon = Icons.Default.Hub,
                                    onClick = { sectionTab = 2 },
                                )
                                CardDivider()
                                SettingNavigationRow(
                                    title = l10n("Route Rules", "路由规则"),
                                    value = summary.rulesCount.toString(),
                                    icon = Icons.Default.Rule,
                                    onClick = { sectionTab = 3 },
                                )
                                CardDivider()
                                SettingNavigationRow(
                                    title = l10n("Rule Sets", "规则集"),
                                    value = summary.ruleSetsCount.toString(),
                                    icon = Icons.Default.Link,
                                    onClick = { sectionTab = 4 },
                                )
                            }
                        }
                        item {
                            SectionHeader(l10n("Extensions & Policies", "扩展与策略"))
                            GroupedCard {
                                SettingNavigationRow(
                                    title = l10n("Subnet Policy Groups", "子网策略组"),
                                    icon = Icons.Default.Hub,
                                    iconTint = colors.teal,
                                    onClick = { onOpenSubnetList(profileId) },
                                )
                                CardDivider()
                                SettingNavigationRow(
                                    title = l10n("MitM Hostnames", "MitM 主机名"),
                                    value = summary.hostnamesCount.toString(),
                                    icon = Icons.Default.Security,
                                    iconTint = colors.indigo,
                                    onClick = { onOpenHostnames(profileId) },
                                )
                                CardDivider()
                                SettingNavigationRow(
                                    title = l10n("Rewrite Rules", "重写规则"),
                                    value = summary.rewritesCount.toString(),
                                    icon = Icons.Default.Edit,
                                    iconTint = colors.purple,
                                    onClick = { onOpenRewriteRules(profileId) },
                                )
                                CardDivider()
                                SettingNavigationRow(
                                    title = l10n("Modules", "模块管理"),
                                    value = summary.modulesCount.toString(),
                                    icon = Icons.Default.Extension,
                                    iconTint = colors.orange,
                                    onClick = { onOpenModules(profileId) },
                                )
                            }
                        }
                    }

                    1 -> {
                        item {
                            Button(
                                onClick = { showUriImportDialog = true },
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accentBlue),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(l10n("Import Share Links (ss/vmess/vless/trojan/hy2)", "批量导入节点链接"))
                            }
                        }
                        items(proxies, key = { it.tag }) { proxy ->
                            GroupedCard {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(proxy.tag, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.primaryText)
                                        Text(
                                            text = "${proxy.type.uppercase()} · ${proxy.server}:${proxy.serverPort}",
                                            fontSize = 12.sp,
                                            color = colors.secondaryText,
                                        )
                                    }
                                    IconButton(onClick = {
                                        store.removeOutboundAndCleanReferences(proxy.tag)
                                        refreshTick++
                                    }) {
                                        Icon(Icons.Default.Delete, contentDescription = null, tint = colors.red, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }

                    2 -> {
                        item {
                            Button(
                                onClick = { showAddGroupDialog = true },
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accentBlue),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(l10n("New Policy Group", "新建策略组"))
                            }
                        }
                        items(groups, key = { "${it.type}_${it.tag}" }) { group ->
                            GroupedCard {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(group.tag, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.primaryText)
                                            Spacer(modifier = Modifier.width(8.dp))
                                            BadgePill(text = group.type.uppercase())
                                        }
                                        Text(
                                            text = "${group.outbounds.size} ${l10n("outbounds", "个成员")}",
                                            fontSize = 12.sp,
                                            color = colors.secondaryText,
                                        )
                                    }
                                    if (!group.isSubnetGroup) {
                                        IconButton(onClick = {
                                            store.removeOutboundAndCleanReferences(group.tag)
                                            surgeStore.deleteGroupMetadata(group.tag, profileId)
                                            refreshTick++
                                        }) {
                                            Icon(Icons.Default.Delete, contentDescription = null, tint = colors.red, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }

                    3 -> {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                SectionHeader("${l10n("FINAL Policy", "兜底策略 (FINAL)")}: $routeFinal")
                                TextButton(onClick = { showAddRuleDialog = true }) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text(l10n("Add Rule", "添加规则"), color = colors.accentBlue)
                                }
                            }
                        }
                        items(rules, key = { it.index }) { rule ->
                            GroupedCard {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    BadgePill(text = rule.badgeText)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = rule.summaryTitle,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.primaryText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${store.displayPolicyName(rule.outbound)} ${rule.summarySubtitle}".trim(),
                                            fontSize = 12.sp,
                                            color = colors.secondaryText,
                                        )
                                    }
                                    IconButton(onClick = {
                                        val mutable = store.routeRules.toMutableList()
                                        if (rule.index in mutable.indices) {
                                            mutable.removeAt(rule.index)
                                            store.routeRules = mutable
                                            refreshTick++
                                        }
                                    }) {
                                        Icon(Icons.Default.Delete, contentDescription = null, tint = colors.red, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }

                    4 -> {
                        item {
                            Button(
                                onClick = { showAddRuleSetDialog = true },
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accentBlue),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(l10n("Add Rule Set", "添加规则集"))
                            }
                        }
                        items(ruleSets, key = { it.tag }) { rs ->
                            GroupedCard {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 11.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(rs.tag, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.primaryText)
                                            Spacer(modifier = Modifier.width(8.dp))
                                            BadgePill(text = "${rs.type}/${rs.format}")
                                        }
                                        Text(
                                            text = rs.pathOrURL,
                                            fontSize = 11.sp,
                                            color = colors.secondaryText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(onClick = {
                                        store.ruleSets = store.ruleSets.filterNot { it.optString("tag") == rs.tag }
                                        refreshTick++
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
    }

    if (showUriImportDialog) {
        var uriInput by remember { mutableStateOf("") }
        var parseErr by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showUriImportDialog = false },
            title = { Text(l10n("Import Share Links", "导入节点分享链接")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = uriInput,
                        onValueChange = { uriInput = it },
                        label = { Text("ss:// / vmess:// / vless:// / trojan:// / hy2://") },
                        minLines = 5,
                        maxLines = 8,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (parseErr != null) Text(parseErr!!, color = colors.red, fontSize = 12.sp)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val res = NodeURIParser.parseMultiple(uriInput)
                    if (res.outbounds.isEmpty()) {
                        parseErr = res.errors.firstOrNull() ?: "No valid URI"
                    } else {
                        store.appendProxies(res.outbounds)
                        refreshTick++
                        showUriImportDialog = false
                    }
                }) { Text(l10n("Import", "导入")) }
            },
            dismissButton = {
                TextButton(onClick = { showUriImportDialog = false }) { Text(l10n("Cancel", "取消")) }
            },
        )
    }

    if (showAddGroupDialog) {
        var groupTag by remember { mutableStateOf("") }
        var groupType by remember { mutableStateOf("selector") }
        var includeRegex by remember { mutableStateOf("") }
        var excludeRegex by remember { mutableStateOf("") }
        var iconUrl by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddGroupDialog = false },
            title = { Text(l10n("New Policy Group", "新建策略组")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = groupTag, onValueChange = { groupTag = it }, label = { Text(l10n("Group Tag", "策略组名")) }, singleLine = true)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("selector", "urltest").forEach { t ->
                            OutlinedButton(onClick = { groupType = t }) {
                                Text(if (groupType == t) "✓ $t" else t)
                            }
                        }
                    }
                    OutlinedTextField(value = includeRegex, onValueChange = { includeRegex = it }, label = { Text(l10n("Include Regex (optional)", "包含节点正则（可选）")) }, singleLine = true)
                    OutlinedTextField(value = excludeRegex, onValueChange = { excludeRegex = it }, label = { Text(l10n("Exclude Regex (optional)", "排除节点正则（可选）")) }, singleLine = true)
                    OutlinedTextField(value = iconUrl, onValueChange = { iconUrl = it }, label = { Text(l10n("Icon URL or Emoji", "图标 URL 或 Emoji")) }, singleLine = true)
                }
            },
            confirmButton = {
                Button(enabled = groupTag.isNotBlank(), onClick = {
                    val proxyTags = proxies.map { it.tag }
                    val meta = GroupEditorMetadata(
                        icon = iconUrl.trim(),
                        includeRegex = includeRegex.trim(),
                        excludeRegex = excludeRegex.trim(),
                        useAllProxies = true,
                    )
                    val members = GroupOutboundFilterHelper.resolveOutbounds(meta, proxyTags, groupTag.trim())
                        .ifEmpty { listOf("direct") }
                    val obj = JSONObject().apply {
                        put("type", groupType)
                        put("tag", groupTag.trim())
                        put("outbounds", JSONArray(members))
                    }
                    runCatching {
                        store.upsertOutbound(obj, originalTag = null)
                        surgeStore.saveGroupMetadata(meta, groupTag.trim(), null, profileId)
                        refreshTick++
                        showAddGroupDialog = false
                    }.onFailure { feedback = it.message }
                }) { Text(l10n("Create", "创建")) }
            },
            dismissButton = { TextButton(onClick = { showAddGroupDialog = false }) { Text(l10n("Cancel", "取消")) } },
        )
    }

    if (showAddRuleDialog) {
        var condKey by remember { mutableStateOf("domain_suffix") }
        var condValues by remember { mutableStateOf("") }
        var outbound by remember { mutableStateOf("DIRECT") }
        var showKeyMenu by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showAddRuleDialog = false },
            title = { Text(l10n("Add Route Rule", "添加路由规则")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box {
                        OutlinedButton(onClick = { showKeyMenu = true }, modifier = Modifier.fillMaxWidth()) {
                            Text("Key: $condKey")
                        }
                        DropdownMenu(expanded = showKeyMenu, onDismissRequest = { showKeyMenu = false }) {
                            RouteRuleConditionCatalog.supportedKeys.forEach { k ->
                                DropdownMenuItem(text = { Text(k) }, onClick = { condKey = k; showKeyMenu = false })
                            }
                        }
                    }
                    OutlinedTextField(
                        value = condValues,
                        onValueChange = { condValues = it },
                        label = { Text(l10n("Values (comma-separated)", "匹配值（英文逗号分隔）")) },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        value = outbound,
                        onValueChange = { outbound = it },
                        label = { Text(l10n("Outbound (e.g. DIRECT, REJECT, proxy)", "出站（如 DIRECT, REJECT, proxy）")) },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                Button(enabled = condValues.isNotBlank() && outbound.isNotBlank(), onClick = {
                    val vals = condValues.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    val resolvedOut = store.resolveOutboundTag(outbound)
                    val built = ConfigJSONHelper.buildRuleObject(
                        base = JSONObject(),
                        conditions = listOf(RouteRuleConditionDraft(key = condKey, values = vals)),
                        outboundTag = resolvedOut,
                    )
                    store.routeRules = listOf(built) + store.routeRules
                    refreshTick++
                    showAddRuleDialog = false
                }) { Text(l10n("Add", "添加")) }
            },
            dismissButton = { TextButton(onClick = { showAddRuleDialog = false }) { Text(l10n("Cancel", "取消")) } },
        )
    }

    if (showAddRuleSetDialog) {
        var rsTag by remember { mutableStateOf("") }
        var rsUrl by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddRuleSetDialog = false },
            title = { Text(l10n("Add Remote Rule Set", "添加远程规则集")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = rsTag, onValueChange = { rsTag = it }, label = { Text("Tag") }, singleLine = true)
                    OutlinedTextField(value = rsUrl, onValueChange = { rsUrl = it }, label = { Text("URL (.srs)") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(enabled = rsTag.isNotBlank() && rsUrl.isNotBlank(), onClick = {
                    val updated = ConfigJSONHelper.upsertRuleSet(
                        VisualRuleSetItem(tag = rsTag.trim(), type = "remote", format = "binary", pathOrURL = rsUrl.trim()),
                        originalTag = null,
                        rawJSON = store.formattedJSON(),
                    )
                    store.replaceRoot(updated)
                    refreshTick++
                    showAddRuleSetDialog = false
                }) { Text(l10n("Add", "添加")) }
            },
            dismissButton = { TextButton(onClick = { showAddRuleSetDialog = false }) { Text(l10n("Cancel", "取消")) } },
        )
    }
}
