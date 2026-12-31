package com.zsheep.box.ui.screens

import android.content.Intent
import android.provider.Settings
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.model.MitMCACertificateGenerator
import com.zsheep.box.model.MitMSettings
import com.zsheep.box.model.ModuleItem
import com.zsheep.box.model.RewriteRuleItem
import com.zsheep.box.model.RewriteRuleType
import com.zsheep.box.model.SurgeStyleStore
import com.zsheep.box.ui.components.BadgePill
import com.zsheep.box.ui.components.CardDivider
import com.zsheep.box.ui.components.EmptyPlaceholderBox
import com.zsheep.box.ui.components.GroupedCard
import com.zsheep.box.ui.components.IosSwitch
import com.zsheep.box.ui.components.SectionFooter
import com.zsheep.box.ui.components.SettingNavigationRow
import com.zsheep.box.ui.components.SurgeTopBar
import com.zsheep.box.ui.components.l10n
import com.zsheep.box.ui.theme.SurgeTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MitMCertificateScreen(
    profileId: Long,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { SurgeStyleStore.getInstance(context) }
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val scope = rememberCoroutineScope()
    val colors = SurgeTheme.colors

    var mitm by remember(profileId) { mutableStateOf(store.mitmSettings(profileId)) }
    var busy by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("CA Certificate", "CA 证书"),
                onBack = onBack,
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
            item {
                GroupedCard(contentPadding = PaddingValues(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = colors.indigo, modifier = Modifier.size(24.dp))
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text(
                                text = mitm.caCommonName,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primaryText,
                            )
                            Text(
                                text = if (mitm.hasCertificate) l10n("RSA 2048 CA Configured", "RSA 2048 根证书已配置")
                                else l10n("No CA Certificate Generated", "尚未生成 CA 根证书"),
                                fontSize = 12.sp,
                                color = if (mitm.hasCertificate) colors.green else colors.secondaryText,
                            )
                        }
                    }
                    if (mitm.hasCertificate) {
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "SHA-256: ${mitm.caFingerprint}",
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = colors.secondaryText,
                        )
                        mitm.caCreatedAtMs?.let { ts ->
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "${l10n("Created", "创建时间")}: ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ts))}",
                                fontSize = 12.sp,
                                color = colors.secondaryText,
                            )
                        }
                    }
                }
            }

            item {
                GroupedCard {
                    SettingNavigationRow(
                        title = if (busy) l10n("Generating...", "正在生成...")
                        else if (mitm.hasCertificate) l10n("Regenerate CA Certificate", "重新生成 CA 证书")
                        else l10n("Generate New CA Certificate", "生成新 CA 证书"),
                        icon = Icons.Default.Key,
                        iconTint = if (busy) colors.tertiaryText else colors.accentBlue,
                        titleColor = if (busy) colors.tertiaryText else colors.accentBlue,
                        showChevron = false,
                        onClick = {
                            if (busy) return@SettingNavigationRow
                            busy = true
                            scope.launch {
                                val generated = withContext(Dispatchers.Default) {
                                    MitMCACertificateGenerator.generate()
                                }
                                val updated = mitm.copy(
                                    caCommonName = "sing-box Local CA",
                                    caFingerprint = generated.fingerprint,
                                    caCreatedAtMs = generated.createdAtMs,
                                    caCertPEM = generated.certPEM,
                                    caKeyPEM = generated.keyPEM,
                                )
                                store.saveMitMSettings(updated, profileId)
                                prefs.notifyProfileUpdated()
                                mitm = updated
                                busy = false
                            }
                        },
                    )
                    if (mitm.hasCertificate && !mitm.caCertPEM.isNullOrEmpty()) {
                        val exportTitle = l10n("Export CA Certificate", "导出 CA 证书")
                        CardDivider(startIndent = 47.dp)
                        SettingNavigationRow(
                            title = l10n("Export .crt Certificate", "导出 .crt 证书文件"),
                            icon = Icons.Default.Download,
                            iconTint = colors.accentBlue,
                            onClick = {
                                val certFile = File(context.cacheDir, "sing-box-ca.crt")
                                certFile.writeText(mitm.caCertPEM!!, Charsets.UTF_8)
                                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", certFile)
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "application/x-x509-ca-cert"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, exportTitle))
                            },
                        )
                        CardDivider(startIndent = 47.dp)
                        SettingNavigationRow(
                            title = l10n("Open Android Security Settings", "打开系统安全设置安装证书"),
                            icon = Icons.Default.Settings,
                            iconTint = colors.accentBlue,
                            onClick = {
                                runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }
                            },
                        )
                    }
                }
                if (mitm.hasCertificate && !mitm.caCertPEM.isNullOrEmpty()) {
                    Spacer(modifier = Modifier.height(12.dp))
                    GroupedCard {
                        SettingNavigationRow(
                            title = l10n("Delete Certificate", "删除证书"),
                            titleColor = colors.red,
                            showChevron = false,
                            onClick = {
                                val cleared = MitMSettings(enabled = false, hostnames = mitm.hostnames)
                                store.saveMitMSettings(cleared, profileId)
                                prefs.notifyProfileUpdated()
                                mitm = cleared
                            },
                        )
                    }
                }
                SectionFooter(
                    l10n(
                        "On Android 10+, export the .crt file and install it via Settings > Security > Encryption & credentials > Install a certificate > CA certificate. Note: The bundled sing-box core does not perform TLS MitM decryption at runtime; this CA is managed locally for configuration readiness and export.",
                        "Android 10+ 请点击导出 .crt 证书，随后在「系统设置 -> 安全 -> 加密与凭据 -> 安装证书 -> CA 证书」中选择该文件安装。注：当前内置 sing-box 内核不执行运行时 TLS MitM 解密，此证书仅用于本地配置存储与导出。",
                    ),
                )
            }
        }
    }
}

