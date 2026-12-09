package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeelyVehicleStatusTest {
    @Test
    fun readsTheFuelAsPercentOrAsLitres() {
        assertEquals(35.0, geelyFuelPercent(3500f, tankLitres = 0)!!, 1e-9)
        assertEquals(50.0, geelyFuelPercent(3500f, tankLitres = 70)!!, 1e-9)
        assertNull(geelyFuelPercent(null, 0))
        assertNull(geelyFuelPercent(Float.NaN, 0))
        assertNull(geelyFuelPercent(-100f, 0))
        assertNull(geelyFuelPercent(50_000f, 0)) // 500 %: not a fill level
    }

    @Test
    fun warnsOnLowFuelOrLowRange() {
        assertFalse(geelyLowFuel(40.0, 500, false, 20, 100))
        assertTrue(geelyLowFuel(19.5, 500, false, 20, 100))
        assertTrue(geelyLowFuel(40.0, 99, false, 20, 100))
        assertTrue(geelyLowFuel(null, 80, false, 20, 100))
        assertFalse(geelyLowFuel(null, null, false, 20, 100))
    }

    @Test
    fun aWarningStaysUntilBothAreClearlyAbove() {
        assertTrue(geelyLowFuel(21.0, 500, true, 20, 100)) // fuel sloshing near 20 %
        assertFalse(geelyLowFuel(23.0, 500, true, 20, 100))
        assertTrue(geelyLowFuel(60.0, 105, true, 20, 100))
        assertFalse(geelyLowFuel(60.0, 110, true, 20, 100))
        assertFalse(geelyLowFuel(80.0, 600, true, 20, 100)) // refuelled
    }
}
