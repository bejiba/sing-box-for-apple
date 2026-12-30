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
        val outbounds = root.optJSONArray("outbounds")
            ?: return ExtractionResult(rawJSON, emptyList(), emptyList())

        val extracted = ArrayList<SubnetGroupConfig>()
        val warnings = ArrayList<String>()
        var didMutate = false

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
        root.put("outbounds", outbounds)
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
}
