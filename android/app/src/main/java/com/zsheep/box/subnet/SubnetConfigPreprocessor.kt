package com.zsheep.box.subnet

import com.zsheep.box.model.ConfigJSONHelper
import com.zsheep.box.model.toStringList
import org.json.JSONArray
import org.json.JSONObject

object SubnetConfigPreprocessor {
    private val allowedSelectorKeys = setOf(
        "type",
        "tag",
        "outbounds",
        "default",
        "interrupt_exist_connections",
    )

    data class ExtractionResult(
        val sanitizedJSON: String,
        val extractedGroups: List<SubnetGroupConfig>,
        val warnings: List<String>,
    )

    data class InjectionResult(
        val kernelJSON: String,
        val injectedTags: List<String>,
        val warnings: List<String>,
    )

    fun extractAndNormalize(
        rawJSON: String,
        profileId: Long?,
        store: SubnetPolicyStore,
        persist: Boolean = true,
    ): ExtractionResult {
        val root = ConfigJSONHelper.parseRoot(rawJSON)
            ?: return ExtractionResult(rawJSON, emptyList(), emptyList())

        val extracted = ArrayList<SubnetGroupConfig>()
        val warnings = ArrayList<String>()
        var didMutate = normalizeLegacyDNS(root, warnings)

        val outbounds = root.optJSONArray("outbounds") ?: JSONArray()

        for (i in 0 until outbounds.length()) {
            val outbound = outbounds.optJSONObject(i) ?: continue
            val rawType = outbound.optString("type", "").lowercase()
            if (rawType != "subnet" && !outbound.has("x_subnet") && !outbound.has("subnet_rules")) {
                continue
            }
            val tag = outbound.optString("tag", "").trim()
            if (tag.isEmpty()) {
                warnings.add("Skipped subnet outbound at index $i: missing tag.")
                continue
            }
            val config = parseSubnetOutbound(outbound, tag)
            extracted.add(config)

            val selector = JSONObject().apply {
                put("type", "selector")
                put("tag", tag)
            }
            val candidates = config.allCandidateOutbounds.toMutableList()
            for (existing in outbound.optJSONArray("outbounds").toStringList()) {
                if (existing !in candidates) candidates.add(existing)
            }
            if (candidates.isEmpty()) {
                candidates.add("direct")
                warnings.add("Subnet group '$tag' had no candidate outbounds; defaulted to ['direct'].")
            }
            selector.put("outbounds", JSONArray(candidates))
            val defaultTag = config.defaultOutbound.ifEmpty { candidates.firstOrNull().orEmpty() }
            if (defaultTag.isNotEmpty()) selector.put("default", defaultTag)
            selector.put("interrupt_exist_connections", config.interruptExistConnections)
            outbounds.put(i, selector)
            didMutate = true
        }

        if (persist && profileId != null && extracted.isNotEmpty()) {
            val existing = store.groups(profileId).toMutableList()
            for (item in extracted) {
                val idx = existing.indexOfFirst { it.tag == item.tag }
                if (idx >= 0) existing[idx] = item else existing.add(item)
            }
            runCatching { store.saveGroups(existing, profileId) }
        }

        if (!didMutate) {
            return ExtractionResult(rawJSON, extracted, warnings)
        }
        if (root.has("outbounds") || outbounds.length() > 0) {
            root.put("outbounds", outbounds)
        }
        return ExtractionResult(ConfigJSONHelper.serializeRoot(root), extracted, warnings)
    }

