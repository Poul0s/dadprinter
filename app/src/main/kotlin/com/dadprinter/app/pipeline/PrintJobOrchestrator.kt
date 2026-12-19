package com.dadprinter.app.pipeline

import android.content.Context
import android.util.Log
import com.dadprinter.app.data.PrintHistoryEntry
import com.dadprinter.app.data.PrinterPreferencesRepository
import com.dadprinter.app.data.SavedPrinter
import com.dadprinter.app.discovery.PrinterRelocator
import com.dadprinter.app.render.DocumentRenderEngine
import com.dadprinter.app.render.PreparedPrintDocument
import com.dadprinter.core.detector.DetectedDocumentType
import com.dadprinter.core.ipp.FormatNegotiator
import com.dadprinter.core.ipp.IppPrinterClient
import com.dadprinter.core.model.BackSideTransform
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.DuplexMode
import com.dadprinter.core.model.PaperSize
import com.dadprinter.core.model.PrintDocumentFormat
import com.dadprinter.core.model.PrintJobResult
import com.dadprinter.core.model.PrintOptions
import com.dadprinter.core.model.PrintOutcomeUnknownException
import com.dadprinter.core.model.PrinterBusyException
import com.dadprinter.core.model.PrinterCapabilities
import com.dadprinter.core.raster.PclmEncoder
import com.dadprinter.core.raster.PwgRasterEncoder
import com.dadprinter.core.raster.UrfEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.UUID

sealed interface PrintProgress {
    data object Connecting : PrintProgress
    /** The printer did not answer at its saved address: looking for it on the Wi-Fi (new IP?) */
    data object SearchingPrinter : PrintProgress
    /** The printer is finishing another document: wait for it instead of failing */
    data object WaitingForPrinter : PrintProgress
    /** A dead job (sent long ago, never printed) blocks the printer: removing it */
    data object UnblockingPrinter : PrintProgress
    data class PreparingPages(val currentPage: Int, val totalPages: Int) : PrintProgress
    data object SendingToPrinter : PrintProgress
    data class Success(val result: PrintJobResult, val messageFr: String) : PrintProgress
    data class Failure(val headlineFr: String, val detailFr: String) : PrintProgress
}

/**
 * Unified print job orchestrator used by all entry points:
 * - Main App (Home / Test Page)
 * - Direct Share & Activity Alias (SharePrintActivity)
 * - Native Android PrintService (DadPrinterPrintService)
 */
