package com.zsheep.box.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.filled.AddBox
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SentimentSatisfied
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import com.zsheep.box.data.db.ProfileEntity
import com.zsheep.box.data.db.ProfileRepository
import com.zsheep.box.data.db.ProfileType
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.model.ConfigJSONHelper
import com.zsheep.box.model.SurgeStyleStore
import com.zsheep.box.service.VpnConnectionState
import com.zsheep.box.service.VpnController
import com.zsheep.box.subnet.SubnetConfigPreprocessor
import com.zsheep.box.subnet.SubnetPolicyStore
import com.zsheep.box.ui.components.CardDivider
import com.zsheep.box.ui.components.CircleMinusButton
import com.zsheep.box.ui.components.FormTextFieldRow
import com.zsheep.box.ui.components.FormValueRow
import com.zsheep.box.ui.components.GroupedCard
import com.zsheep.box.ui.components.IosTextArea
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
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private val DEFAULT_MINIMAL_CONFIG = """
{
  "log": {
    "level": "error"
  },
  "dns": {
    "servers": [
      { "tag": "remote", "type": "https", "server": "dns.google", "path": "/dns-query", "domain_resolver": "local" },
      { "tag": "local", "type": "udp", "server": "223.5.5.5", "detour": "direct" }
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
    onOpenContent: (Long) -> Unit,
    onOpenVisualEditor: (Long) -> Unit,
) {
    val context = LocalContext.current
    val repo = remember { ProfileRepository(context) }
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val subnetStore = remember { SubnetPolicyStore.getInstance(context) }
    val surgeStore = remember { SurgeStyleStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors
    val isZh = remember { Locale.getDefault().language.lowercase().startsWith("zh") }

    val profiles by repo.observeProfiles().collectAsState(initial = emptyList())
    val selectedId by prefs.selectedProfileIdFlow.collectAsState()
    val activeProfile = profiles.firstOrNull { it.id == selectedId } ?: profiles.firstOrNull()
    var editMode by remember { mutableStateOf(false) }
    var exportFeedback by remember { mutableStateOf<String?>(null) }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        val target = activeProfile ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val content = withContext(Dispatchers.IO) { target.readContent() }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(content.toByteArray(Charsets.UTF_8))
                    } ?: error(if (isZh) "无法打开目标文件。" else "Unable to open destination file.")
                }
            }.onSuccess {
                exportFeedback = if (isZh) "已导出 ${target.name}.json" else "Exported ${target.name}.json"
            }.onFailure { err ->
                exportFeedback = err.message ?: if (isZh) "导出失败。" else "Export failed."
            }
        }
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Profiles", "配置文件"),
                backLabel = l10n("Settings", "设置"),
                onBack = onBack,
                actions = {
                    if (profiles.isNotEmpty()) {
                        TextButton(onClick = { editMode = !editMode }) {
                            Text(
                                text = if (editMode) l10n("Done", "完成") else l10n("Edit", "编辑"),
                                color = colors.accentBlue,
                                fontSize = 15.sp,
                            )
                        }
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
            // Section 1: 配置 (matching iOS screenshot)
            item {
                SectionHeader(l10n("Profiles", "配置"))
                GroupedCard {
                    if (profiles.isEmpty()) {
                        Text(
                            text = l10n("No profiles yet. Tap New Profile below.", "暂无配置，请点击下方「新建配置」。"),
                            fontSize = 14.sp,
                            color = colors.tertiaryText,
                            modifier = Modifier.padding(16.dp),
                        )
                    } else {
                        profiles.forEachIndexed { idx, profile ->
                            val isSelected = profile.id == activeProfile?.id
                            val relative = ConfigJSONHelper.formatRelativeTime(profile.lastUpdated, isZh = isZh)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        if (editMode) {
                                            onOpenEditProfile(profile.id)
                                        } else {
                                            runtime.selectProfile(profile)
                                        }
                                    }
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (editMode) {
                                    CircleMinusButton(
                                        onClick = {
                                            scope.launch {
                                                subnetStore.deleteData(profile.id)
                                                surgeStore.deleteData(profile.id)
                                                repo.delete(profile)
                                                if (selectedId == profile.id) {
                                                    val next = repo.list().firstOrNull()
                                                    prefs.setSelectedProfileId(next?.id ?: -1L)
                                                }
                                            }
                                        },
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = profile.name,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.Normal,
                                        color = colors.primaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = "${l10n("Last edited", "最后编辑")}: $relative",
                                        fontSize = 12.sp,
                                        color = colors.secondaryText,
                                    )
                                }
                                if (editMode) {
                                    IconButton(
                                        enabled = idx > 0,
                                        onClick = {
                                            val mutable = profiles.toMutableList()
                                            val item = mutable.removeAt(idx)
                                            mutable.add(idx - 1, item)
                                            scope.launch { repo.updateOrder(mutable) }
                                        },
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.ArrowUpward, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        enabled = idx < profiles.lastIndex,
                                        onClick = {
                                            val mutable = profiles.toMutableList()
                                            val item = mutable.removeAt(idx)
                                            mutable.add(idx + 1, item)
                                            scope.launch { repo.updateOrder(mutable) }
                                        },
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.ArrowDownward, contentDescription = null, modifier = Modifier.size(16.dp))
                                    }
                                    IconButton(
                                        onClick = { onOpenEditProfile(profile.id) },
                                        modifier = Modifier.size(30.dp),
                                    ) {
                                        Icon(Icons.Default.Edit, contentDescription = l10n("Properties", "属性"), tint = colors.accentBlue, modifier = Modifier.size(17.dp))
                                    }
                                } else if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = l10n("Selected", "已选中"),
                                        tint = colors.accentBlue,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            if (idx < profiles.lastIndex) CardDivider()
                        }
                    }
                }
            }

            // Section 2: 编辑 (编辑内容 / 可视化编辑 / 导出 JSON)
            item {
                SectionHeader(l10n("Edit", "编辑"))
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("Edit Content", "编辑内容"),
                        icon = Icons.Default.Edit,
                        iconTint = colors.accentBlue,
                        onClick = { activeProfile?.let { onOpenContent(it.id) } },
                    )
                    CardDivider()
                    SettingNavigationRow(
                        title = l10n("Visual Editor", "可视化编辑"),
                        icon = Icons.Default.SentimentSatisfied,
                        iconTint = colors.accentBlue,
                        onClick = { activeProfile?.let { onOpenVisualEditor(it.id) } },
                    )
                    CardDivider()
                    SettingNavigationRow(
                        title = l10n("Export as JSON", "导出 JSON"),
                        icon = Icons.Default.Share,
                        iconTint = colors.accentBlue,
                        showChevron = false,
                        onClick = {
                            val target = activeProfile ?: return@SettingNavigationRow
                            val safeName = target.name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").ifEmpty { "profile_${target.id}" }
                            val fileName = if (safeName.endsWith(".json", ignoreCase = true)) safeName else "$safeName.json"
                            exportLauncher.launch(fileName)
                        },
                    )
                }
                if (!exportFeedback.isNullOrEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = exportFeedback!!,
                        fontSize = 12.sp,
                        color = colors.secondaryText,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }

            // Section 3: 创建 (新建配置)
            item {
                SectionHeader(l10n("Create", "创建"))
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("New Profile", "新建配置"),
                        icon = Icons.Default.AddBox,
                        iconTint = colors.accentBlue,
                        onClick = onOpenNewProfile,
                    )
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

    var name by remember { mutableStateOf("") }
    var isRemote by remember { mutableStateOf(false) }
    var fileMode by remember { mutableStateOf("new") } // "new", "import", "uri"
    var remoteUrl by remember { mutableStateOf("") }
    var autoUpdate by remember { mutableStateOf(true) }
    var intervalStr by remember { mutableStateOf("60") }
    var rawJsonText by remember { mutableStateOf(DEFAULT_MINIMAL_CONFIG) }
    var nodeUriText by remember { mutableStateOf("") }
    var isWorking by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    var showTypePicker by remember { mutableStateOf(false) }
    var showFilePickerMode by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.onSuccess { text ->
                    if (!text.isNullOrBlank()) {
                        rawJsonText = text
                        fileMode = "import"
                        if (name.isBlank()) name = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "Imported"
                    }
                }.onFailure { errorMsg = it.message }
            }
        }
    }

    if (showTypePicker) {
        BackHandler { showTypePicker = false }
        Scaffold(
            containerColor = colors.groupedBackground,
            topBar = {
                SurgeTopBar(title = l10n("Type", "类型"), backLabel = l10n("New Profile", "新建配置"), onBack = { showTypePicker = false })
            },
        ) { padding ->
            LazyColumn(modifier = Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp)) {
                item {
                    GroupedCard {
                        SettingCheckRow(title = l10n("Local", "本地"), checked = !isRemote, onClick = { isRemote = false; showTypePicker = false })
                        CardDivider()
                        SettingCheckRow(title = l10n("Remote", "远程"), checked = isRemote, onClick = { isRemote = true; showTypePicker = false })
                    }
                }
            }
        }
        return
    }

    if (showFilePickerMode) {
        BackHandler { showFilePickerMode = false }
        Scaffold(
            containerColor = colors.groupedBackground,
            topBar = {
                SurgeTopBar(title = l10n("File", "文件"), backLabel = l10n("New Profile", "新建配置"), onBack = { showFilePickerMode = false })
            },
        ) { padding ->
            LazyColumn(modifier = Modifier.fillMaxSize().padding(padding), contentPadding = PaddingValues(16.dp)) {
                item {
                    GroupedCard {
                        SettingCheckRow(title = l10n("Create New", "新建"), checked = fileMode == "new", onClick = { fileMode = "new"; showFilePickerMode = false })
                        CardDivider()
                        SettingCheckRow(title = l10n("Import JSON", "导入"), checked = fileMode == "import", onClick = { fileMode = "import"; showFilePickerMode = false })
                        CardDivider()
                        SettingCheckRow(title = l10n("Import Share Links", "导入节点链接"), checked = fileMode == "uri", onClick = { fileMode = "uri"; showFilePickerMode = false })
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
                title = l10n("New Profile", "新建配置"),
                backLabel = l10n("Profiles", "配置文件"),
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
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            GroupedCard {
                FormTextFieldRow(
                    label = l10n("Name", "名称"),
                    value = name,
                    onValueChange = { name = it },
                    placeholder = l10n("Required", "必填"),
                )
                CardDivider()
                FormValueRow(
                    label = l10n("Type", "类型"),
                    value = if (isRemote) l10n("Remote", "远程") else l10n("Local", "本地"),
                    onClick = { showTypePicker = true },
                )
                if (!isRemote) {
                    CardDivider()
                    FormValueRow(
                        label = l10n("File", "文件"),
                        value = when (fileMode) {
                            "import" -> l10n("Import", "导入")
                            "uri" -> l10n("Share Links", "节点链接")
                            else -> l10n("Create New", "新建")
                        },
                        onClick = { showFilePickerMode = true },
                    )
                }
            }

            if (isRemote) {
                GroupedCard {
                    FormTextFieldRow(
                        label = "URL",
                        value = remoteUrl,
                        onValueChange = { remoteUrl = it },
                        placeholder = "https://...",
                        monospace = true,
                    )
                    CardDivider()
                    SettingSwitchRow(
                        title = l10n("Auto Update", "自动更新"),
                        checked = autoUpdate,
                        onCheckedChange = { autoUpdate = it },
                    )
                    if (autoUpdate) {
                        CardDivider()
                        FormTextFieldRow(
                            label = l10n("Interval (min)", "更新间隔（分钟）"),
                            value = intervalStr,
                            onValueChange = { intervalStr = it.filter(Char::isDigit) },
                            placeholder = "60",
                            keyboardType = KeyboardType.Number,
                            monospace = true,
                        )
                    }
                }
            } else if (fileMode == "import") {
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("Pick JSON File", "选择本地 JSON 文件"),
                        icon = Icons.Default.FileOpen,
                        iconTint = colors.accentBlue,
                        titleColor = colors.accentBlue,
                        onClick = { filePicker.launch(arrayOf("application/json", "text/*")) },
                    )
                    CardDivider()
                    Column(modifier = Modifier.padding(12.dp)) {
                        IosTextArea(
                            value = rawJsonText,
                            onValueChange = { rawJsonText = it },
                            placeholder = "{ ... }",
                            minHeight = 160.dp,
                            monospace = true,
                        )
                    }
                }
            } else if (fileMode == "uri") {
                GroupedCard {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = "ss:// · vmess:// · vless:// · trojan:// · hy/hy2:// · anytls:// · tuic:// · socks:// · http(s):// · ssh:// · naive+https/quic:// · wg:// · .conf",
                            fontSize = 11.5.sp,
                            fontFamily = FontFamily.Monospace,
                            color = colors.tertiaryText,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                        IosTextArea(
                            value = nodeUriText,
                            onValueChange = { nodeUriText = it },
                            placeholder = l10n("Paste one share link per line...", "每行粘贴一条节点分享链接..."),
                            minHeight = 150.dp,
                            monospace = true,
                        )
                    }
                }
            }

            if (!errorMsg.isNullOrEmpty()) {
                Text(text = errorMsg!!, color = colors.red, fontSize = 13.sp)
            }

            // Standalone Create action card matching iOS screenshot
            GroupedCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !isWorking) {
                            isWorking = true
                            errorMsg = null
                            scope.launch {
                                runCatching {
                                    val nextId = repo.nextId()
                                    val cleanName = name.trim().ifEmpty { "Profile $nextId" }
                                    val rawContent: String = when {
                                        isRemote -> {
                                            val url = remoteUrl.trim()
                                            require(url.isNotEmpty()) { "URL cannot be empty." }
                                            repo.fetchRemoteConfig(url)
                                        }
                                        fileMode == "import" -> rawJsonText
                                        fileMode == "uri" -> {
                                            val parsed = NodeURIParser.parseMultiple(nodeUriText)
                                            if (parsed.outbounds.isEmpty()) {
                                                throw IllegalArgumentException(parsed.errors.firstOrNull() ?: "No valid proxy URI found.")
                                            }
                                            val root = JSONObject(DEFAULT_MINIMAL_CONFIG)
                                            val tags = parsed.outbounds.map { it.getString("tag") }
                                            val regularOutbounds = parsed.outbounds.filterNot {
                                                it.optString("type", "").lowercase() == "wireguard"
                                            }
                                            val wgEndpoints = parsed.endpoints
                                            val selector = JSONObject().apply {
                                                put("type", "selector")
                                                put("tag", "proxy")
                                                put("outbounds", JSONArray(tags + "direct"))
                                            }
                                            val combined = ArrayList<JSONObject>()
                                            combined.add(selector)
                                            combined.addAll(regularOutbounds)
                                            combined.add(JSONObject().apply { put("type", "direct"); put("tag", "direct") })
                                            combined.add(JSONObject().apply { put("type", "block"); put("tag", "block") })
                                            root.put("outbounds", JSONArray(combined))
                                            if (wgEndpoints.isNotEmpty()) {
                                                root.put("endpoints", JSONArray(wgEndpoints))
                                            }
                                            ConfigJSONHelper.serializeRoot(root)
                                        }
                                        else -> DEFAULT_MINIMAL_CONFIG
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
                                        type = if (isRemote) ProfileType.REMOTE.value else ProfileType.LOCAL.value,
                                        path = file.absolutePath,
                                        remoteURL = if (isRemote) remoteUrl.trim() else null,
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
                        }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isWorking) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = colors.accentBlue, strokeWidth = 2.dp)
                    } else {
                        Icon(
                            imageVector = Icons.Default.AddBox,
                            contentDescription = null,
                            tint = colors.accentBlue,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = l10n("Create", "创建"),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.accentBlue,
                    )
                }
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

    val isZh = remember { Locale.getDefault().language.lowercase().startsWith("zh") }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? ->
        val current = profile ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            runCatching {
                val content = withContext(Dispatchers.IO) { current.readContent() }
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(content.toByteArray(Charsets.UTF_8))
                    } ?: error(if (isZh) "无法打开目标文件。" else "Unable to open destination file.")
                }
            }.onSuccess {
                statusMsg = if (isZh) "已成功导出 JSON 文件。" else "Exported JSON successfully."
            }.onFailure { err ->
                statusMsg = err.message ?: if (isZh) "导出失败。" else "Export failed."
            }
        }
    }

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
                backLabel = l10n("Profiles", "配置文件"),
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
                        Text(l10n("Save", "存储"), color = colors.accentBlue, fontWeight = FontWeight.SemiBold)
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
                GroupedCard {
                    FormTextFieldRow(
                        label = l10n("Name", "名称"),
                        value = name,
                        onValueChange = { name = it },
                        placeholder = l10n("Required", "必填"),
                    )
                    if (p.profileType == ProfileType.REMOTE) {
                        CardDivider()
                        FormTextFieldRow(
                            label = "URL",
                            value = remoteUrl,
                            onValueChange = { remoteUrl = it },
                            placeholder = "https://...",
                            monospace = true,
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
                            FormTextFieldRow(
                                label = l10n("Interval (min)", "更新间隔（分钟）"),
                                value = intervalStr,
                                onValueChange = { intervalStr = it.filter(Char::isDigit) },
                                placeholder = "60",
                                keyboardType = KeyboardType.Number,
                                monospace = true,
                            )
                        }
                        CardDivider()
                        SettingNavigationRow(
                            title = if (isUpdating) l10n("Updating...", "正在更新...") else l10n("Update Remote Profile Now", "立即更新远程订阅"),
                            icon = Icons.Default.Refresh,
                            iconTint = colors.accentBlue,
                            titleColor = if (isUpdating) colors.tertiaryText else colors.accentBlue,
                            showChevron = false,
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
                        title = l10n("Visual Config Editor", "可视化编辑"),
                        icon = Icons.Default.Tune,
                        onClick = { onOpenVisualEditor(p.id) },
                    )
                    CardDivider()
                    SettingNavigationRow(
                        title = l10n("Edit JSON Content", "编辑内容"),
                        icon = Icons.Default.Code,
                        onClick = { onOpenContent(p.id) },
                    )
                    CardDivider()
                    SettingNavigationRow(
                        title = l10n("Export as JSON", "导出 JSON"),
                        icon = Icons.Default.Share,
                        iconTint = colors.accentBlue,
                        showChevron = false,
                        onClick = {
                            val safeName = name.trim().ifEmpty { p.name }
                                .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                                .ifEmpty { "profile_${p.id}" }
                            val fileName = if (safeName.endsWith(".json", ignoreCase = true)) safeName else "$safeName.json"
                            exportLauncher.launch(fileName)
                        },
                    )
                }
                if (p.profileType != ProfileType.REMOTE && !statusMsg.isNullOrEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(text = statusMsg!!, fontSize = 12.sp, color = colors.secondaryText, modifier = Modifier.padding(horizontal = 4.dp))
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
    val store = remember(profileId) {
        ConfigEditorStore(context, profileId).also { runCatching { it.loadBlocking() } }
    }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors

    val initialFormatted = remember(profileId) {
        if (store.isLoaded) store.formattedJSON() else ""
    }
    var originalText by remember(profileId) { mutableStateOf(initialFormatted) }
    var text by remember(profileId) { mutableStateOf(initialFormatted) }
    var loaded by remember(profileId) { mutableStateOf(store.isLoaded) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val isModified = loaded && text != originalText

    LaunchedEffect(profileId) {
        if (!store.isLoaded) {
            runCatching {
                store.load()
                val formatted = store.formattedJSON()
                originalText = formatted
                text = formatted
                loaded = true
            }.onFailure { feedback = it.message }
        }
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Edit Content", "编辑内容"),
                backLabel = l10n("Profiles", "配置文件"),
                onBack = onBack,
                actions = {
                    TextButton(
                        enabled = isModified,
                        onClick = {
                            scope.launch {
                                runCatching {
                                    store.replaceRoot(text)
                                    store.save(validateKernel = true)
                                    if (SharedPreferencesStore.getInstance(context).getSelectedProfileId() == profileId &&
                                        VpnController.status.value == VpnConnectionState.STARTED
                                    ) {
                                        VpnController.reloadService()
                                    }
                                    originalText = store.formattedJSON()
                                    text = originalText
                                }.onSuccess {
                                    onBack()
                                }.onFailure {
                                    feedback = it.message ?: "Validation failed"
                                }
                            }
                        },
                    ) {
                        Text(
                            text = l10n("Save", "存储"),
                            color = if (isModified) colors.accentBlue else colors.tertiaryText,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp,
                        )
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
                    onValueChange = { text = it; feedback = null },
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
    onOpenProxies: (Long) -> Unit,
    onOpenGroups: (Long) -> Unit,
    onOpenRules: (Long) -> Unit,
    onOpenRuleSets: (Long) -> Unit,
    onOpenHostnames: (Long) -> Unit,
    onOpenRewriteRules: (Long) -> Unit,
    onOpenModules: (Long) -> Unit,
) {
    val context = LocalContext.current
    val store = remember(profileId) {
        ConfigEditorStore(context, profileId).also { runCatching { it.loadBlocking() } }
    }
    val surgeStore = remember { SurgeStyleStore.getInstance(context) }
    val subnetStore = remember { SubnetPolicyStore.getInstance(context) }
    val colors = SurgeTheme.colors

    var refreshTick by remember(profileId) { mutableStateOf(0) }
    var hasLeftScreen by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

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
    val summary = remember(rawJSON, refreshTick, profileId) {
        ConfigJSONHelper.summary(rawJSON, profileId, surgeStore, subnetStore)
    }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Visual Editor", "可视化编辑"),
                backLabel = l10n("Profiles", "配置文件"),
                onBack = onBack,
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!feedback.isNullOrEmpty()) {
                item {
                    Text(text = feedback!!, fontSize = 12.sp, color = colors.red, modifier = Modifier.padding(horizontal = 4.dp))
                }
            }
            // Exact 7-row grouped hub matching iOS screenshot
            item {
                GroupedCard {
                    SettingNavigationRow(
                        title = l10n("Proxies", "代理"),
                        value = summary.proxiesCount.toString(),
                        icon = Icons.Default.Dns,
                        iconTint = colors.accentBlue,
                        onClick = { onOpenProxies(profileId) },
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("Policy Groups", "策略组"),
                        value = summary.groupsCount.toString(),
                        icon = Icons.Default.Hub,
                        iconTint = colors.accentBlue,
                        onClick = { onOpenGroups(profileId) },
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("Rules", "规则"),
                        value = summary.rulesCount.toString(),
                        icon = Icons.AutoMirrored.Filled.AltRoute,
                        iconTint = colors.accentBlue,
                        onClick = { onOpenRules(profileId) },
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("Rule Sets", "规则源"),
                        value = summary.ruleSetsCount.toString(),
                        icon = Icons.Default.Link,
                        iconTint = colors.accentBlue,
                        onClick = { onOpenRuleSets(profileId) },
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("Hostnames", "主机名"),
                        value = summary.hostnamesCount.toString(),
                        icon = Icons.Default.Language,
                        iconTint = colors.accentBlue,
                        onClick = { onOpenHostnames(profileId) },
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("Rewrite", "重写"),
                        value = summary.rewritesCount.toString(),
                        icon = Icons.Default.Edit,
                        iconTint = colors.accentBlue,
                        onClick = { onOpenRewriteRules(profileId) },
                    )
                    CardDivider(startIndent = 47.dp)
                    SettingNavigationRow(
                        title = l10n("Modules", "模块"),
                        value = summary.modulesCount.toString(),
                        icon = Icons.Default.ViewInAr,
                        iconTint = colors.accentBlue,
                        onClick = { onOpenModules(profileId) },
                    )
                }
            }
        }
    }
}
