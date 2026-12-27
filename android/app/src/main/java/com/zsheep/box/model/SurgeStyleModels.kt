package com.zsheep.box.model

import android.content.Context
import android.util.Base64
import com.zsheep.box.subnet.SubnetPolicyStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Date
import java.util.UUID

@Serializable
data class MitMSettings(
    val enabled: Boolean = false,
    val hostnames: List<String> = emptyList(),
    val caCommonName: String = "sing-box Local CA",
    val caFingerprint: String = "",
    val caCreatedAtMs: Long? = null,
    val caCertPEM: String? = null,
    val caKeyPEM: String? = null,
) {
    val hasCertificate: Boolean
        get() = !caCertPEM.isNullOrEmpty()
}

@Serializable
enum class RewriteRuleType(val raw: String, val labelEn: String, val labelZh: String) {
    REDIRECT_302("302", "302 Redirect", "302 重定向"),
    REDIRECT_307("307", "307 Redirect", "307 重定向"),
    HEADER("header", "Header", "请求头"),
    REJECT("reject", "Reject", "拒绝"),
    SCRIPT("script", "Script", "脚本"),
}

@Serializable
data class RewriteRuleItem(
    val id: String = UUID.randomUUID().toString(),
    val pattern: String = "",
    val type: RewriteRuleType = RewriteRuleType.REDIRECT_302,
    val target: String = "",
    val enabled: Boolean = true,
    val note: String = "",
)

@Serializable
data class RewriteHistoryItem(
    val id: String = UUID.randomUUID().toString(),
    val timestampMs: Long = System.currentTimeMillis(),
    val url: String,
    val rulePattern: String,
    val action: String,
)

@Serializable
data class ModuleItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val sourceURL: String = "",
    val description: String = "",
    val enabled: Boolean = true,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

data class ExternalControllerConfig(
    val enabled: Boolean = false,
    val address: String = "127.0.0.1:9090",
    val secret: String = "",
    val externalUI: String = "",
)

data class ProfileVisualSummary(
    val proxiesCount: Int = 0,
    val groupsCount: Int = 0,
    val rulesCount: Int = 0,
    val ruleSetsCount: Int = 0,
    val hostnamesCount: Int = 0,
    val rewritesCount: Int = 0,
    val modulesCount: Int = 0,
)

data class VisualOutboundItem(
    val tag: String,
    val type: String,
    val server: String,
    val serverPort: Int,
    val rawObject: JSONObject,
)

@Serializable
data class GroupEditorMetadata(
    val icon: String = "",
    val includeRegex: String = "",
    val excludeRegex: String = "",
    val useAllProxies: Boolean = false,
    val selectedGroupTags: List<String> = emptyList(),
    val selectedProxyTags: List<String> = emptyList(),
    val tolerance: Int = 50,
)

object GroupOutboundFilterHelper {
    fun validateRegex(pattern: String) {
        val trimmed = pattern.trim()
        if (trimmed.isNotEmpty()) {
            Regex(trimmed)
        }
    }

    fun filter(
        tags: List<String>,
        includeRegex: String,
        excludeRegex: String,
    ): List<String> {
        val inc = includeRegex.trim().takeIf { it.isNotEmpty() }?.let { Regex(it) }
        val exc = excludeRegex.trim().takeIf { it.isNotEmpty() }?.let { Regex(it) }
        return tags.filter { tag ->
            if (inc != null && !inc.containsMatchIn(tag)) return@filter false
            if (exc != null && exc.containsMatchIn(tag)) return@filter false
            true
        }
    }

    fun resolveOutbounds(
        metadata: GroupEditorMetadata,
        allProxyTags: List<String>,
        currentGroupTag: String,
    ): List<String> {
        val candidates = if (metadata.useAllProxies) allProxyTags else metadata.selectedProxyTags
        val filteredProxies = filter(
            tags = candidates,
            includeRegex = metadata.includeRegex,
            excludeRegex = metadata.excludeRegex,
        )
        val seen = HashSet<String>()
        val result = ArrayList<String>()
        for (raw in metadata.selectedGroupTags + filteredProxies) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed == currentGroupTag) continue
            if (seen.add(trimmed)) {
                result.add(trimmed)
            }
        }
        return result
    }
}

