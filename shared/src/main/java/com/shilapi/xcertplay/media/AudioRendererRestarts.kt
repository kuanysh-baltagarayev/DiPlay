package com.shilapi.xcertplay.media

/**
 * When a stream whose audio worker failed may get a new renderer. The first restart is immediate; later ones wait
 * longer, so a decoder or track the head unit keeps refusing is not rebuilt on every packet. The count starts again
 * [HEALTHY_NS] after the last restart: a stream that failed late is a new failure, and one that stayed silent is
 * tried again then.
 */
internal class AudioRendererRestarts {
    var count = 0
        private set
    private var lastStartNs: Long? = null

    /** No restart is left for now. */
    val exhausted: Boolean get() = count >= WAIT_NS.size

    /** Whether to replace the failed renderer now; true uses up one restart. */
    fun due(nowNs: Long): Boolean {
        val last = lastStartNs
        if (last != null && nowNs - last >= HEALTHY_NS) count = 0
        if (exhausted) return false
        if (last != null && nowNs - last < WAIT_NS[count]) return false
        count++
        lastStartNs = nowNs
        return true
    }

    companion object {
        /** Least time since the previous restart, for the first, second and third one. */
        val WAIT_NS = longArrayOf(0L, 1_000_000_000L, 5_000_000_000L)
        const val HEALTHY_NS = 60_000_000_000L
    }
}
