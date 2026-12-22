package com.doorking.gate.feature.admin

import com.doorking.gate.core.network.BoardInfoDto
import com.doorking.gate.core.network.GateSettingOptionDto
import com.doorking.gate.core.network.GateSettingRowDto
import com.doorking.gate.core.network.GateSystemFamilies
import com.doorking.gate.core.network.boardFirmwareNotices
import com.doorking.gate.core.network.changedRelayNameSettings
import com.doorking.gate.core.network.defaultNetPortFor
import com.doorking.gate.core.network.settingFirmwareNotice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingValue1812Test {

    private fun row(
        key: String = "testKey",
        value: String = "",
        editable: Boolean = true,
        secret: Boolean = false,
        maxLength: Int? = null,
        kind: String? = null,
        min: Int? = null,
        max: Int? = null,
        options: List<GateSettingOptionDto>? = null,
        minFwRev: Int? = null,
        maxFwRev: Int? = null,
    ) = GateSettingRowDto(
        key = key,
        group = "General",
        name = "Test setting",
        offset = 0,
        size = 1,
        value = value,
        gate = "",
        editable = editable,
        secret = secret,
        maxLength = maxLength,
        kind = kind,
        min = min,
        max = max,
        options = options,
        minFwRev = minFwRev,
        maxFwRev = maxFwRev,
    )

    @Test
    fun `bool round-trip uses Yes and No`() {
        assertEquals("Yes", formatBool1812(true))
        assertEquals("No", formatBool1812(false))
        assertTrue(parseBool1812("Yes"))
        assertFalse(parseBool1812("No"))
        assertTrue(parseBool1812("yes"))
    }

    @Test
    fun `timeRange round-trip and validation`() {
        assertEquals(TimeRange1812("08:30", "17:45"), parseTimeRange1812("08:30-17:45"))
        assertEquals("08:30-17:45", formatTimeRange1812("08:30", "17:45"))
        assertEquals("", formatTimeRange1812("", ""))
        assertEquals(TimeRange1812("", ""), parseTimeRange1812(""))
        assertNull(validateTimeRange1812(""))
        assertNull(validateTimeRange1812("00:00-23:59"))
        assertNotNull(validateTimeRange1812("08:30-"))
        assertNotNull(validateTimeRange1812("24:00-25:00"))
    }

    @Test
    fun `dayMask round-trip and toggle in SMTWTFS order`() {
        assertEquals(
            listOf(false, true, true, true, true, true, false),
            parseDayMask1812("-MTWTF-"),
        )
        assertEquals("S-----S", formatDayMask1812(listOf(true, false, false, false, false, false, true)))
        assertEquals("SMTWTF-", toggleDayMask1812("-MTWTF-", 0))
        assertEquals("SMT-TF-", toggleDayMask1812("SMTWTF-", 3))
        assertNull(validateSettingValue1812(row(kind = "dayMask"), "-MTWTF-"))
        assertNotNull(validateSettingValue1812(row(kind = "dayMask"), "XMTWTF-"))
    }

    @Test
    fun `relayMask round-trip stays sorted ascending`() {
        assertEquals(listOf(0, 2, 5), parseRelayMask1812("5,0,2"))
        assertEquals("0,2,5", formatRelayMask1812(listOf(5, 2, 0, 2)))
        assertEquals("", formatRelayMask1812(emptyList()))
        assertEquals("0,2,5", toggleRelayMask1812("0,5", 2))
        assertEquals("0,5", toggleRelayMask1812("0,2,5", 2))
        assertNull(validateSettingValue1812(row(kind = "relayMask"), "0,2,5", 8))
        assertNotNull(validateSettingValue1812(row(kind = "relayMask"), "0,8", 8))
    }

    @Test
    fun `date validation checks MM-DD calendar bounds`() {
        assertNull(validateDate1812(""))
        assertNull(validateDate1812("07-04"))
        assertNull(validateDate1812("02-29"))
        assertNotNull(validateDate1812("02-30"))
        assertNotNull(validateDate1812("13-01"))
        assertNotNull(validateDate1812("7/4"))
    }

    @Test
    fun `time, monthDay, bitMask, and floorMask validation`() {
        assertNull(validateSettingValue1812(row(kind = "time"), ""))
        assertNull(validateSettingValue1812(row(kind = "time"), "8:05"))
        assertNull(validateSettingValue1812(row(kind = "time"), "23:59"))
        assertNotNull(validateSettingValue1812(row(kind = "time"), "24:00"))
        assertNotNull(validateSettingValue1812(row(kind = "time"), "12:60"))
        assertNotNull(validateSettingValue1812(row(kind = "time"), "0800"))

        assertNull(validateSettingValue1812(row(kind = "monthDay"), ""))
        assertNull(validateSettingValue1812(row(kind = "monthDay"), "7/4"))
        assertNull(validateSettingValue1812(row(kind = "monthDay"), "12/31"))
        assertNotNull(validateSettingValue1812(row(kind = "monthDay"), "0/10"))
        assertNotNull(validateSettingValue1812(row(kind = "monthDay"), "13/1"))
        assertNotNull(validateSettingValue1812(row(kind = "monthDay"), "7/32"))
        assertNotNull(validateSettingValue1812(row(kind = "monthDay"), "07-04"))

        assertNull(validateSettingValue1812(row(kind = "bitMask"), ""))
        assertNull(validateSettingValue1812(row(kind = "bitMask"), "0101010"))
        assertNotNull(validateSettingValue1812(row(kind = "bitMask"), "0120"))

        assertNull(validateSettingValue1812(row(kind = "floorMask"), ""))
        assertNull(validateSettingValue1812(row(kind = "floorMask"), "1, 16, 64"))
        assertNotNull(validateSettingValue1812(row(kind = "floorMask"), "0,1"))
        assertNotNull(validateSettingValue1812(row(kind = "floorMask"), "65"))
        assertNotNull(validateSettingValue1812(row(kind = "floorMask"), "1,two"))
    }

    @Test
    fun `unedited raw board bytes and integers pass validation`() {
        val rawNum = row(kind = "number", value = "? (0xFF)", min = 1, max = 10)
        assertNull(validateSettingValue1812(rawNum, "? (0xFF)"))
        assertNotNull(validateSettingValue1812(rawNum, "? (0xFE)"))

        val outOfRangeNum = row(kind = "number", value = "99", min = 1, max = 10)
        assertNull(validateSettingValue1812(outOfRangeNum, "99"))
        assertNotNull(validateSettingValue1812(outOfRangeNum, "98"))

        val rawTime = row(kind = "time", value = "? (0xAA)")
        assertNull(validateSettingValue1812(rawTime, "? (0xAA)"))
        assertNotNull(validateSettingValue1812(rawTime, "? (0xAB)"))
    }

    @Test
    fun `device round-trip and per-type number bounds`() {
        assertEquals(DeviceValue1812("card", "12345"), parseDevice1812("card:12345"))
        assertEquals("access_code:00042", formatDevice1812("access_code", "00042"))
        assertEquals("", formatDevice1812("", ""))
        assertEquals("", DEV_TYPE_OPTIONS_WITH_NONE_1812.first().value)
        assertEquals("None", DEV_TYPE_OPTIONS_WITH_NONE_1812.first().label)
        assertEquals("", applyDeviceTypeSelection1812("", "12345"))
        assertEquals("card:12345", applyDeviceTypeSelection1812("card", "12345"))
        assertNull(validateDevice1812("card:65535"))
        assertNotNull(validateDevice1812("card:65536"))
        assertNull(validateDevice1812("transmitter:0"))
        assertNotNull(validateDevice1812("transmitter:70000"))
        assertNull(validateDevice1812("access_code:16777214"))
        assertNotNull(validateDevice1812("access_code:16777215"))
        assertNotNull(validateDevice1812("unknown:1"))
    }

    @Test
    fun `secret mask guard blocks submitting all-bullet values`() {
        assertTrue(isMaskedSecret("••••"))
        assertFalse(isMaskedSecret("1234"))
        assertFalse(isMaskedSecret("•234"))
        assertFalse(isMaskedSecret(""))

        val secretRow = row(key = "masterCode", secret = true, value = "••••")
        assertFalse(shouldSubmitSecretEdit(secretRow, ""))
        assertFalse(shouldSubmitSecretEdit(secretRow, "   "))
        assertFalse(shouldSubmitSecretEdit(secretRow, "••••"))
        assertFalse(shouldSubmitSecretEdit(secretRow, "•••••"))
        assertTrue(shouldSubmitSecretEdit(secretRow, "1234"))

        val passwordRow = row(key = "password", secret = true, value = "••••")
        val dslPasswordRow = row(key = "dslPassword", secret = true, value = "••••")
        assertFalse(shouldSubmitSecretEdit(passwordRow, ""))
        assertFalse(shouldSubmitSecretEdit(passwordRow, "   "))
        assertFalse(shouldSubmitSecretEdit(dslPasswordRow, ""))
        assertFalse(shouldSubmitSecretEdit(dslPasswordRow, "   "))

        val filtered = stripMaskedSecretEdits(
            listOf(secretRow, passwordRow, dslPasswordRow, row(key = "accountName", secret = false)),
            mapOf("masterCode" to "••••", "password" to "", "dslPassword" to "", "accountName" to "Main Gate"),
        )
        assertEquals(mapOf("accountName" to "Main Gate"), filtered)

        val filteredWhitespace = stripMaskedSecretEdits(
            listOf(secretRow, passwordRow, dslPasswordRow, row(key = "accountName", secret = false)),
            mapOf("masterCode" to "   ", "password" to "   ", "dslPassword" to "   ", "accountName" to "Main Gate"),
        )
        assertEquals(mapOf("accountName" to "Main Gate"), filteredWhitespace)
    }

    @Test
    fun `validateSettingValue1812 checks min, max, maxLength, and enum options`() {
        val num = row(kind = "number", min = 1, max = 65535)
        assertNull(validateSettingValue1812(num, "25"))
        assertNotNull(validateSettingValue1812(num, "0"))
        assertNotNull(validateSettingValue1812(num, "70000"))
        assertNotNull(validateSettingValue1812(num, "abc"))

        val text = row(kind = "text", maxLength = 15)
        assertNull(validateSettingValue1812(text, "North Gate"))
        assertNotNull(validateSettingValue1812(text, "1234567890123456"))

        val en = row(
            kind = "enum",
            options = listOf(
                GateSettingOptionDto("0", "Off"),
                GateSettingOptionDto("1", "On"),
            ),
        )
        assertNull(validateSettingValue1812(en, "1"))
        assertNotNull(validateSettingValue1812(en, "2"))
    }

    @Test
    fun `firmware banners and per-row notices for fwRev thresholds`() {
        val fw5 = boardFirmwareNotices(BoardInfoDto(boardId = 1971, fwRev = 5, compatSuffix = ""))
        assertEquals(2, fw5.size)
        assertTrue(fw5[0].contains("25"))
        assertTrue(fw5[1].contains("12"))

        val fw11 = boardFirmwareNotices(BoardInfoDto(boardId = 1971, fwRev = 11, compatSuffix = ""))
        assertEquals(1, fw11.size)
        assertTrue(fw11[0].contains("12"))

        assertEquals(emptyList<String>(), boardFirmwareNotices(BoardInfoDto(boardId = 1971, fwRev = 15, compatSuffix = "")))

        val fw21 = boardFirmwareNotices(BoardInfoDto(boardId = 1971, fwRev = 21, compatSuffix = ""))

        assertEquals(1, fw21.size)
        assertTrue(fw21[0].contains("above 20"))

        assertTrue(
            settingFirmwareNotice(12, null, BoardInfoDto(boardId = 1971, fwRev = 8, compatSuffix = ""))
                .orEmpty()
                .contains("12"),
        )
        assertNull(settingFirmwareNotice(12, null, BoardInfoDto(boardId = 1971, fwRev = 12, compatSuffix = "")))
        assertTrue(
            settingFirmwareNotice(null, 5, BoardInfoDto(boardId = 1971, fwRev = 6, compatSuffix = ""))
                .orEmpty()
                .contains("5"),
        )
    }

    @Test
    fun `1812 relay rename patch caps at 15 chars, sends empty on clear, and skips unchanged`() {
        assertEquals(
            mapOf("relay0Name" to "123456789012345"),
            changedRelayNameSettings(mapOf("0" to "Old"), mapOf("0" to "1234567890123456789")),
        )
        assertEquals(
            mapOf("relay2Name" to ""),
            changedRelayNameSettings(mapOf("2" to "East Gate"), mapOf("2" to "   ")),
        )
        assertEquals(
            emptyMap<String, String>(),
            changedRelayNameSettings(mapOf("3" to "North Gate"), mapOf("3" to "North Gate ")),
        )
        assertEquals(
            emptyMap<String, String>(),
            changedRelayNameSettings(mapOf("8" to ""), mapOf("8" to "Out of range")),
        )
    }

    @Test
    fun `writes-disabled settings banner allows working-copy edits`() {
        assertTrue(SERIES1812_WRITES_DISABLED_SETTINGS_NOTE.contains("working copy"))
        assertFalse(SERIES1812_WRITES_DISABLED_SETTINGS_NOTE.contains("read-only", ignoreCase = true))
    }

    @Test
    fun `defaultNetPortFor returns 1500 for 1812 and 1040 for Series-30`() {
        assertEquals(1500, defaultNetPortFor(GateSystemFamilies.SERIES1812))
        assertEquals(1040, defaultNetPortFor(GateSystemFamilies.SERIES30))
        assertEquals(1040, defaultNetPortFor(null))
    }

    @Test
    fun `formatBoardSummary formats boardId, fwRev, and compatSuffix`() {
        assertNull(formatBoardSummary(null))
        assertEquals("Board 1971 · FW 15A", formatBoardSummary(BoardInfoDto(1971, 15, "A")))
    }
}