data class VisualGroupItem(
    val tag: String,
    val type: String,
    val outbounds: List<String>,
    val defaultOutbound: String = "",
    val url: String = "",
    val interval: String = "",
    val tolerance: Int = 50,
    val interruptExistConnections: Boolean = false,
    val isSubnetGroup: Boolean = false,
    val rawObject: JSONObject = JSONObject(),
)

data class RouteRuleConditionDraft(
    val id: String = UUID.randomUUID().toString(),
    val key: String = "rule_set",
    val values: List<String> = emptyList(),
    val boolValue: Boolean = true,
)

object RouteRuleConditionCatalog {
    val supportedKeys: List<String> = listOf(
        "rule_set",
        "domain",
        "domain_suffix",
        "domain_keyword",
        "domain_regex",
        "ip_cidr",
        "source_ip_cidr",
        "port",
        "source_port",
        "process_name",
        "package_name",
        "protocol",
        "network",
        "clash_mode",
        "ip_is_private",
        "source_ip_is_private",
        "rule_set_ip_cidr_match_source",
    )

    val booleanKeys: Set<String> = setOf(
        "ip_is_private",
        "source_ip_is_private",
        "rule_set_ip_cidr_match_source",
        "rule_set_ipcidr_match_source",
        "rule_set_ip_cidr_accept_empty",
    )

    val integerArrayKeys: Set<String> = setOf("port", "source_port")
    val integerScalarKeys: Set<String> = setOf("ip_version")
    val scalarStringKeys: Set<String> = setOf("clash_mode", "network")
}

data class VisualRouteRuleItem(
    val index: Int,
    val summaryTitle: String,
    val summarySubtitle: String,
    val badgeText: String,
    val outbound: String,
    val rawJSON: String,
    val rawObject: JSONObject,
)

data class VisualRuleSetItem(
    val tag: String,
    val type: String,
    val format: String,
    val pathOrURL: String,
    val downloadDetour: String = "",
    val updateInterval: String = "",
    val rawObject: JSONObject = JSONObject(),
)

@Serializable
private data class ProfileAdvancedBundle(
    var mitm: MitMSettings = MitMSettings(),
    var rewriteRules: List<RewriteRuleItem> = emptyList(),
    var rewriteHistory: List<RewriteHistoryItem> = emptyList(),
    var modules: List<ModuleItem> = emptyList(),
    var groupMetadata: Map<String, GroupEditorMetadata> = emptyMap(),
)

@Serializable
private data class AdvancedRootFile(
    var profiles: MutableMap<String, ProfileAdvancedBundle> = mutableMapOf(),
    var globalMitM: MitMSettings = MitMSettings(),
)

class SurgeStyleStore private constructor(context: Context) {
    private val lock = Any()
    private val file = File(context.filesDir, "advanced_features.json")
    private val keyPrefs = context.applicationContext.getSharedPreferences("mitm_ca_secure", Context.MODE_PRIVATE)
    private val jsonCodec = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun loadRootLocked(): AdvancedRootFile {
        if (!file.exists()) return AdvancedRootFile()
        return runCatching {
            jsonCodec.decodeFromString<AdvancedRootFile>(file.readText(Charsets.UTF_8))
        }.getOrElse { AdvancedRootFile() }
    }

    private fun saveRootLocked(root: AdvancedRootFile) {
        val sanitizedProfiles = root.profiles.mapValues { (_, bundle) ->
            bundle.copy(mitm = bundle.mitm.copy(caKeyPEM = null))
        }.toMutableMap()
        val sanitized = root.copy(
            profiles = sanitizedProfiles,
            globalMitM = root.globalMitM.copy(caKeyPEM = null),
        )
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(jsonCodec.encodeToString(sanitized), Charsets.UTF_8)
        tmp.renameTo(file)
    }

