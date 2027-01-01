package com.doorking.gate.core.network

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.Headers.Companion.headersOf
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

class BridgeAdminHelpersTest {

    @Test
    fun detectUsbRadioKindUsesNormalizedIdsAndReadyFlag() {
        assertEquals(
            UsbRadioKind.SH_L1A,
            detectUsbRadioKind(BridgeAdminSerial(ready = true, usbVid = "10c4", usbPid = "ea60"))
        )
        assertEquals(
            UsbRadioKind.WAVESHARE,
            detectUsbRadioKind(BridgeAdminSerial(ready = true, usbVid = "1a86", usbPid = "55d3"))
        )
        assertNull(detectUsbRadioKind(BridgeAdminSerial(ready = false, usbVid = "10c4", usbPid = "ea60")))
        assertNull(detectUsbRadioKind(BridgeAdminSerial(ready = true, usbVid = "0403", usbPid = "6001")))
        assertNull(detectUsbRadioKind(BridgeAdminSerial(ready = true, usbVid = "10c4")))
        assertNull(detectUsbRadioKind(null))
    }

    @Test
    fun e220DetectionAndErrorFormattingCanReadTheSameHttpError() {
        val body = """{"error":"e220_no_reply: The radio did not respond."}"""
        val error = HttpException(Response.error<Unit>(503, body.toResponseBody()))
        assertTrue(isE220NoReplyError(error))
        assertEquals("e220_no_reply: The radio did not respond.", ApiClientFactory.parseErrorMessage(error))
        assertEquals(body, error.errorBodyText())
        assertTrue(isE220NoReplyError(error))
    }

    @Test
    fun e220BandFrequencyPowerPresetAndValidation() {
        val band915 = getE220BandInfo(bandCode = 11, freqKhz = 915_125)
        assertEquals("915 MHz", band915.label)
        assertEquals(81, band915.maxChannel)
        assertEquals(1000, band915.stepKhz)

        val band230 = getE220BandInfo(bandCode = 2, freqKhz = 225_125)
        assertEquals("230 MHz", band230.label)
        assertEquals(64, band230.maxChannel)
        assertEquals(250, band230.stepKhz)

        val band433 = getE220BandInfo(bandCode = 0, freqKhz = 433_125)
        assertEquals("433/470 MHz", band433.label)
        assertEquals(83, band433.maxChannel)
        assertEquals(1000, band433.stepKhz)

        val cfg915 = BridgeE220Config(bandCode = 11, channel = 65, freqKhz = 915_125)
        assertEquals(916_125, computeE220FreqKhz(cfg915, 66))
        assertEquals(850_125, computeE220FreqKhz(cfg915, 0))

        val cfg230 = BridgeE220Config(bandCode = 230, channel = 10, freqKhz = 222_625)
        assertEquals(223_125, computeE220FreqKhz(cfg230, 12))

        assertEquals(listOf(30, 27, 24, 21), getE220PowerOptions(30))
        assertEquals(listOf(22, 17, 13, 10), getE220PowerOptions(22))

        val initial = BridgeE220WriteRequest(
            address = 42,
            baudIdx = 3,
            parityIdx = 1,
            airRateIdx = 2,
            packetSizeIdx = 2,
            channelRssi = true,
            powerIdx = 3,
            channel = 17,
            rssiByte = true,
            fixedMode = true,
            lbt = true,
            worTx = true,
            worCycleIdx = 4,
            key = 999
        )
        assertFalse(matchesDoorKingE220Preset(initial))
        val preset = applyDoorKingE220Preset(initial)
        assertTrue(matchesDoorKingE220Preset(preset))
        assertEquals(42, preset.address)
        assertEquals(17, preset.channel)
        assertTrue(preset.lbt)
        assertTrue(preset.worTx)
        assertEquals(4, preset.worCycleIdx)
        assertEquals(999, preset.key)

        // Blank key omits key field so existing key is preserved; non-blank parses 0..65535
        assertNull(buildE220WriteRequest(preset, "   ").key)
        assertEquals(0, buildE220WriteRequest(preset, "0").key)
        assertEquals(65535, buildE220WriteRequest(preset, "65535").key)

        val bad = preset.copy(address = 70_000, channel = 82)
        val errors = validateE220Draft(bad, maxChannel = 81, keyText = "65536")
        assertTrue("address" in errors)
        assertTrue("channel" in errors)
        assertTrue("key" in errors)
        assertTrue(validateE220Draft(preset, maxChannel = 81, keyText = "").isEmpty())

        assertTrue(isE220NoReplyError(BridgeLanException("e220_no_reply")))
        assertTrue(isE220NoReplyError(RuntimeException("Bridge failed: e220_no_reply")))
        assertFalse(isE220NoReplyError(RuntimeException("other_error")))
    }

