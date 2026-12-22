package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessOfferedAddressesTest {
    @Test fun theDriversChoiceCountsUnlessOnlyIpv4HasARoute() {
        assertTrue(config(offerAll = true, ipv4Only = false).offersAllWirelessAddresses)
        assertFalse(config(offerAll = true, ipv4Only = true).offersAllWirelessAddresses)
        assertFalse(config(offerAll = false, ipv4Only = false).offersAllWirelessAddresses)
    }

    private fun config(offerAll: Boolean, ipv4Only: Boolean) = CarPlayRuntimeConfig(
        mfiTarget = MfiTarget.LOCAL,
        identification = Iap2IdentificationConfig(name = "test", modelIdentifier = "test", manufacturer = "test",
            serialNumber = "test", firmwareVersion = "1", hardwareVersion = "1", carPlayUsbInterfaceNumber = 3),
        offerAllWirelessAddresses = offerAll,
        wirelessIpv4Only = ipv4Only,
    )
}