class PrintJobOrchestrator(
    private val context: Context,
    private val ippClient: IppPrinterClient,
    private val renderEngine: DocumentRenderEngine,
    private val preferencesRepository: PrinterPreferencesRepository,
    private val printerRelocator: PrinterRelocator
) {

    private val spoolDir: File
        get() = File(context.cacheDir, "print_spool").apply { mkdirs() }

    suspend fun printPreparedDocument(
        printer: SavedPrinter,
        prepared: PreparedPrintDocument,
        options: PrintOptions,
        onProgress: (PrintProgress) -> Unit = {}
    ): PrintProgress {
        // An upload cut by the phone going to sleep can leave the printer waiting forever for the rest of the
        // document, refusing everything else until it is switched off: keep CPU and Wi-Fi awake meanwhile.
        val keepAwake = PrintKeepAwake.acquire(context)
        try {
            return printWhileAwake(printer, prepared, options, onProgress)
        } finally {
            keepAwake.release()
        }
    }

    private suspend fun printWhileAwake(
        printer: SavedPrinter,
        prepared: PreparedPrintDocument,
        options: PrintOptions,
        onProgress: (PrintProgress) -> Unit
    ): PrintProgress = withContext(Dispatchers.IO) {
        // Rendering/encoding/upload are blocking calls: check this job between pages and during the
        // upload so that "Annuler" really stops the print instead of silently sending every page.
        val job = coroutineContext.job
        val checkCancelled = { if (!job.isActive) throw CancellationException("Impression annulée") }
        val onProgress: (PrintProgress) -> Unit = { progress -> if (job.isActive) onProgress(progress) }

        onProgress(PrintProgress.Connecting)

        // 1. Fetch fresh capabilities. If the saved printer does not answer, the box may have given it a
        //    new IP address: look for it on the Wi-Fi (by printer-uuid) and continue at its new address.
        val isSavedPrinter = preferencesRepository.getCurrentPreferences().savedPrinter?.uri == printer.uri
        var target = printer
        val capabilities = runCatching { ippClient.getCapabilities(printer.uri) }.recoverCatching { error ->
            if (!isSavedPrinter) throw error
            checkCancelled()
            onProgress(PrintProgress.SearchingPrinter)
            val moved = printerRelocator.relocate(printer) ?: throw error
            checkCancelled()
            onProgress(PrintProgress.Connecting)
            ippClient.getCapabilities(moved.uri).also { target = moved }
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            val failure = PrintProgress.Failure(
                headlineFr = "Imprimante introuvable",
                // Technical details go to logcat, never in front of the user
                detailFr = "Vérifiez que « ${printer.displayName} » est allumée et connectée au même Wi-Fi que le téléphone."
                    .also { Log.w(TAG, "Printer unreachable: ${printer.uri}", error) }
            )
            recordHistory(prepared, options, success = false, messageFr = failure.headlineFr)
            onProgress(failure)
            return@withContext failure
        }
        checkCancelled()
        if (isSavedPrinter && target.uuid == null) {
            runCatching { preferencesRepository.rememberPrinterUuid(target.uri, capabilities.uuid) }
        }

        // HP and others refuse new documents while busy ("processing" + not accepting jobs): wait for the
        // other document to finish, and remove a dead job that would otherwise block the printer forever.
        val busyWait = if (!capabilities.acceptingJobs && capabilities.rawState == "processing") {
            waitUntilPrinterFree(target.uri, onProgress, checkCancelled)
        } else {
            BusyWait()
        }

        // 2. Negotiate optimal format, DPI, color mode and duplex back-side transform
        val sourceIsNativePdf = prepared.detectedType == DetectedDocumentType.PDF && prepared.pdfFile != null
        val plan = FormatNegotiator.negotiate(
            capabilities = capabilities,
            options = options,
            sourceIsNativePdf = sourceIsNativePdf
        )
        val effectiveOptions = options.copy(
            colorMode = plan.effectiveColorMode,
            duplexMode = plan.effectiveDuplexMode,
            resolutionDpi = plan.resolutionDpi
        )

        // 3. Encode page-by-page to a temporary spool file (keeps memory footprint tiny on Redmi phones)
        val tempFilesToClean = mutableListOf<File>()
        try {
            val payloadFile: File = if (plan.sendRawPdf && prepared.pdfFile != null) {
                onProgress(PrintProgress.PreparingPages(prepared.pageCount, prepared.pageCount))
                prepared.pdfFile
            } else if (plan.format == PrintDocumentFormat.JPEG) {
                val jpgFile = File(spoolDir, "job_${UUID.randomUUID()}.jpg").also { tempFilesToClean.add(it) }
                onProgress(PrintProgress.PreparingPages(1, 1))
                renderEngine.renderPageToJpegFile(
                    prepared = prepared,
                    pageIndex = 0,
                    dpi = plan.resolutionDpi,
                    outputFile = jpgFile
                )
            } else {
                val spoolFile = File(spoolDir, "job_${UUID.randomUUID()}.bin").also { tempFilesToClean.add(it) }
                onProgress(PrintProgress.PreparingPages(0, prepared.pageCount))

                BufferedOutputStream(FileOutputStream(spoolFile), 64 * 1024).use { bos ->
                    val pageProvider: (Int) -> com.dadprinter.core.raster.RasterPage = { pageIdx ->
                        checkCancelled()
                        renderEngine.renderPageToRaster(
                            prepared = prepared,
                            pageIndex = pageIdx,
                            dpi = plan.resolutionDpi,
                            colorMode = plan.effectiveColorMode,
                            paperSize = PaperSize.A4
                        )
                    }
                    val progressCb: (Int, Int) -> Unit = { done, total ->
                        onProgress(PrintProgress.PreparingPages(done, total))
                    }

                    when (plan.format) {
                        PrintDocumentFormat.PWG_RASTER -> PwgRasterEncoder.encodeStreaming(
                            pageCount = prepared.pageCount,
                            pageProvider = pageProvider,
                            out = bos,
                            duplexMode = plan.effectiveDuplexMode,
                            backSideTransform = plan.backSideTransform,
                            paperSize = PaperSize.A4,
                            onPageEncoded = progressCb
                        )
                        PrintDocumentFormat.URF -> UrfEncoder.encodeStreaming(
                            pageCount = prepared.pageCount,
                            pageProvider = pageProvider,
                            out = bos,
                            duplexMode = plan.effectiveDuplexMode,
                            backSideTransform = plan.backSideTransform,
                            onPageEncoded = progressCb
                        )
                        PrintDocumentFormat.PCLM -> PclmEncoder.encodeStreaming(
                            pageCount = prepared.pageCount,
                            pageProvider = pageProvider,
                            out = bos,
                            duplexMode = plan.effectiveDuplexMode,
                            backSideTransform = plan.backSideTransform,
                            paperSize = PaperSize.A4,
                            stripHeight = plan.pclmStripHeight,
                            onPageEncoded = progressCb
                        )
                        PrintDocumentFormat.PDF -> {
                            // If a non-PDF was converted to pdfFile, send it directly
                            val srcPdf = prepared.pdfFile
                                ?: error("Aucun PDF généré pour l'envoi direct")
                            FileInputStream(srcPdf).use { it.copyTo(bos) }
                        }
                        PrintDocumentFormat.JPEG -> Unit
                    }
                }
                spoolFile
            }

            // 4. Send over IPP/IPPS, never twice (see IppPrinterClient.submitJob)
            checkCancelled()
            onProgress(PrintProgress.SendingToPrinter)
            val result = sendDocument(
                printerUri = target.uri,
                payloadFile = payloadFile,
                format = plan.format,
                options = effectiveOptions,
                capabilities = capabilities,
                job = job
            )

            val successMsg = "Envoyé en ${plan.effectiveColorMode.labelFr} (${prepared.pageCount} page${if (prepared.pageCount > 1) "s" else ""})" +
                if (busyWait.removedStuckJobs) ". Un ancien document qui bloquait l'imprimante a été retiré." else ""
            val success = PrintProgress.Success(result = result, messageFr = successMsg)
            recordHistory(prepared, effectiveOptions, success = true, messageFr = successMsg)
            onProgress(success)
            success
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                recordHistory(prepared, effectiveOptions, success = false, messageFr = "Impression annulée")
            }
            throw e
        } catch (e: OutOfMemoryError) {
            // Never crash the app: a huge page/resolution simply becomes a readable error
            val failure = PrintProgress.Failure(
                headlineFr = "Document trop lourd pour ce téléphone",
                detailFr = "La mémoire du téléphone est insuffisante pour préparer ce document. " +
                    "Essayez en Noir & Blanc ou avec moins de pages à la fois."
            )
            recordHistory(prepared, effectiveOptions, success = false, messageFr = failure.headlineFr)
            onProgress(failure)
            failure
        } catch (e: PrinterBusyException) {
            Log.w(TAG, "Printer refused the job: busy (stuck jobs found: ${busyWait.foundStuckJobs})", e)
            val failure = if (busyWait.foundStuckJobs) {
                PrintProgress.Failure(
                    headlineFr = "Imprimante bloquée",
                    detailFr = "Un ancien document reste coincé dans l'imprimante. Éteignez-la avec son bouton, " +
                        "attendez 10 secondes, rallumez-la puis réessayez."
                )
            } else {
                PrintProgress.Failure(
                    headlineFr = "Imprimante occupée",
                    detailFr = "Elle termine un autre document. Réessayez dans quelques minutes."
                )
            }
            recordHistory(prepared, effectiveOptions, success = false, messageFr = failure.headlineFr)
            onProgress(failure)
            failure
        } catch (e: PrintOutcomeUnknownException) {
            Log.w(TAG, "Document sent but neither acknowledged nor listed by the printer (${plan.format})", e)
            val failure = PrintProgress.Failure(
                headlineFr = "Impression à vérifier",
                detailFr = "Le document est parti mais l'imprimante n'a pas confirmé l'avoir reçu. " +
                    "Regardez s'il est sorti avant de réessayer, pour ne pas l'imprimer deux fois."
            )
            recordHistory(prepared, effectiveOptions, success = false, messageFr = failure.headlineFr)
            onProgress(failure)
            failure
        } catch (e: Exception) {
            Log.w(TAG, "Print job failed (${plan.format}, ${plan.resolutionDpi} dpi)", e)
            val failure = PrintProgress.Failure(
                headlineFr = "L'impression n'a pas pu aboutir",
                detailFr = "Vérifiez que l'imprimante est allumée, a du papier et est connectée au Wi-Fi, puis réessayez."
            )
            recordHistory(prepared, effectiveOptions, success = false, messageFr = failure.headlineFr)
            onProgress(failure)
            failure
        } finally {
            tempFilesToClean.forEach { runCatching { it.delete() } }
        }
    }

    private class BusyWait(val foundStuckJobs: Boolean = false, val removedStuckJobs: Boolean = false)

    /**
     * Waits (up to [BUSY_WAIT_MS]) until the printer accepts documents again. Jobs stuck for a long time
     * without printing anything are cancelled: they never finish on their own (see PrinterJobInfo.isStuck).
     * If the printer ignores the cancel there is no point waiting: the document is sent at once and the
     * printer's refusal turns into the "switch it off and on" advice.
     */
    private suspend fun waitUntilPrinterFree(
        printerUri: String,
        onProgress: (PrintProgress) -> Unit,
        checkCancelled: () -> Unit
    ): BusyWait {
        val deadline = System.currentTimeMillis() + BUSY_WAIT_MS
        while (true) {
            checkCancelled()
            val stuck = runCatching { ippClient.getActiveJobs(printerUri).filter { it.isStuck } }
                .onFailure { Log.w(TAG, "Get-Jobs failed", it) }
                .getOrDefault(emptyList())
            if (stuck.isNotEmpty()) {
                Log.w(TAG, "Cancelling stuck job(s) ${stuck.map { "${it.id} '${it.name}' ${it.ageSeconds}s" }}")
                onProgress(PrintProgress.UnblockingPrinter)
                val outcome = ippClient.cancelStuckJobs(printerUri, stuck)
                Log.w(TAG, "Unblock ${if (outcome.freed) "succeeded" else "FAILED"}: ${outcome.steps}")
                return BusyWait(foundStuckJobs = true, removedStuckJobs = outcome.freed)
            }
            onProgress(PrintProgress.WaitingForPrinter)
            if (System.currentTimeMillis() >= deadline) return BusyWait()
            delay(3_000L)
            checkCancelled()
            val caps = runCatching { ippClient.getCapabilities(printerUri) }.getOrNull() ?: return BusyWait()
            if (caps.acceptingJobs || caps.rawState != "processing") return BusyWait()
        }
    }

    private fun sendDocument(
        printerUri: String,
        payloadFile: File,
        format: PrintDocumentFormat,
        options: PrintOptions,
        capabilities: PrinterCapabilities,
        job: Job
    ): PrintJobResult = try {
        ippClient.submitJob(
            printerUri = printerUri,
            openDocument = { CancellableInputStream(BufferedInputStream(FileInputStream(payloadFile), 64 * 1024), job) },
            format = format,
            options = options,
            capabilities = capabilities,
            // An aborted upload is a cancellation, never a reason to resend the document
            mayRetry = { job.isActive }
        ).also {
            if (it.confirmedByJobList) Log.w(TAG, "No answer to Print-Job, but the printer lists job ${it.jobId} (${it.state})")
        }
    } catch (e: Exception) {
        if (!job.isActive) throw CancellationException("Impression annulée")
        throw e
    }

    private companion object {
        const val TAG = "DadPrinter"
        /** Long enough for another 1–3 page document, short enough for the 3-minute shortService budget */
        const val BUSY_WAIT_MS = 75_000L
    }

    /** Aborts the IPP upload as soon as the print job is cancelled. */
    private class CancellableInputStream(input: InputStream, private val job: Job) : FilterInputStream(input) {
        private fun check() {
            if (!job.isActive) throw InterruptedIOException("Impression annulée")
        }

        override fun read(): Int {
            check()
            return super.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            check()
            return super.read(b, off, len)
        }
    }

    private suspend fun recordHistory(
        prepared: PreparedPrintDocument,
        options: PrintOptions,
        success: Boolean,
        messageFr: String
    ) {
        runCatching {
            preferencesRepository.addHistoryEntry(
                PrintHistoryEntry(
                    timestampMs = System.currentTimeMillis(),
                    documentName = prepared.displayName,
                    colorMode = options.colorMode,
                    pageCount = prepared.pageCount,
                    copies = options.copies,
                    success = success,
                    messageFr = messageFr
                )
            )
        }
    }
}
