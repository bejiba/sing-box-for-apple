package com.zsheep.box.subnet

import android.content.Context
import com.zsheep.box.hotspot.ClashApiClient
import io.nekohasekai.libbox.newStandaloneCommandClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SubnetPolicyCoordinator(
    private val context: Context,
    val profileId: Long,
    debounceMs: Long = 400L,
    private val logger: ((String) -> Unit)? = null,
) {
    private val store = SubnetPolicyStore.getInstance(context)
    private val monitor = NetworkEnvironmentMonitor(context, debounceMs)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private var groups: List<SubnetGroupConfig> = emptyList()
    private val lastAppliedSelection = HashMap<String, String>()
    private var lastEnvironmentKey: String? = null
    private var isActive = false

    fun start() {
        synchronized(lock) {
            isActive = true
            groups = store.enabledGroups(profileId)
            lastAppliedSelection.clear()
            lastEnvironmentKey = null
            if (groups.isEmpty()) {
                logger?.invoke("(subnet) no enabled subnet groups for profile $profileId")
                return
            }
            logger?.invoke("(subnet) coordinator started with ${groups.size} group(s)")
        }

        monitor.start { snapshot ->
            scope.launch {
                evaluateAndApply(snapshot, force = false)
            }
        }

        scope.launch {
            delay(180L)
            val initial = monitor.probeCurrentSnapshot()
            evaluateAndApply(initial, force = true)
        }
    }

    fun stop() {
        monitor.stop()
        scope.coroutineContext.cancelChildren()
        synchronized(lock) {
            isActive = false
            groups = emptyList()
            lastAppliedSelection.clear()
            lastEnvironmentKey = null
        }
    }

    suspend fun reloadAndApply(): String = withContext(Dispatchers.IO) {
        val updated = store.enabledGroups(profileId)
        val shouldRun = synchronized(lock) {
            groups = updated
            isActive && updated.isNotEmpty()
        }
        if (shouldRun) {
            monitor.start { snapshot ->
                scope.launch {
                    evaluateAndApply(snapshot, force = false)
                }
            }
            val snap = monitor.probeCurrentSnapshot()
            evaluateAndApply(snap, force = true)
            logger?.invoke("(subnet) reloaded ${updated.size} group(s)")
            "reloaded"
        } else {
            monitor.stop()
            logger?.invoke("(subnet) reload complete: 0 enabled group(s)")
            "empty"
        }
    }

    private suspend fun evaluateAndApply(snapshot: NetworkEnvironmentSnapshot, force: Boolean) {
        val currentGroups: List<SubnetGroupConfig>
        val environmentChanged: Boolean
        synchronized(lock) {
            if (!isActive || groups.isEmpty()) return
            val envKey = snapshot.environmentKey
            environmentChanged = lastEnvironmentKey != envKey
            lastEnvironmentKey = envKey
            if (!force && !environmentChanged) return
            currentGroups = groups
        }

        val pendingLibboxUpdates = ArrayList<Triple<SubnetGroupConfig, SubnetMatchResult, String>>()
        for (group in currentGroups) {
            val result = SubnetMatcher.evaluate(group, snapshot)
            val target = result.selectedOutbound
            if (target.isEmpty()) continue
            val alreadyApplied = synchronized(lock) {
                !force && !environmentChanged && lastAppliedSelection[group.tag] == target
            }
            if (alreadyApplied) continue

            val reason = if (result.matchedRuleIndex != null && result.matchedRule != null) {
                "rule #${result.matchedRuleIndex + 1} [${result.matchedRule.type.raw}=${result.matchedRule.pattern}]"
            } else {
                "default"
            }

            if (ClashApiClient.isActive()) {
                val res = ClashApiClient.selectOutbound(group.tag, target)
                if (!res.ok) {
                    logger?.invoke("(subnet) single-core selectOutbound failed for '${group.tag}' -> '$target': ${res.detail}")
                    continue
                }
                synchronized(lock) {
                    lastAppliedSelection[group.tag] = target
                }
                logger?.invoke(
                    "(subnet) '${group.tag}' -> '$target' ($reason, single-core, net=${snapshot.type.raw}, sim=${snapshot.activeDataSimSlot ?: "-"}, ssid=${snapshot.ssid ?: "-"}, gw=${snapshot.router ?: "-"})",
                )
                continue
            }

            pendingLibboxUpdates.add(Triple(group, result, target))
        }

        if (pendingLibboxUpdates.isNotEmpty()) {
            val client = newStandaloneCommandClient()
            if (client == null) {
                logger?.invoke("(subnet) command client unavailable for ${pendingLibboxUpdates.size} group(s)")
                return
            }
            client.use { c ->
                var appliedAny = false
                for ((group, result, target) in pendingLibboxUpdates) {
                    val reason = if (result.matchedRuleIndex != null && result.matchedRule != null) {
                        "rule #${result.matchedRuleIndex + 1} [${result.matchedRule.type.raw}=${result.matchedRule.pattern}]"
                    } else {
                        "default"
                    }
                    try {
                        c.selectOutbound(group.tag, target)
                        appliedAny = true
                        synchronized(lock) {
                            lastAppliedSelection[group.tag] = target
                        }
                        logger?.invoke(
                            "(subnet) '${group.tag}' -> '$target' ($reason, net=${snapshot.type.raw}, sim=${snapshot.activeDataSimSlot ?: "-"}, ssid=${snapshot.ssid ?: "-"}, gw=${snapshot.router ?: "-"})",
                        )
                    } catch (e: Throwable) {
                        logger?.invoke("(subnet) selectOutbound failed for '${group.tag}' -> '$target': ${e.message}")
                    }
                }
                if (appliedAny) {
                    runCatching { c.closeConnections() }
                }
            }
        }
    }
}
