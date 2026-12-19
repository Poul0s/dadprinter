package com.dadprinter.core.model

enum class ColorMode(val ippValue: String, val labelFr: String) {
    MONOCHROME("monochrome", "Noir & Blanc"),
    COLOR("color", "Couleur")
}

enum class DuplexMode(val ippValue: String, val labelFr: String) {
    ONE_SIDED("one-sided", "Recto seul"),
    TWO_SIDED_LONG_EDGE("two-sided-long-edge", "Recto-verso (bord long)"),
    TWO_SIDED_SHORT_EDGE("two-sided-short-edge", "Recto-verso (bord court)")
}

enum class BackSideTransform(val ippKeyword: String) {
    NORMAL("normal"),
    ROTATED("rotated"),
    FLIPPED("flipped"),
    MANUAL_TUMBLE("manual-tumble");

    /**
     * Pixel flips the client must apply to back-side (even) pages for the given duplex mode,
     * following CUPS `cupsRasterInitPWGHeader()`: the correct transform depends on whether the
     * sheet is turned on its long edge or its short edge (tumble).
     *
     * @return `crossFeed` (horizontal mirror) to `feed` (vertical flip); both = 180° rotation.
     */
    fun backSideFlips(duplexMode: DuplexMode): Pair<Boolean, Boolean> {
        if (duplexMode == DuplexMode.ONE_SIDED) return false to false
        val tumble = duplexMode == DuplexMode.TWO_SIDED_SHORT_EDGE
        return when (this) {
            NORMAL -> false to false
            FLIPPED -> if (tumble) true to false else false to true
            MANUAL_TUMBLE -> if (tumble) true to true else false to false
            ROTATED -> if (tumble) false to false else true to true
        }
    }

    companion object {
        fun fromIppKeyword(keyword: String?): BackSideTransform = when (keyword?.lowercase()) {
            "rotated" -> ROTATED
            "flipped" -> FLIPPED
            "manual-tumble" -> MANUAL_TUMBLE
            else -> NORMAL
        }
    }
}

enum class PrintDocumentFormat(val mimeType: String) {
    PWG_RASTER("image/pwg-raster"),
    URF("image/urf"),
    PCLM("application/PCLm"),
    PDF("application/pdf"),
    JPEG("image/jpeg");

    companion object {
        fun fromMimeType(mime: String): PrintDocumentFormat? =
            entries.firstOrNull { it.mimeType.equals(mime, ignoreCase = true) }
    }
}

enum class DiscoverySource {
    JMDNS,
    NSD,
    SUBNET_SCAN,
    MANUAL_IP
}

data class DiscoveredPrinter(
    val id: String,
    val name: String,
    val displayName: String,
    val uri: String,
    val host: String,
    val port: Int,
    val scheme: String,
    val path: String,
    val makeAndModel: String? = null,
    val colorSupported: Boolean = true,
    val duplexSupported: Boolean = false,
    val discoverySource: DiscoverySource = DiscoverySource.JMDNS,
    /** Stable identity (IPP printer-uuid / mDNS TXT "UUID"): survives IP address changes. */
    val uuid: String? = null
)

/** Recognises the same physical printer after the home router gave it a new IP address. */
object PrinterIdentity {
    /** "urn:uuid:3C2AF5E2-..." and "3c2af5e2-..." both become "3c2af5e2-...". */
    fun normalizeUuid(raw: String?): String? =
        raw?.trim()?.lowercase()?.removePrefix("urn:uuid:")?.takeIf { it.length >= 8 }

    fun sameUuid(a: String?, b: String?): Boolean {
        val na = normalizeUuid(a) ?: return false
        return na == normalizeUuid(b)
    }

    /**
     * For a printer saved before UUIDs were recorded: same advertised service name (HP adds its MAC
     * suffix, e.g. "HP ENVY 6000 series [ACA497]"), otherwise same make and model.
     */
    fun legacyMatch(savedName: String, savedModel: String, candidate: DiscoveredPrinter): Boolean =
        (savedName.isNotBlank() && savedName.equals(candidate.name, ignoreCase = true)) ||
            (savedModel.isNotBlank() && savedModel.equals(candidate.makeAndModel, ignoreCase = true))
}