    fun mitmSettings(profileId: Long): MitMSettings = synchronized(lock) {
        val root = loadRootLocked()
        var settings = root.profiles[profileId.toString()]?.mitm ?: MitMSettings()
        if (!settings.hasCertificate && root.globalMitM.hasCertificate) {
            settings = settings.copy(
                caCommonName = root.globalMitM.caCommonName,
                caFingerprint = root.globalMitM.caFingerprint,
                caCreatedAtMs = root.globalMitM.caCreatedAtMs,
                caCertPEM = root.globalMitM.caCertPEM,
            )
        }
        val keyPEM = keyPrefs.getString(KEY_CA_PEM, null)
        if (settings.hasCertificate && !keyPEM.isNullOrEmpty()) {
            settings = settings.copy(caKeyPEM = keyPEM)
        }
        settings
    }

    fun saveMitMSettings(settings: MitMSettings, profileId: Long) = synchronized(lock) {
        val root = loadRootLocked()
        val k = profileId.toString()
        val bundle = root.profiles[k] ?: ProfileAdvancedBundle()
        val keyPEM = settings.caKeyPEM
        if (!keyPEM.isNullOrEmpty()) {
            keyPrefs.edit().putString(KEY_CA_PEM, keyPEM).apply()
        } else if (!settings.hasCertificate && settings.caFingerprint.isEmpty()) {
            keyPrefs.edit().remove(KEY_CA_PEM).apply()
        }
        val stored = settings.copy(caKeyPEM = null)
        bundle.mitm = stored
        root.profiles[k] = bundle
        if (stored.hasCertificate || (settings.caFingerprint.isEmpty() && settings.caCertPEM == null)) {
            root.globalMitM = stored
        }
        saveRootLocked(root)
    }

    fun saveHostnames(hostnames: List<String>, profileId: Long) = synchronized(lock) {
        val root = loadRootLocked()
        val k = profileId.toString()
        val bundle = root.profiles[k] ?: ProfileAdvancedBundle()
        bundle.mitm = bundle.mitm.copy(hostnames = hostnames)
        root.profiles[k] = bundle
        saveRootLocked(root)
    }

    fun rewriteRules(profileId: Long): List<RewriteRuleItem> = synchronized(lock) {
        loadRootLocked().profiles[profileId.toString()]?.rewriteRules ?: emptyList()
    }

    fun saveRewriteRules(rules: List<RewriteRuleItem>, profileId: Long) = synchronized(lock) {
        val root = loadRootLocked()
        val k = profileId.toString()
        val bundle = root.profiles[k] ?: ProfileAdvancedBundle()
        bundle.rewriteRules = rules
        root.profiles[k] = bundle
        saveRootLocked(root)
    }

    fun rewriteHistory(profileId: Long): List<RewriteHistoryItem> = synchronized(lock) {
        loadRootLocked().profiles[profileId.toString()]?.rewriteHistory ?: emptyList()
    }

    fun clearRewriteHistory(profileId: Long) = synchronized(lock) {
        val root = loadRootLocked()
        val k = profileId.toString()
        val bundle = root.profiles[k] ?: ProfileAdvancedBundle()
        bundle.rewriteHistory = emptyList()
        root.profiles[k] = bundle
        saveRootLocked(root)
    }

    fun modules(profileId: Long): List<ModuleItem> = synchronized(lock) {
        loadRootLocked().profiles[profileId.toString()]?.modules ?: emptyList()
    }

    fun saveModules(modules: List<ModuleItem>, profileId: Long) = synchronized(lock) {
        val root = loadRootLocked()
        val k = profileId.toString()
        val bundle = root.profiles[k] ?: ProfileAdvancedBundle()
        bundle.modules = modules
        root.profiles[k] = bundle
        saveRootLocked(root)
    }

