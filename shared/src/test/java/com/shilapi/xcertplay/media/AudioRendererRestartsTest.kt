package com.shilapi.xcertplay.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioRendererRestartsTest {
    private val second = 1_000_000_000L

    @Test fun restartsAreSpacedAndLimited() {
        val restarts = AudioRendererRestarts()
        assertTrue(restarts.due(0L))
        assertFalse(restarts.due(second - 1))
        assertTrue(restarts.due(second))
        assertFalse(restarts.due(6 * second - 1))
        assertFalse(restarts.exhausted)
        assertTrue(restarts.due(6 * second))
        assertTrue(restarts.exhausted)
        assertFalse(restarts.due(65 * second))
    }

    @Test fun aLaterFailureStartsTheCountAgain() {
        val restarts = AudioRendererRestarts()
        listOf(0L, second, 6 * second).forEach { assertTrue(restarts.due(it)) }
        assertTrue(restarts.due(66 * second))
        assertEquals(1, restarts.count)
    }
}
