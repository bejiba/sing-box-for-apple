package com.zsheep.box.service

import com.zsheep.box.hotspot.ClashConnectionsSnapshot
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ClashConnectionsHubTest {
    @After
    fun tearDown() {
        ClashConnectionsHub.resetForTesting()
    }

    @Test
    fun backoffEscalatesAndResetsOnSuccess() {
        var interval = ClashConnectionsHub.BASE_POLL_INTERVAL_MS
        assertEquals(1_500L, interval)

        interval = ClashConnectionsHub.computeNextBackoffMs(interval, succeeded = false)
        assertEquals(3_000L, interval)

        interval = ClashConnectionsHub.computeNextBackoffMs(interval, succeeded = false)
        assertEquals(6_000L, interval)

        // Capped at MAX_POLL_INTERVAL_MS
        interval = ClashConnectionsHub.computeNextBackoffMs(interval, succeeded = false)
        assertEquals(6_000L, interval)

        // Resets immediately upon recovery
        interval = ClashConnectionsHub.computeNextBackoffMs(interval, succeeded = true)
        assertEquals(1_500L, interval)
    }

    @Test
    fun monotonicRateHandlesNormalDeltaZeroDtBackwardClockAndReset() {
        // Normal 1.5s delta: 3000 bytes / 1.5s = 2000 B/s
        assertEquals(
            2_000L,
            ClashConnectionsHub.computeRatePerSec(
                prevTotal = 1_000L,
                currentTotal = 4_000L,
                prevElapsedMs = 10_000L,
                currentElapsedMs = 11_500L,
            ),
        )
        // Missing baseline
        assertEquals(
            0L,
            ClashConnectionsHub.computeRatePerSec(
                prevTotal = 1_000L,
                currentTotal = 4_000L,
                prevElapsedMs = 0L,
                currentElapsedMs = 11_500L,
            ),
        )
        // Zero / backward clock delta must yield 0 instead of spike/divide-by-zero
        assertEquals(
            0L,
            ClashConnectionsHub.computeRatePerSec(
                prevTotal = 1_000L,
                currentTotal = 4_000L,
                prevElapsedMs = 12_000L,
                currentElapsedMs = 12_000L,
            ),
        )
        assertEquals(
            0L,
            ClashConnectionsHub.computeRatePerSec(
                prevTotal = 1_000L,
                currentTotal = 4_000L,
                prevElapsedMs = 12_000L,
                currentElapsedMs = 11_000L,
            ),
        )
        // Counter reset (currentTotal < prevTotal) clamps to 0
        assertEquals(
            0L,
            ClashConnectionsHub.computeRatePerSec(
                prevTotal = 5_000L,
                currentTotal = 1_000L,
                prevElapsedMs = 10_000L,
                currentElapsedMs = 11_500L,
            ),
        )
    }

    @Test
    fun detailGatingHelperReflectsActiveFlag() {
        assertFalse(ClashConnectionsHub.shouldBuildConnectionDetail(false))
        assertTrue(ClashConnectionsHub.shouldBuildConnectionDetail(true))
    }

    @Test
    fun multipleSubscribersShareSingleFetchAndUnsubscribeClearsHub() {
        val fetchCount = AtomicInteger(0)
        val firstBatch = CountDownLatch(2)
        val statusOwner = Any()
        val connectionsOwner = Any()

        ClashConnectionsHub.activeCheck = { true }
        ClashConnectionsHub.clockMs = { 10_000L }
        ClashConnectionsHub.snapshotFetcher = {
            fetchCount.incrementAndGet()
            ClashConnectionsSnapshot(uploadTotal = 100L, downloadTotal = 200L)
        }

        ClashConnectionsHub.subscribe(
            owner = statusOwner,
            onSnapshot = { _, _ -> firstBatch.countDown() },
        )
        ClashConnectionsHub.subscribe(
            owner = connectionsOwner,
            onSnapshot = { _, _ -> firstBatch.countDown() },
        )

        assertTrue("Both subscribers should receive initial snapshot", firstBatch.await(2, TimeUnit.SECONDS))
        assertEquals("Shared hub must issue only 1 fetch for 2 subscribers", 1, fetchCount.get())
        assertEquals(2, ClashConnectionsHub.activeSubscriberCount())

        ClashConnectionsHub.unsubscribe(statusOwner)
        assertEquals(1, ClashConnectionsHub.activeSubscriberCount())
        ClashConnectionsHub.unsubscribe(connectionsOwner)
        assertEquals(0, ClashConnectionsHub.activeSubscriberCount())
    }
}