    fun groupMetadata(profileId: Long): Map<String, GroupEditorMetadata> = synchronized(lock) {
        loadRootLocked().profiles[profileId.toString()]?.groupMetadata ?: emptyMap()
    }

    fun metadata(groupTag: String, profileId: Long): GroupEditorMetadata? = synchronized(lock) {
        loadRootLocked().profiles[profileId.toString()]?.groupMetadata?.get(groupTag)
    }

    fun saveGroupMetadata(
        metadata: GroupEditorMetadata,
        groupTag: String,
        originalTag: String?,
        profileId: Long,
    ) = synchronized(lock) {
        val root = loadRootLocked()
        val k = profileId.toString()
        val bundle = root.profiles[k] ?: ProfileAdvancedBundle()
        val mutable = bundle.groupMetadata.toMutableMap()
        if (originalTag != null && originalTag != groupTag) {
            mutable.remove(originalTag)
        }
        mutable[groupTag] = metadata
        bundle.groupMetadata = mutable
        root.profiles[k] = bundle
        saveRootLocked(root)
    }

    fun deleteGroupMetadata(groupTag: String, profileId: Long) = synchronized(lock) {
        val root = loadRootLocked()
        val k = profileId.toString()
        val bundle = root.profiles[k] ?: return@synchronized
        val mutable = bundle.groupMetadata.toMutableMap()
        mutable.remove(groupTag)
        bundle.groupMetadata = mutable
        root.profiles[k] = bundle
        saveRootLocked(root)
    }

    fun deleteData(profileId: Long) = synchronized(lock) {
        val root = loadRootLocked()
        if (root.profiles.remove(profileId.toString()) != null) {
            saveRootLocked(root)
        }
    }

    companion object {
        private const val KEY_CA_PEM = "global_ca_key_pem"

        @Volatile
        private var INSTANCE: SurgeStyleStore? = null

        fun getInstance(context: Context): SurgeStyleStore =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: SurgeStyleStore(context.applicationContext).also { INSTANCE = it }
            }
    }
}

object ConfigJSONHelper {
    private val groupTypes = setOf("selector", "urltest")
    private val builtinOutboundTypes = setOf("direct", "block", "dns")

    fun parseRoot(rawJSON: String): JSONObject? =
        runCatching { JSONObject(rawJSON) }.getOrNull()

    fun serializeRoot(root: JSONObject): String =
        root.toString(2).replace("\\/", "/")

    fun summary(
        rawJSON: String,
        profileId: Long,
        surgeStore: SurgeStyleStore,
        subnetStore: SubnetPolicyStore,
    ): ProfileVisualSummary {
        val root = parseRoot(rawJSON) ?: JSONObject()
        val outbounds = root.optJSONArray("outbounds") ?: JSONArray()
        var proxiesCount = 0
        val jsonGroupTags = HashSet<String>()
        for (i in 0 until outbounds.length()) {
            val obj = outbounds.optJSONObject(i) ?: continue
            val type = obj.optString("type", "").lowercase()
            if (type in groupTypes) {
                val tag = obj.optString("tag", "")
                if (tag.isNotEmpty()) jsonGroupTags.add(tag)
            } else if (type !in builtinOutboundTypes && type.isNotEmpty()) {
                proxiesCount++
            }
        }
        val subnetTags = subnetStore.enabledGroupTags(profileId)
        val groupsCount = (jsonGroupTags + subnetTags).size

        val route = root.optJSONObject("route")
        val rulesCount = route?.optJSONArray("rules")?.length() ?: 0
        val ruleSetsCount = route?.optJSONArray("rule_set")?.length() ?: 0

        val mitm = surgeStore.mitmSettings(profileId)
        val rewritesCount = surgeStore.rewriteRules(profileId).size
        val modulesCount = surgeStore.modules(profileId).size

        return ProfileVisualSummary(
            proxiesCount = proxiesCount,
            groupsCount = groupsCount,
            rulesCount = rulesCount,
            ruleSetsCount = ruleSetsCount,
            hostnamesCount = mitm.hostnames.size,
            rewritesCount = rewritesCount,
            modulesCount = modulesCount,
        )
    }

