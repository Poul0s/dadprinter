package com.dadprinter.core.ipp

import com.dadprinter.core.model.BackSideTransform
import com.dadprinter.core.model.ColorMode
import com.dadprinter.core.model.DuplexMode
import com.dadprinter.core.model.PrintDocumentFormat
import com.dadprinter.core.model.PrinterCapabilities
import com.dadprinter.core.model.PrinterHealth
import com.dadprinter.core.model.PrintOptions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FormatNegotiatorAndStatusTest {

    // Exact capabilities captured from the real HP ENVY 5000 series on the LAN!
    private val hpEnvy5000 = PrinterCapabilities(
        printerUri = "ipps://HPB00CD1ACA497.local:631/ipp/print",
        printerName = "HPACA497",
        makeAndModel = "HP ENVY 5000 series",
        supportedFormats = listOf(
            "application/vnd.hp-PCL",
            "image/jpeg",
            "application/PCLm",
            "image/urf",
            "image/pwg-raster",
            "application/octet-stream"
        ),
        colorSupported = true,
        supportedColorModes = listOf("auto", "auto-monochrome", "monochrome", "color", "process-monochrome"),
        supportedSides = listOf("one-sided", "two-sided-short-edge", "two-sided-long-edge"),
        supportedResolutionsDpi = listOf(300, 600),
        defaultMedia = "iso_a4_210x297mm",
        supportedMedia = listOf("iso_a4_210x297mm", "na_letter_8.5x11in"),
        pwgSheetBack = BackSideTransform.ROTATED,
        pwgColorTypes = listOf("sgray_8", "srgb_8"),
        pclmSheetBack = BackSideTransform.ROTATED,
        pclmStripHeight = 32,
        urfTokens = listOf("RS300-600", "SRGB24", "W8-16", "DM3", "V1.4"),
        acceptingJobs = true,
        rawState = "processing",
        rawStateReasons = listOf("spool-area-full-report")
    )

    @Test
    fun `negotiator selects PWG Raster with rotated back-side for HP ENVY 5000`() {
        val plan = FormatNegotiator.negotiate(
            capabilities = hpEnvy5000,
            options = PrintOptions(
                colorMode = ColorMode.MONOCHROME,
                duplexMode = DuplexMode.TWO_SIDED_LONG_EDGE
            ),
            sourceIsNativePdf = true
        )
        assertEquals(PrintDocumentFormat.PWG_RASTER, plan.format)
        assertEquals(300, plan.resolutionDpi)
        assertEquals(ColorMode.MONOCHROME, plan.effectiveColorMode)
        assertEquals(DuplexMode.TWO_SIDED_LONG_EDGE, plan.effectiveDuplexMode)
        assertEquals(BackSideTransform.ROTATED, plan.backSideTransform)
        assertFalse(plan.sendRawPdf)
    }

    @Test
    fun `negotiator falls back to URF then PCLm then PDF when PWG unavailable`() {
        val urfOnly = hpEnvy5000.copy(supportedFormats = listOf("image/urf", "image/jpeg"))
        val urfPlan = FormatNegotiator.negotiate(urfOnly, PrintOptions(), sourceIsNativePdf = true)
        assertEquals(PrintDocumentFormat.URF, urfPlan.format)
        assertEquals(BackSideTransform.ROTATED, urfPlan.backSideTransform) // from DM3

        val pclmOnly = hpEnvy5000.copy(supportedFormats = listOf("application/PCLm"))
        val pclmPlan = FormatNegotiator.negotiate(pclmOnly, PrintOptions(), sourceIsNativePdf = true)
        assertEquals(PrintDocumentFormat.PCLM, pclmPlan.format)
        assertEquals(32, pclmPlan.pclmStripHeight)

        val pdfLaser = hpEnvy5000.copy(
            supportedFormats = listOf("application/pdf"),
            colorSupported = false
        )
        val pdfPlan = FormatNegotiator.negotiate(pdfLaser, PrintOptions(colorMode = ColorMode.COLOR), sourceIsNativePdf = true)
        assertEquals(PrintDocumentFormat.PDF, pdfPlan.format)
        assertEquals(ColorMode.MONOCHROME, pdfPlan.effectiveColorMode) // monochrome printer clamps color
        assertTrue(pdfPlan.sendRawPdf)
    }

    @Test
    fun `status translator ignores informational -report reasons like HP spool-area-full-report`() {
        val status = PrinterStatusTranslator.translate(
            rawState = "idle",
            rawReasons = listOf("spool-area-full-report"),
            acceptingJobs = true
        )
        assertEquals(PrinterHealth.READY, status.health)
        assertEquals("Prête à imprimer", status.headlineFr)

        // Verified real HP ENVY 5000 quirk: processing + spool-area-full-report + acceptingJobs=false
        val hpBusy = PrinterStatusTranslator.translate(
            rawState = "processing",
            rawReasons = listOf("spool-area-full-report"),
            acceptingJobs = false
        )
        assertEquals(PrinterHealth.BUSY, hpBusy.health)
        assertEquals("Imprimante occupée", hpBusy.headlineFr)
    }

    @Test
    fun `status translator maps paper empty, cover open, jam and ink low to clear French`() {
        val paper = PrinterStatusTranslator.translate("stopped", listOf("media-empty-error"), true)
        assertEquals(PrinterHealth.ERROR, paper.health)
        assertEquals("Plus de papier", paper.headlineFr)

        val cover = PrinterStatusTranslator.translate("stopped", listOf("door-open"), true)
        assertEquals(PrinterHealth.ERROR, cover.health)
        assertEquals("Capot ouvert", cover.headlineFr)

        val inkLow = PrinterStatusTranslator.translate("idle", listOf("marker-supply-low-warning"), true)
        assertEquals(PrinterHealth.WARNING, inkLow.health)
        assertTrue(inkLow.inkLowWarning)
        assertTrue(inkLow.headlineFr.contains("encre faible", ignoreCase = true))
    }
}
