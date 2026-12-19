package com.dadprinter.core.ipp

import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.PrintDocumentFormat
import com.dadprinter.core.model.PrintOptions
import com.dadprinter.core.model.PrintOutcomeUnknownException
import com.dadprinter.core.model.PrinterBusyException
import com.sun.net.httpserver.HttpServer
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
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Replays what a Pixel on a VPN met with an HP ENVY 5000 (Dec 2026): the printer received a 2-page Print-Job
 * and printed it, but answered after the phone had stopped waiting. The phone then sent the document again,
 * the printer refused the copy as busy, and the app showed "Imprimante occupée" over a successful print.
 */
class PrintJobRecoveryMockServerTest {

    private enum class PrintBehavior {
        /** Creates the job, reads the document, answers late (the HP over a VPN) */
        ANSWER_LATE,
        /** Reads the document, then fails without creating any job */
        HTTP_ERROR,
        /** Creates the job as soon as the request starts, then waits for a document that never fully arrives */
        CREATE_THEN_READ
    }

    private class MockJob(val id: Int, val name: String, @Volatile var state: Int, val createdUpTime: Int)

    private lateinit var server: HttpServer
    private var port = 0
    private val bootNs = System.nanoTime()
    private fun upTime() = 5_000 + ((System.nanoTime() - bootNs) / 1_000_000_000L).toInt()

    @Volatile private var behavior = PrintBehavior.ANSWER_LATE
    private val printJobRequests = AtomicInteger()
    private val cancelRequests = CopyOnWriteArrayList<Pair<Int, String?>>()
    private val jobCreated = CountDownLatch(1)
    private val jobs = CopyOnWriteArrayList(
        // Same document printed an hour ago: must never be taken for the job just sent
        listOf(MockJob(id = 7, name = "Facture.pdf", state = 9, createdUpTime = 5_000 - 3_600))
    )

    @BeforeEach
    fun start() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        // Status and job queries must be answered while a Print-Job is still in progress
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/ipp/print") { exchange ->
            val req = IppRequest().apply { read(exchange.requestBody) }
            val reqId = req.requestId ?: 1
            val response = when (req.operation) {
                IppOperation.PrintJob -> {
                    printJobRequests.incrementAndGet()
                    val name = req.operationGroup["job-name"]?.values?.firstOrNull()?.toString().orEmpty()
                    if (jobs.any { it.state == 5 }) {
                        // Like the HP: one job at a time, the copy is refused while the first one prints
                        runCatching { req.documentInputStream?.readAllBytes() }
                        IppResponse(IppStatus.ServerErrorBusy, requestId = reqId)
                    } else when (behavior) {
                        PrintBehavior.ANSWER_LATE -> {
                            val job = MockJob(8, name, state = 5, createdUpTime = upTime()).also { jobs += it }
                            req.documentInputStream?.readAllBytes()
                            Thread.sleep(1_500L)
                            IppResponse(IppStatus.SuccessfulOk, requestId = reqId).apply {
                                createAttributesGroup(IppTag.Job).apply { attribute("job-id", IppTag.Integer, job.id) }
                            }
                        }
                        PrintBehavior.HTTP_ERROR -> {
                            req.documentInputStream?.readAllBytes()
                            exchange.sendResponseHeaders(500, -1)
                            exchange.close()
                            return@createContext
                        }
                        PrintBehavior.CREATE_THEN_READ -> {
                            jobs += MockJob(8, name, state = 5, createdUpTime = upTime())
                            jobCreated.countDown()
                            runCatching { req.documentInputStream?.readAllBytes() }
                            IppResponse(IppStatus.SuccessfulOk, requestId = reqId)
                        }
                    }
                }
                IppOperation.GetJobs -> IppResponse(IppStatus.SuccessfulOk, requestId = reqId).apply {
                    val which = req.operationGroup["which-jobs"]?.values?.firstOrNull()?.toString()
                    jobs.filter { if (which == "completed") it.state >= 7 else it.state < 7 }.forEach { job ->
                        createAttributesGroup(IppTag.Job).apply {
                            attribute("job-id", IppTag.Integer, job.id)
                            attribute("job-name", IppTag.NameWithoutLanguage, job.name)
                            attribute("job-state", IppTag.Enum, job.state)
                            attribute("job-originating-user-name", IppTag.NameWithoutLanguage, "DadPrinter")
                            attribute("time-at-creation", IppTag.Integer, job.createdUpTime)
                            attribute("job-printer-up-time", IppTag.Integer, upTime())
                            attribute("job-impressions-completed", IppTag.Integer, 0)
                        }
                    }
                }
                IppOperation.CancelJob -> {
                    val jobId = req.operationGroup["job-id"]?.values?.firstOrNull() as Int
                    cancelRequests += jobId to req.operationGroup["requesting-user-name"]?.values?.firstOrNull()?.toString()
                    jobs.firstOrNull { it.id == jobId }?.state = 7
                    IppResponse(IppStatus.SuccessfulOk, requestId = reqId)
                }
                else -> IppResponse(IppStatus.ServerErrorOperationNotSupported, requestId = reqId)
            }
            val bytes = ByteArrayOutputStream().also { response.write(it) }.toByteArray()
            runCatching {
                exchange.responseHeaders.add("Content-Type", "application/ipp")
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        server.start()
    }