    fun proxies(rawJSON: String): List<VisualOutboundItem> {
        val root = parseRoot(rawJSON) ?: return emptyList()
        val outbounds = root.optJSONArray("outbounds") ?: return emptyList()
        val result = ArrayList<VisualOutboundItem>()
        for (i in 0 until outbounds.length()) {
            val obj = outbounds.optJSONObject(i) ?: continue
            val type = obj.optString("type", "")
            val lower = type.lowercase()
            if (lower in groupTypes || lower in builtinOutboundTypes) continue
            val tag = obj.optString("tag", "")
            if (tag.isEmpty()) continue
            result.add(
                VisualOutboundItem(
                    tag = tag,
                    type = type,
                    server = obj.optString("server", ""),
                    serverPort = obj.optInt("server_port", 0),
                    rawObject = obj,
                ),
            )
        }
        return result
    }

    fun groups(
        rawJSON: String,
        profileId: Long,
        subnetStore: SubnetPolicyStore,
    ): List<VisualGroupItem> {
        val subnetGroups = subnetStore.groups(profileId)
        val subnetTags = subnetGroups.mapTo(HashSet()) { it.tag }
        val result = ArrayList<VisualGroupItem>()

        val root = parseRoot(rawJSON)
        val outbounds = root?.optJSONArray("outbounds")
        if (outbounds != null) {
            for (i in 0 until outbounds.length()) {
                val obj = outbounds.optJSONObject(i) ?: continue
                val type = obj.optString("type", "").lowercase()
                if (type !in groupTypes) continue
                val tag = obj.optString("tag", "")
                if (tag.isEmpty() || tag in subnetTags) continue
                result.add(
                    VisualGroupItem(
                        tag = tag,
                        type = type,
                        outbounds = obj.optJSONArray("outbounds").toStringList(),
                        defaultOutbound = obj.optString("default", ""),
                        url = obj.optString("url", ""),
                        interval = obj.optString("interval", ""),
                        tolerance = obj.optInt("tolerance", 50),
                        interruptExistConnections = obj.optBoolean("interrupt_exist_connections", false),
                        isSubnetGroup = false,
                        rawObject = obj,
                    ),
                )
            }
        }
        for (sg in subnetGroups) {
            result.add(
                VisualGroupItem(
                    tag = sg.tag,
                    type = "subnet",
                    outbounds = sg.allCandidateOutbounds,
                    defaultOutbound = sg.defaultOutbound,
                    interruptExistConnections = sg.interruptExistConnections,
                    isSubnetGroup = true,
                    rawObject = JSONObject(),
                ),
            )
        }
        return result
    }

    fun routeRules(rawJSON: String): List<VisualRouteRuleItem> {
        val root = parseRoot(rawJSON) ?: return emptyList()
        val rules = root.optJSONObject("route")?.optJSONArray("rules") ?: return emptyList()
        val list = ArrayList<VisualRouteRuleItem>(rules.length())
        for (i in 0 until rules.length()) {
            val rule = rules.optJSONObject(i) ?: continue
            val outbound = rule.optString("outbound", "").ifEmpty { rule.optString("action", "-") }
            val conditions = extractRuleConditions(rule)
            val title = describeRuleTitle(rule, conditions)
            val badge = describeRuleBadge(rule, conditions)
            val subtitle = describeRuleSubtitle(rule)
            list.add(
                VisualRouteRuleItem(
                    index = i,
                    summaryTitle = title,
                    summarySubtitle = subtitle,
                    badgeText = badge,
                    outbound = outbound,
                    rawJSON = serializeRoot(rule),
                    rawObject = rule,
                ),
            )
        }
        return list
    }

