package com.zsheep.box.subnet

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
private data class SubnetPolicyRootFile(
    val profiles: MutableMap<String, List<SubnetGroupConfig>> = mutableMapOf(),
)

class SubnetPolicyStore private constructor(context: Context) {
    private val lock = Any()
    private val file = File(context.filesDir, "subnet_policies.json")
    private val jsonCodec = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun loadRootLocked(): SubnetPolicyRootFile {
        if (!file.exists()) return SubnetPolicyRootFile()
        return runCatching {
            jsonCodec.decodeFromString<SubnetPolicyRootFile>(file.readText(Charsets.UTF_8))
        }.getOrElse { SubnetPolicyRootFile() }
    }

    private fun saveRootLocked(root: SubnetPolicyRootFile) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(jsonCodec.encodeToString(root), Charsets.UTF_8)
        tmp.renameTo(file)
    }

    fun groups(profileId: Long): List<SubnetGroupConfig> = synchronized(lock) {
        loadRootLocked().profiles[profileId.toString()] ?: emptyList()
    }

    fun enabledGroups(profileId: Long): List<SubnetGroupConfig> =
        groups(profileId).filter { it.enabled }

    fun enabledGroupTags(profileId: Long): Set<String> =
        enabledGroups(profileId).mapTo(HashSet()) { it.tag }

    fun saveGroups(groups: List<SubnetGroupConfig>, profileId: Long) = synchronized(lock) {
        val root = loadRootLocked()
        root.profiles[profileId.toString()] = groups
        saveRootLocked(root)
    }

    fun group(tag: String, profileId: Long): SubnetGroupConfig? = synchronized(lock) {
        groups(profileId).firstOrNull { it.tag == tag }
    }

    fun upsertGroup(group: SubnetGroupConfig, profileId: Long, originalTag: String? = null) = synchronized(lock) {
        val root = loadRootLocked()
        val current = (root.profiles[profileId.toString()] ?: emptyList()).toMutableList()
        if (originalTag != null && originalTag != group.tag) {
            current.removeIf { it.tag == originalTag }
        }
        val idx = current.indexOfFirst { it.tag == group.tag }
        if (idx >= 0) current[idx] = group else current.add(group)
        root.profiles[profileId.toString()] = current
        saveRootLocked(root)
    }

    fun deleteGroup(tag: String, profileId: Long) = synchronized(lock) {
        val root = loadRootLocked()
        val current = root.profiles[profileId.toString()] ?: return@synchronized
        root.profiles[profileId.toString()] = current.filterNot { it.tag == tag }
        saveRootLocked(root)
    }

    fun renameOutboundReferences(oldTag: String, newTag: String, profileId: Long) = synchronized(lock) {
        if (oldTag.isEmpty() || oldTag == newTag) return@synchronized
        val root = loadRootLocked()
        val current = root.profiles[profileId.toString()] ?: return@synchronized
        val updated = current.map { group ->
            group.copy(
                defaultOutbound = if (group.defaultOutbound == oldTag) newTag else group.defaultOutbound,
                rules = group.rules.map { rule ->
                    if (rule.outboundTag == oldTag) rule.copy(outboundTag = newTag) else rule
                },
            )
        }
        root.profiles[profileId.toString()] = updated
        saveRootLocked(root)
    }

    fun removeOutboundReferences(tag: String, profileId: Long) = synchronized(lock) {
        val root = loadRootLocked()
        val current = root.profiles[profileId.toString()] ?: return@synchronized
        val updated = current.map { group ->
            group.copy(
                defaultOutbound = if (group.defaultOutbound == tag) "" else group.defaultOutbound,
                rules = group.rules.filterNot { it.outboundTag == tag },
            )
        }
        root.profiles[profileId.toString()] = updated
        saveRootLocked(root)
    }

    fun deleteData(profileId: Long) = synchronized(lock) {
        val root = loadRootLocked()
        if (root.profiles.remove(profileId.toString()) != null) {
            saveRootLocked(root)
        }
    }

    companion object {
        @Volatile
        private var INSTANCE: SubnetPolicyStore? = null

        fun getInstance(context: Context): SubnetPolicyStore =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: SubnetPolicyStore(context.applicationContext).also { INSTANCE = it }
            }
    }
}
