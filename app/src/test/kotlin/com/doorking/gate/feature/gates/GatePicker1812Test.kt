package com.doorking.gate.feature.gates

import com.doorking.gate.core.network.GateConnTypes
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.TransportsInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GatePicker1812Test {

    @Test
    fun `series30 request omits systemFamily and defaults net port to 1040`() {
        val form = AddGateForm(
            phoneNumber = "5551234567",
            masterCode = "1234",
            dksUser = "operator",
            dksPassword = "secret",
        )
        assertEquals(GateSystemFamilies.SERIES30, form.systemFamily)
        assertEquals("1040", form.netPort)
        assertNull(form.validationError())
        assertNull(form.toRequest().systemFamily)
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
    fun `withSystemFamily updates default net port and resets disallowed connType`() {
        val transports = TransportsInfo(networkEnabled = true, serialEnabled = true, bridgeEnabled = true)
        val initial = AddGateForm(
            systemFamily = GateSystemFamilies.SERIES30,
            connType = GateConnTypes.DKS_DATA_IP,
            netPort = "1040",
        )
        val switched = initial.withSystemFamily(GateSystemFamilies.SERIES1812, transports)
        assertEquals(GateSystemFamilies.SERIES1812, switched.systemFamily)
        assertEquals("1500", switched.netPort)
        assertEquals(GateConnTypes.DKS_CELLULAR, switched.connType)

        val back = switched.withSystemFamily(GateSystemFamilies.SERIES30, transports)
        assertEquals(GateSystemFamilies.SERIES30, back.systemFamily)
        assertEquals("1040", back.netPort)
    }

    @Test
    fun `withSystemFamily preserves custom net port`() {
        val initial = AddGateForm(
            systemFamily = GateSystemFamilies.SERIES30,
            netPort = "2500",
        )
        val switched = initial.withSystemFamily(GateSystemFamilies.SERIES1812)
        assertEquals("2500", switched.netPort)
    }

    @Test
    fun `validation rejects disallowed conn types for 1812`() {
        val dataIp = AddGateForm(
            systemFamily = GateSystemFamilies.SERIES1812,
            connType = GateConnTypes.DKS_DATA_IP,
            phoneNumber = "5551234567",
            masterCode = "1234",
            dksUser = "operator",
            dksPassword = "secret",
        )
        assertNotNull(dataIp.validationError())

        val voip = dataIp.copy(connType = GateConnTypes.DKS_VOIP)
        assertNotNull(voip.validationError())

        val bridge = dataIp.copy(connType = GateConnTypes.SERIAL_BRIDGE)
        assertNotNull(bridge.validationError())
    }
}