    @Test
    fun validateConfigDraftChecksFirmwareBounds() {
        val valid = BridgeAdminConfig(
            hostname = "gate-bridge-1",
            netMode = "dhcp",
            serverHost = "gate.example.test",
            mdnsEnabled = true,
            mdnsHostname = "",
            dnsPrimary = "1.1.1.1",
            dnsBackup = "8.8.8.8",
            ethPhyMode = 0,
            watchdogEnabled = true,
            watchdogTimeoutS = 300,
            ntpEnabled = true,
            ntpServer = "pool.ntp.org",
            timezone = "America/Chicago",
            syslogEnabled = true,
            syslogHost = "192.0.2.50",
            syslogPort = 514
        )
        assertTrue(validateBridgeConfigDraft(valid).isEmpty())

        val invalid = valid.copy(
            hostname = "Bad_Host",
            serverHost = "https://example.test/api/bridge/v1",
            mdnsHostname = "A".repeat(33),
            dnsPrimary = "",
            dnsBackup = "8.8.8.8",
            ethPhyMode = 5,
            watchdogTimeoutS = 119,
            ntpServer = "-bad.host.",
            timezone = "Bad Timezone",
            syslogEnabled = true,
            syslogHost = "",
            syslogPort = 70_000
        )
        val errs = validateBridgeConfigDraft(invalid)
        assertTrue("hostname" in errs)
        assertTrue("serverHost" in errs)
        assertTrue("mdnsHostname" in errs)
        assertTrue("dnsBackup" in errs)
        assertTrue("ethPhyMode" in errs)
        assertTrue("watchdogTimeoutS" in errs)
        assertTrue("ntpServer" in errs)
        assertTrue("timezone" in errs)
        assertTrue("syslogHost" in errs)
        assertTrue("syslogPort" in errs)

        // DC-1 serverHost > 127 chars or non-443 port rejected
        val longHost = "a".repeat(128)
        assertTrue("serverHost" in validateBridgeConfigDraft(valid.copy(serverHost = longHost)))
        assertTrue("serverHost" in validateBridgeConfigDraft(valid.copy(serverHost = "gate.example.test:8443")))
        assertTrue(validateBridgeConfigDraft(valid.copy(serverHost = "gate.example.test:443")).isEmpty())

        // static IPv4 requires ip and mask without leading zeros
        val badStatic = valid.copy(netMode = "static", ip = "192.168.01.10", mask = "")
        val staticErrs = validateBridgeConfigDraft(badStatic)
        assertTrue("ip" in staticErrs)
        assertTrue("mask" in staticErrs)
    }

    @Test
    fun validateRtcEpochAndLogLevelTag() {
        assertNull(validateRtcEpoch(1700000000L))
        assertNull(validateRtcEpoch(4102444800L))
        assertNotNull(validateRtcEpoch(1699999999L))
        assertNotNull(validateRtcEpoch(4102444801L))

        assertNull(validateLogLevelTag("*"))
        assertNull(validateLogLevelTag("a".repeat(31)))
        assertNotNull(validateLogLevelTag(""))
        assertNotNull(validateLogLevelTag("a".repeat(32)))
        assertNotNull(validateLogLevelTag("bad\u0007tag"))
    }

