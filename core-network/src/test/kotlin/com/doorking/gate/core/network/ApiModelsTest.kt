package com.doorking.gate.core.network

import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class ApiModelsTest {

    private val json = ApiClientFactory.json

    private fun gateWireFields(family: String = "series30"): String {
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(systemFamily = family)
        return """"connType":"network_tcp","systemFamily":"$family","capabilities":${json.encodeToString(caps)}"""
    }

    @Test
    fun bridgeAdminStatusHandlesStringAndNullUsbIdsPlusBleActiveAndClock() {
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

        val rawNull = rawStr
            .replace("\"10c4\"", "null")
            .replace("\"ea60\"", "null")
            .replace("1700000100", "\"2026-12-16T00:00:00Z\"")
        val parsedNull = json.decodeFromString<BridgeAdminStatus>(rawNull)
        assertNull(parsedNull.serial.usbVid)
        assertNull(parsedNull.serial.usbPid)
        assertNull(detectUsbRadioKind(parsedNull.serial))
        assertEquals("2026-12-16T00:00:00Z", parsedNull.clock?.lastServerTimeAt)
    }

    @Test
    fun bridgeAtResultAndRadioInfoRoundTrip() {
        val at = json.decodeFromString<BridgeAtResult>(
            """{"ok":true,"radio":"ok","exitConfirmed":true,"results":[{"command":"AT+SF?","reply":"OK+SF:7","ok":true}]}"""
        )
        assertTrue(at.ok)
        assertEquals(1, at.results.size)
        assertEquals("AT+SF?", at.results.first().command)
        assertEquals("OK+SF:7", at.results.first().reply)
        assertTrue(at.results.first().ok)

        val radio = json.decodeFromString<BridgeRadioInfo>(
            """{"readSupported":false,"radio":"ok","cached":{"sf":7,"pwr":22},"cachedAt":"2026-12-16T00:00:00Z","cachedSource":"set","live":null}"""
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
            """.trimIndent()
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
            """{"ok":true,"trialId":"trial-1","trialSeconds":300,"restarting":true}"""
        )
        assertEquals("trial-1", setReply.trialId)
        assertEquals(300, setReply.trialSeconds)
        assertTrue(setReply.restarting)

        val trial = json.decodeFromString<BridgeConfigTrialStatus>(
            """{"status":"pending","trialId":"trial-1","remainingS":250}"""
        )
        assertEquals("pending", trial.status)
        assertEquals(250, trial.remainingS)
    }

    @Test
    fun rtcUses64BitEpochAndAuditHandlesJsonDetailOrNull() {
        val rtc = json.decodeFromString<BridgeRtcReply>(
            """{"rtc":{"epoch":4102444800,"iso":"2100-01-01T00:00:00Z","sntpSynced":true,"timezone":"UTC"}}"""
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
            """.trimIndent()
        )
        assertEquals(2, audit.entries.size)
        assertEquals(9007199254740991L, audit.entries[0].id)
        val detailObj = audit.entries[0].detail as JsonObject
        assertEquals("65", detailObj.getValue("channel").jsonPrimitive.content)
        assertFalse(detailObj.getValue("keyChanged").jsonPrimitive.boolean)
        assertTrue(audit.entries[1].detail == null || audit.entries[1].detail is JsonNull)
        assertEquals(9007199254740990L, audit.nextBefore)
    }

    @Test
    fun pendingCoredumpLogsBleLogLevelAndConsoleAuthRoundTrip() {
        val pending = json.decodeFromString<PendingBridgeStatus>(
            """{"deviceId":"0123456789abcdef","ready":true,"boardVariant":"p4-eth","firmware":"1.20.1"}"""
        )
        assertTrue(pending.ready)
        assertEquals("p4-eth", pending.boardVariant)

        val coredump = json.decodeFromString<BridgeCoredumpReply>(
            """{"coredump":{"present":true,"totalBytes":65536,"summary":{"task":"ws_link","pc":"0x40012345"}}}"""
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
            """{"code":"ABCD-EFGH","deviceId":"0123456789abcdef","deviceName":null,"boardVariant":"p4-wifi6","linked":false,"gatePhone":null,"status":"pending","expiresAt":"2026-12-16T01:00:00Z"}"""
        )
        assertEquals("ABCD-EFGH", consoleInfo.code)
        assertFalse(consoleInfo.linked)

        val approveReply = json.decodeFromString<BridgeConsoleAuthApproveReply>(
            """{"status":"approved","claimed":true,"gatesSent":2}"""
        )
        assertEquals("approved", approveReply.status)
        assertEquals(true, approveReply.claimed)
        assertEquals(2, approveReply.gatesSent)
    }

    @Test
    fun gateSummariesNormalizeMissingNullOrPartialCapabilitiesAndRejectMissingIdentityFields() {
        val reply = json.parseToJsonElement(
            """{"phoneNumber":"5550100",${gateWireFields("future-family")},"openableRelays":[1]}"""
        ) as JsonObject
        val gate = json.decodeFromString<GateInfoDto>(reply.toString())
        assertEquals("future-family", gate.systemFamily)
        assertEquals(listOf(1), gate.openableRelays)
        for (field in listOf("systemFamily", "connType", "openableRelays")) {
            val incomplete = JsonObject(reply - field)
            assertThrows(field, SerializationException::class.java) {
                json.decodeFromString<GateInfoDto>(incomplete.toString())
            }
        }
        val absent = JsonObject(reply - "capabilities").toString()
        val explicitNull = JsonObject(reply + ("capabilities" to JsonNull)).toString()
        val partial = JsonObject(
            reply + (
                "capabilities" to json.parseToJsonElement(
                    """{"liveRelays":true,"serialBauds":[9600,"bad"],"writesEnabled":"yes"}"""
                )
                )
        ).toString()
        val expectedPartial = GateCapabilities.EMPTY_RESTRICTED.copy(
            liveRelays = true,
            serialBauds = listOf(9600)
        )
        for (raw in listOf(absent, explicitNull)) {
            assertEquals(GateCapabilities.EMPTY_RESTRICTED, json.decodeFromString<GateInfoDto>(raw).capabilities)
            assertEquals(GateCapabilities.EMPTY_RESTRICTED, json.decodeFromString<PortalGateDto>(raw).capabilities)
            assertEquals(GateCapabilities.EMPTY_RESTRICTED, json.decodeFromString<GateLoginDto>(raw).capabilities)
        }
        assertEquals(expectedPartial, json.decodeFromString<GateInfoDto>(partial).capabilities)
        assertEquals(expectedPartial, json.decodeFromString<PortalGateDto>(partial).capabilities)
        assertEquals(expectedPartial, json.decodeFromString<GateLoginDto>(partial).capabilities)

        assertEquals(
            GateCapabilities.EMPTY_RESTRICTED,
            json.decodeFromString<GateCapabilitiesReply>("""{}""").capabilities
        )
        assertEquals(
            GateCapabilities.EMPTY_RESTRICTED,
            json.decodeFromString<GateCapabilitiesReply>("""{"capabilities":null}""").capabilities
        )
        assertEquals(
            expectedPartial,
            json.decodeFromString<GateCapabilitiesReply>(
                """{"capabilities":{"liveRelays":true,"serialBauds":[9600,"bad"],"writesEnabled":"yes"}}"""
            ).capabilities
        )
    }

    @Test
    fun residentAndTransactionMetadataCanBeAbsent() {
        val residents = json.decodeFromString<ResidentsReply>("""{"rows":[{"directoryCode":"001"}]}""")
        assertEquals(GateSystemFamilies.SERIES30, residents.systemFamily)
        assertNull(residents.rows.first().slotIndex)
        assertNull(residents.rows.first().deviceOnly)
        assertNull(residents.rows.first().devType)
        assertNull(residents.rows.first().deviceNumber)
        assertNull(residents.rows.first().timeZones)
        assertNull(residents.rows.first().relayMode)

        val tx = json.decodeFromString<TransactionRowDto>("""{"ts":1700000000}""")
        assertNull(tx.emailSent)
    }

    @Test
    fun gateDtosDecode1812FieldsAndAddGateOmitsDefaultFamily() {
        val gate = json.decodeFromString<GateInfoDto>(
            """
            {
              "phoneNumber": "5550199",
              "connType": "network_tcp",
              "systemFamily": "series1812",
              "openableRelays": [0, 1],
              "boardInfo": { "boardId": 1971, "fwRev": 11, "compatSuffix": "A1" },
              "capabilities": {
                "liveRelays": true,
                "fullImageSync": true,
                "incrementalTransactions": false,
                "serverInitiated": true,
                "systemFamily": "series1812",
                "maxRelays": 8,
                "builtInRelays": 2,
                "maxDirectorySlots": 100,
                "imageSizeBytes": 6144,
                "writesEnabled": false,
                "supportsTracker": false,
                "supportsElevators": false,
                "supportsApb": false,
                "supportsAreaCodes": false,
                "supportsDirDigits": false,
                "supportsHiddenDirectory": false,
                "supportsCards": false,
                "supportsSecurityLevels": false,
                "supportsFlashCodes": true,
                "supportsCallForward": true,
                "supportsDnd": true,
                "supportsBoardEmail": true,
                "supportsDeviceTypes": true,
                "supportsResidentTimeZones": true,
                "entryCodeDigits": 5,
                "allowedConnTypes": ["dks_cellular", "im_server_modem", "network_tcp", "rs232", "local_serial"],
                "areaCodeModes": [],
                "supportsOutsideLineDigit": false,
                "supportsDownloadStamps": false,
                "supportsMemPlus": false,
                "supportsRelay0": true,
                "serialBauds": [9600, 19200],
                "localRelays": false
              }
            }
            """.trimIndent()
        )
        assertEquals(GateSystemFamilies.SERIES1812, gate.systemFamily)
        assertEquals(BoardInfoDto(1971, 11, "A1"), gate.boardInfo)
        assertEquals(8, gate.capabilities.maxRelays)
        assertEquals(2, gate.capabilities.builtInRelays)
        assertEquals(100, gate.capabilities.maxDirectorySlots)
        assertEquals(6144, gate.capabilities.imageSizeBytes)
        assertFalse(gate.capabilities.writesEnabled)
        assertFalse(gate.capabilities.supportsHiddenDirectory)
        assertTrue(gate.capabilities.supportsFlashCodes)
        assertTrue(gate.capabilities.supportsDeviceTypes)
        assertEquals(5, gate.capabilities.entryCodeDigits)

        val residents = json.decodeFromString<ResidentsReply>(
            """
            {
              "systemFamily": "series1812",
              "rows": [
                {
                  "directoryCode": "dev-51",
                  "slotIndex": 50,
                  "dirCodeByte": 255,
                  "deviceOnly": true,
                  "devType": "access_code",
                  "deviceNumber": "00042",
                  "timeZones": [1, 2],
                  "relayMode": "hold"
                }
              ]
            }
            """.trimIndent()
        )
        assertEquals(GateSystemFamilies.SERIES1812, residents.systemFamily)
        val row = residents.rows.single()
        assertEquals(50, row.slotIndex)
        assertEquals(255, row.dirCodeByte)
        assertEquals(true, row.deviceOnly)
        assertEquals("access_code", row.devType)
        assertEquals("00042", row.deviceNumber)
        assertEquals(listOf(1, 2), row.timeZones)
        assertEquals("hold", row.relayMode)

        val tx = json.decodeFromString<TransactionRowDto>("""{"ts":1700000000,"emailSent":true}""")
        assertEquals(true, tx.emailSent)

        val defaultReq = json.encodeToString(AddGateRequest(masterCode = "1234"))
        assertFalse(defaultReq.contains("systemFamily"))
        assertFalse(defaultReq.contains("\"modelNumber\""))

        val req1812 = json.encodeToString(
            AddGateRequest(masterCode = "1234", systemFamily = GateSystemFamilies.SERIES1812)
        )
        assertTrue(req1812.contains("\"systemFamily\":\"series1812\""))
    }

    @Test
    fun settingsReplyDecodesBoardInfoAndOptionalRowMetadata() {
        val reply = json.decodeFromString<SettingsReply>(
            """
            {
              "pulled": "2026-12-19T12:00:00Z",
              "saved": "",
              "boardInfo": { "boardId": 1971, "fwRev": 15, "compatSuffix": "" },
              "fields": [
                {
                  "key": "relay0Name",
                  "group": "Relays",
                  "name": "Relay 0 Name",
                  "offset": 272,
                  "size": 15,
                  "value": "Main Gate",
                  "gate": "Main Gate",
                  "editable": true,
                  "maxLength": 15
                },
                {
                  "key": "callForwardMode",
                  "group": "Call Forward",
                  "name": "Mode",
                  "offset": 1369,
                  "size": 1,
                  "value": "1",
                  "gate": "0",
                  "editable": true,
                  "kind": "enum",
                  "min": 0,
                  "max": 2,
                  "options": [
                    { "value": "0", "label": "Off" },
                    { "value": "1", "label": "Always" }
                  ],
                  "minFwRev": 12,
                  "maxFwRev": 20,
                  "help": "Forward incoming calls."
                }
              ]
            }
            """.trimIndent()
        )
        assertEquals(BoardInfoDto(1971, 15, ""), reply.boardInfo)
        assertEquals(2, reply.fields.size)
        assertNull(reply.fields[0].kind)
        assertNull(reply.fields[0].options)
        assertEquals("enum", reply.fields[1].kind)
        assertEquals(0, reply.fields[1].min)
        assertEquals(2, reply.fields[1].max)
        assertEquals(
            listOf(GateSettingOptionDto("0", "Off"), GateSettingOptionDto("1", "Always")),
            reply.fields[1].options
        )
        assertEquals(12, reply.fields[1].minFwRev)
        assertEquals(20, reply.fields[1].maxFwRev)
        assertEquals("Forward incoming calls.", reply.fields[1].help)
    }

    @Test
    fun selectableOptionsAndMessagesRespectSystemFamily() {
        val allTransports = TransportsInfo(networkEnabled = true, serialEnabled = true, bridgeEnabled = true)
        val serverAllowed1812 = listOf(
            GateConnTypes.DKS_CELLULAR,
            GateConnTypes.IM_SERVER_MODEM,
            GateConnTypes.NETWORK_TCP,
            GateConnTypes.RS232,
            GateConnTypes.LOCAL_SERIAL
        )
        val ids1812 = GateConnTypes.selectableOptions(allTransports, allowedConnTypes = serverAllowed1812).map { it.id }
        assertEquals(
            listOf(
                GateConnTypes.DKS_CELLULAR,
                GateConnTypes.IM_SERVER_MODEM,
                GateConnTypes.NETWORK_TCP,
                GateConnTypes.RS232
            ),
            ids1812
        )

        val idsWithCurrent = GateConnTypes.selectableOptions(
            allTransports,
            current = GateConnTypes.LOCAL_SERIAL,
            allowedConnTypes = serverAllowed1812
        ).map { it.id }
        assertTrue(idsWithCurrent.contains(GateConnTypes.LOCAL_SERIAL))

        assertEquals(
            GateConnTypes.RS232_LIVE_RELAYS_UNAVAILABLE_MESSAGE,
            GateConnTypes.liveRelaysUnavailableMessage(GateConnTypes.RS232)
        )
        assertEquals(
            GateConnTypes.LIVE_RELAYS_UNAVAILABLE_MESSAGE,
            GateConnTypes.liveRelaysUnavailableMessage(GateConnTypes.IM_SERVER_MODEM)
        )
        assertEquals(
            GateConnTypes.FULL_IMAGE_SYNC_NOTE_1812,
            GateConnTypes.fullImageSyncNoteFor(GateSystemFamilies.SERIES1812)
        )
        assertEquals(
            GateConnTypes.FULL_IMAGE_SYNC_NOTE,
            GateConnTypes.fullImageSyncNoteFor(GateSystemFamilies.SERIES30)
        )
    }

    @Test
    fun relayAndFirmwareHelpersMatchContract() {
        assertEquals(1500, defaultNetPortFor(GateSystemFamilies.SERIES1812))
        assertEquals(1040, defaultNetPortFor(GateSystemFamilies.SERIES30))
        assertEquals(15, relayNameMaxLength(GateSystemFamilies.SERIES1812))
        assertEquals(24, relayNameMaxLength(GateSystemFamilies.SERIES30))
        assertTrue(isUnknownRelay(RelayStateCodes.UNKNOWN))
        assertFalse(isUnknownRelay(RelayStateCodes.RELEASED))

        assertEquals(
            "Requires firmware 12 or newer (board is on 11).",
            settingFirmwareNotice(minFwRev = 12, maxFwRev = null, boardInfo = BoardInfoDto(1971, 11, ""))
        )

        val patch = changedRelayNameSettings(
            oldNames = mapOf("0" to "Main Gate", "1" to "Side Gate", "2" to "Service"),
            newNames = mapOf(
                "0" to "  Main Gate  ",
                "1" to "   ",
                "2" to "Very Long Relay Name Here"
            )
        )
        assertEquals(
            mapOf(
                "relay1Name" to "",
                "relay2Name" to "Very Long Relay"
            ),
            patch
        )
    }

    @Test
    fun knownFamilyLabelsNormalizeWithoutRelabelingUnknownFamilies() {
        assertEquals(GateSystemFamilies.SERIES4E, GateSystemFamilies.normalize("SERIES4E"))
        assertEquals(GateSystemFamilies.SERIES4E, GateSystemFamilies.normalize("  Series4e "))
        assertEquals(GateSystemFamilies.SERIES1812, GateSystemFamilies.normalize("SERIES1812"))
        assertEquals(" Future Family ", GateSystemFamilies.normalize(" Future Family "))
        assertNull(GateSystemFamilies.normalize(null))
        assertTrue(GateSystemFamilies.isSeries4e("series4e"))
        assertTrue(GateSystemFamilies.isSeries4e("Series4E"))
        assertFalse(GateSystemFamilies.isSeries4e("series30"))
        assertTrue(GateSystemFamilies.isSeries1812("SERIES1812"))

        assertEquals("Unknown system family", GateSystemFamilies.labelFor(null))
        assertEquals("Future Family", GateSystemFamilies.labelFor("Future Family"))
        assertEquals("Series 4E (1803PC/1815/1817/1818)", GateSystemFamilies.labelFor(GateSystemFamilies.SERIES4E))
        assertEquals("Series 1812", GateSystemFamilies.labelFor(GateSystemFamilies.SERIES1812))

        assertEquals("Series 30", GateSystemFamilies.shortLabelFor("series30"))
        assertEquals("Series 4E", GateSystemFamilies.shortLabelFor("series4e"))
        assertEquals("Series 1812", GateSystemFamilies.shortLabelFor("series1812"))
    }

    @Test
    fun missingCapabilitiesOrPortalStatusCannotEnableGateOperations() {
        assertEquals(GateCapabilities.EMPTY_RESTRICTED, json.decodeFromString<GateCapabilities>("{}"))
        val caps = GateCapabilities.EMPTY_RESTRICTED
        val live = caps.copy(liveRelays = true, serverInitiated = true)
        val liveStatus = PortalStatusReply(liveRelaysSupported = true)
        assertFalse(GateConnTypes.liveRelaysAvailable(caps, liveStatus))
        assertFalse(GateConnTypes.liveRelaysAvailable(null, liveStatus))
        assertFalse(GateConnTypes.liveRelaysAvailable(null, null))
        assertTrue(GateConnTypes.liveRelaysAvailable(live, null))
        assertFalse(GateConnTypes.liveRelaysAvailable(live, json.decodeFromString<PortalStatusReply>("{}")))
        assertTrue(GateConnTypes.liveRelaysAvailable(live, liveStatus))
        assertFalse(GateConnTypes.supportsServerInitiated(GateConnTypes.NETWORK_TCP, null))
        assertTrue(GateConnTypes.supportsServerInitiated(GateConnTypes.NETWORK_TCP, live))
    }

    @Test
    fun capabilitiesReplyDecodesServerSelectedConnectionType() {
        assertNull(GateCapabilities.EMPTY_RESTRICTED.liveRelaysMessage)
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES4E,
            liveRelaysReason = "family",
            liveRelaysMessage = "Server refusal message",
            supportsMemPlus = true
        )
        val capsReply = json.decodeFromString<GateCapabilitiesReply>(
            """{"connType":"im_server_modem","capabilities":${json.encodeToString(caps)}}"""
        )
        assertEquals(GateConnTypes.IM_SERVER_MODEM, capsReply.connType)
        assertEquals(GateSystemFamilies.SERIES4E, capsReply.capabilities.systemFamily)
        assertFalse(capsReply.capabilities.liveRelays)
        assertEquals("family", capsReply.capabilities.liveRelaysReason)
        assertEquals("Server refusal message", capsReply.capabilities.liveRelaysMessage)
        assertTrue(capsReply.capabilities.supportsMemPlus)
    }

    @Test
    fun jobErrorCodeRecognizesOnlyThePublishedCodeAndKeepsMissingSeparate() {
        assertEquals(
            JobErrorCode.BOARD_CHANGED_OUT_OF_BAND,
            json.decodeFromString<JobDto>("""{"errorCode":"BOARD_CHANGED_OUT_OF_BAND"}""").errorCode
        )
        assertEquals(
            JobErrorCode.UNKNOWN,
            json.decodeFromString<JobDto>("""{"errorCode":"SERVER_ADDED_A_CODE"}""").errorCode
        )
        assertNull(json.decodeFromString<JobDto>("""{"errorCode":null}""").errorCode)
        assertNull(json.decodeFromString<JobDto>("{}").errorCode)
    }

    @Test
    fun auditDecodesDailyTrafficAndUnknownCardSnapshotMetadata() {
        val reply = json.decodeFromString<AccessAuditReply>(
            """{"traffic":{"byDay":[{"date":"2026-12-21","admits":7,"denies":2}]},
                "unknownCards":[{"cardNumber":"9001","lastMinute":"2026-12-21T12:00","hasSnapshot":true}]}"""
        )
        assertEquals(AuditTrafficDayDto("2026-12-21", 7, 2), reply.traffic?.byDay?.single())
        val card = reply.unknownCards.single()
        assertEquals("2026-12-21T12:00", card.lastMinute)
        assertTrue(card.hasSnapshot)
        assertNull(json.decodeFromString<AccessAuditReply>("{}").traffic)
    }

    @Test
    fun firmwareNoticeTextComesFromTheServer() {
        val board = json.decodeFromString<BoardInfoDto>(
            """{"boardId":1971,"fwRev":15,"notices":[{"severity":"warning","code":"firmware",
                "message":"Check your board firmware."}]}"""
        )
        assertEquals(BoardNoticeDto("warning", "firmware", "Check your board firmware."), board.notices.single())
    }

    @Test
    fun sparsePrefsEncodingKeepsOnlyEditedKeysAndSkipsNulls() {
        val encoded = ApiClientFactory.patchJson.encodeToString(
            GatePrefsPatchDto(
                requireStrongAdmin = false,
                residentPortal = ResidentPortalPrefsPatchDto(
                    enabled = false,
                    showSnapshots = false
                )
            )
        )
        assertEquals(
            """{"requireStrongAdmin":false,"residentPortal":{"enabled":false,"showSnapshots":false}}""",
            encoded
        )

        val alertsEncoded = ApiClientFactory.patchJson.encodeToString(
            GatePrefsPatchDto(
                alerts = GateAlertSettingsPatchDto(
                    repeatedDenied = RepeatedDeniedRulePatchDto(
                        enabled = true,
                        threshold = 3,
                        windowMinutes = 10
                    )
                )
            )
        )
        assertEquals(
            """{"alerts":{"repeatedDenied":{"enabled":true,"threshold":3,"windowMinutes":10}}}""",
            alertsEncoded
        )

        val configEncoded = ApiClientFactory.patchJson.encodeToString(
            GatePrefsPatchDto(
                gateConfig = GateConfigPatchDto(
                    siteName = "",
                    antiPassBack = "N"
                )
            )
        )
        assertEquals(
            """{"gateConfig":{"siteName":"","antiPassBack":"N"}}""",
            configEncoded
        )
    }

    @Test
    fun wave3DtosDecodePopulatedProfileHoldsBlockersAndSession() {
        val gate = json.decodeFromString<GateInfoDto>(
            """{"phoneNumber":"5550102",${gateWireFields("series4e")},"openableRelays":[1],
                "boardModel":"1818","boardRevision":"C","memPlus":"N"}"""
        )
        assertEquals("1818", gate.boardModel)
        assertEquals("C", gate.boardRevision)
        assertEquals("N", gate.memPlus)

        val login = json.decodeFromString<GateLoginDto>(
            """
            {
              "dksUser": "demo",
              ${gateWireFields()},
              "boardModel": "1835",
              "boardRevision": "Y",
              "memPlus": null,
              "profileCheck": { "state": "mismatch", "chip": 255 },
              "relayHolds": [
                { "phone": "5550102", "relay": 1, "releaseAt": "2026-12-20T12:00:00Z", "setBy": "admin", "createdAt": "2026-12-20T11:00:00Z", "attempts": 2, "lastError": "timeout" },
                { "phone": "5550102", "relay": 2, "releaseAt": null, "setBy": "(board)", "createdAt": "2026-12-20T10:00:00Z", "attempts": 0, "lastError": null }
              ]
            }
            """.trimIndent()
        )
        assertEquals("1835", login.boardModel)
        assertEquals("Y", login.boardRevision)
        assertNull(login.memPlus)
        assertEquals(ProfileCheckDto(state = "mismatch", chip = 255), login.profileCheck)
        assertEquals(2, login.relayHolds.size)
        assertEquals("2026-12-20T12:00:00Z", login.relayHolds[0].releaseAt)
        assertEquals(2, login.relayHolds[0].attempts)
        assertEquals("timeout", login.relayHolds[0].lastError)
        assertNull(login.relayHolds[1].releaseAt)
        assertEquals("(board)", login.relayHolds[1].setBy)
        assertNull(login.relayHolds[1].lastError)

        val holdsReply = json.decodeFromString<RelayHoldsReply>(
            """{"relayHolds":[{"phone":"5550102","relay":1,"releaseAt":null,"setBy":"admin","createdAt":"2026-12-20T11:00:00Z","attempts":0,"lastError":null}]}"""
        )
        assertEquals(1, holdsReply.relayHolds.size)

        val session = json.decodeFromString<SessionResponse>(
            """
            {
              "loggedIn": true,
              "boardModels": [{ "model": "1818", "systemFamily": "series4e" }, { "model": "1835", "systemFamily": "series30" }],
              "boardRevisions": ["A", "B", "Y", "Z"]
            }
            """.trimIndent()
        )
        assertEquals(
            listOf(BoardModelOptionDto("1818", "series4e"), BoardModelOptionDto("1835", "series30")),
            session.boardModels
        )
        assertEquals(listOf("A", "B", "Y", "Z"), session.boardRevisions)

        val preview = json.decodeFromString<SendPreviewDto>(
            """{"sendBlockers":[{"source":"dk_cloud","code":"PORTAL_BLOCKED","message":"Blocked in portal","change":{"key":"101","label":"Resident 101","change":"changed","fields":[{"field":"cards","from":"","to":"1234"}]}}]}"""
        )
        assertEquals(1, preview.sendBlockers.size)
        assertEquals(SendBlockerSource.DK_CLOUD, preview.sendBlockers.single().source)
        assertEquals("PORTAL_BLOCKED", preview.sendBlockers.single().code)
        assertEquals("101", preview.sendBlockers.single().change?.key)

        val row = json.decodeFromString<GateSettingRowDto>(
            """{"key":"outsideLine","group":"g","name":"n","offset":0,"size":1,"value":"9","gate":"9","editable":true,"requires":"supportsOutsideLineDigit"}"""
        )
        assertEquals("supportsOutsideLineDigit", row.requires)
    }

    @Test
    fun dkCloudModelsDecodeMissingPresentAndUnknownFieldsSafely() {
        val emptyPreview = json.decodeFromString<SendPreviewDto>("{}")
        assertTrue(emptyPreview.sendBlockers.isEmpty())
        assertFalse(emptyPreview.portalReconcilePending)
        assertFalse(emptyPreview.nonBinaryPending)
        assertFalse(emptyPreview.clockWarning)
        assertFalse(emptyPreview.checkGateFirst)
        assertNull(emptyPreview.accountFenceUntil)

        val unknownSourcePreview = json.decodeFromString<SendPreviewDto>(
            """{"sendBlockers":[{"source":"future_source","code":"X","message":"Blocked"}],"portalReconcilePending":true,"nonBinaryPending":true,"clockWarning":true,"checkGateFirst":true,"accountFenceUntil":"2027-01-01T23:32:00Z"}"""
        )
        assertEquals(SendBlockerSource.UNKNOWN, unknownSourcePreview.sendBlockers.single().source)
        assertTrue(unknownSourcePreview.portalReconcilePending)
        assertTrue(unknownSourcePreview.nonBinaryPending)
        assertTrue(unknownSourcePreview.clockWarning)
        assertTrue(unknownSourcePreview.checkGateFirst)
        assertEquals("2027-01-01T23:32:00Z", unknownSourcePreview.accountFenceUntil)

        val emptyCache = json.decodeFromString<WorkingCopyCacheDto>("{}")
        assertFalse(emptyCache.portalReconcilePending)
        assertFalse(emptyCache.nonBinaryPending)
        val pendingCache = json.decodeFromString<WorkingCopyCacheDto>(
            """{"exists":true,"edited":false,"portalReconcilePending":true,"nonBinaryPending":true}"""
        )
        assertTrue(pendingCache.portalReconcilePending)
        assertTrue(pendingCache.nonBinaryPending)

        val emptyJob = json.decodeFromString<JobDto>("{}")
        assertNull(emptyJob.recovery)
        assertNull(emptyJob.sendResult)
        assertNull(emptyJob.accountFenceUntil)
        assertTrue(emptyJob.conflicts.isEmpty())
        val cloudJob = json.decodeFromString<JobDto>(
            """{"state":"failed","errorCode":"CLOUD_STATE_CONFLICT","recovery":"overwrite","accountFenceUntil":"2027-01-01T23:32:00Z","conflicts":[{"kind":"resident","directoryCode":"101","fields":["name"]}]}"""
        )
        assertEquals(JobErrorCode.CLOUD_STATE_CONFLICT, cloudJob.errorCode)
        assertEquals(CloudRecoveryAction.OVERWRITE, cloudJob.recovery)
        assertEquals("2027-01-01T23:32:00Z", cloudJob.accountFenceUntil)
        assertEquals(listOf("name"), cloudJob.conflicts.single().fields)
        assertEquals(
            JobErrorCode.CLOUD_PARTIAL_APPLY,
            json.decodeFromString<JobDto>("""{"errorCode":"CLOUD_PARTIAL_APPLY"}""").errorCode
        )
        assertEquals(
            JobErrorCode.CLOUD_TRANSMIT_UNKNOWN,
            json.decodeFromString<JobDto>("""{"errorCode":"CLOUD_TRANSMIT_UNKNOWN"}""").errorCode
        )
        assertEquals(
            CloudRecoveryAction.UNKNOWN,
            json.decodeFromString<JobDto>("""{"recovery":"future_recovery"}""").recovery
        )
        assertEquals(
            JobSendResult.SENT,
            json.decodeFromString<JobDto>("""{"sendResult":"sent"}""").sendResult
        )
        assertEquals(
            JobSendResult.EARLIER_SEND_ARRIVED,
            json.decodeFromString<JobDto>("""{"sendResult":"earlierSendArrived"}""").sendResult
        )
        assertEquals(
            JobSendResult.EARLIER_SEND_ARRIVED_CHANGES_LEFT,
            json.decodeFromString<JobDto>("""{"sendResult":"earlierSendArrivedChangesLeft"}""").sendResult
        )
        assertEquals(
            JobSendResult.STOPPED_BEFORE_SEND,
            json.decodeFromString<JobDto>("""{"sendResult":"stoppedBeforeSend"}""").sendResult
        )
        assertEquals(
            JobSendResult.UNKNOWN,
            json.decodeFromString<JobDto>("""{"sendResult":"future_result"}""").sendResult
        )

        val emptyCaps = json.decodeFromString<GateCapabilities>("{}")
        assertFalse(emptyCaps.supportsDkCloud)
        assertFalse(emptyCaps.supportsLocalSerialSend)
        val caps = json.decodeFromString<GateCapabilities>(
            """{"supportsDkCloud":true,"supportsLocalSerialSend":true}"""
        )
        assertTrue(caps.supportsDkCloud)
        assertTrue(caps.supportsLocalSerialSend)
        assertTrue(caps.supportsRequirement("supportsDkCloud"))
        assertTrue(caps.supportsRequirement("supportsLocalSerialSend"))
        assertFalse(emptyCaps.supportsRequirement("supportsDkCloud"))

        val gate = json.decodeFromString<GateInfoDto>(
            """{"phoneNumber":"5550100","connType":"dks_cellular","systemFamily":"series30","openableRelays":[]}"""
        )
        assertFalse(gate.dkCloudEnabled)
        val transports = json.decodeFromString<TransportsInfo>("{}")
        assertFalse(transports.cloudWebEnabled)
        val login = json.decodeFromString<GateLoginDto>(
            """{"connType":"dks_cellular","systemFamily":"series30","dkCloudEnabled":true,"dkCloudEntrySystemId":"12345"}"""
        )
        assertTrue(login.dkCloudEnabled)
        assertEquals("12345", login.dkCloudEntrySystemId)
    }

    @Test
    fun gateLoginUpdateOmitsUnsetDkCloudFieldsAndSendsExplicitFalse() {
        val omitted = json.encodeToString(GateLoginUpdateRequest(dksUser = "op"))
        assertFalse(omitted.contains("dkCloudEnabled"))
        assertFalse(omitted.contains("dkCloudEntrySystemId"))

        val disabled = json.encodeToString(GateLoginUpdateRequest(dkCloudEnabled = false))
        assertTrue(disabled.contains(""""dkCloudEnabled":false"""))
        assertFalse(disabled.contains("dkCloudEntrySystemId"))

        val enabled = json.encodeToString(
            GateLoginUpdateRequest(dkCloudEnabled = true, dkCloudEntrySystemId = "98765")
        )
        assertTrue(enabled.contains(""""dkCloudEnabled":true"""))
        assertTrue(enabled.contains(""""dkCloudEntrySystemId":"98765""""))
    }

    @Test
    fun supportsRequirementAndFilterRelaysCoverAllCapabilities() {
        val allFalse = GateCapabilities.EMPTY_RESTRICTED.copy(maxRelays = 4)
        val names = listOf(
            "liveRelays", "fullImageSync", "incrementalTransactions", "serverInitiated",
            "writesEnabled", "supportsAreaCodes", "supportsDirDigits", "supportsTracker",
            "supportsElevators", "supportsApb", "supportsCards", "supportsSecurityLevels",
            "supportsHiddenDirectory", "supportsFlashCodes", "supportsCallForward", "supportsDnd",
            "supportsBoardEmail", "supportsDeviceTypes", "supportsResidentTimeZones",
            "supportsOutsideLineDigit", "supportsDownloadStamps", "supportsMemPlus",
            "supportsRelay0", "localRelays"
        )
        for (name in names) {
            assertFalse("Expected $name to be false", allFalse.supportsRequirement(name))
        }
        assertTrue(allFalse.supportsRequirement(null))
        assertTrue(allFalse.supportsRequirement(""))
        assertTrue(allFalse.supportsRequirement("   "))
        assertTrue(allFalse.supportsRequirement("unknownFutureCapability"))

        val allTrue = GateCapabilities.EMPTY_RESTRICTED.copy(
            liveRelays = true,
            fullImageSync = true,
            incrementalTransactions = true,
            serverInitiated = true,
            writesEnabled = true,
            supportsAreaCodes = true,
            supportsDirDigits = true,
            supportsTracker = true,
            supportsElevators = true,
            supportsApb = true,
            supportsCards = true,
            supportsSecurityLevels = true,
            supportsHiddenDirectory = true,
            supportsFlashCodes = true,
            supportsCallForward = true,
            supportsDnd = true,
            supportsBoardEmail = true,
            supportsDeviceTypes = true,
            supportsResidentTimeZones = true,
            supportsOutsideLineDigit = true,
            supportsDownloadStamps = true,
            supportsMemPlus = true,
            supportsRelay0 = true,
            localRelays = true,
            maxRelays = 4
        )
        for (name in names) {
            assertTrue("Expected $name to be true", allTrue.supportsRequirement(name))
        }

        assertEquals(listOf(1, 2, 3), allFalse.filterRelays(listOf(-1, 0, 1, 2, 3, 4, 18)))
        assertEquals(listOf(0, 1, 2, 3), allTrue.filterRelays(listOf(-1, 0, 1, 2, 3, 4, 18)))
    }

    @Test
    fun selectableOptionsAndMessagesRespectAllowedConnTypesAndReasons() {
        val allTransports = TransportsInfo(networkEnabled = true, serialEnabled = true, bridgeEnabled = true)
        val serverAllowed4e = listOf(GateConnTypes.IM_SERVER_MODEM, GateConnTypes.RS232, GateConnTypes.LOCAL_SERIAL)
        assertEquals(
            listOf(GateConnTypes.IM_SERVER_MODEM, GateConnTypes.RS232),
            GateConnTypes.selectableOptions(allTransports, allowedConnTypes = serverAllowed4e).map { it.id }
        )
        assertEquals(
            listOf(GateConnTypes.DKS_CELLULAR, GateConnTypes.IM_SERVER_MODEM, GateConnTypes.RS232),
            GateConnTypes.selectableOptions(
                allTransports,
                current = GateConnTypes.DKS_CELLULAR,
                allowedConnTypes = serverAllowed4e
            ).map { it.id }
        )
        assertTrue(
            GateConnTypes.selectableOptions(
                allTransports,
                current = GateConnTypes.LOCAL_SERIAL,
                allowedConnTypes = listOf(GateConnTypes.IM_SERVER_MODEM)
            ).map { it.id }.contains(GateConnTypes.LOCAL_SERIAL)
        )
        assertEquals(
            listOf(GateConnTypes.DKS_CELLULAR),
            GateConnTypes.selectableOptions(
                allTransports,
                current = GateConnTypes.DKS_CELLULAR,
                allowedConnTypes = emptyList()
            ).map { it.id }
        )
        assertTrue(GateConnTypes.selectableOptions(allTransports).isEmpty())

        val revCaps = GateCapabilities.EMPTY_RESTRICTED.copy(liveRelaysReason = "boardRevision")
        assertEquals(
            "Live relay control is not supported on board revision K. Check Gate Connection in System Settings if the board revision is wrong.",
            GateConnTypes.liveRelaysUnavailableMessage(GateConnTypes.RS232, revCaps, "k")
        )
        assertEquals(
            "Live relay control is not supported on this board revision. Check Gate Connection in System Settings if the board revision is wrong.",
            GateConnTypes.liveRelaysUnavailableMessage(GateConnTypes.RS232, revCaps, "   ")
        )
        val familyCaps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES4E,
            liveRelays = false,
            liveRelaysReason = "family"
        )
        assertEquals(
            "Live relay control is not supported on Series 4E gates.",
            GateConnTypes.liveRelaysUnavailableMessage(GateConnTypes.IM_SERVER_MODEM, familyCaps)
        )
        val connCaps = GateCapabilities.EMPTY_RESTRICTED.copy(liveRelaysReason = "connection")
        assertEquals(
            GateConnTypes.LOCAL_SERIAL_LIVE_RELAYS_UNAVAILABLE_MESSAGE,
            GateConnTypes.liveRelaysUnavailableMessage(GateConnTypes.LOCAL_SERIAL, connCaps)
        )
        val serverMsgCaps = revCaps.copy(
            liveRelaysMessage = "Board revision A blocks live relays. Check System Settings modem config."
        )
        assertEquals(
            "Board revision A blocks live relays. Check System Settings modem config.",
            GateConnTypes.liveRelaysUnavailableMessage(GateConnTypes.RS232, serverMsgCaps, "K")
        )
        assertEquals(
            "Live relay control is not supported on board revision K. Check Gate Connection in System Settings if the board revision is wrong.",
            GateConnTypes.liveRelaysUnavailableMessage(
                GateConnTypes.RS232,
                revCaps.copy(liveRelaysMessage = "   "),
                "k"
            )
        )

        val residentMessages = listOf(
            GateConnTypes.residentBuzzUnavailableMessage(revCaps),
            GateConnTypes.residentBuzzUnavailableMessage(familyCaps),
            GateConnTypes.residentBuzzUnavailableMessage(connCaps),
            GateConnTypes.residentBuzzUnavailableMessage(serverMsgCaps),
            GateConnTypes.residentBuzzUnavailableMessage(null)
        )
        assertEquals("Live relay control is not available on this gate.", residentMessages[0])
        assertEquals("Live relay control is not supported on Series 4E gates.", residentMessages[1])
        assertEquals("Remote Buzz Me In is not available for this gate's connection type.", residentMessages[2])
        assertEquals("Live relay control is not available on this gate.", residentMessages[3])
        assertEquals("Remote Buzz Me In is not available for this gate's connection type.", residentMessages[4])
        for (msg in residentMessages) {
            assertFalse(
                "Resident message leaked System Settings: $msg",
                msg.contains("System Settings", ignoreCase = true)
            )
            assertFalse("Resident message leaked Web Serial: $msg", msg.contains("Web Serial", ignoreCase = true))
            assertFalse(
                "Resident message leaked IM Server Modem: $msg",
                msg.contains("IM Server Modem", ignoreCase = true)
            )
            assertFalse("Resident message leaked board revision: $msg", msg.contains("revision", ignoreCase = true))
        }

        assertEquals(
            "This does not release the relay and sends nothing to the gate. It only removes the app's record that Main Gate is held open. Use it after checking at the gate that the relay is not held.",
            GateConnTypes.removeHoldRecordConfirmMessage("Main Gate")
        )
    }

    @Test
    fun loginUpdateStartSendAndAddGateEncodeProfileAndForceOverwriteSemantics() {
        val keep = json.parseToJsonElement(
            json.encodeToString(GateLoginUpdateRequest(dksUser = "op"))
        ) as JsonObject
        assertFalse(keep.containsKey("boardModel"))
        assertFalse(keep.containsKey("boardRevision"))
        assertFalse(keep.containsKey("memPlus"))

        val clear = json.parseToJsonElement(
            json.encodeToString(GateLoginUpdateRequest(boardModel = "", boardRevision = "", memPlus = ""))
        ) as JsonObject
        assertEquals("", clear["boardModel"]?.jsonPrimitive?.content)
        assertEquals("", clear["boardRevision"]?.jsonPrimitive?.content)
        assertEquals("", clear["memPlus"]?.jsonPrimitive?.content)

        val set = json.parseToJsonElement(
            json.encodeToString(GateLoginUpdateRequest(boardModel = "1818", boardRevision = "C", memPlus = "N"))
        ) as JsonObject
        assertEquals("1818", set["boardModel"]?.jsonPrimitive?.content)
        assertEquals("C", set["boardRevision"]?.jsonPrimitive?.content)
        assertEquals("N", set["memPlus"]?.jsonPrimitive?.content)

        val sendDefault = json.parseToJsonElement(
            json.encodeToString(StartSendRequest(confirm = true))
        ) as JsonObject
        assertEquals(true, sendDefault["confirm"]?.jsonPrimitive?.boolean)
        assertFalse(sendDefault.containsKey("forceOverwrite"))

        val sendOverwrite = json.parseToJsonElement(
            json.encodeToString(StartSendRequest(confirm = true, forceOverwrite = true))
        ) as JsonObject
        assertEquals(true, sendOverwrite["confirm"]?.jsonPrimitive?.boolean)
        assertEquals(true, sendOverwrite["forceOverwrite"]?.jsonPrimitive?.boolean)

        val addProfile = json.parseToJsonElement(
            json.encodeToString(
                AddGateRequest(
                    masterCode = "1234",
                    systemFamily = GateSystemFamilies.SERIES4E,
                    boardModel = "1815",
                    boardRevision = "B",
                    memPlus = "Y"
                )
            )
        ) as JsonObject
        assertEquals("series4e", addProfile["systemFamily"]?.jsonPrimitive?.content)
        assertEquals("1815", addProfile["boardModel"]?.jsonPrimitive?.content)
        assertEquals("B", addProfile["boardRevision"]?.jsonPrimitive?.content)
        assertEquals("Y", addProfile["memPlus"]?.jsonPrimitive?.content)
    }

    @Test
    fun formatApiErrorUsesNonBlankMessage() {
        assertEquals(
            "Invalid profile",
            ApiClientFactory.formatApiError(ApiErrorResponse(error = "Invalid profile"), 422, "Save failed")
        )
    }

    @Test
    fun formatApiErrorUsesHttpFallbackForBlankMessage() {
        assertEquals(
            "Save failed (HTTP 400)",
            ApiClientFactory.formatApiError(ApiErrorResponse(error = "   "), 400, "Save failed")
        )
    }

    @Test
    fun formatApiErrorUsesHttpFallbackForMissingError() {
        assertEquals(
            "Save failed (HTTP 502)",
            ApiClientFactory.formatApiError(null, 502, "Save failed")
        )
    }

    @Test
    fun parseApiErrorHelpersHandleValidBlankInvalidAndMissingBodies() {
        val parsed = ApiClientFactory.parseApiErrorResponse("""{"error":"Bad request","stepUp":true}""")
        assertEquals("Bad request", parsed?.error)
        assertEquals(true, parsed?.stepUp)
        assertNull(ApiClientFactory.parseApiErrorResponse(null))
        assertNull(ApiClientFactory.parseApiErrorResponse("   "))
        assertNull(ApiClientFactory.parseApiErrorResponse("{not json"))

        assertEquals(
            "Gate already exists",
            ApiClientFactory.parseApiError("""{"error":"Gate already exists"}""", 409, "Add gate failed")
        )
        assertEquals(
            "Add gate failed (HTTP 400)",
            ApiClientFactory.parseApiError("""{"error":""}""", 400, "Add gate failed")
        )
        assertEquals(
            "Add gate failed (HTTP 400)",
            ApiClientFactory.parseApiError("""{"error":"   "}""", 400, "Add gate failed")
        )
        assertEquals(
            "Add gate failed (HTTP 502)",
            ApiClientFactory.parseApiError("<html>bad gateway</html>", 502, "Add gate failed")
        )
        assertEquals(
            "Add gate failed (HTTP 500)",
            ApiClientFactory.parseApiError(null, 500, "Add gate failed")
        )

        val errResponse = Response.error<Unit>(
            422,
            """{"error":"Invalid profile"}""".toResponseBody("application/json".toMediaType())
        )
        assertEquals("Invalid profile", errResponse.parseApiError("Save failed"))
        val blankResponse = Response.error<Unit>(
            500,
            """{"error":""}""".toResponseBody("application/json".toMediaType())
        )
        assertEquals("Save failed (HTTP 500)", blankResponse.parseApiError("Save failed"))
    }

    @Test
    fun gateCapabilitiesFiltersNonPositiveSerialBaudsAndClampsNegativeCounts() {
        val mixed = json.decodeFromString<GateCapabilities>(
            """{"serialBauds":[0,-9600,9600],"maxDirectorySlots":-5}"""
        )
        assertEquals(listOf(9600), mixed.serialBauds)
        assertEquals(0, mixed.maxDirectorySlots)

        val nonePositive = json.decodeFromString<GateCapabilities>(
            """{"serialBauds":[0,-9600]}"""
        )
        assertEquals(emptyList<Int>(), nonePositive.serialBauds)
    }

    @Test
    fun aiClientSessionDtoParsesClientTypeAndDefaultsToMcp() {
        val alexa = json.decodeFromString<AiClientSessionDto>(
            """{"id":"c1","clientName":"Amazon Alexa","clientType":"alexa"}"""
        )
        assertEquals("alexa", alexa.clientType)

        val omitted = json.decodeFromString<AiClientSessionDto>(
            """{"id":"c2","clientName":"Claude"}"""
        )
        assertEquals("mcp", omitted.clientType)
    }

    @Test
    fun dormancyDtosAndNotesDeserializeWithBackwardCompatibleOmission() {
        val settingRow = json.decodeFromString<GateSettingRowDto>(
            """
            {
              "key": "relay1Time",
              "group": "Relays",
              "name": "Relay 1 Time",
              "offset": 10,
              "size": 1,
              "value": "5",
              "gate": "0",
              "editable": true,
              "dormant": {
                "code": "TRACKER_LOCKED",
                "extent": "whole",
                "controlledBy": "tracker.tracker1",
                "reason": "Tracker 1 locks Relay 1 strike time to 0s.",
                "storedValue": "5",
                "dormantRelays": [1]
              }
            }
            """.trimIndent()
        )
        assertEquals("TRACKER_LOCKED", settingRow.dormant?.code)
        assertEquals("whole", settingRow.dormant?.extent)
        assertEquals("5", settingRow.dormant?.storedValue)
        assertEquals(listOf(1), settingRow.dormant?.dormantRelays)

        val noteJson = """
            {"scope":"setting","code":"PARENT_DISABLED","key":"apb",
             "label":"Anti-Pass Back","message":"Off.","keys":["apbRelaysIn"]}
        """.trimIndent()
        val notesField = """"notes":[$noteJson]"""

        val preview = json.decodeFromString<SendPreviewDto>("""{$notesField}""")
        val settings = json.decodeFromString<SettingsReply>("""{$notesField}""")
        val prefs = json.decodeFromString<GatePrefsDto>("""{$notesField}""")
        val history = json.decodeFromString<HistoryEventDto>(
            """{"id":"h1","time":"2026-12-01T00:00:00Z",$notesField}"""
        )
        val email = json.decodeFromString<GateEmailSettingsReply>("""{$notesField}""")

        for (notes in listOf(preview.notes, settings.notes, prefs.notes, history.notes, email.notes)) {
            assertEquals(1, notes.size)
            assertEquals("apb", notes[0].key)
            assertEquals(listOf("apbRelaysIn"), notes[0].keys)
        }

        val bareRow = json.decodeFromString<GateSettingRowDto>(
            """{"key":"k","group":"g","name":"n","offset":0,"size":1,"value":"","gate":"","editable":false}"""
        )
        assertNull(bareRow.dormant)
        assertTrue(json.decodeFromString<SendPreviewDto>("""{}""").notes.isEmpty())
        assertTrue(json.decodeFromString<SettingsReply>("""{}""").notes.isEmpty())
        assertTrue(json.decodeFromString<GatePrefsDto>("""{}""").notes.isEmpty())
        assertTrue(
            json.decodeFromString<HistoryEventDto>("""{"id":"h2","time":"2026-12-01T00:00:00Z"}""").notes.isEmpty()
        )
        assertTrue(json.decodeFromString<GateEmailSettingsReply>("""{}""").notes.isEmpty())
    }

    @Test
    fun gatePrefsPatchDtoEncodesSparseTrackerAndFeaturesAndDefaultsAlign() {
        val patch = GatePrefsPatchDto(tracker = GateTrackerPatchDto(enabled = false))
        assertEquals(
            """{"tracker":{"enabled":false}}""",
            ApiClientFactory.patchJson.encodeToString(patch)
        )

        val featuresPatch = GatePrefsPatchDto(features = GateFeaturesPatchDto(elevators = false))
        assertEquals(
            """{"features":{"elevators":false}}""",
            ApiClientFactory.patchJson.encodeToString(featuresPatch)
        )

        val features = GateFeaturesDto()
        assertTrue(features.floors)
        assertTrue(features.elevators)

        val portalPrefs = ResidentPortalPrefsDto()
        assertEquals(4, portalPrefs.pulseSeconds)
        assertEquals(2, portalPrefs.maxRerollsPerDay)
        assertFalse(portalPrefs.showSnapshots)

        val portalCaps = PortalCapabilitiesDto()
        assertEquals(4, portalCaps.pulseSeconds)
        assertEquals(2, portalCaps.maxRerollsPerDay)
        assertFalse(portalCaps.showSnapshots)
    }

    @Test
    fun settingsReplyDecodesOpenableRelaysWhenPresentOrOmitted() {
        val withRelays = json.decodeFromString<SettingsReply>("""{"openableRelays":[0,1,2]}""")
        assertEquals(listOf(0, 1, 2), withRelays.openableRelays)

        val omitted = json.decodeFromString<SettingsReply>("""{}""")
        assertNull(omitted.openableRelays)
    }
}
