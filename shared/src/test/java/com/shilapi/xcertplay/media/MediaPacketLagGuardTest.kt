package com.shilapi.xcertplay.media

import java.util.concurrent.LinkedBlockingQueue
import org.junit.Assert.*
import org.junit.Test

class MediaPacketLagGuardTest {
    private data class Packet(val sample: Int)

    @Test fun prolongedCompressedBacklogCannotDelayNextSongBySeveralSeconds() {
        val packets = LinkedBlockingQueue<Packet>(192)
        val guard = MediaPacketLagGuard(48_000)
        // Recorded congestion reached 192 AAC packets; each carries 1024 samples (~21ms).
        // Replay one new packet every ~21ms while decode is not keeping up.
        var nowNs = 1_000_000_000L
        var dropped = 0
        repeat(192) { n ->
            if (!packets.offer(Packet(n * 1024))) packets.poll().also { packets.offer(Packet(n * 1024)) }
            dropped += guard.recover(packets, n * 1024, Packet::sample, nowNs)
            nowNs += 21_333_333L
        }
        // A delayed track change must not have >1sec of old RTP queued ahead of it.
        val span = (packets.last().sample.toLong() - packets.peek().sample.toLong())
        assertTrue("compressed backlog remained ${span * 1000 / 48_000}ms", span <= 48_000)
        assertTrue("must eliminate stale packets on sustained overload", dropped > 0)
    }

    /** The 2026-11-30 log: 4 s without music, a burst of late packets, then the usual 0.4 s bursts. */
    @Test fun afterTheCutMusicThatArrivesInNormalBurstsIsKept() {
        val queue = LinkedBlockingQueue<Packet>(192)
        val guard = MediaPacketLagGuard(48_000)
        var nowNs = 1_000_000_000L
        var sample = 0
        fun arrive(count: Int): Int = (0 until count).sumOf {
            sample += 1024
            queue.offer(Packet(sample))
            guard.recover(queue, sample, Packet::sample, nowNs)
        }
        assertEquals(0, arrive(110))
        nowNs += 1_600_000_000L
        assertTrue("the sustained backlog is cut", arrive(1) > 80)
        // About 0.5 s waits; each 0.4 s the player takes 18 packets and the next 18 arrive at once.
        repeat(20) { round ->
            assertEquals("round $round", 0, arrive(18))
            nowNs += 384_000_000L
            repeat(18) { queue.poll() }
        }
    }

    @Test fun afterTheCutABurstStillGetsItsGrace() {
        val queue = LinkedBlockingQueue<Packet>(192)
        val guard = MediaPacketLagGuard(48_000)
        repeat(110) { queue.offer(Packet(it * 1024)) }
        assertEquals(0, guard.recover(queue, 109 * 1024, Packet::sample, 1_000_000_000L))
        assertTrue(guard.recover(queue, 109 * 1024, Packet::sample, 2_600_000_000L) > 0)
        queue.poll()
        assertEquals(0, guard.recover(queue, 109 * 1024, Packet::sample, 2_700_000_000L))
        repeat(80) { queue.offer(Packet((110 + it) * 1024)) }
        assertEquals(0, guard.recover(queue, 189 * 1024, Packet::sample, 2_800_000_000L))
    }

    @Test fun wifiCatchupBurstIsPreservedIfDecoderCatchesUpQuickly() {
        val queue = LinkedBlockingQueue<Packet>(192)
        val guard = MediaPacketLagGuard(48_000)
        repeat(150) { queue.offer(Packet(it * 1024)) }
        // 3.2 seconds' worth of arriving packets after a Wi-Fi outage, delivered instantly.
        assertEquals(0, guard.recover(queue, 149 * 1024, Packet::sample, 1_000_000_000L))
        repeat(110) { queue.poll() } // Healthy consumer immediately catches up
        assertEquals(0, guard.recover(queue, 149 * 1024, Packet::sample, 2_000_000_000L))
        assertEquals(40, queue.size)
    }

    @Test fun rtpWrapDoesNotPretendPacketsAreFourBillionSamplesOld() {
        val q = LinkedBlockingQueue<Packet>(192)
        val g = MediaPacketLagGuard(48_000)
        val oldest = -24_576
        repeat(25) { q.offer(Packet(oldest + it * 1024)) }
        assertEquals(0, g.recover(q, 0, Packet::sample, 1_000_000_000L))
        assertEquals(25, q.size)
    }

    @Test fun noPacketsAndClockResetNeverCauseEviction() {
        val q = LinkedBlockingQueue<Packet>(192)
        val g = MediaPacketLagGuard(48_000)
        assertEquals(0, g.recover(q, 1, Packet::sample, 1_000_000_000L))
        q.offer(Packet(Int.MAX_VALUE))
        assertEquals(0, g.recover(q, 1000, Packet::sample, 9_000_000_000L))
        assertEquals(1, q.size)
    }
}