    fun routeFinal(rawJSON: String): String =
        parseRoot(rawJSON)?.optJSONObject("route")?.optString("final", "") ?: ""

    private val ruleStructuralKeys = setOf(
        "outbound", "action", "invert", "outboundTag", "type", "mode", "rules", "method",
        "no_drop", "timeout", "override_address", "override_port", "network_strategy",
        "fallback_delay", "udp_disable_domain_unmapping", "udp_connect", "udp_timeout",
        "tls_fragment", "tls_fragment_fallback_delay", "tls_record_fragment", "sniffer",
        "strategy", "disable_cache", "rewrite_ttl", "client_subnet", "server",
    )

    fun extractRuleConditions(rule: JSONObject): List<RouteRuleConditionDraft> {
        val orderedKeys = RouteRuleConditionCatalog.supportedKeys.filter { rule.has(it) }.toMutableList()
        val extraKeys = rule.keys().asSequence().sorted().filter {
            it !in ruleStructuralKeys && it !in orderedKeys
        }
        orderedKeys.addAll(extraKeys)

        val result = ArrayList<RouteRuleConditionDraft>()
        for (key in orderedKeys) {
            val rawVal = rule.opt(key) ?: continue
            when {
                RouteRuleConditionCatalog.booleanKeys.contains(key) || rawVal is Boolean -> {
                    val b = (rawVal as? Boolean) ?: false
                    result.add(RouteRuleConditionDraft(key = key, values = listOf(b.toString()), boolValue = b))
                }
                rawVal is JSONArray -> {
                    val values = rawVal.toStringList()
                    result.add(RouteRuleConditionDraft(key = key, values = values))
                }
                else -> {
                    val str = rawVal.toString()
                    result.add(RouteRuleConditionDraft(key = key, values = if (str.isEmpty()) emptyList() else listOf(str)))
                }
            }
        }
        return result
    }

    fun buildRuleObject(
        base: JSONObject,
        conditions: List<RouteRuleConditionDraft>,
        outboundTag: String,
    ): JSONObject {
        val obj = JSONObject(base.toString())
        for (key in RouteRuleConditionCatalog.supportedKeys) {
            obj.remove(key)
        }
        val toRemove = obj.keys().asSequence().filter { it !in ruleStructuralKeys }.toList()
        for (key in toRemove) obj.remove(key)

        for (cond in conditions) {
            val key = cond.key.trim()
            if (key.isEmpty()) continue
            when {
                key in RouteRuleConditionCatalog.booleanKeys -> obj.put(key, cond.boolValue)
                key in RouteRuleConditionCatalog.integerScalarKeys -> {
                    cond.values.firstOrNull()?.trim()?.toIntOrNull()?.let { obj.put(key, it) }
                }
                key in RouteRuleConditionCatalog.integerArrayKeys -> {
                    val ints = cond.values.mapNotNull { it.trim().toIntOrNull() }
                    if (ints.isNotEmpty()) obj.put(key, JSONArray(ints))
                }
                key in RouteRuleConditionCatalog.scalarStringKeys -> {
                    val first = cond.values.firstOrNull()
                    if (!first.isNullOrEmpty()) {
                        if (cond.values.size == 1 || key == "clash_mode") {
                            obj.put(key, first)
                        } else {
                            obj.put(key, JSONArray(cond.values))
                        }
                    }
                }
                cond.values.isNotEmpty() -> obj.put(key, JSONArray(cond.values))
            }
        }

        val trimmed = outboundTag.trim()
        val existingAction = obj.optString("action", "")
        when {
            trimmed.isEmpty() -> if (!obj.has("action")) obj.remove("outbound")
            existingAction.isNotEmpty() && existingAction != "route" && trimmed == existingAction -> {
                obj.remove("outbound")
            }
            else -> {
                obj.remove("action")
                obj.put("outbound", trimmed)
            }
        }
        return obj
    }