@Composable
fun MitMHostnamesScreen(
    profileId: Long,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { SurgeStyleStore.getInstance(context) }
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val colors = SurgeTheme.colors

    var hostnames by remember(profileId) { mutableStateOf(store.mitmSettings(profileId).hostnames) }
    var hostInput by remember { mutableStateOf("") }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("MitM Hostnames", "MitM 主机名"),
                backLabel = l10n("Visual Editor", "可视化编辑"),
                onBack = onBack,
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
            item {
                GroupedCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            if (hostInput.isEmpty()) {
                                Text(
                                    text = l10n("Add hostname (e.g. *.apple.com)", "添加主机名（如 *.apple.com）"),
                                    fontSize = 14.sp,
                                    color = colors.tertiaryText,
                                )
                            }
                            BasicTextField(
                                value = hostInput,
                                onValueChange = { hostInput = it },
                                singleLine = true,
                                textStyle = TextStyle(
                                    fontSize = 14.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = colors.primaryText,
                                ),
                                cursorBrush = SolidColor(colors.accentBlue),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(modifier = Modifier.width(10.dp))
                        val canAdd = hostInput.isNotBlank()
                        Text(
                            text = l10n("Add", "添加"),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (canAdd) colors.accentBlue else colors.tertiaryText,
                            modifier = Modifier.clickable(enabled = canAdd) {
                                val clean = hostInput.trim()
                                if (clean !in hostnames) {
                                    val updated = hostnames + clean
                                    hostnames = updated
                                    store.saveHostnames(updated, profileId)
                                    prefs.notifyProfileUpdated()
                                }
                                hostInput = ""
                            },
                        )
                    }
                }
            }
            if (hostnames.isEmpty()) {
                item {
                    EmptyPlaceholderBox(
                        icon = Icons.Default.Public,
                        title = l10n("No Hostnames", "暂无解密域名"),
                        subtitle = l10n("Add domains or wildcard patterns like *.example.com.", "添加需要 HTTPS 解密的域名或通配符（如 *.example.com）。"),
                    )
                }
            } else {
                item {
                    GroupedCard {
                        hostnames.forEachIndexed { idx, host ->
                            if (idx > 0) CardDivider()
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(host, fontSize = 15.sp, fontFamily = FontFamily.Monospace, color = colors.primaryText, modifier = Modifier.weight(1f))
                                IconButton(onClick = {
                                    val updated = hostnames.toMutableList().also { it.removeAt(idx) }
                                    hostnames = updated
                                    store.saveHostnames(updated, profileId)
                                    prefs.notifyProfileUpdated()
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = null, tint = colors.red, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
            item {
                SectionFooter(
                    l10n(
                        "Saved locally per profile. Note: The bundled sing-box core does not perform HTTPS MitM decryption.",
                        "按配置文件本地保存。注：当前内置 sing-box 内核不执行运行时 HTTPS MitM 解密。",
                    ),
                )
            }
        }
    }
}

@Composable
fun RewriteRulesScreen(
    profileId: Long,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { SurgeStyleStore.getInstance(context) }
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val colors = SurgeTheme.colors

    var rules by remember(profileId) { mutableStateOf(store.rewriteRules(profileId)) }
    var showAdd by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Rewrite Rules", "重写规则"),
                onBack = onBack,
                actions = {
                    IconButton(onClick = { showAdd = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = colors.accentBlue)
                    }
                },
            )
        },
    ) { padding ->
        if (rules.isEmpty()) {
            EmptyPlaceholderBox(
                icon = Icons.Default.Edit,
                title = l10n("No Rewrite Rules", "暂无重写规则"),
                modifier = Modifier.padding(padding),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(rules, key = { it.id }) { rule ->
                    GroupedCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    BadgePill(text = rule.type.raw.uppercase())
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(rule.pattern, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.primaryText)
                                }
                                if (rule.target.isNotEmpty()) {
                                    Text("-> ${rule.target}", fontSize = 12.sp, color = colors.secondaryText)
                                }
                            }
                            IosSwitch(
                                checked = rule.enabled,
                                onCheckedChange = { checked ->
                                    val updated = rules.map { if (it.id == rule.id) it.copy(enabled = checked) else it }
                                    rules = updated
                                    store.saveRewriteRules(updated, profileId)
                                    prefs.notifyProfileUpdated()
                                },
                            )
                            IconButton(onClick = {
                                val updated = rules.filterNot { it.id == rule.id }
                                rules = updated
                                store.saveRewriteRules(updated, profileId)
                                prefs.notifyProfileUpdated()
                            }) {
                                Icon(Icons.Default.Delete, contentDescription = null, tint = colors.red, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
                item {
                    SectionFooter(
                        l10n(
                            "Saved locally per profile. Note: The bundled sing-box core does not execute HTTP rewrite or script rules.",
                            "按配置文件本地保存。注：当前内置 sing-box 内核不执行运行时 HTTP 重写或脚本规则。",
                        ),
                    )
                }
            }
        }
    }

    if (showAdd) {
        var pattern by remember { mutableStateOf("") }
        var target by remember { mutableStateOf("") }
        var type by remember { mutableStateOf(RewriteRuleType.REDIRECT_302) }
        var showTypeMenu by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(l10n("Add Rewrite Rule", "添加重写规则")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { showTypeMenu = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(l10n(type.labelEn, type.labelZh))
                    }
                    DropdownMenu(expanded = showTypeMenu, onDismissRequest = { showTypeMenu = false }) {
                        RewriteRuleType.entries.forEach { t ->
                            DropdownMenuItem(
                                text = { Text(l10n(t.labelEn, t.labelZh)) },
                                onClick = { type = t; showTypeMenu = false },
                            )
                        }
                    }
                    OutlinedTextField(value = pattern, onValueChange = { pattern = it }, label = { Text("URL Regex Pattern") }, singleLine = true)
                    OutlinedTextField(value = target, onValueChange = { target = it }, label = { Text(l10n("Target / Action", "目标 URL 或动作")) }, singleLine = true)
                }
            },
            confirmButton = {
                Button(enabled = pattern.isNotBlank(), onClick = {
                    val updated = rules + RewriteRuleItem(pattern = pattern.trim(), type = type, target = target.trim())
                    rules = updated
                    store.saveRewriteRules(updated, profileId)
                    prefs.notifyProfileUpdated()
                    showAdd = false
                }) { Text(l10n("Add", "添加")) }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text(l10n("Cancel", "取消")) } },
        )
    }
}

