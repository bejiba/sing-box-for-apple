package com.zsheep.box.core

import android.content.Context
import com.zsheep.box.data.db.ProfileEntity
import com.zsheep.box.data.db.ProfileRepository
import com.zsheep.box.data.prefs.SharedPreferencesStore
import com.zsheep.box.model.ConfigJSONHelper
import com.zsheep.box.model.toStringList
import com.zsheep.box.subnet.SubnetConfigPreprocessor
import com.zsheep.box.subnet.SubnetPolicyStore
import io.nekohasekai.libbox.Libbox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class ConfigEditorStore(
    private val context: Context,
    val profileId: Long,
) {
    private val profileRepo = ProfileRepository(context)
    private val subnetStore = SubnetPolicyStore.getInstance(context)
    private val prefs = SharedPreferencesStore.getInstance(context)

    var profile: ProfileEntity? = null
        private set
    var rootObject: JSONObject = JSONObject()
    var isLoaded: Boolean = false
        private set
    var isDirty: Boolean = false

    private val pendingOutboundRenames = mutableListOf<Pair<String, String>>()
    private val pendingOutboundRemovals = mutableListOf<String>()

    companion object {
        val groupTypes = setOf("selector", "urltest")
        val builtinOutboundTypes = setOf("direct", "block", "dns")
        val endpointTypes = setOf("wireguard")

        fun parse(rawJSON: String): JSONObject {
            val trimmed = rawJSON.trim()
            if (trimmed.isEmpty()) return JSONObject()
            return JSONObject(trimmed)
        }

        fun serialize(obj: JSONObject): String = ConfigJSONHelper.serializeRoot(obj)

        fun validateKernelConfig(rawJSON: String, profileId: Long?, context: Context) {
            val prepared = if (profileId != null) {
                SubnetConfigPreprocessor.prepareConfigForKernel(
                    rawJSON = rawJSON,
                    profileId = profileId,
                    store = SubnetPolicyStore.getInstance(context),
                ).kernelJSON
            } else {
                rawJSON
            }
            Libbox.checkConfig(prepared)
        }
    }

    suspend fun load() = withContext(Dispatchers.IO) {
        val fetched = profileRepo.get(profileId) ?: error("Profile not found.")
        val raw = fetched.readContent()
        profile = fetched
        rootObject = parse(raw)
        isLoaded = true
        isDirty = false
        pendingOutboundRenames.clear()
        pendingOutboundRemovals.clear()
    }

    fun loadBlocking() {
        kotlinx.coroutines.runBlocking(Dispatchers.IO) {
            load()
        }
    }

    fun formattedJSON(): String = serialize(rootObject)

    fun replaceRoot(rawJSON: String): String {
        val parsed = parse(rawJSON)
        val formatted = serialize(parsed)
        val extracted = SubnetConfigPreprocessor.extractAndNormalize(
            rawJSON = formatted,
            profileId = profileId,
            store = subnetStore,
            persist = false,
        )
        rootObject = parse(extracted.sanitizedJSON)
        isDirty = true
        return serialize(rootObject)
    }

    suspend fun save(validateKernel: Boolean = false) = withContext(Dispatchers.IO) {
        check(isLoaded) { "Configuration is not loaded yet." }
        val target = profile ?: profileRepo.get(profileId)?.also { profile = it } ?: error("Profile not found.")

        val formatted = serialize(rootObject)
        val extracted = SubnetConfigPreprocessor.extractAndNormalize(
            rawJSON = formatted,
            profileId = profileId,
            store = subnetStore,
            persist = false,
        )
        val finalObject = parse(extracted.sanitizedJSON)
        val finalJSON = extracted.sanitizedJSON

        val hasPendingSubnet = pendingOutboundRenames.isNotEmpty() || pendingOutboundRemovals.isNotEmpty()
        val shouldSnapshot = hasPendingSubnet || extracted.extractedGroups.isNotEmpty()
        val previousGroups = if (shouldSnapshot) subnetStore.groups(profileId) else emptyList()
        val previousDisk = runCatching { target.readContent() }.getOrNull()
        var wroteDisk = false

        if (hasPendingSubnet) {
            pendingOutboundRenames.forEach { (oldTag, newTag) ->
                subnetStore.renameOutboundReferences(oldTag, newTag, profileId)
            }
            pendingOutboundRemovals.forEach { tag ->
                subnetStore.removeOutboundReferences(tag, profileId)
            }
        }

        try {
            if (validateKernel) {
                validateKernelConfig(finalJSON, profileId, context)
            }
            extracted.extractedGroups.forEach { group ->
                subnetStore.upsertGroup(group, profileId)
            }
            target.writeContent(finalJSON)
            wroteDisk = true
            val updatedProfile = target.copy(lastUpdated = System.currentTimeMillis())
            profileRepo.update(updatedProfile)
            profile = updatedProfile
            rootObject = finalObject
            isDirty = false
            pendingOutboundRenames.clear()
            pendingOutboundRemovals.clear()
            prefs.notifyProfileUpdated()
        } catch (t: Throwable) {
            if (wroteDisk && previousDisk != null) {
                runCatching { target.writeContent(previousDisk) }
            }
            if (shouldSnapshot) {
                runCatching { subnetStore.saveGroups(previousGroups, profileId) }
            }
            throw t
        }
    }

    var outbounds: List<JSONObject>
        get() {
            val arr = rootObject.optJSONArray("outbounds") ?: return emptyList()
            return List(arr.length()) { idx -> arr.optJSONObject(idx) }.filterNotNull()
        }
        set(value) {
            rootObject.put("outbounds", JSONArray(value))
            isDirty = true
        }

    var endpoints: List<JSONObject>
        get() {
            val arr = rootObject.optJSONArray("endpoints") ?: return emptyList()
            return List(arr.length()) { idx -> arr.optJSONObject(idx) }.filterNotNull()
        }
        set(value) {
            if (value.isEmpty()) rootObject.remove("endpoints") else rootObject.put("endpoints", JSONArray(value))
            isDirty = true
        }

    val proxyOutbounds: List<JSONObject>
        get() {
            val regular = outbounds.filter { obj ->
                val type = obj.optString("type", "").lowercase()
                type !in groupTypes && type !in builtinOutboundTypes
            }
            val wgEndpoints = endpoints.filter { obj ->
                obj.optString("type", "").lowercase() in endpointTypes
            }
            return regular + wgEndpoints
        }

    val groupOutbounds: List<JSONObject>
        get() = outbounds.filter { obj ->
            obj.optString("type", "").lowercase() in groupTypes
        }

    val builtinOutbounds: List<JSONObject>
        get() = outbounds.filter { obj ->
            obj.optString("type", "").lowercase() in builtinOutboundTypes
        }

    val builtinOutboundTags: List<String>
        get() = builtinOutbounds
            .mapNotNull { it.optString("tag", "").takeIf(String::isNotEmpty) }
            .distinct()

    val defaultDirectTag: String
        get() = outbounds.firstOrNull { it.optString("type", "").lowercase() == "direct" }
            ?.optString("tag", "")
            ?.takeIf(String::isNotEmpty)
            ?: "direct"

    val allOutboundTags: List<String>
        get() {
            val seen = HashSet<String>()
            val result = ArrayList<String>()
            for (obj in outbounds) {
                val tag = obj.optString("tag", "")
                if (tag.isNotEmpty() && seen.add(tag)) result.add(tag)
            }
            for (obj in endpoints) {
                val tag = obj.optString("tag", "")
                if (tag.isNotEmpty() && seen.add(tag)) result.add(tag)
            }
            for (sg in subnetStore.enabledGroups(profileId)) {
                if (sg.tag.isNotEmpty() && seen.add(sg.tag)) result.add(sg.tag)
            }
            return result
        }

    fun replaceProxyOutbounds(newProxies: List<JSONObject>) {
        val groups = groupOutbounds
        val builtins = outbounds.filter { it.optString("type", "").lowercase() in builtinOutboundTypes }
        val regularProxies = newProxies.filter { it.optString("type", "").lowercase() !in endpointTypes }
        val wgEndpoints = newProxies.filter { it.optString("type", "").lowercase() in endpointTypes }
        val otherEndpoints = endpoints.filter { it.optString("type", "").lowercase() !in endpointTypes }
        outbounds = groups + regularProxies + builtins
        endpoints = wgEndpoints + otherEndpoints
    }

    fun replaceGroupOutbounds(newGroups: List<JSONObject>) {
        val proxies = proxyOutbounds
        val builtins = outbounds.filter { it.optString("type", "").lowercase() in builtinOutboundTypes }
        outbounds = newGroups + proxies + builtins
    }

    fun upsertOutbound(obj: JSONObject, originalTag: String?) {
        val newTag = obj.optString("tag", "").trim()
        require(newTag.isNotEmpty()) { "Tag cannot be empty." }
        val sanitized = JSONObject(obj.toString()).apply { put("tag", newTag) }
        val newType = sanitized.optString("type", "").lowercase()
        val isEndpoint = newType in endpointTypes
        val subnetTags = subnetStore.groups(profileId).mapTo(HashSet()) { it.tag }

        val currentOutbounds = outbounds.toMutableList()
        val currentEndpoints = endpoints.toMutableList()
        val existingOutIdx = if (originalTag != null) currentOutbounds.indexOfFirst { it.optString("tag") == originalTag } else -1
        val existingEpIdx = if (originalTag != null) currentEndpoints.indexOfFirst { it.optString("tag") == originalTag } else -1

        val hasConflict = if (originalTag != null) {
            originalTag != newTag && (
                currentOutbounds.withIndex().any { it.index != existingOutIdx && it.value.optString("tag") == newTag } ||
                    currentEndpoints.withIndex().any { it.index != existingEpIdx && it.value.optString("tag") == newTag } ||
                    newTag in subnetTags
                )
        } else {
            currentOutbounds.any { it.optString("tag") == newTag } ||
                currentEndpoints.any { it.optString("tag") == newTag } ||
                newTag in subnetTags
        }
        if (hasConflict) error("Tag \"$newTag\" already exists.")

        if (existingEpIdx >= 0) {
            if (isEndpoint) {
                currentEndpoints[existingEpIdx] = sanitized
            } else {
                currentEndpoints.removeAt(existingEpIdx)
                if (newType in groupTypes) {
                    val lastGroupIdx = currentOutbounds.indexOfLast { it.optString("type", "").lowercase() in groupTypes }
                    currentOutbounds.add(if (lastGroupIdx >= 0) lastGroupIdx + 1 else 0, sanitized)
                } else {
                    val firstBuiltinIdx = currentOutbounds.indexOfFirst { it.optString("type", "").lowercase() in builtinOutboundTypes }
                    if (firstBuiltinIdx >= 0) currentOutbounds.add(firstBuiltinIdx, sanitized) else currentOutbounds.add(sanitized)
                }
            }
            outbounds = currentOutbounds
            endpoints = currentEndpoints
            if (originalTag != null && originalTag != newTag) {
                renameReferences(originalTag, newTag)
            }
            return
        }

        if (existingOutIdx >= 0) {
            if (isEndpoint) {
                currentOutbounds.removeAt(existingOutIdx)
                currentEndpoints.add(sanitized)
            } else {
                currentOutbounds[existingOutIdx] = sanitized
            }
            outbounds = currentOutbounds
            endpoints = currentEndpoints
            if (originalTag != null && originalTag != newTag) {
                renameReferences(originalTag, newTag)
            }
            return
        }

        if (isEndpoint) {
            currentEndpoints.add(sanitized)
            endpoints = currentEndpoints
        } else if (newType in groupTypes) {
            val lastGroupIdx = currentOutbounds.indexOfLast { it.optString("type", "").lowercase() in groupTypes }
            currentOutbounds.add(if (lastGroupIdx >= 0) lastGroupIdx + 1 else 0, sanitized)
            outbounds = currentOutbounds
        } else {
            val firstBuiltinIdx = currentOutbounds.indexOfFirst { it.optString("type", "").lowercase() in builtinOutboundTypes }
            if (firstBuiltinIdx >= 0) currentOutbounds.add(firstBuiltinIdx, sanitized) else currentOutbounds.add(sanitized)
            outbounds = currentOutbounds
        }
    }

    fun appendProxies(newProxies: List<JSONObject>) {
        val existingTags = allOutboundTags.toMutableSet()
        val current = proxyOutbounds.toMutableList()
        for (raw in newProxies) {
            val copy = JSONObject(raw.toString())
            val baseTag = copy.optString("tag", "").trim().ifEmpty { "proxy" }
            var candidate = baseTag
            var suffix = 2
            while (!existingTags.add(candidate)) {
                candidate = "$baseTag-$suffix"
                suffix++
            }
            copy.put("tag", candidate)
            current.add(copy)
        }
        replaceProxyOutbounds(current)
    }

    fun referencesToTag(tag: String): List<String> {
        val hits = ArrayList<String>()
        for (dict in outbounds) {
            val ownerTag = dict.optString("tag", "")
            if (ownerTag == tag) continue
            val list = dict.optJSONArray("outbounds").toStringList()
            if (tag in list || dict.optString("default", "") == tag) {
                hits.add("Group \"$ownerTag\"")
            }
            if (dict.optString("detour", "") == tag) {
                hits.add("Outbound \"$ownerTag\" detour")
            }
        }
        for (dict in endpoints) {
            val ownerTag = dict.optString("tag", "")
            if (ownerTag == tag) continue
            if (dict.optString("detour", "") == tag) {
                hits.add("Endpoint \"$ownerTag\" detour")
            }
        }
        for (sg in subnetStore.groups(profileId)) {
            if (sg.tag == tag) continue
            if (sg.defaultOutbound == tag || sg.rules.any { it.outboundTag == tag }) {
                hits.add("Subnet \"${sg.tag}\"")
            }
        }
        rootObject.optJSONObject("route")?.let { route ->
            if (route.optString("final", "") == tag) hits.add("route.final")
            route.optJSONArray("rule_set")?.let { ruleSets ->
                for (i in 0 until ruleSets.length()) {
                    val rs = ruleSets.optJSONObject(i) ?: continue
                    if (rs.optString("download_detour", "") == tag) {
                        hits.add("Rule Set \"${rs.optString("tag")}\"")
                    }
                }
            }
            val count = countOutboundReferencesInRules(route.optJSONArray("rules"), tag)
            if (count > 0) hits.add("$count Route Rule(s)")
        }
        rootObject.optJSONObject("dns")?.let { dns ->
            dns.optJSONArray("servers")?.let { servers ->
                for (i in 0 until servers.length()) {
                    val s = servers.optJSONObject(i) ?: continue
                    if (s.optString("detour", "") == tag) hits.add("DNS \"${s.optString("tag")}\"")
                }
            }
            val count = countOutboundReferencesInRules(dns.optJSONArray("rules"), tag)
            if (count > 0) hits.add("$count DNS Rule(s)")
        }
        return hits
    }

    private fun countOutboundReferencesInRules(rules: JSONArray?, tag: String): Int {
        if (rules == null) return 0
        var count = 0
        for (i in 0 until rules.length()) {
            val rule = rules.optJSONObject(i) ?: continue
            val out = rule.opt("outbound")
            if (out is String && out == tag) count++
            else if (out is JSONArray && tag in out.toStringList()) count++
            count += countOutboundReferencesInRules(rule.optJSONArray("rules"), tag)
        }
        return count
    }

    fun renameReferences(oldTag: String, newTag: String) {
        if (oldTag.isEmpty() || oldTag == newTag) return
        val current = outbounds.map { orig ->
            val obj = JSONObject(orig.toString())
            val list = obj.optJSONArray("outbounds")?.toStringList()
            if (list != null && oldTag in list) {
                obj.put("outbounds", JSONArray(list.map { if (it == oldTag) newTag else it }))
            }
            if (obj.optString("default", "") == oldTag) obj.put("default", newTag)
            if (obj.optString("detour", "") == oldTag) obj.put("detour", newTag)
            obj
        }
        outbounds = current
        endpoints = endpoints.map { orig ->
            val obj = JSONObject(orig.toString())
            if (obj.optString("detour", "") == oldTag) obj.put("detour", newTag)
            obj
        }

        rootObject.optJSONObject("route")?.let { route ->
            if (route.optString("final", "") == oldTag) route.put("final", newTag)
            route.optJSONArray("rule_set")?.let { rs ->
                for (i in 0 until rs.length()) {
                    val item = rs.optJSONObject(i) ?: continue
                    if (item.optString("download_detour", "") == oldTag) item.put("download_detour", newTag)
                }
            }
            renameOutboundInRules(route.optJSONArray("rules"), oldTag, newTag)
        }
        rootObject.optJSONObject("dns")?.let { dns ->
            dns.optJSONArray("servers")?.let { servers ->
                for (i in 0 until servers.length()) {
                    val s = servers.optJSONObject(i) ?: continue
                    if (s.optString("detour", "") == oldTag) s.put("detour", newTag)
                }
            }
            renameOutboundInRules(dns.optJSONArray("rules"), oldTag, newTag)
        }
        pendingOutboundRenames.add(oldTag to newTag)
        isDirty = true
    }

    private fun renameOutboundInRules(rules: JSONArray?, oldTag: String, newTag: String) {
        if (rules == null) return
        for (i in 0 until rules.length()) {
            val rule = rules.optJSONObject(i) ?: continue
            val out = rule.opt("outbound")
            if (out is String && out == oldTag) {
                rule.put("outbound", newTag)
            } else if (out is JSONArray) {
                val mapped = out.toStringList().map { if (it == oldTag) newTag else it }
                rule.put("outbound", JSONArray(mapped))
            }
            renameOutboundInRules(rule.optJSONArray("rules"), oldTag, newTag)
        }
    }

    fun removeOutboundAndCleanReferences(tag: String) {
        val current = outbounds.filterNot { it.optString("tag") == tag }.map { orig ->
            val obj = JSONObject(orig.toString())
            val list = obj.optJSONArray("outbounds")?.toStringList()?.filter { it != tag }
            if (list != null) {
                obj.put("outbounds", JSONArray(list))
            }
            if (obj.optString("default", "") == tag) {
                val first = list?.firstOrNull()
                if (first != null) obj.put("default", first) else obj.remove("default")
            }
            if (obj.optString("detour", "") == tag) obj.remove("detour")
            obj
        }
        outbounds = current
        endpoints = endpoints.filterNot { it.optString("tag") == tag }.map { orig ->
            val obj = JSONObject(orig.toString())
            if (obj.optString("detour", "") == tag) obj.remove("detour")
            obj
        }

        rootObject.optJSONObject("route")?.let { route ->
            if (route.optString("final", "") == tag) route.remove("final")
            route.optJSONArray("rule_set")?.let { rs ->
                for (i in 0 until rs.length()) {
                    val item = rs.optJSONObject(i) ?: continue
                    if (item.optString("download_detour", "") == tag) item.remove("download_detour")
                }
            }
            removeOutboundInRules(route.optJSONArray("rules"), tag)
            if (route.length() == 0) rootObject.remove("route")
        }
        rootObject.optJSONObject("dns")?.let { dns ->
            dns.optJSONArray("servers")?.let { servers ->
                for (i in 0 until servers.length()) {
                    val s = servers.optJSONObject(i) ?: continue
                    if (s.optString("detour", "") == tag) s.remove("detour")
                }
            }
            removeOutboundInRules(dns.optJSONArray("rules"), tag)
            if (dns.length() == 0) rootObject.remove("dns")
        }
        pendingOutboundRemovals.add(tag)
        isDirty = true
    }

    private fun removeOutboundInRules(rules: JSONArray?, tag: String) {
        if (rules == null) return
        for (i in 0 until rules.length()) {
            val rule = rules.optJSONObject(i) ?: continue
            val out = rule.opt("outbound")
            if (out is String && out == tag) {
                rule.remove("outbound")
            } else if (out is JSONArray) {
                val filtered = out.toStringList().filter { it != tag }
                if (filtered.isEmpty()) rule.remove("outbound") else rule.put("outbound", JSONArray(filtered))
            }
            removeOutboundInRules(rule.optJSONArray("rules"), tag)
        }
    }

    var ruleSets: List<JSONObject>
        get() {
            val arr = rootObject.optJSONObject("route")?.optJSONArray("rule_set") ?: return emptyList()
            return List(arr.length()) { arr.optJSONObject(it) }.filterNotNull()
        }
        set(value) {
            val route = rootObject.optJSONObject("route") ?: JSONObject()
            if (value.isEmpty()) route.remove("rule_set") else route.put("rule_set", JSONArray(value))
            if (route.length() == 0) rootObject.remove("route") else rootObject.put("route", route)
            isDirty = true
        }

    var routeRules: List<JSONObject>
        get() {
            val arr = rootObject.optJSONObject("route")?.optJSONArray("rules") ?: return emptyList()
            return List(arr.length()) { arr.optJSONObject(it) }.filterNotNull()
        }
        set(value) {
            val route = rootObject.optJSONObject("route") ?: JSONObject()
            if (value.isEmpty()) route.remove("rules") else route.put("rules", JSONArray(value))
            if (route.length() == 0) rootObject.remove("route") else rootObject.put("route", route)
            isDirty = true
        }

    var routeFinal: String
        get() = rootObject.optJSONObject("route")?.optString("final", "") ?: ""
        set(value) {
            val route = rootObject.optJSONObject("route") ?: JSONObject()
            val trimmed = value.trim()
            if (trimmed.isEmpty()) route.remove("final") else route.put("final", trimmed)
            if (route.length() == 0) rootObject.remove("route") else rootObject.put("route", route)
            isDirty = true
        }

    fun moveGroupOutbound(fromIndex: Int, toIndex: Int) {
        val groups = groupOutbounds.toMutableList()
        if (fromIndex !in groups.indices || toIndex !in groups.indices || fromIndex == toIndex) return
        val item = groups.removeAt(fromIndex)
        groups.add(toIndex, item)
        replaceGroupOutbounds(groups)
    }

    fun moveRouteRule(fromIndex: Int, toIndex: Int) {
        val rules = routeRules.toMutableList()
        if (fromIndex !in rules.indices || toIndex !in rules.indices || fromIndex == toIndex) return
        val item = rules.removeAt(fromIndex)
        rules.add(toIndex, item)
        routeRules = rules
    }

    fun removeRouteRuleAt(index: Int) {
        val rules = routeRules.toMutableList()
        if (index !in rules.indices) return
        rules.removeAt(index)
        routeRules = rules
    }

    fun upsertRuleSet(item: com.zsheep.box.model.VisualRuleSetItem, originalTag: String?) {
        val updated = ConfigJSONHelper.upsertRuleSet(item, originalTag, formattedJSON())
        replaceRoot(updated)
    }

    fun removeRuleSet(tag: String) {
        ruleSets = ruleSets.filterNot { it.optString("tag") == tag }
    }

    fun resolveOutboundTag(policyChoice: String): String {
        val upper = policyChoice.trim().uppercase()
        if (upper == "DIRECT") {
            outbounds.firstOrNull { it.optString("type", "").lowercase() == "direct" }
                ?.optString("tag", "")
                ?.takeIf { it.isNotEmpty() }
                ?.let { return it }
            outbounds = outbounds + JSONObject().apply {
                put("type", "direct")
                put("tag", "direct")
            }
            return "direct"
        }
        if (upper == "REJECT") {
            outbounds.firstOrNull { it.optString("type", "").lowercase() == "block" }
                ?.optString("tag", "")
                ?.takeIf { it.isNotEmpty() }
                ?.let { return it }
            outbounds = outbounds + JSONObject().apply {
                put("type", "block")
                put("tag", "block")
            }
            return "block"
        }
        return policyChoice
    }

    fun ensureDirectOutboundIfNeeded(tag: String) {
        if (outbounds.any { it.optString("tag", "") == tag }) return
        if (tag.equals("direct", ignoreCase = true)) {
            outbounds = outbounds + JSONObject().apply {
                put("type", "direct")
                put("tag", tag)
            }
        }
    }

    fun displayPolicyName(outboundTag: String): String {
        val match = outbounds.firstOrNull { it.optString("tag", "") == outboundTag }
        if (match != null) {
            val type = match.optString("type", "").lowercase()
            if (type == "direct") return "DIRECT"
            if (type == "block") return "REJECT"
            return outboundTag
        }
        val lower = outboundTag.trim().lowercase()
        if (lower == "direct") return "DIRECT"
        if (lower == "block" || lower == "reject") return "REJECT"
        return outboundTag
    }

    var logLevel: String
        get() = rootObject.optJSONObject("log")?.optString("level", "error") ?: "error"
        set(value) {
            val log = rootObject.optJSONObject("log") ?: JSONObject()
            val trimmed = value.trim().lowercase()
            if (trimmed.isEmpty()) log.remove("level") else log.put("level", trimmed)
            if (log.length() == 0) rootObject.remove("log") else rootObject.put("log", log)
            isDirty = true
        }
}
