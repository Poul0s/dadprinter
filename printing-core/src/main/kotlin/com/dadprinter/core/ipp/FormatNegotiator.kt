package com.dadprinter.core.ipp

import com.dadprinter.core.model.BackSideTransform
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.DuplexMode
import com.dadprinter.core.model.PrintDocumentFormat
import com.dadprinter.core.model.PrinterCapabilities
import com.dadprinter.core.model.PrintOptions

data class PrintPlan(
    val format: PrintDocumentFormat,
    val resolutionDpi: Int,
    val effectiveColorMode: ColorMode,
    val effectiveDuplexMode: DuplexMode,
    val backSideTransform: BackSideTransform,
    val pclmStripHeight: Int,
    val sendRawPdf: Boolean
)

/**
 * Picks the highest-compatibility format, DPI, color mode, and duplex back-side transform
 * for a given printer's IPP capabilities and user print options.
 */
object FormatNegotiator {

    fun negotiate(
        capabilities: PrinterCapabilities,
        options: PrintOptions,
        sourceIsNativePdf: Boolean
    ): PrintPlan {
        val supported = capabilities.supportedFormats.map { it.lowercase() }.toSet()

        val effectiveColorMode = if (options.colorMode == ColorMode.COLOR && capabilities.colorSupported) {
            ColorMode.COLOR
        } else {
            ColorMode.MONOCHROME
        }

        val effectiveDuplex = if (options.duplexMode != DuplexMode.ONE_SIDED &&
            capabilities.supportedSides.any { it.equals(options.duplexMode.ippValue, ignoreCase = true) }
        ) {
            options.duplexMode
        } else {
            DuplexMode.ONE_SIDED
        }

        // Format selection priority:
        // 1. If printing Color native PDF and printer natively supports application/pdf -> fast vector PDF!
        // 2. Otherwise prefer standardized raster (PWG Raster -> URF -> PCLm) which:
        //    - Works on HP ENVY / DeskJet / Canon / Epson that do NOT support application/pdf
        //    - Guarantees true grayscale (0 color ink) in Monochrome mode!
        // 3. Fallback to PDF (if supported), then JPEG.
        val supportsPwg = PrintDocumentFormat.PWG_RASTER.mimeType.lowercase() in supported
        val supportsUrf = PrintDocumentFormat.URF.mimeType.lowercase() in supported
        val supportsPclm = PrintDocumentFormat.PCLM.mimeType.lowercase() in supported
        val supportsPdf = PrintDocumentFormat.PDF.mimeType.lowercase() in supported
        val supportsJpeg = PrintDocumentFormat.JPEG.mimeType.lowercase() in supported

        val chosenFormat = when {
            sourceIsNativePdf && supportsPdf && effectiveColorMode == ColorMode.COLOR && !supportsPwg && !supportsUrf ->
                PrintDocumentFormat.PDF
            supportsPwg -> PrintDocumentFormat.PWG_RASTER
            supportsUrf -> PrintDocumentFormat.URF
            supportsPclm -> PrintDocumentFormat.PCLM
            supportsPdf -> PrintDocumentFormat.PDF
            supportsJpeg -> PrintDocumentFormat.JPEG
            else -> PrintDocumentFormat.PWG_RASTER
        }

        val resolution = pickResolution(capabilities.supportedResolutionsDpi, options.resolutionDpi)

        val backSideTransform = when (chosenFormat) {
            PrintDocumentFormat.PWG_RASTER -> capabilities.pwgSheetBack
            PrintDocumentFormat.URF -> capabilities.urfSheetBack
            PrintDocumentFormat.PCLM -> capabilities.pclmSheetBack
            else -> BackSideTransform.NORMAL
        }

        return PrintPlan(
            format = chosenFormat,
            resolutionDpi = resolution,
            effectiveColorMode = effectiveColorMode,
            effectiveDuplexMode = effectiveDuplex,
            backSideTransform = backSideTransform,
            pclmStripHeight = capabilities.pclmStripHeight.coerceIn(16, 256),
            sendRawPdf = (chosenFormat == PrintDocumentFormat.PDF && sourceIsNativePdf)
        )
    }

    private fun pickResolution(supportedDpi: List<Int>, preferredDpi: Int): Int {
        if (supportedDpi.isEmpty()) return preferredDpi
        if (preferredDpi in supportedDpi) return preferredDpi
        // Prefer 300 DPI for crispness + fast Wi-Fi transfer; otherwise closest supported >= 300, else max supported
        if (300 in supportedDpi) return 300
        return supportedDpi.filter { it >= 300 }.minOrNull() ?: supportedDpi.max()
    }
}
