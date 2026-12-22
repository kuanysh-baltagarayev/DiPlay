package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenClusterStreamWatchTest {
    private val watch = HiddenClusterStreamWatch()
    private val repeats = mutableListOf<Pair<Long, Int>>()
    private var nowMs = 0L

    /** 25 frames a second for [seconds]. */
    private fun stream(kbps: Int, seconds: Int, token: Any = "hidden") = repeat(seconds * 25) {
        nowMs += 40
        watch.onHiddenFrame(token, kbps * 1000 / 8 / 25, nowMs * 1_000_000L)?.let { repeats += nowMs / 1000 to it.number }
    }

    @Test fun aMapThatGoesOnIsStoppedAgainLessAndLessOften() {
        stream(1_600, 26 * 60)
        assertEquals(listOf(1, 2, 3, 4, 5), repeats.map { it.second })
        val gaps = repeats.map { it.first }.zipWithNext { a, b -> b - a }
        assertEquals(gaps.sorted(), gaps)
        assertTrue("first repeat after ${repeats.first().first} s", repeats.first().first <= 8)
        assertTrue("last repeat after ${repeats.last().first} s", repeats.last().first <= 120)
    }

    @Test fun framesStillOnTheirWayAfterStopUiAreNotCounted() {
        stream(15_000, 1)
        stream(5, 60)
        assertTrue(repeats.toString(), repeats.isEmpty())
    }

    @Test fun aRepeatThatWorksIsTheLastOne() {
        stream(15_000, 8)
        assertEquals(1, repeats.size)
        stream(15_000, 1)
        stream(5, 120)
        assertEquals(1, repeats.size)
    }

    @Test fun aMapThatStartsAgainAfterAQuietTimeIsANewCase() {
        stream(1_600, 200)
        assertEquals(5, repeats.size)
        // Showing and hiding it again starts the count again.
        watch.shown()
        stream(1_600, 10)
        assertEquals(1, repeats.last().second)
        stream(5, 30)
        val before = repeats.size
        stream(1_600, 9)
        assertEquals(before + 1, repeats.size)
        assertEquals(1, repeats.last().second)
        stream(1_600, 10, token = "hidden again")
        assertEquals(1, repeats.last().second)
    }
}
