package com.doorking.gate.core.media

import com.doorking.gate.core.network.ResidentRowDto
import com.doorking.gate.core.network.TransactionRowDto
import org.junit.Assert.assertEquals
import org.junit.Test

class PdfShareHelperCsvTest {

    @Test
    fun csvCellNeutralizesFormulaInjectionPrefixes() {
        assertEquals("'=1+1", PdfShareHelper.csvCell("=1+1"))
        assertEquals("'+SUM(A1:A2)", PdfShareHelper.csvCell("+SUM(A1:A2)"))
        assertEquals("'-cmd", PdfShareHelper.csvCell("-cmd"))
        assertEquals("\"'@IMPORT(\"\"url\"\")\"", PdfShareHelper.csvCell("@IMPORT(\"url\")"))
        assertEquals("'\tfoo", PdfShareHelper.csvCell("\tfoo"))
        assertEquals("\"'\rfoo\"", PdfShareHelper.csvCell("\rfoo"))
        assertEquals("\"'\nfoo\"", PdfShareHelper.csvCell("\nfoo"))
        assertEquals("'  =1+1", PdfShareHelper.csvCell("  =1+1"))
        assertEquals("' \t+cmd", PdfShareHelper.csvCell(" \t+cmd"))
        assertEquals("\"'=a,b\"", PdfShareHelper.csvCell("=a,b"))
        assertEquals("plain value", PdfShareHelper.csvCell("plain value"))
        assertEquals(" leading space", PdfShareHelper.csvCell(" leading space"))
        assertEquals("\"quoted \"\"value\"\"\"", PdfShareHelper.csvCell("quoted \"value\""))
    }

    @Test
    fun buildDirectoryCsvExportsSeries1812ColumnsAndNeutralizesCells() {
        val rows = listOf(
            ResidentRowDto(
                directoryCode = "03",
                name = "No Slot B",
                areaCode = "555",
                phone = "0300",
                entryCode = "3456",
                slotIndex = null,
            ),
            ResidentRowDto(
                directoryCode = "02",
                name = "No Slot A",
                areaCode = "555",
                phone = "0200",
                entryCode = "2345",
                slotIndex = null,
            ),
            ResidentRowDto(
                directoryCode = "01",
                name = "=Alice, Smith",
                areaCode = "555",
                phone = "0100",
                entryCode = "1234",
                devType = "Caller",
                deviceNumber = "12",
                timeZones = listOf(1, 2),
                relayMode = "Latch",
                note = "@note",
                email = "alice@example.com",
                slotIndex = 10,
            ),
        )
        val csv = PdfShareHelper.buildDirectoryCsv(rows, isVendor = false, isSeries1812 = true)
        val lines = csv.trimEnd('\r', '\n').lines()
        assertEquals(
            "Directory Code,Name,Phone,Device Type,Device Number,Entry Code,Time Zones,Relay Mode,Note,Email",
            lines[0],
        )
        assertEquals(
            "01,\"'=Alice, Smith\",5550100,Caller,12,1234,T1 T2,Latch,'@note,alice@example.com",
            lines[1],
        )
        assertEquals("02,No Slot A,5550200,,,2345,,,,", lines[2])
        assertEquals("03,No Slot B,5550300,,,3456,,,,", lines[3])
    }

    @Test
    fun buildDirectoryCsvPreservesSeries30ColumnsWhenNot1812() {
        val rows = listOf(
            ResidentRowDto(
                directoryCode = "001",
                name = "Bob",
                hidden = true,
                areaCode = "555",
                phone = "0199",
                entryCode = "4321",
                cards = listOf("1001", "1002"),
                note = "+note",
            ),
        )
        val residentCsv = PdfShareHelper.buildDirectoryCsv(rows, isVendor = false)
        val residentLines = residentCsv.trimEnd('\r', '\n').lines()
        assertEquals("Directory Code,Name,Hidden,Phone,Entry Code,Cards,Note", residentLines[0])
        assertEquals("001,Bob,Yes,5550199,4321,1001 1002,'+note", residentLines[1])

        val vendorCsv = PdfShareHelper.buildDirectoryCsv(rows, isVendor = true)
        val vendorLines = vendorCsv.trimEnd('\r', '\n').lines()
        assertEquals("Directory Code,Name,Entry Code,Cards,Note", vendorLines[0])
        assertEquals("001,Bob,4321,1001 1002,'+note", vendorLines[1])
    }

    @Test
    fun buildTransactionsCsvNeutralizesFormulaCells() {
        val rows = listOf(
            TransactionRowDto(
                ts = 1_700_000_000_000L,
                date = "01/02",
                time = "08:00",
                eventType = "=HYPERLINK(\"x\")",
                number = "-1",
                name = "@Bob",
                access = "Granted",
                relay = "1",
                directoryCode = "01",
            ),
        )
        val lines = PdfShareHelper.buildTransactionsCsv(rows).trimEnd('\r', '\n').lines()
        assertEquals("Date,Time,Event Type,Number,Name,Access,Relay,Directory Code", lines[0])
        assertEquals("01/02,08:00,\"'=HYPERLINK(\"\"x\"\")\",'-1,'@Bob,Granted,1,01", lines[1])
    }
}
