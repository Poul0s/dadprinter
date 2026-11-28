package com.dadprinter.core.ipp

import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.DuplexMode
import com.dadprinter.core.model.PrintDocumentFormat
import com.dadprinter.core.model.PrintOptions
import com.dadprinter.core.raster.PwgRasterEncoder
import com.dadprinter.core.raster.RasterPage
import com.sun.net.httpserver.HttpServer
import de.gmuth.ipp.core.IppOperation
import de.gmuth.ipp.core.IppRequest
import de.gmuth.ipp.core.IppResponse
import de.gmuth.ipp.core.IppStatus
import de.gmuth.ipp.core.IppTag
import org.junit.jupiter.api.AfterEach
import com.dadprinter.core.model.PrinterIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.URI

/**
 * End-to-end IPP binary wire test using an embedded local Mock IPP Printer Server.
 */
class IppPrinterClientMockServerTest {

    private lateinit var server: HttpServer
    private var lastReceivedDocumentBytes: ByteArray = ByteArray(0)
    private var lastOperation: IppOperation? = null
    private var port: Int = 0

    @BeforeEach
    fun startMockIppServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port

        server.createContext("/ipp/print") { exchange ->
            val rawRequest = exchange.requestBody.readAllBytes()
            val req = IppRequest().apply {
                read(ByteArrayInputStream(rawRequest))
            }
            lastOperation = req.operation

            val reqId = req.requestId ?: 1
            val response = when (req.operation) {
                IppOperation.GetPrinterAttributes -> {
                    IppResponse(IppStatus.SuccessfulOk, requestId = reqId).apply {
                        createAttributesGroup(IppTag.Printer).apply {
                            attribute("printer-name", IppTag.NameWithoutLanguage, "MockHP5000")
                            attribute("printer-make-and-model", IppTag.TextWithoutLanguage, "HP ENVY 5000 Mock")
                            attribute("printer-uuid", IppTag.Uri, URI.create("urn:uuid:3C2AF5E2-1B7D-4E0B-9C1A-ACA4971D2E33"))
                            attribute("printer-state", IppTag.Enum, 3) // idle
                            attribute("printer-state-reasons", IppTag.Keyword, "spool-area-full-report")
                            attribute("printer-is-accepting-jobs", IppTag.Boolean, true)
                            attribute(
                                "document-format-supported",
                                IppTag.MimeMediaType,
                                listOf("image/pwg-raster", "image/urf", "application/PCLm")
                            )
                            attribute("color-supported", IppTag.Boolean, true)
                            attribute("print-color-mode-supported", IppTag.Keyword, listOf("monochrome", "color"))
                            attribute("sides-supported", IppTag.Keyword, listOf("one-sided", "two-sided-long-edge"))
                            attribute("media-default", IppTag.Keyword, "iso_a4_210x297mm")
                            attribute("pwg-raster-document-sheet-back", IppTag.Keyword, "rotated")
                        }
                    }
                }
                IppOperation.ValidateJob -> {
                    IppResponse(IppStatus.SuccessfulOk, requestId = reqId)
                }
                IppOperation.PrintJob -> {
                    lastReceivedDocumentBytes = req.documentInputStream?.readAllBytes() ?: ByteArray(0)
                    IppResponse(IppStatus.SuccessfulOk, requestId = reqId).apply {
                        createAttributesGroup(IppTag.Job).apply {
                            attribute("job-id", IppTag.Integer, 42)
                            attribute("job-uri", IppTag.Uri, URI.create("ipp://127.0.0.1:$port/ipp/jobs/42"))
                            attribute("job-state", IppTag.Enum, 5) // processing
                        }
                    }
                }
                else -> IppResponse(IppStatus.ServerErrorOperationNotSupported, requestId = reqId)
            }

            val respBytes = ByteArrayOutputStream().also { response.write(it) }.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/ipp")
            exchange.sendResponseHeaders(200, respBytes.size.toLong())
            exchange.responseBody.use { it.write(respBytes) }
        }
        server.start()
    }

    @AfterEach
    fun stopMockIppServer() {
        server.stop(0)
    }

    @Test
    fun `fetches capabilities, validates job, and prints PWG Raster over real IPP wire`() {
        val uri = "ipp://127.0.0.1:$port/ipp/print"
        val client = IppPrinterClient(timeoutMs = 5_000L)

        // 1. Get-Printer-Attributes
        val caps = client.getCapabilities(uri)
        assertEquals("HP ENVY 5000 Mock", caps.makeAndModel)
        // Stable identity used to find the printer again after a DHCP address change
        assertEquals("3c2af5e2-1b7d-4e0b-9c1a-aca4971d2e33", PrinterIdentity.normalizeUuid(caps.uuid))
        assertTrue(caps.supportedFormats.contains("image/pwg-raster"))
        assertTrue(caps.supportsDuplex)

        // 2. Validate-Job
        val options = PrintOptions(
            colorMode = ColorMode.MONOCHROME,
            copies = 1,
            duplexMode = DuplexMode.ONE_SIDED,
            jobName = "Test Facture"
        )
        assertTrue(client.validateJob(uri, PrintDocumentFormat.PWG_RASTER, options))
        assertEquals(IppOperation.ValidateJob, lastOperation)

        // 3. Encode PWG Raster and Print-Job
        val page = RasterPage(16, 16, 300, ColorMode.MONOCHROME, ByteArray(16 * 16) { 0xEE.toByte() })
        val pwgBytes = ByteArrayOutputStream().also { PwgRasterEncoder.encode(listOf(page), it) }.toByteArray()
        val result = client.printStream(
            printerUri = uri,
            documentStream = ByteArrayInputStream(pwgBytes),
            format = PrintDocumentFormat.PWG_RASTER,
            options = options,
            capabilities = caps
        )

        assertEquals(42, result.jobId)
        assertEquals(IppOperation.PrintJob, lastOperation)
        assertEquals("RaS2", String(lastReceivedDocumentBytes, 0, 4, Charsets.US_ASCII))
        assertEquals(pwgBytes.size, lastReceivedDocumentBytes.size)
    }
}
