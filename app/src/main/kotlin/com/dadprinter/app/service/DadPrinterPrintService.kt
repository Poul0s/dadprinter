package com.dadprinter.app.service

import android.print.PrintAttributes
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import com.dadprinter.app.DadPrinterApplication
import com.dadprinter.app.data.SavedPrinter
import com.dadprinter.app.pipeline.PrintProgress
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.DiscoveredPrinter
import com.dadprinter.core.model.DuplexMode
import com.dadprinter.core.model.PrinterIdentity
import com.dadprinter.core.model.PrintOptions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Native Android PrintService ("Paramètres -> Impression -> DadPrinter").
 * Makes the configured printer (and any LAN printers) directly available in the standard
 * Android Print dialog from Chrome, Gmail, PDF viewers, Gallery, Word, etc., with ISO A4 default.
 */
class DadPrinterPrintService : PrintService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val knownPrinters = ConcurrentHashMap<String, SavedPrinter>()

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession {
        return DadPrinterDiscoverySession()
    }

    private val runningJobs = ConcurrentHashMap<android.print.PrintJobId, Job>()

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        printJob.id?.let { runningJobs.remove(it)?.cancel() }
        printJob.cancel()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        val app = application as DadPrinterApplication
        val localPrinterId = printJob.info.printerId?.localId
        val targetPrinter = localPrinterId?.let { knownPrinters[it] }

        if (!printJob.start()) return

        // Copy Android PrintDocument PDF immediately before switching threads
        val pfd = printJob.document.data
        if (pfd == null) {
            printJob.fail("Impossible de lire le document à imprimer.")
            return
        }

        val spoolPdf = File(cacheDir, "ps_${UUID.randomUUID()}.pdf")
        val copiedOk = runCatching {
            pfd.use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).use { input ->
                    FileOutputStream(spoolPdf).use { output ->
                        input.copyTo(output, 32 * 1024)
                    }
                }
            }
            true
        }.getOrDefault(false)

        if (!copiedOk) {
            runCatching { spoolPdf.delete() }
            printJob.fail("Erreur lors de la lecture du PDF.")
            return
        }

        val attrs = printJob.info.attributes
        val colorMode = if (attrs.colorMode == PrintAttributes.COLOR_MODE_COLOR) {
            ColorMode.COLOR
        } else {
            ColorMode.MONOCHROME
        }
        val duplexMode = when (attrs.duplexMode) {
            PrintAttributes.DUPLEX_MODE_LONG_EDGE -> DuplexMode.TWO_SIDED_LONG_EDGE
            PrintAttributes.DUPLEX_MODE_SHORT_EDGE -> DuplexMode.TWO_SIDED_SHORT_EDGE
            else -> DuplexMode.ONE_SIDED
        }
        val copies = printJob.info.copies.coerceIn(1, 99)
        val docName = printJob.info.label?.takeIf { it.isNotBlank() } ?: "Document Android"

        val printJobId = printJob.id
        val job = serviceScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                // Always use the freshly saved printer for its own entry: its address may have changed
                val saved = app.container.preferencesRepository.getCurrentPreferences().savedPrinter
                val printer = if (targetPrinter == null || targetPrinter.id == saved?.id) saved else targetPrinter
                if (printer == null) {
                    withContext(Dispatchers.Main) {
                        printJob.fail("Aucune imprimante configurée dans DadPrinter.")
                    }
                    return@launch
                }

                val prepared = app.container.renderEngine.prepareFromLocalFile(
                    file = spoolPdf,
                    displayName = docName,
                    mimeHint = "application/pdf"
                )
                try {
                    val options = PrintOptions(
                        colorMode = colorMode,
                        copies = copies,
                        duplexMode = duplexMode,
                        jobName = docName
                    )
                    val result = app.container.orchestrator.printPreparedDocument(
                        printer = printer,
                        prepared = prepared,
                        options = options
                    )
                    withContext(Dispatchers.Main) {
                        when (result) {
                            is PrintProgress.Success -> printJob.complete()
                            is PrintProgress.Failure -> printJob.fail("${result.headlineFr} — ${result.detailFr}")
                            else -> printJob.fail("Erreur inattendue pendant l'impression.")
                        }
                    }
                } finally {
                    prepared.cleanupTempFiles()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                withContext(Dispatchers.Main + kotlinx.coroutines.NonCancellable) {
                    printJob.fail(e.message ?: "Erreur pendant l'impression.")
                }
            } finally {
                printJobId?.let { runningJobs.remove(it) }
                runCatching { spoolPdf.delete() }
            }
        }
        printJobId?.let { runningJobs[it] = job }
        job.start()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    private inner class DadPrinterDiscoverySession : PrinterDiscoverySession() {
        private var discoveryJob: Job? = null

        override fun onStartPrinterDiscovery(priorityList: MutableList<PrinterId>) {
            val app = application as DadPrinterApplication
            discoveryJob?.cancel()
            discoveryJob = serviceScope.launch {
                // 1. Immediately expose the user's configured printer with zero latency
                val saved = app.container.preferencesRepository.getCurrentPreferences().savedPrinter
                if (saved != null) {
                    knownPrinters[saved.id] = saved
                    // PrintService.generatePrinterId() must run on the main thread
                    withContext(Dispatchers.Main) {
                        addPrinters(listOf(buildAndroidPrinterInfo(saved)))
                    }
                }

                // 2. Also discover live LAN printers via HybridPrinterDiscovery
                app.container.discovery.discoverPrinters(includeSubnetScan = false).collect { foundList ->
                    // The configured printer is already listed (with its custom name): no duplicate entry
                    val found = foundList.map { dp -> dp.toSavedPrinter() }.filterNot { sp ->
                        saved != null && (sp.uri == saved.uri || PrinterIdentity.sameUuid(sp.uuid, saved.uuid))
                    }
                    found.forEach { sp -> knownPrinters[sp.id] = sp }
                    if (found.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            addPrinters(found.map { buildAndroidPrinterInfo(it) })
                        }
                    }
                }
            }
        }

        override fun onStopPrinterDiscovery() {
            discoveryJob?.cancel()
        }

        override fun onValidatePrinters(printerIds: MutableList<PrinterId>) = Unit

        override fun onStartPrinterStateTracking(printerId: PrinterId) {
            val saved = knownPrinters[printerId.localId] ?: return
            val app = application as DadPrinterApplication
            serviceScope.launch {
                val caps = runCatching { app.container.ippClient.getCapabilities(saved.uri) }.getOrNull()
                val updated = if (caps != null) {
                    saved.copy(
                        colorSupported = caps.colorSupported,
                        duplexSupported = caps.supportsDuplex,
                        makeAndModel = caps.makeAndModel
                    )
                } else {
                    saved
                }
                knownPrinters[updated.id] = updated
                withContext(Dispatchers.Main) {
                    addPrinters(listOf(buildAndroidPrinterInfo(updated)))
                }
            }
        }

        override fun onStopPrinterStateTracking(printerId: PrinterId) = Unit

        override fun onDestroy() {
            discoveryJob?.cancel()
        }
    }

    private fun buildAndroidPrinterInfo(printer: SavedPrinter): PrinterInfo {
        val printerId = generatePrinterId(printer.id)
        val colorMask = if (printer.colorSupported) {
            PrintAttributes.COLOR_MODE_MONOCHROME or PrintAttributes.COLOR_MODE_COLOR
        } else {
            PrintAttributes.COLOR_MODE_MONOCHROME
        }
        val duplexMask = if (printer.duplexSupported) {
            PrintAttributes.DUPLEX_MODE_NONE or
                PrintAttributes.DUPLEX_MODE_LONG_EDGE or
                PrintAttributes.DUPLEX_MODE_SHORT_EDGE
        } else {
            PrintAttributes.DUPLEX_MODE_NONE
        }

        val caps = PrinterCapabilitiesInfo.Builder(printerId)
            .addMediaSize(PrintAttributes.MediaSize.ISO_A4, true) // A4 default for France!
            .addMediaSize(PrintAttributes.MediaSize.ISO_A5, false)
            .addMediaSize(PrintAttributes.MediaSize.NA_LETTER, false)
            .addResolution(PrintAttributes.Resolution("300dpi", "Standard (300 DPI)", 300, 300), true)
            .addResolution(PrintAttributes.Resolution("600dpi", "Haute qualité (600 DPI)", 600, 600), false)
            .setColorModes(colorMask, PrintAttributes.COLOR_MODE_MONOCHROME)
            .setDuplexModes(duplexMask, PrintAttributes.DUPLEX_MODE_NONE)
            .setMinMargins(PrintAttributes.Margins(150, 150, 150, 150)) // ~3.8mm safe margins
            .build()

        return PrinterInfo.Builder(printerId, printer.displayName, PrinterInfo.STATUS_IDLE)
            .setDescription(printer.makeAndModel.ifBlank { "Imprimante Wi-Fi DadPrinter" })
            .setCapabilities(caps)
            .build()
    }

    private fun DiscoveredPrinter.toSavedPrinter(): SavedPrinter = SavedPrinter(
        id = id,
        name = name,
        displayName = displayName,
        uri = uri,
        host = host,
        port = port,
        scheme = scheme,
        path = path,
        makeAndModel = makeAndModel ?: name,
        colorSupported = colorSupported,
        duplexSupported = duplexSupported,
        uuid = uuid
    )
}