    fun prepareConfigForKernel(
        rawJSON: String,
        profileId: Long,
        store: SubnetPolicyStore,
    ): InjectionResult {
        val stripped = extractAndNormalize(
            rawJSON = rawJSON,
            profileId = null,
            store = store,
            persist = false,
        )
        val warnings = stripped.warnings.toMutableList()
        val root = ConfigJSONHelper.parseRoot(stripped.sanitizedJSON)
            ?: return InjectionResult(stripped.sanitizedJSON, emptyList(), warnings)

        val enabledGroups = store.enabledGroups(profileId)
        val outboundsArr = root.optJSONArray("outbounds") ?: JSONArray()
        val outboundsList = MutableList(outboundsArr.length()) { outboundsArr.optJSONObject(it) }
            .filterNotNull()
            .toMutableList()

        val validTags = outboundsList.mapNotNullTo(HashSet()) { it.optString("tag", "").takeIf { t -> t.isNotEmpty() } }
        val endpointsArr = root.optJSONArray("endpoints")
        if (endpointsArr != null) {
            for (i in 0 until endpointsArr.length()) {
                endpointsArr.optJSONObject(i)?.optString("tag", "")?.takeIf { it.isNotEmpty() }?.let {
                    validTags.add(it)
                }
            }
        }
        for (g in enabledGroups) validTags.add(g.tag)

        val injectedTags = ArrayList<String>()
        var didMutate = stripped.sanitizedJSON != rawJSON

        for (group in enabledGroups) {
            val cleanTag = group.tag.trim()
            if (cleanTag.isEmpty()) continue

            val filteredCandidates = ArrayList<String>()
            val missingTags = ArrayList<String>()
            for (candidate in group.allCandidateOutbounds) {
                when {
                    candidate == cleanTag -> missingTags.add("$candidate (self-reference)")
                    candidate in validTags -> filteredCandidates.add(candidate)
                    else -> missingTags.add(candidate)
                }
            }
            if (missingTags.isNotEmpty()) {
                warnings.add("Subnet '$cleanTag' ignored missing outbound(s): ${missingTags.joinToString(", ")}")
            }
            if (filteredCandidates.isEmpty()) {
                val fallback = findSafeFallbackTag(outboundsList, excluding = cleanTag)
                if (fallback != null) {
                    filteredCandidates.add(fallback)
                    warnings.add("Subnet '$cleanTag' had no valid candidates; fell back to '$fallback'.")
                } else {
                    warnings.add("Subnet '$cleanTag' skipped: no valid outbounds available in config.")
                    continue
                }
            }

            val preferredDefault = group.defaultOutbound.trim()
            val resolvedDefault = if (preferredDefault in filteredCandidates) preferredDefault else filteredCandidates[0]

            val selector = JSONObject().apply {
                put("type", "selector")
                put("tag", cleanTag)
                put("outbounds", JSONArray(filteredCandidates))
                put("default", resolvedDefault)
                put("interrupt_exist_connections", group.interruptExistConnections)
            }
            check(selector.keys().asSequence().all { it in allowedSelectorKeys })

            val existingIdx = outboundsList.indexOfFirst { it.optString("tag") == cleanTag }
            if (existingIdx >= 0) {
                outboundsList[existingIdx] = selector
            } else {
                outboundsList.add(selector)
            }
            injectedTags.add(cleanTag)
            didMutate = true
        }

        root.optJSONArray("inbounds")?.let { inboundsArr ->
            for (i in 0 until inboundsArr.length()) {
                val obj = inboundsArr.optJSONObject(i) ?: continue
                if (!obj.optString("type", "").equals("tun", ignoreCase = true)) continue
                val stack = obj.optString("stack", "").trim().lowercase()
                if (stack == "gvisor" || stack == "mixed") {
                    warnings.add("TUN stack=$stack is unavailable without with_gvisor; sing-box falls back to the built-in go stack (stack option is deprecated in v1.15).")
                }
            }
        }

        if (!didMutate) {
            return InjectionResult(stripped.sanitizedJSON, injectedTags, warnings)
        }
        root.put("outbounds", JSONArray(outboundsList))
        return InjectionResult(ConfigJSONHelper.serializeRoot(root), injectedTags, warnings)
    }

    private fun parseSubnetOutbound(outbound: JSONObject, tag: String): SubnetGroupConfig {
        val meta = outbound.optJSONObject("x_subnet")
        val rawRules = meta?.optJSONArray("rules")
            ?: outbound.optJSONArray("subnet_rules")
            ?: outbound.optJSONArray("rules")
            ?: JSONArray()
        val rules = ArrayList<SubnetRuleItem>()
        for (i in 0 until rawRules.length()) {
            val r = rawRules.optJSONObject(i) ?: continue
            val condType = SubnetConditionType.fromRaw(r.optString("type", "")) ?: continue
            val pattern = r.optString("pattern", "")
            val target = r.optString("outbound", "").ifEmpty { r.optString("outboundTag", "") }
            if (pattern.isEmpty() || target.isEmpty()) continue
            rules.add(SubnetRuleItem(type = condType, pattern = pattern, outboundTag = target))
        }
        val defaultOutbound = meta?.optString("default", "")?.ifEmpty { null }
            ?: outbound.optString("default", "").ifEmpty { null }
            ?: rules.firstOrNull()?.outboundTag
            ?: ""
        val interrupt = meta?.optBoolean("interrupt_exist_connections", true)
            ?: outbound.optBoolean("interrupt_exist_connections", true)
        val enabled = meta?.optBoolean("enabled", true) ?: true

        return SubnetGroupConfig(
            tag = tag,
            rules = rules,
            defaultOutbound = defaultOutbound,
            interruptExistConnections = interrupt,
            enabled = enabled,
        )
    }