    @AfterEach
    fun stop() = server.stop(0)

    private val uri get() = "ipp://127.0.0.1:$port/ipp/print"
    private val options = PrintOptions(colorMode = ColorMode.MONOCHROME, jobName = "Facture.pdf")

    // The phone gives up waiting for the answer after 0.7 s; the printer answers after 1.5 s
    private val client = IppPrinterClient(timeoutMs = 5_000L, printTimeoutMs = 700L)

    private fun submit(openDocument: () -> InputStream = { ByteArrayInputStream(ByteArray(300_000)) }) =
        client.submitJob(uri, openDocument, PrintDocumentFormat.PWG_RASTER, options, retryDelayMs = 10L)

    @Test
    fun `a printer that answers in time gets the document once, without any job lookup`() {
        val patient = IppPrinterClient(timeoutMs = 5_000L, printTimeoutMs = 5_000L)
        val result = patient.submitJob(
            uri, { ByteArrayInputStream(ByteArray(300_000)) }, PrintDocumentFormat.PWG_RASTER, options, retryDelayMs = 10L
        )
        assertEquals(8, result.jobId)
        assertFalse(result.confirmedByJobList)
        assertEquals(1, printJobRequests.get())
    }

    @Test
    fun `a late answer is confirmed through the job list, and the document is never sent twice`() {
        val result = submit()

        assertEquals(1, printJobRequests.get(), "the document must be sent once")
        assertEquals(8, result.jobId)
        assertEquals("processing", result.state)
        assertTrue(result.confirmedByJobList)
        assertTrue(cancelRequests.isEmpty())

        // What the old automatic resend got while the first copy was printing
        assertThrows(PrinterBusyException::class.java) {
            client.printStream(uri, ByteArrayInputStream(ByteArray(10)), PrintDocumentFormat.PWG_RASTER, options)
        }
    }

    @Test
    fun `when the printer neither answers nor lists the job, the user is asked to check instead of a resend`() {
        behavior = PrintBehavior.HTTP_ERROR
        // The hour-old "Facture.pdf" (job 7, completed) must not be taken for this one, or this would "succeed"
        assertThrows(PrintOutcomeUnknownException::class.java) { submit() }
        assertEquals(1, printJobRequests.get())
    }

    @Test
    fun `an upload cut halfway cancels the half-received job so it cannot block the printer`() {
        behavior = PrintBehavior.CREATE_THEN_READ
        val cutConnection = object : InputStream() {
            private var served = 0
            // The IPP library refuses a document stream that reports nothing available
            override fun available(): Int = maxOf(1, 256_000 - served)
            override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 0xFF }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (served >= 256_000) {
                    jobCreated.await(5, TimeUnit.SECONDS)
                    throw IOException("Wi-Fi perdu")
                }
                val n = minOf(len, 256_000 - served)
                b.fill(0, off, off + n)
                served += n
                return n
            }
        }

        val error = assertThrows(Exception::class.java) { submit { cutConnection } }

        assertFalse(error is PrintOutcomeUnknownException || error is PrinterBusyException, error.toString())
        assertEquals(1, printJobRequests.get(), "no resend after a partial upload")
        assertEquals(listOf(8 to "DadPrinter"), cancelRequests.toList())
    }

    @Test
    fun `a printer that cannot be reached at all is tried twice, and never once the user cancelled`() {
        val closedPort = ServerSocket(0).use { it.localPort }
        val unreachable = "ipp://127.0.0.1:$closedPort/ipp/print"
        val opened = AtomicInteger()
        val open = { opened.incrementAndGet(); ByteArrayInputStream(ByteArray(10)) as InputStream }

        assertThrows(Exception::class.java) {
            client.submitJob(unreachable, open, PrintDocumentFormat.PWG_RASTER, options, retryDelayMs = 10L)
        }
        assertEquals(2, opened.get(), "nothing reached the printer: one retry is safe")

        opened.set(0)
        assertThrows(Exception::class.java) {
            client.submitJob(unreachable, open, PrintDocumentFormat.PWG_RASTER, options, mayRetry = { false }, retryDelayMs = 10L)
        }
        assertEquals(1, opened.get())
    }
}