    private fun describeRuleBadge(rule: JSONObject, conditions: List<RouteRuleConditionDraft>): String {
        conditions.firstOrNull()?.let { return it.key.uppercase() }
        val keys = rule.keys().asSequence().filter { it != "outbound" && it != "action" }.sorted().toList()
        return keys.firstOrNull()?.uppercase() ?: "RULE"
    }

    private fun describeRuleTitle(rule: JSONObject, conditions: List<RouteRuleConditionDraft>): String {
        conditions.firstOrNull()?.let { first ->
            if (first.key in RouteRuleConditionCatalog.booleanKeys) {
                return "${first.key}: ${first.boolValue}"
            }
            if (first.values.isNotEmpty()) return first.values.joinToString(",")
            return first.key
        }
        val keys = rule.keys().asSequence().filter { it != "outbound" && it != "action" }.sorted().toList()
        return if (keys.isEmpty()) "Match Rule" else keys.joinToString(", ")
    }

    private fun describeRuleSubtitle(rule: JSONObject): String {
        val parts = ArrayList<String>()
        val net = rule.optString("network", "")
        if (net.isNotEmpty()) parts.add(net.uppercase())
        val inbound = rule.optJSONArray("inbound").toStringList()
        if (inbound.isNotEmpty()) parts.add("in: ${inbound.joinToString(",")}")
        val ports = rule.optJSONArray("port").toStringList()
        if (ports.isNotEmpty()) parts.add("port: ${ports.joinToString(",")}")
        return parts.joinToString(" · ")
    }

    fun ruleSets(rawJSON: String): List<VisualRuleSetItem> {
        val list = parseRoot(rawJSON)?.optJSONObject("route")?.optJSONArray("rule_set") ?: return emptyList()
        val result = ArrayList<VisualRuleSetItem>(list.length())
        for (i in 0 until list.length()) {
            val obj = list.optJSONObject(i) ?: continue
            val tag = obj.optString("tag", "")
            if (tag.isEmpty()) continue
            result.add(
                VisualRuleSetItem(
                    tag = tag,
                    type = obj.optString("type", "remote"),
                    format = obj.optString("format", "binary"),
                    pathOrURL = obj.optString("url", "").ifEmpty { obj.optString("path", "") },
                    downloadDetour = obj.optString("download_detour", ""),
                    updateInterval = obj.optString("update_interval", ""),
                    rawObject = obj,
                ),
            )
        }
        return result
    }

    fun upsertRuleSet(item: VisualRuleSetItem, originalTag: String?, rawJSON: String): String {
        val root = parseRoot(rawJSON) ?: throw IllegalArgumentException("Invalid profile JSON.")
        val route = root.optJSONObject("route") ?: JSONObject().also { root.put("route", it) }
        val list = route.optJSONArray("rule_set") ?: JSONArray().also { route.put("rule_set", it) }
        val obj = JSONObject(item.rawObject.toString()).apply {
            put("tag", item.tag)
            put("type", item.type)
            put("format", item.format)
            if (item.type == "local") {
                put("path", item.pathOrURL)
                remove("url")
                remove("download_detour")
                remove("update_interval")
            } else {
                put("url", item.pathOrURL)
                remove("path")
                if (item.downloadDetour.isEmpty()) remove("download_detour") else put("download_detour", item.downloadDetour)
                if (item.updateInterval.isEmpty()) remove("update_interval") else put("update_interval", item.updateInterval)
            }
        }
        var replaced = false
        for (i in 0 until list.length()) {
            val existingTag = list.optJSONObject(i)?.optString("tag")
            if ((originalTag != null && existingTag == originalTag) || existingTag == item.tag) {
                list.put(i, obj)
                replaced = true
                break
            }
        }
        if (!replaced) list.put(obj)
        route.put("rule_set", list)
        root.put("route", route)
        return serializeRoot(root)
    }