@Composable
fun RewriteHistoryScreen(
    profileId: Long,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { SurgeStyleStore.getInstance(context) }
    val colors = SurgeTheme.colors
    var history by remember(profileId) { mutableStateOf(store.rewriteHistory(profileId)) }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Rewrite Records", "重写记录"),
                onBack = onBack,
                actions = {
                    IconButton(onClick = {
                        store.clearRewriteHistory(profileId)
                        history = emptyList()
                    }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = colors.red)
                    }
                },
            )
        },
    ) { padding ->
        if (history.isEmpty()) {
            EmptyPlaceholderBox(
                icon = Icons.Default.History,
                title = l10n("No Rewrite Records", "暂无重写触发记录"),
                subtitle = l10n(
                    "Note: The bundled sing-box core does not perform HTTPS MitM decryption or HTTP rewrite interception, so no runtime records are generated.",
                    "注：当前内置 sing-box 内核不执行运行时 HTTPS MitM 解密与 HTTP 重写拦截，因此不会产生触发记录。",
                ),
                modifier = Modifier.padding(padding),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(history, key = { it.id }) { item ->
                    GroupedCard(contentPadding = PaddingValues(14.dp)) {
                        Text(item.url, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = colors.primaryText)
                        Text("${item.action} · ${item.rulePattern}", fontSize = 12.sp, color = colors.secondaryText)
                    }
                }
            }
        }
    }
}

