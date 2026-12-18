package com.doorking.gate.core.network

import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiModelsTest {

    private val json = ApiClientFactory.json

    @Test
    fun bridgeAdminStatusHandlesStringAndIntUsbIdsPlusBleActiveAndClock() {
        val rawStr = """
            {
              "firmware": "1.20.1",
              "idf": "v6.1.1",
              "boardVariant": "p4-wifi6",
              "chipRev": "v1.0",
              "keySource": "ecdsa_efuse",
              "features": ["admin", "device_admin", "e220_config", "ble"],
              "flashEncryptionEnabled": true,
              "nvsEncrypted": true,
              "bleActive": true,
              "uptimeS": 1234,
              "resetReason": "power_on",
              "serial": { "ready": true, "baud": 19200, "usbVid": "10c4", "usbPid": "ea60", "rxBytes": 10, "txBytes": 20, "dropped": 0 },
              "clock": { "floorSet": true, "lastServerTimeAt": 1700000100 }
            }
        """.trimIndent()
        val parsedStr = json.decodeFromString<BridgeAdminStatus>(rawStr)
        assertEquals(true, parsedStr.bleActive)
        assertEquals("10c4", parsedStr.serial.usbVid)
        assertEquals("ea60", parsedStr.serial.usbPid)
        assertEquals(UsbRadioKind.SH_L1A, detectUsbRadioKind(parsedStr.serial))
        assertEquals(true, parsedStr.clock?.floorSet)
        assertEquals("1700000100", parsedStr.clock?.lastServerTimeAt)

        val rawInt = rawStr
            .replace("\"10c4\"", "4292")
            .replace("\"ea60\"", "60000")
            .replace("1700000100", "\"2026-12-16T00:00:00Z\"")
        val parsedInt = json.decodeFromString<BridgeAdminStatus>(rawInt)
        assertEquals("10c4", parsedInt.serial.usbVid)
        assertEquals("ea60", parsedInt.serial.usbPid)
        assertEquals(UsbRadioKind.SH_L1A, detectUsbRadioKind(parsedInt.serial))
        assertEquals("2026-12-16T00:00:00Z", parsedInt.clock?.lastServerTimeAt)

        val rawBadBool = rawStr.replace("\"10c4\"", "true")
        assertThrows(SerializationException::class.java) {
            json.decodeFromString<BridgeAdminStatus>(rawBadBool)
        }
    }

    @Test
    fun bridgeUsbIdsNormalizeHexStringsAndIntegerValuesWithoutDecimalStringGuessing() {
        val mixed = json.decodeFromString<BridgeAdminSerial>(
            """{"ready":true,"usbVid":" 0X1A86 ","usbPid":21971}""",
        )
        assertEquals("1a86", mixed.usbVid)
        assertEquals("55d3", mixed.usbPid)
        assertEquals(UsbRadioKind.WAVESHARE, detectUsbRadioKind(mixed))

        val bounds = json.decodeFromString<BridgeAdminSerial>("""{"usbVid":1,"usbPid":65536}""")
        assertEquals("0001", bounds.usbVid)
        assertNull(bounds.usbPid)

        val strings = json.decodeFromString<BridgeAdminSerial>("""{"ready":true,"usbVid":"4292","usbPid":"60000"}""")
        assertEquals("4292", strings.usbVid)
        assertNull(strings.usbPid)
        assertNull(detectUsbRadioKind(strings))
    }

    @Test
    fun bridgeAtResultAndRadioInfoRoundTrip() {
        val at = json.decodeFromString<BridgeAtResult>(
            """{"ok":true,"radio":"ok","exitConfirmed":true,"results":[{"command":"AT+SF?","reply":"OK+SF:7","ok":true}]}""",
        )
        assertTrue(at.ok)
        assertEquals(1, at.results.size)
        assertEquals("AT+SF?", at.results.first().command)
        assertEquals("OK+SF:7", at.results.first().reply)
        assertTrue(at.results.first().ok)

        val radio = json.decodeFromString<BridgeRadioInfo>(
            """{"readSupported":false,"radio":"ok","cached":{"sf":7,"pwr":22},"cachedAt":"2026-12-16T00:00:00Z","cachedSource":"set","live":null}""",
        )
        assertFalse(radio.readSupported)
        assertEquals(7, radio.cached?.sf)
        assertEquals(22, radio.cached?.pwr)
        assertNull(radio.live)
    }

    @Test
    fun bridgeE220ConfigUsesStringFwCodeAndDevType() {
        val reply = json.decodeFromString<BridgeE220Reply>(
            """
            {
              "e220": {
                "address": 123,
                "baudIdx": 4,
                "parityIdx": 0,
                "airRateIdx": 5,
                "packetSizeIdx": 0,
                "channelRssi": false,
                "powerIdx": 0,
                "channel": 65,
                "rssiByte": false,
                "fixedMode": false,
                "lbt": true,
                "worTx": false,
                "worCycleIdx": 0,
                "keySet": true,
                "verMajor": 1,
                "verMinor": 2,
                "bandCode": 11,
                "capDbm": 30,
                "fwCode": "0x20",
                "devType": "E220-900T30S",
                "freqKhz": 915125
              }
            }
            """.trimIndent(),
        )
        assertEquals("0x20", reply.e220.fwCode)
        assertEquals("E220-900T30S", reply.e220.devType)
        assertTrue(reply.e220.keySet)
        assertEquals(915125, reply.e220.freqKhz)

        val writeJson = json.encodeToString(reply.e220.toWriteRequest(key = null))
        assertFalse("key should be omitted when null", writeJson.contains("\"key\""))
    }

    @Test
    fun configUpdateOmitsNullsAndTrialStatusRoundTrips() {
        val diff = BridgeAdminConfigUpdate(watchdogEnabled = true, watchdogTimeoutS = 300)
        val encoded = json.encodeToString(diff)
        assertTrue(encoded.contains("\"watchdogEnabled\":true"))
        assertTrue(encoded.contains("\"watchdogTimeoutS\":300"))
        assertFalse(encoded.contains("hostname"))
        assertFalse(encoded.contains("netMode"))

        val setReply = json.decodeFromString<BridgeConfigSetReply>(
            """{"ok":true,"trialId":"trial-1","trialSeconds":300,"restarting":true}""",
        )
        assertEquals("trial-1", setReply.trialId)
        assertEquals(300, setReply.trialSeconds)
        assertTrue(setReply.restarting)

        val trial = json.decodeFromString<BridgeConfigTrialStatus>(
            """{"status":"pending","trialId":"trial-1","remainingS":250}""",
        )
        assertEquals("pending", trial.status)
        assertEquals(250, trial.remainingS)
    }

    @Test
    fun rtcUses64BitEpochAndAuditHandlesJsonDetailOrNull() {
        val rtc = json.decodeFromString<BridgeRtcReply>(
            """{"rtc":{"epoch":4102444800,"iso":"2100-01-01T00:00:00Z","sntpSynced":true,"timezone":"UTC"}}""",
        )
        assertEquals(4102444800L, rtc.rtc.epoch)
        assertTrue(rtc.rtc.epoch > Int.MAX_VALUE)
        assertTrue(rtc.rtc.sntpSynced)

        val audit = json.decodeFromString<BridgeAuditPage>(
            """
            {
              "entries": [
                {
                  "id": 9007199254740991,
                  "deviceId": "0123456789abcdef",
                  "gatePhone": "5551234567",
                  "actor": "admin",
                  "action": "e220_write",
                  "detail": {"channel": 65, "keyChanged": false},
                  "createdAt": "2026-12-16T00:00:00Z"
                },
                {
                  "id": 9007199254740990,
                  "deviceId": "0123456789abcdef",
                  "gatePhone": null,
                  "actor": null,
                  "action": "coredump_erased",
                  "detail": null,
                  "createdAt": "2026-12-15T23:59:00Z"
                }
              ],
              "nextBefore": 9007199254740990
            }
            """.trimIndent(),
        )
        assertEquals(2, audit.entries.size)
        assertEquals(9007199254740991L, audit.entries[0].id)
        val detailObj = audit.entries[0].detail as JsonObject
        assertEquals("65", detailObj["channel"]!!.jsonPrimitive.content)
        assertFalse(detailObj["keyChanged"]!!.jsonPrimitive.boolean)
        assertTrue(audit.entries[1].detail == null || audit.entries[1].detail is JsonNull)
        assertEquals(9007199254740990L, audit.nextBefore)
    }

    @Test
    fun pendingCoredumpLogsBleLogLevelAndConsoleAuthRoundTrip() {
        val pending = json.decodeFromString<PendingBridgeStatus>(
            """{"deviceId":"0123456789abcdef","ready":true,"boardVariant":"p4-eth","firmware":"1.20.1"}""",
        )
        assertTrue(pending.ready)
        assertEquals("p4-eth", pending.boardVariant)

        val coredump = json.decodeFromString<BridgeCoredumpReply>(
            """{"coredump":{"present":true,"totalBytes":65536,"summary":{"task":"ws_link","pc":"0x40012345"}}}""",
        )
        assertTrue(coredump.coredump.present)
        assertEquals(65536L, coredump.coredump.totalBytes)
        assertEquals("ws_link", coredump.coredump.summary?.task)

        val erased = json.decodeFromString<BridgeCoredumpEraseReply>("""{"erased":true}""")
        assertTrue(erased.erased)

        val logs = json.decodeFromString<BridgeLogsPage>("""{"lines":["line1","line2"],"next":42,"lost":false}""")
        assertEquals(listOf("line1", "line2"), logs.lines)
        assertEquals(42L, logs.next)

        val ble = json.decodeFromString<BridgeBleSetReply>("""{"ble":{"enabled":true}}""")
        assertEquals(true, ble.ble?.enabled)

        val lvl = json.decodeFromString<BridgeLogLevelReply>("""{"loglevel":{"tag":"ws_link","level":"debug"}}""")
        assertEquals("ws_link", lvl.loglevel.tag)
        assertEquals("debug", lvl.loglevel.level)

        val consoleInfo = json.decodeFromString<BridgeConsoleAuthInfo>(
            """{"code":"ABCD-EFGH","deviceId":"0123456789abcdef","deviceName":null,"boardVariant":"p4-wifi6","linked":false,"gatePhone":null,"status":"pending","expiresAt":"2026-12-16T01:00:00Z"}""",
        )
        assertEquals("ABCD-EFGH", consoleInfo.code)
        assertFalse(consoleInfo.linked)

        val approveReply = json.decodeFromString<BridgeConsoleAuthApproveReply>(
            """{"status":"approved","claimed":true,"gatesSent":2}""",
        )
        assertEquals("approved", approveReply.status)
        assertEquals(true, approveReply.claimed)
        assertEquals(2, approveReply.gatesSent)
    }
}
