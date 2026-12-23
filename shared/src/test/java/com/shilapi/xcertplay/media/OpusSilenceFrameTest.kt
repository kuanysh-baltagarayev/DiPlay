package com.shilapi.xcertplay.media

import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.AudioFormat
import com.shilapi.xcertplay.airplay.AudioStreamId
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A call's silence comes as whole three-byte Opus frames; they are played, so the buffer keeps its level. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE, shadows = [MediaTrackRebuildTest.CarTrack::class])
class OpusSilenceFrameTest {
    @Test fun aSilenceFrameIsDecodedAndAShorterPacketIsNot() {
        MediaTrackRebuildTest.CarTrack.reset()
        val reports = CopyOnWriteArrayList<String>()
        val sink = AndroidMediaSink(context = RuntimeEnvironment.getApplication(), onAudioDiagnostic = reports::add)
        val id = AudioStreamId(100, "telephony")
        val format = AudioFormat(AudioCodecKind.OPUS, 48_000, 1, 100, "telephony")
        fun send(sequence: Int, vararg payload: Int) {
            val rtp = ByteArray(12 + payload.size)
            rtp[3] = sequence.toByte()
            payload.forEachIndexed { index, byte -> rtp[12 + index] = byte.toByte() }
            sink.onAudioRtp(id, format, rtp, sequence * 960)
        }
        fun waitFor(what: String) {
            val deadlineNs = System.nanoTime() + 10_000_000_000L
            while (reports.none { what in it }) {
                assertTrue("$what not in $reports", System.nanoTime() < deadlineNs)
                Thread.sleep(5)
            }
        }
        try {
            sink.onAudioStarted(id, format, 0)
            waitFor("Audio: ready audioType=telephony")
            send(1, 0xf8, 0xff, 0xfe)
            send(2, 0xf8)
            Thread.sleep(300) // the worker polls every 10 ms
        } finally {
            sink.onAudioStopped(id)
            sink.close()
        }
        waitFor("decoder stats audioType=telephony")
        val stats = reports.last { "decoder stats audioType=telephony" in it }
        assertTrue(stats, "inputQueuedTotal=1 " in stats && "shortOpusPacketsTotal=1 " in stats)
        MediaTrackRebuildTest.CarTrack.reset()
    }
}