@Composable
fun ModulesListScreen(
    profileId: Long,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val store = remember { SurgeStyleStore.getInstance(context) }
    val prefs = remember { SharedPreferencesStore.getInstance(context) }
    val colors = SurgeTheme.colors
    var modules by remember(profileId) { mutableStateOf(store.modules(profileId)) }
    var showAdd by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = colors.groupedBackground,
        topBar = {
            SurgeTopBar(
                title = l10n("Modules", "模块管理"),
                onBack = onBack,
                actions = {
                    IconButton(onClick = { showAdd = true }) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = colors.accentBlue)
                    }
                },
            )
        },
    ) { padding ->
        if (modules.isEmpty()) {
            EmptyPlaceholderBox(
                icon = Icons.Default.Extension,
                title = l10n("No Modules", "暂无扩展模块"),
                modifier = Modifier.padding(padding),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(modules, key = { it.id }) { mod ->
                    GroupedCard {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(mod.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = colors.primaryText)
                                if (mod.sourceURL.isNotEmpty()) {
                                    Text(mod.sourceURL, fontSize = 12.sp, color = colors.secondaryText)
                                }
                            }
                            IosSwitch(
                                checked = mod.enabled,
                                onCheckedChange = { checked ->
                                    val updated = modules.map { if (it.id == mod.id) it.copy(enabled = checked) else it }
                                    modules = updated
                                    store.saveModules(updated, profileId)
                                    prefs.notifyProfileUpdated()
                                },
                            )
                            IconButton(onClick = {
                                val updated = modules.filterNot { it.id == mod.id }
                                modules = updated
                                store.saveModules(updated, profileId)
                                prefs.notifyProfileUpdated()
                            }) {
                                Icon(Icons.Default.Delete, contentDescription = null, tint = colors.red, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        var name by remember { mutableStateOf("") }
        var sourceUrl by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(l10n("Add Module", "添加模块")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(l10n("Name", "名称")) }, singleLine = true)
                    OutlinedTextField(value = sourceUrl, onValueChange = { sourceUrl = it }, label = { Text("URL / Description") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(enabled = name.isNotBlank(), onClick = {
                    val updated = modules + ModuleItem(name = name.trim(), sourceURL = sourceUrl.trim())
                    modules = updated
                    store.saveModules(updated, profileId)
                    prefs.notifyProfileUpdated()
                    showAdd = false
                }) { Text(l10n("Add", "添加")) }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text(l10n("Cancel", "取消")) } },
        )
    }
}
