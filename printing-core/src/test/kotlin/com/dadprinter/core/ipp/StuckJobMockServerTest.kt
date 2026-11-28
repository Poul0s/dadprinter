package com.dadprinter.core.ipp

import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.PrintDocumentFormat
import com.dadprinter.core.model.PrintOptions
import com.dadprinter.core.model.PrinterBusyException
import com.dadprinter.core.model.PrinterHealth
import com.dadprinter.core.model.PrinterJobInfo
import com.sun.net.httpserver.HttpServer
import de.gmuth.ipp.core.IppDateTime
import de.gmuth.ipp.core.IppOperation
import de.gmuth.ipp.core.IppRequest
import de.gmuth.ipp.core.IppResponse
import de.gmuth.ipp.core.IppStatus
import de.gmuth.ipp.core.IppTag
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.time.ZonedDateTime

/**
 * Replays what a real HP ENVY 5000 reported (Nov 2026): a job created by Android's built-in print service
 * two weeks earlier, never fed with its document, keeps the printer "processing" and not accepting jobs,
 * and every new Print-Job is answered with server-error-busy.
 */
class StuckJobMockServerTest {

    private lateinit var server: HttpServer
    private var port = 0
    private var stuckJobPresent = true
    private var cancelJobHonored = true
    private var cancelMyJobsHonored = true
    private val cancelRequests = mutableListOf<Pair<Int, String?>>()
    private val cancelMyJobsRequests = mutableListOf<Pair<List<Any?>, String?>>()

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        server.createContext("/ipp/print") { exchange ->
            val req = IppRequest().apply { read(ByteArrayInputStream(exchange.requestBody.readAllBytes())) }
            val reqId = req.requestId ?: 1
            val response = when (req.operation) {
                IppOperation.GetPrinterAttributes -> IppResponse(IppStatus.SuccessfulOk, requestId = reqId).apply {
                    createAttributesGroup(IppTag.Printer).apply {
                        attribute("printer-name", IppTag.NameWithoutLanguage, "HPACA497")
                        attribute("printer-make-and-model", IppTag.TextWithoutLanguage, "HP ENVY 5000 series")
                        attribute("printer-state", IppTag.Enum, if (stuckJobPresent) 4 else 3)
                        attribute("printer-state-reasons", IppTag.Keyword, "spool-area-full-report")
                        attribute("printer-is-accepting-jobs", IppTag.Boolean, !stuckJobPresent)
                        attribute("document-format-supported", IppTag.MimeMediaType, listOf("image/pwg-raster"))
                    }
                }
                IppOperation.GetJobs -> IppResponse(IppStatus.SuccessfulOk, requestId = reqId).apply {
                    if (stuckJobPresent) {
                        createAttributesGroup(IppTag.Job).apply {
                            attribute("job-id", IppTag.Integer, 46)
                            attribute("job-name", IppTag.NameWithoutLanguage, "Ordonnance.pdf")
                            attribute("job-state", IppTag.Enum, 5)
                            attribute("job-originating-user-name", IppTag.NameWithoutLanguage, "25057RN09E")
                            attribute("time-at-creation", IppTag.Integer, 10637827)
                            attribute("job-printer-up-time", IppTag.Integer, 11829272)
                            attribute(
                                "date-time-at-creation",
                                IppTag.DateTime,
                                IppDateTime(ZonedDateTime.parse("2026-11-14T17:49:09Z"))
                            )
                            attribute("job-impressions-completed", IppTag.Integer, 0)
                        }
                    }
                    // A job that is printing right now must never be treated as stuck
                    createAttributesGroup(IppTag.Job).apply {
                        attribute("job-id", IppTag.Integer, 47)
                        attribute("job-name", IppTag.NameWithoutLanguage, "en-cours.pdf")
                        attribute("job-state", IppTag.Enum, 5)
                        attribute("time-at-creation", IppTag.Integer, 11829200)
                        attribute("job-printer-up-time", IppTag.Integer, 11829272)
                        attribute("job-impressions-completed", IppTag.Integer, 0)
                    }
                }
                IppOperation.CancelJob -> {
                    val jobId = req.operationGroup["job-id"]?.values?.firstOrNull() as Int
                    val user = req.operationGroup["requesting-user-name"]?.values?.firstOrNull()?.toString()
                    cancelRequests += jobId to user
                    if (jobId == 46 && cancelJobHonored) stuckJobPresent = false
                    IppResponse(IppStatus.SuccessfulOk, requestId = reqId)
                }
                IppOperation.CancelMyJobs -> {
                    val ids = req.operationGroup["job-ids"]?.values?.toList().orEmpty()
                    val user = req.operationGroup["requesting-user-name"]?.values?.firstOrNull()?.toString()
                    cancelMyJobsRequests += ids to user
                    if (46 in ids && cancelMyJobsHonored) stuckJobPresent = false
                    IppResponse(IppStatus.SuccessfulOk, requestId = reqId)
                }
                IppOperation.PrintJob -> {
                    req.documentInputStream?.readAllBytes()
                    if (stuckJobPresent) {
                        IppResponse(IppStatus.ServerErrorBusy, requestId = reqId)
                    } else {
                        IppResponse(IppStatus.SuccessfulOk, requestId = reqId).apply {
                            createAttributesGroup(IppTag.Job).apply { attribute("job-id", IppTag.Integer, 48) }
                        }
                    }
                }
                else -> IppResponse(IppStatus.ServerErrorOperationNotSupported, requestId = reqId)
            }
            val bytes = ByteArrayOutputStream().also { response.write(it) }.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/ipp")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @AfterEach
    fun stop() = server.stop(0)

    private val uri get() = "ipp://127.0.0.1:$port/ipp/print"

    private fun print(client: IppPrinterClient) = client.printStream(
        printerUri = uri,
        documentStream = ByteArrayInputStream(ByteArray(64)),
        format = PrintDocumentFormat.PWG_RASTER,
        options = PrintOptions(colorMode = ColorMode.MONOCHROME, jobName = "Page de test")
    )

    @Test
    fun `a two-week-old job that never printed is reported as blocking, and unblocking frees the printer`() {
        val client = IppPrinterClient(timeoutMs = 5_000L)

        val jobs = client.getActiveJobs(uri)
        assertEquals(listOf(46, 47), jobs.map { it.id })
        assertEquals("processing", jobs[0].state)
        assertEquals(1_191_445L, jobs[0].ageSeconds)
        assertTrue(jobs[0].isStuck)
        assertFalse(jobs[1].isStuck, "72 s old job is just printing")

        val status = client.getStatus(uri)
        assertEquals(PrinterHealth.ERROR, status.health)
        assertEquals("Imprimante bloquée", status.headlineFr)
        assertEquals(listOf(46), status.stuckJobs.map { it.id })
        assertTrue(status.detailFr.contains("« Ordonnance.pdf » envoyé le 14/11 à"), status.detailFr)

        // The printer answers server-error-busy: a dedicated exception lets the app explain it
        assertThrows(PrinterBusyException::class.java) { print(client) }

        val outcome = client.cancelStuckJobs(uri, status.stuckJobs, waitMs = 2_000L)
        assertTrue(outcome.freed, outcome.steps.toString())
        // Cancelled in the name of the phone that sent it (home printers have no accounts)
        assertEquals(listOf(46 to "25057RN09E"), cancelRequests)
        assertTrue(cancelMyJobsRequests.isEmpty(), "no escalation needed")
        assertEquals("Cancel-Job 46 as '25057RN09E': successful-ok", outcome.steps.first())

        assertEquals(PrinterHealth.READY, client.getStatus(uri).health)
        assertEquals(48, print(client).jobId)
    }

    @Test
    fun `when Cancel-Job is ignored, Cancel-My-Jobs is tried for the stuck job only`() {
        cancelJobHonored = false
        val client = IppPrinterClient(timeoutMs = 5_000L)
        val outcome = client.cancelStuckJobs(uri, client.getStatus(uri).stuckJobs, waitMs = 2_000L)
        assertTrue(outcome.freed, outcome.steps.toString())
        // Never the job printing right now (47)
        assertEquals(listOf(listOf<Any?>(46) to "25057RN09E"), cancelMyJobsRequests)
    }

    @Test
    fun `when the printer ignores every cancel request, unblocking reports failure with the printer's answers`() {
        cancelJobHonored = false
        cancelMyJobsHonored = false
        val client = IppPrinterClient(timeoutMs = 5_000L)
        val outcome = client.cancelStuckJobs(uri, client.getStatus(uri).stuckJobs, waitMs = 1_500L)
        assertFalse(outcome.freed)
        assertEquals(4, outcome.steps.size, outcome.steps.toString())
        assertTrue(outcome.steps.last().startsWith("still blocked: processing, accepting=false, jobs [46:processing"), outcome.steps.last())
    }

    @Test
    fun `stuck rule needs processing, no printed page and ten minutes`() {
        fun job(state: String, pages: Int, age: Long?) = PrinterJobInfo(1, "x", state, null, age, pages, null)
        assertTrue(job("processing", 0, 600).isStuck)
        assertFalse(job("processing", 0, 599).isStuck)
        assertFalse(job("processing", 1, 100_000).isStuck)
        assertFalse(job("pending", 0, 100_000).isStuck)
        assertFalse(job("processing", 0, null).isStuck)
    }
}
