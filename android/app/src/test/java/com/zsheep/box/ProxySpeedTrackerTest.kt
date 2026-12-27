package com.zsheep.box.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxySpeedTrackerTest {
    @Test
    fun tick1SeedsBaselineWithZeroSpeedAndPreventsPreExistingSpike() {
        val tracker = ProxySpeedTracker()
        val t0 = 10_000L

        // Tick #1: pre-existing connection already accumulated 100 MB
        val first = tracker.update(
            samples = listOf(
                ProxyConnectionSample(
                    id = "conn-1",
                    uplinkTotal = 1_000_000L,
                    downlinkTotal = 100_000_000L,
                    createdAtMs = 1_000L,
                ),
            ),
            nowMs = t0,
        )
        assertEquals(0L, first.uplinkSpeed)
        assertEquals(0L, first.downlinkSpeed)

        // Tick #2 (2s later): conn-1 added 200 KB down; conn-old appeared mid-poll but created long before t0
        val second = tracker.update(
            samples = listOf(
                ProxyConnectionSample(
                    id = "conn-1",
                    uplinkTotal = 1_002_000L,
                    downlinkTotal = 100_200_000L,
                    createdAtMs = 1_000L,
                ),
                ProxyConnectionSample(
                    id = "conn-old",
                    uplinkTotal = 5_000_000L,
                    downlinkTotal = 200_000_000L,
                    createdAtMs = 5_000L, // created before (t0 - 500ms) -> must be ignored!
                ),
                ProxyConnectionSample(
                    id = "conn-new",
                    uplinkTotal = 10_000L,
                    downlinkTotal = 40_000L,
                    createdAtMs = t0 + 100L, // genuinely new connection
                ),
            ),
            nowMs = t0 + 2_000L,
        )

        // deltaUp = 2000 + 10000 = 12000 over 2.0s => 6000 B/s
        // deltaDown = 200000 + 40000 = 240000 over 2.0s => 120000 B/s
        assertEquals(6_000L, second.uplinkSpeed)
        assertEquals(120_000L, second.downlinkSpeed)
    }

    @Test
    fun resetWithoutClearSpeedPreservesValueThenReseedsSafely() {
        val tracker = ProxySpeedTracker()
        tracker.update(
            listOf(ProxyConnectionSample("c1", 0L, 0L, 900L)),
            nowMs = 1_000L,
        )
        tracker.update(
            listOf(ProxyConnectionSample("c1", 4_000L, 8_000L, 900L)),
            nowMs = 3_000L,
        )
        assertEquals(2_000L, tracker.uplinkSpeed)
        assertEquals(4_000L, tracker.downlinkSpeed)

        // Simulate app background pause without zeroing UI
        tracker.reset(clearSpeed = false)
        assertEquals(2_000L, tracker.uplinkSpeed)
        assertEquals(4_000L, tracker.downlinkSpeed)

        // Simulate app foreground resume after 30s where total jumped by 100 MB
        val resumeTick1 = tracker.update(
            listOf(ProxyConnectionSample("c1", 1_000_000L, 100_000_000L, 900L)),
            nowMs = 33_000L,
        )
        assertEquals(0L, resumeTick1.uplinkSpeed)
        assertEquals(0L, resumeTick1.downlinkSpeed)
    }

    @Test
    fun excludesDirectBlockAndDnsOutbounds() {
        assertFalse(ProxySpeedTracker.isProxyOutbound("direct", "direct"))
        assertFalse(ProxySpeedTracker.isProxyOutbound("block", "block"))
        assertFalse(ProxySpeedTracker.isProxyOutbound("dns", "dns-out"))
        assertFalse(ProxySpeedTracker.isProxyOutbound("", "direct"))
        assertTrue(ProxySpeedTracker.isProxyOutbound("vmess", "US-01"))
        assertTrue(ProxySpeedTracker.isProxyOutbound("hysteria2", "HK-Hy2"))
    }
}