    @Test
    fun buildBridgeConfigDiffAndRestartDetection() {
        val current = BridgeAdminConfig(
            hostname = "bridge-1",
            netMode = "dhcp",
            ip = "192.168.1.50",
            mask = "255.255.255.0",
            gw = "192.168.1.1",
            dns = "192.168.1.1",
            serverHost = "gate.example.test",
            wifiSsid = "ShouldNeverBeEmitted",
            wifiPassSet = true,
            watchdogEnabled = false,
            watchdogTimeoutS = 300,
            syslogEnabled = false,
            syslogHost = "",
            syslogPort = 514
        )

        // Switching dhcp -> static always includes ip & mask
        val toStatic = current.copy(netMode = "static")
        val staticDiff = buildBridgeConfigDiff(current, toStatic)
        assertEquals("static", staticDiff.netMode)
        assertEquals("192.168.1.50", staticDiff.ip)
        assertEquals("255.255.255.0", staticDiff.mask)
        assertTrue(configDiffNeedsRestart(staticDiff))

        // Live-apply-only change does NOT trigger restart
        val liveOnly = current.copy(watchdogEnabled = true, watchdogTimeoutS = 600, syslogPort = 1514)
        val liveDiff = buildBridgeConfigDiff(current, liveOnly)
        assertEquals(true, liveDiff.watchdogEnabled)
        assertEquals(600, liveDiff.watchdogTimeoutS)
        assertEquals(1514, liveDiff.syslogPort)
        assertNull(liveDiff.hostname)
        assertFalse(configDiffNeedsRestart(liveDiff))

        // No-op diff is empty (including case/whitespace/trailing-dot/port-443 noise)
        assertTrue(buildBridgeConfigDiff(current, current).isEmpty())
        assertTrue(buildBridgeConfigDiff(current, current.copy(serverHost = "  GATE.Example.Test.:443  ")).isEmpty())
        val changedHostDiff = buildBridgeConfigDiff(current, current.copy(serverHost = "  OTHER.Example.Test.:443  "))
        assertEquals("other.example.test", changedHostDiff.serverHost)
        assertTrue(configDiffNeedsRestart(changedHostDiff))
        val equivalentCurrent = current.copy(serverHost = "bridge.example.test")
        assertTrue(
            buildBridgeConfigDiff(
                equivalentCurrent,
                equivalentCurrent.copy(serverHost = "  Bridge.Example.Test.:443  ")
            ).isEmpty()
        )

        // Clearing gw/dns while switching dhcp -> static emits empty strings so NVS values are cleared
        val staticCleared = current.copy(netMode = "static", gw = "", dns = "")
        val staticClearedDiff = buildBridgeConfigDiff(current, staticCleared)
        assertEquals("static", staticClearedDiff.netMode)
        assertEquals("", staticClearedDiff.gw)
        assertEquals("", staticClearedDiff.dns)

        // Clearing gw/dns while already static also emits empty strings
        val staticCurrent = current.copy(netMode = "static", gw = "192.168.1.1", dns = "192.168.1.1")
        val alreadyStaticCleared = buildBridgeConfigDiff(staticCurrent, staticCurrent.copy(gw = "", dns = ""))
        assertEquals("", alreadyStaticCleared.gw)
        assertEquals("", alreadyStaticCleared.dns)
        assertNull(alreadyStaticCleared.netMode)

        // Effective draft projects "" for mDNS override off without discarding draft.mdnsHostname
        val mdnsCurrent = current.copy(mdnsHostname = "old-host")
        val mdnsDraft = mdnsCurrent.copy(mdnsHostname = "new-host")
        val mdnsOffDiff = buildBridgeConfigDiff(mdnsCurrent, mdnsDraft.copy(mdnsHostname = ""))
        assertEquals("", mdnsOffDiff.mdnsHostname)
        val mdnsOnDiff = buildBridgeConfigDiff(mdnsCurrent, mdnsDraft)
        assertEquals("new-host", mdnsOnDiff.mdnsHostname)
    }

