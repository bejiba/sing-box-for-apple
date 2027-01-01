package com.zsheep.box.service

import android.os.SystemClock
import com.zsheep.box.hotspot.ClashApiClient
import com.zsheep.box.hotspot.ClashConnectionsSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Shared single-flight poller for ROOT_DIRECT_TPROXY `/connections` snapshots.
 *
 * Guarantees at most one HTTP polling coroutine runs while single-core mode is active
 * and at least one subscriber (`status` or `connections`) is registered.
 */
internal object ClashConnectionsHub {
    const val BASE_POLL_INTERVAL_MS = 1_500L
    const val MAX_POLL_INTERVAL_MS = 6_000L

    private data class Subscription(
        val onSnapshot: (ClashConnectionsSnapshot, Long) -> Unit,
        val onInactive: () -> Unit,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val subscriptions = LinkedHashMap<Any, Subscription>()

    private var pollJob: Job? = null
    private var currentBackoffMs: Long = BASE_POLL_INTERVAL_MS
    private var lastSnapshot: ClashConnectionsSnapshot? = null
    private var lastElapsedMs: Long = 0L

    internal var activeCheck: () -> Boolean = {
        ClashApiClient.isActive() || VpnController.isRootSingleCoreActive()
    }
    internal var snapshotFetcher: suspend () -> ClashConnectionsSnapshot? = {
        ClashApiClient.getConnections()
    }
    internal var clockMs: () -> Long = {
        SystemClock.elapsedRealtime()
    }

    /**
     * Exponential backoff: 1500ms -> 3000ms -> 6000ms (capped). Resets to 1500ms on success.
     */
    internal fun computeNextBackoffMs(currentIntervalMs: Long, succeeded: Boolean): Long {
        if (succeeded) return BASE_POLL_INTERVAL_MS
        val safeCurrent = currentIntervalMs.coerceAtLeast(BASE_POLL_INTERVAL_MS)
        return (safeCurrent * 2L).coerceAtMost(MAX_POLL_INTERVAL_MS)
    }

    /**
     * Monotonic-clock transfer rate calculation in bytes/second.
     * Returns 0 when baseline is unset, clock does not advance, or counter resets.
     */
    internal fun computeRatePerSec(
        prevTotal: Long,
        currentTotal: Long,
        prevElapsedMs: Long,
        currentElapsedMs: Long,
    ): Long {
        if (prevElapsedMs <= 0L || currentElapsedMs <= prevElapsedMs) return 0L
        val deltaBytes = (currentTotal - prevTotal).coerceAtLeast(0L)
        if (deltaBytes == 0L) return 0L
        val dtSec = (currentElapsedMs - prevElapsedMs) / 1000.0
        return (deltaBytes / dtSec).toLong()
    }

    internal fun shouldBuildConnectionDetail(detailActive: Boolean): Boolean = detailActive

    fun subscribe(
        owner: Any,
        onSnapshot: (ClashConnectionsSnapshot, Long) -> Unit,
        onInactive: () -> Unit = {},
    ) {
        val cachedPair: Pair<ClashConnectionsSnapshot, Long>?
        synchronized(lock) {
            subscriptions[owner] = Subscription(onSnapshot, onInactive)
            cachedPair = lastSnapshot?.let { it to lastElapsedMs }
            if (pollJob?.isActive != true) {
                startPollingLocked()
            }
        }
        if (cachedPair != null && activeCheck()) {
            onSnapshot(cachedPair.first, cachedPair.second)
        }
    }

    fun unsubscribe(owner: Any) {
        val jobToCancel: Job?
        synchronized(lock) {
            subscriptions.remove(owner)
            if (subscriptions.isEmpty()) {
                jobToCancel = pollJob
                pollJob = null
                currentBackoffMs = BASE_POLL_INTERVAL_MS
                lastSnapshot = null
                lastElapsedMs = 0L
            } else {
                jobToCancel = null
            }
        }
        jobToCancel?.cancel()
    }

    internal fun resetForTesting() {
        val jobToCancel: Job?
        synchronized(lock) {
            subscriptions.clear()
            jobToCancel = pollJob
            pollJob = null
            currentBackoffMs = BASE_POLL_INTERVAL_MS
            lastSnapshot = null
            lastElapsedMs = 0L
        }
        jobToCancel?.cancel()
        activeCheck = { ClashApiClient.isActive() || VpnController.isRootSingleCoreActive() }
        snapshotFetcher = { ClashApiClient.getConnections() }
        clockMs = { SystemClock.elapsedRealtime() }
    }

    internal fun activeSubscriberCount(): Int = synchronized(lock) { subscriptions.size }

    private fun startPollingLocked() {
        currentBackoffMs = BASE_POLL_INTERVAL_MS
        pollJob = scope.launch {
            var endedBecauseInactive = false
            try {
                while (currentCoroutineContext().isActive) {
                    val hasSubscribers = synchronized(lock) { subscriptions.isNotEmpty() }
                    if (!hasSubscribers) break
                    if (!activeCheck()) {
                        endedBecauseInactive = true
                        break
                    }

                    val snap = runCatching { snapshotFetcher() }.getOrNull()
                    val nextDelayMs: Long
                    val targets: List<Subscription>
                    val elapsedMs: Long
                    if (snap != null) {
                        elapsedMs = clockMs()
                        synchronized(lock) {
                            currentBackoffMs = computeNextBackoffMs(currentBackoffMs, succeeded = true)
                            nextDelayMs = currentBackoffMs
                            lastSnapshot = snap
                            lastElapsedMs = elapsedMs
                            targets = subscriptions.values.toList()
                        }
                        for (sub in targets) {
                            sub.onSnapshot(snap, elapsedMs)
                        }
                    } else {
                        synchronized(lock) {
                            currentBackoffMs = computeNextBackoffMs(currentBackoffMs, succeeded = false)
                            nextDelayMs = currentBackoffMs
                        }
                    }

                    delay(nextDelayMs)
                }
            } finally {
                val selfJob = currentCoroutineContext()[Job]
                val inactiveTargets: List<Subscription>
                synchronized(lock) {
                    if (pollJob === selfJob) {
                        pollJob = null
                        lastSnapshot = null
                        lastElapsedMs = 0L
                        currentBackoffMs = BASE_POLL_INTERVAL_MS
                    }
                    inactiveTargets = if (endedBecauseInactive) {
                        val copy = subscriptions.values.toList()
                        subscriptions.clear()
                        copy
                    } else {
                        emptyList()
                    }
                }
                for (sub in inactiveTargets) {
                    sub.onInactive()
                }
            }
        }
    }
}
