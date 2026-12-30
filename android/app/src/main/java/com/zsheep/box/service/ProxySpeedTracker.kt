package com.zsheep.box.service

import java.util.Locale
import kotlin.math.max
import kotlin.math.pow

data class ProxyConnectionSample(
    val id: String,
    val uplinkTotal: Long,
    val downlinkTotal: Long,
    val createdAtMs: Long,
)

data class ObservedDnsInput(
    val domain: String,
    val target: String,
    val outbound: String,
    val rule: String,
    val timestampMs: Long,
)

data class DNSCacheRecord(
    val domain: String,
    val targets: List<String>,
    val outbound: String,
    val rule: String,
    val queryCount: Int,
    val lastSeenMs: Long,
)

data class ProxySpeedResult(
    val uplinkSpeed: Long,
    val downlinkSpeed: Long,
)

/**
 * Stateful tracker computing proxy-only uplink/downlink speeds without foreground-resume spikes:
 * - Tick #1 after connect/foreground seeds baseline and reports 0 B/s.
 * - Newly observed connections created BEFORE (lastSampleMs - 500ms) are ignored so pre-existing
 *   cumulative totals don't flood the first active sample after resuming from background.
 */
class ProxySpeedTracker {
    private var hasBaseline = false
    private var lastSampleMs: Long = 0L
    private var lastTotals = HashMap<String, Pair<Long, Long>>()

    var uplinkSpeed: Long = 0L
        private set
    var downlinkSpeed: Long = 0L
        private set

    @Synchronized
    fun reset(clearSpeed: Boolean = true) {
        hasBaseline = false
        lastSampleMs = 0L
        lastTotals.clear()
        if (clearSpeed) {
            uplinkSpeed = 0L
            downlinkSpeed = 0L
        }
    }

    @Synchronized
    fun update(samples: List<ProxyConnectionSample>, nowMs: Long = System.currentTimeMillis()): ProxySpeedResult {
        val nextTotals = HashMap<String, Pair<Long, Long>>(samples.size)
        if (!hasBaseline || lastSampleMs <= 0L) {
            for (s in samples) {
                nextTotals[s.id] = max(0L, s.uplinkTotal) to max(0L, s.downlinkTotal)
            }
            lastTotals = nextTotals
            lastSampleMs = nowMs
            hasBaseline = true
            uplinkSpeed = 0L
            downlinkSpeed = 0L
            return ProxySpeedResult(0L, 0L)
        }

        val elapsedSec = max(0.5, (nowMs - lastSampleMs) / 1000.0)
        val newConnectionCutoffMs = lastSampleMs - 500L
        var deltaUp = 0L
        var deltaDown = 0L

        for (s in samples) {
            val up = max(0L, s.uplinkTotal)
            val down = max(0L, s.downlinkTotal)
            nextTotals[s.id] = up to down

            val prev = lastTotals[s.id]
            if (prev != null) {
                deltaUp += max(0L, up - prev.first)
                deltaDown += max(0L, down - prev.second)
            } else if (s.createdAtMs > 0L && s.createdAtMs >= newConnectionCutoffMs) {
                deltaUp += up
                deltaDown += down
            }
        }

        lastTotals = nextTotals
        lastSampleMs = nowMs
        uplinkSpeed = (deltaUp / elapsedSec).toLong()
        downlinkSpeed = (deltaDown / elapsedSec).toLong()
        return ProxySpeedResult(uplinkSpeed, downlinkSpeed)
    }

    companion object {
        fun isProxyOutbound(outboundTypeRaw: String, outboundNameRaw: String): Boolean {
            val type = outboundTypeRaw.trim().lowercase()
            val name = outboundNameRaw.trim().lowercase()
            if (type == "direct" || type == "block" || type == "dns") return false
            if (type.isEmpty() && (name == "direct" || name == "block" || name == "dns")) return false
            return true
        }

        fun extractTargetAddress(destination: String): String {
            val trimmed = destination.trim()
            if (trimmed.isEmpty()) return ""
            if (trimmed.startsWith("[")) {
                val close = trimmed.indexOf(']')
                if (close > 0) return trimmed.substring(1, close)
            }
            val colon = trimmed.lastIndexOf(':')
            if (colon > 0) {
                val portPart = trimmed.substring(colon + 1)
                if (portPart.all { it.isDigit() }) {
                    return trimmed.substring(0, colon)
                }
            }
            return trimmed
        }

        fun formatBytes(bytes: Long): String {
            val safe = max(0L, bytes)
            if (safe < 1024L) return "$safe B"
            val units = arrayOf("B", "KB", "MB", "GB", "TB")
            var value = safe.toDouble()
            var idx = 0
            while (value >= 1024.0 && idx < units.lastIndex) {
                value /= 1024.0
                idx++
            }
            return if (value >= 100.0) {
                String.format(Locale.US, "%.0f %s", value, units[idx])
            } else if (value >= 10.0) {
                String.format(Locale.US, "%.1f %s", value, units[idx])
            } else {
                String.format(Locale.US, "%.2f %s", value, units[idx])
            }
        }

        fun formatMemoryBytes(bytes: Long): String {
            val safe = max(0L, bytes)
            if (safe < 1024L * 1024L) {
                return formatBytes(safe)
            }
            val mb = safe / (1024.0 * 1024.0)
            return if (mb >= 1024.0) {
                String.format(Locale.US, "%.2f GiB", mb / 1024.0)
            } else {
                String.format(Locale.US, "%.1f MiB", mb)
            }
        }

        fun formatSpeed(bytesPerSec: Long): String = "${formatBytes(bytesPerSec)}/s"
    }
}

class DNSCacheAggregator(private val maxEntries: Int = 500) {
    private val map = LinkedHashMap<String, DNSCacheRecord>()

    @Synchronized
    fun merge(items: List<ObservedDnsInput>): List<DNSCacheRecord> {
        if (items.isEmpty()) return snapshot()
        for (item in items) {
            val key = item.domain.lowercase()
            val existing = map[key]
            if (existing != null) {
                val targets = existing.targets.toMutableList()
                if (item.target.isNotEmpty() && item.target !in targets) {
                    targets.add(0, item.target)
                    while (targets.size > 6) targets.removeAt(targets.lastIndex)
                }
                val latest = max(existing.lastSeenMs, item.timestampMs)
                val isNew = item.timestampMs > existing.lastSeenMs
                map[key] = existing.copy(
                    targets = targets,
                    outbound = item.outbound.ifEmpty { existing.outbound },
                    rule = item.rule.ifEmpty { existing.rule },
                    queryCount = existing.queryCount + if (isNew) 1 else 0,
                    lastSeenMs = latest,
                )
            } else {
                map[key] = DNSCacheRecord(
                    domain = item.domain,
                    targets = if (item.target.isEmpty()) emptyList() else listOf(item.target),
                    outbound = item.outbound,
                    rule = item.rule,
                    queryCount = 1,
                    lastSeenMs = item.timestampMs,
                )
            }
        }
        if (map.size > maxEntries) {
            val keep = map.entries
                .sortedByDescending { it.value.lastSeenMs }
                .take(maxEntries)
                .mapTo(HashSet()) { it.key }
            val iter = map.keys.iterator()
            while (iter.hasNext()) {
                if (iter.next() !in keep) iter.remove()
            }
        }
        return snapshot()
    }

    @Synchronized
    fun clear() {
        map.clear()
    }

    @Synchronized
    fun snapshot(): List<DNSCacheRecord> =
        map.values.sortedByDescending { it.lastSeenMs }
}
