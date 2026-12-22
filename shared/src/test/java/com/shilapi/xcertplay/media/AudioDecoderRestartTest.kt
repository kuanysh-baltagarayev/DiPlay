package com.shilapi.xcertplay.media

import android.media.MediaCodec
import com.shilapi.xcertplay.airplay.AudioCodecKind
import com.shilapi.xcertplay.airplay.AudioFormat
import com.shilapi.xcertplay.airplay.AudioStreamId
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** A music decoder the head unit does not hand out: asked for again a few times, then the stream stays silent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE,
    shadows = [AudioDecoderRestartTest.NoDecoder::class, MediaTrackRebuildTest.CarTrack::class])
class AudioDecoderRestartTest {
    @Test fun aMissingDecoderIsAskedForAgainAFewTimes() {
        MediaTrackRebuildTest.CarTrack.reset()
        NoDecoder.asked.set(0)
        val reports = CopyOnWriteArrayList<String>()
        var nowNs = 0L
        val sink = AndroidMediaSink(context = RuntimeEnvironment.getApplication(), onAudioDiagnostic = reports::add)
        val clock: () -> Long = { nowNs }
        AndroidMediaSink::class.java.getDeclaredField("audioRestartClock").apply { isAccessible = true }.set(sink, clock)
        val id = AudioStreamId(102, "media")
        val format = AudioFormat(AudioCodecKind.AAC_LC, 48_000, 2, 102, "media")
        fun restarted() = reports.count { it.startsWith("Audio: renderer restarted") }
        try {
            sink.onAudioStarted(id, format, 0)
            for (restart in 1..3) {
                val deadlineNs = System.nanoTime() + 10_000_000_000L
                while (restarted() < restart) {
                    assertTrue(reports.toString(), System.nanoTime() < deadlineNs)
                    sink.onAudioRtp(id, format, ByteArray(100), 0)
                    Thread.sleep(1)
                }
                nowNs += 5_000_000_000L
            }
            // The last renderer stays, so that its statistics go on showing the missing decoder.
            val deadlineNs = System.nanoTime() + 10_000_000_000L
            while (reports.none { it.startsWith("Audio: ready audioType=media") }) {
                assertTrue(reports.toString(), System.nanoTime() < deadlineNs)
                Thread.sleep(1)
            }
            sink.onAudioRtp(id, format, ByteArray(100), 0)
            assertEquals(3, restarted())
            assertEquals(4, NoDecoder.asked.get())
        } finally {
            sink.close()
            MediaTrackRebuildTest.CarTrack.reset()
        }
    }

    @Implements(MediaCodec::class)
    class NoDecoder {
        companion object {
            val asked = AtomicInteger()

            @JvmStatic @Implementation fun createDecoderByType(type: String): MediaCodec {
                asked.incrementAndGet()
                throw IOException("no decoder for $type")
            }
        }
    }
}
