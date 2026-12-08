package dev.pntome.app.ui.sync

import dev.pntome.app.net.garmin.messages.Stats
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransferReportTest {
    private val pairingId = "p"

    @Test
    fun `no report fields means no report`() {
        assertNull(TransferReport.from(Stats(pairingId = pairingId, fileCount = 1, folderCount = 1)))
    }

    @Test
    fun `report fields are mapped and seconds become millis`() {
        val report = TransferReport.from(
            Stats(
                pairingId = pairingId, fileCount = 0, folderCount = 0,
                rptAt = 1_700_000_000L, rptTotal = 14, rptStored = 0, rptFailed = 14, rptSkipped = 0,
                rptError = null, rptFails = "a1b2c3d4=-1005;9f8e7d6c=404",
            )
        )!!
        assertEquals(1_700_000_000_000L, report.at)
        assertEquals(14, report.total)
        assertEquals(14, report.failed)
        assertNull(report.error)
        assertEquals(
            listOf(TransferReport.Entry("a1b2c3d4", "-1005"), TransferReport.Entry("9f8e7d6c", "404")),
            report.entries,
        )
    }

    @Test
    fun `blank error is treated as none`() {
        val report = TransferReport.from(
            Stats(pairingId = pairingId, fileCount = 0, folderCount = 0, rptTotal = 0, rptError = "")
        )!!
        assertNull(report.error)
    }

    @Test
    fun `malformed entries are skipped`() {
        assertEquals(
            listOf(TransferReport.Entry("abc", "nomedia")),
            TransferReport.parseEntries(";=x;noeq;abc=nomedia;dangling="),
        )
        assertEquals(emptyList<TransferReport.Entry>(), TransferReport.parseEntries(""))
    }

    @Test
    fun `reasons are described`() {
        assertEquals("watch could not read the media file (-1005)", TransferReport.describeReason("-1005"))
        assertEquals("no Bluetooth connection (-104)", TransferReport.describeReason("-104"))
        assertEquals("file no longer on the phone (404)", TransferReport.describeReason("404"))
        assertEquals("HTTP 500", TransferReport.describeReason("500"))
        assertEquals("error -9999", TransferReport.describeReason("-9999"))
        assertEquals("watch returned no media file", TransferReport.describeReason("nomedia"))
        assertEquals("something new", TransferReport.describeReason("something new"))
    }

    @Test
    fun `failed entries resolve to file names by id prefix`() {
        val report = TransferReport(
            at = null, total = 3, stored = 1, failed = 2, skipped = 0, error = null,
            rawFails = "a1b2c3d4=-1005;ffffffff=404",
        )
        val ui = LastTransferUi.from(
            report,
            mapOf(
                "a1b2c3d4e5f6" to "Raymond Chandler： Vysoké okno [11975472].m4a",
                "0000" to "other.mp3",
            ),
        )!!
        assertEquals(
            listOf(
                FailedFileRow(
                    "Raymond Chandler： Vysoké okno [11975472].m4a",
                    "watch could not read the media file (-1005)",
                ),
                FailedFileRow("Unknown track (ffffffff)", "file no longer on the phone (404)"),
            ),
            ui.failedFiles,
        )
    }

    @Test
    fun `no report means no card`() {
        assertNull(LastTransferUi.from(null, emptyMap()))
    }
}
