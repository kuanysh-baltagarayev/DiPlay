package com.shilapi.xcertplay

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AxisMappingTest {
    @Test
    fun keepsTheAndroidAxesByDefault() {
        val mapping = AxisMapping.parse("x,y,z")!!
        assertArrayEquals(doubleArrayOf(1.0, 2.0, 3.0), mapping.apply(1.0, 2.0, 3.0), 0.0)
        assertEquals("x,y,z", mapping.toString())
    }

    @Test
    fun swapsAndFlipsAxes() {
        val mapping = AxisMapping.parse(" -Y , x ,+z ")!!
        assertArrayEquals(doubleArrayOf(-2.0, 1.0, 3.0), mapping.apply(1.0, 2.0, 3.0), 0.0)
        assertEquals("-y,x,z", mapping.toString())
    }

    // The KX11 in a Monjaro, a first estimate from a drive on 2026-12-08: up about -Y tilted towards +Z, forward about -Z.
    private val monjaro = "-0.062,-0.447,-0.892;0.998,-0.040,-0.050;-0.013,-0.894,0.448"

    @Test
    fun rotatesAUnitMountedAtAnAngle() {
        val mapping = AxisMapping.parse(monjaro)!!
        // Gravity at rest, as Android reads it: all of it on the iPhone's Z (up), almost nothing forward or sideways.
        val gravity = mapping.apply(-0.128, -8.481, 4.254)
        assertEquals(9.489, gravity[2], 0.01)
        assertEquals(0.0, gravity[0], 0.05)
        assertEquals(0.0, gravity[1], 0.15)
        // A turn about the unit's tilted vertical is a turn about the iPhone's Z only.
        val yaw = mapping.apply(-0.013, -0.894, 0.448)
        assertEquals(1.0, yaw[2], 0.01)
    }

    @Test
    fun aRotationReadsBackFromItsText() {
        val mapping = AxisMapping.parse(monjaro)!!
        val again = AxisMapping.parse(mapping.toString())!!
        assertArrayEquals(mapping.apply(1.0, 2.0, 3.0), again.apply(1.0, 2.0, 3.0), 1e-3)
    }

    @Test
    fun refusesRowsThatAreNotARotation() {
        assertNull(AxisMapping.parse("1,0,0;0,1,0")) // two rows
        assertNull(AxisMapping.parse("1,0,0;0,1,0;0,0,2")) // not a unit row
        assertNull(AxisMapping.parse("1,0,0;0.7,0.7,0;0,0,1")) // not at right angles
        assertNull(AxisMapping.parse("1,0,0;0,1,0;0,0,-1")) // mirrored
        assertNull(AxisMapping.parse("1,0,0;0,1,0;0,0,x"))
    }

    @Test
    fun refusesWhatIsNotThreeDifferentAxes() {
        assertNull(AxisMapping.parse("x,y"))
        assertNull(AxisMapping.parse("x,x,z"))
        assertNull(AxisMapping.parse("x,y,w"))
        assertNull(AxisMapping.parse("x,yy,z"))
        assertNull(AxisMapping.parse(""))
    }
}
