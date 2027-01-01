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

data class ProxyEditorDraft(
    val tag: String = "",
    val type: String = "shadowsocks",
    val server: String = "",
    val serverPort: Int = 443,
    val detour: String = "",
    // shadowsocks
    val method: String = "2022-blake3-aes-128-gcm",
    val password: String = "",
    val plugin: String = "",
    val pluginOpts: String = "",
    val network: String = "",
    val udpOverTcp: Boolean = false,
    // vmess / vless
    val uuid: String = "",
    val alterId: Int = 0,
    val security: String = "auto",
    val globalPadding: Boolean = false,
    val authenticatedLength: Boolean = true,
    val flow: String = "",
    val packetEncoding: String = "",
    // hysteria / hysteria2
    val serverPorts: String = "",
    val hopInterval: String = "",
    val upMbps: String = "",
    val downMbps: String = "",
    val obfsType: String = "",
    val obfsPassword: String = "",
    val authStr: String = "",
    val recvWindowConn: String = "",
    val recvWindow: String = "",
    // additional protocols (note: naive is excluded from default CI slim builds)
    val username: String = "",
    val socksVersion: String = "5",
    val httpPath: String = "",
    val anytlsIdleCheckInterval: String = "",
    val anytlsIdleTimeout: String = "",
    val anytlsMinIdleSession: String = "",
    val tuicCongestionControl: String = "bbr",
    val tuicUdpRelayMode: String = "native",
    val tuicUdpOverStream: Boolean = false,
    val tuicZeroRtt: Boolean = false,
    val tuicHeartbeat: String = "",
    val shadowTlsVersion: String = "3",
    val sshUser: String = "",
    val sshPrivateKey: String = "",
    val sshPrivateKeyPassphrase: String = "",
    val sshHostKey: String = "",
    val sshClientVersion: String = "",
    val naiveQuic: Boolean = false,
    val naiveQuicCongestionControl: String = "",
    val naiveInsecureConcurrency: String = "",
    val wgAddress: String = "",
    val wgPrivateKey: String = "",
    val wgMtu: String = "",
    val wgListenPort: String = "",
    val wgPeerAddress: String = "",
    val wgPeerPort: String = "51820",
    val wgPeerPublicKey: String = "",
    val wgPeerPresharedKey: String = "",
    val wgPeerAllowedIps: String = "0.0.0.0/0,::/0",
    val wgPeerKeepalive: String = "",
    val wgPeerReserved: String = "",
    // tls
    val tlsEnabled: Boolean = false,
    val tlsServerName: String = "",
    val tlsInsecure: Boolean = false,
    val tlsAlpn: String = "",
    val utlsEnabled: Boolean = false,
    val utlsFingerprint: String = "chrome",
    val realityEnabled: Boolean = false,
    val realityPublicKey: String = "",
    val realityShortId: String = "",
    val echEnabled: Boolean = false,
    val echConfig: String = "",
    val echQueryServerName: String = "",
    // transport
    val transportType: String = "",
    val transportPath: String = "",
    val transportHost: String = "",
    val transportServiceName: String = "",
)

object ProxyProtocolCatalog {
    val supportedTypes: List<String> = listOf(
        "shadowsocks",
        "vmess",
        "vless",
        "trojan",
        "hysteria",
        "hysteria2",
        "anytls",
        "tuic",
        "socks",
        "http",
        "ssh",
        "shadowtls",
        "naive",
        "wireguard",
    )

    val ssMethods: List<String> = listOf(
        "2022-blake3-aes-128-gcm",
        "2022-blake3-aes-256-gcm",
        "2022-blake3-chacha20-poly1305",
        "aes-128-gcm",
        "aes-256-gcm",
        "chacha20-ietf-poly1305",
        "none",
    )

    val vmessSecurities: List<String> = listOf(
        "auto",
        "aes-128-gcm",
        "chacha20-poly1305",
        "none",
        "zero",
    )

    val vlessFlows: List<String> = listOf(
        "",
        "xtls-rprx-vision",
    )

    val transportTypes: List<String> = listOf(
        "",
        "ws",
        "grpc",
        "http",
        "httpupgrade",
    )

    val utlsFingerprints: List<String> = listOf(
        "chrome",
        "firefox",
        "safari",
        "ios",
        "android",
        "edge",
        "random",
        "randomized",
    )