    @Test
    fun normalizeConsoleAuthCodeAndRc9Validation() {
        assertEquals("ABCD-EFGH", normalizeConsoleAuthCode("abcd-efgh"))
        assertEquals("ABCD-EFGH", normalizeConsoleAuthCode("  ABCDEFGH  "))
        assertEquals("ABCD-1234", normalizeConsoleAuthCode("abcd1234"))
        for (length in 9..12) assertNull(normalizeConsoleAuthCode("A".repeat(length)))
        assertNull(normalizeConsoleAuthCode("--------"))
        assertNull(normalizeConsoleAuthCode("abc123"))
        assertNull(normalizeConsoleAuthCode("abc-defgh"))
        assertNull(normalizeConsoleAuthCode("abcd-efgi"))
        assertNull(normalizeConsoleAuthCode("abcd-efgu"))
        assertNull(normalizeConsoleAuthCode("abcd-efgh-1234"))
        assertNull(normalizeConsoleAuthCode("abcd$123"))

        assertTrue(validateRc9AtCommand("at+sf?") is Rc9CommandValidation.Valid)
        assertTrue(validateRc9AtCommand("AT+PWR=22") is Rc9CommandValidation.Valid)
        assertTrue(validateRc9AtCommand("AT+NETID=255") is Rc9CommandValidation.Valid)
        assertTrue(validateRc9AtCommand("AT+NETID=256") is Rc9CommandValidation.Invalid)
        assertTrue(validateRc9AtCommand("AT+TXCH=81") is Rc9CommandValidation.Valid)
        assertTrue(validateRc9AtCommand("AT+TXCH=82") is Rc9CommandValidation.Invalid)
        assertTrue(validateRc9AtCommand("AT+RXCH=81") is Rc9CommandValidation.Valid)
        assertTrue(validateRc9AtCommand("AT+RXCH=82") is Rc9CommandValidation.Invalid)
        assertTrue(validateRc9AtCommand("AT+KEY=0") is Rc9CommandValidation.Valid)
        assertTrue(validateRc9AtCommand("AT+KEY=1") is Rc9CommandValidation.Invalid)
        assertTrue(validateRc9AtCommand("AT+KEY=00") is Rc9CommandValidation.Invalid)
        assertTrue(validateRc9AtCommand("+++") is Rc9CommandValidation.Invalid)
        assertTrue(validateRc9AtCommand("AT+COMM=\"8N1\"") is Rc9CommandValidation.Valid)
        assertTrue(validateRc9AtCommand("AT+COMM=8N1") is Rc9CommandValidation.Invalid)
        assertTrue(validateRc9AtCommand("AT+BAUD=9600") is Rc9CommandValidation.Invalid)
        assertTrue(validateRc9AtCommand("REBOOT") is Rc9CommandValidation.Invalid)
        assertTrue(validateRc9AtCommand("AT+REBOOT") is Rc9CommandValidation.Invalid)
        assertTrue(validateRc9AtCommand("AT+REBOOT?") is Rc9CommandValidation.Invalid)
        assertTrue(validateRc9AtCommand("PORT") is Rc9CommandValidation.Invalid)
        assertTrue(validateRc9AtCommand("AT+PORT") is Rc9CommandValidation.Invalid)
        assertTrue(validateRc9AtCommand("AT+PORT=1") is Rc9CommandValidation.Invalid)
    }

    @Test
    fun radioDiffOmitsUnchangedAndUnsetFieldsAndCountsTheCommandLimit() {
        val current = BridgeRadioSettings(sf = 7, bw = 2, pwr = 22)
        val draft = BridgeRadioSettings(sf = 7, pwr = 10, key = 0)
        val changes = buildRadioSettingsDiff(current, draft)
        assertEquals(BridgeRadioUpdateRequest(pwr = 10, key = 0), changes.diff)
        assertEquals(2, changes.count)
        assertEquals(0, buildRadioSettingsDiff(current, current).count)

        val full =
            BridgeRadioSettings(sf = 7, bw = 2, cr = 1, pwr = 10, netId = 0, txCh = 1, rxCh = 1, addr = 1, lbt = 1)
        val fits = buildRadioSettingsDiff(BridgeRadioSettings(bw = 2), full)
        assertEquals(8, fits.count)
        assertFalse(fits.tooMany)
        val tooMany = buildRadioSettingsDiff(null, full)
        assertEquals(9, tooMany.count)
        assertTrue(tooMany.tooMany)
    }

