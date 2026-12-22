package com.doorking.gate.feature.gates

import com.doorking.gate.core.network.GateCapabilities
import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateSystemFamilies
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GatePicker1812Test {

    private val allowed1812 = listOf(
        GateConnTypes.DKS_CELLULAR,
        GateConnTypes.IM_SERVER_MODEM,
        GateConnTypes.NETWORK_TCP,
        GateConnTypes.RS232,
        GateConnTypes.LOCAL_SERIAL,
    )

    @Test
    fun `series30 request sets systemFamily and defaults net port to 1040`() {
        val form = AddGateForm(
            phoneNumber = "5551234567",
            masterCode = "1234",
            dksUser = "operator",
            dksPassword = "secret",
        )
        assertEquals(GateSystemFamilies.SERIES30, form.systemFamily)
        assertEquals("1040", form.netPort)
        assertNull(form.validationError())
        assertEquals(GateSystemFamilies.SERIES30, form.toRequest().systemFamily)
    }

    @Test
    fun `series1812 request sets systemFamily and defaults net port to 1500`() {
        val form = AddGateForm(
            systemFamily = GateSystemFamilies.SERIES1812,
            connType = GateConnTypes.NETWORK_TCP,
            masterCode = "1234",
            netHost = "192.0.2.10",
        )
        assertEquals("1500", form.netPort)
        assertNull(form.validationError())
        val req = form.toRequest()
        assertEquals(GateSystemFamilies.SERIES1812, req.systemFamily)
        assertEquals(1500, req.netPort)
    }

    @Test
    fun `validation rejects disallowed conn types for 1812`() {
        val caps1812 = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES1812,
            allowedConnTypes = allowed1812,
        )
        val dataIp = AddGateForm(
            systemFamily = GateSystemFamilies.SERIES1812,
            connType = GateConnTypes.DKS_DATA_IP,
            phoneNumber = "5551234567",
            masterCode = "1234",
            dksUser = "operator",
            dksPassword = "secret",
        )
        assertNotNull(dataIp.validationError(caps1812))

        val voip = dataIp.copy(connType = GateConnTypes.DKS_VOIP)
        assertNotNull(voip.validationError(caps1812))

        val bridge = dataIp.copy(connType = GateConnTypes.SERIAL_BRIDGE)
        assertNotNull(bridge.validationError(caps1812))

        // Without server-supplied allowedConnTypes, validation stays non-rejecting.
        assertNull(dataIp.validationError())
    }
}
