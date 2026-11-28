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
import com.dadprinter.core.model.PrinterCapabilities
import com.dadprinter.core.raster.PclmEncoder
import com.dadprinter.core.raster.PwgRasterEncoder
import com.dadprinter.core.raster.UrfEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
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

            // 4. Send over IPP/IPPS (with 1 automatic retry if waking printer from sleep)
            checkCancelled()
            onProgress(PrintProgress.SendingToPrinter)
            val result = sendWithWakeRetry(
                printerUri = target.uri,
                payloadFile = payloadFile,
                format = plan.format,
                options = effectiveOptions,
                capabilities = capabilities,
                job = job
            )

            val successMsg = "Envoyé en ${plan.effectiveColorMode.labelFr} (${prepared.pageCount} page${if (prepared.pageCount > 1) "s" else ""})"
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

    private fun sendWithWakeRetry(
        printerUri: String,
        payloadFile: File,
        format: PrintDocumentFormat,
        options: PrintOptions,
        capabilities: PrinterCapabilities,
        job: Job
    ): PrintJobResult {
        var lastError: Exception? = null
        for (attempt in 1..2) {
            try {
                return CancellableInputStream(
                    BufferedInputStream(FileInputStream(payloadFile), 64 * 1024),
                    job
                ).use { bis ->
                    ippClient.printStream(
                        printerUri = printerUri,
                        documentStream = bis,
                        format = format,
                        options = options,
                        capabilities = capabilities
                    )
                }
            } catch (e: Exception) {
                // An aborted upload is a cancellation, never a reason to resend the document
                if (!job.isActive) throw CancellationException("Impression annulée")
                lastError = e
                if (attempt == 1) {
                    // Brief pause to let sleeping Wi-Fi printers (e.g. HP ENVY) wake up
                    runCatching { Thread.sleep(1_200L) }
                }
            }
        }
        throw lastError ?: IllegalStateException("Échec de l'envoi IPP")
    }

    private companion object {
        const val TAG = "DadPrinter"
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
