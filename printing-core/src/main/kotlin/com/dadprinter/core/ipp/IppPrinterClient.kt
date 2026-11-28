package com.dadprinter.core.ipp

import com.dadprinter.core.model.BackSideTransform
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.DuplexMode
import com.dadprinter.core.model.PaperSize
import com.dadprinter.core.model.PrintDocumentFormat
import com.dadprinter.core.model.PrintJobResult
import com.dadprinter.core.model.PrintOptions
import com.dadprinter.core.model.PrinterBusyException
import com.dadprinter.core.model.PrinterCapabilities
import com.dadprinter.core.model.PrinterHealth
import com.dadprinter.core.model.PrinterJobInfo
import com.dadprinter.core.model.PrinterStatusReport
import com.dadprinter.core.model.UnblockOutcome
import de.gmuth.ipp.client.IppClient
import de.gmuth.ipp.client.IppConfig
import de.gmuth.ipp.client.IppOperationException
import de.gmuth.ipp.core.IppAttribute
import de.gmuth.ipp.core.IppAttributesGroup
import de.gmuth.ipp.core.IppDateTime
import de.gmuth.ipp.core.IppOperation
import de.gmuth.ipp.core.IppRequest
import de.gmuth.ipp.core.IppResolution
import de.gmuth.ipp.core.IppStatus
import de.gmuth.ipp.core.IppTag
import java.io.InputStream
import java.net.URI
import java.time.Duration

/**
 * High-level IPP / IPPS printer client built on `de.gmuth:ipp-client`.
 * Supports HP ENVY/DeskJet/OfficeJet/LaserJet, Canon, Epson, Brother, and any Mopria/AirPrint printer.
 */
