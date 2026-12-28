package com.zsheep.box.subnet

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
enum class SubnetConditionType(val raw: String, val labelEn: String, val labelZh: String) {
    SSID("SSID", "SSID", "SSID"),
    BSSID("BSSID", "BSSID", "BSSID"),
    ROUTER("ROUTER", "Router IP", "路由器 IP"),
    TYPE("TYPE", "Network Type", "网络类型"),
    SIM("SIM", "SIM Slot", "SIM 卡槽"),
    ;

    val requiresLocationPermission: Boolean
        get() = this == SSID || this == BSSID

    val requiresPhoneStatePermission: Boolean
        get() = this == SIM

    companion object {
        fun fromRaw(raw: String): SubnetConditionType? =
            entries.firstOrNull { it.raw.equals(raw.trim(), ignoreCase = true) }
    }
}

enum class PhysicalNetworkType(val raw: String) {
    WIFI("WIFI"),
    CELLULAR("CELLULAR"),
    WIRED("WIRED"),
    UNKNOWN("UNKNOWN"),
    ;

    companion object {
        val selectableCases: List<PhysicalNetworkType> = listOf(WIFI, CELLULAR, WIRED)
    }
}

enum class SimSlot(val raw: String) {
    SIM1("SIM1"),
    SIM2("SIM2"),
    ;

    companion object {
        val selectableCases: List<SimSlot> = listOf(SIM1, SIM2)
    }
}

@Serializable
data class SubnetRuleItem(
    val id: String = UUID.randomUUID().toString(),
    val type: SubnetConditionType,
    val pattern: String,
    val outboundTag: String,
)

@Serializable
data class SubnetGroupConfig(
    val tag: String,
    val rules: List<SubnetRuleItem> = emptyList(),
    val defaultOutbound: String = "",
    val interruptExistConnections: Boolean = true,
    val enabled: Boolean = true,
) {
    val allCandidateOutbounds: List<String>
        get() {
            val seen = HashSet<String>()
            val result = ArrayList<String>()
            for (candidate in rules.map { it.outboundTag } + defaultOutbound) {
                val trimmed = candidate.trim()
                if (trimmed.isEmpty()) continue
                if (seen.add(trimmed)) result.add(trimmed)
            }
            return result
        }
}

data class NetworkEnvironmentSnapshot(
    val type: PhysicalNetworkType = PhysicalNetworkType.UNKNOWN,
    val ssid: String? = null,
    val bssid: String? = null,
    val router: String? = null,
    val interfaceName: String? = null,
    val activeDataSimSlot: String? = null,
    val activeDataSimCarrier: String? = null,
    val activeDataSubscriptionId: Int = -1,
    val timestampMs: Long = System.currentTimeMillis(),
) {
    val normalizedBssid: String? = bssid?.let { SubnetMatcher.normalizeBSSID(it) }

    val environmentKey: String
        get() = "${type.raw}|${ssid.orEmpty()}|${normalizedBssid.orEmpty()}|${router.orEmpty()}|${interfaceName.orEmpty()}|${activeDataSimSlot.orEmpty()}|$activeDataSubscriptionId"
}

data class SubnetMatchResult(
    val selectedOutbound: String,
    val matchedRuleIndex: Int?,
    val matchedRule: SubnetRuleItem?,
)

object SubnetMatcher {
    fun evaluate(
        group: SubnetGroupConfig,
        snapshot: NetworkEnvironmentSnapshot,
    ): SubnetMatchResult {
        group.rules.forEachIndexed { index, rule ->
            val target = rule.outboundTag.trim()
            if (target.isEmpty()) return@forEachIndexed
            if (matches(rule, snapshot)) {
                return SubnetMatchResult(
                    selectedOutbound = target,
                    matchedRuleIndex = index,
                    matchedRule = rule,
                )
            }
        }
        return SubnetMatchResult(
            selectedOutbound = group.defaultOutbound.trim(),
            matchedRuleIndex = null,
            matchedRule = null,
        )
    }

