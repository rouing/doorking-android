package com.doorking.gate.core.network

import java.security.MessageDigest
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingDormancyEvaluatorTest {

    @Serializable
    private data class VectorFixture(val contractVersion: String, val vectors: List<VectorCase>)

    @Serializable
    private data class VectorCase(
        val id: String,
        val description: String = "",
        val key: String,
        val context: VectorContext,
        val expected: VectorExpected? = null
    )

    @Serializable
    private data class VectorContext(
        val systemFamily: String,
        val settings: Map<String, String> = emptyMap(),
        val capabilities: GateCapabilities = GateCapabilities.EMPTY_RESTRICTED,
        val prefs: GatePrefsDto? = null,
        val portalAntiPassBackEnabled: Boolean? = null
    )

    @Serializable
    private data class VectorExpected(
        val code: String,
        val extent: String,
        val controlledBy: String,
        val dormantRelays: List<Int> = emptyList(),
        val storedValue: String? = null
    )

    private val expectedSha256 = "e6c1a92e94dd12a77a6b296aeb743c1b9d87b8473b699ce201329570aad8334a"

    @Test
    fun dormancyVectorsMatchParityAndSha256() {
        val stream = checkNotNull(javaClass.classLoader?.getResourceAsStream("dormancy-vectors.json")) {
            "Missing dormancy-vectors.json on test classpath"
        }
        val bytes = stream.use { it.readBytes() }
        val actualSha256 = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals("dormancy-vectors.json SHA-256 mismatch", expectedSha256, actualSha256)

        val fixture = ApiClientFactory.json.decodeFromString<VectorFixture>(bytes.decodeToString())
        assertEquals("1.7.0", fixture.contractVersion)
        assertEquals(80, fixture.vectors.size)

        for (vector in fixture.vectors) {
            val ctx = SettingDormancyContext(
                systemFamily = vector.context.systemFamily,
                settings = vector.context.settings,
                capabilities = vector.context.capabilities,
                tracker = vector.context.prefs?.tracker,
                portalAntiPassBackEnabled = vector.context.portalAntiPassBackEnabled
            )
            val actual = settingDormancy(vector.key, ctx)
            val expected = vector.expected
            if (expected == null) {
                assertNull("Vector ${vector.id}: expected null", actual)
                continue
            }
            assertNotNull("Vector ${vector.id}: expected non-null dormancy", actual)
            if (actual == null) continue
            assertEquals("Vector ${vector.id}: code", expected.code, actual.code)
            assertEquals("Vector ${vector.id}: extent", expected.extent, actual.extent)
            assertEquals("Vector ${vector.id}: controlledBy", expected.controlledBy, actual.controlledBy)
            assertEquals("Vector ${vector.id}: dormantRelays", expected.dormantRelays, actual.dormantRelays)
            assertEquals("Vector ${vector.id}: storedValue", expected.storedValue, actual.storedValue)
            assertTrue("Vector ${vector.id}: reason must be non-blank", actual.reason.isNotBlank())

            for (secretKey in listOf("masterCode", "password", "dslPassword")) {
                val secret = vector.context.settings[secretKey]
                if (!secret.isNullOrEmpty()) {
                    assertFalse(
                        "Vector ${vector.id}: reason leaked $secretKey",
                        actual.reason.contains(secret)
                    )
                    assertFalse(
                        "Vector ${vector.id}: storedValue leaked $secretKey",
                        actual.storedValue?.contains(secret) == true
                    )
                }
            }
            if (vector.key.endsWith("EntryCodeRangeFrom") || vector.key.endsWith("EntryCodeRangeTo")) {
                val rangeVal = vector.context.settings[vector.key]
                assertNull("Vector ${vector.id}: storedValue disallowed for entry code range", actual.storedValue)
                if (!rangeVal.isNullOrEmpty()) {
                    assertFalse(
                        "Vector ${vector.id}: reason leaked entry code range value",
                        actual.reason.contains(rangeVal)
                    )
                }
            }
        }
    }

    @Test
    fun collectSettingDormancyNotesGroupsDeduplicatesAndOmitsSecretsAndEmptyLocks() {
        val ctx = SettingDormancyContext(
            systemFamily = GateSystemFamilies.SERIES30,
            settings = linkedMapOf(
                "masterCode" to "9876",
                "facilityEnabled" to "No",
                "facilityCode1" to "1234",
                "facilityCode2" to "5678",
                "relay1Time" to "5",
                "relay2Time" to "0",
                "sec2tz1Begin" to "08:00",
                "sec2tz1End" to "",
                "sec2tz1Days" to "1111100",
                "sec3tz1Begin" to "09:00",
                "sec3tz1End" to "",
                "sec3tz1Days" to "1111100"
            ),
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(
                systemFamily = GateSystemFamilies.SERIES30,
                supportsTracker = true,
                supportsSecurityLevels = true
            ),
            tracker = GateTrackerDto(enabled = true, tracker1 = true, tracker2 = true)
        )

        val notes = collectSettingDormancyNotes(
            ctx,
            keys = listOf(
                "masterCode",
                "facilityCode1",
                "facilityCode1",
                "facilityCode2",
                "relay1Time",
                "relay2Time",
                "sec2tz1Begin",
                "sec3tz1Begin"
            )
        )

        assertEquals(listOf("facilityCodes", "relay1Time", "securitySchedules"), notes.map { it.key })

        val facilityNote = notes[0]
        assertEquals("setting", facilityNote.scope)
        assertEquals("PARENT_DISABLED", facilityNote.code)
        assertEquals(listOf("facilityCode1", "facilityCode2"), facilityNote.keys)
        assertTrue(facilityNote.message.contains("2 facility codes settings are stored, not in use:"))

        val relay1Note = notes[1]
        assertEquals("TRACKER_LOCKED", relay1Note.code)
        assertEquals(
            "Relay 1 strike time (5s) is stored, not in use while Tracker 1 locks it to 0s.",
            relay1Note.message
        )

        val secNote = notes[2]
        assertEquals("SLOT_INAPPLICABLE", secNote.code)
        assertEquals(
            "2 Security schedule settings are in 2 incomplete rows (stored, not in use).",
            secNote.message
        )

        assertTrue(notes.none { it.message.contains("9876") || it.key == "masterCode" })
    }

    @Test
    fun collectSettingDormancyNotesAggregatesHoldOpenRowsAndInactiveRelays() {
        val ctx = SettingDormancyContext(
            systemFamily = GateSystemFamilies.SERIES30,
            settings = linkedMapOf(
                "holdOpen1Begin" to "07:00",
                "holdOpen1End" to "17:00",
                "holdOpen1Days" to "0000000",
                "holdOpen2Begin" to "08:00",
                "holdOpen2End" to "18:00",
                "holdOpen2Days" to "0000000",
                "holdOpenRelay3" to "10000000",
                "holdOpenRelay4" to "10000000"
            ),
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(
                systemFamily = GateSystemFamilies.SERIES30,
                supportsTracker = true
            ),
            tracker = GateTrackerDto(enabled = true, tracker1 = false, tracker2 = false)
        )

        val notes = collectSettingDormancyNotes(ctx)
        val hoSchedules = notes.firstOrNull { it.key == "holdOpenSchedules" }
        assertNotNull(hoSchedules)
        assertEquals(
            "4 Hold Open schedule settings are in 2 incomplete rows (stored, not in use).",
            hoSchedules?.message
        )

        val hoRelays = notes.firstOrNull { it.key == "holdOpenTracker2" }
        assertNotNull(hoRelays)
        assertEquals(
            "2 settings reference inactive relays 3, 4 (stored, not in use).",
            hoRelays?.message
        )
    }

    @Test
    fun collectSettingDormancyNotesEmitsRelay2StoredValueAndOmitsSecretsAndEntryCodeRanges() {
        val ctx = SettingDormancyContext(
            systemFamily = GateSystemFamilies.SERIES30,
            settings = linkedMapOf(
                "password" to "pw-secret-42",
                "dslPassword" to "dsl-secret-99",
                "relay0EntryCodeRangeFrom" to "12345",
                "relay2Time" to "7"
            ),
            capabilities = GateCapabilities.EMPTY_RESTRICTED.copy(
                systemFamily = GateSystemFamilies.SERIES30,
                supportsRelay0 = false,
                supportsTracker = true
            ),
            tracker = GateTrackerDto(enabled = true, tracker1 = false, tracker2 = true)
        )

        val notes = collectSettingDormancyNotes(ctx)
        assertEquals(listOf("relay0", "relay2Time"), notes.map { it.key })
        assertEquals(
            "Relay 2 strike time (7s) is stored, not in use while Tracker 2 locks it to 0s.",
            notes[1].message
        )
        for (sentinel in listOf("pw-secret-42", "dsl-secret-99", "12345")) {
            assertTrue(notes.none { it.message.contains(sentinel) })
        }
    }

    @Test
    fun boardAvailableRelaysIncludesCommandRelaysAndRespectsTrackerFlagsAndCapabilities() {
        val caps = GateCapabilities.EMPTY_RESTRICTED.copy(
            systemFamily = GateSystemFamilies.SERIES30,
            maxRelays = 19,
            supportsRelay0 = true,
            supportsTracker = true
        )
        assertEquals(listOf(0, 1, 2), boardAvailableRelays(caps, null))
        assertEquals(
            listOf(0, 1, 2),
            boardAvailableRelays(caps, GateTrackerDto(enabled = false, tracker1 = true, tracker2 = true))
        )
        assertEquals(
            listOf(0, 1, 2) + (3..10).toList(),
            boardAvailableRelays(caps, GateTrackerDto(enabled = true, tracker1 = false, tracker2 = true))
        )
        assertEquals(
            listOf(0, 1, 2) + (11..18).toList(),
            boardAvailableRelays(caps, GateTrackerDto(enabled = true, tracker1 = true, tracker2 = false))
        )
        assertEquals(
            listOf(1, 2),
            boardAvailableRelays(
                caps.copy(supportsRelay0 = false, supportsTracker = false),
                GateTrackerDto(enabled = true, tracker1 = true, tracker2 = true)
            )
        )
    }
}
