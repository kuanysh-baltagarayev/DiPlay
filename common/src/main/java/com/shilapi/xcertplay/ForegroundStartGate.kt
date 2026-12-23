package com.shilapi.xcertplay

/**
 * Orders the starts and stops of a foreground service. Android ends the whole app ("did not then call
 * Service.startForeground()") when a service is stopped between `startForegroundService` and its own
 * `startForeground`, as a connection closed right after it was opened did. A stop that comes in between
 * therefore waits until the service is in the foreground.
 *
 * Starts and stops come from different threads; each Android call runs under the gate's lock, so none slips
 * in between a check and the call it allows.
 */
internal class ForegroundStartGate {
    private val lock = Object()
    private var pending = 0 // guarded by lock: starts the service has not answered yet
    private var latest = 0 // guarded by lock: the number of the latest start
    private var stopDue = false // guarded by lock: the latest start is to be stopped once it is answered

    /** The latest start, for [stop]: a teardown that takes a while must not stop a service started since. */
    fun latestStart(): Int = synchronized(lock) { latest }

    /** Runs [startService], which asks Android for the foreground service. */
    fun start(startService: () -> Unit) = synchronized(lock) {
        startService() // when it throws, nothing was started
        pending++
        latest++
        stopDue = false
    }

    /** Runs [stopService] now, or leaves the stop to [started] while a start is unanswered. */
    fun stop(start: Int, stopService: () -> Unit) = synchronized(lock) {
        if (start != latest) return@synchronized
        if (pending > 0) stopDue = true else stopService()
    }

    /** The service has called `startForeground` for one start; runs [stopService] when a stop waited for it. */
    fun started(stopService: () -> Unit) = synchronized(lock) {
        if (pending > 0) pending--
        lock.notifyAll()
        if (pending == 0 && stopDue) {
            stopDue = false
            stopService()
        }
    }

    /** Waits up to [millis] until every start is answered; not for the main thread, which answers them. */
    fun awaitStarted(millis: Long) = synchronized(lock) {
        val deadline = System.nanoTime() + millis * 1_000_000
        while (pending > 0) {
            val left = (deadline - System.nanoTime()) / 1_000_000
            if (left <= 0) return@synchronized
            lock.wait(left)
        }
    }
}
