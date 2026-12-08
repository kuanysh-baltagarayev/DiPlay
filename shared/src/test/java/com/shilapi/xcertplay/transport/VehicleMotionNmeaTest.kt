package com.shilapi.xcertplay.transport

import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import com.shilapi.xcertplay.iap2.wire.Iap2Parameter
import com.shilapi.xcertplay.iap2.wire.Iap2ParameterList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class VehicleMotionNmeaTest {
    @Test
    fun encodesGyroLikePascd() {
        val sentence = VehicleMotionNmea.gyro(
            listOf(VehicleMotionSample(1_000, 0.5, -1.25, 10.0), VehicleMotionSample(1_100, 0.0, 0.0, -3.5)),
        )!!.trimEnd()

        assertTrue(sentence.startsWith("\$PAGCD,1.000,2,0.00,0.500,-1.250,10.000,0.10,0.000,0.000,-3.500*"))
        assertChecksum(sentence)
    }

    @Test
    fun encodesAccelerometerWithItsGravityReference() {
        val sentence = VehicleMotionNmea.accelerometer(listOf(VehicleMotionSample(2_050, 0.01, -0.2, 1.0)))!!.trimEnd()

        assertTrue(sentence.startsWith("\$PAACD,2.050,9.80665,1,0.00,0.0100,-0.2000,1.0000*"))
        assertChecksum(sentence)
    }

    @Test
    fun sendsNothingWithoutSamplesAndAtMostApplesLimit() {
        assertNull(VehicleMotionNmea.gyro(emptyList()))
        val many = List(60) { VehicleMotionSample(it * 100L, 0.0, 0.0, 0.0) }
        val sentence = VehicleMotionNmea.gyro(many)!!
        assertTrue(sentence.startsWith("\$PAGCD,1.000,50,"))
    }

    @Test
    fun addsOnlyWhatTheIphoneAskedFor() {
        val motion = FakeMotion()
        val provider = VehicleMotionLocationProvider(Inner("\$PASCD\r\n"), motion)

        provider.onRequested(setOf(Iap2LocationMessages.VEHICLE_SPEED_DATA))
        provider.start()
        assertTrue(motion.started) // recorded even when nothing is asked for
        assertEquals("\$PASCD\r\n", provider.latestNmea())

        provider.onRequested(setOf(Iap2LocationMessages.VEHICLE_SPEED_DATA, VehicleMotionNmea.VEHICLE_GYRO_DATA))
        val gyroOnly = provider.latestNmea()!!
        assertTrue(gyroOnly.startsWith("\$PASCD\r\n\$PAGCD,"))
        assertFalse("PAACD" in gyroOnly)

        provider.onRequested(setOf(VehicleMotionNmea.VEHICLE_GYRO_DATA, VehicleMotionNmea.VEHICLE_ACCELEROMETER_DATA))
        val both = provider.latestNmea()!!
        assertTrue(both.startsWith("\$PASCD\r\n\$PAGCD,"))
        assertTrue("\$PAACD," in both)

        provider.stop()
        assertFalse(motion.started)
    }

    @Test
    fun sendsMotionWithoutOtherSentences() {
        val provider = VehicleMotionLocationProvider(Inner(null), FakeMotion())
        provider.onRequested(setOf(VehicleMotionNmea.VEHICLE_ACCELEROMETER_DATA))
        assertTrue(provider.start())
        assertTrue(provider.latestNmea()!!.startsWith("\$PAACD,"))
    }

    @Test
    fun summarisesWhatWentOnceAMinute() {
        var now = 0L
        val logs = mutableListOf<String>()
        val provider = VehicleMotionLocationProvider(Inner(null), FakeMotion(), logs::add, { now })
        provider.onRequested(setOf(VehicleMotionNmea.VEHICLE_GYRO_DATA))
        provider.latestNmea()
        now += 60_000L
        provider.latestNmea()
        assertEquals("Vehicle motion: iPhone asked for gyro=true accelerometer=false", logs[0])
        assertEquals("Vehicle motion: last 60 s gyroSentences=2 gyroSamples=4 accelerometerSentences=0 " +
            "accelerometerSamples=0", logs[1])
    }

    @Test
    fun identificationOffersMotionOnlyWhenEnabled() {
        val off = locationComponentIds(config())
        assertFalse(21 in off)
        assertFalse(22 in off)
        val on = locationComponentIds(config().copy(vehicleGyroEnabled = true, vehicleAccelerometerEnabled = true))
        assertTrue(20 in on)
        assertTrue(21 in on)
        assertTrue(22 in on)
    }

    @Test
    fun bluetoothBootstrapLeavesMotionOut() {
        val wireless = Iap2WirelessIdentification("AA:BB:CC:DD:EE:FF", "DiPlay")
        val full = config().copy(vehicleGyroEnabled = true, vehicleAccelerometerEnabled = true)
        val bootstrap = full.forWirelessLink(Iap2WirelessLinkRole.BLUETOOTH_BOOTSTRAP, wireless)
        assertFalse(bootstrap.vehicleGyroEnabled)
        assertFalse(bootstrap.vehicleAccelerometerEnabled)
        val runtime = full.forWirelessLink(Iap2WirelessLinkRole.RUNTIME_TUNNEL, wireless)
        assertTrue(runtime.vehicleGyroEnabled)
        assertTrue(runtime.vehicleAccelerometerEnabled)
    }

    @Test
    fun aRefusedLocationComponentIsOfferedAgainWithoutMotion() {
        val withMotion = config().copy(vehicleGyroEnabled = true, vehicleAccelerometerEnabled = true)
        val sent = mutableListOf<Iap2Frame>()
        val progress = mutableListOf<String>()
        exchange(withMotion, sent, progress, start(), rejected(Iap2Parameter(22, byteArrayOf())), accepted())

        assertEquals(2, sent.size)
        assertTrue(21 in locationComponentIds(sent[0]))
        val second = locationComponentIds(sent[1])
        assertFalse(21 in second)
        assertFalse(22 in second)
        assertTrue(20 in second) // the wheel speed stays
        assertEquals(listOf("iap2 identification retry without vehicle gyro/accelerometer"), progress)
    }

    @Test
    fun aSecondRefusalWithoutMotionStillFails() {
        val withMotion = config().copy(vehicleGyroEnabled = true, vehicleAccelerometerEnabled = true)
        val refused = rejected(Iap2Parameter(22, byteArrayOf()))
        val sent = mutableListOf<Iap2Frame>()
        try {
            exchange(withMotion, sent, mutableListOf(), start(), refused, refused)
            fail("Expected the second refusal to fail identification")
        } catch (_: Iap2IdentificationException.Rejected) {
            assertEquals(2, sent.size)
        }
    }

    @Test
    fun aRefusedLocationComponentWithoutMotionFailsAsBefore() {
        val sent = mutableListOf<Iap2Frame>()
        try {
            exchange(config(), sent, mutableListOf(), start(), rejected(Iap2Parameter(22, byteArrayOf())), accepted())
            fail("Expected the refusal to fail identification")
        } catch (_: Iap2IdentificationException.Rejected) {
            assertEquals(1, sent.size)
        }
    }

    private fun exchange(
        config: Iap2IdentificationConfig,
        sent: MutableList<Iap2Frame>,
        progress: MutableList<String>,
        vararg replies: Iap2Frame,
    ) {
        val queue = ArrayDeque(replies.toList())
        Iap2IdentificationClient.exchange(
            awaitReady = { true },
            recv = { queue.removeFirstOrNull() },
            send = { frame, _ -> sent += frame },
            config = config,
            timeoutMillis = 1_000,
            onProgress = { progress += it },
        )
    }

    private fun config() = Iap2IdentificationConfig(
        name = "xcertplay",
        modelIdentifier = "xcertplay",
        manufacturer = "xcertplay",
        serialNumber = "xcertplay",
        firmwareVersion = "1.0.0",
        hardwareVersion = "1.0",
        carPlayUsbInterfaceNumber = 3,
        locationInformationEnabled = true,
        vehicleSpeedEnabled = true,
    )

    private fun locationComponentIds(config: Iap2IdentificationConfig): List<Int> =
        locationComponentIds(Iap2IdentificationClient.identificationInformation(config))

    private fun locationComponentIds(frame: Iap2Frame): List<Int> {
        val parameters = Iap2ParameterList.parse(frame.payload)
        return Iap2ParameterList.parse(parameters.first(22)!!.payload).asList().map { it.id }
    }

    private fun start() = Iap2Frame(Iap2IdentificationClient.START_IDENTIFICATION, ByteArray(0))
    private fun accepted() = Iap2Frame(Iap2IdentificationClient.IDENTIFICATION_ACCEPTED, ByteArray(0))
    private fun rejected(vararg parameters: Iap2Parameter) =
        Iap2Frame(Iap2IdentificationClient.IDENTIFICATION_REJECTED, Iap2ParameterList.of(*parameters).encode())

    private fun assertChecksum(sentence: String) {
        val star = sentence.lastIndexOf('*')
        var value = 0
        for (character in sentence.substring(1, star)) value = value xor character.code
        assertEquals("%02X".format(value), sentence.substring(star + 1))
    }

    private class Inner(private val nmea: String?) : Iap2LocationProvider {
        override fun start() = nmea != null
        override fun stop() = Unit
        override fun latestNmea() = nmea
    }

    private class FakeMotion : VehicleMotionSource {
        var started = false
        override fun start() { started = true }
        override fun stop() { started = false }
        override fun drainGyro() = listOf(VehicleMotionSample(1_000, 0.0, 0.0, 1.0), VehicleMotionSample(1_100, 0.0, 0.0, 1.0))
        override fun drainAccelerometer() = listOf(VehicleMotionSample(1_000, 0.0, 0.0, 1.0))
    }
}
