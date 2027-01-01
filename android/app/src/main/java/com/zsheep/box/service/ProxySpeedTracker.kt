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
    private var scratchTotals = HashMap<String, Pair<Long, Long>>()

    var uplinkSpeed: Long = 0L
        private set
    var downlinkSpeed: Long = 0L
        private set

    @Synchronized
    fun reset(clearSpeed: Boolean = true) {
        hasBaseline = false
        lastSampleMs = 0L
        lastTotals.clear()
        scratchTotals.clear()
        if (clearSpeed) {
            uplinkSpeed = 0L
            downlinkSpeed = 0L
        }
    }

    @Synchronized
    fun update(samples: List<ProxyConnectionSample>, nowMs: Long = System.currentTimeMillis()): ProxySpeedResult {
        scratchTotals.clear()
        if (!hasBaseline || lastSampleMs <= 0L) {
            for (s in samples) {
                scratchTotals[s.id] = max(0L, s.uplinkTotal) to max(0L, s.downlinkTotal)
            }
            val prevMap = lastTotals
            lastTotals = scratchTotals
            scratchTotals = prevMap
            scratchTotals.clear()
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
            scratchTotals[s.id] = up to down

            val prev = lastTotals[s.id]
            if (prev != null) {
                deltaUp += max(0L, up - prev.first)
                deltaDown += max(0L, down - prev.second)
            } else if (s.createdAtMs > 0L && s.createdAtMs >= newConnectionCutoffMs) {
                deltaUp += up
                deltaDown += down
            }
        }

        val prevMap = lastTotals
        lastTotals = scratchTotals
        scratchTotals = prevMap
        scratchTotals.clear()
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
    private var dirty = false
    private var cachedSnapshot: List<DNSCacheRecord> = emptyList()

    @Synchronized
    fun merge(items: List<ObservedDnsInput>): List<DNSCacheRecord> {
        mergeItems(items)
        return snapshot()
    }

    @Synchronized
    fun mergeItems(items: List<ObservedDnsInput>): Int {
        if (items.isEmpty()) return map.size
        var mutated = false
        for (item in items) {
            val key = item.domain.lowercase()
            val existing = map[key]
            if (existing != null) {
                val targetsChanged = item.target.isNotEmpty() && item.target !in existing.targets
                val targets = if (targetsChanged) {
                    val updatedTargets = ArrayList<String>(minOf(existing.targets.size + 1, 6))
                    updatedTargets.add(item.target)
                    val limit = minOf(existing.targets.size, 5)
                    for (idx in 0 until limit) {
                        updatedTargets.add(existing.targets[idx])
                    }
                    updatedTargets
                } else {
                    existing.targets
                }
                val nextOutbound = item.outbound.ifEmpty { existing.outbound }
                val nextRule = item.rule.ifEmpty { existing.rule }
                val latest = max(existing.lastSeenMs, item.timestampMs)
                val isNew = item.timestampMs > existing.lastSeenMs
                if (targetsChanged ||
                    nextOutbound != existing.outbound ||
                    nextRule != existing.rule ||
                    isNew ||
                    latest != existing.lastSeenMs
                ) {
                    map[key] = existing.copy(
                        targets = targets,
                        outbound = nextOutbound,
                        rule = nextRule,
                        queryCount = existing.queryCount + if (isNew) 1 else 0,
                        lastSeenMs = latest,
                    )
                    mutated = true
                }
            } else {
                map[key] = DNSCacheRecord(
                    domain = item.domain,
                    targets = if (item.target.isEmpty()) emptyList() else listOf(item.target),
                    outbound = item.outbound,
                    rule = item.rule,
                    queryCount = 1,
                    lastSeenMs = item.timestampMs,
                )
                mutated = true
            }
        }
        if (map.size > maxEntries) {
            val keep = map.entries
                .sortedByDescending { it.value.lastSeenMs }
                .take(maxEntries)
                .mapTo(HashSet()) { it.key }
            val iter = map.keys.iterator()
            while (iter.hasNext()) {
                if (iter.next() !in keep) {
                    iter.remove()
                    mutated = true
                }
            }
        }
        if (mutated) {
            dirty = true
        }
        return map.size
    }

    @Synchronized
    fun size(): Int = map.size

    @Synchronized
    fun clear() {
        map.clear()
        cachedSnapshot = emptyList()
        dirty = false
    }

    @Synchronized
    fun snapshot(): List<DNSCacheRecord> {
        if (dirty) {
            cachedSnapshot = map.values.sortedByDescending { it.lastSeenMs }
            dirty = false
        }
        return cachedSnapshot
    }
}