    val logLevels: List<String> = listOf(
        "trace",
        "debug",
        "info",
        "warn",
        "error",
        "fatal",
        "panic",
    )
}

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
        "inbound",
        "auth_user",
        "wifi_ssid",
        "wifi_bssid",
        "network",
        "ip_version",
        "clash_mode",
        "ip_is_private",
        "source_ip_is_private",
        "rule_set_ip_cidr_match_source",
        "invert",
    )

    val booleanKeys: Set<String> = setOf(
        "ip_is_private",
        "source_ip_is_private",
        "rule_set_ip_cidr_match_source",
        "rule_set_ipcidr_match_source",
        "rule_set_ip_cidr_accept_empty",
        "invert",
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

    private var cachedRoot: AdvancedRootFile? = null
    private var cachedExists: Boolean = false
    private var cachedLastModified: Long = -1L
    private var cachedLength: Long = -1L

    private fun loadRootLocked(): AdvancedRootFile {
        val exists = file.exists()
        val lastModified = if (exists) file.lastModified() else -1L
        val length = if (exists) file.length() else -1L
        val cached = cachedRoot
        if (cached != null &&
            cachedExists == exists &&
            cachedLastModified == lastModified &&
            cachedLength == length
        ) {
            return cached
        }
        if (!exists) {
            val empty = AdvancedRootFile()
            cachedRoot = empty
            cachedExists = false
            cachedLastModified = -1L
            cachedLength = -1L
            return empty
        }
        val decoded = runCatching {
            jsonCodec.decodeFromString<AdvancedRootFile>(file.readText(Charsets.UTF_8))
        }.getOrElse {
            cachedRoot = null
            cachedExists = false
            cachedLastModified = -1L
            cachedLength = -1L
            return AdvancedRootFile()
        }
        cachedRoot = decoded
        cachedExists = true
        cachedLastModified = lastModified
        cachedLength = length
        return decoded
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
        try {
            tmp.writeText(jsonCodec.encodeToString(sanitized), Charsets.UTF_8)
            val renamed = tmp.renameTo(file)
            if (renamed) {
                cachedRoot = sanitized
                cachedExists = true
                cachedLastModified = file.lastModified()
                cachedLength = file.length()
            } else {
                cachedRoot = null
            }
        } catch (err: Throwable) {
            cachedRoot = null
            throw err
        }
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
        val result = ArrayList<VisualOutboundItem>()
        val outbounds = root.optJSONArray("outbounds")
        if (outbounds != null) {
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
        }
        val endpoints = root.optJSONArray("endpoints")
        if (endpoints != null) {
            for (i in 0 until endpoints.length()) {
                val obj = endpoints.optJSONObject(i) ?: continue
                val type = obj.optString("type", "")
                if (type.lowercase() != "wireguard") continue
                val tag = obj.optString("tag", "")
                if (tag.isEmpty()) continue
                val firstPeer = obj.optJSONArray("peers")?.optJSONObject(0)
                result.add(
                    VisualOutboundItem(
                        tag = tag,
                        type = type,
                        server = firstPeer?.optString("address", "").orEmpty(),
                        serverPort = firstPeer?.optInt("port", 0) ?: 0,
                        rawObject = obj,
                    ),
                )
            }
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

    fun extractProxyDraft(obj: JSONObject?): ProxyEditorDraft {
        if (obj == null) return ProxyEditorDraft()
        val type = obj.optString("type", "shadowsocks").lowercase().ifEmpty { "shadowsocks" }
        val tls = obj.optJSONObject("tls")
        val utls = tls?.optJSONObject("utls")
        val reality = tls?.optJSONObject("reality")
        val transport = obj.optJSONObject("transport")
        val headers = transport?.optJSONObject("headers")
        val obfsRaw = obj.opt("obfs")
        val obfsType = when (obfsRaw) {
            is JSONObject -> obfsRaw.optString("type", "")
            is String -> if (obfsRaw.isNotEmpty() && type == "hysteria") "plain" else ""
            else -> ""
        }
        val obfsPassword = when (obfsRaw) {
            is JSONObject -> obfsRaw.optString("password", "")
            is String -> obfsRaw
            else -> ""
        }
        val hostHeader = transport?.optString("host", "").orEmpty().ifEmpty {
            when (val h = headers?.opt("Host")) {
                is JSONArray -> h.toStringList().joinToString(",")
                is String -> h
                else -> ""
            }
        }
        val serverPorts = obj.optJSONArray("server_ports")?.toStringList()?.joinToString(",")
            ?: obj.optString("server_ports", "")
        val alpn = tls?.optJSONArray("alpn")?.toStringList()?.joinToString(",") ?: ""
        val udpRaw = obj.opt("udp_over_tcp")
        val udpOverTcp = when (udpRaw) {
            is Boolean -> udpRaw
            is JSONObject -> udpRaw.optBoolean("enabled", false)
            else -> false
        }
        val ech = tls?.optJSONObject("ech")
        val echConfig = when (val c = ech?.opt("config")) {
            is JSONArray -> c.toStringList().joinToString("\n")
            is String -> c
            else -> ""
        }
        val firstPeer = obj.optJSONArray("peers")?.optJSONObject(0)
        val wgAddr = when (val a = obj.opt("address")) {
            is JSONArray -> a.toStringList().joinToString(",")
            is String -> a
            else -> ""
        }
        val wgAllowed = firstPeer?.optJSONArray("allowed_ips")?.toStringList()?.joinToString(",") ?: "0.0.0.0/0,::/0"
        val wgReserved = firstPeer?.optJSONArray("reserved")?.let { arr ->
            (0 until arr.length()).map { arr.optInt(it) }.joinToString(",")
        } ?: ""
        val sshHostKey = when (val hk = obj.opt("host_key")) {
            is JSONArray -> hk.toStringList().joinToString(",")
            is String -> hk
            else -> ""
        }
        return ProxyEditorDraft(
            tag = obj.optString("tag", ""),
            type = type,
            server = obj.optString("server", ""),
            serverPort = obj.optInt("server_port", 443),
            detour = obj.optString("detour", ""),
            method = obj.optString("method", "2022-blake3-aes-128-gcm"),
            password = obj.optString("password", ""),
            plugin = obj.optString("plugin", ""),
            pluginOpts = obj.optString("plugin_opts", ""),
            network = obj.optString("network", ""),
            udpOverTcp = udpOverTcp,
            uuid = obj.optString("uuid", ""),
            alterId = obj.optInt("alter_id", 0),
            security = obj.optString("security", "auto"),
            globalPadding = obj.optBoolean("global_padding", false),
            authenticatedLength = obj.optBoolean("authenticated_length", true),
            flow = obj.optString("flow", ""),
            packetEncoding = obj.optString("packet_encoding", ""),
            serverPorts = serverPorts,
            hopInterval = obj.optString("hop_interval", ""),
            upMbps = obj.optInt("up_mbps", 0).takeIf { it > 0 }?.toString() ?: "",
            downMbps = obj.optInt("down_mbps", 0).takeIf { it > 0 }?.toString() ?: "",
            obfsType = obfsType,
            obfsPassword = obfsPassword,
            authStr = obj.optString("auth_str", ""),
            recvWindowConn = obj.optInt("recv_window_conn", 0).takeIf { it > 0 }?.toString() ?: "",
            recvWindow = obj.optInt("recv_window", 0).takeIf { it > 0 }?.toString() ?: "",
            username = obj.optString("username", ""),
            socksVersion = obj.optString("version", "5").ifEmpty { "5" },
            httpPath = obj.optString("path", ""),
            anytlsIdleCheckInterval = obj.optString("idle_session_check_interval", ""),
            anytlsIdleTimeout = obj.optString("idle_session_timeout", ""),
            anytlsMinIdleSession = obj.optInt("min_idle_session", -1).takeIf { it >= 0 }?.toString() ?: "",
            tuicCongestionControl = obj.optString("congestion_control", "bbr").ifEmpty { "bbr" },
            tuicUdpRelayMode = obj.optString("udp_relay_mode", "native").ifEmpty { "native" },
            tuicUdpOverStream = obj.optBoolean("udp_over_stream", false),
            tuicZeroRtt = obj.optBoolean("zero_rtt_handshake", false),
            tuicHeartbeat = obj.optString("heartbeat", ""),
            shadowTlsVersion = obj.opt("version")?.toString()?.takeIf { it.isNotBlank() && type == "shadowtls" } ?: "3",
            sshUser = obj.optString("user", ""),
            sshPrivateKey = obj.optString("private_key", ""),
            sshPrivateKeyPassphrase = obj.optString("private_key_passphrase", ""),
            sshHostKey = sshHostKey,
            sshClientVersion = obj.optString("client_version", ""),
            naiveQuic = obj.optBoolean("quic", false),
            naiveQuicCongestionControl = obj.optString("quic_congestion_control", ""),
            naiveInsecureConcurrency = obj.optInt("insecure_concurrency", 0).takeIf { it > 0 }?.toString() ?: "",
            wgAddress = wgAddr,
            wgPrivateKey = obj.optString("private_key", ""),
            wgMtu = obj.optInt("mtu", 0).takeIf { it > 0 }?.toString() ?: "",
            wgListenPort = obj.optInt("listen_port", 0).takeIf { it > 0 }?.toString() ?: "",
            wgPeerAddress = firstPeer?.optString("address", "").orEmpty(),
            wgPeerPort = firstPeer?.optInt("port", 51820)?.takeIf { it > 0 }?.toString() ?: "51820",
            wgPeerPublicKey = firstPeer?.optString("public_key", "").orEmpty(),
            wgPeerPresharedKey = firstPeer?.optString("pre_shared_key", "").orEmpty(),
            wgPeerAllowedIps = wgAllowed,
            wgPeerKeepalive = firstPeer?.optInt("persistent_keepalive_interval", 0)?.takeIf { it > 0 }?.toString() ?: "",
            wgPeerReserved = wgReserved,
            tlsEnabled = tls?.optBoolean("enabled", false) ?: false,
            tlsServerName = tls?.optString("server_name", "") ?: "",
            tlsInsecure = tls?.optBoolean("insecure", false) ?: false,
            tlsAlpn = alpn,
            utlsEnabled = utls?.optBoolean("enabled", false) ?: false,
            utlsFingerprint = utls?.optString("fingerprint", "chrome").orEmpty().ifEmpty { "chrome" },
            realityEnabled = reality?.optBoolean("enabled", false) ?: false,
            realityPublicKey = reality?.optString("public_key", "") ?: "",
            realityShortId = reality?.optString("short_id", "") ?: "",
            echEnabled = ech?.optBoolean("enabled", false) ?: false,
            echConfig = echConfig,
            echQueryServerName = ech?.optString("query_server_name", "") ?: "",
            transportType = transport?.optString("type", "") ?: "",
            transportPath = transport?.optString("path", "") ?: "",
            transportHost = hostHeader,
            transportServiceName = transport?.optString("service_name", "") ?: "",
        )
    }

    fun buildProxyObject(base: JSONObject?, draft: ProxyEditorDraft): JSONObject {
        val obj = if (base != null) JSONObject(base.toString()) else JSONObject()
        val type = draft.type.trim().lowercase().ifEmpty { "shadowsocks" }
        obj.put("tag", draft.tag.trim())
        obj.put("type", type)
        if (type == "wireguard") {
            obj.remove("server")
            obj.remove("server_port")
        } else {
            putOrRemoveString(obj, "server", draft.server)
            if (draft.serverPort > 0) obj.put("server_port", draft.serverPort) else obj.remove("server_port")
        }
        putOrRemoveString(obj, "detour", draft.detour)

        // Clear protocol-specific keys when switching type so invalid leftovers never fail checkConfig
        val protocolKeys = listOf(
            "method", "password", "plugin", "plugin_opts", "network", "udp_over_tcp",
            "uuid", "alter_id", "security", "global_padding", "authenticated_length", "flow", "packet_encoding",
            "server_ports", "hop_interval", "up_mbps", "down_mbps", "obfs", "auth_str", "recv_window_conn", "recv_window",
            "username", "version", "path",
            "idle_session_check_interval", "idle_session_timeout", "min_idle_session",
            "congestion_control", "udp_relay_mode", "udp_over_stream", "zero_rtt_handshake", "heartbeat",
            "user", "private_key", "private_key_passphrase", "host_key", "client_version",
            "quic", "quic_congestion_control", "insecure_concurrency",
            "address", "mtu", "listen_port", "peers",
        )
        val preserved = HashMap<String, Any>()
        protocolKeys.forEach { k -> if (obj.has(k)) preserved[k] = obj.get(k); obj.remove(k) }

        when (type) {
            "shadowsocks" -> {
                putOrRemoveString(obj, "method", draft.method)
                putOrRemoveString(obj, "password", draft.password)
                putOrRemoveString(obj, "plugin", draft.plugin)
                putOrRemoveString(obj, "plugin_opts", draft.pluginOpts)
                putOrRemoveString(obj, "network", draft.network)
                if (draft.udpOverTcp) obj.put("udp_over_tcp", true)
            }
            "vmess" -> {
                putOrRemoveString(obj, "uuid", draft.uuid)
                obj.put("alter_id", draft.alterId.coerceAtLeast(0))
                putOrRemoveString(obj, "security", draft.security.ifEmpty { "auto" })
                if (draft.globalPadding) obj.put("global_padding", true)
                if (!draft.authenticatedLength) obj.put("authenticated_length", false)
                putOrRemoveString(obj, "packet_encoding", draft.packetEncoding)
            }
            "vless" -> {
                putOrRemoveString(obj, "uuid", draft.uuid)
                putOrRemoveString(obj, "flow", draft.flow)
                putOrRemoveString(obj, "packet_encoding", draft.packetEncoding)
            }
            "trojan" -> {
                putOrRemoveString(obj, "password", draft.password)
                putOrRemoveString(obj, "network", draft.network)
            }
            "hysteria" -> {
                val ports = normalizeServerPorts(draft.serverPorts)
                if (ports.isNotEmpty()) {
                    obj.put("server_ports", JSONArray(ports))
                    obj.remove("server_port")
                    normalizeHopInterval(draft.hopInterval)?.let { obj.put("hop_interval", it) }
                }
                draft.upMbps.trim().toIntOrNull()?.takeIf { it > 0 }?.let { obj.put("up_mbps", it) }
                draft.downMbps.trim().toIntOrNull()?.takeIf { it > 0 }?.let { obj.put("down_mbps", it) }
                putOrRemoveString(obj, "auth_str", draft.authStr.ifEmpty { draft.password })
                putOrRemoveString(obj, "obfs", draft.obfsPassword)
                draft.recvWindowConn.trim().toIntOrNull()?.takeIf { it > 0 }?.let { obj.put("recv_window_conn", it) }
                draft.recvWindow.trim().toIntOrNull()?.takeIf { it > 0 }?.let { obj.put("recv_window", it) }
            }
            "hysteria2" -> {
                val ports = normalizeServerPorts(draft.serverPorts)
                if (ports.isNotEmpty()) {
                    obj.put("server_ports", JSONArray(ports))
                    obj.remove("server_port")
                    normalizeHopInterval(draft.hopInterval)?.let { obj.put("hop_interval", it) }
                }
                draft.upMbps.trim().toIntOrNull()?.takeIf { it > 0 }?.let { obj.put("up_mbps", it) }
                draft.downMbps.trim().toIntOrNull()?.takeIf { it > 0 }?.let { obj.put("down_mbps", it) }
                putOrRemoveString(obj, "password", draft.password)
                if (draft.obfsPassword.isNotBlank()) {
                    val obfsObj = JSONObject().apply {
                        put("type", draft.obfsType.trim().ifEmpty { "salamander" })
                        put("password", draft.obfsPassword.trim())
                    }
                    obj.put("obfs", obfsObj)
                }
            }
            "anytls" -> {
                putOrRemoveString(obj, "password", draft.password)
                putOrRemoveString(obj, "idle_session_check_interval", draft.anytlsIdleCheckInterval)
                putOrRemoveString(obj, "idle_session_timeout", draft.anytlsIdleTimeout)
                draft.anytlsMinIdleSession.trim().toIntOrNull()?.takeIf { it >= 0 }?.let { obj.put("min_idle_session", it) }
            }
            "tuic" -> {
                putOrRemoveString(obj, "uuid", draft.uuid)
                putOrRemoveString(obj, "password", draft.password)
                putOrRemoveString(obj, "congestion_control", draft.tuicCongestionControl)
                putOrRemoveString(obj, "udp_relay_mode", draft.tuicUdpRelayMode)
                if (draft.tuicUdpOverStream) obj.put("udp_over_stream", true)
                if (draft.tuicZeroRtt) obj.put("zero_rtt_handshake", true)
                putOrRemoveString(obj, "heartbeat", draft.tuicHeartbeat)
            }
            "socks" -> {
                obj.put("version", draft.socksVersion.trim().ifEmpty { "5" })
                putOrRemoveString(obj, "username", draft.username)
                putOrRemoveString(obj, "password", draft.password)
                if (draft.udpOverTcp) obj.put("udp_over_tcp", true)
            }
            "http" -> {
                putOrRemoveString(obj, "username", draft.username)
                putOrRemoveString(obj, "password", draft.password)
                putOrRemoveString(obj, "path", draft.httpPath)
            }
            "ssh" -> {
                putOrRemoveString(obj, "user", draft.sshUser)
                putOrRemoveString(obj, "password", draft.password)
                putOrRemoveString(obj, "private_key", draft.sshPrivateKey)
                putOrRemoveString(obj, "private_key_passphrase", draft.sshPrivateKeyPassphrase)
                val hostKeys = draft.sshHostKey.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (hostKeys.isNotEmpty()) obj.put("host_key", JSONArray(hostKeys))
                putOrRemoveString(obj, "client_version", draft.sshClientVersion)
            }
            "shadowtls" -> {
                obj.put("version", draft.shadowTlsVersion.trim().toIntOrNull() ?: 3)
                putOrRemoveString(obj, "password", draft.password)
            }
            "naive" -> {
                putOrRemoveString(obj, "username", draft.username)
                putOrRemoveString(obj, "password", draft.password)
                if (draft.naiveQuic) {
                    obj.put("quic", true)
                    putOrRemoveString(obj, "quic_congestion_control", draft.naiveQuicCongestionControl)
                }
                draft.naiveInsecureConcurrency.trim().toIntOrNull()?.takeIf { it > 0 }?.let { obj.put("insecure_concurrency", it) }
                if (draft.udpOverTcp) obj.put("udp_over_tcp", true)
            }
            "wireguard" -> {
                val addrs = draft.wgAddress.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (addrs.isNotEmpty()) obj.put("address", JSONArray(addrs))
                putOrRemoveString(obj, "private_key", draft.wgPrivateKey)
                draft.wgMtu.trim().toIntOrNull()?.takeIf { it >= 576 }?.let { obj.put("mtu", it) }
                draft.wgListenPort.trim().toIntOrNull()?.takeIf { it in 1..65535 }?.let { obj.put("listen_port", it) }
                val prevPeers = (preserved["peers"] as? JSONArray)?.let { JSONArray(it.toString()) } ?: JSONArray()
                val firstPeer = if (prevPeers.length() > 0) prevPeers.optJSONObject(0) ?: JSONObject() else JSONObject()
                putOrRemoveString(firstPeer, "address", draft.wgPeerAddress)
                draft.wgPeerPort.trim().toIntOrNull()?.takeIf { it in 1..65535 }?.let { firstPeer.put("port", it) }
                putOrRemoveString(firstPeer, "public_key", draft.wgPeerPublicKey)
                putOrRemoveString(firstPeer, "pre_shared_key", draft.wgPeerPresharedKey)
                val allowed = draft.wgPeerAllowedIps.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (allowed.isNotEmpty()) firstPeer.put("allowed_ips", JSONArray(allowed))
                draft.wgPeerKeepalive.trim().toIntOrNull()?.takeIf { it > 0 }?.let {
                    firstPeer.put("persistent_keepalive_interval", it)
                } ?: firstPeer.remove("persistent_keepalive_interval")
                val resBytes = draft.wgPeerReserved.split(',').mapNotNull { it.trim().toIntOrNull() }
                if (resBytes.size == 3) firstPeer.put("reserved", JSONArray(resBytes))
                else if (draft.wgPeerReserved.isBlank()) firstPeer.remove("reserved")
                if (prevPeers.length() == 0) prevPeers.put(firstPeer) else prevPeers.put(0, firstPeer)
                obj.put("peers", prevPeers)
            }
            else -> {
                // Unknown custom outbound type: keep all previously present protocol fields intact
                preserved.forEach { (k, v) -> obj.put(k, v) }
            }
        }

        // TLS sub-object (lossless merge)
        val supportsTls = type in setOf("vmess", "vless", "trojan", "hysteria", "hysteria2", "anytls", "tuic", "http", "shadowtls", "naive")
        if (supportsTls) {
            if (draft.tlsEnabled) {
                val tls = obj.optJSONObject("tls")?.let { JSONObject(it.toString()) } ?: JSONObject()
                tls.put("enabled", true)
                putOrRemoveString(tls, "server_name", draft.tlsServerName)
                if (draft.tlsInsecure) tls.put("insecure", true) else tls.remove("insecure")
                val alpns = draft.tlsAlpn.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                if (alpns.isNotEmpty()) tls.put("alpn", JSONArray(alpns)) else tls.remove("alpn")
                if (draft.utlsEnabled) {
                    val utls = tls.optJSONObject("utls")?.let { JSONObject(it.toString()) } ?: JSONObject()
                    utls.put("enabled", true)
                    utls.put("fingerprint", draft.utlsFingerprint.trim().ifEmpty { "chrome" })
                    tls.put("utls", utls)
                } else {
                    tls.remove("utls")
                }
                if (draft.realityEnabled && type in setOf("vless", "trojan")) {
                    val reality = tls.optJSONObject("reality")?.let { JSONObject(it.toString()) } ?: JSONObject()
                    reality.put("enabled", true)
                    putOrRemoveString(reality, "public_key", draft.realityPublicKey)
                    putOrRemoveString(reality, "short_id", draft.realityShortId)
                    tls.put("reality", reality)
                } else {
                    tls.remove("reality")
                }
                if (draft.echEnabled) {
                    val ech = tls.optJSONObject("ech")?.let { JSONObject(it.toString()) } ?: JSONObject()
                    ech.put("enabled", true)
                    val cfgLines = draft.echConfig.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
                    if (cfgLines.isNotEmpty()) ech.put("config", JSONArray(cfgLines)) else ech.remove("config")
                    putOrRemoveString(ech, "query_server_name", draft.echQueryServerName)
                    tls.put("ech", ech)
                } else {
                    tls.remove("ech")
                }
                obj.put("tls", tls)
            } else {
                obj.remove("tls")
            }
        }

        // Transport sub-object (lossless merge)
        val supportsTransport = type in setOf("vmess", "vless", "trojan")
        if (supportsTransport) {
            val tType = draft.transportType.trim().lowercase()
            if (tType.isNotEmpty()) {
                val transport = obj.optJSONObject("transport")?.let { JSONObject(it.toString()) } ?: JSONObject()
                transport.put("type", tType)
                when (tType) {
                    "ws" -> {
                        putOrRemoveString(transport, "path", draft.transportPath)
                        if (draft.transportHost.isNotBlank()) {
                            val headers = transport.optJSONObject("headers")?.let { JSONObject(it.toString()) } ?: JSONObject()
                            headers.put("Host", draft.transportHost.trim())
                            transport.put("headers", headers)
                        } else {
                            transport.optJSONObject("headers")?.let { h ->
                                h.remove("Host")
                                if (h.length() == 0) transport.remove("headers")
                            }
                        }
                        transport.remove("service_name")
                        transport.remove("host")
                    }
                    "grpc" -> {
                        putOrRemoveString(transport, "service_name", draft.transportServiceName)
                        transport.remove("path")
                        transport.remove("host")
                    }
                    "http", "httpupgrade" -> {
                        putOrRemoveString(transport, "path", draft.transportPath)
                        putOrRemoveString(transport, "host", draft.transportHost)
                        transport.remove("service_name")
                    }
                }
                obj.put("transport", transport)
            } else {
                obj.remove("transport")
            }
        }

        return obj
    }

    fun hydrateGroupMetadata(
        groupObj: JSONObject?,
        existingMeta: GroupEditorMetadata?,
        allGroupTags: Set<String>,
        allProxyTags: Set<String>,
    ): GroupEditorMetadata {
        val members = groupObj?.optJSONArray("outbounds")?.toStringList() ?: emptyList()
        if (existingMeta != null) {
            val validKnownGroupTags = existingMeta.selectedGroupTags.filter { it in allGroupTags }
            val jsonMemberGroupTags = members.filter { it in allGroupTags }
            val mergedGroupTags = (validKnownGroupTags + jsonMemberGroupTags).distinct()
            return if (mergedGroupTags == existingMeta.selectedGroupTags) {
                existingMeta
            } else {
                existingMeta.copy(selectedGroupTags = mergedGroupTags)
            }
        }
        val selectedGroups = members.filter { it in allGroupTags }
        val selectedProxies = members.filter { it in allProxyTags }
        return GroupEditorMetadata(
            icon = "",
            includeRegex = "",
            excludeRegex = "",
            useAllProxies = false,
            selectedGroupTags = selectedGroups,
            selectedProxyTags = selectedProxies,
            tolerance = groupObj?.optInt("tolerance", 50) ?: 50,
        )
    }

    fun buildGroupObject(
        base: JSONObject?,
        tag: String,
        type: String,
        outbounds: List<String>,
        defaultOutbound: String = "",
        url: String = "",
        interval: String = "",
        tolerance: Int = 50,
        idleTimeout: String = "",
        interruptExistConnections: Boolean = false,
    ): JSONObject {
        val obj = if (base != null) JSONObject(base.toString()) else JSONObject()
        val normalizedType = type.trim().lowercase().ifEmpty { "selector" }
        obj.put("type", normalizedType)
        obj.put("tag", tag.trim())
        obj.put("outbounds", JSONArray(outbounds))
        if (interruptExistConnections) {
            obj.put("interrupt_exist_connections", true)
        } else {
            obj.remove("interrupt_exist_connections")
        }
        if (normalizedType == "urltest") {
            obj.remove("default")
            putOrRemoveString(obj, "url", url)
            putOrRemoveString(obj, "interval", interval)
            if (tolerance > 0) obj.put("tolerance", tolerance) else obj.remove("tolerance")
            putOrRemoveString(obj, "idle_timeout", idleTimeout)
        } else {
            putOrRemoveString(obj, "default", defaultOutbound)
            obj.remove("url")
            obj.remove("interval")
            obj.remove("tolerance")
            obj.remove("idle_timeout")
        }
        return obj
    }

    private fun putOrRemoveString(obj: JSONObject, key: String, value: String) {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) obj.remove(key) else obj.put(key, trimmed)
    }

    private fun normalizeServerPorts(raw: String): List<String> =
        raw.split(',', ';', '\n')
            .map { it.trim().replace('-', ':') }
            .filter { it.isNotEmpty() }

    private fun normalizeHopInterval(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.all(Char::isDigit)) "${trimmed}s" else trimmed
    }

    fun formatRelativeTime(timestampMs: Long?, nowMs: Long = System.currentTimeMillis(), isZh: Boolean = true): String {
        if (timestampMs == null || timestampMs <= 0L) return if (isZh) "未知" else "Unknown"
        val diffSec = ((nowMs - timestampMs) / 1000L).coerceAtLeast(0L)
        return when {
            diffSec < 60L -> if (isZh) "刚刚" else "just now"
            diffSec < 3600L -> {
                val m = diffSec / 60L
                if (isZh) "${m}分钟前" else "${m}m ago"
            }
            diffSec < 86400L -> {
                val h = diffSec / 3600L
                if (isZh) "${h}小时前" else "${h}h ago"
            }
            diffSec < 7L * 86400L -> {
                val d = diffSec / 86400L
                if (isZh) "${d}天前" else "${d}d ago"
            }
            diffSec < 30L * 86400L -> {
                val w = diffSec / (7L * 86400L)
                if (isZh) "${w}周前" else "${w}w ago"
            }
            diffSec < 365L * 86400L -> {
                val mo = diffSec / (30L * 86400L)
                if (isZh) "${mo}个月前" else "${mo}mo ago"
            }
            else -> {
                val y = diffSec / (365L * 86400L)
                if (isZh) "${y}年前" else "${y}y ago"
            }
        }
    }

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
        removedKeys: Set<String> = emptySet(),
    ): JSONObject {
        val obj = JSONObject(base.toString())
        // Non-destructive: only clear keys explicitly edited or removed so unknown rule keys remain untouched.
        for (key in removedKeys) {
            obj.remove(key)
        }
        for (cond in conditions) {
            val key = cond.key.trim()
            if (key.isEmpty()) continue
            obj.remove(key)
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
