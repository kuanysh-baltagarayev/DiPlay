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

    @Test
    fun refusesWhatIsNotThreeDifferentAxes() {
        assertNull(AxisMapping.parse("x,y"))
        assertNull(AxisMapping.parse("x,x,z"))
        assertNull(AxisMapping.parse("x,y,w"))
        assertNull(AxisMapping.parse("x,yy,z"))
        assertNull(AxisMapping.parse(""))
    }
}