    fun matches(rule: SubnetRuleItem, snapshot: NetworkEnvironmentSnapshot): Boolean {
        val pattern = rule.pattern.trim()
        if (pattern.isEmpty()) return false
        return when (rule.type) {
            SubnetConditionType.SSID -> {
                val ssid = snapshot.ssid?.takeIf { it.isNotEmpty() } ?: return false
                wildcardMatch(pattern = pattern, value = ssid, caseInsensitive = false)
            }
            SubnetConditionType.BSSID -> {
                val rawBssid = snapshot.normalizedBssid?.takeIf { it.isNotEmpty() }
                    ?: snapshot.bssid?.takeIf { it.isNotEmpty() }
                    ?: return false
                wildcardMatch(
                    pattern = normalizeBSSIDPattern(pattern),
                    value = normalizeBSSID(rawBssid),
                    caseInsensitive = true,
                )
            }
            SubnetConditionType.ROUTER -> {
                val router = snapshot.router?.takeIf { it.isNotEmpty() } ?: return false
                wildcardMatch(
                    pattern = pattern.lowercase(),
                    value = router.trim().lowercase(),
                    caseInsensitive = true,
                )
            }
            SubnetConditionType.TYPE -> {
                val expected = pattern.uppercase()
                when (expected) {
                    "ETHERNET", "LAN" -> snapshot.type == PhysicalNetworkType.WIRED
                    "4G", "5G", "WWAN" -> snapshot.type == PhysicalNetworkType.CELLULAR
                    else -> snapshot.type.raw == expected
                }
            }
            SubnetConditionType.SIM -> {
                if (snapshot.type != PhysicalNetworkType.CELLULAR) return false
                val normalizedPattern = normalizeSimSlot(pattern)
                val activeSlot = normalizeSimSlot(snapshot.activeDataSimSlot)
                if (normalizedPattern != null) {
                    activeSlot == normalizedPattern
                } else {
                    val carrier = snapshot.activeDataSimCarrier?.takeIf { it.isNotEmpty() } ?: return false
                    wildcardMatch(pattern = pattern, value = carrier, caseInsensitive = true)
                }
            }
        }
    }

    fun normalizeSimSlot(raw: String?): String? {
        val compact = raw?.trim()?.uppercase()?.replace(" ", "")?.replace("-", "")?.replace("_", "") ?: return null
        return when (compact) {
            "SIM1", "SLOT1", "1" -> SimSlot.SIM1.raw
            "SIM2", "SLOT2", "2" -> SimSlot.SIM2.raw
            else -> null
        }
    }

    fun normalizeBSSID(raw: String): String {
        val cleaned = raw.trim().replace('-', ':').lowercase()
        val parts = cleaned.split(':')
        if (parts.size != 6) return cleaned
        return parts.joinToString(":") { if (it.length == 1) "0$it" else it }
    }

    fun normalizeBSSIDPattern(raw: String): String {
        val cleaned = raw.trim().replace('-', ':').lowercase()
        val parts = cleaned.split(':')
        if (parts.size != 6) return cleaned
        return parts.joinToString(":") { part ->
            if ('*' in part || '?' in part) part
            else if (part.length == 1) "0$part" else part
        }
    }

    fun wildcardMatch(
        pattern: String,
        value: String,
        caseInsensitive: Boolean,
    ): Boolean {
        val p = if (caseInsensitive) pattern.lowercase() else pattern
        val v = if (caseInsensitive) value.lowercase() else value
        var pIdx = 0
        var vIdx = 0
        var starIdx = -1
        var matchIdx = 0

        while (vIdx < v.length) {
            if (pIdx < p.length && (p[pIdx] == '?' || p[pIdx] == v[vIdx])) {
                pIdx++
                vIdx++
            } else if (pIdx < p.length && p[pIdx] == '*') {
                starIdx = pIdx
                matchIdx = vIdx
                pIdx++
            } else if (starIdx != -1) {
                pIdx = starIdx + 1
                matchIdx++
                vIdx = matchIdx
            } else {
                return false
            }
        }

        while (pIdx < p.length && p[pIdx] == '*') {
            pIdx++
        }
        return pIdx == p.length
    }
}
