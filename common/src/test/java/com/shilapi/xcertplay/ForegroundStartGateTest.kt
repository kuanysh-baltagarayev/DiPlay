package com.shilapi.xcertplay

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class ForegroundStartGateTest {
    private val gate = ForegroundStartGate()
    private val calls = ArrayList<String>()
    private fun start() = gate.start { calls += "start" }
    private fun stop(start: Int = gate.latestStart()) = gate.stop(start) { calls += "stop" }
    private fun started() = gate.started { calls += "self-stop" }

    @Test fun aServiceInTheForegroundIsStoppedAtOnce() {
        start(); started(); stop()
        assertEquals(listOf("start", "stop"), calls)
    }

    @Test fun aStopBeforeTheForegroundWaitsForIt() {
        start(); stop()
        assertEquals(listOf("start"), calls)
        started()
        assertEquals(listOf("start", "self-stop"), calls)
    }

    @Test fun aNewStartCancelsAWaitingStop() {
        start(); stop(); start(); started(); started()
        assertEquals(listOf("start", "start"), calls)
    }

    @Test fun aLateTeardownLeavesANewerStartAlone() {
        start(); started()
        val old = gate.latestStart()
        start(); stop(old); started()
        stop(old)
        assertEquals(listOf("start", "start"), calls)
        stop()
        assertEquals(listOf("start", "start", "stop"), calls)
    }

    @Test fun aRefusedStartLeavesNothingPending() {
        runCatching { gate.start { throw IllegalStateException("not allowed") } }
        stop()
        assertEquals(listOf("stop"), calls)
    }

    @Test fun waitingEndsWithTheAnswerOrTheTime() {
        start()
        gate.awaitStarted(20) // no answer: must return
        val waiter = thread { gate.awaitStarted(60_000) }
        started()
        waiter.join(10_000)
        assertFalse(waiter.isAlive)
    }

    @Test fun theSessionServiceStopsItselfOnlyAfterStartForeground() {
        val app = RuntimeEnvironment.getApplication()
        DiPlaySessionService.start(app)
        DiPlaySessionService.stop(app, DiPlaySessionService.latestStart())
        assertNull(shadowOf(app).nextStoppedService)
        val service = Robolectric.buildService(DiPlaySessionService::class.java, Intent()).create().get()
        // Other tests of this process may have left starts unanswered: answer them all.
        repeat(1_000) { if (!shadowOf(service).isStoppedBySelf) service.onStartCommand(Intent(), 0, it + 1) }
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(1, shadowOf(service).lastForegroundNotificationId)
    }
}
