package com.shilapi.xcertplay.airplay

/**
 * Notices an iPhone that goes on drawing the cluster map after `stopUI`.
 *
 * On a Geely KX11 the one `stopUI` sent as the stream is set up was ignored in 5 of about 34 sessions: the hidden map
 * then took 1.6-15 Mbit/s of the car's Wi-Fi for up to 26 minutes, and a second `stopUI` ended it. A hidden map that
 * has stopped sends a few kbit/s.
 *
 * Each `stopUI` gets time to take effect, longer after every repeat, before the stream is measured over [WINDOW_NS].
 * After [MAX_REPEATS] without a quiet window the iPhone is left alone. Called from the stream's receive thread only.
 */
internal class HiddenClusterStreamWatch {
    data class Repeat(val number: Int, val kbps: Long)

    private var hiddenAs: Any? = null
    private var measureFromNs = 0L
    private var windowStartNs: Long? = null
    private var windowBytes = 0L
    private var repeats = 0

    /** The map is shown: its frames are wanted. */
    fun shown() { hiddenAs = null }

    /** A frame of the map that was hidden as [token]; non-null when `stopUI` is due again. */
    fun onHiddenFrame(token: Any, bytes: Int, nowNs: Long): Repeat? {
        if (hiddenAs !== token) {
            hiddenAs = token
            repeats = 0
            measureAfter(nowNs)
        }
        if (nowNs < measureFromNs || repeats >= MAX_REPEATS) return null
        val start = windowStartNs ?: nowNs.also { windowStartNs = it }
        windowBytes += bytes
        val elapsedNs = nowNs - start
        if (elapsedNs < WINDOW_NS) return null
        val kbps = windowBytes * 8_000_000L / elapsedNs
        if (kbps < BUSY_KBPS) {
            repeats = 0
            measureAfter(nowNs)
            return null
        }
        repeats++
        measureAfter(nowNs)
        return Repeat(repeats, kbps)
    }

    private fun measureAfter(nowNs: Long) {
        measureFromNs = nowNs + (SETTLE_NS shl repeats)
        windowStartNs = null
        windowBytes = 0L
    }

    companion object {
        const val SETTLE_NS = 2_000_000_000L
        const val WINDOW_NS = 5_000_000_000L
        const val BUSY_KBPS = 500L
        const val MAX_REPEATS = 5
    }
}