    fun externalController(rawJSON: String): ExternalControllerConfig {
        val clashApi = parseRoot(rawJSON)
            ?.optJSONObject("experimental")
            ?.optJSONObject("clash_api")
            ?: return ExternalControllerConfig()
        val addr = clashApi.optString("external_controller", "")
        return ExternalControllerConfig(
            enabled = addr.isNotEmpty(),
            address = addr.ifEmpty { "127.0.0.1:9090" },
            secret = clashApi.optString("secret", ""),
            externalUI = clashApi.optString("external_ui", ""),
        )
    }

    fun saveExternalController(config: ExternalControllerConfig, rawJSON: String): String {
        val root = parseRoot(rawJSON) ?: throw IllegalArgumentException("Invalid profile JSON.")
        val exp = root.optJSONObject("experimental") ?: JSONObject()
        val clashApi = exp.optJSONObject("clash_api") ?: JSONObject()
        if (config.enabled) {
            clashApi.put("external_controller", config.address.trim().ifEmpty { "127.0.0.1:9090" })
            val secret = config.secret.trim()
            if (secret.isEmpty()) clashApi.remove("secret") else clashApi.put("secret", secret)
            val ui = config.externalUI.trim()
            if (ui.isEmpty()) clashApi.remove("external_ui") else clashApi.put("external_ui", ui)
        } else {
            clashApi.remove("external_controller")
            clashApi.remove("secret")
            clashApi.remove("external_ui")
        }
        if (clashApi.length() == 0) exp.remove("clash_api") else exp.put("clash_api", clashApi)
        if (exp.length() == 0) root.remove("experimental") else root.put("experimental", exp)
        return serializeRoot(root)
    }
}

object MitMCACertificateGenerator {
    data class GeneratedCA(
        val certPEM: String,
        val keyPEM: String,
        val fingerprint: String,
        val createdAtMs: Long,
    )

    fun generate(commonName: String = "sing-box Local CA"): GeneratedCA {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val pair = kpg.generateKeyPair()

        val now = System.currentTimeMillis()
        val notBefore = Date(now - 24L * 3600L * 1000L)
        val notAfter = Date(now + 10L * 365L * 24L * 3600L * 1000L)
        val serial = BigInteger(64, SecureRandom()).abs().max(BigInteger.ONE)
        val issuer = X500Name("CN=$commonName, O=sing-box, C=US")

        val builder = JcaX509v3CertificateBuilder(issuer, serial, notBefore, notAfter, issuer, pair.public)
        builder.addExtension(Extension.basicConstraints, true, BasicConstraints(true))
        builder.addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign))

        val signer = JcaContentSignerBuilder("SHA256WithRSAEncryption").build(pair.private)
        val cert = JcaX509CertificateConverter().getCertificate(builder.build(signer))
        val certDer = cert.encoded
        val digest = MessageDigest.getInstance("SHA-256").digest(certDer)
        val fingerprint = digest.joinToString(":") { "%02X".format(it) }

        val certPEM = wrapPem("CERTIFICATE", certDer)
        val keyPEM = wrapPem("PRIVATE KEY", pair.private.encoded)
        return GeneratedCA(
            certPEM = certPEM,
            keyPEM = keyPEM,
            fingerprint = fingerprint,
            createdAtMs = now,
        )
    }

    private fun wrapPem(label: String, bytes: ByteArray): String {
        val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP).chunked(64).joinToString("\n")
        return "-----BEGIN $label-----\n$b64\n-----END $label-----\n"
    }
}

fun JSONArray?.toStringList(): List<String> {
    if (this == null) return emptyList()
    val out = ArrayList<String>(length())
    for (i in 0 until length()) {
        val item = opt(i)
        if (item != null && item != JSONObject.NULL) {
            out.add(item.toString())
        }
    }
    return out
}