data class PrinterCapabilities(
    val printerUri: String,
    val printerName: String,
    val makeAndModel: String,
    val supportedFormats: List<String>,
    val colorSupported: Boolean,
    val supportedColorModes: List<String>,
    val supportedSides: List<String>,
    val supportedResolutionsDpi: List<Int>,
    val defaultMedia: String,
    val supportedMedia: List<String>,
    val pwgSheetBack: BackSideTransform = BackSideTransform.NORMAL,
    val pwgColorTypes: List<String> = emptyList(),
    val pclmSheetBack: BackSideTransform = BackSideTransform.NORMAL,
    val pclmStripHeight: Int = 32,
    val urfTokens: List<String> = emptyList(),
    val acceptingJobs: Boolean = true,
    val rawState: String = "idle",
    val rawStateReasons: List<String> = emptyList(),
    val uuid: String? = null
) {
    val supportsDuplex: Boolean
        get() = supportedSides.any { it.startsWith("two-sided") }

    val urfSheetBack: BackSideTransform
        get() = when {
            urfTokens.any { it.equals("DM3", ignoreCase = true) } -> BackSideTransform.ROTATED
            urfTokens.any { it.equals("DM2", ignoreCase = true) } -> BackSideTransform.FLIPPED
            urfTokens.any { it.equals("DM4", ignoreCase = true) } -> BackSideTransform.MANUAL_TUMBLE
            else -> BackSideTransform.NORMAL
        }
}

data class PrintOptions(
    val colorMode: ColorMode = ColorMode.MONOCHROME,
    val copies: Int = 1,
    val duplexMode: DuplexMode = DuplexMode.ONE_SIDED,
    val mediaSize: String = PaperSize.A4.pwgMediaName,
    val resolutionDpi: Int = 300,
    val jobName: String = "Document DadPrinter"
)

data class PaperSize(
    val pwgMediaName: String,
    val widthMm: Int,
    val heightMm: Int,
    val widthPoints: Int,
    val heightPoints: Int
) {
    fun widthPixels(dpi: Int): Int = ((widthPoints * dpi) / 72.0 + 0.5).toInt()
    fun heightPixels(dpi: Int): Int = ((heightPoints * dpi) / 72.0 + 0.5).toInt()

    companion object {
        // Standard A4: 210x297mm = 595x842 pt -> 2480x3508 px at 300 DPI
        val A4 = PaperSize(
            pwgMediaName = "iso_a4_210x297mm",
            widthMm = 210,
            heightMm = 297,
            widthPoints = 595,
            heightPoints = 842
        )
    }
}

enum class PrinterHealth {
    READY,
    BUSY,
    WARNING,
    ERROR,
    OFFLINE
}

data class PrinterStatusReport(
    val health: PrinterHealth,
    val headlineFr: String,
    val detailFr: String,
    val rawState: String,
    val rawReasons: List<String>,
    val inkLowWarning: Boolean = false,
    /** Dead jobs blocking the printer (see [PrinterJobInfo.isStuck]): the UI offers "Débloquer l'imprimante" */
    val stuckJobs: List<PrinterJobInfo> = emptyList()
)

/** A not-yet-completed job in the printer's own queue (IPP Get-Jobs). */
data class PrinterJobInfo(
    val id: Int,
    val name: String,
    /** RFC 8011 keyword: pending, pending-held, processing, processing-stopped… */
    val state: String,
    val originatingUserName: String?,
    /** How long the job has existed, from the printer's own clock (null when it does not say) */
    val ageSeconds: Long?,
    val impressionsCompleted: Int,
    /** When the job was created, if the printer reports date-time-at-creation */
    val createdAtEpochMs: Long?
) {
    /**
     * A job that has been "processing" for [STUCK_AFTER_SECONDS] without printing a single page is dead.
     * Real case (HP ENVY 5000, Nov 2026): Android's built-in print service created a job, never sent the
     * document, and the printer then refused every other document for two weeks while looking idle.
     */
    val isStuck: Boolean
        get() = (state == "processing" || state == "processing-stopped") &&
            impressionsCompleted == 0 &&
            (ageSeconds ?: 0L) >= STUCK_AFTER_SECONDS

    companion object {
        const val STUCK_AFTER_SECONDS = 10L * 60L
    }
}

/**
 * Result of an attempt to remove stuck jobs. [steps] records each request and the printer's answer, for logcat:
 * when the printer ignores the cancel (seen on HP ENVY 5000 firmware VERBASPP1N003.2421A), only a power cycle helps.
 */
data class UnblockOutcome(val freed: Boolean, val steps: List<String>)

/** The printer refused a new job because it is busy (or blocked) with another one. */
class PrinterBusyException(cause: Throwable? = null) :
    IllegalStateException("L'imprimante n'accepte pas de nouveau document pour le moment", cause)

/**
 * The whole document was sent, then the connection failed before the printer answered, and the printer does not
 * list the job: it may or may not print. Sending it again could print it twice, so the user is asked to check.
 */
class PrintOutcomeUnknownException(cause: Throwable) :
    IllegalStateException("L'imprimante n'a pas confirmé la réception du document", cause)

data class PrintJobResult(
    val jobId: Int,
    val jobUri: String?,
    val state: String,
    val statusMessageFr: String,
    val selectedFormat: PrintDocumentFormat,
    /** The printer's answer to Print-Job was lost or late, but the printer lists the job in its queue or history */
    val confirmedByJobList: Boolean = false
)