    private fun findSafeFallbackTag(outbounds: List<JSONObject>, excluding: String): String? {
        outbounds.firstOrNull {
            it.optString("type").lowercase() == "direct" && it.optString("tag") != excluding
        }?.optString("tag")?.takeIf { it.isNotEmpty() }?.let { return it }
        return outbounds.map { it.optString("tag") }.firstOrNull { it.isNotEmpty() && it != excluding }
    }

    private fun normalizeLegacyDNS(root: JSONObject, warnings: MutableList<String>): Boolean {
        val dns = root.optJSONObject("dns") ?: return false
        val servers = dns.optJSONArray("servers") ?: return false
        var mutated = false

        val emptyDirectTags = HashSet<String>()
        val outbounds = root.optJSONArray("outbounds")
        if (outbounds != null) {
            for (i in 0 until outbounds.length()) {
                val ob = outbounds.optJSONObject(i) ?: continue
                if (ob.optString("type", "").lowercase() != "direct") continue
                val tag = ob.optString("tag", "").trim()
                if (tag.isEmpty()) continue
                val keys = ob.keys().asSequence().toSet()
                if (keys.all { it == "type" || it == "tag" }) {
                    emptyDirectTags.add(tag)
                }
            }
        }

        val legacyFakeIP = dns.optJSONObject("fakeip")
        val rcodeTags = HashMap<String, String>()
        val migratedServers = JSONArray()
        var convertedCount = 0

        for (i in 0 until servers.length()) {
            val serverObj = servers.optJSONObject(i)
            if (serverObj == null) {
                migratedServers.put(servers.get(i))
                continue
            }
            val server = JSONObject(serverObj.toString())
            var serverMutated = false

            val existingType = server.optString("type", "").trim().lowercase()
            val rawAddress = server.optString("address", "").trim()

            if (server.has("address_resolver")) {
                val resolver = server.optString("address_resolver", "").trim()
                if (resolver.isNotEmpty() && !server.has("domain_resolver")) {
                    server.put("domain_resolver", resolver)
                }
                server.remove("address_resolver")
                serverMutated = true
            }
            if (server.has("address_strategy")) {
                val strategy = server.optString("address_strategy", "").trim()
                if (strategy.isNotEmpty() && !server.has("domain_strategy")) {
                    server.put("domain_strategy", strategy)
                }
                server.remove("address_strategy")
                serverMutated = true
            }

            if (rawAddress.isNotEmpty() && existingType.isEmpty()) {
                val lowerAddr = rawAddress.lowercase()
                when {
                    lowerAddr == "local" || lowerAddr == "system" -> {
                        server.put("type", "local")
                        server.remove("address")
                        server.remove("server")
                        server.remove("server_port")
                        server.remove("path")
                        serverMutated = true
                        convertedCount++
                    }
                    lowerAddr == "fakeip" -> {
                        server.put("type", "fakeip")
                        legacyFakeIP?.optString("inet4_range", "")?.takeIf { it.isNotEmpty() }?.let {
                            server.put("inet4_range", it)
                        }
                        legacyFakeIP?.optString("inet6_range", "")?.takeIf { it.isNotEmpty() }?.let {
                            server.put("inet6_range", it)
                        }
                        server.remove("address")
                        server.remove("strategy")
                        server.remove("detour")
                        server.remove("client_subnet")
                        server.remove("domain_resolver")
                        server.remove("domain_strategy")
                        serverMutated = true
                        convertedCount++
                    }
                    lowerAddr.startsWith("rcode://") -> {
                        val codeKey = lowerAddr.removePrefix("rcode://").trim()
                        val mapped = when (codeKey) {
                            "success" -> "NOERROR"
                            "format_error" -> "FORMERR"
                            "server_failure" -> "SERVFAIL"
                            "name_error" -> "NXDOMAIN"
                            "not_implemented" -> "NOTIMP"
                            "refused" -> "REFUSED"
                            else -> codeKey.uppercase()
                        }
                        val tag = server.optString("tag", "").trim()
                        if (tag.isNotEmpty()) {
                            rcodeTags[tag] = mapped
                        }
                        mutated = true
                        convertedCount++
                        continue
                    }
                    lowerAddr.startsWith("dhcp://") -> {
                        server.put("type", "dhcp")
                        val iface = rawAddress.substringAfter("://").trim()
                        if (iface.isNotEmpty() && !iface.equals("auto", ignoreCase = true)) {
                            server.put("interface", iface)
                        }
                        server.remove("address")
                        serverMutated = true
                        convertedCount++
                    }
                    else -> {
                        val parsed = parseLegacyDNSAddress(rawAddress)
                        if (parsed != null) {
                            server.put("type", parsed.type)
                            server.put("server", parsed.host)
                            if (parsed.port != null && parsed.port > 0) {
                                server.put("server_port", parsed.port)
                            }
                            if (!parsed.path.isNullOrEmpty() && (parsed.type == "https" || parsed.type == "h3")) {
                                server.put("path", parsed.path)
                            }
                            server.remove("address")
                            serverMutated = true
                            convertedCount++
                        }
                    }
                }
            }

            val finalType = server.optString("type", "").trim().lowercase()
            val detour = server.optString("detour", "").trim()
            if (detour.isNotEmpty() && detour in emptyDirectTags) {
                server.remove("detour")
                serverMutated = true
            }
            if (finalType == "fakeip") {
                if (server.has("detour")) {
                    server.remove("detour")
                    serverMutated = true
                }
                if (server.has("strategy")) {
                    server.remove("strategy")
                    serverMutated = true
                }
                if (server.has("client_subnet")) {
                    server.remove("client_subnet")
                    serverMutated = true
                }
            }

            if (serverMutated) mutated = true
            migratedServers.put(server)
        }

        if (rcodeTags.isNotEmpty()) {
            val rules = dns.optJSONArray("rules")
            if (rules != null) {
                for (i in 0 until rules.length()) {
                    val rule = rules.optJSONObject(i) ?: continue
                    val target = rule.optString("server", "").trim()
                    val rcode = rcodeTags[target]
                    if (rcode != null && !rule.has("action")) {
                        rule.remove("server")
                        rule.put("action", "predefined")
                        rule.put("rcode", rcode)
                        mutated = true
                    }
                }
            }
            val finalServer = dns.optString("final", "").trim()
            if (finalServer in rcodeTags) {
                dns.remove("final")
                mutated = true
            }
        }

        if (legacyFakeIP != null && (0 until migratedServers.length()).any {
                migratedServers.optJSONObject(it)?.optString("type", "")?.lowercase() == "fakeip"
            }
        ) {
            dns.remove("fakeip")
            mutated = true
        }

        if (mutated) {
            dns.put("servers", migratedServers)
            root.put("dns", dns)
            if (convertedCount > 0) {
                warnings.add("Migrated $convertedCount legacy DNS server(s) to sing-box v1.15 format.")
            }
        }
        return mutated
    }

    private data class LegacyDNSAddress(
        val type: String,
        val host: String,
        val port: Int? = null,
        val path: String? = null,
    )

    private fun parseLegacyDNSAddress(raw: String): LegacyDNSAddress? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.contains("://")) trimmed else "udp://$trimmed"
        val uri = runCatching { java.net.URI(withScheme) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        val mappedType = when (scheme) {
            "udp", "tcp", "tls", "quic", "https", "h3" -> scheme
            else -> return null
        }
        val rawHost = uri.host ?: uri.rawAuthority?.substringBeforeLast(':') ?: return null
        val host = rawHost.removePrefix("[").removeSuffix("]").trim()
        if (host.isEmpty()) return null
        val port = uri.port.takeIf { it > 0 }
        val path = uri.rawPath?.takeIf { it.isNotEmpty() && it != "/" }
        return LegacyDNSAddress(type = mappedType, host = host, port = port, path = path)
    }
}
