package com.dadprinter.app.pipeline

import android.content.Context
import com.dadprinter.app.data.PrintHistoryEntry
import com.dadprinter.app.data.PrinterPreferencesRepository
import com.dadprinter.app.data.SavedPrinter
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID

sealed interface PrintProgress {
    data object Connecting : PrintProgress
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
    private val preferencesRepository: PrinterPreferencesRepository
) {

    private val spoolDir: File
        get() = File(context.cacheDir, "print_spool").apply { mkdirs() }

    suspend fun printPreparedDocument(
        printer: SavedPrinter,
        prepared: PreparedPrintDocument,
        options: PrintOptions,
        onProgress: (PrintProgress) -> Unit = {}
    ): PrintProgress = withContext(Dispatchers.IO) {
        onProgress(PrintProgress.Connecting)

        // 1. Fetch fresh capabilities (fallback to sensible HP/Mopria defaults if offline check times out briefly)
        val capabilities = runCatching { ippClient.getCapabilities(printer.uri) }.getOrElse { error ->
            val failure = PrintProgress.Failure(
                headlineFr = "Imprimante introuvable",
                detailFr = "Vérifiez que « ${printer.displayName} » est allumée et connectée au même Wi-Fi (${error.message ?: "hors ligne"})."
            )
            recordHistory(prepared, options, success = false, messageFr = failure.headlineFr)
            onProgress(failure)
            return@withContext failure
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
            onProgress(PrintProgress.SendingToPrinter)
            val result = sendWithWakeRetry(
                printerUri = printer.uri,
                payloadFile = payloadFile,
                format = plan.format,
                options = effectiveOptions,
                capabilities = capabilities
            )

            val successMsg = "Envoyé en ${plan.effectiveColorMode.labelFr} (${prepared.pageCount} page${if (prepared.pageCount > 1) "s" else ""})"
            val success = PrintProgress.Success(result = result, messageFr = successMsg)
            recordHistory(prepared, effectiveOptions, success = true, messageFr = successMsg)
            onProgress(success)
            success
        } catch (e: Exception) {
            val detail = e.message?.take(160) ?: "Erreur inconnue pendant l'envoi"
            val failure = PrintProgress.Failure(
                headlineFr = "L'impression n'a pas pu aboutir",
                detailFr = "Vérifiez que l'imprimante est allumée, a du papier et est connectée au Wi-Fi. ($detail)"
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
        capabilities: PrinterCapabilities
    ): PrintJobResult {
        var lastError: Exception? = null
        for (attempt in 1..2) {
            try {
                return BufferedInputStream(FileInputStream(payloadFile), 64 * 1024).use { bis ->
                    ippClient.printStream(
                        printerUri = printerUri,
                        documentStream = bis,
                        format = format,
                        options = options,
                        capabilities = capabilities
                    )
                }
            } catch (e: Exception) {
                lastError = e
                if (attempt == 1) {
                    // Brief pause to let sleeping Wi-Fi printers (e.g. HP ENVY) wake up
                    runCatching { Thread.sleep(1_200L) }
                }
            }
        }
        throw lastError ?: IllegalStateException("Échec de l'envoi IPP")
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
