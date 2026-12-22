package com.shilapi.xcertplay

import android.graphics.SurfaceTexture
import android.view.Surface
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The centre card and launchers show the same stream as the Geely cluster map. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class GeelyClusterMapCopiesTest {
    private val surface = Surface(SurfaceTexture(0))
    private val own = GeelyClusterMap.MIRROR_KEY

    @After fun clear() {
        listOf(own, MapMirrors.CARD, "launcher:0").forEach { MapMirrors.set(it, null) }
        surface.release()
    }

    @Test fun theIphoneDrawsTheMapForTheWindowOrForACopy() {
        assertFalse(geelyMapDrawn(window = false, copy = false))
        assertTrue(geelyMapDrawn(window = true, copy = false))
        assertTrue(geelyMapDrawn(window = false, copy = true))
    }

    @Test fun onlyTheCardAndLaunchersCountAsACopy() {
        MapMirrors.set(own, surface)
        assertFalse(MapMirrors.anyExcept(own))
        MapMirrors.set(MapMirrors.CARD, surface)
        assertTrue(MapMirrors.anyExcept(own))
        MapMirrors.set(MapMirrors.CARD, null)
        MapMirrors.set("launcher:0", surface)
        assertTrue(MapMirrors.anyExcept(own))
    }

    @Test fun theClusterWindowIsNoLauncher() {
        MapMirrors.set(own, surface)
        assertFalse(MapMirrors.launcherShowsMap)
        MapMirrors.set("launcher:0", surface)
        assertTrue(MapMirrors.launcherShowsMap)
    }

    @Test fun aMirrorListenerSeesTheNewSetWhenACopyComesAndGoes() {
        val seen = ArrayList<Boolean>()
        val listener: () -> Unit = { seen += MapMirrors.anyExcept(own) }
        MapMirrors.addMirrorListener(listener)
        try {
            MapMirrors.set(MapMirrors.CARD, surface)
            MapMirrors.set(MapMirrors.CARD, null)
            MapMirrors.set(MapMirrors.CARD, null)
        } finally {
            MapMirrors.removeMirrorListener(listener)
        }
        assertEquals(listOf(true, false), seen)
    }
}