class IppPrinterClient(
    private val fingerprintStore: CertificateFingerprintStore = InMemoryFingerprintStore(),
    private val timeoutMs: Long = 15_000L
) {

    fun getCapabilities(printerUri: String): PrinterCapabilities {
        val uri = URI.create(printerUri)
        val client = buildClient(uri)
        val request = IppRequest(
            operation = IppOperation.GetPrinterAttributes,
            printerUri = uri,
            requestedAttributes = listOf(
                "printer-name",
                "printer-uuid",
                "printer-make-and-model",
                "printer-state",
                "printer-state-reasons",
                "printer-is-accepting-jobs",
                "document-format-supported",
                "color-supported",
                "print-color-mode-supported",
                "sides-supported",
                "printer-resolution-supported",
                "pwg-raster-document-resolution-supported",
                "media-default",
                "media-supported",
                "pwg-raster-document-sheet-back",
                "pwg-raster-document-type-supported",
                "pclm-raster-back-side",
                "pclm-strip-height-preferred",
                "urf-supported"
            )
        )
        val response = client.exchange(request)
        if (!response.isSuccessful()) {
            throw IllegalStateException("Erreur IPP Get-Printer-Attributes : ${response.status}")
        }
        val group = response.printerGroup
        return parseCapabilities(printerUri, group)
    }

    fun getStatus(printerUri: String): PrinterStatusReport {
        val report = try {
            val caps = getCapabilities(printerUri)
            PrinterStatusTranslator.translate(
                rawState = caps.rawState,
                rawReasons = caps.rawStateReasons,
                acceptingJobs = caps.acceptingJobs
            )
        } catch (e: Exception) {
            return PrinterStatusTranslator.offlineReport(e.message)
        }
        // "Busy" for a long time while the printer looks idle: a dead job may be blocking it
        if (report.health != PrinterHealth.BUSY) return report
        val stuck = runCatching { getActiveJobs(printerUri).filter { it.isStuck } }.getOrDefault(emptyList())
        return if (stuck.isEmpty()) report else PrinterStatusTranslator.stuckJobsReport(report, stuck)
    }

    /** Jobs still in the printer's queue (pending, processing…), oldest first. */
    fun getActiveJobs(printerUri: String): List<PrinterJobInfo> {
        val uri = URI.create(printerUri)
        val request = IppRequest(
            operation = IppOperation.GetJobs,
            printerUri = uri,
            requestedAttributes = listOf(
                "job-id",
                "job-name",
                "job-state",
                "job-originating-user-name",
                "time-at-creation",
                "job-printer-up-time",
                "date-time-at-creation",
                "job-impressions-completed"
            )
        ).apply {
            operationGroup.attribute("requesting-user-name", IppTag.NameWithoutLanguage, "DadPrinter")
            operationGroup.attribute("which-jobs", IppTag.Keyword, "not-completed")
        }
        val response = buildClient(uri).exchange(request)
        return response.getAttributesGroups(IppTag.Job)
            .mapNotNull { parseJob(it) }
            .sortedBy { it.id }
    }

    /**
     * Removes dead jobs from the printer's queue, then waits a little for the printer to accept documents
     * again: Cancel-Job first, then Cancel-My-Jobs restricted to the same job ids if the printer ignored it.
     * Never throws; [UnblockOutcome.steps] keeps the printer's answers for the logs.
     */
    fun cancelStuckJobs(printerUri: String, jobs: List<PrinterJobInfo>, waitMs: Long = 10_000L): UnblockOutcome {
        val uri = URI.create(printerUri)
        val steps = mutableListOf<String>()
        // Home printers have no accounts: cancel in the name of the phone that sent the job
        fun ownerOf(job: PrinterJobInfo) = job.originatingUserName?.takeIf { it.isNotBlank() } ?: "DadPrinter"
        fun send(label: String, operation: IppOperation, userName: String, extra: IppRequest.() -> Unit) {
            val answer = runCatching {
                val request = IppRequest(operation = operation, printerUri = uri).apply {
                    operationGroup.attribute("requesting-user-name", IppTag.NameWithoutLanguage, userName)
                    extra()
                }
                buildClient(uri).exchange(request).status.toString()
            }.getOrElse { it.message ?: it.javaClass.simpleName }
            steps += "$label as '$userName': $answer"
        }
        fun waitFree(ms: Long): Boolean {
            val deadline = System.currentTimeMillis() + ms
            while (true) {
                val remaining = runCatching {
                    val caps = getCapabilities(printerUri)
                    val left = getActiveJobs(printerUri).filter { j -> jobs.any { it.id == j.id } }
                    if (caps.acceptingJobs && left.isEmpty()) null else "${caps.rawState}, accepting=${caps.acceptingJobs}, " +
                        "jobs ${left.map { "${it.id}:${it.state}" }}"
                }.getOrElse { "status unavailable: ${it.message}" }
                if (remaining == null) {
                    steps += "printer free"
                    return true
                }
                if (System.currentTimeMillis() >= deadline) {
                    steps += "still blocked: $remaining"
                    return false
                }
                Thread.sleep(1_000L)
            }
        }

        for (job in jobs) {
            send("Cancel-Job ${job.id}", IppOperation.CancelJob, ownerOf(job)) {
                operationGroup.attribute("job-id", IppTag.Integer, job.id)
            }
        }
        if (waitFree(waitMs / 2)) return UnblockOutcome(true, steps)

        for ((owner, owned) in jobs.groupBy { ownerOf(it) }) {
            send("Cancel-My-Jobs ${owned.map { it.id }}", IppOperation.CancelMyJobs, owner) {
                operationGroup.attribute("job-ids", IppTag.Integer, owned.map { it.id })
            }
        }
        return UnblockOutcome(waitFree(waitMs - waitMs / 2), steps)
    }

    /**
     * Validates a print job against the printer using RFC 8011 Validate-Job (prints NOTHING).
     */
    fun validateJob(
        printerUri: String,
        format: PrintDocumentFormat,
        options: PrintOptions
    ): Boolean {
        val uri = URI.create(printerUri)
        val client = buildClient(uri)
        val request = IppRequest(
            operation = IppOperation.ValidateJob,
            printerUri = uri
        ).apply {
            operationGroup.attribute("requesting-user-name", IppTag.NameWithoutLanguage, "DadPrinter")
            operationGroup.attribute("job-name", IppTag.NameWithoutLanguage, options.jobName.take(120))
            operationGroup.attribute("document-format", IppTag.MimeMediaType, format.mimeType)
            createAttributesGroup(IppTag.Job).apply {
                attribute("copies", IppTag.Integer, options.copies.coerceIn(1, 99))
                attribute("media", IppTag.Keyword, options.mediaSize)
                attribute("sides", IppTag.Keyword, options.duplexMode.ippValue)
                attribute("print-color-mode", IppTag.Keyword, options.colorMode.ippValue)
            }
        }
        val response = client.exchange(request)
        return response.isSuccessful()
    }

    fun printStream(
        printerUri: String,
        documentStream: InputStream,
        format: PrintDocumentFormat,
        options: PrintOptions,
        capabilities: PrinterCapabilities? = null
    ): PrintJobResult {
        val uri = URI.create(printerUri)
        val client = buildClient(uri)
        val request = IppRequest(
            operation = IppOperation.PrintJob,
            printerUri = uri
        ).apply {
            operationGroup.attribute("requesting-user-name", IppTag.NameWithoutLanguage, "DadPrinter")
            operationGroup.attribute("job-name", IppTag.NameWithoutLanguage, options.jobName.take(120))
            operationGroup.attribute("document-format", IppTag.MimeMediaType, format.mimeType)
            createAttributesGroup(IppTag.Job).apply {
                attribute("copies", IppTag.Integer, options.copies.coerceIn(1, 99))
                attribute("media", IppTag.Keyword, options.mediaSize)
                attribute("sides", IppTag.Keyword, options.duplexMode.ippValue)
                val supportsColorModeAttr = capabilities == null || capabilities.supportedColorModes.isNotEmpty()
                if (supportsColorModeAttr) {
                    attribute("print-color-mode", IppTag.Keyword, options.colorMode.ippValue)
                }
            }
            documentInputStream = documentStream
        }

        val response = try {
            client.exchange(request)
        } catch (e: IppOperationException) {
            if (e.statusIs(IppStatus.ServerErrorNotAcceptingJobs) || e.statusIs(IppStatus.ServerErrorBusy)) {
                throw PrinterBusyException(e)
            }
            throw e
        }
        if (!response.isSuccessful()) {
            throw IllegalStateException("L'imprimante a refusé le travail : ${response.status}")
        }
        val jobGroup = response.jobGroup
        val jobId = jobGroup.getIntValue("job-id") ?: 0
        val jobUri = jobGroup.getFirstString("job-uri")
        val jobState = jobGroup.getFirstString("job-state") ?: "processing"
        return PrintJobResult(
            jobId = jobId,
            jobUri = jobUri,
            state = jobState,
            statusMessageFr = "Document envoyé à l'imprimante !",
            selectedFormat = format
        )
    }

    private fun buildConfig(uri: URI): IppConfig {
        val hostKey = "${uri.host}:${if (uri.port > 0) uri.port else 631}"
        return IppConfig(
            userName = "DadPrinter",
            timeout = Duration.ofMillis(timeoutMs),
            sslContext = if (uri.scheme.equals("ipps", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)) {
                TofuSslContext.create(hostKey, fingerprintStore)
            } else {
                null
            },
            verifySSLHostname = false
        )
    }

    private fun buildClient(uri: URI): IppClient = IppClient(buildConfig(uri))

    private fun parseCapabilities(printerUri: String, group: IppAttributesGroup): PrinterCapabilities {
        val name = group.getFirstString("printer-name") ?: URI.create(printerUri).host ?: "Imprimante"
        val makeAndModel = group.getFirstString("printer-make-and-model") ?: name
        val formats = group.getStringValues("document-format-supported")
        val colorSupported = group.getBooleanValue("color-supported") ?: true
        val colorModes = group.getStringValues("print-color-mode-supported")
        val sides = group.getStringValues("sides-supported")
        val resolutions = extractResolutionsDpi(group)
        val defaultMedia = group.getFirstString("media-default") ?: PaperSize.A4.pwgMediaName
        val supportedMedia = group.getStringValues("media-supported")
        val pwgSheetBack = BackSideTransform.fromIppKeyword(group.getFirstString("pwg-raster-document-sheet-back"))
        val pwgColorTypes = group.getStringValues("pwg-raster-document-type-supported")
        val pclmSheetBack = BackSideTransform.fromIppKeyword(group.getFirstString("pclm-raster-back-side"))
        val pclmStripHeight = group.getIntValue("pclm-strip-height-preferred") ?: 32
        val urfTokens = group.getStringValues("urf-supported")
        val acceptingJobs = group.getBooleanValue("printer-is-accepting-jobs") ?: true
        val rawState = parsePrinterState(group)
        val rawReasons = group.getStringValues("printer-state-reasons")

        return PrinterCapabilities(
            printerUri = printerUri,
            printerName = name,
            makeAndModel = makeAndModel,
            supportedFormats = formats,
            colorSupported = colorSupported,
            supportedColorModes = colorModes,
            supportedSides = sides,
            supportedResolutionsDpi = resolutions,
            defaultMedia = defaultMedia,
            supportedMedia = supportedMedia,
            pwgSheetBack = pwgSheetBack,
            pwgColorTypes = pwgColorTypes,
            pclmSheetBack = pclmSheetBack,
            pclmStripHeight = pclmStripHeight,
            urfTokens = urfTokens,
            acceptingJobs = acceptingJobs,
            rawState = rawState,
            rawStateReasons = rawReasons,
            uuid = group.getFirstString("printer-uuid")
        )
    }

    private fun extractResolutionsDpi(group: IppAttributesGroup): List<Int> {
        val dpis = linkedSetOf<Int>()
        for (attrName in listOf("pwg-raster-document-resolution-supported", "printer-resolution-supported")) {
            val attr: IppAttribute<*>? = group[attrName]
            attr?.values?.forEach { v ->
                when (v) {
                    is IppResolution -> {
                        val dpi = if (v.unit == 3) v.x else (v.x * 2.54).toInt() // RFC 8010: 3=DPI, 4=DPCM
                        if (dpi in 150..2400) dpis.add(dpi)
                    }
                    else -> {
                        val match = Regex("(\\d+)\\s*dpi", RegexOption.IGNORE_CASE).find(v.toString())
                        match?.groupValues?.get(1)?.toIntOrNull()?.let { dpis.add(it) }
                    }
                }
            }
        }
        return dpis.sorted()
    }

    private fun parseJob(group: IppAttributesGroup): PrinterJobInfo? {
        val id = group.getIntValue("job-id") ?: return null
        val createdUpTime = group.getIntValue("time-at-creation")
        val printerUpTime = group.getIntValue("job-printer-up-time")
        val createdAt = (group["date-time-at-creation"]?.values?.firstOrNull() as? IppDateTime)
            ?.let { runCatching { it.toZonedDateTime().toInstant().toEpochMilli() }.getOrNull() }
        // Prefer the printer's own uptime clock (immune to a wrong clock on the phone or the printer)
        val ageSeconds = when {
            createdUpTime != null && printerUpTime != null && printerUpTime >= createdUpTime ->
                (printerUpTime - createdUpTime).toLong()
            createdAt != null -> ((System.currentTimeMillis() - createdAt) / 1000L).coerceAtLeast(0L)
            else -> null
        }
        return PrinterJobInfo(
            id = id,
            name = group.getFirstString("job-name").orEmpty(),
            state = parseJobState(group["job-state"]?.values?.firstOrNull()),
            originatingUserName = group.getFirstString("job-originating-user-name"),
            ageSeconds = ageSeconds,
            impressionsCompleted = group.getIntValue("job-impressions-completed") ?: 0,
            createdAtEpochMs = createdAt
        )
    }

    private fun parseJobState(value: Any?): String = when (value) {
        3, "3" -> "pending"
        4, "4" -> "pending-held"
        5, "5" -> "processing"
        6, "6" -> "processing-stopped"
        7, "7" -> "canceled"
        8, "8" -> "aborted"
        9, "9" -> "completed"
        null -> "unknown"
        else -> value.toString().lowercase()
    }

    private fun parsePrinterState(group: IppAttributesGroup): String {
        val value = group["printer-state"]?.values?.firstOrNull() ?: return "idle"
        return when (value) {
            3, "3" -> "idle"
            4, "4" -> "processing"
            5, "5" -> "stopped"
            else -> value.toString().lowercase()
        }
    }

    private fun IppAttributesGroup.getFirstString(name: String): String? =
        this[name]?.values?.firstOrNull()?.toString()

    private fun IppAttributesGroup.getStringValues(name: String): List<String> =
        this[name]?.values?.map { it.toString() } ?: emptyList()

    private fun IppAttributesGroup.getBooleanValue(name: String): Boolean? =
        this[name]?.values?.firstOrNull() as? Boolean

    private fun IppAttributesGroup.getIntValue(name: String): Int? =
        this[name]?.values?.firstOrNull() as? Int
}
