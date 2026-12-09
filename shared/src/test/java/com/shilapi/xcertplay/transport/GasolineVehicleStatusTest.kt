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
import java.nio.ByteBuffer

class GasolineVehicleStatusTest {
    private val petrol = config().copy(vehicleStatusEnabled = true, vehicleEngine = VehicleEngine.GASOLINE)

    @Test
    fun aPetrolCarIsDeclaredWithItsRangeAndTemperatureOnly() {
        val parameters = parameters(petrol)
        val vehicle = Iap2ParameterList.parse(parameters.first(20)!!.payload)
        assertEquals(0, vehicle.first(2)!!.payload.single().toInt()) // EngineType gasoline
        assertTrue(vehicle.all(11).isEmpty()) // no charging inlets
        val status = Iap2ParameterList.parse(parameters.first(21)!!.payload).asList().map { it.id }
        assertEquals(listOf(0, 1, 3, 4, 6, 9, 13), status)
        assertTrue(Iap2VehicleStatus.VEHICLE_STATUS_UPDATE in u16Values(parameters.first(6)!!.payload))
        assertTrue(Iap2VehicleStatus.START_VEHICLE_STATUS_UPDATES in u16Values(parameters.first(7)!!.payload))
    }

    @Test
    fun anElectricVehicleIsStillDeclaredAsBefore() {
        val ev = parameters(config().copy(vehicleStatusEnabled = true))
        val vehicle = Iap2ParameterList.parse(ev.first(20)!!.payload)
        assertEquals(2, vehicle.first(2)!!.payload.single().toInt())
        assertEquals(listOf(0, 1, 3, 6, 11, 15, 21, 30), Iap2ParameterList.parse(ev.first(21)!!.payload).asList().map { it.id })
    }

    @Test
    fun theUpdateCarriesRangeWarningAndAFrost() {
        val update = Iap2ParameterList.parse(
            Iap2VehicleStatus.update(VehicleStatusSnapshot.gasoline(85, rangeWarning = true, outsideTemperatureC = -12)).payload,
        )
        assertEquals(listOf(3, 4, 6, 9, 13), update.asList().map { it.id })
        assertEquals(85, short(update.first(3)!!.payload))
        assertEquals(-12, short(update.first(4)!!.payload))
        assertEquals(1, update.first(6)!!.payload.single().toInt())
        assertEquals(85, short(update.first(9)!!.payload))
        assertEquals(1, update.first(13)!!.payload.single().toInt())
    }

    @Test
    fun anUnknownTemperatureIsLeftOut() {
        val update = Iap2ParameterList.parse(
            Iap2VehicleStatus.update(VehicleStatusSnapshot.gasoline(400, rangeWarning = false, outsideTemperatureC = null)).payload,
        )
        assertNull(update.first(4))
        assertEquals(0, update.first(6)!!.payload.single().toInt())
    }

    @Test
    fun aRefusedVehicleIsOfferedAgainWithoutIt() {
        val sent = mutableListOf<Iap2Frame>()
        val progress = mutableListOf<String>()
        exchange(petrol, sent, progress, start(), rejected(Iap2Parameter(21, byteArrayOf())), accepted())

        assertEquals(2, sent.size)
        assertTrue(Iap2ParameterList.parse(sent[0].payload).first(21) != null)
        val second = Iap2ParameterList.parse(sent[1].payload)
        assertNull(second.first(20))
        assertNull(second.first(21))
        assertFalse(Iap2VehicleStatus.VEHICLE_STATUS_UPDATE in u16Values(second.first(6)!!.payload))
        assertEquals(listOf("iap2 identification retry without the petrol car's vehicle status"), progress)
    }

    @Test
    fun anElectricVehicleRefusalFailsAsBefore() {
        val sent = mutableListOf<Iap2Frame>()
        try {
            exchange(config().copy(vehicleStatusEnabled = true), sent, mutableListOf(), start(),
                rejected(Iap2Parameter(21, byteArrayOf())), accepted())
            fail("Expected the refusal to fail identification")
        } catch (_: Iap2IdentificationException.Rejected) {
            assertEquals(1, sent.size)
        }
    }

    @Test
    fun theBluetoothBootstrapDeclaresNoVehicle() {
        val bootstrap = petrol.forWirelessLink(Iap2WirelessLinkRole.BLUETOOTH_BOOTSTRAP,
            Iap2WirelessIdentification("AA:BB:CC:DD:EE:FF", "DiPlay"))
        assertFalse(bootstrap.vehicleStatusEnabled)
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
    )

    private fun parameters(config: Iap2IdentificationConfig) =
        Iap2ParameterList.parse(Iap2IdentificationClient.identificationInformation(config).payload)

    private fun short(bytes: ByteArray): Int = ByteBuffer.wrap(bytes).short.toInt()

    private fun u16Values(bytes: ByteArray): List<Int> =
        List(bytes.size / 2) { index ->
            ((bytes[index * 2].toInt() and 0xff) shl 8) or (bytes[index * 2 + 1].toInt() and 0xff)
        }

    private fun start() = Iap2Frame(Iap2IdentificationClient.START_IDENTIFICATION, ByteArray(0))
    private fun accepted() = Iap2Frame(Iap2IdentificationClient.IDENTIFICATION_ACCEPTED, ByteArray(0))
    private fun rejected(vararg parameters: Iap2Parameter) =
        Iap2Frame(Iap2IdentificationClient.IDENTIFICATION_REJECTED, Iap2ParameterList.of(*parameters).encode())
}