    @Test
    fun atBatchEnforcesCommandCountAndTwentySecondBudget() {
        assertNotNull(validateRc9AtCommands(listOf("", " ")).listError)

        val eightStd = List(8) { "at+sf?" }
        assertTrue(validateRc9AtCommands(eightStd).valid)
        assertNotNull(validateRc9AtCommands(eightStd + "AT+BW?").listError)

        val fiveSlow = listOf(" at+ver ", "at+help", "AT+VER", "AT+HELP", "AT+VER")
        val fiveSlowFits = validateRc9AtCommands(fiveSlow)
        assertTrue(fiveSlowFits.valid)
        assertEquals(listOf("AT+VER", "AT+HELP", "AT+VER", "AT+HELP", "AT+VER"), fiveSlowFits.commands)

        val sixSlow = validateRc9AtCommands(fiveSlow + "AT+HELP")
        assertNull(sixSlow.listError)
        assertFalse(sixSlow.valid)
        assertEquals(setOf(5), sixSlow.errors.keys)

        val fiveSlowOneStd = validateRc9AtCommands(fiveSlow + "AT+SF?")
        assertNull(fiveSlowOneStd.listError)
        assertFalse(fiveSlowOneStd.valid)
        assertEquals(setOf(5), fiveSlowOneStd.errors.keys)

        val fourSlowTwoStd = listOf("AT+VER", "AT+HELP", "AT+VER", "AT+HELP", "AT+SF?", "AT+BW?")
        assertTrue(validateRc9AtCommands(fourSlowTwoStd).valid)

        val fourSlowThreeStd = validateRc9AtCommands(fourSlowTwoStd + "AT+CR?")
        assertNull(fourSlowThreeStd.listError)
        assertFalse(fourSlowThreeStd.valid)
        assertEquals(setOf(6), fourSlowThreeStd.errors.keys)
    }

    @Test
    fun downloadRejectsOversizeBeforeReadingAndCapsUnknownLengths() {
        val unreadable = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long = throw AssertionError("Oversized response was read")
            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }.buffer()
        val oversized = MAX_BRIDGE_FIRMWARE_BYTES.toLong() + 1
        val declared = Response.success(unreadable.asResponseBody(contentLength = oversized))
        val unknown = Response.success(Buffer().write(ByteArray(oversized.toInt())).asResponseBody())
        for (download in listOf(declared, unknown)) {
            val error = assertThrows(BridgeLanException::class.java) { download.toBridgeAppBinaryDownload("p4-eth") }
            assertEquals("invalid_size", error.code)
        }
        requireFirmwareSize(MAX_BRIDGE_FIRMWARE_BYTES.toLong())
    }

    @Test
    fun downloadVerifiesAdvertisedBridgeShaAgainstImageBytes() {
        val bytes = "abc".toByteArray()
        val sha = "BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD"
        val headers = headersOf("X-Bridge-Sha256", sha)
        val good = Response.success(bytes.toResponseBody(), headers).toBridgeAppBinaryDownload("p4-eth")
        assertArrayEquals(bytes, good.bytes)
        val wrong = Response.success("abd".toResponseBody(), headers)
        val error = assertThrows(BridgeLanException::class.java) { wrong.toBridgeAppBinaryDownload("p4-eth") }
        assertEquals("sha256_mismatch", error.code)
    }

    @Test
    fun bridgeAdminLockRegistrySerializesSameBridgeAndRunsDifferentBridgesConcurrently() = runBlocking {
        val registry = BridgeAdminLockRegistry()
        val sameBridgeActive = AtomicInteger(0)
        var maxOverlapSameBridge = 0

        coroutineScope {
            val a = async {
                registry.withLock("bridge-a") {
                    val now = sameBridgeActive.incrementAndGet()
                    maxOverlapSameBridge = maxOf(maxOverlapSameBridge, now)
                    delay(40)
                    sameBridgeActive.decrementAndGet()
                    1
                }
            }
            val b = async {
                registry.withLock("bridge-a") {
                    val now = sameBridgeActive.incrementAndGet()
                    maxOverlapSameBridge = maxOf(maxOverlapSameBridge, now)
                    delay(40)
                    sameBridgeActive.decrementAndGet()
                    2
                }
            }
            assertEquals(1, a.await())
            assertEquals(2, b.await())
        }
        assertEquals(1, maxOverlapSameBridge)

        val crossBridgeActive = AtomicInteger(0)
        var maxOverlapDifferentBridges = 0
        coroutineScope {
            val c = async {
                registry.withLock("bridge-1") {
                    val now = crossBridgeActive.incrementAndGet()
                    maxOverlapDifferentBridges = maxOf(maxOverlapDifferentBridges, now)
                    delay(60)
                    crossBridgeActive.decrementAndGet()
                }
            }
            val d = async {
                registry.withLock("bridge-2") {
                    val now = crossBridgeActive.incrementAndGet()
                    maxOverlapDifferentBridges = maxOf(maxOverlapDifferentBridges, now)
                    delay(60)
                    crossBridgeActive.decrementAndGet()
                }
            }
            c.await()
            d.await()
        }
        assertEquals(2, maxOverlapDifferentBridges)
    }
}
